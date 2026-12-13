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

package com.google.android.accessibility.talkback.focusmanagement.interpreter;

import static com.google.android.accessibility.utils.monitor.InputModeTracker.INPUT_MODE_TOUCH;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;

import android.os.Build;
import com.google.android.accessibility.talkback.TouchInteractionMonitor;
import com.google.android.accessibility.talkback.collapse.CollapseEngine;
import com.google.android.accessibility.talkback.eventprocessor.EventProcessingStats;
import com.google.android.accessibility.talkback.eventprocessor.EventProcessingStats.Hover;
import com.google.android.accessibility.talkback.focusmanagement.HomeScreenPages;
import com.google.android.accessibility.talkback.focusmanagement.action.TouchExplorationAction;
import com.google.android.accessibility.talkback.screenelements.ScreenElements;
import com.google.android.accessibility.utils.AccessibilityEventListener;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.WeakReferenceHandler;
import com.google.android.accessibility.utils.monitor.InputModeTracker;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayList;
import java.util.List;

/**
 * Interprets {@link AccessibilityEvent} for touch exploration actions.
 *
 * <p>This class handles the events during touch exploration, and works around some unexpected
 * events:
 *
 * <ul>
 *   <li>Filters duplicated {@link AccessibilityEvent#TYPE_VIEW_HOVER_ENTER} events from a single
 *       hover enter action.
 *   <li>Filters unexpected {@link AccessibilityEvent#TYPE_VIEW_HOVER_ENTER} events from container
 *       node when touching on a child node.
 * </ul>
 */
public class TouchExplorationInterpreter implements AccessibilityEventListener {

  private static final String TAG = "TouchExplorationInterpreter";

  /** Listens to {@link TouchExplorationAction}. */
  public interface TouchExplorationActionListener {

    /**
     * Callback when the user performs a touch exploration action.
     *
     * @return {@code true} if any accessibility action is successfully performed.
     */
    boolean onTouchExplorationAction(TouchExplorationAction action, EventId eventId);
  }

  private static final int EVENT_MASK =
      AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
          | AccessibilityEvent.TYPE_TOUCH_INTERACTION_END
          | AccessibilityEvent.TYPE_VIEW_HOVER_ENTER
          | AccessibilityEvent.TYPE_VIEW_HOVER_EXIT;

  private final InputModeTracker inputModeTracker;
  private final Context context;
  private final PostDelayHandler postDelayHandler;

  private AccessibilityNodeInfoCompat lastTouchedNode;
  @Nullable private AccessibilityNodeInfoCompat lastTouchedFocusableNode;

  private static final long LATE_HOVER_MS = 100;
  private int applicationWindowA = -1;
  private int applicationWindowB = -1;
  private boolean touchActive;
  private final HoverStream hoverStream = new HoverStream();
  private boolean pendingExit;
  private @Nullable EventId pendingExitId;
  private long pendingAt;

  private @Nullable AccessibilityEvent pendingHover;

  private @Nullable EventId pendingHoverEventId;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private long touchStartedAt;
  private @Nullable AccessibilityNodeInfoCompat pendingSource;
  private boolean pendingHoverPosted;
  private final Runnable handlePendingHoverLater =
      () -> {
        pendingHoverPosted = false;
        handlePendingHover();
      };

  private static final long OVERLAY_MOVE_THROTTLE_MS = 35L;
  private final OverlayTouchTargetResolver overlayResolver = new OverlayTouchTargetResolver();
  private long lastOverlayMoveCheckMs = 0L;

  private final List<TouchExplorationActionListener> listeners = new ArrayList<>();

  public TouchExplorationInterpreter(InputModeTracker inputModeTracker, Context context) {
    this.context = context;
    this.inputModeTracker = inputModeTracker;
    postDelayHandler = new PostDelayHandler(this);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      TouchInteractionMonitor.setTouchMoveListener(
          (rawX, rawY, uptimeMs) -> {
            if (!overlayResolver.isActive()
                || (uptimeMs - lastOverlayMoveCheckMs) < OVERLAY_MOVE_THROTTLE_MS) {
              return;
            }
            lastOverlayMoveCheckMs = uptimeMs;
            mainHandler.post(() -> handleOverlayTouchMove(rawX, rawY));
          });
    }
  }

  /**
   * Attempts to start virtual touch exploration over an obscuring full-screen video overlay (such
   * as TikTok's {@code long_press_layout}) while staying in {@code STATE_TOUCH_INTERACTING} so
   * continuous {@code ACTION_MOVE} coordinates keep arriving as the finger glides over buttons.
   */
  public boolean tryStartVirtualOverlayExploration(
      @Nullable AccessibilityNodeInfoCompat root, int rawX, int rawY) {
    return tryStartVirtualOverlayExploration(root, /* systemRoots= */ null, rawX, rawY);
  }

  public boolean tryStartVirtualOverlayExploration(
      @Nullable AccessibilityNodeInfoCompat root,
      @Nullable List<AccessibilityNodeInfoCompat> systemRoots,
      int rawX,
      int rawY) {
    AccessibilityNodeInfoCompat overlay =
        OverlayTouchTargetResolver.findVisibleObscuringOverlay(root);
    if (overlay == null || root == null) {
      return false;
    }
    Runnable startTask =
        () -> {
          hoverStream.reset();
          discardPendingHover();
          postDelayHandler.executePendingTouchEndAction();
          postDelayHandler.cancelPendingEmptyTouchAction(
              /* dispatchPendingActionImmediately= */ false);
          dispatchTouchExplorationAction(
              new TouchExplorationAction(
                  TouchExplorationAction.TOUCH_INTERACTION_START,
                  /* touchedFocusableNode= */ null),
              EVENT_ID_UNTRACKED);
          AccessibilityNodeInfoCompat resolved =
              overlayResolver.startVirtualExploration(root, overlay, systemRoots, rawX, rawY);
          lastTouchedNode = overlay;
          lastTouchedFocusableNode = resolved;
          if (dispatchTouchExplorationAction(
              new TouchExplorationAction(TouchExplorationAction.HOVER_ENTER, resolved),
              EVENT_ID_UNTRACKED)) {
            setInputTouchMode();
          }
        };
    if (Looper.myLooper() == Looper.getMainLooper()) {
      startTask.run();
    } else {
      mainHandler.post(startTask);
    }
    return true;
  }

  /** Updates virtual overlay exploration as the finger glides across the screen. */
  public void onVirtualOverlayTouchMove(int rawX, int rawY) {
    long now = SystemClock.uptimeMillis();
    if ((now - lastOverlayMoveCheckMs) < OVERLAY_MOVE_THROTTLE_MS) {
      return;
    }
    lastOverlayMoveCheckMs = now;
    if (Looper.myLooper() == Looper.getMainLooper()) {
      handleOverlayTouchMove(rawX, rawY);
    } else {
      mainHandler.post(() -> handleOverlayTouchMove(rawX, rawY));
    }
  }

  /** Finishes virtual overlay exploration when the finger lifts or a multi-finger gesture starts. */
  public void endVirtualOverlayExploration() {
    Runnable endTask =
        () -> {
          if (!overlayResolver.isActive()) {
            return;
          }
          setLastTouchedNode(/* touchedNode= */ null);
          lastTouchedFocusableNode = null;
          postDelayHandler.cancelPendingEmptyTouchAction(
              /* dispatchPendingActionImmediately= */ false);
          if (dispatchTouchExplorationAction(
              new TouchExplorationAction(
                  TouchExplorationAction.TOUCH_INTERACTION_END, /* touchedFocusableNode= */ null),
              EVENT_ID_UNTRACKED)) {
            setInputTouchMode();
          }
        };
    if (Looper.myLooper() == Looper.getMainLooper()) {
      endTask.run();
    } else {
      mainHandler.post(endTask);
    }
  }

  private void handleOverlayTouchMove(int rawX, int rawY) {
    AccessibilityNodeInfoCompat resolved = overlayResolver.resolveOnTouchMove(rawX, rawY);
    if (resolved == null) {
      return;
    }
    lastTouchedFocusableNode = resolved;
    postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ false);
    if (dispatchTouchExplorationAction(
        new TouchExplorationAction(TouchExplorationAction.HOVER_ENTER, resolved),
        EVENT_ID_UNTRACKED)) {
      setInputTouchMode();
    }
  }

  public void addTouchExplorationActionListener(TouchExplorationActionListener listener) {
    if (listener == null) {
      throw new IllegalArgumentException("Listener must not be null.");
    }
    listeners.add(listener);
  }

  @Override
  public int getEventTypes() {
    return EVENT_MASK;
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent event, EventId eventId) {
    if (precedesTouch(event, touchStartedAt)) return;
    final boolean result;
    switch (event.getEventType()) {
      case AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
        touchStartedAt = event.getEventTime();
        result = handleTouchInteractionStartEvent(eventId);
        touchActive = true;
        hoverStream.reset();
      }
      case AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
        touchActive = false;
        hoverStream.reset();
        if (FeatureSupport.hoverEventOutOfOrder()) {
          // REFERTO. In some case, framework sends a Hover_Enter event enter after
          // User_Interaction_end event. Defer the action for workaround.
          result = false;
          postDelayHandler.postDelayTouchEndAction(eventId);
        } else {
          result = handleTouchInteractionEndEvent(eventId);
        }
      }
      case AccessibilityEvent.TYPE_VIEW_HOVER_EXIT -> result = handleHoverExitEvent(event, eventId);
      default -> result = onHoverEnter(event, eventId);
    }
    if (result) {
      setInputTouchMode();
    }
  }

  public void setApplicationWindows(int first, int second) {
    if (first == applicationWindowA && second == applicationWindowB) return;
    applicationWindowA = first;
    applicationWindowB = second;
    hoverStream.reset();
    if (pendingHover != null) {
      EventProcessingStats.hover(Hover.INVALIDATED, 0);
      discardPendingHover();
    }
  }

  static final class HoverStream {
    private static final long MIN_AGE_MS = 16;
    private static final long MAX_GAP_MS = 60;
    private int window = -1;
    private @Nullable CharSequence app;
    private long time;

    void reset() {
      window = -1;
      app = null;
      time = 0;
    }

    Hover accept(AccessibilityEvent event, long now, boolean eligible) {
      long next = event.getEventTime();
      if (!eligible || next <= 0 || next > now || event.getWindowId() < 0
          || android.text.TextUtils.isEmpty(event.getPackageName())) {
        reset();
        return Hover.PROTECTED;
      }
      boolean same = window == event.getWindowId()
          && android.text.TextUtils.equals(app, event.getPackageName());
      if (same && next < time) return Hover.STALE;
      long gap = next - time;
      time = next;
      app = event.getPackageName();
      window = event.getWindowId();
      if (!same) return Hover.FIRST;
      if (gap > MAX_GAP_MS) return Hover.SLOW;
      return now - next >= MIN_AGE_MS ? Hover.DEFERRED : Hover.FRESH;
    }
  }

  static boolean ordinaryTarget(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null || node.isTextEntryKey() || node.isEditable() || node.isPassword()
        || (Build.VERSION.SDK_INT >= 34 && node.unwrap().isAccessibilityDataSensitive())) return false;
    int role = Role.getRole(node);
    return role != Role.ROLE_TEXT_ENTRY_KEY && role != Role.ROLE_KEYBOARD_KEY;
  }

  private boolean onHoverEnter(AccessibilityEvent event, EventId id) {
    long now = SystemClock.uptimeMillis();
    if (event.getEventTime() > 0) {
      EventProcessingStats.hover(Hover.ARRIVAL, Math.max(0, now - event.getEventTime()) * 1000000L);
    }
    long read = Performance.getInstance().getComputeStatsEnabled() ? System.nanoTime() : 0;
    AccessibilityNodeInfoCompat node = AccessibilityNodeInfoUtils.toCompat(event.getSource());
    if (read != 0) EventProcessingStats.hover(Hover.SOURCE, System.nanoTime() - read);
    int window = event.getWindowId();
    boolean eligible = touchActive && LatencyExperiments.Feature.INPUT_PRIORITY.enabled()
        && !event.isPassword() && !overlayResolver.isActive() && window >= 0
        && (window == applicationWindowA || window == applicationWindowB)
        && node != null && window == node.getWindowId()
        && android.text.TextUtils.equals(node.getPackageName(), event.getPackageName())
        && ordinaryTarget(node);
    Hover decision = hoverStream.accept(event, SystemClock.uptimeMillis(), eligible);
    EventProcessingStats.hover(decision, 0);
    if (decision == Hover.STALE) return false;
    if (pendingHover != null) {
      if (decision == Hover.DEFERRED || decision == Hover.FRESH) {
        EventProcessingStats.hover(Hover.REPLACED, 0);
        if (decision == Hover.FRESH) discardPendingHover();
      } else {
        handlePendingHover();
      }
    }
    if (decision == Hover.DEFERRED) {
      setHoverAside(event, id, node);
      return false;
    }
    return handleHoverEnterEvent(node, id);
  }

  @SuppressWarnings("deprecation") // AccessibilityEvent(AccessibilityEvent) needs Android 11.
  private void setHoverAside(
      AccessibilityEvent event, EventId eventId, @Nullable AccessibilityNodeInfoCompat node) {
    // The event is recycled after this call, so keep a copy.
    if (pendingHover != null) pendingHover.recycle();
    pendingSource = node;
    pendingExit = false;
    pendingExitId = null;
    pendingAt = SystemClock.uptimeMillis();
    pendingHover = AccessibilityEvent.obtain(event);
    pendingHoverEventId = eventId;
    if (!pendingHoverPosted) {
      pendingHoverPosted = true;
      mainHandler.post(handlePendingHoverLater);
    }
  }

  static boolean precedesTouch(AccessibilityEvent event, long startedAt) {
    return startedAt > 0 && event.getEventTime() > 0 && event.getEventTime() < startedAt;
  }

  static boolean orderedInSameWindow(AccessibilityEvent enter, AccessibilityEvent exit) {
    return enter.getWindowId() == exit.getWindowId()
        && exit.getEventTime() >= enter.getEventTime()
        && android.text.TextUtils.equals(enter.getPackageName(), exit.getPackageName());
  }

  static boolean sameHoverTarget(
      AccessibilityNodeInfoCompat node, @Nullable AccessibilityNodeInfoCompat previous) {
    return previous != null && node.equals(previous)
        && java.util.Objects.equals(node.getUniqueId(), previous.getUniqueId());
  }

  private void discardPendingHover() {
    if (pendingHover != null) pendingHover.recycle();
    pendingHover = null;
    pendingSource = null;
    pendingHoverEventId = null;
    pendingExit = false;
    pendingExitId = null;
    if (pendingHoverPosted) {
      mainHandler.removeCallbacks(handlePendingHoverLater);
      pendingHoverPosted = false;
    }
  }

  private void handlePendingHover() {
    if (pendingHover == null) return;
    EventId id = pendingHoverEventId;
    EventId exitId = pendingExitId;
    boolean exit = pendingExit;
    AccessibilityNodeInfoCompat source = pendingSource;
    EventProcessingStats.hover(Hover.FLUSHED, 0);
    EventProcessingStats.hover(Hover.WAIT, (SystemClock.uptimeMillis() - pendingAt) * 1000000L);
    discardPendingHover();
    if (handleHoverEnterEvent(source, id)) setInputTouchMode();
    if (exit && source != null && sameHoverTarget(source, lastTouchedNode)
        && dispatchTouchExplorationAction(
            new TouchExplorationAction(TouchExplorationAction.HOVER_EXIT, lastTouchedFocusableNode),
            exitId)) {
      setInputTouchMode();
    }
  }

  /** @return {@code true} if any accessibility action is successfully performed. */
  private boolean handleTouchInteractionStartEvent(EventId eventId) {
    postDelayHandler.executePendingTouchEndAction();
    discardPendingHover();
    setLastTouchedNode(/*touchedNode= */ null);
    lastTouchedFocusableNode = null;
    postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ false);
    LogUtils.v(
        TAG,
        "handleTouchInteractionStartEvent: TOUCH_INTERACTION_START,"
            + " touchedFocusableNode=null");
    return dispatchTouchExplorationAction(
        new TouchExplorationAction(
            TouchExplorationAction.TOUCH_INTERACTION_START, /* touchedFocusableNode= */ null),
        eventId);
  }

  /** @return {@code true} if any accessibility action is successfully performed. */
  private boolean handleTouchInteractionEndEvent(EventId eventId) {
    // The node under the finger as it lifted is handled before the touch ends.
    handlePendingHover();
    setLastTouchedNode(/*touchedNode= */ null);
    lastTouchedFocusableNode = null;
    // Dispatch pending empty touch action immediately.
    postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ true);
    LogUtils.v(
        TAG,
        "handleTouchInteractionEndEvent: TOUCH_INTERACTION_END," + " touchedFocusableNode=null");
    return dispatchTouchExplorationAction(
        new TouchExplorationAction(
            TouchExplorationAction.TOUCH_INTERACTION_END, /* touchedFocusableNode= */ null),
        eventId);
  }

  /** @return {@code true} if any accessibility action is successfully performed. */
  private boolean handleHoverEnterEvent(
      @Nullable AccessibilityNodeInfoCompat touchedNode, EventId eventId) {
    if (touchedNode == null) {
      // Invalid event.
      return false;
    }
    if (sameHoverTarget(touchedNode, lastTouchedNode)) {
      if (overlayResolver.isActive()) {
        int x = TouchInteractionMonitor.getLastTouchX();
        int y = TouchInteractionMonitor.getLastTouchY();
        if (x != Integer.MIN_VALUE && y != Integer.MIN_VALUE) {
          AccessibilityNodeInfoCompat moved = overlayResolver.resolveOnTouchMove(x, y);
          if (moved != null) {
            lastTouchedFocusableNode = moved;
            postDelayHandler.cancelPendingEmptyTouchAction(
                /* dispatchPendingActionImmediately= */ false);
            return dispatchTouchExplorationAction(
                new TouchExplorationAction(TouchExplorationAction.HOVER_ENTER, moved), eventId);
          }
        }
      }
      // If two consecutive Hover_Enter events have the same source node, we won't dispatch it
      // because it doesn't change anything.
      return false;
    }

    boolean firstHover = lastTouchedNode == null;
    setLastTouchedNode(touchedNode);

    long lookup = Performance.getInstance().getComputeStatsEnabled() ? System.nanoTime() : 0;
    AccessibilityNodeInfoCompat itemUnderFinger =
        firstHover ? OverlayTouchTargetResolver.resolveEmptyContainer(touchedNode) : null;

    final AccessibilityNodeInfoCompat touchedFocusableNode =
        CollapseEngine.touchTarget(
            context, itemUnderFinger != null
                ? itemUnderFinger : AccessibilityNodeInfoUtils.findFocusFromHover(touchedNode));
    if (lookup != 0) EventProcessingStats.hover(Hover.LOOKUP, System.nanoTime() - lookup);
    lastTouchedFocusableNode = touchedFocusableNode;
    LogUtils.v(
        TAG,
        "handleHoverEnterEvent: touchedNode=%s, touchedFocusableNode=%s",
        touchedNode,
        touchedFocusableNode);

    if (touchedFocusableNode != null && HomeScreenPages.isPage(context, touchedFocusableNode)) {
      // Between the icons of the home screen, focus stays on the icon touched last.
      postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ false);
      return false;
    }
    if (touchedFocusableNode != null && ScreenElements.isCoveredHost(touchedFocusableNode)) {
      // Between recognised screen elements over an app view that has nothing of its own to read,
      // focus stays on the element touched last.
      postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ false);
      return false;
    }
    if (touchedFocusableNode == null) {
      // REFERTO. If no focusable node is being touched, don't dispatch empty touch
      // event immediately. Instead, we post delay to dispatch it. If we receive hover enter event
      // from other node before timeout, we cancel this post-delayed action.
      postDelayHandler.postDelayEmptyTouchAction(eventId);
    } else {
      AccessibilityNodeInfoCompat resolvedNode =
          overlayResolver.resolveOnHoverEnter(touchedFocusableNode);
      lastTouchedFocusableNode = resolvedNode;
      postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ false);
      LogUtils.v(
          TAG, "handleHoverEnterEvent: HOVER_ENTER, touchedFocusableNode=%s", resolvedNode);
      return dispatchTouchExplorationAction(
          new TouchExplorationAction(TouchExplorationAction.HOVER_ENTER, resolvedNode),
          eventId);
    }
    return false;
  }

  /** @return {@code true} if any accessibility action is successfully performed. */
  private boolean handleHoverExitEvent(AccessibilityEvent event, EventId eventId) {
    if (pendingHover != null && !orderedInSameWindow(pendingHover, event)) return false;
    final AccessibilityNodeInfoCompat touchedNode =
        AccessibilityNodeInfoUtils.toCompat(event.getSource());
    if (touchedNode == null) {
      // Invalid event.
      return false;
    }
    if (pendingHover != null) {
      if (sameHoverTarget(touchedNode, pendingSource)) {
        EventProcessingStats.hover(Hover.MATCHED_EXIT, 0);
        pendingExit = true;
        pendingExitId = eventId;
        return false;
      }
      EventProcessingStats.hover(Hover.OTHER_EXIT, 0);
      if (!sameHoverTarget(touchedNode, lastTouchedNode)) return false;
    }
    final AccessibilityNodeInfoCompat touchedFocusableNode;
    if (sameHoverTarget(touchedNode, lastTouchedNode)) {
      // Reuse the focusable target already resolved during HOVER_ENTER (zero IPC).
      touchedFocusableNode = lastTouchedFocusableNode;
    } else if (SystemClock.uptimeMillis() - event.getEventTime() > LATE_HOVER_MS) {
      // Finger already moved past this older node; skip expensive hover tree climb.
      return false;
    } else {
      touchedFocusableNode =
          CollapseEngine.touchTarget(
              context, AccessibilityNodeInfoUtils.findFocusFromHover(touchedNode));
    }
    return dispatchTouchExplorationAction(
        new TouchExplorationAction(TouchExplorationAction.HOVER_EXIT, touchedFocusableNode),
        eventId);
  }

  /** @return {@code true} if any accessibility action is successfully performed. */
  private boolean dispatchTouchExplorationAction(TouchExplorationAction action, EventId eventId) {
    long start = Performance.getInstance().getComputeStatsEnabled() ? System.nanoTime() : 0;
    boolean result = false;
    for (TouchExplorationActionListener listener : listeners) {
      result |= listener.onTouchExplorationAction(action, eventId);
    }
    if (start != 0) EventProcessingStats.hover(Hover.DISPATCH, System.nanoTime() - start);
    return result;
  }

  private void setInputTouchMode() {
    inputModeTracker.setInputMode(INPUT_MODE_TOUCH);
  }

  /** Saves the last touched node. */
  private void setLastTouchedNode(@Nullable AccessibilityNodeInfoCompat touchedNode) {
    lastTouchedNode = touchedNode;
    if (touchedNode == null) {
      overlayResolver.reset();
    }
  }

  /**
   * A {@link WeakReferenceHandler} to post delay dispatching empty touch action.
   *
   * <p>An empty touch action is defined as hovering enter non accessibility focusable node.
   */
  private static final class PostDelayHandler
      extends WeakReferenceHandler<TouchExplorationInterpreter> {
    // Long enough for the hover event of a focusable item under the finger, which came 3 to 10 ms
    // after its containers' on a fast phone, with room for slower phones, and short enough that
    // empty space answers almost as fast as an item.
    private static final int EMPTY_TOUCH_AREA_DELAY_MS = 40;
    private static final int TOUCH_END_DELAY_MS = 70;

    private static final int MSG_EMPTY_TOUCH_ACTION = 0;
    private static final int MSG_TOUCH_END_ACTION = 1;
    /**
     * A temp variable to save {@link EventId} of pending {@link
     * TouchExplorationAction#TOUCH_INTERACTION_END}
     */
    @Nullable private EventId touchEndEventId = null;

    PostDelayHandler(TouchExplorationInterpreter parent) {
      super(parent);
    }

    @Override
    protected void handleMessage(Message msg, TouchExplorationInterpreter parent) {
      if (msg.what == MSG_EMPTY_TOUCH_ACTION) {
        LogUtils.v(
            TAG, "handleMessage: MSG_EMPTY_TOUCH_ACTION, HOVER_ENTER, touchedFocusableNode=null");
        parent.dispatchTouchExplorationAction(
            new TouchExplorationAction(
                TouchExplorationAction.HOVER_ENTER, /* touchedFocusableNode= */ null),
            (EventId) msg.obj);
      } else if (msg.what == MSG_TOUCH_END_ACTION) {
        handleTouchEndAction();
      }
    }

    void postDelayEmptyTouchAction(EventId eventId) {
      sendMessageDelayed(obtainMessage(MSG_EMPTY_TOUCH_ACTION, eventId), EMPTY_TOUCH_AREA_DELAY_MS);
    }

    void cancelPendingEmptyTouchAction(boolean dispatchPendingActionImmediately) {
      boolean shouldDispatchEmptyTouchAction =
          dispatchPendingActionImmediately && hasMessages(MSG_EMPTY_TOUCH_ACTION);
      removeMessages(MSG_EMPTY_TOUCH_ACTION);
      if (shouldDispatchEmptyTouchAction) {
        LogUtils.v(
            TAG,
            "cancelPendingEmptyTouchAction: shouldDispatchEmptyTouchAction, HOVER_ENTER,"
                + " touchedFocusableNode=null");
        getParent()
            .dispatchTouchExplorationAction(
                new TouchExplorationAction(
                    TouchExplorationAction.HOVER_ENTER, /* touchedFocusableNode= */ null),
                /* eventId= */ null);
      }
    }

    void postDelayTouchEndAction(EventId eventId) {
      removeMessages(MSG_TOUCH_END_ACTION);
      touchEndEventId = eventId;
      sendMessageDelayed(obtainMessage(MSG_TOUCH_END_ACTION), TOUCH_END_DELAY_MS);
    }

    void executePendingTouchEndAction() {
      if (hasMessages(MSG_TOUCH_END_ACTION)) {
        removeMessages(MSG_TOUCH_END_ACTION);
        handleTouchEndAction();
      }
    }

    private void handleTouchEndAction() {
      TouchExplorationInterpreter parent = getParent();
      if (parent == null || touchEndEventId == null) {
        return;
      }

      boolean handled = parent.handleTouchInteractionEndEvent((touchEndEventId));
      if (handled) {
        parent.setInputTouchMode();
      }
      touchEndEventId = null;
    }
  }
}
