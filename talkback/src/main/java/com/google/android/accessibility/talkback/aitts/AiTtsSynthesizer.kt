package com.google.android.accessibility.talkback.aitts

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtProvider
import android.content.Context
import android.os.SystemClock
import com.google.android.libraries.accessibility.utils.log.LogUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import vn.nghetruyen.app.audio.localtts.LocalTtsModel
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeProfiles
import vn.nghetruyen.app.audio.localtts.NeuralTtsMetrics
import vn.nghetruyen.app.audio.localtts.RemoteModelStore
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
import kotlin.math.roundToInt

class AiTtsSynthesizer(private val context: Context) {
  companion object {
    private const val TAG = "AiTtsSynthesizer"
    const val SAMPLE_RATE = TurboLocalTtsBridge.SAMPLE_RATE
    private const val MAX_CACHE_ENTRIES = 24
    private const val MAX_CACHE_TEXT_LEN = 40
  }

  private val runtimeLock = Any()
  @Volatile private var activeRuntime: TurboLocalTtsBridge.RuntimeHandle? = null
  private val cpuOnly = mutableMapOf<String, Pair<String, String>>()

  private data class CacheKey(val model: String, val revision: String, val voice: String, val text: String)
  private data class Cached(val samples: FloatArray, val backend: LocalTtsRuntimeBackend)
  private val cacheLock = Any()
  private val shortCache = object : LinkedHashMap<CacheKey, Cached>(MAX_CACHE_ENTRIES + 1, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, Cached>?): Boolean =
      size > MAX_CACHE_ENTRIES
  }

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
    if (failure == null && current != null && current.modelId == model.id && current.revision == model.revision) {
      trace?.mark("runtime_reuse", "${describe(current)} fallback=${reason ?: "none"}")
      return current
    }
    val start = SystemClock.uptimeMillis()
    if (current != null) trace?.mark("runtime_release", describe(current))
    releaseRuntime()
    try {
      val created = LocalTtsRuntimeProfiles.openVoice(
        model, reason, { OrtProvider.XNNPACK in OrtEnvironment.getAvailableProviders() },
      ) { profile, why ->
        if (why != null) {
          trace?.mark("backend_fallback", "from=XNNPACK to=CPU threads=${profile.threads} reason=$why")
        }
        trace?.mark("runtime_open", "model=${model.id} revision=${model.revision} backend=${profile.backend} threads=${profile.threads}")
        TurboLocalTtsBridge.openRuntime(context, model, profile).also {
          if (why != null) cpuOnly[model.id] = model.revision to why
        }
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

  internal fun prewarm(model: LocalTtsModel, voiceId: String, trace: AiVoiceTrace?, isCurrent: () -> Boolean) {
    synchronized(runtimeLock) {
      if (!isCurrent()) return
      val runtime = obtainRuntime(model, trace)
      if (!isCurrent()) {
        trace?.mark("prewarm_superseded")
        return
      }
      runBlocking { runtime.prepareVoice(voiceId) }
      trace?.mark(if (isCurrent()) "prewarm_ready" else "prewarm_superseded", describe(runtime))
    }
  }

  internal fun prepareText(text: String, model: LocalTtsModel, trace: AiVoiceTrace?): String =
    synchronized(runtimeLock) {
      val runtime = obtainRuntime(model, trace)
      val start = SystemClock.uptimeMillis()
      runtime.prepareText(text).also {
        trace?.mark("normalized", "chars=${it.length} normalizeMs=${SystemClock.uptimeMillis() - start}")
      }
    }

  internal fun synthesizeChunkFloats(
    chunk: String,
    voiceId: String,
    model: LocalTtsModel,
    trace: AiVoiceTrace?,
    isActive: () -> Boolean,
  ): FloatArray? {
    if (!isActive()) return null
    val trimmed = chunk.trim()
    if (trimmed.isEmpty()) return FloatArray(0)
    val cacheKey = if (trimmed.length <= MAX_CACHE_TEXT_LEN && !TurboLocalTtsBridge.isCustomVoiceId(voiceId)) {
      CacheKey(model.id, model.revision, voiceId, trimmed)
    } else null
    if (cacheKey != null) {
      val hit = synchronized(cacheLock) { shortCache[cacheKey] }
      if (hit != null) {
        trace?.mark("cache_hit", "model=${model.id} revision=${model.revision} generatedBy=${hit.backend} threads=4 samples=${hit.samples.size}")
        return hit.samples.takeIf { isActive() }
      }
    }
    return synchronized(runtimeLock) {
      if (!isActive()) return null
      try {
        var runtime = obtainRuntime(model, trace)
        fun render(): FloatArray {
          if (!isActive()) throw CancellationException("Interrupted")
          val metrics = if (trace == null) null else NeuralTtsMetrics()
          val start = SystemClock.uptimeMillis()
          trace?.mark("synthesis_begin", "${describe(runtime)} cache=${if (cacheKey == null) "off" else "miss"} qualityCheck=off")
          val samples = runBlocking { runtime.synthesize(trimmed, voiceId, metrics, isActive) }
          trace?.mark("synthesis_ready", "synthMs=${SystemClock.uptimeMillis() - start} samples=${samples.size} ${metrics?.attributes()}")
          return samples
        }
        val samples = try {
          render()
        } catch (error: OrtException) {
          if (!isActive()) return null
          if (runtime.profile.backend != LocalTtsRuntimeBackend.XNNPACK) throw error
          runtime = obtainRuntime(model, trace, "inference_${error.code}")
          render()
        }
        if (!isActive()) return null
        if (cacheKey != null && samples.isNotEmpty()) {
          synchronized(cacheLock) { shortCache[cacheKey] = Cached(samples, runtime.profile.backend) }
        }
        samples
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
    synchronized(cacheLock) {
      shortCache.clear()
    }
  }

  fun close() {
    synchronized(runtimeLock) {
      releaseRuntime()
    }
    synchronized(cacheLock) {
      shortCache.clear()
    }
  }
}
