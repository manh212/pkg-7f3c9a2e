/*
 * Copyright (C) 2017 Google Inc.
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

import com.google.android.accessibility.utils.AppEnhancementPlugins;
import com.google.android.accessibility.utils.XiaomiRecentsAccessibilityHelper;
import static androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN;

import android.os.Bundle;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.Pipeline.FeedbackReturner;
import com.google.android.accessibility.talkback.Pipeline.SyntheticEvent;
import com.google.android.accessibility.talkback.focusmanagement.EnsureOnScreenSuccessChecker;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation;
import com.google.android.accessibility.talkback.interpreters.AutoScrollInterpreter;
import com.google.android.accessibility.utils.AccessibilityNode;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.DelayHandler;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Performance.EventIdAnd;
import com.google.android.accessibility.utils.Supplier;
import com.google.android.accessibility.utils.input.ScrollEventInterpreter.ScrollTimeout;
import com.google.android.accessibility.utils.output.ScrollActionRecord;
import com.google.android.accessibility.utils.output.ScrollActionRecord.AutoScrollSuccessChecker;
import com.google.android.accessibility.utils.output.ScrollActionRecord.UserAction;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

/**
 * Scroll action performer.
 *
 * <p>It provides API {@link #scroll(int, AccessibilityNode, AccessibilityNodeInfoCompat, int,
 * AutoScrollRecord.Source, EventId)} to perform auto-scroll action on a node, stores actor state to
 * invoke when the result {@link AccessibilityEvent#TYPE_VIEW_SCROLLED} event is received, or
 * timeout failure occurs.
 */
public class AutoScrollActor {

  private static final String TAG = "AutoScrollActor";

  public static final int UNKNOWN_SCROLL_INSTANCE_ID = -1;
  private static final long DUPLICATE_FOCUS_SCROLL_WINDOW_MS = 250L;

  ///////////////////////////////////////////////////////////////////////////////////////
  // Read-only interface

  /** Limited read-only interface to pull state data. */
  public class StateReader implements Supplier<ScrollActionRecord> {

    /** Returns the current scrolling record or the null if we are not in scrolling. */
    @Override
    public ScrollActionRecord get() {
      return AutoScrollActor.this.scrollActionRecord;
    }

    public ScrollActionRecord getFailedScrollActionRecord() {
      return AutoScrollActor.this.failedScrollActionRecord;
    }

    /**
     * Returns the record of the last auto-scroll that was reset as complete, or null. A scroll
     * counts as complete once it has gone far enough, but an animated scroll carries on after
     * that, and its later events still come from this record.
     */
    public @Nullable ScrollActionRecord getFinishedScrollActionRecord() {
      return AutoScrollActor.this.finishedScrollActionRecord;
    }
  }

  /** Read-only interface for pulling state data. */
  public final StateReader stateReader = new StateReader();

  ///////////////////////////////////////////////////////////////////////////////////////
  // Member data and construction

  // TODO: If more actors require timeout failure delays... move timeout delay to
  // pipeline, with single delay-handler for all actors.
  private final DelayHandler<EventIdAnd<Boolean>> postDelayHandler;

  private Pipeline.EventReceiver pipelineReceiver;
  private Pipeline.FeedbackReturner feedbackReturner;

  /**
   * Used as identifier at the next auto-scroll action. Each action is assigned with a unique
   * scrollInstanceId by {@link #createScrollInstanceId()}.
   */
  private int nextScrollInstanceId = 0;

  public AutoScrollActor() {
    postDelayHandler =
        new DelayHandler<EventIdAnd<Boolean>>() {
          @Override
          public void handle(EventIdAnd<Boolean> args) {
            handleAutoScrollFailed();
          }
        };
  }

  // A null scrollActionRecord represents that we are not in scrolling.
  @Nullable private ScrollActionRecord scrollActionRecord = null;
  @Nullable private ScrollActionRecord failedScrollActionRecord = null;
  @Nullable private ScrollActionRecord finishedScrollActionRecord = null;

  public void setPipelineEventReceiver(Pipeline.EventReceiver pipeline) {
    this.pipelineReceiver = pipeline;
  }

  public void setPipeline(FeedbackReturner feedbackReturner) {
    this.feedbackReturner = feedbackReturner;
  }

  ///////////////////////////////////////////////////////////////////////////////////////
  // Event handling methods

  public void cancelTimeout() {
    postDelayHandler.removeMessages();
  }

  /**
   * Performs scroll action at the given node. Invoke the callback when the result {@link
   * AccessibilityEvent#TYPE_VIEW_SCROLLED} event is received.
   *
   * @param userAction Source {@link UserAction} that leads to scroll action.
   * @param node Node to scroll
   * @param nodeCompat Node to scroll
   * @param scrollAccessibilityAction Accessibility scroll action
   * @param scrollSource The type of scroll caller
   * @param scrollTimeout Timeout of the scrolling result from framework
   * @param autoScrollAttempt The number of auto scroll attempts
   * @param bundle The bundle to pass to the feedback
   * @param autoScrollChecker The checker to check if the auto scroll is successful
   * @param eventId EventId for performance tracking.
   * @return {@code true} If the action is successfully performed.
   */
  public boolean scroll(
      @UserAction int userAction,
      @Nullable AccessibilityNode node,
      @Nullable AccessibilityNodeInfoCompat nodeCompat,
      int scrollAccessibilityAction,
      String scrollSource,
      ScrollTimeout scrollTimeout,
      int autoScrollAttempt,
      Bundle bundle,
      @Nullable AutoScrollSuccessChecker autoScrollChecker,
      EventId eventId) {
    if (node == null && nodeCompat == null) {
      return false;
    }
    long currentTime = SystemClock.uptimeMillis();
    boolean navigation = ScrollActionRecord.FOCUS.equals(scrollSource);
    if (navigation
        && autoScrollAttempt == 0
        && scrollActionRecord != null
        && ScrollActionRecord.FOCUS.equals(scrollActionRecord.scrollSource)
        && nodeCompat != null
        && nodeCompat.equals(scrollActionRecord.scrolledNodeCompat)
        && currentTime - scrollActionRecord.autoScrolledTime < DUPLICATE_FOCUS_SCROLL_WINDOW_MS) {
      Performance.getInstance().onNavigationDetail(eventId, "scroll_dedup_skipped", 1);
      return true;
    }
    if (navigation) {
      Performance.getInstance().onNavigationStage(eventId, "SCROLL_REQUEST");
      Performance.getInstance().onNavigationDetail(eventId, "scroll_kind", 1);
      Performance.getInstance().onNavigationDetail(eventId, "scroll_user_action", userAction);
      if (autoScrollAttempt > 0) Performance.getInstance().onNavigationStage(eventId, "SCROLL_RETRY");
    } else if (ScrollActionRecord.SCROLL_AHEAD.equals(scrollSource)) {
      Performance.getInstance().onNavigationDetail(eventId, "scroll_kind", 3);
    }
    boolean result =
        (node != null
                && feedbackReturner.returnFeedback(
                    eventId, Feedback.nodeAction(node, scrollAccessibilityAction, bundle)))
            || (nodeCompat != null
                && feedbackReturner.returnFeedback(
                    eventId, Feedback.nodeAction(nodeCompat, scrollAccessibilityAction, bundle)));
    if (navigation) {
      Performance.getInstance().onNavigationStage(eventId,
          result ? "SCROLL_ACCEPTED" : "SCROLL_REJECTED");
    }
    if (result) {
      setScrollRecord(
          userAction,
          node,
          nodeCompat,
          scrollSource,
          currentTime,
          scrollTimeout,
          autoScrollAttempt,
          autoScrollChecker, eventId);
    }
    LogUtils.d(
        TAG,
        "Perform scroll action:result=%s\nnode=%s\nnodeCompat=%s\nScrollAction=%s\nUserAction=%s",
        result,
        node,
        nodeCompat,
        AccessibilityNodeInfoUtils.actionToString(scrollAccessibilityAction),
        ScrollActionRecord.userActionToString(userAction));
    return result;
  }

  public boolean ensureOnScreen(
      @UserAction int userAction,
      @NonNull AccessibilityNodeInfoCompat nodeCompat,
      @NonNull AccessibilityNodeInfoCompat actionNodeCompat,
      String scrollSource,
      ScrollTimeout scrollTimeout,
      EventId eventId) {
    if (actionNodeCompat == null || nodeCompat == null) {
      return false;
    }

    long currentTime = SystemClock.uptimeMillis();
    Performance.getInstance().onNavigationStage(eventId, "SHOW_REQUEST");
    Performance.getInstance().onNavigationDetail(eventId, "scroll_kind", 2);
    boolean result =
        feedbackReturner.returnFeedback(
            eventId, Feedback.nodeAction(actionNodeCompat, ACTION_SHOW_ON_SCREEN.getId()));
    if (result) {
      setScrollRecord(
          userAction,
          /* node= */ null,
          nodeCompat,
          scrollSource,
          currentTime,
          scrollTimeout,
          /* autoScrollAttempt= */ 0,
          new EnsureOnScreenSuccessChecker(actionNodeCompat), eventId);
    }
    LogUtils.d(
        TAG,
        "Perform ACTION_SHOW_ON_SCREEN:result=%s\n"
            + "nodeCompat=%s\n"
            + "actionNodeCompat=%s\n"
            + "UserAction=%s",
        result,
        nodeCompat,
        actionNodeCompat,
        ScrollActionRecord.userActionToString(userAction));
    return result;
  }

  private void setScrollRecord(
      @UserAction int userAction,
      @Nullable AccessibilityNode node,
      @Nullable AccessibilityNodeInfoCompat nodeCompat,
      String scrollSource,
      long currentTime,
      ScrollTimeout scrollTimeout,
      int autoScrollAttempt,
      @Nullable AutoScrollSuccessChecker autoScrollSuccessChecker,
      @Nullable EventId eventId) {
    int scrollInstanceId;
    if (autoScrollAttempt > 0 && scrollActionRecord != null) {
      scrollInstanceId = scrollActionRecord.scrollInstanceId;
      LogUtils.i(
          TAG,
          "autoScrollAttempt=%d > 0 so keep scrollActionRecord=%d the same.",
          autoScrollAttempt,
          scrollInstanceId);
    } else {
      scrollInstanceId = createScrollInstanceId();
      LogUtils.i(TAG, "new AutoScrollRecord with scrollActionRecord=%d", scrollInstanceId);
    }

    setAutoScrollRecord(
        new ScrollActionRecord(
            scrollInstanceId,
            node,
            nodeCompat,
            userAction,
            currentTime,
            scrollSource,
            autoScrollSuccessChecker, eventId));

    long timeoutMs = scrollTimeout.getTimeoutMillis();
    if (XiaomiRecentsAccessibilityHelper.isXiaomiRecentsScrollView(nodeCompat)) {
      timeoutMs = Math.min(timeoutMs, XiaomiRecentsAccessibilityHelper.RECENTS_SCROLL_TIMEOUT_MS);
    }
    long pluginTimeoutMs = AppEnhancementPlugins.scrollTimeoutOverrideMs(nodeCompat);
    if (pluginTimeoutMs > 0L) {
      timeoutMs = Math.min(timeoutMs, pluginTimeoutMs);
    }
    postDelayHandler.removeMessages();
    postDelayHandler.delay(timeoutMs, /* handlerArg= */ new EventIdAnd<>(false, null));
  }

  private void setAutoScrollRecord(ScrollActionRecord newRecord) {
    // Ignores previous failed auto-scroll record if there is a new auto-scroll record (when next
    // auto-scroll action performs).
    failedScrollActionRecord = null;
    // Preserve the superseded active record (or the most recently finished record if already
    // reset) so trailing scroll events emitted before newRecord.autoScrolledTime are still
    // recognized as belonging to the previous auto-scroll rather than misclassified as manual.
    if (scrollActionRecord != null) {
      finishedScrollActionRecord = scrollActionRecord;
    }
    scrollActionRecord = newRecord;
  }

  /**
   * Resets {@code scrollActionRecord} once the auto-scrolling action is completed. The caller which
   * invokes {@link AutoScrollActor#scroll} should be responsible for resetting it. Currently, only
   * {@link FocusProcessorForLogicalNavigation} in {@link DirectionNavigationActor} can perform
   * auto-scrolling action via {@link AutoScrollInterpreter}. It means that if the caller isn't
   * interested in {@code AutoScrollCallback} for this auto-scrolling action anymore, it should be
   * responsible for calling this method to reset the records.
   */
  public void resetScrollActionRecords() {
    failedScrollActionRecord = null;
    if (scrollActionRecord != null) {
      finishedScrollActionRecord = scrollActionRecord;
    }
    // Once the auto scroll is stopped, we should clear scrollActionRecord. So, if
    // scrollActionRecord is null, it means we are not in auto-scrolling.
    scrollActionRecord = null;
  }

  private void handleAutoScrollFailed() {
    if (scrollActionRecord == null) {
      return;
    }
    // Caches the failed auto-scroll record, which will be used at {@link
    // AutoScrollInterpreter#handleAutoScrollFailed()}.
    failedScrollActionRecord = scrollActionRecord;
    // Clear cached auto scroll record before invoking callback. REFERTO for detail.
    scrollActionRecord = null;

    pipelineReceiver.input(SyntheticEvent.Type.SCROLL_TIMEOUT);
  }

  private int createScrollInstanceId() {
    int scrollInstanceId = nextScrollInstanceId;
    nextScrollInstanceId++;
    if (nextScrollInstanceId < 0) {
      nextScrollInstanceId = 0;
    }
    return scrollInstanceId;
  }
}
