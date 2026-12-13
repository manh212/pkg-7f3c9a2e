package com.google.android.accessibility.talkback.compositor

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EventFilterDynamicNodeTest {

  private fun node(
    className: String = "android.widget.TextView",
    viewId: String? = null,
    text: String? = null,
    contentDescription: String? = null,
    liveRegion: Int = View.ACCESSIBILITY_LIVE_REGION_NONE,
  ): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfo.obtain()
    info.className = className
    info.viewIdResourceName = viewId
    info.text = text
    info.contentDescription = contentDescription
    info.liveRegion = liveRegion
    return AccessibilityNodeInfoCompat.wrap(info)
  }

  @Test
  fun youtubeTimestampsContainerIsDynamic() {
    val n = node(
      className = "android.view.ViewGroup",
      viewId = "com.google.android.youtube:id/timestamps_container",
      contentDescription = "Đã phát 0 phút 0 giây trên 2 phút 40 giây",
    )
    assertTrue(EventFilter.isDynamicTimestampOrProgressNode(n))
  }

  @Test
  fun runningTimeColonTextIsDynamic() {
    val n = node(text = " / 2:40")
    assertTrue(EventFilter.isDynamicTimestampOrProgressNode(n))
  }

  @Test
  fun seekBarAndLiveRegionAreDynamic() {
    assertTrue(EventFilter.isDynamicTimestampOrProgressNode(node(className = "android.widget.SeekBar")))
    assertTrue(EventFilter.isDynamicTimestampOrProgressNode(node(className = "android.widget.Chronometer")))
    assertTrue(
      EventFilter.isDynamicTimestampOrProgressNode(
        node(text = "Đang tải", liveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE)
      )
    )
  }

  @Test
  fun staticButtonIsNotDynamic() {
    val n = node(
      className = "android.widget.Button",
      viewId = "com.google.android.youtube:id/player_control_next_button",
      contentDescription = "Video tiếp theo",
    )
    assertFalse(EventFilter.isDynamicTimestampOrProgressNode(n))
  }

  @Test
  fun onlyPlainChatMessagesWithAnEmbeddedTimeCanBeVerified() {
    fun chat(text: String) = node(text = text).apply { packageName = "tw.nekomimi.nekogram" }
    val message = chat("Message 12:34")
    assertTrue(EventFilter.canVerifyChatText(message))
    assertFalse(EventFilter.canVerifyChatText(chat("12:34")))
    assertFalse(EventFilter.canVerifyChatText(chat("Message 12:34:56")))
    assertFalse(EventFilter.canVerifyChatText(node(text = "Message 12:34")))
    message.isPassword = true
    assertFalse(EventFilter.canVerifyChatText(message))
    message.isPassword = false
    message.isEditable = true
    assertFalse(EventFilter.canVerifyChatText(message))
    message.isEditable = false
    message.contentDescription = "Changed"
    assertFalse(EventFilter.canVerifyChatText(message))
  }
}
