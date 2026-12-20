/*
 * Copyright 2026 Meridian contributors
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

package com.google.android.accessibility.talkback.feedbackpolicy

import com.google.android.accessibility.talkback.feedbackpolicy.ScreenFeedbackManager.NOTIFICATION_PANE_MS
import com.google.android.accessibility.talkback.feedbackpolicy.ScreenFeedbackManager.followsNotification
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationPaneTest {
  @Test
  fun aPaneSoonAfterANotification_followsIt() {
    assertTrue(followsNotification(10_000, -1, 10_400))
    assertTrue(followsNotification(10_000, 9_000, 10_000 + NOTIFICATION_PANE_MS))
  }

  @Test
  fun aPaneAfterATouchOrKey_doesNotFollowTheNotification() {
    assertFalse(followsNotification(10_000, 10_200, 10_400))
    assertFalse(followsNotification(10_000, 10_000, 10_400))
  }

  @Test
  fun aPaneLongAfterANotification_doesNotFollowIt() {
    assertFalse(followsNotification(10_000, -1, 10_001 + NOTIFICATION_PANE_MS))
  }

  @Test
  fun withoutANotification_noPaneFollowsOne() {
    assertFalse(followsNotification(-1, -1, 10_000))
  }

  @Test
  fun openingHomeSkipsOnlyRepeatedAutomaticSpeech() {
    val speech = ScreenFeedbackManager.WindowSpeech()
    assertTrue(speech.begin(7, "Home", 1000))
    assertFalse(speech.begin(7, "Home", 1040))
    assertTrue(speech.repeat(7, 1, "Home", false, 1045))
    assertFalse(speech.repeat(7, 2, "Phone", false, 1050))
    assertTrue(speech.repeat(7, 2, "Phone", false, 1080))
    assertFalse(speech.repeat(7, 3, "Phone", false, 1090))
    assertFalse(speech.repeat(7, 3, "Phone", true, 1095))
    assertTrue(speech.begin(7, "Home", 1100))
    assertFalse(speech.repeat(8, 1, "Home", false, 1105))
    assertTrue(speech.begin(7, "Home", 1200))
    assertFalse(speech.repeat(7, 1, "Home", false, 1401))
  }

  @Test fun windowCueIsSharedOnlyWithinOneApplicationTransition() {
    val cue = ScreenFeedbackManager.WindowCue()
    assertTrue(cue.begin(100L, 1))
    assertFalse(cue.begin(100L, 1))
    assertTrue(cue.matches(100L, 1))
    assertFalse(cue.matches(100L, 2))
    assertTrue(cue.begin(100L, 2))
    assertTrue(cue.begin(101L, 2))
  }

  @Test fun homeInterleavedAnnouncementsRespectNodeContentAndManualFocus() {
    val speech = ScreenFeedbackManager.WindowSpeech()
    assertTrue(speech.begin(1, "Home", 1000))
    assertFalse(speech.repeat(1, 4, "Mail", false, 1001))
    assertFalse(speech.repeat(1, 5, "Phone", false, 1020))
    assertTrue(speech.repeat(1, 4, "Mail", false, 1030))
    assertFalse(speech.repeat(1, 4, "Mail 2", false, 1050))
    assertFalse(speech.repeat(1, 4, "Mail 2", true, 1060))
    assertFalse(speech.repeat(1, 5, "Phone", false, 1070))
  }

  @Test fun homeFocusMayPrecedeTheTitleOrHaveNoVisibleTitle() {
    val speech = ScreenFeedbackManager.WindowSpeech()
    assertTrue(speech.arm(7, 1000))
    assertFalse(speech.repeat(7, 2, "Phone", false, 1002))
    assertFalse(speech.arm(7, 1004))
    assertFalse(speech.begin(7, "\u200B ", 1007))
    assertFalse(speech.begin(7, "Phone", 1010))
    assertTrue(speech.begin(7, "Home", 1012))
    assertTrue(speech.repeat(7, 2, "Phone", false, 1014))
    assertFalse(speech.repeat(7, 3, "Phone", false, 1016))
    assertFalse(speech.repeat(7, 2, "Phone", true, 1018))
    assertFalse(speech.active(7, 1020))
  }

  @Test
  @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
  fun explicitHomeKeepsLastAutomaticItemWithoutExtendingDeadline() {
    val home = ScreenFeedbackManager.HomeArrival()
    val output = mutableListOf<String>()
    val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
    assertFalse(home.offer(1) { output.add("unrequested") })
    home.start(android.os.SystemClock.uptimeMillis())
    assertTrue(home.offer(1) { output.add("old") })
    main.idleFor(30, java.util.concurrent.TimeUnit.MILLISECONDS)
    assertTrue(home.offer(1) { output.add("middle") })
    main.idleFor(28, java.util.concurrent.TimeUnit.MILLISECONDS)
    assertTrue(home.offer(1) { output.add("final") })
    assertTrue(output.isEmpty())
    main.idleFor(6, java.util.concurrent.TimeUnit.MILLISECONDS)
    org.junit.Assert.assertEquals(listOf("final"), output)
    assertFalse(home.offer(1) { output.add("later") })
  }

  @Test
  @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
  fun inputNewWindowOrExpiredCommandCannotReplayOldHomeFocus() {
    val home = ScreenFeedbackManager.HomeArrival()
    val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
    home.start(android.os.SystemClock.uptimeMillis())
    assertTrue(home.offer(1) { error("user moved") })
    home.cancel()
    home.start(android.os.SystemClock.uptimeMillis())
    assertTrue(home.offer(2) { error("window changed") })
    home.windowChanged(3)
    home.start(android.os.SystemClock.uptimeMillis())
    main.idleFor(751, java.util.concurrent.TimeUnit.MILLISECONDS)
    assertFalse(home.offer(2) { error("expired") })
  }

  @Test fun windowCommandCueIsClaimedByOnlyOneMatchingTransition() {
    val cue = ScreenFeedbackManager.WindowCue()
    cue.commanded(1000)
    assertFalse(cue.claimCommand(999, 1010, 2))
    assertTrue(cue.claimCommand(1001, 1012, 2))
    assertFalse(cue.begin(1001, 2))
    assertFalse(cue.claimCommand(1015, 1020, 3))
    cue.commanded(2000)
    assertFalse(cue.claimCommand(2002, 2751, 4))
    cue.commanded(3000)
    cue.cancelCommand()
    assertFalse(cue.claimCommand(3002, 3050, 5))
  }
}
