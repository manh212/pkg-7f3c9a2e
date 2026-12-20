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
import com.google.android.accessibility.utils.GrabAccessibilityHelper;
import java.util.ArrayList;
import java.util.List;

/**
 * Direct Actions-menu rule for Grab ({@code com.grabtaxi.passenger}) composite cards:
 *
 * <ul>
 *   <li>Dish cards (merchant menu, recommended items, GrabMore): "Thêm vào giỏ" (clicks hidden
 *       quick-add {@code +} button).
 *   <li>Dish-detail quantity stepper: "Tăng số lượng" / "Giảm số lượng".
 *   <li>Basket dish items: "Thay đổi số lượng".
 *   <li>Promo cards with checkbox: "Chọn / Bỏ chọn ưu đãi".
 * </ul>
 */
public final class GrabActionsMenu implements NodeMenu {

  private static final int ACTION_ADD_TO_CART = 0x5f400001;
  private static final int ACTION_INCREASE_QTY = 0x5f400002;
  private static final int ACTION_DECREASE_QTY = 0x5f400003;
  private static final int ACTION_CHANGE_BASKET_QTY = 0x5f400004;
  private static final int ACTION_TOGGLE_PROMO = 0x5f400005;

  private final Pipeline.FeedbackReturner pipeline;

  public GrabActionsMenu(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  @Override
  public boolean accept(Context context, AccessibilityNodeInfoCompat node) {
    if (!GrabAccessibilityHelper.isGrabNode(node)) {
      return false;
    }
    return GrabAccessibilityHelper.isDishCardNode(node)
        || GrabAccessibilityHelper.isQuantityStepperNode(node)
        || GrabAccessibilityHelper.isBasketDishItemNode(node)
        || GrabAccessibilityHelper.isPromoCheckboxCard(node);
  }

  @Override
  public List<ContextMenuItem> getMenuItemsForNode(
      Context context, AccessibilityNodeInfoCompat node, boolean includeAncestors) {
    List<ContextMenuItem> items = new ArrayList<>();
    if (!GrabAccessibilityHelper.isGrabNode(node)) {
      return items;
    }

    if (GrabAccessibilityHelper.isDishCardNode(node)) {
      ContextMenuItem addItem =
          ContextMenu.createMenuItem(
              context, Menu.NONE, ACTION_ADD_TO_CART, Menu.NONE, "Thêm vào giỏ");
      addItem.setOnMenuItemClickListener(
          menuItem -> {
            node.refresh();
            AccessibilityNodeInfoCompat plusBtn =
                GrabAccessibilityHelper.findDishQuickAddButton(node);
            if (plusBtn != null
                && plusBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
              pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech("Đã thêm vào giỏ"));
              return true;
            }
            return false;
          });
      items.add(addItem);
      return items;
    }

    if (GrabAccessibilityHelper.isQuantityStepperNode(node)) {
      ContextMenuItem incItem =
          ContextMenu.createMenuItem(
              context, Menu.NONE, ACTION_INCREASE_QTY, Menu.NONE, "Tăng số lượng");
      incItem.setOnMenuItemClickListener(
          menuItem -> {
            node.refresh();
            AccessibilityNodeInfoCompat plusBtn =
                GrabAccessibilityHelper.findStepperButton(node, /* increment= */ true);
            return plusBtn != null && plusBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
          });
      items.add(incItem);

      ContextMenuItem decItem =
          ContextMenu.createMenuItem(
              context, Menu.NONE, ACTION_DECREASE_QTY, Menu.NONE, "Giảm số lượng");
      decItem.setOnMenuItemClickListener(
          menuItem -> {
            node.refresh();
            AccessibilityNodeInfoCompat minusBtn =
                GrabAccessibilityHelper.findStepperButton(node, /* increment= */ false);
            return minusBtn != null && minusBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
          });
      items.add(decItem);
      return items;
    }

    if (GrabAccessibilityHelper.isBasketDishItemNode(node)) {
      ContextMenuItem qtyItem =
          ContextMenu.createMenuItem(
              context, Menu.NONE, ACTION_CHANGE_BASKET_QTY, Menu.NONE, "Thay đổi số lượng");
      qtyItem.setOnMenuItemClickListener(
          menuItem -> {
            node.refresh();
            AccessibilityNodeInfoCompat qtyBtn =
                GrabAccessibilityHelper.findBasketDishQuantityButton(node);
            return qtyBtn != null && qtyBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
          });
      items.add(qtyItem);
      return items;
    }

    if (GrabAccessibilityHelper.isPromoCheckboxCard(node)) {
      ContextMenuItem promoItem =
          ContextMenu.createMenuItem(
              context, Menu.NONE, ACTION_TOGGLE_PROMO, Menu.NONE, "Chọn / Bỏ chọn ưu đãi");
      promoItem.setOnMenuItemClickListener(
          menuItem -> {
            node.refresh();
            AccessibilityNodeInfoCompat checkbox =
                GrabAccessibilityHelper.findPromoCheckboxButton(node);
            return checkbox != null && checkbox.performAction(AccessibilityNodeInfo.ACTION_CLICK);
          });
      items.add(promoItem);
    }

    return items;
  }
}
