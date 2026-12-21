package com.google.android.accessibility.talkback.interpreters;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.accessibility.AccessibilityEvent;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.input.ScrollEventInterpreter.ScrollEventInterpretation;
import com.google.android.accessibility.utils.output.ScrollActionRecord;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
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

  @Test
  public void retryWithSameInstanceAndTimestampRejectsPreviousCompletion() {
    ScrollActionRecord first = new ScrollActionRecord(
        3, null, null, ScrollActionRecord.ACTION_AUTO_SCROLL, 1000, ScrollActionRecord.FOCUS);
    ScrollActionRecord retry = new ScrollActionRecord(
        3, null, null, ScrollActionRecord.ACTION_AUTO_SCROLL, 1000, ScrollActionRecord.FOCUS);
    AutoScrollInterpreter.AutoScrollHandler handler =
        new AutoScrollInterpreter.AutoScrollHandler(new AutoScrollInterpreter());
    handler.prepareScroll(first, true);
    assertTrue(handler.matchesPending(first));
    assertFalse(handler.matchesPending(retry));
    handler.prepareScroll(retry, true);
    assertFalse(handler.matchesPending(first));
    assertTrue(handler.matchesPending(retry));
    assertFalse(AutoScrollInterpreter.belongsToAttempt(999, retry));
    assertTrue(AutoScrollInterpreter.belongsToAttempt(1000, retry));
    handler.removeHandleAutoScrollSuccessMessages();
    assertFalse(handler.matchesPending(retry));
  }

  @Test
  public void unknownDeltaCannotAccumulateAsMovement() {
    assertEquals(12, AutoScrollInterpreter.AutoScrollHandler.addDelta(
        12, AccessibilityEventUtils.DELTA_UNDEFINED));
    assertEquals(0, AutoScrollInterpreter.AutoScrollHandler.addDelta(12, -12));
  }

  @Test
  public void contentChangedEventWithRealScrollDirectionIsEligibleForAutoScroll() {
    AccessibilityEvent scrolled = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
    AccessibilityEvent contentChanged =
        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
    ScrollEventInterpretation moved =
        new ScrollEventInterpretation(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            TraversalStrategy.SEARCH_FOCUS_BACKWARD,
            true,
            false,
            true,
            false,
            5);
    ScrollEventInterpretation duplicate =
        new ScrollEventInterpretation(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            TraversalStrategy.SEARCH_FOCUS_BACKWARD,
            true,
            true,
            true,
            false,
            5);
    ScrollEventInterpretation unknownDirection =
        new ScrollEventInterpretation(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            TraversalStrategy.SEARCH_FOCUS_UNKNOWN,
            true,
            false,
            true,
            false,
            5);

    assertTrue(AutoScrollInterpreter.isEligibleAutoScrollEvent(scrolled, unknownDirection));
    assertTrue(AutoScrollInterpreter.isEligibleAutoScrollEvent(contentChanged, moved));
    assertFalse(AutoScrollInterpreter.isEligibleAutoScrollEvent(contentChanged, duplicate));
    assertFalse(AutoScrollInterpreter.isEligibleAutoScrollEvent(contentChanged, unknownDirection));

    scrolled.recycle();
    contentChanged.recycle();
  }
}
