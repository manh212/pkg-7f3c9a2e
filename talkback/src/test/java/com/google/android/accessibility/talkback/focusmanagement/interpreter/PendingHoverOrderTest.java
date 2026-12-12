package com.google.android.accessibility.talkback.focusmanagement.interpreter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.view.accessibility.AccessibilityEvent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class PendingHoverOrderTest {
  @Test
  public void exitFlushesOnlyAnEarlierEnterInTheSameApplicationWindow() {
    AccessibilityEvent enter = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER);
    AccessibilityEvent exit = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT);
    enter.setEventTime(100);
    enter.setPackageName("chat");
    exit.setPackageName("chat");
    shadowOf(enter).setWindowId(4);
    shadowOf(exit).setWindowId(4);
    exit.setEventTime(101);
    assertTrue(TouchExplorationInterpreter.completesHover(enter, exit));
    exit.setEventTime(99);
    assertFalse(TouchExplorationInterpreter.completesHover(enter, exit));
    exit.setEventTime(105);
    shadowOf(exit).setWindowId(8);
    assertFalse(TouchExplorationInterpreter.completesHover(enter, exit));
    shadowOf(exit).setWindowId(4);
    exit.setPackageName("launcher");
    assertFalse(TouchExplorationInterpreter.completesHover(enter, exit));
  }
}
