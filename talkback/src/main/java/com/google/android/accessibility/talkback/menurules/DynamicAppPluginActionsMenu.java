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

import android.content.Context;
import android.view.Menu;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.contextmenu.ContextMenu;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem;
import com.google.android.accessibility.utils.AppAccessibilityPlugin;
import com.google.android.accessibility.utils.AppEnhancementPlugins;
import java.util.ArrayList;
import java.util.List;

/** Exposes custom Actions-menu entries supplied by dynamically loaded App Store plugins. */
public final class DynamicAppPluginActionsMenu implements NodeMenu {

  private final Pipeline.FeedbackReturner pipeline;

  public DynamicAppPluginActionsMenu(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  @Override
  public boolean accept(Context context, AccessibilityNodeInfoCompat node) {
    return !AppEnhancementPlugins.getActionsForNode(context, node).isEmpty();
  }

  @Override
  public List<ContextMenuItem> getMenuItemsForNode(
      Context context, AccessibilityNodeInfoCompat node, boolean includeAncestors) {
    List<AppAccessibilityPlugin.ActionItem> pluginActions =
        AppEnhancementPlugins.getActionsForNode(context, node);
    List<ContextMenuItem> items = new ArrayList<>(pluginActions.size());
    AppAccessibilityPlugin.SpeechSink speech =
        text -> pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text));
    for (AppAccessibilityPlugin.ActionItem action : pluginActions) {
      ContextMenuItem item =
          ContextMenu.createMenuItem(context, Menu.NONE, action.id, Menu.NONE, action.label);
      item.setOnMenuItemClickListener(menuItem -> action.handler.execute(context, node, speech));
      items.add(item);
    }
    return items;
  }
}
