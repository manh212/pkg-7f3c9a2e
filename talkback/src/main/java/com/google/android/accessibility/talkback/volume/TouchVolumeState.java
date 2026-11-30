package com.google.android.accessibility.talkback.volume;

import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import java.util.ArrayDeque;

public final class TouchVolumeState {
  private static final int MAX_TRANSITIONS = 12;
  private record Transition(long time, boolean touching) {}

  private final ArrayDeque<Transition> transitions = new ArrayDeque<>();
  private boolean interacting;
  private boolean exploring;
  private long lastMotionTime = -1;

  public synchronized void onEvent(int eventType, long eventTime) {
    if (eventTime < lastMotionTime) {
      return;
    }
    switch (eventType) {
      case AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> interacting = true;
      case AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
        interacting = false;
        exploring = false;
      }
      case AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START -> exploring = true;
      case AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END -> exploring = false;
      default -> { return; }
    }
    record(eventTime);
  }

  public synchronized void onMotion(int action, long eventTime) {
    if (eventTime < lastMotionTime) {
      return;
    }
    switch (action) {
      case MotionEvent.ACTION_DOWN -> interacting = true;
      case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        interacting = false;
        exploring = false;
      }
      default -> { return; }
    }
    lastMotionTime = eventTime;
    record(eventTime);
  }

  private void record(long eventTime) {
    while (!transitions.isEmpty() && transitions.getLast().time() > eventTime) {
      transitions.removeLast();
    }
    boolean touching = interacting || exploring;
    if (transitions.isEmpty() || transitions.getLast().touching() != touching) {
      if (transitions.size() == MAX_TRANSITIONS) transitions.removeFirst();
      transitions.addLast(new Transition(eventTime, touching));
    }
  }

  public synchronized boolean isTouching() {
    return interacting || exploring;
  }

  public synchronized boolean wasTouching(long eventTime, boolean fallback) {
    var iterator = transitions.descendingIterator();
    while (iterator.hasNext()) {
      Transition transition = iterator.next();
      if (transition.time() <= eventTime) return transition.touching();
    }
    return fallback;
  }

  public synchronized void reset() {
    interacting = false;
    exploring = false;
    lastMotionTime = -1;
    transitions.clear();
  }
}
