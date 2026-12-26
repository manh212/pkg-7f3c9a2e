package com.google.android.accessibility.talkback.tutorial

import android.accessibilityservice.AccessibilityService as Gesture
import com.google.android.accessibility.talkback.R

enum class Skill(val command: Int = 0, val sample: Int = 0) {
  FIND, OPEN,
  FORWARD(R.string.shortcut_value_next, Gesture.GESTURE_SWIPE_RIGHT),
  LAST(R.string.shortcut_value_next, Gesture.GESTURE_SWIPE_RIGHT),
  PREVIOUS(R.string.shortcut_value_previous, Gesture.GESTURE_SWIPE_LEFT),
  BACK(R.string.shortcut_value_back, Gesture.GESTURE_SWIPE_DOWN_AND_LEFT),
  STOP(R.string.shortcut_value_pause_or_resume_feedback, Gesture.GESTURE_2_FINGER_SINGLE_TAP),
  LETTER(R.string.shortcut_value_selected_setting_next_action, Gesture.GESTURE_SWIPE_DOWN),
  SLIDER(R.string.shortcut_value_selected_setting_previous_action, Gesture.GESTURE_SWIPE_UP),
  PIN(R.string.shortcut_value_selected_setting_next_action, Gesture.GESTURE_SWIPE_DOWN),
  ANSWER(R.string.shortcut_value_selected_setting_next_action, Gesture.GESTURE_SWIPE_DOWN),
  WORD(R.string.shortcut_value_select_next_setting, Gesture.GESTURE_SWIPE_DOWN_AND_UP),
  READ(R.string.shortcut_value_read_from_current, Gesture.GESTURE_3_FINGER_DOUBLE_TAP),
  MENU(R.string.shortcut_value_talkback_breakout, Gesture.GESTURE_SWIPE_DOWN_AND_RIGHT),
  DISMISS(R.string.shortcut_value_back, Gesture.GESTURE_SWIPE_DOWN_AND_LEFT),
}

data class LessonStep(val skill: Skill, val prompt: String, val hint: String)
data class Lesson(val id: String, val title: String, val steps: List<LessonStep>)

enum class Topic(val id: String, val title: String) {
  SWITCH("deep_switch", "Cuộn danh sách và đổi ứng dụng"),
  RATE("deep_voice_sound", "Chỉnh tốc độ đọc"),
  EDIT("deep_typing_input", "Viết và sửa văn bản"),
  NOTICES("deep_notifications", "Mở và xem lại thông báo"),
  CALL("deep_calls", "Nghe tên người gọi"),
  ARTICLE("deep_read", "Đọc nhanh theo tiêu đề và từng từ"),
  SOCIAL("deep_real_apps", "Đọc tin và bài đăng"),
  ASSISTANT("deep_assistant", "Dùng trợ lý ngoại tuyến"),
  IMAGE("deep_vision_ocr", "Nghe mô tả ảnh"),
  GESTURE("deep_input_profiles", "Tìm lệnh, gán và gỡ cử chỉ"),
  STORE("deep_store_apps", "Tìm và mở tiện ích"),
  ACCOUNT("deep_account", "Kiểm tra tài khoản và bản cập nhật"),
  BACKUP("deep_backup_sync", "Sao lưu và khôi phục cử chỉ"),
  REMOTE("deep_remote_control", "Nhờ hỗ trợ và điều khiển máy khác"),
}

internal class LessonProgress(saved: String? = null) {
  private val lessons = MeridianQuestCatalog.lessons
  var index = lessons.indexOfFirst { it.id == saved?.substringBefore('/') }.coerceAtLeast(0)
    private set
  val lesson get() = lessons[index]
  var position = saved?.substringAfter('/')?.toIntOrNull()?.takeIf {
    saved?.substringBefore('/') == lesson.id && it in 0..lesson.steps.size
  } ?: 0
    private set
  val step get() = lesson.steps.getOrNull(position)
  val done get() = step == null
  val last get() = index == lessons.lastIndex
  val checkpoint get() = if (last && done) null else "${lesson.id}/$position"
  private var errors = 0

  fun mistake(): String? = step?.hint?.takeIf { ++errors == 2 }

  fun complete(skill: Skill): Boolean {
    if (step?.skill != skill) return false
    position++
    errors = 0
    return true
  }

  fun changeLesson(delta: Int): Boolean {
    if (delta != -1 && (delta != 1 || !done)) return false
    if (index + delta !in lessons.indices) return false
    index += delta
    position = 0
    errors = 0
    return true
  }
}
