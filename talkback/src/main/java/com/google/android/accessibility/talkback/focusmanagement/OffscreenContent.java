/*
 * Copyright 2026 Backtalk contributors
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

package com.google.android.accessibility.talkback.focusmanagement;

import android.graphics.Rect;
import android.os.SystemClock;
import android.text.TextUtils;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.traversal.OrderedTraversalStrategy;
import com.google.android.accessibility.utils.traversal.SimpleTraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Finds content that is in the node tree but off screen, so a swipe can scroll just far enough to
 * show it. Scroll views lay out all of their content, so the next item exists before it is shown.
 * Lists and grids recycle their rows, and pagers hold whole pages off to the side, so those are
 * left to the usual page scroll. So are Compose scrolling columns, which animate to show an item,
 * so the search right after would still find it off screen.
 */
final class OffscreenContent {
  // Large scroll views are rare, and walking a huge tree on every edge swipe would cost more than
  // the page scroll it saves.
  private static final int MAX_NODES = 1500;
  // Pixels by which a cut can miss the scroll view's edge through rounding.
  private static final int EDGE_SLACK = 1;

  private static final String SYSTEM_UI_PACKAGE = "com.android.systemui";
  private static final String NOTIFICATION_LIST_ID = ":id/notification_stack_scroller";

  private OffscreenContent() {}

  /**
   * Whether {@code scrollable} is a scroll view, which keeps all of its content in the tree and
   * scrolls to show an item before the action returns. AndroidX nested scroll views say they are
   * scroll views too.
   */
  static boolean keepsAllContent(AccessibilityNodeInfoCompat scrollable) {
    int role = Role.getRole(scrollable);
    // The notification shade's list says it is a scroll view but leaves the notifications past its
    String viewId = scrollable.getViewIdResourceName();
    if (viewId != null && (viewId.isEmpty() || viewId.endsWith(NOTIFICATION_LIST_ID))) {
      return false;
    }
    return scrollable.isVisibleToUser()
        && scrollable.getCollectionInfo() == null
        && (role == Role.ROLE_SCROLL_VIEW || role == Role.ROLE_HORIZONTAL_SCROLL_VIEW);
  }

  /**
   * The off-screen content to show next: the first item after the pivot, and an item about a screen
   * further on.
   */
  record Ahead(AccessibilityNodeInfoCompat next, AccessibilityNodeInfoCompat pageEnd) {}

  /**
   * Finds the first node after {@code pivot} in {@code scrollable}, in tree order, that is off
   * screen or cut off at the edge and has something to say or do, and the node about a screen further on, judged by how many such
   * nodes are on screen now. Showing the screen's worth at once keeps the next swipes on screen.
   *
   * <p>Nodes that are hidden rather than scrolled away are skipped: collapsed nodes with no size,
   * everything inside a collapsed container, and everything inside a nested pager or scrolling
   * container, whose off-screen content is off to the side or not laid out. A nested list that
   * can't scroll, such as the rows of Android Settings' home page, lays out all of its items.
   */
  static @Nullable Ahead findAhead(
      AccessibilityNodeInfoCompat scrollable, AccessibilityNodeInfoCompat pivot, boolean forward) {
    return inspect(scrollable, pivot, forward, false, true, null).ahead();
  }

  record Edge(boolean nothingAhead, @Nullable Ahead ahead, int nodesRead, boolean local) {}

  static Edge inspect(AccessibilityNodeInfoCompat scrollable, AccessibilityNodeInfoCompat pivot,
      boolean forward, boolean rtl, boolean reveal, @Nullable TraversalStrategy strategy) {
    boolean canProveEnd = !scrollable.equals(pivot)
        && !AccessibilityNodeInfoUtils.supportsAction(
            scrollable, AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.getId())
        && !SYSTEM_UI_PACKAGE.contentEquals(String.valueOf(scrollable.getPackageName()));
    if (!canProveEnd && !reveal) return new Edge(false, null, 0, false);
    SimpleTraversalStrategy live = strategy instanceof SimpleTraversalStrategy simple ? simple : null;
    if (reveal && (live != null || strategy instanceof OrderedTraversalStrategy)
        && !scrollable.equals(pivot) && Role.getRole(scrollable) == Role.ROLE_SCROLL_VIEW) {
      Edge nearby = nearbyRows(scrollable, pivot, forward, strategy, live);
      if (nearby != null) return nearby;
    }
    List<AccessibilityNodeInfoCompat> nodes = new ArrayList<>();
    List<Integer> subtreeEnds = new ArrayList<>();
    List<Boolean> hidden = new ArrayList<>();
    if (!collect(scrollable, nodes, subtreeEnds, hidden, live)) {
      return new Edge(false, null, nodes.size(), false);
    }
    int pivotIndex = nodes.indexOf(pivot);
    if (pivotIndex < 0) return new Edge(false, null, nodes.size(), false);
    boolean empty = canProveEnd
        && nothingAhead(scrollable, forward, rtl, nodes, subtreeEnds, hidden, pivotIndex);
    Ahead ahead = reveal && !empty ? page(nodes, subtreeEnds, hidden, pivotIndex, forward) : null;
    return new Edge(empty, ahead, nodes.size(), false);
  }

  private static int cachedIndex(@Nullable TraversalStrategy strategy,
      AccessibilityNodeInfoCompat parent, AccessibilityNodeInfoCompat row) {
    if (strategy instanceof SimpleTraversalStrategy live) return live.cachedIndexOf(parent, row);
    if (strategy instanceof OrderedTraversalStrategy order) return order.cachedIndexOf(parent, row);
    return -1;
  }

  static boolean confirmedNeighbor(TraversalStrategy strategy, AccessibilityNodeInfoCompat pivot,
      AccessibilityNodeInfoCompat next, boolean forward) {
    if (pivot.getWindowId() != next.getWindowId() || pivot.equals(next)
        || !next.isVisibleToUser() || pivot.getChildCount() != 0 || next.getChildCount() != 0
        || pivot.isScrollable() || next.isScrollable()
        || pivot.getTraversalBefore() != null || pivot.getTraversalAfter() != null
        || next.getTraversalBefore() != null || next.getTraversalAfter() != null) return false;
    AccessibilityNodeInfoCompat parent = pivot.getParent();
    if (parent == null || !parent.equals(next.getParent())) return false;
    int from = cachedIndex(strategy, parent, pivot);
    int to = from + (forward ? 1 : -1);
    return from >= 0 && from < parent.getChildCount() && to >= 0 && to < parent.getChildCount()
        && cachedIndex(strategy, parent, next) == to
        && pivot.equals(parent.getChild(from)) && next.equals(parent.getChild(to));
  }

  private static final int NEARBY_LIMIT = 48;

  private static @Nullable Edge nearbyRows(AccessibilityNodeInfoCompat root,
      AccessibilityNodeInfoCompat pivot, boolean forward, @Nullable TraversalStrategy strategy,
      @Nullable SimpleTraversalStrategy live) {
    long deadline = SystemClock.uptimeMillis() + 8;
    AccessibilityNodeInfoCompat row = pivot;
    AccessibilityNodeInfoCompat parent = row.getParent();
    int depth = 0;
    while (parent != null && parent.getChildCount() == 1 && !parent.equals(root)) {
      if (++depth > 8 || SystemClock.uptimeMillis() >= deadline || hidesChildren(parent)
          || !row.equals(parent.getChild(0))) return null;
      row = parent;
      parent = row.getParent();
    }
    if (parent == null || parent.getChildCount() < 12 || parent.getChildCount() > MAX_NODES) return null;
    for (AccessibilityNodeInfoCompat ancestor = parent; !root.equals(ancestor); ) {
      if (ancestor == null || ++depth > 12 || hidesChildren(ancestor)
          || SystemClock.uptimeMillis() >= deadline) return null;
      ancestor = ancestor.getParent();
    }
    int index = cachedIndex(strategy, parent, row);
    return scanRows(root, row, parent, index, forward, live, deadline);
  }

  @SuppressWarnings("deprecation")
  static @Nullable Edge scanRows(AccessibilityNodeInfoCompat root, AccessibilityNodeInfoCompat row,
      AccessibilityNodeInfoCompat parent, int index, boolean forward,
      @Nullable SimpleTraversalStrategy live, long deadline) {
    int step = forward ? 1 : -1;
    int count = parent.getChildCount();
    if (index < 0 || index >= count || SystemClock.uptimeMillis() >= deadline
        || !row.equals(parent.getChild(index))) return null;
    Rect viewport = new Rect();
    Rect size = new Rect();
    root.getBoundsInScreen(viewport);
    row.getBoundsInParent(size);
    if (viewport.isEmpty() || size.height() <= 0) return null;
    int rowsLeft = Math.min(12, Math.max(1, viewport.height() / size.height()));
    AccessibilityNodeInfoCompat first = null;
    AccessibilityNodeInfoCompat last = null;
    int visited = 0;
    List<AccessibilityNodeInfoCompat> group = new ArrayList<>();
    for (index += step; index >= 0 && index < count && rowsLeft > 0; index += step) {
      if (visited >= NEARBY_LIMIT || SystemClock.uptimeMillis() >= deadline) break;
      AccessibilityNodeInfoCompat sibling =
          live == null ? parent.getChild(index) : live.childAt(parent, index);
      if (sibling == null) break;
      group.clear();
      boolean complete = readRow(sibling, live, group, NEARBY_LIMIT - visited, 0, deadline);
      visited += group.size();
      if (!complete) break;
      for (int i = forward ? 0 : group.size() - 1; i >= 0 && i < group.size(); i += step) {
        AccessibilityNodeInfoCompat candidate = group.get(i);
        if (!isCandidate(candidate)) continue;
        if (first == null) first = candidate;
        last = candidate;
      }
      if (first != null) rowsLeft--;
    }
    return first == null ? null : new Edge(false, new Ahead(first, last), visited, true);
  }

  private static boolean readRow(AccessibilityNodeInfoCompat node, @Nullable SimpleTraversalStrategy live,
      List<AccessibilityNodeInfoCompat> group, int limit, int depth, long deadline) {
    if (depth > 8 || group.size() >= limit || SystemClock.uptimeMillis() >= deadline) return false;
    group.add(node);
    if (node.getChildCount() == 0 || hidesChildren(node)) return true;
    for (int i = 0; i < node.getChildCount(); i++) {
      if (group.size() >= limit || SystemClock.uptimeMillis() >= deadline) return false;
      AccessibilityNodeInfoCompat child = live == null ? node.getChild(i) : live.childAt(node, i);
      if (child == null || !readRow(child, live, group, limit, depth + 1, deadline)) return false;
    }
    return true;
  }

  private static @Nullable Ahead page(List<AccessibilityNodeInfoCompat> nodes,
      List<Integer> subtreeEnds, List<Boolean> hidden, int pivotIndex, boolean forward) {
    int onScreen = 0;
    for (int i = 0; i < nodes.size(); i++) {
      if (!hidden.get(i) && nodes.get(i).isVisibleToUser() && saysOrDoes(nodes.get(i))) {
        onScreen++;
      }
    }
    List<AccessibilityNodeInfoCompat> ahead = new ArrayList<>();
    int wanted = Math.max(1, onScreen);
    if (forward) {
      // Skip the pivot's own descendants, which the pivot already speaks.
      for (int i = subtreeEnds.get(pivotIndex); i < nodes.size() && ahead.size() < wanted; i++) {
        if (!hidden.get(i) && isCandidate(nodes.get(i))) {
          ahead.add(nodes.get(i));
        }
      }
    } else {
      for (int i = pivotIndex - 1; i >= 0 && ahead.size() < wanted; i--) {
        // Ancestors of the pivot come before it in tree order, but they are on screen around it.
        if (subtreeEnds.get(i) > pivotIndex) {
          continue;
        }
        if (!hidden.get(i) && isCandidate(nodes.get(i))) {
          ahead.add(nodes.get(i));
        }
      }
    }
    return ahead.isEmpty() ? null : new Ahead(ahead.get(0), ahead.get(ahead.size() - 1));
  }

  /**
   * Whether {@code scrollable}, which keeps all of its content, has nothing after {@code pivot} in
   * tree order that is off screen or cut off at the edge and has something to say or do, so
   * scrolling it can't bring a next item on screen. The pivot's own descendants don't count.
   * {@code false} when the pivot is the scroll view itself or isn't in it, when the content is too
   * large to read, when a collapsed or nested scrolling container comes after the pivot, when the
   * scroll view offers position-based scrolling and may expose only its loaded items, or when the
   * tree has no content past the edge at all. The notification shade's list says it is a scroll
   * view but leaves the notifications past its edge out of the tree.
   */
  static boolean hasNothingAhead(
      AccessibilityNodeInfoCompat scrollable,
      AccessibilityNodeInfoCompat pivot,
      boolean forward,
      boolean rtl) {
    return inspect(scrollable, pivot, forward, rtl, false, null).nothingAhead();
  }

  private static boolean nothingAhead(AccessibilityNodeInfoCompat scrollable,
      boolean forward, boolean rtl,
      List<AccessibilityNodeInfoCompat> nodes, List<Integer> subtreeEnds,
      List<Boolean> hidden, int pivotIndex) {
    boolean pastEdge = false;
    if (forward) {
      for (int i = subtreeEnds.get(pivotIndex); i < nodes.size(); i++) {
        if (hidden.get(i) || isCandidate(nodes.get(i))) {
          return false;
        }
        pastEdge |= isOffScreenOrCutOff(nodes.get(i));
      }
    } else {
      for (int i = pivotIndex - 1; i >= 0; i--) {
        // Ancestors of the pivot come before it in tree order, but they are on screen around it.
        if (subtreeEnds.get(i) > pivotIndex) {
          continue;
        }
        if (hidden.get(i) || isCandidate(nodes.get(i))) {
          return false;
        }
        pastEdge |= isOffScreenOrCutOff(nodes.get(i));
      }
    }
    if (pastEdge) {
      return true;
    }
    // Otherwise only the pivot itself can reach past the edge, as one long text does. A container
    // of the pivot cut off at the edge, with nothing of it past the edge in the tree, is a list
    // that leaves its off-screen rows out of the tree, as a React Native FlatList does.
    Rect viewport = new Rect();
    scrollable.getBoundsInScreen(viewport);
    boolean vertical = Role.getRole(scrollable) != Role.ROLE_HORIZONTAL_SCROLL_VIEW;
    boolean towardEnd = vertical ? forward : forward != rtl;
    return isCutOffAtEdge(nodes.get(pivotIndex), viewport, vertical, towardEnd);
  }

  /**
   * Whether {@code node} is on screen but cut off at the edge of {@code viewport} that is past its
   * bottom, or its right end, when {@code towardEnd}, and past its top or left end otherwise. A
   * view's bounds on screen are clipped to the scroll view's own bounds, so a cut at the edge ends
   * there; a node that ends short of the edge is cut off at the other one.
   */
  @SuppressWarnings("deprecation") // getBoundsInParent is the only unclipped size a node reports.
  private static boolean isCutOffAtEdge(
      AccessibilityNodeInfoCompat node, Rect viewport, boolean vertical, boolean towardEnd) {
    if (!node.isVisibleToUser()) {
      return false;
    }
    Rect size = new Rect();
    node.getBoundsInParent(size);
    Rect shown = new Rect();
    node.getBoundsInScreen(shown);
    if (vertical) {
      return shown.height() < size.height()
          && size.height() > viewport.height()
          && (towardEnd
              ? shown.bottom >= viewport.bottom - EDGE_SLACK
              : shown.top <= viewport.top + EDGE_SLACK);
    }
    return shown.width() < size.width()
        && size.width() > viewport.width()
        && (towardEnd
            ? shown.right >= viewport.right - EDGE_SLACK
            : shown.left <= viewport.left + EDGE_SLACK);
  }

  /**
   * Lists the subtree in pre-order, with the index just past each node's subtree, and whether each
   * node is hidden inside a collapsed or nested scrolling container. Returns {@code false} if the
   * subtree is too large.
   */
  private static boolean collect(
      AccessibilityNodeInfoCompat root,
      List<AccessibilityNodeInfoCompat> nodes,
      List<Integer> subtreeEnds,
      List<Boolean> hidden,
      @Nullable SimpleTraversalStrategy live) {
    // Each entry is a node to visit, or the index of a visited node whose subtree ends here.
    Deque<Object> stack = new ArrayDeque<>();
    stack.push(new Visit(root, /* hidden= */ false));
    while (!stack.isEmpty()) {
      Object top = stack.pop();
      if (top instanceof Integer start) {
        subtreeEnds.set(start, nodes.size());
        continue;
      }
      Visit visit = (Visit) top;
      AccessibilityNodeInfoCompat node = visit.node;
      if (nodes.size() >= MAX_NODES) {
        return false;
      }
      int index = nodes.size();
      nodes.add(node);
      subtreeEnds.add(index + 1);
      hidden.add(visit.hidden);
      stack.push(index);
      boolean childrenHidden = visit.hidden || (node != root && hidesChildren(node));
      for (int i = node.getChildCount() - 1; i >= 0; i--) {
        AccessibilityNodeInfoCompat child = live == null ? node.getChild(i) : live.childAt(node, i);
        if (child != null) {
          stack.push(new Visit(child, childrenHidden));
        }
      }
    }
    return true;
  }

  /**
   * Whether the children of a node inside the scroll view can be off screen without being scrolled
   * away: in a collapsed container, a pager, or a nested container that scrolls on its own.
   */
  @SuppressWarnings("deprecation") // getBoundsInParent is the only unclipped size a node reports.
  private static boolean hidesChildren(AccessibilityNodeInfoCompat node) {
    Rect size = new Rect();
    node.getBoundsInParent(size);
    return size.width() <= 0
        || size.height() <= 0
        || node.isScrollable()
        || Role.getRole(node) == Role.ROLE_PAGER;
  }

  /** A node to visit, and whether it is hidden inside a container. */
  private record Visit(AccessibilityNodeInfoCompat node, boolean hidden) {}

  /**
   * Whether {@code node} is off screen or cut off at the edge, has a size, and has something to say
   * or do. A node cut off at the edge has not been read yet, and would go past the other edge.
   */
  private static boolean isCandidate(AccessibilityNodeInfoCompat node) {
    return isOffScreenOrCutOff(node) && saysOrDoes(node);
  }

  /** Whether {@code node} has a size and is off screen or cut off at the edge. */
  @SuppressWarnings("deprecation") // getBoundsInParent is the only unclipped size a node reports.
  private static boolean isOffScreenOrCutOff(AccessibilityNodeInfoCompat node) {
    Rect size = new Rect();
    node.getBoundsInParent(size);
    if (size.width() <= 0 || size.height() <= 0) {
      return false;
    }
    if (!node.isVisibleToUser()) {
      return true;
    }
    Rect shown = new Rect();
    node.getBoundsInScreen(shown);
    return shown.width() < size.width() || shown.height() < size.height();
  }

  private static boolean saysOrDoes(AccessibilityNodeInfoCompat node) {
    return !TextUtils.isEmpty(node.getText())
        || !TextUtils.isEmpty(node.getContentDescription())
        || node.isFocusable()
        || node.isClickable()
        || node.isScreenReaderFocusable();
  }
}
