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
import androidx.annotation.Keep;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Host ABI contract implemented by dynamically loaded Meridian App Store accessibility plugins
 * ({@code a11y_*.mpk}). Updating a plugin in the App Store updates its live implementation without
 * requiring a main Meridian APK update.
 */
@Keep
public interface AppAccessibilityPlugin {

  @Keep
  interface SpeechSink {
    void speak(String text);
  }

  @Keep
  interface ActionHandler {
    boolean execute(Context context, AccessibilityNodeInfoCompat node, SpeechSink speech);
  }

  @Keep
  final class ActionItem {
    public final int id;
    public final String label;
    public final ActionHandler handler;

    public ActionItem(int id, String label, ActionHandler handler) {
      this.id = id;
      this.label = label;
      this.handler = handler;
    }
  }

  String pluginId();

  Set<String> targetPackages();

  default boolean shouldHideNode(AccessibilityNodeInfoCompat node) {
    return false;
  }

  default boolean isGroupedCard(AccessibilityNodeInfoCompat node) {
    return false;
  }

  default @Nullable CharSequence filterContentDescription(
      AccessibilityNodeInfoCompat node, @Nullable CharSequence contentDescription) {
    return contentDescription;
  }

  default @Nullable CharSequence filterText(
      AccessibilityNodeInfoCompat node, @Nullable CharSequence text) {
    return text;
  }

  default @Nullable CharSequence getStateOverride(AccessibilityNodeInfoCompat node) {
    return null;
  }

  default @Nullable Integer getRoleOverride(AccessibilityNodeInfoCompat node) {
    return null;
  }

  default boolean isForceVisible(AccessibilityNodeInfoCompat node) {
    return false;
  }

  default boolean shouldAllowAutoOcr(AccessibilityNodeInfoCompat node) {
    return false;
  }

  default @Nullable AccessibilityNodeInfoCompat preferInitialFocus(
      @Nullable AccessibilityNodeInfoCompat candidate, AccessibilityNodeInfoCompat root) {
    return candidate;
  }

  default long scrollTimeoutOverrideMs(AccessibilityNodeInfoCompat scrollableNode) {
    return -1L;
  }

  default boolean onNodeActivated(AccessibilityNodeInfoCompat node) {
    return false;
  }

  default boolean shouldSuppressFocusAnnouncement(
      AccessibilityNodeInfoCompat node, boolean isNavigateByUser) {
    return false;
  }

  default List<ActionItem> getActionsForNode(Context context, AccessibilityNodeInfoCompat node) {
    return Collections.emptyList();
  }

  /** Optional {@code CollapseScript} instance provided by this plugin. */
  default @Nullable Object createCollapseScript() {
    return null;
  }
}
