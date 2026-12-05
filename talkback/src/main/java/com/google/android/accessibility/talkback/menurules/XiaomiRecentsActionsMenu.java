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

import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.view.Menu;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.contextmenu.ContextMenu;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem;
import com.google.android.accessibility.utils.XiaomiRecentsAccessibilityHelper;
import java.util.ArrayList;
import java.util.List;

/**
 * Adds accessible Actions-menu controls on Xiaomi MIUI / HyperOS Overview (Recents) cards in
 * {@code com.miui.home}, where MIUI omits {@code ACTION_DISMISS} and custom app actions:
 *
 * <ul>
 *   <li><b>Đóng ứng dụng này</b>: dispatches a directional swipe gesture across the card bounds
 *       (swipe up for horizontal carousel, swipe right for 2-column vertical grid).
 *   <li><b>Tùy chọn ứng dụng (Khóa / Chia đôi / Thông tin)</b>: dispatches a long-press gesture at
 *       the card center to open MIUI's quick-action ring.
 *   <li><b>Xóa tất cả ứng dụng gần đây</b>: clicks {@code com.miui.home:id/clearAnimView} directly.
 * </ul>
 */
public final class XiaomiRecentsActionsMenu implements NodeMenu {

  private static final int ACTION_DISMISS_APP = 0x5f600001;
  private static final int ACTION_APP_OPTIONS = 0x5f600002;
  private static final int ACTION_CLEAR_ALL = 0x5f600003;

  private final Pipeline.FeedbackReturner pipeline;

  public XiaomiRecentsActionsMenu(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  @Override
  public boolean accept(Context context, AccessibilityNodeInfoCompat node) {
    return XiaomiRecentsAccessibilityHelper.isXiaomiRecentsCard(node);
  }

  @Override
  public List<ContextMenuItem> getMenuItemsForNode(
      Context context, AccessibilityNodeInfoCompat node, boolean includeAncestors) {
    List<ContextMenuItem> items = new ArrayList<>();
    if (!XiaomiRecentsAccessibilityHelper.isXiaomiRecentsCard(node)) {
      return items;
    }

    final String appTitle = XiaomiRecentsAccessibilityHelper.cleanCardTitle(node);

    ContextMenuItem dismissItem =
        ContextMenu.createMenuItem(
            context, Menu.NONE, ACTION_DISMISS_APP, Menu.NONE, "Đóng ứng dụng này");
    dismissItem.setOnMenuItemClickListener(
        menuItem -> dispatchDismissSwipe(node, appTitle));
    items.add(dismissItem);

    ContextMenuItem optionsItem =
        ContextMenu.createMenuItem(
            context,
            Menu.NONE,
            ACTION_APP_OPTIONS,
            Menu.NONE,
            "Tùy chọn ứng dụng (Khóa, Chia đôi, Thông tin)");
    optionsItem.setOnMenuItemClickListener(menuItem -> dispatchLongPress(node));
    items.add(optionsItem);

    if (XiaomiRecentsAccessibilityHelper.findClearAllButton(node) != null) {
      ContextMenuItem clearAllItem =
          ContextMenu.createMenuItem(
              context, Menu.NONE, ACTION_CLEAR_ALL, Menu.NONE, "Xóa tất cả ứng dụng gần đây");
      clearAllItem.setOnMenuItemClickListener(
          menuItem -> {
            AccessibilityNodeInfoCompat clearBtn =
                XiaomiRecentsAccessibilityHelper.findClearAllButton(node);
            if (clearBtn != null && clearBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
              speak("Đã xóa tất cả ứng dụng gần đây");
              return true;
            }
            return false;
          });
      items.add(clearAllItem);
    }

    return items;
  }

  private boolean dispatchDismissSwipe(AccessibilityNodeInfoCompat node, String appTitle) {
    TalkBackService service = TalkBackService.getInstance();
    if (service == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
      return false;
    }
    node.refresh();
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    if (bounds.isEmpty()) {
      return false;
    }
    boolean horizontal = XiaomiRecentsAccessibilityHelper.isHorizontalRecentsLayout(node);
    Path path = new Path();
    if (horizontal) {
      float x = bounds.exactCenterX();
      float startY = bounds.top + bounds.height() * 0.7f;
      float endY = Math.max(20f, bounds.top - bounds.height() * 0.6f);
      path.moveTo(x, startY);
      path.lineTo(x, endY);
    } else {
      float y = bounds.exactCenterY();
      float startX = bounds.left + bounds.width() * 0.25f;
      float endX = bounds.right + Math.max(bounds.width() * 0.9f, 320f);
      path.moveTo(startX, y);
      path.lineTo(endX, y);
    }
    GestureDescription gesture =
        new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(path, 0L, 180L))
            .build();
    boolean ok = service.dispatchGesture(gesture, null, null);
    if (ok) {
      speak("Đã đóng " + appTitle);
    }
    return ok;
  }

  private boolean dispatchLongPress(AccessibilityNodeInfoCompat node) {
    TalkBackService service = TalkBackService.getInstance();
    if (service == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
      return false;
    }
    node.refresh();
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    if (bounds.isEmpty()) {
      return false;
    }
    Path path = new Path();
    path.moveTo(bounds.exactCenterX(), bounds.exactCenterY());
    GestureDescription gesture =
        new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(path, 0L, 750L))
            .build();
    return service.dispatchGesture(gesture, null, null);
  }

  private void speak(String text) {
    if (pipeline != null) {
      pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text));
    }
  }
}
