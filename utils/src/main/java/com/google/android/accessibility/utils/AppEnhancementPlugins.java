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

import android.content.Context;
import android.text.TextUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Central registry and O(1) dispatcher for optional app-specific accessibility enhancement plugins
 * installed from the Meridian App Store.
 *
 * <p>When a plugin is not installed, zero app-specific logic runs for that app. When a plugin is
 * installed (or updated later in the App Store), its dynamically loaded {@link
 * AppAccessibilityPlugin} implementation takes precedence immediately without requiring a main app
 * update.
 */
public final class AppEnhancementPlugins {

  public static final int ZALO = 1 << 0;
  public static final int MESSENGER = 1 << 1;
  public static final int FACEBOOK = 1 << 2;
  public static final int TIKTOK = 1 << 3;
  public static final int SHOPEE = 1 << 4;
  public static final int GRAB = 1 << 5;
  public static final int BE = 1 << 6;
  public static final int XIAOMI_RECENTS = 1 << 7;
  public static final int SAMSUNG_CONTACTS = 1 << 8;
  public static final int YOUTUBE = 1 << 9;
  public static final int PLAY_STORE = 1 << 10;
  public static final int CHATGPT = 1 << 11;
  public static final int BAOMOI = 1 << 12;

  public static final String ID_ZALO = "a11y_zalo";
  public static final String ID_MESSENGER = "a11y_messenger";
  public static final String ID_FACEBOOK = "a11y_facebook";
  public static final String ID_TIKTOK = "a11y_tiktok";
  public static final String ID_SHOPEE = "a11y_shopee";
  public static final String ID_GRAB = "a11y_grab";
  public static final String ID_BE = "a11y_be";
  public static final String ID_XIAOMI_RECENTS = "a11y_xiaomi_recents";
  public static final String ID_SAMSUNG_CONTACTS = "a11y_samsung_contacts";
  public static final String ID_YOUTUBE = "a11y_youtube";
  public static final String ID_PLAY_STORE = "a11y_play_store";
  public static final String ID_CHATGPT = "a11y_chatgpt";
  public static final String ID_BAOMOI = "a11y_baomoi";

  private static volatile int installedMask = 0;
  private static volatile int dynamicMask = 0;
  private static volatile Map<String, AppAccessibilityPlugin> dynamicByPackage =
      Collections.emptyMap();

  private AppEnhancementPlugins() {}

  public static void setPlugins(
      int installedBitmask,
      int dynamicBitmask,
      List<AppAccessibilityPlugin> loadedPlugins) {
    Map<String, AppAccessibilityPlugin> map = new HashMap<>();
    if (loadedPlugins != null) {
      for (AppAccessibilityPlugin plugin : loadedPlugins) {
        if (plugin == null || plugin.targetPackages() == null) continue;
        for (String pkg : plugin.targetPackages()) {
          if (!TextUtils.isEmpty(pkg)) {
            map.put(pkg, plugin);
          }
        }
      }
    }
    dynamicByPackage = map.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(map);
    dynamicMask = dynamicBitmask;
    installedMask = installedBitmask;
  }

  public static boolean isEnabled(int flag) {
    return (installedMask & flag) != 0;
  }

  /**
   * Returns true only when the app plugin is installed AND no newer dynamic implementation replaced
   * the legacy built-in helper.
   */
  public static boolean isLegacyFallbackEnabled(int flag) {
    return (installedMask & flag) != 0 && (dynamicMask & flag) == 0;
  }

  public static boolean isDynamicEnabled(int flag) {
    return (installedMask & flag) != 0 && (dynamicMask & flag) != 0;
  }

  public static @Nullable AppAccessibilityPlugin forNode(
      @Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) return null;
    Map<String, AppAccessibilityPlugin> map = dynamicByPackage;
    if (map.isEmpty()) return null;
    CharSequence pkg = node.getPackageName();
    return pkg == null ? null : map.get(pkg.toString());
  }

  public static boolean shouldHideNode(@Nullable AccessibilityNodeInfoCompat node) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null && plugin.shouldHideNode(node);
  }

  public static boolean isGroupedCard(@Nullable AccessibilityNodeInfoCompat node) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null && plugin.isGroupedCard(node);
  }

  public static @Nullable CharSequence filterContentDescription(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable CharSequence contentDescription) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null
        ? plugin.filterContentDescription(node, contentDescription)
        : contentDescription;
  }

  public static @Nullable CharSequence filterText(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable CharSequence text) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null ? plugin.filterText(node, text) : text;
  }

  public static @Nullable CharSequence getStateOverride(
      @Nullable AccessibilityNodeInfoCompat node) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null ? plugin.getStateOverride(node) : null;
  }

  public static @Nullable Integer getRoleOverride(@Nullable AccessibilityNodeInfoCompat node) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null ? plugin.getRoleOverride(node) : null;
  }

  public static boolean isForceVisible(@Nullable AccessibilityNodeInfoCompat node) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null && plugin.isForceVisible(node);
  }

  public static @Nullable AccessibilityNodeInfoCompat preferInitialFocus(
      @Nullable AccessibilityNodeInfoCompat candidate,
      @Nullable AccessibilityNodeInfoCompat root) {
    AppAccessibilityPlugin plugin = forNode(root);
    return plugin != null ? plugin.preferInitialFocus(candidate, root) : candidate;
  }

  public static long scrollTimeoutOverrideMs(@Nullable AccessibilityNodeInfoCompat scrollableNode) {
    AppAccessibilityPlugin plugin = forNode(scrollableNode);
    return plugin != null ? plugin.scrollTimeoutOverrideMs(scrollableNode) : -1L;
  }

  public static boolean onNodeActivated(@Nullable AccessibilityNodeInfoCompat node) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null && plugin.onNodeActivated(node);
  }

  public static boolean shouldSuppressFocusAnnouncement(
      @Nullable AccessibilityNodeInfoCompat node, boolean isNavigateByUser) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null && plugin.shouldSuppressFocusAnnouncement(node, isNavigateByUser);
  }

  public static List<AppAccessibilityPlugin.ActionItem> getActionsForNode(
      Context context, @Nullable AccessibilityNodeInfoCompat node) {
    AppAccessibilityPlugin plugin = forNode(node);
    return plugin != null ? plugin.getActionsForNode(context, node) : Collections.emptyList();
  }

  public static boolean isCollapseEnabledForPackage(@Nullable CharSequence packageName) {
    if (TextUtils.isEmpty(packageName)) return false;
    String pkg = packageName.toString();
    switch (pkg) {
      case "com.zing.zalo":
        return isEnabled(ZALO);
      case "com.facebook.orca":
        return isEnabled(MESSENGER);
      case "com.facebook.katana":
      case "com.facebook.lite":
        return isEnabled(FACEBOOK);
      case "com.google.android.youtube":
        return isEnabled(YOUTUBE);
      case "com.android.vending":
        return isEnabled(PLAY_STORE);
      case "com.openai.chatgpt":
        return isEnabled(CHATGPT);
      case "com.epi":
        return isEnabled(BAOMOI);
      default:
        return dynamicByPackage.containsKey(pkg);
    }
  }
}
