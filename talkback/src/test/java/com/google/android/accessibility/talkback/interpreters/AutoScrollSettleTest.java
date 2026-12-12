package com.google.android.accessibility.talkback.interpreters;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.accessibility.AccessibilityEvent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AutoScrollSettleTest {
  @Test
  public void quietScrollKeepsItsNormalSettleDelay() {
    assertEquals(32, AutoScrollInterpreter.AutoScrollHandler.settleDelay(1000, 1000, 32));
  }

  @Test
  public void repeatedEventsCannotExtendTheWaitPastTheDeadline() {
    assertEquals(32, AutoScrollInterpreter.AutoScrollHandler.settleDelay(1000, 1050, 32));
    assertEquals(20, AutoScrollInterpreter.AutoScrollHandler.settleDelay(1000, 1100, 32));
    assertEquals(0, AutoScrollInterpreter.AutoScrollHandler.settleDelay(1000, 1120, 32));
  }

  @Test
  public void rangeMustReferToRealVisibleItemsBeforeSkippingSettleDelay() {
    AccessibilityEvent event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
    event.setItemCount(20);
    event.setFromIndex(5);
    event.setToIndex(9);
    assertTrue(AutoScrollInterpreter.hasVisibleItemRange(event));
    event.setToIndex(20);
    assertFalse(AutoScrollInterpreter.hasVisibleItemRange(event));
    event.setToIndex(3);
    assertFalse(AutoScrollInterpreter.hasVisibleItemRange(event));
    event.recycle();
  }

  @Test
  public void delayedScrollResponseOnlyWaitsForRemainingBudget() {
    long start = AutoScrollInterpreter.AutoScrollHandler.rangeStart(-1, 750, 1000);
    assertEquals(16, AutoScrollInterpreter.AutoScrollHandler.settleDelay(start, 1000, 120));
    assertEquals(start, AutoScrollInterpreter.AutoScrollHandler.rangeStart(start, 750, 1010));
    assertEquals(6, AutoScrollInterpreter.AutoScrollHandler.settleDelay(start, 1010, 120));
    assertEquals(-1, AutoScrollInterpreter.AutoScrollHandler.rangeStart(-1, 1100, 1000));
  }
}
