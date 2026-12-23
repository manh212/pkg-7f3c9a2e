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

package com.google.android.accessibility.talkback.interpreters;

import static com.google.android.accessibility.talkback.Interpretation.ID.Value.SCROLL_CANCEL_TIMEOUT;
import static com.google.android.accessibility.talkback.actor.AutoScrollActor.UNKNOWN_SCROLL_INSTANCE_ID;
import static com.google.android.accessibility.talkback.interpreters.AutoScrollInterpreter.AutoScrollHandler.TIMEOUT_MS_HANDLE_SCROLL_BY_GESTURE;

import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Interpretation;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.actor.DirectionNavigationActor;
import com.google.android.accessibility.talkback.actor.search.SearchScreenOverlay;
import com.google.android.accessibility.talkback.actor.search.UniversalSearchActor;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.WeakReferenceHandler;
import com.google.android.accessibility.utils.input.ScrollEventInterpreter.ScrollEventHandler;
import com.google.android.accessibility.utils.input.ScrollEventInterpreter.ScrollEventInterpretation;
import com.google.android.accessibility.talkback.focusmanagement.EnsureOnScreenSuccessChecker;
import com.google.android.accessibility.utils.output.ScrollActionRecord;
import com.google.android.accessibility.utils.output.ScrollActionRecord.AutoScrollSuccessChecker;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

/** Auto-scroll event interpreter, sending interpretations to pipeline. */
public class AutoScrollInterpreter implements ScrollEventHandler {

  private static final String TAG = "AutoScrollInterpreter";

  private final AutoScrollHandler autoScrollHandler;

  private ActorState actorState;
  private @Nullable ScrollActionRecord handledRecord;

  private Pipeline.InterpretationReceiver pipeline;
  private DirectionNavigationActor directionNavigationActor;
  private UniversalSearchActor universalSearchActor;

  public AutoScrollInterpreter() {
    autoScrollHandler = new AutoScrollHandler(this);
  }

  public void setDirectionNavigationActor(DirectionNavigationActor directionNavigationActor) {
    this.directionNavigationActor = directionNavigationActor;
  }

  public void setUniversalSearchActor(UniversalSearchActor universalSearchActor) {
    this.universalSearchActor = universalSearchActor;
  }

  public void setActorState(ActorState actorState) {
    this.actorState = actorState;
  }

  public void setPipelineInterpretationReceiver(Pipeline.InterpretationReceiver pipeline) {
    this.pipeline = pipeline;
  }

  @Override
  public void onScrollEvent(
      AccessibilityEvent event, ScrollEventInterpretation interpretation, EventId eventId) {
    LogUtils.d(TAG, "onScrollEvent, event = %s", event);

    if ((interpretation.scrollInstanceId != UNKNOWN_SCROLL_INSTANCE_ID)
        && (autoScrollRecordId() == interpretation.scrollInstanceId)
        && isEligibleAutoScrollEvent(event, interpretation)) {
      ScrollActionRecord record = getUnhandledAutoScrollRecord();
      if (record == null || !belongsToAttempt(event.getEventTime(), record)) return;
      boolean isContentChangedScroll =
          event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
      Performance.getInstance().linkFeedbackEvent(eventId, record.originEventId);
      Performance.getInstance().onNavigationStage(record.originEventId,
          record.getAutoScrollSuccessChecker() instanceof EnsureOnScreenSuccessChecker
              ? "SHOW_READY" : "SCROLL_READY");
      boolean focusScroll = ScrollActionRecord.FOCUS.equals(record.scrollSource);
      autoScrollHandler.prepareScroll(record, !isContentChangedScroll && focusScroll);
      if (!isContentChangedScroll && focusScroll && hasVisibleItemRange(event)) {
        autoScrollHandler.noteVisibleRange(record.autoScrolledTime);
      }

      // Cause AutoScrollActor.onScrollEvent() to cancel failure timeout.
      pipeline.input(eventId, event, new Interpretation.ID(SCROLL_CANCEL_TIMEOUT));

      if (isContentChangedScroll) {
        autoScrollHandler.delayHandleAutoScrollSuccess(
            eventId,
            AccessibilityEventUtils.getScrollDeltaX(event),
            AccessibilityEventUtils.getScrollDeltaY(event),
            AutoScrollHandler.CONTENT_CHANGED_AUTO_SCROLL_SETTLE_MS);
        return;
      }

      // Unified scroll completion: when logical navigation's ScrollTrack is actively watching
      // this focus scroll, let it be the single source of truth so it can focus the next item as
      // soon as it appears on screen without AutoScrollInterpreter cutting in mid-animation.
      // Keep a bounded safety fallback timeout in case the tracker cannot settle on its own.
      boolean trackedByNavigation =
          ScrollActionRecord.FOCUS.equals(record.scrollSource)
              && directionNavigationActor != null
              && directionNavigationActor.isTrackingActiveAutoScroll();
      if (trackedByNavigation) {
        autoScrollHandler.delayHandleAutoScrollSuccess(
            eventId,
            AccessibilityEventUtils.getScrollDeltaX(event),
            AccessibilityEventUtils.getScrollDeltaY(event),
            AutoScrollHandler.SAFETY_FALLBACK_TIMEOUT_MS);
        return;
      }

      AutoScrollSuccessChecker checker = record.getAutoScrollSuccessChecker();
      LogUtils.d(TAG, "onScrollEvent, checker = %s", checker);
      if (checker != null && checker.isAutoScrollSuccess(record.getScrolledNode(), event)) {
        autoScrollHandler.handleAutoScrollSuccess(
            eventId,
            AccessibilityEventUtils.getScrollDeltaX(event),
            AccessibilityEventUtils.getScrollDeltaY(event));
      } else {
        autoScrollHandler.delayHandleAutoScrollSuccess(
            eventId,
            AccessibilityEventUtils.getScrollDeltaX(event),
            AccessibilityEventUtils.getScrollDeltaY(event),
            focusScroll && checker == null && hasVisibleItemRange(event)
                ? 16L : TIMEOUT_MS_HANDLE_SCROLL_BY_GESTURE);
      }
    }
  }

  @VisibleForTesting
  static boolean isEligibleAutoScrollEvent(
      AccessibilityEvent event, ScrollEventInterpretation interpretation) {
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
      return true;
    }
    return event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        && interpretation.hasValidIndex
        && !interpretation.isDuplicateEvent
        && interpretation.scrollDirection != TraversalStrategy.SEARCH_FOCUS_UNKNOWN;
  }

  @VisibleForTesting
  static boolean hasVisibleItemRange(AccessibilityEvent event) {
    int first = event.getFromIndex();
    int last = event.getToIndex();
    return first >= 0 && last >= first && last < event.getItemCount();
  }

  static boolean belongsToAttempt(long time, ScrollActionRecord record) {
    return time <= 0 || time >= record.autoScrolledTime;
  }

  public void handleAutoScrollFailed() {
    @Nullable ScrollActionRecord record = getUnhandledAutoScrollFailRecord();
    if (record == null || actorState.getScrollerState().get() != null) {
      return;
    }
    autoScrollHandler.removeHandleAutoScrollSuccessMessages();

    handledRecord = record;

    record.refresh();
    if (record.scrollSource == ScrollActionRecord.FOCUS && record.scrolledNodeCompat != null) {
      // TODO: Use pipeline instead, after focus-interpreter moves to pipeline.
      directionNavigationActor.onAutoScrollFailed(record.scrolledNodeCompat);
    } else if (record.scrollSource == SearchScreenOverlay.SEARCH && record.scrolledNode != null) {
      universalSearchActor.onAutoScrollFailed(record.scrolledNode);
    } else if (ScrollActionRecord.SCROLL_AHEAD.equals(record.scrollSource)
        && record.scrolledNodeCompat != null
        && directionNavigationActor != null) {
      directionNavigationActor.onAutoScrollFailed(record.scrolledNodeCompat);
    }
  }

  @VisibleForTesting
  void handleAutoScrollSuccess(EventId eventId, int scrollDeltaX, int scrollDeltaY) {
    @Nullable ScrollActionRecord record = getUnhandledAutoScrollRecord();
    if (record == null) {
      return;
    }

    autoScrollHandler.removeHandleAutoScrollSuccessMessages();
    handledRecord = record;

    record.refresh();
    if (record.scrollSource == ScrollActionRecord.FOCUS && record.scrolledNodeCompat != null) {
      // TODO: Use pipeline instead, after focus-interpreter moves to pipeline.
      directionNavigationActor.onAutoScrolled(
          record.scrolledNodeCompat, eventId, scrollDeltaX, scrollDeltaY);
    } else if (record.scrollSource == SearchScreenOverlay.SEARCH && record.scrolledNode != null) {
      universalSearchActor.onAutoScrolled(record.scrolledNode, eventId);
    } else if (ScrollActionRecord.SCROLL_AHEAD.equals(record.scrollSource)
        && record.scrolledNodeCompat != null
        && directionNavigationActor != null) {
      directionNavigationActor.onAutoScrolled(
          record.scrolledNodeCompat, eventId, scrollDeltaX, scrollDeltaY);
    }
  }

  private int autoScrollRecordId() {
    @Nullable ScrollActionRecord record = getUnhandledAutoScrollRecord();
    return (record == null) ? UNKNOWN_SCROLL_INSTANCE_ID : record.scrollInstanceId;
  }

  /** Returns AutoScrollRecord from actor-state, only if that record has not yet been handled. */
  @Nullable
  private ScrollActionRecord getUnhandledAutoScrollRecord() {
    @Nullable ScrollActionRecord record = actorState.getScrollerState().get();
    if (record == null || record == handledRecord) {
      return null;
    }
    return record;
  }

  /**
   * Returns AutoScrollRecord from actor-state for failed auto-scroll, only if the record hasn't
   * been handled yet.
   */
  @Nullable
  private ScrollActionRecord getUnhandledAutoScrollFailRecord() {
    @Nullable
    ScrollActionRecord record = actorState.getScrollerState().getFailedScrollActionRecord();
    if (record == null || record == handledRecord) {
      return null;
    }
    return record;
  }

  static class AutoScrollHandler extends WeakReferenceHandler<AutoScrollInterpreter> {

    // We set this delay time bigger than
    // ViewConfiguration#SEND_RECURRING_ACCESSIBILITY_EVENTS_INTERVAL_MILLIS (100ms) and less than
    // SUBTREE_CHANGED_DELAY_MS (150ms).
    // If it is less than SEND_RECURRING_ACCESSIBILITY_EVENTS_INTERVAL_MILLIS, we may not receive
    // the rest TYPE_VIEW_SCROLLED events in the same auto-scroll.
    // If it is bigger than SUBTREE_CHANGED_DELAY_MS, the ensuring method may already put a focus on
    // a node.
    static final int TIMEOUT_MS_HANDLE_SCROLL_BY_GESTURE = 32;
    static final long SAFETY_FALLBACK_TIMEOUT_MS = 120;
    static final long CONTENT_CHANGED_AUTO_SCROLL_SETTLE_MS = 220;
    private static final long MAX_SCROLL_SETTLE_MS = 120;
    private static final int MSG_HANDLE_AUTO_SCROLL_SUCCESS = 0;

    // Due to animation, these variables are used to accumulate the scroll deltas from several
    // scroll events. Then, we use these variables to represent a single scroll action.
    private int scrollDeltaSumX = 0;
    private int scrollDeltaSumY = 0;
    private long firstPendingAt = -1;
    private @Nullable ScrollActionRecord pendingRecord;
    private boolean boundWait;

    AutoScrollHandler(AutoScrollInterpreter autoScrollInterpreter) {
      super(autoScrollInterpreter, Looper.myLooper());
    }

    boolean matchesPending(@Nullable ScrollActionRecord record) {
      return record != null && pendingRecord == record;
    }

    void prepareScroll(ScrollActionRecord record, boolean boundWait) {
      if (!matchesPending(record)) {
        removeHandleAutoScrollSuccessMessages();
        pendingRecord = record;
      }
      this.boundWait = boundWait;
    }

    static int addDelta(int sum, int value) {
      return value == AccessibilityEventUtils.DELTA_UNDEFINED ? sum : sum + value;
    }

    void noteVisibleRange(long requestedAt) {
      long now = SystemClock.uptimeMillis();
      firstPendingAt = rangeStart(firstPendingAt, requestedAt, now);
    }

    static long rangeStart(long pending, long requestedAt, long now) {
      if (requestedAt <= 0 || requestedAt > now) return pending;
      long start = Math.max(requestedAt, now - (MAX_SCROLL_SETTLE_MS - 16));
      return pending < 0 ? start : Math.min(start, pending);
    }

    static long settleDelay(long firstPendingAt, long now, long quietDelay) {
      return Math.max(0, Math.min(quietDelay, MAX_SCROLL_SETTLE_MS - (now - firstPendingAt)));
    }

    public void delayHandleAutoScrollSuccess(
        EventId eventId, int scrollDeltaX, int scrollDeltaY, long delay) {
      long now = SystemClock.uptimeMillis();
      if (firstPendingAt < 0) firstPendingAt = now;
      scrollDeltaSumX = addDelta(scrollDeltaSumX, scrollDeltaX);
      scrollDeltaSumY = addDelta(scrollDeltaSumY, scrollDeltaY);
      long remaining = boundWait ? settleDelay(firstPendingAt, now, delay) : delay;
      if (remaining == 0) {
        handleAutoScrollSuccess(eventId, 0, 0);
        return;
      }
      removeMessages(MSG_HANDLE_AUTO_SCROLL_SUCCESS);
      Message message =
          obtainMessage(MSG_HANDLE_AUTO_SCROLL_SUCCESS, scrollDeltaSumX, scrollDeltaSumY, eventId);
      sendMessageDelayed(message, remaining);
    }

    /** Handles auto-scroll success immediately. */
    public void handleAutoScrollSuccess(EventId eventId, int scrollDeltaX, int scrollDeltaY) {
      LogUtils.d(TAG, "handleAutoScrollSuccess");
      AutoScrollInterpreter parent = getParent();
      scrollDeltaSumX = addDelta(scrollDeltaSumX, scrollDeltaX);
      scrollDeltaSumY = addDelta(scrollDeltaSumY, scrollDeltaY);
      if (parent != null && matchesPending(parent.getUnhandledAutoScrollRecord())) {
        parent.handleAutoScrollSuccess(eventId, scrollDeltaSumX, scrollDeltaSumY);
      } else {
        removeHandleAutoScrollSuccessMessages();
      }
    }

    public void removeHandleAutoScrollSuccessMessages() {
      removeMessages(MSG_HANDLE_AUTO_SCROLL_SUCCESS);
      firstPendingAt = -1;
      pendingRecord = null;
      scrollDeltaSumX = 0;
      scrollDeltaSumY = 0;
    }

    @Override
    protected void handleMessage(Message msg, AutoScrollInterpreter parent) {
      if (msg.what == MSG_HANDLE_AUTO_SCROLL_SUCCESS) {
        if (!matchesPending(parent.getUnhandledAutoScrollRecord())) {
          removeHandleAutoScrollSuccessMessages();
          return;
        }
        parent.handleAutoScrollSuccess(
            (EventId) msg.obj, /* scrollDeltaX= */ msg.arg1, /* scrollDeltaY= */ msg.arg2);
      }
    }
  }
}
