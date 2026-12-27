package com.google.android.accessibility.talkback.feedbackpolicy

import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BoundedAlertDialogUtteranceTest {
  private var nextId = 1L

  private fun info(
    className: String = "android.view.View",
    text: String? = null,
    contentDescription: String? = null,
    paneTitle: String? = null,
    scrollable: Boolean = false,
  ): AccessibilityNodeInfo {
    val node = AccessibilityNodeInfo.obtain()
    ReflectionHelpers.setField(node, "mSourceNodeId", nextId++)
    node.className = className
    node.isVisibleToUser = true
    node.isScrollable = scrollable
    if (text != null) node.text = text
    if (contentDescription != null) node.contentDescription = contentDescription
    if (paneTitle != null) node.paneTitle = paneTitle
    return node
  }

  private inner class Node(
    info: AccessibilityNodeInfo,
    private val children: List<AccessibilityNodeInfoCompat> = emptyList(),
  ) : AccessibilityNodeInfoCompat(info) {
    override fun getChildCount(): Int = children.size
    override fun getChild(index: Int): AccessibilityNodeInfoCompat = children[index]
  }

  @Test
  fun shortAlertDialogSpeaksAllDescendantText() {
    val title = Node(info(text = "Delete item?"))
    val body = Node(info(text = "This cannot be undone."))
    val dialog = Node(
      info(className = "android.app.AlertDialog", paneTitle = "Confirm"),
      listOf(title, body),
    )

    val utterance = ScreenFeedbackManager.FeedbackComposer.collectBoundedAlertDialogUtterance(dialog)
    assertEquals("Delete item?, This cannot be undone.", utterance)
  }

  @Test
  fun largeCalendarAlertDialogFallsBackToDialogLabel() {
    val cells = (1..40).map { day -> Node(info(text = "Day $day 709k")) }
    val dialog = Node(
      info(className = "android.app.AlertDialog", contentDescription = "Chọn thời gian"),
      cells,
    )

    val utterance = ScreenFeedbackManager.FeedbackComposer.collectBoundedAlertDialogUtterance(dialog)
    assertEquals("Chọn thời gian", utterance)
  }

  @Test
  fun scrollableGridAlertDialogFallsBackToPaneTitle() {
    val grid = Node(
      info(className = "android.widget.GridView", scrollable = true),
      listOf(Node(info(text = "1")), Node(info(text = "2"))),
    )
    val dialog = Node(
      info(className = "android.app.AlertDialog", paneTitle = "Chọn thời gian"),
      listOf(grid),
    )

    val utterance = ScreenFeedbackManager.FeedbackComposer.collectBoundedAlertDialogUtterance(dialog)
    assertEquals("Chọn thời gian", utterance)
  }
}
