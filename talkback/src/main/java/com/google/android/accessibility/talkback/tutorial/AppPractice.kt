package com.google.android.accessibility.talkback.tutorial

import android.view.accessibility.AccessibilityEvent

internal enum class PracticeApp(
  val label: String,
  val plugin: String,
  val packages: List<String>,
  val entry: String,
) {
  ZALO("Zalo", "a11y_zalo", listOf("com.zing.zalo"), "Mở một cuộc trò chuyện đã đọc. Tìm một tin nhắn."),
  FACEBOOK("Facebook", "a11y_facebook", listOf("com.facebook.katana"), "Tìm một bài đã có bình luận. Mở phần Bình luận."),
  MESSENGER("Messenger", "a11y_messenger", listOf("com.facebook.orca"), "Mở một đoạn chat đã đọc. Tìm một tin nhắn."),
  TIKTOK("TikTok", "a11y_tiktok", listOf("com.ss.android.ugc.trill", "com.zhiliaoapp.musically", "com.ss.android.ugc.aweme"),
    "Trên một video, vuốt để chuyển sang video tiếp theo."),
}

internal class AppPractice(private val app: PracticeApp) {
  private var stage = 0
  val done get() = stage == 3
  fun observe(event: AccessibilityEvent): String? {
    if (event.packageName?.toString() !in app.packages || event.isPassword || done) return null
    val scroll = event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
    if (app == PracticeApp.TIKTOK) {
      if (!scroll || android.os.Build.VERSION.SDK_INT < 28 || event.scrollDeltaY == 0) return null
      if (stage == 0) {
        stage = if (event.scrollDeltaY > 0) 1 else 2
        return "Vuốt theo chiều ngược lại để trở về video vừa xem."
      }
      if ((event.scrollDeltaY > 0) == (stage == 1)) return null
      stage = 3
      return "Hãy quay lại Meridian."
    }
    if (scroll) return null
    val node = event.source ?: return null
    if (node.isPassword) return null
    val id = node.viewIdResourceName.orEmpty().lowercase()
    val label = node.contentDescription?.toString().orEmpty().lowercase()
    val tap = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
    if (app == PracticeApp.FACEBOOK) {
      if (stage == 0 && (id.contains("comment") || label.contains("bình luận")) && (tap || node.isEditable)) {
        stage = 1
        return "Nghe một bình luận, rồi dùng Quay lại để về bài đăng."
      }
      if (stage == 1 && !node.isEditable && event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
        stage = 3
      }
      return null
    }
    if (stage == 0 && (node.isEditable || id.contains("chatline") || id.contains("message_text") ||
        node.actionList.any { it.label?.toString()?.contains("Trả lời", true) == true })) {
      stage = 1
      return "Trên tin nhắn, chọn Trả lời. Đừng gửi tin."
    }
    if (stage == 1 && (id.contains("reply_preview") || label.contains("đang trả lời") ||
        label.contains("hủy trả lời") || label.contains("huỷ trả lời"))) {
      stage = 2
      return "Hủy trả lời, rồi trở về danh sách trò chuyện."
    }
    if (stage == 2 && (id.contains("maintab_message") || id.contains("recycler_view_msglist") ||
        label.startsWith("đoạn chat"))) {
      stage = 3
      return "Đã trở về danh sách. Hãy quay lại Meridian."
    }
    return null
  }
}
