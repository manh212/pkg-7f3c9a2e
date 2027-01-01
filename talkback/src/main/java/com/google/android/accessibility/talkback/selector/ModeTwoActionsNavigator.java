package com.google.android.accessibility.talkback.selector;

import android.view.accessibility.AccessibilityNodeInfo;
import java.util.List;
import org.checkerframework.checker.nullness.qual.Nullable;

final class ModeTwoActionsNavigator {
  static final class StepResult {
    final String itemId;
    final boolean jumpedToActions;

    StepResult(String itemId, boolean jumpedToActions) {
      this.itemId = itemId;
      this.jumpedToActions = jumpedToActions;
    }
  }

  private @Nullable String returnItem;
  private @Nullable AccessibilityNodeInfo actionsNode;
  private boolean skippedForCurrentNode;

  @Nullable StepResult step(
      List<String> cycleItems,
      String currentItem,
      String actionsId,
      String defaultId,
      boolean actionsAvailable,
      boolean isNext,
      @Nullable AccessibilityNodeInfo focusedNode) {
    if (actionsId.equals(currentItem)) {
      if (cycleItems.isEmpty()) {
        return null;
      }
      String anchor =
          (returnItem != null && cycleItems.contains(returnItem))
              ? returnItem
              : (cycleItems.contains(defaultId) ? defaultId : cycleItems.get(0));
      returnItem = null;
      if (isNext) {
        skippedForCurrentNode = false;
        actionsNode = null;
        return new StepResult(anchor, false);
      }
      skippedForCurrentNode = true;
      actionsNode = focusedNode;
      int anchorIndex = cycleItems.indexOf(anchor);
      int nextIndex = ReadingControlMemory.nextIndex(anchorIndex, cycleItems.size(), false);
      return new StepResult(cycleItems.get(nextIndex), false);
    }

    if (!isNext && actionsAvailable && !isSkippedOn(focusedNode)) {
      returnItem = currentItem;
      actionsNode = focusedNode;
      skippedForCurrentNode = false;
      return new StepResult(actionsId, true);
    }

    if (cycleItems.isEmpty()) {
      return null;
    }
    int index = cycleItems.indexOf(currentItem);
    int nextIndex = ReadingControlMemory.nextIndex(index, cycleItems.size(), isNext);
    return new StepResult(cycleItems.get(nextIndex), false);
  }

  @Nullable String onFocusChanged(@Nullable AccessibilityNodeInfo newNode) {
    if (actionsNode != null && newNode != null && newNode.equals(actionsNode)) {
      return null;
    }
    String restore = returnItem;
    clear();
    return restore;
  }

  boolean isSameFocusedNode(@Nullable AccessibilityNodeInfo newNode) {
    return actionsNode != null && newNode != null && newNode.equals(actionsNode);
  }

  void clear() {
    returnItem = null;
    actionsNode = null;
    skippedForCurrentNode = false;
  }

  private boolean isSkippedOn(@Nullable AccessibilityNodeInfo focusedNode) {
    return skippedForCurrentNode
        && actionsNode != null
        && focusedNode != null
        && focusedNode.equals(actionsNode);
  }
}
