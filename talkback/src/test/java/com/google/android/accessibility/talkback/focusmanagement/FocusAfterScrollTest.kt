/* Copyright 2026 Meridian contributors. Licensed under the Apache License, Version 2.0. */

package com.google.android.accessibility.talkback.focusmanagement

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.Filter
import com.google.android.accessibility.utils.traversal.OrderedTraversalStrategy
import com.google.android.accessibility.utils.traversal.TraversalStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import com.google.android.accessibility.test.FlaggedNodeShadow
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [FlaggedNodeShadow::class])
class FocusAfterScrollTest {
  @Test
  fun invalidPivotFocusesFirstVisibleItemInScrollDirection() {
    val root = node("root")
    val first = node("first", root)
    node("second", root)
    val strategy = OrderedTraversalStrategy(root)
    val filter = object : Filter<AccessibilityNodeInfoCompat>() {
      override fun accept(node: AccessibilityNodeInfoCompat): Boolean = node.isFocusable
    }

    val result = FocusProcessorForLogicalNavigation.findFocusAfterInvalidPivot(
      strategy,
      root,
      TraversalStrategy.SEARCH_FOCUS_FORWARD,
      filter,
      null,
    )

    assertEquals(first.text, result?.text)
  }

  @Test
  fun invalidPivotFocusesLastVisibleItemWhenMovingBackward() {
    val root = node("root")
    node("first", root)
    val last = node("last", root)
    val strategy = OrderedTraversalStrategy(root)
    val filter = object : Filter<AccessibilityNodeInfoCompat>() {
      override fun accept(node: AccessibilityNodeInfoCompat): Boolean = node.isFocusable
    }

    val result = FocusProcessorForLogicalNavigation.findFocusAfterInvalidPivot(
      strategy,
      root,
      TraversalStrategy.SEARCH_FOCUS_BACKWARD,
      filter,
      null,
    )

    assertEquals(last.text, result?.text)
  }

  @Test
  fun pivotMovedOrVanishedDetectsSilentScroll() {
    val start = Rect(0, 500, 1080, 700)
    assertTrue(
      FocusProcessorForLogicalNavigation.pivotMovedOrVanished(start, Rect(0, 100, 1080, 300), true)
    )
    assertTrue(
      FocusProcessorForLogicalNavigation.pivotMovedOrVanished(start, Rect(), false)
    )
    assertFalse(
      FocusProcessorForLogicalNavigation.pivotMovedOrVanished(start, Rect(0, 500, 1080, 700), true)
    )
  }

  @Test
  fun recoverFocusInScrolledContainerBackwardFindsLastVisibleChildAfterRecycledPivot() {
    val list = node("root")
    val recycledPivot = node("recycled")
    node("older", list)
    val newest = node("newest", list)
    val filter = object : Filter<AccessibilityNodeInfoCompat>() {
      override fun accept(node: AccessibilityNodeInfoCompat): Boolean = node.isFocusable
    }

    val result = FocusProcessorForLogicalNavigation.recoverFocusInScrolledContainer(
      list,
      TraversalStrategy.SEARCH_FOCUS_BACKWARD,
      filter,
      recycledPivot,
    )

    assertEquals(newest.text, result?.text)
  }

  @Test
  fun recoverFocusInScrolledContainerForwardFindsFirstVisibleChildAfterRecycledPivot() {
    val list = node("root")
    val recycledPivot = node("recycled")
    val first = node("first", list)
    node("second", list)
    val filter = object : Filter<AccessibilityNodeInfoCompat>() {
      override fun accept(node: AccessibilityNodeInfoCompat): Boolean = node.isFocusable
    }

    val result = FocusProcessorForLogicalNavigation.recoverFocusInScrolledContainer(
      list,
      TraversalStrategy.SEARCH_FOCUS_FORWARD,
      filter,
      recycledPivot,
    )

    assertEquals(first.text, result?.text)
  }

  @Test
  fun isPivotRecycledInListRecognizesDetachedPivotWithFocusInsideList() {
    val list = node("root")
    val child = node("child", list)
    val outside = node("outside")
    val rawRecycled = AccessibilityNodeInfo.obtain()
    rawRecycled.text = "recycled"
    val recycledPivot = object : AccessibilityNodeInfoCompat(rawRecycled) {
      override fun refresh(): Boolean = false
    }
    val rawLive = AccessibilityNodeInfo.obtain()
    rawLive.text = "live"
    val livePivot = object : AccessibilityNodeInfoCompat(rawLive) {
      override fun refresh(): Boolean = true
    }

    assertTrue(
      FocusProcessorForLogicalNavigation.isPivotRecycledInList(child, list, recycledPivot)
    )
    assertFalse(
      FocusProcessorForLogicalNavigation.isPivotRecycledInList(child, list, livePivot)
    )
    assertFalse(
      FocusProcessorForLogicalNavigation.isPivotRecycledInList(outside, list, recycledPivot)
    )
    assertFalse(
      FocusProcessorForLogicalNavigation.isPivotRecycledInList(recycledPivot, list, recycledPivot)
    )
  }

  private fun node(
    text: String,
    parent: AccessibilityNodeInfoCompat? = null,
  ): AccessibilityNodeInfoCompat {
    val raw = AccessibilityNodeInfo.obtain()
    raw.text = text
    raw.className = "android.widget.TextView"
    raw.isFocusable = text != "root"
    raw.isVisibleToUser = true
    raw.setBoundsInScreen(Rect(0, 0, 100, 100))
    val node = AccessibilityNodeInfoCompat.wrap(raw)
    if (parent != null) {
      shadowOf(parent.unwrap()).addChild(raw)
    }
    return node
  }
}
