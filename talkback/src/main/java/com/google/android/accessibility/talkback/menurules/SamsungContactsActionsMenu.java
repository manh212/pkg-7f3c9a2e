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

package com.google.android.accessibility.talkback.menurules;

import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.TextUtils;
import android.view.Menu;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.contextmenu.ContextMenu;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem;
import com.google.android.accessibility.utils.SamsungContactsAccessibilityHelper;
import java.util.ArrayList;
import java.util.List;

/**
 * Adds direct Call, Message, Video Call, Details, and Copy Number actions onto expanded contact
 * rows in Samsung Dialer / Contacts so users can act in one step without swiping through 5 extra
 * nodes.
 */
public final class SamsungContactsActionsMenu implements NodeMenu {

  private static final int ACTION_CALL = 0x5f610001;
  private static final int ACTION_MSG = 0x5f610002;
  private static final int ACTION_VCALL = 0x5f610003;
  private static final int ACTION_DETAIL = 0x5f610004;
  private static final int ACTION_COPY_PHONE = 0x5f610005;

  private final Pipeline.FeedbackReturner pipeline;

  public SamsungContactsActionsMenu(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  @Override
  public boolean accept(Context context, AccessibilityNodeInfoCompat node) {
    return SamsungContactsAccessibilityHelper.isExpandedContactRow(node);
  }

  @Override
  public List<ContextMenuItem> getMenuItemsForNode(
      Context context, AccessibilityNodeInfoCompat node, boolean includeAncestors) {
    List<ContextMenuItem> items = new ArrayList<>();
    if (!SamsungContactsAccessibilityHelper.isExpandedContactRow(node)) {
      return items;
    }

    addButtonAction(
        context, items, node, SamsungContactsAccessibilityHelper.SUFFIX_EXPAND_CALL, ACTION_CALL, "Gọi");
    addButtonAction(
        context, items, node, SamsungContactsAccessibilityHelper.SUFFIX_EXPAND_MSG, ACTION_MSG, "Nhắn tin");
    addButtonAction(
        context, items, node, SamsungContactsAccessibilityHelper.SUFFIX_EXPAND_VCALL, ACTION_VCALL, "Gọi video");
    addButtonAction(
        context, items, node, SamsungContactsAccessibilityHelper.SUFFIX_EXPAND_DETAIL, ACTION_DETAIL, "Chi tiết");

    final String phone = SamsungContactsAccessibilityHelper.extractRawPhoneNumber(node);
    if (!TextUtils.isEmpty(phone)) {
      ContextMenuItem copyItem =
          ContextMenu.createMenuItem(
              context, Menu.NONE, ACTION_COPY_PHONE, Menu.NONE, "Sao chép số điện thoại");
      copyItem.setOnMenuItemClickListener(
          menuItem -> {
            ClipboardManager cm =
                (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
              cm.setPrimaryClip(ClipData.newPlainText("phone", phone));
              pipeline.returnFeedback(
                  EVENT_ID_UNTRACKED, Feedback.speech("Đã sao chép " + phone));
              return true;
            }
            return false;
          });
      items.add(copyItem);
    }

    return items;
  }

  private void addButtonAction(
      Context context,
      List<ContextMenuItem> items,
      AccessibilityNodeInfoCompat contactRow,
      String suffix,
      int itemId,
      String title) {
    AccessibilityNodeInfoCompat btn =
        SamsungContactsAccessibilityHelper.findActionButton(contactRow, suffix);
    if (btn == null) return;
    ContextMenuItem item = ContextMenu.createMenuItem(context, Menu.NONE, itemId, Menu.NONE, title);
    item.setOnMenuItemClickListener(
        menuItem -> btn.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    items.add(item);
  }
}
