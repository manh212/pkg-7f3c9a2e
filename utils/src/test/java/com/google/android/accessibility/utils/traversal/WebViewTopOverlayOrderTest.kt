package com.google.android.accessibility.utils.traversal

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.google.android.accessibility.test.FlaggedNodeShadow
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FlaggedNodeShadow::class])
class WebViewTopOverlayOrderTest {
  private var nextId = 1L

  private fun info(
    className: String,
    bounds: Rect,
    webActions: Boolean = false,
    clickable: Boolean = false,
    text: String? = null,
    contentDescription: String? = null,
  ): AccessibilityNodeInfo {
    val node = AccessibilityNodeInfo.obtain()
    ReflectionHelpers.setField(node, "mSourceNodeId", nextId++)
    node.className = className
    node.isVisibleToUser = true
    node.isClickable = clickable
    if (text != null) node.text = text
    if (contentDescription != null) node.contentDescription = contentDescription
    node.setBoundsInScreen(bounds)
    if (webActions) {
      node.addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT)
      node.addAction(AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT)
    }
    return node
  }

  private inner class Node(
    info: AccessibilityNodeInfo,
    private val children: List<AccessibilityNodeInfoCompat> = emptyList(),
  ) : AccessibilityNodeInfoCompat(info) {
    override fun getChildCount(): Int = children.size
    override fun getChild(index: Int, prefetchingStrategy: Int): AccessibilityNodeInfoCompat = getChild(index)
    override fun getChild(index: Int): AccessibilityNodeInfoCompat = children[index]
  }

  @Test
  fun topOverlayCapsuleIsOrderedBeforeFullScreenWebView() {
    val webView = Node(
      info("android.webkit.WebView", Rect(0, 0, 1080, 2400), webActions = true)
    )
    val more = Node(
      info("android.widget.ImageButton", Rect(820, 80, 930, 180), clickable = true, contentDescription = "More")
    )
    val close = Node(
      info("android.widget.ImageButton", Rect(940, 80, 1050, 180), clickable = true, contentDescription = "Close")
    )
    val capsule = Node(
      info("android.widget.LinearLayout", Rect(820, 80, 1050, 180)),
      listOf(more, close),
    )
    val root = Node(
      info("android.widget.FrameLayout", Rect(0, 0, 1080, 2400)),
      listOf(webView, capsule),
    )

    val strategy = OrderedTraversalStrategy(root)
    assertEquals(close, strategy.findFocus(more, TraversalStrategy.SEARCH_FOCUS_FORWARD))
    assertEquals(webView, strategy.findFocus(close, TraversalStrategy.SEARCH_FOCUS_FORWARD))
  }

  @Test
  fun bottomOverlayRemainsAfterFullScreenWebView() {
    val webView = Node(
      info("android.webkit.WebView", Rect(0, 0, 1080, 2400), webActions = true)
    )
    val bottomBar = Node(
      info("android.widget.Button", Rect(0, 2200, 1080, 2400), clickable = true, text = "Continue")
    )
    val root = Node(
      info("android.widget.FrameLayout", Rect(0, 0, 1080, 2400)),
      listOf(webView, bottomBar),
    )

    val strategy = OrderedTraversalStrategy(root)
    assertEquals(bottomBar, strategy.findFocus(webView, TraversalStrategy.SEARCH_FOCUS_FORWARD))
  }

  @Test
  fun nonInteractiveWebContainersAreFilteredButClickableWebCardsRemainFocusable() {
    val leaf = Node(info("android.view.View", Rect(0, 0, 100, 100), webActions = true, text = "14"))
    val alertDialog = Node(
      info("android.app.AlertDialog", Rect(0, 0, 1080, 2000), webActions = true, contentDescription = "Chọn thời gian"),
      listOf(leaf),
    )
    val emptyWrapper = Node(
      info("android.view.View", Rect(0, 0, 1080, 2000), webActions = true),
      listOf(leaf),
    )
    val clickableCard = Node(
      info("android.view.View", Rect(0, 0, 500, 200), webActions = true, clickable = true),
      listOf(leaf),
    )

    assertTrue(AccessibilityNodeInfoUtils.isNonInteractiveWebContainer(alertDialog))
    assertTrue(AccessibilityNodeInfoUtils.isNonInteractiveWebContainer(emptyWrapper))
    assertFalse(AccessibilityNodeInfoUtils.isNonInteractiveWebContainer(clickableCard))
    assertFalse(AccessibilityNodeInfoUtils.isNonInteractiveWebContainer(leaf))
  }
}
