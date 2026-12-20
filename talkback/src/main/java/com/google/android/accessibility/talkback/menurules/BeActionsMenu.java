/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.menurules;

import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;

import android.content.Context;
import android.view.Menu;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.contextmenu.ContextMenu;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem;
import com.google.android.accessibility.utils.BeAccessibilityHelper;
import java.util.ArrayList;
import java.util.List;

/**
 * Direct Actions-menu rule for Be ({@code xyz.be.customer}) composite cards:
 *
 * <ul>
 *   <li>Pickup POI rows: "Chi tiết địa điểm" (clicks hidden {@code ivMore} button).
 *   <li>Selected Vehicle cards: "Thông tin chi tiết" (clicks hidden {@code imgInfo} button).
 *   <li>BeFood Flash Sale dish cards: "Thêm món" (or "Tăng số lượng" / "Giảm số lượng" when already
 *       in cart).
 * </ul>
 */
public final class BeActionsMenu implements NodeMenu {

  private static final int ACTION_POI_DETAILS = 0x5f500001;
  private static final int ACTION_VEHICLE_INFO = 0x5f500002;
  private static final int ACTION_DISH_ADD = 0x5f500003;
  private static final int ACTION_DISH_INC = 0x5f500004;
  private static final int ACTION_DISH_DEC = 0x5f500005;

  private final Pipeline.FeedbackReturner pipeline;

  public BeActionsMenu(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  @Override
  public boolean accept(Context context, AccessibilityNodeInfoCompat node) {
    if (!BeAccessibilityHelper.isBeNode(node)) {
      return false;
    }
    return BeAccessibilityHelper.isPickupPoiRowNode(node)
        || BeAccessibilityHelper.isVehicleCardWithInfo(node)
        || BeAccessibilityHelper.isBeFoodFlashSaleDishNode(node);
  }

  @Override
  public List<ContextMenuItem> getMenuItemsForNode(
      Context context, AccessibilityNodeInfoCompat node, boolean includeAncestors) {
    List<ContextMenuItem> items = new ArrayList<>();
    if (!BeAccessibilityHelper.isBeNode(node)) {
      return items;
    }

    if (BeAccessibilityHelper.isPickupPoiRowNode(node)) {
      ContextMenuItem detailsItem =
          ContextMenu.createMenuItem(
              context, Menu.NONE, ACTION_POI_DETAILS, Menu.NONE, "Chi tiết địa điểm");
      detailsItem.setOnMenuItemClickListener(
          menuItem -> {
            node.refresh();
            AccessibilityNodeInfoCompat moreBtn =
                BeAccessibilityHelper.findPickupPoiMoreButton(node);
            return moreBtn != null && moreBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
          });
      items.add(detailsItem);
      return items;
    }

    if (BeAccessibilityHelper.isVehicleCardWithInfo(node)) {
      ContextMenuItem infoItem =
          ContextMenu.createMenuItem(
              context, Menu.NONE, ACTION_VEHICLE_INFO, Menu.NONE, "Thông tin chi tiết");
      infoItem.setOnMenuItemClickListener(
          menuItem -> {
            node.refresh();
            AccessibilityNodeInfoCompat infoBtn = BeAccessibilityHelper.findVehicleInfoButton(node);
            return infoBtn != null && infoBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
          });
      items.add(infoItem);
      return items;
    }

    if (BeAccessibilityHelper.isBeFoodFlashSaleDishNode(node)) {
      String qty = BeAccessibilityHelper.findFlashSaleCartQuantity(node);
      if (qty.isEmpty()) {
        ContextMenuItem addItem =
            ContextMenu.createMenuItem(
                context, Menu.NONE, ACTION_DISH_ADD, Menu.NONE, "Thêm món");
        addItem.setOnMenuItemClickListener(
            menuItem -> {
              node.refresh();
              AccessibilityNodeInfoCompat plusBtn =
                  BeAccessibilityHelper.findFlashSaleDishButton(node, /* increment= */ true);
              if (plusBtn != null
                  && plusBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech("Đã thêm vào giỏ"));
                return true;
              }
              return false;
            });
        items.add(addItem);
      } else {
        ContextMenuItem incItem =
            ContextMenu.createMenuItem(
                context, Menu.NONE, ACTION_DISH_INC, Menu.NONE, "Tăng số lượng");
        incItem.setOnMenuItemClickListener(
            menuItem -> {
              node.refresh();
              AccessibilityNodeInfoCompat plusBtn =
                  BeAccessibilityHelper.findFlashSaleDishButton(node, /* increment= */ true);
              return plusBtn != null && plusBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            });
        items.add(incItem);

        ContextMenuItem decItem =
            ContextMenu.createMenuItem(
                context, Menu.NONE, ACTION_DISH_DEC, Menu.NONE, "Giảm số lượng");
        decItem.setOnMenuItemClickListener(
            menuItem -> {
              node.refresh();
              AccessibilityNodeInfoCompat minusBtn =
                  BeAccessibilityHelper.findFlashSaleDishButton(node, /* increment= */ false);
              return minusBtn != null && minusBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            });
        items.add(decItem);
      }
    }

    return items;
  }
}
