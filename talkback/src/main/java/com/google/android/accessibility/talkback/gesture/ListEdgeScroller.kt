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
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation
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
 * Jumps or scrolls to the start or end of the focused WebView or list, then focuses the first or
 * last item.
 *
 * Strategy:
 * - **WebView**: Walks straight to the first/last focusable descendant (ignoring visibility) and
 *   asks Chromium/WebView to bring it on screen and focus it in a single step — no slow page-by-page
 *   scroll loop. Falls back to scrolling only if the DOM is virtualized and still scrollable, and
 *   escapes to the outer WebView/screen when already at the edge.
 * - **Native list / ScrollView**: Only checks ancestors of current focus (no full-window BFS that
 *   stalls the main thread or yanks focus from headers/footers). Uses `ACTION_SCROLL_TO_POSITION`
 *   when available, otherwise scrolls event-driven until the edge is reached.
 * - **Outside any list/WebView**: Immediately focuses the top or bottom of the screen.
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
  private var scrollOffsetChanged = false
  private var waitingForScrollEvent = false
  private var jumpedToPosition = false
  private var lastEdgeChild: AccessibilityNodeInfoCompat? = null
  private var lastEdgeBounds: Rect? = null
  private var lastEventScrollY = -1
  private var lastEventMaxScrollY = -1
  private var lastEventScrollX = -1
  private var lastEventMaxScrollX = -1
  private var lastScrollProgress = 0L
  private var syntheticSwipeUsed = false
  private var directionDialog: AlertDialog? = null

  private val step = Runnable { scrollOnce() }

  /** Starts jumping or scrolling to the start or end. Returns false if there is nothing to focus. */
  fun scroll(toStart: Boolean, eventId: EventId?): Boolean {
    cancel()
    this.toStart = toStart
    this.eventId = eventId
    val focus = focusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false)
    initialFocus = focus

    val context = resolveTargetContext(focus)
    if (context.webViewRoot != null) {
      return handleWebEdge(context.scrollableAncestor, context.webViewRoot, focus)
    }

    val targetList = context.scrollableAncestor ?: context.collectionAncestor ?: return focusOnScreen()
    if (!isScrollable(targetList)) {
      val initial = initialFocus
      initialFocus = null
      focusEdgeOf(targetList, initial, progressed = false)
      return true
    }

    startNativeListScroll(targetList)
    return true
  }

  fun chooseAutomaticDirection(eventId: EventId?): Boolean {
    if (directionDialog != null) return true
    cancel()
    val root = service.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap) ?: return false
    val focus = focusMonitor.getAccessibilityFocus(false)
    val choices = arrayOf(
      service.getText(R.string.shortcut_scroll_to_top),
      service.getText(R.string.shortcut_scroll_to_bottom),
    )
    val dialog = AlertDialog.Builder(service)
      .setTitle(R.string.auto_scroll_direction)
      .setItems(choices) { _, which ->
        val target = automaticTarget(root, focus)
        if (target != null) startAutomaticScroll(target, which == 0, eventId)
        else if (SyntheticTouches.isAvailable() && !hasBlockedPager(root)) {
          startAutomaticScroll(root, which == 0, eventId)
        } else pipeline.returnFeedback(eventId, Feedback.sound(R.raw.navigation_boundary))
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
      return
    }
    if (event.windowId != list?.windowId) return

    if (automatic) {
      if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
        (syntheticSwipeUsed && event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
      ) {
        lastScrollProgress = SystemClock.uptimeMillis()
      }
      return
    }

    if (!waitingForScrollEvent || !isRelevantScrollProgressEvent(event)) return

    if (event.maxScrollY > 0 || event.scrollY > 0) {
      if (lastEventScrollY < 0 || event.scrollY != lastEventScrollY) {
        didScrollProgress = true
        scrollOffsetChanged = true
      }
      lastEventScrollY = event.scrollY
      if (event.maxScrollY > 0) lastEventMaxScrollY = event.maxScrollY
    }
    if (event.maxScrollX > 0 || event.scrollX > 0) {
      if (lastEventScrollX < 0 || event.scrollX != lastEventScrollX) {
        didScrollProgress = true
        scrollOffsetChanged = true
      }
      lastEventScrollX = event.scrollX
      if (event.maxScrollX > 0) lastEventMaxScrollX = event.maxScrollX
    }
    if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
      didScrollProgress = true
    }

    waitingForScrollEvent = false
    handler.removeCallbacks(step)
    if (jumpedToPosition) {
      handler.postDelayed(step, POSITION_SETTLE_MS)
    } else {
      handler.post(step)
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
    scrollOffsetChanged = false
    automatic = false
    syntheticSwipeUsed = false
    waitingForScrollEvent = false
    jumpedToPosition = false
    lastEdgeChild = null
    lastEdgeBounds = null
    lastEventScrollY = -1
    lastEventMaxScrollY = -1
    lastEventScrollX = -1
    lastEventMaxScrollX = -1
    isActive = false
  }

  /**
   * Direct single-step WebView edge jump:
   * locate the first/last focusable descendant (including offscreen nodes) and focus it directly
   * so Chromium scrolls straight to the edge in one IPC.
   */
  private fun handleWebEdge(
    scrollableAncestor: AccessibilityNodeInfoCompat?,
    webViewRoot: AccessibilityNodeInfoCompat,
    focus: AccessibilityNodeInfoCompat?,
  ): Boolean {
    if (scrollableAncestor != null && scrollableAncestor != webViewRoot) {
      val innerTarget = findWebEdgeTarget(scrollableAncestor)
      if (innerTarget != null && innerTarget != focus) {
        return focusWebTarget(innerTarget)
      }
      // Virtualized web list: edge child is already focused (or empty), yet container still scrolls.
      if (AccessibilityNodeInfoUtils.supportsAction(scrollableAncestor, scrollAction())) {
        startNativeListScroll(scrollableAncestor)
        return true
      }
    }

    val outerTarget = findWebEdgeTarget(webViewRoot)
    if (outerTarget != null && outerTarget != focus) {
      return focusWebTarget(outerTarget)
    }
    if (scrollableAncestor == webViewRoot &&
      AccessibilityNodeInfoUtils.supportsAction(webViewRoot, scrollAction())
    ) {
      startNativeListScroll(webViewRoot)
      return true
    }

    initialFocus = null
    return focusOnScreen()
  }

  private fun focusWebTarget(target: AccessibilityNodeInfoCompat): Boolean {
    initialFocus = null
    if (!target.isVisibleToUser &&
      AccessibilityNodeInfoUtils.supportsAction(target, AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.id)
    ) {
      target.performAction(AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.id)
      target.refresh()
    }
    return pipeline.returnFeedback(
      eventId,
      Feedback.focus(
        target,
        FocusActionInfo.builder().setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION).build(),
      ),
    )
  }

  private fun startNativeListScroll(targetList: AccessibilityNodeInfoCompat) {
    list = targetList
    isActive = true
    scrolls = 0
    scrollOnce()
  }

  private fun scrollOnce() {
    val current = list ?: return
    if (automatic) {
      automaticScrollOnce(current)
      return
    }
    val action = scrollAction()
    val refreshed = current.refresh()

    if (jumpedToPosition) {
      jumpedToPosition = false
      if (!refreshed ||
        !AccessibilityNodeInfoUtils.supportsAction(current, action) ||
        hasReachedCollectionEdge(current) ||
        hasReachedScrollEdge()
      ) {
        finishAndFocus(current)
        return
      }
    }

    if (!refreshed) {
      finishAndFocus(current)
      return
    }

    if (scrolls > 0) {
      if (hasReachedCollectionEdge(current) || hasReachedScrollEdge()) {
        finishAndFocus(current)
        return
      }
      val currentEdgeChild = edgeChild(current)
      val currentEdgeBounds = currentEdgeChild?.let { Rect().also(it::getBoundsInScreen) }
      if (lastEdgeChild != null && currentEdgeChild == lastEdgeChild) {
        val boundsUnchanged = lastEdgeBounds != null && currentEdgeBounds == lastEdgeBounds
        val screenQuarter = service.resources.displayMetrics.heightPixels / 4
        val isShortItem = currentEdgeBounds != null && currentEdgeBounds.height() < screenQuarter
        if (boundsUnchanged && !scrollOffsetChanged && (isShortItem || !isWebContainer(current))) {
          finishAndFocus(current)
          return
        }
      }
      if (lastEdgeBounds != null && currentEdgeBounds != null && lastEdgeBounds != currentEdgeBounds) {
        didScrollProgress = true
      }
    }

    scrollOffsetChanged = false
    if (scrolls == 0 && tryJumpToPosition(current)) {
      jumpedToPosition = true
      scrolls++
      waitingForScrollEvent = true
      handler.postDelayed(step, SCROLL_INTERVAL_MS)
      return
    }

    if (scrolls < MAX_SCROLLS && AccessibilityNodeInfoUtils.supportsAction(current, action)) {
      val edge = edgeChild(current)
      lastEdgeChild = edge
      lastEdgeBounds = edge?.let { Rect().also(it::getBoundsInScreen) }
      if (current.performAction(action)) {
        scrolls++
        waitingForScrollEvent = true
        handler.postDelayed(step, SCROLL_INTERVAL_MS)
        return
      }
    }

    finishAndFocus(current)
  }

  private fun automaticScrollOnce(current: AccessibilityNodeInfoCompat) {
    if (SystemClock.uptimeMillis() - lastScrollProgress >= AUTOMATIC_SCROLL_TIMEOUT_MS ||
      service.getSystemService(PowerManager::class.java)?.isInteractive == false
    ) {
      cancel()
      return
    }
    val root = service.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap)
    if (root == null || root.windowId != current.windowId) {
      cancel()
      return
    }
    val target = if (current.refresh() && current.isVisibleToUser &&
      !FocusProcessorForLogicalNavigation.blocksAutomaticPageTurn(service, current)) current
    else automaticTarget(root, null)
    var performedAction = false
    if (target != null) {
      list = target
      automaticAction(target)?.let { action ->
        val args = Bundle()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
          (action == AccessibilityActionCompat.ACTION_SCROLL_UP.id ||
            action == AccessibilityActionCompat.ACTION_SCROLL_DOWN.id)
        ) {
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
    if (!performedAction) {
      if (trySyntheticAutomaticScroll(root)) {
        syntheticSwipeUsed = true
        nextDelayMs = AUTOMATIC_SYNTHETIC_SCROLL_INTERVAL_MS
      } else {
        val currentEventId = eventId
        cancel()
        pipeline.returnFeedback(currentEventId, Feedback.sound(R.raw.navigation_boundary))
        return
      }
    }
    handler.postDelayed(step, nextDelayMs)
  }

  private fun trySyntheticAutomaticScroll(root: AccessibilityNodeInfoCompat): Boolean {
    if (!SyntheticTouches.isAvailable() || hasBlockedPager(root)) return false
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

  private fun hasBlockedPager(root: AccessibilityNodeInfoCompat): Boolean {
    if (AccessibilityNodeInfoUtils.isAutoSwitchPageEnabled()) return false
    val focus = focusMonitor.getAccessibilityFocus(false)?.takeIf { it.windowId == root.windowId }
    val container = AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(focus ?: root, filter {
      it != null && it.isVisibleToUser && it.isScrollable &&
        (VerticalNavigation.scrollsVertically(it) ||
          FocusProcessorForLogicalNavigation.blocksAutomaticPageTurn(service, it))
    })
    return container != null && FocusProcessorForLogicalNavigation.blocksAutomaticPageTurn(service, container)
  }

  private fun automaticTarget(
    root: AccessibilityNodeInfoCompat, focus: AccessibilityNodeInfoCompat?,
  ): AccessibilityNodeInfoCompat? {
    val vertical = filter { node ->
      node != null && node.isVisibleToUser &&
        (VerticalNavigation.scrollsVertically(node) ||
          node.actionList.contains(AccessibilityActionCompat.ACTION_PAGE_UP) ||
          node.actionList.contains(AccessibilityActionCompat.ACTION_PAGE_DOWN)) &&
        !FocusProcessorForLogicalNavigation.blocksAutomaticPageTurn(service, node)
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
      AccessibilityActionCompat.ACTION_PAGE_RIGHT in actions
    ) return null
    return scrollAction().takeIf { AccessibilityNodeInfoUtils.supportsAction(node, it) }
  }

  private fun finishAndFocus(current: AccessibilityNodeInfoCompat) {
    val initial = initialFocus
    val progressed = didScrollProgress
    list = null
    initialFocus = null
    didScrollProgress = false
    scrollOffsetChanged = false
    waitingForScrollEvent = false
    jumpedToPosition = false
    lastEdgeChild = null
    lastEdgeBounds = null
    lastEventScrollY = -1
    lastEventMaxScrollY = -1
    lastEventScrollX = -1
    lastEventMaxScrollX = -1
    isActive = false
    focusEdgeOf(current, initial, progressed)
  }

  private fun isRelevantScrollProgressEvent(event: AccessibilityEvent): Boolean {
    if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
      return true
    }
    if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
      (event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE) != 0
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
      return item.rowIndex == 0 && item.columnIndex <= 0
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

  private fun tryJumpToPosition(current: AccessibilityNodeInfoCompat): Boolean {
    if (!AccessibilityNodeInfoUtils.supportsAction(
        current, AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.id
      )
    ) {
      return false
    }
    val targetRow: Int
    val targetCol: Int
    if (toStart) {
      targetRow = 0
      targetCol = 0
    } else {
      val collection = current.collectionInfo
      val rows = collection?.rowCount ?: 0
      val cols = collection?.columnCount ?: 0
      if (rows <= 0 && cols <= 0) return false
      targetRow = if (rows > 0) rows - 1 else 0
      targetCol = if (cols > 0) cols - 1 else 0
    }
    val args = Bundle().apply {
      putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, targetRow)
      putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, targetCol)
    }
    return current.performAction(AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.id, args)
  }

  private fun scrollAction(): Int =
    if (toStart) AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD
    else AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD

  private data class TargetContext(
    val scrollableAncestor: AccessibilityNodeInfoCompat?,
    val collectionAncestor: AccessibilityNodeInfoCompat?,
    val webViewRoot: AccessibilityNodeInfoCompat?,
  )

  /**
   * Walks strictly upward from [focus] (never full-tree BFS) to locate the nearest scrollable list,
   * collection, and enclosing WebView root. When [focus] is null, checks only the window root.
   */
  private fun resolveTargetContext(focus: AccessibilityNodeInfoCompat?): TargetContext {
    var scrollable: AccessibilityNodeInfoCompat? = null
    var collection: AccessibilityNodeInfoCompat? = null
    var webRoot: AccessibilityNodeInfoCompat? = null

    var cursor: AccessibilityNodeInfoCompat? =
      focus ?: service.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap)
    var depth = 0
    while (cursor != null && depth < MAX_ANCESTOR_DEPTH) {
      if (scrollable == null && isList(cursor)) {
        scrollable = cursor
      }
      if (collection == null && isCollection(cursor)) {
        collection = cursor
      }
      if (isWebContainer(cursor)) {
        webRoot = cursor
      }
      cursor = cursor.parent
      depth++
    }
    return TargetContext(scrollable, collection, webRoot)
  }

  private fun isWebContainer(node: AccessibilityNodeInfoCompat): Boolean =
    Role.getRole(node) == Role.ROLE_WEB_VIEW || WebInterfaceUtils.supportsWebActions(node)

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

  /**
   * Finds the first (when [toStart]) or last (when not [toStart]) focusable descendant inside a
   * WebView container, ignoring [AccessibilityNodeInfoCompat.isVisibleToUser] so offscreen DOM
   * elements can be focused and scrolled into view by Chromium in one step.
   */
  private fun findWebEdgeTarget(root: AccessibilityNodeInfoCompat): AccessibilityNodeInfoCompat? {
    val visited = HashSet<AccessibilityNodeInfoCompat>()
    var visits = 0

    fun isLeafControl(node: AccessibilityNodeInfoCompat): Boolean {
      if (node.isClickable || node.isCheckable || node.isEditable) return true
      return when (Role.getRole(node)) {
        Role.ROLE_BUTTON,
        Role.ROLE_IMAGE_BUTTON,
        Role.ROLE_EDIT_TEXT,
        Role.ROLE_CHECK_BOX,
        Role.ROLE_SWITCH,
        Role.ROLE_RADIO_BUTTON,
        Role.ROLE_TOGGLE_BUTTON -> true
        else -> false
      }
    }

    fun isCandidate(node: AccessibilityNodeInfoCompat): Boolean {
      if (node == root || node.isScrollable) return false
      if (node.isVisibleToUser) {
        return AccessibilityNodeInfoUtils.shouldFocusNode(node)
      }
      return !node.text.isNullOrBlank() ||
        !node.contentDescription.isNullOrBlank() ||
        !node.hintText.isNullOrBlank() ||
        node.isClickable ||
        node.isCheckable ||
        node.isEditable ||
        (node.isFocusable && node.childCount == 0)
    }

    fun dfs(node: AccessibilityNodeInfoCompat, depth: Int): AccessibilityNodeInfoCompat? {
      if (depth > MAX_WEB_EDGE_DEPTH || visits >= MAX_WEB_EDGE_VISITS || !visited.add(node)) {
        return null
      }
      visits++
      val count = node.childCount
      if (count > 0 && node.className?.toString() == "android.widget.Image") {
        return null
      }
      if (toStart) {
        if (node != root && (count == 0 || isLeafControl(node)) && isCandidate(node)) {
          return node
        }
        for (i in 0 until count) {
          val child = node.getChild(i) ?: continue
          dfs(child, depth + 1)?.let { return it }
        }
        if (node != root && isCandidate(node)) return node
      } else {
        for (i in count - 1 downTo 0) {
          val child = node.getChild(i) ?: continue
          dfs(child, depth + 1)?.let { return it }
        }
        if (node != root && isCandidate(node)) return node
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
        if (isWebContainer(list)) {
          findWebEdgeTarget(list)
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
    if (!target.isVisibleToUser &&
      AccessibilityNodeInfoUtils.supportsAction(target, AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.id)
    ) {
      target.performAction(AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.id)
      target.refresh()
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

    /** Fallback interval when an app scrolls without sending TYPE_VIEW_SCROLLED promptly. */
    private const val SCROLL_INTERVAL_MS = 110L
    private const val POSITION_SETTLE_MS = 40L
    private const val MAX_ANCESTOR_DEPTH = 24
    private const val MAX_WEB_EDGE_DEPTH = 24
    private const val MAX_WEB_EDGE_VISITS = 200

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
