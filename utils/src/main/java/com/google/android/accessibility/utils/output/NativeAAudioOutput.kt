/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.utils.output

import android.media.AudioTrack
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * JNI wrapper around the native C++ AAudio MMAP low-latency output stream (`libmeridian_aaudio.so`).
 *
 * When the native library is unavailable (e.g., JVM unit tests) or the device HAL does not grant
 * `AAUDIO_PERFORMANCE_MODE_LOW_LATENCY`, [open] returns `null` so [LowLatencyAudio] transparently
 * falls back to its `AudioTrack` backend.
 */
internal class NativeAAudioOutput private constructor(@Volatile private var handle: Long) {
  private val closeLock = Any()

  val sampleRate: Int = nativeGetSampleRate(handle)
  val framesPerBurst: Int = nativeGetFramesPerBurst(handle)
  val isMMapUsed: Boolean = nativeIsMMapUsed(handle)
  val deviceId: Int = nativeGetDeviceId(handle)

  val bufferSizeInFrames: Int
    get() = synchronized(closeLock) { if (handle != 0L) nativeGetBufferSizeInFrames(handle) else -1 }

  val bufferCapacityInFrames: Int
    get() =
      synchronized(closeLock) { if (handle != 0L) nativeGetBufferCapacityInFrames(handle) else -1 }

  val xRunCount: Int
    get() = synchronized(closeLock) { if (handle != 0L) nativeGetXRunCount(handle) else 0 }

  val playState: Int
    get() =
      synchronized(closeLock) {
        if (handle != 0L && nativeIsPlaying(handle)) AudioTrack.PLAYSTATE_PLAYING
        else AudioTrack.PLAYSTATE_PAUSED
      }

  fun start(): Boolean = synchronized(closeLock) { handle != 0L && nativeStart(handle) }

  /** Writes [numFrames] stereo float frames; returns true if all frames were accepted. */
  fun write(samples: FloatArray, numFrames: Int): Boolean {
    val current = handle
    if (current == 0L) return false
    val written = nativeWrite(current, samples, numFrames, WRITE_TIMEOUT_NANOS)
    if (written != numFrames) {
      LogUtils.d(TAG, "AAudio write result=%d frames=%d device=%d", written, numFrames, deviceId)
    }
    return written == numFrames
  }

  fun setBufferSizeInFrames(frames: Int): Int =
    synchronized(closeLock) {
      if (handle != 0L) nativeSetBufferSizeInFrames(handle, frames) else -1
    }

  fun beginCallbackIdle(): Boolean {
    val current = handle
    return current != 0L && nativeBeginCallbackIdle(current)
  }

  fun getHardwareDelayNanos(queuedFrames: LongArray): Long {
    val current = handle
    return if (current != 0L) nativeGetHardwareDelayNanos(current, queuedFrames) else -1L
  }

  fun pauseAndFlush() {
    synchronized(closeLock) {
      if (handle != 0L) nativePauseAndFlush(handle)
    }
  }

  /** Unblocks any in-flight blocking [write] so the audio thread can remake or exit. */
  fun requestStop() {
    val current = handle
    if (current != 0L) nativeStop(current)
  }

  fun close() {
    val toClose: Long
    synchronized(closeLock) {
      toClose = handle
      handle = 0L
    }
    if (toClose != 0L) {
      nativeClose(toClose)
    }
  }

  companion object {
    private const val TAG = "NativeAAudioOutput"
    private const val WRITE_TIMEOUT_NANOS = 1_000_000_000L

    /** Sentinel indicating calibration determined AudioTrack should be used instead of AAudio. */
    const val PROFILE_USE_AUDIOTRACK = -1

    /** Sentinel indicating no cached profile yet (try default fallback order). */
    const val PROFILE_UNSET = 0

    @Volatile var lastOpenStatus: String = "unattempted"
      private set

    @Volatile var lastProbeSummary: String = "not_probed"
      private set

    val isAvailable: Boolean by lazy {
      try {
        System.loadLibrary("meridian_aaudio")
        true
      } catch (e: UnsatisfiedLinkError) {
        lastOpenStatus = "lib_load_failed: ${e.message ?: "UnsatisfiedLinkError"}"
        LogUtils.d(TAG, "libmeridian_aaudio not available; using AudioTrack: %s", e.message)
        false
      } catch (e: SecurityException) {
        lastOpenStatus = "lib_security_error: ${e.message ?: "SecurityException"}"
        LogUtils.w(TAG, "Cannot load libmeridian_aaudio: %s", e.message)
        false
      }
    }

    /**
     * Probes all candidate AAudio configurations (blocking/callback × shared/exclusive × f32/i16)
     * and returns the winning profile ID (> 0), or [PROFILE_USE_AUDIOTRACK] if none granted
     * low-latency.
     */
    fun probeBestProfile(
      sampleRate: Int,
      androidUsage: Int,
      deviceId: Int = 0,
      initialBursts: Int = 2,
    ): Int {
      if (!isAvailable) {
        lastProbeSummary = "lib_unavailable"
        return PROFILE_USE_AUDIOTRACK
      }
      val best = nativeProbeBestProfile(sampleRate, androidUsage, deviceId, initialBursts)
      lastProbeSummary =
        try {
          nativeGetLastProbeSummary()
        } catch (_: UnsatisfiedLinkError) {
          if (best > 0) "best=p$best" else "best=AudioTrack"
        }
      return if (best > 0) best else PROFILE_USE_AUDIOTRACK
    }

    enum class SpeedTier(val code: Int) {
      VERY_FAST(4),
      FAST(3),
      MODERATE(2),
      SLIGHTLY_SLOW(1),
      SLOW(0),
    }

    data class ProbedProfile(
      val profileId: Int,
      val speedTier: SpeedTier,
      val score: Long,
      val available: Boolean,
    )

    private val PROBE_ENTRY_REGEX = Regex("p(\\d+)=([^;\\]]+)")
    private val MMAP_REGEX = Regex("mmap=(\\d+)")
    private val BURST_REGEX = Regex("burst=(\\d+)")
    private val BUF_REGEX = Regex("buf=(\\d+)")
    private val SHARE_REGEX = Regex("share=(\\w+)")
    private val CB_REGEX = Regex("cb=(\\d+)")
    private val FMT_REGEX = Regex("fmt=(\\w+)")

    /**
     * Parses the native probe summary (`probe=[p1=...; p5=OK(...); ...]`) into accurately rated
     * speed tiers based on actual measured MMAP, burst size, and buffer size rather than profile
     * number order.
     */
    fun parseProbeSummary(summary: String): List<ProbedProfile> {
      if (summary.isBlank()) return emptyList()
      val bracketStart = summary.indexOf("probe=[")
      val section = if (bracketStart >= 0) summary.substring(bracketStart + 7) else summary
      val results = ArrayList<ProbedProfile>()
      for (match in PROBE_ENTRY_REGEX.findAll(section)) {
        val id = match.groupValues[1].toIntOrNull() ?: continue
        val detail = match.groupValues[2].trim()
        if (detail.startsWith("OK(")) {
          val mmap = MMAP_REGEX.find(detail)?.groupValues?.get(1)?.toIntOrNull() == 1
          val burst = BURST_REGEX.find(detail)?.groupValues?.get(1)?.toIntOrNull() ?: 512
          val buf = BUF_REGEX.find(detail)?.groupValues?.get(1)?.toIntOrNull() ?: (burst * 2)
          val shared = SHARE_REGEX.find(detail)?.groupValues?.get(1) == "shared"
          val cb = CB_REGEX.find(detail)?.groupValues?.get(1)?.toIntOrNull() == 1
          val fmt = FMT_REGEX.find(detail)?.groupValues?.get(1) ?: ""
          var score = 0L
          if (mmap) score += 1_000_000L
          score -= burst.toLong() * 100L
          score -= buf.toLong() * 10L
          if (shared) score += 50L
          if (!cb) score += 20L
          if (fmt == "f32") score += 10L else if (fmt == "i32") score += 5L
          val tier =
            when {
              mmap -> SpeedTier.VERY_FAST
              burst <= 256 && buf <= 512 -> SpeedTier.FAST
              burst <= 512 && buf <= 1024 -> SpeedTier.MODERATE
              else -> SpeedTier.SLIGHTLY_SLOW
            }
          results.add(ProbedProfile(profileId = id, speedTier = tier, score = score, available = true))
        }
      }
      return results.sortedWith(compareByDescending<ProbedProfile> { it.score }.thenBy { it.profileId })
    }

    fun open(
      sampleRate: Int,
      androidUsage: Int,
      deviceId: Int = 0,
      initialBursts: Int = 2,
      preferredProfileId: Int = PROFILE_UNSET,
      strictProfile: Boolean = false,
    ): NativeAAudioOutput? {
      if (!isAvailable) return null
      val handle =
        nativeOpen(sampleRate, androidUsage, deviceId, initialBursts, preferredProfileId, strictProfile)
      lastOpenStatus =
        try {
          nativeGetLastOpenStatus()
        } catch (_: UnsatisfiedLinkError) {
          if (handle != 0L) "ok" else "open_failed"
        }
      if (handle == 0L) return null
      return NativeAAudioOutput(handle)
    }

    @JvmStatic
    private external fun nativeProbeBestProfile(
      sampleRate: Int,
      androidUsage: Int,
      deviceId: Int,
      initialBursts: Int,
    ): Int

    @JvmStatic
    private external fun nativeOpen(
      sampleRate: Int,
      androidUsage: Int,
      deviceId: Int,
      initialBursts: Int,
      preferredProfileId: Int,
      strictProfile: Boolean,
    ): Long

    @JvmStatic private external fun nativeGetLastOpenStatus(): String

    @JvmStatic private external fun nativeGetLastProbeSummary(): String

    @JvmStatic private external fun nativeStart(handle: Long): Boolean

    @JvmStatic
    private external fun nativeWrite(
      handle: Long,
      samples: FloatArray,
      numFrames: Int,
      timeoutNanos: Long,
    ): Int

    @JvmStatic private external fun nativePauseAndFlush(handle: Long)

    @JvmStatic private external fun nativeStop(handle: Long)

    @JvmStatic private external fun nativeClose(handle: Long)

    @JvmStatic private external fun nativeGetSampleRate(handle: Long): Int

    @JvmStatic private external fun nativeGetFramesPerBurst(handle: Long): Int

    @JvmStatic private external fun nativeGetBufferSizeInFrames(handle: Long): Int

    @JvmStatic private external fun nativeGetBufferCapacityInFrames(handle: Long): Int

    @JvmStatic
    private external fun nativeSetBufferSizeInFrames(handle: Long, requestedFrames: Int): Int

    @JvmStatic private external fun nativeGetXRunCount(handle: Long): Int

    @JvmStatic private external fun nativeGetDeviceId(handle: Long): Int

    @JvmStatic private external fun nativeIsPlaying(handle: Long): Boolean

    @JvmStatic private external fun nativeIsMMapUsed(handle: Long): Boolean

    @JvmStatic private external fun nativeBeginCallbackIdle(handle: Long): Boolean

    @JvmStatic private external fun nativeGetHardwareDelayNanos(handle: Long, queuedFrames: LongArray): Long
  }
}
