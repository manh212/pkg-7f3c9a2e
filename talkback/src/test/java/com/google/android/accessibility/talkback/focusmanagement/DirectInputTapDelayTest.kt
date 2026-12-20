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

package com.google.android.accessibility.talkback.focusmanagement

import android.accessibilityservice.AccessibilityService
import android.content.SharedPreferences
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.ActorState
import com.google.android.accessibility.talkback.ActorStateWritable
import com.google.android.accessibility.talkback.Interpretation
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.DIRECT_SILENT_TYPING
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.DOUBLE_TAP
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.FORCE_LIFT_TO_TYPE_ON_IME
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.SINGLE_TAP_TO_TYPE
import com.google.android.accessibility.talkback.focusmanagement.action.TouchExplorationAction
import com.google.android.accessibility.talkback.focusmanagement.interpreter.TouchExplorationInterpreter
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.monitor.InputModeTracker
import com.google.android.accessibility.utils.Performance.EVENT_TYPE_ACCESSIBILITY
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.UTTERANCE_GROUP_DEFAULT
import com.google.android.accessibility.utils.output.SpeechController.UTTERANCE_GROUP_KEYBOARD
import com.google.android.accessibility.utils.output.SpeechControllerImpl
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DirectInputTapDelayTest {

  class TestService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent) {}

    override fun onInterrupt() {}
  }

  private class RecordingReceiver : Pipeline.InterpretationReceiver {
    val inputs = mutableListOf<Interpretation?>()

    override fun input(
      eventId: EventId?,
      event: AccessibilityEvent?,
      interpretation: Interpretation?,
      eventSourceNode: AccessibilityNodeInfoCompat?,
    ): Boolean {
      inputs += interpretation
      return false
    }

    fun touchEnds(): Int = inputs.count { it is Interpretation.TouchInteraction }

    fun activations() = inputs.filterIsInstance<Interpretation.Touch>().filter {
      it.action() == Interpretation.Touch.Action.LIFT || it.action() == Interpretation.Touch.Action.TAP
    }

    fun touchStartInterrupts(): Int = inputs.count {
      it is Interpretation.Touch && it.action() == Interpretation.Touch.Action.TOUCH_START
    }
  }

  private lateinit var service: TestService
  private lateinit var prefs: SharedPreferences
  private lateinit var receiver: RecordingReceiver
  private lateinit var processor: FocusProcessorForTapAndTouchExploration
  private var speaker: SpeechControllerImpl? = null

  @Before
  fun setUp() {
    service = Robolectric.setupService(TestService::class.java)
    FormFactorUtils.initialize(service)
    prefs = SharedPreferencesUtils.getSharedPreferences(service)
    prefs.edit().remove(delayKey()).commit()
    receiver = RecordingReceiver()
    processor = FocusProcessorForTapAndTouchExploration(service, object : TalkBackAnalytics {})
    processor.setInterpretationReceiver(receiver)
    processor.setTypingMethod(SINGLE_TAP_TO_TYPE)
  }

  @After
  fun tearDown() {
    speaker?.shutdown()
  }

  private fun delayKey(): String = service.getString(R.string.pref_direct_input_tap_delay_key)

  private fun setDelay(ms: Int) {
    prefs.edit().putInt(delayKey(), ms).commit()
  }

  private fun keyNode(): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfo.obtain()
    info.packageName = "com.example.keyboard"
    return AccessibilityNodeInfoCompat.wrap(info)
  }

  /** Non-IME compatibility: this node has no keyboard window or text-entry role. */
  private fun hoverOntoAndOff(node: AccessibilityNodeInfoCompat) {
    processor.onTouchExplorationAction(
      TouchExplorationAction(TouchExplorationAction.HOVER_ENTER, node),
      /* eventId= */ null,
    )
    processor.onTouchExplorationAction(
      TouchExplorationAction(TouchExplorationAction.HOVER_EXIT, node),
      /* eventId= */ null,
    )
  }

  private fun runMainQueueFor(ms: Long) {
    shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
  }

  @Test
  fun nonIme_noSetting_endsAfterTheDefault100ms() {
    hoverOntoAndOff(keyNode())

    runMainQueueFor(99)
    assertEquals(0, receiver.touchEnds())
    runMainQueueFor(2)
    assertEquals(1, receiver.touchEnds())
  }

  @Test
  fun nonIme_setting200_keepsVersion1Delay100ms() {
    setDelay(200)

    hoverOntoAndOff(keyNode())

    runMainQueueFor(99)
    assertEquals(0, receiver.touchEnds())
    runMainQueueFor(2)
    assertEquals(1, receiver.touchEnds())
  }

  @Test
  fun nonIme_settingAboveRange_doesNotChangeVersion1Delay() {
    setDelay(10_000)

    hoverOntoAndOff(keyNode())

    runMainQueueFor(99)
    assertEquals(0, receiver.touchEnds())
    runMainQueueFor(2)
    assertEquals(1, receiver.touchEnds())
  }

  @Test
  fun anotherTypingMethod_neverEndsEarly() {
    setDelay(50)
    processor.setTypingMethod(DOUBLE_TAP)

    hoverOntoAndOff(keyNode())

    runMainQueueFor(1_000)
    assertEquals(0, receiver.touchEnds())
  }

  private val route by lazy {
    setSpeaking(UTTERANCE_GROUP_DEFAULT)
    TouchExplorationInterpreter(InputModeTracker(), service).apply {
      addTouchExplorationActionListener(processor::onTouchExplorationAction)
    }
  }

  private fun imeKey(id: String, windowId: Int = 7, textKey: Boolean = true): AccessibilityNodeInfo {
    val window = AccessibilityWindowInfo()
    shadowOf(window).setId(windowId)
    shadowOf(window).setType(AccessibilityWindowInfo.TYPE_INPUT_METHOD)
    return AccessibilityNodeInfo.obtain(View(service)).apply {
      packageName = "com.example.keyboard"
      className = "android.widget.Button"
      uniqueId = id
      text = id
      isClickable = true
      isEnabled = true
      isVisibleToUser = true
      isScreenReaderFocusable = true
      isTextEntryKey = textKey
      shadowOf(this).setAccessibilityWindowInfo(window)
    }
  }

  private fun deliver(type: Int, node: AccessibilityNodeInfo? = null, at: Long = SystemClock.uptimeMillis()) {
    val event = AccessibilityEvent.obtain(type)
    event.eventTime = at
    if (node != null) {
      event.packageName = node.packageName
      shadowOf(event).setSourceNode(node)
      shadowOf(event).setWindowId(node.windowId)
    }
    route.onAccessibilityEvent(event, EventId(at, EVENT_TYPE_ACCESSIBILITY, type))
  }

  private fun start(key: AccessibilityNodeInfo) {
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, key)
  }

  private fun assertLifts(vararg ids: String) {
    val actions = receiver.activations()
    assertEquals(ids.toList(), actions.map { it.target()?.uniqueId })
    actions.forEach { assertEquals(Interpretation.Touch.Action.LIFT, it.action()) }
  }

  @Test
  fun firstAndSubsequentHolds_neverCommitOnExitAndCommitOnceOnEnd() {
    val key = imeKey("key")
    repeat(2) { i ->
      start(key)
      runMainQueueFor(550)
      deliver(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, key)
      runMainQueueFor(700)
      assertEquals(i, receiver.activations().size)
      assertEquals(2 * i + 1, receiver.touchEnds())
      deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
      assertEquals(i + 1, receiver.activations().size)
      runMainQueueFor(120)
    }
    assertLifts("key", "key")
  }

  @Test
  fun exitAndReenterSameKey_thenSlideToFunctionKey_onlyFinalKeyOnRelease() {
    processor.setSingleTapEnabled(true)
    val first = imeKey("first")
    val last = imeKey("function", textKey = false)
    start(first)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, first)
    runMainQueueFor(40)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, first)
    runMainQueueFor(650)
    assertLifts()
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, first)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, last)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, last)
    runMainQueueFor(700)
    assertLifts()
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts("function")
  }

  @Test
  fun sameModeReloadDuringFirstSlideKeepsTheLastKeyUntilRelease() {
    val first = imeKey("first")
    val last = imeKey("last")
    start(first)
    processor.setTypingMethod(SINGLE_TAP_TO_TYPE)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, first)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, last)
    runMainQueueFor(550)
    assertLifts()
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts("last")
  }

  @Test
  fun sameModeReloadBeforeFirstHoverKeepsTheTouchButChangingModeCancelsIt() {
    val first = imeKey("first")
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START)
    processor.setTypingMethod(SINGLE_TAP_TO_TYPE)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, first)
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts("first")

    start(imeKey("cancelled"))
    processor.setTypingMethod(DOUBLE_TAP)
    processor.setTypingMethod(SINGLE_TAP_TO_TYPE)
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts("first")
  }

  @Test
  fun exitWithoutEnd_cancelAndLateHover_neverClickOrAutoRepeat() {
    val key = imeKey("old")
    start(key)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, key)
    runMainQueueFor(5000)
    assertLifts()
    processor.cancelDirectKeyboardTouch(SystemClock.uptimeMillis(), -1)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, imeKey("late"))
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts()
  }

  @Test
  fun removedKeyboardOrNewWindow_cannotInheritTheOldTouch() {
    start(imeKey("old"))
    processor.cancelDirectKeyboardTouch(SystemClock.uptimeMillis(), 7)
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    start(imeKey("first"))
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, imeKey("replacement", 8))
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts()
    start(imeKey("new", 8))
    processor.cancelDirectKeyboardTouch(SystemClock.uptimeMillis(), 7)
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts("new")
  }

  @Test
  fun staleEndCancelledTimerAndLateHover_doNotReleaseANewerTouchOrDuplicateIt() {
    processor.setSingleTapEnabled(true)
    val old = SystemClock.uptimeMillis()
    hoverOntoAndOff(keyNode())
    runMainQueueFor(30)
    start(imeKey("new"))
    runMainQueueFor(140)
    processor.cancelDirectKeyboardTouch(old, -1)
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END, at = old)
    assertLifts()
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, imeKey("late"))
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts("new")
  }

  @Test
  fun releaseFlushesTheFinalQueuedHoverWithoutWaitingForAnotherTimer() {
    start(imeKey("first"))
    runMainQueueFor(250)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, imeKey("last"), SystemClock.uptimeMillis() - 150)
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts("last")
    runMainQueueFor(200)
    assertLifts("last")
  }

  @Test
  fun applicationKeypadKeepsItsLegacyDelayAndT9DoubleTapPolicy() {
    val key = imeKey("embedded")
    val app = AccessibilityWindowInfo()
    shadowOf(app).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
    shadowOf(app).setId(11)
    shadowOf(key).setAccessibilityWindowInfo(app)
    val t9 = service.getString(R.string.pref_vietnamese_keyboard_t9_double_tap_key)
    prefs.edit().putBoolean(t9, false).commit()
    start(key)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, key)
    runMainQueueFor(99)
    assertLifts()
    runMainQueueFor(2)
    assertLifts("embedded")
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    prefs.edit().putBoolean(t9, true).commit()
    start(key)
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, key)
    runMainQueueFor(200)
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts("embedded")
  }

  @Test
  fun untrackedEndAndSplitTapCannotInsertTwice() {
    val key = imeKey("split")
    start(key)
    processor.onTouchExplorationAction(
      TouchExplorationAction(TouchExplorationAction.TOUCH_INTERACTION_END, null), null,
    )
    assertLifts()
    processor.performSplitTap(touchStartEvent())
    deliver(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, key)
    runMainQueueFor(300)
    deliver(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END)
    assertLifts("split")
  }

  @Test
  fun keyboardTouchDeliveredFirstKeepsItsSpeech() {
    processor.setTypingMethod(DIRECT_SILENT_TYPING)
    setSpeaking(UTTERANCE_GROUP_KEYBOARD)
    val event = touchStartEvent()
    runMainQueueFor(3)
    processor.onDirectKeyboardTouchDown()
    startTouch(event)
    runMainQueueFor(100)

    assertEquals(0, receiver.touchStartInterrupts())
    assertEquals(1, receiver.inputs.count {
      it is Interpretation.TouchInteraction && it.interactionActive()
    })
  }

  @Test
  fun anotherKeyboardTapKeepsSpeechWhenAndroidReportsTheStartFirst() {
    processor.setTypingMethod(DIRECT_SILENT_TYPING)
    setSpeaking(UTTERANCE_GROUP_KEYBOARD)
    startTouch(touchStartEvent())
    runMainQueueFor(3)
    processor.onDirectKeyboardTouchDown()
    runMainQueueFor(100)

    assertEquals(0, receiver.touchStartInterrupts())
  }

  @Test
  fun touchOutsideKeyboardStillInterruptsTheKeyboardSpeech() {
    processor.setTypingMethod(DIRECT_SILENT_TYPING)
    setSpeaking(UTTERANCE_GROUP_KEYBOARD)
    processor.onDirectKeyboardTouchDown()
    runMainQueueFor(3)
    startTouch(touchStartEvent())
    runMainQueueFor(100)

    assertEquals(1, receiver.touchStartInterrupts())
  }

  @Test
  fun forceLiftToTypeKeyboardTouchKeepsItsSpeech() {
    processor.setTypingMethod(FORCE_LIFT_TO_TYPE_ON_IME)
    setSpeaking(UTTERANCE_GROUP_KEYBOARD)
    val event = touchStartEvent()
    runMainQueueFor(3)
    processor.onDirectKeyboardTouchDown()
    startTouch(event)
    runMainQueueFor(100)

    assertEquals(0, receiver.touchStartInterrupts())
  }

  @Test
  fun touchStillImmediatelyInterruptsRegularSpeech() {
    processor.setTypingMethod(DIRECT_SILENT_TYPING)
    setSpeaking(UTTERANCE_GROUP_DEFAULT)
    startTouch(touchStartEvent())

    assertEquals(1, receiver.touchStartInterrupts())
  }

  private fun touchStartEvent() = EventId(
    SystemClock.uptimeMillis(), EVENT_TYPE_ACCESSIBILITY, AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
  )

  private fun startTouch(event: EventId) {
    processor.onTouchExplorationAction(
      TouchExplorationAction(TouchExplorationAction.TOUCH_INTERACTION_START, null), event,
    )
  }

  private fun setSpeaking(group: Int) {
    val controller = SpeechControllerImpl(
      service,
      object : SpeechController.Delegate {
        override fun isAudioPlaybackActive() = false
        override fun isMicrophoneActiveAndHeadphoneOff() = false
        override fun isSsbActive() = false
        override fun isPhoneCallActive() = false
        override fun onSpeakingForcedFeedback() = Unit
      },
      null,
      object : FailoverTextToSpeech(service, false) {
        override fun updateDefaultEngine() = Unit
      },
      false,
    )
    speaker = controller
    val item = FeedbackItem(touchStartEvent()).apply {
      utteranceGroup = group
      utteranceId = "talkback_0"
    }
    ReflectionHelpers.setField(controller, "currentFeedbackItem", item)
    ReflectionHelpers.setField(controller, "mIsSpeaking", true)
    processor.setActorState(ActorState(ActorStateWritable(
      null, controller.state, null, null, null, null, null, null, null, null, null, null, null, null,
    )))
  }
}
