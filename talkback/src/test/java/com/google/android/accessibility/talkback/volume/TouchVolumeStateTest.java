package com.google.android.accessibility.talkback.volume;

import static android.view.MotionEvent.ACTION_DOWN;
import static android.view.MotionEvent.ACTION_UP;
import static android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_START;
import static android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_END;
import static android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START;
import static android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class TouchVolumeStateTest {
  @Test
  public void explorationCanIdentifyTouchWithoutInteractionStart() {
    TouchVolumeState state = new TouchVolumeState();
    state.onEvent(TYPE_TOUCH_EXPLORATION_GESTURE_START, 1);
    assertTrue(state.isTouching());
    state.onEvent(TYPE_TOUCH_EXPLORATION_GESTURE_END, 2);
    assertFalse(state.isTouching());
  }

  @Test
  public void endingExplorationDoesNotEndPhysicalTouch() {
    TouchVolumeState state = new TouchVolumeState();
    state.onEvent(TYPE_TOUCH_INTERACTION_START, 3);
    state.onEvent(TYPE_TOUCH_EXPLORATION_GESTURE_START, 4);
    state.onEvent(TYPE_TOUCH_EXPLORATION_GESTURE_END, 5);
    assertTrue(state.isTouching());
    state.onEvent(TYPE_TOUCH_INTERACTION_END, 6);
    assertFalse(state.isTouching());
  }

  @Test
  public void interactionEndClearsAnUnfinishedExploration() {
    TouchVolumeState state = new TouchVolumeState();
    state.onEvent(TYPE_TOUCH_EXPLORATION_GESTURE_START, 7);
    state.onEvent(TYPE_TOUCH_INTERACTION_END, 8);
    assertFalse(state.isTouching());
    state.onEvent(TYPE_TOUCH_INTERACTION_START, 9);
    state.reset();
    assertFalse(state.isTouching());
  }
  @Test
  public void usesContactAtTheMomentTheVolumeKeyWasPressed() {
    TouchVolumeState state = new TouchVolumeState();
    state.onMotion(ACTION_DOWN, 100);
    state.onMotion(ACTION_UP, 110);
    state.onEvent(TYPE_TOUCH_EXPLORATION_GESTURE_START, 105);

    assertTrue(state.wasTouching(109, false));
    assertFalse(state.wasTouching(111, true));
    assertFalse(state.isTouching());
  }
}
