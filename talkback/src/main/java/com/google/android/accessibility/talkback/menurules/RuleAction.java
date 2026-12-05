/*
 * Copyright (C) 2014 Google Inc.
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

import android.content.Context;
import com.google.android.accessibility.talkback.appstore.KeyboardIntegration;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics;
import com.google.android.accessibility.talkback.collapse.CollapsedItemActions;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.quickactions.SettingsQuickActions;
import java.util.ArrayList;
import java.util.List;

/**
 * Rule for generating the action menu for a {@link AccessibilityNodeInfoCompat}.
 *
 * <p>The action menu contains custom actions, edit options, spannable links and spelling
 * suggestions.
 */
public class RuleAction extends NodeMenuRule {
  private final NodeMenu[] menusInOrder;

  public RuleAction(
      Context context,
      Pipeline.FeedbackReturner pipeline,
      ActorState actorState,
      AccessibilityFocusMonitor accessibilityFocusMonitor,
      TalkBackAnalytics analytics) {
    super(
        R.string.pref_show_context_menu_custom_action_setting_key,
        R.bool.pref_show_context_menu_custom_action_default);
    menusInOrder = new NodeMenu[] {
      actorState == null || accessibilityFocusMonitor == null
          ? null
          : KeyboardIntegration.vietnameseTextActions(
              context, pipeline, actorState, accessibilityFocusMonitor),
      new TypoSuggestionMenu(pipeline, actorState, accessibilityFocusMonitor),
      new CustomActionMenu(pipeline, analytics),
      new CollapsedItemActions(pipeline, analytics),
      new SettingsQuickActions(pipeline, analytics),
      new EditingAndSelectingMenu(pipeline, actorState, accessibilityFocusMonitor, analytics),
      new LinkMenu(analytics),
      new TextEntityMenu(pipeline),
      new QuotedMessageMenu(pipeline),
      new ZaloReactionMenu(pipeline),
      new ZaloMessageActionsMenu(pipeline),
      new MessengerMessageActionsMenu(pipeline),
      new FacebookActionsMenu(pipeline),
      new GrabActionsMenu(pipeline),
      new BeActionsMenu(pipeline),
      new XiaomiRecentsActionsMenu(pipeline),
      new SamsungContactsActionsMenu(pipeline),
      new DynamicAppPluginActionsMenu(pipeline),
    };
  }

  @Override
  public boolean accept(Context context, AccessibilityNodeInfoCompat node) {
    for (NodeMenu menu : menusInOrder) {
      if (menu != null && menu.accept(context, node)) return true;
    }
    return false;
  }

  boolean hasMenuItem(Context context, AccessibilityNodeInfoCompat node, boolean includeAncestors) {
    for (NodeMenu menu : menusInOrder) {
      if (menu != null && menu.accept(context, node)
          && !menu.getMenuItemsForNode(context, node, includeAncestors).isEmpty()) return true;
    }
    return false;
  }

  @Override
  public List<ContextMenuItem> getMenuItemsForNode(
      Context context, AccessibilityNodeInfoCompat node, boolean includeAncestors) {
    List<ContextMenuItem> actionItems = new ArrayList<>();
    for (NodeMenu menu : menusInOrder) {
      if (menu != null && menu.accept(context, node)) {
        actionItems.addAll(menu.getMenuItemsForNode(context, node, includeAncestors));
      }
    }
    return actionItems;
  }

  @Override
  public CharSequence getUserFriendlyMenuName(Context context) {
    return context.getString(R.string.title_custom_action);
  }
}
