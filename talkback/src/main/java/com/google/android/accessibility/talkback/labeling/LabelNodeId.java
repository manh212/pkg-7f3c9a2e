/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package com.google.android.accessibility.talkback.labeling;

import android.text.TextUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.labeling.LabelManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * A label key for buttons that have no view resource ID. The database expects "package:id/name",
 * so an ID-less button uses a deterministic key derived from its position in its window tree.
 * Keys are scoped by application and screen; moving a control in an app may change its key.
 */
public final class LabelNodeId {
  public static final String SYNTHETIC_PREFIX = "sandfly_unlabeled_";
  private static final int MAX_SPOKEN_LABEL_VISITED = 40;

  private LabelNodeId() {}

  public static @Nullable String resourceNameForLookup(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable LabelManager labelManager) {
    if (node == null || labelManager == null || !labelManager.hasCachedLabels()) {
      return null;
    }
    String viewId = node.getViewIdResourceName();
    CharSequence owner = node.getPackageName();
    if (owner == null) {
      return null;
    }
    String pkg = owner.toString();
    if (!TextUtils.isEmpty(viewId) && viewId.startsWith(pkg + ":id/")) {
      return viewId;
    }
    if (!labelManager.hasCachedSyntheticLabelsForPackage(pkg)) {
      return null;
    }
    return resourceName(node);
  }

  public static boolean isLabelableControl(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    int role = Role.getRole(node);
    return role == Role.ROLE_BUTTON
        || role == Role.ROLE_IMAGE_BUTTON
        || AccessibilityNodeInfoUtils.isClickable(node)
        || AccessibilityNodeInfoUtils.isLongClickable(node)
        || (role == Role.ROLE_IMAGE
            && (AccessibilityNodeInfoUtils.isFocusable(node) || node.isScreenReaderFocusable()));
  }

  public static @Nullable String resourceName(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return null;
    }
    String viewId = node.getViewIdResourceName();
    CharSequence owner = node.getPackageName();
    if (!TextUtils.isEmpty(viewId) && owner != null
        && viewId.startsWith(owner.toString() + ":id/")) {
      return viewId;
    }
    int role = Role.getRole(node);
    if (!isLabelableControl(node)) {
      return null;
    }
    if (role == Role.ROLE_IMAGE
        && !AccessibilityNodeInfoUtils.isClickable(node)
        && !AccessibilityNodeInfoUtils.isLongClickable(node)
        && !AccessibilityNodeInfoUtils.isFocusable(node)
        && !node.isScreenReaderFocusable()) {
      return null;
    }
    String packageName = node.getPackageName() == null ? "" : node.getPackageName().toString();
    if (packageName.isEmpty() || !packageName.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) {
      return null;
    }
    StringBuilder identity = new StringBuilder(packageName);
    if (node.getWindow() != null && node.getWindow().getTitle() != null) {
      identity.append("|window:").append(node.getWindow().getTitle());
    }
    List<String> path = new ArrayList<>();
    AccessibilityNodeInfoCompat child = node;
    for (int depth = 0; depth < 32; depth++) {
      AccessibilityNodeInfoCompat parent = child.getParent();
      int position = -1;
      if (parent != null) {
        int childCount = parent.getChildCount();
        for (int index = 0; index < childCount; index++) {
          if (child.equals(parent.getChild(index))) {
            position = index;
            break;
          }
        }
      }
      path.add(String.valueOf(child.getClassName()) + ":" + position
          + ":" + (child.getViewIdResourceName() == null ? "" : child.getViewIdResourceName()));
      if (parent == null) {
        break;
      }
      child = parent;
    }
    for (int index = path.size() - 1; index >= 0; index--) {
      identity.append('/').append(path.get(index));
    }
    return packageName + ":id/" + SYNTHETIC_PREFIX + shortHash(identity.toString());
  }

  /** Returns true if a button or any of its descendants already provides readable text. */
  public static boolean hasSpokenLabel(@Nullable AccessibilityNodeInfoCompat node) {
    return hasSpokenLabel(node, 0, new int[] {0});
  }

  private static boolean hasSpokenLabel(
      @Nullable AccessibilityNodeInfoCompat node, int depth, int[] visited) {
    if (node == null || visited[0] >= MAX_SPOKEN_LABEL_VISITED) {
      return false;
    }
    visited[0]++;
    if (!TextUtils.isEmpty(AccessibilityNodeInfoUtils.getNodeText(node))
        || !TextUtils.isEmpty(node.getHintText())) {
      return true;
    }
    if (depth >= 8) {
      return false;
    }
    int childCount = node.getChildCount();
    for (int index = 0; index < childCount && visited[0] < MAX_SPOKEN_LABEL_VISITED; index++) {
      AccessibilityNodeInfoCompat child = node.getChild(index);
      if (child != null && child.isVisibleToUser() && hasSpokenLabel(child, depth + 1, visited)) {
        return true;
      }
    }
    return false;
  }

  private static String shortHash(String input) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(input.getBytes(StandardCharsets.UTF_8));
      char[] digits = "0123456789abcdef".toCharArray();
      StringBuilder output = new StringBuilder();
      for (int i = 0; i < 12; i++) {
        int value = digest[i] & 0xff;
        output.append(digits[value >>> 4]).append(digits[value & 0x0f]);
      }
      return output.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
