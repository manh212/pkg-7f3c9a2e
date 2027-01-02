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

package com.google.android.accessibility.talkback.actor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.TouchInteractionController;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.TouchInteractionMonitor;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation;
import com.google.android.accessibility.talkback.focusmanagement.action.NavigationAction;
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenStateMonitor;
import com.google.android.accessibility.talkback.focusmanagement.record.AccessibilityFocusActionHistory;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionRecord;
import com.google.android.accessibility.talkback.monitor.InputMethodMonitor;
import com.google.android.accessibility.utils.FocusFinder;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.input.WindowEventInterpreter;
import com.google.android.accessibility.utils.output.LowLatencyAudio;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;

/**
 * The focus-history record is posted off the swipe path instead of being built inside it, so
 * these tests pin the two halves of that bargain: the listener that starts speech is still told
 * synchronously, and by the time the main queue runs — ahead of the app's focus event, which
 * still has to come back through the event queue — the record is in the history, matching that
 * event exactly as the synchronous record did.
 */
@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    shadows = {
      FocusManagerInternalTest.TouchShadow.class,
      com.google.android.accessibility.test.FlaggedNodeShadow.class
    })
public class FocusManagerInternalTest {

  /** Minimal service for Robolectric to instantiate the collaborators against. */
  public static class TestService extends AccessibilityService {
    java.util.List<AccessibilityWindowInfo> windows = new java.util.ArrayList<>();

    @Override
    public java.util.List<AccessibilityWindowInfo> getWindows() {
      return new java.util.ArrayList<>(windows);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}
  }

  /** Stands in for the framework controller, capturing the callback the monitor registers. */
  @Implements(TouchInteractionController.class)
  public static class TouchShadow {
    TouchInteractionController.Callback callback;

    @Implementation
    protected void registerCallback(
        Executor executor, TouchInteractionController.Callback callback) {
      this.callback = callback;
    }

    @Implementation
    protected boolean unregisterCallback(TouchInteractionController.Callback callback) {
      this.callback = null;
      return true;
    }
  }

  private TestService service;
  private ScreenStateMonitor screenStateMonitor;
  private AccessibilityFocusActionHistory history;
  private FocusManagerInternal focusManager;
  private final AtomicInteger listenerCalls = new AtomicInteger();

  @Before
  public void setUp() {
    service = Robolectric.setupService(TestService.class);
    FormFactorUtils.initialize(service);
    history = new AccessibilityFocusActionHistory(service);
    FocusFinder focusFinder = new FocusFinder(service);
    screenStateMonitor =
        new ScreenStateMonitor(service, new InputMethodMonitor(service));
    focusManager =
        new FocusManagerInternal(
            service,
            focusFinder,
            screenStateMonitor.state,
            history,
            new AccessibilityFocusMonitor(service, focusFinder, history.reader));
    focusManager.setPipeline(feedback -> true);
    listenerCalls.set(0);
    focusManager.setFocusSetListener(
        (node, info, eventId, actionTime) -> listenerCalls.incrementAndGet());
  }

  /**
   * Drives the screen state stable with a window change that started long ago, so {@link
   * FocusManagerInternal#ensureAccessibilityFocusOnScreen} reaches its focus checks instead of
   * returning on the not-stable-yet guard.
   */
  private void driveStableScreenState() {
    WindowEventInterpreter.EventInterpretation interpretation =
        new WindowEventInterpreter.EventInterpretation();
    interpretation.setMainWindowsChanged(true);
    interpretation.setWindowsStable(true);
    interpretation.setEventStartTime(SystemClock.uptimeMillis() - 10_000);
    screenStateMonitor.handle(interpretation, null);
  }

  private static AccessibilityNodeInfoCompat node() {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setPackageName("com.example.chat");
    // A node reports the id of the window it is in; there is no public setter for it.
    AccessibilityWindowInfo window = new AccessibilityWindowInfo();
    shadowOf(window).setId(7);
    shadowOf(info).setAccessibilityWindowInfo(window);
    return AccessibilityNodeInfoCompat.wrap(info);
  }

  private static FocusActionInfo actionInfo() {
    return FocusActionInfo.builder()
        .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION)
        .build();
  }

  @Test
  public void focusAction_listenerIsToldAtOnce_recordFollowsOnTheQueue() {
    AccessibilityNodeInfoCompat node = node();
    long actionTime = SystemClock.uptimeMillis();

    boolean result = focusManager.performAccessibilityFocusActionInternal(node, actionInfo(), null);

    assertTrue(result);
    assertEquals(1, listenerCalls.get());
    assertNull(history.getLastFocusActionRecord());

    shadowOf(Looper.getMainLooper()).idle();

    FocusActionRecord record = history.getLastFocusActionRecord();
    assertNotNull(record);
    assertEquals(actionTime, record.getActionTime());
    assertEquals(7, record.getFocusedNode().getWindowId());
    assertEquals("com.example.chat", record.getFocusedNode().getPackageName());
  }

  @Test
  public void focusAction_recordMatchesTheAppsFocusEventBeforeAndAfterQueueRuns() {
    AccessibilityNodeInfoCompat node = node();

    focusManager.performAccessibilityFocusActionInternal(node, actionInfo(), null);

    AccessibilityEvent focusedEvent =
        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    shadowOf(focusedEvent).setSourceNode(node.unwrap());
    // The fast record bridges the gap before the queued full history record exists.
    FocusActionRecord immediate = history.matchFocusActionRecordFromEvent(focusedEvent);
    assertNotNull(immediate);
    assertEquals(FocusActionInfo.LOGICAL_NAVIGATION, immediate.getExtraInfo().sourceAction);
    assertNull(history.getLastFocusActionRecord());

    shadowOf(Looper.getMainLooper()).idle();

    assertNotNull(history.matchFocusActionRecordFromEvent(focusedEvent));
  }

  @Test
  public void ensureFocusOnScreen_restoresFocusWhenNothingRecordsOrHolds() {
    driveStableScreenState();

    assertTrue(focusManager.ensureAccessibilityFocusOnScreen(null));
  }

  @Test
  public void ensureFocusOnScreen_leavesFocusAloneWhileMicrophoneInUse() {
    driveStableScreenState();
    LowLatencyAudio.setMicrophoneInUse(true);
    try {
      assertFalse(focusManager.ensureAccessibilityFocusOnScreen(null));
    } finally {
      LowLatencyAudio.setMicrophoneInUse(false);
    }
  }

  @Test
  public void ensureFocusOnScreen_leavesFocusAloneWhileTouchPassedToApp() {
    driveStableScreenState();
    TouchInteractionMonitor monitor = new TouchInteractionMonitor(service);
    monitor.start();
    try {
      TouchShadow shadow =
          Shadow.extract(service.getTouchInteractionController(Display.DEFAULT_DISPLAY));
      shadow.callback.onStateChanged(TouchInteractionController.STATE_DELEGATING);
      assertFalse(focusManager.ensureAccessibilityFocusOnScreen(null));

      shadow.callback.onStateChanged(TouchInteractionController.STATE_CLEAR);
      assertTrue(focusManager.ensureAccessibilityFocusOnScreen(null));
    } finally {
      monitor.stop();
    }
  }

  private AccessibilityEvent webEvent(AccessibilityNodeInfoCompat target, long time) {
    target.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
    AccessibilityEvent event =
        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    shadowOf(event).setSourceNode(target.unwrap());
    event.setEventTime(time);
    return event;
  }

  @Test
  public void webMoveMatchesSameMillisecondEvenWhenMainThreadIsLate() {
    long start = SystemClock.uptimeMillis();
    AccessibilityNodeInfoCompat pivot = node();
    pivot.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
    focusManager.updateFocusHistory(pivot, actionInfo(), null, start);
    assertNotNull(history.getPendingWebFocusActionInfo());
    AccessibilityEvent event = webEvent(node(), start);
    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(900));
    FocusActionRecord record = history.matchFocusActionRecordFromEvent(event);
    assertNotNull(record);
    assertEquals(start, record.getActionTime());
    assertNull(history.getPendingWebFocusActionInfo());
    assertNotNull(history.matchFocusActionRecordFromEvent(event));
    event.recycle();
  }

  private static NavigationAction directionalWebAction(int target, int action) {
    return new NavigationAction.Builder()
        .setAction(action)
        .setTarget(target)
        .setDirection(TraversalStrategy.SEARCH_FOCUS_FORWARD)
        .build();
  }

  @Test
  public void headingMoveDoesNotConfirmDocumentRootBeforeActualHeading() {
    long start = SystemClock.uptimeMillis();
    AccessibilityNodeInfoCompat pivot = node();
    pivot.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
    FocusActionInfo heading = FocusActionInfo.builder()
        .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION)
        .setNavigationAction(directionalWebAction(
            NavigationTarget.TARGET_HEADING, NavigationAction.DIRECTIONAL_NAVIGATION))
        .build();
    history.onPendingAccessibilityFocusActionOnWebElement(heading, start, null, null, pivot);
    AccessibilityNodeInfoCompat root = node();
    root.setClassName("android.webkit.WebView");
    root.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
    AccessibilityEvent transientRoot = webEvent(root, start);
    assertNull(history.matchFocusActionRecordFromEvent(transientRoot));
    assertTrue(history.reader.isUnconfirmedWebRootEvent(transientRoot, root));
    assertEquals(start, history.reader.pendingWebMoveTime(7, start + 16));
    assertEquals(-1L, history.reader.pendingWebMoveTime(8, start + 16));
    assertEquals(-1L, history.reader.pendingWebMoveTime(7, start - 1));
    assertEquals(start, history.reader.pendingWebMoveTime(7, start + 500));
    assertEquals(-1L, history.reader.pendingWebMoveTime(7, start + 800));
    assertTrue(history.hasRecentPendingWebMove(7, start));
    AccessibilityNodeInfoCompat actualHeading = node();
    actualHeading.setHeading(true);
    AccessibilityEvent actual = webEvent(actualHeading, start);
    assertNotNull(history.matchFocusActionRecordFromEvent(actual));
    assertNull(history.getPendingWebFocusActionInfo());
    assertFalse(history.hasRecentPendingWebMove(7, start));
    transientRoot.recycle();
    actual.recycle();
  }

  @Test
  public void bothSwipeDirectionsKeepConfirmedElementAcrossTemporaryDocumentFocus() {
    for (int direction : new int[] {
        TraversalStrategy.SEARCH_FOCUS_FORWARD, TraversalStrategy.SEARCH_FOCUS_BACKWARD}) {
      history.clear();
      long start = SystemClock.uptimeMillis();
      NavigationAction action = new NavigationAction.Builder()
          .setAction(NavigationAction.DIRECTIONAL_NAVIGATION)
          .setTarget(NavigationTarget.TARGET_DEFAULT)
          .setDirection(direction).build();
      FocusActionInfo swipe = FocusActionInfo.builder()
          .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION).setNavigationAction(action).build();
      AccessibilityNodeInfoCompat pivot = node();
      pivot.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
      history.recordAfterFeedback(pivot, swipe, start, null, null);
      assertNotNull(history.reader.webReadingPosition(7, start));
      assertNull(history.reader.webReadingPosition(8, start));
      history.onPendingAccessibilityFocusActionOnWebElement(swipe, start, null, null, pivot);
      AccessibilityNodeInfoCompat root = node();
      root.setClassName("android.webkit.WebView");
      root.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
      AccessibilityEvent temporary = webEvent(root, start);
      assertNull(history.matchFocusActionRecordFromEvent(temporary));
      assertTrue(history.hasRecentPendingWebMove(7, start));
      assertEquals(pivot, history.reader.webReadingPosition(7, start).getFocusedNode());
      AccessibilityNodeInfoCompat next = node();
      AccessibilityEvent result = webEvent(next, start);
      assertNotNull(history.matchFocusActionRecordFromEvent(result));
      assertEquals(next, history.reader.webReadingPosition(7, start).getFocusedNode());
      assertNull(history.reader.webReadingPosition(7, start + 10_000));
      history.reader.onManualWebScroll(7, start);
      shadowOf(Looper.getMainLooper()).idle();
      assertNull(history.reader.webReadingPosition(7, start + 1));
      temporary.recycle();
      result.recycle();
    }
  }

  private static AccessibilityNodeInfoCompat webItem(String id) {
    AccessibilityNodeInfoCompat item = node();
    item.setUniqueId(id);
    item.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
    item.setHeading(true);
    item.getExtras().putString("AccessibilityNodeInfo.chromeRole", "heading");
    return item;
  }

  private FocusActionInfo webSwipe(int direction, int target) {
    return FocusActionInfo.builder().setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION)
        .setNavigationAction(new NavigationAction.Builder()
            .setAction(NavigationAction.DIRECTIONAL_NAVIGATION)
            .setTarget(target).setDirection(direction).build()).build();
  }

  private FocusActionRecord deliverWebItem(AccessibilityNodeInfoCompat item, long time) {
    AccessibilityEvent event = webEvent(item, time);
    try {
      return history.matchFocusActionRecordFromEvent(event);
    } finally {
      event.recycle();
    }
  }

  @Test
  public void oldItemCannotConsumeNextSwipeOrHeadingAndReversalStillWorks() {
    for (int target : new int[] {NavigationTarget.TARGET_DEFAULT, NavigationTarget.TARGET_HEADING}) {
      for (int direction : new int[] {
          TraversalStrategy.SEARCH_FOCUS_FORWARD, TraversalStrategy.SEARCH_FOCUS_BACKWARD}) {
        history.clear();
        long time = SystemClock.uptimeMillis();
        int reverse = direction == TraversalStrategy.SEARCH_FOCUS_FORWARD
            ? TraversalStrategy.SEARCH_FOCUS_BACKWARD : TraversalStrategy.SEARCH_FOCUS_FORWARD;
        FocusActionInfo swipe = webSwipe(direction, target);
        AccessibilityNodeInfoCompat a = webItem("first");
        AccessibilityNodeInfoCompat b = webItem("second");
        AccessibilityNodeInfoCompat c = webItem("third");
        history.onPendingAccessibilityFocusActionOnWebElement(swipe, time, null, null, a);
        assertNotNull(deliverWebItem(b, time));
        SystemClock.sleep(10);
        time = SystemClock.uptimeMillis();
        history.onPendingAccessibilityFocusActionOnWebElement(swipe, time, null, null, b);
        assertNull(deliverWebItem(a, time));
        assertTrue(history.hasRecentPendingWebMove(7, time));
        assertEquals("second", history.reader.webReadingPosition(7, time).getFocusedNode().getUniqueId());
        assertNotNull(deliverWebItem(c, time));
        assertFalse(history.hasRecentPendingWebMove(7, time));
        SystemClock.sleep(10);
        time = SystemClock.uptimeMillis();
        history.onPendingAccessibilityFocusActionOnWebElement(
            webSwipe(reverse, target), time, null, null, c);
        assertNotNull(deliverWebItem(b, time));
        assertEquals("second", history.reader.webReadingPosition(7, time).getFocusedNode().getUniqueId());
      }
    }
  }

  @Test
  public void webTraceRequiresDebugAndNeverCopiesPageText() {
    boolean enabled = LogUtils.isEnabled();
    try {
      history.clear();
      AccessibilityNodeInfoCompat item = webItem("private-id");
      item.setText("private text");
      LogUtils.setEnabled(false);
      history.reader.traceWebFocusChange(item, 100L, false);
      assertTrue(AccessibilityFocusActionHistory.webTraceSummary().isEmpty());
      LogUtils.setEnabled(true);
      history.reader.traceWebFocusChange(item, 200L, false);
      String trace = AccessibilityFocusActionHistory.webTraceSummary();
      assertTrue(trace.contains("WEB_FOCUS changed time=200"));
      assertFalse(trace.contains("private"));
      assertFalse(trace.contains("time=100"));
      history.clear();
      assertTrue(AccessibilityFocusActionHistory.webTraceSummary().isEmpty());
    } finally {
      LogUtils.setEnabled(enabled);
    }
  }

  @Test
  public void activationInvalidatesOrderAndDeferredPosition() {
    long time = SystemClock.uptimeMillis();
    FocusActionInfo swipe = webSwipe(TraversalStrategy.SEARCH_FOCUS_FORWARD,
        NavigationTarget.TARGET_DEFAULT);
    AccessibilityNodeInfoCompat a = webItem("a");
    AccessibilityNodeInfoCompat b = webItem("b");
    history.onPendingAccessibilityFocusActionOnWebElement(swipe, time, null, null, a);
    assertNotNull(deliverWebItem(b, time));
    history.reader.onWebActivation(7, time);
    shadowOf(Looper.getMainLooper()).idle();
    assertNull(history.reader.webReadingPosition(7, time));
    SystemClock.sleep(10);
    time = SystemClock.uptimeMillis();
    history.onPendingAccessibilityFocusActionOnWebElement(swipe, time, null, null, b);
    assertNotNull(deliverWebItem(a, time));
  }

  @Test
  public void webReplacementMustBeUniqueAmongSiblingsAndWithinBudget() {
    AccessibilityNodeInfoCompat before = node();
    before.setText("paragraph");
    before.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
    FocusActionRecord record = FocusActionRecord.createWithoutPath(before, actionInfo(), 10L, null);
    AccessibilityNodeInfoCompat parent = node();
    AccessibilityNodeInfoCompat after = node();
    after.setText("paragraph");
    after.setVisibleToUser(true);
    after.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
    shadowOf(parent.unwrap()).addChild(after.unwrap());
    assertNull(record.findWebReplacement(parent, 0L));
    assertEquals(after, record.findWebReplacement(parent, Long.MAX_VALUE));
    AccessibilityNodeInfoCompat duplicate = node();
    duplicate.setText("paragraph");
    duplicate.setVisibleToUser(true);
    duplicate.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
    shadowOf(parent.unwrap()).addChild(duplicate.unwrap());
    assertNull(record.findWebReplacement(parent, Long.MAX_VALUE));
  }

  @Test
  public void wrongRoleDoesNotConsumeHeadingMove() {
    long start = SystemClock.uptimeMillis();
    FocusActionInfo heading = FocusActionInfo.builder()
        .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION)
        .setNavigationAction(directionalWebAction(
            NavigationTarget.TARGET_HEADING, NavigationAction.DIRECTIONAL_NAVIGATION))
        .build();
    AccessibilityNodeInfoCompat pivot = node();
    pivot.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
    history.onPendingAccessibilityFocusActionOnWebElement(heading, start, null, null, pivot);
    AccessibilityNodeInfoCompat button = node();
    button.getExtras().putString("AccessibilityNodeInfo.chromeRole", "button");
    AccessibilityEvent intermediate = webEvent(button, start);
    assertNull(history.matchFocusActionRecordFromEvent(intermediate));
    assertTrue(history.hasRecentPendingWebMove(7, start));
    AccessibilityNodeInfoCompat next = node();
    next.setHeading(true);
    AccessibilityEvent result = webEvent(next, start);
    assertNotNull(history.matchFocusActionRecordFromEvent(result));
    assertFalse(history.hasRecentPendingWebMove(7, start));
    intermediate.recycle();
    result.recycle();
  }

  @Test
  public void deliberateEntryIntoWebDocumentCanConfirmRoot() {
    long start = SystemClock.uptimeMillis();
    FocusActionInfo entry = FocusActionInfo.builder()
        .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION)
        .setNavigationAction(directionalWebAction(
            NavigationTarget.TARGET_DEFAULT, NavigationAction.DIRECTIONAL_NAVIGATION))
        .build();
    history.onPendingAccessibilityFocusActionOnWebElement(entry, start, null, null, node());
    AccessibilityNodeInfoCompat root = node();
    root.setClassName("android.webkit.WebView");
    root.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
    AccessibilityEvent event = webEvent(root, start);
    assertNotNull(history.matchFocusActionRecordFromEvent(event));
    assertFalse(history.reader.isUnconfirmedWebRootEvent(event, root));
    event.recycle();
  }

  @Test
  public void webPivotRecoveryIncludesHeadingAndLinkButNotExplicitScrollOrJump() {
    for (int target : new int[] {
        NavigationTarget.TARGET_DEFAULT, NavigationTarget.TARGET_HEADING,
        NavigationTarget.TARGET_HTML_ELEMENT_HEADING_2, NavigationTarget.TARGET_LINK,
        NavigationTarget.TARGET_CONTROL}) {
      assertTrue(FocusProcessorForLogicalNavigation.canRecoverWebPivot(
          directionalWebAction(target, NavigationAction.DIRECTIONAL_NAVIGATION)));
    }
    for (int action : new int[] {NavigationAction.JUMP_TO_TOP, NavigationAction.JUMP_TO_BOTTOM,
        NavigationAction.SCROLL_FORWARD, NavigationAction.SCROLL_DOWN,
        NavigationAction.SCROLL_BACKWARD}) {
      assertFalse(FocusProcessorForLogicalNavigation.canRecoverWebPivot(
          directionalWebAction(NavigationTarget.TARGET_DEFAULT, action)));
    }
    assertFalse(FocusProcessorForLogicalNavigation.canRecoverWebPivot(
        directionalWebAction(NavigationTarget.TARGET_WINDOW, NavigationAction.DIRECTIONAL_NAVIGATION)));
  }

  @Test
  public void stablePaneIsNotRescannedAndPendingRetryIsBounded() {
    assertFalse(FocusManagerInternal.shouldSchedulePaneCheck(false, true, false, 10000));
    assertFalse(FocusManagerInternal.shouldSchedulePaneCheck(true, false, true, 10000));
    assertFalse(FocusManagerInternal.shouldSchedulePaneCheck(false, true, true, 149));
    assertTrue(FocusManagerInternal.shouldSchedulePaneCheck(false, true, true, 150));
    assertTrue(FocusManagerInternal.shouldSchedulePaneCheck(false, false, false, 0));
  }

  @Test
  public void pendingWebMoveRejectsEarlierOrForeignEvents() {
    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
    long start = SystemClock.uptimeMillis();
    history.onPendingAccessibilityFocusActionOnWebElement(actionInfo(), start, null, null, node());
    AccessibilityNodeInfoCompat foreign = node();
    foreign.setPackageName("other.app");
    assertNull(history.matchFocusActionRecordFromEvent(webEvent(foreign, start)));
    assertNull(history.matchFocusActionRecordFromEvent(webEvent(node(), start - 1)));
    assertNotNull(history.getPendingWebFocusActionInfo());
    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2501));
    assertNull(history.matchFocusActionRecordFromEvent(webEvent(node(), start)));
    assertNull(history.getPendingWebFocusActionInfo());
  }

  @Test
  public void earlierEventCannotStealNewerActionForTheSameNode() {
    AccessibilityNodeInfoCompat target = node();
    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
    long earlier = SystemClock.uptimeMillis();
    history.onAccessibilityFocusAction(target, actionInfo(), earlier, null, null);
    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(30));
    long later = SystemClock.uptimeMillis();
    history.onImmediateAccessibilityFocusAction(target, actionInfo(), later, null);
    AccessibilityEvent event =
        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    shadowOf(event).setSourceNode(target.unwrap());
    event.setEventTime(earlier - 1);
    assertNull(history.matchFocusActionRecordFromEvent(event));
    event.setEventTime(earlier);
    assertEquals(earlier, history.matchFocusActionRecordFromEvent(event).getActionTime());
    event.setEventTime(later);
    assertEquals(later, history.matchFocusActionRecordFromEvent(event).getActionTime());
    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2501));
    assertNull(history.matchFocusActionRecordFromEvent(event));
    event.recycle();
  }

  @Test
  public void clearedHistoryStaysEmptyWhenThePostedFocusRuns() {
    assertTrue(focusManager.performAccessibilityFocusActionInternal(node(), actionInfo(), null));
    assertNotNull(history.getLatestFocusActionRecordIncludingPending());
    history.clear();
    shadowOf(Looper.getMainLooper()).idle();
    assertNull(history.getLatestFocusActionRecordIncludingPending());
    assertNull(history.getLastRecordWindowIdentifier());
  }

  @Test
  public void webMatchIsImmediateAndFullHistoryWaitsForFeedback() {
    long start = SystemClock.uptimeMillis();
    AccessibilityNodeInfoCompat pivot = node();
    pivot.addAction(AccessibilityNodeInfoCompat.ACTION_NEXT_HTML_ELEMENT);
    focusManager.updateFocusHistory(pivot, actionInfo(), null, start);
    AccessibilityEvent event = webEvent(node(), start);
    assertNotNull(history.matchFocusActionRecordFromEvent(event));
    assertNull(history.getLastFocusActionRecord());
    assertTrue(history.getLatestFocusActionRecordIncludingPending().getReadyAncestorNodes().isEmpty());
    shadowOf(Looper.getMainLooper()).idle();
    assertNotNull(history.getLastFocusActionRecord());
    assertNotNull(history.matchFocusActionRecordFromEvent(event));
    event.recycle();
  }

  @Test
  public void lateWebRecordCannotReplaceMoreRecentFocus() {
    long now = SystemClock.uptimeMillis();
    history.recordAfterFeedback(node(), actionInfo(), now, null, null);
    history.recordAfterFeedback(node(), actionInfo(), now - 1, null, null);
    assertEquals(now, history.getLatestFocusActionRecordIncludingPending().getActionTime());
    shadowOf(Looper.getMainLooper()).idle();
    assertEquals(now, history.getLastFocusActionRecord().getActionTime());
    assertEquals(now, history.getLatestFocusActionRecordIncludingPending().getActionTime());
  }

  @Test
  public void matchingPendingRecordsDoNotReadMissingPaths() {
    FocusActionRecord pending = FocusActionRecord.createWithoutPath(node(), actionInfo(), 10L, null);
    FocusActionRecord copy = FocusActionRecord.copy(pending);
    assertEquals(pending, copy);
    assertTrue(copy.getReadyAncestorNodes().isEmpty());
    assertNotNull(copy.getNodePathDescription());
    assertNotNull(copy.getAncestorIdentityPath());
  }

  @Test
  public void hasInvalidOffscreenBounds_rejectsInvertedAndNegativeRects() {
    AccessibilityNodeInfoCompat slidingOffLeft = AccessibilityNodeInfoCompat.obtain();
    slidingOffLeft.setBoundsInScreen(new Rect(0, 1032, -235, 1311));
    assertTrue(FocusManagerInternal.hasInvalidOffscreenBounds(slidingOffLeft));

    AccessibilityNodeInfoCompat offscreenTop = AccessibilityNodeInfoCompat.obtain();
    offscreenTop.setBoundsInScreen(new Rect(10, -200, 100, -10));
    assertTrue(FocusManagerInternal.hasInvalidOffscreenBounds(offscreenTop));

    AccessibilityNodeInfoCompat defaultBounds = AccessibilityNodeInfoCompat.obtain();
    assertFalse(FocusManagerInternal.hasInvalidOffscreenBounds(defaultBounds));

    AccessibilityNodeInfoCompat visibleItem = AccessibilityNodeInfoCompat.obtain();
    visibleItem.setBoundsInScreen(new Rect(50, 200, 300, 450));
    assertFalse(FocusManagerInternal.hasInvalidOffscreenBounds(visibleItem));
  }

  @Test
  public void isInsidePagerContainer_detectsViewPagerAncestorOnly() {
    AccessibilityNodeInfo pager = AccessibilityNodeInfo.obtain();
    pager.setClassName("androidx.viewpager.widget.ViewPager");
    AccessibilityNodeInfo child = AccessibilityNodeInfo.obtain();
    child.setClassName("android.widget.TextView");
    shadowOf(pager).addChild(child);

    assertTrue(FocusManagerInternal.isInsidePagerContainer(AccessibilityNodeInfoCompat.wrap(child)));

    AccessibilityNodeInfo list = AccessibilityNodeInfo.obtain();
    list.setClassName("android.widget.LinearLayout");
    AccessibilityNodeInfo normalChild = AccessibilityNodeInfo.obtain();
    normalChild.setClassName("android.widget.TextView");
    shadowOf(list).addChild(normalChild);

    assertFalse(
        FocusManagerInternal.isInsidePagerContainer(AccessibilityNodeInfoCompat.wrap(normalChild)));
  }

  @Test
  public void userIntentFocusGuard_suppressesSameWindowSyncIncludingUnrelatedEditText() {
    AccessibilityNodeInfoCompat touched = node();
    long t0 = SystemClock.uptimeMillis();
    assertTrue(
        focusManager.performAccessibilityFocusActionInternal(
            touched,
            FocusActionInfo.builder().setSourceAction(FocusActionInfo.TOUCH_EXPLORATION).build(),
            null));

    AccessibilityNodeInfoCompat sameWindowBanner = node();
    assertTrue(focusManager.shouldSuppressInputFocusSyncForUserIntent(sameWindowBanner, t0 + 200L));
    assertTrue(
        focusManager.shouldSuppressInputFocusSyncForUserIntent(
            sameWindowBanner, t0 + FocusManagerInternal.USER_INTENT_FOCUS_GUARD_MS));
    assertFalse(
        focusManager.shouldSuppressInputFocusSyncForUserIntent(
            sameWindowBanner, t0 + FocusManagerInternal.USER_INTENT_FOCUS_GUARD_MS + 1L));

    AccessibilityNodeInfo editableInfo = AccessibilityNodeInfo.obtain();
    editableInfo.setPackageName("com.example.chat");
    editableInfo.setEditable(true);
    editableInfo.setFocused(true);
    AccessibilityWindowInfo sameWin = new AccessibilityWindowInfo();
    shadowOf(sameWin).setId(7);
    shadowOf(editableInfo).setAccessibilityWindowInfo(sameWin);
    AccessibilityNodeInfoCompat unrelatedEdit = AccessibilityNodeInfoCompat.wrap(editableInfo);
    assertTrue(focusManager.shouldSuppressInputFocusSyncForUserIntent(unrelatedEdit, t0 + 100L));

    AccessibilityNodeInfo otherWinInfo = AccessibilityNodeInfo.obtain();
    otherWinInfo.setPackageName("com.example.other");
    AccessibilityWindowInfo otherWin = new AccessibilityWindowInfo();
    shadowOf(otherWin).setId(99);
    shadowOf(otherWinInfo).setAccessibilityWindowInfo(otherWin);
    assertFalse(
        focusManager.shouldSuppressInputFocusSyncForUserIntent(
            AccessibilityNodeInfoCompat.wrap(otherWinInfo), t0 + 100L));

    assertTrue(
        focusManager.performAccessibilityFocusActionInternal(
            unrelatedEdit,
            FocusActionInfo.builder().setSourceAction(FocusActionInfo.TOUCH_EXPLORATION).build(),
            null));
    assertFalse(focusManager.shouldSuppressInputFocusSyncForUserIntent(unrelatedEdit, t0 + 100L));
  }

  @Test
  public void shouldSuppressUnrelatedInputFocusFallback_protectsListFromEditTextHijack() {
    AccessibilityNodeInfoCompat listItem =
        AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain());
    listItem.setClassName("android.view.ViewGroup");
    listItem.setEditable(false);

    AccessibilityNodeInfoCompat composer =
        AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain());
    composer.setClassName("android.widget.EditText");
    composer.setEditable(true);

    assertTrue(
        FocusManagerInternal.shouldSuppressUnrelatedInputFocusFallback(
            FocusActionInfo.SYNCED_INPUT_FOCUS, true, listItem, composer));
    assertFalse(
        FocusManagerInternal.shouldSuppressUnrelatedInputFocusFallback(
            FocusActionInfo.SYNCED_INPUT_FOCUS, false, listItem, composer));
    assertFalse(
        FocusManagerInternal.shouldSuppressUnrelatedInputFocusFallback(
            FocusActionInfo.SYNCED_INPUT_FOCUS, true, composer, composer));
    assertFalse(
        FocusManagerInternal.shouldSuppressUnrelatedInputFocusFallback(
            FocusActionInfo.RESTORED_LAST_FOCUS, true, listItem, composer));
  }

  @Test
  public void shouldSuppressPostScrollFallbackFocus_protectsListFromUnrelatedEditTextJump() {
    // After a scroll on the current screen, do not jump to an unrelated EditText (SYNCED_INPUT_FOCUS),
    // requested initial node, or first focusable node.
    assertTrue(
        FocusManagerInternal.shouldSuppressPostScrollFallbackFocus(
            FocusActionInfo.SYNCED_INPUT_FOCUS, true, true));
    assertTrue(
        FocusManagerInternal.shouldSuppressPostScrollFallbackFocus(
            FocusActionInfo.REQUESTED_INITIAL_NODE, true, true));
    assertTrue(
        FocusManagerInternal.shouldSuppressPostScrollFallbackFocus(
            FocusActionInfo.FIRST_FOCUSABLE_NODE, true, true));

    // Restoring the exact last focused node must still be allowed even right after a scroll.
    assertFalse(
        FocusManagerInternal.shouldSuppressPostScrollFallbackFocus(
            FocusActionInfo.RESTORED_LAST_FOCUS, true, true));

    // On a new screen (not yet focused since screen change) or without a recent scroll, normal
    // fallback focus restoration must still work.
    assertFalse(
        FocusManagerInternal.shouldSuppressPostScrollFallbackFocus(
            FocusActionInfo.SYNCED_INPUT_FOCUS, false, true));
    assertFalse(
        FocusManagerInternal.shouldSuppressPostScrollFallbackFocus(
            FocusActionInfo.SYNCED_INPUT_FOCUS, true, false));
  }

  @Test
  public void findInitialFocusFromTargetWindowRoot_skipsTitleAndNonEditableInputFocusKeepsUpButton() {
    AccessibilityWindowInfo window = new AccessibilityWindowInfo();
    shadowOf(window).setId(15);
    shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
    shadowOf(window).setActive(true);
    shadowOf(window).setFocused(true);
    shadowOf(window).setBoundsInScreen(new Rect(0, 0, 1080, 2340));

    AccessibilityNodeInfo root = AccessibilityNodeInfo.obtain();
    root.setPackageName("com.example.app");
    root.setClassName("android.widget.FrameLayout");
    root.setVisibleToUser(true);
    root.setBoundsInScreen(new Rect(0, 0, 1080, 2340));
    shadowOf(root).setAccessibilityWindowInfo(window);
    shadowOf(window).setRoot(root);

    AccessibilityNodeInfo title = AccessibilityNodeInfo.obtain();
    title.setPackageName("com.example.app");
    title.setClassName("android.widget.TextView");
    title.setText("Cài đặt");
    title.setVisibleToUser(true);
    title.setEnabled(true);
    title.setFocusable(false);
    title.setClickable(false);
    title.setBoundsInScreen(new Rect(200, 0, 800, 120));
    shadowOf(title).setAccessibilityWindowInfo(window);
    shadowOf(root).addChild(title);

    AccessibilityNodeInfo upButton = AccessibilityNodeInfo.obtain();
    upButton.setPackageName("com.example.app");
    upButton.setClassName("android.widget.ImageButton");
    upButton.setContentDescription("Quay lại");
    upButton.setVisibleToUser(true);
    upButton.setEnabled(true);
    upButton.setFocusable(true);
    upButton.setClickable(true);
    upButton.setBoundsInScreen(new Rect(0, 0, 120, 120));
    shadowOf(upButton).setAccessibilityWindowInfo(window);
    shadowOf(root).addChild(upButton);

    AccessibilityNodeInfo nonEditableFocused = AccessibilityNodeInfo.obtain();
    nonEditableFocused.setPackageName("com.example.app");
    nonEditableFocused.setClassName("android.widget.Button");
    nonEditableFocused.setText("Nút khác");
    nonEditableFocused.setVisibleToUser(true);
    nonEditableFocused.setEnabled(true);
    nonEditableFocused.setFocusable(true);
    nonEditableFocused.setClickable(true);
    nonEditableFocused.setFocused(true);
    nonEditableFocused.setBoundsInScreen(new Rect(0, 300, 500, 450));
    shadowOf(nonEditableFocused).setAccessibilityWindowInfo(window);
    shadowOf(root).addChild(nonEditableFocused);

    com.google.android.accessibility.utils.input.WindowsDelegate windows =
        new com.google.android.accessibility.utils.input.WindowsDelegate() {
          @Override
          public CharSequence getWindowTitle(int windowId) {
            return "Cài đặt";
          }

          @Override
          public CharSequence getAccessibilityPaneTitle(int windowId) {
            return "";
          }

          @Override
          public boolean isSplitScreenMode(int displayId) {
            return false;
          }

          @Override
          public boolean hasAccessibilityPane(int windowId) {
            return false;
          }
        };

    com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenState state =
        new com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenState(
            windows, window, SystemClock.uptimeMillis());
    AtomicInteger type = new AtomicInteger(FocusActionInfo.UNDEFINED);
    FocusFinder finder =
        new FocusFinder(service) {
          @Override
          public AccessibilityNodeInfoCompat findFocusCompat(int focusType) {
            if (focusType == AccessibilityNodeInfo.FOCUS_INPUT) {
              return AccessibilityNodeInfoCompat.wrap(nonEditableFocused);
            }
            return null;
          }
        };

    AccessibilityNodeInfoCompat result =
        FocusManagerInternal.findInitialFocusFromTargetWindowRoot(
            service, AccessibilityNodeInfoCompat.wrap(root), state, history.reader, finder, type);
    assertNotNull(result);
    assertEquals("Quay lại", result.getContentDescription().toString());
    assertEquals(FocusActionInfo.FIRST_FOCUSABLE_NODE, type.get());
  }

  @Test
  public void ensureFocusOnScreen_allowsSilentRecoveryAfterSkipRefocusCooldown() {
    screenStateMonitor.setWindowsDelegate(
        new com.google.android.accessibility.utils.input.WindowsDelegate() {
          @Override
          public CharSequence getWindowTitle(int windowId) {
            return "Chat";
          }

          @Override
          public CharSequence getAccessibilityPaneTitle(int windowId) {
            return "";
          }

          @Override
          public boolean isSplitScreenMode(int displayId) {
            return false;
          }

          @Override
          public boolean hasAccessibilityPane(int windowId) {
            return false;
          }
        });
    driveStableScreenState();
    focusManager.setActorState(
        new com.google.android.accessibility.talkback.ActorStateWritable(
            null, null, null, null, history.reader, null, null, null, null, null, null, null, null,
            null));
    java.util.List<FocusActionInfo> emitted = new java.util.ArrayList<>();
    focusManager.setPipeline(
        feedback -> {
          if (feedback.failovers().size() > 0 && feedback.failovers().get(0).focus() != null) {
            emitted.add(feedback.failovers().get(0).focus().focusActionInfo());
          }
          return true;
        });

    AccessibilityWindowInfo window = new AccessibilityWindowInfo();
    shadowOf(window).setId(7);
    shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
    shadowOf(window).setActive(true);
    shadowOf(window).setBoundsInScreen(new Rect(0, 0, 1080, 2340));

    AccessibilityNodeInfo root = AccessibilityNodeInfo.obtain();
    root.setPackageName("com.example.chat");
    root.setClassName("android.widget.FrameLayout");
    root.setVisibleToUser(true);
    root.setBoundsInScreen(new Rect(0, 0, 1080, 2340));
    shadowOf(root).setAccessibilityWindowInfo(window);
    shadowOf(root).setRefreshReturnValue(true);
    shadowOf(window).setRoot(root);

    AccessibilityNodeInfo item = AccessibilityNodeInfo.obtain();
    item.setPackageName("com.example.chat");
    item.setClassName("android.widget.Button");
    item.setText("Tin nhắn");
    item.setVisibleToUser(true);
    item.setEnabled(true);
    item.setFocusable(true);
    item.setClickable(true);
    item.setBoundsInScreen(new Rect(0, 200, 1080, 350));
    shadowOf(item).setAccessibilityWindowInfo(window);
    shadowOf(item).setRefreshReturnValue(true);
    shadowOf(root).addChild(item);

    long t0 = SystemClock.uptimeMillis();
    history.onAccessibilityFocusAction(
        AccessibilityNodeInfoCompat.wrap(item),
        FocusActionInfo.builder().setSourceAction(FocusActionInfo.ENSURE_ON_SCREEN).build(),
        t0,
        screenStateMonitor.state.getStableScreenState());

    assertTrue(focusManager.ensureAccessibilityFocusOnScreen(null));
    assertEquals(1, emitted.size());
    assertFalse(emitted.get(0).forceMuteFeedback);

    assertFalse(focusManager.ensureAccessibilityFocusOnScreen(null));

    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1600));
    assertTrue(focusManager.ensureAccessibilityFocusOnScreen(null));
    assertEquals(2, emitted.size());
    assertTrue(emitted.get(1).forceMuteFeedback);
  }

  @Test
  public void userIntentFocusGuard_suppressesAppEditTextSyncWhileFocusRemainsInOnscreenIme() {
    AccessibilityWindowInfo imeWindow = new AccessibilityWindowInfo();
    shadowOf(imeWindow).setId(25);
    shadowOf(imeWindow).setType(AccessibilityWindowInfo.TYPE_INPUT_METHOD);
    shadowOf(imeWindow).setBoundsInScreen(new Rect(0, 1400, 1080, 2340));

    AccessibilityNodeInfo imeKeyInfo = AccessibilityNodeInfo.obtain();
    imeKeyInfo.setPackageName("com.google.android.inputmethod.latin");
    imeKeyInfo.setClassName("android.widget.Button");
    imeKeyInfo.setText("1");
    imeKeyInfo.setVisibleToUser(true);
    shadowOf(imeKeyInfo).setAccessibilityWindowInfo(imeWindow);
    AccessibilityNodeInfoCompat imeKey = AccessibilityNodeInfoCompat.wrap(imeKeyInfo);

    AccessibilityWindowInfo appWindow = new AccessibilityWindowInfo();
    shadowOf(appWindow).setId(7);
    shadowOf(appWindow).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
    shadowOf(appWindow).setBoundsInScreen(new Rect(0, 0, 1080, 1400));

    AccessibilityNodeInfo pinBox2Info = AccessibilityNodeInfo.obtain();
    pinBox2Info.setPackageName("com.bplus.vtpay");
    pinBox2Info.setClassName("android.widget.EditText");
    pinBox2Info.setEditable(true);
    pinBox2Info.setFocused(true);
    shadowOf(pinBox2Info).setAccessibilityWindowInfo(appWindow);
    AccessibilityNodeInfoCompat pinBox2 = AccessibilityNodeInfoCompat.wrap(pinBox2Info);

    service.windows = java.util.Arrays.asList(appWindow, imeWindow);
    long t0 = SystemClock.uptimeMillis();
    assertTrue(
        focusManager.performAccessibilityFocusActionInternal(
            imeKey,
            FocusActionInfo.builder().setSourceAction(FocusActionInfo.TOUCH_EXPLORATION).build(),
            null));

    assertTrue(
        focusManager.shouldSuppressInputFocusSyncForUserIntent(
            pinBox2, t0 + FocusManagerInternal.USER_INTENT_FOCUS_GUARD_MS + 2000L));

    service.windows = java.util.Collections.singletonList(appWindow);
    assertFalse(
        focusManager.shouldSuppressInputFocusSyncForUserIntent(
            pinBox2, t0 + FocusManagerInternal.USER_INTENT_FOCUS_GUARD_MS + 2500L));
  }

  @Test
  public void userIntentClickGuard_suppressesSameWindowEditTextSyncWhileClickedKeyStaysVisible() {
    AccessibilityWindowInfo appWindow = new AccessibilityWindowInfo();
    shadowOf(appWindow).setId(7);
    shadowOf(appWindow).setType(AccessibilityWindowInfo.TYPE_APPLICATION);

    AccessibilityNodeInfo key1Info = AccessibilityNodeInfo.obtain();
    key1Info.setPackageName("com.bplus.vtpay");
    key1Info.setClassName("android.widget.Button");
    key1Info.setText("1");
    key1Info.setVisibleToUser(true);
    key1Info.setClickable(true);
    shadowOf(key1Info).setAccessibilityWindowInfo(appWindow);
    shadowOf(key1Info).setRefreshReturnValue(true);
    AccessibilityNodeInfoCompat key1 = AccessibilityNodeInfoCompat.wrap(key1Info);

    AccessibilityNodeInfo pinBox2Info = AccessibilityNodeInfo.obtain();
    pinBox2Info.setPackageName("com.bplus.vtpay");
    pinBox2Info.setClassName("android.widget.EditText");
    pinBox2Info.setEditable(true);
    pinBox2Info.setFocused(true);
    shadowOf(pinBox2Info).setAccessibilityWindowInfo(appWindow);
    AccessibilityNodeInfoCompat pinBox2 = AccessibilityNodeInfoCompat.wrap(pinBox2Info);

    long t0 = SystemClock.uptimeMillis();
    focusManager.recordUserIntentClick(key1, t0);

    assertTrue(focusManager.shouldSuppressInputFocusSyncForUserIntent(pinBox2, t0 + 200L));
    assertTrue(
        focusManager.shouldSuppressInputFocusSyncForUserIntent(
            pinBox2, t0 + FocusManagerInternal.USER_INTENT_CLICK_GUARD_MS));
    assertFalse(
        focusManager.shouldSuppressInputFocusSyncForUserIntent(
            pinBox2, t0 + FocusManagerInternal.USER_INTENT_CLICK_GUARD_MS + 1L));

    shadowOf(key1Info).setRefreshReturnValue(false);
    assertFalse(focusManager.shouldSuppressInputFocusSyncForUserIntent(pinBox2, t0 + 200L));
    }
  
      @Test
    public void isSelectedTabNode_matchesOnlySelectedTabViewsOrChildrenInsideTabBars() {
    AccessibilityNodeInfo tabView = AccessibilityNodeInfo.obtain();
    tabView.setClassName("com.google.android.material.tabs.TabLayout$TabView");
    tabView.setSelected(true);
    assertTrue(FocusManagerInternal.isSelectedTabNode(AccessibilityNodeInfoCompat.wrap(tabView)));

    tabView.setSelected(false);
    assertFalse(FocusManagerInternal.isSelectedTabNode(AccessibilityNodeInfoCompat.wrap(tabView)));

    AccessibilityNodeInfo tabLayout = AccessibilityNodeInfo.obtain();
    tabLayout.setClassName("com.google.android.material.tabs.TabLayout");
    AccessibilityNodeInfo tabChild = AccessibilityNodeInfo.obtain();
    tabChild.setClassName("android.widget.TextView");
    tabChild.setSelected(true);
    shadowOf(tabLayout).addChild(tabChild);
    assertTrue(FocusManagerInternal.isSelectedTabNode(AccessibilityNodeInfoCompat.wrap(tabChild)));

    AccessibilityNodeInfo container = AccessibilityNodeInfo.obtain();
    container.setClassName("android.widget.LinearLayout");
    AccessibilityNodeInfo regularText = AccessibilityNodeInfo.obtain();
    regularText.setClassName("android.widget.TextView");
    regularText.setSelected(true);
    shadowOf(container).addChild(regularText);
    assertFalse(
        FocusManagerInternal.isSelectedTabNode(AccessibilityNodeInfoCompat.wrap(regularText)));
    assertFalse(FocusManagerInternal.isSelectedTabNode(null));
  }
}
