package com.google.android.accessibility.talkback.actor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.input.ScrollEventInterpreter;
import com.google.android.accessibility.utils.input.ScrollEventInterpreter.ScrollTimeout;
import com.google.android.accessibility.utils.monitor.TouchMonitor;
import com.google.android.accessibility.utils.output.ScrollActionRecord;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

/**
 * Tests that {@link AutoScrollActor} preserves the previous auto-scroll record in {@code
 * finishedScrollActionRecord} when a new scroll action supersedes an active or recently finished
 * one, so {@link ScrollEventInterpreter} drops trailing events instead of misclassifying them as
 * manual scrolls.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AutoScrollActorRecordTest {

  @Test
  public void supersedingActiveScrollPreservesPreviousRecordAndDropsTrailingEvents() {
    ShadowSystemClock.advanceBy(10_000, TimeUnit.MILLISECONDS);
    AutoScrollActor actor = new AutoScrollActor();
    actor.setPipeline(feedback -> true);

    AccessibilityNodeInfo listRaw = AccessibilityNodeInfo.obtain();
    listRaw.setScrollable(true);
    listRaw.setClassName("androidx.recyclerview.widget.RecyclerView");
    AccessibilityNodeInfoCompat list = AccessibilityNodeInfoCompat.wrap(listRaw);

    // First auto-scroll (e.g. ScrollAhead or attempt=0) at T1.
    long t1 = SystemClock.uptimeMillis();
    assertTrue(
        actor.scroll(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            /* node= */ null,
            list,
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            "FOCUS",
            ScrollTimeout.SCROLL_TIMEOUT_LONG,
            /* autoScrollAttempt= */ 0,
            Bundle.EMPTY,
            /* autoScrollChecker= */ null,
            /* eventId= */ null));
    ScrollActionRecord firstRecord = actor.stateReader.get();
    assertNotNull(firstRecord);
    assertEquals(t1, firstRecord.autoScrolledTime);

    // Advance 80 ms and issue a superseding auto-scroll (e.g. FOCUS or attempt=1) at T2.
    ShadowSystemClock.advanceBy(80, TimeUnit.MILLISECONDS);
    long t2 = SystemClock.uptimeMillis();
    assertTrue(
        actor.scroll(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            /* node= */ null,
            list,
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            "FOCUS",
            ScrollTimeout.SCROLL_TIMEOUT_LONG,
            /* autoScrollAttempt= */ 1,
            Bundle.EMPTY,
            /* autoScrollChecker= */ null,
            /* eventId= */ null));

    ScrollActionRecord secondRecord = actor.stateReader.get();
    assertNotNull(secondRecord);
    assertEquals(t2, secondRecord.autoScrolledTime);
    assertEquals(firstRecord, actor.stateReader.getFinishedScrollActionRecord());

    // Wire ScrollEventInterpreter to actor.stateReader and deliver a trailing event from T1 + 40
    // (before T2). It must be ignored as a trailing event from the finished auto-scroll, NOT
    // delivered as ACTION_MANUAL_SCROLL.
    List<ScrollEventInterpreter.ScrollEventInterpretation> delivered = new ArrayList<>();
    ScrollEventInterpreter interpreter =
        new ScrollEventInterpreter(
            /* audioPlaybackMonitor= */ null,
            new TouchMonitor(),
            /* supportMultipleAutoScroll= */ false);
    interpreter.setScrollActorState(actor.stateReader);
    interpreter.setFinishedScrollActionRecord(actor.stateReader::getFinishedScrollActionRecord);
    interpreter.addListener((event, interpretation, eventId) -> delivered.add(interpretation));

    AccessibilityEvent trailingEvent =
        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
    trailingEvent.setEventTime(t1 + 40);
    trailingEvent.setScrollDeltaY(120);
    shadowOf(trailingEvent).setSourceNode(listRaw);

    interpreter.onAccessibilityEvent(trailingEvent, /* eventId= */ null);
    assertTrue(
        "Trailing event from superseded auto-scroll should be dropped, not misclassified",
        delivered.isEmpty());

    // An event from the new auto-scroll (at T2 + 10) must still be recognized as ACTION_AUTO_SCROLL.
    AccessibilityEvent activeEvent =
        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
    activeEvent.setEventTime(t2 + 10);
    activeEvent.setScrollDeltaY(120);
    shadowOf(activeEvent).setSourceNode(listRaw);

    interpreter.onAccessibilityEvent(activeEvent, /* eventId= */ null);
    assertEquals(1, delivered.size());
    assertEquals(ScrollActionRecord.ACTION_AUTO_SCROLL, delivered.get(0).userAction);

    trailingEvent.recycle();
    activeEvent.recycle();
  }

  @Test
  public void startingNewScrollAfterResetPreservesFinishedRecord() {
    ShadowSystemClock.advanceBy(20_000, TimeUnit.MILLISECONDS);
    AutoScrollActor actor = new AutoScrollActor();
    actor.setPipeline(feedback -> true);

    AccessibilityNodeInfo listRaw = AccessibilityNodeInfo.obtain();
    listRaw.setScrollable(true);
    AccessibilityNodeInfoCompat list = AccessibilityNodeInfoCompat.wrap(listRaw);

    assertTrue(
        actor.scroll(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            /* node= */ null,
            list,
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            "FOCUS",
            ScrollTimeout.SCROLL_TIMEOUT_LONG,
            /* autoScrollAttempt= */ 0,
            Bundle.EMPTY,
            /* autoScrollChecker= */ null,
            /* eventId= */ null));
    ScrollActionRecord firstRecord = actor.stateReader.get();
    actor.resetScrollActionRecords();
    assertNull(actor.stateReader.get());
    assertEquals(firstRecord, actor.stateReader.getFinishedScrollActionRecord());

    ShadowSystemClock.advanceBy(30, TimeUnit.MILLISECONDS);
    assertTrue(
        actor.scroll(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            /* node= */ null,
            list,
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            "FOCUS",
            ScrollTimeout.SCROLL_TIMEOUT_LONG,
            /* autoScrollAttempt= */ 0,
            Bundle.EMPTY,
            /* autoScrollChecker= */ null,
            /* eventId= */ null));

    assertEquals(firstRecord, actor.stateReader.getFinishedScrollActionRecord());
  }

  @Test
  public void duplicateZeroAttemptFocusScrollWhileActiveIsDeduplicated() {
    ShadowSystemClock.advanceBy(30_000, TimeUnit.MILLISECONDS);
    AutoScrollActor actor = new AutoScrollActor();
    int[] feedbackCount = {0};
    actor.setPipeline(feedback -> {
      feedbackCount[0]++;
      return true;
    });

    AccessibilityNodeInfo listRaw = AccessibilityNodeInfo.obtain();
    listRaw.setScrollable(true);
    AccessibilityNodeInfoCompat list = AccessibilityNodeInfoCompat.wrap(listRaw);

    assertTrue(
        actor.scroll(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            /* node= */ null,
            list,
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            ScrollActionRecord.FOCUS,
            ScrollTimeout.SCROLL_TIMEOUT_LONG,
            /* autoScrollAttempt= */ 0,
            Bundle.EMPTY,
            /* autoScrollChecker= */ null,
            /* eventId= */ null));
    assertEquals(1, feedbackCount[0]);

    // A duplicate zero-attempt focus scroll on the same list within 250 ms while still active
    // must be deduplicated without sending a second framework scroll action.
    ShadowSystemClock.advanceBy(40, TimeUnit.MILLISECONDS);
    assertTrue(
        actor.scroll(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            /* node= */ null,
            list,
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            ScrollActionRecord.FOCUS,
            ScrollTimeout.SCROLL_TIMEOUT_LONG,
            /* autoScrollAttempt= */ 0,
            Bundle.EMPTY,
            /* autoScrollChecker= */ null,
            /* eventId= */ null));
    assertEquals(1, feedbackCount[0]);

    // An explicit retry (autoScrollAttempt=1) is still allowed.
    assertTrue(
        actor.scroll(
            ScrollActionRecord.ACTION_AUTO_SCROLL,
            /* node= */ null,
            list,
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            ScrollActionRecord.FOCUS,
            ScrollTimeout.SCROLL_TIMEOUT_LONG,
            /* autoScrollAttempt= */ 1,
            Bundle.EMPTY,
            /* autoScrollChecker= */ null,
            /* eventId= */ null));
    assertEquals(2, feedbackCount[0]);
  }
}
