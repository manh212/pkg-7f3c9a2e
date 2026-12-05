/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.utils;

import android.graphics.Rect;
import android.os.SystemClock;
import android.text.TextUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import java.util.List;
import java.util.Locale;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Accessibility and latency optimizations specifically for Xiaomi MIUI / HyperOS Overview (Recents)
 * screen inside {@code com.miui.home}:
 *
 * <ul>
 *   <li>Hides empty clickable/focusable wrapper {@code View}s so linear navigation never gets
 *       trapped or exits Recents by accident.
 *   <li>Skips the top RAM banner on initial focus and lands directly on the active/first app card.
 *   <li>Strips redundant {@code ",Đã mở khóa"} / {@code ",Unlocked"} suffixes from card labels
 *       while keeping {@code "Đã khóa"} / {@code "Locked"} when an app is actually locked, and
 *       gives {@code com.miui.home:id/clearAnimView} a clear button label.
 *   <li>Caps auto-scroll timeout on Xiaomi Recents' {@code ScrollView} to avoid 600ms+ end-of-list
 *       stalls when moving from the last card to the Clear All button.
 *   <li>Suppresses spurious focus announcements emitted by {@code com.miui.home} during the app
 *       launch transition right after double-tapping a Recents card.
 * </ul>
 */
public final class XiaomiRecentsAccessibilityHelper {

  public static final String PACKAGE_MIUI_HOME = "com.miui.home";
  public static final String ID_CLEAR_ALL = "com.miui.home:id/clearAnimView";

  /**
   * Real page scrolls in Xiaomi Recents complete in ~60-85 ms, whereas hitting the end of the
   * virtualized ScrollView otherwise stalls for 430-600+ ms before moving to the Clear All button.
   */
  public static final long RECENTS_SCROLL_TIMEOUT_MS = 160L;

  /** Window after clicking a Recents card during which com.miui.home transition focus is ignored. */
  private static final long POST_ACTIVATION_SUPPRESS_MS = 550L;

  private static volatile long lastCardActivatedUptimeMs = 0L;

  private XiaomiRecentsAccessibilityHelper() {}

  public static void markCardActivated() {
    lastCardActivatedUptimeMs = SystemClock.uptimeMillis();
  }

  public static void clearCardActivated() {
    lastCardActivatedUptimeMs = 0L;
  }

  public static boolean isSuppressingPostActivationFocus(
      @Nullable AccessibilityNodeInfoCompat node) {
    long activatedAt = lastCardActivatedUptimeMs;
    if (activatedAt <= 0L || !isXiaomiHomeNode(node)) {
      return false;
    }
    long elapsed = SystemClock.uptimeMillis() - activatedAt;
    if (elapsed >= 0L && elapsed < POST_ACTIVATION_SUPPRESS_MS) {
      return true;
    }
    lastCardActivatedUptimeMs = 0L;
    return false;
  }

  public static boolean isXiaomiHomeNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (!AppEnhancementPlugins.isLegacyFallbackEnabled(AppEnhancementPlugins.XIAOMI_RECENTS)) return false;
    if (node == null) return false;
    CharSequence pkg = node.getPackageName();
    return pkg != null && PACKAGE_MIUI_HOME.contentEquals(pkg);
  }

  public static boolean isClearAllButton(@Nullable AccessibilityNodeInfoCompat node) {
    return isXiaomiHomeNode(node) && ID_CLEAR_ALL.equals(node.getViewIdResourceName());
  }

  /**
   * Returns true if [node] belongs to the Xiaomi Overview (Recents) window rather than the regular
   * MIUI home screen.
   */
  public static boolean isXiaomiRecentsScreen(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isXiaomiHomeNode(node)) return false;
    AccessibilityNodeInfoCompat root = findRoot(node);
    if (root == null) return false;
    List<AccessibilityNodeInfoCompat> clearBtns =
        root.findAccessibilityNodeInfosByViewId(ID_CLEAR_ALL);
    if (clearBtns != null && !clearBtns.isEmpty()) {
      return true;
    }
    return isCardDescription(node.getContentDescription());
  }

  /** Returns true if [node] is the scrollable Recents container inside Xiaomi Overview. */
  public static boolean isXiaomiRecentsScrollView(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isXiaomiHomeNode(node) || !node.isScrollable()) return false;
    CharSequence cls = node.getClassName();
    if (cls == null) return false;
    String clsName = cls.toString();
    if (!clsName.endsWith("ScrollView") && !clsName.endsWith("RecyclerView")) {
      return false;
    }
    return isXiaomiRecentsScreen(node);
  }

  /**
   * When entering Xiaomi Recents, initial focus otherwise lands on the RAM status banner
   * ("5.7 GB trống | 12.0 GB khả dụng"). Redirects initial focus directly to the focused (or
   * first) recent app card inside the ScrollView.
   */
  public static @Nullable AccessibilityNodeInfoCompat preferInitialRecentsCard(
      @Nullable AccessibilityNodeInfoCompat candidate,
      @Nullable AccessibilityNodeInfoCompat root) {
    if (root == null || !isXiaomiRecentsScreen(root)) {
      return candidate;
    }
    if (isXiaomiRecentsCard(candidate)) {
      return candidate;
    }
    AccessibilityNodeInfoCompat preferred = findBestRecentsCard(root);
    return preferred != null ? preferred : candidate;
  }

  /**
   * Hides blank clickable/focusable container {@code View}s in Xiaomi Recents that wrap the
   * {@code ScrollView} (including the root wrapper) so focus goes straight to real content.
   */
  public static boolean shouldHideNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isXiaomiHomeNode(node)) return false;
    if (node.getChildCount() <= 0) return false;
    if (!TextUtils.isEmpty(node.getText()) || !TextUtils.isEmpty(node.getContentDescription())) {
      return false;
    }
    CharSequence cls = node.getClassName();
    if (cls == null) return false;
    String clsName = cls.toString();
    // Never hide ScrollView itself; only hide empty View/ViewGroup wrappers.
    if (clsName.endsWith("ScrollView") || clsName.endsWith("RecyclerView")) {
      return false;
    }
    if (!(clsName.equals("android.view.View")
        || clsName.equals("View")
        || clsName.endsWith("FrameLayout")
        || clsName.endsWith("LinearLayout"))) {
      return false;
    }
    return isXiaomiRecentsScreen(node);
  }

  /** Returns true if [node] is a recent-app card inside Xiaomi Recents' {@code ScrollView}. */
  public static boolean isXiaomiRecentsCard(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isXiaomiHomeNode(node)) return false;
    if (!node.isClickable() || !node.isFocusable()) return false;
    if (ID_CLEAR_ALL.equals(node.getViewIdResourceName())) return false;
    CharSequence desc = node.getContentDescription();
    if (TextUtils.isEmpty(desc)) return false;
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null) return false;
    CharSequence parentClass = parent.getClassName();
    boolean insideScroll =
        parentClass != null
            && (parentClass.toString().endsWith("ScrollView")
                || parentClass.toString().endsWith("RecyclerView")
                || parent.isScrollable());
    if (!insideScroll) return false;
    return isCardDescription(desc) || isXiaomiRecentsScreen(node);
  }

  /**
   * Cleans redundant unlock status for Xiaomi Recents cards and provides a descriptive button label
   * for the Clear All button ({@code com.miui.home:id/clearAnimView}).
   */
  public static @Nullable CharSequence filterContentDescription(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable CharSequence contentDescription) {
    if (isClearAllButton(node)) {
      String raw = contentDescription == null ? "" : contentDescription.toString().trim();
      if (raw.isEmpty() || raw.equalsIgnoreCase("Xóa") || raw.equalsIgnoreCase("Xóa")) {
        return "Đóng tất cả ứng dụng, Nút";
      }
      if (raw.equalsIgnoreCase("Clear") || raw.equalsIgnoreCase("Clear all")) {
        return "Clear all apps, Button";
      }
      return raw + ", Nút";
    }
    if (TextUtils.isEmpty(contentDescription) || !isXiaomiRecentsCard(node)) {
      return contentDescription;
    }
    String raw = contentDescription.toString().trim();
    return stripUnlockedSuffix(raw);
  }

  /** Returns just the app title (without lock status) for action announcements. */
  public static String cleanCardTitle(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) return "ứng dụng";
    CharSequence desc = node.getContentDescription();
    if (TextUtils.isEmpty(desc)) return "ứng dụng";
    String s = stripUnlockedSuffix(desc.toString().trim());
    s = s.replaceAll("(?i)\\s*,\\s*(đã khóa|locked)$", "").trim();
    return s.isEmpty() ? "ứng dụng" : s;
  }

  /** Finds the "Clear all" button ({@code com.miui.home:id/clearAnimView}) in the current window. */
  public static @Nullable AccessibilityNodeInfoCompat findClearAllButton(
      @Nullable AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat root = findRoot(node);
    if (root == null) return null;
    List<AccessibilityNodeInfoCompat> found =
        root.findAccessibilityNodeInfosByViewId(ID_CLEAR_ALL);
    if (found != null && !found.isEmpty()) {
      return found.get(0);
    }
    return null;
  }

  /**
   * Determines whether MIUI Recents uses horizontal cards (dismiss by swiping UP) or vertical
   * 2-column cards (dismiss by swiping RIGHT) by comparing card positions in the parent ScrollView.
   */
  public static boolean isHorizontalRecentsLayout(@Nullable AccessibilityNodeInfoCompat card) {
    if (card == null) return false;
    AccessibilityNodeInfoCompat parent = card.getParent();
    if (parent == null) return false;
    Rect cardBounds = new Rect();
    card.getBoundsInScreen(cardBounds);
    Rect parentBounds = new Rect();
    parent.getBoundsInScreen(parentBounds);
    int parentW = parentBounds.width();
    if (parentW > 0 && cardBounds.width() > (int) (parentW * 0.58f)) {
      return true;
    }
    int count = parent.getChildCount();
    if (count >= 2) {
      Rect r0 = new Rect();
      Rect r1 = new Rect();
      AccessibilityNodeInfoCompat c0 = parent.getChild(0);
      AccessibilityNodeInfoCompat c1 = parent.getChild(1);
      if (c0 != null && c1 != null) {
        c0.getBoundsInScreen(r0);
        c1.getBoundsInScreen(r1);
        int dy = Math.abs(r0.centerY() - r1.centerY());
        int dx = Math.abs(r0.centerX() - r1.centerX());
        if (dx > dy && cardBounds.width() > (int) (parentW * 0.52f)) {
          return true;
        }
      }
    }
    return false;
  }

  private static @Nullable AccessibilityNodeInfoCompat findBestRecentsCard(
      AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat firstCard = null;
    return findBestRecentsCardDfs(node, 0, firstCard);
  }

  private static @Nullable AccessibilityNodeInfoCompat findBestRecentsCardDfs(
      @Nullable AccessibilityNodeInfoCompat node,
      int depth,
      @Nullable AccessibilityNodeInfoCompat firstFound) {
    if (node == null || depth > 14) return firstFound;
    if (isXiaomiRecentsCard(node)) {
      if (node.isFocused()) {
        return node;
      }
      if (firstFound == null) {
        firstFound = node;
      }
      return firstFound;
    }
    int childCount = node.getChildCount();
    for (int i = 0; i < childCount; i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child == null) continue;
      AccessibilityNodeInfoCompat result = findBestRecentsCardDfs(child, depth + 1, firstFound);
      if (result != null && result.isFocused() && isXiaomiRecentsCard(result)) {
        return result;
      }
      if (firstFound == null && result != null) {
        firstFound = result;
      }
    }
    return firstFound;
  }

  private static boolean isCardDescription(@Nullable CharSequence desc) {
    if (TextUtils.isEmpty(desc)) return false;
    String lower = desc.toString().toLowerCase(Locale.ROOT);
    return lower.endsWith(",đã mở khóa")
        || lower.endsWith(", đã mở khóa")
        || lower.endsWith(",đã khóa")
        || lower.endsWith(", đã khóa")
        || lower.endsWith(",unlocked")
        || lower.endsWith(", unlocked")
        || lower.endsWith(",locked")
        || lower.endsWith(", locked");
  }

  private static String stripUnlockedSuffix(String raw) {
    return raw.replaceAll("(?i)\\s*,\\s*(đã mở khóa|unlocked)$", "").trim();
  }

  private static @Nullable AccessibilityNodeInfoCompat findRoot(
      @Nullable AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat cur = node;
    int guard = 0;
    while (cur != null && guard++ < 24) {
      AccessibilityNodeInfoCompat parent = cur.getParent();
      if (parent == null) return cur;
      cur = parent;
    }
    return cur;
  }
}
