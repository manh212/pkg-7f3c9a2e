package com.google.android.accessibility.talkback.aitts

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtProvider
import android.app.AlarmManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.libraries.accessibility.utils.log.LogUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import vn.nghetruyen.app.audio.localtts.FrameWindow
import vn.nghetruyen.app.audio.localtts.LocalTtsModel
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeProfile
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeProfiles
import vn.nghetruyen.app.audio.localtts.NeuralTtsMetrics
import vn.nghetruyen.app.audio.localtts.RemoteModelStore
import vn.nghetruyen.app.audio.localtts.TurboAudioQuality
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
import java.io.Closeable
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal class VoiceIdleTimer<K>(
  private val clock: () -> Long,
  private val schedule: (Long) -> Unit,
) {
  private class Usage(var users: Int = 0, var deadline: Long = Long.MAX_VALUE)
  private val voices = mutableMapOf<K, Usage>()
  private var scheduled = false

  @Synchronized
  fun begin(key: K) {
    val usage = voices.getOrPut(key) { Usage() }
    usage.users++
    usage.deadline = Long.MAX_VALUE
  }

  @Synchronized
  fun finish(key: K) {
    val usage = voices.getValue(key)
    check(usage.users > 0)
    if (--usage.users == 0) {
      usage.deadline = clock() + TIMEOUT_MS
      scheduleOnce(usage.deadline)
    }
  }

  private fun scheduleOnce(deadline: Long) {
    if (scheduled || deadline == Long.MAX_VALUE) return
    scheduled = true
    schedule(deadline)
  }

  @Synchronized
  fun expire(release: (Set<K>, Set<K>) -> Unit) {
    val now = clock()
    scheduled = false
    val expired = voices.filterValues { it.users == 0 && it.deadline <= now }.keys
    for (key in expired) voices.remove(key)
    voices.values.minOfOrNull { it.deadline }?.let(::scheduleOnce)
    if (expired.isNotEmpty()) release(expired, voices.keys.toSet())
  }

  companion object {
    const val TIMEOUT_MS = 15 * 60_000L

    fun <K> create(context: Context, sweep: () -> Unit): VoiceIdleTimer<K> {
      val main = Handler(Looper.getMainLooper())
      val alarms = context.getSystemService(AlarmManager::class.java)
      return VoiceIdleTimer(SystemClock::elapsedRealtime) { deadline ->
        main.post {
          val timer = object : Runnable, AlarmManager.OnAlarmListener {
            private var fired = false
            override fun onAlarm() = run()
            override fun run() {
              if (fired) return
              fired = true
              main.removeCallbacks(this)
              runCatching { alarms?.cancel(this) }
              sweep()
            }
          }
          main.postDelayed(timer, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
          runCatching { alarms?.set(AlarmManager.ELAPSED_REALTIME, deadline, "voice-idle", timer, main) }
        }
      }
    }
  }
}

class AiTtsSynthesizer(private val context: Context) {
  companion object {
    private const val TAG = "AiTtsSynthesizer"
    private val cleanup = Executors.newSingleThreadExecutor { Thread(it, "voice-idle").apply { isDaemon = true } }
    const val SAMPLE_RATE = TurboLocalTtsBridge.SAMPLE_RATE
  }

  private val runtimeLock = Any()
  @Volatile private var activeRuntime: TurboLocalTtsBridge.RuntimeHandle? = null
  private val cpuOnly = mutableMapOf<String, Pair<String, String>>()

  internal val cache = ReaderAudioCache()
  internal val keyBank = VieNeuKeyBank()
  private val keyBankRoot = VieNeuKeyBank.rootDir(context.filesDir)

  private data class Key(val model: String, val revision: String, val voice: String) {
    fun matches(handle: TurboLocalTtsBridge.RuntimeHandle) =
      model == handle.modelId && revision == handle.revision
  }

  private val idle = VoiceIdleTimer.create<Key>(context) { cleanup.execute { expireVoices() } }

  internal fun useVoice(model: LocalTtsModel, voice: String): Closeable {
    val key = Key(model.id, model.revision, voice)
    idle.begin(key)
    return Closeable { idle.finish(key) }
  }

  private fun expireVoices() {
    synchronized(runtimeLock) {
      var obsolete: TurboLocalTtsBridge.RuntimeHandle? = null
      idle.expire { expired, retained ->
        for (key in expired) cache.forget(key.voice, key.model, key.revision)
        val handle = activeRuntime ?: return@expire
        if (retained.none { it.matches(handle) }) {
          activeRuntime = null
          obsolete = handle
        } else {
          for (key in expired) if (key.matches(handle)) handle.forgetVoice(key.voice)
        }
      }
      runCatching { obsolete?.close() }
    }
  }

  internal fun loaded(model: LocalTtsModel): Boolean =
    activeRuntime?.let { it.modelId == model.id && it.revision == model.revision } == true

  private fun describe(handle: TurboLocalTtsBridge.RuntimeHandle): String =
    "model=${handle.modelId} revision=${handle.revision} backend=${handle.profile.backend} threads=${handle.profile.threads} sampleRate=${handle.sampleRate}"

  internal fun status(): String = activeRuntime?.let(::describe) ?: "unloaded"

  private fun releaseRuntime() {
    val old = activeRuntime
    activeRuntime = null
    runCatching { old?.close() }
  }

  private fun obtainRuntime(model: LocalTtsModel, trace: AiVoiceTrace?, failure: String? = null): TurboLocalTtsBridge.RuntimeHandle {
    val current = activeRuntime
    val reason = failure ?: cpuOnly[model.id]?.takeIf { it.first == model.revision }?.second
    val wantHybrid = when (model.id) {
      TurboLocalTtsBridge.MODEL_MEDIUM_ID -> com.google.android.accessibility.utils.output.InternalAiTts.isMediumFastEnabled(context)
      TurboLocalTtsBridge.MODEL_LOW_ID -> com.google.android.accessibility.utils.output.InternalAiTts.isLowFastEnabled(context)
      else -> false
    }
    val backendMatches = current != null && (
      reason != null ||
        (wantHybrid && current.profile.backend == LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK) ||
        (!wantHybrid && current.profile.backend != LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK)
      )
    if (failure == null && current != null && current.modelId == model.id && current.revision == model.revision && backendMatches) {
      trace?.mark("runtime_reuse", "${describe(current)} fallback=${reason ?: "none"}")
      return current
    }
    val start = SystemClock.uptimeMillis()
    if (current != null) trace?.mark("runtime_release", describe(current))
    releaseRuntime()
    try {
      val openWithProfile: (LocalTtsRuntimeProfile, String?) -> TurboLocalTtsBridge.RuntimeHandle = { profile, why ->
        if (why != null) {
          trace?.mark("backend_fallback", "from=XNNPACK to=${profile.backend} threads=${profile.threads} reason=$why")
        }
        trace?.mark("runtime_open", "model=${model.id} revision=${model.revision} backend=${profile.backend} threads=${profile.threads}")
        TurboLocalTtsBridge.openRuntime(context, model, profile).also {
          if (why != null) cpuOnly[model.id] = model.revision to why
        }
      }
      val hasXnnpack = { OrtProvider.XNNPACK in OrtEnvironment.getAvailableProviders() }
      val created = if (wantHybrid) {
        LocalTtsRuntimeProfiles.openHybridVoice(model, reason, hasXnnpack, openWithProfile)
      } else {
        LocalTtsRuntimeProfiles.openVoice(model, reason, hasXnnpack, openWithProfile)
      }
      activeRuntime = created
      trace?.mark("runtime_ready", "${describe(created)} loadMs=${SystemClock.uptimeMillis() - start}")
      return created
    } catch (error: Throwable) {
      RemoteModelStore.invalidate(context, model.id)
      trace?.mark("runtime_failed", "type=${error.javaClass.simpleName}")
      throw error
    }
  }

  internal fun prepareClone(model: LocalTtsModel, voiceId: String, isCurrent: () -> Boolean) {
    synchronized(runtimeLock) {
      check(isCurrent())
      try {
        val runtime = obtainRuntime(model, AiVoiceTrace.start("clone"))
        check(isCurrent())
        runBlocking { runtime.prepareVoice(voiceId) }
        check(isCurrent())
      } finally {
        releaseRuntime()
      }
    }
  }

  internal fun prewarm(model: LocalTtsModel, voiceId: String, trace: AiVoiceTrace?, isCurrent: () -> Boolean) {
    synchronized(runtimeLock) {
      if (!isCurrent()) return
      val runtime = obtainRuntime(model, trace)
      if (!isCurrent()) {
        trace?.mark("prewarm_superseded")
        return
      }
      runBlocking { runtime.prepareVoice(voiceId) }
      if (isCurrent()) {
        val loaded = keyBank.loadFromDisk(keyBankRoot, model.id, model.revision, voiceId)
        trace?.mark("keybank_loaded", "count=$loaded bytes=${keyBank.bytes}")
      }
      trace?.mark(if (isCurrent()) "prewarm_ready" else "prewarm_superseded", describe(runtime))
    }
  }

  internal fun loadKeyBank(model: LocalTtsModel, voiceId: String): Int =
    keyBank.loadFromDisk(keyBankRoot, model.id, model.revision, voiceId)

  internal fun cachedKey(model: LocalTtsModel, voiceId: String, text: String): ReaderAudioCache.Clip? {
    if (!DongLaoKeyBank.isPinned(text)) return null
    return keyBank.get(model.id, model.revision, voiceId, text)
  }

  internal fun storeKey(model: LocalTtsModel, voiceId: String, text: String, clip: ReaderAudioCache.Clip) {
    if (!DongLaoKeyBank.isPinned(text)) return
    keyBank.activate(model.id, model.revision, voiceId)
    if (keyBank.put(model.id, model.revision, voiceId, text, clip)) {
      keyBank.saveToDisk(keyBankRoot, model.id, model.revision, voiceId, text, clip)
    }
  }

  internal fun warmNextKey(
    model: LocalTtsModel,
    voiceId: String,
    trace: AiVoiceTrace?,
    isCurrent: () -> Boolean,
  ): Boolean {
    keyBank.loadFromDisk(keyBankRoot, model.id, model.revision, voiceId)
    val target = keyBank.nextMissing(model.id, model.revision, voiceId) ?: return false
    if (!isCurrent()) return true
    val normalized = prepareText(target, model, trace)
    if (!isCurrent()) return true
    val clip = synthesizeClip(
      chunk = normalized,
      voiceId = voiceId,
      model = model,
      trace = trace,
      session = null,
      stream = null,
      isActive = isCurrent,
    ) ?: return isCurrent()
    if (isCurrent()) {
      storeKey(model, voiceId, target, clip)
      trace?.mark("keybank_warmed", "key=$target samples=${clip.pcm.size} bytes=${keyBank.bytes}")
    }
    return keyBank.nextMissing(model.id, model.revision, voiceId) != null
  }

  internal fun prepareText(text: String, model: LocalTtsModel, trace: AiVoiceTrace?): String =
    synchronized(runtimeLock) {
      val runtime = obtainRuntime(model, trace)
      val start = SystemClock.uptimeMillis()
      val preprocessed = DongLaoTextNormalizer.normalizePreservingCues(text)
      runtime.prepareText(preprocessed).also {
        trace?.mark("normalized", "chars=${it.length} normalizeMs=${SystemClock.uptimeMillis() - start}")
      }
    }

  internal fun synthesizeClip(
    chunk: String,
    voiceId: String,
    model: LocalTtsModel,
    trace: AiVoiceTrace?,
    session: ReaderAudioCache.Session? = null,
    stream: FrameWindow? = null,
    isActive: () -> Boolean,
  ): ReaderAudioCache.Clip? {
    if (!isActive()) return null
    val trimmed = chunk.trim()
    if (trimmed.isEmpty()) return null
    if (session != null) {
      val hit = cache.get(session, trimmed)
      if (hit != null) {
        trace?.mark("cache_hit", "model=${model.id} revision=${model.revision} generatedBy=${hit.backend} bytes=${cache.bytes} samples=${hit.pcm.size}")
        return hit.takeIf { isActive() }
      }
    }
    return synchronized(runtimeLock) {
      if (!isActive()) return null
      try {
        var runtime = obtainRuntime(model, trace)
        fun render(window: FrameWindow?): FloatArray {
          if (!isActive()) throw CancellationException("Interrupted")
          val metrics = if (trace == null) null else NeuralTtsMetrics()
          val start = SystemClock.uptimeMillis()
          trace?.mark("synthesis_begin", "${describe(runtime)} cache=${if (session == null) "off" else "miss"} qualityCheck=off")
          val useWindowed = when (model.id) {
            TurboLocalTtsBridge.MODEL_MEDIUM_ID -> com.google.android.accessibility.utils.output.InternalAiTts.isMediumFastEnabled(context)
            TurboLocalTtsBridge.MODEL_LOW_ID -> com.google.android.accessibility.utils.output.InternalAiTts.isLowFastEnabled(context)
            else -> true
          }
          val samples = runBlocking { runtime.synthesize(trimmed, voiceId, metrics, isActive, window, useWindowed) }
          trace?.mark("synthesis_ready", "synthMs=${SystemClock.uptimeMillis() - start} samples=${samples.size} ${metrics?.attributes()}")
          return samples
        }
        val samples = try {
          render(stream)
        } catch (error: OrtException) {
          if (!isActive()) return null
          if (runtime.profile.backend != LocalTtsRuntimeBackend.XNNPACK && runtime.profile.backend != LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK) throw error
          runtime = obtainRuntime(model, trace, "inference_${error.code}")
          render(null)
        }
        if (!isActive()) return null
        stream?.finish(samples)
        val silence = TurboAudioQuality.edgeSilence(samples, SAMPLE_RATE)
        val clip = ReaderAudioCache.Clip(floatToPcm16(samples), silence.first, silence.second, runtime.profile.backend)
        if (!isActive()) return null
        if (session != null) {
          cache.put(session, trimmed, clip)
          trace?.mark("cache_store", "bytes=${cache.bytes}")
        }
        clip
      } catch (_: CancellationException) {
        trace?.mark("synthesis_cancelled")
        null
      } catch (oom: OutOfMemoryError) {
        releaseRuntime()
        trimCache()
        LogUtils.e(TAG, oom, "Out of memory during AI TTS synthesis")
        null
      }
    }
  }

  fun floatToPcm16(samples: FloatArray): ShortArray {
    val out = ShortArray(samples.size)
    for (i in samples.indices) {
      val clamped = samples[i].coerceIn(-1f, 1f)
      out[i] = (clamped * 32767f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
    return out
  }

  fun trimCache() {
    cache.clear()
    keyBank.clear()
  }

  fun close() {
    synchronized(runtimeLock) {
      releaseRuntime()
    }
    cache.clear()
  }
}
