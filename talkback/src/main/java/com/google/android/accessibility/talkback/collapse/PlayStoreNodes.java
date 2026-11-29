package com.google.android.accessibility.talkback.collapse;

import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.collapse.CollapsedItem.ChildAction;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.Role;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.checkerframework.checker.nullness.qual.Nullable;

final class PlayStoreNodes {
  static final Pattern SIZE = Pattern.compile("(?i)^\\d+(?:[.,]\\d+)?\\s*(?:B|KB|MB|GB|TB)$");
  static final Pattern DATE = Pattern.compile("^\\d{1,2}/\\d{1,2}/\\d{2,4}$");

  private PlayStoreNodes() {}

  static String text(CharSequence value) {
    return value == null
        ? ""
        : Normalizer.normalize(value, Normalizer.Form.NFC).replace('\u00a0', ' ').trim();
  }

  static String label(AccessibilityNodeInfoCompat node) {
    return text(ItemScan.spokenLabel(node));
  }

  static String key(CharSequence value) {
    return text(value).toLowerCase(Locale.ROOT);
  }

  static List<AccessibilityNodeInfoCompat> children(AccessibilityNodeInfoCompat node) {
    List<AccessibilityNodeInfoCompat> children = new ArrayList<>();
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child != null && child.isVisibleToUser()) {
        children.add(child);
      }
    }
    return children;
  }

  static String controlLabel(AccessibilityNodeInfoCompat node) {
    String name = label(node);
    if (!name.isEmpty()) {
      return name;
    }
    for (AccessibilityNodeInfoCompat child : children(node)) {
      if (child.isClickable()) {
        continue;
      }
      name = label(child);
      if (!name.isEmpty()) {
        return name;
      }
    }
    return "";
  }

  static @Nullable AccessibilityNodeInfoCompat unique(
      List<AccessibilityNodeInfoCompat> nodes, Predicate<AccessibilityNodeInfoCompat> predicate) {
    AccessibilityNodeInfoCompat result = null;
    for (AccessibilityNodeInfoCompat node : nodes) {
      if (!predicate.test(node)) {
        continue;
      }
      if (result != null) {
        return null;
      }
      result = node;
    }
    return result;
  }

  static boolean hasSingleLabel(
      List<AccessibilityNodeInfoCompat> nodes, Predicate<String> matches) {
    return unique(nodes, node -> matches.test(key(label(node)))) != null;
  }

  static boolean containsOnlyKnownControls(
      ItemScan scan, List<AccessibilityNodeInfoCompat> controls) {
    for (AccessibilityNodeInfoCompat node : scan.descendants()) {
      if (!node.isVisibleToUser()) {
        continue;
      }
      if (AccessibilityNodeInfoUtils.isTextSelectable(node)
          || node.isScrollable()
          || Role.getRole(node) == Role.ROLE_SEEK_CONTROL) {
        return false;
      }
      if ((node.isClickable() || node.isLongClickable() || node.isCheckable())
          && !controls.contains(node)) {
        return false;
      }
    }
    return true;
  }

  static @Nullable CollapsedItem item(
      ItemScan scan,
      AccessibilityNodeInfoCompat representative,
      String label,
      @Nullable AccessibilityNodeInfoCompat activation,
      List<ChildAction> actions,
      AccessibilityNodeInfoCompat... otherControls) {
    List<AccessibilityNodeInfoCompat> controls = new ArrayList<>(List.of(otherControls));
    controls.add(representative);
    if (activation != null) {
      controls.add(activation);
    }
    for (ChildAction action : actions) {
      controls.add(action.node);
    }
    if (label.isEmpty() || !containsOnlyKnownControls(scan, controls)) {
      return null;
    }
    return new CollapsedItem(
        scan.itemRoot(), representative, actions, label, activation, null,
        CollapseScript.Pattern.APP_TREE);
  }

  static ChildAction click(AccessibilityNodeInfoCompat node, String label) {
    return new ChildAction(node, false, label);
  }
}
