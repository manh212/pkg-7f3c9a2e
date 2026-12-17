package com.google.android.accessibility.talkback.aitts

import android.content.Context
import com.google.android.accessibility.utils.output.InternalAiTts
import com.google.android.libraries.accessibility.utils.log.LogUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
import kotlin.math.roundToInt

/**
 * Manages the active neural TTS runtime and synthesizes normalized Vietnamese chunks into 48 kHz
 * 16-bit mono PCM while preserving all per-model runtime optimizations.
 */
class AiTtsSynthesizer(private val context: Context) {
  companion object {
    private const val TAG = "AiTtsSynthesizer"
    const val SAMPLE_RATE = TurboLocalTtsBridge.SAMPLE_RATE // 48_000 Hz
    private const val MAX_CACHE_ENTRIES = 24
    private const val MAX_CACHE_TEXT_LEN = 40
  }

  private val runtimeLock = Any()
  private var activeRuntime: TurboLocalTtsBridge.RuntimeHandle? = null

  private val cacheLock = Any()
  private val shortCache = object : LinkedHashMap<String, FloatArray>(MAX_CACHE_ENTRIES + 1, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean =
      size > MAX_CACHE_ENTRIES
  }

  /** Prewarms the runtime for the currently active quality tier (or best available tier). */
  fun ensureLoaded(quality: Int = InternalAiTts.getGlobalQuality(context)): Boolean {
    val modelId = AiVoiceModels.resolveInstalledModelId(context, quality) ?: return false
    return runCatching {
      obtainRuntime(modelId)
      true
    }.onFailure {
      LogUtils.e(TAG, it, "Failed to prewarm AI TTS runtime for $modelId")
    }.getOrDefault(false)
  }

  private fun obtainRuntime(modelId: String): TurboLocalTtsBridge.RuntimeHandle {
    synchronized(runtimeLock) {
      val current = activeRuntime
      val activeMeta = TurboLocalTtsBridge.activeModel(context, modelId)
      if (current != null &&
        current.modelId == modelId &&
        (activeMeta == null || current.revision == activeMeta.revision)
      ) {
        return current
      }
      runCatching { current?.close() }
      activeRuntime = null
      val created = TurboLocalTtsBridge.openRuntime(context, modelId)
      activeRuntime = created
      return created
    }
  }

  fun prepareText(text: String, quality: Int): String {
    val modelId = AiVoiceModels.resolveInstalledModelId(context, quality) ?: return text.trim()
    return synchronized(runtimeLock) {
      runCatching { obtainRuntime(modelId).prepareText(text) }.getOrDefault(text.trim())
    }
  }

  /**
   * Synthesizes a single prepared chunk into 48 kHz float samples in `[-1f, 1f]`.
   * Returns `null` if cancelled via [isActive] or if no model is installed.
   */
  fun synthesizeChunkFloats(
    chunk: String,
    voiceId: String,
    quality: Int,
    isActive: () -> Boolean,
  ): FloatArray? {
    if (!isActive()) return null
    val trimmed = chunk.trim()
    if (trimmed.isEmpty()) return FloatArray(0)
    val modelId = AiVoiceModels.resolveInstalledModelId(context, quality) ?: return null
    val cacheKey = if (trimmed.length <= MAX_CACHE_TEXT_LEN && !TurboLocalTtsBridge.isCustomVoiceId(voiceId)) {
      "$modelId|$voiceId|$trimmed"
    } else null
    if (cacheKey != null) {
      synchronized(cacheLock) {
        shortCache[cacheKey]?.let { return it }
      }
    }
    // Run synthesis inside a cancellable Job polled against isActive()
    var result: FloatArray? = null
    synchronized(runtimeLock) {
      if (!isActive()) return null
      val job = Job()
      val watcher = Thread({
        while (job.isActive) {
          if (!isActive()) {
            job.cancel(CancellationException("Interrupted"))
            break
          }
          try {
            Thread.sleep(20L)
          } catch (_: InterruptedException) {
            break
          }
        }
      }, "ai-tts-cancel-watch").apply { isDaemon = true }
      watcher.start()
      try {
        val runtime = obtainRuntime(modelId)
        result = runBlocking(job) {
          runtime.prepareVoice(voiceId)
          runtime.synthesize(trimmed, voiceId)
        }
      } catch (_: CancellationException) {
        return null
      } catch (oom: OutOfMemoryError) {
        LogUtils.e(TAG, oom, "Out of memory during AI TTS synthesis; releasing runtime")
        runCatching { activeRuntime?.close() }
        activeRuntime = null
        synchronized(cacheLock) { shortCache.clear() }
        return null
      } finally {
        job.cancel()
      }
    }
    val samples = result ?: return null
    if (cacheKey != null && samples.isNotEmpty()) {
      synchronized(cacheLock) {
        shortCache[cacheKey] = samples
      }
    }
    return samples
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
      runCatching { activeRuntime?.close() }
      activeRuntime = null
    }
    synchronized(cacheLock) {
      shortCache.clear()
    }
  }
}
