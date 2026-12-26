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

import android.graphics.Rect;
import android.os.Build;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.LongItem;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Calculates the utility bounds of the node. If node is not supposed to get accessibility focus the
 * utility bounds is calculated on the base of minimum rect that contains all accessibility
 * focusable nodes inside node hierarchy rooted by this node.
 */
public class NodeCachedBoundsCalculator {

  private static final String TAG = "NodeCachedBoundsCalculator";

  private static final Rect EMPTY_RECT = new Rect();

  private final Map<AccessibilityNodeInfoCompat, Rect> boundsMap = new HashMap<>();
  private final Map<AccessibilityNodeInfoCompat, List<AccessibilityNodeInfoCompat>> fetchedChildren =
      new HashMap<>();
  private final Set<AccessibilityNodeInfoCompat> calculatingNodes = new HashSet<>();
  private final Rect tempRect = new Rect();
  private final @Nullable Map<AccessibilityNodeInfoCompat, List<AccessibilityNodeInfoCompat>>
      childOrders;

  public NodeCachedBoundsCalculator() {
    this(false);
  }

  NodeCachedBoundsCalculator(boolean reuseChildOrders) {
    childOrders = reuseChildOrders ? new HashMap<>() : null;
  }

  @Nullable List<AccessibilityNodeInfoCompat> getChildOrder(AccessibilityNodeInfoCompat parent) {
    return childOrders == null ? null : childOrders.get(parent);
  }

  void putChildOrder(AccessibilityNodeInfoCompat parent, List<AccessibilityNodeInfoCompat> order) {
    if (childOrders != null) {
      childOrders.put(parent, order);
    }
  }

  /**
   * Fetches and caches non-null children of {@code node} for the lifetime of this calculator so
   * {@link #fetchBound} and {@link ReorderedChildrenIterator} never issue duplicate
   * {@code getChild(i)} Binder IPC calls for the same container during a single traversal build.
   */
  List<AccessibilityNodeInfoCompat> getChildren(AccessibilityNodeInfoCompat node) {
    List<AccessibilityNodeInfoCompat> cached = fetchedChildren.get(node);
    if (cached != null) {
      TraversalBudget.check();
      return cached;
    }
    int childCount = node.getChildCount();
    List<AccessibilityNodeInfoCompat> children = new ArrayList<>(Math.max(childCount, 0));
    // One sibling prefetch replaces a Binder round trip per child. A single child query to Chrome
    // can block the thread for about 100 ms, and the order build asks for every child.
    int start = 0;
    if (childCount > 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      beforeNodeRead.run();
      TraversalBudget.check();
      AccessibilityNodeInfoCompat prefetched = null;
      try {
        prefetched = node.getChild(0, AccessibilityNodeInfoCompat.FLAG_PREFETCH_SIBLINGS);
      } catch (RuntimeException ignored) {
        prefetched = null;
      }
      if (prefetched != null) {
        children.add(prefetched);
        start = 1;
      }
    }
    for (int i = start; i < childCount; i++) {
      beforeNodeRead.run();
      TraversalBudget.check();
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child != null) {
        children.add(child);
      }
    }
    fetchedChildren.put(node, children);
    return children;
  }

  private Map<AccessibilityNodeInfoCompat, Boolean> speakingNodesCache;
  private int maxNodes = Integer.MAX_VALUE;
  private Runnable beforeNodeRead = () -> {};

  public void setBeforeNodeRead(Runnable check) { beforeNodeRead = check; }

  public void setMaxNodes(int maxNodes) {
    this.maxNodes = maxNodes;
  }

  public int nodeCount() {
    return boundsMap.size();
  }

  public static final class TooManyNodesException extends RuntimeException {
    public TooManyNodesException() {
      super("too many nodes", null, false, false);
    }
  }

  public void setSpeakingNodesCache(Map<AccessibilityNodeInfoCompat, Boolean> speakingNodesCache) {
    this.speakingNodesCache = speakingNodesCache;
  }

  public @Nullable Rect getBounds(AccessibilityNodeInfoCompat node) {
    TraversalBudget.check();
    Rect bounds = getBoundsInternal(node);
    if (bounds.equals(EMPTY_RECT)) {
      return null;
    }

    return bounds;
  }

  private Rect getBoundsInternal(AccessibilityNodeInfoCompat node) {
    beforeNodeRead.run();
    TraversalBudget.check();
    if (node == null) {
      return EMPTY_RECT;
    }

    if (calculatingNodes.contains(node)) {
      LogUtils.w(TAG, "node tree loop detected while calculating node bounds");
      return EMPTY_RECT;
    }

    Rect bounds = boundsMap.get(node);
    if (bounds == null) {
      if (boundsMap.size() >= maxNodes) throw new TooManyNodesException();
      calculatingNodes.add(node);
      try {
        bounds = fetchBound(node);
        boundsMap.put(node, bounds);
      } finally {
        calculatingNodes.remove(node);
      }
    }

    return bounds;
  }

  private Rect fetchBound(AccessibilityNodeInfoCompat node) {
    if (node == null || !AccessibilityNodeInfoUtils.isVisible(node)) {
      return EMPTY_RECT;
    }

    if (AccessibilityNodeInfoUtils.shouldFocusNode(node, speakingNodesCache)) {
      Rect bounds = new Rect();
      node.getBoundsInScreen(bounds);
      return bounds;
    }

    if (LongItem.isLongItem(node)) {
      // Its paragraphs fill it, and reading all of them takes a request to the app for most.
      Rect bounds = new Rect();
      node.getBoundsInScreen(bounds);
      return bounds;
    }

    List<AccessibilityNodeInfoCompat> children = getChildren(node);
    int minTop = Integer.MAX_VALUE;
    int minLeft = Integer.MAX_VALUE;
    int maxBottom = Integer.MIN_VALUE;
    int maxRight = Integer.MIN_VALUE;
    boolean hasChildBounds = false;
    for (int i = 0, size = children.size(); i < size; i++) {
      beforeNodeRead.run();
      TraversalBudget.check();
      Rect bounds = getBoundsInternal(children.get(i));
      if (!bounds.equals(EMPTY_RECT)) {
        hasChildBounds = true;
        minTop = Math.min(minTop, bounds.top);
        minLeft = Math.min(minLeft, bounds.left);
        maxRight = Math.max(maxRight, bounds.right);
        maxBottom = Math.max(maxBottom, bounds.bottom);
      }
    }

    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    if (hasChildBounds) {
      bounds.top = Math.max(minTop, bounds.top);
      bounds.left = Math.max(minLeft, bounds.left);
      bounds.right = Math.min(maxRight, bounds.right);
      bounds.bottom = Math.min(maxBottom, bounds.bottom);
    }

    return bounds;
  }

  /**
   * If node is not supposed to be accessibility focused by TalkBack NodeBoundsCalculator calculates
   * useful bounds of focusable children. The method checks if the node uses its children useful
   * bounds or uses its own bounds
   */
  public boolean usesChildrenBounds(AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }

    Rect bounds = getBounds(node);
    if (bounds == null) {
      return false;
    }

    node.getBoundsInScreen(tempRect);
    return !tempRect.equals(bounds);
  }
}
