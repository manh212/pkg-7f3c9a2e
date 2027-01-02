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

package com.google.android.accessibility.talkback.compositor

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.eventprocessor.ProcessorPhoneticLetters
import com.google.android.accessibility.talkback.focusmanagement.AsyncTraversalOrder
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget
import com.google.android.accessibility.talkback.focusmanagement.TraversalTreeCache
import com.google.android.accessibility.talkback.imagecaption.ImageContents
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.LatencyExperiments
import com.google.android.accessibility.utils.monitor.CollectionState
import com.google.android.accessibility.utils.monitor.TouchMonitor
import com.google.android.accessibility.utils.traversal.OrderedTraversalStrategy
import com.google.android.accessibility.utils.traversal.TraversalStrategy
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import com.google.android.accessibility.test.FlaggedNodeShadow
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

/**
 * Q3 ("chuẩn bị cả mục đang chọn") and Q5 ("chuẩn bị lại ngay khi xong") in
 * [EventFilter.prepareSwipeTargets].
 *
 * The tests drive the private [EventFilter.onFocusMoved] by reflection, so the preparation path
 * runs without the full speak pipeline. PCM audio preparation is off (both PCM features
 * disabled), so the tests cover the prepared text announcements only — the same pipeline,
 * without a speaker or TTS engine.
 *
 * The fake predictor has two modes. Order-aware mode returns a neighbour only while a saved
 * order exists, modelling production `predictTarget` without the Q7 local fallback; local mode
 * returns the neighbour regardless, modelling the Q7 fallback. The Q5 test uses order-aware
 * mode, so the swipe target can only be prepared once the order build completes; the wiring
 * test uses local mode with the async order feature off, so the target can only be prepared
 * by the pass reaching the predictor with no order at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FlaggedNodeShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class EventFilterPrepareTest {

  /** Minimal service for Robolectric to instantiate the collaborators against. */
  class TestService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent) {}
    override fun onInterrupt() {}
  }

  private lateinit var context: Context
  private lateinit var globalVariables: GlobalVariables
  private lateinit var compositor: Compositor
  private lateinit var eventFilter: EventFilter
  private lateinit var root: AccessibilityNodeInfoCompat
  private lateinit var prev: AccessibilityNodeInfoCompat
  private lateinit var focused: AccessibilityNodeInfoCompat
  private lateinit var next: AccessibilityNodeInfoCompat
  /** A second, separate root in the same window, whose order holds neither [focused] nor [next]. */
  private lateinit var otherRoot: AccessibilityNodeInfoCompat
  private var nextId = 1L

  /** Returns [next] forward from [focused], as the predictor mode allows. */
  private inner class Predictor(private val local: Boolean) : EventFilter.TargetPredictor {
    override fun predictTarget(
      pivot: AccessibilityNodeInfoCompat,
      searchDirection: Int,
    ): AccessibilityNodeInfoCompat? =
      predictTarget(pivot, searchDirection, NavigationTarget.TARGET_DEFAULT)

    override fun predictTarget(
      pivot: AccessibilityNodeInfoCompat,
      searchDirection: Int,
      targetType: Int,
    ): AccessibilityNodeInfoCompat? {
      val hasOrder = TraversalTreeCache.orderForPrediction(pivot) != null
      if (!local && !hasOrder) {
        return null
      }
      if (searchDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD && pivot == focused) {
        return next
      }
      if (searchDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD && pivot == focused) {
        return prev
      }
      if (searchDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD && pivot == next) {
        return focused
      }
      if (searchDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD && pivot == prev) {
        return focused
      }
      return null
    }

    override fun currentTargetType(): Int = NavigationTarget.TARGET_DEFAULT
  }

  /** Counts predictions and always returns null, modelling a pivot no search can resolve. */
  private inner class CountingNullPredictor(private val defaultForwardTarget: Boolean = false) :
    EventFilter.TargetPredictor {
    val invocations = mutableListOf<Pair<Int, Int>>()

    override fun predictTarget(
      pivot: AccessibilityNodeInfoCompat,
      searchDirection: Int,
    ): AccessibilityNodeInfoCompat? =
      predictTarget(pivot, searchDirection, NavigationTarget.TARGET_DEFAULT)

    override fun predictTarget(
      pivot: AccessibilityNodeInfoCompat,
      searchDirection: Int,
      targetType: Int,
    ): AccessibilityNodeInfoCompat? {
      invocations += targetType to searchDirection
      return if (defaultForwardTarget &&
        targetType == NavigationTarget.TARGET_DEFAULT &&
        searchDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD &&
        pivot == focused) next else null
    }

    override fun currentTargetType(): Int = NavigationTarget.TARGET_HEADING
  }

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    FormFactorUtils.initialize(context)
    val service = Robolectric.setupService(TestService::class.java)
    globalVariables = GlobalVariables(service, null, CollectionState(), null)
    compositor =
      Compositor(
        context,
        null,
        ImageContents(null, null),
        globalVariables,
        // The service is only used when phonetic-letter events are processed, which this
        // test never triggers; the constructor only stores it. A real TalkBackService is
        // far too heavy to stand up here, and the parameter carries no nullability
        // annotation, so null compiles.
        ProcessorPhoneticLetters(null, globalVariables),
        Compositor.FLAVOR_NONE,
      )
    eventFilter = EventFilter(context, compositor, TouchMonitor(), globalVariables, EarlyFocusSpeech())
    EventFilter.setLatencyExtrasEnabled(true)
    EventFilter.setPreparedSpeechOptions(true, false)
    LatencyExperiments.setPreparationAllowed(true)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.PCM_ADJACENT, false)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.PCM_SECOND, false)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, false)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.CACHED_TEXT, true)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.ASYNC_ORDER, true)
    buildTree()
    // The focused node is in window 1, so the current window must be 1 too, or the focused
    // node is ineligible for preparation.
    globalVariables.updateStateFromFocusedNode(focused)
  }

  @After
  fun tearDown() {
    AsyncTraversalOrder.cancel()
    PreparedFocusSpeech.clear()
    TraversalTreeCache.clear("test")
    TraversalTreeCache.enabled = true
    EventFilter.setLatencyExtrasEnabled(true)
    EventFilter.setPreparedSpeechOptions(false, false)
    LatencyExperiments.setPreparationAllowed(false)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.ASYNC_ORDER, true)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.PCM_ADJACENT, true)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.PCM_SECOND, true)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, true)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.CACHED_TEXT, true)
  }

  private fun webTextRow() {
    for (node in listOf(prev, focused, next)) {
      node.addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT)
      node.addAction(AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT)
      node.className = "android.widget.TextView"
      node.isClickable = false
    }
  }

  @Test
  fun webAudioUsesOnlyTheImmediateNeighbourInTheRequestedDirection() {
    webTextRow()
    assertEquals("Next item", EventFilter.adjacentWebText(focused, 1) { false })
    assertEquals("Previous item", EventFilter.adjacentWebText(focused, -1) { false })
    assertNull(EventFilter.adjacentWebText(focused, 0) { false })
    assertNull(EventFilter.adjacentWebText(next, 1) { false })
    assertNull(EventFilter.adjacentWebText(prev, -1) { false })
    var checks = 0
    assertNull(EventFilter.adjacentWebText(focused, 1) { ++checks >= 3 })
    assertNull(PreparedFocusSpeech.peek(next, NavigationTarget.TARGET_DEFAULT))
  }

  @Test
  fun webAudioDoesNotReadPastControlsOrSensitiveText() {
    webTextRow()
    focused.isPassword = true
    assertNull(EventFilter.adjacentWebText(prev, 1) { false })
    focused.isPassword = false
    focused.isEditable = true
    assertNull(EventFilter.adjacentWebText(prev, 1) { false })
    focused.isEditable = false
    focused.isCheckable = true
    assertNull(EventFilter.adjacentWebText(prev, 1) { false })
    focused.isCheckable = false
    focused.isClickable = true
    assertEquals("Focused item", EventFilter.adjacentWebText(prev, 1) { false })
    focused.isClickable = false
    focused.isHeading = true
    assertEquals("Focused item", EventFilter.adjacentWebText(prev, 1) { false })
    focused.isHeading = false
    focused.isSelected = true
    assertEquals("Focused item", EventFilter.adjacentWebText(prev, 1) { false })
    focused.isSelected = false
    focused.isVisibleToUser = false
    assertNull(EventFilter.adjacentWebText(prev, 1) { false })
    focused.isVisibleToUser = true
    focused.packageName = "other.app"
    assertNull(EventFilter.adjacentWebText(prev, 1) { false })
  }

  @Test
  fun webAudioSupportsUpToTwentyFourSiblings() {
    val window = AccessibilityWindowInfo()
    shadowOf(window).apply {
      setId(WINDOW_ID)
      setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      setActive(true)
      setFocused(true)
      setBoundsInScreen(Rect(0, 0, 1080, 2340))
    }
    fun buildList(count: Int): AccessibilityNodeInfoCompat {
      val container = AccessibilityNodeInfo.obtain(View(context)).apply {
        packageName = APP_PACKAGE
        className = "android.widget.LinearLayout"
        isVisibleToUser = true
        setBoundsInScreen(Rect(0, 0, 1080, 2340))
        ReflectionHelpers.setField(this, "mSourceNodeId", nextId++)
        ReflectionHelpers.setField(this, "mWindowId", WINDOW_ID)
        shadowOf(this).setAccessibilityWindowInfo(window)
      }
      var firstChild: AccessibilityNodeInfoCompat? = null
      for (i in 0 until count) {
        val item = child(window, container, "Item $i", Rect(0, i * 40, 1080, (i + 1) * 40)).apply {
          addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT)
          addAction(AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT)
          className = "android.widget.TextView"
          isClickable = true
        }
        if (i == 0) firstChild = item
      }
      return firstChild!!
    }
    assertEquals("Item 1", EventFilter.adjacentWebText(buildList(24), 1) { false })
    assertNull(EventFilter.adjacentWebText(buildList(25), 1) { false })
  }

  private fun startWebPlan() {
    webTextRow()
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.PCM_ADJACENT, true)
    LatencyExperiments.resetTouchControllerContact()
    moveFocusTo(focused)
    ReflectionHelpers.setField(eventFilter, "focusEventNode", focused)
    ReflectionHelpers.callInstanceMethod<Any>(
      eventFilter, "scheduleWebAudio",
      ReflectionHelpers.ClassParameter.from(AccessibilityNodeInfoCompat::class.java, focused),
      ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, 1),
    )
  }

  private fun webPlan(): Any? = ReflectionHelpers.getField(eventFilter, "pendingWeb")

  @Test
  fun webPlanWaitsForReleaseOnceAndRechecksContents() {
    eventFilter.setFingerDownSupplier { true }
    startWebPlan()
    runMainQueueFor(40)
    val plan = checkNotNull(webPlan())
    assertTrue(ReflectionHelpers.getField<Boolean>(plan, "awaitingRelease"))
    eventFilter.setFingerDownSupplier { false }
    eventFilter.onTouchInteractionEnded()
    eventFilter.onTouchInteractionEnded()
    assertTrue(ReflectionHelpers.getField<Boolean>(plan, "retried"))
    val changed = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    shadowOf(changed).setWindowId(WINDOW_ID)
    PreparedFocusSpeech.onAccessibilityEvent(changed)
    runMainQueueFor(25)
    assertNull(webPlan())
  }

  @Test
  fun webPlanExpiresAndNeverSurvivesAnotherFocus() {
    eventFilter.setFingerDownSupplier { true }
    startWebPlan()
    runMainQueueFor(40)
    assertNotNull(webPlan())
    moveFocusTo(next)
    assertNull(webPlan())
    startWebPlan()
    runMainQueueFor(605)
    assertNull(webPlan())
    eventFilter.onTouchInteractionEnded()
    assertNull(webPlan())
  }

  @Test
  fun nativePreparationResumesOnlyAfterRelease() {
    LatencyExperiments.resetTouchControllerContact()
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    eventFilter.setTargetPredictor(Predictor(local = false))
    eventFilter.setFingerDownSupplier { true }
    moveFocusTo(focused)
    runMainQueueFor(100)
    assertNull(PreparedFocusSpeech.peek(next, NavigationTarget.TARGET_DEFAULT))
    eventFilter.setFingerDownSupplier { false }
    eventFilter.onTouchInteractionEnded()
    assertTrue(awaitPrepared(next))
  }

  @Test
  fun webPivotDoesNotQueueNativeSpeechPreparation() {
    val web = AccessibilityNodeInfoCompat.obtain()
    web.addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT)
    web.addAction(AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT)
    web.text = "web item"
    eventFilter.setTargetPredictor(Predictor(local = false))
    moveFocusTo(web)
    runMainQueueFor(100)
    assertNull(PreparedFocusSpeech.peek(web, NavigationTarget.TARGET_DEFAULT))
  }

  /** Q3: the focused item is prepared on focus move, as well as the swipe targets. */
  @Test
  fun focusedItemIsPreparedOnFocusMove() {
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    eventFilter.setTargetPredictor(Predictor(local = false))
    moveFocusTo(focused)
    runMainQueueFor(100)
    assertNotNull(PreparedFocusSpeech.peek(focused, NavigationTarget.TARGET_DEFAULT))
    assertTrue(awaitPrepared(next))
  }

  /**
   * Q5: with no order, preparation runs again when the order build completes — not only on
   * the old fixed timer. The predictor returns nothing while there is no order, so the swipe
   * target can only be prepared by the re-run after the build. The focused item needs no
   * order, so it is already prepared before the build completes (Q3).
   */
  @Test
  fun prepareRunsAgainWhenTheOrderBuildCompletes() {
    eventFilter.setTargetPredictor(Predictor(local = false))
    moveFocusTo(focused)
    runMainQueueFor(60)
    assertNotNull(PreparedFocusSpeech.peek(focused, NavigationTarget.TARGET_DEFAULT))
    assertTrue(awaitPrepared(next))
  }

  /**
   * Q7 wiring: the preparation pass reaches the predictor even with no order and no build,
   * so a predictor with a local fallback can find the swipe target at once. The async order
   * feature is off, so no build ever runs and no order ever appears.
   */
  @Test
  fun prepareReachesThePredictorWithoutAnOrder() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.ASYNC_ORDER, false)
    eventFilter.setTargetPredictor(Predictor(local = true))
    moveFocusTo(focused)
    runMainQueueFor(100)
    assertTrue(awaitPrepared(next))
  }

  /**
   * Q1 (round 3): an order is saved but holds neither the focused item nor the swipe target,
   * so the old code vetoed both as stale. The refresh fallback re-reads them instead, and the
   * focused item is never vetoed at all. The async order feature is off, so no build can save
   * a real order meanwhile and mask the fallback.
   */
  @Test
  fun refreshFallbackPreparesNodeTheSavedOrderDoesNotHold() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.ASYNC_ORDER, false)
    TraversalTreeCache.put(otherRoot, OrderedTraversalStrategy(otherRoot))
    eventFilter.setTargetPredictor(Predictor(local = true))
    moveFocusTo(focused)
    runMainQueueFor(100)
    assertNotNull(PreparedFocusSpeech.peek(focused, NavigationTarget.TARGET_DEFAULT))
    assertTrue(awaitPrepared(next))
  }

  /**
   * Q1 (round 3): a bounds-less background text change poisons the grace flag, so the saved
   * order no longer holds the swipe target current — the old code vetoed it. The refresh
   * fallback re-reads it instead.
   */
  @Test
  fun refreshFallbackPreparesNodeUnderAGracedChange() {
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT
    // The deferred event must carry the saved window's id: with no window (-1)
    // noteDeferredEvent cannot blame any window and poisons nothing, so the fallback
    // would never be exercised and the test would pass on the old veto code too.
    shadowOf(event).setWindowId(WINDOW_ID)
    TraversalTreeCache.noteDeferredEvent(event)
    eventFilter.setTargetPredictor(Predictor(local = false))
    moveFocusTo(focused)
    runMainQueueFor(100)
    assertTrue(awaitPrepared(next))
  }

  /**
   * Q1 (round 3): the refresh fallback keeps the veto when the re-read itself fails — only
   * then is the node stale. The focused item is still prepared: it is never vetoed.
   */
  @Test
  fun failedRefreshStillVetoesTheNode() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.ASYNC_ORDER, false)
    TraversalTreeCache.put(otherRoot, OrderedTraversalStrategy(otherRoot))
    shadowOf(next.unwrap()).setRefreshReturnValue(false)
    eventFilter.setTargetPredictor(Predictor(local = true))
    moveFocusTo(focused)
    runMainQueueFor(100)
    assertNotNull(PreparedFocusSpeech.peek(focused, NavigationTarget.TARGET_DEFAULT))
    assertNull(PreparedFocusSpeech.peek(next, NavigationTarget.TARGET_DEFAULT))
  }

  @Test
  fun failedPredictionIsNotRepeatedForTheSameTargetTypeAndDirection() {
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    EventFilter.setPreparedSpeechOptions(true, true)
    val predictor = CountingNullPredictor()
    eventFilter.setTargetPredictor(predictor)
    moveFocusTo(focused)
    runMainQueueFor(200)
    val expected = listOf(NavigationTarget.TARGET_HEADING, NavigationTarget.TARGET_DEFAULT)
      .flatMap { type ->
        listOf(TraversalStrategy.SEARCH_FOCUS_FORWARD, TraversalStrategy.SEARCH_FOCUS_BACKWARD)
          .map { direction -> type to direction }
      }
    assertEquals(expected.toSet(), predictor.invocations.toSet())
    assertEquals(expected.size, predictor.invocations.size)
    assertNull(PreparedFocusSpeech.peek(next, NavigationTarget.TARGET_DEFAULT))
  }

  @Test
  fun failedHeadingPredictionDoesNotSuppressDefaultTarget() {
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    val predictor = CountingNullPredictor(defaultForwardTarget = true)
    eventFilter.setTargetPredictor(predictor)
    moveFocusTo(focused)
    runMainQueueFor(100)
    assertTrue(awaitPrepared(next))
    assertNull(PreparedFocusSpeech.peek(next, NavigationTarget.TARGET_HEADING))
  }

  @Test
  fun symmetricAdjacentTargetsAreBothPreparedEvenWithSecondAheadEnabled() {
    TraversalTreeCache.put(root, OrderedTraversalStrategy(root))
    EventFilter.setPreparedSpeechOptions(true, true)
    eventFilter.setTargetPredictor(Predictor(local = false))
    moveFocusTo(focused)
    runMainQueueFor(150)
    assertTrue("Forward target should be prepared", awaitPrepared(next))
    assertTrue("Backward target should also be prepared", awaitPrepared(prev))
  }

  @Test
  fun telegramChatRowIsNotEligibleForEarlyPreparation() {
    val window = AccessibilityWindowInfo()
    shadowOf(window).apply {
      setId(WINDOW_ID)
      setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      setActive(true)
      setFocused(true)
      setBoundsInScreen(Rect(0, 0, 1080, 2340))
    }
    val chatRoot = AccessibilityNodeInfo.obtain(View(context)).apply {
      packageName = "tw.nekomimi.nekogram"
      className = "android.widget.LinearLayout"
      isVisibleToUser = true
      setBoundsInScreen(Rect(0, 0, 1080, 2340))
      ReflectionHelpers.setField(this, "mSourceNodeId", nextId++)
      ReflectionHelpers.setField(this, "mWindowId", WINDOW_ID)
      shadowOf(this).setAccessibilityWindowInfo(window)
    }
    shadowOf(window).setRoot(chatRoot)
    val chatRow = AccessibilityNodeInfo.obtain(View(context)).apply {
      packageName = "tw.nekomimi.nekogram"
      className = "android.view.ViewGroup"
      contentDescription = "Alice, Xin chào"
      isVisibleToUser = true
      isEnabled = true
      isClickable = true
      isFocusable = true
      setBoundsInScreen(Rect(0, 200, 1080, 400))
      ReflectionHelpers.setField(this, "mSourceNodeId", nextId++)
      ReflectionHelpers.setField(this, "mWindowId", WINDOW_ID)
      shadowOf(this).setAccessibilityWindowInfo(window)
      shadowOf(this).setRefreshReturnValue(true)
    }
    shadowOf(chatRoot).addChild(chatRow)
    val chatRowCompat = AccessibilityNodeInfoCompat.wrap(chatRow)
    val chatRootCompat = AccessibilityNodeInfoCompat.wrap(chatRoot)
    TraversalTreeCache.put(chatRootCompat, OrderedTraversalStrategy(chatRootCompat))
    globalVariables.updateStateFromFocusedNode(chatRowCompat)
    eventFilter.setTargetPredictor(Predictor(local = false))
    moveFocusTo(chatRowCompat)
    runMainQueueFor(100)
    assertNull(PreparedFocusSpeech.peek(chatRowCompat, NavigationTarget.TARGET_DEFAULT))
  }

  /** Moves focus to [node], driving the private `onFocusMoved` by reflection. */
  private fun moveFocusTo(node: AccessibilityNodeInfoCompat) {
    ReflectionHelpers.callInstanceMethod<Any>(
      eventFilter,
      "onFocusMoved",
      ReflectionHelpers.ClassParameter.from(AccessibilityNodeInfoCompat::class.java, node),
    )
  }

  private fun runMainQueueFor(ms: Long) {
    shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
  }

  /** Idles the main looper until [node] has a prepared announcement, or the 3 s budget ends. */
  private fun awaitPrepared(node: AccessibilityNodeInfoCompat): Boolean {
    val end = System.nanoTime() + 3_000_000_000L
    while (System.nanoTime() < end) {
      shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.MILLISECONDS)
      if (PreparedFocusSpeech.peek(node, NavigationTarget.TARGET_DEFAULT) != null) {
        return true
      }
      Thread.sleep(5)
    }
    return false
  }

  /** A window with a root and two buttons, [focused] followed by [next]. */
  private fun buildTree() {
    val window = AccessibilityWindowInfo()
    shadowOf(window).apply {
      setId(WINDOW_ID)
      setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      setActive(true)
      setFocused(true)
      setBoundsInScreen(Rect(0, 0, 1080, 2340))
    }
    val rootInfo = AccessibilityNodeInfo.obtain(View(context)).apply {
      packageName = APP_PACKAGE
      className = "android.widget.LinearLayout"
      isVisibleToUser = true
      setBoundsInScreen(Rect(0, 0, 1080, 2340))
      ReflectionHelpers.setField(this, "mSourceNodeId", nextId++)
      ReflectionHelpers.setField(this, "mWindowId", WINDOW_ID)
      shadowOf(this).setAccessibilityWindowInfo(window)
    }
    shadowOf(window).setRoot(rootInfo)
    root = AccessibilityNodeInfoCompat.wrap(rootInfo)
    prev = child(window, rootInfo, "Previous item", Rect(0, 0, 1080, 200))
    focused = child(window, rootInfo, "Focused item", Rect(0, 200, 1080, 400))
    next = child(window, rootInfo, "Next item", Rect(0, 400, 1080, 600))
    // A second root in the same window, with no children: an order built from it holds
    // neither the focused item nor the next one.
    val otherRootInfo = AccessibilityNodeInfo.obtain(View(context)).apply {
      packageName = APP_PACKAGE
      className = "android.widget.LinearLayout"
      isVisibleToUser = true
      setBoundsInScreen(Rect(0, 0, 1080, 2340))
      ReflectionHelpers.setField(this, "mSourceNodeId", nextId++)
      ReflectionHelpers.setField(this, "mWindowId", WINDOW_ID)
      shadowOf(this).setAccessibilityWindowInfo(window)
    }
    otherRoot = AccessibilityNodeInfoCompat.wrap(otherRootInfo)
  }

  private fun child(
    window: AccessibilityWindowInfo,
    parent: AccessibilityNodeInfo,
    text: String,
    bounds: Rect,
  ): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfo.obtain(View(context)).apply {
      packageName = APP_PACKAGE
      className = "android.widget.Button"
      this.text = text
      isVisibleToUser = true
      isEnabled = true
      isClickable = true
      isFocusable = true
      setBoundsInScreen(bounds)
      ReflectionHelpers.setField(this, "mSourceNodeId", nextId++)
      ReflectionHelpers.setField(this, "mWindowId", WINDOW_ID)
      shadowOf(this).setAccessibilityWindowInfo(window)
      shadowOf(this).setRefreshReturnValue(true)
    }
    shadowOf(parent).addChild(info)
    return AccessibilityNodeInfoCompat.wrap(info)
  }

  private companion object {
    const val WINDOW_ID = 1
    const val APP_PACKAGE = "com.example.app"
  }

  @Test fun commandCueLeavesListControlAndWrapFeedbackIntact() {
    val focus = com.google.android.accessibility.talkback.R.raw.focus
    val list = com.google.android.accessibility.talkback.R.raw.lib_new_focus4
    val pattern = com.google.android.accessibility.talkback.R.array.view_hovered_pattern
    assertEquals(focus, Compositor.remainingEarcon(false, focus, -1))
    assertEquals(-1, Compositor.remainingEarcon(true, focus, -1))
    assertEquals(list, Compositor.remainingEarcon(true, list, -1))
    assertEquals(77, Compositor.remainingEarcon(true, focus, 77))
    assertEquals(88, Compositor.remainingEarcon(true, 88, -1))
    assertEquals(-1, Compositor.remainingHaptic(true, pattern))
    assertEquals(pattern, Compositor.remainingHaptic(false, pattern))
    assertEquals(77, Compositor.remainingHaptic(true, 77))
  }

  @Test fun onlyStaticChatBodiesWithAnEmbeddedTimeQualifyForAudioOnly() {
    val node = AccessibilityNodeInfoCompat.obtain()
    node.packageName = "com.zing.zalo"
    node.className = "android.widget.TextView"
    node.text = "Chào bạn 14:05"
    assertTrue(EventFilter.isDynamicTimestampOrProgressNode(node))
    assertTrue(EventFilter.chatAudioOnly(node))
    node.isPassword = true
    assertEquals(false, EventFilter.chatAudioOnly(node))
    node.isPassword = false
    node.liveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    assertEquals(false, EventFilter.chatAudioOnly(node))
    node.liveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
    node.text = "14:05"
    assertEquals(false, EventFilter.chatAudioOnly(node))
    node.text = "Đã phát 14:05 / 14:10"
    assertEquals(false, EventFilter.chatAudioOnly(node))
    node.text = "Chào bạn 14:05"
    node.packageName = "example.player"
    assertEquals(false, EventFilter.chatAudioOnly(node))
  }

  @Test fun webAudioClimbsSingleChildWrappersAndReadsSimpleChildNodes() {
    val window = AccessibilityWindowInfo()
    shadowOf(window).apply {
      setId(WINDOW_ID)
      setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      setActive(true)
      setFocused(true)
      setBoundsInScreen(Rect(0, 0, 1080, 2340))
    }
    fun webNode(parent: AccessibilityNodeInfo?, text: String? = null): AccessibilityNodeInfoCompat {
      val info = AccessibilityNodeInfo.obtain(View(context)).apply {
        packageName = APP_PACKAGE
        className = "android.view.View"
        this.text = text
        isVisibleToUser = true
        isEnabled = true
        setBoundsInScreen(Rect(0, 0, 1080, 200))
        addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT)
        addAction(AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT)
        ReflectionHelpers.setField(this, "mSourceNodeId", nextId++)
        ReflectionHelpers.setField(this, "mWindowId", WINDOW_ID)
        shadowOf(this).setAccessibilityWindowInfo(window)
        shadowOf(this).setRefreshReturnValue(true)
      }
      if (parent != null) {
        shadowOf(parent).addChild(info)
      }
      return AccessibilityNodeInfoCompat.wrap(info)
    }

    val container = webNode(null)
    val leftOuter = webNode(container.unwrap())
    val leftInner = webNode(leftOuter.unwrap())
    val pivot = webNode(leftInner.unwrap(), "Current item")
    val rightOuter = webNode(container.unwrap())
    val rightInner = webNode(rightOuter.unwrap())
    webNode(rightInner.unwrap(), "Next wrapped")
    assertEquals("Next wrapped", EventFilter.adjacentWebText(pivot, 1) { false })

    val tooDeepContainer = webNode(null)
    val deepLeft1 = webNode(tooDeepContainer.unwrap())
    val deepLeft2 = webNode(deepLeft1.unwrap())
    val deepLeft3 = webNode(deepLeft2.unwrap())
    val deepPivot = webNode(deepLeft3.unwrap(), "Deep pivot")
    webNode(tooDeepContainer.unwrap(), "Too far")
    assertNull(EventFilter.adjacentWebText(deepPivot, 1) { false })

    val list = webNode(null)
    val listPivot = webNode(list.unwrap(), "Anchor")
    val twoLeaf = webNode(list.unwrap())
    webNode(twoLeaf.unwrap(), "Heading")
    webNode(twoLeaf.unwrap(), "Summary")
    assertEquals("Heading, Summary", EventFilter.adjacentWebText(listPivot, 1) { false })

    val threeLeafList = webNode(null)
    val threePivot = webNode(threeLeafList.unwrap(), "Anchor")
    val threeLeaf = webNode(threeLeafList.unwrap())
    webNode(threeLeaf.unwrap(), "One")
    webNode(threeLeaf.unwrap(), "Two")
    webNode(threeLeaf.unwrap(), "Three")
    assertNull(EventFilter.adjacentWebText(threePivot, 1) { false })

    val secretList = webNode(null)
    val secretPivot = webNode(secretList.unwrap(), "Anchor")
    val secretParent = webNode(secretList.unwrap())
    webNode(secretParent.unwrap(), "Label")
    webNode(secretParent.unwrap(), "Secret").isPassword = true
    assertNull(EventFilter.adjacentWebText(secretPivot, 1) { false })
  }

  @Test fun speakWebFocusFromProbeSpeaksOnceAndSuppressesDuplicateFocusEvent() {
    val spoken = mutableListOf<String>()
    compositor.setSpeaker(object : Compositor.Speaker {
      override fun speak(
        text: CharSequence,
        eventId: com.google.android.accessibility.utils.Performance.EventId?,
        options: com.google.android.accessibility.utils.output.SpeechController.SpeakOptions,
      ) {
        spoken.add(text.toString())
      }

      override fun addSpeech(
        text: CharSequence,
        eventId: com.google.android.accessibility.utils.Performance.EventId?,
        speechParams: android.os.Bundle,
        statusNotifier: com.google.android.accessibility.utils.output.SpeechCacheManager.LoadSpeechResultNotifier,
      ) {}
    })
    webTextRow()
    val webNode = next.apply {
      text = "Web heading"
      isVisibleToUser = true
      isEnabled = true
    }
    val actionTime = android.os.SystemClock.uptimeMillis()
    assertTrue(eventFilter.speakWebFocusFromProbe(webNode, actionTime))
    assertEquals(1, spoken.size)
    assertEquals(false, eventFilter.speakWebFocusFromProbe(webNode, actionTime))
    assertEquals(1, spoken.size)

    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED).apply {
      eventTime = actionTime + 5
      packageName = APP_PACKAGE
      className = webNode.className
      text.add(webNode.text)
    }
    shadowOf(event).setWindowId(WINDOW_ID)
    com.google.android.accessibility.talkback.FocusEventSource.dispatch(event, webNode) {
      eventFilter.sendEvent(event, null, webNode)
    }
    assertEquals(1, spoken.size)
  }
}
