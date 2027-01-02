/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.google.android.accessibility.talkback.focusmanagement;

import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_LEFT;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP;
import static com.google.android.accessibility.talkback.Constants.CLANK_PACKAGE_NAME;
import static com.google.android.accessibility.talkback.flags.FeatureFlagReader.getSuccessAutoScrollPercentageThreshold;
import static com.google.android.accessibility.talkback.focusmanagement.NavigationTarget.TARGET_SEARCH;
import static com.google.android.accessibility.utils.AccessibilityEventUtils.DELTA_UNDEFINED;
import static com.google.android.accessibility.utils.AccessibilityNodeInfoUtils.FILTER_AUTO_SCROLL;
import static com.google.android.accessibility.utils.AccessibilityNodeInfoUtils.FILTER_SCROLLABLE_GRID;
import static com.google.android.accessibility.utils.AccessibilityNodeInfoUtils.FILTER_SHOULD_FOCUS;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;
import static com.google.android.accessibility.utils.Role.ROLE_FLOATING_ACTION_BUTTON;
import static com.google.android.accessibility.utils.monitor.InputModeTracker.INPUT_MODE_KEYBOARD;
import static com.google.android.accessibility.utils.monitor.InputModeTracker.INPUT_MODE_TOUCH;
import static com.google.android.accessibility.utils.output.ScrollActionRecord.AutoScrollSuccessChecker;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_BACKWARD;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_DOWN;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_FORWARD;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_LEFT;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_RIGHT;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_UP;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Trace;
import android.text.TextUtils;
import android.util.Log;
import android.util.DisplayMetrics;
import android.util.Pair;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.annotation.IntDef;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionItemInfoCompat;
import androidx.core.view.accessibility.AccessibilityWindowInfoCompat;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.actor.FocusManagerInternal;
import com.google.android.accessibility.talkback.actor.search.StringMatcher;
import com.google.android.accessibility.talkback.actor.search.UniversalSearchActor;
import com.google.android.accessibility.talkback.collapse.CollapseEngine;
import com.google.android.accessibility.talkback.compositor.Compositor.TextComposer;
import com.google.android.accessibility.talkback.compositor.GlobalVariables;
import com.google.android.accessibility.talkback.eventprocessor.ProcessorAccessibilityHints;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget.TargetType;
import com.google.android.accessibility.talkback.focusmanagement.action.NavigationAction;
import com.google.android.accessibility.talkback.gesture.PdfViewSwipe;
import com.google.android.accessibility.talkback.selector.VerticalNavigation;
import com.google.android.accessibility.talkback.screenelements.ScreenElements;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenState;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenStateMonitor;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionRecord;
import com.google.android.accessibility.talkback.utils.LinkUtils;
import com.google.android.accessibility.talkback.utils.TalkbackFeatureSupport;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.AccessibilityNode;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils;
import com.google.android.accessibility.utils.AccessibilityWindowInfoUtils;
import com.google.android.accessibility.utils.BuildVersionUtils;
import com.google.android.accessibility.utils.DisplayUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.Filter;
import com.google.android.accessibility.utils.FocusFinder;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.NodeActionFilter;
import com.google.android.accessibility.utils.NodeOverrides;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Performance.PreparedSpeechWork;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.Role.RoleName;
import com.google.android.accessibility.utils.ScrollableNodeInfo;
import com.google.android.accessibility.utils.SettingsUtils;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.accessibility.utils.WindowUtils;
import com.google.android.accessibility.utils.input.CursorGranularity;
import com.google.android.accessibility.utils.input.ScrollEventInterpreter.ScrollTimeout;
import com.google.android.accessibility.utils.monitor.CollectionState;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.ScrollActionRecord;
import com.google.android.accessibility.utils.output.ScrollActionRecord.UserAction;
import com.google.android.accessibility.utils.output.SpeechController;
import com.google.android.accessibility.utils.traversal.GridTraversalManager;
import com.google.android.accessibility.utils.traversal.OrderedTraversalStrategy;
import com.google.android.accessibility.utils.traversal.OrderedTraversalStrategyConfig;
import com.google.android.accessibility.utils.traversal.SimpleTraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalBudget;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategy.SearchDirection;
import com.google.android.accessibility.utils.traversal.TraversalStrategy.SearchDirectionOrUnknown;
import com.google.android.accessibility.utils.traversal.TraversalStrategyUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Handles the use case of logical navigation actions. */
public class FocusProcessorForLogicalNavigation {
  // The direction of the last move to the next or previous item, which the next move most likely
  // takes too.
  private @SearchDirection int lastLogicalDirection = TraversalStrategy.SEARCH_FOCUS_FORWARD;

  /** When {@link #lastLogicalDirection} was set, in {@link SystemClock#uptimeMillis()}. */
  private long lastLogicalDirectionUptime;

  /** Whether a move to the previous item happened less than {@code withinMs} ago. */
  boolean movedBackwardWithin(long withinMs) {
    return lastLogicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD
        && SystemClock.uptimeMillis() - lastLogicalDirectionUptime < withinMs;
  }


  ///////////////////////////////////////////////////////////////////////////////////////////////
  // Constants

  private static final String TAG = "FocusProcessor-LogicalNav";

  private static final Filter<AccessibilityNodeInfoCompat>
      SCROLLABLE_ROLE_FILTER_FOR_DIRECTION_NAVIGATION = FILTER_AUTO_SCROLL;

  private static final Filter<AccessibilityNodeInfoCompat>
      SCROLLABLE_ROLE_FILTER_FOR_SCROLL_GESTURE =
          AccessibilityNodeInfoUtils.FILTER_SCROLLABLE.and(
              new Filter<AccessibilityNodeInfoCompat>() {
                @Override
                public boolean accept(AccessibilityNodeInfoCompat node) {
                  @RoleName int role = Role.getRole(node);
                  return (role != Role.ROLE_SEEK_CONTROL)
                      && (role != Role.ROLE_DATE_PICKER)
                      && (role != Role.ROLE_TIME_PICKER);
                }
              });

  ///////////////////////////////////////////////////////////////////////////////////////////////
  // Member variables

  /** Filters target window when performing window navigation with keyboard shortcuts. */
  @VisibleForTesting public final Filter<AccessibilityWindowInfo> filterWindowForWindowNavigation;

  private final AccessibilityService service;
  private final FocusFinder focusFinder;
  private ActorState actorState;
  private final ScreenStateMonitor.State screenState;
  private final UniversalSearchActor.State searchState;
  private Pipeline.FeedbackReturner pipeline;
  private final boolean isWindowNavigationSupported;

  // Whether the previous navigation action reaches the edge of the window, reset the value after
  // successfully finding the focus.
  private boolean reachEdge = false;
  private int confirmedEdgeWindowId = AccessibilityWindowInfoUtils.WINDOW_ID_NONE;
  private int confirmedEdgeDirection = TraversalStrategy.SEARCH_FOCUS_UNKNOWN;
  private long confirmedEdgeRevision = -1L;
  private @Nullable AccessibilityNodeInfoCompat confirmedEdgePivot;

  private void clearConfirmedEdge() {
    confirmedEdgeWindowId = AccessibilityWindowInfoUtils.WINDOW_ID_NONE;
    confirmedEdgeDirection = TraversalStrategy.SEARCH_FOCUS_UNKNOWN;
    confirmedEdgeRevision = -1L;
    confirmedEdgePivot = null;
  }

  private void rememberConfirmedEdge(
      @Nullable AccessibilityNodeInfoCompat pivot, int searchDirection) {
    if (pivot == null) {
      clearConfirmedEdge();
      return;
    }
    int windowId = pivot.getWindowId();
    if (windowId == AccessibilityWindowInfoUtils.WINDOW_ID_NONE) {
      clearConfirmedEdge();
      return;
    }
    confirmedEdgeWindowId = windowId;
    confirmedEdgeDirection = searchDirection;
    confirmedEdgeRevision = TraversalTreeCache.revision();
    confirmedEdgePivot = pivot;
  }

  private boolean isConfirmedEdge(
      @Nullable AccessibilityNodeInfoCompat pivot, int searchDirection) {
    if (!reachEdge || pivot == null) {
      return false;
    }
    int windowId = pivot.getWindowId();
    return windowId != AccessibilityWindowInfoUtils.WINDOW_ID_NONE
        && windowId == confirmedEdgeWindowId
        && searchDirection == confirmedEdgeDirection
        && TraversalTreeCache.revision() == confirmedEdgeRevision
        && !TraversalTreeCache.hasChangedSinceBuild(windowId)
        && pivot.equals(confirmedEdgePivot);
  }

  private static boolean wrapAround = true;
  private static final int MAX_WRAP_SCROLL_STEPS = 25;

  /** The last node that was scrolled while navigating with native macro granularity. */
  private @Nullable AccessibilityNodeInfoCompat lastScrolledNodeForNativeMacroGranularity;

  /** The instance of the running service, for {@link #swipeScrollPending()}. Main thread. */
  private static @Nullable FocusProcessorForLogicalNavigation current;

  /** Callback to handle scroll success or failure. */
  private @Nullable AutoScrollCallback scrollCallback;

  private static final long ORDER_BUILD_BUDGET_MS = 25;
  private static final long ORDER_BUILD_FOREGROUND_BUDGET_MS = 45;

  private TraversalStrategy buildBoundedLogicalStrategy(
      AccessibilityNodeInfoCompat root, @SearchDirection int direction, long budgetMs) {
    if (!TraversalStrategyUtils.isLogicalDirection(direction)) {
      return TraversalStrategyUtils.getTraversalStrategy(root, focusFinder, direction);
    }
    long deadline = SystemClock.uptimeMillis() + budgetMs;
    boolean[] timedOut = new boolean[1];
    OrderedTraversalStrategy ordered =
        new OrderedTraversalStrategy(
            root,
            () -> {
              if (SystemClock.uptimeMillis() >= deadline) {
                timedOut[0] = true;
                return true;
              }
              return false;
            });
    if (timedOut[0]) {
      return new SimpleTraversalStrategy();
    }
    return ordered;
  }

  /** Set while searching again after showing an off-screen item, so it is tried only once. */
  private boolean revealingOffscreen;

  // System-wide fast reveal for already-attached off-screen list items (ACTION_SHOW_ON_SCREEN).
  private static final int ATTACHED_REVEAL_MAX_NODES = 250;
  private static final long ATTACHED_REVEAL_POLL_MS = 8;
  private static final int ATTACHED_REVEAL_MAX_POLLS = 15;

  /** Most items that previous container steps back over to reach the start of a container. */
  private static final int MAX_CONTAINER_START_STEPS = 500;

  // Unified handler for scroll tracking and settle verification.
  private final Handler earlyScrollCheckHandler = new Handler(Looper.getMainLooper());
  private static final long SETTLE_CHECK_MS = 32;
  private static final int SETTLE_CHECKS = 12;
  private static final int FILLS_LIST_SETTLE_CHECKS = 6;
  private static final long FILLS_LIST_QUIET_MS = 16L;
  private static final long MAX_AUTO_SCROLL_SETTLE_MS = 120L;
  private static final long MAX_FILLS_LIST_SETTLE_MS = 32L;
  private int navigationSerial;

  // A consumed scroll callback can still have its focus search posted for the next frame.

  /** The serial of a scroll search still to run, or -1. */
  private int pendingScrollSearchSerial = -1;

  // The scroll events of any window, counted on the main thread: when the last arrived, how many
  // have, how far the last two moved, and their vertical deltas added up.
  private static long lastScrollEventUptime;
  private static int scrollEventCount;
  private static int lastScrollStep;
  private static int previousScrollStep;
  private static int scrollDeltaSumY;

  /** When the last auto scroll for a navigation started, in {@link SystemClock#uptimeMillis()}. */
  private long lastAutoScrollUptime;
  private int scrollNavigationSerial;

  /** The scroll whose list a node is being followed for, which decides when to search. */
  private @Nullable AutoScrollCallback trackedCallback;

  /** Immediate wakeup callback for the active {@link #trackScroll} loop on scroll events. */
  private static @Nullable Runnable activeScrollWakeup;

  /** Whether the list had sent no scroll event for a while when the last auto scroll started. */
  private boolean scrollStartedQuiet;

  /** Whether following a node has shown that the list of the last auto scroll has slowed down. */
  private boolean listSettled;

  /** {@link #scrollEventCount} and {@link #scrollDeltaSumY} when that scroll started. */
  private int scrollStartEventCount;

  private int scrollStartDeltaSumY;

  /** Whether the list of the last auto scroll is known to scroll a page in one scroll event. */
  private boolean scrollOfOneEventList;

  /** Whether the last auto scroll was a jump to a row, which can leave the pivot in place. */
  private boolean lastScrollWasJump;

  /** When the action of the last auto scroll returned, in {@link SystemClock#uptimeMillis()}. */
  private long scrollActionReturnedUptime;

  /** Where the pivot of the last auto scroll was when that scroll started. */
  private final Rect pivotBoundsAtScrollStart = new Rect();

  /** The list of the last auto scroll, when it is known to scroll a page in one scroll event. */
  private @Nullable AccessibilityNodeInfoCompat oneEventScrollList;

  /** The row that the swipe in progress started from, read when its first scroll started. */
  private @Nullable ListRow swipePivotRow;

  /** The last list whose items showed whether its indexes run up the screen. */
  private @Nullable AccessibilityNodeInfoCompat listWithKnownOrder;

  /** Whether the indexes of {@link #listWithKnownOrder} run up the screen. */
  private boolean listWithKnownOrderRunsUpward;

  // While a scroll made for navigation goes on, scroll events of other windows, such as a ticker in
  // the notification shade or another app on a split screen, don't tell whether its list moves.
  private static final long OWN_WINDOW_MS = 2000;
  private static int scrollWindowId = -1;
  private static long scrollWindowSetUptime;

  /** Notes the window of a list that navigation has just scrolled. */
  static void noteScrollWindow(int windowId) {
    scrollWindowId = windowId;
    scrollWindowSetUptime = SystemClock.uptimeMillis();
  }

  /**
   * Whether a scroll event of window {@code eventWindowId}, at {@code now}, is left out while the
   * list of window {@code scrollWindow}, scrolled at {@code scrollWindowSet}, is followed.
   */
  @VisibleForTesting
  static boolean isOtherWindowScroll(
      int eventWindowId, int scrollWindow, long scrollWindowSet, long now) {
    return scrollWindow >= 0
        && eventWindowId >= 0
        && eventWindowId != scrollWindow
        && now - scrollWindowSet < OWN_WINDOW_MS;
  }

  private record NativeScrollPosition(AccessibilityNodeInfo source, long time, int y, int maxY) {}
  private static @Nullable NativeScrollPosition nativeScrollPosition;

  public static void clearNativeScrollPosition() {
    nativeScrollPosition = null;
  }

  private record VisibleRange(
      AccessibilityNodeInfoCompat list, int first, int last, int total, int x, int y) {}

  private @Nullable VisibleRange priorRange;
  private @Nullable VisibleRange observedRange;
  private boolean observedRangeChange;

  private void noteRange(AccessibilityEvent event, ScrollTrack track) {
    if (scrollCallback != track.callback || event.getFromIndex() < 0
        || event.getToIndex() < event.getFromIndex()
        || event.getToIndex() >= event.getItemCount()) return;
    VisibleRange range = new VisibleRange(track.scrollable, event.getFromIndex(), event.getToIndex(),
        event.getItemCount(), event.getScrollX(), event.getScrollY());
    if (observedRange != null && !observedRange.equals(range)) observedRangeChange = true;
    observedRange = range;
  }

  static boolean repeatedStillRange(int attempt, boolean unchanged, int dy, boolean moved) {
    return attempt > 0 && unchanged && dy == 0 && !moved;
  }

  private @Nullable ScrollTrack waitingForItems;

  static boolean relevantListMotion(boolean knownOtherSource, int dx, int dy) {
    return !knownOtherSource && !(dx != 0 && dx != DELTA_UNDEFINED && dy == 0);
  }

  private boolean acceptsListMotion(AccessibilityEvent event, int dx, int dy) {
    ScrollTrack track = waitingForItems;
    if (track == null || track.callback != scrollCallback) return true;
    if (event.getEventTime() > 0 && event.getEventTime() < scrollWindowSetUptime) return false;
    AccessibilityNodeInfoCompat source = AccessibilityEventUtils.sourceCompat(event);
    try {
      boolean other = source != null && !source.equals(track.scrollable)
          && !source.equals(track.itemParent);
      if (!relevantListMotion(other, dx, dy)) return false;
      if (source != null) noteRange(event, track);
      return true;
    } finally {
      if (source != null) source.recycle();
    }
  }

  /** Records a scroll event, which tells whether a list scrolled by navigation still moves. */
  public static void onScrollEventReceived(AccessibilityEvent event) {
    if (isOtherWindowScroll(
        event.getWindowId(), scrollWindowId, scrollWindowSetUptime, SystemClock.uptimeMillis())) {
      return;
    }
    int deltaX = AccessibilityEventUtils.getScrollDeltaX(event);
    int deltaY = AccessibilityEventUtils.getScrollDeltaY(event);
    if (current != null && !current.acceptsListMotion(event, deltaX, deltaY)) return;
    lastScrollEventUptime = SystemClock.uptimeMillis();
    int y = event.getScrollY();
    int maxY = event.getMaxScrollY();
    if (maxY > 0 && y >= 0 && y <= maxY && event.getScrollX() == 0
        && TextUtils.equals(event.getClassName(), "android.widget.ScrollView")) {
      AccessibilityNodeInfo source = AccessibilityEventUtils.getSource(event);
      if (source != null) {
        nativeScrollPosition = new NativeScrollPosition(source, event.getEventTime(), y, maxY);
      }
    }
    scrollEventCount++;
    int step = 0;
    if (deltaY != DELTA_UNDEFINED && deltaY != 0) {
      step = Math.abs(deltaY);
      scrollDeltaSumY += deltaY;
    } else if (deltaX != DELTA_UNDEFINED) {
      step = Math.abs(deltaX);
    }
    previousScrollStep = lastScrollStep;
    lastScrollStep = step;
    if (current != null) current.wakeIndexedRow(event);
    Runnable wakeup = activeScrollWakeup;
    if (wakeup != null) {
      wakeup.run();
    }
  }
  private final ArrayDeque<PendingNavigation> orderQueue = new ArrayDeque<>();
  private boolean orderPending;
  private boolean resumeLive;
  private boolean resumingOrder;
  private record PendingNavigation(NavigationAction action, EventId eventId) {}

  @VisibleForTesting
  static boolean leftNavigationWindow(int pivotId, int initialId, int currentId) {
    return pivotId >= 0 && initialId == pivotId && currentId >= 0 && currentId != pivotId;
  }

  private int activeNavigationWindow() {
    ScreenState state = screenState == null ? null : screenState.getStableScreenState();
    return state == null || state.getActiveWindow() == null ? -1 : state.getActiveWindow().getId();
  }

  private void discardWaitingNavigations() {
    orderQueue.clear();
    deferredNavigations.clear();
    earlyScrollCheckHandler.removeCallbacks(resumeQueuedSwipes);
  }

  private void drainOrderQueue() {
    if (orderPending || orderQueue.isEmpty()) return;
    PendingNavigation next = orderQueue.removeFirst();
    dispatchNavigation(next.action(), next.eventId());
    if (!orderPending && !orderQueue.isEmpty()) earlyScrollCheckHandler.post(this::drainOrderQueue);
  }

  // Target to put focus on on the next window navigation action
  private @Nullable AccessibilityNodeInfoCompat stealWindowNavigationTarget = null;
  private @SearchDirectionOrUnknown int stealWindowNavigationTargetDirection =
      TraversalStrategy.SEARCH_FOCUS_UNKNOWN;

  // Object-wrapper around static-method getAccessibilityFocus(), for test-mocking.
  private final AccessibilityFocusMonitor accessibilityFocusMonitor;

  @NonNull private final TextComposer compositor;
  private final GlobalVariables globalVariables;

  ///////////////////////////////////////////////////////////////////////////////////////////////
  // Construction

  public FocusProcessorForLogicalNavigation(
      @NonNull AccessibilityService service,
      FocusFinder focusFinder,
      AccessibilityFocusMonitor accessibilityFocusMonitor,
      ScreenStateMonitor.State screenState,
      UniversalSearchActor.State searchState,
      @NonNull TextComposer compositor,
      GlobalVariables globalVariables) {
    current = this;
    this.service = service;
    this.focusFinder = focusFinder;
    this.accessibilityFocusMonitor = accessibilityFocusMonitor;
    this.screenState = screenState;
    this.searchState = searchState;
    this.compositor = compositor;
    this.globalVariables = globalVariables;
    scrollAhead = new ScrollAhead(this);
    ScrollAhead.setEnabled(true);
    isWindowNavigationSupported = !FormFactorUtils.isAndroidTv();
    filterWindowForWindowNavigation = new WindowNavigationFilter(service, searchState);
  }

  public void setPipeline(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  public void setActorState(ActorState actorState) {
    this.actorState = actorState;
  }

  /** Scrolls lists ahead of the focused item. */
  private final ScrollAhead scrollAhead;

  /** Whether the item after a list's last one on screen is focused as soon as a scroll shows it. */
  // Hardcoded on: no setting gates this and there is deliberately no setter for it.
  private static volatile boolean speakWhileScrolling = true;

  /** Whether the unified ScrollTrack is actively owning the in-flight auto-scroll callback. */
  public boolean isTrackingActiveAutoScroll() {
    return trackedCallback != null && trackedCallback == scrollCallback;
  }

  /** The vertical deltas of all scroll events so far, added up. */
  static int scrollDeltaSumY() {
    return scrollDeltaSumY;
  }

  /** When the last scroll for a navigation started, in {@link SystemClock#uptimeMillis()}. */
  long lastAutoScrollUptime() {
    return lastAutoScrollUptime;
  }

  /** When the last scroll event of any window arrived, in {@link SystemClock#uptimeMillis()}. */
  static long lastScrollEventUptime() {
    return lastScrollEventUptime;
  }

  /** The number of scroll events of any window that have arrived. */
  public static int scrollEventCount() {
    return scrollEventCount;
  }

  /**
   * Whether a swipe's scroll is still to focus the next item. Restoring lost focus meanwhile would
   * take the swipe over: the scroll's handler then sees focus moved elsewhere and stops.
   */
  public static boolean swipeScrollPending() {
    FocusProcessorForLogicalNavigation processor = current;
    return processor != null && processor.isSwipeScrollPending();
  }

  /**
   * Returns whether an auto-scroll triggered by logical navigation is currently in flight for
   * {@code windowId}, so scroll events in that window are admitted immediately without extra IPC.
   */
  public static boolean isPendingSwipeScrollWindow(int windowId) {
    return windowId >= 0 && swipeScrollPending() && scrollWindowId == windowId;
  }

  /** The screen's density, pixels per dp. */
  float density() {
    return service.getResources().getDisplayMetrics().density;
  }

  /** Whether continuous reading is going on. */
  boolean isReadingContinuously() {
    return actorState != null && actorState.getContinuousRead().isActive();
  }

  /** What scrolling ahead of a focused item scrolls: a list, with a scroll action. */
  static final class ScrollAheadPlan {
    final AccessibilityNodeInfoCompat list;
    final int scrollAction;
    final int pagePx;

    /** Where the focused item was on screen before the page. */
    final Rect itemBounds;

    ScrollAheadPlan(
        AccessibilityNodeInfoCompat list, int scrollAction, int pagePx, Rect itemBounds) {
      this.list = list;
      this.scrollAction = scrollAction;
      this.pagePx = pagePx;
      this.itemBounds = itemBounds;
    }
  }

  /**
   * Returns how to scroll the list of {@code focused} forward so that the next item comes on
   * screen while a part of the focused item stays, or null if it shouldn't scroll. {@code
   * nextShown} gets whether the reason is that the next item is on screen already.
   */
  @Nullable ScrollAheadPlan planScrollAhead(
      AccessibilityNodeInfoCompat focused,
      int minRemainPx,
      boolean forward,
      boolean[] nextShown) {
    return planScrollAhead(focused, minRemainPx, forward, nextShown, /* allowTallClipped= */ false);
  }

  @Nullable ScrollAheadPlan planScrollAhead(
      AccessibilityNodeInfoCompat focused,
      int minRemainPx,
      boolean forward,
      boolean[] nextShown,
      boolean allowTallClipped) {
    return planScrollAhead(
        focused, minRemainPx, forward, nextShown, allowTallClipped, /* tallClippedPages= */ 0);
  }

  @Nullable ScrollAheadPlan planScrollAhead(
      AccessibilityNodeInfoCompat focused,
      int minRemainPx,
      boolean forward,
      boolean[] nextShown,
      boolean allowTallClipped,
      int tallClippedPages) {
    nextShown[0] = false;
    @SearchDirection
    int searchDirection =
        forward ? TraversalStrategy.SEARCH_FOCUS_FORWARD : TraversalStrategy.SEARCH_FOCUS_BACKWARD;
    if (!AccessibilityNodeInfoUtils.isVisible(focused)
        || focused.isEditable()
        || Role.getRole(focused) == Role.ROLE_EDIT_TEXT
        || WebInterfaceUtils.supportsWebActions(focused)
        || AccessibilityNodeInfoUtils.isScrollable(focused)) {
      return null;
    }
    ScrollableNodeInfo scrollableNodeInfo =
        ScrollableNodeInfo.findScrollableNodeForDirection(
            searchDirection,
            focused,
            /* includeSelf= */ false,
            WindowUtils.isScreenLayoutRTL(service));
    if (scrollableNodeInfo == null) {
      return null;
    }
    AccessibilityNodeInfoCompat list = scrollableNodeInfo.getNode();
    if (!isItemList(list) || isPager(list) || HomeScreenPages.isWorkspace(service, list)) {
      return null;
    }
    AccessibilityNodeInfoCompat item = itemOf(focused, list);
    if (item != null && !item.equals(focused)) {
      // The list may still be moving from an earlier page, so read where the item is now.
      item.refresh();
    }
    Rect itemBounds = new Rect();
    (item != null ? item : focused).getBoundsInScreen(itemBounds);
    Rect listBounds = new Rect();
    list.getBoundsInScreen(listBounds);
    int page = learnedPage(list);
    if (page > listBounds.height()) {
      LogUtils.d(TAG, "Forgetting a page of %d px, taller than the list.", page);
      forgetPage(list);
      page = 0;
    }
    int beyondCount = item != null ? countItemsBeyond(list, item, itemBounds, forward) : 0;
    boolean penultimateReady =
        tallClippedPages == 0
            && beyondCount == 1
            && staysAfterPage(itemBounds, listBounds, page, minRemainPx, forward);
    if (beyondCount > 0 && !penultimateReady) {
      nextShown[0] = true;
      return null;
    }
    if (!penultimateReady) {
      TraversalStrategy localTraversalStrategy =
          buildBoundedLogicalStrategy(list, searchDirection, ORDER_BUILD_FOREGROUND_BUDGET_MS);
      Filter<AccessibilityNodeInfoCompat> nodeFilter =
          CollapseEngine.composeNodeFilter(
              service,
              NavigationTarget.createNodeFilter(
                  NavigationTarget.TARGET_DEFAULT, localTraversalStrategy.getSpeakingNodesCache()));
      AccessibilityNodeInfoCompat next =
          TraversalStrategyUtils.searchFocus(
              localTraversalStrategy, focused, searchDirection, nodeFilter);
      if (next != null && AccessibilityNodeInfoUtils.isVisible(next)) {
        nextShown[0] = true;
        return null;
      }
    }
    Integer direction =
        scrollableNodeInfo.getSupportedScrollDirection(searchDirection);
    if (direction == null) {
      LogUtils.d(
          TAG, "Not scrolling ahead: the list can't scroll %s.", forward ? "forward" : "back");
      return null;
    }
    int scrollAction = TraversalStrategyUtils.convertSearchDirectionToScrollAction(direction);
    if (forward
        ? scrollAction != AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD
            && scrollAction != AccessibilityActionCompat.ACTION_SCROLL_DOWN.getId()
        : scrollAction != AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD
            && scrollAction != AccessibilityActionCompat.ACTION_SCROLL_UP.getId()) {
      return null;
    }
    Rect itemParentBounds = new Rect();
    if (allowTallClipped) {
      (item != null ? item : focused).getBoundsInParent(itemParentBounds);
    }
    if (!staysAfterPage(itemBounds, listBounds, page, minRemainPx, forward)
        && !(allowTallClipped
            && staysAfterPageForTallClippedItem(
                itemBounds,
                itemParentBounds,
                listBounds,
                page,
                minRemainPx,
                forward,
                tallClippedPages))) {
      LogUtils.d(
          TAG,
          "Not scrolling ahead: a page (%s) could scroll the item at %s out of the list at %s.",
          page > 0 ? page + " px" : "size not known",
          itemBounds,
          listBounds);
      return null;
    }
    return new ScrollAheadPlan(list, scrollAction, page, itemBounds);
  }

  /**
   * Returns whether at least {@code minRemainPx} of an item with {@code item} bounds stays in a
   * list with {@code list} bounds after a page scroll {@code forward}, or back: the item's bottom
   * must stay that far below the list's top, or its top that far above the list's bottom. A page of
   * {@code pagePx} measured earlier must also leave that much of the list. Without a measured page,
   * a page is taken to be the list's height and {@code minRemainPx} more: some lists scroll a page
   * slightly taller than they show, and an item that ends exactly at the list's edge leaves the
   * screen with such a page. Items that Android cuts off at the list's edge never pass then.
   */
  @VisibleForTesting
  static boolean staysAfterPage(
      Rect item, Rect list, int pagePx, int minRemainPx, boolean forward) {
    if (item.isEmpty() || list.isEmpty()) {
      return false;
    }
    if (pagePx > 0 && pagePx > list.height() - minRemainPx) {
      return false;
    }
    int page = pagePx > 0 ? pagePx : list.height() + minRemainPx;
    return forward
        ? item.bottom - page >= list.top + minRemainPx
        : item.top + page <= list.bottom - minRemainPx;
  }

  /**
   * Allows safe scroll-ahead pages when a tall item (such as a multi-screen chat message) is
   * clipped at the list edge in screen coordinates, provided its full parent height guarantees that
   * at least {@code minRemainPx} remains on screen after the next page.
   */
  @VisibleForTesting
  static boolean staysAfterPageForTallClippedItem(
      Rect item, Rect itemParentBounds, Rect list, int pagePx, int minRemainPx, boolean forward) {
    return staysAfterPageForTallClippedItem(
        item, itemParentBounds, list, pagePx, minRemainPx, forward, /* pagesScrolled= */ 0);
  }

  @VisibleForTesting
  static boolean staysAfterPageForTallClippedItem(
      Rect item,
      Rect itemParentBounds,
      Rect list,
      int pagePx,
      int minRemainPx,
      boolean forward,
      int pagesScrolled) {
    if (item.isEmpty() || itemParentBounds.isEmpty() || list.isEmpty() || pagesScrolled < 0) {
      return false;
    }
    if (pagePx > list.height()) {
      return false;
    }
    boolean clippedAtTrailingEdge =
        forward ? item.bottom >= list.bottom - minRemainPx : item.top <= list.top + minRemainPx;
    if (!clippedAtTrailingEdge) {
      return false;
    }
    int page = pagePx > 0 ? pagePx : list.height();
    if (pagesScrolled == 0) {
      boolean leadingEdgeVisible = forward ? item.top > list.top : item.bottom < list.bottom;
      if (leadingEdgeVisible) {
        if (itemParentBounds.height() <= list.height()) {
          return false;
        }
        int safePage = pagePx > 0 ? pagePx : list.height() + minRemainPx;
        int extentFromLeadingEdge =
            forward
                ? (item.top - list.top) + itemParentBounds.height()
                : (list.bottom - item.bottom) + itemParentBounds.height();
        return extentFromLeadingEdge >= safePage + minRemainPx;
      }
      int requiredHeight = list.height() + page + minRemainPx;
      return itemParentBounds.height() >= requiredHeight;
    }
    // For a follow-up scroll-ahead page on an extra-tall clipped item, require the item to be
    // taller than 2x the list viewport and still have at least minRemainPx left after the page.
    int minExtraTallHeight = 2 * list.height();
    if (itemParentBounds.height() <= minExtraTallHeight) {
      return false;
    }
    int requiredHeight = (pagesScrolled + 1) * page + minRemainPx;
    return itemParentBounds.height() >= requiredHeight;
  }

  /** Returns the item of {@code list} that holds {@code node}, or null if it isn't near one. */
  private static @Nullable AccessibilityNodeInfoCompat itemOf(
      AccessibilityNodeInfoCompat node, AccessibilityNodeInfoCompat list) {
    AccessibilityNodeInfoCompat item = node;
    AccessibilityNodeInfoCompat parent = node.getParent();
    for (int depth = 0; parent != null && !parent.equals(list); depth++) {
      if (depth >= MAX_ITEM_DEPTH) {
        return null;
      }
      item = parent;
      parent = parent.getParent();
    }
    return parent == null ? null : item;
  }

  /** Whether {@code list} shows items of an adapter, which creates only the items on screen. */
  static boolean isItemList(AccessibilityNodeInfoCompat list) {
    if (!VerticalNavigation.scrollsVertically(list)
        || WebInterfaceUtils.supportsWebActions(list)
        || Role.getRole(list) == Role.ROLE_WEB_VIEW) {
      return false;
    }
    @RoleName int role = Role.getRole(list);
    if (list.getCollectionInfo() != null || role == Role.ROLE_LIST || role == Role.ROLE_GRID) {
      return true;
    }
    CharSequence className = list.getClassName();
    return className != null
        && (className.toString().endsWith("RecyclerView")
            || className.toString().endsWith("ListView"));
  }

  private static boolean hasItemBeyond(
      AccessibilityNodeInfoCompat list,
      AccessibilityNodeInfoCompat item,
      Rect itemBounds,
      boolean forward) {
    return countItemsBeyond(list, item, itemBounds, forward) > 0;
  }

  private static int countItemsBeyond(
      AccessibilityNodeInfoCompat list,
      AccessibilityNodeInfoCompat item,
      Rect itemBounds,
      boolean forward) {
    int children = Math.min(list.getChildCount(), MAX_LIST_CHILDREN_CHECKED);
    Rect bounds = new Rect();
    int count = 0;
    for (int i = 0; i < children; i++) {
      AccessibilityNodeInfoCompat child = list.getChild(i);
      if (child == null
          || child.equals(item)
          || !child.isVisibleToUser()
          || (!forward && pinnedChildren.containsKey(child))) {
        continue;
      }
      child.getBoundsInScreen(bounds);
      if (forward ? bounds.bottom > itemBounds.bottom : bounds.top < itemBounds.top) {
        count++;
        if (count >= 2) {
          return count;
        }
      }
    }
    return count;
  }

  private static final int MAX_LIST_CHILDREN_CHECKED = 30;

  /** Bounds {@link #pinnedChildren}; in Meridian this also bounds the one-event-list cache. */
  private static final int MAX_ONE_EVENT_LISTS = 8;

  /** Children of lists seen pinned while their list scrolled, such as sticky headers. */
  private static final LinkedHashMap<AccessibilityNodeInfoCompat, Boolean> pinnedChildren =
      new LinkedHashMap<>(MAX_ONE_EVENT_LISTS, 0.75f, /* accessOrder= */ true) {
        @Override
        protected boolean removeEldestEntry(
            Map.Entry<AccessibilityNodeInfoCompat, Boolean> eldest) {
          return size() > MAX_ONE_EVENT_LISTS;
        }
      };

  /** Most layers between a list and the focused node of one of its items. */
  private static final int MAX_ITEM_DEPTH = 3;

  /** Scrolls {@code list} ahead of the focused item, as Meridian's own silent scroll. */
  boolean scrollListAhead(AccessibilityNodeInfoCompat list, int scrollAction) {
    if (isPager(list) || HomeScreenPages.isWorkspace(service, list)) {
      return false;
    }
    countScrollAction();
    noteScrollWindow(list.getWindowId());
    return pipeline.returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.scroll(
            list,
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            scrollAction,
            ScrollActionRecord.SCROLL_AHEAD,
            ScrollTimeout.SCROLL_TIMEOUT_SHORT,
            /* autoScrollAttempt= */ 0));
  }

  /**
   * Reads the order of the items of the window of {@code focused} now, unless it is saved already,
   * so that the next swipe needn't. Called while nothing else happens, such as after scrolling
   * ahead.
   */
  void prepareWindowOrder(AccessibilityNodeInfoCompat focused) {
    if (TraversalTreeCache.holdsCurrent(focused)
        || TraversalTreeCache.shouldUseLiveTraversal(focused.getWindowId())) {
      return;
    }
    AccessibilityNodeInfoCompat root = AccessibilityNodeInfoUtils.getRoot(focused);
    if (root == null) {
      return;
    }
    LogUtils.d(TAG, "Reading the window's order before the next swipe.");
    TraversalTreeCache.rememberPivot(focused);
    if (LatencyExperiments.Feature.ASYNC_ORDER.enabled()) {
      AsyncTraversalOrder.warm(
          root.getWindowId(), () -> AsyncTraversalOrder.readWindowRoot(service, root.getWindowId()));
      return;
    }
    buildWindowOrder(root, TraversalStrategy.SEARCH_FOCUS_FORWARD);
  }

  /**
   * Builds the reading order of the window of {@code rootNode}, bounded by
   * {@link #ORDER_BUILD_BUDGET_MS} so heavy apps never freeze the main thread, and saves it for
   * later swipes.
   */
  private TraversalStrategy buildWindowOrder(
      AccessibilityNodeInfoCompat rootNode, @SearchDirection int searchDirection) {
    boolean trace = LogUtils.shouldLog(Log.DEBUG);
    long buildStart = SystemClock.uptimeMillis();
    if (trace) {
      Trace.beginSection("BuildTraversalStrategy");
    }
    boolean budgetExceeded = false;
    TraversalStrategy traversalStrategy;
    try {
      traversalStrategy =
          TraversalBudget.run(
              buildStart + ORDER_BUILD_BUDGET_MS,
              () ->
                  TraversalStrategyUtils.getTraversalStrategy(
                      rootNode, focusFinder, searchDirection));
    } catch (CancellationException exhausted) {
      budgetExceeded = true;
      traversalStrategy = new SimpleTraversalStrategy();
    } finally {
      long buildDuration = SystemClock.uptimeMillis() - buildStart;
      TraversalTreeCache.noteSlowBuild(rootNode.getWindowId(), buildDuration, budgetExceeded);
      if (trace) {
        Trace.endSection();
        Log.d("BacktalkTreeCache", "Built order in " + buildDuration + " ms");
      }
    }
    if (traversalStrategy instanceof OrderedTraversalStrategy orderedStrategy
        && orderedStrategy.missesChildren()) {
      @Nullable OrderedTraversalStrategy reread = rereadIncompleteOrder(rootNode);
      if (reread != null) {
        traversalStrategy = reread;
      }
    }
    if (traversalStrategy instanceof OrderedTraversalStrategy orderedStrategy
        && !orderedStrategy.missesChildren()) {
      TraversalTreeCache.put(rootNode, orderedStrategy);
    }
    return traversalStrategy;
  }

  public static void setWrapAround(boolean wrap) {
    wrapAround = wrap;
  }
  public static void setAutoSwitchPage(boolean autoSwitch) {
    AccessibilityNodeInfoUtils.setAutoSwitchPage(autoSwitch);
  }

  public static boolean blocksAutomaticPageTurn(
      @Nullable Context context, @NonNull AccessibilityNodeInfoCompat node) {
    return !AccessibilityNodeInfoUtils.isAutoSwitchPageEnabled()
        && (isPager(node)
            || (context == null
                ? HomeScreenPages.isWorkspaceClass(node.getClassName())
                : HomeScreenPages.isWorkspace(context, node)));
  }

  @VisibleForTesting
  static boolean isPager(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    if (isDirectPager(node)) {
      return true;
    }
    CharSequence className = node.getClassName();
    if (className == null || !className.toString().contains("RecyclerView")) {
      return false;
    }
    // ViewPager2 delegates scrolling to an internal RecyclerView child.
    AccessibilityNodeInfoCompat parent = node.getParent();
    return parent != null && isViewPager2InternalRecycler(node, parent);
  }

  private static boolean isViewPager2InternalRecycler(
      AccessibilityNodeInfoCompat node, AccessibilityNodeInfoCompat parent) {
    CharSequence parentClass = parent.getClassName();
    if (parentClass == null || !parentClass.toString().contains("ViewPager2")) {
      return false;
    }
    CharSequence nodeClass = node.getClassName();
    if (nodeClass == null || !nodeClass.toString().contains("RecyclerView")) {
      return false;
    }
    // ViewPager2's internal RecyclerViewImpl has no app-assigned view ID; an app content list
    // such as android:id/list is an independent scrollable list inside a page, not the pager.
    String viewId = node.getViewIdResourceName();
    return viewId == null || viewId.isEmpty();
  }

  private static boolean isDirectPager(AccessibilityNodeInfoCompat node) {
    CharSequence className = node.getClassName();
    if (className != null) {
      String name = className.toString();
      if (name.contains("ViewPager")
          || name.contains("PagedView")
          || name.contains("HorizontalPager")
          || name.contains("VerticalPager")) {
        return true;
      }
    }
    if (AccessibilityNodeInfoUtils.isStandardScrollableContainer(node)) {
      return false;
    }
    String viewId = node.getViewIdResourceName();
    if (viewId != null) {
      String lowerId = viewId.toLowerCase(java.util.Locale.ROOT);
      if (lowerId.contains(":id/viewpager")
          || lowerId.contains(":id/view_pager")
          || lowerId.endsWith(":id/pager")) {
        return true;
      }
    }
    if (Role.getRole(node) == Role.ROLE_PAGER) {
      return true;
    }
    return AccessibilityNodeInfoUtils.supportsAnyAction(
        node,
        AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_LEFT.getId(),
        AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_RIGHT.getId());
  }

  ///////////////////////////////////////////////////////////////////////////////////////////////
  // Methods
  public boolean onNavigationAction(NavigationAction navigationAction, EventId eventId) {
    if (orderPending || !orderQueue.isEmpty()) {
      Performance.getInstance().onNavigationActionStarted(eventId);
      return queueForOrder(navigationAction, eventId);
    }
    return dispatchNavigation(navigationAction, eventId);
  }

  private boolean queueForOrder(NavigationAction navigationAction, EventId eventId) {
    if (orderQueue.size() >= 256) {
      Performance.getInstance().onNavigationFailed(eventId, "order_queue_full");
      return false;
    }
    orderQueue.addLast(new PendingNavigation(navigationAction, eventId));
    Performance.getInstance().onNavigationDetail(eventId, "order_queue_depth", orderQueue.size());
    return true;
  }

  private boolean dispatchNavigation(NavigationAction navigationAction, EventId eventId) {
    if (deferWhileSwipeScrolls(navigationAction, eventId)) {
      return true;
    }
    navigationSerial++;
    return runNavigationAction(navigationAction, eventId);
  }

  private boolean runNavigationAction(NavigationAction navigationAction, EventId eventId) {
    return runNavigationAction(navigationAction, eventId, false);
  }

  private boolean runNavigationAction(
      NavigationAction navigationAction, EventId eventId, boolean batchWaiting) {
    Performance.getInstance().onNavigationActionStarted(eventId);
    if (orderPending) return queueForOrder(navigationAction, eventId);

    if (navigationAction == null || navigationAction.actionType == NavigationAction.UNKNOWN) {
      LogUtils.w(TAG, "Cannot perform navigation action: action type undefined.");
      return false;
    }
    if (navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION) {
      TraversalTreeCache.noteNavigationActivity();
    }
    long[] pivotWork = Performance.getInstance().beginNavigationWork();
    AccessibilityNodeInfoCompat pivot = getPivotNodeForNavigationAction(navigationAction);
    Performance.getInstance().endNavigationWork(eventId, "pivot", pivotWork);
    Performance.getInstance().onNavigationStage(eventId, "PIVOT_READY");
    if (pivot == null) {
      // Ideally the pivot should never be null. Do the null check in case of exception.
      Performance.getInstance().onNavigationFailed(eventId, "no_pivot");
      LogUtils.w(TAG, "Cannot find pivot node for %s", navigationAction);
      return false;
    }
    Performance.getInstance().onNavigationApp(eventId, pivot.getPackageName());
    if (navigationAction.actionType != NavigationAction.DIRECTIONAL_NAVIGATION
        && actorState != null && actorState.getFocusHistory() != null) {
      actorState.getFocusHistory().onManualWebScroll(pivot.getWindowId(), SystemClock.uptimeMillis());
    }
    if (isMoveToNextOrPreviousItem(navigationAction)
        && TraversalStrategyUtils.getLogicalDirection(
            navigationAction.searchDirection, WindowUtils.isScreenLayoutRTL(service))
            == SEARCH_FOCUS_FORWARD
        && com.google.android.accessibility.utils.TikTokAccessibilityHelper
            .isTikTokPackage(pivot.getPackageName())
        && actorState != null && actorState.getFocusHistory() != null) {
      FocusActionRecord last = actorState.getFocusHistory().getLastFocusActionRecord();
      if (last != null && last.getExtraInfo().sourceAction == FocusActionInfo.MANUAL_SCROLL
          && last.getExtraInfo().forceMuteFeedback && last.focusedNodeEquals(pivot)
          && setAccessibilityFocusInternal(pivot, navigationAction, eventId)) {
        return true;
      }
    }
    if (batchWaiting && isMoveToNextOrPreviousItem(navigationAction)
        && !deferredNavigations.isEmpty() && !ScreenElements.isShowing()) {
      AccessibilityNodeInfoCompat root = AccessibilityNodeInfoUtils.getRoot(pivot);
      OrderedTraversalStrategy order = root == null ? null : TraversalTreeCache.get(root, pivot);
      if (order != null && !order.missesChildren()) {
        Pair<NavigationAction, EventId> next;
        while ((next = deferredNavigations.peek()) != null && navigationAction.equals(next.first)) {
          AccessibilityNodeInfoCompat intermediate = nextInSwipeBatch(pivot, navigationAction, order);
          if (intermediate == null || nextInSwipeBatch(intermediate, next.first, order) == null) {
            break;
          }
          Performance.getInstance().onNavigationStage(next.second, "SCROLL_RESUMED");
          deferredNavigations.remove();
          pivot = intermediate;
          navigationAction = next.first;
          eventId = next.second;
          reachEdge = false;
          Performance.getInstance().onNavigationActionStarted(eventId);
        }
      }
    }
    boolean handled = switch (navigationAction.actionType) {
      case NavigationAction.DIRECTIONAL_NAVIGATION ->
          onDirectionalNavigationAction(
              pivot, /* ignoreDescendantsOfPivot= */ false, navigationAction, eventId);
      case NavigationAction.JUMP_TO_TOP, NavigationAction.JUMP_TO_BOTTOM ->
          onJumpAction(pivot, navigationAction, eventId);
      case NavigationAction.SCROLL_FORWARD, NavigationAction.SCROLL_BACKWARD ->
          onScrollAction(pivot, navigationAction, eventId);
      case NavigationAction.SCROLL_UP,
          NavigationAction.SCROLL_DOWN,
          NavigationAction.SCROLL_LEFT,
          NavigationAction.SCROLL_RIGHT ->
          onScrollOrPageAction(pivot, navigationAction, eventId);
      default -> false;
    };
    if (!handled) Performance.getInstance().onNavigationFailed(eventId, "not_handled");
    if (handled && navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION) {
      // Q11: the per-swipe denominator for PREPARED. Directional navigation only:
      // jumps, scrolls and page actions are not swipes to a neighbour. The early
      // orderPending return above (queued) is NOT counted here — the action is counted
      // when it actually runs, not when it is queued or deferred.
      Performance.getInstance().onLogicalNavigationMove();
    }
    return handled;
  }

  // A swipe that comes while an earlier swipe's scroll hasn't yet focused the next item waits for
  // it, and then moves on from that item. Otherwise it would start from the item the scroll moved
  // off screen, or from the window, and skip items. Waits at most MAX_DEFER_MS after the scroll.
  private static final long MAX_DEFER_MS = 1500;
  private static final int MAX_DEFERRED_NAVIGATIONS = 16;
  private final ArrayDeque<Pair<NavigationAction, EventId>> deferredNavigations =
      new ArrayDeque<>();

  /** Queues {@code navigationAction} while a swipe's scroll is pending. Returns whether it did. */
  private boolean deferWhileSwipeScrolls(
      @Nullable NavigationAction navigationAction, EventId eventId) {
    if (navigationAction == null
        || navigationAction.actionType != NavigationAction.DIRECTIONAL_NAVIGATION
        || (deferredNavigations.isEmpty() && !isSwipeScrollPending())) {
      return false;
    }
    if (deferredNavigations.size() >= MAX_DEFERRED_NAVIGATIONS) {
      Performance.getInstance().onNavigationFailed(eventId, "scroll_queue_full");
      LogUtils.d(TAG, "Dropping a swipe: %d swipes already wait.", MAX_DEFERRED_NAVIGATIONS);
      return true;
    }
    LogUtils.d(TAG, "Swipe waits for the list to show the item of the swipe before it.");
    Performance.getInstance().onNavigationStage(eventId, "SCROLL_DEFERRED");
    deferredNavigations.add(Pair.create(navigationAction, eventId));
    if (deferredNavigations.size() == 1) {
      scheduleQueuedSwipes(FRAME_MS);
    }
    return true;
  }

  /** Whether a swipe's scroll is still to focus the next item. */
  private boolean isSwipeScrollPending() {
    AutoScrollCallback callback = scrollCallback;
    return SystemClock.uptimeMillis() - lastAutoScrollUptime < MAX_DEFER_MS
        && ((callback != null
                && callback.sourceAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION)
            || pendingScrollSearchSerial == navigationSerial);
  }

  private final Runnable resumeQueuedSwipes = this::runDeferredNavigations;

  private void scheduleQueuedSwipes(long delay) {
    if (deferredNavigations.isEmpty()) return;
    earlyScrollCheckHandler.removeCallbacks(resumeQueuedSwipes);
    earlyScrollCheckHandler.postDelayed(resumeQueuedSwipes, delay);
  }

  private void runDeferredNavigations() {
    if (deferredNavigations.isEmpty()) {
      return;
    }
    if (isSwipeScrollPending() || orderPending) {
      scheduleQueuedSwipes(FRAME_MS);
      return;
    }
    Pair<NavigationAction, EventId> next = deferredNavigations.poll();
    Performance.getInstance().onNavigationStage(next.second, "SCROLL_RESUMED");
    LogUtils.d(TAG, "Running a swipe that waited for the list.");
    navigationSerial++;
    runNavigationAction(next.first, next.second, true);
    if (!deferredNavigations.isEmpty()) {
      scheduleQueuedSwipes(isSwipeScrollPending() || orderPending ? FRAME_MS : 0);
    }
  }

  private @Nullable AccessibilityNodeInfoCompat nextInSwipeBatch(
      AccessibilityNodeInfoCompat pivot, NavigationAction action, OrderedTraversalStrategy order) {
    if (!isBatchableItem(pivot) || !pivot.refresh() || !isBatchableItem(pivot)) return null;
    int direction = action.searchDirection;
    Filter<AccessibilityNodeInfoCompat> filter =
        composeNodeFilter(action.targetType, order.getSpeakingNodesCache());
    AccessibilityNodeInfoCompat target =
        searchNativeTarget(pivot, false, action, filter, order, null);
    if (target == null || target.getWindowId() != pivot.getWindowId()
        || !target.refresh() || !isBatchableItem(target)
        || getLinkIndexFromPivot(pivot, action) >= 0) {
      return null;
    }
    boolean rtl = WindowUtils.isScreenLayoutRTL(service);
    ScrollableNodeInfo scrollable =
        ScrollableNodeInfo.findScrollableNodeForDirection(direction, pivot, false, rtl);
    Filter<AccessibilityNodeInfoCompat> containers =
        Filter.node(node -> node.isScrollable() || isPager(node));
    AccessibilityNodeInfoCompat targetContainer =
        AccessibilityNodeInfoUtils.getMatchingAncestor(target, containers);
    AccessibilityNodeInfoCompat pivotContainer =
        AccessibilityNodeInfoUtils.getMatchingAncestor(pivot, containers);
    if (scrollable == null) {
      return targetContainer == null && pivotContainer == null ? target : null;
    }
    AccessibilityNodeInfoCompat list = scrollable.getNode();
    if (!list.equals(pivotContainer) || !list.equals(targetContainer)
        || isPager(list) || scrollsSideways(list)
        || (list.getCollectionInfo() != null && list.getCollectionInfo().getColumnCount() > 1)
        || TraversalStrategyUtils.isAutoScrollEdgeListItem(
            pivot, scrollable, false, direction, focusFinder, order,
            base -> CollapseEngine.composeNodeFilter(service, base))) {
      return null;
    }
    Rect viewport = AccessibilityNodeInfoUtils.getNodeBoundsInScreen(list);
    Rect visible = AccessibilityNodeInfoUtils.getNodeBoundsInScreen(target);
    return viewport.contains(visible) && !visible.isEmpty() ? target : null;
  }

  private static boolean isBatchableItem(AccessibilityNodeInfoCompat node) {
    return node.isVisibleToUser() && !node.isEditable() && !node.isScrollable()
        && Role.getRole(node) != Role.ROLE_EDIT_TEXT && !isPager(node)
        && !WebInterfaceUtils.supportsWebActions(node);
  }

  @VisibleForTesting
  AccessibilityNodeInfoCompat getStealNextWindowNavigationTarget() {
    return stealWindowNavigationTarget;
  }

  @VisibleForTesting
  @SearchDirectionOrUnknown
  int getStealNextWindowNavigationTargeDirection() {
    return stealWindowNavigationTargetDirection;
  }

  /** Updates the target that should be focused on performing the next window navigation action. */
  public void updateStealNextWindowNavigation(
      @Nullable AccessibilityNodeInfoCompat target, @SearchDirectionOrUnknown int direction) {
    // If the target argument is ever null, reset the tracked node.
    if (target == null) {
      stealWindowNavigationTarget = null;
      stealWindowNavigationTargetDirection = TraversalStrategy.SEARCH_FOCUS_UNKNOWN;
      return;
    }
    if (target.equals(stealWindowNavigationTarget)) {
      return;
    }
    stealWindowNavigationTarget = target;
    stealWindowNavigationTargetDirection = direction;
  }

  /**
   * Moves focus to next node after current focused-node, which matches search-filter. Returns
   * success flag.
   */
  public boolean searchAndFocus(boolean startAtRoot, Filter<AccessibilityNodeInfoCompat> filter) {
    return search(startAtRoot, /* focus= */ true, filter) != null;
  }

  /**
   * Finds next node which matches search-filter. Optionally focuses matching node. Returns matching
   * node.
   */
  private @Nullable AccessibilityNode search(
      boolean startAtRoot, boolean focus, Filter<AccessibilityNodeInfoCompat> filter) {

    AccessibilityNodeInfoCompat start = null;
    AccessibilityNodeInfoCompat rootNode = null;
    // Try to find current accessibility-focused node.
    if (!startAtRoot) {
      start = accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    }
    // Find root node, or return failure.
    if (start == null || !start.refresh()) {
      // Start from root node of active window.
      rootNode = AccessibilityServiceCompatUtils.getRootInActiveWindow(service);
      if (rootNode == null) {
        return null;
      }
      start = rootNode;
    } else {
      // Derive root node from start node.
      rootNode = AccessibilityNodeInfoUtils.getRoot(start);
      if (rootNode == null) {
        return null;
      }
    }

    // Search forward for node satisfying filter. Swipes move through web content with its own
    // navigation actions, so the traversal order leaves out its children unless asked; a search
    // has to look inside web pages and WebViews too.
    @SearchDirection int direction = TraversalStrategy.SEARCH_FOCUS_FORWARD;
    TraversalStrategy traversalStrategy =
        TraversalStrategyUtils.getTraversalStrategy(
            rootNode,
            focusFinder,
            direction,
            /* includeChildrenOfNodesWithWebActions= */ true,
            /* makeFabFirst= */ false);
    AccessibilityNodeInfoCompat target =
        TraversalStrategyUtils.searchFocus(traversalStrategy, start, direction, filter);
    if (target == null) {
      return null;
    }

    // Focus first matching node.
    // Focus is implemented in the same function as searching, because they use the same rootNode
    // and traversalStrategy.
    if (focus) {
      EventId eventId = EVENT_ID_UNTRACKED;
      NavigationAction navigationAction =
          new NavigationAction.Builder()
              .setAction(NavigationAction.DIRECTIONAL_NAVIGATION)
              .setDirection(direction)
              .build();
      boolean focused = setAccessibilityFocusInternal(target, navigationAction, eventId);
      if (!focused) {
        return null;
      }
    }
    return AccessibilityNode.takeOwnership(target);
  }

  /**
   * Returns the pivot node for the given navigation action.
   *
   * <p>Pivot node is the {@link AccessibilityNodeInfoCompat} based on which we search for target
   * focusable node. We apply the following strategy to find pivot node:
   *
   * <ol>
   *   <li>Use the accessibility focused node if it's non-null and refreshable.
   *   <li>Otherwise use input focused node if {@link NavigationAction#useInputFocusAsPivotIfEmpty}
   *       is set to {@code true} and it's refreshable.
   *   <li>Otherwise return the root node of active window.
   * </ol>
   */
  @VisibleForTesting
  AccessibilityNodeInfoCompat getPivotNodeForNavigationAction(
      NavigationAction navigationAction) {
    // While the saved reading order holds the focused node, Android's cached copy of the node is
    // current: nothing that could change the window has happened since the order was read from the
    // app. So the focus monitor need not ask the app for the node again then.
    // Focus lost in a list that was just navigated goes on from its place before input focus,
    // so input focus is not asked for yet when moving to the next or previous item.
    boolean recoverLostPivot =
        navigationAction.useInputFocusAsPivotIfEmpty && canRecoverWebPivot(navigationAction);
    AccessibilityNodeInfoCompat pivot =
        accessibilityFocusMonitor.getAccessibilityFocus(
            recoverLostPivot ? false : navigationAction.useInputFocusAsPivotIfEmpty,
            /* requireEditable= */ false,
            /* isCurrent= */ Filter.node(TraversalTreeCache::holds));
    if (WebInterfaceUtils.isWebDocumentRoot(pivot) && canRecoverWebPivot(navigationAction)
        && actorState != null && actorState.getFocusHistory() != null) {
      AccessibilityNodeInfoCompat item = actorState.getFocusHistory().webStart(
          pivot, navigationAction, SystemClock.uptimeMillis());
      if (item != pivot && item != null) return item;
    } else if ((pivot == null || WebInterfaceUtils.supportsWebActions(pivot))
        && canRecoverWebPivot(navigationAction)
        && actorState != null && actorState.getFocusHistory() != null) {
      ScreenState stable = screenState == null ? null : screenState.getStableScreenState();
      AccessibilityWindowInfo window = stable == null ? null : stable.getActiveWindow();
      if (window != null && (pivot == null || window.getId() == pivot.getWindowId())) {
        FocusActionRecord last = actorState.getFocusHistory().webReadingPosition(
            window.getId(), SystemClock.uptimeMillis());
        if (last != null && last.getActionTime() >= stable.getScreenTransitionStartTime()) {
          AccessibilityNodeInfoCompat recovered =
              pivot == null
                  ? last.getSurvivingWebPivot(null)
                  : actorState.getFocusHistory().recoverWebDrift(
                      pivot, SystemClock.uptimeMillis(), stable.getScreenTransitionStartTime());
          if (recovered != null) {
            LogUtils.d(TAG, "Continuing web navigation from the verified reading position.");
            return recovered;
          }
        }
      }
    }
    if (pivot != null
        && pivot.isScrollable()
        && !WebInterfaceUtils.isWebDocumentRoot(pivot)
        && isMoveToNextOrPreviousItem(navigationAction)
        && focusFellToListAfterNavigation(pivot)) {
      // The list itself has focus because the item focused in it went away: go on from the item's
      // place rather than from the list, which a swipe leaves at once.
      AccessibilityNodeInfoCompat recovered = recoverLostListPivot(navigationAction);
      if (recovered != null) {
        pivot = recovered;
      }
    }
    if (pivot == null && navigationAction.useInputFocusAsPivotIfEmpty) {
      // Focus lost in a list that was just navigated, such as an item drawn again or scrolled away,
      // goes on from its place: a text field with input focus, such as a chat's message field,
      // would otherwise take over and every item between would be skipped.
      // Adapted from Meridian: Meridian's getAccessibilityFocus above already falls back to input
      // focus, so the getAccessibilityFocus(true) retry is left out; only the recovery from the
      // last navigation's place is added here.
      pivot =
          isMoveToNextOrPreviousItem(navigationAction)
              ? recoverLostListPivot(navigationAction)
              : null;
    }

    // The focus monitor can return Android's cached copy of a node that was just removed, so check
    // with the app that the pivot is still there. Skip that round trip when the saved reading order
    if (pivot != null
        && !pivot.isAccessibilityFocused()
        && !TraversalTreeCache.holds(pivot)
        && !pivot.refresh()) {
      pivot = null;
    }
    if (pivot == null && recoverLostPivot) {
      // Focus lost in a list that was just navigated, such as an item drawn again or scrolled
      // away, goes on from its place: a text field with input focus, such as a chat's message
      // field, would otherwise take over and every item between would be skipped.
      if (isMoveToNextOrPreviousItem(navigationAction)) {
        pivot = recoverLostListPivot(navigationAction);
      }
      if (pivot == null) {
        pivot =
            accessibilityFocusMonitor.getAccessibilityFocus(
                /* useInputFocusIfEmpty= */ true,
                /* requireEditable= */ false,
                /* isCurrent= */ Filter.node(TraversalTreeCache::holds));
      }
    }

    AccessibilityNodeInfoCompat rootForMissingPivot =
        pivot == null ? AccessibilityServiceCompatUtils.getRootInActiveWindow(service) : null;
    // A scroll focus can have succeeded while Android's cached focus is missing or still on the
    // old node. Check our last successful native move only when it disagrees with that cache.
    if (isMoveToNextOrPreviousItem(navigationAction)
        && lastAutoScrollUptime != 0
        && SystemClock.uptimeMillis() - lastAutoScrollUptime < MAX_DEFER_MS
        && (pivot == null || !WebInterfaceUtils.supportsWebActions(pivot))
        && actorState != null
        && actorState.getFocusHistory() != null) {
      FocusActionRecord record =
          actorState.getFocusHistory().getLatestFocusActionRecordIncludingPending();
      if (record != null
          && record.getExtraInfo().sourceAction == FocusActionInfo.LOGICAL_NAVIGATION) {
        AccessibilityNodeInfoCompat latest = record.getFocusedNode();
        AccessibilityNodeInfoCompat windowNode = pivot == null ? rootForMissingPivot : pivot;
        if (!latest.equals(pivot)
            && windowNode != null
            && latest.getWindowId() == windowNode.getWindowId()
            && !WebInterfaceUtils.supportsWebActions(latest)
            && latest.refresh()
            && latest.isAccessibilityFocused()
            && AccessibilityNodeInfoUtils.isVisible(latest)) {
          LogUtils.d(TAG, "Continuing from the native focus set after the scroll.");
          pivot = latest;
        }
      }
    }

    if ((pivot == null || WebInterfaceUtils.isWebDocumentRoot(pivot))
        && canRecoverWebPivot(navigationAction)
        && actorState != null && actorState.getFocusHistory() != null) {
      FocusActionRecord record =
          actorState.getFocusHistory().getLatestFocusActionRecordIncludingPending();
      ScreenState stableState = (screenState == null ? null : screenState.getStableScreenState());
      int targetWindowId =
          pivot != null
              ? pivot.getWindowId()
              : (rootForMissingPivot != null ? rootForMissingPivot.getWindowId() : -1);
      boolean windowMatches =
          targetWindowId != -1
              && (stableState == null
                  || stableState.getActiveWindow() == null
                  || stableState.getActiveWindow().getId() == targetWindowId);
      long now = SystemClock.uptimeMillis();
      if (record != null
          && record.getExtraInfo().sourceAction == FocusActionInfo.LOGICAL_NAVIGATION
          && now >= record.getActionTime()
          && now - record.getActionTime() < LOST_PIVOT_MS
          && windowMatches) {
        AccessibilityNodeInfoCompat surviving =
            pivot != null
                ? record.getSurvivingWebPivot(pivot)
                : record.getSurvivingWebPivotInWindow(targetWindowId);
        if (surviving != null) {
          LogUtils.d(TAG, "Continue in the same web document from the last confirmed element.");
          pivot = surviving;
        }
      }
    }

    boolean skipKeyboard =
        navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
            && navigationAction.targetType != NavigationTarget.TARGET_WINDOW
            && TraversalStrategyUtils.isLogicalDirection(navigationAction.searchDirection);
    if (pivot != null) {
      if (!skipKeyboard || !AccessibilityNodeInfoUtils.isKeyboard(pivot)) {
        return pivot;
      }
      pivot = accessibilityFocusMonitor.getInputFocus();
      if (pivot != null && !AccessibilityNodeInfoUtils.isKeyboard(pivot)) {
        return pivot;
      }
    }

    // If we cannot find a pivot, or the pivot is not accessible, choose the root node of the active
    // window.
    // TODO: We might need to define our own "active window" in TalkBack side.
    AccessibilityNodeInfoCompat root =
        rootForMissingPivot != null
            ? rootForMissingPivot
            : AccessibilityServiceCompatUtils.getRootInActiveWindow(service);
    if (skipKeyboard && AccessibilityNodeInfoUtils.isKeyboard(root)) {
      ScreenState stableScreenState = screenState.getStableScreenState();
      root =
          stableScreenState == null
              ? null
              : AccessibilityWindowInfoUtils.getRootCompat(stableScreenState.getActiveWindow());
    }
    // The focused node was removed from the window — an app re-laying-out its content, such as a
    // blocked ad slot collapsing, does this. Starting from the window root would send the user
    // back to the top of the page, so carry on from the node nearest where the last navigation
    // started instead.
    AccessibilityNodeInfoCompat nearest =
        (root == null)
            ? null
            : TraversalTreeCache.pivotAfterRemoval(
                root, goesForward(navigationAction), lastFocusedNode());
    if (nearest != null && nearest.refresh()) {
      pivot = nearest;
    } else {
      pivot = root;
    }
    return skipKeyboard && AccessibilityNodeInfoUtils.isKeyboard(pivot) ? null : pivot;
  }

  /**
   * Whether {@code list}, which has focus, holds the node that the last navigation focused shortly
   * before, rather than having been focused itself.
   */
  private boolean focusFellToListAfterNavigation(AccessibilityNodeInfoCompat list) {
    if (actorState == null || actorState.getFocusHistory() == null) {
      return false;
    }
    FocusActionRecord record = actorState.getFocusHistory().getLastFocusActionRecord();
    if (record == null
        || record.getExtraInfo().sourceAction != FocusActionInfo.LOGICAL_NAVIGATION
        || SystemClock.uptimeMillis() - record.getActionTime() >= LOST_PIVOT_MS) {
      return false;
    }
    AccessibilityNodeInfoCompat last = record.getFocusedNode();
    return !last.equals(list) && AccessibilityNodeInfoUtils.hasAncestor(last, list);
  }

  /** How recent the last navigation in a window must be for its place to stand in for lost focus. */
  private static final long LOST_PIVOT_MS = 10_000;

  /**
   * Returns the node to go on from when focus was lost in the active window just after navigation
   * there, from the place the last navigation started, or null.
   */
  // NOTE: this Javadoc belongs to recoverLostListPivot below; Meridian's commit left it above
  // goesForward, and the port keeps Meridian's layout verbatim.
  /** Whether {@code navigationAction} moves forward in reading order. */
  private boolean goesForward(NavigationAction navigationAction) {
    if (navigationAction.searchDirection == TraversalStrategy.SEARCH_FOCUS_UNKNOWN) {
      return navigationAction.actionType != NavigationAction.SCROLL_BACKWARD
          && navigationAction.actionType != NavigationAction.SCROLL_DOWN
          && navigationAction.actionType != NavigationAction.SCROLL_RIGHT
          && navigationAction.actionType != NavigationAction.JUMP_TO_TOP;
    }
    return TraversalStrategyUtils.getLogicalDirection(
            navigationAction.searchDirection, WindowUtils.isScreenLayoutRTL(service))
        != SEARCH_FOCUS_BACKWARD;
  }

  /** The node focus was last put on, from the focus history, or null. */
  private @Nullable AccessibilityNodeInfoCompat lastFocusedNode() {
    if (actorState == null || actorState.getFocusHistory() == null) {
      return null;
    }
    FocusActionRecord record = actorState.getFocusHistory().getLastFocusActionRecord();
    return record == null ? null : record.getFocusedNode();
  }

  private @Nullable AccessibilityNodeInfoCompat recoverLostListPivot(
      NavigationAction navigationAction) {
    AccessibilityNodeInfoCompat root = AccessibilityServiceCompatUtils.getRootInActiveWindow(service);
    if (root == null) {
      return null;
    }
    int windowId = root.getWindowId();
    boolean recent = TraversalTreeCache.continuesAfterScrolledAway(windowId);
    if (!recent && actorState != null && actorState.getFocusHistory() != null) {
      FocusActionRecord record = actorState.getFocusHistory().getLastFocusActionRecord();
      int sourceAction =
          record != null ? record.getExtraInfo().sourceAction : FocusActionInfo.UNKNOWN;
      recent =
          record != null
              && (sourceAction == FocusActionInfo.LOGICAL_NAVIGATION
                  || sourceAction == FocusActionInfo.TOUCH_EXPLORATION
                  || sourceAction == FocusActionInfo.ENSURE_ON_SCREEN)
              && record.getFocusedNode().getWindowId() == windowId
              && SystemClock.uptimeMillis() - record.getActionTime() < LOST_PIVOT_MS;
    }
    if (!recent) {
      return null;
    }
    AccessibilityNodeInfoCompat lastNode = lastFocusedNode();
    if (com.google.android.accessibility.talkback.focusmanagement.HomeScreenPages.isHomePackage(
        service, root.getPackageName())) {
      // On the home screen, turning a page removes the previous page's focused icon.
      // Avoid pivoting to old-page screen coordinates (which can land near the bottom of
      // the new page); only reuse lastNode if it is still visible on the current page.
      if (lastNode != null
          && lastNode.refresh()
          && lastNode.isVisibleToUser()
          && lastNode.getWindowId() == windowId
          && AccessibilityNodeInfoUtils.shouldFocusNode(lastNode)) {
        LogUtils.i(TAG, "No focus to move from; going on from the place of the last navigation.");
        return lastNode;
      }
      return null;
    }
    boolean continuesAfterScrolledAway = TraversalTreeCache.continuesAfterScrolledAway(windowId);
    if (!continuesAfterScrolledAway
        && lastNode != null
        && lastNode.refresh()
        && lastNode.isVisibleToUser()
        && lastNode.getWindowId() == windowId
        && AccessibilityNodeInfoUtils.shouldFocusNode(lastNode)) {
      LogUtils.i(TAG, "No focus to move from; going on from the place of the last navigation.");
      return lastNode;
    }
    AccessibilityNodeInfoCompat nearest =
        TraversalTreeCache.pivotAfterRemoval(root, goesForward(navigationAction), lastNode);
    if (nearest == null || !nearest.refresh()) {
      if (lastNode != null
          && lastNode.refresh()
          && lastNode.isVisibleToUser()
          && lastNode.getWindowId() == windowId
          && AccessibilityNodeInfoUtils.shouldFocusNode(lastNode)) {
        nearest = lastNode;
      } else {
        return null;
      }
    }
    LogUtils.i(TAG, "No focus to move from; going on from the place of the last navigation.");
    return nearest;
  }

  /**
   * Navigates to a web or native table. Throws exception if the target type is not related to
   * table.
   */
  private boolean navigateToTableTarget(
      @NonNull AccessibilityNodeInfoCompat pivot,
      @NonNull NavigationAction navigationAction,
      @Nullable EventId eventId) {
    if (WebInterfaceUtils.supportsWebActions(pivot)
        && NavigationTarget.supportsTableNavigation(navigationAction.targetType)) {
      return pipeline.returnFeedback(eventId, Feedback.webDirectionHtml(pivot, navigationAction));
    } else if (TableNavigation.isNativeTableGranularity(navigationAction.targetType)) {
      return navigateToNativeTable(pivot, navigationAction, eventId);
    } else {
      throw new IllegalArgumentException(
          "Not supported table navigation targetType: " + navigationAction.targetType);
    }
  }

  /** Navigates to a native table. Show error messages if navigation fails. */
  private boolean navigateToNativeTable(
      @NonNull AccessibilityNodeInfoCompat pivot,
      @NonNull NavigationAction navigationAction,
      @Nullable EventId eventId) {
    AccessibilityNodeInfoCompat tableRoot = AccessibilityNodeInfoUtils.getTableRoot(pivot);
    if (tableRoot == null) {
      LogUtils.w(TAG, "Cannot perform table navigation: invalid tableRoot.");
      showFailureMessageForInvalidTable(eventId);
      return false;
    }
    AccessibilityNodeInfoCompat pivotCell =
        AccessibilityNodeInfoUtils.getTableCellUnderTable(pivot);
    if (pivotCell == null) {
      LogUtils.w(TAG, "Cannot perform table navigation: invalid pivotCell.");
      showFailureMessageForInvalidTable(eventId);
      return false;
    }
    NavigationAction tableNavigationAction =
        NavigationAction.Builder.copy(navigationAction)
            .setPivotIndex(
                Pair.create(
                    pivotCell.getCollectionItemInfo().getRowIndex(),
                    pivotCell.getCollectionItemInfo().getColumnIndex()))
            .build();
    TableNavigation tableNavigation =
        new TableNavigation(tableNavigationAction, tableRoot, focusFinder, eventId);
    boolean result = navigateToTableCell(tableNavigation, pivot);
    if (!result) {
      showFailureMessageForTableNavigationAction(navigationAction, eventId);
    }
    return result;
  }

  /**
   * Navigates to a table cell. Performs auto scroll if the cell is out of the screen.
   *
   * @param tableNavigation The table navigation action.
   * @param pivot The pivot node.
   * @return {@code true} if the cell is successfully navigated to or scrolled to.
   */
  private boolean navigateToTableCell(
      TableNavigation tableNavigation, AccessibilityNodeInfoCompat pivot) {
    boolean result = false;
    AccessibilityNodeInfoCompat focusableNode = tableNavigation.navigateToTableCell();
    if (focusableNode != null) {
      result =
          setAccessibilityFocusInternal(
              focusableNode, tableNavigation.getNavigationAction(), tableNavigation.getEventId());
    }
    // Try to auto scroll to find the cell out of the screen. It scrolls by {@link
    // AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD} or {@link
    // AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD}
    // instead of {@link AccessibilityNodeInfoCompat.ACTION_SCROLL_TO_POSITION} because scroll to
    // position is unreliable in native GridView.
    int scrollAction =
        TraversalStrategyUtils.convertSearchDirectionToScrollAction(
            tableNavigation.getScrollDirection());
    if (!result && tableNavigation.canScroll(scrollAction)) {
      NavigationAction actionForScroll =
          NavigationAction.Builder.copy(tableNavigation.getNavigationAction())
              // Sets to false to avoid scrolling again, except for the far end of a table, which
              // can be more than one scroll away.
              .setShouldScroll(
                  tableNavigation.movesToBoundary()
                      && shouldKeepSearch(tableNavigation.getNavigationAction()))
              .setAutoScrollAttempt(tableNavigation.getNavigationAction().autoScrollAttempt + 1)
              .build();
      AutoScrollSuccessChecker autoScrollChecker =
          createAutoScrollCheckerIfNeeded(
              tableNavigation.getTableRoot(), actionForScroll, scrollAction);
      result =
          performScrollActionInternal(
              ScrollActionRecord.ACTION_AUTO_SCROLL,
              tableNavigation.getTableRoot(),
              pivot,
              scrollAction,
              actionForScroll,
              ScrollTimeout.SCROLL_TIMEOUT_LONG,
              autoScrollChecker,
              tableNavigation.getEventId());
    }
    return result;
  }

  private void handleViewScrolledForTableNavigationAction(
      TableNavigation tableNavigation, AccessibilityNodeInfoCompat pivot) {
    if (navigateToTableCell(tableNavigation, pivot)) {
      return;
    }
    handleViewAutoScrollFailedForTableNavigationAction(tableNavigation);
  }

  private void handleViewAutoScrollFailedForTableNavigationAction(TableNavigation tableNavigation) {
    showFailureMessageForTableNavigationAction(
        tableNavigation.getNavigationAction(), tableNavigation.getEventId());
    focusInitialTable(tableNavigation);
  }

  private void showFailureMessageForTableNavigationAction(
      NavigationAction sourceAction, EventId eventId) {
    announceNativeElement(sourceAction.searchDirection, sourceAction.targetType, eventId);
  }

  private void showFailureMessageForInvalidTable(EventId eventId) {
    announce(service.getString(R.string.table_navigation_not_supported), eventId);
  }

  /**
   * Focus on the first focusable node in the table.
   *
   * <p>This is a fallback method when the navigation action fails.
   */
  private void focusInitialTable(TableNavigation tableNavigation) {
    AccessibilityNodeInfoCompat curFocusNode =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (AccessibilityNodeInfoUtils.isVisible(curFocusNode)) {
      return;
    }
    AccessibilityNodeInfoCompat nodeToFocus =
        tableNavigation.getFirstFocusableByDirection(
            tableNavigation.getTableRoot(), TraversalStrategy.SEARCH_FOCUS_FORWARD);
    setAccessibilityFocusInternal(
        nodeToFocus, tableNavigation.getNavigationAction(), tableNavigation.getEventId());
  }

  /**
   * Handles {@link NavigationAction#DIRECTIONAL_NAVIGATION} actions.
   *
   * @return {@code true} if any accessibility action is successfully performed.
   */
  @VisibleForTesting
  boolean onDirectionalNavigationAction(
      @NonNull AccessibilityNodeInfoCompat pivot,
      boolean ignoreDescendantsOfPivot,
      @NonNull NavigationAction navigationAction,
      @Nullable EventId eventId) {
    if (navigationAction.targetType == NavigationTarget.TARGET_WINDOW) {
      return navigateToWindowTarget(pivot, navigationAction, eventId);
    } else if (isWindowNavigationSupported
        && navigationAction.targetType != NavigationTarget.TARGET_SEARCH
        && TraversalStrategyUtils.isLogicalDirection(navigationAction.searchDirection)
        && pictureInPictureOf(pivot) != null) {
      return leavePictureInPicture(pivot, navigationAction, eventId);
    } else if (NavigationTarget.supportsTableNavigation(navigationAction.targetType)) {
      return navigateToTableTarget(pivot, navigationAction, eventId);
    } else if (NavigationTarget.isWebOnlyTarget(navigationAction.targetType)
        && WebInterfaceUtils.supportsWebActions(pivot)) {
      return navigateToHtmlTarget(pivot, navigationAction, eventId);
    } else if (navigationAction.targetType == NavigationTarget.TARGET_SEARCH) {
      return navigateToScreenSearchTarget(pivot, navigationAction, eventId);
    } else if (navigationAction.targetType == NavigationTarget.TARGET_HTML_ELEMENT_VISITED_LINK) {
      // Apps have no visited links, so scrolling could not bring one on screen.
      return navigateToDefaultOrMacroGranularityTarget(
          pivot,
          ignoreDescendantsOfPivot,
          NavigationAction.Builder.copy(navigationAction).setShouldScroll(false).build(),
          eventId);
    } else {
      int logicalDir =
          TraversalStrategyUtils.getLogicalDirection(
              navigationAction.searchDirection, WindowUtils.isScreenLayoutRTL(service));
      AccessibilityNodeInfoCompat hookTarget =
          AppNavigationHook.Registry.findOverrideTarget(
              pivot, ignoreDescendantsOfPivot, navigationAction, logicalDir);
      if (hookTarget != null
          && setAccessibilityFocusInternal(hookTarget, navigationAction, eventId)) {
        return true;
      }
      return navigateToDefaultOrMacroGranularityTarget(
          pivot, ignoreDescendantsOfPivot, navigationAction, eventId);
    }
  }

  /**
   * Handles {@link NavigationAction#JUMP_TO_TOP} and {@link NavigationAction#JUMP_TO_BOTTOM}
   * actions.
   *
   * @return {@code true} if any accessibility action is successfully performed.
   */
  private boolean onJumpAction(
      AccessibilityNodeInfoCompat pivot, NavigationAction navigationAction, EventId eventId) {
    boolean isNodeFromClank =
        FeatureFlagReader.enableNewJumpNavigationForClank(service)
            && pivot != null
            && pivot.getPackageName() != null
            && pivot.getPackageName().toString().equals(CLANK_PACKAGE_NAME);

    AccessibilityNodeInfoCompat rootNode;
    if (isNodeFromClank) {
      // Finds the first child of the Clank root node that is an ancestor of the pivot node.
      // Restricts the potential jump targets to the same Clank UI section as the pivot node.
      rootNode = AccessibilityNodeInfoUtils.getNthAncestorFromRoot(pivot, 1);
    } else {
      rootNode = AccessibilityNodeInfoUtils.getRoot(pivot);
    }

    if (rootNode == null) {
      LogUtils.w(TAG, "Cannot perform jump action: unable to find root node.");
      return false;
    }

    @SearchDirection
    int searchDirection =
        navigationAction.actionType == NavigationAction.JUMP_TO_TOP
            ? TraversalStrategy.SEARCH_FOCUS_FORWARD
            : TraversalStrategy.SEARCH_FOCUS_BACKWARD;

    TraversalStrategy traversalStrategy =
        buildBoundedLogicalStrategy(rootNode, searchDirection, ORDER_BUILD_FOREGROUND_BUDGET_MS);

    // Always use default granularity when jumping to the beginning/end of the window.
    AccessibilityNodeInfoCompat target =
        TraversalStrategyUtils.findFirstFocusInNodeTree(
            traversalStrategy,
            rootNode,
            searchDirection,
            composeNodeFilter(
                NavigationTarget.TARGET_DEFAULT, traversalStrategy.getSpeakingNodesCache()));
    if (target != null) {
      if (WebInterfaceUtils.supportsWebActions(target)
          && (Role.getRole(target) == Role.ROLE_WEB_VIEW
              || AccessibilityNodeInfoUtils.isNonInteractiveWebContainer(target))) {
        NavigationAction nextNavigationAction =
            new NavigationAction.Builder()
                .setAction(navigationAction.actionType)
                .setDirection(searchDirection)
                .setTarget(NavigationTarget.TARGET_DEFAULT)
                .setInputMode(INPUT_MODE_KEYBOARD)
                .setOriginalNavigationGranularity(CursorGranularity.DEFAULT)
                .setShouldWrap(true)
                .setShouldScroll(true)
                .build();

        return onDirectionalNavigationAction(
            target, /* ignoreDescendantsOfPivot= */ false, nextNavigationAction, eventId);
      }

      // JUMP_TO_TOP makes the focus on the top, so the top-half of the target node may be covered
      // if it's inside a scrollable container. In this case the checking direction should be
      // SEARCH_FOCUS_BACKWARD(and vice versa).
      @SearchDirection
      int ensureOnScreenDirection =
          navigationAction.actionType == NavigationAction.JUMP_TO_TOP
              ? TraversalStrategy.SEARCH_FOCUS_BACKWARD
              : TraversalStrategy.SEARCH_FOCUS_FORWARD;
      ensureOnScreen(target, ensureOnScreenDirection, eventId);
      return setAccessibilityFocusInternal(target, navigationAction, eventId);
    }
    return false;
  }

  /**
   * Handles {@link NavigationAction#SCROLL_FORWARD} and {@link NavigationAction#SCROLL_BACKWARD}
   * actions.
   *
   * @return {@code true} if any accessibility action is successfully performed.
   */
  private boolean onScrollAction(
      @NonNull AccessibilityNodeInfoCompat pivot,
      NavigationAction navigationAction,
      EventId eventId) {
    AccessibilityNodeInfoCompat scrollableNode = null;
    AccessibilityNodeInfoCompat rootNode = null;
    final int scrollAction;
    if (navigationAction.actionType == NavigationAction.SCROLL_FORWARD) {
      scrollAction = AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD;
    } else if (navigationAction.actionType == NavigationAction.SCROLL_BACKWARD) {
      scrollAction = AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD;
    } else {
      throw new IllegalArgumentException("Unknown scroll action.");
    }

    final Filter<AccessibilityNodeInfoCompat> nodeFilter = getScrollFilter(navigationAction);
    if (nodeFilter == null) {
      return false;
    }

    if (AccessibilityNodeInfoUtils.supportsAction(pivot, scrollAction)) {
      // Try to scroll the node itself first. It's useful when focusing on a SeekBar.
      scrollableNode = pivot;
    } else if (pivot.isAccessibilityFocused()) {
      scrollableNode = AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(pivot, nodeFilter);
    }

    if (scrollableNode == null) {
      rootNode = AccessibilityNodeInfoUtils.getRoot(pivot);
      if (rootNode != null) {
        scrollableNode = AccessibilityNodeInfoUtils.searchFromBfs(rootNode, nodeFilter);
      }
    }
    if (scrollableNode == null) {
      return swipePdfView(pivot, navigationAction);
    }
    return performScrollActionInternal(
        ScrollActionRecord.ACTION_SCROLL_COMMAND,
        scrollableNode,
        pivot,
        scrollAction,
        navigationAction,
        eventId);
  }

  /**
   * Handles {@link NavigationAction#SCROLL_UP}, {@link NavigationAction#SCROLL_DOWN}, {@link
   * NavigationAction#SCROLL_LEFT} and {@link NavigationAction#SCROLL_RIGHT} actions.
   *
   * <p>Checks if the pivot node or its ancestors by return value of
   * {@link getScrollOrPageActionFilter), handles pivot node's supported action accordingly.
   *
   * @return {@code true} if any accessibility action is successfully performed.
   */
  private boolean onScrollOrPageAction(
      AccessibilityNodeInfoCompat pivot, NavigationAction navigationAction, EventId eventId) {
    AccessibilityNodeInfoCompat pageOrScrollNode =
        AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(
            pivot, getScrollOrPageActionFilter(navigationAction));
    if (pageOrScrollNode != null) {
      if (Role.getRole(pageOrScrollNode) == Role.ROLE_PAGER) {
        // Scroll the pager node only if the swiping direction is left or right. For swiping up or
        // down, we only scroll the pager node if it's the only scrollable node on the screen. In
        // that case the node will be found via BFS traversal.
        if (navigationAction.actionType == NavigationAction.SCROLL_LEFT
            || navigationAction.actionType == NavigationAction.SCROLL_RIGHT) {
          if (performPageOrScrollAction(navigationAction, pageOrScrollNode, eventId)) {
            return true;
          }
        }
      } else {
        if (performPageOrScrollAction(navigationAction, pageOrScrollNode, eventId)) {
          return true;
        }
      }
    }

    AccessibilityNodeInfoCompat rootNode = AccessibilityNodeInfoUtils.getRoot(pivot);
    AccessibilityNodeInfoCompat nodeFromBfs = null;

    if (navigationAction.actionType == NavigationAction.SCROLL_UP
        || navigationAction.actionType == NavigationAction.SCROLL_DOWN) {
      nodeFromBfs = searchScrollableNodeFromBfs(rootNode, navigationAction, true);
    } else if (navigationAction.actionType == NavigationAction.SCROLL_LEFT
        || navigationAction.actionType == NavigationAction.SCROLL_RIGHT) {
      nodeFromBfs = searchScrollableNodeFromBfs(rootNode, navigationAction, false);
    }

    if (nodeFromBfs != null && performPageOrScrollAction(navigationAction, nodeFromBfs, eventId)) {
      return true;
    }

    if (swipePdfView(pivot, navigationAction)) {
      return true;
    }
    return swipeWindowFallback(pivot, rootNode, navigationAction);
  }

  private boolean swipeWindowFallback(
      AccessibilityNodeInfoCompat pivot,
      @Nullable AccessibilityNodeInfoCompat rootNode,
      NavigationAction navigationAction) {
    if (navigationAction.actionType != NavigationAction.SCROLL_UP
        && navigationAction.actionType != NavigationAction.SCROLL_DOWN
        && navigationAction.actionType != NavigationAction.SCROLL_LEFT
        && navigationAction.actionType != NavigationAction.SCROLL_RIGHT) {
      return false;
    }
    int direction = pdfSwipeDirection(navigationAction.actionType);
    if (direction < 0) {
      return false;
    }
    AccessibilityWindowInfo window = AccessibilityNodeInfoUtils.getWindow(pivot.unwrap());
    if (window != null && window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
      return false;
    }
    DisplayMetrics metrics = service.getResources().getDisplayMetrics();
    Rect screen = new Rect(0, 0, metrics.widthPixels, metrics.heightPixels);
    Rect bounds = new Rect();
    if (rootNode != null) {
      rootNode.getBoundsInScreen(bounds);
    }
    if (bounds.isEmpty()) {
      bounds.set(screen);
    }
    float[] line = PdfViewSwipe.swipeLine(bounds, screen, direction);
    if (line == null || !PdfViewSwipe.send(service, line)) {
      return false;
    }
    LogUtils.d(TAG, "Nothing to scroll for %s, swiping window fallback %s.", navigationAction, bounds);
    return true;
  }

  /**
   * Swipes over the PDF view around {@code pivot} or in its window, for a scroll command that no
   * node takes, as PDF views that move only for touches need. Returns whether it did.
   */
  private boolean swipePdfView(
      AccessibilityNodeInfoCompat pivot, NavigationAction navigationAction) {
    int direction = pdfSwipeDirection(navigationAction.actionType);
    if (direction < 0) {
      return false;
    }
    AccessibilityNodeInfoCompat pdfView = PdfViewSwipe.pdfViewAround(pivot);
    if (pdfView == null) {
      return false;
    }
    Rect bounds = new Rect();
    pdfView.getBoundsInScreen(bounds);
    DisplayMetrics metrics = service.getResources().getDisplayMetrics();
    float[] line =
        PdfViewSwipe.swipeLine(
            bounds, new Rect(0, 0, metrics.widthPixels, metrics.heightPixels), direction);
    if (line == null || !PdfViewSwipe.send(service, line)) {
      LogUtils.d(TAG, "No swipe over the PDF view %s for %s", bounds, navigationAction);
      return false;
    }
    LogUtils.d(TAG, "Nothing to scroll for %s, swiping the PDF view %s.", navigationAction, bounds);
    return true;
  }

  /**
   * The way the finger moves over a PDF view for the scroll command {@code actionType}, as a
   * {@link PdfViewSwipe} direction: Scroll forward and Scroll up move the document up, toward its
   * end. -1 for other actions.
   */
  @VisibleForTesting
  static int pdfSwipeDirection(int actionType) {
    return switch (actionType) {
      case NavigationAction.SCROLL_FORWARD, NavigationAction.SCROLL_UP -> PdfViewSwipe.UP;
      case NavigationAction.SCROLL_BACKWARD, NavigationAction.SCROLL_DOWN -> PdfViewSwipe.DOWN;
      case NavigationAction.SCROLL_LEFT -> PdfViewSwipe.LEFT;
      case NavigationAction.SCROLL_RIGHT -> PdfViewSwipe.RIGHT;
      default -> -1;
    };
  }

  private boolean performPageOrScrollAction(
      NavigationAction navigationAction,
      @Nullable AccessibilityNodeInfoCompat scrollableNode,
      EventId eventId) {
    if (scrollableNode == null) {
      return false;
    }
    // SCROLL_UP/SCROLL_LEFT action means the content should move "UP/LEFT" for this action and
    // rest actions follow the same rule
    switch (navigationAction.actionType) {
      case NavigationAction.SCROLL_UP -> {
        if (AccessibilityNodeInfoUtils.supportsAction(scrollableNode, ACTION_PAGE_DOWN.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_PAGE_DOWN.getId()));
        } else if (AccessibilityNodeInfoUtils.supportsAction(
            scrollableNode, ACTION_SCROLL_DOWN.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_SCROLL_DOWN.getId()));
        } else if (AccessibilityNodeInfoUtils.supportsAction(
            scrollableNode, ACTION_SCROLL_FORWARD.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_SCROLL_FORWARD.getId()));
        }
      }
      case NavigationAction.SCROLL_DOWN -> {
        if (AccessibilityNodeInfoUtils.supportsAction(scrollableNode, ACTION_PAGE_UP.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_PAGE_UP.getId()));
        } else if (AccessibilityNodeInfoUtils.supportsAction(
            scrollableNode, ACTION_SCROLL_UP.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_SCROLL_UP.getId()));
        } else if (AccessibilityNodeInfoUtils.supportsAction(
            scrollableNode, ACTION_SCROLL_BACKWARD.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_SCROLL_BACKWARD.getId()));
        }
      }
      case NavigationAction.SCROLL_LEFT -> {
        if (AccessibilityNodeInfoUtils.supportsAction(scrollableNode, ACTION_PAGE_RIGHT.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_PAGE_RIGHT.getId()));
        } else if (AccessibilityNodeInfoUtils.supportsAction(
            scrollableNode, ACTION_SCROLL_RIGHT.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_SCROLL_RIGHT.getId()));
        } else if (AccessibilityNodeInfoUtils.supportsAction(
            scrollableNode, ACTION_SCROLL_FORWARD.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_SCROLL_FORWARD.getId()));
        }
      }
      case NavigationAction.SCROLL_RIGHT -> {
        if (AccessibilityNodeInfoUtils.supportsAction(scrollableNode, ACTION_PAGE_LEFT.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_PAGE_LEFT.getId()));
        } else if (AccessibilityNodeInfoUtils.supportsAction(
            scrollableNode, ACTION_SCROLL_LEFT.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_SCROLL_LEFT.getId()));
        } else if (AccessibilityNodeInfoUtils.supportsAction(
            scrollableNode, ACTION_SCROLL_BACKWARD.getId())) {
          return pipeline.returnFeedback(
              eventId, Feedback.nodeAction(scrollableNode, ACTION_SCROLL_BACKWARD.getId()));
        }
      }
      default -> {
        return false;
      }
    }
    return false;
  }

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Internal directional navigation methods based on target types.

  /**
   * Navigates to html target from a web pivot.
   *
   * @return {@code true} if any accessibility action is successfully performed.
   */
  private static final long WEB_BOUNDARY_DEDUP_MS = 250L;
  private long lastWebBoundaryAnnouncedUptimeMs = 0L;
  private int lastWebBoundaryTargetType = NavigationTarget.TARGET_DEFAULT;

  private boolean navigateToHtmlTarget(
      AccessibilityNodeInfoCompat pivot, NavigationAction navigationAction, EventId eventId) {
    boolean moved =
        pipeline.returnFeedback(eventId, Feedback.webDirectionHtml(pivot, navigationAction));
    if (moved) {
      Performance.getInstance().onNavigationWeb(eventId);
    }
    if (!moved && navigationAction.targetType != NavigationTarget.TARGET_DEFAULT) {
      // WebActor.navigateToHtmlElement already announced end_of_page/start_of_page for non-default
      // HTML targets; record it so announceNativeElement won't speak the same message a second time.
      lastWebBoundaryAnnouncedUptimeMs = SystemClock.uptimeMillis();
      lastWebBoundaryTargetType = navigationAction.targetType;
    }
    return moved;
  }

  /**
   * Finds next node in a different container (list/grid/pager/recycler/scrollable/containerTitle).
   */
  public AccessibilityNodeInfoCompat findContainerTarget(
      @Nullable AccessibilityNodeInfoCompat start, @NonNull NavigationAction navigationAction) {
    if (start == null) {
      return null;
    }

    @SearchDirection int direction = navigationAction.searchDirection;
    @Nullable AccessibilityNodeInfoCompat root = AccessibilityNodeInfoUtils.getRoot(start);

    Filter<AccessibilityNodeInfoCompat> containerFilter =
        NavigationTarget.createContainerFilter(navigationAction.targetType);
    // Moving by list, table or landmark skips items outside any of them.
    boolean containerRequired = NavigationTarget.isWebOnlyTarget(navigationAction.targetType);
    // Find current container, searching up from current-focus.
    @Nullable AccessibilityNodeInfoCompat containerOld = currentContainer(start, containerFilter);
    LogUtils.v(
        TAG,
        "FocusProcessorForLogicalNavigation.findContainerTarget() containerOld=%s",
        containerOld);

    // Find next node in traversal order that has a different container.
    TraversalStrategy traversalStrategy =
        buildBoundedLogicalStrategy(root, direction, ORDER_BUILD_FOREGROUND_BUDGET_MS);
    @Nullable AccessibilityNodeInfoCompat target =
        TraversalStrategyUtils.searchFocus(
            traversalStrategy,
            start,
            direction,
            Filter.node(
                n -> {
                  @Nullable
                  AccessibilityNodeInfoCompat container = currentContainer(n, containerFilter);
                  return (container != null || !containerRequired)
                      && !Objects.equals(containerOld, container)
                      && AccessibilityNodeInfoUtils.shouldFocusNode(
                          n, traversalStrategy.getSpeakingNodesCache());
                }));
    // Meridian: the previous container is entered at its start, as the next one is, rather than at
    // its last item.
    // Web content keeps the old landing; stepping through a whole page would take long.
    if (target != null
        && direction == TraversalStrategy.SEARCH_FOCUS_BACKWARD
        && NavigationTarget.isContainerTarget(navigationAction.targetType)
        && !WebInterfaceUtils.supportsWebActions(target)) {
      @Nullable
      AccessibilityNodeInfoCompat containerNew = currentContainer(target, containerFilter);
      for (int step = 0; step < MAX_CONTAINER_START_STEPS; step++) {
        @Nullable AccessibilityNodeInfoCompat previous =
            TraversalStrategyUtils.searchFocus(
                traversalStrategy,
                target,
                direction,
                Filter.node(
                    n ->
                        AccessibilityNodeInfoUtils.shouldFocusNode(
                            n, traversalStrategy.getSpeakingNodesCache())));
        if (previous == null
            || !Objects.equals(containerNew, currentContainer(previous, containerFilter))) {
          break;
        }
        target = previous;
      }
    }
    LogUtils.v(
        TAG,
        "FocusProcessorForLogicalNavigation.findContainerTarget() target container=%s",
        currentContainer(target, containerFilter));
    return target;
  }

  /**
   * Returns the list that moving by list item from {@code pivot} goes through item by item, or null
   * when the move isn't by list item or {@code pivot} isn't in a list outside web content.
   */
  private static @Nullable AccessibilityNodeInfoCompat listForListItemTarget(
      AccessibilityNodeInfoCompat pivot,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction) {
    if (navigationAction.targetType != NavigationTarget.TARGET_HTML_ELEMENT_LIST_ITEM
        || ignoreDescendantsOfPivot
        || !TraversalStrategyUtils.isLogicalDirection(navigationAction.searchDirection)) {
      return null;
    }
    return ListItemNavigation.listOf(pivot);
  }

  /**
   * Finds the item of {@code list} after or before the one holding {@code pivot}, passing over the
   * controls inside items. Past the last item on screen, finds the next list item after the list,
   * which the list is scrolled through first, as for other elements.
   */
  private @NonNull NavigationResult findListItemTarget(
      AccessibilityNodeInfoCompat pivot,
      AccessibilityNodeInfoCompat list,
      NavigationAction navigationAction,
      @SearchDirection int logicalDirection,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      TraversalStrategy traversalStrategy,
      EventId eventId) {
    @Nullable
    AccessibilityNodeInfoCompat target =
        ListItemNavigation.target(
            pivot, list, /* forward= */ logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD);
    if (target != null) {
      return NavigationResult.create(target);
    }
    Filter<AccessibilityNodeInfoCompat> outsideList =
        Filter.node(n -> !AccessibilityNodeInfoUtils.hasAncestor(n, list)).and(nodeFilter);
    return findTargetFromNativeElement(
        list, navigationAction, outsideList, traversalStrategy, eventId);
  }

  /** Finds current container (list/grid/pager/recycler/scrollable/containerTitle...) */
  private @Nullable AccessibilityNodeInfoCompat currentContainer(
      @Nullable AccessibilityNodeInfoCompat start,
      Filter<AccessibilityNodeInfoCompat> containerFilter) {
    if (start == null) {
      return null;
    }

    // Search up from start-node.
    @Nullable AccessibilityNodeInfoCompat container =
        AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(start, containerFilter);
    // Meridian: a bar inside a bar, such as a search bar in a toolbar, is one stop: the outer bar.
    if (container != null && AccessibilityNodeInfoUtils.FILTER_BAR.accept(container)) {
      @Nullable AccessibilityNodeInfoCompat outer =
          AccessibilityNodeInfoUtils.getMatchingAncestor(
              container, AccessibilityNodeInfoUtils.FILTER_BAR);
      while (outer != null) {
        container = outer;
        outer =
            AccessibilityNodeInfoUtils.getMatchingAncestor(
                outer, AccessibilityNodeInfoUtils.FILTER_BAR);
      }
    }
    return container;
  }

  /**
   * Navigates into the next or previous window.
   *
   * <p>Called when the user performs window navigation with keyboard shortcuts.
   *
   * @return {@code true} if any accessibility action is successfully performed.
   */
  private boolean navigateToWindowTarget(
      AccessibilityNodeInfoCompat pivot, NavigationAction navigationAction, EventId eventId) {
    AccessibilityWindowInfo currentWindow = AccessibilityNodeInfoUtils.getWindow(pivot.unwrap());

    // When stealing the next window gesture - typically for a heads-up notification - try to
    // put focus on the target first. If this fails, use the default window navigation logic.
    if (stealWindowNavigationTarget != null && stealWindowNavigationTarget.refresh()) {
      stealWindowNavigationTarget =
          AccessibilityNodeInfoUtils.getSelfOrMatchingDescendant(
              stealWindowNavigationTarget, FILTER_SHOULD_FOCUS);
      if (stealWindowNavigationTarget != null) {
        boolean stoleFocus = false;
        boolean isScreenRtl = WindowUtils.isScreenLayoutRTL(service);
        int logicalDirection =
            TraversalStrategyUtils.getLogicalDirection(
                navigationAction.searchDirection, isScreenRtl);
        int stealLogicalDirection =
            TraversalStrategyUtils.getLogicalDirection(
                stealWindowNavigationTargetDirection, isScreenRtl);
        if (logicalDirection == stealLogicalDirection) {
          stoleFocus =
              setAccessibilityFocusInternal(stealWindowNavigationTarget, navigationAction, eventId);
        }
        LogUtils.d(
            TAG,
            "Try to steal focus with target=%s, steal direction=%s, NavigationAction direction=%s,"
                + " stoleFocus=%b ",
            stealWindowNavigationTarget,
            TraversalStrategyUtils.directionToString(stealWindowNavigationTargetDirection),
            TraversalStrategyUtils.directionToString(navigationAction.searchDirection),
            stoleFocus);

        stealWindowNavigationTarget = null;
        stealWindowNavigationTargetDirection = TraversalStrategy.SEARCH_FOCUS_UNKNOWN;
        if (stoleFocus) {
          return true;
        }
        // Stealing focus didn't work, continue with default logic.
      }
    }

    if (!filterWindowForWindowNavigation.accept(currentWindow)) {
      return false;
    }

    // Navigate to pane window target if it is available.
    if (navigateToWindowPaneTarget(pivot, navigationAction, eventId)) {
      return true;
    }

    Map<AccessibilityNodeInfoCompat, Boolean> speakingNodesCache = new HashMap<>();
    WindowTraversal windowTraversal = new WindowTraversal(service);
    boolean isScreenRtl = WindowUtils.isScreenLayoutRTL(service);
    AccessibilityNodeInfoCompat target =
        searchTargetInNextOrPreviousWindow(
            screenState.getStableScreenState(),
            windowTraversal,
            isScreenRtl,
            /* currentFocus= */ null,
            currentWindow,
            navigationAction.searchDirection,
            focusFinder,
            /* isInitialFocus= */ true,
            filterWindowForWindowNavigation,
            composeNodeFilter(NavigationTarget.TARGET_DEFAULT, speakingNodesCache));
    return (target != null) && setAccessibilityFocusInternal(target, navigationAction, eventId);
  }

  /**
   * Navigates into the next or previous window pane.
   *
   * <p>Called when the user performs window navigation with keyboard shortcuts.
   *
   * @return {@code true} if any accessibility action is successfully performed.
   */
  private boolean navigateToWindowPaneTarget(
      @Nullable AccessibilityNodeInfoCompat pivot,
      NavigationAction navigationAction,
      EventId eventId) {
    if (pivot == null) {
      return false;
    }
    if (screenState.getStableScreenState() == null
        || !screenState.getStableScreenState().hasAccessibilityPane(pivot.getWindowId())) {
      // Return if the active window doesn't contain window pane.
      return false;
    }

    @SearchDirection int direction = navigationAction.searchDirection;
    @Nullable AccessibilityNodeInfoCompat root = AccessibilityNodeInfoUtils.getRoot(pivot);
    TraversalStrategy traversalStrategy =
        buildBoundedLogicalStrategy(root, direction, ORDER_BUILD_FOREGROUND_BUDGET_MS);
    @Nullable AccessibilityNodeInfoCompat pivotPaneContainer = currentPaneContainer(pivot);
    // If starting pivot is inside a pane...
    if (pivotPaneContainer != null) {
      // Move focus to the next/previous node outside of this pane container.
      AccessibilityNodeInfoCompat target =
          TraversalStrategyUtils.searchFocus(
              traversalStrategy,
              pivot,
              direction,
              Filter.node(
                  n ->
                      !Objects.equals(pivotPaneContainer, currentPaneContainer(n))
                          && AccessibilityNodeInfoUtils.shouldFocusNode(
                              n, traversalStrategy.getSpeakingNodesCache())));
      if (target != null) {
        return setAccessibilityFocusInternal(target, navigationAction, eventId);
      }
    } else {
      @Nullable AccessibilityNodeInfoCompat targetInWindowPane =
          TraversalStrategyUtils.searchFocus(
              traversalStrategy,
              pivot,
              direction,
              Filter.node(n -> !TextUtils.isEmpty(n.getPaneTitle())));
      if (targetInWindowPane == null) {
        return false;
      }
      // Navigates to the target in window pane.
      AccessibilityNodeInfoCompat target =
          TraversalStrategyUtils.findFirstFocusInNodeTree(
              traversalStrategy,
              targetInWindowPane,
              direction,
              composeNodeFilter(
                  NavigationTarget.TARGET_DEFAULT, traversalStrategy.getSpeakingNodesCache()));
      if (target != null) {
        return setAccessibilityFocusInternal(target, navigationAction, eventId);
      }
    }

    return false;
  }

  /** Finds current window-pane container. */
  private @Nullable AccessibilityNodeInfoCompat currentPaneContainer(
      @Nullable AccessibilityNodeInfoCompat start) {
    return (start == null)
        ? null
        : AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(
            start, Filter.node(n -> !TextUtils.isEmpty(n.getPaneTitle())));
  }

  /**
   * Navigates to screen-search target.
   *
   * @return {@code true} if any accessibility action is successfully performed.
   */
  private boolean navigateToScreenSearchTarget(
      @NonNull AccessibilityNodeInfoCompat pivot,
      NavigationAction navigationAction,
      EventId eventId) {
    CharSequence keyword = searchState.getLastKeyword();
    if (TextUtils.isEmpty(keyword)) {
      LogUtils.d(TAG, "navigateToScreenSearchTarget  keyword empty");
      announce(globalVariables.getScreenSearchNoKeywordHint(), eventId);
      return false;
    }

    AccessibilityNodeInfoCompat target = findSearchTarget(pivot, navigationAction, keyword);
    ScrollableNodeInfo scrollableNodeInfo =
        ScrollableNodeInfo.findScrollableNodeForDirection(
            navigationAction.searchDirection,
            pivot,
            /* includeSelf= */ true,
            WindowUtils.isScreenLayoutRTL(service));
    if (scrollableNodeInfo != null
        && (target == null
            || (!Objects.equals(
                findContainerTarget(pivot, navigationAction),
                findContainerTarget(target, navigationAction))))) {
      // Auto-scroll then search again if no target found on current page or container changed.
      if (autoScroll(scrollableNodeInfo, pivot, navigationAction, eventId)) {
        return true;
      }
    }

    if (target == null) {
      announceNoSearchResult(navigationAction.searchDirection, eventId);
      return false;
    }
    return setAccessibilityFocusInternal(target, navigationAction, eventId);
  }

  /** Finds next or previous screen search target. */
  private @Nullable AccessibilityNodeInfoCompat findSearchTarget(
      @Nullable AccessibilityNodeInfoCompat pivot,
      @NonNull NavigationAction navigationAction,
      CharSequence keyword) {
    if (pivot == null || TextUtils.isEmpty(keyword)) {
      return null;
    }

    @SearchDirection int direction = navigationAction.searchDirection;
    TraversalStrategy traversalStrategy =
        TraversalStrategyUtils.getTraversalStrategy(
            AccessibilityNodeInfoUtils.getRoot(pivot),
            focusFinder,
            OrderedTraversalStrategyConfig.builder()
                .setSearchDirection(direction)
                .setIncludeChildrenOfNodesWithWebActions(true)
                .build());
    AccessibilityNodeInfoCompat focusablePivot =
        AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(
            pivot, AccessibilityNodeInfoUtils.FILTER_SHOULD_FOCUS);
    @Nullable AccessibilityNodeInfoCompat target =
        TraversalStrategyUtils.searchFocus(
            traversalStrategy,
            pivot,
            direction,
            Filter.node(
                node -> {
                  if (node == null) {
                    return false;
                  }
                  if (!AccessibilityNodeInfoUtils.isVisible(node)) {
                    return false;
                  }
                  // Skip the same focusable parent. The search target that should not focus may
                  // have the same focusable parent with the nodes inside the focusable parent. It
                  // will help navigation across different focusable screen-search target.
                  if (Objects.equals(
                      focusablePivot,
                      AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(
                          node, AccessibilityNodeInfoUtils.FILTER_SHOULD_FOCUS))) {
                    return false;
                  }
                  CharSequence nodeText = AccessibilityNodeInfoUtils.getNodeText(node);
                  if (TextUtils.isEmpty(nodeText)) {
                    return false;
                  }
                  return !StringMatcher.findMatches(nodeText.toString(), keyword.toString())
                      .isEmpty();
                }));

    return AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(
        target, AccessibilityNodeInfoUtils.FILTER_SHOULD_FOCUS);
  }

  /**
   * Navigates to default target or macro granularity target.
   *
   * <p>This navigation action happens in four use cases:
   *
   * <ul>
   *   <li>The user is navigating with default granularity
   *   <li>The use is navigating with native macro granularity.
   *   <li>The use is navigating with html macro granularity.
   *   <li>The user is navigating with micro granularity, but reaches edge of current node, and
   *       needs to move focus to another node. In this case {@link
   *       NavigationAction#originalNavigationGranularity} is not {@code null} and {link
   *       CursorGranularity#isMicroGranularity} is {@code true}.
   * </ul>
   *
   * @return {@code true} if any accessibility action is successfully performed.
   */
  /**
   * Builds the node filter for a navigation target type, composing the list-item collapse rule
   * into default-target searches so every search path skips collapsed child buttons alike.
   */
  @VisibleForTesting
  Filter<AccessibilityNodeInfoCompat> composeNodeFilter(
      @TargetType int targetType,
      @Nullable Map<AccessibilityNodeInfoCompat, Boolean> speakingNodesCache) {
    Filter<AccessibilityNodeInfoCompat> nodeFilter =
        NavigationTarget.createNodeFilter(targetType, speakingNodesCache);
    if (targetType != NavigationTarget.TARGET_DEFAULT || nodeFilter == null) {
      return nodeFilter;
    }
    return Filter.<AccessibilityNodeInfoCompat>node(
            node -> !AccessibilityNodeInfoUtils.isKeyboard(node))
        .and(CollapseEngine.composeNodeFilter(service, nodeFilter));
  }

  /**
   * Returns the node that a plain swipe in {@code searchDirection} from {@code pivot} would most
   * likely focus, without scrolling, focusing or changing anything, or null if there is none on
   * screen in the same window. It finds the nodes through the same saved order and node checks
   * as a swipe, so that a swipe that follows finds them already fetched from the app; when there
   * is no saved order yet it guesses the neighbour locally instead of giving up (see below).
   */
  public @Nullable AccessibilityNodeInfoCompat predictTarget(
      @NonNull AccessibilityNodeInfoCompat pivot, @SearchDirection int searchDirection) {
    return predictTarget(pivot, searchDirection, NavigationTarget.TARGET_DEFAULT);
  }

  /**
   * Returns the node that a swipe in {@code searchDirection} from {@code pivot} at the granularity
   * whose target type is {@code targetType} would most likely focus, or null if it cannot be
   * worked out. Only target types whose real move searches the saved order with a node filter can
   * be predicted this way: the plain target, headings, controls and links. The others move by
   * their own means (the page itself for web elements, a table walk, a screen search, another
   * window), so they are not predicted. A wrong prediction only wastes the prepared speech: the
   * real swipe re-derives its target and never reads this prediction.
   */
  private record SlowPrediction(
      AccessibilityNodeInfoCompat pivot, int direction, int targetType, long revision) {}
  private @Nullable SlowPrediction slowPrediction;

  public @Nullable AccessibilityNodeInfoCompat predictTarget(
      @NonNull AccessibilityNodeInfoCompat pivot,
      @SearchDirection int searchDirection,
      @TargetType int targetType) {
    if (!isPredictableTargetType(targetType)
        || !TraversalStrategyUtils.isLogicalDirection(searchDirection)) {
      // Round-3 Q11: the failed prediction is counted here, in total and by cause. Every
      // production caller funnels through this method — the prepare pass via
      // DirectionNavigationActor, and task delegation — so the count below replaces the
      // one the prepare pass used to keep, and the four causes sum exactly to NO_TARGET.
      noteNoTarget(PreparedSpeechWork.NO_TARGET_UNPREDICTABLE);
      return null;
    }
    if (WebInterfaceUtils.supportsWebActions(pivot)) {
      noteNoTarget(PreparedSpeechWork.NO_TARGET_WEB_PIVOT);
      return null;
    }
    // Prefer the saved reading order: building one takes from about 10 ms to, in a big app, a
    // few hundred, on the main thread, where a swipe that starts meanwhile would wait for it. A
    // swipe saves the order it builds, so the next prediction has one. The root comes from the
    // saved order too, as asking the window for it would wait for the app.
    TraversalStrategy traversalStrategy = TraversalTreeCache.orderForPrediction(pivot);
    if (traversalStrategy == null) {
      // Q7: no saved order yet — guess the neighbour locally instead of giving up. A
      // SimpleTraversalStrategy finds the next/previous node from the pivot with no whole-tree
      // build, the same local fallback navigation already uses in churning/burst windows. The
      // search below, and the window/visibility checks after it, are unchanged.
      traversalStrategy = new SimpleTraversalStrategy();
    }
    Filter<AccessibilityNodeInfoCompat> nodeFilter =
        composeNodeFilter(targetType, traversalStrategy.getSpeakingNodesCache());
    AccessibilityNodeInfoCompat target;
    if (traversalStrategy instanceof SimpleTraversalStrategy) {
      TraversalStrategy localOrder = traversalStrategy;
      long revision = TraversalTreeCache.revision();
      long started = SystemClock.uptimeMillis();
      try {
        target = TraversalBudget.run(started + 8, () ->
            TraversalStrategyUtils.searchFocus(localOrder, pivot, searchDirection,
                Filter.node(node -> {
                  TraversalBudget.check();
                  return nodeFilter.accept(node);
                })));
      } catch (CancellationException exhausted) {
        if (SystemClock.uptimeMillis() - started >= 100) {
          slowPrediction = new SlowPrediction(pivot, searchDirection, targetType, revision);
        }
        noteNoTarget(PreparedSpeechWork.NO_TARGET_SEARCH_EMPTY);
        return null;
      }
    } else {
      target = TraversalStrategyUtils.searchFocus(traversalStrategy, pivot, searchDirection, nodeFilter);
    }
    if (target == null) {
      noteNoTarget(PreparedSpeechWork.NO_TARGET_SEARCH_EMPTY);
      return null;
    }
    if (target.getWindowId() != pivot.getWindowId()
        || !target.isVisibleToUser()
        || WebInterfaceUtils.supportsWebActions(target)) {
      noteNoTarget(PreparedSpeechWork.NO_TARGET_TARGET_REJECTED);
      return null;
    }
    return target;
  }

  /** Counts a failed prediction, in total and by cause (round-3 Q11). */
  private static void noteNoTarget(PreparedSpeechWork cause) {
    Performance perf = Performance.getInstance();
    perf.onPreparedSpeechWork(PreparedSpeechWork.NO_TARGET);
    perf.onPreparedSpeechWork(cause);
  }

  /** Whether a swipe at a granularity with this target type searches the saved reading order. */
  @VisibleForTesting
  static boolean isPredictableTargetType(@TargetType int targetType) {
    return targetType == NavigationTarget.TARGET_DEFAULT
        || targetType == NavigationTarget.TARGET_HEADING
        || targetType == NavigationTarget.TARGET_CONTROL
        || targetType == NavigationTarget.TARGET_LINK;
  }

  private @Nullable OrderedTraversalStrategy rereadIncompleteOrder(
      AccessibilityNodeInfoCompat root) {
    if (!TraversalTreeCache.startReread(root.getWindowId())) {
      return null;
    }
    @Nullable AccessibilityNodeInfoCompat activeRoot =
        AsyncTraversalOrder.readWindowRoot(service, root.getWindowId());
    if (activeRoot == null || activeRoot.getWindowId() != root.getWindowId()) {
      return null;
    }
    long rereadStart = SystemClock.uptimeMillis();
    WindowNodePrefetcher.prefetch(activeRoot, service.getPackageName());
    OrderedTraversalStrategy reread;
    try {
      reread =
          TraversalBudget.run(
              rereadStart + ORDER_BUILD_BUDGET_MS,
              () -> new OrderedTraversalStrategy(activeRoot));
    } catch (CancellationException exhausted) {
      TraversalTreeCache.noteSlowBuild(
          root.getWindowId(), SystemClock.uptimeMillis() - rereadStart, true);
      return null;
    }
    LogUtils.i(
        TAG,
        "Order of window %d missed children; read again, %s",
        root.getWindowId(),
        reread.missesChildren() ? "still incomplete" : "complete");
    return reread;
  }

  private @Nullable ScreenElementsNavigator screenElementsNavigator;

  private ScreenElementsNavigator screenElementsNavigator() {
    if (screenElementsNavigator == null) {
      screenElementsNavigator = new ScreenElementsNavigator(service, focusFinder);
    }
    return screenElementsNavigator;
  }

  private @Nullable Boolean navigateAroundScreenElements(
      AccessibilityNodeInfoCompat pivot,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction,
      @SearchDirection int logicalDirection,
      EventId eventId) {
    return screenElementsNavigator()
        .navigateAroundScreenElements(
            pivot,
            ignoreDescendantsOfPivot,
            navigationAction,
            logicalDirection,
            eventId,
            new ScreenElementsNavigator.Callback() {
              @Override
              public boolean focusNode(
                  AccessibilityNodeInfoCompat target,
                  NavigationAction action,
                  EventId id) {
                return setAccessibilityFocusInternal(target, action, id);
              }

              @Override
              public boolean continueFromAnchor(
                  AccessibilityNodeInfoCompat anchor,
                  boolean ignoreDesc,
                  NavigationAction action,
                  EventId id) {
                return navigateToDefaultOrMacroGranularityTarget(anchor, ignoreDesc, action, id);
              }
            });
  }

  private void orderScreenElements() {
    screenElementsNavigator().orderScreenElements();
  }
  private boolean navigateToDefaultOrMacroGranularityTarget(
      @NonNull AccessibilityNodeInfoCompat pivot,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction,
      EventId eventId) {
    return navigateToDefaultOrMacroGranularityTarget(
        pivot, ignoreDescendantsOfPivot, navigationAction, /* htmlActionFailed= */ false, eventId);
  }

  private boolean navigateToDefaultOrMacroGranularityTarget(
      @NonNull AccessibilityNodeInfoCompat pivot,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction,
      boolean htmlActionFailed,
      EventId eventId) {
    LocalTraversalOrder previous = currentLocalOrder;
    currentLocalOrder = null;
    try {
      return navigateWithTraversalOrder(
          pivot, ignoreDescendantsOfPivot, navigationAction, htmlActionFailed, eventId);
    } catch (LocalTraversalOrder.MismatchException mismatch) {
      if (currentLocalOrder != null) {
        currentLocalOrder.finish();
        currentLocalOrder = null;
      }
      return retryWithFreshOrder(
          pivot, ignoreDescendantsOfPivot, navigationAction, htmlActionFailed, eventId);
    } finally {
      if (currentLocalOrder != null) currentLocalOrder.finish();
      currentLocalOrder = previous;
    }
  }

  private @Nullable LocalTraversalOrder currentLocalOrder;
  private boolean readingWindowAgain;
  private boolean forceRereadRootOnRetry;
  private boolean skipScrollAtEdgeOnRetry;

  private boolean retryWithFreshOrder(
      AccessibilityNodeInfoCompat pivot, boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction, boolean htmlActionFailed, EventId eventId) {
    return retryWithFreshOrder(
        pivot,
        ignoreDescendantsOfPivot,
        navigationAction,
        htmlActionFailed,
        eventId,
        /* forceReread= */ true,
        /* skipScrollCheck= */ false);
  }

  private boolean retryWithFreshOrder(
      AccessibilityNodeInfoCompat pivot,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction,
      boolean htmlActionFailed,
      EventId eventId,
      boolean forceReread,
      boolean skipScrollCheck) {
    if (readingWindowAgain) return false;
    if (forceReread) {
      if (BuildVersionUtils.isAtLeastU()) {
        AccessibilityNodeInfoCompat root =
            AsyncTraversalOrder.readWindowRoot(service, pivot.getWindowId());
        if (root != null) service.clearCachedSubtree(root.unwrap());
      }
      TraversalTreeCache.clear("reread at edge");
      pivot.refresh();
    }
    readingWindowAgain = true;
    forceRereadRootOnRetry = forceReread;
    skipScrollAtEdgeOnRetry = skipScrollCheck;
    try {
      return navigateWithTraversalOrder(
          pivot, ignoreDescendantsOfPivot, navigationAction, htmlActionFailed, eventId);
    } finally {
      readingWindowAgain = false;
      forceRereadRootOnRetry = false;
      skipScrollAtEdgeOnRetry = false;
    }
  }

  private boolean navigateWithTraversalOrder(
      @NonNull AccessibilityNodeInfoCompat pivot,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction,
      boolean htmlActionFailed,
      EventId eventId) {
    int searchDirection = navigationAction.searchDirection;
    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            searchDirection, WindowUtils.isScreenLayoutRTL(service));
    if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD
        || logicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
      lastLogicalDirection = logicalDirection;
      lastLogicalDirectionUptime = SystemClock.uptimeMillis();
    }

    if (ScreenElements.isShowing()
        && navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
        && TraversalStrategyUtils.isLogicalDirection(searchDirection)) {
      @Nullable Boolean handled =
          navigateAroundScreenElements(
              pivot, ignoreDescendantsOfPivot, navigationAction, logicalDirection, eventId);
      if (handled != null) {
        return handled;
      }
    }

    if (!htmlActionFailed
        && !ignoreDescendantsOfPivot
        && navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
        && TraversalStrategyUtils.isLogicalDirection(searchDirection)
        && WebInterfaceUtils.supportsWebActions(pivot)
        && !(Role.getRole(pivot) == Role.ROLE_WEB_VIEW
            && navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
            && logicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD)) {
      TraversalTreeCache.rememberPivot(pivot);
      if (navigateToHtmlTargetExpectingFocus(pivot, navigationAction, eventId)) {
        reachEdge = false;
        return true;
      }
      htmlActionFailed = true;
    }

    boolean confirmedEdge =
        !readingWindowAgain
            && !ignoreDescendantsOfPivot
            && isMoveToNextOrPreviousItem(navigationAction)
            && !WebInterfaceUtils.supportsWebActions(pivot)
            && isConfirmedEdge(pivot, searchDirection);
    if (confirmedEdge && !wrapAround) {
      announceNativeElement(logicalDirection, navigationAction.targetType, eventId);
      LogUtils.v(TAG, "Fast-path confirmed edge in direction=" + searchDirection);
      return false;
    }

    // Asking the window for its root waits for the app on every swipe, so take the root of the
    // saved reading order when that holds the pivot.
    long[] rootWork = Performance.getInstance().beginNavigationWork();
    AccessibilityNodeInfoCompat cachedRoot = TraversalTreeCache.rootFor(pivot);
    AccessibilityNodeInfoCompat rootNode = (readingWindowAgain && forceRereadRootOnRetry)
        ? AsyncTraversalOrder.readWindowRoot(service, pivot.getWindowId())
        : cachedRoot != null ? cachedRoot : AccessibilityNodeInfoUtils.getRoot(pivot);
    Performance.getInstance().endNavigationWork(eventId, "root", rootWork);
    if (rootNode == null) {
      LogUtils.w(TAG, "Cannot perform navigation action: unable to find root node.");
      return false;
    }

    // Build the window's traversal tree once and share it with the edge checks below, which would
    // otherwise each build their own copy of the same tree. Reuse the tree of the last swipe if
    // nothing in the window has changed since.
    TraversalStrategy traversalStrategy = null;
    if (TraversalStrategyUtils.isLogicalDirection(searchDirection)) {
      traversalStrategy = TraversalTreeCache.get(rootNode, pivot);
    }
    boolean usedSavedTree = traversalStrategy != null;
    Performance.getInstance().onNavigationDetail(eventId, "order_cache_hit", usedSavedTree ? 1 : 0);
    // In a frequently changing feed, rebuilding a complete traversal order on the UI
    // thread after every swipe blocks touch exploration as well. Prefer local traversal
    // for ordinary next/previous gestures until the feed becomes quiet.
    boolean canUseLiveOrder =
        navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
            && isMoveToNextOrPreviousItem(navigationAction)
            && !NodeOverrides.hasSource();
    SlowPrediction prediction = slowPrediction;
    slowPrediction = null;
    boolean buildAfterSlowPrediction = prediction != null && !ignoreDescendantsOfPivot
        && prediction.revision() == TraversalTreeCache.revision()
        && pivot.equals(prediction.pivot()) && searchDirection == prediction.direction()
        && navigationAction.targetType == prediction.targetType();
    if (traversalStrategy == null && canUseLiveOrder && !readingWindowAgain && !buildAfterSlowPrediction
        && (resumeLive || TraversalTreeCache.shouldUseLiveTraversal(rootNode.getWindowId()))) {
      traversalStrategy = new SimpleTraversalStrategy();
      TraversalTreeCache.noteLiveAnswer();
      Performance.getInstance().onNavigationDetail(eventId, "adaptive_live_order", 1);
    }
    if (traversalStrategy == null && canUseLiveOrder && !readingWindowAgain
        && !ignoreDescendantsOfPivot && isMoveToNextOrPreviousItem(navigationAction)
        && TraversalTreeCache.canUseLocalOrder(pivot.getWindowId())) {
      if (LocalTraversalOrder.isCompose(pivot)) {
        TraversalTreeCache.useWholeOrderForCompose(rootNode);
      } else {
        currentLocalOrder = LocalTraversalOrder.start(pivot, rootNode, () -> {
          TraversalStrategy full = buildWindowOrder(rootNode, searchDirection);
          return full instanceof OrderedTraversalStrategy ordered ? ordered : null;
        });
        traversalStrategy = currentLocalOrder;
      }
    }
    if (traversalStrategy == null && LatencyExperiments.Feature.ASYNC_ORDER.enabled()
        && TraversalTreeCache.getEnabled() && !NodeOverrides.hasSource()
        && TraversalStrategyUtils.isLogicalDirection(searchDirection) && !resumingOrder
        && !readingWindowAgain) {
      orderPending = true;
      boolean attemptedWebAction = htmlActionFailed;
      AccessibilityNodeInfoCompat savedPivot = AccessibilityNodeInfoCompat.obtain(pivot);
      boolean plainSwipe = canUseLiveOrder && !ignoreDescendantsOfPivot && !htmlActionFailed
          && !buildAfterSlowPrediction && TraversalTreeCache.getBurstLiveAnswerEnabled();
      boolean bounded = plainSwipe && TraversalTreeCache.inNavigationBurst();
      boolean allowLiveFallback = bounded || (plainSwipe && !LocalTraversalOrder.isCompose(pivot)
          && !WebInterfaceUtils.supportsWebActions(pivot));
      int initialWindow = activeNavigationWindow();
      java.util.function.Consumer<AsyncTraversalOrder.Result> resume = result -> {
        orderPending = false;
        boolean leftWindow =
            leftNavigationWindow(savedPivot.getWindowId(), initialWindow, activeNavigationWindow());
        if (leftWindow || result == AsyncTraversalOrder.Result.CANCELLED) {
          discardWaitingNavigations();
          savedPivot.recycle();
          Performance.getInstance().onNavigationFailed(eventId,
              leftWindow ? "order_window_changed" : "order_async_cancelled");
          return;
        }
        resumingOrder = true;
        resumeLive = allowLiveFallback && result != AsyncTraversalOrder.Result.READY;
        try {
          Performance.getInstance().onNavigationDetail(eventId, "order_async_fallback",
              result == AsyncTraversalOrder.Result.READY ? 0 : 1);
          AccessibilityNodeInfoCompat resumePivot = result == AsyncTraversalOrder.Result.READY
              ? savedPivot : getPivotNodeForNavigationAction(navigationAction);
          if (resumePivot != null && resumePivot.getWindowId() != savedPivot.getWindowId()) {
            discardWaitingNavigations();
            Performance.getInstance().onNavigationFailed(eventId, "order_window_changed");
            return;
          }
          if (resumePivot == null || !navigateToDefaultOrMacroGranularityTarget(
              resumePivot, ignoreDescendantsOfPivot, navigationAction,
              attemptedWebAction && resumePivot.equals(savedPivot), eventId)) {
            Performance.getInstance().onNavigationFailed(eventId, "no_target_after_order");
          }
        } finally {
          resumeLive = false;
          resumingOrder = false;
          savedPivot.recycle();
          if (!deferredNavigations.isEmpty()) scheduleQueuedSwipes(0);
          if (!orderQueue.isEmpty()) earlyScrollCheckHandler.post(this::drainOrderQueue);
        }
      };
      AsyncTraversalOrder.requestFresh(service, rootNode.getWindowId(), eventId,
          bounded ? AsyncTraversalOrder.boundedSwipe(resume) : resume);
      return true;
    }
    if (traversalStrategy == null) {
      if (!readingWindowAgain && !buildAfterSlowPrediction && TraversalTreeCache.getBurstLiveAnswerEnabled()
          && TraversalTreeCache.inNavigationBurst()) {
        traversalStrategy = new SimpleTraversalStrategy();
        TraversalTreeCache.noteLiveAnswer();
      } else {
        boolean trace = LogUtils.shouldLog(Log.DEBUG);
        // Measure this even with debug logging off. An expensive full traversal is
        // sufficient evidence to avoid another full-window walk on the next swipe.
        long buildStart = SystemClock.uptimeMillis();
        if (trace) {
          Trace.beginSection("BuildTraversalStrategy");
        }
        long[] orderWork = Performance.getInstance().beginNavigationWork();
        boolean budgetExceeded = false;
        try {
          if (canUseLiveOrder && TraversalTreeCache.getBurstLiveAnswerEnabled()) {
            traversalStrategy = TraversalBudget.run(buildStart + ORDER_BUILD_BUDGET_MS,
                () -> TraversalStrategyUtils.getTraversalStrategy(
                    rootNode, focusFinder, searchDirection));
          } else if (TraversalStrategyUtils.isLogicalDirection(searchDirection)
              && TraversalTreeCache.getBurstLiveAnswerEnabled()) {
            WindowNodePrefetcher.prefetch(rootNode, service.getPackageName());
            long fgDeadline = buildStart + ORDER_BUILD_FOREGROUND_BUDGET_MS;
            boolean[] timedOut = new boolean[1];
            OrderedTraversalStrategy ordered =
                new OrderedTraversalStrategy(
                    rootNode,
                    () -> {
                      if (SystemClock.uptimeMillis() >= fgDeadline) {
                        timedOut[0] = true;
                        return true;
                      }
                      return false;
                    });
            if (timedOut[0]) {
              budgetExceeded = true;
              traversalStrategy = new SimpleTraversalStrategy();
              TraversalTreeCache.noteLiveAnswer();
              Performance.getInstance().onNavigationDetail(eventId, "order_sync_budget_exhausted", 1);
            } else {
              traversalStrategy = ordered;
            }
          } else {
            WindowNodePrefetcher.prefetch(rootNode, service.getPackageName());
            traversalStrategy =
                TraversalStrategyUtils.getTraversalStrategy(rootNode, focusFinder, searchDirection);
          }
        } catch (CancellationException exhausted) {
          budgetExceeded = true;
          traversalStrategy = new SimpleTraversalStrategy();
          TraversalTreeCache.noteLiveAnswer();
          Performance.getInstance().onNavigationDetail(eventId, "order_sync_budget_exhausted", 1);
        } finally {
          Performance.getInstance().endNavigationWork(eventId, "order_sync", orderWork);
          long buildDuration = SystemClock.uptimeMillis() - buildStart;
          TraversalTreeCache.noteSlowBuild(rootNode.getWindowId(), buildDuration, budgetExceeded);
          if (trace) {
            Trace.endSection();
            if (!budgetExceeded) {
              TraversalTreeCache.noteBuild(buildDuration);
            }
          }
        }
        if (traversalStrategy instanceof OrderedTraversalStrategy orderedStrategy
            && orderedStrategy.missesChildren()) {
          OrderedTraversalStrategy reread = rereadIncompleteOrder(rootNode);
          if (reread != null) {
            traversalStrategy = reread;
          }
        }
        if (traversalStrategy instanceof OrderedTraversalStrategy orderedStrategy
            && !orderedStrategy.missesChildren()) {
          TraversalTreeCache.put(rootNode, orderedStrategy);
        }
      }
    }

    Performance.getInstance().onNavigationStage(eventId, "ORDER_READY");
    TraversalStrategyUtils.EdgeSearch edgeSearch =
        isMoveToNextOrPreviousItem(navigationAction)
            ? new TraversalStrategyUtils.EdgeSearch(
                Filter.node(node -> isWebViewToEnter(node, navigationAction)))
            : null;
    if (!revealingOffscreen && !skipScrollAtEdgeOnRetry && !confirmedEdge) {
      @RevealResult
      int scroll = scrollAtEdge(
          pivot,
          ignoreDescendantsOfPivot,
          navigationAction,
          logicalDirection,
          reusableWindowTraversalStrategy(traversalStrategy, rootNode, pivot),
          edgeSearch,
          eventId);
      if (scroll == REVEAL_SHOWN) {
        revealingOffscreen = true;
        try {
          return navigateToDefaultOrMacroGranularityTarget(
              pivot, ignoreDescendantsOfPivot, navigationAction, htmlActionFailed, eventId);
        } finally {
          revealingOffscreen = false;
        }
      }
      if (scroll == REVEAL_MOVED) {
        return true;
      }
    }

    Filter<AccessibilityNodeInfoCompat> nodeFilter =
        composeNodeFilter(navigationAction.targetType, traversalStrategy.getSpeakingNodesCache());
    if (ignoreDescendantsOfPivot) {
      final AccessibilityNodeInfoCompat pivotCopy = pivot;
      nodeFilter =
          new Filter<AccessibilityNodeInfoCompat>() {
            @Override
            public boolean accept(AccessibilityNodeInfoCompat node) {
              return !AccessibilityNodeInfoUtils.hasAncestor(node, pivotCopy);
            }
          }.and(nodeFilter);
    }

    NavigationResult navigationResult = NavigationResult.create(NavigationResult.Type.EMPTY);
    // Moving by list item in a list goes from item to item of that list.
    @Nullable
    AccessibilityNodeInfoCompat list =
        listForListItemTarget(pivot, ignoreDescendantsOfPivot, navigationAction);

    // Search for target node within current window.
    // Consider the following linear order when navigating between web elements and native elements
    // assuming that a WebView container is positioned between native elements:
    // - Forward: Native elements -> WebView container -> web elements -> native elements.
    // - Backward: Native elements -> web elements -> WebView container -> native elements.
    // Note: the design assumes there is only one WebView and multiple WebView should be a corner
    // case which is out of the scope.
    if (WebInterfaceUtils.supportsWebActions(pivot)) {
      navigationResult =
          htmlActionFailed
              ? findTargetOutsideWebView(pivot, navigationAction, nodeFilter, traversalStrategy)
              : findTargetFromWebElement(
                  pivot, navigationAction, nodeFilter, traversalStrategy, eventId);
    } else if (NavigationTarget.isContainerTarget(navigationAction.targetType)) {
      navigationResult = NavigationResult.create(findContainerTarget(pivot, navigationAction));
    } else if (list != null) {
      navigationResult =
          findListItemTarget(
              pivot,
              list,
              navigationAction,
              logicalDirection,
              nodeFilter,
              traversalStrategy,
              eventId);
    } else {
      int linkIndex = getLinkIndexFromPivot(pivot, navigationAction);
      if (linkIndex >= 0) {
        navigationResult = NavigationResult.create(pivot);
        navigationResult.setLinkIndex(linkIndex);
      } else {
        navigationResult =
            findTargetFromNativeElement(
                pivot,
                ignoreDescendantsOfPivot,
                navigationAction,
                nodeFilter,
                traversalStrategy,
                edgeSearch,
                eventId);
      }
    }
    if (navigationResult.shouldSkipNavigation()) {
      if (navigationResult.isWebElement()) {
        reachEdge = false;
        LogUtils.d(
            TAG, "Return and reset reachEdge, web element focus will be handled by the framework.");
      }
      return navigationResult.isFocusAvailable();
    }

    if (navigationResult.isEmpty() && !readingWindowAgain && !ignoreDescendantsOfPivot
        && isMoveToNextOrPreviousItem(navigationAction)
        && !WebInterfaceUtils.supportsWebActions(pivot)
        && !confirmedEdge
        && (traversalStrategy instanceof LocalTraversalOrder
            || TraversalTreeCache.hasChangedSinceBuild(rootNode.getWindowId()))) {
      boolean windowChanged = TraversalTreeCache.hasChangedSinceBuild(rootNode.getWindowId());
      return retryWithFreshOrder(
          pivot,
          ignoreDescendantsOfPivot,
          navigationAction,
          htmlActionFailed,
          eventId,
          /* forceReread= */ windowChanged,
          /* skipScrollCheck= */ !windowChanged && !revealingOffscreen);
    }

    if (scrollAfterFindTarget(
        pivot, navigationResult.getNode(), ignoreDescendantsOfPivot, navigationAction, eventId)) {
      return true;
    }

    // Special rule to optimize the traversal order of AutoCompleteTextView suggestions.
    NavigationResult suggestedResult =
        findTargetForEditTextSuggestions(
            pivot, navigationAction, nodeFilter, navigationResult.isEmpty());
    if (!suggestedResult.isEmpty()) {
      navigationResult = suggestedResult;
      LogUtils.d(TAG, "Target is overrided by findSuggestedTargetForEditText");
      if (navigationResult.shouldSkipNavigation()) {
        return navigationResult.isFocusAvailable();
      }
    }

    // No target available in the current window, so navigate across windows.
    if (isWindowNavigationSupported && navigationResult.isEmpty()) {
      navigationResult = findTargetAcrossWindows(pivot, navigationAction, eventId);
      if (navigationResult.shouldSkipNavigation()) {
        return navigationResult.isFocusAvailable();
      }
    }

    // Try to wrap around inside current window if reaching the edge.
    if (reachEdge && navigationAction.shouldWrap && wrapAround && navigationResult.isEmpty()) {
      navigationResult =
          findTargetForWrapAround(rootNode, pivot, navigationAction, traversalStrategy, eventId);
      if (navigationResult.shouldSkipNavigation()) {
        if (navigationResult.isWebElement()) {
          reachEdge = false;
          LogUtils.d(
              TAG,
              "Return and reset reachEdge, web element focus will be handled by the framework.");
        }
        return navigationResult.isFocusAvailable();
      }
    }

    // Special rule to search focus for directional traversal.
    if ((navigationAction.targetType == NavigationTarget.TARGET_DEFAULT)
        && TraversalStrategyUtils.isSpatialDirection(navigationAction.searchDirection)) {
      suggestedResult =
          findTargetForDirectionalTraveral(
              pivot, navigationResult.getNode(), navigationAction.searchDirection);
      if (!suggestedResult.isEmpty()) {
        navigationResult = suggestedResult;
        LogUtils.d(TAG, "Target is overrided by findTargetForDirectionalTraveral");
        if (navigationResult.shouldSkipNavigation()) {
          return navigationResult.isFocusAvailable();
        }
      }
    }

    AccessibilityNodeInfoCompat target = navigationResult.getNode();

    if (target != null
        && target.equals(pivot)
        && !readingWindowAgain
        && navigationResult.getLinkIndex() < 0
        && isMoveToNextOrPreviousItem(navigationAction)
        && (usedSavedTree
            || traversalStrategy instanceof LocalTraversalOrder
            || TraversalTreeCache.hasChangedSinceBuild(rootNode.getWindowId()))) {
      return retryWithFreshOrder(
          pivot, ignoreDescendantsOfPivot, navigationAction, htmlActionFailed, eventId);
    }

    // Recognised screen elements anchored to the target come between it and the pivot, and a view
    // they cover is passed over for its elements.
    if (target != null
        && navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
        && ScreenElements.isShowing()
        && target.getWindowId() == ScreenElements.getHostWindow()) {
      @Nullable AccessibilityNodeInfoCompat element = null;
      if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
        element = ScreenElements.lastBefore(target);
      } else if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD
          && ScreenElements.isCoveredHost(target)) {
        if (ScreenElements.getNeedsOrder()) {
          orderScreenElements();
        }
        element = ScreenElements.firstAfter(target);
      }
      if (element != null) {
        return setAccessibilityFocusInternal(element, navigationAction, eventId);
      }
    }

    // A plain swipe to an already-visible target with no off-screen text can focus first and
    // slide the item on screen behind the speech, avoiding pre-focus IPC edge checks and letting
    // the app emit TYPE_VIEW_ACCESSIBILITY_FOCUSED before starting any scroll animation.
    boolean focusBeforeEnsureOnScreen =
        target != null
            && navigationAction.shouldScroll
            && navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
            && navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
            && target.isVisibleToUser()
            && !hasTextOffScreen(target)
            && isFullyInsideScrollableViewport(target);

    if ((target != null) && navigationAction.shouldScroll && !focusBeforeEnsureOnScreen) {
      boolean scrolled =
          ensureOnScreen(
              target,
              navigationAction.searchDirection,
              reusableWindowTraversalStrategy(traversalStrategy, rootNode, target),
              eventId);
      if (scrolled
          && (scrollCallback == null || !scrollCallback.assumeScrollSuccess())) {
        // REFERTO Framework might not send TYPE_VIEW_SCROLLED event back after
        // ensureOnScreen. Register a scrollCallBack may make the scroll timeout and thus
        // searching nodes outside the scrollable and fail. So we ignore scroll fail in this case
        // by setting assumeScrollSuccess to true. To prevent recursively searching focus after
        // scroll fail, we also check whether the caller comes from assumeScrollSuccess to ensure
        // it only bypass once.
        // TODO: remove the workaround after fixing the bug in framework and a11y
        // event is ready.
        scrollCallback =
            new AutoScrollCallback(this, navigationAction, pivot, /* assumeScrollSuccess= */ true);
        return true;
      }
    }

    if (target != null) {
      int linkIndexToFocus = getLinkIndexForFocus(pivot, navigationResult, navigationAction);
      if (linkIndexToFocus >= 0) {
        // Announce the single link feedback instead of a11y focus feedback.
        announceSingleLinkFocused(LinkUtils.getLinkText(target, linkIndexToFocus), eventId);
        boolean focused =
            setAccessibilityFocusInternal(target, navigationAction, linkIndexToFocus, eventId);
        if (focused && focusBeforeEnsureOnScreen) {
          ensureOnScreenAfterFocus(target, navigationAction.searchDirection, eventId);
        }
        return focused;
      } else {
        boolean focused =
            setAccessibilityFocusInternal(
                target,
                navigationAction,
                /* linkIndex= */ -1,
                columnWrap(pivot, target, navigationAction, logicalDirection),
                eventId);
        if (!focused
            && !readingWindowAgain
            && (usedSavedTree || traversalStrategy instanceof LocalTraversalOrder)) {
          return retryWithFreshOrder(
              pivot, ignoreDescendantsOfPivot, navigationAction, htmlActionFailed, eventId);
        }
        if (focused && focusBeforeEnsureOnScreen) {
          ensureOnScreenAfterFocus(target, navigationAction.searchDirection, eventId);
        }
        return focused;
      }
    }

    // No target found.
    announceNativeElement(logicalDirection, navigationAction.targetType, eventId);
    return false;
  }

  private static boolean isFullyInsideScrollableViewport(AccessibilityNodeInfoCompat target) {
    AccessibilityNodeInfoCompat scrollable =
        AccessibilityNodeInfoUtils.getMatchingAncestor(
            target,
            new Filter<AccessibilityNodeInfoCompat>() {
              @Override
              public boolean accept(AccessibilityNodeInfoCompat node) {
                return node != null
                    && node.isVisibleToUser()
                    && Role.getRole(node) != Role.ROLE_SEEK_CONTROL
                    && !WebInterfaceUtils.supportsWebActions(node)
                    && AccessibilityNodeInfoUtils.isScrollable(node);
              }
            });
    if (scrollable == null) {
      return true;
    }
    Rect targetBounds = new Rect();
    Rect scrollableBounds = new Rect();
    target.getBoundsInScreen(targetBounds);
    scrollable.getBoundsInScreen(scrollableBounds);
    if (targetBounds.isEmpty() || scrollableBounds.isEmpty()) {
      return false;
    }
    return scrollableBounds.contains(targetBounds);
  }

  /** Most descendants of a swipe's target that {@link #hasTextOffScreen} looks at. */
  private static final int MAX_OFF_SCREEN_TEXT_NODES = 32;

  /**
   * Whether {@code target}, which has no description of its own and is read by its contents, has
   * a descendant with text that isn't visible to the user, such as the title of a list row cut off
   * at the list's edge or behind its padding. Only the first {@link #MAX_OFF_SCREEN_TEXT_NODES}
   * descendants are looked at.
   */
  @VisibleForTesting
  static boolean hasTextOffScreen(AccessibilityNodeInfoCompat target) {
    if (hasText(target.getContentDescription())) {
      return false;
    }
    ArrayDeque<AccessibilityNodeInfoCompat> queue = new ArrayDeque<>();
    queue.add(target);
    int checked = 0;
    while (!queue.isEmpty()) {
      AccessibilityNodeInfoCompat node = queue.poll();
      for (int i = 0; i < node.getChildCount(); i++) {
        if (++checked > MAX_OFF_SCREEN_TEXT_NODES) {
          return false;
        }
        AccessibilityNodeInfoCompat child = node.getChild(i);
        if (child == null) {
          continue;
        }
        if (!child.isVisibleToUser()
            && (hasText(child.getText()) || hasText(child.getContentDescription()))) {
          return true;
        }
        queue.add(child);
      }
    }
    return false;
  }

  private static boolean hasText(@Nullable CharSequence text) {
    return text != null && TextUtils.getTrimmedLength(text) > 0;
  }

  /** Generates the speech and hint for the current focused single link. */
  private void announceSingleLinkFocused(String text, EventId eventId) {
    if (TextUtils.isEmpty(text)) {
      LogUtils.w(TAG, "Empty link text");
      return;
    }
    SpeechController.SpeakOptions speakOptions =
        SpeechController.SpeakOptions.create()
            .setQueueMode(SpeechController.QUEUE_MODE_FLUSH_ALL)
            .setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK);
    pipeline.returnFeedback(
        eventId, ProcessorAccessibilityHints.singleLinkToHint(service, compositor));
    pipeline.returnFeedback(eventId, Feedback.speech(text, speakOptions));
  }

  /**
   * Perform auto-scroll action after finding the target. Sometimes the default target might not be
   * the appropriate target so that it needs to do the extra scroll to find the appropriate target
   * later.
   *
   * <p>Note: For Grid, position-to-scroll action helps to scroll grid page while TalkBack needs
   * handling the focus target additionally.
   */
  private boolean scrollAfterFindTarget(
      AccessibilityNodeInfoCompat pivot,
      AccessibilityNodeInfoCompat target,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction,
      EventId eventId) {
    if (WebInterfaceUtils.supportsWebActions(pivot)) {
      // Do not scrollAfterFindTarget for web element due to web already handle this.
      LogUtils.v(TAG, "scrollAfterFindTarget returns due to web element");
      return false;
    }
    // Scrolls for GRID traversal if necessary.
    int searchDirection = navigationAction.searchDirection;
    if (navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
        && TraversalStrategyUtils.isLogicalDirection(searchDirection)) {
      AccessibilityNodeInfoCompat grid =
          AccessibilityNodeInfoUtils.getMatchingAncestor(pivot, FILTER_SCROLLABLE_GRID);
      if (grid != null && target != null) {
        int logicalDirection =
            TraversalStrategyUtils.getLogicalDirection(
                searchDirection, WindowUtils.isScreenLayoutRTL(service));
        // For horizontal grids, the logical target may lie outside the current screen and the
        // target provided by the framework may be incorrect. We use GridTraversalManager, which
        // uses the grid's CollectionInfo and the pivot node and target node's CollectionItemInfo to
        // suggest an alternate target. If performing the scroll action failed, fallback to the
        // original searching focus strategy.
        Pair<Integer, Integer> targetPositionForScroll =
            GridTraversalManager.suggestOffScreenTarget(grid, pivot, target, logicalDirection);
        if (targetPositionForScroll != null
            && reachesSuggestedCell(grid, target, targetPositionForScroll, logicalDirection)) {
          // Report 424: Android's file picker reports its one-column file list as a grid. The row
          // after the focused one was a section break with nothing to focus, so the next file was
          // two rows on; scrolling to the empty row ended in silence. A target on screen at or
          // past the suggested cell is the next item.
          LogUtils.d(
              TAG, "Grid: the target on screen is at or past the suggested cell; not scrolling.");
          targetPositionForScroll = null;
        }
        if (performActionScrollToPosition(
            grid,
            pivot,
            targetPositionForScroll,
            NavigationAction.Builder.copy(navigationAction)
                .setPositionForScroll(targetPositionForScroll)
                .build(),
            eventId)) {
          return true;
        }
      }
    }

    // Scrolls for macro granularity navigation if necessary. Attempts to scroll is made only
    // if ignoreDescendantsOfPivot is set to false to prevent an infinite loop.
    if ((NavigationTarget.isMacroGranularity(navigationAction.targetType))
        && !ignoreDescendantsOfPivot) {
      boolean scrolled =
          scrollForNativeMacroGranularity(
              target, navigationAction, getScrollFilter(navigationAction), eventId);
      if (scrolled) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns whether {@code node} is a WebView that navigation goes into. Moving by element first
   * finds what comes before a WebView that is still off screen.
   */
  private static boolean isWebViewToEnter(
      AccessibilityNodeInfoCompat node, NavigationAction navigationAction) {
    return Role.getRole(node) == Role.ROLE_WEB_VIEW
        && WebInterfaceUtils.supportsWebActions(node)
        && (navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
            || AccessibilityNodeInfoUtils.isVisible(node));
  }

  /**
   * If the pivot is native view, searches for the middlePivot node first and then determines to
   * navigate to native or web element.
   */
  private @NonNull NavigationResult findTargetFromNativeElement(
      AccessibilityNodeInfoCompat nativePivot,
      NavigationAction navigationAction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      TraversalStrategy traversalStrategy,
      EventId eventId) {
    return findTargetFromNativeElement(
        nativePivot,
        /* ignoreDescendantsOfPivot= */ false,
        navigationAction,
        nodeFilter,
        traversalStrategy,
        /* edgeSearch= */ null,
        eventId);
  }

  private @NonNull NavigationResult findTargetFromNativeElement(
      AccessibilityNodeInfoCompat nativePivot,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      TraversalStrategy traversalStrategy,
      TraversalStrategyUtils.@Nullable EdgeSearch edgeSearch,
      EventId eventId) {
    AccessibilityNodeInfoCompat middlePivot =
        searchNativeTarget(
            nativePivot,
            ignoreDescendantsOfPivot,
            navigationAction,
            nodeFilter,
            traversalStrategy,
            edgeSearch);
    // A view that recognised screen elements cover, such as a game's view or a WebView with only a
    // canvas, is passed over for its elements, before a WebView would take over navigation.
    if (middlePivot != null
        && navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
        && ScreenElements.isShowing()
        && ScreenElements.isCoveredHost(middlePivot)) {
      if (ScreenElements.getNeedsOrder()) {
        orderScreenElements();
      }
      boolean forward =
          TraversalStrategyUtils.getLogicalDirection(
                  navigationAction.searchDirection, WindowUtils.isScreenLayoutRTL(service))
              == TraversalStrategy.SEARCH_FOCUS_FORWARD;
      @Nullable AccessibilityNodeInfoCompat element =
          forward ? ScreenElements.firstAfter(middlePivot) : ScreenElements.lastBefore(middlePivot);
      if (element != null) {
        return NavigationResult.create(element);
      }
    }
    return findTargetFromMiddlePivot(
        middlePivot, navigationAction, nodeFilter, traversalStrategy, eventId);
  }

  private @Nullable AccessibilityNodeInfoCompat searchNativeTarget(
      AccessibilityNodeInfoCompat nativePivot,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      TraversalStrategy traversalStrategy,
      TraversalStrategyUtils.@Nullable EdgeSearch edgeSearch) {
    Filter<AccessibilityNodeInfoCompat> nodeFilterOrWebView =
        new Filter<AccessibilityNodeInfoCompat>() {
          @Override
          public boolean accept(AccessibilityNodeInfoCompat node) {
            return isWebViewToEnter(node, navigationAction);
          }
        }.or(nodeFilter);
    if (edgeSearch != null
        && edgeSearch.holds(
            traversalStrategy,
            nativePivot,
            navigationAction.searchDirection,
            ignoreDescendantsOfPivot)) {
      @Nullable AccessibilityNodeInfoCompat found = edgeSearch.found();
      if (found == null || nodeFilterOrWebView.accept(found)) {
        return found;
      }
    }
    return TraversalStrategyUtils.searchFocus(
        traversalStrategy, nativePivot, navigationAction.searchDirection, nodeFilterOrWebView);
  }

  /**
   * Returns the valid next/previous link index from the pivot if the pivot is the current focused
   * node containing the focused link. Otherwise returns -1.
   */
  private int getLinkIndexFromPivot(
      AccessibilityNodeInfoCompat nativePivot, NavigationAction navigationAction) {
    if (!supportClickableLinks(navigationAction.targetType) || reachEdge) {
      return FocusActionInfo.LINK_INDEX_NOT_SET;
    }
    int linkSpanCount = LinkUtils.getLinkSpansInNodeGroup(nativePivot).size();
    if (linkSpanCount == 0) {
      return FocusActionInfo.LINK_INDEX_NOT_SET;
    }
    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            navigationAction.searchDirection, WindowUtils.isScreenLayoutRTL(service));
    FocusActionRecord record = actorState.getFocusHistory().getLastFocusActionRecord();
    int oldIndex = record.getExtraInfo().getFocusedLinkIndex();
    int newIndex = -1;
    if (oldIndex >= 0 && nativePivot.equals(record.getFocusedNode())) {
      if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD) {
        newIndex = oldIndex + 1;
      } else {
        newIndex = oldIndex - 1;
      }
    }
    if (newIndex >= 0 && newIndex < linkSpanCount) {
      LogUtils.v(TAG, "getLinkIndexFromPivot=" + newIndex);
      return newIndex;
    }
    return FocusActionInfo.LINK_INDEX_NOT_SET;
  }

  /**
   * Returns the valid previous/next initial link index from the target which is going to gain the
   * focus. Otherwise returns -1.
   */
  private int getLinkIndexFromTarget(
      AccessibilityNodeInfoCompat nativeTarget, NavigationAction navigationAction) {
    if (!supportClickableLinks(navigationAction.targetType)) {
      return FocusActionInfo.LINK_INDEX_NOT_SET;
    }
    int linkSpanCount = LinkUtils.getLinkSpansInNodeGroup(nativeTarget).size();
    if (linkSpanCount == 0) {
      return FocusActionInfo.LINK_INDEX_NOT_SET;
    }
    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            navigationAction.searchDirection, WindowUtils.isScreenLayoutRTL(service));
    int newIndex;
    if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD) {
      newIndex = 0;
    } else {
      newIndex = linkSpanCount - 1;
    }
    LogUtils.v(TAG, "getLinkIndexFromTarget=" + newIndex);
    return newIndex;
  }

  /**
   * Returns the next/previous link index for focus from the pivot or the target. Otherwise returns
   * -1.
   */
  private int getLinkIndexForFocus(
      AccessibilityNodeInfoCompat pivot,
      NavigationResult navigationResult,
      NavigationAction navigationAction) {
    int linkIndex;
    if (navigationResult.getLinkIndex() >= 0 && pivot.equals(navigationResult.getNode())) {
      linkIndex = navigationResult.getLinkIndex();
    } else {
      linkIndex = getLinkIndexFromTarget(navigationResult.getNode(), navigationAction);
    }
    return linkIndex;
  }

  private boolean supportClickableLinks(int targetType) {
    return globalVariables.supportClickableLinks()
        && (targetType == NavigationTarget.TARGET_LINK
            || targetType == NavigationTarget.TARGET_HTML_ELEMENT_UNVISITED_LINK);
  }

  /**
   * Navigates inside a WebView container or returns an element found by the node filter.
   */
  private @NonNull NavigationResult findTargetFromMiddlePivot(
      AccessibilityNodeInfoCompat middlePivot,
      NavigationAction navigationAction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      TraversalStrategy traversalStrategy,
      EventId eventId) {
    if (middlePivot == null) {
      return NavigationResult.create(NavigationResult.Type.EMPTY);
    }
    if (Role.getRole(middlePivot) != Role.ROLE_WEB_VIEW
        || !WebInterfaceUtils.supportsWebActions(middlePivot)) {
      return NavigationResult.create(middlePivot);
    }
    if (navigationAction.targetType == NavigationTarget.TARGET_DEFAULT) {
      int searchDirection = navigationAction.searchDirection;
      int logicalDirection =
          TraversalStrategyUtils.getLogicalDirection(
              searchDirection, WindowUtils.isScreenLayoutRTL(service));
      if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
        // If the default previous native element is the WebView container,
        // navigate to html directly to find the last element in the WebView.
        return navigateToHtmlTargetWithFallBack(
            middlePivot, navigationAction, nodeFilter, traversalStrategy, eventId);
      } else {
        // If the default next native element is the WebView container,
        // returns the WebView container directly.
        return NavigationResult.create(middlePivot);
      }
    } else {
      return findTargetFromWebElement(
          middlePivot, navigationAction, nodeFilter, traversalStrategy, eventId);
    }
  }

  /**
   * If the pivot is WebView container to find the default previous node, it should looks for the
   * previous native element. For other web pivot, navigate to web elements.
   */
  private @NonNull NavigationResult findTargetFromWebElement(
      AccessibilityNodeInfoCompat webPivot,
      NavigationAction navigationAction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      TraversalStrategy traversalStrategy,
      EventId eventId) {
    boolean isNodeFromClank =
        FeatureFlagReader.enableNewJumpNavigationForClank(service)
            && webPivot != null
            && webPivot.getPackageName() != null
            && webPivot.getPackageName().toString().equals(CLANK_PACKAGE_NAME);
    // If a JUMP_TO_BOTTOM action is being performed inside Clank container, let it traverse the
    // WebView so it can focus the last HTML item.
    boolean allowClankWebViewTraversal =
        navigationAction.actionType == NavigationAction.JUMP_TO_TOP
            || navigationAction.actionType == NavigationAction.JUMP_TO_BOTTOM;

    int searchDirection = navigationAction.searchDirection;
    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            searchDirection, WindowUtils.isScreenLayoutRTL(service));
    // Prevent navigating to html target if the pivot is WebView container to find the default
    // previous node because it will find the wrong last item in the WebView.
    if (!allowClankWebViewTraversal
        && (Role.getRole(webPivot) == Role.ROLE_WEB_VIEW)
        && (navigationAction.targetType == NavigationTarget.TARGET_DEFAULT)
        && (logicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD)) {
      AccessibilityNodeInfoCompat target =
          TraversalStrategyUtils.searchFocus(
              traversalStrategy, webPivot, searchDirection, nodeFilter);
      return NavigationResult.create(target);
    }
    return navigateToHtmlTargetWithFallBack(
        webPivot, navigationAction, nodeFilter, traversalStrategy, eventId);
  }

  /**
   * Finds the next or previous web element. If it fails, jump out of the WebView container to find
   * the next or previous native element as the fallback.
   */
  private NavigationResult navigateToHtmlTargetWithFallBack(
      AccessibilityNodeInfoCompat webPivot,
      NavigationAction navigationAction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      TraversalStrategy traversalStrategy,
      EventId eventId) {
    if (navigateToHtmlTargetExpectingFocus(webPivot, navigationAction, eventId)) {
      return NavigationResult.create(NavigationResult.Type.WEB_ELEMENT);
    }
    return findTargetOutsideWebView(webPivot, navigationAction, nodeFilter, traversalStrategy);
  }

  private boolean navigateToHtmlTargetExpectingFocus(
      AccessibilityNodeInfoCompat webPivot, NavigationAction navigationAction, EventId eventId) {
    if (!navigateToHtmlTarget(webPivot, navigationAction, eventId)) {
      return false;
    }
    if (isMoveToNextOrPreviousItem(navigationAction)) {
      boolean rtl = WindowUtils.isScreenLayoutRTL(service);
      ColumnWrap.expectWebFocus(
          webPivot,
          TraversalStrategyUtils.getLogicalDirection(navigationAction.searchDirection, rtl)
              == TraversalStrategy.SEARCH_FOCUS_FORWARD,
          rtl);
    }
    return true;
  }

  private NavigationResult findTargetOutsideWebView(
      AccessibilityNodeInfoCompat webPivot,
      NavigationAction navigationAction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      TraversalStrategy traversalStrategy) {
    AccessibilityNodeInfoCompat webContainer = webPivot;
    if (Role.getRole(webPivot) != Role.ROLE_WEB_VIEW) {
      webContainer = WebInterfaceUtils.ascendToWebView(webPivot);
    }
    if (webContainer == null) {
      return NavigationResult.create(NavigationResult.Type.EMPTY);
    }
    AccessibilityNodeInfoCompat target =
        TraversalStrategyUtils.searchFocus(
            traversalStrategy, webContainer, navigationAction.searchDirection, nodeFilter);
    return NavigationResult.create(target);
  }

  /**
   * Optimize the traversal order of AutoCompleteTextView suggestions to make the suggestions
   * navigable immediately after AutoCompleteTextView.
   */
  private @NonNull NavigationResult findTargetForEditTextSuggestions(
      AccessibilityNodeInfoCompat pivot,
      NavigationAction navigationAction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      boolean isNavigationResultEmpty) {
    TraversalStrategy traversalStrategy = null;
    AccessibilityNodeInfoCompat rootNode = null;
    AccessibilityNodeInfoCompat target = null;
    int searchDirection = navigationAction.searchDirection;
    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            searchDirection, WindowUtils.isScreenLayoutRTL(service));
    AccessibilityWindowInfo currentWindow = AccessibilityNodeInfoUtils.getWindow(pivot.unwrap());
    AccessibilityNodeInfoCompat anchorNode = AccessibilityWindowInfoUtils.getAnchor(currentWindow);
    if (navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
        && logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD
        && Role.getRole(pivot) == Role.ROLE_EDIT_TEXT) {
      // Set the target to the initial focus node of the anchored window.
      AccessibilityWindowInfo anchoredWindow =
          AccessibilityWindowInfoUtils.getAnchoredWindow(pivot.unwrap());
      if (anchoredWindow != null) {
        rootNode = AccessibilityWindowInfoUtils.getRootCompat(anchoredWindow);
        traversalStrategy = createTraversal(rootNode, searchDirection);
        target =
            TraversalStrategyUtils.findFirstFocusInNodeTree(
                traversalStrategy, rootNode, searchDirection, nodeFilter);
      }
    } else if (navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
        && isNavigationResultEmpty
        && anchorNode != null
        && Role.getRole(anchorNode) == Role.ROLE_EDIT_TEXT) {
      // Return talkback-focus to the parent-window.
      if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
        // Set the target back to the anchor node.
        target = AccessibilityWindowInfoUtils.getAnchor(currentWindow);
      } else if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD) {
        // Set the target to the next traversal node of the anchor node.
        rootNode = AccessibilityNodeInfoUtils.getRoot(anchorNode);
        if (rootNode != null) {
          traversalStrategy = createTraversal(rootNode, searchDirection);
          target =
              TraversalStrategyUtils.searchFocus(
                  traversalStrategy, anchorNode, searchDirection, nodeFilter);
        }
      }
    }
    return NavigationResult.create(target);
  }

  /**
   * The picture-in-picture window that {@code node} is in, or whose menu it is in; null when
   * neither.
   */
  private @Nullable AccessibilityWindowInfo pictureInPictureOf(AccessibilityNodeInfoCompat node) {
    @Nullable AccessibilityWindowInfo window = AccessibilityNodeInfoUtils.getWindow(node.unwrap());
    if (window == null) {
      return null;
    }
    if (AccessibilityWindowInfoUtils.isPictureInPicture(window)) {
      return window;
    }
    if (AccessibilityWindowInfoUtils.getType(window) != AccessibilityWindowInfo.TYPE_SYSTEM) {
      return null;
    }
    return PictureInPictureItem.pipWindowFor(
        AccessibilityServiceCompatUtils.getWindows(service), window.getId());
  }

  /**
   * Moves from the picture-in-picture item, or from a control in it that touch focused, to the
   * window before or after it: the window and its menu are one item.
   */
  private boolean leavePictureInPicture(
      AccessibilityNodeInfoCompat pivot, NavigationAction navigationAction, EventId eventId) {
    NavigationResult result = findTargetAcrossWindows(pivot, navigationAction, eventId);
    if (result.shouldSkipNavigation()) {
      return result.isFocusAvailable();
    }
    @Nullable AccessibilityNodeInfoCompat target = result.getNode();
    if (target == null) {
      LogUtils.d(TAG, "No window to move to from picture-in-picture");
      return false;
    }
    return setAccessibilityFocusInternal(target, navigationAction, eventId);
  }

  /**
   * Finds the target node in the next or previous window, and the target window is determined by
   * {@code DirectionalNavigationWindowFilter}.
   *
   * <p>It assumes there is no WebView across windows and always find the native elements first.
   */
  private @NonNull NavigationResult findTargetAcrossWindows(
      AccessibilityNodeInfoCompat pivot, NavigationAction navigationAction, EventId eventId) {
    WindowTraversal windowTraversal = new WindowTraversal(service);
    boolean isScreenRtl = WindowUtils.isScreenLayoutRTL(service);
    List<AccessibilityWindowInfo> windows = AccessibilityServiceCompatUtils.getWindows(service);
    // The picture-in-picture menu and other windows over a picture-in-picture window are part of
    // its one item.
    DirectionalNavigationWindowFilter windowFilter =
        new DirectionalNavigationWindowFilter(
            service, searchState, PictureInPictureItem.overlayWindowIds(windows));
    int searchDirection = navigationAction.searchDirection;
    int logicalDirection = TraversalStrategyUtils.getLogicalDirection(searchDirection, isScreenRtl);
    @Nullable AccessibilityWindowInfo currentWindow =
        AccessibilityNodeInfoUtils.getWindow(pivot.unwrap());
    if (currentWindow != null
        && AccessibilityWindowInfoUtils.getType(currentWindow)
            == AccessibilityWindowInfo.TYPE_SYSTEM) {
      @Nullable AccessibilityWindowInfo pip =
          PictureInPictureItem.pipWindowFor(windows, currentWindow.getId());
      if (pip != null) {
        currentWindow = pip;
      }
    }

    if (currentWindow == null) {
      LogUtils.w(TAG, "Cannot navigate across window: unable to identify current window");
      reachEdge = true;
      return NavigationResult.create(NavigationResult.Type.EMPTY);
    }

    // Skip one swipe if it's the last element in the last window. Without wrapping, stop there on every swipe, rather than going on to the first window.
    if ((!reachEdge || !wrapAround)
        && (!windowFilter.accept(currentWindow)
            || needPauseWhenTraverseAcrossWindow(
                windowTraversal, isScreenRtl, currentWindow, searchDirection, windowFilter))) {
      reachEdge = true;
      rememberConfirmedEdge(pivot, searchDirection);
      announceNativeElement(logicalDirection, navigationAction.targetType, eventId);
      LogUtils.v(TAG, "Reach edge before searchTargetInNextOrPreviousWindow in:" + currentWindow);
      return NavigationResult.create(NavigationResult.Type.REACH_EDGE);
    }

    AccessibilityNodeInfoCompat target = null;
    if (windowFilter.accept(currentWindow)) {
      // By default, when navigating across windows, the focus is placed on the first/last element
      // of the new window. However, if transitioning from an IME window, it may cause many
      // exceptions if there are many items between the editing node and the last element in the
      // window. So we'll prefer to use the editing node when performing backward navigation cross
      // windows.
      if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD
          && AccessibilityWindowInfoUtils.isImeWindow(currentWindow)) {
        target = accessibilityFocusMonitor.getInputFocus();
      }

      if (!AccessibilityNodeInfoUtils.shouldFocusNode(target)) {
        boolean reachEdgeBeforeSearch = reachEdge;
        Map<AccessibilityNodeInfoCompat, Boolean> speakingNodesCache = new HashMap<>();
        target =
            searchTargetInNextOrPreviousWindow(
                screenState.getStableScreenState(),
                windowTraversal,
                isScreenRtl,
                pivot,
                currentWindow,
                searchDirection,
                focusFinder,
                /* isInitialFocus= */ false,
                windowFilter,
                composeNodeFilter(navigationAction.targetType, speakingNodesCache));
        if (reachEdgeBeforeSearch != reachEdge) {
          // Skip one swipe if reaching edge while searching windows in loop.
          rememberConfirmedEdge(pivot, searchDirection);
          announceNativeElement(logicalDirection, navigationAction.targetType, eventId);
          return NavigationResult.create(NavigationResult.Type.REACH_EDGE);
        }
      }
    }
    return NavigationResult.create(target);
  }

  /**
   * Try to wrap around inside current window, which is equivalent to find the first native or web
   * element in the current window with the given search direction.
   */
  private NavigationResult findTargetForWrapAround(
      AccessibilityNodeInfoCompat root,
      AccessibilityNodeInfoCompat pivot,
      NavigationAction navigationAction,
      TraversalStrategy traversalStrategy,
      EventId eventId) {
    Filter<AccessibilityNodeInfoCompat> nodeFilter =
        composeNodeFilter(navigationAction.targetType, traversalStrategy.getSpeakingNodesCache());
    // Filter to find the native node with target type or WebView, returns WebView if find it first.
    Filter<AccessibilityNodeInfoCompat> nodeFilterOrWebView =
        new Filter<AccessibilityNodeInfoCompat>() {
          @Override
          public boolean accept(AccessibilityNodeInfoCompat node) {
            return isWebViewToEnter(node, navigationAction);
          }
        }.or(nodeFilter);

    AccessibilityNodeInfoCompat middlePivot =
        TraversalStrategyUtils.findFirstFocusInNodeTree(
            traversalStrategy, root, navigationAction.searchDirection, nodeFilterOrWebView);
    if (middlePivot != null
        && !isWebViewToEnter(middlePivot, navigationAction)
        && startWrapAroundScroll(middlePivot, pivot, navigationAction, eventId)) {
      return NavigationResult.create(NavigationResult.Type.EXISTING_FOCUS);
    }
    return findTargetFromMiddlePivot(
        middlePivot, navigationAction, nodeFilter, traversalStrategy, eventId);
  }

  private boolean startWrapAroundScroll(
      AccessibilityNodeInfoCompat candidate,
      AccessibilityNodeInfoCompat pivot,
      NavigationAction navigationAction,
      EventId eventId) {
    @TraversalStrategy.SearchDirection
    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            navigationAction.searchDirection, WindowUtils.isScreenLayoutRTL(service));
    if (logicalDirection != SEARCH_FOCUS_FORWARD && logicalDirection != SEARCH_FOCUS_BACKWARD) {
      return false;
    }
    boolean toStart = logicalDirection == SEARCH_FOCUS_FORWARD;
    int scrollAction =
        toStart
            ? AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD
            : AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD;
    AccessibilityNodeInfoCompat scrollable =
        findScrollableForWrapAround(service, candidate, scrollAction);
    if (scrollable == null) {
      return false;
    }
    boolean started =
        performWrapAroundScrollStep(
            scrollable,
            pivot,
            navigationAction,
            scrollAction,
            toStart,
            true,
            0,
            eventId);
    if (started) {
      reachEdge = false;
    }
    return started;
  }

  @VisibleForTesting
  static @Nullable AccessibilityNodeInfoCompat findScrollableForWrapAround(
      AccessibilityNodeInfoCompat candidate, int scrollAction) {
    return findScrollableForWrapAround(/* context= */ null, candidate, scrollAction);
  }

  @VisibleForTesting
  static @Nullable AccessibilityNodeInfoCompat findScrollableForWrapAround(
      @Nullable Context context, AccessibilityNodeInfoCompat candidate, int scrollAction) {
    return AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(
        candidate,
        new Filter<AccessibilityNodeInfoCompat>() {
          @Override
          public boolean accept(AccessibilityNodeInfoCompat node) {
            return node != null
                && node.isVisibleToUser()
                && Role.getRole(node) != Role.ROLE_SEEK_CONTROL
                && !isPager(node)
                && (context == null || !HomeScreenPages.isWorkspace(context, node))
                && !scrollsSideways(node)
                && !WebInterfaceUtils.supportsWebActions(node)
                && AccessibilityNodeInfoUtils.isScrollable(node)
                && AccessibilityNodeInfoUtils.supportsAction(node, scrollAction);
          }
        });
  }

  private static @Nullable Pair<Integer, Integer> wrapTargetPosition(
      AccessibilityNodeInfoCompat scrollable, boolean toStart) {
    if (!AccessibilityNodeInfoUtils.supportsAction(
        scrollable, AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.getId())) {
      return null;
    }
    CollectionInfoCompat collection = scrollable.getCollectionInfo();
    if (collection == null) {
      return null;
    }
    int rows = collection.getRowCount();
    int cols = collection.getColumnCount();
    if (rows <= 0 && cols <= 0) {
      return null;
    }
    if (toStart) {
      return Pair.create(0, 0);
    }
    int targetRow = rows > 0 ? rows - 1 : 0;
    int targetCol = cols > 0 ? cols - 1 : 0;
    return Pair.create(targetRow, targetCol);
  }

  private static String wrapEdgeSignature(AccessibilityNodeInfoCompat scrollable) {
    int count = scrollable.getChildCount();
    if (count <= 0) {
      return "0";
    }
    AccessibilityNodeInfoCompat first = scrollable.getChild(0);
    AccessibilityNodeInfoCompat last = count > 1 ? scrollable.getChild(count - 1) : first;
    Rect firstBounds = new Rect();
    Rect lastBounds = new Rect();
    if (first != null) {
      first.getBoundsInScreen(firstBounds);
    }
    if (last != null) {
      last.getBoundsInScreen(lastBounds);
    }
    CharSequence firstText = first != null ? first.getText() : null;
    CharSequence lastText = last != null ? last.getText() : null;
    return count
        + "|"
        + firstBounds.toShortString()
        + "|"
        + lastBounds.toShortString()
        + "|"
        + (firstText != null ? firstText : "")
        + "|"
        + (lastText != null ? lastText : "");
  }

  private boolean performWrapAroundScrollStep(
      AccessibilityNodeInfoCompat scrollable,
      AccessibilityNodeInfoCompat pivot,
      NavigationAction navigationAction,
      int scrollAction,
      boolean toStart,
      boolean tryJumpToPosition,
      int step,
      EventId eventId) {
    long autoScrollUptimeBefore = lastAutoScrollUptime;
    String signatureBefore = wrapEdgeSignature(scrollable);
    AutoScrollCallback callback = new AutoScrollCallback(this, navigationAction, pivot);
    callback.wrapAroundScroll = true;
    callback.wrapScrollAction = scrollAction;
    callback.wrapToStart = toStart;
    callback.wrapScrollSteps = step + 1;
    callback.wrapEdgeSignature = signatureBefore;
    scrollCallback = callback;

    boolean scrolled = false;
    if (tryJumpToPosition) {
      Pair<Integer, Integer> targetPosition = wrapTargetPosition(scrollable, toStart);
      if (targetPosition != null) {
        Bundle arguments = new Bundle();
        arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, targetPosition.first);
        arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, targetPosition.second);
        scrolled =
            pipeline.returnFeedback(
                eventId,
                Feedback.scrollToPosition(
                    scrollable,
                    ScrollActionRecord.ACTION_AUTO_SCROLL,
                    AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.getId(),
                    arguments,
                    ScrollActionRecord.FOCUS,
                    ScrollTimeout.SCROLL_TIMEOUT_SHORT,
                    step));
      }
    }
    if (!scrolled) {
      scrolled =
          pipeline.returnFeedback(
              eventId,
              Feedback.scroll(
                  scrollable,
                  ScrollActionRecord.ACTION_AUTO_SCROLL,
                  scrollAction,
                  ScrollActionRecord.FOCUS,
                  ScrollTimeout.SCROLL_TIMEOUT_SHORT,
                  step,
                  null));
    }
    scrollActionReturnedUptime = SystemClock.uptimeMillis();
    if (!scrolled) {
      dropFailedScrollCallback(autoScrollUptimeBefore);
    }
    return scrolled;
  }

  private void handleWrapAroundScrolled(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      AutoScrollCallback callback,
      EventId eventId,
      int scrollDeltaX,
      int scrollDeltaY) {
    service.clearCachedSubtree(scrolledNode.unwrap());
    boolean refreshed = scrolledNode.refresh();
    String signatureAfter = refreshed ? wrapEdgeSignature(scrolledNode) : "";
    boolean noProgress =
        refreshed
            && signatureAfter.equals(callback.wrapEdgeSignature)
            && (scrollDeltaX == 0 || scrollDeltaX == DELTA_UNDEFINED)
            && (scrollDeltaY == 0 || scrollDeltaY == DELTA_UNDEFINED);
    if (refreshed
        && !noProgress
        && callback.wrapScrollSteps < MAX_WRAP_SCROLL_STEPS
        && AccessibilityNodeInfoUtils.supportsAction(scrolledNode, callback.wrapScrollAction)
        && performWrapAroundScrollStep(
            scrolledNode,
            callback.pivot,
            callback.sourceAction,
            callback.wrapScrollAction,
            callback.wrapToStart,
            false,
            callback.wrapScrollSteps,
            eventId)) {
      return;
    }
    focusAfterWrapAroundScroll(scrolledNode, callback, eventId);
  }

  private void focusAfterWrapAroundScroll(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      AutoScrollCallback callback,
      EventId eventId) {
    AccessibilityNodeInfoCompat root = AccessibilityNodeInfoUtils.getRoot(scrolledNode);
    AccessibilityNodeInfoCompat searchRoot = root != null ? root : scrolledNode;
    service.clearCachedSubtree(searchRoot.unwrap());
    searchRoot.refresh();
    TraversalStrategy strategy =
        buildBoundedTraversalStrategy(searchRoot, callback.sourceAction.searchDirection);
    Filter<AccessibilityNodeInfoCompat> nodeFilter =
        composeNodeFilter(callback.sourceAction.targetType, strategy.getSpeakingNodesCache());
    AccessibilityNodeInfoCompat target =
        TraversalStrategyUtils.findFirstFocusInNodeTree(
            strategy, searchRoot, callback.sourceAction.searchDirection, nodeFilter);
    if (target == null && root != null) {
      service.clearCachedSubtree(scrolledNode.unwrap());
      scrolledNode.refresh();
      TraversalStrategy listStrategy =
          buildBoundedTraversalStrategy(scrolledNode, callback.sourceAction.searchDirection);
      target =
          TraversalStrategyUtils.findFirstFocusInNodeTree(
              listStrategy,
              scrolledNode,
              callback.sourceAction.searchDirection,
              composeNodeFilter(
                  callback.sourceAction.targetType, listStrategy.getSpeakingNodesCache()));
    }
    if (target != null && callback.wrapScrollSteps < MAX_WRAP_SCROLL_STEPS) {
      AccessibilityNodeInfoCompat nestedScrollable =
          findScrollableForWrapAround(service, target, callback.wrapScrollAction);
      if (nestedScrollable != null
          && !nestedScrollable.equals(scrolledNode)
          && performWrapAroundScrollStep(
              nestedScrollable,
              callback.pivot,
              callback.sourceAction,
              callback.wrapScrollAction,
              callback.wrapToStart,
              true,
              callback.wrapScrollSteps,
              eventId)) {
        return;
      }
    }
    if (target != null) {
      setAccessibilityFocusInternal(target, callback.sourceAction, eventId);
    }
  }

  /**
   * When searching the next focus, potentially consider the result of View.focusSearch() which
   * defines the next input focus in the given direction in the absence of an accessibility service.
   * If only one of the TalkBack target and the focusSearch target is accessibility-focusable, or
   * exists in the first place, prefer that one. If only one of them is input-focusable (or
   * enabled), prefer the one that is not. If both are input-focusable (and enabled), prefer the
   * focusSearch target.
   */
  private NavigationResult findTargetForDirectionalTraveral(
      AccessibilityNodeInfoCompat pivot, AccessibilityNodeInfoCompat target, int searchDirection) {
    int focusDirection =
        TraversalStrategyUtils.nodeSearchDirectionToViewSearchDirection(searchDirection);
    AccessibilityNodeInfoCompat focusSearchTarget = pivot.focusSearch(focusDirection);
    // Potentially allow the currently focused node to keep focus even if not
    // accessibility-focusable.
    // The reason is that per default it is marked as not accessibility-focusable if it has focus.
    if ((focusSearchTarget != null)
        && focusSearchTarget.isAccessibilityFocused()
        && allowFocusResting(target)) {
      LogUtils.d(TAG, "Using focusSearch() target which is the already focused node.");
      return NavigationResult.create(NavigationResult.Type.EXISTING_FOCUS);
    }
    if ((focusSearchTarget != null)
        && !focusSearchTarget.equals(target)
        && (!focusSearchTarget.isFocusable() || (target == null) || target.isFocusable())
        && (!focusSearchTarget.isEnabled() || (target == null) || target.isEnabled())
        && AccessibilityNodeInfoUtils.shouldFocusNode(focusSearchTarget)
        && AccessibilityNodeInfoUtils.supportsAction(
            focusSearchTarget, AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS)) {
      LogUtils.d(
          TAG,
          (target == null)
              ? "Using focusSearch() target because TalkBack navigation target was null."
              : "Using focusSearch() target instead of TalkBack navigation target.");
      target = focusSearchTarget;
    }
    return NavigationResult.create(target);
  }

  private boolean allowFocusResting(@Nullable AccessibilityNodeInfoCompat talkBackTarget) {
    if (!FeatureFlagReader.allowFocusResting(/* context= */ service)) {
      return false;
    }
    if (talkBackTarget == null) {
      return true;
    }
    return talkBackTarget.isFocusable() && talkBackTarget.isEnabled();
  }

  /**
   * Whether {@code target}, found by the search, is on screen in {@code grid} and in a one-column
   * grid, or at or past the {@code suggested} cell in {@code logicalDirection}: then it is the next
   * item, and scrolling to the suggested cell would only show an empty or passed one.
   */
  private static boolean reachesSuggestedCell(
      AccessibilityNodeInfoCompat grid,
      AccessibilityNodeInfoCompat target,
      Pair<Integer, Integer> suggested,
      @SearchDirection int logicalDirection) {
    CollectionItemInfoCompat item = target.getCollectionItemInfo();
    CollectionInfoCompat collection = grid.getCollectionInfo();
    if (item == null || collection == null || !target.isVisibleToUser()) {
      return false;
    }
    if (collection.getColumnCount() == 1) {
      return true;
    }
    return isAtOrPastCell(
        item.getRowIndex(),
        item.getColumnIndex(),
        suggested.first,
        suggested.second,
        logicalDirection == SEARCH_FOCUS_FORWARD);
  }

  /** Whether the cell at {@code row}, {@code column} is at or past the suggested one going {@code forward} or back. */
  @VisibleForTesting
  static boolean isAtOrPastCell(
      int row, int column, int suggestedRow, int suggestedColumn, boolean forward) {
    if (row != suggestedRow) {
      return forward ? row > suggestedRow : row < suggestedRow;
    }
    return forward ? column >= suggestedColumn : column <= suggestedColumn;
  }

  private boolean performActionScrollToPosition(
      AccessibilityNodeInfoCompat nodeInfo,
      AccessibilityNodeInfoCompat pivot,
      @Nullable Pair<Integer, Integer> targetPosition,
      NavigationAction navigationAction,
      EventId eventId) {
    if (targetPosition == null || blocksAutomaticPageTurn(service, nodeInfo)) {
      return false;
    }
    long autoScrollUptimeBefore = lastAutoScrollUptime;
    scrollCallback = new AutoScrollCallback(this, navigationAction, pivot);
    Bundle arguments = new Bundle();
    arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, targetPosition.first);
    arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, targetPosition.second);
    boolean scrolled =
        pipeline.returnFeedback(
            eventId,
            Feedback.scrollToPosition(
                nodeInfo,
                ScrollActionRecord.ACTION_AUTO_SCROLL,
                AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.getId(),
                arguments,
                ScrollActionRecord.FOCUS,
                ScrollTimeout.SCROLL_TIMEOUT_LONG,
                navigationAction.autoScrollAttempt));
    if (!scrolled) {
      dropFailedScrollCallback(autoScrollUptimeBefore);
    }
    return scrolled;
  }

  /** Returns {@code true} if current window is the last window on screen in traversal order. */
  private boolean needPauseWhenTraverseAcrossWindow(
      WindowTraversal windowTraversal,
      boolean isScreenRtl,
      AccessibilityWindowInfo currentWindow,
      @SearchDirection int searchDirection,
      Filter<AccessibilityWindowInfo> windowFilter) {
    @TraversalStrategy.SearchDirection
    int logicalDirection = TraversalStrategyUtils.getLogicalDirection(searchDirection, isScreenRtl);
    if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD) {
      return windowTraversal.isLastWindow(currentWindow, windowFilter);
    } else if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
      return windowTraversal.isFirstWindow(currentWindow, windowFilter);
    } else {
      throw new IllegalStateException("Unknown logical direction");
    }
  }

  private boolean scrollForNativeMacroGranularity(
      AccessibilityNodeInfoCompat target,
      NavigationAction navigationAction,
      Filter<AccessibilityNodeInfoCompat> filterScrollable,
      EventId eventId) {

    AccessibilityNodeInfoCompat referenceNode = null;
    AccessibilityNodeInfoCompat focusedOrReferenceNodeParent = null;
    AccessibilityNodeInfoCompat a11yFocusedNode =
        accessibilityFocusMonitor.getAccessibilityFocus(
            navigationAction.useInputFocusAsPivotIfEmpty);
    boolean hasValidAccessibilityFocus =
        (a11yFocusedNode != null) && AccessibilityNodeInfoUtils.isVisible(a11yFocusedNode);

    if (hasValidAccessibilityFocus) {
      referenceNode = a11yFocusedNode;
      focusedOrReferenceNodeParent =
          AccessibilityNodeInfoUtils.getMatchingAncestor(a11yFocusedNode, filterScrollable);
    } else {
      // If a11y focus is not valid, we try to get the first child of the last scrolled container
      // to keep as a reference for scrolling. A visibility check is not required as it is just a
      // reference to start the scroll.
      referenceNode =
          refreshAndGetFirstOrLastChild(
              lastScrolledNodeForNativeMacroGranularity, /* firstChild= */ true);
      focusedOrReferenceNodeParent = lastScrolledNodeForNativeMacroGranularity;
    }

    // If we are navigating within a scrollable container with native macro granularity, we want
    // to make sure we have traversed the scrollable list at least once by auto-scroll before
    // jumping to an element that is on screen but out of the scrollable container. If the target
    // inside the scrollable view not found, it would fallback to use the target outside of the
    // scrollable container.
    if ((focusedOrReferenceNodeParent != null)
        && (target != null)
        && !AccessibilityNodeInfoUtils.hasAncestor(target, focusedOrReferenceNodeParent)) {
      navigationAction =
          NavigationAction.Builder.copy(navigationAction).setFallbackTarget(target).build();
      target = null;
    }

    // If we find no target on screen for native macro granularity, we do our best attempt to
    // scroll to the next screen and place the focus on the new screen if it exists.
    if (target == null && referenceNode != null) {
      ScrollableNodeInfo scrollableNodeInfo =
          ScrollableNodeInfo.findScrollableNodeForDirection(
              navigationAction.searchDirection,
              referenceNode,
              /* includeSelf= */ true,
              /* rtl= */ WindowUtils.isScreenLayoutRTL(service));
      if (scrollableNodeInfo != null
          && autoScroll(scrollableNodeInfo, referenceNode, navigationAction, eventId)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns the first or the last child of a refreshed scrollable node.
   *
   * @param node The parent node whose first or last child is returned.
   * @param firstChild If {@code true} indicates first child, else last child.
   * @return First or last child of the {@code node}
   */
  private static @Nullable AccessibilityNodeInfoCompat refreshAndGetFirstOrLastChild(
      @Nullable AccessibilityNodeInfoCompat node, boolean firstChild) {
    // In this condition, we should successfully refresh the scrollable node to ensure that it
    // doesn't contain stale children.
    if (node != null && node.refresh() && node.getChildCount() > 0) {
      int childNumber = 0;
      if (!firstChild) {
        childNumber = node.getChildCount() - 1;
      }
      return node.getChild(childNumber);
    }
    return null;
  }

  /**
   * Searches for initial target node in the next or previous window.
   *
   * <p>It's used in two use cases:
   *
   * <ul>
   *   <li>Users performs window navigation with keyboard shortcuts, in which case {@code
   *       shouldRestoreLastFocus} is set to {@code true}, and we only accept windows from {@code
   *       FILTER_WINDOW_FOR_WINDOW_NAVIGATION}.
   *   <li>Users performs directional navigation across the first/last element of a window, in which
   *       case {@code shouldRestoreLastFocus} is set to {@code false}, and we only accept windows
   *       from {@code DirectionalNavigationWindowFilter}.
   * </ul>
   *
   * @param windowTraversal windowTraversal used to iterate though sorted window list.
   * @param isScreenRtl Whether it's in RTL mode.
   * @param pivot The node to check if it is an anchor node.
   * @param currentWindow Current {@link AccessibilityWindowInfo} which we start searching from.
   * @param direction Search direction.
   * @param focusFinder The {@link FocusFinder} instance to find focus in a given window.
   * @param isInitialFocus Whether it's for initial focus, if {@code true}, it will try to restore
   *     the focus from the focus history.
   * @param windowFilter Filters {@link AccessibilityWindowInfo}.
   * @param nodeFilter Filters for target node.
   * @return Accepted target node in the previous or next accepted window.
   */
  @VisibleForTesting
  public @Nullable AccessibilityNodeInfoCompat searchTargetInNextOrPreviousWindow(
      @Nullable ScreenState currentScreenState,
      WindowTraversal windowTraversal,
      boolean isScreenRtl,
      @Nullable AccessibilityNodeInfoCompat currentFocus,
      AccessibilityWindowInfo currentWindow,
      @TraversalStrategy.SearchDirection int direction,
      FocusFinder focusFinder,
      boolean isInitialFocus,
      Filter<AccessibilityWindowInfo> windowFilter,
      Filter<AccessibilityNodeInfoCompat> nodeFilter) {
    AccessibilityWindowInfo targetWindow = currentWindow;
    @TraversalStrategy.SearchDirection
    int logicalDirection = TraversalStrategyUtils.getLogicalDirection(direction, isScreenRtl);
    if (logicalDirection != TraversalStrategy.SEARCH_FOCUS_FORWARD
        && logicalDirection != TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
      return null;
    }

    while (true) {
      // Although we already check last window before searching, but sometimes we may find out the
      // window is empty so it searches next window repeatly, in this case we should check last
      // window again to prevent traversing in loops. Without wrapping, always stop at the last window.
      if ((!reachEdge || !wrapAround)
          && needPauseWhenTraverseAcrossWindow(
              windowTraversal, isScreenRtl, targetWindow, direction, windowFilter)) {
        LogUtils.v(TAG, "Reach edge while searchTargetInNextOrPreviousWindow in:" + targetWindow);
        reachEdge = true;
        return null;
      }
      // Search for a target window.
      targetWindow =
          (logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD)
              ? windowTraversal.getNextWindow(targetWindow)
              : windowTraversal.getPreviousWindow(targetWindow);
      if ((targetWindow == null) || currentWindow.equals(targetWindow)) {
        return null;
      }
      if (!windowFilter.accept(targetWindow)) {
        continue;
      }

      // Skip the suggestions window when the current focus is not the same as the anchor node
      // to prevent the suggestions window navigable repeatedly.
      AccessibilityNodeInfoCompat anchorNode = AccessibilityWindowInfoUtils.getAnchor(targetWindow);
      if (currentFocus != null
          && anchorNode != null
          && Role.getRole(anchorNode) == Role.ROLE_EDIT_TEXT
          && !currentFocus.equals(anchorNode)) {
        continue;
      }

      // A picture-in-picture window is one item, its root, unless focus is already in it.
      if (AccessibilityWindowInfoUtils.isPictureInPicture(targetWindow)) {
        @Nullable AccessibilityNodeInfoCompat pipRoot =
            AccessibilityWindowInfoUtils.getRootCompat(targetWindow);
        if (pipRoot != null && nodeFilter.accept(pipRoot)) {
          return pipRoot;
        }
        continue;
      }

      // Try to find the initial focus in the target window. Note this doesn't care about the
      // direction.
      @Nullable AccessibilityNodeInfoCompat rootCompat = null;
      if (isInitialFocus) {
        rootCompat = AccessibilityNodeInfoUtils.toCompat(targetWindow.getRoot());
        AccessibilityNodeInfoCompat initialFocus =
            FocusManagerInternal.findInitialFocusFromTargetWindowRoot(
                service,
                rootCompat,
                currentScreenState,
                actorState.getFocusHistory(),
                focusFinder,
                new AtomicInteger(FocusActionInfo.UNDEFINED));
        if ((initialFocus != null) && initialFocus.refresh()) {
          return initialFocus;
        }
      }

      // Search for the first node in the direction in the target window.
      if (rootCompat == null || !LatencyExperiments.Feature.FAST_WINDOW_TRANSITIONS.enabled()) {
        rootCompat = AccessibilityNodeInfoUtils.toCompat(targetWindow.getRoot());
      }
      if (rootCompat != null) {
        TraversalStrategy traversalStrategy =
            buildBoundedLogicalStrategy(rootCompat, direction, ORDER_BUILD_FOREGROUND_BUDGET_MS);

        AccessibilityNodeInfoCompat focus =
            TraversalStrategyUtils.findFirstFocusInNodeTree(
                traversalStrategy, rootCompat, direction, nodeFilter);
        if (focus != null) {
          return focus;
        }
      }
    }
  }

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Logic related to accessibility focus action.

  @CanIgnoreReturnValue
  private boolean ensureOnScreen(
      @NonNull AccessibilityNodeInfoCompat node,
      @SearchDirection int searchDirection,
      EventId eventId) {
    return ensureOnScreen(node, searchDirection, /* windowOrderedStrategy= */ null, eventId);
  }

  @CanIgnoreReturnValue
  private boolean ensureOnScreen(
      @NonNull AccessibilityNodeInfoCompat node,
      @SearchDirection int searchDirection,
      @Nullable TraversalStrategy windowOrderedStrategy,
      EventId eventId) {
    boolean isRtl = WindowUtils.isScreenLayoutRTL(service);
    ScrollableNodeInfo scrollableNodeInfo =
        ScrollableNodeInfo.findScrollableNodeForDirection(
            searchDirection, /* pivot= */ node, /* includeSelf= */ false, isRtl);

    if (scrollableNodeInfo == null) {
      return false;
    }
    AccessibilityNodeInfoCompat scrollableNode = scrollableNodeInfo.getNode();
    if (node.isVisibleToUser()
        && TraversalStrategyUtils.isLogicalDirection(searchDirection)
        && blocksAutomaticPageTurn(service, scrollableNode)) {
      return false;
    }

    // The edge check reads the list's items from the app, which waits while the app is busy, such
    // as drawing a scroll. An item at least its own size clear of the list's edges needs no scroll
    // to be seen, and leaves no neighbour partly on screen for a show-on-screen scroll to reveal.
    boolean needToEnsureOnScreen =
        isPositionAtEdge(service, node, scrollableNode, searchDirection)
            || (!isClearOfEdges(
                    AccessibilityNodeInfoUtils.getNodeBoundsInScreen(node),
                    AccessibilityNodeInfoUtils.getNodeBoundsInScreen(scrollableNode))
                && TraversalStrategyUtils.isAutoScrollEdgeListItem(
                    node,
                    scrollableNodeInfo,
                    /* ignoreDescendantsOfPivot= */ false,
                    searchDirection,
                    focusFinder,
                    windowOrderedStrategy,
                    base -> CollapseEngine.composeNodeFilter(service, base)));

    if (!needToEnsureOnScreen) {
      LogUtils.d(TAG, "check ensureOnScreen again for outer scrollable boundary");
      ScrollableNodeInfo outerScrollableNodeInfo =
          ScrollableNodeInfo.findScrollableNodeForDirection(
              searchDirection, /* pivot= */ scrollableNode, /* includeSelf= */ false, isRtl);

      if (outerScrollableNodeInfo == null) {
        return false;
      }
      needToEnsureOnScreen =
          isPositionAtEdge(service, node, outerScrollableNodeInfo.getNode(), searchDirection);
    }
    boolean scrolled = false;
    if (needToEnsureOnScreen) {
      // ScrollableNode may not be the one actually scrolled to move node onto screen. Refer to
      // requestRectangleOnScreen() in View.java fore more details.
      scrolled = ensureOnScreenInternal(scrollableNode, node, eventId);
    }

    return scrolled;
  }

  /**
   * Whether {@code node} bounds lie inside {@code list} with room for a whole item of its size
   * between it and each edge, on each axis that the item doesn't fill.
   */
  @VisibleForTesting
  static boolean isClearOfEdges(Rect node, Rect list) {
    return !node.isEmpty()
        && isClearOfEdges(node.left, node.right, list.left, list.right)
        && isClearOfEdges(node.top, node.bottom, list.top, list.bottom);
  }

  private static boolean isClearOfEdges(int start, int end, int listStart, int listEnd) {
    int before = start - listStart;
    int after = listEnd - end;
    if (before < 0 || after < 0) {
      return false;
    }
    int size = end - start;
    // An item that fills the list on this axis, such as a row across a list, has no neighbour
    // beside it.
    if ((before + after) * 8 < size) {
      return true;
    }
    return before >= size && after >= size;
  }

  private static boolean isPositionAtEdge(
      Context context,
      @Nullable AccessibilityNodeInfoCompat node,
      @Nullable AccessibilityNodeInfoCompat scrollableNode,
      @SearchDirection int searchDirection) {
    if (node == null || scrollableNode == null) {
      return false;
    }

    // Checks the scroll orientation, it is by default vertical.
    boolean isHorizontal = false;
    if (searchDirection == SEARCH_FOCUS_LEFT || searchDirection == SEARCH_FOCUS_RIGHT) {
      isHorizontal = true;
    } else if (searchDirection == SEARCH_FOCUS_UP || searchDirection == SEARCH_FOCUS_DOWN) {
      isHorizontal = false;
    } else {
      CollectionInfoCompat collectionInfo = scrollableNode.getCollectionInfo();
      if (collectionInfo == null
          || collectionInfo.getRowCount() <= 0
          || collectionInfo.getColumnCount() <= 0) {
        // Cannot get scroll direction by the collectionInfo, use node position to check.
        for (int i = 0; i < scrollableNode.getChildCount() - 1; i++) {
          // Compare child i and i+1 to check the scroll direction.
          Rect childBounds =
              AccessibilityNodeInfoUtils.getNodeBoundsInScreen(scrollableNode.getChild(i));
          Rect nextChildBounds =
              AccessibilityNodeInfoUtils.getNodeBoundsInScreen(scrollableNode.getChild(i + 1));

          if (!childBounds.isEmpty() && !nextChildBounds.isEmpty()) {
            if (childBounds.centerX() == nextChildBounds.centerX()) {
              isHorizontal = false;
              break;
            } else if (childBounds.centerY() == nextChildBounds.centerY()) {
              isHorizontal = true;
              break;
            }
          }
        }
      } else {
        isHorizontal =
            CollectionState.getCollectionAlignmentInternal(collectionInfo)
                == CollectionState.ALIGNMENT_HORIZONTAL;
      }
    }

    Rect scrollableNodeBounds = AccessibilityNodeInfoUtils.getNodeBoundsInScreen(scrollableNode);
    Rect nodeBounds = AccessibilityNodeInfoUtils.getNodeBoundsInScreen(node);
    boolean isRtl = WindowUtils.isScreenLayoutRTL(context);

    if (TraversalStrategyUtils.isSpatialDirection(searchDirection)) {
      searchDirection = TraversalStrategyUtils.getLogicalDirection(searchDirection, isRtl);
    }

    // Returns true if the node's bounds is beyond the scrollable's bounds in the search direction.
    switch (searchDirection) {
      case TraversalStrategy.SEARCH_FOCUS_FORWARD -> {
        if (isHorizontal) {
          if (isRtl) {
            if (scrollableNodeBounds.left >= nodeBounds.left) {
              return true;
            }
          } else {
            if (scrollableNodeBounds.right <= nodeBounds.right) {
              return true;
            }
          }
        } else if (scrollableNodeBounds.bottom <= nodeBounds.bottom) {
          return true;
        }
      }
      case TraversalStrategy.SEARCH_FOCUS_BACKWARD -> {
        if (isHorizontal) {
          if (isRtl) {
            if (scrollableNodeBounds.right <= nodeBounds.right) {
              return true;
            }
          } else {
            if (scrollableNodeBounds.left >= nodeBounds.left) {
              return true;
            }
          }
        } else if (scrollableNodeBounds.top >= nodeBounds.top) {
          return true;
        }
      }
      default -> {
        // Do nothing.
      }
    }

    return false;
  }

  private static final int ENSURE_ON_SCREEN_EDGE_MARGIN_DP = 16;

  @VisibleForTesting
  static boolean needsEnsureOnScreenAfterFocus(Rect node, Rect list, int edgeMarginPx) {
    return needsEnsureOnScreenAfterFocus(node, /* nodeInParent= */ null, list, edgeMarginPx);
  }

  @VisibleForTesting
  static boolean needsEnsureOnScreenAfterFocus(
      Rect node, @Nullable Rect nodeInParent, Rect list, int edgeMarginPx) {
    if (node.isEmpty() || list.isEmpty()) {
      return false;
    }
    // Skip ACTION_SHOW_ON_SCREEN for items whose full layout height exceeds the list viewport:
    // they cannot fit on screen at once, and issuing an ensure-on-screen scroll right after focus
    // adds an extra scroll animation that competes with ScrollAhead.
    if (nodeInParent != null && !nodeInParent.isEmpty() && nodeInParent.height() > list.height()) {
      return false;
    }
    int margin = Math.max(0, edgeMarginPx);
    boolean verticalClipped =
        node.height() < list.height() - margin
            && (node.top < list.top + margin || node.bottom > list.bottom - margin);
    if (verticalClipped) {
      return true;
    }
    return node.width() < list.width() - margin
        && (node.left < list.left + margin || node.right > list.right - margin);
  }

  private void ensureOnScreenAfterFocus(
      @NonNull AccessibilityNodeInfoCompat node,
      @SearchDirection int searchDirection,
      EventId eventId) {
    boolean isRtl = WindowUtils.isScreenLayoutRTL(service);
    ScrollableNodeInfo scrollableNodeInfo =
        ScrollableNodeInfo.findScrollableNodeForDirection(
            searchDirection, /* pivot= */ node, /* includeSelf= */ false, isRtl);
    if (scrollableNodeInfo == null) {
      return;
    }
    AccessibilityNodeInfoCompat scrollableNode = scrollableNodeInfo.getNode();
    if (TraversalStrategyUtils.isLogicalDirection(searchDirection)
        && blocksAutomaticPageTurn(service, scrollableNode)) {
      return;
    }
    Rect nodeInParent = new Rect();
    node.getBoundsInParent(nodeInParent);
    int edgeMarginPx = Math.round(ENSURE_ON_SCREEN_EDGE_MARGIN_DP * density());
    if (needsEnsureOnScreenAfterFocus(
        AccessibilityNodeInfoUtils.getNodeBoundsInScreen(node),
        nodeInParent,
        AccessibilityNodeInfoUtils.getNodeBoundsInScreen(scrollableNode),
        edgeMarginPx)) {
      scrollCallback = null;
      ensureOnScreenInternal(scrollableNode, node, eventId);
    }
  }

  private boolean ensureOnScreenInternal(
      AccessibilityNodeInfoCompat scrollableNode,
      AccessibilityNodeInfoCompat nodeToFocus,
      EventId eventId) {
    return !blocksAutomaticPageTurn(service, scrollableNode)
        && pipeline.returnFeedback(
            eventId, Feedback.scrollEnsureOnScreen(scrollableNode, nodeToFocus));
  }

  private boolean setAccessibilityFocusInternal(
      AccessibilityNodeInfoCompat target, NavigationAction navigationAction, EventId eventId) {
    return setAccessibilityFocusInternal(target, navigationAction, /* linkIndex= */ -1, eventId);
  }

  private boolean setAccessibilityFocusInternal(
      AccessibilityNodeInfoCompat target,
      NavigationAction navigationAction,
      int linkIndex,
      EventId eventId) {
    return setAccessibilityFocusInternal(
        target, navigationAction, linkIndex, ColumnWrap.NONE, eventId);
  }

  private boolean setAccessibilityFocusInternal(
      AccessibilityNodeInfoCompat target,
      NavigationAction navigationAction,
      int linkIndex,
      int columnWrap,
      EventId eventId) {
    // Clear the "reachEdge" flag.
    reachEdge = false;
    clearConfirmedEdge();
    resetLastScrolledNodeForNativeMacroGranularity();

    // Once we find the next focused node, the auto scrolling is completed and we should reset the
    // scroll record.
    resetScrollRecord(eventId);

    boolean focused =
        pipeline.returnFeedback(
            eventId,
            Feedback.focus(
                    target,
                    FocusActionInfo.builder()
                        .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION)
                        .setNavigationAction(navigationAction)
                        .setFocusedLinkIndex(linkIndex)
                        // Mute the a11y focused feedback if we are focusing a link.
                        .setForceMuteFeedback(linkIndex >= 0)
                        .setColumnWrap(columnWrap)
                        .build())
                .setForceRefocus(true));
    if (focused) {
      // Should the focused item go away, the next swipe goes on from its place, not from the place
      // of the item this swipe started from.
      TraversalTreeCache.rememberPivot(target);
    }
    return focused;
  }

  /**
   * Whether moving to the next or previous item from {@code pivot} to {@code target} goes to
   * another row of a grid, one of the {@link ColumnWrap} values.
   */
  private int columnWrap(
      AccessibilityNodeInfoCompat pivot,
      AccessibilityNodeInfoCompat target,
      NavigationAction navigationAction,
      @SearchDirectionOrUnknown int logicalDirection) {
    if (!isMoveToNextOrPreviousItem(navigationAction)) {
      return ColumnWrap.NONE;
    }
    return ColumnWrap.detect(
        pivot,
        target,
        logicalDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD,
        WindowUtils.isScreenLayoutRTL(service));
  }

  @VisibleForTesting
  public static boolean canRecoverWebPivot(NavigationAction navigationAction) {
    return navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
        && TraversalStrategyUtils.isLogicalDirection(navigationAction.searchDirection)
        && (navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
            || NavigationTarget.supportsWebNavigation(navigationAction.targetType)
            || navigationAction.targetType == NavigationTarget.TARGET_CONTAINER);
  }

  /** Whether {@code navigationAction} moves to the next or previous item, as a swipe does. */
  private static boolean isMoveToNextOrPreviousItem(NavigationAction navigationAction) {
    return navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
        && navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
        && TraversalStrategyUtils.isLogicalDirection(navigationAction.searchDirection);
  }

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Logic related to auto-scroll.
  /**
   * Returns scrollable node filter for given {@link NavigationAction}.
   *
   * <p>This is consistent with what we used in {@link
   * TraversalStrategyUtils#isAutoScrollEdgeListItem(AccessibilityNodeInfoCompat,
   * AccessibilityNodeInfoCompat, boolean, int, TraversalStrategy)}. It consists of {@link
   * NodeActionFilter} to check supported scroll action, and {@link
   * AccessibilityNodeInfoUtils#FILTER_AUTO_SCROLL} to match white-listed {@link Role}.
   */
  private static @Nullable Filter<AccessibilityNodeInfoCompat> getScrollFilter(
      NavigationAction navigationAction) {
    final int scrollAction =
        switch (navigationAction.actionType) {
          case NavigationAction.SCROLL_UP,
              NavigationAction.SCROLL_LEFT,
              NavigationAction.SCROLL_FORWARD ->
              AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD;
          case NavigationAction.SCROLL_DOWN,
              NavigationAction.SCROLL_RIGHT,
              NavigationAction.SCROLL_BACKWARD ->
              AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD;
          case NavigationAction.DIRECTIONAL_NAVIGATION ->
              TraversalStrategyUtils.convertSearchDirectionToScrollAction(
                  navigationAction.searchDirection);
          default -> 0;
        };

    if (scrollAction == 0) {
      return null;
    }

    if ((navigationAction.actionType == NavigationAction.SCROLL_FORWARD)
        || (navigationAction.actionType == NavigationAction.SCROLL_BACKWARD)
        || (navigationAction.actionType == NavigationAction.SCROLL_UP)
        || (navigationAction.actionType == NavigationAction.SCROLL_DOWN)
        || (navigationAction.actionType == NavigationAction.SCROLL_LEFT)
        || (navigationAction.actionType == NavigationAction.SCROLL_RIGHT)) {
      return new NodeActionFilter(scrollAction).and(SCROLLABLE_ROLE_FILTER_FOR_SCROLL_GESTURE);
    } else {
      return new NodeActionFilter(scrollAction)
          .and(SCROLLABLE_ROLE_FILTER_FOR_DIRECTION_NAVIGATION);
    }
  }

  /**
   * Returns filter that supports page actions or scroll action for given {@link NavigationAction}.
   */
  private static @Nullable Filter<AccessibilityNodeInfoCompat> getScrollOrPageActionFilter(
      NavigationAction navigationAction) {
    int pageAction = 0;
    int scrollAction = 0;
    switch (navigationAction.actionType) {
      case NavigationAction.SCROLL_UP -> {
        pageAction = ACTION_PAGE_DOWN.getId();
        scrollAction = ACTION_SCROLL_FORWARD.getId();
      }
      case NavigationAction.SCROLL_DOWN -> {
        pageAction = ACTION_PAGE_UP.getId();
        scrollAction = ACTION_SCROLL_BACKWARD.getId();
      }
      case NavigationAction.SCROLL_LEFT -> {
        pageAction = ACTION_PAGE_RIGHT.getId();
        scrollAction = ACTION_SCROLL_FORWARD.getId();
      }
      case NavigationAction.SCROLL_RIGHT -> {
        pageAction = ACTION_PAGE_LEFT.getId();
        scrollAction = ACTION_SCROLL_BACKWARD.getId();
      }
      default -> {
        pageAction = 0;
        scrollAction = 0;
      }
    }

    if (pageAction == 0 || scrollAction == 0) {
      return null;
    }
    return new NodeActionFilter(pageAction).or(new NodeActionFilter(scrollAction));
  }

  /**
   * Returns {@code strategy} if the edge checks can reuse it for {@code node}, namely if it is an
   * {@link OrderedTraversalStrategy} built from {@code root} and {@code node} is in the same window.
   * Navigation can find a target in another window, and the tree of one window can't answer edge
   * checks for another.
   */
  private static @Nullable TraversalStrategy reusableWindowTraversalStrategy(
      TraversalStrategy strategy,
      @NonNull AccessibilityNodeInfoCompat root,
      @NonNull AccessibilityNodeInfoCompat node) {
    if (node.getWindowId() != root.getWindowId()) return null;
    // Reuse the local strategy during churn. Otherwise a scroll-edge probe would
    // construct a full ordered tree, undoing the fast path above.
    return strategy instanceof OrderedTraversalStrategy
        || strategy instanceof SimpleTraversalStrategy
        || LatencyExperiments.Feature.LIVE_EDGE_REUSE.enabled() ? strategy : null;
  }

  /** What {@link #revealNextOffscreenItem} did. */
  @IntDef({REVEAL_NONE, REVEAL_SHOWN, REVEAL_MOVED})
  @Retention(RetentionPolicy.SOURCE)
  private @interface RevealResult {}

  /** Nothing scrolled, so the usual page scroll can go ahead. */
  private static final int REVEAL_NONE = 0;

  /** The next item is on screen, so the caller can search again at once. */
  private static final int REVEAL_SHOWN = 1;

  /** The view scrolled, but the next item is still not on screen. */
  private static final int REVEAL_MOVED = 2;

  private @RevealResult int revealNextOffscreenItem(
      @NonNull AccessibilityNodeInfoCompat scrollable,
      @NonNull AccessibilityNodeInfoCompat pivot,
      @SearchDirection int logicalDirection,
      EventId eventId) {
    if (!BuildVersionUtils.isAtLeastU()
        || scrollable.equals(pivot)
        || !OffscreenContent.keepsAllContent(scrollable)
        || (logicalDirection != SEARCH_FOCUS_FORWARD && logicalDirection != SEARCH_FOCUS_BACKWARD)) {
      return REVEAL_NONE;
    }
    long[] work = Performance.getInstance().beginNavigationWork();
    OffscreenContent.Ahead ahead =
        OffscreenContent.findAhead(scrollable, pivot, logicalDirection == SEARCH_FOCUS_FORWARD);
    Performance.getInstance().endNavigationWork(eventId, "offscreen_search", work);
    if (ahead == null) {
      return REVEAL_NONE;
    }
    AccessibilityNodeInfoCompat next = ahead.next();
    Rect pivotBefore = new Rect();
    pivot.getBoundsInScreen(pivotBefore);
    if (!showOnScreen(ahead.pageEnd(), eventId)) {
      return REVEAL_NONE;
    }
    service.clearCachedSubtree(scrollable.unwrap());
    TraversalTreeCache.clear("revealed next item");
    if (!ahead.pageEnd().equals(next)
        && !(next.refresh() && next.isVisibleToUser())
        && showOnScreen(next, eventId)) {
      // The screen held fewer items than guessed, so the next item went past the edge. Showing it
      // brings it back to the edge the swipe heads away from.
      service.clearCachedSubtree(scrollable.unwrap());
      TraversalTreeCache.clear("revealed next item");
    }
    if (!pivot.refresh()) {
      return REVEAL_MOVED;
    }
    Rect pivotAfter = new Rect();
    pivot.getBoundsInScreen(pivotAfter);
    if (pivotAfter.equals(pivotBefore)) {
      return REVEAL_NONE;
    }
    return next.refresh() && next.isVisibleToUser() ? REVEAL_SHOWN : REVEAL_MOVED;
  }

  private boolean showOnScreen(AccessibilityNodeInfoCompat node, EventId eventId) {
    return pipeline.returnFeedback(
        eventId,
        Feedback.nodeAction(node, AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.getId()));
  }

  /**
   * System-wide fast reveal for RecyclerView/ListView/Compose lists: if the next focusable node
   * (such as action buttons below a tall message/post, or the next attached row) is already
   * attached off-screen in the node tree, reveal it directly with {@code ACTION_SHOW_ON_SCREEN}
   * instead of blind {@code ACTION_SCROLL_FORWARD} page scrolling.
   */
  private @RevealResult int revealNextAttachedListItem(
      @NonNull ScrollableNodeInfo scrollableNodeInfo,
      @NonNull AccessibilityNodeInfoCompat pivot,
      @NonNull NavigationAction navigationAction,
      @SearchDirection int logicalDirection,
      EventId eventId) {
    AccessibilityNodeInfoCompat scrollable = scrollableNodeInfo.getNode();
    if (scrollable.equals(pivot)
        || OffscreenContent.keepsAllContent(scrollable)
        || AccessibilityNodeInfoUtils.scrollsOnlySideways(scrollable)
        || (logicalDirection != SEARCH_FOCUS_FORWARD && logicalDirection != SEARCH_FOCUS_BACKWARD)) {
      return REVEAL_NONE;
    }
    boolean forward = logicalDirection == SEARCH_FOCUS_FORWARD;
    AccessibilityNodeInfoCompat target = findAttachedOffscreenTarget(scrollable, pivot, forward);
    if (target == null) {
      return REVEAL_NONE;
    }
    AccessibilityNodeInfoCompat actionNode = findShowOnScreenNode(target, scrollable);
    if (actionNode == null) {
      return REVEAL_NONE;
    }
    if (!showOnScreen(actionNode, eventId)) {
      return REVEAL_NONE;
    }
    if (BuildVersionUtils.isAtLeastT()) {
      service.clearCachedSubtree(scrollable.unwrap());
    }
    TraversalTreeCache.clear("revealed attached list item");
    if (target.refresh() && AccessibilityNodeInfoUtils.isVisible(target)) {
      LogUtils.d(TAG, "revealNextAttachedListItem: revealed synchronously via ACTION_SHOW_ON_SCREEN.");
      return REVEAL_SHOWN;
    }
    // RecyclerView often animates ACTION_SHOW_ON_SCREEN over a few frames. Poll briefly until
    // the target slides on screen, then focus it directly; fall back to autoScroll if it doesn't.
    final int serial = navigationSerial;
    final AccessibilityNodeInfoCompat trackedTarget = AccessibilityNodeInfoCompat.obtain(target);
    final AccessibilityNodeInfoCompat trackedPivot = AccessibilityNodeInfoCompat.obtain(pivot);
    earlyScrollCheckHandler.postDelayed(
        () ->
            watchAttachedReveal(
                serial,
                scrollableNodeInfo,
                trackedPivot,
                trackedTarget,
                navigationAction,
                eventId,
                ATTACHED_REVEAL_MAX_POLLS),
        ATTACHED_REVEAL_POLL_MS);
    return REVEAL_MOVED;
  }

  private void watchAttachedReveal(
      int serial,
      ScrollableNodeInfo scrollableNodeInfo,
      AccessibilityNodeInfoCompat pivot,
      AccessibilityNodeInfoCompat target,
      NavigationAction navigationAction,
      EventId eventId,
      int pollsLeft) {
    if (serial != navigationSerial) {
      return;
    }
    if (target.refresh() && AccessibilityNodeInfoUtils.isVisible(target)) {
      LogUtils.d(TAG, "watchAttachedReveal: target visible, focusing directly.");
      setAccessibilityFocusInternal(target, navigationAction, eventId);
      return;
    }
    if (pollsLeft > 1) {
      earlyScrollCheckHandler.postDelayed(
          () ->
              watchAttachedReveal(
                  serial,
                  scrollableNodeInfo,
                  pivot,
                  target,
                  navigationAction,
                  eventId,
                  pollsLeft - 1),
          ATTACHED_REVEAL_POLL_MS);
      return;
    }
    LogUtils.d(TAG, "watchAttachedReveal: target still off-screen; falling back to autoScroll.");
    AccessibilityNodeInfoCompat scrollable = scrollableNodeInfo.getNode();
    if (scrollable.refresh() && pivot.refresh()) {
      autoScroll(scrollableNodeInfo, pivot, navigationAction, eventId);
    }
  }

  private static @Nullable AccessibilityNodeInfoCompat findShowOnScreenNode(
      AccessibilityNodeInfoCompat target, AccessibilityNodeInfoCompat scrollable) {
    AccessibilityNodeInfoCompat cur = target;
    for (int depth = 0; cur != null && !cur.equals(scrollable) && depth < 4; depth++) {
      if (AccessibilityNodeInfoUtils.supportsAction(
          cur, AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.getId())) {
        return cur;
      }
      cur = cur.getParent();
    }
    return null;
  }

  private static @Nullable AccessibilityNodeInfoCompat findAttachedOffscreenTarget(
      AccessibilityNodeInfoCompat scrollable,
      AccessibilityNodeInfoCompat pivot,
      boolean forward) {
    Rect listBounds = new Rect();
    scrollable.getBoundsInScreen(listBounds);
    Rect pivotBounds = new Rect();
    pivot.getBoundsInScreen(pivotBounds);
    if (listBounds.isEmpty()) {
      return null;
    }
    List<AccessibilityNodeInfoCompat> nodes = new ArrayList<>();
    List<Integer> subtreeEnds = new ArrayList<>();
    if (!collectAttachedNodes(scrollable, nodes, subtreeEnds)) {
      return null;
    }
    int pivotIndex = nodes.indexOf(pivot);
    if (pivotIndex < 0) {
      return null;
    }
    Rect bounds = new Rect();
    if (forward) {
      for (int i = subtreeEnds.get(pivotIndex); i < nodes.size(); i++) {
        AccessibilityNodeInfoCompat candidate = nodes.get(i);
        if (isOffscreenAttachedCandidate(candidate, listBounds, pivotBounds, true, bounds)) {
          return candidate;
        }
      }
    } else {
      for (int i = pivotIndex - 1; i >= 0; i--) {
        if (subtreeEnds.get(i) > pivotIndex) {
          continue;
        }
        AccessibilityNodeInfoCompat candidate = nodes.get(i);
        if (isOffscreenAttachedCandidate(candidate, listBounds, pivotBounds, false, bounds)) {
          return candidate;
        }
      }
    }
    return null;
  }

  private static boolean collectAttachedNodes(
      AccessibilityNodeInfoCompat root,
      List<AccessibilityNodeInfoCompat> nodes,
      List<Integer> subtreeEnds) {
    int index = nodes.size();
    if (index >= ATTACHED_REVEAL_MAX_NODES) {
      return false;
    }
    nodes.add(root);
    subtreeEnds.add(index + 1);
    int childCount = root.getChildCount();
    for (int i = 0; i < childCount; i++) {
      AccessibilityNodeInfoCompat child = root.getChild(i);
      if (child == null) {
        continue;
      }
      // Do not descend into nested scrollable containers.
      if (index > 0 && child.isScrollable()) {
        int childIndex = nodes.size();
        if (childIndex >= ATTACHED_REVEAL_MAX_NODES) {
          return false;
        }
        nodes.add(child);
        subtreeEnds.add(childIndex + 1);
        continue;
      }
      if (!collectAttachedNodes(child, nodes, subtreeEnds)) {
        return false;
      }
    }
    subtreeEnds.set(index, nodes.size());
    return true;
  }

  private static boolean isOffscreenAttachedCandidate(
      AccessibilityNodeInfoCompat node,
      Rect listBounds,
      Rect pivotBounds,
      boolean forward,
      Rect outBounds) {
    if (!node.isEnabled()) {
      return false;
    }
    node.getBoundsInScreen(outBounds);
    if (outBounds.isEmpty()) {
      return false;
    }
    boolean offscreenOrClipped =
        !node.isVisibleToUser()
            || (forward
                ? outBounds.bottom > listBounds.bottom + 2
                : outBounds.top < listBounds.top - 2);
    if (!offscreenOrClipped) {
      return false;
    }
    if (!pivotBounds.isEmpty()) {
      // Avoid jumping backward to a sticky header or an item on the wrong side of the pivot.
      if (forward && outBounds.bottom <= pivotBounds.top) {
        return false;
      }
      if (!forward && outBounds.top >= pivotBounds.bottom) {
        return false;
      }
    }
    boolean hasLabel =
        !TextUtils.isEmpty(node.getText()) || !TextUtils.isEmpty(node.getContentDescription());
    return (node.isFocusable() || node.isClickable()) && (hasLabel || node.getChildCount() == 0);
  }

  /**
   * Tries to perform scroll if the pivot is at the edge of a scrollable container and suitable
   * autoscroll.
   */
  private @RevealResult int scrollAtEdge(
      @NonNull AccessibilityNodeInfoCompat pivot,
      boolean ignoreDescendantsOfPivot,
      NavigationAction navigationAction,
      @SearchDirection int logicalDirection,
      @Nullable TraversalStrategy windowOrderedStrategy,
      TraversalStrategyUtils.@Nullable EdgeSearch edgeSearch,
      EventId eventId) {
    if (!navigationAction.shouldScroll) {
      LogUtils.v(TAG, "autoScrollAtEdge returns due to shouldScroll is false");
      return REVEAL_NONE;
    }
    if (WebInterfaceUtils.supportsWebActions(pivot)) {
      // Do not autoScrollAtEdge on web node because autoScrollAtEdge relies on TraversalStrategy
      // but web nodes aren't in the traversal tree.
      LogUtils.v(TAG, "autoScrollAtEdge returns due to pivot is web node");
      return REVEAL_NONE;
    }

    // Allow the pivot node itself being the scrollable container. This may happen when the
    // scrollable container is at the edge of the screen and contains no focusable item before
    // scrolling.
    ScrollableNodeInfo scrollableNodeInfo =
        ScrollableNodeInfo.findScrollableNodeForDirection(
            navigationAction.searchDirection,
            pivot,
            /* includeSelf= */ true,
            WindowUtils.isScreenLayoutRTL(service));
    if (scrollableNodeInfo == null) {
      return REVEAL_NONE;
    }
    AccessibilityNodeInfoCompat scrollableNode = scrollableNodeInfo.getNode();

    if (blocksAutomaticPageTurn(service, scrollableNode)) {
      return REVEAL_NONE;
    }

    // Don't try to scroll the pivot when ignoring all descendants from the pivot.
    if (scrollableNode.equals(pivot) && ignoreDescendantsOfPivot) {
      return REVEAL_NONE;
    }

    // No need to scroll if the pivot is not at the edge of the scrollable container.
    if (!TraversalStrategyUtils.isAutoScrollEdgeListItem(
        pivot,
        scrollableNodeInfo,
        ignoreDescendantsOfPivot,
        navigationAction.searchDirection,
        focusFinder,
        windowOrderedStrategy,
        navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
            ? base -> CollapseEngine.composeNodeFilter(service, base)
            : null,
        edgeSearch)) {
      return REVEAL_NONE;
    }

    if (edgeSearch != null) {
      edgeSearch.clear();
    }

    // A scroll view lays out all of its content, so when nothing after the pivot is off screen,
    // as with one long text, scrolling it only delays the move out of it.
    if ((logicalDirection == SEARCH_FOCUS_FORWARD || logicalDirection == SEARCH_FOCUS_BACKWARD)
        && OffscreenContent.keepsAllContent(scrollableNode)
        && OffscreenContent.hasNothingAhead(
            scrollableNode,
            pivot,
            logicalDirection == SEARCH_FOCUS_FORWARD,
            WindowUtils.isScreenLayoutRTL(service))) {
      LogUtils.d(TAG, "autoScrollAtEdge: nothing after the pivot is off screen; not scrolling.");
      return REVEAL_NONE;
    }

    if (navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
        // A heading or button can be many screens away, which only auto-scrolling reaches.
        && navigationAction.targetType == NavigationTarget.TARGET_DEFAULT) {
      @RevealResult
      int reveal = revealNextOffscreenItem(scrollableNode, pivot, logicalDirection, eventId);
      if (reveal != REVEAL_NONE) {
        return reveal;
      }
      @RevealResult
      int attachedReveal =
          revealNextAttachedListItem(
              scrollableNodeInfo, pivot, navigationAction, logicalDirection, eventId);
      if (attachedReveal != REVEAL_NONE) {
        return attachedReveal;
      }
    }
    if (tryIndexedRowMove(scrollableNodeInfo, pivot, navigationAction, logicalDirection, eventId)) {
      return REVEAL_MOVED;
    }
    boolean scrolled = autoScroll(scrollableNodeInfo, pivot, navigationAction, eventId);
    if (!scrolled) {
      LogUtils.i(
          TAG,
          "scrollAtEdge: autoScroll refused by %s (id=%s)",
          scrollableNode.getClassName(),
          scrollableNode.getViewIdResourceName());
    }
    return scrolled ? REVEAL_MOVED : REVEAL_NONE;
  }

  /**
   * Checks if the focused item is the last in scroll direction. Returns {@code false} if not sure,
   * namely if there is no {@link CollectionInfoCompat} associated with the container, no {@link
   * CollectionItemInfoCompat} associated with the focused node, or the search direction is logical
   * and the collection has two axes.
   */
  private boolean isCollectionItemLastInDirection(
      @NonNull AccessibilityNodeInfoCompat pivot,
      @NonNull AccessibilityNodeInfoCompat scrollable,
      @SearchDirectionOrUnknown int searchDirection) {

    if (pivot.getCollectionItemInfo() == null || scrollable.getCollectionInfo() == null) {
      return false;
    }

    if (!scrollable.equals(AccessibilityNodeInfoUtils.getCollectionRoot(pivot))) {
      // The collection info relates to a different collection than scrollable.
      // This may happen in the case of nested scrollables.
      return false;
    }

    CollectionItemInfoCompat item = pivot.getCollectionItemInfo();
    CollectionInfoCompat container = scrollable.getCollectionInfo();

    return switch (searchDirection) {
      case SEARCH_FOCUS_UP -> item.getRowIndex() == 0;
      case SEARCH_FOCUS_DOWN -> item.getRowIndex() + item.getRowSpan() == container.getRowCount();
      case SEARCH_FOCUS_LEFT -> item.getColumnIndex() == 0;
      case SEARCH_FOCUS_RIGHT ->
          item.getColumnIndex() + item.getColumnSpan() == container.getColumnCount();
      case SEARCH_FOCUS_BACKWARD ->
          (container.getColumnCount() == 1 && item.getRowIndex() == 0)
              || (container.getRowCount() == 1 && item.getColumnIndex() == 0);
      case SEARCH_FOCUS_FORWARD ->
          (container.getColumnCount() == 1
                  && item.getRowIndex() + item.getRowSpan() == container.getRowCount())
              || (container.getRowCount() == 1
                  && item.getColumnIndex() + item.getColumnSpan() == container.getColumnCount());
      default -> false;
    };
  }

  /** Attempts to scroll based on the specified {@link NavigationAction}. */
  private boolean autoScroll(
      @NonNull ScrollableNodeInfo scrollableNodeInfo,
      @NonNull AccessibilityNodeInfoCompat pivot,
      NavigationAction navigationAction,
      EventId eventId) {

    // Adjust navigationAction for potential fallback direction.
    Integer supportedDirection =
        scrollableNodeInfo.getSupportedScrollDirection(navigationAction.searchDirection);
    if (supportedDirection == null) {
      return false;
    }
    NavigationAction supportedNavigationAction =
        NavigationAction.Builder.copy(navigationAction).setDirection(supportedDirection).build();

    int scrollAction =
        TraversalStrategyUtils.convertSearchDirectionToScrollAction(
            supportedNavigationAction.searchDirection);

    AutoScrollSuccessChecker autoScrollChecker =
        createAutoScrollCheckerIfNeeded(
            scrollableNodeInfo.getNode(), navigationAction, scrollAction);
    AccessibilityNodeInfoCompat scrollable = scrollableNodeInfo.getNode();
    boolean contentUp = scrollAction == AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD
        || scrollAction == AccessibilityActionCompat.ACTION_SCROLL_DOWN.getId();
    boolean contentDown = scrollAction == AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD
        || scrollAction == AccessibilityActionCompat.ACTION_SCROLL_UP.getId();
    NativeScrollFinish finish = speakWhileScrolling && navigationAction.shouldScroll
            && navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
            && navigationAction.targetType == NavigationTarget.TARGET_DEFAULT
            && (contentUp || contentDown)
        ? nativeScrollFinish(scrollable, pivot, contentUp) : null;
    Performance.getInstance().onNavigationDetail(
        eventId, "scroll_attempt", navigationAction.autoScrollAttempt + 1);
    ScrollTimeout scrollTimeout =
        AccessibilityNodeInfoUtils.isStandardScrollableContainer(scrollable)
                && !isPager(scrollable)
                && !HomeScreenPages.isWorkspace(service, scrollable)
            ? ScrollTimeout.SCROLL_TIMEOUT_SHORT
            : ScrollTimeout.SCROLL_TIMEOUT_LONG;
    boolean scrolled =
        performScrollActionInternal(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            scrollableNodeInfo.getNode(),
            pivot,
            scrollAction,
            navigationAction,
            scrollTimeout,
            autoScrollChecker,
            eventId);
    if (scrolled
        && scrollCallback != null
        && navigationAction.targetType == NavigationTarget.TARGET_DEFAULT) {
      AutoScrollCallback callback = scrollCallback;
      if (finish != null) {
        finishShortNativeScroll(scrollable, pivot, finish, scrollAction, eventId);
      }
      @Nullable AccessibilityNodeInfoCompat tracker = trackerFor(pivot, scrollable, contentUp);
      // Items of a sideways list come beside the pivot's, which the watch doesn't look for.
      boolean watchItems =
          speakWhileScrolling && navigationAction.shouldScroll && !scrollsSideways(scrollable);
      ScrollTrack track = new ScrollTrack(callback, scrollable, tracker, eventId);
      track.quietAtStart = scrollStartedQuiet;
      track.actionCountAtStart = scrollActionCount;
      if (watchItems) {
        track.watchItems(pivot, contentUp);
      }
      trackedCallback = callback;
      scheduleTrackScroll(track, FIRST_TRACK_CHECK_MS);
    }
    return scrolled;
  }

  // While a list that a swipe scrolled moves, a node on screen is read again every
  // TRACK_CHECK_MS, as CSR does, to see how far it moved since the last check. The search starts
  // once a step is less than half the one before or less than TRACK_STOP_PX, or TRACK_MAX_MS after
  // the scroll. Items that fill the list are cut to its bounds and seem not to move, so then a
  // small part of the item is read instead. If nothing moves within NO_MOVE_WAIT_MS, or the node
  // is gone, the list's scroll events decide instead.
  private static final long FIRST_TRACK_CHECK_MS = 8;
  private static final long POLL_FRAME_MS = 8;
  private static final long FRAME_MS = 16;
  private static final long TRACK_CHECK_MS = 16;
  private static final long JUMP_GONE_MS = 32;
  private static final long TRACK_MAX_MS = 140;
  private static final int TRACK_STOP_PX = 4;

  /** Most nodes read to find a part of the focused item to follow while the list scrolls. */
  private static final int MAX_TRACKER_NODES = 60;

  /** Finding that part runs on the main thread and stops after this long. */
  private static final long MAX_TRACKER_SEARCH_MS = 15;

  // A focused item that fills its list doesn't seem to move while the list scrolls, so the list's
  // scroll events tell whether it still moves. Android sends them at most every 100 ms while it
  // does. The search waits while the list moves at speed, and starts once a scroll event shows it
  // slowing down: a step less than half the one before. It waits at most MAX_MOVING_WAIT_MS from
  // the scroll, NO_MOVE_WAIT_MS if the list sends no scroll event, and stops waiting when none has
  // come for STOPPED_MS. The checks read nothing from the app.
  private static final long MOVING_CHECK_MS = 16;
  private static final long MAX_MOVING_WAIT_MS = 140;
  private static final long NO_MOVE_WAIT_MS = 110;
  private static final long FILLS_LIST_NO_MOVE_WAIT_MS = 250;
  private static final long STOPPED_MS = 32;

  /**
   * A node followed while a list scrolls, and how it has moved since the scroll, and the list's
   * items, watched for the next item to come on screen.
   */
  private static final class ScrollTrack {
    final AutoScrollCallback callback;
    final AccessibilityNodeInfoCompat scrollable;
    final @Nullable AccessibilityNodeInfoCompat node;
    @Nullable AccessibilityNodeInfoCompat trackingNode;
    final EventId eventId;
    final Rect last = new Rect();
    final Rect listBounds = new Rect();
    final StringBuilder steps = new StringBuilder();
    int previousStep;
    int totalShift;
    int totalShiftX;
    boolean horizontal;
    boolean moved;
    boolean firstRead = true;

    /** Whether the list was still when the scroll started. */
    boolean quietAtStart;

    /** {@link #scrollActionCount} once the scroll had started. */
    int actionCountAtStart;

    /** When the followed node was last read, in ms after the scroll. */
    long lastNodeCheck = Long.MIN_VALUE / 2;

    /** Whether the list's items are watched for the next item. */
    boolean watchItems;

    /** Whether the pivot filled the list when the scroll started, so no new item comes soon. */
    boolean pivotFillsList;

    /** Whether the pivot's item was cut off by the list's edge the scroll goes toward. */
    boolean itemCutAtStart;

    /** The node whose children are the list's items. */
    AccessibilityNodeInfoCompat itemParent;

    /** The list's item holding the pivot, if known. */
    @Nullable AccessibilityNodeInfoCompat pivotItem;

    /** Whether new items come on screen below the pivot's item, as the content moves up. */
    boolean itemsComeBelow;

    /** The list's children at the last look. */
    List<AccessibilityNodeInfoCompat> children = new ArrayList<>();

    /** Whether the pivot's item left room past it at the last frame. */
    boolean roomBefore;

    long lastItemPoll = -1;
    long lastFullSearch = -1;
    boolean wakePosted;
    int polledEvents = -1;

    /** When the list's items were last read, in {@link SystemClock#uptimeMillis()}. */
    long lastLook;

    ScrollTrack(
        AutoScrollCallback callback,
        AccessibilityNodeInfoCompat scrollable,
        @Nullable AccessibilityNodeInfoCompat node,
        EventId eventId) {
      this.callback = callback;
      this.scrollable = scrollable;
      this.node = node;
      this.trackingNode = node;
      this.eventId = eventId;
      itemParent = scrollable;
      scrollable.getBoundsInScreen(listBounds);
      if (node != null) {
        node.getBoundsInScreen(last);
      }
    }

    void watchItems(AccessibilityNodeInfoCompat pivot, boolean itemsComeBelow) {
      watchItems = true;
      Rect pivotBounds = new Rect();
      pivot.getBoundsInScreen(pivotBounds);
      Rect pivotParentBounds = new Rect();
      pivot.getBoundsInParent(pivotParentBounds);
      itemParent = itemParentOf(scrollable, pivot);
      this.pivotItem = itemOf(pivot, itemParent);
      this.itemsComeBelow = itemsComeBelow;
      children = childrenOf(itemParent);
      Rect itemBounds = null;
      if (pivotItem != null) {
        itemBounds = new Rect();
        pivotItem.getBoundsInScreen(itemBounds);
      }
      roomBefore = leavesRoomPast(itemBounds, listBounds, itemsComeBelow);
      // Parts of an item cut off by the edge, such as the buttons of a card, can be added to the
      // tree only as they come on screen.
      itemCutAtStart =
          itemBounds == null
              || (itemsComeBelow
                  ? itemBounds.bottom >= listBounds.bottom - 1
                  : itemBounds.top <= listBounds.top + 1);
      pivotFillsList =
          fillsList(pivotBounds, scrollable)
              || (itemCutAtStart && isTallClippedItem(pivotBounds, pivotParentBounds, listBounds));
    }
  }

  /**
   * Returns the node whose children are the items of {@code scrollable}: the scrollable itself,
   * or, as in a ScrollView, the layout that is its only child, down to {@link #MAX_ITEM_DEPTH}
   * layers. A child that is {@code pivot} or takes focus is an item, not a layout.
   */
  @VisibleForTesting
  static AccessibilityNodeInfoCompat itemParentOf(
      AccessibilityNodeInfoCompat scrollable, AccessibilityNodeInfoCompat pivot) {
    AccessibilityNodeInfoCompat parent = scrollable;
    for (int depth = 0; depth < MAX_ITEM_DEPTH && parent.getChildCount() == 1; depth++) {
      AccessibilityNodeInfoCompat child = parent.getChild(0);
      if (child == null || child.equals(pivot) || child.isFocusable() || child.isClickable()) {
        break;
      }
      parent = child;
    }
    return parent;
  }

  private static List<AccessibilityNodeInfoCompat> childrenOf(AccessibilityNodeInfoCompat node) {
    return childrenOf(node, Long.MAX_VALUE);
  }

  private static List<AccessibilityNodeInfoCompat> childrenOf(
      AccessibilityNodeInfoCompat node, long deadline) {
    int count = Math.min(node.getChildCount(), MAX_LIST_CHILDREN_CHECKED);
    List<AccessibilityNodeInfoCompat> children = new ArrayList<>(count);
    for (int i = 0; i < count && SystemClock.uptimeMillis() < deadline; i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child != null) {
        children.add(child);
      }
    }
    return children;
  }


  /**
   * Focuses the next item as soon as the scroll of {@code track} shows it, while the list still
   * moves. Reads only the list each frame, and its items when they change. Returns whether it
   * focused the next item.
   */
  @android.annotation.SuppressLint("InlinedApi")
  private static final long FOCUS_WHILE_SCROLLING_BUDGET_MS = 35L;
  private static final long MAX_UPWARD_HIDDEN_PARTS_WAIT_MS = 48L;

  private boolean focusNextItemIfShown(ScrollTrack track, long elapsed) {
    long deadline = SystemClock.uptimeMillis() + FOCUS_WHILE_SCROLLING_BUDGET_MS;
    AccessibilityNodeInfoCompat list = track.scrollable;
    boolean itemsRead = false;
    if (BuildVersionUtils.isAtLeastT()) {
      service.clearCachedSubtree(track.itemParent.unwrap());
    }
    if (!track.itemParent.refresh() || SystemClock.uptimeMillis() >= deadline) {
      return false;
    }
    if (BuildVersionUtils.isAtLeastT() && track.itemParent.getChildCount() > 0) {
      try {
        itemsRead = track.itemParent.unwrap().getChild(0,
            AccessibilityNodeInfo.FLAG_PREFETCH_SIBLINGS) != null;
      } catch (RuntimeException failure) {
        LogUtils.w(TAG, "Could not prefetch scrolled items: %s", failure);
      }
    }
    List<AccessibilityNodeInfoCompat> children = childrenOf(track.itemParent, deadline);
    if (SystemClock.uptimeMillis() >= deadline) return false;
    boolean childrenChanged = !children.equals(track.children);
    track.children = children;
    // An item already attached off screen comes on screen without changing the children; the
    // pivot's item then leaves room past it in the list.
    Rect itemBounds = null;
    if (track.pivotItem != null) {
      AccessibilityNodeInfoCompat item = AccessibilityNodeInfoCompat.obtain(track.pivotItem);
      if (item.refresh() && item.isVisibleToUser()) {
        itemBounds = new Rect();
        item.getBoundsInScreen(itemBounds);
      }
    }
    boolean room = leavesRoomPast(itemBounds, track.listBounds, track.itemsComeBelow);
    long now = SystemClock.uptimeMillis();
    boolean look =
        childrenChanged
            || (room && (!track.roomBefore || now - track.lastLook >= LOOK_AGAIN_MS));
    track.roomBefore = room;
    if (now >= deadline || !look) {
      return false;
    }
    track.lastLook = now;
    Rect bounds = new Rect();
    // The item past the pivot's that is nearest to it, which comes on screen first.
    AccessibilityNodeInfoCompat nearest = null;
    Rect nearestBounds = new Rect();
    int nearestGap = Integer.MAX_VALUE;
    int pastItems = 0;
    List<Rect> visibleChildBounds = new ArrayList<>(children.size());
    for (AccessibilityNodeInfoCompat child : children) {
      if (SystemClock.uptimeMillis() >= deadline) return false;
      if (child.equals(track.pivotItem)) {
        continue;
      }
      AccessibilityNodeInfoCompat fresh = AccessibilityNodeInfoCompat.obtain(child);
      if ((!itemsRead && !fresh.refresh()) || !fresh.isVisibleToUser()) {
        continue;
      }
      fresh.getBoundsInScreen(bounds);
      if (!bounds.isEmpty()) {
        visibleChildBounds.add(new Rect(bounds));
      }
      if (!isPastItem(bounds, itemBounds, track.itemsComeBelow)) {
        continue;
      }
      pastItems++;
      int gap =
          itemBounds == null
              ? 0
              : track.itemsComeBelow ? bounds.top - itemBounds.bottom : itemBounds.top - bounds.bottom;
      if (nearest == null || gap < nearestGap) {
        nearest = fresh;
        nearestGap = gap;
        nearestBounds.set(bounds);
      }
    }
    if (nearest == null || SystemClock.uptimeMillis() >= deadline) {
      return false;
    }
    if (!track.itemsComeBelow
        && elapsed < MAX_UPWARD_HIDDEN_PARTS_WAIT_MS
        && nearestBounds.top <= track.listBounds.top + 1
        && hasHiddenPartsTakingFocus(nearest, deadline)) {
      // Going back, the item before comes in from the top: its parts above the shown strip, such
      // as an overflow button, can come after the shown ones in reading order and would be skipped.
      LogUtils.d(TAG, "While scrolling: the item before is still coming on screen; waiting.");
      return false;
    }
    boolean singleColumn =
        isSingleColumnBand(itemBounds, nearestBounds, visibleChildBounds);
    NavigationAction sourceAction = track.callback.sourceAction;
    AccessibilityNodeInfoCompat next = null;
    AccessibilityNodeInfoCompat shownItem =
        fastPathItem(track, itemBounds, nearest, nearestBounds, pastItems, singleColumn, deadline);
    if (shownItem != null) {
      // The item next to the pivot's, which holds nothing else to focus, has come on screen: its
      // first part is the next stop. Reading only that item rather than the whole list kept the
      // app's own scroll from stalling Meridian for hundreds of milliseconds. The node cache can
      // hold a recycled row's old parts until the scroll events reach this thread, so read the
      // item again.
      if (BuildVersionUtils.isAtLeastT()) {
        service.clearCachedSubtree(shownItem.unwrap());
      }
      if (SystemClock.uptimeMillis() >= deadline) return false;
      TraversalStrategy itemStrategy;
      try {
        itemStrategy = TraversalBudget.run(deadline, () ->
            TraversalStrategyUtils.getTraversalStrategy(
                shownItem, focusFinder, sourceAction.searchDirection));
      } catch (CancellationException exhausted) {
        return false;
      }
      next =
          TraversalStrategyUtils.findFirstFocusInNodeTree(
              itemStrategy,
              shownItem,
              sourceAction.searchDirection,
              composeNodeFilter(
                  sourceAction.targetType, itemStrategy.getSpeakingNodesCache()));
      if (next != null && (!next.refresh() || !AccessibilityNodeInfoUtils.isVisible(next))) {
        next = null;
      }
    }
    if (next == null) {
      if (SystemClock.uptimeMillis() >= deadline
          || !movingListSearchDue(elapsed, track.lastFullSearch, childrenChanged)) return false;
      track.lastFullSearch = elapsed;
      if (!list.equals(track.itemParent) && !list.refresh()) return false;
      TraversalStrategy localTraversalStrategy;
      try {
        localTraversalStrategy = TraversalBudget.run(
            deadline,
            () -> TraversalStrategyUtils.getTraversalStrategy(
                list, focusFinder, sourceAction.searchDirection));
      } catch (CancellationException exhausted) {
        return false;
      }
      Filter<AccessibilityNodeInfoCompat> nodeFilter =
          composeNodeFilter(
              sourceAction.targetType, localTraversalStrategy.getSpeakingNodesCache());
      AccessibilityNodeInfoCompat pivot = AccessibilityNodeInfoCompat.obtain(track.callback.pivot);
      next =
          searchFocusRecoveringMissingPivot(
              localTraversalStrategy,
              list,
              pivot,
              sourceAction.searchDirection,
              nodeFilter,
              WindowUtils.isScreenLayoutRTL(service),
              children);
    }
    if (next == null || !AccessibilityNodeInfoUtils.isVisible(next)) {
      LogUtils.d(TAG, "A list item came on screen after %d ms, but nothing to focus yet.", elapsed);
      return false;
    }
    AccessibilityNodeInfoCompat target =
        keepRowOrder(track.scrollable, next, sourceAction.searchDirection, "While scrolling");
    if (target == null) {
      return false;
    }
    if (track.callback.pivot != null
        && (target.equals(track.callback.pivot)
            || AccessibilityNodeInfoUtils.hasAncestor(target, track.callback.pivot))) {
      return false;
    }
    Rect pivotNow = pivotBoundsNow(track.callback.pivot);
    Rect targetBounds = new Rect();
    target.getBoundsInScreen(targetBounds);
    if (pivotNow != null
        && goesBackFromPivot(
            targetBounds, pivotNow, track.itemsComeBelow, WindowUtils.isScreenLayoutRTL(service))) {
      // Facebook's suggested people: from a person's Remove button, the search found the card of
      // the same person, which holds the button on screen.
      LogUtils.d(
          TAG,
          "While scrolling: not focusing the node at %s, which isn't past the focused item at %s;"
              + " waiting for the list to stop.",
          targetBounds,
          pivotNow);
      return false;
    }
    if (LogUtils.shouldLog(Log.INFO)) {
      LogUtils.i(
          TAG,
          "While scrolling: focusing %s %d ms after the scroll from row %s.",
          rowDescription(target),
          elapsed,
          swipePivotRow == null ? "none" : String.valueOf(swipePivotRow.row()));
    }
    NavigationAction navigationAction =
        NavigationAction.Builder.copy(sourceAction)
            .setAutoScrollAttempt(sourceAction.autoScrollAttempt + 1)
            .build();
    if (scrollCallback != track.callback) return true;
    AccessibilityNodeInfoCompat currentFocus = accessibilityFocusMonitor.getAccessibilityFocus(false);
    if (currentFocus != null && !currentFocus.equals(track.callback.pivot)
        && !fellToContainer(currentFocus, list, track.callback.pivot)
        && !canContinueAfterFocusShift(currentFocus, list, track.callback.pivot, sourceAction)) {
      detachScrollCallback();
      Performance.getInstance().onNavigationFailed(track.eventId, "scroll_focus_changed");
      return true;
    }
    if (!setAccessibilityFocusInternal(target, navigationAction, track.eventId)) {
      LogUtils.d(TAG, "The new scroll item did not take focus; keep watching the list.");
      return false;
    }
    // Only a successful focus consumes this scroll; a retired target is tried again next frame.
    if (trackedCallback == track.callback) {
      trackedCallback = null;
    }
    if (scrollCallback == track.callback) {
      scrollCallback = null;
    }
    Performance.getInstance().onNavigationStage(track.eventId, "SCROLL_TARGET");
    scheduleQueuedSwipes(0);
    int serial = navigationSerial;
    int startDeltaSum = scrollStartDeltaSumY;
    earlyScrollCheckHandler.postDelayed(
        () -> showWhenListStops(list, target, serial, track, startDeltaSum), SHOW_CHECK_MS);
    return true;
  }


  /**
   * Returns where the swipe's {@code pivot} is on screen now: read again from the app, or, when it
   * is gone, its place before the scroll moved by the scroll events' deltas, if they are pixels. Null
   * if not known.
   */
  private @Nullable Rect pivotBoundsNow(AccessibilityNodeInfoCompat pivot) {
    Rect bounds = new Rect();
    AccessibilityNodeInfoCompat fresh = AccessibilityNodeInfoCompat.obtain(pivot);
    // A recycled view read again can show another item now, as Facebook reuses card ids: then its
    // place says nothing of the pivot's.
    if (fresh.refresh() && fresh.isVisibleToUser() && sameLabel(fresh, pivot)) {
      fresh.getBoundsInScreen(bounds);
      return bounds.isEmpty() ? null : bounds;
    }
    // Compose lists send deltas of 1 whatever they scrolled.
    int shift = scrollDeltaSumY - scrollStartDeltaSumY;
    if (Math.abs(shift) < MIN_PIXEL_SHIFT) {
      return null;
    }
    pivot.getBoundsInScreen(bounds);
    if (bounds.isEmpty()) {
      return null;
    }
    bounds.offset(0, -shift);
    return bounds;
  }

  /** At most this many nodes of a list item are read to look for parts that take focus. */
  private static final int MAX_ITEM_NODES_CHECKED = 100;

  /** The check for parts that take focus runs on the main thread and stops after this long. */
  private static final long MAX_ITEM_CHECK_MS = 30;

  /** Whether a descendant of {@code item} takes focus when visible but isn't visible now. */
  @VisibleForTesting
  static boolean hasHiddenPartsTakingFocus(AccessibilityNodeInfoCompat item) {
    return hasHiddenPartsTakingFocus(item, SystemClock.uptimeMillis() + MAX_ITEM_CHECK_MS);
  }

  static boolean hasHiddenPartsTakingFocus(AccessibilityNodeInfoCompat item, long deadline) {
    ArrayDeque<AccessibilityNodeInfoCompat> queue = new ArrayDeque<>();
    queue.add(item);
    int read = 0;
    while (!queue.isEmpty()) {
      AccessibilityNodeInfoCompat node = queue.poll();
      if (node != item
          && !node.isVisibleToUser()
          && takesFocusWhenVisible(node)) {
        return true;
      }
      int children = node.getChildCount();
      for (int i = 0; i < children; i++) {
        if (++read > MAX_ITEM_NODES_CHECKED || SystemClock.uptimeMillis() >= deadline) {
          return true;
        }
        AccessibilityNodeInfoCompat child = node.getChild(i);
        if (child != null) {
          queue.add(child);
        }
      }
    }
    return false;
  }

  /**
   * Whether {@code node} is a focus stop of its own once it is on screen. Mirrors Meridian's
   * AccessibilityNodeInfoUtils.takesFocusWhenVisible, except that Meridian's NodeOverrides.grouped
   * is package-private to utils and can't be called from here.
   */
  private static boolean takesFocusWhenVisible(AccessibilityNodeInfoCompat node) {
    return node.isScreenReaderFocusable()
        || AccessibilityNodeInfoUtils.isActionableForAccessibility(node)
        || isAdjustableSlider(node);
  }

  /**
   * Whether a node is a slider that can be adjusted, even though the app did not mark it
   * focusable or clickable.
   */
  private static boolean isAdjustableSlider(AccessibilityNodeInfoCompat node) {
    if (Role.getRole(node) == Role.ROLE_SEEK_CONTROL) {
      return true;
    }
    return AccessibilityNodeInfoUtils.nodeMatchesClassByType(node, android.widget.AbsSeekBar.class)
        && AccessibilityNodeInfoUtils.supportsAction(
            node, android.R.id.accessibilityActionSetProgress);
  }


  /** Whether {@code a} and {@code b} have the same content description, or text if none. */
  private static boolean sameLabel(AccessibilityNodeInfoCompat a, AccessibilityNodeInfoCompat b) {
    CharSequence labelA = a.getContentDescription() != null ? a.getContentDescription() : a.getText();
    CharSequence labelB = b.getContentDescription() != null ? b.getContentDescription() : b.getText();
    return TextUtils.equals(labelA, labelB);
  }

  /** Most nodes passed over by {@link #skipBackSteps}. */
  private static final int MAX_BACK_STEPS = 30;

  /**
   * Returns {@code target}, or the first node after it in {@code direction} that doesn't go back
   * from the place of {@code pivot} (see {@link #goesBackFromPivot}), or null if none. Returns
   * {@code target} when the pivot's place isn't known or the direction isn't forward or backward.
   * After a scroll, a search from a pivot that is gone or drawn again can find the pivot's own card
   * or an item before it. With {@code holdingOnly}, only a node holding the pivot on screen going
   * forward counts as a step back.
   */
  private @Nullable AccessibilityNodeInfoCompat skipBackSteps(
      TraversalStrategy strategy,
      @Nullable AccessibilityNodeInfoCompat target,
      AccessibilityNodeInfoCompat pivot,
      @SearchDirection int direction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      boolean holdingOnly) {
    if (target == null) {
      return null;
    }
    int logical =
        TraversalStrategyUtils.getLogicalDirection(direction, WindowUtils.isScreenLayoutRTL(service));
    if (logical != SEARCH_FOCUS_FORWARD && logical != SEARCH_FOCUS_BACKWARD) {
      return target;
    }
    Rect pivotNow = pivotBoundsNow(pivot);
    if (pivotNow == null) {
      return target;
    }
    boolean below = logical == SEARCH_FOCUS_FORWARD;
    if (holdingOnly && !below) {
      return target;
    }
    Rect bounds = new Rect();
    AccessibilityNodeInfoCompat node = target;
    for (int i = 0; node != null && i < MAX_BACK_STEPS; i++) {
      node.getBoundsInScreen(bounds);
      boolean back =
          holdingOnly
              ? holdsPivot(bounds, pivotNow)
              : goesBackFromPivot(bounds, pivotNow, below);
      if (!back) {
        if (node != target) {
          LogUtils.d(
              TAG, "After the scroll: passed over %d nodes before the focused item at %s.", i, pivotNow);
        }
        return node;
      }
      node = TraversalStrategyUtils.searchFocus(strategy, node, direction, nodeFilter);
    }
    LogUtils.d(TAG, "After the scroll: nothing past the focused item at %s.", pivotNow);
    return null;
  }

  /** The least scroll, in pixels, whose deltas are taken as pixels to place a pivot that is gone. */
  private static final int MIN_PIXEL_SHIFT = 100;

  /**
   * Whether a node at {@code target} would take a swipe back rather than on from the pivot, now at
   * {@code pivot}, where new items come {@code below} it or above: it lies wholly before the pivot,
   * or, going down, holds the pivot on screen, as a card holds its buttons.
   */
  @VisibleForTesting
  static boolean goesBackFromPivot(Rect target, Rect pivot, boolean below) {
    return goesBackFromPivot(target, pivot, below, /* rtl= */ false);
  }

  /**
   * As {@link #goesBackFromPivot(Rect, Rect, boolean)}; also, going down, a node beside the pivot
   * on its row before it in reading order, such as an Add Friend button left of Remove, goes back.
   */
  @VisibleForTesting
  static boolean goesBackFromPivot(Rect target, Rect pivot, boolean below, boolean rtl) {
    if (target.isEmpty() || pivot.isEmpty()) {
      return false;
    }
    if (below) {
      boolean sameRow = target.top < pivot.bottom && target.bottom > pivot.top;
      boolean beforeInRow = rtl ? target.left >= pivot.right : target.right <= pivot.left;
      return target.bottom <= pivot.top || holdsPivot(target, pivot) || (sameRow && beforeInRow);
    }
    return target.top >= pivot.bottom;
  }

  /** Whether a node at {@code target} holds a pivot at {@code pivot} on screen and is larger. */
  @VisibleForTesting
  static boolean holdsPivot(Rect target, Rect pivot) {
    return !target.isEmpty() && !pivot.isEmpty() && target.contains(pivot) && !target.equals(pivot);
  }

  /** While the pivot's item leaves room past it, the list's items are read at most this often. */
  private static final long LOOK_AGAIN_MS = 16;

  /**
   * Returns whether the pivot's item, with {@code itemBounds} or off screen if null, leaves room
   * in a list with {@code list} bounds where the next item comes, {@code below} it or above.
   */
  @VisibleForTesting
  static boolean leavesRoomPast(@Nullable Rect itemBounds, Rect list, boolean below) {
    if (itemBounds == null || itemBounds.isEmpty()) {
      return true;
    }
    return below
        ? itemBounds.bottom < list.bottom - ROOM_PX
        : itemBounds.top > list.top + ROOM_PX;
  }

  private static final int ROOM_PX = 4;

  /**
   * Returns {@code nearest}, the item past the pivot's, when the next stop is its first part: it
   * meets the pivot's item, both are about as wide as the list (one column), no other item past
   * the pivot's overlaps its band, the pivot's item wasn't cut off by the edge at the scroll's start
   * and holds nothing else that takes focus now. Otherwise null, and the whole list is searched.
   */
  /**
   * Returns whether neither {@code itemBounds} nor {@code nearestBounds} shares its vertical row
   * band with another visible sibling in {@code visibleChildBounds}, meaning the list behaves as a
   * single column even when individual chat bubbles or cards are narrower than 90% of the list.
   */
  @VisibleForTesting
  static boolean isSingleColumnBand(
      @Nullable Rect itemBounds, Rect nearestBounds, List<Rect> visibleChildBounds) {
    if (itemBounds == null || itemBounds.isEmpty() || nearestBounds.isEmpty()) {
      return false;
    }
    for (int i = 0; i < visibleChildBounds.size(); i++) {
      Rect sibling = visibleChildBounds.get(i);
      if (sibling.isEmpty() || sibling.equals(nearestBounds) || sibling.equals(itemBounds)) {
        continue;
      }
      if (overlapsVertically(sibling, itemBounds) || overlapsVertically(sibling, nearestBounds)) {
        return false;
      }
    }
    return true;
  }

  private static boolean overlapsVertically(Rect a, Rect b) {
    return Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top) > ROOM_PX;
  }

  private @Nullable AccessibilityNodeInfoCompat fastPathItem(
      ScrollTrack track,
      @Nullable Rect itemBounds,
      AccessibilityNodeInfoCompat nearest,
      Rect nearestBounds,
      int pastItems,
      boolean singleColumn,
      long deadline) {
    boolean fullWidth =
        itemBounds != null
            && itemBounds.width() * 10 >= track.listBounds.width() * 9
            && nearestBounds.width() * 10 >= track.listBounds.width() * 9;
    boolean stillCutAtEdge =
        itemBounds == null
            || (track.itemsComeBelow
                ? itemBounds.bottom >= track.listBounds.bottom - 1
                : itemBounds.top <= track.listBounds.top + 1);
    if (itemBounds == null || SystemClock.uptimeMillis() >= deadline
        || (track.itemCutAtStart && stillCutAtEdge)
        || track.pivotItem == null
        || (!fullWidth && !singleColumn)
        || !meetsItem(nearestBounds, itemBounds, track.itemsComeBelow, track.listBounds.height())) {
      return null;
    }
    // Several items past the pivot's at once: the list may show a thin row between them.
    if (pastItems > 1 && nearestBounds.height() <= meetSlack(track.listBounds.height())) {
      return null;
    }
    AccessibilityNodeInfoCompat item = AccessibilityNodeInfoCompat.obtain(track.pivotItem);
    if (BuildVersionUtils.isAtLeastT()) {
      service.clearCachedSubtree(item.unwrap());
    }
    if (!item.refresh()
        || !sameLabel(item, track.pivotItem)
        || hasPartsTakingFocus(item, AccessibilityNodeInfoCompat.obtain(track.callback.pivot), deadline)) {
      return null;
    }
    return nearest;
  }

  /** How far apart two neighbouring items of a list {@code listHeight} tall can be. */
  private static int meetSlack(int listHeight) {
    return Math.max(16, listHeight / 20);
  }

  /**
   * Whether an item at {@code bounds} starts where the pivot's item at {@code itemBounds} ends, going
   * {@code below} it or above, within a twentieth of a list {@code listHeight} tall, so no item lies
   * between them.
   */
  @VisibleForTesting
  static boolean meetsItem(Rect bounds, Rect itemBounds, boolean below, int listHeight) {
    int slack = meetSlack(listHeight);
    int gap = below ? bounds.top - itemBounds.bottom : itemBounds.top - bounds.bottom;
    return gap >= -1 && gap <= slack;
  }

  /**
   * Returns whether an item with {@code bounds} lies past the pivot's item, with {@code itemBounds}
   * or off screen if null, where new items come {@code below} it or above.
   */
  @VisibleForTesting
  static boolean isPastItem(Rect bounds, @Nullable Rect itemBounds, boolean below) {
    if (bounds.isEmpty()) {
      return false;
    }
    if (itemBounds == null) {
      return true;
    }
    return below ? bounds.top >= itemBounds.bottom - 1 : bounds.bottom <= itemBounds.top + 1;
  }

  // Once the list that showed the focused item has stopped, a focused item still cut off by the
  // list's edge is scrolled fully into view.
  private static final long SHOW_CHECK_MS = 30;
  private static final long SHOW_QUIET_MS = 150;
  private static final long SHOW_MAX_WAIT_MS = 1000;

  private void showWhenListStops(
      AccessibilityNodeInfoCompat list,
      AccessibilityNodeInfoCompat focused,
      int serial,
      ScrollTrack track,
      int startDeltaSum) {
    if (serial != navigationSerial) {
      return;
    }
    EventId eventId = track.eventId;
    long now = SystemClock.uptimeMillis();
    boolean stopped = now - lastScrollEventUptime >= SHOW_QUIET_MS;
    if (!stopped && now - lastAutoScrollUptime < SHOW_MAX_WAIT_MS) {
      earlyScrollCheckHandler.postDelayed(
          () -> showWhenListStops(list, focused, serial, track, startDeltaSum), SHOW_CHECK_MS);
      return;
    }
    if (stopped) {
      // The next item was focused before the scroll ended; its page is measured now, so that
      // scrolling ahead knows it.
      learnPage(
          list,
          Math.abs(scrollDeltaSumY - startDeltaSum),
          track.quietAtStart,
          scrollActionCount != track.actionCountAtStart);
    }
    AccessibilityNodeInfoCompat focus =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (focus == null || !focus.equals(focused) || !focus.refresh() || !list.refresh()) {
      return;
    }
    Rect focusBounds = new Rect();
    focus.getBoundsInScreen(focusBounds);
    Rect listBounds = new Rect();
    list.getBoundsInScreen(listBounds);
    if (isCutOff(focusBounds, listBounds)) {
      LogUtils.d(TAG, "Showing the rest of the item that was focused while the list scrolled.");
      ensureOnScreenInternal(list, focus, eventId);
    }
  }

  /** Whether an item with {@code item} bounds is cut off by an edge of a list with {@code list}. */
  @VisibleForTesting
  static boolean isCutOff(Rect item, Rect list) {
    if (item.isEmpty() || list.isEmpty() || item.height() >= list.height()) {
      return false;
    }
    return item.top <= list.top || item.bottom >= list.bottom;
  }

  /**
   * Returns a copy of the node to follow while {@code list} scrolls from {@code pivot}: the pivot
   * if it doesn't fill the list, otherwise a small part of its item, or null if there is none.
   * {@code topLeavesFirst} says that the content moves up, so that a part near the top leaves the
   * screen first.
   */
  private @Nullable AccessibilityNodeInfoCompat trackerFor(
      AccessibilityNodeInfoCompat pivot, AccessibilityNodeInfoCompat list, boolean topLeavesFirst) {
    Rect listBounds = new Rect();
    list.getBoundsInScreen(listBounds);
    Rect pivotBounds = new Rect();
    pivot.getBoundsInScreen(pivotBounds);
    if (listBounds.isEmpty()) {
      return null;
    }
    if (!pivotBounds.isEmpty() && !fillsList(pivotBounds, list)) {
      LogUtils.d(TAG, "Following the focused item at %s while the list scrolls.", pivotBounds);
      return AccessibilityNodeInfoCompat.obtain(pivot);
    }
    // The pivot's own parts first, then those of the list item holding it.
    AccessibilityNodeInfoCompat item = pivot;
    AccessibilityNodeInfoCompat parent = pivot.getParent();
    for (int depth = 0; parent != null && !parent.equals(list) && depth < MAX_ITEM_DEPTH; depth++) {
      item = parent;
      parent = parent.getParent();
    }
    List<AccessibilityNodeInfoCompat> nodes = new ArrayList<>();
    List<Rect> bounds = new ArrayList<>();
    long deadline = SystemClock.uptimeMillis() + MAX_TRACKER_SEARCH_MS;
    collectParts(pivot, nodes, bounds, deadline);
    if (nodes.isEmpty() && !item.equals(pivot)) {
      collectParts(item, nodes, bounds, deadline);
    }
    int index = pickTracker(listBounds, bounds, topLeavesFirst);
    if (index < 0) {
      LogUtils.d(TAG, "No part of the focused item to follow while the list scrolls.");
      return null;
    }
    LogUtils.d(
        TAG, "Following a part of the focused item at %s while the list scrolls.", bounds.get(index));
    return AccessibilityNodeInfoCompat.obtain(nodes.get(index));
  }

  /** Adds the descendants of {@code root} and their bounds, within the node and time limits. */
  private static void collectParts(
      AccessibilityNodeInfoCompat root,
      List<AccessibilityNodeInfoCompat> nodes,
      List<Rect> bounds,
      long deadline) {
    ArrayDeque<AccessibilityNodeInfoCompat> queue = new ArrayDeque<>();
    queue.add(root);
    int read = 0;
    while (!queue.isEmpty()) {
      AccessibilityNodeInfoCompat node = queue.poll();
      int children = node.getChildCount();
      for (int i = 0; i < children; i++) {
        if (++read > MAX_TRACKER_NODES || SystemClock.uptimeMillis() > deadline) {
          return;
        }
        AccessibilityNodeInfoCompat child = node.getChild(i);
        if (child == null) {
          continue;
        }
        Rect rect = new Rect();
        child.getBoundsInScreen(rect);
        nodes.add(child);
        bounds.add(rect);
        queue.add(child);
      }
    }
  }

  /**
   * Returns the index in {@code parts} of the node to follow while a list with {@code list}
   * bounds scrolls, or -1 if none will do: the part on screen at most half as tall as the list that
   * is nearest its top when {@code topLeavesFirst}, otherwise nearest its bottom.
   */
  @VisibleForTesting
  static int pickTracker(Rect list, List<Rect> parts, boolean topLeavesFirst) {
    int best = -1;
    for (int i = 0; i < parts.size(); i++) {
      Rect part = parts.get(i);
      if (part.isEmpty()
          || !Rect.intersects(part, list)
          || part.height() * 2 > list.height()) {
        continue;
      }
      if (best < 0) {
        best = i;
        continue;
      }
      Rect chosen = parts.get(best);
      if (topLeavesFirst ? part.top < chosen.top : part.bottom > chosen.bottom) {
        best = i;
      }
    }
    return best;
  }

  /**
   * Returns whether a list counts as slowed down after a step of {@code step} pixels that followed
   * one of {@code previousStep}, once it has {@code moved} at all.
   */
  @VisibleForTesting
  static boolean trackerSlowed(int step, int previousStep, boolean moved) {
    return moved && (step < TRACK_STOP_PX || 2L * step < previousStep);
  }

  /**
   * Reads the followed node again, and continues the navigation once the list has slowed down.
   * Reads one node per check and searches nothing meanwhile.
   */
  private boolean confirmedTerminalScroll(ScrollTrack track) {
    NativeScrollPosition position = nativeScrollPosition;
    if (position == null || position.time() < lastAutoScrollUptime
        || position.y() != (track.itemsComeBelow ? position.maxY() : 0)) {
      return false;
    }
    AccessibilityNodeInfoCompat list = track.scrollable;
    if (!list.unwrap().equals(position.source()) || !list.refresh()) return false;
    AccessibilityActionCompat forward = AccessibilityActionCompat.ACTION_SCROLL_FORWARD;
    AccessibilityActionCompat backward = AccessibilityActionCompat.ACTION_SCROLL_BACKWARD;
    AccessibilityActionCompat up = AccessibilityActionCompat.ACTION_SCROLL_UP;
    AccessibilityActionCompat down = AccessibilityActionCompat.ACTION_SCROLL_DOWN;
    return track.itemsComeBelow
        ? !AccessibilityNodeInfoUtils.supportsAnyAction(list, forward, down)
            && AccessibilityNodeInfoUtils.supportsAnyAction(list, backward, up)
        : !AccessibilityNodeInfoUtils.supportsAnyAction(list, backward, up)
            && AccessibilityNodeInfoUtils.supportsAnyAction(list, forward, down);
  }

  private record NativeScrollFinish(int startY, Rect viewport, Rect pivotBounds, int childCount) {}

  @SuppressWarnings("deprecation")
  private static @Nullable NativeScrollFinish nativeScrollFinish(
      AccessibilityNodeInfoCompat list, AccessibilityNodeInfoCompat pivot, boolean towardBottom) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        || !TextUtils.equals(list.getClassName(), "android.widget.ScrollView")
        || TextUtils.equals(list.getPackageName(), "com.android.systemui")
        || !OffscreenContent.keepsAllContent(list)
        || !TextUtils.equals(pivot.getClassName(), "android.widget.TextView")
        || pivot.isClickable() || !list.equals(pivot.getParent())) {
      return null;
    }
    Rect drawing = new Rect();
    list.getBoundsInParent(drawing);
    NativeScrollPosition position = nativeScrollPosition;
    if (position == null || !list.unwrap().equals(position.source())
        || drawing.left != 0 || drawing.top != position.y()) {
      return null;
    }
    int delta = (towardBottom ? position.maxY() : 0) - position.y();
    if (delta == 0 || Math.abs(delta) > drawing.height() / 4) return null;
    Rect viewport = new Rect();
    Rect shown = new Rect();
    Rect size = new Rect();
    list.getBoundsInWindow(viewport);
    pivot.getBoundsInWindow(shown);
    pivot.getBoundsInParent(size);
    Rect after = new Rect(shown);
    after.offset(0, -delta);
    if (viewport.height() != drawing.height()
        || shown.width() != size.width() || shown.height() != size.height()
        || (towardBottom ? shown.bottom != viewport.bottom : shown.top != viewport.top)
        || !viewport.contains(shown) || !viewport.contains(after)) {
      return null;
    }
    return new NativeScrollFinish(position.y(), viewport, shown, list.getChildCount());
  }

  @SuppressWarnings("deprecation")
  private void finishShortNativeScroll(
      AccessibilityNodeInfoCompat list, AccessibilityNodeInfoCompat pivot,
      NativeScrollFinish finish, int action, EventId eventId) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        || SystemClock.uptimeMillis() - lastAutoScrollUptime >= 50
        || !pivot.refresh() || !pivot.isVisibleToUser()) {
      return;
    }
    Rect bounds = new Rect();
    pivot.getBoundsInWindow(bounds);
    if (!bounds.equals(finish.pivotBounds()) || !list.refresh()
        || list.getChildCount() != finish.childCount()) {
      return;
    }
    list.getBoundsInWindow(bounds);
    if (!bounds.equals(finish.viewport())) return;
    list.getBoundsInParent(bounds);
    if (bounds.top == finish.startY() && bounds.left == 0
        && SystemClock.uptimeMillis() - lastAutoScrollUptime < 50) {
      pipeline.returnFeedback(eventId, Feedback.nodeAction(list, action));
    }
  }

  private void scheduleTrackScroll(ScrollTrack track, long delayMs) {
    waitingForItems = track.watchItems ? track : null;
    final Runnable tick = () -> {
      track.wakePosted = false;
      trackScroll(track);
    };
    activeScrollWakeup =
        () -> {
          if (scrollCallback != track.callback) {
            activeScrollWakeup = null;
            return;
          }
          if (track.wakePosted) return;
          track.wakePosted = true;
          earlyScrollCheckHandler.removeCallbacks(tick);
          earlyScrollCheckHandler.post(tick);
        };
    earlyScrollCheckHandler.postDelayed(tick, delayMs);
  }

  /**
   * Whether {@link #trackScroll} should poll the list's children for the next item on screen.
   */
  @VisibleForTesting
  static boolean shouldPollItemsWhileScrolling(
      @ListState int state, boolean pivotFillsList, int events) {
    return state == LIST_MOVING && !(pivotFillsList && events == 0);
  }

  static boolean movingListSearchDue(long elapsed, long last, boolean changed) {
    return last < 0 || elapsed - last >= (changed ? LOOK_AGAIN_MS : 3 * LOOK_AGAIN_MS);
  }

  static boolean pollDue(long now, long last, int events, int previousEvents) {
    if (last < 0 || (previousEvents == 0 && events > 0)) return true;
    return now - last >= (events != previousEvents ? POLL_FRAME_MS : LOOK_AGAIN_MS);
  }

  private void trackScroll(ScrollTrack track) {
    if (waitingForItems == track) waitingForItems = null;
    if (scrollCallback != track.callback) {
      return;
    }
    activeScrollWakeup = null;
    long uptime = SystemClock.uptimeMillis();
    long elapsed = uptime - lastAutoScrollUptime;
    if (track.firstRead) {
      track.firstRead = false;
      long elapsedSinceAction = uptime - Math.min(uptime, scrollActionReturnedUptime);
      if (elapsedSinceAction <= JUMP_GONE_MS && track.node != null
          && (!track.node.refresh() || !track.node.isVisibleToUser())) {
        listSettled = true;
        lastScrollWasJump = true;
        trackedCallback = null;
        track.scrollable.refresh();
        readListAgain(track.scrollable);
        onAutoScrolled(track.scrollable, track.eventId, 0, 1);
        return;
      }
    }
    if (track.watchItems) {
      int events = scrollEventCount - scrollStartEventCount;
      @ListState
      int state =
          watchedListState(
              elapsed,
              events,
              uptime - lastScrollEventUptime,
              scrollOfOneEventList,
              track.pivotFillsList || track.itemCutAtStart);
      // A pivot taller than the list shows no next item until the list stops; its scroll events
      // show it slowing down sooner than the quiet time after them.
      if (state == LIST_MOVING
          && track.pivotFillsList
          && events > 0
          && (!listStillMoving() || elapsed >= MAX_FILLS_LIST_SETTLE_MS)) {
        state = LIST_STOPPED;
      }
      if (state == LIST_MOVING && confirmedTerminalScroll(track)) {
        state = LIST_STOPPED;
      }
      if (state == LIST_MOVING) {
        if (shouldPollItemsWhileScrolling(state, track.pivotFillsList, events)
            && pollDue(uptime, track.lastItemPoll, events, track.polledEvents)) {
          track.lastItemPoll = uptime;
          track.polledEvents = events;
          if (focusNextItemIfShown(track, elapsed)) return;
        }
        scheduleTrackScroll(track, POLL_FRAME_MS);
        return;
      }
      trackedCallback = null;
      if (state == LIST_NOT_SCROLLED) {
        boolean silentScroll = false;
        if (track.node != null) {
          AccessibilityNodeInfoCompat pivotNow = AccessibilityNodeInfoCompat.obtain(track.node);
          boolean visible = pivotNow.refresh() && pivotNow.isVisibleToUser();
          Rect nowBounds = new Rect();
          if (visible) {
            pivotNow.getBoundsInScreen(nowBounds);
          }
          silentScroll = pivotMovedOrVanished(track.last, nowBounds, visible);
        }
        if (!silentScroll) {
          if (!moveOnFromUnscrolledListEnd(track.callback, track.scrollable, elapsed)) {
            LogUtils.d(TAG, "The list sent no scroll event in %d ms; waiting for it.", elapsed);
          }
          return;
        }
        LogUtils.d(
            TAG,
            "List scrolled silently after %d ms (pivot moved or vanished without scroll event); searching now.",
            elapsed);
      }
      int deltaY = scrollDeltaSumY - scrollStartDeltaSumY;
      Performance.getInstance().onNavigationDetail(track.eventId, "scroll_events", events);
      Performance.getInstance().onNavigationDetail(track.eventId, "scroll_delta_y", deltaY);
      if (observedRange != null) {
        Performance.getInstance().onNavigationDetail(track.eventId, "scroll_first", observedRange.first());
        Performance.getInstance().onNavigationDetail(track.eventId, "scroll_last", observedRange.last());
      }
      scheduleLearnPageWhenQuiet(
          track.scrollable,
          scrollStartDeltaSumY,
          track.quietAtStart,
          track.actionCountAtStart,
          lastAutoScrollUptime);
      learnOneEventList(track.scrollable, events, uptime - lastScrollEventUptime, deltaY);
      LogUtils.d(
          TAG,
          "List stopped %d ms after the scroll: %d scroll events, deltaY=%d; searching now.",
          elapsed,
          events,
          deltaY);
      listSettled = true;
      Performance.getInstance().onNavigationStage(track.eventId, "SCROLL_SEARCH");
      track.scrollable.refresh();
      readListAgain(track.scrollable);
      onAutoScrolled(track.scrollable, track.eventId, 0, deltaY != 0 ? deltaY : 1);
      return;
    }
    long interval = TRACK_CHECK_MS;
    if (track.trackingNode == null) {
      // Nothing to follow: the list's scroll events tell when it slows down.
      if (listStillMoving()) {
        scheduleTrackScroll(track, interval);
        return;
      }
      trackedCallback = null;
      searchWhenFilledListSlows(track.callback, track.scrollable, track.eventId);
      return;
    }
    // Steps are measured TRACK_CHECK_MS apart, also while items are watched every frame.
    if (elapsed - track.lastNodeCheck < TRACK_CHECK_MS - FRAME_MS / 2) {
      scheduleTrackScroll(track, Math.max(1, TRACK_CHECK_MS - (elapsed - track.lastNodeCheck)));
      return;
    }
    track.lastNodeCheck = elapsed;
    Rect now = new Rect();
    if (!track.trackingNode.refresh() || isEmpty(now, track.trackingNode)) {
      int events = scrollEventCount - scrollStartEventCount;
      if (events == 0 && elapsed < TRACK_MAX_MS) {
        AccessibilityNodeInfoCompat anchor = findVisibleAnchorChild(track.scrollable);
        if (anchor != null) {
          track.trackingNode = anchor;
          anchor.getBoundsInScreen(track.last);
          track.moved = true;
          track.previousStep = Math.max(track.previousStep, 1);
          scheduleTrackScroll(track, interval);
          return;
        }
      }
      if (events == 0 && track.moved) {
        listSettled = true;
        trackedCallback = null;
        track.scrollable.refresh();
        readListAgain(track.scrollable);
        onAutoScrolled(track.scrollable, track.eventId, track.totalShiftX, track.totalShift);
        return;
      }
      LogUtils.d(TAG, "The followed node is gone after %d ms; following scroll events.", elapsed);
      trackedCallback = null;
      searchWhenFilledListSlows(track.callback, track.scrollable, track.eventId);
      return;
    }
    int shiftY = edgeShift(track.last.top, now.top, track.last.bottom, now.bottom);
    int shiftX = edgeShift(track.last.left, now.left, track.last.right, now.right);
    int shift;
    if (Math.abs(shiftX) > Math.abs(shiftY)) {
      track.horizontal = true;
      shift = shiftX;
      track.totalShiftX += shiftX;
    } else {
      shift = shiftY;
      track.totalShift += shiftY;
    }
    int step = Math.abs(shift);
    track.steps.append(' ').append(step);
    // A node cut off by the list's edge stops moving there while the list goes on, so its steps
    // only count while it is inside the list.
    boolean clipped =
        track.horizontal
            ? (touchesHorizontalEdge(now, track.listBounds)
                || touchesHorizontalEdge(track.last, track.listBounds))
            : (touchesEdge(now, track.listBounds) || touchesEdge(track.last, track.listBounds));
    boolean slowed = !clipped && trackerSlowed(step, track.previousStep, track.moved);
    track.moved |= step > 0;
    track.last.set(now);
    if (!track.moved) {
      if (elapsed >= NO_MOVE_WAIT_MS) {
        LogUtils.d(TAG, "The followed node didn't move in %d ms; following scroll events.", elapsed);
        trackedCallback = null;
        searchWhenFilledListSlows(track.callback, track.scrollable, track.eventId);
        return;
      }
    } else if (clipped && listStillMoving() && elapsed < TRACK_MAX_MS) {
      // The scroll events decide while the node is cut off.
    } else if (slowed || clipped || elapsed >= TRACK_MAX_MS) {
      LogUtils.d(
          TAG,
          "List %s after %d ms; steps%s; searching now.",
          slowed ? "slowed down" : clipped ? "slowed down by its scroll events" : "still moving",
          elapsed,
          track.steps);
      listSettled = true;
      trackedCallback = null;
      track.scrollable.refresh();
      readListAgain(track.scrollable);
      onAutoScrolled(track.scrollable, track.eventId, track.totalShiftX, track.totalShift);
      return;
    }
    track.previousStep = step;
    scheduleTrackScroll(track, interval);
  }


  /**
   * Whether {@code bounds} end at an edge of {@code list}, as when the list cuts them off. Bounds
   * past the edge are a part that the app reports where it is, off screen.
   */
  @VisibleForTesting
  static boolean touchesEdge(Rect bounds, Rect list) {
    return Math.abs(bounds.top - list.top) <= 1 || Math.abs(bounds.bottom - list.bottom) <= 1;
  }

  @VisibleForTesting
  static boolean touchesHorizontalEdge(Rect bounds, Rect list) {
    return Math.abs(bounds.left - list.left) <= 1 || Math.abs(bounds.right - list.right) <= 1;
  }

  @VisibleForTesting
  static int primaryAxisShift(Rect before, Rect after) {
    int shiftY = edgeShift(before.top, after.top, before.bottom, after.bottom);
    int shiftX = edgeShift(before.left, after.left, before.right, after.right);
    return Math.abs(shiftX) > Math.abs(shiftY) ? shiftX : shiftY;
  }

  @Nullable
  private static AccessibilityNodeInfoCompat findVisibleAnchorChild(
      @Nullable AccessibilityNodeInfoCompat scrollable) {
    if (scrollable == null || !scrollable.refresh()) {
      return null;
    }
    int count = Math.min(scrollable.getChildCount(), 8);
    Rect bounds = new Rect();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfoCompat child = scrollable.getChild(i);
      if (child != null && child.isVisibleToUser()) {
        child.getBoundsInScreen(bounds);
        if (!bounds.isEmpty() && bounds.right > bounds.left && bounds.bottom > bounds.top) {
          return child;
        }
      }
    }
    return null;
  }

  @IntDef({LIST_MOVING, LIST_STOPPED, LIST_NOT_SCROLLED})
  @Retention(RetentionPolicy.SOURCE)
  @interface ListState {}

  static final int LIST_MOVING = 0;
  static final int LIST_STOPPED = 1;
  static final int LIST_NOT_SCROLLED = 2;

  // While the next item is watched for, a list counts as stopped once it has sent no scroll event
  // for LIST_STOPPED_MS, or WATCH_MAX_MS after the scroll.
  private static final long LIST_STOPPED_MS = 32;
  private static final long WATCH_MAX_MS = 170;

  /**
   * Returns whether a list scrolled {@code elapsed} ms ago, which has sent {@code events} scroll
   * events since, the last {@code sinceLastEvent} ms ago, still moves, has stopped, or sent none.
   */
  @VisibleForTesting
  static @ListState int watchedListState(long elapsed, int events, long sinceLastEvent) {
    return watchedListState(elapsed, events, sinceLastEvent, /* oneEventList= */ false);
  }

  /**
   * As {@link #watchedListState(long, int, long)}, for a list that scrolls a page in one scroll
   * event when {@code oneEventList}: such a list has stopped a frame after its first event.
   */
  @VisibleForTesting
  static @ListState int watchedListState(
      long elapsed, int events, long sinceLastEvent, boolean oneEventList) {
    return watchedListState(
        elapsed, events, sinceLastEvent, oneEventList, /* pivotFillsList= */ false);
  }

  /**
   * As {@link #watchedListState(long, int, long, boolean)}, waiting longer for the first scroll
   * event when {@code pivotFillsList} is true so tall items (such as long chat messages) do not
   * prematurely give up before a slow app emits its first scroll event.
   */
  @VisibleForTesting
  static @ListState int watchedListState(
      long elapsed,
      int events,
      long sinceLastEvent,
      boolean oneEventList,
      boolean pivotFillsList) {
    if (events <= 0) {
      long noMoveWaitMs = pivotFillsList ? FILLS_LIST_NO_MOVE_WAIT_MS : NO_MOVE_WAIT_MS;
      return elapsed >= noMoveWaitMs ? LIST_NOT_SCROLLED : LIST_MOVING;
    }
    if (sinceLastEvent >= LIST_STOPPED_MS
        || elapsed >= WATCH_MAX_MS
        || (oneEventList && sinceLastEvent >= FRAME_MS)) {
      return LIST_STOPPED;
    }
    return LIST_MOVING;
  }

  // Lists such as Compose lazy lists jump a whole page at once and send one scroll event for it.
  // Once ONE_EVENT_SCROLLS page scrolls in a row of a list have each sent one event and then none
  // for LIST_STOPPED_MS, the list counts as stopped a frame after the first event of its later
  // scrolls, rather than after LIST_STOPPED_MS. Paging through an item taller than the list then
  // takes about a frame per page. An animated list sends its first scroll event at once and the
  // next one 100 ms later, but a scroll that ends within a frame, as near the end of the list, sends
  // one: hence more than one such scroll in a row. A scroll that sends more than one event, also
  // after one counted as stopped early, takes the list off.

  // MAX_ONE_EVENT_LISTS is declared with the scroll-ahead state above; it also bounds
  // this cache.
  private static final int ONE_EVENT_SCROLLS = 2;

  /** Page scrolls in a row that sent one scroll event, of the lists measured last. Main thread. */
  private static final LinkedHashMap<AccessibilityNodeInfoCompat, Integer> oneEventLists =
      new LinkedHashMap<>(MAX_ONE_EVENT_LISTS, 0.75f, /* accessOrder= */ true) {
        @Override
        protected boolean removeEldestEntry(
            Map.Entry<AccessibilityNodeInfoCompat, Integer> eldest) {
          return size() > MAX_ONE_EVENT_LISTS;
        }
      };

  /** Whether {@code list} is known to scroll a page in one scroll event. */
  static boolean isOneEventList(AccessibilityNodeInfoCompat list) {
    Integer scrolls = oneEventLists.get(list);
    return scrolls != null && scrolls >= ONE_EVENT_SCROLLS;
  }

  /**
   * Records whether {@code list}, whose page scroll has sent {@code events} scroll events, the last
   * {@code sinceLastEvent} ms ago, scrolled a page in one event.
   */
  static void learnOneEventList(AccessibilityNodeInfoCompat list, int events, long sinceLastEvent) {
    learnOneEventList(list, events, sinceLastEvent, /* deltaY= */ 0);
  }

  /**
   * As {@link #learnOneEventList(AccessibilityNodeInfoCompat, int, long)}. {@code deltaY}, the
   * page's sum of scroll deltas, doesn't tell: a delta of -1 is Android's mark for none.
   */
  static void learnOneEventList(
      AccessibilityNodeInfoCompat list, int events, long sinceLastEvent, int deltaY) {
    @Nullable Boolean oneEvent = oneEventScroll(events, sinceLastEvent);
    if (oneEvent == null) {
      return;
    }
    boolean known = isOneEventList(list);
    Integer scrolls = oneEventLists.get(list);
    oneEventLists.put(list, nextOneEventScrolls(scrolls == null ? 0 : scrolls, oneEvent));
    if (known != isOneEventList(list)) {
      LogUtils.d(
          TAG,
          known
              ? "The list sends several scroll events for a page."
              : "The list scrolls a page in one scroll event; later scrolls wait a frame.");
    }
  }

  /**
   * Returns the count of page scrolls in a row that sent one scroll event, after a scroll that did
   * if {@code oneEvent}, given {@code scrolls} before it.
   */
  @VisibleForTesting
  static int nextOneEventScrolls(int scrolls, boolean oneEvent) {
    return oneEvent ? Math.min(scrolls + 1, ONE_EVENT_SCROLLS) : 0;
  }

  /**
   * Takes the list of the last auto scroll off the lists known to scroll in one event if that
   * scroll, counted as stopped after its first event, has sent more than one.
   */
  private void checkOneEventScroll() {
    AccessibilityNodeInfoCompat list = oneEventScrollList;
    if (!scrollOfOneEventList || list == null) {
      return;
    }
    int events = scrollEventCount - scrollStartEventCount;
    if (events > 1) {
      oneEventScrollList = null;
      learnOneEventList(list, events, /* sinceLastEvent= */ 0);
    }
  }

  /**
   * Returns whether a page scroll that has sent {@code events} scroll events, the last {@code
   * sinceLastEvent} ms ago, was a scroll in one event, or null if that can't be told.
   */
  @VisibleForTesting
  static @Nullable Boolean oneEventScroll(int events, long sinceLastEvent) {
    if (events > 1) {
      return false;
    }
    if (events == 1 && sinceLastEvent >= LIST_STOPPED_MS) {
      return true;
    }
    return null;
  }

  /**
   * Returns whether {@code node} scrolls left and right: a pager, a horizontal scroll view, a node
   * with left or right scroll or page actions, or a collection of one row.
   */
  @VisibleForTesting
  static boolean scrollsSideways(AccessibilityNodeInfoCompat node) {
    int role = Role.getRole(node);
    if (role == Role.ROLE_PAGER || role == Role.ROLE_HORIZONTAL_SCROLL_VIEW) {
      return true;
    }
    if (AccessibilityNodeInfoUtils.supportsAction(node, ACTION_SCROLL_LEFT.getId())
        || AccessibilityNodeInfoUtils.supportsAction(node, ACTION_SCROLL_RIGHT.getId())
        || AccessibilityNodeInfoUtils.supportsAction(
            node, AccessibilityActionCompat.ACTION_PAGE_LEFT.getId())
        || AccessibilityNodeInfoUtils.supportsAction(
            node, AccessibilityActionCompat.ACTION_PAGE_RIGHT.getId())) {
      return true;
    }
    CollectionInfoCompat collection = node.getCollectionInfo();
    return collection != null && collection.getRowCount() == 1 && collection.getColumnCount() != 1;
  }

  /**
   * Ends the swipe's scroll as failed, so that focus moves on past the list, when {@code
   * scrollable} has sent no scroll event in {@code elapsed} ms since the scroll and the focused item
   * is still its last row in the swipe's direction, shown whole. Some lists, such as a RecyclerView
   * stacked from its end, offer a scroll forward there, accept it, don't move and send no scroll
   * event, and the swipe then waited for the scroll's timeout. The scroll is still made, as some
   * apps load more items when their list is scrolled at its end; a list that has added rows since
   * keeps the usual wait. Returns whether it ended the scroll.
   */
  private boolean moveOnFromUnscrolledListEnd(
      AutoScrollCallback callback, AccessibilityNodeInfoCompat scrollable, long elapsed) {
    if (scrollCallback != callback
        || callback.sourceAction.actionType != NavigationAction.DIRECTIONAL_NAVIGATION) {
      return false;
    }
    AccessibilityNodeInfoCompat list = AccessibilityNodeInfoCompat.obtain(scrollable);
    AccessibilityNodeInfoCompat pivot = AccessibilityNodeInfoCompat.obtain(callback.pivot);
    if (!list.refresh() || !pivot.refresh()) {
      return false;
    }
    if (!endsListWhole(list, pivot, callback.sourceAction.searchDirection)) {
      // Lists without row numbers, such as Compose lists or Facebook's, can't tell their last row.
      // Give a busy app longer to start the scroll, then move on if nothing moved.
      // Timed from when the app answered the action, which a busy app takes long to do.
      long now = SystemClock.uptimeMillis();
      long start = Math.min(scrollActionReturnedUptime, now);
      long wait = Math.max(MIN_UNSCROLLED_CHECK_MS, start + UNSCROLLED_LIST_MS - now);
      earlyScrollCheckHandler.postDelayed(
          () -> moveOnIfListStillUnscrolled(callback, scrollable), wait);
      return false;
    }
    LogUtils.d(
        TAG,
        "The list sent no scroll event in %d ms and the focused item is its last row, fully"
            + " shown; moving on.",
        elapsed);
    int direction = callback.sourceAction.searchDirection;
    boolean forwardEnd =
        TraversalStrategyUtils.getLogicalDirection(direction, WindowUtils.isScreenLayoutRTL(service))
                == SEARCH_FOCUS_FORWARD
            || direction == SEARCH_FOCUS_DOWN;
    unmovingEndLists.put(list, unmovingEndBits(list) | endBit(forwardEnd));
    trackedCallback = null;
    onAutoScrollFailed(scrollable);
    return true;
  }

  /**
   * Lists that accepted a scroll from their last row shown whole without moving, with {@link
   * #endBit} of the ends where they did. Main thread.
   */
  private static final LinkedHashMap<AccessibilityNodeInfoCompat, Integer> unmovingEndLists =
      new LinkedHashMap<>(8, 0.75f, /* accessOrder= */ true) {
        @Override
        protected boolean removeEldestEntry(
            Map.Entry<AccessibilityNodeInfoCompat, Integer> eldest) {
          return size() > 8;
        }
      };

  private static int endBit(boolean forward) {
    return forward ? 1 : 2;
  }

  private static int unmovingEndBits(AccessibilityNodeInfoCompat list) {
    Integer bits = unmovingEndLists.get(list);
    return bits == null ? 0 : bits;
  }

  /** How long after a scroll a list without row numbers counts as not scrolled by it. */
  private static final long UNSCROLLED_LIST_MS = 450;

  /** The least wait before that check, so that the scroll's first frame has come. */
  private static final long MIN_UNSCROLLED_CHECK_MS = 150;

  /**
   * Ends the scroll of {@code callback} as failed when {@code scrollable} has still sent no scroll
   * event and the pivot is where it was when the scroll started, without filling the list.
   */
  private void moveOnIfListStillUnscrolled(
      AutoScrollCallback callback, AccessibilityNodeInfoCompat scrollable) {
    if (scrollCallback != callback || scrollEventCount != scrollStartEventCount) {
      return;
    }
    AccessibilityNodeInfoCompat pivot = AccessibilityNodeInfoCompat.obtain(callback.pivot);
    AccessibilityNodeInfoCompat list = AccessibilityNodeInfoCompat.obtain(scrollable);
    if (!pivot.refresh() || !list.refresh() || !AccessibilityNodeInfoUtils.isVisible(pivot)) {
      return;
    }
    Rect now = new Rect();
    pivot.getBoundsInScreen(now);
    if (!now.equals(pivotBoundsAtScrollStart) || fillsList(now, list)) {
      return;
    }
    LogUtils.d(
        TAG,
        "The list sent no scroll event in %d ms and the focused item didn't move; moving on.",
        SystemClock.uptimeMillis() - lastAutoScrollUptime);
    trackedCallback = null;
    onAutoScrollFailed(scrollable);
  }

  /**
   * Whether the list item holding {@code pivot} is the last row of the one-column {@code list} in
   * {@code direction} and is shown whole inside the list, so that a scroll that way didn't show
   * anything new.
   */
  @SuppressWarnings("deprecation") // getBoundsInParent is the only unclipped size a node reports.
  private boolean endsListWhole(
      AccessibilityNodeInfoCompat list,
      AccessibilityNodeInfoCompat pivot,
      @SearchDirection int direction) {
    boolean forward;
    if (direction == SEARCH_FOCUS_FORWARD || direction == SEARCH_FOCUS_DOWN) {
      forward = true;
    } else if (direction == SEARCH_FOCUS_BACKWARD || direction == SEARCH_FOCUS_UP) {
      forward = false;
    } else {
      return false;
    }
    ListRow from = rowOf(pivot);
    CollectionInfoCompat collection = list.getCollectionInfo();
    if (from == null || !list.equals(from.list()) || collection == null) {
      return false;
    }
    Boolean upward = indexesRunUpward(list);
    if (upward == null) {
      return false;
    }
    if (!isPastLastRow(rowAfterMove(from, forward, upward), collection.getRowCount())) {
      return false;
    }
    AccessibilityNodeInfoCompat item = pivot;
    AccessibilityNodeInfoCompat parent = pivot.getParent();
    for (int depth = 0; parent != null && !parent.equals(list); depth++) {
      if (depth >= MAX_ITEM_DEPTH) {
        return false;
      }
      item = parent;
      parent = parent.getParent();
    }
    if (parent == null || !item.isVisibleToUser()) {
      return false;
    }
    Rect size = new Rect();
    item.getBoundsInParent(size);
    Rect shown = new Rect();
    item.getBoundsInScreen(shown);
    Rect listBounds = new Rect();
    list.getBoundsInScreen(listBounds);
    return isShownWhole(size, shown, listBounds);
  }

  /** Whether {@code row}, the row a move goes to, is outside a collection of {@code rowCount}. */
  @VisibleForTesting
  static boolean isPastLastRow(int row, int rowCount) {
    return rowCount > 0 && (row < 0 || row >= rowCount);
  }

  /**
   * Whether an item of unclipped {@code size}, shown at {@code shown}, is shown whole inside a
   * list at {@code list}.
   */
  @VisibleForTesting
  static boolean isShownWhole(Rect size, Rect shown, Rect list) {
    return !shown.isEmpty()
        && shown.height() >= size.height()
        && shown.top >= list.top
        && shown.bottom <= list.bottom;
  }

  /**
   * Returns whether the indexes of {@code list} run up the screen, or null if that isn't known. A
   * list showing one item can't show it, so the last list that did is remembered.
   */
  private @Nullable Boolean indexesRunUpward(AccessibilityNodeInfoCompat list) {
    if (!BuildVersionUtils.isAtLeastP()) {
      return null;
    }
    Boolean onScreen = indexesRunUpwardIfKnown(list);
    if (onScreen != null) {
      listWithKnownOrder = list;
      listWithKnownOrderRunsUpward = onScreen;
      return onScreen;
    }
    return list.equals(listWithKnownOrder) ? listWithKnownOrderRunsUpward : null;
  }

  private static @Nullable Boolean indexesRunUpwardIfKnown(AccessibilityNodeInfoCompat scrollable) {
    CollectionInfoCompat collection = scrollable.getCollectionInfo();
    if (collection == null || collection.getRowCount() <= 1) {
      return null;
    }
    int lastIndex = -1;
    int lastTop = 0;
    Rect bounds = new Rect();
    for (int i = 0; i < scrollable.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = scrollable.getChild(i);
      CollectionItemInfoCompat item = child == null ? null : child.getCollectionItemInfo();
      if (item == null) {
        continue;
      }
      child.getBoundsInScreen(bounds);
      if (lastIndex >= 0 && item.getRowIndex() != lastIndex && bounds.top != lastTop) {
        return (item.getRowIndex() > lastIndex) != (bounds.top > lastTop);
      }
      lastIndex = item.getRowIndex();
      lastTop = bounds.top;
    }
    return null;
  }

  record ListRow(AccessibilityNodeInfoCompat list, int row, int span) {}

  /**
   * Returns the row of the one-column list item that is {@code node} or holds it within {@link
   * #MAX_ITEM_DEPTH} layers, or null if it isn't in such a list.
   */
  @VisibleForTesting
  static @Nullable ListRow rowOf(@Nullable AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat item = node;
    for (int depth = 0; item != null && depth <= MAX_ITEM_DEPTH; depth++) {
      CollectionItemInfoCompat info = item.getCollectionItemInfo();
      if (info != null) {
        AccessibilityNodeInfoCompat list = item.getParent();
        CollectionInfoCompat collection = (list == null) ? null : list.getCollectionInfo();
        if (collection == null || collection.getColumnCount() != 1 || info.getRowIndex() < 0) {
          return null;
        }
        return new ListRow(list, info.getRowIndex(), Math.max(1, info.getRowSpan()));
      }
      item = item.getParent();
    }
    return null;
  }

  /**
   * Returns the row that a move {@code forward}, or back, goes to from {@code from}, in a list
   * whose indexes run up the screen if {@code indexesRunUpward}.
   */
  @VisibleForTesting
  static int rowAfterMove(ListRow from, boolean forward, boolean indexesRunUpward) {
    return (forward == indexesRunUpward) ? from.row() - 1 : from.row() + from.span();
  }

  /** Returns the child of {@code list} on screen that is its item at {@code row}, if any. */
  @VisibleForTesting
  static @Nullable AccessibilityNodeInfoCompat itemAtRow(
      AccessibilityNodeInfoCompat list, int row) {
    int count = Math.min(list.getChildCount(), MAX_LIST_CHILDREN_CHECKED);
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfoCompat child = list.getChild(i);
      if (child == null || !child.isVisibleToUser()) {
        continue;
      }
      CollectionItemInfoCompat info = child.getCollectionItemInfo();
      if (info != null && info.getRowIndex() == row) {
        return child;
      }
    }
    return null;
  }

  /**
   * Returns whether {@code found}, a row of {@code list} or null if the found node is in none, lies
   * past {@code nextRow}, the row after {@code fromRow} going the swipe's way.
   */
  @VisibleForTesting
  static boolean liesPastRow(
      @Nullable ListRow found, AccessibilityNodeInfoCompat list, int fromRow, int nextRow) {
    if (found == null || !list.equals(found.list())) {
      return false;
    }
    return (nextRow > fromRow) ? found.row() > nextRow : found.row() < nextRow;
  }

  /**
   * Returns the node to focus in {@code item}, as a swipe in the logical {@code direction} would
   * reach it: going forward, the item or its first part that takes focus; going back, its last
   * part that takes focus, or the item. Null if nothing in it does.
   */
  @VisibleForTesting
  static @Nullable AccessibilityNodeInfoCompat focusIn(
      AccessibilityNodeInfoCompat item,
      TraversalStrategy strategy,
      @SearchDirection int direction,
      Filter<AccessibilityNodeInfoCompat> filter) {
    AccessibilityNodeInfoCompat target =
        TraversalStrategyUtils.findFirstFocusInNodeTree(strategy, item, direction, filter);
    if (target == null
        || !(target.equals(item) || AccessibilityNodeInfoUtils.hasAncestor(target, item))
        || !AccessibilityNodeInfoUtils.isVisible(target)) {
      return null;
    }
    return target;
  }

  /**
   * Returns the node to focus after a swipe's scroll of {@code list}: {@code found}, or, in a
   * one-column list, the row after the one the swipe started from, when that row is on screen and
   * {@code found} lies past it or is null. A search from a starting item whose view the list has
   * reused for a later row, or from the first item on screen after a scroll that went too far, would
   * otherwise skip the rows in between, and finding nothing would scroll another page.
   */
  private @Nullable AccessibilityNodeInfoCompat keepRowOrder(
      AccessibilityNodeInfoCompat list,
      @Nullable AccessibilityNodeInfoCompat found,
      @SearchDirection int searchDirection,
      String when) {
    ListRow from = swipePivotRow;
    if (from == null || !from.list().equals(list)) {
      return found;
    }
    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            searchDirection, WindowUtils.isScreenLayoutRTL(service));
    if (logicalDirection != SEARCH_FOCUS_FORWARD && logicalDirection != SEARCH_FOCUS_BACKWARD) {
      return found;
    }
    // Only a node more than a row away, or none, is checked further.
    ListRow foundRow = (found == null) ? null : rowOf(found);
    if (found != null
        && (foundRow == null || Math.abs(foundRow.row() - from.row()) <= from.span())) {
      return found;
    }
    Boolean upward = indexesRunUpward(list);
    if (upward == null) {
      return found;
    }
    int nextRow = rowAfterMove(from, logicalDirection == SEARCH_FOCUS_FORWARD, upward);
    if (found != null && !liesPastRow(foundRow, list, from.row(), nextRow)) {
      return found;
    }
    AccessibilityNodeInfoCompat item = itemAtRow(list, nextRow);
    AccessibilityNodeInfoCompat target = null;
    if (item != null) {
      TraversalStrategy strategy =
          buildBoundedLogicalStrategy(list, logicalDirection, ORDER_BUILD_FOREGROUND_BUDGET_MS);
      target =
          focusIn(
              item,
              strategy,
              logicalDirection,
              composeNodeFilter(
                  NavigationTarget.TARGET_DEFAULT, strategy.getSpeakingNodesCache()));
    }
    if (target == null) {
      if (found != null) {
        LogUtils.i(
            TAG,
            "%s: row %d after row %d; row %d is not on screen or takes no focus.",
            when,
            foundRow.row(),
            from.row(),
            nextRow);
      }
      return found;
    }
    LogUtils.i(
        TAG,
        "%s: focusing row %d after row %d in place of %s.",
        when,
        nextRow,
        from.row(),
        found == null ? "another scroll" : "row " + foundRow.row());
    return target;
  }

  /** Describes the list row of {@code node} for the log. */
  private static String rowDescription(@Nullable AccessibilityNodeInfoCompat node) {
    ListRow row = rowOf(node);
    return (row == null) ? "a node in no list row" : "row " + row.row();
  }

  /**
   * Returns whether a descendant of {@code item} other than {@code pivot}, on screen or not, can
   * take focus on its own, or whether there are too many nodes to tell.
   */
  @VisibleForTesting
  static boolean hasPartsTakingFocus(
      AccessibilityNodeInfoCompat item, AccessibilityNodeInfoCompat pivot) {
    return hasPartsTakingFocus(item, pivot, SystemClock.uptimeMillis() + MAX_ITEM_CHECK_MS);
  }

  private static boolean hasPartsTakingFocus(
      AccessibilityNodeInfoCompat item, AccessibilityNodeInfoCompat pivot, long deadline) {
    ArrayDeque<AccessibilityNodeInfoCompat> queue = new ArrayDeque<>();
    queue.add(item);
    int read = 0;
    while (!queue.isEmpty()) {
      AccessibilityNodeInfoCompat node = queue.poll();
      if (node != item
          && !node.equals(pivot)
          && takesFocusWhenVisible(node)) {
        return true;
      }
      int children = node.getChildCount();
      for (int i = 0; i < children; i++) {
        if (++read > MAX_ITEM_NODES_CHECKED || SystemClock.uptimeMillis() > deadline) {
          return true;
        }
        AccessibilityNodeInfoCompat child = node.getChild(i);
        if (child != null) {
          queue.add(child);
        }
      }
    }
    return false;
  }

  /** Puts the bounds of {@code node} in {@code bounds} and returns whether they are empty. */
  private static boolean isEmpty(Rect bounds, AccessibilityNodeInfoCompat node) {
    node.getBoundsInScreen(bounds);
    return bounds.isEmpty();
  }

  /**
   * Continues the navigation once the list scrolled for {@code callback}, whose focused item fills
   * it, has slowed down, rather than when its scroll events stop. If the list has sent no scroll
   * event by then, leaves it to the scroll event or its timeout.
   */
  private void searchWhenFilledListSlows(
      AutoScrollCallback callback, AccessibilityNodeInfoCompat scrollable, EventId eventId) {
    if (scrollCallback != callback) {
      return;
    }
    if (listStillMoving()) {
      earlyScrollCheckHandler.postDelayed(
          () -> searchWhenFilledListSlows(callback, scrollable, eventId), MOVING_CHECK_MS);
      return;
    }
    int events = scrollEventCount - scrollStartEventCount;
    if (events == 0) {
      if (!moveOnFromUnscrolledListEnd(
          callback, scrollable, SystemClock.uptimeMillis() - lastAutoScrollUptime)) {
        LogUtils.d(TAG, "The list sent no scroll event; waiting for it.");
      }
      return;
    }
    learnOneEventList(scrollable, events, SystemClock.uptimeMillis() - lastScrollEventUptime);
    logListSlowed();
    int deltaY = scrollDeltaSumY - scrollStartDeltaSumY;
    scrollable.refresh();
    readListAgain(scrollable);
    onAutoScrolled(scrollable, eventId, /* scrollDeltaX= */ 0, deltaY != 0 ? deltaY : 1);
  }

  private void logListSlowed() {
    LogUtils.d(
        TAG,
        "List slowed down %d ms after the scroll: %d scroll events, last steps %d and %d.",
        SystemClock.uptimeMillis() - lastAutoScrollUptime,
        scrollEventCount - scrollStartEventCount,
        previousScrollStep,
        lastScrollStep);
  }

  /** Returns whether the list of the last auto scroll still moves at speed. */
  private boolean listStillMoving() {
    return !listSettled
        && listStillMoving(
            SystemClock.uptimeMillis(),
            lastAutoScrollUptime,
            scrollEventCount - scrollStartEventCount,
            lastScrollEventUptime,
            lastScrollStep,
            previousScrollStep,
            scrollOfOneEventList);
  }

  /**
   * Returns whether a list scrolled at {@code scrollStart} counts as still moving at speed at
   * {@code now}, after {@code events} scroll events since the scroll, the last at {@code
   * lastEvent}, which moved {@code lastStep} pixels after a step of {@code previousStep}.
   */
  @VisibleForTesting
  static boolean listStillMoving(
      long now, long scrollStart, int events, long lastEvent, int lastStep, int previousStep) {
    return listStillMoving(
        now, scrollStart, events, lastEvent, lastStep, previousStep, /* oneEventList= */ false);
  }

  /**
   * As {@link #listStillMoving(long, long, int, long, int, int)}, for a list that scrolls a page
   * in one scroll event when {@code oneEventList}: such a list has stopped a frame after its first
   * event.
   */
  @VisibleForTesting
  static boolean listStillMoving(
      long now,
      long scrollStart,
      int events,
      long lastEvent,
      int lastStep,
      int previousStep,
      boolean oneEventList) {
    long sinceStart = now - scrollStart;
    if (oneEventList && events > 0 && now - lastEvent >= FRAME_MS) {
      return false;
    }
    if (sinceStart >= MAX_MOVING_WAIT_MS) {
      return false;
    }
    if (events <= 0) {
      return sinceStart < NO_MOVE_WAIT_MS;
    }
    if (now - lastEvent >= STOPPED_MS) {
      return false;
    }
    // Slowing down: the list is nearly where it stops.
    return events < 2 || 2L * lastStep >= previousStep;
  }

  static @Nullable AccessibilityNodeInfoCompat searchFocusRecoveringMissingPivot(
      TraversalStrategy strategy,
      AccessibilityNodeInfoCompat scrolledNode,
      AccessibilityNodeInfoCompat pivot,
      @SearchDirection int direction,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      boolean rtl,
      List<AccessibilityNodeInfoCompat> items) {
    // An unread child can be the adjacent item. The existing scroll watcher will try again.
    if (strategy instanceof OrderedTraversalStrategy ordered && ordered.missesChildren()) {
      LogUtils.d(TAG, "Early scroll order missed children; waiting for a complete order.");
      return null;
    }
    Set<AccessibilityNodeInfoCompat> emptyItems = new HashSet<>();
    if (scrolledNode.getCollectionInfo() == null
        && AccessibilityNodeInfoUtils.supportsAction(
            scrolledNode, AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.getId())) {
      Filter<AccessibilityNodeInfoCompat> focusable = nodeFilter;
      nodeFilter =
          Filter.node(
              node -> {
                if (focusable.accept(node)) {
                  return true;
                }
                // An indexed item may appear before the icon inside it is attached.
                if (node.getChildCount() == 0 && items.contains(node)) {
                  emptyItems.add(node);
                  return true;
                }
                return false;
              });
    }
    AccessibilityNodeInfoCompat next;
    if (!pivot.refresh() || !AccessibilityNodeInfoUtils.isVisible(pivot)) {
      LogUtils.d(TAG, "While scrolling: the pivot is gone; searching from the list's edge.");
      next = findFocusAfterInvalidPivot(strategy, scrolledNode, direction, nodeFilter, pivot);
    } else if (isMissingFromListOrder(strategy, scrolledNode, pivot)) {
      LogUtils.d(TAG, "While scrolling: the pivot is missing from the order; searching near it.");
      AccessibilityNodeInfoCompat nearest =
          findNodeNearPivotPlace((OrderedTraversalStrategy) strategy, pivot, direction, rtl);
      next =
          (nearest != null)
              ? TraversalStrategyUtils.searchFocus(strategy, nearest, direction, nodeFilter)
              : findFocusAfterInvalidPivot(strategy, scrolledNode, direction, nodeFilter, pivot);
    } else {
      next = TraversalStrategyUtils.searchFocus(strategy, pivot, direction, nodeFilter);
    }
    if (emptyItems.contains(next)) {
      LogUtils.d(
          TAG, "Adjacent indexed item %d is empty; waiting for its content.", next.hashCode());
      return null;
    }
    return next;
  }

  /**
   * Returns whether {@code pivot}, a node inside {@code scrolledNode}, is missing from {@code
   * strategy}, the order of {@code scrolledNode}. Web content is left out of that order on
   * purpose, so a pivot in it doesn't count.
   */
  private static boolean isMissingFromListOrder(
      TraversalStrategy strategy,
      AccessibilityNodeInfoCompat scrolledNode,
      AccessibilityNodeInfoCompat pivot) {
    return strategy instanceof OrderedTraversalStrategy orderedStrategy
        && !orderedStrategy.containsNode(pivot)
        && !WebInterfaceUtils.supportsWebActions(pivot)
        && AccessibilityNodeInfoUtils.hasAncestor(pivot, scrolledNode);
  }

  /**
   * Finds the node in {@code strategy}'s own tree nearest {@code pivot}'s current on-screen
   * position, for when {@code pivot} -- though still valid and visible -- isn't a key in that
   * tree (e.g. a RecyclerView recycled its view during a multi-step auto-scroll, so the
   * freshly-built local tree never included it). The caller always does a further search from
   * the direction edge of whatever is returned, so this returns the node whose position is
   * nearest {@code pivot}'s on the near side: for a forward search, the last node not yet past
   * {@code pivot}'s own bottom edge; for a backward search, the first node at or past {@code
   * pivot}'s own top edge. Returns {@code null} when {@code pivot} was itself at the relevant
   * edge of what this tree currently has (e.g. the auto-scroll revealed exactly the top/bottom
   * of the content) -- there is nothing on the near side to anchor a further search from, so the
   * caller resolves that case directly instead, the same way an already-invalid pivot is.
   */
  @VisibleForTesting
  static @Nullable AccessibilityNodeInfoCompat findNodeNearPivotPlace(
      OrderedTraversalStrategy strategy,
      AccessibilityNodeInfoCompat pivot,
      @SearchDirection int direction,
      boolean rtl) {
    Rect pivotBounds = new Rect();
    pivot.getBoundsInScreen(pivotBounds);
    // dumpTree() is in traversal order, so an ancestor of where the pivot sits -- starting with
    // dumpTree()'s first entry, the strategy's own root (here, scrolledNode) -- always comes
    // before it, and its bounds span its entire subtree, so they always contain the pivot's.
    // Such a node is never a real anchor: in the backward direction especially, it would be the
    // very first node whose bounds reach the pivot's place, even though its own children above
    // that place -- real candidates -- haven't been considered yet. Skip any node whose bounds
    // contain the pivot's, not just the root.
    List<AccessibilityNodeInfoCompat> nodes = strategy.dumpTree();
    Rect bounds = new Rect();
    if (direction == TraversalStrategy.SEARCH_FOCUS_FORWARD) {
      AccessibilityNodeInfoCompat above = null;
      for (AccessibilityNodeInfoCompat node : nodes) {
        node.getBoundsInScreen(bounds);
        // A node at the pivot's very place is the pivot drawn again as a new node: search on
        // from it, not from the node before it, which would find it and focus the same item.
        if (bounds.equals(pivotBounds) && !AccessibilityNodeInfoUtils.hasAncestor(pivot, node)) {
          return node;
        }
        if (bounds.contains(pivotBounds)) {
          continue;
        }
        // A node sharing the pivot's row/band (e.g. a grid cell or a carousel item) can match
        // on top/bottom alone regardless of which side of the pivot it's actually on. Tell them
        // apart by reading-order position within the row instead -- but only for an actual
        // row-mate beside the pivot; a node in the pivot's own column just happens to overlap it
        // vertically (e.g. mid-scroll), and falls through to the ordinary top/bottom check below.
        if (isRowMateOfPivot(bounds, pivotBounds)) {
          if (isBeforePivotInRow(bounds, pivotBounds, rtl)) {
            above = node;
            continue;
          }
          return above;
        }
        if (bounds.top >= pivotBounds.bottom) {
          return above;
        }
        above = node;
      }
      return above;
    } else {
      for (AccessibilityNodeInfoCompat node : nodes) {
        node.getBoundsInScreen(bounds);
        if (bounds.equals(pivotBounds) && !AccessibilityNodeInfoUtils.hasAncestor(pivot, node)) {
          return node;
        }
        if (bounds.contains(pivotBounds)) {
          continue;
        }
        if (isRowMateOfPivot(bounds, pivotBounds)) {
          if (isBeforePivotInRow(bounds, pivotBounds, rtl)) {
            continue;
          }
          return node;
        }
        if (bounds.bottom > pivotBounds.top) {
          return node;
        }
      }
      return null;
    }
  }

  /**
   * Returns whether {@code bounds} shares {@code pivotBounds}'s row/band (vertical overlap)
   * while sitting beside it rather than above/below it (no horizontal overlap) -- the shape of a
   * grid cell or carousel item next to the pivot, as opposed to an ordinary single-column sibling
   * that happens to vertically overlap the pivot's place (e.g. mid-scroll).
   */
  private static boolean isRowMateOfPivot(Rect bounds, Rect pivotBounds) {
    boolean verticalOverlap = bounds.top < pivotBounds.bottom && bounds.bottom > pivotBounds.top;
    boolean horizontalOverlap = bounds.left < pivotBounds.right && bounds.right > pivotBounds.left;
    return verticalOverlap && !horizontalOverlap;
  }

  /**
   * Returns whether {@code bounds} sits before {@code pivotBounds} in reading order within a
   * shared row, going right-to-left when {@code rtl}.
   */
  private static boolean isBeforePivotInRow(Rect bounds, Rect pivotBounds, boolean rtl) {
    return rtl ? bounds.left >= pivotBounds.right : bounds.right <= pivotBounds.left;
  }

  /** Finds the first valid target after the previous focus node was recycled during scrolling. */
  @VisibleForTesting
  static @Nullable AccessibilityNodeInfoCompat findFocusAfterInvalidPivot(
      TraversalStrategy traversalStrategy,
      AccessibilityNodeInfoCompat scrolledNode,
      @SearchDirection int searchDirection,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      @Nullable AccessibilityNodeInfoCompat previousPivot) {
    // A removed child can still claim to be visible in the cached order. Do not focus it again.
    // Going forward must also not return to its parent, which precedes it in reading order.
    if (previousPivot != null
        && !previousPivot.equals(scrolledNode)
        && !WebInterfaceUtils.supportsWebActions(scrolledNode)) {
      Set<AccessibilityNodeInfoCompat> excluded = new HashSet<>();
      excluded.add(previousPivot);
      if (searchDirection == SEARCH_FOCUS_FORWARD) {
        AccessibilityNodeInfoCompat parent = previousPivot.getParent();
        for (int depth = 0;
            parent != null && !parent.equals(scrolledNode) && depth < MAX_ITEM_DEPTH;
            depth++) {
          excluded.add(parent);
          parent = parent.getParent();
        }
      }
      nodeFilter = nodeFilter.and(Filter.node(node -> !excluded.contains(node)));
      if (searchDirection == SEARCH_FOCUS_BACKWARD) {
        // A row precedes its children in reading order. Moving backward from a removed row
        // must not choose one of its cached children, which would move forward instead.
        nodeFilter =
            nodeFilter.and(
                Filter.node(
                    node -> {
                      AccessibilityNodeInfoCompat parent = node.getParent();
                      for (int depth = 0; parent != null && depth < MAX_ITEM_DEPTH; depth++) {
                        if (parent.equals(previousPivot)) {
                          return false;
                        }
                        if (parent.equals(scrolledNode)) {
                          break;
                        }
                        parent = parent.getParent();
                      }
                      return true;
                    }));
      }
    }
    return TraversalStrategyUtils.findFirstFocusInNodeTree(
        traversalStrategy, scrolledNode, searchDirection, nodeFilter);
  }

  @VisibleForTesting
  static int edgeShift(int startBefore, int startAfter, int endBefore, int endAfter) {
    int shift = startBefore - startAfter;
    return shift != 0 ? shift : endBefore - endAfter;
  }

  private void readListAgain(AccessibilityNodeInfoCompat scrollable) {
    if (!BuildVersionUtils.isAtLeastT()) {
      return;
    }
    service.clearCachedSubtree(scrollable.unwrap());
    WindowNodePrefetcher.prefetch(scrollable, service.getPackageName());
  }

  /**
   * Delivers an {@link AutoScrollSuccessChecker} with given navigation action and scroll action if
   * necessary.
   *
   * <p>To simplify the logic, we do it for phone only. For non-default granularity, it might need
   * multiple auto-scrolls to find the target, so we don't create the checker for it.
   */
  @VisibleForTesting
  @Nullable AutoScrollSuccessChecker createAutoScrollCheckerIfNeeded(
      AccessibilityNodeInfoCompat scrollableNode,
      NavigationAction navigationAction,
      int scrollAction) {
    if (FormFactorUtils.isAndroidWear() || FormFactorUtils.isAndroidTv()) {
      return null;
    }

    if (navigationAction.targetType != NavigationTarget.TARGET_DEFAULT) {
      return null;
    }
    if (getSuccessAutoScrollPercentageThreshold(service) == 0f || !BuildVersionUtils.isAtLeastP()) {
      return null;
    }

    if (scrollAction != AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD
        && scrollAction != AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD) {
      return null;
    }
    final Rect nodeBounds = new Rect();
    scrollableNode.getBoundsInScreen(nodeBounds);
    return new AutoScrollSuccessCheckerImpl(
        scrollAction,
        nodeBounds,
        getSuccessAutoScrollPercentageThreshold(service),
        AutoScrollSuccessCheckerImpl.indexesRunUpward(scrollableNode));
  }

  private boolean performScrollActionInternal(
      @UserAction int userAction,
      @NonNull AccessibilityNodeInfoCompat scrollableNode,
      @NonNull AccessibilityNodeInfoCompat pivotNode,
      int scrollAction,
      NavigationAction sourceAction,
      EventId eventId) {
    return performScrollActionInternal(
        userAction,
        scrollableNode,
        pivotNode,
        scrollAction,
        sourceAction,
        ScrollTimeout.SCROLL_TIMEOUT_SHORT,
        /* autoScrollSuccessChecker= */ null,
        eventId);
  }

  private boolean performScrollActionInternal(
      @UserAction int userAction,
      @NonNull AccessibilityNodeInfoCompat scrollableNode,
      @NonNull AccessibilityNodeInfoCompat pivotNode,
      int scrollAction,
      NavigationAction sourceAction,
      ScrollTimeout scrollTimeout,
      @Nullable AutoScrollSuccessChecker autoScrollSuccessChecker,
      EventId eventId) {
    if (userAction == ScrollActionRecord.ACTION_AUTO_SCROLL
        && blocksAutomaticPageTurn(service, scrollableNode)) {
      return false;
    }
    long autoScrollUptimeBefore = lastAutoScrollUptime;
    if ((sourceAction.actionType == NavigationAction.SCROLL_BACKWARD
            || sourceAction.actionType == NavigationAction.SCROLL_FORWARD)
        && !AccessibilityNodeInfoUtils.hasAncestor(pivotNode, scrollableNode)) {
      // Don't update a11y focus in callback if pivot is not a descendant of scrollable node.
      scrollCallback = null;
    } else {
      scrollCallback = new AutoScrollCallback(this, sourceAction, pivotNode);
    }
    boolean scrolled =
        pipeline.returnFeedback(
            eventId,
            Feedback.scroll(
                scrollableNode,
                userAction,
                scrollAction,
                ScrollActionRecord.FOCUS,
                scrollTimeout,
                sourceAction.autoScrollAttempt,
                autoScrollSuccessChecker));
    scrollActionReturnedUptime = SystemClock.uptimeMillis();
    if (!scrolled) {
      dropFailedScrollCallback(autoScrollUptimeBefore);
    }
    return scrolled;
  }

  /**
   * Forgets the callback of a scroll action that the app refused. No scroll event or timeout
   * comes for it, so it would hold the next swipes back.
   */
  private void dropFailedScrollCallback(long autoScrollUptimeBefore) {
    scrollCallback = null;
    trackedCallback = null;
    lastAutoScrollUptime = autoScrollUptimeBefore;
    scrollWindowId = -1;
  }

  private record IndexedRowMove(
      ScrollableNodeInfo scrollable, int from, int to, int rowCount, Rect viewport,
      CharSequence originalLabel, boolean restoring) {}

  private boolean tryIndexedRowMove(
      ScrollableNodeInfo scrollable,
      AccessibilityNodeInfoCompat pivot,
      NavigationAction action,
      int logicalDirection,
      EventId eventId) {
    AccessibilityNodeInfoCompat list = scrollable.getNode();
    CharSequence role = list.getClassName();
    if (!isMoveToNextOrPreviousItem(action)
        || action.autoScrollAttempt != 0
        || role == null || !role.toString().endsWith("RecyclerView")
        || !VerticalNavigation.scrollsVertically(list)
        || !AccessibilityNodeInfoUtils.supportsAction(
            list, AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.getId())) {
      return false;
    }
    CollectionInfoCompat collection = list.getCollectionInfo();
    ListRow from = rowOf(pivot);
    Boolean upward = indexesRunUpward(list);
    if (collection == null || collection.getRowCount() <= 0
        || from == null || !from.list().equals(list) || from.span() != 1
        || upward == null) {
      return false;
    }
    int to = rowAfterMove(from, logicalDirection == SEARCH_FOCUS_FORWARD, upward);
    AccessibilityNodeInfoCompat row = itemOf(pivot, list);
    if (row == null || isPastLastRow(to, collection.getRowCount())) return false;
    Filter<AccessibilityNodeInfoCompat> filter = composeNodeFilter(NavigationTarget.TARGET_DEFAULT, null);
    if (!pivot.equals(singleIndexedRowTarget(row, filter, new int[] {32}))) return false;
    IndexedRowMove move = new IndexedRowMove(scrollable, from.row(), to, collection.getRowCount(),
        AccessibilityNodeInfoUtils.getNodeBoundsInScreen(list), indexedRowLabel(pivot), false);
    return startIndexedRowMove(move, pivot, action, eventId);
  }

  private boolean startIndexedRowMove(
      IndexedRowMove move, AccessibilityNodeInfoCompat pivot, NavigationAction action, EventId eventId) {
    int row = move.restoring() ? move.from() : move.to();
    if (!performActionScrollToPosition(move.scrollable().getNode(), pivot,
        Pair.create(row, 0), action, eventId)) return false;
    AutoScrollCallback callback = scrollCallback;
    if (callback == null) return false;
    callback.indexedRowMove = move;
    callback.indexedOrigin = eventId;
    scheduleIndexedRowCheck(callback, eventId, 7);
    return true;
  }

  private void scheduleIndexedRowCheck(AutoScrollCallback callback, EventId eventId, int checksLeft) {
    Runnable check = () -> {
      if (callback != scrollCallback || callback.indexedCheck == null) return;
      callback.indexedCheck = null;
      checkIndexedRowMove(callback, eventId, checksLeft);
    };
    callback.indexedCheck = check;
    earlyScrollCheckHandler.postDelayed(check, SETTLE_CHECK_MS);
  }

  static boolean indexedScrollCanWake(
      int listId, int eventId, long started, long occurred, boolean woken) {
    return !woken && listId >= 0 && listId == eventId && occurred >= started && occurred > 0;
  }

  private void wakeIndexedRow(AccessibilityEvent event) {
    AutoScrollCallback pending = scrollCallback;
    if (pending == null || pending.indexedRowMove == null || pending.indexedCheck == null
        || pending.indexedWoken) return;
    AccessibilityNodeInfoCompat list = pending.indexedRowMove.scrollable().getNode();
    if (!indexedScrollCanWake(list.getWindowId(), event.getWindowId(), lastAutoScrollUptime,
        event.getEventTime(), pending.indexedWoken)) return;
    AccessibilityNodeInfoCompat source = AccessibilityEventUtils.sourceCompat(event);
    if (source == null) return;
    try {
      if (!source.equals(list)) return;
      pending.indexedWoken = true;
      Performance.getInstance().onNavigationStage(pending.indexedOrigin, "SCROLL_READY");
      earlyScrollCheckHandler.removeCallbacks(pending.indexedCheck);
      earlyScrollCheckHandler.post(pending.indexedCheck);
    } finally {
      source.recycle();
    }
  }

  private void checkIndexedRowMove(AutoScrollCallback callback, EventId eventId, int checksLeft) {
    if (scrollCallback != callback || callback.indexedRowMove == null) return;
    IndexedRowMove move = callback.indexedRowMove;
    Performance.getInstance().onNavigationStage(eventId, "SCROLL_SEARCH");
    AccessibilityNodeInfoCompat list = move.scrollable().getNode();
    AccessibilityNodeInfoCompat focus = accessibilityFocusMonitor.getAccessibilityFocus(false);
    int row = move.restoring() ? move.from() : move.to();
    ListRow currentRow = rowOf(focus);
    if (focus != null
        && !focus.equals(callback.pivot)
        && !fellToContainer(focus, list, callback.pivot)
        && !canContinueAfterFocusShift(focus, list, callback.pivot, callback.sourceAction)
        && (currentRow == null || !currentRow.list().equals(list) || currentRow.row() != row)) {
      scrollCallback = null;
      resetScrollRecord(eventId);
      return;
    }
    AccessibilityNodeInfoCompat candidate = null;
    if (list.refresh() && list.isVisibleToUser() && list.getCollectionInfo() != null
        && list.getCollectionInfo().getRowCount() == move.rowCount()
        && move.viewport().equals(AccessibilityNodeInfoUtils.getNodeBoundsInScreen(list))) {
      AccessibilityNodeInfoCompat item = itemAtRow(list, row);
      if (item != null && item.refresh() && item.isVisibleToUser()) {
        Rect size = new Rect();
        item.getBoundsInParent(size);
        Rect shown = AccessibilityNodeInfoUtils.getNodeBoundsInScreen(item);
        if (size.height() > move.viewport().height()
            || isShownWhole(size, shown, move.viewport())) {
          candidate = singleIndexedRowTarget(item,
              composeNodeFilter(NavigationTarget.TARGET_DEFAULT, null), new int[] {32});
        } else if (!callback.indexedRevealRequested && checksLeft > 0) {
          callback.indexedRevealRequested = true;
          showOnScreen(item, eventId);
        }
      }
    }
    ListRow candidateRow = rowOf(candidate);
    if (candidateRow != null
        && candidateRow.list().equals(list)
        && candidateRow.row() == row
        && candidateRow.span() == 1) {
      if (move.restoring()) {
        if (TextUtils.equals(move.originalLabel(), indexedRowLabel(candidate))) {
          scrollCallback = null;
          autoScroll(move.scrollable(), candidate, callback.sourceAction, eventId);
          return;
        }
      } else if (setAccessibilityFocusInternal(candidate, callback.sourceAction, eventId)) {
        scrollCallback = null;
        Performance.getInstance().onNavigationStage(eventId, "SCROLL_TARGET");
        scheduleQueuedSwipes(0);
        return;
      }
    }
    if (checksLeft > 0) {
      scheduleIndexedRowCheck(callback, eventId, checksLeft - 1);
      return;
    }
    scrollCallback = null;
    if (!move.restoring() && list.isVisibleToUser()
        && startIndexedRowMove(new IndexedRowMove(move.scrollable(), move.from(), move.to(),
            move.rowCount(), move.viewport(), move.originalLabel(), true),
            callback.pivot, callback.sourceAction, eventId)) return;
    if (currentRow != null && currentRow.list().equals(list) && currentRow.row() == move.from()
        && TextUtils.equals(move.originalLabel(), indexedRowLabel(focus))) {
      autoScroll(move.scrollable(), focus, callback.sourceAction, eventId);
    } else {
      deferredNavigations.clear();
    }
  }

  @VisibleForTesting
  static @Nullable AccessibilityNodeInfoCompat singleIndexedRowTarget(
      AccessibilityNodeInfoCompat node, Filter<AccessibilityNodeInfoCompat> filter, int[] remaining) {
    List<AccessibilityNodeInfoCompat> targets = new ArrayList<>(2);
    return collectIndexedTargets(node, filter, remaining, targets) && targets.size() == 1
        ? targets.get(0) : null;
  }

  private static boolean collectIndexedTargets(
      AccessibilityNodeInfoCompat node, Filter<AccessibilityNodeInfoCompat> filter, int[] remaining,
      List<AccessibilityNodeInfoCompat> targets) {
    if (--remaining[0] < 0 || node.isScrollable() || WebInterfaceUtils.supportsWebActions(node)
        || node.getTraversalBefore() != null || node.getTraversalAfter() != null) return false;
    if (filter.accept(node)) targets.add(node);
    if (targets.size() > 1) return false;
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child == null || !collectIndexedTargets(child, filter, remaining, targets)) return false;
    }
    return true;
  }

  private static CharSequence indexedRowLabel(AccessibilityNodeInfoCompat node) {
    CharSequence label = AccessibilityNodeInfoUtils.getNodeText(node);
    return label == null ? "" : label.toString();
  }

  /** Determines feedback for auto-scroll success after directional-navigation action. */
  public void onAutoScrolled(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      EventId eventId,
      int scrollDeltaX,
      int scrollDeltaY) {
    if (scrollCallback != null && scrollCallback.indexedRowMove != null) {
      return;
    }
    if (scrollCallback != null) {
      AccessibilityNodeInfoCompat currentFocus =
          accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
      final AutoScrollCallback autoScrollCallback = detachScrollCallback();
      boolean pivotRecycledInScrolledList =
          currentFocus != null && !currentFocus.equals(autoScrollCallback.pivot)
              && canContinueAfterFocusShift(currentFocus, scrolledNode, autoScrollCallback.pivot,
                  autoScrollCallback.sourceAction);
      if (currentFocus == null
          || currentFocus.equals(autoScrollCallback.pivot)
          || fellToContainer(currentFocus, scrolledNode, autoScrollCallback.pivot)
          || pivotRecycledInScrolledList
          || (autoScrollCallback.wrapAroundScroll
              && currentFocus.getWindowId() == scrolledNode.getWindowId())) {
        // Prevent changing the focus if it has already been changed, e.g., by another actor.
        // If the pivot itself was recycled by the scrolled list (e.g., Facebook feed cards),
        // continue auto-scroll resolution rather than abandoning focus on the recycled replacement.
        autoScrollCallback.onAutoScrolled(scrolledNode, eventId, scrollDeltaX, scrollDeltaY);
      } else {
        LogUtils.w(TAG, "Skip onAutoScrolled because currentFocus is assigned by another actor.");
      }
    } else {
      resetScrollRecord(eventId);
    }
  }

  /**
   * Whether focus is the scrolled list, or a container holding the pivot: focus fell down to a
   * container after a scroll, and the search should keep going from the pivot's place instead of
   * taking the container as the new start.
   */
  /**
   * Returns whether the focused pivot was recycled by {@code list} during scrolling while Android
   * shifted accessibility focus to another node inside the same list.
   */
  @VisibleForTesting
  static boolean isPivotRecycledInList(
      @Nullable AccessibilityNodeInfoCompat currentFocus,
      AccessibilityNodeInfoCompat list,
      @Nullable AccessibilityNodeInfoCompat pivot) {
    return currentFocus != null
        && pivot != null
        && !currentFocus.equals(pivot)
        && AccessibilityNodeInfoUtils.hasAncestor(currentFocus, list)
        && !pivot.refresh();
  }

  /**
   * Returns whether a watched pivot either disappeared/recycled off screen or changed its screen
   * bounds since the scroll started, proving the list moved even if no scroll event arrived.
   */
  @VisibleForTesting
  static boolean pivotMovedOrVanished(
      Rect startBounds, @Nullable Rect currentBounds, boolean visible) {
    if (!visible) {
      return true;
    }
    return currentBounds != null
        && !currentBounds.isEmpty()
        && !startBounds.isEmpty()
        && !startBounds.equals(currentBounds);
  }

  private boolean canContinueAfterFocusShift(
      AccessibilityNodeInfoCompat focus, AccessibilityNodeInfoCompat list,
      AccessibilityNodeInfoCompat pivot, NavigationAction action) {
    if (!isMoveToNextOrPreviousItem(action)) {
      return isPivotRecycledInList(focus, list, pivot);
    }
    FocusActionRecord latest = actorState == null || actorState.getFocusHistory() == null
        ? null : actorState.getFocusHistory().getLatestFocusActionRecordIncludingPending();
    boolean interrupted = scrollNavigationSerial != navigationSerial
        || LatencyExperiments.inputIsActive(0)
        || (latest != null && latest.getActionTime() >= lastAutoScrollUptime
            && (!latest.getFocusedNode().equals(pivot)
                || latest.getExtraInfo().sourceAction != FocusActionInfo.LOGICAL_NAVIGATION));
    return acceptsScrollFocusShift(focus, list, pivot, interrupted,
        SystemClock.uptimeMillis() - lastAutoScrollUptime);
  }

  @VisibleForTesting
  static boolean acceptsScrollFocusShift(
      AccessibilityNodeInfoCompat focus, AccessibilityNodeInfoCompat list,
      AccessibilityNodeInfoCompat pivot, boolean interrupted, long elapsed) {
    if (interrupted || elapsed < 0 || elapsed >= MAX_DEFER_MS
        || focus.getWindowId() != list.getWindowId() || pivot.getWindowId() != list.getWindowId()
        || focus.isEditable() || WebInterfaceUtils.supportsWebActions(focus)
        || !AccessibilityNodeInfoUtils.hasAncestor(focus, list)) {
      return false;
    }
    if (elapsed <= 500 && !WebInterfaceUtils.supportsWebActions(pivot)
        && AccessibilityNodeInfoUtils.hasAncestor(pivot, list)) {
      return true;
    }
    return !AccessibilityNodeInfoCompat.obtain(pivot).refresh();
  }

  private static boolean fellToContainer(
      AccessibilityNodeInfoCompat focus,
      AccessibilityNodeInfoCompat scrolledNode,
      AccessibilityNodeInfoCompat pivot) {
    if (focus.equals(scrolledNode)) {
      LogUtils.d(TAG, "Focus fell to the scrolled list; going on from the scroll.");
      return true;
    }
    if (AccessibilityNodeInfoUtils.hasAncestor(pivot, focus)
        && AccessibilityNodeInfoUtils.hasAncestor(scrolledNode, focus)) {
      LogUtils.d(TAG, "Focus fell to a container of the list; going on from the scroll.");
      return true;
    }
    return false;
  }

  private AutoScrollCallback detachScrollCallback() {
    AutoScrollCallback previous = scrollCallback;
    scrollCallback = null;
    if (trackedCallback == previous) {
      trackedCallback = null;
      waitingForItems = null;
      activeScrollWakeup = null;
    }
    scheduleQueuedSwipes(0);
    return previous;
  }

  /** Determines feedback for auto-scroll failure after directional-navigation action. */
  public void onAutoScrollFailed(@NonNull AccessibilityNodeInfoCompat scrolledNode) {
    if (scrollCallback != null && scrollCallback.indexedRowMove != null) {
      return;
    }
    if (scrollCallback != null) {
      AutoScrollCallback failed = detachScrollCallback();
      failed.onAutoScrollFailed(scrolledNode);
    } else {
      resetScrollRecord(EVENT_ID_UNTRACKED);
    }
  }

  private void handleViewScrolledForScrollNavigationAction(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      NavigationAction sourceAction,
      EventId eventId) {
    AccessibilityNodeInfoCompat currentFocus =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    boolean hasValidA11yFocus = AccessibilityNodeInfoUtils.isVisible(currentFocus);
    if (hasValidA11yFocus && !AccessibilityNodeInfoUtils.hasAncestor(currentFocus, scrolledNode)) {
      // Do nothing if there is a valid focus outside of the scrolled container.
      return;
    }
    // 1. Visible, inside scrolledNode
    // 2. Invisible, no focus.
    @SearchDirection
    int direction =
        (sourceAction.actionType == NavigationAction.SCROLL_FORWARD)
            ? TraversalStrategy.SEARCH_FOCUS_FORWARD
            : TraversalStrategy.SEARCH_FOCUS_BACKWARD;
    // Fast direct traversal first so page scrolls speak immediately without waiting for a full
    // OrderedTraversalStrategy rebuild over the entire list.
    SimpleTraversalStrategy liveStrategy = new SimpleTraversalStrategy();
    Filter<AccessibilityNodeInfoCompat> liveFilter =
        composeNodeFilter(
            NavigationTarget.TARGET_DEFAULT, liveStrategy.getSpeakingNodesCache());
    AccessibilityNodeInfoCompat nodeToFocus =
        hasValidA11yFocus
            ? TraversalStrategyUtils.searchFocus(liveStrategy, currentFocus, direction, liveFilter)
            : TraversalStrategyUtils.findFirstFocusInNodeTree(
                liveStrategy, scrolledNode, direction, liveFilter);
    if (nodeToFocus != null
        && (!AccessibilityNodeInfoUtils.isVisible(nodeToFocus)
            || !AccessibilityNodeInfoUtils.hasAncestor(nodeToFocus, scrolledNode))) {
      nodeToFocus = null;
    }
    if (nodeToFocus == null) {
      TraversalStrategy traversalStrategy =
          buildBoundedTraversalStrategy(scrolledNode, TraversalStrategy.SEARCH_FOCUS_FORWARD);
      // Use TARGET_DEFAULT regardless of the current granularity.
      Filter<AccessibilityNodeInfoCompat> nodeFilter =
          composeNodeFilter(
              NavigationTarget.TARGET_DEFAULT, traversalStrategy.getSpeakingNodesCache());
      if (hasValidA11yFocus) {
        nodeToFocus =
            TraversalStrategyUtils.searchFocus(
                traversalStrategy, currentFocus, direction, nodeFilter);
      } else {
        nodeToFocus =
            TraversalStrategyUtils.findFirstFocusInNodeTree(
                traversalStrategy, scrolledNode, direction, nodeFilter);
      }
    }
    if (nodeToFocus != null) {
      setAccessibilityFocusInternal(nodeToFocus, sourceAction, eventId);
    }
  }

  private static boolean isRecyclerViewNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    CharSequence className = node.getClassName();
    return className != null && className.toString().endsWith("RecyclerView");
  }

  private TraversalStrategy buildBoundedTraversalStrategy(
      @NonNull AccessibilityNodeInfoCompat scrolledNode, @SearchDirection int direction) {
    long start = SystemClock.uptimeMillis();
    boolean budgetExceeded = false;
    try {
      return TraversalBudget.run(
          start + ORDER_BUILD_BUDGET_MS,
          () -> TraversalStrategyUtils.getTraversalStrategy(scrolledNode, focusFinder, direction));
    } catch (CancellationException exhausted) {
      budgetExceeded = true;
      return new SimpleTraversalStrategy();
    } finally {
      TraversalTreeCache.noteSlowBuild(
          scrolledNode.getWindowId(), SystemClock.uptimeMillis() - start, budgetExceeded);
    }
  }

  /**
   * Called when we receive result event for auto-scroll action with macro granularity target.
   *
   * <p><b>Warning:</b> Do not rely too much logic on {@code focusBeforeScroll}. It is possible in
   * RecyclerView when {@code focusBeforeScroll} goes off screen, and after calling {@link
   * AccessibilityNodeInfoCompat#refresh()}, the node is reused and pointed to another emerging list
   * item. This is how RecyclerView "recycles" views and we cannot get rid of it. If using this
   * field, please refresh and validate the node to ensure it is identical with what it was before
   * scroll action.
   */
  private void handleViewAutoScrolledForDirectionalNavigationWithMacroGranularityTarget(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      NavigationAction sourceAction,
      EventId eventId) {

    NavigationAction navigationAction =
        NavigationAction.Builder.copy(sourceAction)
            .setAutoScrollAttempt(sourceAction.autoScrollAttempt + 1)
            .build();

    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            navigationAction.searchDirection, WindowUtils.isScreenLayoutRTL(service));

    // Try to find the next focusable node based on current focus.
    // For native macro granularity, we try to find the reference node to start the search from.
    // This workaround is required due to REFERTO, else we can use focusBeforeScroll
    // as the start node even for macro granularity.
    // TODO: Remove this workaround after REFERTO is fixed.
    AccessibilityNodeInfoCompat refNode =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (!AccessibilityNodeInfoUtils.isVisible(refNode)) {
      refNode = null;
    }
    // Local TraversalStrategy generated in sub-tree of a refreshed scrolledNode.
    TraversalStrategy localTraversalStrategy =
        buildBoundedTraversalStrategy(scrolledNode, sourceAction.searchDirection);
    if (refNode == null) {
      // Start from the first focusable node of the Scrollable by the traversal strategy direction.
      refNode =
          TraversalStrategyUtils.findFirstFocusInNodeTree(
              localTraversalStrategy,
              scrolledNode,
              sourceAction.searchDirection,
              FILTER_SHOULD_FOCUS.and(
                  new Filter<AccessibilityNodeInfoCompat>() {
                    @Override
                    public boolean accept(AccessibilityNodeInfoCompat node) {
                      return !scrolledNode.equals(node);
                    }
                  }));
    }
    if (refNode == null) {
      LogUtils.w(
          TAG,
          "handleViewAutoScrolledForDirectionalNavigationWithMacroGranularityTarget returns due to"
              + " refNode is null");
      return;
    }
    if (sourceAction.targetType == NavigationTarget.TARGET_HTML_ELEMENT_LIST_ITEM
        && handleViewAutoScrolledForListItem(
            scrolledNode, refNode, navigationAction, logicalDirection, eventId)) {
      return;
    }
    Filter<AccessibilityNodeInfoCompat> nodeFilter =
        composeNodeFilter(sourceAction.targetType, localTraversalStrategy.getSpeakingNodesCache());

    // Only if the refNode does not satisfy the desired macro granularity target type or is
    // default granularity, we look for the next target starting from
    // refNode. Else, just set the focus to refNode.
    AccessibilityNodeInfoCompat nodeToFocus;
    if (nodeFilter.accept(refNode) && !refNode.isAccessibilityFocused()) {
      nodeToFocus = refNode;
    } else if (NavigationTarget.isContainerTarget(sourceAction.targetType)) {
      nodeToFocus = findContainerTarget(refNode, sourceAction);

      if (currentContainer(
              nodeToFocus, NavigationTarget.createContainerFilter(sourceAction.targetType))
          == null) {
        announceNativeElement(logicalDirection, navigationAction.targetType, eventId);
        // The scroll may have moved the focused item off screen. Keep focus in the scrolled view.
        if (nodeToFocus == null) {
          nodeToFocus = refNode;
        }
      }
    } else {
      nodeToFocus =
          TraversalStrategyUtils.searchFocus(
              localTraversalStrategy, refNode, sourceAction.searchDirection, nodeFilter);
      setLastScrolledNodeForNativeMacroGranularity(scrolledNode);
      if (nodeToFocus == null) {
        boolean scrollSuccess = false;
        if (shouldKeepSearch(navigationAction)) {
          scrollSuccess =
              performScrollActionInternal(
                  ScrollActionRecord.ACTION_AUTO_SCROLL,
                  scrolledNode,
                  refNode,
                  TraversalStrategyUtils.convertSearchDirectionToScrollAction(
                      navigationAction.searchDirection),
                  navigationAction,
                  ScrollTimeout.SCROLL_TIMEOUT_LONG,
                  /* autoScrollSuccessChecker= */ null,
                  eventId);
        }

        if (scrollSuccess) {
          // Early return if next scroll action performed.
          return;
        }

        // Fallback to focus on the target outside of scrollable node.
        if (navigationAction.fallbackTarget != null) {
          navigationAction.fallbackTarget.refresh();
          if (FILTER_SHOULD_FOCUS.accept(navigationAction.fallbackTarget)) {
            setAccessibilityFocusInternal(
                navigationAction.fallbackTarget, navigationAction, eventId);
            return;
          }
        }

        nodeToFocus = findInitialFocusAfterScrolled(refNode, sourceAction, localTraversalStrategy);

        announceNativeElement(logicalDirection, navigationAction.targetType, eventId);
      }
    }

    if (nodeToFocus != null) {
      setAccessibilityFocusInternal(nodeToFocus, navigationAction, eventId);
    }
  }

  /**
   * Moves by list item after a scroll made for it, when {@code refNode} is in a list: to the item
   * after or before the focused one, or, when the scroll took the focused item off screen, to the
   * item of {@code refNode}, the first one on screen in the direction of the move. Scrolls again
   * when no item has come on screen yet. Returns false when {@code refNode} isn't in a list.
   */
  private boolean handleViewAutoScrolledForListItem(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      @NonNull AccessibilityNodeInfoCompat refNode,
      NavigationAction navigationAction,
      @SearchDirection int logicalDirection,
      EventId eventId) {
    boolean focused = refNode.isAccessibilityFocused();
    // Without focus, the first node on screen can be in a list inside an item, such as a row of
    // pictures in a post, so the scrolled list is the one to move in.
    @Nullable
    AccessibilityNodeInfoCompat list =
        !focused
                && ListItemNavigation.isList(scrolledNode)
                && AccessibilityNodeInfoUtils.hasAncestor(refNode, scrolledNode)
            ? scrolledNode
            : ListItemNavigation.listOf(refNode);
    if (list == null) {
      return false;
    }
    @Nullable
    AccessibilityNodeInfoCompat nodeToFocus =
        focused
            ? ListItemNavigation.target(
                refNode, list, /* forward= */ logicalDirection == SEARCH_FOCUS_FORWARD)
            : ListItemNavigation.itemTarget(refNode, list);
    if (nodeToFocus != null) {
      setAccessibilityFocusInternal(nodeToFocus, navigationAction, eventId);
      return true;
    }
    // An item taller than the list can need more than one scroll before the next one shows.
    if (shouldKeepSearch(navigationAction)
        && performScrollActionInternal(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            scrolledNode,
            refNode,
            TraversalStrategyUtils.convertSearchDirectionToScrollAction(
                navigationAction.searchDirection),
            navigationAction,
            ScrollTimeout.SCROLL_TIMEOUT_LONG,
            /* autoScrollSuccessChecker= */ null,
            eventId)) {
      return true;
    }
    // The end of the list: the list item found after it before scrolling, if any.
    if (navigationAction.fallbackTarget != null) {
      navigationAction.fallbackTarget.refresh();
      if (FILTER_SHOULD_FOCUS.accept(navigationAction.fallbackTarget)) {
        setAccessibilityFocusInternal(navigationAction.fallbackTarget, navigationAction, eventId);
        return true;
      }
    }
    announceNativeElement(logicalDirection, navigationAction.targetType, eventId);
    return true;
  }

  /** Called when we receive result event for auto-scroll action with screen search target. */
  private void handleViewAutoScrolledForDirectionalNavigationWithScreenSearchTarget(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      NavigationAction sourceAction,
      EventId eventId) {
    AccessibilityNodeInfoCompat refNode =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (!AccessibilityNodeInfoUtils.isVisible(refNode)) {
      refNode = null;
    }
    if (refNode == null) {
      // Local TraversalStrategy generated in sub-tree of a refreshed scrolledNode.
      TraversalStrategy localTraversalStrategy =
          buildBoundedTraversalStrategy(scrolledNode, sourceAction.searchDirection);
      // Start from the first focusable node of the Scrollable by the traversal strategy direction.
      refNode =
          TraversalStrategyUtils.findFirstFocusInNodeTree(
              localTraversalStrategy,
              scrolledNode,
              sourceAction.searchDirection,
              FILTER_SHOULD_FOCUS.and(
                  new Filter<AccessibilityNodeInfoCompat>() {
                    @Override
                    public boolean accept(AccessibilityNodeInfoCompat node) {
                      return !scrolledNode.equals(node);
                    }
                  }));
    }
    AccessibilityNodeInfoCompat nodeToFocus =
        findSearchTarget(refNode, sourceAction, searchState.getLastKeyword());
    if (nodeToFocus == null) {
      announceNoSearchResult(sourceAction.searchDirection, eventId);
    } else {
      setAccessibilityFocusInternal(nodeToFocus, sourceAction, eventId);
    }
  }

  /**
   * Find initial focus if target not found after auto-scroll performed.
   *
   * <p>Note: If no target is found and the scrolled screen doesn't have the accessibility focus(
   * {@code refNode} is not from {@link AccessibilityFocusMonitor#getAccessibilityFocus}), then
   * search for the new initial focus in the scrollable container.
   */
  private @Nullable AccessibilityNodeInfoCompat findInitialFocusAfterScrolled(
      AccessibilityNodeInfoCompat refNode,
      NavigationAction navigationAction,
      TraversalStrategy localTraversalStrategy) {
    if (refNode != null && !refNode.isAccessibilityFocused()) {
      // Focus on an edit field or slider gives it input focus, which turns browse mode off.
      Filter<AccessibilityNodeInfoCompat> filter =
          FILTER_SHOULD_FOCUS.and(
              Filter.node(
                  n ->
                      Role.getRole(n) != Role.ROLE_EDIT_TEXT
                          && !AccessibilityNodeInfoUtils.isInteractableWithArrowKeys(n)));
      return filter.accept(refNode)
          ? refNode
          : TraversalStrategyUtils.searchFocus(
              localTraversalStrategy, refNode, navigationAction.searchDirection, filter);
    }
    return null;
  }

  // TODO: Provides an overall experience of focusing on small nodes on both watch and
  //  phone devices.
  // It’s okay that the restrictions are not strict since a user can perform a gesture to stop
  // keeping search. We will add a test to cover this scenario.
  // TODO: Create a test to cover the case of stopping multiple auto scroll.
  public static final int MAX_MULTIPLE_AUTO_SCROLL_ATTEMPT = 100;
  private static final int MAX_ELEMENT_AUTO_SCROLL_ATTEMPT = 10;
  public static final int MAX_MULTIPLE_SCROLL_SCREEN_MULTIPLIER = 100;

  private boolean shouldKeepSearch(NavigationAction navigationAction) {
    // Off watches, a limit keeps a search in an endless feed short. Only element moves get here.
    int maxAttempts =
        TalkbackFeatureSupport.supportMultipleAutoScroll()
            ? MAX_MULTIPLE_AUTO_SCROLL_ATTEMPT
            : MAX_ELEMENT_AUTO_SCROLL_ATTEMPT;
    final Point screenPxSize = DisplayUtils.getScreenPixelSizeWithoutWindowDecor(service);
    return navigationAction.autoScrollAttempt <= maxAttempts
        && (BuildVersionUtils.isAtLeastP() // Only build version at least P supports scroll delta.
            && Math.abs(navigationAction.prevScrollDeltaSumX)
                < MAX_MULTIPLE_SCROLL_SCREEN_MULTIPLIER * screenPxSize.x
            && Math.abs(navigationAction.prevScrollDeltaSumY)
                < MAX_MULTIPLE_SCROLL_SCREEN_MULTIPLIER * screenPxSize.y);
  }

  /**
   * Called when we receive result event for auto-scroll action with default target.
   *
   * <p><b>Warning:</b> Do not rely too much logic on {@code focusBeforeScroll}. It is possible in
   * RecyclerView when {@code focusBeforeScroll} goes off screen, and after calling {@link
   * AccessibilityNodeInfoCompat#refresh()}, the node is reused and pointed to another emerging list
   * item. This is how RecyclerView "recycles" views and we cannot get rid of it. If using this
   * field, please refresh and validate the node to ensure it is identical with what it was before
   * scroll action.
   */
  private void handleViewAutoScrolledForDirectionalNavigationWithDefaultTarget(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      @NonNull AccessibilityNodeInfoCompat focusBeforeScroll,
      NavigationAction sourceAction,
      EventId eventId) {
    handleViewAutoScrolledForDirectionalNavigationWithDefaultTarget(
        scrolledNode, focusBeforeScroll, sourceAction, eventId, SETTLE_CHECKS);
  }

  @VisibleForTesting
  static int missingPivotChecks(int remaining, long elapsed, boolean settled, long quiet) {
    if (remaining <= 0) return 0;
    if (elapsed >= MAX_AUTO_SCROLL_SETTLE_MS || (settled && quiet >= LIST_STOPPED_MS)) {
      return 1;
    }
    return remaining;
  }

  private void searchAgainWhenListMoves(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      @NonNull AccessibilityNodeInfoCompat focusBeforeScroll,
      NavigationAction sourceAction,
      EventId eventId,
      int settleChecksLeft) {
    int serial = navigationSerial;
    pendingScrollSearchSerial = serial;
    earlyScrollCheckHandler.postDelayed(
        () -> {
          if (pendingScrollSearchSerial == serial) {
            pendingScrollSearchSerial = -1;
            scheduleQueuedSwipes(0);
          }
          if (serial != navigationSerial) {
            return;
          }
          AccessibilityNodeInfoCompat focus =
              accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
          if (focus != null
              && !focus.equals(focusBeforeScroll)
              && !fellToContainer(focus, scrolledNode, focusBeforeScroll)
              && !canContinueAfterFocusShift(focus, scrolledNode, focusBeforeScroll, sourceAction)) {
            return;
          }
          scrolledNode.refresh();
          readListAgain(scrolledNode);
          handleViewAutoScrolledForDirectionalNavigationWithDefaultTarget(
              scrolledNode, focusBeforeScroll, sourceAction, eventId, settleChecksLeft);
        },
        settleChecksLeft == 0 ? FRAME_MS : SETTLE_CHECK_MS);
  }

  private void handleViewAutoScrolledForDirectionalNavigationWithDefaultTarget(
      @NonNull AccessibilityNodeInfoCompat scrolledNode,
      @NonNull AccessibilityNodeInfoCompat focusBeforeScroll,
      NavigationAction sourceAction,
      EventId eventId,
      int settleChecksLeft) {
    // Prior to focus on position for scroll in grid.
    if (sourceAction.positionForScroll != null) {
      AccessibilityNodeInfoCompat grid =
          AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(
              scrolledNode, FILTER_SCROLLABLE_GRID);
      LogUtils.v(TAG, "Focus on position for scroll in grid " + sourceAction.positionForScroll);
      if (grid != null) {
        AccessibilityNodeInfoCompat nodeToFocus =
            TableNavigation.getCellFromTargetIndex(grid, sourceAction.positionForScroll);
        if (nodeToFocus != null) {
          setAccessibilityFocusInternal(nodeToFocus, sourceAction, eventId);
          return;
        }
        LogUtils.v(TAG, "Failed to focus on position for scroll");
      }
    }

    Rect previousRect = new Rect();
    focusBeforeScroll.getBoundsInScreen(previousRect);
    boolean validAccessibilityFocus =
        focusBeforeScroll.refresh() && AccessibilityNodeInfoUtils.isVisible(focusBeforeScroll);

    // A missing pivot's edge can still leave the screen after a slowdown. Keep its existing
    // stability checks; a valid pivot can continue as soon as the list has slowed down.
    boolean settled = listSettled;
    if (settled && validAccessibilityFocus) {
      settleChecksLeft = 0;
    } else if (!validAccessibilityFocus) {
      long now = SystemClock.uptimeMillis();
      settleChecksLeft = missingPivotChecks(settleChecksLeft, now - lastAutoScrollUptime,
          settled, now - lastScrollEventUptime);
    }

    NavigationAction navigationAction =
        NavigationAction.Builder.copy(sourceAction)
            .setAutoScrollAttempt(sourceAction.autoScrollAttempt + 1)
            .build();

    AccessibilityNodeInfoCompat nodeToFocus = null;
    if (validAccessibilityFocus
        && (TraversalTreeCache.shouldUseLiveTraversal(scrolledNode.getWindowId())
            || isRecyclerViewNode(scrolledNode))
        && isMoveToNextOrPreviousItem(sourceAction)
        && TraversalStrategyUtils.isLogicalDirection(sourceAction.searchDirection)
        && !NodeOverrides.hasSource()) {
      SimpleTraversalStrategy live = new SimpleTraversalStrategy();
      Filter<AccessibilityNodeInfoCompat> filter =
          composeNodeFilter(sourceAction.targetType, live.getSpeakingNodesCache());
      AccessibilityNodeInfoCompat adjacent =
          TraversalStrategyUtils.searchFocus(
              live, focusBeforeScroll, sourceAction.searchDirection, filter);
      if (adjacent != null
          && !adjacent.equals(focusBeforeScroll)
          && adjacent.isVisibleToUser()
          && AccessibilityNodeInfoUtils.hasAncestor(adjacent, scrolledNode)) {
        nodeToFocus = adjacent;
        TraversalTreeCache.noteLiveAnswer();
        Performance.getInstance().onNavigationDetail(eventId, "scroll_live_target", 1);
      }
    }
    if (nodeToFocus == null
        && validAccessibilityFocus
        && isMoveToNextOrPreviousItem(sourceAction)
        && TraversalStrategyUtils.isLogicalDirection(sourceAction.searchDirection)
        && sourceAction.targetType == NavigationTarget.TARGET_DEFAULT
        && !NodeOverrides.hasSource()) {
      AccessibilityNodeInfoCompat directTarget =
          findDirectAdjacentScrolledTarget(
              scrolledNode, focusBeforeScroll, sourceAction.searchDirection);
      if (directTarget != null) {
        nodeToFocus = directTarget;
        Performance.getInstance().onNavigationDetail(eventId, "scroll_direct_item", 1);
      }
    }
    // A RecyclerView can recycle focusBeforeScroll's view after a large or multi-step
    // auto-scroll, so it still refreshes fine and stays visible, yet isn't a key in this
    // freshly-built local tree -- searching from it below would look exactly like "no more
    // items" to every caller. Recover by resuming from the node nearest where this pivot
    // currently is, read live (it's still valid), within this same local tree -- not a
    // remembered position from elsewhere, which could be stale by several auto-scroll retries.
    // searchPivot anchors everything computed synchronously below (bounds tracking, the
    // searchFocus call, the final focus target); focusBeforeScroll itself is left untouched
    // so the settle check deferred further down (searchAgainWhenListMoves) keeps comparing
    // against the node that's actually accessibility-focused right now, not a resume point
    // that was never focused. Declared here (outside the nodeToFocus == null block) because
    // the settle check and the final focus target below also use it as the pivot.
    AccessibilityNodeInfoCompat searchPivot = focusBeforeScroll;
    boolean repeatedRange = repeatedStillRange(sourceAction.autoScrollAttempt,
        observedRange != null && observedRange.equals(priorRange),
        scrollDeltaSumY - scrollStartDeltaSumY, observedRangeChange || sourceAction.isPrevScrolled);
    boolean hadScrollMovementBeforeOrder =
        !repeatedRange && (sourceAction.isPrevScrolled
            || scrollDeltaSumY != scrollStartDeltaSumY || scrollEventCount != scrollStartEventCount);
    boolean skipOrderBuild =
        nodeToFocus == null
            && validAccessibilityFocus
            && sourceAction.shouldScroll
            && sourceAction.targetType == NavigationTarget.TARGET_DEFAULT
            && isMoveToNextOrPreviousItem(sourceAction)
            && hadScrollMovementBeforeOrder
            && shouldSkipOrderBuildForStillFillingItem(
                scrolledNode,
                focusBeforeScroll,
                previousRect,
                TraversalStrategyUtils.getLogicalDirection(
                        sourceAction.searchDirection, WindowUtils.isScreenLayoutRTL(service))
                    == SEARCH_FOCUS_FORWARD);
    if (nodeToFocus == null && !skipOrderBuild) {
      long[] orderWork = Performance.getInstance().beginNavigationWork();
      long scrollBuildStart = SystemClock.uptimeMillis();
      boolean scrollBudgetExceeded = false;
      TraversalStrategy localTraversalStrategy;
      try {
        localTraversalStrategy =
            TraversalBudget.run(
                scrollBuildStart + ORDER_BUILD_BUDGET_MS,
                () ->
                    TraversalStrategyUtils.getTraversalStrategy(
                        scrolledNode, focusFinder, sourceAction.searchDirection));
      } catch (CancellationException exhausted) {
        scrollBudgetExceeded = true;
        localTraversalStrategy = new SimpleTraversalStrategy();
      } finally {
        TraversalTreeCache.noteSlowBuild(
            scrolledNode.getWindowId(),
            SystemClock.uptimeMillis() - scrollBuildStart,
            scrollBudgetExceeded);
      }
      Performance.getInstance().endNavigationWork(eventId, "scroll_order", orderWork);
      Filter<AccessibilityNodeInfoCompat> nodeFilter =
          composeNodeFilter(sourceAction.targetType, localTraversalStrategy.getSpeakingNodesCache());

      if (focusBeforeScroll.refresh()
          && AccessibilityNodeInfoUtils.isVisible(focusBeforeScroll)
          && localTraversalStrategy instanceof OrderedTraversalStrategy orderedLocalStrategy
          && !orderedLocalStrategy.containsNode(focusBeforeScroll)) {
        AccessibilityNodeInfoCompat nearest =
            findNodeNearPivotPlace(
                orderedLocalStrategy,
                focusBeforeScroll,
                sourceAction.searchDirection,
                WindowUtils.isScreenLayoutRTL(service));
        if (nearest != null) {
          LogUtils.d(
              TAG, "Pivot missing from the local tree after auto-scroll; resuming from its place.");
          searchPivot = nearest;
          // Meridian reads previousRect and validAccessibilityFocus after this recovery; Meridian
          // read them before the local tree was built, so refresh both from the recovered pivot.
          searchPivot.getBoundsInScreen(previousRect);
          validAccessibilityFocus =
              searchPivot.refresh() && AccessibilityNodeInfoUtils.isVisible(searchPivot);
        } else {
          // The pivot's own place was at the very edge of what this local tree currently has
          // (e.g. the auto-scroll revealed exactly the top/bottom of the content), so there's
          // nothing to anchor a further search from. Resolve directly, the same way an
          // already-invalid pivot is resolved below.
          AccessibilityNodeInfoCompat edgeNode =
              findFocusAfterInvalidPivot(
                  localTraversalStrategy,
                  scrolledNode,
                  sourceAction.searchDirection,
                  nodeFilter,
                  focusBeforeScroll);
          if (edgeNode != null) {
            finishAutoScrolledNavigation(
                focusBeforeScroll, edgeNode, scrolledNode, navigationAction, eventId);
            return;
          }
        }
      }

      boolean pivotInLocalTree =
          !(localTraversalStrategy instanceof OrderedTraversalStrategy orderedLocal)
              || orderedLocal.containsNode(searchPivot);
      if (validAccessibilityFocus && pivotInLocalTree) {
        nodeToFocus = TraversalStrategyUtils.searchFocus(
            localTraversalStrategy, searchPivot, sourceAction.searchDirection, nodeFilter);
        // A RecyclerView can show another row in the pivot's view by now, so only a node holding the
        // pivot on screen, such as its own card, counts as a step back here.
        nodeToFocus =
            skipBackSteps(
                localTraversalStrategy,
                nodeToFocus,
                focusBeforeScroll,
                sourceAction.searchDirection,
                nodeFilter,
                /* holdingOnly= */ true);
      }
      if (nodeToFocus == null && (!validAccessibilityFocus || !pivotInLocalTree)) {
        nodeToFocus = findFocusAfterInvalidPivot(
            localTraversalStrategy,
            scrolledNode,
            sourceAction.searchDirection,
            nodeFilter,
            focusBeforeScroll);
        if (nodeToFocus == null && (settleChecksLeft <= 0 || lastScrollWasJump)) {
          nodeToFocus = itemFillingList(focusBeforeScroll, scrolledNode, nodeFilter);
        }
      }
    }
    if (validAccessibilityFocus) {
      if (nodeToFocus == null) {
        Rect newRect = getBoundsAfterScroll(searchPivot);
        long nowUptime = SystemClock.uptimeMillis();
        boolean pivotFillsList = isPivotFillingList(searchPivot, newRect, scrolledNode);
        long settleBudgetMs =
            pivotFillsList ? MAX_FILLS_LIST_SETTLE_MS : MAX_AUTO_SCROLL_SETTLE_MS;
        boolean withinSettleBudget = (nowUptime - lastAutoScrollUptime) < settleBudgetMs;
        boolean hadScrollMovement = hadScrollMovementBeforeOrder;
        boolean pivotMoved = !previousRect.equals(newRect);
        boolean fillingListStillScrolling =
            !pivotMoved
                && pivotFillsList
                && (!listSettled || listStillMoving())
                && (nowUptime - lastScrollEventUptime) < FILLS_LIST_QUIET_MS
                && settleChecksLeft > (SETTLE_CHECKS - FILLS_LIST_SETTLE_CHECKS);
        if ((pivotMoved || fillingListStillScrolling)
            && withinSettleBudget
            && !lastScrollWasJump
            && settleChecksLeft > 0
            && sourceAction.shouldScroll) {
          LogUtils.d(TAG, "List still moving; searching again on the next frame.");
          searchAgainWhenListMoves(
              scrolledNode, focusBeforeScroll, sourceAction, eventId, settleChecksLeft - 1);
          return;
        }
        // A list that accepted the scroll without moving, such as one at its end, sends no deltas,
        // but scroll events from other views count as scrolls here. Its pivot, inside it and not
        // filling it, then hasn't moved: scrolling again would only repeat that.
        boolean listDidNotMove =
            newRect.equals(pivotBoundsAtScrollStart)
                && previousRect.equals(newRect)
                && !pivotFillsList
                && AccessibilityNodeInfoUtils.hasAncestor(focusBeforeScroll, scrolledNode);
        if (listDidNotMove && sourceAction.shouldScroll) {
          LogUtils.d(TAG, "After the scroll: the pivot inside the list didn't move; not scrolling it again.");
          navigationAction =
              NavigationAction.Builder.copy(navigationAction).setShouldScroll(false).build();
        }
        if (!listDidNotMove && previousRect.equals(newRect) && sourceAction.shouldScroll) {
          // A tall item filling the viewport has its screen bounds clamped to the list bounds even
          // while the list scrolls normally; rely on real scroll deltas rather than rect equality.
          if (hadScrollMovement) {
            LogUtils.d(TAG, "Pivot bounds unchanged (tall item) but list scrolled; continuing scroll.");
            navigationAction =
                NavigationAction.Builder.copy(navigationAction).setIsPrevScrolled(true).build();
          } else {
            LogUtils.d(TAG, "Pivot didn't move and no scrolls, do not repeat.");
            navigationAction =
                NavigationAction.Builder.copy(sourceAction)
                    .setAutoScrollAttempt(sourceAction.autoScrollAttempt + 1)
                    .setShouldScroll(false)
                    .build();
          }
        }
        // Repeat navigation action in hope that eventually a new item will be exposed.
        onDirectionalNavigationAction(
            /* pivot= */ searchPivot,
            /* ignoreDescendantsOfPivot= */ false,
            navigationAction,
            eventId);
        return;
      }
    } else if (nodeToFocus == null) {
      if (!lastScrollWasJump && settleChecksLeft > 0) {
        long now = SystemClock.uptimeMillis();
        settleChecksLeft = missingPivotChecks(settleChecksLeft, now - lastAutoScrollUptime,
            settled, now - lastScrollEventUptime);
        searchAgainWhenListMoves(scrolledNode, focusBeforeScroll, sourceAction, eventId,
            settleChecksLeft - 1);
      } else {
        AccessibilityNodeInfoCompat recovered =
            recoverFocusInScrolledContainer(
                scrolledNode,
                sourceAction.searchDirection,
                sourceAction.targetType,
                focusBeforeScroll);
        if (recovered != null) {
          LogUtils.d(TAG, "Recovered focus inside scrolled container after recycled pivot.");
          finishAutoScrolledNavigation(
              focusBeforeScroll, recovered, scrolledNode, navigationAction, eventId);
          return;
        }
        scrollFoundNothingUptime = SystemClock.uptimeMillis();
        scrollFoundNothingWindow = scrolledNode.getWindowId();
      }
      return;
    }

    finishAutoScrolledNavigation(
        searchPivot, nodeToFocus, scrolledNode, navigationAction, eventId);
  }

  private long scrollFoundNothingUptime;
  private int scrollFoundNothingWindow = -1;

  public static boolean lostInSwipeScroll(FocusActionRecord record, int windowId) {
    FocusProcessorForLogicalNavigation processor = current;
    return processor != null && processor.scrollFoundNothingWindow == windowId
        && processor.scrollFoundNothingUptime > record.getActionTime();
  }

  /**
   * Resolves the immediate next/previous item after an auto-scroll by inspecting only the adjacent
   * child of the scrollable container instead of building a full {@link OrderedTraversalStrategy}
   * over the entire list. Returns {@code null} whenever the layout is multi-column, the pivot item
   * has remaining inner focusables, or no adjacent item meets the pivot cleanly.
   */
  private @Nullable AccessibilityNodeInfoCompat findDirectAdjacentScrolledTarget(
      AccessibilityNodeInfoCompat scrolledNode,
      AccessibilityNodeInfoCompat pivot,
      @SearchDirection int searchDirection) {
    if (WebInterfaceUtils.supportsWebActions(scrolledNode)
        || WebInterfaceUtils.supportsWebActions(pivot)) {
      return null;
    }
    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            searchDirection, WindowUtils.isScreenLayoutRTL(service));
    if (logicalDirection != SEARCH_FOCUS_FORWARD && logicalDirection != SEARCH_FOCUS_BACKWARD) {
      return null;
    }
    boolean itemsComeBelow = logicalDirection == SEARCH_FOCUS_FORWARD;
    long deadline = SystemClock.uptimeMillis() + FOCUS_WHILE_SCROLLING_BUDGET_MS;
    AccessibilityNodeInfoCompat itemParent = itemParentOf(scrolledNode, pivot);
    AccessibilityNodeInfoCompat pivotItem = itemOf(pivot, itemParent);
    if (pivotItem == null || !pivotItem.refresh() || !pivotItem.isVisibleToUser()) {
      return null;
    }
    Rect listBounds = new Rect();
    scrolledNode.getBoundsInScreen(listBounds);
    Rect pivotItemBounds = new Rect();
    pivotItem.getBoundsInScreen(pivotItemBounds);
    if (listBounds.isEmpty() || pivotItemBounds.isEmpty()) {
      return null;
    }
    List<AccessibilityNodeInfoCompat> children = childrenOf(itemParent, deadline);
    if (SystemClock.uptimeMillis() >= deadline || children.isEmpty()) {
      return null;
    }
    Rect bounds = new Rect();
    AccessibilityNodeInfoCompat nearest = null;
    Rect nearestBounds = new Rect();
    int nearestGap = Integer.MAX_VALUE;
    int pastItems = 0;
    List<Rect> visibleChildBounds = new ArrayList<>(children.size());
    for (AccessibilityNodeInfoCompat child : children) {
      if (SystemClock.uptimeMillis() >= deadline) {
        return null;
      }
      if (child.equals(pivotItem)) {
        continue;
      }
      if (!child.isVisibleToUser()) {
        continue;
      }
      child.getBoundsInScreen(bounds);
      if (bounds.isEmpty()) {
        continue;
      }
      visibleChildBounds.add(new Rect(bounds));
      if (!isPastItem(bounds, pivotItemBounds, itemsComeBelow)) {
        continue;
      }
      pastItems++;
      int gap =
          itemsComeBelow
              ? bounds.top - pivotItemBounds.bottom
              : pivotItemBounds.top - bounds.bottom;
      if (nearest == null || gap < nearestGap) {
        nearest = child;
        nearestGap = gap;
        nearestBounds.set(bounds);
      }
    }
    if (nearest == null || SystemClock.uptimeMillis() >= deadline) {
      return null;
    }
    boolean fullWidth =
        pivotItemBounds.width() * 10 >= listBounds.width() * 9
            && nearestBounds.width() * 10 >= listBounds.width() * 9;
    boolean singleColumn = isSingleColumnBand(pivotItemBounds, nearestBounds, visibleChildBounds);
    if ((!fullWidth && !singleColumn)
        || !meetsItem(nearestBounds, pivotItemBounds, itemsComeBelow, listBounds.height())) {
      return null;
    }
    if (pastItems > 1 && nearestBounds.height() <= meetSlack(listBounds.height())) {
      return null;
    }
    if (hasPartsTakingFocus(pivotItem, AccessibilityNodeInfoCompat.obtain(pivot), deadline)) {
      return null;
    }
    final AccessibilityNodeInfoCompat targetItem = nearest;
    SimpleTraversalStrategy liveItemStrategy = new SimpleTraversalStrategy();
    AccessibilityNodeInfoCompat candidate =
        TraversalStrategyUtils.findFirstFocusInNodeTree(
            liveItemStrategy,
            nearest,
            searchDirection,
            composeNodeFilter(
                NavigationTarget.TARGET_DEFAULT, liveItemStrategy.getSpeakingNodesCache()));
    if (candidate == null
        || !AccessibilityNodeInfoUtils.isVisible(candidate)
        || candidate.equals(pivot)
        || AccessibilityNodeInfoUtils.hasAncestor(candidate, pivot)) {
      TraversalStrategy itemStrategy;
      try {
        itemStrategy =
            TraversalBudget.run(
                deadline,
                () ->
                    TraversalStrategyUtils.getTraversalStrategy(
                        targetItem, focusFinder, searchDirection));
      } catch (CancellationException exhausted) {
        return null;
      }
      candidate =
          TraversalStrategyUtils.findFirstFocusInNodeTree(
              itemStrategy,
              nearest,
              searchDirection,
              composeNodeFilter(
                  NavigationTarget.TARGET_DEFAULT, itemStrategy.getSpeakingNodesCache()));
      if (candidate == null
          || !AccessibilityNodeInfoUtils.isVisible(candidate)
          || candidate.equals(pivot)
          || AccessibilityNodeInfoUtils.hasAncestor(candidate, pivot)) {
        return null;
      }
    }
    Rect pivotBounds = new Rect();
    pivot.getBoundsInScreen(pivotBounds);
    Rect candidateBounds = new Rect();
    candidate.getBoundsInScreen(candidateBounds);
    if (goesBackFromPivot(
        candidateBounds, pivotBounds, itemsComeBelow, WindowUtils.isScreenLayoutRTL(service))) {
      return null;
    }
    return keepRowOrder(scrolledNode, candidate, searchDirection, "Direct scroll target");
  }

  /**
   * Last-resort container recovery when the focused pivot was recycled/detached during a scroll
   * (e.g. backward scroll in dynamic RecyclerViews) and ordered-tree recovery found nothing.
   * Refreshes the container and scans its visible children in scroll-entry order so focus is
   * anchored inside the list instead of being dropped.
   */
  @VisibleForTesting
  static @Nullable AccessibilityNodeInfoCompat recoverFocusInScrolledContainer(
      AccessibilityNodeInfoCompat scrolledNode,
      @SearchDirection int searchDirection,
      Filter<AccessibilityNodeInfoCompat> nodeFilter,
      @Nullable AccessibilityNodeInfoCompat previousPivot) {
    SimpleTraversalStrategy live = new SimpleTraversalStrategy();
    AccessibilityNodeInfoCompat recovered =
        findFocusAfterInvalidPivot(
            live, scrolledNode, searchDirection, nodeFilter, previousPivot);
    if (recovered != null && AccessibilityNodeInfoUtils.isVisible(recovered)) {
      return recovered;
    }
    int count = Math.min(scrolledNode.getChildCount(), MAX_LIST_CHILDREN_CHECKED);
    boolean backward =
        searchDirection == SEARCH_FOCUS_BACKWARD || searchDirection == SEARCH_FOCUS_UP;
    for (int i = 0; i < count; i++) {
      int index = backward ? (count - 1 - i) : i;
      AccessibilityNodeInfoCompat child = scrolledNode.getChild(index);
      if (child == null || !AccessibilityNodeInfoUtils.isVisible(child)) {
        continue;
      }
      if (previousPivot != null && child.equals(previousPivot)) {
        continue;
      }
      if (nodeFilter.accept(child)) {
        return child;
      }
      AccessibilityNodeInfoCompat nested =
          TraversalStrategyUtils.findFirstFocusInNodeTree(live, child, searchDirection, nodeFilter);
      if (nested != null
          && AccessibilityNodeInfoUtils.isVisible(nested)
          && (previousPivot == null || !nested.equals(previousPivot))) {
        return nested;
      }
    }
    return null;
  }

  private @Nullable AccessibilityNodeInfoCompat recoverFocusInScrolledContainer(
      AccessibilityNodeInfoCompat scrolledNode,
      @SearchDirection int searchDirection,
      @TargetType int targetType,
      @Nullable AccessibilityNodeInfoCompat previousPivot) {
    scrolledNode.refresh();
    SimpleTraversalStrategy live = new SimpleTraversalStrategy();
    Filter<AccessibilityNodeInfoCompat> filter =
        composeNodeFilter(targetType, live.getSpeakingNodesCache());
    return recoverFocusInScrolledContainer(scrolledNode, searchDirection, filter, previousPivot);
  }

  @VisibleForTesting
  static @Nullable AccessibilityNodeInfoCompat itemFillingList(
      AccessibilityNodeInfoCompat pivot, AccessibilityNodeInfoCompat list,
      Filter<AccessibilityNodeInfoCompat> filter) {
    Rect bounds = new Rect();
    AccessibilityNodeInfoCompat ancestor = pivot.getParent();
    for (int depth = 0; ancestor != null && depth < 30 && !ancestor.equals(list); depth++) {
      ancestor.getBoundsInScreen(bounds);
      if (fillsList(bounds, list) && filter.accept(ancestor)) {
        return ancestor;
      }
      ancestor = ancestor.getParent();
    }
    return null;
  }

  /**
   * Common tail of {@link #handleViewAutoScrolledForDirectionalNavigationWithDefaultTarget}: if
   * moving backward with default target lands on a WebView container node, descends into its
   * last element instead; otherwise ensures {@code nodeToFocus} is on screen and focuses it.
   */
  private void finishAutoScrolledNavigation(
      AccessibilityNodeInfoCompat searchPivot,
      AccessibilityNodeInfoCompat nodeToFocus,
      AccessibilityNodeInfoCompat scrolledNode,
      NavigationAction navigationAction,
      EventId eventId) {
    // If we're moving backward with default target from native views to WebView container node,
    // automatically descend to the last element in the WebView.
    int logicalDirection =
        TraversalStrategyUtils.getLogicalDirection(
            navigationAction.searchDirection, WindowUtils.isScreenLayoutRTL(service));
    if (logicalDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
      // We don't need to check role of the last focused node, because auto-scroll always
      // happens on native pivot.
      if (Role.getRole(nodeToFocus) == Role.ROLE_WEB_VIEW) {
        if (navigateToHtmlTarget(/* pivot= */ nodeToFocus, navigationAction, eventId)) {
          return;
        }
      }
    }

    if (setAccessibilityFocusInternal(nodeToFocus, navigationAction, eventId)) {
      Performance.getInstance().onNavigationStage(eventId, "SCROLL_TARGET");
    }

    if (shouldReEnsureSmallNodeOnScreen(searchPivot, nodeToFocus, navigationAction)) {
      ensureOnScreenInternal(scrolledNode, nodeToFocus, eventId);
    }
  }

  @VisibleForTesting
  static boolean shouldSkipOrderBuildForStillFillingItem(
      AccessibilityNodeInfoCompat scrolledNode,
      AccessibilityNodeInfoCompat pivot,
      Rect pivotBounds,
      boolean forward) {
    if (!fillsList(pivotBounds, scrolledNode) || pivot.getChildCount() != 0) {
      return false;
    }
    AccessibilityNodeInfoCompat item = itemOf(pivot, scrolledNode);
    if (item == null || !item.equals(pivot)) {
      return false;
    }
    return !hasItemBeyond(scrolledNode, item, pivotBounds, forward);
  }

  private static boolean fillsList(Rect pivotBounds, AccessibilityNodeInfoCompat list) {
    Rect listBounds = new Rect();
    list.getBoundsInScreen(listBounds);
    return !listBounds.isEmpty()
        && pivotBounds.top <= listBounds.top
        && pivotBounds.bottom >= listBounds.bottom;
  }

  /**
   * Returns whether {@code pivot} effectively fills {@code list} after scrolling, including tall
   * items whose screen bounds are clipped by overlaid toolbars or bottom bars so {@link
   * #fillsList(Rect, AccessibilityNodeInfoCompat)} alone would falsely report {@code false}.
   */
  @VisibleForTesting
  static boolean isPivotFillingList(
      @NonNull AccessibilityNodeInfoCompat pivot,
      @NonNull Rect pivotBounds,
      @NonNull AccessibilityNodeInfoCompat list) {
    if (fillsList(pivotBounds, list)) {
      return true;
    }
    Rect listBounds = new Rect();
    list.getBoundsInScreen(listBounds);
    Rect pivotParentBounds = new Rect();
    pivot.getBoundsInParent(pivotParentBounds);
    return isTallClippedItem(pivotBounds, pivotParentBounds, listBounds);
  }

  /**
   * Returns whether a clipped item is tall enough to behave like a viewport-filling item during
   * auto-scroll (either its unclipped parent height is at least the list height, or its visible
   * height covers at least 75% of the list viewport).
   */
  @VisibleForTesting
  static boolean isTallClippedItem(Rect pivotBounds, Rect pivotParentBounds, Rect listBounds) {
    if (listBounds.isEmpty()) {
      return false;
    }
    int listHeight = listBounds.height();
    return (!pivotParentBounds.isEmpty() && pivotParentBounds.height() >= listHeight)
        || (!pivotBounds.isEmpty() && pivotBounds.height() >= (listHeight * 75) / 100);
  }

  @VisibleForTesting
  @NonNull Rect getBoundsAfterScroll(@NonNull AccessibilityNodeInfoCompat node) {
    Rect newBounds = new Rect();
    node.getBoundsInScreen(newBounds);
    return newBounds;
  }

  private boolean shouldReEnsureSmallNodeOnScreen(
      AccessibilityNodeInfoCompat beforeNode,
      AccessibilityNodeInfoCompat nodeToFocus,
      NavigationAction action) {
    final Point screenPxSize = DisplayUtils.getScreenPixelSizeWithoutWindowDecor(service);
    return nodeToFocus != null
        && !beforeNode.equals(nodeToFocus)
        && action != null
        && action.autoScrollAttempt > 0
        && AccessibilityNodeInfoUtils.isSmallNodeInHeight(service, nodeToFocus)
        && AccessibilityNodeInfoUtils.isTopOrBottomBorderNode(screenPxSize, nodeToFocus);
  }

  private void setLastScrolledNodeForNativeMacroGranularity(
      AccessibilityNodeInfoCompat scrolledNode) {
    lastScrolledNodeForNativeMacroGranularity = scrolledNode;
  }

  public void resetLastScrolledNodeForNativeMacroGranularity() {
    lastScrolledNodeForNativeMacroGranularity = null;
  }

  private void resetScrollRecord(EventId eventId) {
    pipeline.returnFeedback(eventId, Feedback.scrollResetScrollActionRecords());
  }

  /**
   * Handles auto-scroll callback when the scroll action is successfully performed but no result
   * {@link android.view.accessibility.AccessibilityEvent#TYPE_VIEW_SCROLLED} event is received.
   *
   * <p>This is a very corner case when "scroll" related metric is not correctly configured for some
   * customized containers. In this case, we should jump out of the container and continue searching
   * for the next target.
   */
  private void handleViewAutoScrollFailedForDirectionalNavigationAction(
      @NonNull AccessibilityNodeInfoCompat nodeToScroll, NavigationAction sourceAction) {
    // When auto-scroll fails, we don't search down the scrolled container, instead, we jump out of
    // it searching for the next target. Thus we use 'nodeToScroll' as the pivot and
    // 'ignoreDescendantsOfPivot' is set to TRUE.
    onDirectionalNavigationAction(
        /* pivot= */ nodeToScroll,
        /* ignoreDescendantsOfPivot= */ true,
        sourceAction,
        /* eventId= */ null);
  }

  private TraversalStrategy createTraversal(
      @NonNull AccessibilityNodeInfoCompat node, @TraversalStrategy.SearchDirection int direction) {
    return buildBoundedTraversalStrategy(node, direction);
  }

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Methods to make announcement.
  // TODO: Think about moving this into Compositor.

  /** Announces if there are no more elements while using native granularity. */
  private void announceNativeElement(int direction, @TargetType int targetType, EventId eventId) {
    if (targetType != NavigationTarget.TARGET_DEFAULT
        && targetType == lastWebBoundaryTargetType
        && (SystemClock.uptimeMillis() - lastWebBoundaryAnnouncedUptimeMs) < WEB_BOUNDARY_DEDUP_MS) {
      lastWebBoundaryAnnouncedUptimeMs = 0L;
      return;
    }
    boolean forward = (direction == TraversalStrategy.SEARCH_FOCUS_FORWARD);
    int resId = forward ? R.string.end_of_page : R.string.start_of_page;

    String target = NavigationTarget.nativeTargetToDisplayName(/* context= */ service, targetType);
    if (TextUtils.isEmpty(target)) {
      return;
    }

    String text = service.getString(resId, target);
    announce(text, eventId);
  }

  private void announceNoSearchResult(int direction, EventId eventId) {
    boolean forward = (direction == TraversalStrategy.SEARCH_FOCUS_FORWARD);
    int resId = forward ? R.string.search_end_of_page : R.string.search_start_of_page;
    announce(service.getString(resId), eventId);
  }

  private void announce(CharSequence text, EventId eventId) {
    SpeechController.SpeakOptions speakOptions =
        SpeechController.SpeakOptions.create()
            .setQueueMode(SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH)
            .setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK);
    pipeline.returnFeedback(eventId, Feedback.speech(text, speakOptions));
  }

  /**
   * Returns the biggest scroll view or pager view on the screen, it will traverse the node tree by
   * BFS. If the view hierarchy is complicated, for example, a pager view contains a long scroll
   * view, even though the pager is bigger than the scroll view, we may prefer to select the scroll
   * view since the content user interested should be inside it. So this method also supports to
   * give the pager view the lower priority. In that case the pager will be selected only if there
   * is no other scrollable view on the screen.
   *
   * @param node The root node to traverse from.
   * @param navigationAction The direction of the scrolling action.
   * @param pagerWithLowPriority Give the pager view a lower priority or not.
   * @return The scrollable node reached via BFS traversal.
   */
  public @Nullable AccessibilityNodeInfoCompat searchScrollableNodeFromBfs(
      @Nullable AccessibilityNodeInfoCompat node,
      NavigationAction navigationAction,
      boolean pagerWithLowPriority) {
    if (node == null) {
      return null;
    }

    final Filter<AccessibilityNodeInfoCompat> scrollableFilter =
        getScrollOrPageActionFilter(navigationAction);

    // Do the first BFS search without considering Pager role, no matter if we want to give pager a
    // lower priority or not. For the case pagerWithLowPriority==true, it only allows to get a pager
    // by the first search. The result will be used if we cannot find other scrollable nodes by
    // following steps, that also means the result we find here is the only scrollable node on the
    // screen.
    AccessibilityNodeInfoCompat result =
        AccessibilityNodeInfoUtils.searchFromBfs(node, scrollableFilter);
    if (result == null) {
      // No scrollable view on the screen.
      return null;
    }

    MaxSizeNodeAccumulator maxSizeNodeAccumulator;
    if (pagerWithLowPriority) {
      if (Role.getRole(result) == Role.ROLE_PAGER) {
        // Since we prefer to not select a pager, give null for the node area filter as a initial
        // value.
        maxSizeNodeAccumulator =
            new MaxSizeNodeAccumulator(
                null,
                scrollableFilter.and(Filter.node((item) -> Role.getRole(item) != Role.ROLE_PAGER)));
      } else {
        maxSizeNodeAccumulator =
            new MaxSizeNodeAccumulator(
                result,
                scrollableFilter.and(Filter.node((item) -> Role.getRole(item) != Role.ROLE_PAGER)));
      }
    } else {
      maxSizeNodeAccumulator = new MaxSizeNodeAccumulator(result, scrollableFilter);
    }

    AccessibilityNodeInfoUtils.searchFromBfs(
        node, Filter.node((item) -> false), maxSizeNodeAccumulator);
    if (maxSizeNodeAccumulator.maximumScrollableNode == null) {
      return result;
    }

    return maxSizeNodeAccumulator.maximumScrollableNode;
  }

  /**
   * Callback to be invoked after scroll action is performed in {@link
   * FocusProcessorForLogicalNavigation}. It caches some information to be used when handling the
   * result scroll event.
   */
  private static final class AutoScrollCallback {

    private final FocusProcessorForLogicalNavigation parent;
    private final NavigationAction sourceAction;
    private final AccessibilityNodeInfoCompat pivot;

    private boolean assumeScrollSuccess;

    private @Nullable IndexedRowMove indexedRowMove;
    private @Nullable Runnable indexedCheck;
    private @Nullable EventId indexedOrigin;
    private boolean indexedWoken;
    private boolean indexedRevealRequested;
    private boolean wrapAroundScroll;
    private int wrapScrollAction;
    private boolean wrapToStart;
    private int wrapScrollSteps;
    private String wrapEdgeSignature = "";

    AutoScrollCallback(
        FocusProcessorForLogicalNavigation parent,
        NavigationAction sourceAction,
        @NonNull AccessibilityNodeInfoCompat pivot) {
      this(parent, sourceAction, pivot, false);
    }

    AutoScrollCallback(
        FocusProcessorForLogicalNavigation parent,
        NavigationAction sourceAction,
        @NonNull AccessibilityNodeInfoCompat pivot,
        boolean assumeScrollSuccess) {
      this.parent = parent;
      this.sourceAction = sourceAction;
      this.pivot = pivot;
      this.assumeScrollSuccess = assumeScrollSuccess;
      // The scroll before this one has sent all the events it will send before this one's.
      parent.checkOneEventScroll();
      // Each callback is created as its scroll starts. See listStillMoving().
      parent.lastAutoScrollUptime = SystemClock.uptimeMillis();
      parent.scrollNavigationSerial = parent.navigationSerial;
      parent.priorRange = sourceAction.autoScrollAttempt > 0 ? parent.observedRange : null;
      parent.observedRange = null;
      parent.observedRangeChange = false;
      parent.scrollStartEventCount = scrollEventCount;
      parent.scrollStartDeltaSumY = scrollDeltaSumY;
      parent.listSettled = false;
      parent.lastScrollWasJump = false;
      parent.scrollActionReturnedUptime = Long.MAX_VALUE;
      noteScrollWindow(pivot.getWindowId());
      pivot.getBoundsInScreen(parent.pivotBoundsAtScrollStart);
      parent.scrollOfOneEventList = false;
      parent.oneEventScrollList = null;
      parent.scrollStartedQuiet =
          isPageQuietToLearn(SystemClock.uptimeMillis(), lastScrollEventUptime);
      // The swipe's first scroll reads the starting row; later scrolls of the swipe keep it, as
      // their pivot may since show another row.
      if (sourceAction.autoScrollAttempt == 0) {
        parent.swipePivotRow =
            (sourceAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
                    && sourceAction.targetType == NavigationTarget.TARGET_DEFAULT)
                ? rowOf(pivot)
                : null;
      }
      countScrollAction();
    }

    public void onAutoScrolled(
        @NonNull AccessibilityNodeInfoCompat scrolledNode,
        EventId eventId,
        int scrollDeltaX,
        int scrollDeltaY) {
      if (wrapAroundScroll) {
        parent.handleWrapAroundScrolled(scrolledNode, this, eventId, scrollDeltaX, scrollDeltaY);
        clear();
        return;
      }

      final NavigationAction navigationAction =
          provideNavigationActionByScrollDelta(scrollDeltaX, scrollDeltaY);

      LogUtils.d(
          TAG,
          "AutoScrollCallback onAutoScrolled, eventId="
              + eventId
              + ",navigationAction="
              + navigationAction);

      switch (sourceAction.actionType) {
        case NavigationAction.DIRECTIONAL_NAVIGATION -> {
          if (sourceAction.targetType == NavigationTarget.TARGET_DEFAULT) {
            parent.handleViewAutoScrolledForDirectionalNavigationWithDefaultTarget(
                scrolledNode, pivot, navigationAction, eventId);
          } else if (NavigationTarget.isMacroGranularity(sourceAction.targetType)) {
            parent.handleViewAutoScrolledForDirectionalNavigationWithMacroGranularityTarget(
                scrolledNode, navigationAction, eventId);
          } else if (sourceAction.targetType == TARGET_SEARCH) {
            parent.handleViewAutoScrolledForDirectionalNavigationWithScreenSearchTarget(
                scrolledNode, navigationAction, eventId);
          } else if (TableNavigation.isNativeTableGranularity(sourceAction.targetType)) {
            TableNavigation tableNavigation =
                new TableNavigation(navigationAction, scrolledNode, parent.focusFinder, eventId);
            parent.handleViewScrolledForTableNavigationAction(tableNavigation, pivot);
          }
        }
        case NavigationAction.SCROLL_FORWARD, NavigationAction.SCROLL_BACKWARD ->
            parent.handleViewScrolledForScrollNavigationAction(
                scrolledNode, navigationAction, eventId);
        default -> {}
      }
      clear();
    }

    private NavigationAction provideNavigationActionByScrollDelta(
        int scrollDeltaX, int scrollDeltaY) {
      final NavigationAction.Builder builder = NavigationAction.Builder.copy(sourceAction);
      builder.setIsPrevScrolled(false);
      if (scrollDeltaX != DELTA_UNDEFINED && scrollDeltaX != 0) {
        builder.setPrevScrollDeltaSumX(sourceAction.prevScrollDeltaSumX + scrollDeltaX);
        builder.setIsPrevScrolled(true);
      }
      if (scrollDeltaY != DELTA_UNDEFINED && scrollDeltaY != 0) {
        builder.setPrevScrollDeltaSumY(sourceAction.prevScrollDeltaSumY + scrollDeltaY);
        builder.setIsPrevScrolled(true);
      }
      return builder.build();
    }

    public void onAutoScrollFailed(@NonNull AccessibilityNodeInfoCompat nodeToScroll) {
      LogUtils.d(
          TAG,
          "AutoScrollCallback onAutoScrollFailed, assumeScrollSuccess="
              + assumeScrollSuccess
              + ",actionType="
              + NavigationAction.actionTypeToString(sourceAction.actionType));

      if (wrapAroundScroll) {
        parent.focusAfterWrapAroundScroll(nodeToScroll, this, EVENT_ID_UNTRACKED);
        clear();
        return;
      }

      if (assumeScrollSuccess) {
        onAutoScrolled(
            nodeToScroll, EVENT_ID_UNTRACKED, /* scrollDeltaX= */ 0, /* scrollDeltaY*/ 0);
        return;
      }
      switch (sourceAction.actionType) {
        case NavigationAction.DIRECTIONAL_NAVIGATION -> {
          if (TableNavigation.isNativeTableGranularity(sourceAction.targetType)) {
            TableNavigation tableNavigation =
                new TableNavigation(
                    sourceAction, nodeToScroll, parent.focusFinder, EVENT_ID_UNTRACKED);
            parent.handleViewAutoScrollFailedForTableNavigationAction(tableNavigation);
          } else {
            parent.handleViewAutoScrollFailedForDirectionalNavigationAction(
                nodeToScroll, sourceAction);
          }
        }
        default -> {}
      }
      clear();
    }

    public boolean assumeScrollSuccess() {
      return assumeScrollSuccess;
    }

    /** Clears assumeScrollSuccess */
    private void clear() {
      assumeScrollSuccess = false;
    }
  }

  /** Most lists whose page scroll is remembered. */
  private static final int MAX_PAGE_LISTS = 8;

  /** How far a page scroll moved each of the lists measured last. Main thread. */
  private static final LinkedHashMap<AccessibilityNodeInfoCompat, Integer> pages =
      new LinkedHashMap<>(MAX_PAGE_LISTS, 0.75f, /* accessOrder= */ true) {
        @Override
        protected boolean removeEldestEntry(
            Map.Entry<AccessibilityNodeInfoCompat, Integer> eldest) {
          return size() > MAX_PAGE_LISTS;
        }
      };

  /** Counts the scroll actions performed for navigation and scrolling ahead. Main thread. */
  private static int scrollActionCount;

  static int scrollActionCount() {
    return scrollActionCount;
  }

  static void countScrollAction() {
    scrollActionCount++;
  }

  /**
   * Returns whether enough quiet time has elapsed since {@code lastScrollEvent} to trust that a
   * smooth-scrolling list has emitted all of its {@code TYPE_VIEW_SCROLLED} deltas for a page.
   */
  @VisibleForTesting
  static boolean isPageQuietToLearn(long now, long lastScrollEvent) {
    return now - lastScrollEvent >= SHOW_QUIET_MS;
  }

  /**
   * Learns the list's page size only once no scroll event has arrived for {@link #SHOW_QUIET_MS}.
   * {@link #trackScroll} exits after {@link #LIST_STOPPED_MS} so focus search stays fast, while
   * smooth-scrolling lists emit {@code TYPE_VIEW_SCROLLED} events every ~100 ms; deferring
   * {@link #learnPage} avoids locking in an incomplete first-event delta without delaying focus.
   */
  void scheduleLearnPageWhenQuiet(
      AccessibilityNodeInfoCompat list,
      int startDeltaSum,
      boolean quietAtStart,
      int actionCountAtStart,
      long scrollStartUptime) {
    if (!quietAtStart || scrollActionCount != actionCountAtStart) {
      return;
    }
    long now = SystemClock.uptimeMillis();
    if (isPageQuietToLearn(now, lastScrollEventUptime)) {
      learnPage(
          list,
          Math.abs(scrollDeltaSumY - startDeltaSum),
          /* quietAtStart= */ true,
          scrollActionCount != actionCountAtStart);
      return;
    }
    if (now - scrollStartUptime >= SHOW_MAX_WAIT_MS) {
      return;
    }
    earlyScrollCheckHandler.postDelayed(
        () ->
            scheduleLearnPageWhenQuiet(
                list, startDeltaSum, quietAtStart, actionCountAtStart, scrollStartUptime),
        SHOW_CHECK_MS);
  }

  /**
   * Records how far one page scroll of {@code list} moved it, {@code px} from its scroll events,
   * when the measurement can be trusted: the list was still when the scroll started ({@code
   * quietAtStart}), no other scroll started before its events ended ({@code otherScrollSince}), the
   * page is between half the list's height and its height, and the list can still scroll both ways.
   * The largest such page of the list is kept, as a page measured too short lets scrolling ahead
   * move the focused item off screen. A list whose page moved the focused item off screen is never
   * learned again (see {@link #distrustPage}).
   */
  static void learnPage(
      AccessibilityNodeInfoCompat list, int px, boolean quietAtStart, boolean otherScrollSince) {
    Rect bounds = new Rect();
    list.getBoundsInScreen(bounds);
    if (!isReliablePage(px, bounds.height(), quietAtStart, otherScrollSince)) {
      LogUtils.d(
          TAG,
          "Page of %d px not learned: list %d px tall, still at start %b, other scroll %b.",
          px,
          bounds.height(),
          quietAtStart,
          otherScrollSince);
      return;
    }
    Integer known = pages.get(list);
    if (known != null
        && (known == PAGE_NOT_MEASURABLE
            || (known >= px && sameHeight(pageHeights.get(list), bounds.height())))) {
      return;
    }
    // A page that reached the list's start or end can be shorter than a full one.
    if (!list.refresh()
        || !(AccessibilityNodeInfoUtils.supportsAction(
                list, AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD)
            || AccessibilityNodeInfoUtils.supportsAction(
                list, AccessibilityActionCompat.ACTION_SCROLL_DOWN.getId()))
        || !(AccessibilityNodeInfoUtils.supportsAction(
                list, AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD)
            || AccessibilityNodeInfoUtils.supportsAction(
                list, AccessibilityActionCompat.ACTION_SCROLL_UP.getId()))) {
      LogUtils.d(TAG, "Page of %d px not learned: the list is at its start or end.", px);
      return;
    }
    pages.put(list, px);
    pageHeights.put(list, bounds.height());
    LogUtils.d(TAG, "Learned a page of %d px for the list %d px tall.", px, bounds.height());
  }

  /**
   * Returns whether a measured page of {@code px} for a list {@code listHeight} tall is usable. A
   * page under half the list's height is taken to be measured in other units than pixels: the scroll
   * deltas of a Compose lazy list in FastSM added up to 1 or 2 for a page of a 2030 px list.
   */
  @VisibleForTesting
  static boolean isReliablePage(
      int px, int listHeight, boolean quietAtStart, boolean otherScrollSince) {
    return px > 0
        && px <= listHeight
        && px * 2 >= listHeight
        && quietAtStart
        && !otherScrollSince;
  }

  /** Marks a list in {@link #pages} whose page the scroll deltas don't measure. */
  private static final int PAGE_NOT_MEASURABLE = -1;

  /** Returns how far a page scroll moves {@code list}, or 0 if that isn't known. */
  static int learnedPage(AccessibilityNodeInfoCompat list) {
    Integer page = pages.get(list);
    if (page == null || page < 0) {
      return 0;
    }
    // A page learned while the list had another height, such as with the keyboard up, is wrong now.
    Rect bounds = new Rect();
    list.getBoundsInScreen(bounds);
    return sameHeight(pageHeights.get(list), bounds.height()) ? page : 0;
  }

  /** The heights of the lists in {@link #pages} when their pages were learned. Main thread. */
  private static final LinkedHashMap<AccessibilityNodeInfoCompat, Integer> pageHeights =
      new LinkedHashMap<>(MAX_PAGE_LISTS, 0.75f, /* accessOrder= */ true) {
        @Override
        protected boolean removeEldestEntry(
            Map.Entry<AccessibilityNodeInfoCompat, Integer> eldest) {
          return size() > MAX_PAGE_LISTS;
        }
      };

  /** Whether a list {@code height} px tall has the {@code learned} height, within 5%. */
  @VisibleForTesting
  static boolean sameHeight(@Nullable Integer learned, int height) {
    return learned != null && Math.abs(learned - height) * 20 <= Math.max(learned, height);
  }

  /**
   * Stops learning pages for {@code list}, after a page that scrolling ahead expected to leave the
   * focused item on screen moved it off: the list's scroll deltas don't measure its page.
   */
  static void distrustPage(AccessibilityNodeInfoCompat list) {
    Integer known = pages.put(list, PAGE_NOT_MEASURABLE);
    Rect bounds = new Rect();
    list.getBoundsInScreen(bounds);
    pageHeights.put(list, bounds.height());
    if (known == null || known != PAGE_NOT_MEASURABLE) {
      LogUtils.d(TAG, "Not learning pages of this list again: a page moved the focused item off.");
    }
  }

  /** Forgets the page learned for {@code list}. */
  static void forgetPage(AccessibilityNodeInfoCompat list) {
    pages.remove(list);
    pageHeights.remove(list);
  }

}
