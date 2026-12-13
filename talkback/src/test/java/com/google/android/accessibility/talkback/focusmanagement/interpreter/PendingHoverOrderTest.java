package com.google.android.accessibility.talkback.focusmanagement.interpreter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.eventprocessor.EventProcessingStats.Hover;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class PendingHoverOrderTest {
  @Test
  public void delayedExitAndEndCannotCloseANewerTouch() {
    for (int type : new int[] {AccessibilityEvent.TYPE_TOUCH_INTERACTION_END,
        AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT}) {
      AccessibilityEvent event = AccessibilityEvent.obtain(type);
      event.setEventTime(99);
      assertTrue(TouchExplorationInterpreter.precedesTouch(event, 100));
      event.setEventTime(100);
      assertFalse(TouchExplorationInterpreter.precedesTouch(event, 100));
      event.setEventTime(0);
      assertFalse(TouchExplorationInterpreter.precedesTouch(event, 100));
    }
  }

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
    assertTrue(TouchExplorationInterpreter.orderedInSameWindow(enter, exit));
    AccessibilityNodeInfoCompat source = AccessibilityNodeInfoCompat.wrap(enter.getSource());
    assertFalse(TouchExplorationInterpreter.sameHoverTarget(source, earlier));
    AccessibilityNodeInfoCompat recycled = AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain(row));
    recycled.setUniqueId("C");
    assertFalse(TouchExplorationInterpreter.sameHoverTarget(source, recycled));
    assertTrue(TouchExplorationInterpreter.sameHoverTarget(source, AccessibilityNodeInfoCompat.wrap(row)));
  }

  @Test
  public void onlyRapidBackloggedTargetsCanReplacePendingWork() {
    TouchExplorationInterpreter.HoverStream stream = new TouchExplorationInterpreter.HoverStream();
    AccessibilityEvent enter = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER);
    enter.setPackageName("chat");
    shadowOf(enter).setWindowId(4);
    enter.setEventTime(100);
    assertEquals(Hover.FIRST, stream.accept(enter, 210, true));
    enter.setEventTime(150);
    assertEquals(Hover.DEFERRED, stream.accept(enter, 210, true));
    enter.setEventTime(120);
    assertEquals(Hover.STALE, stream.accept(enter, 210, true));
    enter.setEventTime(194);
    assertEquals(Hover.DEFERRED, stream.accept(enter, 210, true));
    enter.setEventTime(195);
    assertEquals(Hover.FRESH, stream.accept(enter, 210, true));
    enter.setEventTime(256);
    assertEquals(Hover.SLOW, stream.accept(enter, 300, true));
    shadowOf(enter).setWindowId(7);
    assertEquals(Hover.FIRST, stream.accept(enter, 300, true));
    enter.setPackageName("other");
    assertEquals(Hover.FIRST, stream.accept(enter, 300, true));
    assertEquals(Hover.PROTECTED, stream.accept(enter, 300, false));
    assertEquals(Hover.FIRST, stream.accept(enter, 300, true));
    stream.reset();
    assertEquals(Hover.FIRST, stream.accept(enter, 300, true));
    enter.setEventTime(0);
    assertEquals(Hover.PROTECTED, stream.accept(enter, 300, true));
  }

  @Test
  public void typingAndSensitiveTargetsCannotBeCoalesced() {
    assertFalse(TouchExplorationInterpreter.ordinaryTarget(null));
    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    AccessibilityNodeInfoCompat target = AccessibilityNodeInfoCompat.wrap(node);
    assertTrue(TouchExplorationInterpreter.ordinaryTarget(target));
    node.setTextEntryKey(true);
    assertFalse(TouchExplorationInterpreter.ordinaryTarget(target));
    node.setTextEntryKey(false);
    node.setPassword(true);
    assertFalse(TouchExplorationInterpreter.ordinaryTarget(target));
    node.setPassword(false);
    node.setEditable(true);
    assertFalse(TouchExplorationInterpreter.ordinaryTarget(target));
    node.setEditable(false);
    node.setAccessibilityDataSensitive(true);
    assertFalse(TouchExplorationInterpreter.ordinaryTarget(target));
  }
}
