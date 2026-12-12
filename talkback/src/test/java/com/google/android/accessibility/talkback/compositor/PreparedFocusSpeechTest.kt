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

package com.google.android.accessibility.talkback.compositor

import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget
import com.google.android.accessibility.utils.Logger
import com.google.android.accessibility.utils.Performance
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

class PreparedFocusSpeechTest {
  private val window = 7
  private val otherWindow = 8

  @Test
  fun anyContentChangeInTheWindowCounts_evenTextOrStateAlone() {
    assertTrue(
      PreparedFocusSpeech.canChange(
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        window,
        window,
      )
    )
    assertTrue(PreparedFocusSpeech.canChange(AccessibilityEvent.TYPE_VIEW_SCROLLED, window, window))
    assertTrue(
      PreparedFocusSpeech.canChange(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, window, window)
    )
  }

  @Test
  fun changesInAnotherWindowDoNotCount() {
    assertFalse(
      PreparedFocusSpeech.canChange(
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        otherWindow,
        window,
      )
    )
  }

  @Test
  fun windowChangesAndEventsWithoutAWindowCount() {
    assertTrue(
      PreparedFocusSpeech.canChange(AccessibilityEvent.TYPE_WINDOWS_CHANGED, otherWindow, window)
    )
    assertTrue(
      PreparedFocusSpeech.canChange(
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        otherWindow,
        window,
      )
    )
    assertTrue(PreparedFocusSpeech.canChange(AccessibilityEvent.TYPE_VIEW_CLICKED, -1, window))
  }

  @Test
  fun focusAndTouchEventsDoNotCount() {
    for (type in
      listOf(
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED,
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED,
        AccessibilityEvent.TYPE_VIEW_HOVER_ENTER,
        AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
        AccessibilityEvent.TYPE_TOUCH_INTERACTION_END,
        AccessibilityEvent.TYPE_ANNOUNCEMENT,
      )) {
      assertFalse(PreparedFocusSpeech.canChange(type, window, window))
    }
  }

  @Test
  fun announcementPreparedJustBeforeTheSwipeIsNotUsed() {
    val prepared = 1_000L
    assertFalse(PreparedFocusSpeech.isOldEnough(prepared, prepared))
    assertFalse(
      PreparedFocusSpeech.isOldEnough(prepared, prepared + PreparedFocusSpeech.MIN_AGE_MS - 1)
    )
    assertTrue(PreparedFocusSpeech.isOldEnough(prepared, prepared + PreparedFocusSpeech.MIN_AGE_MS))
    assertTrue(PreparedFocusSpeech.isOldEnough(prepared, prepared + 2_000L))
  }
}

/** Tests that a prepared announcement is kept per node and per kind of swipe target. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreparedFocusSpeechKeyingTest {
  private fun node(): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfo()
    info.packageName = "com.example"
    return AccessibilityNodeInfoCompat.wrap(info)
  }

  private fun feedback(): EventFeedback = EventFeedback.builder().build()

  @Before
  fun setUp() {
    PreparedFocusSpeech.clear()
  }

  @Test
  fun passwordAndReboundRowsCannotReusePreparedAnnouncements() {
    val row = node()
    row.uniqueId = "old"
    PreparedFocusSpeech.put(row, feedback(), "")
    assertTrue(PreparedFocusSpeech.has(row))
    row.uniqueId = "new"
    assertFalse(PreparedFocusSpeech.has(row))
    PreparedFocusSpeech.put(row, feedback(), "")
    row.isPassword = true
    assertFalse(PreparedFocusSpeech.has(row))
    PreparedFocusSpeech.put(row, feedback(), "")
    row.isPassword = false
    assertFalse(PreparedFocusSpeech.has(row))
  }

  @Test
  fun headingEntry_doesNotStandInForTheDefaultEntry() {
    val node = node()

    PreparedFocusSpeech.put(node, feedback(), "", NavigationTarget.TARGET_HEADING)

    assertTrue(PreparedFocusSpeech.has(node, NavigationTarget.TARGET_HEADING))
    assertFalse(PreparedFocusSpeech.has(node))
  }

  @Test
  fun defaultEntry_doesNotStandInForTheHeadingEntry() {
    val node = node()

    PreparedFocusSpeech.put(node, feedback(), "")

    assertTrue(PreparedFocusSpeech.has(node))
    assertFalse(PreparedFocusSpeech.has(node, NavigationTarget.TARGET_HEADING))
  }

  @Test
  fun sameNodeAndKind_replacesTheEarlierEntry() {
    val node = node()
    val latest = feedback()

    PreparedFocusSpeech.put(node, feedback(), "", NavigationTarget.TARGET_LINK)
    PreparedFocusSpeech.put(node, latest, "", NavigationTarget.TARGET_LINK)
    ShadowSystemClock.advanceBy(Duration.ofMillis(PreparedFocusSpeech.MIN_AGE_MS + 1))

    assertSame(latest, PreparedFocusSpeech.take(node)?.feedback)
  }

  @Test
  fun take_matchesByNodeAcrossKinds() {
    val node = node()
    val headingFeedback = feedback()

    PreparedFocusSpeech.put(node, headingFeedback, "", NavigationTarget.TARGET_HEADING)
    ShadowSystemClock.advanceBy(Duration.ofMillis(PreparedFocusSpeech.MIN_AGE_MS + 1))

    assertSame(headingFeedback, PreparedFocusSpeech.take(node)?.feedback)
  }
}

/**
 * Tests the adaptive pause: a window whose preparations keep dying unused stops being prepared
 * for a while, while a window that uses them, or never wastes them, is prepared as before. Each
 * test uses its own window ids, since the state under test is kept per window.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreparedFocusSpeechSuppressionTest {
  private fun node(windowId: Int): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfo()
    info.packageName = "com.example"
    // A node reports the id of the window it is in; there is no public setter for it.
    val window = AccessibilityWindowInfo()
    shadowOf(window).setId(windowId)
    shadowOf(info).setAccessibilityWindowInfo(window)
    return AccessibilityNodeInfoCompat.wrap(info)
  }

  private fun feedback(): EventFeedback = EventFeedback.builder().build()

  /** Prepares for [windowId], then has a content change throw the preparation away unused. */
  private fun waste(windowId: Int) {
    PreparedFocusSpeech.put(node(windowId), feedback(), "")
    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    shadowOf(event).setWindowId(windowId)
    PreparedFocusSpeech.onAccessibilityEvent(event)
    event.recycle()
  }

  @Before
  fun setUp() {
    com.google.android.accessibility.utils.LatencyExperiments.setEnabled(
      com.google.android.accessibility.utils.LatencyExperiments.Feature.SCOPED_CACHE, false)
    PreparedFocusSpeech.clear()
  }

  @org.junit.After
  fun tearDown() {
    com.google.android.accessibility.utils.LatencyExperiments.setEnabled(
      com.google.android.accessibility.utils.LatencyExperiments.Feature.SCOPED_CACHE, false)
    PreparedFocusSpeech.clear()
  }

  @Test
  fun threeWastedRounds_pausePreparationForThatWindowOnly() {
    repeat(2) { waste(101) }
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(101)))
    waste(101)

    assertFalse(PreparedFocusSpeech.shouldPrepare(node(101)))
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(201)))
  }

  @Test
  fun oneWastedRound_stillPrepares() {
    waste(102)

    assertTrue(PreparedFocusSpeech.shouldPrepare(node(102)))
  }

  @Test
  fun usedPreparation_forgivesTheStreak() {
    waste(103)
    val node = node(103)
    PreparedFocusSpeech.put(node, feedback(), "")
    ShadowSystemClock.advanceBy(Duration.ofMillis(PreparedFocusSpeech.MIN_AGE_MS + 1))
    assertNotNull(PreparedFocusSpeech.take(node))

    waste(103)

    // Only one waste since the hit: the streak the hit forgave does not count.
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(103)))
  }

  @Test
  fun pauseExpires_resetsWastedStreakAndEscalatesSteppedBackoff() {
    // Strike 1: 3 wastes -> 1.5s pause.
    repeat(3) { waste(104) }
    assertFalse(PreparedFocusSpeech.shouldPrepare(node(104)))

    ShadowSystemClock.advanceBy(Duration.ofMillis(1_501))
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(104)))

    // Full streak reset on expiry: 1 waste does not immediately re-suppress.
    waste(104)
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(104)))

    // 2 more wastes -> Strike 2: 3s pause.
    repeat(2) { waste(104) }
    assertFalse(PreparedFocusSpeech.shouldPrepare(node(104)))
    ShadowSystemClock.advanceBy(Duration.ofMillis(1_600))
    assertFalse(PreparedFocusSpeech.shouldPrepare(node(104)))
    ShadowSystemClock.advanceBy(Duration.ofMillis(1_500))
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(104)))

    // 3 more wastes -> Strike 3: capped at 5s pause.
    repeat(3) { waste(104) }
    assertFalse(PreparedFocusSpeech.shouldPrepare(node(104)))
    ShadowSystemClock.advanceBy(Duration.ofMillis(3_500))
    assertFalse(PreparedFocusSpeech.shouldPrepare(node(104)))
    ShadowSystemClock.advanceBy(Duration.ofMillis(1_600))
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(104)))
  }

  @Test
  fun zeroContentChangeType_preservesFingerprintedEntryWhenScopedCacheEnabled() {
    val windowId = 110
    com.google.android.accessibility.utils.LatencyExperiments.setEnabled(
      com.google.android.accessibility.utils.LatencyExperiments.Feature.SCOPED_CACHE, true)
    val performance = Performance.getInstance()
    performance.clearAllStats()
    performance.setComputeStatsEnabled(true)
    try {
      val n = node(windowId)
      PreparedFocusSpeech.put(n, feedback(), "", NavigationTarget.TARGET_DEFAULT, fingerprint = listOf("fp-1"))
      repeat(5) {
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        shadowOf(event).setWindowId(windowId)
        event.contentChangeTypes = 0
        PreparedFocusSpeech.onAccessibilityEvent(event)
        event.recycle()
      }

      val lines = mutableListOf<String>()
      performance.displayPreparedSpeechStats(
        Logger { format, args -> lines.add(String.format(format, *(args ?: emptyArray()))) }
      )
      assertTrue(lines.none { it.contains("INVALIDATED") })
      assertTrue(PreparedFocusSpeech.shouldPrepare(n))
    } finally {
      performance.setComputeStatsEnabled(false)
      performance.clearAllStats()
    }
  }

  @Test
  fun rapidContentChangeBurst_pausesPreparationFor30SecondsForThatWindowOnly() {
    val chatWindowId = 301
    val otherWindowId = 302
    repeat(10) {
      val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
      shadowOf(event).setWindowId(chatWindowId)
      PreparedFocusSpeech.onAccessibilityEvent(event)
      event.recycle()
      ShadowSystemClock.advanceBy(Duration.ofMillis(100))
    }

    // Churning window is paused for 30 seconds; unrelated windows are completely unaffected.
    assertFalse(PreparedFocusSpeech.shouldPrepare(node(chatWindowId)))
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(otherWindowId)))

    // After 30 seconds, preparation resumes for the previously churning window.
    ShadowSystemClock.advanceBy(Duration.ofSeconds(31))
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(chatWindowId)))
  }

  @Test
  fun nonStructuralContentBurst_doesNotSuppressWindowWhenScopedCacheEnabled() {
    val windowId = 303
    com.google.android.accessibility.utils.LatencyExperiments.setEnabled(
      com.google.android.accessibility.utils.LatencyExperiments.Feature.SCOPED_CACHE, true)
    repeat(15) {
      val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
      shadowOf(event).setWindowId(windowId)
      event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT
      PreparedFocusSpeech.onAccessibilityEvent(event)
      event.recycle()
      ShadowSystemClock.advanceBy(Duration.ofMillis(50))
    }
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(windowId)))
  }

  @Test
  fun nonActivationWindowsChanged_doesNotWipeOrWastePreparedSpeech() {
    val windowId = 304
    val n = node(windowId)
    PreparedFocusSpeech.put(n, feedback(), "")
    repeat(3) {
      val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED)
      shadowOf(event).setWindowId(windowId)
      org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(
        event, "setWindowChanges",
        org.robolectric.util.ReflectionHelpers.ClassParameter.from(
          Int::class.javaPrimitiveType, AccessibilityEvent.WINDOWS_CHANGE_BOUNDS))
      PreparedFocusSpeech.onAccessibilityEvent(event)
      event.recycle()
    }
    assertTrue(PreparedFocusSpeech.shouldPrepare(n))
  }

  @Test
  fun suppressionRecoversAfterFirstStepDuration() {
    val windowId = 305
    repeat(3) { waste(windowId) }
    assertFalse(PreparedFocusSpeech.shouldPrepare(node(windowId)))
    ShadowSystemClock.advanceBy(Duration.ofMillis(1_600))
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(windowId)))
  }

  @Test
  fun moderateSubtreeBurst_doesNotSuppressWindowWhenScopedCacheEnabled() {
    val windowId = 306
    com.google.android.accessibility.utils.LatencyExperiments.setEnabled(
      com.google.android.accessibility.utils.LatencyExperiments.Feature.SCOPED_CACHE, true)
    repeat(15) {
      val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
      shadowOf(event).setWindowId(windowId)
      event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
      PreparedFocusSpeech.onAccessibilityEvent(event)
      event.recycle()
      ShadowSystemClock.advanceBy(Duration.ofMillis(80))
    }
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(windowId)))
  }

  @Test
  fun intenseSubtreeStorm_pausesBrieflyAndRecoversAfterThreeSeconds() {
    val windowId = 307
    com.google.android.accessibility.utils.LatencyExperiments.setEnabled(
      com.google.android.accessibility.utils.LatencyExperiments.Feature.SCOPED_CACHE, true)
    repeat(24) {
      val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
      shadowOf(event).setWindowId(windowId)
      event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
      PreparedFocusSpeech.onAccessibilityEvent(event)
      event.recycle()
      ShadowSystemClock.advanceBy(Duration.ofMillis(30))
    }
    assertFalse(PreparedFocusSpeech.shouldPrepare(node(windowId)))
    ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(windowId)))
  }

  @Test
  fun wasteInAnotherWindow_doesNotCountTowardThisOne() {
    waste(105)
    waste(106)

    assertTrue(PreparedFocusSpeech.shouldPrepare(node(105)))
    assertTrue(PreparedFocusSpeech.shouldPrepare(node(106)))
  }

  /** Q11e: one invalidating event wipes three entries — INVALIDATED counts 1, INVALIDATED_ENTRIES counts 3. */
  @Test
  fun invalidation_countsEntriesWiped_notJustTheEvent() {
    val performance = Performance.getInstance()
    performance.clearAllStats()
    performance.setComputeStatsEnabled(true)
    try {
      val windowId = 107
      // One node, three target types: put() keys on (node, targetType), so this is three
      // entries. Three fresh node(107) calls would NOT be: under Robolectric they compare
      // equal (identical default source id + window) and collapse to one entry.
      val node = node(windowId)
      PreparedFocusSpeech.put(node, feedback(), "", NavigationTarget.TARGET_DEFAULT)
      PreparedFocusSpeech.put(node, feedback(), "", NavigationTarget.TARGET_HEADING)
      PreparedFocusSpeech.put(node, feedback(), "", NavigationTarget.TARGET_LINK)
      val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
      shadowOf(event).setWindowId(windowId)
      PreparedFocusSpeech.onAccessibilityEvent(event)
      event.recycle()

      val lines = mutableListOf<String>()
      performance.displayPreparedSpeechStats(
        Logger { format, args -> lines.add(String.format(format, *(args ?: emptyArray()))) }
      )
      assertTrue(lines.contains("Prepared speech work PREPARED: 3"))
      assertTrue(lines.contains("Prepared speech work INVALIDATED: 1"))
      assertTrue(lines.contains("Prepared speech work INVALIDATED_ENTRIES: 3"))
    } finally {
      performance.setComputeStatsEnabled(false)
      performance.clearAllStats()
    }
  }

  /** Q11e: an event that removes nothing counts neither INVALIDATED nor INVALIDATED_ENTRIES. */
  @Test
  fun invalidationInAnotherWindow_countsNothing() {
    val performance = Performance.getInstance()
    performance.clearAllStats()
    performance.setComputeStatsEnabled(true)
    try {
      val kept = node(108)
      PreparedFocusSpeech.put(kept, feedback(), "")
      val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
      shadowOf(event).setWindowId(109)
      PreparedFocusSpeech.onAccessibilityEvent(event)
      event.recycle()

      val lines = mutableListOf<String>()
      performance.displayPreparedSpeechStats(
        Logger { format, args -> lines.add(String.format(format, *(args ?: emptyArray()))) }
      )
      assertTrue(lines.contains("Prepared speech work PREPARED: 1"))
      assertTrue(lines.none { it.contains("INVALIDATED") })
      assertTrue(PreparedFocusSpeech.has(kept))
    } finally {
      performance.setComputeStatsEnabled(false)
      performance.clearAllStats()
    }
  }
}
