/*
 * Copyright (C) 2009 The Android Open Source Project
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

package com.google.android.accessibility.talkback.eventprocessor;

import android.os.Message;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.VisibleForTesting;
import com.google.android.accessibility.talkback.FocusEventSource;
import com.google.android.accessibility.talkback.compositor.Compositor;
import com.google.android.accessibility.talkback.compositor.EventFilter;
import com.google.android.accessibility.utils.AccessibilityEventListener;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.WeakReferenceHandler;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.accessibility.utils.input.TextEventInterpreter;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Manages the event feedback queue. Queued events are run through the {@link Compositor} to
 * generate spoken, haptic, and audible feedback.
 */
public class ProcessorEventQueue implements AccessibilityEventListener {

  /** Manages pending speech events. */
  private final ProcessorEventHandler handler = new ProcessorEventHandler(this);

  /** Event types that are handled by ProcessorEventQueue. */
  private static final int MASK_EVENTS_HANDLED_BY_PROCESSOR_EVENT_QUEUE =
      AccessibilityEvent.TYPES_ALL_MASK;

  private static final int MASK_SPOKEN_BEFORE_WEB_FOCUS =
      AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
          | AccessibilityEvent.TYPE_ANNOUNCEMENT
          | AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
          | AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED;

  /**
   * We keep the accessibility events to be processed. If a received event is the same type as the
   * previous one it replaces the latter, otherwise it is added to the queue. All events in this
   * queue are processed while we speak and this occurs after a certain timeout since the last
   * received event.
   */
  private final EventQueue eventQueue = new EventQueue();

  private interface EventProcessor {
    void accept(AccessibilityEvent event, EventId eventId, AccessibilityNodeInfoCompat source);
  }

  private final EventProcessor eventProcessor;

  public ProcessorEventQueue(EventFilter eventFilter, TextEventInterpreter textEventInterpreter) {
    eventProcessor = (event, eventId, source) -> {
      if (source == null) {
        eventFilter.sendEvent(event, eventId);
      } else {
        eventFilter.sendEvent(event, eventId, source);
      }
      textEventInterpreter.interpret(event, eventId);
    };
    textEventInterpreter.addListener(eventFilter::accept);
  }

  public static void setFocusPriorityEnabled(boolean enabled) {
    EventQueue.focusPriorityEnabled = enabled;
  }

  /** Sets the developer-controlled balance between retaining event detail and swipe response. */
  public static void setProcessingLevel(String level) {
    EventQueue.setProcessingLevel(level);
  }

  /** Returns the effective developer-controlled event processing level. */
  public static String getProcessingLevel() {
    return EventQueue.processingLevel();
  }

  @VisibleForTesting
  ProcessorEventQueue(BiConsumer<AccessibilityEvent, EventId> eventProcessor) {
    this.eventProcessor = (event, id, source) -> eventProcessor.accept(event, id);
  }

  @Override
  public int getEventTypes() {
    return MASK_EVENTS_HANDLED_BY_PROCESSOR_EVENT_QUEUE;
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent event, EventId eventId) {
    if (event.getEventType() == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
      synchronized (eventQueue) {
        eventQueue.pruneStaleContentChanges();
      }
    }
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      AccessibilityNodeInfoCompat source = FocusEventSource.read(event);
      if (WebInterfaceUtils.supportsWebActions(source)) {
        processWebFocus(event, eventId, source);
        return;
      }
      if (source != null && source.isAccessibilityFocused() && source.isVisibleToUser()
          && !source.isEditable() && !source.isPassword() && EventQueue.focusPriorityEnabled
          && LatencyExperiments.Feature.INPUT_PRIORITY.enabled()
          && Performance.getInstance().isNavigationAwaitingSpeech(eventId)
          && queueAllowsImmediateFocus()) {
        processConfirmedFocus(event, eventId, source);
        return;
      }
      if (source != null) source.recycle();
    }

    synchronized (eventQueue) {
      eventQueue.enqueue(event);
      handler.postSpeak();
    }
  }

  private boolean queueAllowsImmediateFocus() {
    synchronized (eventQueue) {
      return eventQueue.hasOnlyReplaceableBackgroundUpdates();
    }
  }

  private void processConfirmedFocus(AccessibilityEvent event, EventId eventId,
      AccessibilityNodeInfoCompat source) {
    AccessibilityEvent copy = AccessibilityEvent.obtain(event);
    long startedAt = SystemClock.uptimeMillis();
    try {
      FocusEventSource.dispatch(copy, source, () -> eventProcessor.accept(copy, eventId, source));
    } finally {
      EventProcessingStats.compositorHandled(copy, SystemClock.uptimeMillis() - startedAt);
      copy.recycle();
    }
  }

  private void processWebFocus(AccessibilityEvent event, EventId eventId,
      AccessibilityNodeInfoCompat source) {
    long queuedAt = SystemClock.uptimeMillis();
    List<AccessibilityEvent> earlier;
    synchronized (eventQueue) {
      earlier =
          eventQueue.removeMatching(
              queued ->
                  AccessibilityEventUtils.eventMatchesAnyType(
                      queued, MASK_SPOKEN_BEFORE_WEB_FOCUS));
    }
    for (AccessibilityEvent earlierEvent : earlier) {
      if (earlierEvent.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
        earlierEvent.recycle();
        continue;
      }
      long startedAt = SystemClock.uptimeMillis();
      try {
        processEvent(earlierEvent, Performance.getInstance().toEventId(earlierEvent));
      } finally {
        EventProcessingStats.compositorHandled(earlierEvent, SystemClock.uptimeMillis() - startedAt);
        earlierEvent.recycle();
      }
    }
    EventProcessingStats.beforeWebFocus(earlier.size(), SystemClock.uptimeMillis() - queuedAt);
    AccessibilityNodeInfoUtils.withWebFocusParents(
        () -> processConfirmedFocus(event, eventId, source));
  }

  public void clearQueue() {
    handler.removeMessages(WHAT_SPEAK);
    synchronized (eventQueue) {
      eventQueue.clear();
    }
  }

  /**
   * Processes an <code>event</code> by asking the {@link Compositor} to match it against its rules
   * and in case an utterance is generated it is spoken.
   *
   * @param event The event to process.
   */
  private void processEvent(AccessibilityEvent event, EventId eventId) {
    if (event == null) {
      return;
    }
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      FocusEventSource.dispatch(event, () -> eventProcessor.accept(event, eventId, null));
    } else {
      eventProcessor.accept(event, eventId, null);
    }
  }

  private static final int WHAT_SPEAK = 1;
  private static class ProcessorEventHandler extends WeakReferenceHandler<ProcessorEventQueue> {
    /** Speak action. */

    public ProcessorEventHandler(ProcessorEventQueue parent) {
      super(parent);
    }

    @Override
    public void handleMessage(Message message, ProcessorEventQueue parent) {
      switch (message.what) {
        case WHAT_SPEAK -> processAllEvents(parent);
        default -> {}
      }
    }

    /**
     * Processes the events in the queue, in order, for about the configured time slice. A busy app
     * can queue events faster than they are handled, and each takes a round trip to the app to read
     * its source, so handling them all in one message kept gestures waiting behind the whole
     * backlog. The rest of the queue is handled in a later message, after the ones already waiting.
     */
    private void processAllEvents(ProcessorEventQueue parent) {
      // 8A: a 2 ms slice during input starved the compositor (about 7 ms per focus event),
      // so the queue backed up while swiping. 4 ms still yields between messages.
      long sliceMs = LatencyExperiments.Feature.INPUT_PRIORITY.enabled()
          ? 4 : EventQueue.processingSliceMs();
      if (EventQueue.focusPriorityEnabled && LatencyExperiments.inputIsActive(150)) {
        sliceMs = Math.min(sliceMs, 4);
      }
      long sliceEnd = SystemClock.uptimeMillis() + sliceMs;
      while (true) {
        final AccessibilityEvent event;

        synchronized (parent.eventQueue) {
          if (parent.eventQueue.isEmpty()) {
            return;
          }

          event = parent.eventQueue.dequeue();
        }

        // Re-generate event id -- slower than passing event id, but avoids modifying
        // the EventQueue to hold event ids.
        EventId eventId = Performance.getInstance().toEventId(event);

        long startedAt = SystemClock.uptimeMillis();
        try {
          parent.processEvent(event, eventId);
        } finally {
          EventProcessingStats.compositorHandled(event, SystemClock.uptimeMillis() - startedAt);
          event.recycle();
        }

        if (SystemClock.uptimeMillis() >= sliceEnd) {
          synchronized (parent.eventQueue) {
            if (!parent.eventQueue.isEmpty()) {
              postSpeak();
            }
          }
          return;
        }
      }
    }

    /**
     * Sends {@link #WHAT_SPEAK} to the speech handler. This method cancels the old message (if such
     * exists) since it is no longer relevant.
     */
    public void postSpeak() {
      if (!hasMessages(WHAT_SPEAK)) {
        Message next = obtainMessage(WHAT_SPEAK);
        if (LatencyExperiments.Feature.INPUT_PRIORITY.enabled()
            && LatencyExperiments.inputIsActive(150)) {
          next.setAsynchronous(true);
        }
        sendMessage(next);
      }
    }
  }
}
