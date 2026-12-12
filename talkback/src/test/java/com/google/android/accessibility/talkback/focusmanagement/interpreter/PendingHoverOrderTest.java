package com.google.android.accessibility.talkback.focusmanagement.interpreter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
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

  @Test
  public void nodeAndSessionMatch_blocksOutOfOrderExitAndMissingIdentity() {
    AccessibilityNodeInfo rawA = AccessibilityNodeInfo.obtain();
    rawA.setText("Item A");
    rawA.setViewIdResourceName("com.example:id/item_a");
    AccessibilityNodeInfo rawACopy = AccessibilityNodeInfo.obtain(rawA);
    AccessibilityNodeInfo rawB = AccessibilityNodeInfo.obtain();
    rawB.setText("Item B");
    rawB.setViewIdResourceName("com.example:id/item_b");
    AccessibilityNodeInfoCompat nodeA = AccessibilityNodeInfoCompat.wrap(rawA);
    AccessibilityNodeInfoCompat nodeACopy = AccessibilityNodeInfoCompat.wrap(rawACopy);
    AccessibilityNodeInfoCompat nodeB = AccessibilityNodeInfoCompat.wrap(rawB);

    AccessibilityEvent enterB = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER);
    AccessibilityEvent exitA = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_HOVER_EXIT);
    enterB.setPackageName("com.google.android.googlequicksearchbox");
    exitA.setPackageName("com.google.android.googlequicksearchbox");
    shadowOf(enterB).setWindowId(4);
    shadowOf(exitA).setWindowId(4);
    enterB.setEventTime(100);
    exitA.setEventTime(105);

    // Same window/package/session and matching node identity -> completes hover.
    assertTrue(TouchExplorationInterpreter.completesHover(enterB, exitA, 7L, 7L, nodeA, nodeACopy));
    // Out-of-order HOVER_EXIT A after HOVER_ENTER B -> must NOT flush pendingHover B.
    assertFalse(TouchExplorationInterpreter.completesHover(enterB, exitA, 7L, 7L, nodeB, nodeA));
    // Different touch session -> must NOT flush.
    assertFalse(TouchExplorationInterpreter.completesHover(enterB, exitA, 6L, 7L, nodeA, nodeACopy));
    // Missing node identity -> must NOT force-flush on exit (preserve final feedback until dwell/lift).
    assertFalse(TouchExplorationInterpreter.completesHover(enterB, exitA, 7L, 7L, null, nodeA));
    assertFalse(TouchExplorationInterpreter.completesHover(enterB, exitA, 7L, 7L, nodeA, null));
  }
}
