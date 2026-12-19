package com.google.android.accessibility.utils.gestures;

import static org.junit.Assert.*;

import android.content.Context;
import android.view.InputDevice;
import android.view.MotionEvent;
import com.google.android.accessibility.utils.Performance;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "mdpi")
public class MultiFingerDirectionalGestureTest {
  private Context context;
  private int lastState;
  private long time;

  @Before
  public void setUp() {
    context = RuntimeEnvironment.getApplication();
    lastState = GestureMatcher.STATE_CLEAR;
    time = 100L;
  }

  private MultiFingerDirectionalGesture create(int fingers, int id, int first, int second) {
    lastState = GestureMatcher.STATE_CLEAR;
    return new MultiFingerDirectionalGesture(
        context,
        fingers,
        id,
        first,
        second,
        (gestureId, state, event) -> lastState = state,
        event -> {});
  }

  private void send(MultiFingerDirectionalGesture matcher, int action, int count, float x, float y) {
    MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[count];
    MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
    for (int i = 0; i < count; i++) {
      props[i] = new MotionEvent.PointerProperties();
      props[i].id = i;
      props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
      coords[i] = new MotionEvent.PointerCoords();
      coords[i].x = x + i * 70f;
      coords[i].y = y;
      coords[i].pressure = 1f;
    }
    MotionEvent event = MotionEvent.obtain(
        100L, time += 20L, action, count, props, coords,
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
    try {
      matcher.onMotionEvent(Performance.EVENT_ID_UNTRACKED, event);
    } finally {
      event.recycle();
    }
  }

  private void performTwoStroke(
      MultiFingerDirectionalGesture matcher, int fingers,
      float startX, float startY, float midX, float midY, float endX, float endY) {
    send(matcher, MotionEvent.ACTION_DOWN, 1, startX, startY);
    for (int f = 2; f <= fingers; f++) {
      send(matcher, MotionEvent.ACTION_POINTER_DOWN | ((f - 1) << MotionEvent.ACTION_POINTER_INDEX_SHIFT), f, startX, startY);
    }
    for (int s = 1; s <= 5; s++) {
      float t = s / 5f;
      send(matcher, MotionEvent.ACTION_MOVE, fingers,
          startX + (midX - startX) * t, startY + (midY - startY) * t);
    }
    for (int s = 1; s <= 5; s++) {
      float t = s / 5f;
      send(matcher, MotionEvent.ACTION_MOVE, fingers,
          midX + (endX - midX) * t, midY + (endY - midY) * t);
    }
    for (int f = fingers; f >= 2; f--) {
      send(matcher, MotionEvent.ACTION_POINTER_UP | ((f - 1) << MotionEvent.ACTION_POINTER_INDEX_SHIFT), f, endX, endY);
    }
    send(matcher, MotionEvent.ACTION_UP, 1, endX, endY);
  }

  @Test
  public void threeFingerUpThenDownCompletes() {
    MultiFingerDirectionalGesture m = create(3, 10101, MultiFingerDirectionalGesture.UP, MultiFingerDirectionalGesture.DOWN);
    performTwoStroke(m, 3, 200, 600, 200, 420, 200, 600);
    assertEquals(GestureMatcher.STATE_GESTURE_COMPLETED, lastState);
  }

  @Test
  public void fourFingerLeftThenRightCompletes() {
    MultiFingerDirectionalGesture m = create(4, 10203, MultiFingerDirectionalGesture.LEFT, MultiFingerDirectionalGesture.RIGHT);
    performTwoStroke(m, 4, 400, 500, 220, 500, 400, 500);
    assertEquals(GestureMatcher.STATE_GESTURE_COMPLETED, lastState);
  }

  @Test
  public void threeFingerStraightSwipeDoesNotComplete() {
    MultiFingerDirectionalGesture m = create(3, 10101, MultiFingerDirectionalGesture.UP, MultiFingerDirectionalGesture.DOWN);
    send(m, MotionEvent.ACTION_DOWN, 1, 200, 600);
    send(m, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, 200, 600);
    send(m, MotionEvent.ACTION_POINTER_DOWN | (2 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 3, 200, 600);
    for (int s = 1; s <= 6; s++) send(m, MotionEvent.ACTION_MOVE, 3, 200, 600 - s * 30);
    send(m, MotionEvent.ACTION_POINTER_UP | (2 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 3, 200, 420);
    send(m, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, 200, 420);
    send(m, MotionEvent.ACTION_UP, 1, 200, 420);
    assertEquals(GestureMatcher.STATE_GESTURE_CANCELED, lastState);
  }

  @Test
  public void fourFingerGestureDoesNotTriggerOnThreeFingers() {
    MultiFingerDirectionalGesture m = create(4, 10201, MultiFingerDirectionalGesture.UP, MultiFingerDirectionalGesture.DOWN);
    performTwoStroke(m, 3, 200, 600, 200, 420, 200, 600);
    assertEquals(GestureMatcher.STATE_GESTURE_CANCELED, lastState);
  }
}
