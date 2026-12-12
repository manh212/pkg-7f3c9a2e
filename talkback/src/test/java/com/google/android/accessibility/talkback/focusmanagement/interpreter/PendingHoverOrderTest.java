package com.google.android.accessibility.talkback.focusmanagement.interpreter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class PendingHoverOrderTest {
  @Test
  public void exitMustFollowEnterInTheSameApplicationWindow() {
    AccessibilityEvent enter = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER);
    AccessibilityEvent exit = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT);
    enter.setEventTime(100);
    enter.setPackageName("chat");
    exit.setPackageName("chat");
    shadowOf(enter).setWindowId(4);
    shadowOf(exit).setWindowId(4);
    exit.setEventTime(101);
    assertTrue(TouchExplorationInterpreter.orderedInSameWindow(enter, exit));
    exit.setEventTime(99);
    assertFalse(TouchExplorationInterpreter.orderedInSameWindow(enter, exit));
    exit.setEventTime(105);
    shadowOf(exit).setWindowId(8);
    assertFalse(TouchExplorationInterpreter.orderedInSameWindow(enter, exit));
    shadowOf(exit).setWindowId(4);
    exit.setPackageName("launcher");
    assertFalse(TouchExplorationInterpreter.orderedInSameWindow(enter, exit));
  }

  @Test
  public void leavingThePreviousRowCannotFlushTheNextRow() {
    AccessibilityEvent enter = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER);
    AccessibilityEvent exit = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT);
    enter.setEventTime(100);
    exit.setEventTime(101);
    enter.setPackageName("chat");
    exit.setPackageName("chat");
    AccessibilityNodeInfo row = AccessibilityNodeInfo.obtain(new View(RuntimeEnvironment.getApplication()));
    row.setUniqueId("B");
    shadowOf(enter).setSourceNode(row);
    shadowOf(enter).setWindowId(4);
    shadowOf(exit).setWindowId(4);
    AccessibilityNodeInfoCompat earlier = AccessibilityNodeInfoCompat.obtain(new View(RuntimeEnvironment.getApplication()));
    earlier.setUniqueId("A");
    assertNull(TouchExplorationInterpreter.matchingPendingSource(enter, exit, earlier));
    AccessibilityNodeInfoCompat recycled = AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain(row));
    recycled.setUniqueId("C");
    assertNull(TouchExplorationInterpreter.matchingPendingSource(enter, exit, recycled));
    assertNotNull(TouchExplorationInterpreter.matchingPendingSource(
        enter, exit, AccessibilityNodeInfoCompat.wrap(row)));
  }
}
