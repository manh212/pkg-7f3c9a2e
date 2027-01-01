package com.google.android.accessibility.talkback.gesture

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor
import com.google.android.accessibility.talkback.focusmanagement.record.AccessibilityFocusActionHistory
import com.google.android.accessibility.utils.FocusFinder
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import com.google.android.accessibility.test.FlaggedNodeShadow
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FlaggedNodeShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class ListEdgeScrollerTest {
  class ScrollService : AccessibilityService() {
    val root: AccessibilityNodeInfo = AccessibilityNodeInfo.obtain()
    override fun getRootInActiveWindow(): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain(root)
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
  }

  private val service = Robolectric.buildService(ScrollService::class.java).create().get()
  private val node = AccessibilityNodeInfoCompat.wrap(service.root)
  private val focusMonitor = object : AccessibilityFocusMonitor(
    service, FocusFinder(service), AccessibilityFocusActionHistory(service).reader,
  ) {
    override fun getAccessibilityFocus(useInputFocusIfEmpty: Boolean): AccessibilityNodeInfoCompat? =
      null
  }
  private lateinit var scroller: ListEdgeScroller

  @After
  fun tearDown() {
    if (::scroller.isInitialized) scroller.cancel()
  }

  @Test
  fun scrollsPastAHundredPagesAndStopsWhenTheTargetStopsMoving() {
    val action = AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_DOWN
    setUpNode(action)
    var pages = 0
    scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner { feedback ->
      assertEquals(action.id, feedback.failovers().first().scroll()!!.nodeAction())
      if (pages < 150) {
        pages++
        sendEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
      }
      true
    }, focusMonitor)

    scroller.startAutomaticScroll(node, toStart = false, eventId = null)
    advance(45_000)

    assertEquals(150, pages)
    assertFalse(ListEdgeScroller.isActive)
  }

  @Test
  fun touchStopsAutomaticScrollingUp() {
    // A list with page actions is not a pager.
    service.root.className = "androidx.recyclerview.widget.RecyclerView"
    val action = AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_UP
    setUpNode(action)
    node.className = "android.widget.ScrollView"
    node.isScrollable = true
    var requests = 0
    scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner { feedback ->
      assertEquals(action.id, feedback.failovers().first().scroll()!!.nodeAction())
      requests++
      sendEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
      true
    }, focusMonitor)
    scroller.startAutomaticScroll(node, toStart = true, eventId = null)
    advance(250)

    sendEvent(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START)
    advance(5_000)

    assertEquals(1, requests)
    assertFalse(ListEdgeScroller.isActive)
  }

  @Test
  fun automaticScrollDoesNotTurnPagerWhenPageSwitchingIsDisabled() {
    val prior = com.google.android.accessibility.utils.AccessibilityNodeInfoUtils.isAutoSwitchPageEnabled()
    com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation.setAutoSwitchPage(false)
    try {
      val action = AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_UP
      setUpNode(action)
      node.className = "androidx.viewpager.widget.ViewPager"
      node.isScrollable = true
      var requests = 0
      scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner { feedback ->
        if (feedback.failovers().firstOrNull()?.scroll() != null) requests++
        true
      }, focusMonitor)
      scroller.startAutomaticScroll(node, toStart = true, eventId = null)
      advance(250)
      assertEquals(0, requests)
      assertFalse(ListEdgeScroller.isActive)
    } finally {
      com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation.setAutoSwitchPage(prior)
    }
  }

  @Test
  fun scrollToStartUsesScrollToPositionEvenWithoutCollectionInfo() {
    node.isVisibleToUser = true
    node.isScrollable = true
    node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
    node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION)
    val firstItem = AccessibilityNodeInfo.obtain()
    firstItem.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(0, 1, 0, 1, false)
    shadowOf(service.root).addChild(firstItem)
    shadowOf(service.root).setRefreshReturnValue(true)
    val actions = mutableListOf<Int>()
    shadowOf(service.root).setOnPerformActionListener { action, _ ->
      actions.add(action)
      action == AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.id
    }

    var focused = false
    scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner {
      focused = true
      true
    }, focusMonitor)

    assertTrue(scroller.scroll(toStart = true, eventId = null))
    assertEquals(
      listOf(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.id),
      actions,
    )
    sendEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
    advance(50)

    assertTrue(focused)
    assertFalse(ListEdgeScroller.isActive)
    assertEquals(1, actions.size)
  }

  @Test
  fun scrollToBottomFallsBackToScrollLoopInVirtualizedWebContainer() {
    node.isVisibleToUser = true
    node.isScrollable = true
    node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
    node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_NEXT_HTML_ELEMENT)
    val firstMsg = AccessibilityNodeInfo.obtain()
    val lastMsg = AccessibilityNodeInfo.obtain()
    shadowOf(service.root).addChild(firstMsg)
    shadowOf(service.root).addChild(lastMsg)
    shadowOf(service.root).setRefreshReturnValue(true)

    var scrollY = 0
    val maxScrollY = 3000
    var scrollCalls = 0
    shadowOf(service.root).setOnPerformActionListener { action, _ ->
      if (action == AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD) {
        scrollCalls++
        scrollY = minOf(maxScrollY, scrollY + 1000)
        val y = scrollY
        Handler(Looper.getMainLooper()).post {
          val ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED)
          shadowOf(ev).setWindowId(node.windowId)
          ev.scrollY = y
          ev.maxScrollY = maxScrollY
          scroller.onAccessibilityEvent(ev)
          ev.recycle()
        }
        true
      } else {
        false
      }
    }

    var focused = false
    scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner {
      focused = true
      true
    }, focusMonitor)

    assertTrue(scroller.scroll(toStart = false, eventId = null))
    advance(500)

    assertEquals(3, scrollCalls)
    assertEquals(maxScrollY, scrollY)
    assertTrue(focused)
    assertFalse(ListEdgeScroller.isActive)
  }

  @Test
  fun webViewScrollToBottomJumpsDirectlyToOffscreenLastItemWithoutScrollLoop() {
    val webView = service.root
    webView.className = "android.webkit.WebView"
    webView.isVisibleToUser = true

    val chatDiv = AccessibilityNodeInfo.obtain()
    chatDiv.isVisibleToUser = true
    chatDiv.isScrollable = true
    chatDiv.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    chatDiv.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_NEXT_HTML_ELEMENT)

    val middleMsg = AccessibilityNodeInfo.obtain()
    middleMsg.isVisibleToUser = true
    middleMsg.text = "Middle message"
    middleMsg.isAccessibilityFocused = true

    val offscreenLastMsg = AccessibilityNodeInfo.obtain()
    offscreenLastMsg.isVisibleToUser = false
    offscreenLastMsg.text = "Last message"
    offscreenLastMsg.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN)

    shadowOf(chatDiv).addChild(middleMsg)
    shadowOf(chatDiv).addChild(offscreenLastMsg)
    shadowOf(webView).addChild(chatDiv)

    var scrollCalls = 0
    shadowOf(chatDiv).setOnPerformActionListener { action, _ ->
      if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) scrollCalls++
      true
    }
    var showOnScreenCalls = 0
    shadowOf(offscreenLastMsg).setOnPerformActionListener { action, _ ->
      if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id) {
        showOnScreenCalls++
      }
      true
    }

    val customFocusMonitor = object : AccessibilityFocusMonitor(
      service, FocusFinder(service), AccessibilityFocusActionHistory(service).reader,
    ) {
      override fun getAccessibilityFocus(useInputFocusIfEmpty: Boolean): AccessibilityNodeInfoCompat =
        AccessibilityNodeInfoCompat.wrap(middleMsg)
    }

    var focusedText: CharSequence? = null
    scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner { feedback ->
      focusedText = feedback.failovers().firstOrNull()?.focus()?.target()?.text
      true
    }, customFocusMonitor)

    assertTrue(scroller.scroll(toStart = false, eventId = null))
    assertEquals(0, scrollCalls)
    assertEquals(1, showOnScreenCalls)
    assertEquals("Last message", focusedText?.toString())
    assertFalse(ListEdgeScroller.isActive)
  }

  @Test
  fun webViewScrollToTopJumpsDirectlyToOffscreenFirstItemWithoutScrollLoop() {
    val webView = service.root
    webView.className = "android.webkit.WebView"
    webView.isVisibleToUser = true

    val chatDiv = AccessibilityNodeInfo.obtain()
    chatDiv.isVisibleToUser = true
    chatDiv.isScrollable = true
    chatDiv.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    chatDiv.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_NEXT_HTML_ELEMENT)

    val offscreenFirstBtn = AccessibilityNodeInfo.obtain()
    offscreenFirstBtn.className = "android.widget.Button"
    offscreenFirstBtn.isVisibleToUser = false
    offscreenFirstBtn.isClickable = true
    offscreenFirstBtn.text = "Load older messages"
    offscreenFirstBtn.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN)

    val middleMsg = AccessibilityNodeInfo.obtain()
    middleMsg.isVisibleToUser = true
    middleMsg.text = "Middle message"
    middleMsg.isAccessibilityFocused = true

    shadowOf(chatDiv).addChild(offscreenFirstBtn)
    shadowOf(chatDiv).addChild(middleMsg)
    shadowOf(webView).addChild(chatDiv)

    var scrollCalls = 0
    shadowOf(chatDiv).setOnPerformActionListener { action, _ ->
      if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) scrollCalls++
      true
    }
    var showOnScreenCalls = 0
    shadowOf(offscreenFirstBtn).setOnPerformActionListener { action, _ ->
      if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id) {
        showOnScreenCalls++
      }
      true
    }

    val customFocusMonitor = object : AccessibilityFocusMonitor(
      service, FocusFinder(service), AccessibilityFocusActionHistory(service).reader,
    ) {
      override fun getAccessibilityFocus(useInputFocusIfEmpty: Boolean): AccessibilityNodeInfoCompat =
        AccessibilityNodeInfoCompat.wrap(middleMsg)
    }

    var focusedText: CharSequence? = null
    scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner { feedback ->
      focusedText = feedback.failovers().firstOrNull()?.focus()?.target()?.text
      true
    }, customFocusMonitor)

    assertTrue(scroller.scroll(toStart = true, eventId = null))
    assertEquals(0, scrollCalls)
    assertEquals(1, showOnScreenCalls)
    assertEquals("Load older messages", focusedText?.toString())
    assertFalse(ListEdgeScroller.isActive)
  }

  @Test
  fun webViewScrollToTopFromInnerListEdgeEscapesToOuterWebViewHeader() {
    val webView = service.root
    webView.className = "android.webkit.WebView"
    webView.isVisibleToUser = true

    val headerBtn = AccessibilityNodeInfo.obtain()
    headerBtn.className = "android.widget.Button"
    headerBtn.isVisibleToUser = true
    headerBtn.isClickable = true
    headerBtn.isFocusable = true
    headerBtn.text = "Top Header"
    headerBtn.setBoundsInScreen(Rect(0, 50, 500, 150))

    val chatDiv = AccessibilityNodeInfo.obtain()
    chatDiv.isVisibleToUser = true
    chatDiv.isScrollable = true
    // Already at top edge: no ACTION_SCROLL_BACKWARD.
    chatDiv.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_NEXT_HTML_ELEMENT)

    val firstMsg = AccessibilityNodeInfo.obtain()
    firstMsg.className = "android.widget.Button"
    firstMsg.isVisibleToUser = true
    firstMsg.isClickable = true
    firstMsg.isFocusable = true
    firstMsg.text = "Load older messages"
    firstMsg.setBoundsInScreen(Rect(0, 320, 800, 420))
    firstMsg.isAccessibilityFocused = true

    shadowOf(chatDiv).addChild(firstMsg)
    shadowOf(webView).addChild(headerBtn)
    shadowOf(webView).addChild(chatDiv)

    val customFocusMonitor = object : AccessibilityFocusMonitor(
      service, FocusFinder(service), AccessibilityFocusActionHistory(service).reader,
    ) {
      override fun getAccessibilityFocus(useInputFocusIfEmpty: Boolean): AccessibilityNodeInfoCompat =
        AccessibilityNodeInfoCompat.wrap(firstMsg)
    }

    var focusedText: CharSequence? = null
    scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner { feedback ->
      focusedText = feedback.failovers().firstOrNull()?.focus()?.target()?.text
      true
    }, customFocusMonitor)

    assertTrue(scroller.scroll(toStart = true, eventId = null))
    assertEquals("Top Header", focusedText?.toString())
    assertFalse(ListEdgeScroller.isActive)
  }

  @Test
  fun scrollToStartFromHeaderAboveListFocusesTopOfScreenWithoutYankingDown() {
    node.isVisibleToUser = true
    node.setBoundsInScreen(Rect(0, 0, 1080, 2400))

    val header = AccessibilityNodeInfo.obtain()
    header.isVisibleToUser = true
    header.isFocusable = true
    header.text = "Header Button"
    header.setBoundsInScreen(Rect(0, 100, 1080, 220))
    header.isAccessibilityFocused = true

    val chatList = AccessibilityNodeInfo.obtain()
    chatList.isVisibleToUser = true
    chatList.isScrollable = true
    chatList.setBoundsInScreen(Rect(0, 300, 1080, 1800))
    chatList.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    val chatItem = AccessibilityNodeInfo.obtain()
    chatItem.isVisibleToUser = true
    chatItem.text = "Chat item"
    chatItem.setBoundsInScreen(Rect(0, 320, 1080, 420))
    shadowOf(chatList).addChild(chatItem)

    shadowOf(service.root).addChild(header)
    shadowOf(service.root).addChild(chatList)

    val customFocusMonitor = object : AccessibilityFocusMonitor(
      service, FocusFinder(service), AccessibilityFocusActionHistory(service).reader,
    ) {
      override fun getAccessibilityFocus(useInputFocusIfEmpty: Boolean): AccessibilityNodeInfoCompat =
        AccessibilityNodeInfoCompat.wrap(header)
    }

    var focusedTop = false
    scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner { feedback ->
      val direction = feedback.failovers().firstOrNull()?.focusDirection()
      if (direction != null && direction.action() == Feedback.FocusDirection.Action.TOP) {
        focusedTop = true
      }
      true
    }, customFocusMonitor)

    assertTrue(scroller.scroll(toStart = true, eventId = null))
    assertTrue(focusedTop)
    assertFalse(ListEdgeScroller.isActive)
  }

  @Test
  fun scrollToStartAtListTopEdgeEscapesToScreenTop() {
    node.isVisibleToUser = true
    node.isScrollable = true
    node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_NEXT_HTML_ELEMENT)
    node.setBoundsInScreen(Rect(0, 300, 1080, 1800))

    val firstMsg = AccessibilityNodeInfo.obtain()
    firstMsg.isVisibleToUser = true
    firstMsg.isFocusable = true
    firstMsg.text = "Load older messages"
    firstMsg.setBoundsInScreen(Rect(0, 320, 1080, 420))
    firstMsg.isAccessibilityFocused = true
    firstMsg.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN)

    shadowOf(service.root).addChild(firstMsg)
    shadowOf(service.root).setRefreshReturnValue(true)

    val customFocusMonitor = object : AccessibilityFocusMonitor(
      service, FocusFinder(service), AccessibilityFocusActionHistory(service).reader,
    ) {
      override fun getAccessibilityFocus(useInputFocusIfEmpty: Boolean): AccessibilityNodeInfoCompat =
        AccessibilityNodeInfoCompat.wrap(firstMsg)
    }

    var focusedTop = false
    scroller = ListEdgeScroller(service, Pipeline.FeedbackReturner { feedback ->
      val direction = feedback.failovers().firstOrNull()?.focusDirection()
      if (direction != null && direction.action() == Feedback.FocusDirection.Action.TOP) {
        focusedTop = true
      }
      true
    }, customFocusMonitor)

    assertTrue(scroller.scroll(toStart = true, eventId = null))
    assertTrue(focusedTop)
    assertFalse(ListEdgeScroller.isActive)
  }

  private fun setUpNode(action: AccessibilityNodeInfoCompat.AccessibilityActionCompat) {
    node.isVisibleToUser = true
    node.addAction(action)
    shadowOf(service.root).setRefreshReturnValue(true)
    shadowOf(checkNotNull(service.getSystemService(PowerManager::class.java))).setIsInteractive(true)
  }

  private fun sendEvent(type: Int) {
    val event = AccessibilityEvent.obtain(type)
    shadowOf(event).setWindowId(node.windowId)
    scroller.onAccessibilityEvent(event)
    event.recycle()
  }

  private fun advance(ms: Long) =
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
}
