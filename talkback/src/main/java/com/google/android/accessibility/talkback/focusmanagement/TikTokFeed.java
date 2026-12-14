package com.google.android.accessibility.talkback.focusmanagement;

import android.graphics.Rect;
import android.os.Build;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.core.view.accessibility.AccessibilityWindowInfoCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.Filter;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.TikTokAccessibilityHelper;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategyUtils;
import org.checkerframework.checker.nullness.qual.Nullable;

public final class TikTokFeed {
  private TikTokFeed() {}

  public static boolean isVerticalPageTurn(
      AccessibilityNodeInfoCompat node, @Nullable AccessibilityEvent event) {
    return TikTokAccessibilityHelper.isTikTokPackage(node.getPackageName())
        && Role.getRole(node) == Role.ROLE_PAGER && coversWindow(node) && vertical(node, event);
  }

  static boolean isVerticalVideoPager(
      AccessibilityNodeInfoCompat node, @Nullable AccessibilityEvent event) {
    return TikTokAccessibilityHelper.isOfficialPackage(node.getPackageName())
        && Role.getAppRole(node) == Role.ROLE_PAGER && coversWindow(node) && vertical(node, event);
  }

  static boolean coversWindow(AccessibilityNodeInfoCompat node) {
    AccessibilityWindowInfoCompat window = AccessibilityNodeInfoUtils.getWindow(node);
    if (window == null) return false;
    Rect viewport = new Rect();
    window.getBoundsInScreen(viewport);
    return covers(node, viewport);
  }

  private static boolean vertical(AccessibilityNodeInfoCompat node, @Nullable AccessibilityEvent event) {
    if (event != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      int x = event.getScrollDeltaX();
      int y = event.getScrollDeltaY();
      if (x != 0 && x != -1) return false;
      if (y != 0 && y != -1) return true;
    }
    return AccessibilityNodeInfoUtils.supportsAnyAction(node,
        AccessibilityActionCompat.ACTION_PAGE_UP, AccessibilityActionCompat.ACTION_PAGE_DOWN,
        AccessibilityActionCompat.ACTION_SCROLL_UP, AccessibilityActionCompat.ACTION_SCROLL_DOWN)
        && !AccessibilityNodeInfoUtils.supportsAnyAction(node,
            AccessibilityActionCompat.ACTION_PAGE_LEFT, AccessibilityActionCompat.ACTION_PAGE_RIGHT,
            AccessibilityActionCompat.ACTION_SCROLL_LEFT, AccessibilityActionCompat.ACTION_SCROLL_RIGHT);
  }

  public static @Nullable AccessibilityNodeInfoCompat firstContentAfterCover(
      @Nullable AccessibilityNodeInfoCompat first,
      AccessibilityNodeInfoCompat root,
      TraversalStrategy strategy,
      Filter<AccessibilityNodeInfoCompat> filter) {
    if (first == null || !TikTokAccessibilityHelper.isTikTokPackage(first.getPackageName())
        || !isSilentCover(first, AccessibilityNodeInfoUtils.getNodeBoundsInScreen(root))) {
      return first;
    }
    AccessibilityNodeInfoCompat content = TraversalStrategyUtils.searchFocus(
        strategy, first, TraversalStrategy.SEARCH_FOCUS_FORWARD,
        filter.and(Filter.node(node -> !TextUtils.isEmpty(AccessibilityNodeInfoUtils.getNodeText(node)))));
    return content != null ? content : first;
  }

  public static boolean isSilentCover(AccessibilityNodeInfoCompat node, Rect viewport) {
    return node.isVisibleToUser() && !node.isEditable() && !node.isCheckable()
        && (node.getChildCount() == 0 || Role.getRole(node) == Role.ROLE_PAGER)
        && TextUtils.isEmpty(AccessibilityNodeInfoUtils.getNodeText(node))
        && TextUtils.isEmpty(node.getStateDescription()) && covers(node, viewport);
  }

  private static boolean covers(AccessibilityNodeInfoCompat node, Rect viewport) {
    Rect bounds = AccessibilityNodeInfoUtils.getNodeBoundsInScreen(node);
    return !viewport.isEmpty() && Rect.intersects(bounds, viewport)
        && bounds.width() >= 0.75f * viewport.width()
        && bounds.height() >= 0.75f * viewport.height();
  }
}
