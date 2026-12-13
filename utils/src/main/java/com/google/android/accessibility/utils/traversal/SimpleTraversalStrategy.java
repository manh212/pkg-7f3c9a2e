/*
 * Copyright (C) 2015 The Android Open Source Project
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

package com.google.android.accessibility.utils.traversal;

import android.os.Build;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoRef;
import com.google.android.accessibility.utils.TikTokAccessibilityHelper;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.checkerframework.checker.nullness.qual.Nullable;

public class SimpleTraversalStrategy implements TraversalStrategy {
  private final NodeCachedBoundsCalculator bounds = new NodeCachedBoundsCalculator(true);
  private final Map<AccessibilityNodeInfoCompat, Boolean> speakingNodes = new HashMap<>();

  private final Set<AccessibilityNodeInfoCompat> prefetchedParents = new HashSet<>();

  public SimpleTraversalStrategy() {
    bounds.setSpeakingNodesCache(speakingNodes);
  }

  public int cachedIndexOf(AccessibilityNodeInfoCompat parent, AccessibilityNodeInfoCompat child) {
    return bounds.cachedIndexOf(parent, child);
  }

  public @Nullable AccessibilityNodeInfoCompat childAt(AccessibilityNodeInfoCompat parent, int index) {
    return bounds.childAt(parent, index);
  }

  @Override
  public @Nullable AccessibilityNodeInfoCompat findFocus(
      AccessibilityNodeInfoCompat startNode, @SearchDirection int direction) {
    if (startNode == null) {
      return null;
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        && TikTokAccessibilityHelper.isTikTokPackage(startNode.getPackageName())) {
      AccessibilityNodeInfoCompat parent = startNode.getParent();
      if (parent != null && parent.getChildCount() > 1 && prefetchedParents.add(parent)) {
        TraversalBudget.check();
        parent.getChild(0, AccessibilityNodeInfoCompat.FLAG_PREFETCH_SIBLINGS
            | AccessibilityNodeInfoCompat.FLAG_PREFETCH_DESCENDANTS_HYBRID
            | AccessibilityNodeInfoCompat.FLAG_PREFETCH_UNINTERRUPTIBLE);
      }
    }
    AccessibilityNodeInfoRef ref = AccessibilityNodeInfoRef.obtain(startNode, bounds);
    boolean focusFound =
        direction == TraversalStrategy.SEARCH_FOCUS_FORWARD
            ? ref.nextInOrder()
            : ref.previousInOrder();
    if (focusFound) {
      return ref.get();
    }

    return null;
  }

  @Override
  public @Nullable AccessibilityNodeInfoCompat focusFirst(
      AccessibilityNodeInfoCompat root, @SearchDirection int direction) {
    if (root == null) {
      return null;
    }

    if (direction == SEARCH_FOCUS_FORWARD) {
      return root;
    } else if (direction == SEARCH_FOCUS_BACKWARD) {
      AccessibilityNodeInfoRef ref = AccessibilityNodeInfoRef.obtain(root, bounds);
      if (ref.lastDescendant()) {
        return ref.get();
      } else {
        return null;
      }
    }

    return null;
  }

  @Override
  public Map<AccessibilityNodeInfoCompat, Boolean> getSpeakingNodesCache() {
    return speakingNodes;
  }
}
