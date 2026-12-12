package com.google.android.accessibility.talkback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertThrows;
import static org.robolectric.Shadows.shadowOf;

import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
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
}
