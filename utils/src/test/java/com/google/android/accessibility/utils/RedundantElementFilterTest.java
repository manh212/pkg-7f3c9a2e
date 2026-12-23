package com.google.android.accessibility.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RedundantElementFilterTest {

  @After
  public void tearDown() {
    RedundantElementFilter.configure(false, false, false, 3.0f);
  }

  @Test
  public void allDisabled_neverFilters() {
    RedundantElementFilter.configure(false, false, false, 3.0f);
    AccessibilityNodeInfoCompat node = createNode("android.view.View", new Rect(0, 0, 10, 10), false);
    assertFalse(RedundantElementFilter.shouldFilterNode(node));
  }

  @Test
  public void smallUnlabeledLeaf_filteredWhenEnabled() {
    RedundantElementFilter.configure(true, false, false, 3.0f);
    AccessibilityNodeInfoCompat tiny = createNode("android.view.View", new Rect(0, 0, 24, 24), false);
    assertTrue(RedundantElementFilter.shouldFilterNode(tiny));

    AccessibilityNodeInfoCompat labeled = createNode("android.view.View", new Rect(0, 0, 24, 24), false);
    labeled.setContentDescription("Close");
    assertFalse(RedundantElementFilter.shouldFilterNode(labeled));

    AccessibilityNodeInfoCompat large = createNode("android.view.View", new Rect(0, 0, 120, 120), false);
    assertFalse(RedundantElementFilter.shouldFilterNode(large));
  }

  @Test
  public void decorativeWebImage_filteredWhenEnabledAndNotClickable() {
    RedundantElementFilter.configure(false, true, false, 3.0f);
    AccessibilityNodeInfoCompat image = createNode("android.widget.Image", new Rect(0, 0, 200, 200), true);
    assertTrue(RedundantElementFilter.shouldFilterNode(image));

    image.setClickable(true);
    assertFalse(RedundantElementFilter.shouldFilterNode(image));

    AccessibilityNodeInfoCompat labeledImage = createNode("android.widget.Image", new Rect(0, 0, 200, 200), true);
    labeledImage.setContentDescription("Banner photo");
    assertFalse(RedundantElementFilter.shouldFilterNode(labeledImage));
  }

  @Test
  public void strictWebFilter_filtersEmptyWebLeafButKeepsClickableOrLabeled() {
    RedundantElementFilter.configure(false, false, true, 3.0f);
    AccessibilityNodeInfoCompat emptyWeb = createNode("android.view.View", new Rect(0, 0, 300, 80), true);
    assertTrue(RedundantElementFilter.shouldFilterNode(emptyWeb));

    emptyWeb.setClickable(true);
    assertFalse(RedundantElementFilter.shouldFilterNode(emptyWeb));

    AccessibilityNodeInfoCompat textWeb = createNode("android.view.View", new Rect(0, 0, 300, 80), true);
    textWeb.setText("Article paragraph");
    assertFalse(RedundantElementFilter.shouldFilterNode(textWeb));
  }

  private static AccessibilityNodeInfoCompat createNode(String className, Rect bounds, boolean web) {
    AccessibilityNodeInfo raw = AccessibilityNodeInfo.obtain();
    raw.setClassName(className);
    raw.setBoundsInScreen(bounds);
    if (web) {
      raw.addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT);
    }
    return AccessibilityNodeInfoCompat.wrap(raw);
  }
}
