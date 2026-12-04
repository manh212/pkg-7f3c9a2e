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
    } catch (notReady: IllegalStateException) {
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
    synchronized(lock) {
      running = true
      finishFuture =
        measurementScheduler.schedule(
          finishRunnable, MEASUREMENT_DURATION_MS, TimeUnit.MILLISECONDS)
    }
    LogUtils.i(
      "LatencyTrace",
      "Timed navigation measurement started for 10 seconds",
    )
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
    val report =
      try {
        val samples =
          Performance.getInstance().finishNavigationMeasurement(MAX_CAPTURED_GESTURES)
        LogUtils.i(
          "LatencyTrace",
          "Timed navigation measurement finished with ${samples.size} gestures",
        )
        buildReport(reportContext, samples)
      } catch (t: Throwable) {
        LogUtils.e("LatencyTrace", t, "Timed navigation measurement failed")
        ""
      } finally {
        reportContext = null
      }
    mainHandler.post {
      TalkBackService.getInstance()?.updateNavigationMotionReporting()
      val listener = synchronized(lock) {
        running = false
        if (completionListener == null) {
          if (report.isNotEmpty()) pendingReport = report
          null
        } else {
          completionListener
        }
      }
      listener?.accept(report)
    }
  }

  private fun endToEndMs(sample: Performance.NavigationGestureSample): Long {
    val audioMs =
      when {
        sample.soundHeardMs >= 0 -> sample.soundHeardMs
        sample.soundSubmittedMs >= 0 -> sample.soundSubmittedMs
        sample.audioSubmittedMs >= 0 -> sample.audioSubmittedMs
        sample.ttsStartMs >= 0 -> sample.ttsStartMs
        else -> return -1L
      }
    return if (sample.inputToCallbackMs >= 0) sample.inputToCallbackMs + audioMs else audioMs
  }

  internal fun buildReport(
    context: Context?,
    samples: List<Performance.NavigationGestureSample>,
  ): String {
    if (context == null) {
      return ""
    }
    if (samples.isEmpty()) {
      return context.getString(R.string.message_latency_report_no_gestures)
    }

    val totals = samples.mapNotNull { endToEndMs(it).takeIf { value -> value >= 0 } }
    val recentSamples = samples.takeLast(10)
    val report = StringBuilder()
    report.append(context.getString(R.string.message_latency_report_count, samples.size))
    report.append("\n\n")
    if (totals.isEmpty()) {
      report.append(context.getString(R.string.message_latency_report_no_heard_sound))
    } else {
      report.append(
        context.getString(
          R.string.message_latency_report_total_summary,
          average(totals),
          totals.minOrNull() ?: 0,
          totals.maxOrNull() ?: 0,
          totals.count { it <= 50 },
          totals.size,
        )
      )
    }
    report.append("\n\n")
    report.append(context.getString(R.string.message_latency_report_recent))
    report.append("\n")
    recentSamples.forEachIndexed { index, sample ->
      val totalMs = endToEndMs(sample)
      val detail =
        if (totalMs >= 0) {
          if (sample.outcome.startsWith("interrupted")) {
            context.getString(R.string.message_latency_report_row_total_interrupted, totalMs)
          } else {
            context.getString(R.string.message_latency_report_row_total, totalMs)
          }
        } else {
          outcomeText(context, sample.outcome)
        }
      report.append(
        context.getString(
          R.string.message_latency_report_row,
          index + 1,
          sample.gesture,
          detail,
        )
      )
      report.append("\n")
    }
    return report.toString().trimEnd()
  }

  private fun outcomeText(context: Context, outcome: String): String =
    when (outcome) {
      "pending" -> context.getString(R.string.message_latency_report_row_pending)
      "interrupted_before_audio", "interrupted_after_audio" ->
        context.getString(R.string.message_latency_report_row_interrupted)
      else -> context.getString(R.string.message_latency_report_row_no_sound)
    }

  private fun average(values: List<Long>): Long = values.sum() / values.size
}
