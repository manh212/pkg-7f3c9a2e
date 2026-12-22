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

package com.google.android.accessibility.talkback.gesture

import android.accessibilityservice.AccessibilityService
import android.app.AlertDialog
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo
import com.google.android.accessibility.talkback.selector.VerticalNavigation
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.Filter
import com.google.android.accessibility.utils.FocusFinder
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.Role
import com.google.android.accessibility.utils.WebInterfaceUtils
import com.google.android.accessibility.utils.input.ScrollEventInterpreter.ScrollTimeout
import com.google.android.accessibility.utils.monitor.InputModeTracker.INPUT_MODE_TOUCH
import com.google.android.accessibility.utils.output.ScrollActionRecord
import com.google.android.accessibility.utils.traversal.TraversalStrategy
import com.google.android.accessibility.utils.traversal.TraversalStrategyUtils

/**
 * Scrolls the list with accessibility focus, or else the first list in the window, to its start or
 * end, a page at a time, then focuses the list's first or last item. With no list to scroll, it
 * focuses the first or last item on screen.
 */
class ListEdgeScroller(
  private val service: AccessibilityService,
  private val pipeline: Pipeline.FeedbackReturner,
  private val focusMonitor: AccessibilityFocusMonitor,
) {
  private val handler = Handler(Looper.getMainLooper())
  private val focusFinder = FocusFinder(service)
  private var list: AccessibilityNodeInfoCompat? = null
  private var toStart = true
  private var scrolls = 0
  private var eventId: EventId? = null
  private var automatic = false
  private var initialFocus: AccessibilityNodeInfoCompat? = null
  private var didScrollProgress = false
  private var waitingForScrollEvent = false
  private var scrollEventSeen = false
  private var jumpedToEdge = false
  private var lastEdgeChild: AccessibilityNodeInfoCompat? = null
  private var lastEdgeBounds: Rect? = null
  private var lastEventScrollY = -1
  private var lastEventMaxScrollY = -1
  private var lastEventScrollX = -1
  private var lastEventMaxScrollX = -1
  private var lastStepScrollY = -1
  private var lastStepScrollX = -1
  private var consecutiveStalledSteps = 0
  private var lastScrollProgress = 0L
  private var syntheticSwipeUsed = false
  private var directionDialog: AlertDialog? = null

  private val step = Runnable { scrollOnce() }

  /** Starts scrolling to the start, or to the end. Returns false if there is nothing to focus. */
  fun scroll(toStart: Boolean, eventId: EventId?): Boolean {
    cancel()
    this.toStart = toStart
    this.eventId = eventId
    val focus = focusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false)
    initialFocus = focus
    val found = findList(focus) ?: return focusOnScreen()
    if (!isScrollable(found)) {
      // A list that shows all of its items, such as one in a page that scrolls: its first or last
      // item is focused, and the page scrolls to it.
      val initial = initialFocus
      initialFocus = null
      focusEdgeOf(found, initial, progressed = false)
      return true
    }
    list = found
    isActive = true
    scrolls = 0
    scrollOnce()
    return true
  }

  fun chooseAutomaticDirection(eventId: EventId?): Boolean {
    if (directionDialog != null) return true
    cancel()
    val root = service.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap) ?: return false
    val focus = focusMonitor.getAccessibilityFocus(false)
    val choices = arrayOf(
      service.getText(R.string.shortcut_scroll_up),
      service.getText(R.string.shortcut_scroll_down),
    )
    val dialog = AlertDialog.Builder(service)
      .setTitle(R.string.auto_scroll_direction)
      .setItems(choices) { _, which ->
        val target = automaticTarget(root, focus)
        if (target != null) startAutomaticScroll(target, which == 0, eventId)
        else if (SyntheticTouches.isAvailable()) startAutomaticScroll(root, which == 0, eventId)
        else pipeline.returnFeedback(eventId, Feedback.sound(R.raw.navigation_boundary))
      }
      .setNegativeButton(android.R.string.cancel, null)
      .create()
    dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    dialog.setOnDismissListener { if (directionDialog === dialog) directionDialog = null }
    directionDialog = dialog
    try {
      dialog.show()
    } catch (e: WindowManager.BadTokenException) {
      directionDialog = null
      return false
    }
    return true
  }

  internal fun startAutomaticScroll(
    target: AccessibilityNodeInfoCompat, toStart: Boolean, eventId: EventId?,
  ) {
    cancel()
    list = target
    this.toStart = toStart
    this.eventId = eventId
    automatic = true
    isActive = true
    lastScrollProgress = SystemClock.uptimeMillis()
    handler.postDelayed(step, AUTOMATIC_SCROLL_INTERVAL_MS)
  }

  fun onAccessibilityEvent(event: AccessibilityEvent) {
    if (!isActive) return
    if (event.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
      if (!SyntheticTouches.isDispatching()) {
        cancel()
      }
    } else if (automatic && syntheticSwipeUsed &&
      event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
      event.windowId == list?.windowId) {
      lastScrollProgress = SystemClock.uptimeMillis()
    } else if (isRelevantScrollProgressEvent(event) &&
      event.windowId == list?.windowId) {
      if (automatic) {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
          lastScrollProgress = SystemClock.uptimeMillis()
        }
      } else if (waitingForScrollEvent) {
        val hasScrollY = event.maxScrollY > 0 || event.scrollY > 0
        val hasScrollX = event.maxScrollX > 0 || event.scrollX > 0
        if (hasScrollY) {
          if (lastStepScrollY >= 0 && event.scrollY != lastStepScrollY) {
            didScrollProgress = true
          } else if (lastStepScrollY < 0 &&
            !(toStart && event.scrollY == 0) &&
            !(!toStart && event.maxScrollY > 0 && event.scrollY >= event.maxScrollY)) {
            didScrollProgress = true
          }
          lastEventScrollY = event.scrollY
          if (event.maxScrollY > 0) lastEventMaxScrollY = event.maxScrollY
        }
        if (hasScrollX) {
          if (lastStepScrollX >= 0 && event.scrollX != lastStepScrollX) {
            didScrollProgress = true
          } else if (lastStepScrollX < 0 &&
            !(toStart && event.scrollX == 0) &&
            !(!toStart && event.maxScrollX > 0 && event.scrollX >= event.maxScrollX)) {
            didScrollProgress = true
          }
          lastEventScrollX = event.scrollX
          if (event.maxScrollX > 0) lastEventMaxScrollX = event.maxScrollX
        }
        if (!hasScrollY && !hasScrollX && event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
          didScrollProgress = true
        }
        waitingForScrollEvent = false
        scrollEventSeen = true
        handler.removeCallbacks(step)
        if (jumpedToEdge) {
          handler.postDelayed(step, JUMP_SETTLE_MS)
        } else {
          handler.post(step)
        }
      }
    }
  }

  fun closeDirectionDialog() {
    directionDialog?.dismiss()
    directionDialog = null
  }

  /** Stops scrolling and focusing, such as when the user touches the screen or presses a key. */
  fun cancel() {
    handler.removeCallbacksAndMessages(null)
    if (syntheticSwipeUsed) {
      PdfViewSwipe.cancel()
    }
    list = null
    initialFocus = null
    didScrollProgress = false
    automatic = false
    syntheticSwipeUsed = false
    waitingForScrollEvent = false
    scrollEventSeen = false
    jumpedToEdge = false
    lastEdgeChild = null
    lastEdgeBounds = null
    lastEventScrollY = -1
    lastEventMaxScrollY = -1
    lastEventScrollX = -1
    lastEventMaxScrollX = -1
    lastStepScrollY = -1
    lastStepScrollX = -1
    consecutiveStalledSteps = 0
    isActive = false
  }

  private fun scrollOnce() {
    val current = list ?: return
    if (automatic) {
      automaticScrollOnce(current)
      return
    }
    val action = scrollAction()
    val refreshed = current.refresh()
    if (jumpedToEdge) {
      jumpedToEdge = false
      if (!refreshed
        || !AccessibilityNodeInfoUtils.supportsAction(current, action)
        || hasReachedCollectionEdge(current)
        || hasReachedScrollEdge()
      ) {
        finishAndFocus(current, immediate = true)
        return
      }
    }
    val isWeb = isWebContainer(current)
    val currentEdgeChild = if (refreshed) edgeChild(current) else null
    val currentEdgeBounds = currentEdgeChild?.let { Rect().also(it::getBoundsInScreen) }
    val scrollOffsetChanged =
      (lastEventScrollY >= 0 && lastStepScrollY >= 0 && lastEventScrollY != lastStepScrollY) ||
        (lastEventScrollX >= 0 && lastStepScrollX >= 0 && lastEventScrollX != lastStepScrollX)
    val edgeMoved =
      lastEdgeBounds != null && currentEdgeBounds != null && lastEdgeBounds != currentEdgeBounds
    if (scrollOffsetChanged || edgeMoved) {
      didScrollProgress = true
    }
    if (scrolls > 0 && hasReachedScrollEdge()) {
      finishAndFocus(current, immediate = true)
      return
    }
    if (scrolls > 0 && !scrollOffsetChanged && !edgeMoved) {
      val sameEdgeChild =
        lastEdgeChild != null && currentEdgeChild != null && lastEdgeChild == currentEdgeChild
      if (!isWeb && sameEdgeChild) {
        finishAndFocus(current, immediate = true)
        return
      }
      if (isWeb && (!scrollEventSeen || (lastEventScrollY >= 0 && lastEventScrollY == lastStepScrollY))) {
        consecutiveStalledSteps++
        if (consecutiveStalledSteps >= 2) {
          finishAndFocus(current, immediate = true)
          return
        }
      } else {
        consecutiveStalledSteps = 0
      }
    } else {
      consecutiveStalledSteps = 0
    }
    val canScroll = scrolls < MAX_SCROLLS && refreshed && AccessibilityNodeInfoUtils.supportsAction(current, action)
    var scrolled = false
    if (scrolls == 0 && refreshed && (canScroll || (isWeb && current.isScrollable))) {
      lastEdgeChild = currentEdgeChild
      lastEdgeBounds = currentEdgeBounds
      lastStepScrollY = lastEventScrollY
      lastStepScrollX = lastEventScrollX
      scrolled = tryJumpToEdge(current)
      if (scrolled) {
        jumpedToEdge = true
      }
    }
    if (canScroll && !scrolled) {
      lastEdgeChild = currentEdgeChild
      lastEdgeBounds = currentEdgeBounds
      lastStepScrollY = lastEventScrollY
      lastStepScrollX = lastEventScrollX
      scrolled = current.performAction(action)
    }
    if (scrolled) {
      scrolls++
      waitingForScrollEvent = true
      scrollEventSeen = false
      handler.postDelayed(step, SCROLL_INTERVAL_MS)
      return
    }
    finishAndFocus(current, immediate = scrolls == 0 || scrollEventSeen)
  }

  private fun automaticScrollOnce(current: AccessibilityNodeInfoCompat) {
    if (SystemClock.uptimeMillis() - lastScrollProgress >= AUTOMATIC_SCROLL_TIMEOUT_MS ||
      service.getSystemService(PowerManager::class.java)?.isInteractive == false) {
      cancel()
      return
    }
    val root = service.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap)
    if (root == null || root.windowId != current.windowId) {
      cancel()
      return
    }
    val target = if (current.refresh() && current.isVisibleToUser) current
      else automaticTarget(root, null)
    var performedAction = false
    if (target != null) {
      list = target
      automaticAction(target)?.let { action ->
        val args = Bundle()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
          (action == AccessibilityActionCompat.ACTION_SCROLL_UP.id ||
            action == AccessibilityActionCompat.ACTION_SCROLL_DOWN.id)) {
          args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_SCROLL_AMOUNT_FLOAT, AUTOMATIC_SCROLL_AMOUNT)
        }
        performedAction = pipeline.returnFeedback(
          eventId,
          Feedback.scrollToPosition(
            target, ScrollActionRecord.ACTION_AUTO_SCROLL, action, args,
            SCROLL_SOURCE, ScrollTimeout.SCROLL_TIMEOUT_SHORT, 0,
          ),
        )
      }
    }
    var nextDelayMs = AUTOMATIC_SCROLL_INTERVAL_MS
    if (!performedAction && trySyntheticAutomaticScroll(root)) {
      syntheticSwipeUsed = true
      nextDelayMs = AUTOMATIC_SYNTHETIC_SCROLL_INTERVAL_MS
    }
    handler.postDelayed(step, nextDelayMs)
  }

  private fun trySyntheticAutomaticScroll(root: AccessibilityNodeInfoCompat): Boolean {
    if (!SyntheticTouches.isAvailable()) return false
    val window = AccessibilityNodeInfoUtils.getWindow(root.unwrap())
    if (window != null && window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return false
    val metrics = service.resources.displayMetrics
    val screen = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    val bounds = Rect().also { root.getBoundsInScreen(it) }
    val targetBounds = if (bounds.isEmpty) screen else bounds
    val direction = if (toStart) PdfViewSwipe.DOWN else PdfViewSwipe.UP
    val line = PdfViewSwipe.swipeLine(targetBounds, screen, direction) ?: return false
    return PdfViewSwipe.send(service, line)
  }

  private fun automaticTarget(
    root: AccessibilityNodeInfoCompat, focus: AccessibilityNodeInfoCompat?,
  ): AccessibilityNodeInfoCompat? {
    val vertical = filter { node ->
      node != null && node.isVisibleToUser &&
        (VerticalNavigation.scrollsVertically(node) ||
          node.actionList.contains(AccessibilityActionCompat.ACTION_PAGE_UP) ||
          node.actionList.contains(AccessibilityActionCompat.ACTION_PAGE_DOWN))
    }
    val sameWindowFocus = focus?.takeIf { it.windowId == root.windowId }
    return AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(sameWindowFocus, vertical)
      ?: AccessibilityNodeInfoUtils.searchFromBfs(root, vertical)
  }

  private fun automaticAction(node: AccessibilityNodeInfoCompat): Int? {
    val actions = node.actionList
    val directional = if (toStart) AccessibilityActionCompat.ACTION_SCROLL_UP
      else AccessibilityActionCompat.ACTION_SCROLL_DOWN
    val page = if (toStart) AccessibilityActionCompat.ACTION_PAGE_UP
      else AccessibilityActionCompat.ACTION_PAGE_DOWN
    if (directional in actions) return directional.id
    if (page in actions) return page.id
    if (AccessibilityActionCompat.ACTION_SCROLL_LEFT in actions ||
      AccessibilityActionCompat.ACTION_SCROLL_RIGHT in actions ||
      AccessibilityActionCompat.ACTION_PAGE_LEFT in actions ||
      AccessibilityActionCompat.ACTION_PAGE_RIGHT in actions) return null
    return scrollAction().takeIf { AccessibilityNodeInfoUtils.supportsAction(node, it) }
  }

  private fun finishAndFocus(current: AccessibilityNodeInfoCompat, immediate: Boolean) {
    val initial = initialFocus
    val progressed = didScrollProgress
    list = null
    initialFocus = null
    didScrollProgress = false
    waitingForScrollEvent = false
    jumpedToEdge = false
    lastEdgeChild = null
    lastEdgeBounds = null
    lastEventScrollY = -1
    lastEventMaxScrollY = -1
    lastEventScrollX = -1
    lastEventMaxScrollX = -1
    lastStepScrollY = -1
    lastStepScrollX = -1
    consecutiveStalledSteps = 0
    if (immediate) {
      isActive = false
      focusEdgeOf(current, initial, progressed)
      return
    }
    handler.postDelayed(
      {
        isActive = false
        focusEdgeOf(current, initial, progressed)
      },
      SCROLL_SETTLE_MS,
    )
  }

  private fun isRelevantScrollProgressEvent(event: AccessibilityEvent): Boolean {
    if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
      return true
    }
    if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
      && (event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE) != 0
    ) {
      return event.fromIndex >= 0 || event.maxScrollX > 0 || event.maxScrollY > 0
    }
    return false
  }

  private fun edgeChild(current: AccessibilityNodeInfoCompat): AccessibilityNodeInfoCompat? {
    val count = current.childCount
    if (count <= 0) return null
    return if (toStart) current.getChild(0) else current.getChild(count - 1)
  }

  private fun hasReachedCollectionEdge(current: AccessibilityNodeInfoCompat): Boolean {
    val edge = edgeChild(current) ?: return false
    val item = edge.collectionItemInfo ?: return false
    if (toStart) {
      return item.rowIndex == 0 && (item.columnIndex <= 0)
    }
    val collection = current.collectionInfo ?: return false
    val rows = collection.rowCount
    return rows > 0 && item.rowIndex >= rows - 1
  }

  private fun hasReachedScrollEdge(): Boolean {
    if (lastEventMaxScrollY > 0) {
      if (toStart && lastEventScrollY == 0) return true
      if (!toStart && lastEventScrollY >= lastEventMaxScrollY) return true
    } else if (lastEventMaxScrollX > 0) {
      if (toStart && lastEventScrollX == 0) return true
      if (!toStart && lastEventScrollX >= lastEventMaxScrollX) return true
    }
    return false
  }

  private fun isWebContainer(node: AccessibilityNodeInfoCompat): Boolean =
    WebInterfaceUtils.supportsWebActions(node) || Role.getRole(node) == Role.ROLE_WEB_VIEW

  private fun deepestEdgeDescendant(root: AccessibilityNodeInfoCompat): AccessibilityNodeInfoCompat? {
    var current = edgeChild(root) ?: return null
    var depth = 0
    while (depth < 8 && current.childCount > 0) {
      val next = edgeChild(current) ?: break
      current = next
      depth++
    }
    return current
  }

  private fun tryJumpToEdge(current: AccessibilityNodeInfoCompat): Boolean {
    if (AccessibilityNodeInfoUtils.supportsAction(
        current, AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.id)) {
      val targetRow: Int
      val targetCol: Int
      if (toStart) {
        targetRow = 0
        targetCol = 0
      } else {
        val collection = current.collectionInfo
        val rows = collection?.rowCount ?: 0
        val cols = collection?.columnCount ?: 0
        if (rows <= 0 && cols <= 0) {
          targetRow = -1
          targetCol = -1
        } else {
          targetRow = if (rows > 0) rows - 1 else 0
          targetCol = if (cols > 0) cols - 1 else 0
        }
      }
      if (targetRow >= 0 && targetCol >= 0) {
        val args = Bundle().apply {
          putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, targetRow)
          putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, targetCol)
        }
        if (current.performAction(AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.id, args)) {
          return true
        }
      }
    }
    if (isWebContainer(current)) {
      val edge = deepestEdgeDescendant(current) ?: edgeChild(current)
      if (edge != null &&
        !edge.isVisibleToUser &&
        AccessibilityNodeInfoUtils.supportsAction(
          edge, AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.id)) {
        return edge.performAction(AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.id)
      }
    }
    return false
  }

  private fun scrollAction(): Int =
    if (toStart) AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD
    else AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD

  /**
   * The list that accessibility focus is in, which may already be at the edge, or else its
   * scrollable ancestor, or else the first list in the window that can scroll that way. The list
   * nearest focus comes first, so that in a list within a page that scrolls, the list's edge is
   * found rather than the page's. Sliders adjust with scroll actions, so they are left out.
   */
  private fun findList(focus: AccessibilityNodeInfoCompat?): AccessibilityNodeInfoCompat? {
    AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(focus, filter { isList(it) || isCollection(it) })
      ?.let {
        return it
      }
    val root =
      focus?.let { AccessibilityNodeInfoUtils.getRoot(it) }
        ?: service.rootInActiveWindow?.let { AccessibilityNodeInfoCompat.wrap(it) }
        ?: return null
    return findScrollableInTree(root, focus)
  }

  private fun isList(node: AccessibilityNodeInfoCompat?): Boolean =
    node != null && node.isVisibleToUser && isScrollable(node)

  private fun isScrollable(node: AccessibilityNodeInfoCompat): Boolean =
    Role.getRole(node) != Role.ROLE_SEEK_CONTROL && AccessibilityNodeInfoUtils.isScrollable(node)

  /** A list or grid that doesn't scroll, which apps mark with collection information. */
  private fun isCollection(node: AccessibilityNodeInfoCompat?): Boolean {
    if (node == null || !node.isVisibleToUser) return false
    val role = Role.getRole(node)
    return role == Role.ROLE_LIST || role == Role.ROLE_GRID || node.collectionInfo != null
  }

  private fun filter(accept: (AccessibilityNodeInfoCompat?) -> Boolean) =
    object : Filter<AccessibilityNodeInfoCompat>() {
      override fun accept(node: AccessibilityNodeInfoCompat?): Boolean = accept(node)
    }

  private fun findScrollableInTree(
    root: AccessibilityNodeInfoCompat,
    focus: AccessibilityNodeInfoCompat?,
  ): AccessibilityNodeInfoCompat? {
    val focusBounds = focus?.let { Rect().also(it::getBoundsInScreen) }?.takeUnless { it.isEmpty }
    val queue = ArrayDeque<AccessibilityNodeInfoCompat>()
    val visited = HashSet<AccessibilityNodeInfoCompat>()
    queue.addLast(root)
    visited.add(root)
    var fallback: AccessibilityNodeInfoCompat? = null
    var visits = 0
    val action = scrollAction()
    while (queue.isNotEmpty() && visits < MAX_BFS_VISITS) {
      val node = queue.removeFirst()
      visits++
      val nodeBounds = if (focusBounds != null) Rect().also(node::getBoundsInScreen) else null
      if (focusBounds != null && nodeBounds != null && !nodeBounds.isEmpty) {
        if (toStart && nodeBounds.top >= focusBounds.bottom) continue
        if (!toStart && nodeBounds.bottom <= focusBounds.top) continue
      }
      if (isList(node)) {
        val inDirection =
          focusBounds == null || nodeBounds == null || nodeBounds.isEmpty ||
            if (toStart) {
              nodeBounds.top < focusBounds.top && nodeBounds.centerY() < focusBounds.centerY()
            } else {
              nodeBounds.bottom > focusBounds.bottom && nodeBounds.centerY() > focusBounds.centerY()
            }
        if (inDirection) {
          if (AccessibilityNodeInfoUtils.supportsAction(node, action)) {
            return node
          }
          if (fallback == null && node.childCount > 0) {
            fallback = node
          }
        }
        continue
      }
      val count = node.childCount
      for (i in 0 until count) {
        val child = node.getChild(i) ?: continue
        if (visited.add(child)) {
          queue.addLast(child)
        }
      }
    }
    return fallback
  }

  private fun findWebEdgeFocusableDescendant(
    root: AccessibilityNodeInfoCompat,
    requireVisible: Boolean,
  ): AccessibilityNodeInfoCompat? {
    val visited = HashSet<AccessibilityNodeInfoCompat>()
    var visits = 0

    fun isCandidate(node: AccessibilityNodeInfoCompat): Boolean {
      if (node == root || node.isScrollable) return false
      if (requireVisible) {
        return node.isVisibleToUser && AccessibilityNodeInfoUtils.shouldFocusNode(node)
      }
      return !node.text.isNullOrBlank()
        || !node.contentDescription.isNullOrBlank()
        || node.isClickable
        || node.isFocusable
    }

    fun dfs(node: AccessibilityNodeInfoCompat, depth: Int): AccessibilityNodeInfoCompat? {
      if (depth > MAX_WEB_EDGE_DEPTH || visits >= MAX_WEB_EDGE_VISITS || !visited.add(node)) {
        return null
      }
      visits++
      val count = node.childCount
      if (toStart) {
        if (isCandidate(node)) return node
        for (i in 0 until count) {
          val child = node.getChild(i) ?: continue
          dfs(child, depth + 1)?.let { return it }
        }
      } else {
        for (i in count - 1 downTo 0) {
          val child = node.getChild(i) ?: continue
          dfs(child, depth + 1)?.let { return it }
        }
        if (isCandidate(node)) return node
      }
      return null
    }

    return dfs(root, 0)
  }

  private fun focusEdgeOf(
    list: AccessibilityNodeInfoCompat,
    initial: AccessibilityNodeInfoCompat?,
    progressed: Boolean,
  ) {
    val direction =
      if (toStart) TraversalStrategy.SEARCH_FOCUS_FORWARD
      else TraversalStrategy.SEARCH_FOCUS_BACKWARD
    val target =
      if (list.refresh()) {
        val webTarget = if (isWebContainer(list)) {
          findWebEdgeFocusableDescendant(list, requireVisible = true)
            ?: findWebEdgeFocusableDescendant(list, requireVisible = false)?.also { offscreen ->
              if (AccessibilityNodeInfoUtils.supportsAction(
                  offscreen, AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.id)) {
                offscreen.performAction(AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.id)
                offscreen.refresh()
              }
            }
        } else {
          null
        }
        if (webTarget != null) {
          webTarget
        } else {
          val strategy = TraversalStrategyUtils.getTraversalStrategy(list, focusFinder, direction)
          val baseFilter = NavigationTarget.createNodeFilter(
            NavigationTarget.TARGET_DEFAULT,
            strategy.speakingNodesCache,
          )
          val childOnlyFilter = filter { candidate ->
            candidate != null && candidate != list && baseFilter.accept(candidate)
          }
          TraversalStrategyUtils.findFirstFocusInNodeTree(strategy, list, direction, childOnlyFilter)
            ?: TraversalStrategyUtils.findFirstFocusInNodeTree(strategy, list, direction, baseFilter)
        }
      } else {
        null
      }
    if (target == null || (!progressed && initial != null && target == initial)) {
      focusOnScreen()
      return
    }
    pipeline.returnFeedback(
      eventId,
      Feedback.focus(
        target,
        FocusActionInfo.builder().setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION).build(),
      ),
    )
  }

  private fun focusOnScreen(): Boolean =
    pipeline.returnFeedback(
      eventId,
      if (toStart) Feedback.focusTop(INPUT_MODE_TOUCH) else Feedback.focusBottom(INPUT_MODE_TOUCH),
    )

  companion object {
    private const val SCROLL_SOURCE = "LIST_EDGE"
    private const val AUTOMATIC_SCROLL_INTERVAL_MS = 250L
    private const val AUTOMATIC_SYNTHETIC_SCROLL_INTERVAL_MS = 900L
    private const val AUTOMATIC_SCROLL_TIMEOUT_MS = 1500L
    private const val AUTOMATIC_SCROLL_AMOUNT = 0.65f

    /** The time an app takes to move its list a page, before the next scroll. */
    private const val SCROLL_INTERVAL_MS = 110L
    private const val JUMP_SETTLE_MS = 60L
    private const val MAX_BFS_VISITS = 250
    private const val MAX_WEB_EDGE_DEPTH = 24
    private const val MAX_WEB_EDGE_VISITS = 400
    private const val SCROLL_SETTLE_MS = 20L

    /** Lists longer than this many pages are left part way. */
    private const val MAX_SCROLLS = 250

    /**
     * Whether a list is scrolling to its start or end. Scroll events of a page can come after the
     * next page's scroll has started, which makes them look like the user's own scrolling, so
     * focus mustn't follow them meanwhile.
     */
    @JvmStatic
    @Volatile
    var isActive = false
      private set
  }
}
