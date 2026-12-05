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

import android.text.TextUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Accessibility enhancements for Samsung Dialer / Contacts ({@code com.samsung.android.dialer},
 * {@code com.samsung.android.app.contacts}):
 *
 * <ul>
 *   <li>Merges the expanded contact's phone number into the contact name row and strips awkward
 *       Samsung hardcoded suffixes ({@code "Xem thêm Phím"}, {@code ", Phím"}).
 *   <li>Collapses the 5 expanded sibling nodes ({@code expand_item_phone_container} and the 4
 *       buttons inside {@code HorizontalScrollView}) so swiping to the next contact takes 1 swipe
 *       instead of 6, while exposing Call, Message, Video Call, Details, and Copy Number directly
 *       in the Actions menu on the contact row.
 *   <li>Hides empty {@code contact_list_item_header} dividers, empty offscreen {@code ScrollView}s,
 *       and the duplicate collapsed toolbar title.
 *   <li>Announces bottom navigation tabs ({@code Bàn phím}, {@code Gần đây}, {@code Danh bạ}) with
 *       clear 1-based tab positions ({@code "Tab X/Y"}).
 * </ul>
 */
public final class SamsungContactsAccessibilityHelper {

  public static final String PKG_DIALER = "com.samsung.android.dialer";
  public static final String PKG_CONTACTS = "com.samsung.android.app.contacts";

  public static final String SUFFIX_CONTACT_ROW = ":id/container_contact_list_item_content";
  public static final String SUFFIX_CONTACT_HEADER = ":id/contact_list_item_header";
  public static final String SUFFIX_PHONE_CONTAINER = ":id/expand_item_phone_container";
  public static final String SUFFIX_EXPAND_CALL = ":id/expand_item_call";
  public static final String SUFFIX_EXPAND_MSG = ":id/expand_item_msg";
  public static final String SUFFIX_EXPAND_VCALL = ":id/expand_item_vcall";
  public static final String SUFFIX_EXPAND_DETAIL = ":id/expand_item_detail";
  public static final String SUFFIX_BOTTOM_TAB_TITLE = ":id/title";
  public static final String SUFFIX_CONTACT_LIST = ":id/contact_list";

  private SamsungContactsAccessibilityHelper() {}

  public static boolean isSamsungContactsPackage(@Nullable CharSequence pkg) {
    if (!AppEnhancementPlugins.isLegacyFallbackEnabled(AppEnhancementPlugins.SAMSUNG_CONTACTS)) return false;
    if (pkg == null) return false;
    return PKG_DIALER.contentEquals(pkg) || PKG_CONTACTS.contentEquals(pkg);
  }

  public static boolean isSamsungContactsNode(@Nullable AccessibilityNodeInfoCompat node) {
    return node != null && isSamsungContactsPackage(node.getPackageName());
  }

  public static boolean shouldHideNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isSamsungContactsNode(node)) return false;
    String id = node.getViewIdResourceName();
    // 1. Hide empty divider headers (e.g. blank FrameLayout between "Hồ sơ của bạn" and "Nhóm").
    if (id != null && id.endsWith(SUFFIX_CONTACT_HEADER)) {
      if (node.getChildCount() == 0
          && TextUtils.isEmpty(node.getText())
          && TextUtils.isEmpty(node.getContentDescription())) {
        return true;
      }
    }
    // 2. Hide empty offscreen ScrollView above contact_list.
    CharSequence cls = node.getClassName();
    if (cls != null
        && cls.toString().endsWith("ScrollView")
        && node.getChildCount() == 0
        && !node.isVisibleToUser()) {
      return true;
    }
    // 3. Hide duplicate offscreen collapsed toolbar title ("Điện thoại") when extended title exists.
    if (cls != null
        && cls.toString().endsWith("TextView")
        && TextUtils.isEmpty(id)
        && !node.isVisibleToUser()
        && !TextUtils.isEmpty(node.getText())) {
      AccessibilityNodeInfoCompat parent = node.getParent();
      if (parent != null && parent.getChildCount() >= 2) {
        AccessibilityNodeInfoCompat first = parent.getChild(0);
        if (first != null
            && first.getViewIdResourceName() != null
            && first.getViewIdResourceName().endsWith(":id/collapsing_appbar_extended_title")
            && TextUtils.equals(first.getText(), node.getText())) {
          return true;
        }
      }
    }
    // 4. Hide expanded sibling phone container & action bar (merged into contact row + Actions menu).
    if (id != null
        && (id.endsWith(SUFFIX_PHONE_CONTAINER)
            || id.endsWith(SUFFIX_EXPAND_CALL)
            || id.endsWith(SUFFIX_EXPAND_MSG)
            || id.endsWith(SUFFIX_EXPAND_VCALL)
            || id.endsWith(SUFFIX_EXPAND_DETAIL))) {
      return true;
    }
    if (cls != null && cls.toString().endsWith("HorizontalScrollView")) {
      if (hasExpandActionChild(node)) {
        return true;
      }
    }
    return false;
  }

  public static @Nullable CharSequence filterContentDescription(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable CharSequence contentDescription) {
    if (!isSamsungContactsNode(node)) return contentDescription;

    // 1. Clean expanded contact row: merge phone info from the following expand_item_phone_container.
    if (isExpandedContactRow(node)) {
      String base = extractRowLabel(node, contentDescription);
      String phone = getExpandedPhoneSummary(node);
      if (!TextUtils.isEmpty(phone) && !TextUtils.isEmpty(base)) {
        return base + ", " + phone;
      }
      return contentDescription;
    }

    // 2. Normalize bottom navigation tabs ("Bàn phím, Tab 1/3").
    int[] tabPos = bottomTabPosition(node);
    if (tabPos != null && !TextUtils.isEmpty(contentDescription)) {
      String label = contentDescription.toString().trim();
      if (!label.contains("Tab ")) {
        return label + ", Tab " + tabPos[0] + "/" + tabPos[1];
      }
    }

    // 3. Strip awkward hardcoded Samsung suffixes if any button is ever spoken directly.
    if (!TextUtils.isEmpty(contentDescription)) {
      String id = node.getViewIdResourceName();
      if (id != null
          && (id.endsWith(SUFFIX_PHONE_CONTAINER)
              || id.endsWith(SUFFIX_EXPAND_CALL)
              || id.endsWith(SUFFIX_EXPAND_MSG)
              || id.endsWith(SUFFIX_EXPAND_VCALL)
              || id.endsWith(SUFFIX_EXPAND_DETAIL))) {
        return cleanSamsungSuffix(contentDescription.toString());
      }
    }
    return contentDescription;
  }

  public static @Nullable CharSequence filterText(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable CharSequence text) {
    if (!isSamsungContactsNode(node)) return text;
    if (isExpandedContactRow(node)) {
      String base = extractRowLabel(node, text);
      String phone = getExpandedPhoneSummary(node);
      if (!TextUtils.isEmpty(phone) && !TextUtils.isEmpty(base)) {
        return base + ", " + phone;
      }
    }
    return text;
  }

  /** Returns true if {@code node} is a contact row whose expanded phone/actions panel is open. */
  public static boolean isExpandedContactRow(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isSamsungContactsNode(node)) return false;
    String id = node.getViewIdResourceName();
    if (id == null || !id.endsWith(SUFFIX_CONTACT_ROW)) return false;
    return findFollowingPhoneContainer(node) != null || findFollowingActionBar(node) != null;
  }

  public static @Nullable AccessibilityNodeInfoCompat findFollowingPhoneContainer(
      @Nullable AccessibilityNodeInfoCompat contactRow) {
    AccessibilityNodeInfoCompat parent = contactRow == null ? null : contactRow.getParent();
    if (parent == null) return null;
    int idx = indexOfChild(parent, contactRow);
    if (idx < 0) return null;
    for (int i = idx + 1; i < Math.min(parent.getChildCount(), idx + 3); i++) {
      AccessibilityNodeInfoCompat sib = parent.getChild(i);
      if (sib == null) continue;
      String sid = sib.getViewIdResourceName();
      if (sid != null && sid.endsWith(SUFFIX_CONTACT_ROW)) break;
      if (sid != null && sid.endsWith(SUFFIX_PHONE_CONTAINER)) {
        return sib;
      }
    }
    return null;
  }

  public static @Nullable AccessibilityNodeInfoCompat findFollowingActionBar(
      @Nullable AccessibilityNodeInfoCompat contactRow) {
    AccessibilityNodeInfoCompat parent = contactRow == null ? null : contactRow.getParent();
    if (parent == null) return null;
    int idx = indexOfChild(parent, contactRow);
    if (idx < 0) return null;
    for (int i = idx + 1; i < Math.min(parent.getChildCount(), idx + 4); i++) {
      AccessibilityNodeInfoCompat sib = parent.getChild(i);
      if (sib == null) continue;
      String sid = sib.getViewIdResourceName();
      if (sid != null && sid.endsWith(SUFFIX_CONTACT_ROW)) break;
      CharSequence cls = sib.getClassName();
      if (cls != null && cls.toString().endsWith("HorizontalScrollView") && hasExpandActionChild(sib)) {
        return sib;
      }
    }
    return null;
  }

  public static @Nullable AccessibilityNodeInfoCompat findActionButton(
      @Nullable AccessibilityNodeInfoCompat contactRow, String idSuffix) {
    AccessibilityNodeInfoCompat bar = findFollowingActionBar(contactRow);
    if (bar == null) return null;
    int count = bar.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfoCompat child = bar.getChild(i);
      if (child == null) continue;
      String cid = child.getViewIdResourceName();
      if (cid != null && cid.endsWith(idSuffix)) {
        return child;
      }
    }
    return null;
  }

  public static @Nullable String getExpandedPhoneSummary(
      @Nullable AccessibilityNodeInfoCompat contactRow) {
    AccessibilityNodeInfoCompat phoneNode = findFollowingPhoneContainer(contactRow);
    if (phoneNode == null) return null;
    CharSequence desc = phoneNode.getContentDescription();
    if (TextUtils.isEmpty(desc)) desc = phoneNode.getText();
    if (TextUtils.isEmpty(desc)) return null;
    return cleanSamsungSuffix(desc.toString());
  }

  public static @Nullable String extractRawPhoneNumber(
      @Nullable AccessibilityNodeInfoCompat contactRow) {
    String summary = getExpandedPhoneSummary(contactRow);
    if (TextUtils.isEmpty(summary)) return null;
    StringBuilder digits = new StringBuilder();
    for (int i = 0; i < summary.length(); i++) {
      char c = summary.charAt(i);
      if ((c >= '0' && c <= '9') || (c == '+' && digits.length() == 0)) {
        digits.append(c);
      }
    }
    return digits.length() >= 3 ? digits.toString() : null;
  }

  private static String cleanSamsungSuffix(String raw) {
    String s = raw.trim();
    s = s.replaceAll("(?i)\\s*Xem thêm\\s+Phím$", "").trim();
    s = s.replaceAll("(?i)\\s*,?\\s*Phím$", "").trim();
    return s;
  }

  private static String extractRowLabel(
      AccessibilityNodeInfoCompat row, @Nullable CharSequence fallback) {
    if (!TextUtils.isEmpty(fallback)) return fallback.toString().trim();
    for (int i = 0; i < row.getChildCount(); i++) {
      AccessibilityNodeInfoCompat c = row.getChild(i);
      if (c == null) continue;
      if (!TextUtils.isEmpty(c.getText())) return c.getText().toString().trim();
      if (!TextUtils.isEmpty(c.getContentDescription())) {
        return c.getContentDescription().toString().trim();
      }
    }
    return "";
  }

  private static boolean hasExpandActionChild(AccessibilityNodeInfoCompat container) {
    int count = container.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfoCompat c = container.getChild(i);
      if (c == null) continue;
      String cid = c.getViewIdResourceName();
      if (cid != null
          && (cid.endsWith(SUFFIX_EXPAND_CALL)
              || cid.endsWith(SUFFIX_EXPAND_MSG)
              || cid.endsWith(SUFFIX_EXPAND_VCALL)
              || cid.endsWith(SUFFIX_EXPAND_DETAIL))) {
        return true;
      }
    }
    return false;
  }

  private static int @Nullable [] bottomTabPosition(AccessibilityNodeInfoCompat node) {
    if (!isBottomTabNode(node)) return null;
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null) return null;
    int total = 0;
    int pos = -1;
    for (int i = 0; i < parent.getChildCount(); i++) {
      AccessibilityNodeInfoCompat sib = parent.getChild(i);
      if (sib != null && isBottomTabNode(sib)) {
        total++;
        if (sib.equals(node)) {
          pos = total;
        }
      }
    }
    return (pos > 0 && total >= 2) ? new int[] {pos, total} : null;
  }

  private static boolean isBottomTabNode(AccessibilityNodeInfoCompat node) {
    if (node.getChildCount() != 1) return false;
    CharSequence cls = node.getClassName();
    if (cls == null || !cls.toString().endsWith("LinearLayout")) return false;
    AccessibilityNodeInfoCompat child = node.getChild(0);
    if (child == null) return false;
    String cid = child.getViewIdResourceName();
    return cid != null && cid.endsWith(SUFFIX_BOTTOM_TAB_TITLE);
  }

  private static int indexOfChild(
      AccessibilityNodeInfoCompat parent, AccessibilityNodeInfoCompat target) {
    int count = parent.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfoCompat c = parent.getChild(i);
      if (target.equals(c)) return i;
    }
    return -1;
  }
}
