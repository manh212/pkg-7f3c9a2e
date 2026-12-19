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

package com.google.android.accessibility.talkback.report

import android.content.Context
import com.google.android.accessibility.talkback.livescreencontrol.LiveControlTrace
import com.google.android.accessibility.talkback.livescreencontrol.LiveSessionStats
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlExecutor
import com.oai.geminilivetranslate.video.SentScreenFrame
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.eventprocessor.ProcessorEventQueue
import com.google.android.accessibility.utils.LatencyExperiments
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiagnosticsExportTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val performance = Performance.getInstance()

  @Before
  fun setUp() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.STALL_CAPTURE, false)
    performance.clearAllStats()
    performance.setComputeStatsEnabled(false)
  }

  @After
  fun tearDown() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.STALL_CAPTURE, false)
    performance.setComputeStatsEnabled(false)
    performance.clearAllStats()
    SharedPreferencesUtils.getSharedPreferences(context)
      .edit()
      .remove(context.getString(R.string.pref_disable_latency_extras_key))
      .remove(context.getString(R.string.pref_disable_latency_pinned_key))
      .remove("pref_prepare_adjacent_speech")
      .remove("pref_prepare_second_ahead_speech")
      .remove("pref_event_processing_level")
      .remove("pref_order_cache")
      .remove("pref_split_control_speech")
      .commit()
    ProcessorEventQueue.setProcessingLevel("medium")
    LiveControlTrace.clear()
    LogUtils.setEnabled(false)
    LogUtils.flushLogFile()
    LogUtils.clearLogFiles()
    LogUtils.setLogFile(null)
  }

  @Test
  fun statsSection_collectionOff_carriesOnlyTheStatusLine() {
    val section = DiagnosticsExport.buildPerformanceStatsSection()

    assertTrue(section.startsWith("== Performance statistics ==\n"))
    assertTrue(section.contains("Performance statistics collection: off\n"))
    assertFalse(section.contains("displayLabelToStats()"))
    assertFalse(section.contains("displayAllEventStats()"))
  }

  @Test
  fun statsSection_collectionOn_carriesTheStatistics() {
    performance.setComputeStatsEnabled(true)
    performance.allEventStats.increment(42)

    val section = DiagnosticsExport.buildPerformanceStatsSection()

    assertTrue(section.contains("Performance statistics collection: on\n"))
    assertTrue(section.contains("displayLabelToStats()"))
    assertTrue(section.contains("displayStatToLabelCompare()"))
    assertTrue(section.contains("displayAllEventStats()"))
    assertTrue(section.contains("count=1"))
  }

  @Test
  fun build_statsSectionSitsAfterLastCrashAndBeforeRecentLog() {
    // Both diagnostics actions — export to Downloads and copy — build this one text, so the
    // section lands in both.
    val text = DiagnosticsExport.build(context)

    val crashIndex = text.indexOf("== Last crash ==")
    val statsIndex = text.indexOf("== Performance statistics ==")
    val logIndex = text.indexOf("== Recent log of the Meridian process ==")
    assertTrue(crashIndex >= 0)
    assertTrue(statsIndex > crashIndex)
    assertTrue(logIndex > statsIndex)
  }

  @Test
  fun snapshot_reportsBrailleKeyboardState() {
    val snapshot = DiagnosticsExport.buildSnapshotSections(context)
    assertTrue(snapshot.contains("== Braille keyboard visibility ==\n"))
    assertTrue(snapshot.contains("Keyboard module installed: false"))
    assertTrue(snapshot.contains("Selected as Android keyboard: "))
    assertTrue(snapshot.contains("Keyboard service running: "))
    assertTrue(snapshot.contains("Manually dismissed: "))
    assertTrue(snapshot.contains("Input connection available: "))
    assertTrue(snapshot.contains("Manual show pending: "))
    assertTrue(snapshot.contains("Last user show: "))
  }

  @Test
  fun snapshot_identifiesDirectSilentTypingInsteadOfUnknown() {
    val key = context.getString(R.string.pref_typing_confirmation_key)
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val original = prefs.getString(key, null)
    try {
      prefs.edit().putString(key, "6").commit()
      val snapshot = DiagnosticsExport.buildSnapshotSections(context)
      assertTrue(snapshot.contains("Typing method: 6 (direct silent typing)"))
    } finally {
      val editor = prefs.edit()
      if (original == null) editor.remove(key) else editor.putString(key, original)
      editor.commit()
    }
  }

  @Test
  fun snapshot_exposesLatencyControlsAsReadableValues() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs
      .edit()
      .putBoolean(context.getString(R.string.pref_disable_latency_extras_key), false)
      .putBoolean("pref_prepare_adjacent_speech", true)
      .putBoolean("pref_prepare_second_ahead_speech", true)
      .putString("pref_event_processing_level", "high")
      .commit()
    ProcessorEventQueue.setProcessingLevel("high")

    val snapshot = DiagnosticsExport.buildSnapshotSections(context)

    assertTrue(snapshot.contains("== Latency controls ==\n"))
    assertTrue(snapshot.contains("Speech preparation for adjacent item: true\n"))
    assertTrue(snapshot.contains("Speech preparation for second-ahead item: true\n"))
    assertTrue(snapshot.contains("Speech preparation enabled by settings: true\n"))
    assertTrue(snapshot.contains("Event processing level selected: high\n"))
    assertTrue(snapshot.contains("Event processing level effective: high\n"))
    ProcessorEventQueue.setProcessingLevel("medium")
  }

  @Test
  fun snapshot_defaultsToExtrasOnAndPinnedOptimizationsOn() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs
      .edit()
      .remove(context.getString(R.string.pref_disable_latency_extras_key))
      .remove(context.getString(R.string.pref_disable_latency_pinned_key))
      .commit()

    val snapshot = DiagnosticsExport.buildSnapshotSections(context)

    assertTrue(snapshot.contains("Latency extras disabled: false\n"))
    assertTrue(snapshot.contains("Pinned latency optimizations: true\n"))
    assertTrue(snapshot.contains("Order cache selected: true\n"))
    assertTrue(snapshot.contains("Split control speech selected: false\n"))
  }

  @Test
  fun liveControlTraceIsInBothExportsAndOmitsUntrustedData() {
    LiveControlTrace.clear()
    LogUtils.setEnabled(false)
    LiveControlTrace.received("tap_screen")
    LogUtils.setEnabled(true)
    assertTrue(LiveControlTrace.snapshot().isEmpty())
    val stats = LiveSessionStats()
    stats.output()
    stats.summary("response_end")
    LiveControlTrace.received("never_export_me")
    val number = LiveControlTrace.received("swipe_screen")
    for (text in listOf(exportText(), DiagnosticsExport.build(context))) {
      assertTrue(text.contains("== Live screen control =="))
      assertTrue(text.contains("response_end tools=0"))
      assertTrue(text.contains("call=$number received tool=swipe_screen"))
      assertTrue(text.contains("received tool=unknown"))
      assertFalse(text.contains("never_export_me"))
    }
    LiveControlTrace.clear()
    assertTrue(LiveControlTrace.snapshot().isEmpty())
  }

  @Test
  fun executorProcessesMultipleCallsWithoutSpeechAndRejectsUnavailableInputs() {
    LogUtils.setEnabled(true)
    val remaining = CountDownLatch(2)
    var blocked: String? = null
    val frame = SentScreenFrame(1, 1, 0, intArrayOf(0))
    val executor = LiveScreenControlExecutor({ blocked }, { 1L }, { frame })
    try {
      for (n in 1L..2L) {
        executor.executeToolCallAsync(n, "private-id-$n", "tap_screen", JSONObject()) {
          if (it.optString("message") == "invalid_arguments") remaining.countDown()
        }
      }
      assertTrue(remaining.await(5, TimeUnit.SECONDS))
      blocked = "audio_unavailable"
      var reason = ""
      executor.executeToolCallAsync(3L, "private-id-3", "type_text",
        JSONObject().put("text", "never_export_me")) { reason = it.optString("message") }
      assertTrue(reason == blocked)
      val trace = LiveControlTrace.snapshot()
      assertTrue(trace.contains("rejected reason=audio_unavailable"))
      assertFalse(trace.contains("never_export_me"))
      assertFalse(trace.contains("private-id"))
    } finally {
      executor.close()
    }
  }

  private fun exportText(): String {
    val output = java.io.ByteArrayOutputStream()
    DiagnosticsExport.writeExport(context, output)
    return output.toString("UTF-8")
  }

  @Test
  fun streamKeepsRecentWholeLinesInOrderAndOnlyMasksCredentials() {
    val old = java.io.File.createTempFile("old", ".txt", context.cacheDir)
    val current = java.io.File.createTempFile("now", ".txt", context.cacheDir)
    try {
      old.writeText("earlier: expired-pass-765\nGiọng nói, Giọng nam\n")
      current.writeText("Password: false; Checked: true;\npref_last_password = expired-pass-765 (String)\n" +
        "password=\"private value\" action=swipe\napi_key=secret123&mode=low\ncuối\n")
      val bytes = java.io.ByteArrayOutputStream()
      DiagnosticStream(listOf(old, current)).use { it.write(bytes, 1024, "header\n", null) }
      val text = bytes.toString("UTF-8")
      assertFalse(text.contains("expired-pass-765"))
      assertFalse(text.contains("private value"))
      assertFalse(text.contains("secret123"))
      assertTrue(text.contains("action=swipe"))
      assertTrue(text.contains("Password: false; Checked: true;"))
      assertTrue(text.contains("earlier: [redacted]\nGiọng nói, Giọng nam\n"))
      assertTrue(text.endsWith("&mode=low\ncuối\n"))
    } finally {
      old.delete()
      current.delete()
    }
  }

  @Test
  fun largeExportKeepsNewestUtf8LinesWithinByteBudget() {
    val source = java.io.File.createTempFile("large", ".txt", context.cacheDir)
    val target = java.io.File.createTempFile("out", ".txt", context.cacheDir)
    try {
      val line = "chữ ".repeat(400) + "\n"
      source.bufferedWriter().use { writer ->
        writer.write("discard oldest\n")
        repeat(10000) { writer.write(line) }
        writer.write("cuối\n")
      }
      val limit = DiagnosticsExport.EXPORT_BYTES
      target.outputStream().use { out ->
        DiagnosticStream(listOf(source)).use { it.write(out, limit, "header\n", null) }
      }
      assertTrue(target.length() <= limit && target.length() > limit - 4096)
      target.bufferedReader().use {
        assertTrue(it.readLine() == "header")
        assertTrue(it.readLine() == line.removeSuffix("\n"))
        assertTrue(it.lineSequence().last() == "cuối")
      }
    } finally {
      source.delete()
      target.delete()
    }
  }

  @Test
  fun buildForExport_includesTheLastQueuedDebugLogLine() {
    assertQueuedLogIsIncluded(export = true)
  }

  @Test
  fun buildForCopy_includesTheLastQueuedDebugLogLine() {
    assertQueuedLogIsIncluded(export = false)
  }

  private fun assertQueuedLogIsIncluded(export: Boolean) {
    LogUtils.setLogFile(LogUtils.defaultLogFile(context))
    LogUtils.clearLogFiles()
    LogUtils.setEnabled(true)
    repeat(300) { LogUtils.d("Performance", "Prepared speech navigation moves: %d", it) }

    val text =
      if (export) exportText() else DiagnosticsExport.build(context)

    assertTrue(text.contains("D/Performance: Prepared speech navigation moves: 0"))
    assertTrue(text.contains("D/Performance: Prepared speech navigation moves: 299"))
    assertTrue(
      text.indexOf("D/Performance: Prepared speech navigation moves: 0") < text.indexOf("D/Performance: Prepared speech navigation moves: 299")
    )
  }
  @Test
  fun capturedStallsAreExportedWithoutStatisticsOrGestureTrace() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.STALL_CAPTURE, true)
    performance.onMainThreadStall(80, "captured-test-stack")

    val section = DiagnosticsExport.buildPerformanceStatsSection()

    assertTrue(section.contains("== Captured main-thread stalls =="))
    assertTrue(section.contains("blocked_ms=80 captured-test-stack"))
  }

  @Test
  fun exportedLogsAndCrashesAreCompletelyUnredacted() {
    val rawLog =
      "12-17 12:26:01.002 [main] I/talkback: FailoverTextToSpeech: Speak: full-spoken-text\n" +
        "java.lang.IllegalStateException: detailed failure cause\n" +
        "\tat com.example.Engine.run(Engine.kt:42)\n" +
        "12-17 12:26:01.005 [main] V/talkback: GestureController: label action: [NEXT]\n" +
        "12-17 12:26:01.007 [worker] E/talkback: AiVoice: model failed to load"

    val exportedLog = DiagnosticsExport.redactRecentLog(rawLog)
    assertTrue(exportedLog == rawLog)
    assertTrue(exportedLog.contains("Speak: full-spoken-text"))
    assertTrue(exportedLog.contains("detailed failure cause"))
    assertTrue(exportedLog.contains("Engine.kt:42"))
    assertTrue(exportedLog.contains("model failed to load"))

    val rawCrash =
      "java.lang.RuntimeException: disk full at /data/model.onnx\n" +
        "  at example.Main.run(Main.java:4)\n" +
        "Caused by: java.lang.IllegalArgumentException: bad tensor shape"
    val exportedCrash = DiagnosticsExport.redactCrash(rawCrash)
    assertTrue(exportedCrash == rawCrash)
    assertTrue(exportedCrash.contains("disk full at /data/model.onnx"))
    assertTrue(exportedCrash.contains("bad tensor shape"))
  }

  @Test
  fun debugLogOn_recordsAllLevelsWithoutLightLoggingSuppression() {
    val previousLight = LatencyExperiments.Feature.LIGHT_LOGGING.enabled()
    try {
      org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
      LatencyExperiments.setEnabled(LatencyExperiments.Feature.LIGHT_LOGGING, true)
      LogUtils.setLogFile(LogUtils.defaultLogFile(context))
      LogUtils.clearLogFiles()
      LogUtils.setEnabled(true)

      LogUtils.v("FeedbackFragmentsIterator", "Full verbose line must be kept")
      LogUtils.d("LowLatencyAudio", "AAudio ran short, now 768 frames (episodes=1)")
      LogUtils.e("AiVoice", "Critical synth error")

      val text = DiagnosticsExport.build(context)
      assertTrue(text.contains("Full verbose line must be kept"))
      assertTrue(text.contains("AAudio ran short, now 768 frames (episodes=1)"))
      assertTrue(text.contains("Critical synth error"))
      assertTrue(text.contains("== Errors & warnings summary =="))
    } finally {
      LatencyExperiments.setEnabled(LatencyExperiments.Feature.LIGHT_LOGGING, previousLight)
    }
  }

  @Test
  fun debugLogOff_recordsOnlyCriticalErrors() {
    LogUtils.setLogFile(LogUtils.defaultLogFile(context))
    LogUtils.clearLogFiles()
    LogUtils.setEnabled(false)

    LogUtils.v("TestTag", "verbose-should-skip")
    LogUtils.d("TestTag", "debug-should-skip")
    LogUtils.i("TestTag", "info-should-skip")
    LogUtils.w("TestTag", "warn-should-skip")
    LogUtils.e("TestTag", "error-must-be-recorded")
    LogUtils.wtf("TestTag", "assert-must-be-recorded")

    val text = DiagnosticsExport.build(context)
    assertFalse(text.contains("verbose-should-skip"))
    assertFalse(text.contains("debug-should-skip"))
    assertFalse(text.contains("info-should-skip"))
    assertFalse(text.contains("warn-should-skip"))
    assertTrue(text.contains("error-must-be-recorded"))
    assertTrue(text.contains("assert-must-be-recorded"))
  }

  @Test
  fun exportedPreferences_arePlainHumanReadableValues() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().putString("pref_event_processing_level", "high").commit()

    val text = DiagnosticsExport.build(context)
    assertTrue(text.contains("pref_event_processing_level = high (String)"))
  }

  @Test
  fun errorSummarySection_extractsErrorsWarningsAndStackTraces() {
    val sampleLog =
      listOf(
        "12-17 15:00:01.000 [main] I/talkback: Normal info line",
        "12-17 15:00:02.000 [audio-1] W/talkback: LowLatencyAudio: minor underrun",
        "12-17 15:00:03.000 [tts-1] E/talkback: AiVoice: failed to synthesize",
        "java.io.IOException: missing weights",
        "\tat com.example.AiVoice.speak(AiVoice.kt:99)",
        "12-17 15:00:04.000 [main] D/talkback: Debug after error",
      ).joinToString("\n")

    val summary = DiagnosticsExport.buildErrorSummarySection(null, sampleLog, null)
    assertTrue(summary.contains("Errors (E/A/F): 1 | Warnings (W): 1"))
    assertTrue(summary.contains("failed to synthesize"))
    assertTrue(summary.contains("java.io.IOException: missing weights"))
    assertTrue(summary.contains("AiVoice.kt:99"))
    assertTrue(summary.contains("minor underrun"))
    assertFalse(summary.contains("Normal info line"))
    assertFalse(summary.contains("Debug after error"))
  }

  @Test
  fun apiCredentialsAreRedactedInLiveLogAndPreferencesButNotChangedOnDisk() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val keyName = "pref_ai_custom_api_key"
    val fakeKey = "diagnostic-fixture/with+symbols.7"
    prefs.edit().putString(keyName, fakeKey).commit()
    try {
      DiagnosticCredentialPrefs.install(context)
      LogUtils.setLogFile(LogUtils.defaultLogFile(context))
      LogUtils.clearLogFiles()
      LogUtils.setEnabled(true)
      LogUtils.e("DiagnosticTest", "First event")
      LogUtils.e("DiagnosticTest", "request rejected (%s)", fakeKey)
      LogUtils.e("DiagnosticTest", "Last event")

      assertTrue(LogUtils.flushLogFile())
      val live = LogUtils.defaultLogFile(context).readText()
      assertFalse(live.contains(fakeKey))
      assertTrue(live.contains("request rejected ([redacted])"))
      assertTrue(live.indexOf("First event") < live.indexOf("request rejected"))
      assertTrue(live.indexOf("request rejected") < live.indexOf("Last event"))
      val exported = exportText()
      assertTrue(exported.contains("$keyName = [redacted] (String)"))
      assertFalse(exported.contains(fakeKey))
      assertTrue(prefs.getString(keyName, "") == fakeKey)
    } finally {
      prefs.edit().remove(keyName).commit()
    }
  }

  @Test
  fun apiCredentialsAreRedactedInCopiedLegacyLogsAndReports() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val fakeKey = "diagnostic.fixture/with+symbols"
    val encodedKey = "diagnostic.fixture%2Fwith%2Bsymbols"
    val keyName = "pref_translation_deepl_api_key"
    prefs.edit().putString(keyName, fakeKey).commit()
    LogUtils.setLogFile(LogUtils.defaultLogFile(context))
    LogUtils.clearLogFiles()
    val oldLog = java.io.File(LogUtils.defaultLogFile(context).parentFile, LogUtils.LOG_OLD_FILE_NAME)
    oldLog.writeText(
      "12-17 15:00:03.000 [main] E/talkback: request failed: $encodedKey\n" +
        "12-17 15:00:04.000 [main] E/talkback: X-Goog-Api-Key: fixture-previous-key\n" +
        "12-17 15:00:05.000 [main] E/talkback: Authorization: DeepL-Auth-Key fixture-expired\n" +
        "12-17 15:00:06.000 [main] V/talkback: pref_ai_custom_api_key = old,key;discarded (String)\n" +
        "12-17 15:00:07.000 [main] E/talkback: prior request: old,key;discarded\n",
    )
    try {
      val text = DiagnosticsExport.build(context)
      assertFalse(text.contains(fakeKey))
      assertFalse(text.contains(encodedKey))
      assertFalse(text.contains("fixture-previous-key"))
      assertFalse(text.contains("fixture-expired"))
      assertFalse(text.contains("old,key;discarded"))
      assertTrue(text.contains("prior request: [redacted]"))
      assertTrue(text.contains("request failed: [redacted]"))
      assertTrue(text.contains("Authorization: DeepL-Auth-Key [redacted]"))
      assertTrue(oldLog.readText().contains(encodedKey))
    } finally {
      prefs.edit().remove(keyName).commit()
      oldLog.delete()
      DiagnosticCredentialPrefs.refresh(context)
    }
  }

  @Test
  fun apiCredentialsAreRedactedFromUncaughtExceptionLogsAndLegacyTraces() {
    val fakeKey = "fixture-cred-for-url"
    CrashLog.recordLauncherFailure(context, IllegalStateException("https://example.test/?key=$fakeKey"))
    try {
      val stored = java.io.File(LogUtils.defaultLogFile(context).parentFile, "last_launcher_crash.txt")
      val recorded = stored.readText()
      assertFalse(recorded.contains(fakeKey))
      assertTrue(recorded.contains("?key=[redacted]"))
      assertTrue(recorded.contains("IllegalStateException"))

      stored.writeText("IllegalStateException: {\"api_key\":\"fixture-legacy\"}\n\tat Main.run(Main.java:42)")
      val snapshot = DiagnosticsExport.buildSnapshotSections(context)
      assertFalse(snapshot.contains("fixture-legacy"))
      assertTrue(snapshot.contains("{\"api_key\":\"[redacted]\"}"))
      assertTrue(snapshot.contains("Main.java:42"))
    } finally {
      CrashLog.clear(context)
    }
  }
}
