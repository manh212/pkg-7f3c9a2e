/* Copyright 2026 Meridian contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.talkback.focusmanagement.record

import android.view.View
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget
import com.google.android.accessibility.talkback.focusmanagement.action.NavigationAction
import com.google.android.accessibility.utils.traversal.TraversalStrategy
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SurvivingWebPivotTest {
  private class Node(id: String, document: Boolean = false) : AccessibilityNodeInfoCompat(
    AccessibilityNodeInfo.obtain(View(RuntimeEnvironment.getApplication()))) {
    var owner: Node? = null
    var items = listOf<Node>()
    override fun getChildCount(): Int = items.size
    override fun getChild(index: Int): AccessibilityNodeInfoCompat? = items.getOrNull(index)
    init {
      uniqueId = id
      packageName = "example.web"
      text = id
      addAction(ACTION_NEXT_HTML_ELEMENT)
      if (document) extras.putString("AccessibilityNodeInfo.chromeRole", "rootWebArea")
      shadowOf(unwrap()).setRefreshReturnValue(true)
      ReflectionHelpers.setField(unwrap(), "mSealed", true)
    }
    override fun getParent(): AccessibilityNodeInfoCompat? = owner
    override fun getParent(flags: Int): AccessibilityNodeInfoCompat? = owner
  }

  private fun record(leaf: Node) = FocusActionRecord(leaf,
    FocusActionInfo.builder().setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION).build(), 100,
    { it.run() }) { NodePathDescription.obtainWithoutSiblingContext(leaf) }

  @Test fun anExistingItemInTheSameDocumentCanAnchorNavigationWithoutFocus() {
    val root = Node("document", document = true)
    val leaf = Node("item").apply { owner = root }
    val record = record(leaf)
    val surviving = record.getSurvivingWebPivot(root)!!
    assertEquals("item", surviving.uniqueId)
    assertFalse(surviving.isAccessibilityFocused)
  }

  @Test fun anotherDocumentNeverRestoresTheOldItem() {
    val root = Node("old-document", document = true)
    val leaf = Node("item").apply { owner = root }
    assertNull(record(leaf).getSurvivingWebPivot(Node("new-document", document = true)))
  }

  @Test fun anItemInANestedDocumentCanUseThatDocumentAsItsInputRoot() {
    val outer = Node("outer", document = true)
    val inner = Node("inner", document = true).apply { owner = outer }
    val leaf = Node("item").apply { owner = inner }
    val record = record(leaf)
    assertEquals("item", record.getSurvivingWebPivot(inner)!!.uniqueId)
    assertEquals("item", record.getSurvivingWebPivot(outer)!!.uniqueId)
  }

  @Test fun aRemovedItemDoesNotBecomeAPivot() {
    val root = Node("document", document = true)
    val leaf = Node("item").apply { owner = root }
    val record = record(leaf)
    shadowOf(leaf.unwrap()).setRefreshReturnValue(false)
    assertNull(record.getSurvivingWebPivot(root))
  }

  @Test fun aRealEarlierItemIsDetectedAndRecoveryRespectsDocumentIdentity() {
    val root = Node("page", true)
    val first = Node("first").apply { owner = root }
    val middle = Node("middle").apply { owner = root }
    val last = Node("last").apply { owner = root }
    val saved = record(middle)
    root.items = listOf(first, middle, last)
    assertTrue(saved.isOppositeWebTarget(first, 1, true))
    assertFalse(saved.isOppositeWebTarget(last, 1, true))
    assertTrue(saved.isOppositeWebTarget(last, -1, true))
    assertFalse(saved.isOppositeWebTarget(first, -1, true))
    assertEquals("middle", saved.recoverFromWebItem(first)?.uniqueId)
    first.owner = Node("different-page", true)
    assertNull(saved.recoverFromWebItem(first))
  }

  @Test fun rebuiltItemRequiresBothOriginalNeighborsInTheSameOrder() {
    val root = Node("page", true)
    val left = Node("before").apply { owner = root }
    val old = Node("old").apply { owner = root }
    val right = Node("after").apply { owner = root }
    root.items = listOf(left, old, right)
    val path = NodePathDescription.obtainWithoutSiblingContext(old)
    val replacement = Node("new").apply { owner = root }
    root.items = listOf(left, replacement, right)
    assertEquals("new", path.betweenWebNeighbors(root, old, Long.MAX_VALUE)?.uniqueId)
    assertNull(path.betweenWebNeighbors(root, old, 0L))
    root.items = listOf(left, replacement, Node("other"))
    assertNull(path.betweenWebNeighbors(root, old, Long.MAX_VALUE))
    root.items = listOf(right, replacement, left)
    assertNull(path.betweenWebNeighbors(root, old, Long.MAX_VALUE))
  }

  private fun move(direction: Int, target: Int) = NavigationAction.Builder()
    .setAction(NavigationAction.DIRECTIONAL_NAVIGATION)
    .setDirection(direction)
    .setTarget(target)
    .build()

  @Test fun confirmedItemSurvivesAnAutomaticRootBeforeTheNextGesture() {
    val forward = TraversalStrategy.SEARCH_FOCUS_FORWARD
    val backward = TraversalStrategy.SEARCH_FOCUS_BACKWARD
    val root = Node("3176714", true)
    val next = move(forward, NavigationTarget.TARGET_DEFAULT)
    for ((id, wait, previous) in listOf(
      Triple("3157897", 439L, move(backward, NavigationTarget.TARGET_HEADING)),
      Triple("3462317", 524L, next))) {
      for (source in listOf(FocusActionInfo.SCREEN_STATE_CHANGE, FocusActionInfo.FOCUS_SYNCHRONIZATION,
        FocusActionInfo.ENSURE_ON_SCREEN, FocusActionInfo.MANUAL_SCROLL)) {
        val history = AccessibilityFocusActionHistory(RuntimeEnvironment.getApplication())
        val item = Node(id).apply { owner = root }
        history.onAccessibilityFocusAction(item, FocusActionInfo.builder()
          .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION).setNavigationAction(previous).build(),
          1000L, null)
        history.onAccessibilityFocusAction(root, FocusActionInfo.builder()
          .setSourceAction(source).build(), 1230L, null)
        assertEquals(id, history.reader.webStart(root, next, 1000L + wait).uniqueId)
        assertEquals(id, history.reader.webStart(root, move(backward, NavigationTarget.TARGET_DEFAULT),
          1000L + wait).uniqueId)
        val other = Node("new-document", true)
        assertSame(other, history.reader.webStart(other, next, 1000L + wait))
        history.reader.onManualWebScroll(root.windowId, 1600L)
        assertSame(root, history.reader.webStart(root, next, 1700L))
        history.clear()
      }
    }
  }

  @Test fun deliberateTouchOnDocumentAllowsStartingOver() {
    val history = AccessibilityFocusActionHistory(RuntimeEnvironment.getApplication())
    val root = Node("page", true)
    val item = Node("paragraph").apply { owner = root }
    val next = move(TraversalStrategy.SEARCH_FOCUS_FORWARD, NavigationTarget.TARGET_DEFAULT)
    history.onAccessibilityFocusAction(item, FocusActionInfo.builder()
      .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION).setNavigationAction(next).build(), 100L, null)
    history.onAccessibilityFocusAction(root, FocusActionInfo.builder()
      .setSourceAction(FocusActionInfo.TOUCH_EXPLORATION).build(), 150L, null)
    assertSame(root, history.reader.webStart(root, next, 200L))
    history.clear()
  }

  @Test fun anOrdinaryInputFocusDoesNotUseTheWebFallback() {
    val root = Node("document", document = true)
    val leaf = Node("item").apply { owner = root }
    assertNull(record(leaf).getSurvivingWebPivot(Node("native-input")))
  }
}
