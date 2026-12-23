package com.google.android.accessibility.utils;

import android.graphics.Rect;
import android.text.TextUtils;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

public final class RedundantElementFilter {

  public static final float DEFAULT_SMALL_NODE_MAX_DP = 16f;
  private static final int DEFAULT_SMALL_NODE_MAX_PX = 48;

  private static volatile boolean filterSmallUnlabeledNodes = false;
  private static volatile boolean filterWebDecorativeImages = false;
  private static volatile boolean filterWebStrict = false;
  private static volatile int smallNodeMaxPx = DEFAULT_SMALL_NODE_MAX_PX;

  private RedundantElementFilter() {}

  public static void configure(
      boolean smallUnlabeled,
      boolean webDecorativeImages,
      boolean webStrict,
      float density) {
    filterSmallUnlabeledNodes = smallUnlabeled;
    filterWebDecorativeImages = webDecorativeImages;
    filterWebStrict = webStrict;
    smallNodeMaxPx = density > 0f ? Math.max(1, Math.round(DEFAULT_SMALL_NODE_MAX_DP * density)) : DEFAULT_SMALL_NODE_MAX_PX;
  }

  public static boolean isSmallUnlabeledFilterEnabled() {
    return filterSmallUnlabeledNodes;
  }

  public static boolean isWebDecorativeImageFilterEnabled() {
    return filterWebDecorativeImages;
  }

  public static boolean isWebStrictFilterEnabled() {
    return filterWebStrict;
  }

  public static boolean shouldFilterNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    if (!filterSmallUnlabeledNodes && !filterWebDecorativeImages && !filterWebStrict) {
      return false;
    }
    if (node.isEditable() || node.isCheckable() || node.getRangeInfo() != null) {
      return false;
    }
    if (hasMeaningfulLabel(node)) {
      return false;
    }
    if (filterSmallUnlabeledNodes && isSmallUnlabeledLeaf(node)) {
      return true;
    }
    if ((filterWebDecorativeImages || filterWebStrict) && isWebNode(node)) {
      if (filterWebDecorativeImages && isDecorativeWebImage(node)) {
        return true;
      }
      if (filterWebStrict && isStrictRedundantWebNode(node)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isSmallUnlabeledLeaf(AccessibilityNodeInfoCompat node) {
    if (node.getChildCount() > 0) {
      return false;
    }
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    int width = bounds.width();
    int height = bounds.height();
    return width >= 0 && height >= 0 && width <= smallNodeMaxPx && height <= smallNodeMaxPx;
  }

  private static boolean isDecorativeWebImage(AccessibilityNodeInfoCompat node) {
    if (node.isClickable() || node.getChildCount() > 0) {
      return false;
    }
    int role = Role.getRole(node);
    if (role == Role.ROLE_IMAGE) {
      return true;
    }
    CharSequence className = node.getClassName();
    return className != null && className.toString().endsWith("ImageView");
  }

  private static boolean isStrictRedundantWebNode(AccessibilityNodeInfoCompat node) {
    if (node.isClickable() || node.isHeading()) {
      return false;
    }
    if (node.getChildCount() == 0) {
      return true;
    }
    CharSequence className = node.getClassName();
    CharSequence roleDescription = node.getRoleDescription();
    if (TextUtils.isEmpty(roleDescription)
        && className != null
        && "android.view.View".equals(className.toString())) {
      return true;
    }
    return false;
  }

  private static boolean isWebNode(AccessibilityNodeInfoCompat node) {
    return WebInterfaceUtils.supportsWebActions(node) || WebInterfaceUtils.isWebContainer(node);
  }

  private static boolean hasMeaningfulLabel(AccessibilityNodeInfoCompat node) {
    return hasNonBlankText(node.getText())
        || hasNonBlankText(node.getContentDescription())
        || hasNonBlankText(node.getStateDescription())
        || hasNonBlankText(node.getHintText())
        || hasNonBlankText(node.getTooltipText());
  }

  private static boolean hasNonBlankText(@Nullable CharSequence text) {
    if (text == null || text.length() == 0) {
      return false;
    }
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (!Character.isWhitespace(c) && c != '\u200B' && c != '\u00A0' && c != '\uFFFC') {
        return true;
      }
    }
    return false;
  }
}
