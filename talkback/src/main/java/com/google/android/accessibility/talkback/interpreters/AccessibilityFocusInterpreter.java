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

package com.google.android.accessibility.talkback.interpreters;

import static android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED;
import static com.google.android.accessibility.talkback.Interpretation.Touch.Action.LIFT;

import android.content.Context;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.FocusEventSource;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.TouchInteractionMonitor;
import com.google.android.accessibility.talkback.Interpretation;
import com.google.android.accessibility.talkback.Interpretation.ManualScroll;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.actor.ImageCaptioner;
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics;
import com.google.android.accessibility.talkback.compositor.AccessibilityFocusEventInterpretation;
import com.google.android.accessibility.talkback.compositor.AccessibilityFocusEventInterpreter;
import com.google.android.accessibility.talkback.compositor.Compositor;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.focusmanagement.ColumnWrap;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForScreenStateChange;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.TypingMethod;
import com.google.android.accessibility.talkback.focusmanagement.HomeScreenPages;
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget;
import com.google.android.accessibility.talkback.focusmanagement.action.NavigationAction;
import com.google.android.accessibility.talkback.focusmanagement.action.TouchExplorationAction;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenState;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenStateMonitor;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenStateMonitor.ScreenStateChangeListener;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.TouchExplorationInterpreter.TouchExplorationActionListener;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionRecord;
import com.google.android.accessibility.talkback.focusmanagement.record.NodePathDescription;
import com.google.android.accessibility.talkback.interpreters.InputFocusInterpreter.TargetViewChangeListener;
import com.google.android.accessibility.talkback.interpreters.ManualScrollInterpreter.ManualScrollInterpretation;
import com.google.android.accessibility.talkback.interpreters.ManualScrollInterpreter.ScrolledViewChangeListener;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.BuildVersionUtils;
import com.google.android.accessibility.utils.ConcurrentNodeQueries;
import com.google.android.accessibility.utils.DisplayUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.accessibility.utils.labeling.Label;
import com.google.android.accessibility.utils.monitor.TouchMonitor;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategy.SearchDirection;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Accessibility focus event interpreter that consumes semi-interpreted events from other
 * event-interpreters, then sends completed interpretations to pipeline.
 */
public class AccessibilityFocusInterpreter
    implements AccessibilityFocusEventInterpreter,
        ScreenStateChangeListener,
        ScrolledViewChangeListener,
        TouchExplorationActionListener,
        TargetViewChangeListener {
  public static final String TAG = "A11yFocusInterp";

  // Scroll events arrive many times per second, and finding a new focus target queries the app's
  // node tree over IPC on the main thread. Waiting for scrolling to settle keeps touch responsive.
  // 100 ms matches the framework's own scroll-event grouping interval, so a shorter wait would
  // mostly fire between the grouped events of a scroll that is still moving.
  private static final long MANUAL_SCROLL_SETTLE_MS = 32;
  private static final long FAST_NATIVE_SCROLL_SETTLE_MS = 24;
  private static final long CONTENT_CHANGED_SCROLL_SETTLE_MS = 90;
  private static final long HOME_CONTENT_CHANGED_SCROLL_SETTLE_MS = 450;

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Member variables

  private final FocusProcessorForTapAndTouchExploration focusProcessorForTapAndTouchExploration;
  private final FocusProcessorForScreenStateChange focusProcessorForScreenStateChange;
  private final AccessibilityFocusMonitor accessibilityFocusMonitor;
  private final ScreenStateMonitor.State screenState;
  private final TouchMonitor touchMonitor;
  private final Context context;

  private Pipeline.@Nullable FeedbackReturner navigationFeedback;
  private boolean continuingPastMarker;

  public void setNavigationFeedback(Pipeline.FeedbackReturner feedback) {
    navigationFeedback = feedback;
  }

  static boolean isDecorativeWebMarker(AccessibilityNodeInfoCompat node) {
    if (node == null || node.isClickable() || node.isLongClickable() || node.isFocusable()
        || node.isEditable() || node.isCheckable() || node.getChildCount() != 0
        || !android.text.TextUtils.isEmpty(node.getContentDescription())) {
      return false;
    }
    CharSequence role = AccessibilityNodeInfoUtils.getChromeRole(node);
    if (!android.text.TextUtils.equals(role, "listMarker")) return false;
    CharSequence value = node.getText();
    String text = value == null ? "" : value.toString().trim();
    return text.equals("•") || text.equals("◦") || text.equals("▪");
  }

  private Pipeline.InterpretationReceiver pipelineInterpretations;
  private ActorState actorState;

  private final Handler handler = new Handler(Looper.getMainLooper());

  /** Tells the user's scroll of web content from the scrolls the page makes in response. */
  private final WebScrollSource webScrollSource = new WebScrollSource();

  /** The last scroll event of the user's scroll of web content. */
  private @Nullable ManualScrollInterpretation webScroll;
  private @Nullable AccessibilityNodeInfoCompat lastFingerScrolledWebSource;
  private long lastFingerWebScrollTime = -1;

  /**
   * Whether the page scrolled a strip that holds the focus and scrolls only sideways, after the
   * user scrolled other content.
   */
  private boolean pageScrolledFocusStrip;

  /**
   * The last strip of web content, scrolling only sideways, that the page scrolled while the user
   * scrolled other content, such as category tabs fixed below a page header.
   */
  private @Nullable AccessibilityNodeInfoCompat webStrip;

  private @Nullable ManualScrollInterpretation pendingManualScroll;
  private final Runnable handlePendingManualScroll =
      new Runnable() {
        @Override
        public void run() {
          ManualScrollInterpretation interpretation = pendingManualScroll;
          // A strip can still be moving from the page's last scroll when the user starts the next
          // one, so wait for the user's scroll until the fingers leave the screen.
          if (interpretation != null && touchMonitor.isUserTouchingScreen()) {
            handler.postDelayed(this, MANUAL_SCROLL_SETTLE_MS);
            return;
          }
          boolean stripScrolled = pageScrolledFocusStrip;
          pendingManualScroll = null;
          pageScrolledFocusStrip = false;
          if (interpretation != null) {
            handleManualScroll(interpretation, stripScrolled);
          }
        }
      };

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Construction methods

  public AccessibilityFocusInterpreter(
      Context context,
      AccessibilityFocusMonitor accessibilityFocusMonitor,
      ScreenStateMonitor.State screenState,
      TouchMonitor touchMonitor,
      TalkBackAnalytics analytics) {
    this.context = context;
    this.accessibilityFocusMonitor = accessibilityFocusMonitor;
    this.screenState = screenState;
    this.touchMonitor = touchMonitor;
    focusProcessorForTapAndTouchExploration =
        new FocusProcessorForTapAndTouchExploration(context, analytics);
    focusProcessorForScreenStateChange =
        new FocusProcessorForScreenStateChange(accessibilityFocusMonitor);
  }

  public void performSplitTap(EventId eventId) {
    if (!focusProcessorForTapAndTouchExploration.performSplitTap(eventId)) {
      // Check whether the FocusProcessorForTapAndTouchExploration#performSplitTap succeeds.
      // TODO: Split-tap should be activated everywhere, not just IME.
      // If FocusProcessorForTapAndTouchExploration#performSplitTap returns false (
      // support the Text-Entry-Key for lift-to-type, we should enable this.
      if (FeatureSupport.supportSplitTapEverywhere()
          && FeatureFlagReader.splitTapEverywhere(context)) {
        performClick(eventId);
      }
    }
  }

  private void performClick(EventId eventId) {
    AccessibilityNodeInfoCompat currentA11yFocusedNode =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (currentA11yFocusedNode != null) {
      pipelineInterpretations.input(
          eventId, /* event= */ null, Interpretation.Touch.create(LIFT, currentA11yFocusedNode));
    }
  }

  public void setPipeline(Pipeline.InterpretationReceiver pipeline) {
    this.pipelineInterpretations = pipeline;
    this.focusProcessorForTapAndTouchExploration.setInterpretationReceiver(pipeline);
    focusProcessorForScreenStateChange.setPipeline(pipeline);
  }

  public void setActorState(ActorState actorState) {
    this.actorState = actorState;
    focusProcessorForTapAndTouchExploration.setActorState(actorState);
    focusProcessorForScreenStateChange.setActorState(actorState);
  }

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Dispatches user actions

  /** Called by TouchExplorationInterpreter. */
  @Override
  public boolean onTouchExplorationAction(TouchExplorationAction action, EventId eventId) {
    LogUtils.d(TAG, "User action: %s", action);
    return focusProcessorForTapAndTouchExploration.onTouchExplorationAction(action, eventId);
  }

  public void cancelDirectKeyboardTouch(long eventTime, int removedWindowId) {
    focusProcessorForTapAndTouchExploration.cancelDirectKeyboardTouch(eventTime, removedWindowId);
  }

  public void onDirectKeyboardTouchDown() {
    focusProcessorForTapAndTouchExploration.onDirectKeyboardTouchDown();
  }

  public void onContinuedGestureTouchDown(long eventTime) {
    focusProcessorForTapAndTouchExploration.onContinuedGestureTouchDown(eventTime);
  }

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // Notifies changes from framework

  /** Called by {@link ScreenStateMonitor}. */
  @Override
  public boolean onScreenStateChanged(ScreenState screenState, EventId eventId) {
    return focusProcessorForScreenStateChange.onScreenStateChanged(screenState, eventId);
  }

  /** Event-interpreter function, called by {@link ManualScrollInterpreter}. */
  @Override
  public void onManualScroll(ManualScrollInterpretation interpretation) {
    if (FormFactorUtils.isAndroidWear()) {
      handleManualScroll(interpretation, /* stripScrolled= */ false);
      return;
    }
    if (onWebScroll(interpretation)) {
      return;
    }
    if (!touchMonitor.isUserTouchingScreen() && isRecentAutoScrollWithoutNewTouch(500L)) {
      return;
    }
    if (pendingManualScroll == null
        || interpretation.scrolledHoldsFocus()
        || !pendingManualScroll.scrolledHoldsFocus()) {
      pendingManualScroll =
          ManualScrollInterpretation.create(
              interpretation.eventId(),
              AccessibilityEvent.obtain(interpretation.event()),
              interpretation.direction(),
              interpretation.scrolledHoldsFocus());
    }
    schedulePendingManualScroll();
  }

  @Override
  public boolean onManualWebScroll(ManualScrollInterpretation interpretation) {
    AccessibilityNodeInfoCompat scrolled =
        AccessibilityEventUtils.sourceCompat(interpretation.event());
    // A sideways strip needs the saved path to tell whether it holds focus. Other finger-driven
    // web scrolls determine that from live ancestry during recovery, without blocking this event
    // on the independent path capture. Keyboard, native and Wear scrolls keep their old handling.
    return !FormFactorUtils.isAndroidWear()
        && WebScrollFocus.isWebContent(scrolled)
        && !WebScrollFocus.scrollsOnlySideways(scrolled)
        && isUserScroll(interpretation)
        && onWebScroll(interpretation);
  }

  private boolean isRecentAutoScrollWithoutNewTouch(long windowMs) {
    long latestAutoScroll = latestAutoScrollTime(windowMs);
    if (latestAutoScroll < 0L) {
      return false;
    }
    return isAutoScrollBlockingManualTouch(
        latestAutoScroll, touchMonitor.getTouchStartTime(), SystemClock.uptimeMillis(), windowMs);
  }

  static boolean isAutoScrollBlockingManualTouch(
      long autoScrollTimeMs, long touchStartTimeMs, long nowMs, long windowMs) {
    if (autoScrollTimeMs <= 0L || nowMs < autoScrollTimeMs || (nowMs - autoScrollTimeMs) >= windowMs) {
      return false;
    }
    return touchStartTimeMs <= autoScrollTimeMs;
  }

  private long latestAutoScrollTime(long windowMs) {
    if (actorState == null || actorState.getScrollerState() == null) {
      return -1L;
    }
    long nowMs = SystemClock.uptimeMillis();
    long latest = -1L;
    com.google.android.accessibility.utils.output.ScrollActionRecord active =
        actorState.getScrollerState().get();
    if (active != null && (nowMs - active.autoScrolledTime) < windowMs) {
      latest = active.autoScrolledTime;
    }
    com.google.android.accessibility.utils.output.ScrollActionRecord finished =
        actorState.getScrollerState().getFinishedScrollActionRecord();
    if (finished != null && (nowMs - finished.autoScrolledTime) < windowMs) {
      latest = Math.max(latest, finished.autoScrolledTime);
    }
    return latest;
  }

  private void schedulePendingManualScroll() {
    cancelWebFocusRecovery();
    handler.removeCallbacks(handlePendingManualScroll);
    handler.postDelayed(
        handlePendingManualScroll, getManualScrollSettleDelayMs(true));
  }

  private long getManualScrollSettleDelayMs(boolean checkTouch) {
    if (pendingManualScroll != null
        && pendingManualScroll.event().getEventType()
            == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
      if (isHomeScreenHorizontalScroll(pendingManualScroll.event())) {
        return HOME_CONTENT_CHANGED_SCROLL_SETTLE_MS;
      }
      return CONTENT_CHANGED_SCROLL_SETTLE_MS;
    }
    if (useFastManualScroll() && (!checkTouch || !touchMonitor.isUserTouchingScreen())) {
      return FAST_NATIVE_SCROLL_SETTLE_MS;
    }
    return MANUAL_SCROLL_SETTLE_MS;
  }

  private boolean useFastManualScroll() {
    return pendingManualScroll != null
        && pendingManualScroll != webScroll
        && pendingManualScroll.scrolledHoldsFocus();
  }

  private boolean isHomeScreenHorizontalScroll(@Nullable AccessibilityEvent event) {
    if (event == null || context == null) {
      return false;
    }
    if (!HomeScreenPages.isHomePackage(context, event.getPackageName())) {
      return false;
    }
    if (event.getMaxScrollX() > 0 && event.getMaxScrollY() <= 0) {
      return true;
    }
    AccessibilityNodeInfoCompat source = AccessibilityEventUtils.sourceCompat(event);
    if (source == null) {
      return false;
    }
    if (Role.getRole(source) == Role.ROLE_PAGER) {
      return true;
    }
    boolean canScrollHorizontally =
        AccessibilityNodeInfoUtils.supportsAction(
                source, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_LEFT.getId())
            || AccessibilityNodeInfoUtils.supportsAction(
                source, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_RIGHT.getId())
            || AccessibilityNodeInfoUtils.supportsAction(
                source, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_LEFT.getId())
            || AccessibilityNodeInfoUtils.supportsAction(
                source, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_RIGHT.getId());
    boolean canScrollVertically =
        AccessibilityNodeInfoUtils.supportsAction(
                source, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_UP.getId())
            || AccessibilityNodeInfoUtils.supportsAction(
                source, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_DOWN.getId())
            || AccessibilityNodeInfoUtils.supportsAction(
                source, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_UP.getId())
            || AccessibilityNodeInfoUtils.supportsAction(
                source, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_DOWN.getId());
    return canScrollHorizontally && !canScrollVertically;
  }

  public void onTouchInteractionEnded() {
    if (pendingManualScroll != null) {
      handler.removeCallbacks(handlePendingManualScroll);
      handler.postDelayed(
          handlePendingManualScroll, getManualScrollSettleDelayMs(false));
    }
  }

  private boolean onWebScroll(ManualScrollInterpretation interpretation) {
    AccessibilityNodeInfoCompat scrolled =
        AccessibilityEventUtils.sourceCompat(interpretation.event());
    if (scrolled == null || !WebScrollFocus.isWebContent(scrolled)) {
      return false;
    }
    @WebScrollSource.Kind
    int kind = webScrollSource.onScroll(scrolled, touchMonitor.getTouchStartTime());
    if (kind == WebScrollSource.USER_START) {
      webScroll = null;
    } else if (kind == WebScrollSource.PAGE_SIDEWAYS && !webScrollSource.userScrollIsSideways()) {
      webStrip = scrolled;
    }
    if (kind == WebScrollSource.USER_START || kind == WebScrollSource.USER) {
      if (isUserScroll(interpretation)) {
        long time = interpretation.event().getEventTime();
        lastFingerWebScrollTime = scrolled.equals(lastFingerScrolledWebSource)
            ? Math.max(lastFingerWebScrollTime, time) : time;
        lastFingerScrolledWebSource = AccessibilityNodeInfoCompat.obtain(scrolled);
        if (actorState != null && actorState.getFocusHistory() != null) {
          actorState.getFocusHistory().onManualWebScroll(scrolled.getWindowId(), time);
        }
      }
      // Copy the event, because the framework may recycle it after dispatch.
      webScroll =
          ManualScrollInterpretation.create(
              interpretation.eventId(),
              AccessibilityEvent.obtain(interpretation.event()),
              interpretation.direction(),
              interpretation.scrolledHoldsFocus());
    } else if (webScroll != null
        && interpretation.scrolledHoldsFocus()
        && kind == WebScrollSource.PAGE_SIDEWAYS) {
      // The page moved the strip that holds the focus. Check the user's scroll again.
      pageScrolledFocusStrip = true;
    } else {
      // Another scroll that the page made, which leaves the focus where it was.
      return true;
    }
    pendingManualScroll = webScroll;
    schedulePendingManualScroll();
    return true;
  }

  private void handleManualScroll(
      ManualScrollInterpretation interpretation, boolean stripScrolled) {
    boolean allowUnstableHomeScroll =
        isHomeScreenHorizontalScroll(interpretation.event())
            && screenState.getStableScreenState() != null
            && screenState.getStableScreenState().getActiveWindow() != null
            && screenState.getStableScreenState().getActiveWindow().getId()
                == interpretation.event().getWindowId();
    if (!screenState.areMainWindowsStable() && !allowUnstableHomeScroll) {
      LogUtils.w(
          TAG,
          "onScrollEvent return due to windows are not stable and the focus will"
              + " be handled by onScreenStateChanged after main windows are stable.");
      return;
    }

    AccessibilityNodeInfoCompat currentA11yFocusedNode =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (actorState != null
        && !FormFactorUtils.isAndroidWear()
        && startWebFocusRecovery(interpretation, currentA11yFocusedNode, stripScrolled)) {
      return;
    }
    if (!FormFactorUtils.isAndroidWear() && isRecentAutoScrollWithoutNewTouch(500L)) {
      return;
    }
    if (!FormFactorUtils.isAndroidWear() && actorState != null) {
      FocusActionRecord lastFocus = actorState.getFocusHistory().getLastFocusActionRecord();
      if (lastFocus != null
          && lastFocus.getActionTime() > interpretation.event().getEventTime()
          && lastFocus.getExtraInfo().sourceAction != FocusActionInfo.MANUAL_SCROLL
          && lastFocus.getFocusedNode().getWindowId() == interpretation.event().getWindowId()) {
        return;
      }
    }
    moveFocusFromScrolledOutNode(interpretation, currentA11yFocusedNode);
  }

  private void moveFocusFromScrolledOutNode(
      ManualScrollInterpretation interpretation,
      @Nullable AccessibilityNodeInfoCompat currentA11yFocusedNode) {
    AccessibilityNodeInfoCompat source = null;
    boolean feedTurn = false;
    if (com.google.android.accessibility.utils.TikTokAccessibilityHelper
        .isTikTokPackage(interpretation.event().getPackageName())) {
      source = AccessibilityEventUtils.sourceCompat(interpretation.event());
      feedTurn = source != null
          && com.google.android.accessibility.talkback.focusmanagement.TikTokFeed
              .isVerticalPageTurn(source, interpretation.event())
          && (currentA11yFocusedNode == null || currentA11yFocusedNode.equals(source)
              || AccessibilityNodeInfoUtils.hasAncestor(currentA11yFocusedNode, source));
    }
    if (!feedTurn && !shouldMoveFocus(currentA11yFocusedNode, interpretation.direction())) {
      return;
    }
    if (!feedTurn && !FormFactorUtils.isAndroidWear() && currentA11yFocusedNode != null) {
      if (actorState == null) {
        return;
      }
      AccessibilityNodeInfoCompat scrolled =
          AccessibilityEventUtils.sourceCompat(interpretation.event());
      if (scrolled != null && !BuildVersionUtils.isAtLeastOMR1()) {
        scrolled.refresh();
      }
      NodePathDescription focusPath =
          actorState.getFocusHistory().getLastFocusAncestorIdentityPath();
      if (focusPath == null || !focusPath.containsNodeByHashAndIdentity(scrolled)) {
        return;
      }
    }

    @SearchDirection
    int focusDirection =
        isHomeScreenHorizontalScroll(interpretation.event())
            ? TraversalStrategy.SEARCH_FOCUS_FORWARD
            : interpretation.direction();
    ManualScroll.Builder builder =
        ManualScroll.builder()
            .setDirection(focusDirection)
            .setScreenState(screenState.getStableScreenState());
    if (FormFactorUtils.isAndroidWear()) {
      builder.setCurrentFocusedNode(currentA11yFocusedNode);
    }

    pipelineInterpretations.input(interpretation.eventId(), interpretation.event(), builder.build());
  }

  private static final long WEB_FOCUS_RECOVERY_SLICE_MS = 16;

  private static final long WEB_FOCUS_RECOVERY_TIME_LIMIT_MS = 500;

  private @Nullable WebFocusRecovery webFocusRecovery;
  private @Nullable Future<Boolean> webFocusRecoveryWork;

  private @Nullable ManualScrollInterpretation webFocusRecoveryScroll;

  private long webFocusRecoveryStartTime;

  private long webFocusRecoveryFocusTime;

  private final Runnable continueWebFocusRecovery =
      () -> runWebFocusRecovery(/* yieldToInput= */ true);

  private boolean startWebFocusRecovery(
      ManualScrollInterpretation interpretation,
      @Nullable AccessibilityNodeInfoCompat focus,
      boolean stripScrolled) {
    boolean forward = interpretation.direction() != TraversalStrategy.SEARCH_FOCUS_BACKWARD;
    boolean focusLost = focus == null || Role.getRole(focus) == Role.ROLE_WEB_VIEW;
    if (focusLost) {
      AccessibilityNodeInfoCompat scrolled =
          AccessibilityEventUtils.sourceCompat(interpretation.event());
      if (scrolled == null || !WebScrollFocus.isWebContent(scrolled)) {
        return false;
      }
      if (!isUserScroll(interpretation, scrolled)) {
        return true;
      }
      FocusActionRecord record = actorState.getFocusHistory().getLastFocusActionRecord();
      AccessibilityNodeInfoCompat lastFocused =
          (record != null && WebInterfaceUtils.supportsWebActions(record.getFocusedNode()))
              ? record.getFocusedNode()
              : null;
      startWebFocusRecovery(
          interpretation,
          new WebFocusRecovery(
              null,
              lastFocused,
              scrolled,
              /* leftBehind= */ true,
              forward,
              stripIn(scrolled),
              /* focusMoved= */ true));
      return true;
    }
    AccessibilityNodeInfoCompat scrolled =
        AccessibilityEventUtils.sourceCompat(interpretation.event());
    if (scrolled == null || !WebInterfaceUtils.supportsWebActions(focus)) {
      return false;
    }
    if (!isUserScroll(interpretation, scrolled)) {
      return WebScrollFocus.isWebContent(scrolled);
    }
    Rect focusBounds = new Rect();
    focus.getBoundsInScreen(focusBounds);
    Rect scrolledBounds = new Rect();
    scrolled.getBoundsInScreen(scrolledBounds);
    boolean leftBehind = stripScrolled || !focus.isVisibleToUser();
    AccessibilityNodeInfoCompat strip = stripIn(scrolled);
    boolean focusMoved = focusMovedSinceFocused(focus, focusBounds);
    boolean underStrip = false;
    if (strip != null && focusMoved) {
      Rect stripBounds = new Rect();
      strip.getBoundsInScreen(stripBounds);
      underStrip = WebScrollFocus.isUnderFixedStrip(focusBounds, scrolledBounds, stripBounds);
    }
    if (!leftBehind && !underStrip && !WebScrollFocus.isOutside(focusBounds, scrolledBounds)) {
      return true;
    }
    startWebFocusRecovery(
        interpretation,
        new WebFocusRecovery(focus, null, scrolled, leftBehind, forward, strip, focusMoved,
            readyAncestorsFor(focus)));
    return true;
  }

  /**
   * The ready ancestors of the focus, for the recovery's optional parallel ancestor check.
   * Meridian does not port the ready-ancestor capture (Meridian 44e901fa7), so this is always
   * empty and the recovery takes its serial walk.
   */
  private List<AccessibilityNodeInfoCompat> readyAncestorsFor(AccessibilityNodeInfoCompat focus) {
    return Collections.emptyList();
  }

  private @Nullable AccessibilityNodeInfoCompat stripIn(AccessibilityNodeInfoCompat scrolled) {
    return (webStrip != null && webStrip.getWindowId() == scrolled.getWindowId())
        ? webStrip
        : null;
  }

  private boolean focusMovedSinceFocused(AccessibilityNodeInfoCompat focus, Rect focusBounds) {
    FocusActionRecord record = actorState.getFocusHistory().getLastFocusActionRecord();
    if (record == null || !record.getFocusedNode().equals(focus)) {
      return false;
    }
    Rect then = new Rect();
    record.getFocusedNode().getBoundsInScreen(then);
    return !then.equals(focusBounds);
  }

  private void startWebFocusRecovery(
      ManualScrollInterpretation interpretation, WebFocusRecovery recovery) {
    cancelWebFocusRecovery();
    webFocusRecovery = recovery;
    webFocusRecoveryScroll = interpretation;
    webFocusRecoveryStartTime = SystemClock.uptimeMillis();
    webFocusRecoveryFocusTime = lastFocusActionTime();
    webFocusRecoveryWork = recovery.startInBackground(
        webFocusRecoveryStartTime + WEB_FOCUS_RECOVERY_TIME_LIMIT_MS);
    runWebFocusRecovery(/* yieldToInput= */ true);
  }

  private void runWebFocusRecovery(boolean yieldToInput) {
    WebFocusRecovery recovery = webFocusRecovery;
    ManualScrollInterpretation interpretation = webFocusRecoveryScroll;
    if (recovery == null || interpretation == null) {
      return;
    }
    handler.removeCallbacks(continueWebFocusRecovery);
    if (lastFocusActionTime() != webFocusRecoveryFocusTime) {
      cancelWebFocusRecovery();
      return;
    }
    Future<Boolean> work = webFocusRecoveryWork;
    if (work != null) {
      if (!work.isDone()) {
        if (!yieldToInput) {
          cancelWebFocusRecovery();
          return;
        }
        if (SystemClock.uptimeMillis() - webFocusRecoveryStartTime
            >= WEB_FOCUS_RECOVERY_TIME_LIMIT_MS) {
          LogUtils.w(TAG, "Stopped waiting for the web scroll recovery at its time limit");
          cancelWebFocusRecovery();
          return;
        }
        handler.postDelayed(continueWebFocusRecovery, WEB_FOCUS_RECOVERY_SLICE_MS);
        return;
      }
      try {
        if (!work.get(0, TimeUnit.MILLISECONDS)) {
          cancelWebFocusRecovery();
          return;
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        cancelWebFocusRecovery();
        return;
      } catch (ExecutionException | CancellationException | TimeoutException e) {
        LogUtils.w(TAG, "Web scroll recovery did not finish: %s", e);
        cancelWebFocusRecovery();
        return;
      }
    } else {
      long sliceEnd = SystemClock.uptimeMillis() + WEB_FOCUS_RECOVERY_SLICE_MS;
      while (!recovery.step()) {
        long now = SystemClock.uptimeMillis();
        if (now - webFocusRecoveryStartTime >= WEB_FOCUS_RECOVERY_TIME_LIMIT_MS) {
          LogUtils.w(TAG, "Stopped the search for a web item in view at its time limit");
          recovery.stop();
          break;
        }
        if (!yieldToInput) {
          cancelWebFocusRecovery();
          return;
        }
        if (now >= sliceEnd) {
          // Posted behind the motion events and other messages that arrived meanwhile.
          handler.post(continueWebFocusRecovery);
          return;
        }
      }
    }
    webFocusRecoveryWork = null;
    webFocusRecovery = null;
    webFocusRecoveryScroll = null;
    if (!screenState.areMainWindowsStable()
        || lastFocusActionTime() != webFocusRecoveryFocusTime) {
      return;
    }
    switch (recovery.outcome()) {
      case WebFocusRecovery.FOUND -> {
        boolean focused = pipelineInterpretations.input(
              interpretation.eventId(),
              interpretation.event(),
              ManualScroll.builder()
                  .setDirection(interpretation.direction())
                  .setScreenState(screenState.getStableScreenState())
                  .setWebItemInView(recovery.item())
                  .build());
        if (focused && webScroll == interpretation) {
          // Focusing the item may make its carousel scroll it sideways into view. That is
          // not another reason to recover this already-handled vertical scroll.
          webScroll = null;
          pageScrolledFocusStrip = false;
        }
      }
      case WebFocusRecovery.NOTHING_IN_VIEW -> {
        LogUtils.d(TAG, "Web focus is out of view, and no item is in view");
        AccessibilityNodeInfoCompat focus =
            accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
        if (focus != null) {
          moveFocusFromScrolledOutNode(interpretation, focus);
        }
      }
      case WebFocusRecovery.NOT_WEB_SCROLL ->
          moveFocusFromScrolledOutNode(
              interpretation,
              accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false));
      default -> {}
    }
  }

  private void cancelWebFocusRecovery() {
    handler.removeCallbacks(continueWebFocusRecovery);
    if (webFocusRecovery != null) webFocusRecovery.cancelBackground();
    if (webFocusRecoveryWork != null) ConcurrentNodeQueries.cancel(webFocusRecoveryWork);
    webFocusRecoveryWork = null;
    webFocusRecovery = null;
    webFocusRecoveryScroll = null;
  }

  /** Whether manual web-scroll recovery must finish before general lost-focus recovery runs. */
  public boolean isWebScrollFocusPending() {
    return webFocusRecovery != null
        || (pendingManualScroll != null && pendingManualScroll == webScroll);
  }

  public boolean isManualScrollPending() {
    return pendingManualScroll != null;
  }

  private final java.util.ArrayDeque<Runnable> webCommands = new java.util.ArrayDeque<>();
  private final Runnable resumeWebCommands = this::resumeWebNavigation;
  private long commandDeadline;
  private @Nullable ScreenState commandScreen;

  public boolean deferWebNavigation(EventId eventId, Runnable command) {
    if ((webCommands.isEmpty() && !isWebScrollFocusPending())
        || FormFactorUtils.isAndroidWear() || !screenState.areMainWindowsStable()) return false;
    long now = SystemClock.uptimeMillis();
    if (webCommands.isEmpty()) {
      commandScreen = screenState.getStableScreenState();
      commandDeadline = now + WEB_FOCUS_RECOVERY_SLICE_MS;
      handler.post(resumeWebCommands);
    }
    webCommands.addLast(() -> {
      Performance.getInstance().onNavigationDetail(
          eventId, "web_recovery_wait_ms", SystemClock.uptimeMillis() - now);
      command.run();
    });
    return true;
  }

  private void cancelWebCommands() {
    handler.removeCallbacks(resumeWebCommands);
    commandScreen = null;
    webCommands.clear();
  }

  private void resumeWebNavigation() {
    if (!screenState.areMainWindowsStable() || commandScreen != screenState.getStableScreenState()) {
      cancelWebCommands();
      cancelWebFocusRecovery();
      return;
    }
    if (pendingManualScroll != null && pendingManualScroll == webScroll) {
      handler.removeCallbacks(handlePendingManualScroll);
      if (!touchMonitor.isUserTouchingScreen()) {
        handlePendingManualScroll.run();
      } else {
        pendingManualScroll = null;
        pageScrolledFocusStrip = false;
      }
    }
    long remaining = commandDeadline - SystemClock.uptimeMillis();
    if (remaining > 0 && webFocusRecoveryWork != null && !webFocusRecoveryWork.isDone()) {
      handler.postDelayed(resumeWebCommands, Math.min(4, remaining));
      return;
    }
    completeReadyRecovery();
    Runnable next = webCommands.pollFirst();
    if (next != null) next.run();
    if (webCommands.isEmpty()) {
      commandScreen = null;
    } else {
      handler.post(resumeWebCommands);
    }
  }

  public void finishWebScrollFocus() {
    if (!webCommands.isEmpty()) cancelWebCommands();
    if (!isWebScrollFocusPending() || FormFactorUtils.isAndroidWear()) {
      return;
    }
    if (pendingManualScroll != null && pendingManualScroll == webScroll) {
      handler.removeCallbacks(handlePendingManualScroll);
      handlePendingManualScroll.run();
    }
    completeReadyRecovery();
  }

  private void completeReadyRecovery() {
    if (webFocusRecovery != null) {
      if (webFocusRecoveryWork == null) {
        cancelWebFocusRecovery();
      } else {
        runWebFocusRecovery(/* yieldToInput= */ false);
      }
    }
  }

  /** {@link #lastFocusActionTime} for telling whether the user scrolled the page. */
  private long focusTimeForUserScroll() {
    FocusActionRecord record = actorState.getFocusHistory().getLatestFocusActionRecordIncludingPending();
    return (record == null)
        ? -1
        : WebScrollFocus.focusTimeForUserScroll(
            record.getExtraInfo().sourceAction, record.getActionTime());
  }

  private long lastFocusActionTime() {
    FocusActionRecord record = actorState.getFocusHistory().getLatestFocusActionRecordIncludingPending();
    return (record == null) ? -1 : record.getActionTime();
  }

  private boolean isUserScroll(ManualScrollInterpretation interpretation) {
    long scroll = interpretation.event().getEventTime();
    int window = interpretation.event().getWindowId();
    FocusActionRecord position = actorState.getFocusHistory().webReadingPosition(window, scroll);
    if (position != null && WebScrollFocus.isNavigationScroll(scroll, position.getActionTime(),
        TouchInteractionMonitor.isActive(), TouchInteractionMonitor.lastAppScrollGesture())) {
      return false;
    }
    return WebScrollFocus.isUserScroll(
        interpretation.event().getEventTime(),
        touchMonitor.getTouchStartTime(),
        touchMonitor.getTouchEndTime(),
        touchMonitor.isUserTouchingScreen(),
        touchMonitor.getPreviousTouchStartTime(),
        touchMonitor.getPreviousTouchEndTime(),
        Math.max(focusTimeForUserScroll(), actorState.getFocusHistory().pendingWebMoveTime(
            interpretation.event().getWindowId(), interpretation.event().getEventTime())));
  }

  /**
   * Whether the scroll continues the user's finger scroll: either the fingers are still on
   * the page, or the page is still moving from their fling and the last focus action was a
   * plain touch swipe to an item in the same viewport.
   */
  private boolean isUserScroll(
      ManualScrollInterpretation interpretation, @Nullable AccessibilityNodeInfoCompat scrolled) {
    if (isUserScroll(interpretation)) return true;
    long eventTime = interpretation.event().getEventTime();
    if (lastFingerScrolledWebSource == null || scrolled == null
        || eventTime < lastFingerWebScrollTime
        || eventTime - lastFingerWebScrollTime > WebScrollFocus.FLING_MS) return false;
    FocusActionRecord record = actorState.getFocusHistory().getLastFocusActionRecord();
    boolean continued = record != null
        && WebScrollFocus.isPlainTouchNavigation(record.getExtraInfo().navigationAction)
        && (WebFocusRecovery.sameIdentity(lastFingerScrolledWebSource, scrolled)
            || WebFocusRecovery.sameNativeViewport(lastFingerScrolledWebSource, scrolled,
                // No ready-ancestor capture in Meridian (see readyAncestorsFor): the
                // native-viewport branch never matches, and only the identity branch applies.
                Collections.emptyList()))
        && WebScrollFocus.continuesManualScrollAfterNavigation(
        interpretation.event().getEventTime(), lastFingerWebScrollTime, record.getActionTime(),
        record.getExtraInfo().sourceAction,
        interpretation.direction() != TraversalStrategy.SEARCH_FOCUS_BACKWARD,
        record.getFocusedNode(), lastFingerScrolledWebSource);
    return continued;
  }

  public void onSuspendInfrastructure() {
    cancelWebCommands();
    handler.removeCallbacks(handlePendingManualScroll);
    cancelWebFocusRecovery();
    pendingManualScroll = null;
    webScroll = null;
    webStrip = null;
    pageScrolledFocusStrip = false;
  }

  private boolean shouldMoveFocus(
      AccessibilityNodeInfoCompat currentA11yFocusedNode, @SearchDirection int direction) {
    if (FormFactorUtils.isAndroidWear()) {
      // In a Watch device, especially for a rounded screen, we have to move focus onto the next
      // node before current focused node being invisible to mitigate the fighting between TB and
      // a scrolling list view. To do so, we need to focus onto another node when the current
      // focused node is close to borders and there is enough space for the new focused node.
      return shouldFocusNextNodeForWatch(context, currentA11yFocusedNode, direction);
    } else {
      return !AccessibilityNodeInfoUtils.shouldFocusNode(currentA11yFocusedNode);
    }
  }

  private static final float PARTIAL_INVISIBLE_TOP_RATIO = 0.15f;
  private static final float PARTIAL_INVISIBLE_MID_RATIO = 0.5f;
  private static final float PARTIAL_INVISIBLE_BOTTOM_RATIO = 0.85f;

  private boolean shouldFocusNextNodeForWatch(
      Context context, AccessibilityNodeInfoCompat node, @SearchDirection int direction) {
    if (!FormFactorUtils.isAndroidWear()) {
      return false;
    }

    if (node == null) {
      return true;
    }

    Rect nodeRect = new Rect();
    node.getBoundsInScreen(nodeRect);

    Point screenPxSize = DisplayUtils.getScreenPixelSizeWithoutWindowDecor(context);
    // When we scroll up the list, the screen will go down and the top content will be disappeared,
    // and vice versa for scrolling down. Therefore, when we scroll up the list by gesture, we need
    // to search focus forward.
    return closeToBorder(direction, nodeRect, screenPxSize)
        && hasEnoughSpaceForNextNode(direction, nodeRect, screenPxSize);
  }

  private boolean closeToBorder(@SearchDirection int direction, Rect nodeRect, Point screenPxSize) {
    if (direction == TraversalStrategy.SEARCH_FOCUS_FORWARD) {
      return (float) nodeRect.top < (float) screenPxSize.y * PARTIAL_INVISIBLE_TOP_RATIO;
    } else if (direction == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
      return (float) nodeRect.bottom > (float) screenPxSize.y * PARTIAL_INVISIBLE_BOTTOM_RATIO;
    } else {
      return false;
    }
  }

  private boolean hasEnoughSpaceForNextNode(
      @SearchDirection int direction, Rect nodeRect, Point screenPxSize) {
    if (direction == TraversalStrategy.SEARCH_FOCUS_FORWARD) {
      return (float) nodeRect.bottom < (float) screenPxSize.y * PARTIAL_INVISIBLE_MID_RATIO;
    } else if (direction == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
      return (float) nodeRect.top > (float) screenPxSize.y * PARTIAL_INVISIBLE_MID_RATIO;
    } else {
      return false;
    }
  }

  /** Event-interpreter function, called by {@link InputFocusInterpreter}. */
  @Override
  public void onViewTargeted(
      @Nullable EventId eventId,
      AccessibilityEvent event,
      AccessibilityNodeInfoCompat targetedNode) {
    if (!screenState.areMainWindowsStable()) {
      LogUtils.w(
          TAG,
          "onViewTargeted return due to windows are not stable and the focus "
              + "will be handled by onScreenStateChanged after main windows are stable.");
      return;
    }
    pipelineInterpretations.input(eventId, event, new Interpretation.InputFocus(targetedNode));
  }

  //////////////////////////////////////////////////////////////////////////////////////////////////
  // APIs used by other TalkBack components

  private long lastWebRepair = -1L;
  private @Nullable Runnable webRepair;

  private boolean guardWebReadingPosition(AccessibilityEvent event, AccessibilityNodeInfoCompat node) {
    if (node == null || navigationFeedback == null || node.isEditable()
        || !WebInterfaceUtils.supportsWebActions(node) || touchMonitor.isUserTouchingScreen()
        || isWebScrollFocusPending() || !screenState.areMainWindowsStable()) return false;
    ScreenState stable = screenState.getStableScreenState();
    int window = node.getWindowId();
    if (stable == null || stable.getActiveWindow() == null
        || stable.getActiveWindow().getId() != window) return false;
    long now = SystemClock.uptimeMillis();
    FocusActionRecord position = actorState.getFocusHistory().webReadingPosition(window, now);
    if (position == null || position.getFocusedNode().equals(node)
        || position.getActionTime() < stable.getScreenTransitionStartTime()
        || position.getActionTime() <= lastFingerWebScrollTime
        || position.getActionTime() > event.getEventTime()
        || now - position.getActionTime() > 2000L) return false;
    actorState.getFocusHistory().traceWebFocusChange(node, event.getEventTime(), false);
    long time = position.getActionTime();
    boolean pending = actorState.getFocusHistory().pendingWebMoveTime(window, now) >= 0;
    boolean root = WebInterfaceUtils.isWebDocumentRoot(node);
    boolean verified = !pending && (root ? position.getSurvivingWebPivot(node)
        : actorState.getFocusHistory().recoverWebDrift(
            node, now, stable.getScreenTransitionStartTime())) != null;
    if (time == lastWebRepair) {
      return false;
    }
    if (webRepair != null) handler.removeCallbacks(webRepair);
    AccessibilityNodeInfoCompat observed = AccessibilityNodeInfoCompat.obtain(node);
    webRepair = () -> {
      webRepair = null;
      long check = SystemClock.uptimeMillis();
      if (navigationFeedback == null || actorState == null || touchMonitor.isUserTouchingScreen()
          || isWebScrollFocusPending() || time <= lastFingerWebScrollTime
          || !screenState.areMainWindowsStable() || stable != screenState.getStableScreenState()
          || actorState.getFocusHistory().pendingWebMoveTime(window, check) >= 0) return;
      FocusActionRecord last = actorState.getFocusHistory().webReadingPosition(window, check);
      if (last == null || last.getActionTime() != time || check - time > 2500L) return;
      AccessibilityNodeInfoCompat current = accessibilityFocusMonitor.getAccessibilityFocus(false);
      if (current == null || !current.equals(observed) || !current.isAccessibilityFocused()) return;
      AccessibilityNodeInfoCompat restored = root ? last.getSurvivingWebPivot(current)
          : actorState.getFocusHistory().recoverWebDrift(
              current, check, stable.getScreenTransitionStartTime());
      if (restored == null || restored.equals(current) || restored.isEditable()) return;
      lastWebRepair = time;
      boolean accepted = navigationFeedback.returnFeedback(
          Performance.EVENT_ID_UNTRACKED,
          Feedback.focus(restored, FocusActionInfo.builder().setForceMuteFeedback(true)
              .setSourceAction(FocusActionInfo.ENSURE_ON_SCREEN)
              .setInitialFocusType(FocusActionInfo.RESTORED_LAST_FOCUS).build()));
      if (accepted) actorState.getFocusHistory().traceWebFocusChange(restored, check, true);
    };
    handler.postDelayed(webRepair, pending ? 510L : 64L);
    return verified;
  }

  private boolean isUnexpectedWebRootAfterNavigation(
      AccessibilityEvent event, @Nullable AccessibilityNodeInfoCompat node) {
    if (!WebInterfaceUtils.isWebDocumentRoot(node)
        || touchMonitor.isUserTouchingScreen() || isWebScrollFocusPending()
        || isRecentAutoScrollWithoutNewTouch(500L)) {
      return false;
    }
    FocusActionRecord last = actorState.getFocusHistory().webReadingPosition(
        node.getWindowId(), SystemClock.uptimeMillis());
    if (last == null || last.getExtraInfo().sourceAction != FocusActionInfo.LOGICAL_NAVIGATION
        || last.getActionTime() <= lastFingerWebScrollTime) {
      return false;
    }
    long age = event.getEventTime() - last.getActionTime();
    if (age < 0 || age > 2000L || node == null) {
      return false;
    }
    AccessibilityNodeInfoCompat anchor = last.getSurvivingWebPivot(node);
    return anchor != null && anchor.isVisibleToUser();
  }

  /** Called by EventFilter. */
  @Override
  public @Nullable AccessibilityFocusEventInterpretation interpret(AccessibilityEvent event) {
    FocusActionInfo info = actorState.getFocusHistory().getFocusActionInfoFromEvent(event);
    if (context instanceof com.google.android.accessibility.talkback.TalkBackService service
        && service.shouldKeepRecordingFocus(
            event.getWindowId(), info == null ? FocusActionInfo.UNKNOWN : info.sourceAction)) {
      AccessibilityFocusEventInterpretation muted =
          new AccessibilityFocusEventInterpretation(Compositor.toCompositorEvent(event));
      muted.setShouldMuteFeedback(true);
      return muted;
    }
    boolean forceMuteFeedback = info != null && info.forceMuteFeedback;

    // For user interface interaction (such as quick menu to handle slider/number-picker) and image
    // caption.
    if (event.getEventType() == TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      AccessibilityNodeInfoCompat node = FocusEventSource.read(event);
      if (WebInterfaceUtils.isWebDocumentRoot(node)) {
        actorState.getFocusHistory().traceRootEvent(node, event.getEventTime(),
            info == null ? FocusActionInfo.UNKNOWN : info.sourceAction);
      }
      boolean rollback = (info == null || info.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION)
          && guardWebReadingPosition(event, node);
      if (rollback || (info == null
          && (actorState.getFocusHistory().isUnconfirmedWebRootEvent(event, node)
              || isUnexpectedWebRootAfterNavigation(event, node)))) {
        ColumnWrap.takeWebFocus(event);
        AccessibilityFocusEventInterpretation muted =
            new AccessibilityFocusEventInterpretation(Compositor.toCompositorEvent(event));
        muted.setShouldMuteFeedback(true);
        return muted;
      }
      if (context instanceof com.google.android.accessibility.talkback.TalkBackService service
          && service.getFeedSpeech().muteFocus(event, node, info)) {
        forceMuteFeedback = true;
      }
      boolean alreadyContinued = continuingPastMarker;
      continuingPastMarker = false;
      if (!alreadyContinued && !forceMuteFeedback && navigationFeedback != null
          && info != null && info.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION
          && WebScrollFocus.isPlainTouchNavigation(info.navigationAction)
          && node != null && WebInterfaceUtils.supportsWebActions(node)
          && node.isAccessibilityFocused() && isDecorativeWebMarker(node)) {
        continuingPastMarker = true;
        ColumnWrap.takeWebFocus(event);
        if (navigationFeedback.returnFeedback(
            Performance.getInstance().onEventReceivedIfAbsent(event),
            Feedback.webDirectionHtml(node, info.navigationAction))) {
          AccessibilityFocusEventInterpretation muted =
              new AccessibilityFocusEventInterpretation(Compositor.toCompositorEvent(event));
          muted.setShouldMuteFeedback(true);
          return muted;
        }
        continuingPastMarker = false;
      }
      // Skips caption if the view has already been labeled.
      boolean needsCaption =
          !forceMuteFeedback
              && ImageCaptioner.supportsImageCaption(context)
              && ImageCaptioner.needAutomaticCaptioning(
                  context, node, actorState.getGeminiState().hasAiCore())
              && actorState.getLabelManagerState().getLabelIdForNode(node) == Label.NO_ID;
      pipelineInterpretations.input(
          Performance.getInstance().onEventReceivedIfAbsent(event),
          event,
          Interpretation.AccessibilityFocused.create(info, needsCaption),
          node);
    }

    // Focus that a web page moved, when asked to go to the next or previous item, is compared
    // with where it was here.
    int webColumnWrap =
        event.getEventType() == TYPE_VIEW_ACCESSIBILITY_FOCUSED
            ? ColumnWrap.takeWebFocus(event)
            : ColumnWrap.NONE;

    if (info == null) {
      if (event.getEventType() == TYPE_VIEW_ACCESSIBILITY_FOCUSED
          && (forceMuteFeedback || shouldMuteSpuriousPostAutoScrollFocus(event))) {
        AccessibilityFocusEventInterpretation muted =
            new AccessibilityFocusEventInterpretation(Compositor.toCompositorEvent(event));
        muted.setShouldMuteFeedback(true);
        return muted;
      }
      if (webColumnWrap == ColumnWrap.NONE) {
        return null;
      }
      AccessibilityFocusEventInterpretation interpretation =
          new AccessibilityFocusEventInterpretation(Compositor.toCompositorEvent(event));
      interpretation.setColumnWrap(webColumnWrap);
      return interpretation;
    }

    AccessibilityFocusEventInterpretation interpretation =
        new AccessibilityFocusEventInterpretation(Compositor.toCompositorEvent(event));
    interpretation.setColumnWrap(
        info.columnWrap != ColumnWrap.NONE ? info.columnWrap : webColumnWrap);
    interpretation.setForceFeedbackEvenIfAudioPlaybackActive(
        info.forceFeedbackEvenIfAudioPlaybackActive());
    interpretation.setForceFeedbackEvenIfMicrophoneActive(
        info.forceFeedbackEvenIfMicrophoneActive());
    interpretation.setForceFeedbackEvenIfSsbActive(info.forceFeedbackEvenIfSsbActive());
    interpretation.setShouldMuteFeedback(forceMuteFeedback);
    interpretation.setIsInitialFocusAfterScreenStateChange(
        info.sourceAction == FocusActionInfo.SCREEN_STATE_CHANGE);
    NavigationAction navigation = info.navigationAction;
    if (info.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION && navigation != null
        && navigation.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
        && navigation.targetType == NavigationTarget.TARGET_DEFAULT) {
      if (navigation.searchDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD) {
        interpretation.setDefaultNavigationStep(1);
      } else if (navigation.searchDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
        interpretation.setDefaultNavigationStep(-1);
      }
    }
    interpretation.setIsNavigateByUser(
        info.sourceAction == FocusActionInfo.TOUCH_EXPLORATION
            || info.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION);
    return interpretation;
  }

  /**
   * Sets whether single-tap activation is enabled.
   *
   * @param enabled Whether single-tap activation is enabled.
   */
  public void setSingleTapEnabled(boolean enabled) {
    focusProcessorForTapAndTouchExploration.setSingleTapEnabled(enabled);
  }

  /**
   * Gets whether single-tap activation is enabled.
   *
   * @return Whether single-tap activation is enabled.
   */
  public boolean getSingleTapEnabled() {
    return focusProcessorForTapAndTouchExploration.getSingleTapEnabled();
  }

  /**
   * Sets type confirmation method
   *
   * @param type keyboard confirmation type
   */
  public void setTypingMethod(@TypingMethod int type) {
    focusProcessorForTapAndTouchExploration.setTypingMethod(type);
  }

  /**
   * Sets long press duration. It's only applicable when the typing method is not double-tap.
   *
   * @param duration in milliseconds
   */
  public void setTypingLongPressDurationMs(int duration) {
    focusProcessorForTapAndTouchExploration.setTypingLongPressDurationMs(duration);
  }

  /**
   * Gets whether single-tap activation is enabled.
   *
   * @return Whether single-tap activation is enabled.
   */
  @TypingMethod
  public int getTypingMethod() {
    return focusProcessorForTapAndTouchExploration.getTypingMethod();
  }


  private static final long POST_AUTO_SCROLL_SPURIOUS_FOCUS_MS = 350L;

  /**
   * Mutes app-initiated (non-TalkBack) focus events that some RecyclerViews (such as Google Play
   * Store) emit on a window/container right as an auto-scroll settles, preventing them from
   * cutting off the item Meridian just focused and spoke.
   */
  private boolean shouldMuteSpuriousPostAutoScrollFocus(AccessibilityEvent event) {
    if (actorState == null) {
      return false;
    }
    com.google.android.accessibility.utils.output.ScrollActionRecord scrollRecord =
        actorState.getScrollerState().get();
    if (scrollRecord == null) {
      return false;
    }
    long now = SystemClock.uptimeMillis();
    if (now - scrollRecord.autoScrolledTime > POST_AUTO_SCROLL_SPURIOUS_FOCUS_MS) {
      return false;
    }
    FocusActionRecord lastFocus = actorState.getFocusHistory().getLastFocusActionRecord();
    if (lastFocus == null
        || lastFocus.getExtraInfo().sourceAction != FocusActionInfo.LOGICAL_NAVIGATION) {
      return false;
    }
    AccessibilityNodeInfoCompat lastNode = lastFocus.getFocusedNode();
    if (lastNode == null || lastNode.getWindowId() != event.getWindowId()) {
      return false;
    }
    AccessibilityNodeInfoCompat eventNode = FocusEventSource.read(event);
    if (eventNode == null || eventNode.equals(lastNode)) {
      return false;
    }
    return lastNode.refresh() && lastNode.isVisibleToUser();
  }
}
