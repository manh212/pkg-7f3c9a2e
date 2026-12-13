/*
 * Copyright (C) 2026 The SandFly Authors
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

import static org.junit.Assert.assertEquals;

import android.accessibilityservice.AccessibilityService;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import org.robolectric.Shadows;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * The queue keeps at most two events of each limited type, dropping the oldest. Window content
 * changed events are limited like hover, focus and scroll events: apps send them in bursts, and
 * each one that waits in the queue is processed before the focus events queued behind it. Dropping
 * the older ones is safe for the reading-order cache because {@code TalkBackService} clears that
 * cache synchronously when the event arrives, before the event is queued at all.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class EventQueueTest {

  private final EventQueue queue = new EventQueue();

  /**
   * The pruning cap and the focus-jump behaviour depend on static policy shared with the rest
   * of the suite: the input-priority experiment flag, the processing level, and the
   * focus-priority switch. Other classes change them — EventFilterPrepareTest restores the
   * input-priority flag to on, EventQueueProcessingLevelTest resets the level to medium,
   * BackgroundEventGateTest restores the flag to off — so in a run without those classes the
   * flag is left on and every test below sees cap 1 instead of cap 2. Pin the policy this
   * class asserts — input-priority off, medium level (at most two of each limited type, three
   * consecutive focus jumps) — and restore the flag afterwards.
   */
  @Before
  public void setUp() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, false);
    EventQueue.setProcessingLevel("medium");
    EventQueue.focusPriorityEnabled = true;
  }

  @After
  public void tearDown() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, true);
    EventQueue.focusPriorityEnabled = true;
  }

  private static AccessibilityEvent event(int type, String tag) {
    AccessibilityEvent event = AccessibilityEvent.obtain(type);
    event.setPackageName(tag);
    return event;
  }

  @Test
  public void confirmedSwipeUsesAvailableTurnAndPreservesQueuedTouchOrder() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, true);
    boolean immediate = LatencyExperiments.Feature.IMMEDIATE_SPEECH.enabled();
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.IMMEDIATE_SPEECH, true);
    Performance perf = Performance.getInstance();
    List<Integer> seen = new ArrayList<>();
    ProcessorEventQueue processor =
        new ProcessorEventQueue((event, id) -> seen.add(event.getEventType()));
    perf.startNavigationMeasurement();
    try {
      Performance.EventId swipe =
          perf.onGestureEventReceived(AccessibilityService.GESTURE_SWIPE_RIGHT);
      perf.onNavigationActionStarted(swipe);
      AccessibilityEvent focus = event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "chat");
      focus.setEventTime(SystemClock.uptimeMillis());
      AccessibilityNodeInfo row = AccessibilityNodeInfo.obtain();
      row.setVisibleToUser(true);
      row.setAccessibilityFocused(true);
      Shadows.shadowOf(focus).setSourceNode(row);
      Performance.EventId id = perf.toEventId(focus);
      perf.linkFocusEvent(focus, swipe);
      processor.onAccessibilityEvent(focus, id);
      assertEquals(List.of(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED), seen);
      seen.clear();
      AccessibilityEvent touch = event(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START, "touch");
      processor.onAccessibilityEvent(touch, perf.toEventId(touch));
      processor.onAccessibilityEvent(focus, id);
      assertEquals(true, seen.isEmpty());
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertEquals(List.of(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
          AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED), seen);
    } finally {
      processor.clearQueue();
      perf.finishNavigationMeasurement(1);
      LatencyExperiments.setEnabled(LatencyExperiments.Feature.IMMEDIATE_SPEECH, immediate);
    }
  }

  private List<AccessibilityEvent> drain() {
    List<AccessibilityEvent> events = new ArrayList<>();
    AccessibilityEvent event;
    while ((event = queue.dequeue()) != null) {
      events.add(event);
    }
    return events;
  }

  private static String tagOf(AccessibilityEvent event) {
    return event.getPackageName().toString();
  }

  private static List<String> tagsOfType(List<AccessibilityEvent> events, int type) {
    List<String> tags = new ArrayList<>();
    for (AccessibilityEvent event : events) {
      if (event.getEventType() == type) {
        tags.add(event.getPackageName().toString());
      }
    }
    return tags;
  }

  @Test
  public void windowContentChangedEvents_prunedToTheNewestTwo() {
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc2"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc3"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc4"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc5"));

    List<AccessibilityEvent> events = drain();

    assertEquals(2, events.size());
    assertEquals(
        List.of("wcc4", "wcc5"),
        tagsOfType(events, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED));
  }

  @Test
  public void windowContentChangedEvents_prunedIndependentlyOfOtherTypes() {
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "state1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc2"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "state2"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc3"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "state3"));

    List<AccessibilityEvent> events = drain();

    // Window state changed is not a limited type: all three survive, in order.
    assertEquals(
        List.of("state1", "state2", "state3"),
        tagsOfType(events, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED));
    assertEquals(
        List.of("wcc2", "wcc3"),
        tagsOfType(events, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED));
  }

  @Test
  public void focusEvent_jumpsAheadOfTheEventsInFrontOfIt() {
    EventQueue.focusPriorityEnabled = true;
    Performance performance = Performance.getInstance();
    performance.setComputeStatsEnabled(true);
    long jumpsBefore = performance.getFocusEventQueueJumpCount();

    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_ANNOUNCEMENT, "ann1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus1"));

    assertEquals("focus1", tagOf(queue.dequeue()));
    assertEquals("wcc1", tagOf(queue.dequeue()));
    assertEquals("ann1", tagOf(queue.dequeue()));
    assertEquals(jumpsBefore + 1, performance.getFocusEventQueueJumpCount());
  }

  @Test
  public void focusJumps_stopAtTheCap_soTheHeadIsServedBeforeAnyMoreJump() {
    EventQueue.focusPriorityEnabled = true;
    queue.enqueue(event(AccessibilityEvent.TYPE_ANNOUNCEMENT, "head"));

    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus1"));
    assertEquals("focus1", tagOf(queue.dequeue()));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus2"));
    assertEquals("focus2", tagOf(queue.dequeue()));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus3"));
    assertEquals("focus3", tagOf(queue.dequeue()));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus4"));
    assertEquals("head", tagOf(queue.dequeue()));
    assertEquals("focus4", tagOf(queue.dequeue()));
  }

  @Test
  public void focusPriorityOff_eventsAreServedInTheOrderTheyCame() {
    EventQueue.focusPriorityEnabled = false;
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "wcc1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus1"));

    assertEquals("wcc1", tagOf(queue.dequeue()));
    assertEquals("focus1", tagOf(queue.dequeue()));
  }

  @Test
  public void previouslyLimitedTypes_stillPrunedToTheNewestTwo() {
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus2"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus3"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_SCROLLED, "scroll1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_SCROLLED, "scroll2"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_SCROLLED, "scroll3"));

    List<AccessibilityEvent> events = drain();

    assertEquals(4, events.size());
    assertEquals(
        List.of("focus2", "focus3"),
        tagsOfType(events, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED));
    assertEquals(
        List.of("scroll2", "scroll3"), tagsOfType(events, AccessibilityEvent.TYPE_VIEW_SCROLLED));
  }

  @Test
  public void touchInteractionEvents_jumpAheadOfContentBacklogInFifoOrder() {
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "content1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, "hover1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START, "touchStart"));
    queue.enqueue(event(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END, "touchEnd"));

    List<AccessibilityEvent> drained = drain();
    assertEquals(4, drained.size());
    assertEquals("hover1", tagOf(drained.get(0)));
    assertEquals("touchStart", tagOf(drained.get(1)));
    assertEquals("touchEnd", tagOf(drained.get(2)));
    assertEquals("content1", tagOf(drained.get(3)));
  }

  @Test
  public void nonTransitionWindowsChangedEvents_areCoalescedWhileTransitionsArePreserved() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, true);
    AccessibilityEvent b1 = event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, "bounds1");
    org.robolectric.util.ReflectionHelpers.callInstanceMethod(b1, "setWindowChanges", org.robolectric.util.ReflectionHelpers.ClassParameter.from(int.class, AccessibilityEvent.WINDOWS_CHANGE_BOUNDS));
    AccessibilityEvent b2 = event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, "bounds2");
    org.robolectric.util.ReflectionHelpers.callInstanceMethod(b2, "setWindowChanges", org.robolectric.util.ReflectionHelpers.ClassParameter.from(int.class, AccessibilityEvent.WINDOWS_CHANGE_BOUNDS));
    AccessibilityEvent active = event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, "active");
    org.robolectric.util.ReflectionHelpers.callInstanceMethod(active, "setWindowChanges", org.robolectric.util.ReflectionHelpers.ClassParameter.from(int.class, AccessibilityEvent.WINDOWS_CHANGE_ACTIVE));

    queue.enqueue(b1);
    queue.enqueue(b2);
    queue.enqueue(active);

    List<AccessibilityEvent> drained = drain();
    List<String> tags = tagsOfType(drained, AccessibilityEvent.TYPE_WINDOWS_CHANGED);
    assertEquals(java.util.Arrays.asList("bounds2", "active"), tags);
  }

  @Test
  public void lightExplorationBelowOverloadThreshold_preservesEveryTarget() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, true);
    queue.enqueue(event(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START, "start"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, "in0"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, "out0"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, "in1"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, "out1"));

    assertEquals("start", tagOf(queue.dequeue()));
    assertEquals("in0", tagOf(queue.dequeue()));
    assertEquals("out0", tagOf(queue.dequeue()));
    assertEquals("in1", tagOf(queue.dequeue()));
    assertEquals("out1", tagOf(queue.dequeue()));
    assertEquals(true, queue.isEmpty());
  }

  @Test
  public void rapidExplorationOverload_coalescesSupersededHoversAndPreservesBoundaries() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, true);
    queue.enqueue(event(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START, "start"));
    for (int i = 0; i < 17; i++) {
      queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, "in" + i));
      queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, "out" + i));
    }
    queue.enqueue(event(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END, "end"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "focus"));
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "win"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, "kbd"));

    List<AccessibilityEvent> drained = drain();
    assertEquals(List.of("start"), tagsOfType(drained, AccessibilityEvent.TYPE_TOUCH_INTERACTION_START));
    assertEquals(List.of("in16"), tagsOfType(drained, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER));
    assertEquals(List.of("out16"), tagsOfType(drained, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT));
    assertEquals(List.of("end"), tagsOfType(drained, AccessibilityEvent.TYPE_TOUCH_INTERACTION_END));
    assertEquals(List.of("focus"), tagsOfType(drained, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED));
    assertEquals(List.of("win"), tagsOfType(drained, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED));
    assertEquals(List.of("kbd"), tagsOfType(drained, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED));
  }

  @Test
  public void overloadedHoverBurst_keepsLatestHoverPerWindowIndependently() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, true);
    for (int i = 0; i < 3; i++) {
      AccessibilityEvent w1Enter = event(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, "w1_in" + i);
      org.robolectric.util.ReflectionHelpers.callInstanceMethod(
          w1Enter, "setWindowId", org.robolectric.util.ReflectionHelpers.ClassParameter.from(int.class, 101));
      AccessibilityEvent w2Enter = event(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, "w2_in" + i);
      org.robolectric.util.ReflectionHelpers.callInstanceMethod(
          w2Enter, "setWindowId", org.robolectric.util.ReflectionHelpers.ClassParameter.from(int.class, 202));
      queue.enqueue(w1Enter);
      queue.enqueue(w2Enter);
    }

    List<AccessibilityEvent> drained = drain();
    assertEquals(
        List.of("w1_in2", "w2_in2"),
        tagsOfType(drained, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER));
  }

  @Test
  public void explorationKeepsEachFocusAheadOfBacklogWhileCoalescingOverloadedHovers() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, true);
    queue.enqueue(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "noise"));
    for (int i = 0; i < 27; i++) {
      queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, "in" + i));
      queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "item" + i));
      queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, "out" + i));
    }
    queue.enqueue(event(AccessibilityEvent.TYPE_TOUCH_INTERACTION_END, "end"));

    List<AccessibilityEvent> drained = drain();
    assertEquals(List.of("in26"), tagsOfType(drained, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER));
    assertEquals(List.of("out26"), tagsOfType(drained, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT));
    assertEquals(27, tagsOfType(drained, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED).size());
    assertEquals("noise", tagOf(drained.get(drained.size() - 1)));

    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "old"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "new"));
    assertEquals("new", tagOf(queue.dequeue()));
    assertEquals(true, queue.isEmpty());
  }

  @Test
  public void missingExplorationEndCannotDisableFocusCoalescingIndefinitely() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.INPUT_PRIORITY, true);
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, "in"));
    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(301));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "old"));
    queue.enqueue(event(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, "new"));
    assertEquals("in", tagOf(queue.dequeue()));
    assertEquals("new", tagOf(queue.dequeue()));
    assertEquals(true, queue.isEmpty());
  }
}
