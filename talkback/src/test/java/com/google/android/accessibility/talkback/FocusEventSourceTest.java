package com.google.android.accessibility.talkback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertThrows;
import static org.robolectric.Shadows.shadowOf;

import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.focusmanagement.record.AccessibilityFocusActionHistory;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.Performance.EventId;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk = 34)
public final class FocusEventSourceTest {
  private static void source(AccessibilityEvent event, String label) {
    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    node.setText(label);
    shadowOf(event).setSourceNode(node);
  }

  @Test
  public void copiesAreIsolatedAndNestedDispatchRestoresOuterScope() {
    AccessibilityEvent a = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    AccessibilityEvent b = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    source(a, "first");
    source(b, "second");
    FocusEventSource.dispatch(a, () -> {
      AccessibilityNodeInfoCompat original = FocusEventSource.read(a);
      assertEquals("first", original.getText());
      source(a, "later");
      assertEquals("second", FocusEventSource.read(b).getText());
      FocusEventSource.dispatch(b, () -> assertEquals("second", FocusEventSource.read(b).getText()));
      AccessibilityNodeInfoCompat copy = FocusEventSource.read(a);
      assertNotSame(original.unwrap(), copy.unwrap());
      assertEquals("first", copy.getText());
    });
    assertEquals("later", FocusEventSource.read(a).getText());
  }

  @Test
  public void failureReleasesSourceBeforeNextDispatch() {
    AccessibilityEvent a = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    source(a, "first");
    assertThrows(IllegalStateException.class, () -> FocusEventSource.dispatch(a, () -> {
      FocusEventSource.read(a);
      throw new IllegalStateException();
    }));
    source(a, "next");
    assertEquals("next", FocusEventSource.read(a).getText());
  }

  @Test
  public void queueCopyUsesTheCapturedWebSourceOnlyDuringDispatch() {
    AccessibilityEvent event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    source(event, "later");
    AccessibilityNodeInfoCompat captured = AccessibilityNodeInfoCompat.obtain();
    captured.setText("captured");
    FocusEventSource.dispatch(event, captured, () -> {
      AccessibilityNodeInfoCompat first = FocusEventSource.read(event);
      assertNotSame(captured.unwrap(), first.unwrap());
      assertEquals("captured", first.getText());
      assertEquals("captured", FocusEventSource.read(event).getText());
    });
    assertEquals("later", FocusEventSource.read(event).getText());
    assertEquals("captured", captured.getText());
  }

  @Test
  public void newerNavigationAndExpiredProbesCannotCommit() {
    assertEquals(true, NavigationProbe.current(5, 5, 20, 28));
    assertEquals(false, NavigationProbe.current(4, 5, 20, 28));
    assertEquals(false, NavigationProbe.current(5, 5, 28, 28));
    assertEquals(false, NavigationProbe.current(5, 5, -1, 28));
  }

  @Test
  public void earlyWebReadOnlyRetriesAnUnchangedFocusOnceWithinTheOriginalDelay() {
    assertEquals(8L, NavigationProbe.webRetryDelay(true, true, 0));
    assertEquals(3L, NavigationProbe.webRetryDelay(true, true, 5));
    assertEquals(0L, NavigationProbe.webRetryDelay(true, false, 1));
    assertEquals(0L, NavigationProbe.webRetryDelay(false, true, 2));
    assertEquals(0L, NavigationProbe.webRetryDelay(true, true, 8));
    assertEquals(0L, NavigationProbe.webRetryDelay(true, true, -1));
  }

  @Test
  public void aWebResultMustStillBeFreshWhenTheMainThreadPicksItUp() {
    assertEquals(true, NavigationProbe.canUseWebResult(6, 6, 100, 118, 124));
    assertEquals(false, NavigationProbe.canUseWebResult(6, 7, 100, 118, 124));
    assertEquals(false, NavigationProbe.canUseWebResult(6, 6, 100, 118, 127));
    assertEquals(false, NavigationProbe.canUseWebResult(6, 6, 100, 132, 135));
    assertEquals(false, NavigationProbe.canUseWebResult(6, 6, 100, 118, 117));
  }

  @Test
  public void aProbeOnlyReadsTheNewestPendingMoveAndDoesNotConsumeIt() {
    AccessibilityFocusActionHistory history = new AccessibilityFocusActionHistory(
        org.robolectric.RuntimeEnvironment.getApplication());
    AccessibilityNodeInfoCompat start = webNode(1, 1);
    AccessibilityNodeInfoCompat next = webNode(1, 2);
    EventId first = new EventId(90, Performance.EVENT_TYPE_GESTURE, 1);
    EventId second = new EventId(91, Performance.EVENT_TYPE_GESTURE, 1);
    FocusActionInfo info = FocusActionInfo.builder()
        .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION).build();
    history.onPendingAccessibilityFocusActionOnWebElement(info, 100, null, first, start);
    assertEquals(info, history.reader.pendingWebAction(first, 100, next));
    assertEquals(null, history.reader.pendingWebAction(first, 101, next));
    assertEquals(null, history.reader.pendingWebAction(first, 100, webNode(2, 2)));
    assertEquals(null, history.reader.pendingWebAction(second, 100, next));
    assertEquals(info, history.getPendingWebFocusActionInfo());
    history.onPendingAccessibilityFocusActionOnWebElement(info, 102, null, second, start);
    assertEquals(null, history.reader.pendingWebAction(first, 100, next));
    assertEquals(null, history.reader.pendingWebAction(second, 102, next));
    history.clear();
    history.onPendingAccessibilityFocusActionOnWebElement(info, 102, null, second, start);
    assertEquals(info, history.reader.pendingWebAction(second, 102, next));
    history.onPendingAccessibilityFocusActionOnWebElement(info, 115, null, second, start);
    assertEquals(null, history.reader.pendingWebAction(second, 102, next));
    assertEquals(info, history.reader.pendingWebAction(second, 115, next));
    next.setPackageName("other.app");
    assertEquals(null, history.reader.pendingWebAction(second, 115, next));
  }

  @Test
  public void webReadAheadRequiresVisibleNewFocusInTheSameWindowAndPackage() {
    AccessibilityNodeInfoCompat pivot = webNode(8, 1);
    AccessibilityNodeInfoCompat next = webNode(8, 2);
    assertEquals(true, NavigationProbe.isNewWebFocus(pivot, next));
    assertEquals(false, NavigationProbe.isNewWebFocus(pivot, pivot));
    assertEquals(false, NavigationProbe.isNewWebFocus(pivot, webNode(7, 2)));
    next.setPassword(true);
    assertEquals(false, NavigationProbe.isNewWebFocus(pivot, next));
    next.setPassword(false);
    next.setEditable(true);
    assertEquals(false, NavigationProbe.isNewWebFocus(pivot, next));
    next.setEditable(false);
    next.setAccessibilityFocused(false);
    assertEquals(false, NavigationProbe.isNewWebFocus(pivot, next));
    next.setAccessibilityFocused(true);
    next.setPackageName("elsewhere");
    assertEquals(false, NavigationProbe.isNewWebFocus(pivot, next));
  }

  @Test
  public void webProbeSeparatesOldFocusFromFilteredTargets() {
    AccessibilityNodeInfoCompat pivot = webNode(1, 1);
    AccessibilityNodeInfoCompat next = webNode(1, 2);
    assertEquals(NavigationProbe.WebFocus.SAME, NavigationProbe.classifyWebFocus(pivot, pivot));
    assertEquals(NavigationProbe.WebFocus.NEW, NavigationProbe.classifyWebFocus(pivot, next));
    next.setEditable(true);
    assertEquals(NavigationProbe.WebFocus.EXCLUDED, NavigationProbe.classifyWebFocus(pivot, next));
    next.setVisibleToUser(false);
    assertEquals(NavigationProbe.WebFocus.HIDDEN, NavigationProbe.classifyWebFocus(pivot, next));
    assertEquals(NavigationProbe.WebFocus.FOREIGN,
        NavigationProbe.classifyWebFocus(pivot, webNode(2, 2)));
  }

  @Test
  public void webParentsAreIsolatedAcrossNestedDispatchAndClearedOnFailure() {
    ThreadLocal<java.util.Map<AccessibilityNodeInfoCompat, AccessibilityNodeInfoCompat>> cache =
        org.robolectric.util.ReflectionHelpers.getStaticField(
            com.google.android.accessibility.utils.AccessibilityNodeInfoUtils.class, "webFocusParents");
    AccessibilityNodeInfoCompat child = webNode(1, 1);
    AccessibilityNodeInfoCompat parent = webNode(1, 2);
    assertThrows(IllegalStateException.class, () ->
        com.google.android.accessibility.utils.AccessibilityNodeInfoUtils.withWebFocusParents(() -> {
          cache.get().put(child, parent);
          com.google.android.accessibility.utils.AccessibilityNodeInfoUtils.withWebFocusParents(
              () -> assertEquals(true, cache.get().isEmpty()));
          assertEquals(parent, cache.get().get(child));
          throw new IllegalStateException();
        }));
    assertEquals(null, cache.get());
  }

  private static AccessibilityNodeInfoCompat webNode(int windowId, long id) {
    AccessibilityNodeInfo raw = AccessibilityNodeInfo.obtain();
    android.view.accessibility.AccessibilityWindowInfo window =
        android.view.accessibility.AccessibilityWindowInfo.obtain();
    shadowOf(window).setId(windowId);
    shadowOf(raw).setAccessibilityWindowInfo(window);
    org.robolectric.util.ReflectionHelpers.setField(raw, "mWindowId", windowId);
    org.robolectric.util.ReflectionHelpers.setField(raw, "mSourceNodeId", id);
    raw.setAccessibilityFocused(true);
    raw.setVisibleToUser(true);
    raw.addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT);
    raw.setPackageName("browser");
    return AccessibilityNodeInfoCompat.wrap(raw);
  }
}
