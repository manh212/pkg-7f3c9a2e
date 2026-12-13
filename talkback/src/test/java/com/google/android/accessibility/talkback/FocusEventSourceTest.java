package com.google.android.accessibility.talkback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertThrows;
import static org.robolectric.Shadows.shadowOf;

import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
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

  @Test
  public void knownParentsStayInsideOneFocusAndOneWindow() {
    AccessibilityNodeInfoCompat child = webNode(1, 1);
    AccessibilityNodeInfoCompat parent = webNode(1, 2);
    AccessibilityNodeInfoCompat foreign = webNode(2, 3);
    AccessibilityNodeInfoUtils.withFocusParents(() -> {
      AccessibilityNodeInfoUtils.rememberFocusParent(child, foreign);
      assertEquals(null, AccessibilityNodeInfoUtils.parentForFocus(child));
      AccessibilityNodeInfoUtils.rememberFocusParent(child, parent);
      AccessibilityNodeInfoCompat resolved = AccessibilityNodeInfoUtils.parentForFocus(child);
      assertEquals(parent, resolved);
      assertNotSame(parent, resolved);
    });
    assertEquals(null, AccessibilityNodeInfoUtils.parentForFocus(child));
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
