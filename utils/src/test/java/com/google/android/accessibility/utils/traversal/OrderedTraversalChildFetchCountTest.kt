/* Copyright 2026 Meridian contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.utils.traversal

import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import com.google.android.accessibility.test.FlaggedNodeShadow
import org.robolectric.annotation.Config

/**
 * Verifies that [OrderedTraversalController] fetches each parent->child edge at most once during a
 * single order build even on deep nested non-focusable container trees (typical of Jetpack Compose
 * layouts), eliminating duplicate getChild() Binder IPC between [NodeCachedBoundsCalculator] and
 * [ReorderedChildrenIterator].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [FlaggedNodeShadow::class])
class OrderedTraversalChildFetchCountTest {

  private class CountingNode(
    label: String?,
    bounds: Rect,
    private val kids: List<CountingNode> = emptyList(),
  ) : AccessibilityNodeInfoCompat(
    AccessibilityNodeInfo.obtain(View(RuntimeEnvironment.getApplication()))
  ) {
    var childReads = 0

    init {
      className = if (label == null) "android.widget.FrameLayout" else "android.widget.TextView"
      if (label != null) {
        text = label
        isFocusable = true
      }
      isVisibleToUser = true
      setBoundsInScreen(bounds)
    }

    override fun getChildCount(): Int = kids.size

    override fun getChild(index: Int, prefetchingStrategy: Int): AccessibilityNodeInfoCompat? = getChild(index)

    override fun getChild(index: Int): AccessibilityNodeInfoCompat? {
      childReads++
      return kids.getOrNull(index)
    }

    fun totalChildReads(): Int = childReads + kids.sumOf { it.totalChildReads() }

    fun totalEdges(): Int = kids.size + kids.sumOf { it.totalEdges() }
  }

  @Test
  fun deepNonFocusableContainerTreeFetchesEachChildEdgeAtMostOnce() {
    // 10 sections x 5 nested containers x 4 focusable items = 200 leaves + 61 containers = 261 nodes (260 edges).
    val sections = List(10) { s ->
      val top = s * 200
      val containers = List(5) { c ->
        val cTop = top + c * 40
        val leaves = List(4) { l ->
          CountingNode("item-$s-$c-$l", Rect(l * 250, cTop, (l + 1) * 250, cTop + 36))
        }
        // Non-focusable wrapper with slightly larger bounds than children triggers usesChildrenBounds().
        CountingNode(null, Rect(0, cTop - 2, 1080, cTop + 38), leaves)
      }
      CountingNode(null, Rect(0, top, 1080, top + 200), containers)
    }
    val root = CountingNode(null, Rect(0, 0, 1080, 2200), sections)

    val strategy = OrderedTraversalStrategy(root)
    val first = strategy.findFocus(root, TraversalStrategy.SEARCH_FOCUS_FORWARD)
    assertNotNull(first)

    val edges = root.totalEdges()
    val reads = root.totalChildReads()
    assertEquals(260, edges)
    // Before caching fetchedChildren in NodeCachedBoundsCalculator, this tree triggered ~520 getChild() calls (2x edges).
    assertEquals(
      "Expected each parent->child edge to be fetched at most once during order build",
      edges,
      reads,
    )
  }
}
