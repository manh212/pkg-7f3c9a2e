package com.google.android.accessibility.talkback.report

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.eventprocessor.EventProcessingStats
import com.google.android.accessibility.talkback.focusmanagement.TraversalTreeCache
import com.google.android.accessibility.utils.Logger
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.output.LowLatencyAudio
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import kotlin.math.ceil
import kotlin.math.roundToLong

object LatencyMeasurementSession {
  private const val MEASUREMENT_DURATION_MS = 10_000L
  private const val MAX_CAPTURED_GESTURES = 1024
  private val mainHandler = Handler(Looper.getMainLooper())
  private val lock = Any()
  private val measurementScheduler =
    Executors.newSingleThreadScheduledExecutor { runnable ->
      Thread(runnable, "NavigationLatencyMeasurement").apply { isDaemon = true }
    }
  private var completionListener: Consumer<String>? = null
  private var pendingReport: String? = null
  private var running = false
  private var finishFuture: ScheduledFuture<*>? = null
  private var reportContext: Context? = null
  private val finishRunnable = Runnable { finishTimedMeasurement() }

  @JvmStatic
  fun reset() {
    Performance.getInstance().clearAllStatsAndRecords(Logger { _, _ -> })
    TraversalTreeCache.resetOrderCacheStats()
    EventProcessingStats.reset()
    LowLatencyAudio.players().forEach { it.resetGapStatistics() }
    val speechController = try {
      TalkBackService.getInstance()?.speechController
    } catch (_: IllegalStateException) {
      null
    }
    speechController?.failoverTts?.resetNavigationCacheStatistics()
    TalkBackService.getInstance()?.updateNavigationMotionReporting()
    LogUtils.i("LatencyTrace", "Measurement counters reset")
  }

  @JvmStatic
  fun isRunning(): Boolean = synchronized(lock) { running }

  @JvmStatic
  fun setCompletionListener(listener: Consumer<String>?) {
    val report = synchronized(lock) {
      completionListener = listener
      if (listener != null) pendingReport.also { pendingReport = null } else null
    }
    if (report != null) listener?.accept(report)
  }

  @JvmStatic
  fun startTimedMeasurement(context: Context) {
    synchronized(lock) {
      finishFuture?.cancel(false)
      finishFuture = null
      running = false
      pendingReport = null
    }
    reset()
    reportContext = context.applicationContext
    Performance.getInstance().startNavigationMeasurement()
    TalkBackService.getInstance()?.updateNavigationMotionReporting()
    TalkBackService.getInstance()?.feedbackController?.playAuditory(
      R.raw.chime_up, Performance.EVENT_ID_UNTRACKED)
    synchronized(lock) {
      running = true
      finishFuture =
        measurementScheduler.schedule(
          finishRunnable, MEASUREMENT_DURATION_MS, TimeUnit.MILLISECONDS)
    }
    LogUtils.i("LatencyTrace", "Timed navigation measurement started for 10 seconds")
  }

  private fun finishTimedMeasurement() {
    val shouldFinish = synchronized(lock) {
      if (!running) {
        false
      } else {
        finishFuture = null
        true
      }
    }
    if (!shouldFinish) return
    val samples =
      Performance.getInstance().finishNavigationMeasurement(MAX_CAPTURED_GESTURES)
    val bufferMs = activeAudioBufferMs()
    val report = buildReport(reportContext, samples, bufferMs)
    reportContext = null
    LogUtils.i(
      "LatencyTrace",
      "Timed navigation measurement finished with ${samples.size} gestures",
    )
    mainHandler.post {
      val service = TalkBackService.getInstance()
      service?.updateNavigationMotionReporting()
      service?.feedbackController?.playAuditory(
        R.raw.complete, Performance.EVENT_ID_UNTRACKED)
      val listener = synchronized(lock) {
        running = false
        if (completionListener == null) {
          pendingReport = report
          null
        } else {
          completionListener
        }
      }
      listener?.accept(report)
    }
  }

  private fun activeAudioBufferMs(): Long? {
    val snap = LowLatencyAudio.players().map { it.snapshot() }
      .firstOrNull { !it.released && it.sampleRate > 0 && it.bufferSizeInFrames > 0 } ?: return null
    return (snap.bufferSizeInFrames * 1000.0 / snap.sampleRate).roundToLong()
  }

  internal fun buildReport(
    context: Context?,
    samples: List<Performance.NavigationGestureSample>,
    audioBufferMs: Long? = null,
  ): String {
    if (context == null) return ""
    if (samples.isEmpty()) {
      return "Không ghi nhận lượt vuốt điều hướng nào trong 10 giây.\n\n" +
        "Mẹo: Sau khi bấm Đo độ trễ trong 10 giây, hãy vuốt trái/phải liên tục qua các mục trên màn hình như bình thường."
    }

    val completed = samples.filter { !it.outcome.startsWith("interrupted") && effectiveAudioOutMs(it) >= 0 }
    val interruptedCount = samples.count { it.outcome.startsWith("interrupted") }
    val statsPool = if (completed.isNotEmpty()) completed else samples

    val endToEndTotals = statsPool.mapNotNull { sample ->
      val outMs = effectiveAudioOutMs(sample)
      if (outMs < 0) null else outMs + sample.inputToCallbackMs.coerceAtLeast(0L)
    }
    val inputDelays = statsPool.mapNotNull { it.inputToCallbackMs.takeIf { v -> v >= 0 } }
    val meridianProcessing = statsPool.mapNotNull { processingMs(it) }
    val audioGeneration = statsPool.mapNotNull { audioStageMs(it) }

    val cacheKnown = samples.filter { it.pcmCacheHit >= 0 }
    val cacheHits = cacheKnown.count { it.pcmCacheHit == 1 }

    val sb = StringBuilder()
    sb.append("Đã đo ").append(samples.size).append(" lượt vuốt điều hướng trong 10 giây")
    if (interruptedCount > 0) {
      sb.append(" (").append(completed.size).append(" lượt đọc trọn, ")
        .append(interruptedCount).append(" lượt bị ngắt do vuốt nhanh sang mục tiếp)")
    }
    sb.append(".\n\n")

    if (endToEndTotals.isNotEmpty()) {
      val med = percentile(endToEndTotals, 50)
      val p90 = percentile(endToEndTotals, 90)
      val max = endToEndTotals.maxOrNull() ?: med
      val under50 = endToEndTotals.count { it <= 50L }
      val verdict = when {
        med <= 45L -> "Rất nhanh"
        med <= 75L -> "Nhanh"
        med <= 115L -> "Trung bình"
        else -> "Hơi chậm"
      }
      sb.append("Tổng thời gian phản hồi thực tế (từ lúc nhấc ngón tay → gửi tiếng tới bộ phát): ")
        .append(verdict).append("\n")
        .append("• Trung vị (50% lượt): ").append(med).append(" ms\n")
        .append("• 90% lượt nhanh hơn: ").append(p90).append(" ms (chậm nhất ").append(max).append(" ms)\n")
        .append("• Đạt ≤ 50 ms: ").append(under50).append("/").append(endToEndTotals.size).append(" lượt")
      if (audioBufferMs != null && audioBufferMs > 0) {
        sb.append("\n• Cộng bộ đệm phần cứng loa hiện tại: ~").append(audioBufferMs)
          .append(" ms (tổng ra loa khoảng ").append(med + audioBufferMs).append(" ms)")
      }
      sb.append("\n\n")
    } else {
      sb.append("Chưa ghi nhận lượt nào phát trọn âm thanh (có thể do tắt giọng đọc hoặc vuốt ngắt liên tục).\n\n")
    }

    sb.append("Phân tích từng chặng (trung vị / chậm nhất):\n")
    if (inputDelays.isNotEmpty()) {
      sb.append("1. Nhận cử chỉ từ màn hình: ")
        .append(percentile(inputDelays, 50)).append(" ms / ").append(inputDelays.maxOrNull() ?: 0).append(" ms\n")
    }
    if (meridianProcessing.isNotEmpty()) {
      sb.append("2. Meridian xử lý & dựng câu: ")
        .append(percentile(meridianProcessing, 50)).append(" ms / ").append(meridianProcessing.maxOrNull() ?: 0).append(" ms\n")
    }
    if (audioGeneration.isNotEmpty()) {
      sb.append("3. Tạo/nạp âm thanh TTS hoặc Cache: ")
        .append(percentile(audioGeneration, 50)).append(" ms / ").append(audioGeneration.maxOrNull() ?: 0).append(" ms\n")
    }
    if (cacheKnown.isNotEmpty()) {
      val pct = (cacheHits * 100.0 / cacheKnown.size).roundToLong()
      sb.append("• Trúng bộ nhớ đệm đọc trước (PCM Cache): ")
        .append(cacheHits).append("/").append(cacheKnown.size).append(" lượt (").append(pct).append("%)\n")
    }

    sb.append("\nChi tiết ").append(minOf(10, samples.size)).append(" lượt gần nhất:\n")
    samples.takeLast(10).forEachIndexed { index, sample ->
      sb.append(index + 1).append(". ").append(gestureLabel(sample.gesture)).append(" — ")
      val outMs = effectiveAudioOutMs(sample)
      val inputMs = sample.inputToCallbackMs.coerceAtLeast(0L)
      if (outMs >= 0) {
        val total = outMs + inputMs
        val parts = mutableListOf<String>()
        if (sample.inputToCallbackMs >= 0) parts.add("nhận ${sample.inputToCallbackMs} ms")
        processingMs(sample)?.let { parts.add("xử lý $it ms") }
        audioStageMs(sample)?.let { parts.add("âm thanh $it ms") }
        sb.append("Tổng ").append(total).append(" ms")
        if (parts.isNotEmpty()) sb.append(" (").append(parts.joinToString(" + ")).append(")")
        when (sample.pcmCacheHit) {
          1 -> sb.append(" [Cache]")
          0 -> sb.append(" [TTS]")
        }
        if (sample.outcome.startsWith("interrupted")) sb.append(" (ngắt sớm)")
      } else {
        sb.append(when {
          sample.outcome.startsWith("interrupted") -> "bị ngắt do vuốt tiếp"
          sample.outcome == "pending" -> "chưa kịp phát khi hết 10 giây"
          else -> "không có lời đọc"
        })
      }
      sb.append("\n")
    }
    return sb.toString().trimEnd()
  }

  private fun effectiveAudioOutMs(sample: Performance.NavigationGestureSample): Long = when {
    sample.soundHeardMs >= 0 -> sample.soundHeardMs
    sample.soundSubmittedMs >= 0 -> sample.soundSubmittedMs
    sample.audioSubmittedMs >= 0 -> sample.audioSubmittedMs
    else -> -1L
  }

  private fun processingMs(sample: Performance.NavigationGestureSample): Long? = when {
    sample.queuedMs >= 0 -> sample.queuedMs
    sample.composedMs >= 0 -> sample.composedMs
    sample.actionResultMs >= 0 -> sample.actionResultMs
    else -> null
  }

  private fun audioStageMs(sample: Performance.NavigationGestureSample): Long? {
    val end = effectiveAudioOutMs(sample)
    if (end < 0) return null
    val start = processingMs(sample) ?: 0L
    return (end - start).coerceAtLeast(0L)
  }

  internal fun percentile(values: List<Long>, p: Int): Long {
    if (values.isEmpty()) return 0L
    val sorted = values.sorted()
    val idx = ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size) - 1
    return sorted[idx]
  }

  internal fun gestureLabel(raw: String): String = when (raw) {
    "GESTURE_SWIPE_LEFT" -> "Vuốt sang trái"
    "GESTURE_SWIPE_RIGHT" -> "Vuốt sang phải"
    "GESTURE_SWIPE_UP" -> "Vuốt lên"
    "GESTURE_SWIPE_DOWN" -> "Vuốt xuống"
    "GESTURE_SWIPE_LEFT_AND_RIGHT" -> "Vuốt trái rồi phải"
    "GESTURE_SWIPE_RIGHT_AND_LEFT" -> "Vuốt phải rồi trái"
    "GESTURE_SWIPE_UP_AND_DOWN" -> "Vuốt lên rồi xuống"
    "GESTURE_SWIPE_DOWN_AND_UP" -> "Vuốt xuống rồi lên"
    "GESTURE_DOUBLE_TAP" -> "Nhấn đúp"
    else -> raw.removePrefix("GESTURE_").lowercase().replace('_', ' ')
  }
}
