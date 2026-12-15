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
      if (export) DiagnosticsExport.buildForExport(context) else DiagnosticsExport.build(context)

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
  fun exportedEventsKeepTimingAndActionsWithoutSpeechNodesOrContinuations() {
    val safe = DiagnosticsExport.redactRecentLog(
      "12:26:01.002 I/talkback: FailoverTextToSpeech: Speak: secret-message\n" +
        "private continuation\n" +
        "12:26:01.004 D/talkback: FocusMemoryV2Coord: Resolved restore on private-label\n" +
        "12:26:01.005 V/talkback: GestureController: private-label action: [NEXT]\n" +
        "12-12 12:26:01.006  134  169 D Pipeline: text=secret\n" +
        "12:26:01.007 V/talkback: Pipeline: TYPE_VIEW_FOCUSED text=private"
    )
    assertTrue(safe.contains("12:26:01.002 I/talkback: FailoverTextToSpeech: Speak: [redacted]"))
    assertTrue(safe.contains("action: [NEXT]"))
    assertTrue(safe.contains("TYPE_VIEW_FOCUSED"))
    assertFalse(safe.contains("secret"))
    assertFalse(safe.contains("private"))
    val crash = DiagnosticsExport.redactCrash(
      "java.lang.RuntimeException: secret\n  at example.Main.run(Main.java:4)\n" +
        "Caused by: java.lang.IllegalArgumentException: secret"
    )
    assertTrue(crash.contains("Main.java:4"))
    assertTrue(crash.contains("IllegalArgumentException"))
    assertFalse(crash.contains("secret"))
  }

  @Test
  fun redactRecentLog_preservesNonPiiTechnicalDiagnosticsAndRedactsSpeech() {
    val raw =
      listOf(
        "13:16:50.947 I/talkback: FailoverTextToSpeech: Speak: Secret bank balance 12345",
        "13:16:51.000 D/talkback: LowLatencyAudio: AAudio ran short, now 768 frames (episodes=1)",
        "13:16:51.100 D/talkback: LowLatencyAudio: AAudio ran clean, shrunk to 512 frames",
        "13:16:51.200 W/talkback: AccessibilityFocusActionHistory: node matches but timeDiff=152 not matches",
        "13:16:51.300 D/talkback: Performance: Order cache: 12 reused, 3 built, 4 live answers",
        "13:16:51.350 W/talkback: RamblerLive: Dictation fallback reason=close-1006",
        "13:16:51.355 W/talkback: RamblerLive: Dictation fallback reason=network hidden-text",
        "13:16:51.400 D/talkback: SpeechControllerImpl: Arbitrary screen text should be hidden",
      ).joinToString("\n")

    val redacted = DiagnosticsExport.redactRecentLog(raw)

    assertTrue(redacted.contains("Speak: [redacted]"))
    assertFalse(redacted.contains("Secret bank balance"))
    assertTrue(redacted.contains("AAudio ran short, now 768 frames (episodes=1)"))
    assertTrue(redacted.contains("AAudio ran clean, shrunk to 512 frames"))
    assertTrue(redacted.contains("node matches but timeDiff=152 not matches"))
    assertTrue(redacted.contains("Order cache: 12 reused, 3 built, 4 live answers"))
    assertTrue(redacted.contains("Dictation fallback reason=close-1006"))
    assertFalse(redacted.contains("hidden-text"))
    assertFalse(redacted.contains("Arbitrary screen text"))
  }

  @Test
  fun lightLogging_suppressesNonEssentialVerboseLogsContinuously() {
    val previousLight = LatencyExperiments.Feature.LIGHT_LOGGING.enabled()
    try {
      org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
      LatencyExperiments.setEnabled(LatencyExperiments.Feature.LIGHT_LOGGING, true)
      LogUtils.setLogFile(LogUtils.defaultLogFile(context))
      LogUtils.clearLogFiles()
      LogUtils.setEnabled(true)

      LogUtils.v("FeedbackFragmentsIterator", "Noisy verbose line that should be dropped")
      LogUtils.v("GestureController", "action: [NEXT]")
      LogUtils.d("LowLatencyAudio", "AAudio ran short, now 768 frames (episodes=1)")

      val text = DiagnosticsExport.build(context)
      assertFalse(text.contains("FeedbackFragmentsIterator"))
      assertTrue(text.contains("GestureController: action: [NEXT]") || text.contains("V/GestureController: action: [NEXT]"))
      assertTrue(text.contains("AAudio ran short, now 768 frames (episodes=1)"))
    } finally {
      LatencyExperiments.setEnabled(LatencyExperiments.Feature.LIGHT_LOGGING, previousLight)
    }
  }

  @Test fun focusHistoryKeepsOnlyNumericProvenance() {
    val prefix = "18:56:12.962 W/talkback: DirectionNavigationInterpreter: "
    val old = "Unmatched focus kind=web age=23 window=9"
    val current = "$old previousSource=4 previousWindow=8 actionToEventMs=-6"
    val safe = DiagnosticsExport.redactRecentLog(prefix + old + "\n" + prefix + current)
    assertTrue(safe.contains(current))
    assertTrue(safe.contains(old + "\n"))
    val unsafe = DiagnosticsExport.redactRecentLog(prefix + current + " label=hidden")
    assertFalse(unsafe.contains("hidden"))
    assertFalse(unsafe.contains("previousSource"))
  }

  @Test fun focusRelationKeepsOnlyKnownValuesAndRejectsFreeText() {
    val prefix = "18:56:12.962 W/talkback: DirectionNavigationInterpreter: "
    val start = "Unmatched focus kind=native age=5 window=12 relation="
    val end = " previousSource=4 previousWindow=8 actionToEventMs=-6"
    for (relation in listOf("no-record", "no-node", "different-window", "event-before-action",
      "different-node", "same-node")) {
      val line = prefix + start + relation + end
      assertTrue(DiagnosticsExport.redactRecentLog(line).contains(start + relation + end))
      assertFalse(DiagnosticsExport.redactRecentLog("$line label=private").contains("relation="))
    }
    assertFalse(DiagnosticsExport.redactRecentLog(prefix + start + "private" + end).contains("private"))
  }

  @Test
  fun redactRecentLog_preservesMeridianMusicAndSpatialDiagnosticsWithStackTraces() {
    val raw =
      listOf(
        "18:15:36.854 I/talkback: MeridianMusic: [player] creating MusicSpatialPlayer mode=BRIR_ROOM enabled=true",
        "18:15:36.855 W/talkback: MeridianMusic: Khởi tạo Không gian 3D",
        "java.lang.IllegalStateException: test boom",
        "\tat com.aistudio.mediatool.MusicSpatialPlayer.<init>(MusicSpatialPlayer.kt:75)",
        "18:15:36.856 E/talkback: MeridianSpatial: [RoomQueueEngine/open_failed] room native error {stage=room_native}",
        "18:15:36.857 I/talkback: FailoverTextToSpeech: Speak: Private screen text",
        "continuation line that should stay hidden",
      ).joinToString("\n")

    val redacted = DiagnosticsExport.redactRecentLog(raw)

    assertTrue(redacted.contains("creating MusicSpatialPlayer mode=BRIR_ROOM enabled=true"))
    assertTrue(redacted.contains("java.lang.IllegalStateException: test boom"))
    assertTrue(redacted.contains("MusicSpatialPlayer.<init>(MusicSpatialPlayer.kt:75)"))
    assertTrue(redacted.contains("[RoomQueueEngine/open_failed] room native error {stage=room_native}"))
    assertTrue(redacted.contains("Speak: [redacted]"))
    assertFalse(redacted.contains("Private screen text"))
    assertFalse(redacted.contains("continuation line that should stay hidden"))
  }

  @Test fun hoverTimingHasNoFreeText() {
    val prefix = "18:56:12.962 W/talkback: Performance: "
    for (row in listOf("Delayed hover id=194 delivery=80 composed=-1 queued=2147",
        "Delayed hover id=194 output=2160")) {
      assertTrue(DiagnosticsExport.redactRecentLog(prefix + row).contains(row))
      assertFalse(DiagnosticsExport.redactRecentLog(prefix + row + " private").contains(row))
    }
  }
}
