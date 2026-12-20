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

package com.google.android.accessibility.talkback.actor.voicecommands

import android.content.Context
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.commands.ExtendedCommandActions

/**
 * Natural, everyday spoken aliases (primarily Vietnamese, plus concise English forms) mapped onto
 * Meridian's existing command catalog values. These are registered alongside the formal settings
 * labels in [VoiceCommandCatalog] so users never have to memorize long menu titles like
 * "Nhắc lại cụm từ được nói gần đây nhất" or "Nói phần trăm pin".
 */
internal object VoiceCommandAliases {

  private data class ResourceAliases(val valueResId: Int, val phrases: List<String>)
  private data class DirectAliases(val value: String, val phrases: List<String>)

  private val resourceAliases: List<ResourceAliases> = listOf(
    // Status, time, battery, location
    ResourceAliases(
      R.string.shortcut_value_announce_battery_state,
      listOf("pin", "xem pin", "đọc pin", "pin bao nhiêu", "mấy phần trăm pin", "còn bao nhiêu pin", "battery"),
    ),
    ResourceAliases(
      R.string.shortcut_value_read_current_time,
      listOf("mấy giờ", "mấy giờ rồi", "bây giờ mấy giờ", "xem giờ", "đọc giờ", "what time is it"),
    ),
    ResourceAliases(
      R.string.shortcut_value_announce_current_time_and_date,
      listOf("ngày giờ", "hôm nay ngày mấy", "hôm nay thứ mấy", "ngày mấy", "thứ mấy", "đọc ngày giờ", "date and time"),
    ),
    ResourceAliases(
      R.string.shortcut_value_read_current_location,
      listOf("vị trí", "tôi đang ở đâu", "đang ở đâu", "địa chỉ hiện tại", "xem vị trí", "where am i"),
    ),
    ResourceAliases(
      R.string.shortcut_value_announce_status,
      listOf("trạng thái", "tình trạng máy", "status"),
    ),
    ResourceAliases(
      R.string.shortcut_value_announce_current_title,
      listOf("tiêu đề", "tên cửa sổ", "tên ứng dụng đang mở"),
    ),

    // Reading & speech
    ResourceAliases(
      R.string.shortcut_value_read_from_top,
      listOf("đọc từ đầu", "đọc cả trang", "đọc toàn màn hình", "đọc hết trang", "read from top"),
    ),
    ResourceAliases(
      R.string.shortcut_value_read_from_current,
      listOf("đọc tiếp", "đọc từ đây", "đọc tiếp từ đây", "read from here"),
    ),
    ResourceAliases(
      R.string.shortcut_value_repeat_last_spoken_phrase,
      listOf("đọc lại", "nhắc lại", "nói lại", "lặp lại", "repeat"),
    ),
    ResourceAliases(
      R.string.shortcut_value_spell_last_spoken_phrase,
      listOf("đánh vần lại", "đánh vần câu vừa rồi", "đánh vần câu vừa nói", "spell last"),
    ),
    ResourceAliases(
      R.string.shortcut_value_speech_history,
      listOf("lịch sử đọc", "lịch sử lời nói", "vừa đọc gì", "speech history"),
    ),
    ResourceAliases(
      R.string.shortcut_value_pause_or_resume_feedback,
      listOf("tạm dừng đọc", "tiếp tục đọc", "dừng giọng nói"),
    ),
    ResourceAliases(
      R.string.shortcut_value_toggle_voice_feedback,
      listOf("bật tắt giọng nói", "bật giọng nói", "tắt giọng nói"),
    ),
    ResourceAliases(
      R.string.shortcut_value_speech_rate_increase,
      listOf("đọc nhanh lên", "nói nhanh lên", "tăng tốc độ", "tăng tốc độ đọc"),
    ),
    ResourceAliases(
      R.string.shortcut_value_speech_rate_decrease,
      listOf("đọc chậm lại", "nói chậm lại", "giảm tốc độ", "giảm tốc độ đọc"),
    ),
    ResourceAliases(
      R.string.shortcut_value_show_language_options,
      listOf("đổi ngôn ngữ", "chọn ngôn ngữ"),
    ),
    ResourceAliases(
      R.string.shortcut_value_voice_profiles,
      listOf("đổi giọng đọc", "chọn giọng đọc", "hồ sơ giọng nói"),
    ),
    ResourceAliases(
      R.string.shortcut_value_next_voice_profile,
      listOf("giọng tiếp theo", "đổi giọng khác"),
    ),

    // Media & volume
    ResourceAliases(
      R.string.shortcut_value_media_control,
      listOf("phát nhạc", "dừng nhạc", "tạm dừng nhạc", "bật nhạc", "tiếp tục nhạc", "phát video", "dừng video", "play pause"),
    ),
    ResourceAliases(
      R.string.shortcut_value_media_next,
      listOf("bài tiếp", "bài sau", "chuyển bài", "qua bài", "video tiếp", "next track"),
    ),
    ResourceAliases(
      R.string.shortcut_value_media_previous,
      listOf("bài trước", "quay lại bài trước", "video trước", "previous track"),
    ),
    ResourceAliases(
      R.string.shortcut_value_fast_forward,
      listOf("tua nhanh", "tua tới"),
    ),
    ResourceAliases(
      R.string.shortcut_value_rewind,
      listOf("tua ngược", "tua lùi"),
    ),
    ResourceAliases(
      R.string.shortcut_value_increase_volume,
      listOf("tăng âm lượng", "to lên", "tăng tiếng", "volume up"),
    ),
    ResourceAliases(
      R.string.shortcut_value_decrease_volume,
      listOf("giảm âm lượng", "nhỏ đi", "nhỏ lại", "giảm tiếng", "volume down"),
    ),
    ResourceAliases(
      R.string.shortcut_value_increase_media_volume,
      listOf("tăng âm lượng nhạc", "to nhạc lên", "tăng tiếng nhạc"),
    ),
    ResourceAliases(
      R.string.shortcut_value_decrease_media_volume,
      listOf("giảm âm lượng nhạc", "nhỏ nhạc lại", "giảm tiếng nhạc"),
    ),

    // Screen curtain, lock, screenshots, menus
    ResourceAliases(
      R.string.shortcut_value_show_hide_screen,
      listOf("rèm màn hình", "bật rèm màn hình", "tắt rèm màn hình", "che màn hình", "tối màn hình", "hiện màn hình", "ẩn màn hình", "screen curtain"),
    ),
    ResourceAliases(
      R.string.shortcut_value_lock_screen,
      listOf("khóa màn hình", "khóa máy", "tắt màn hình", "lock screen"),
    ),
    ResourceAliases(
      R.string.shortcut_value_take_screenshot,
      listOf("chụp ảnh màn hình", "chụp màn hình", "screenshot"),
    ),
    ResourceAliases(
      R.string.shortcut_value_power_menu,
      listOf("menu nguồn", "nút nguồn", "tắt nguồn", "power menu"),
    ),
    ResourceAliases(
      R.string.shortcut_value_pause_backtalk,
      listOf("tạm dừng meridian", "nghỉ meridian"),
    ),
    ResourceAliases(
      R.string.shortcut_value_talkback_breakout,
      listOf("menu meridian", "mở menu", "trình đơn meridian"),
    ),
    ResourceAliases(
      R.string.shortcut_value_quick_settings,
      listOf("mở cài đặt nhanh", "bảng điều khiển"),
    ),
    ResourceAliases(
      R.string.shortcut_value_system_quick_settings,
      listOf("trung tâm điều khiển", "bảng điều khiển hệ thống"),
    ),

    // Notifications, clipboard, editing
    ResourceAliases(
      R.string.shortcut_value_read_notifications,
      listOf("có thông báo gì", "xem thông báo", "read notifications"),
    ),
    ResourceAliases(
      R.string.shortcut_value_read_last_notification,
      listOf("thông báo mới nhất", "thông báo vừa đến", "đọc lại thông báo"),
    ),
    ResourceAliases(
      R.string.shortcut_value_stop_notification,
      listOf("thôi đọc thông báo", "tắt đọc thông báo"),
    ),
    ResourceAliases(
      R.string.shortcut_value_system_notifications,
      listOf("kéo thông báo", "mở thanh thông báo"),
    ),
    ResourceAliases(
      R.string.shortcut_value_clipboard_history,
      listOf("bảng nhớ tạm", "mở bảng nhớ tạm", "lịch sử sao chép", "lịch sử clipboard", "clipboard"),
    ),
    ResourceAliases(
      R.string.shortcut_value_copy_last_spoken_phrase,
      listOf("sao chép câu vừa nói", "chép câu vừa đọc", "copy câu vừa nói"),
    ),
    ResourceAliases(
      R.string.shortcut_value_copy_focused,
      listOf("sao chép mục này", "chép mục này", "copy mục này"),
    ),
    ResourceAliases(
      R.string.shortcut_value_copy_full_screen,
      listOf("sao chép cả trang", "copy cả màn hình", "sao chép toàn màn hình"),
    ),
    ResourceAliases(
      R.string.shortcut_value_clear_all_text,
      listOf("xóa hết", "xóa tất cả", "xóa trắng", "clear all"),
    ),
    ResourceAliases(
      R.string.shortcut_value_submit_text,
      listOf("nhấn gửi", "gửi đi"),
    ),
    ResourceAliases(
      R.string.shortcut_value_dictate,
      listOf("nhập giọng nói", "đọc để viết", "gõ bằng giọng nói"),
    ),
    ResourceAliases(
      R.string.shortcut_value_text_editor,
      listOf("trình soạn thảo", "mở soạn thảo", "ghi chú"),
    ),
    ResourceAliases(
      R.string.shortcut_value_granular_editing,
      listOf("sửa văn bản", "chỉnh sửa văn bản"),
    ),

    // Translation, AI descriptions, subtitles
    ResourceAliases(
      R.string.shortcut_value_screen_overview,
      listOf("mô tả màn hình", "màn hình có gì", "trên màn hình có gì", "describe screen"),
    ),
    ResourceAliases(
      R.string.shortcut_value_describe_image,
      listOf("mô tả ảnh", "xem ảnh này", "ảnh này có gì", "describe image"),
    ),
    ResourceAliases(
      R.string.shortcut_value_screen_recognition,
      listOf("nhận diện màn hình", "nhận dạng màn hình"),
    ),
    ResourceAliases(
      R.string.shortcut_value_read_captcha,
      listOf("đọc mã xác nhận", "đọc captcha", "mã xác nhận"),
    ),
    ResourceAliases(
      R.string.shortcut_value_translate_last_spoken_phrase,
      listOf("dịch lại", "dịch câu vừa rồi", "dịch câu vừa nói", "dịch câu này", "translate last"),
    ),
    ResourceAliases(
      R.string.shortcut_value_auto_translate,
      listOf("bật dịch tự động", "tắt dịch tự động", "dịch tự động"),
    ),
    ResourceAliases(
      R.string.shortcut_value_translate_dictation,
      listOf("dịch giọng nói", "dịch nói"),
    ),
    ResourceAliases(
      R.string.shortcut_value_subtitles,
      listOf("bật phụ đề", "tắt phụ đề", "đọc phụ đề", "subtitles"),
    ),

    // Timers, stopwatch, calls, silent mode
    ResourceAliases(
      R.string.shortcut_value_toggle_stopwatch,
      listOf("bấm giờ", "bắt đầu bấm giờ", "dừng bấm giờ", "stopwatch"),
    ),
    ResourceAliases(
      R.string.shortcut_value_pause_resume_stopwatch,
      listOf("tạm dừng bấm giờ", "tiếp tục bấm giờ"),
    ),
    ResourceAliases(
      R.string.shortcut_value_speak_stopwatch_elapsed,
      listOf("đã chạy mấy phút", "thời gian bấm giờ", "xem bấm giờ"),
    ),
    ResourceAliases(
      R.string.shortcut_value_show_countdown_alarms,
      listOf("xem hẹn giờ", "xem báo thức", "còn bao nhiêu phút", "hẹn giờ đang chạy"),
    ),
    ResourceAliases(
      R.string.shortcut_value_answer_call,
      listOf("nghe máy", "nhận cuộc gọi", "bắt máy", "answer call"),
    ),
    ResourceAliases(
      R.string.shortcut_value_toggle_silent_mode,
      listOf("chế độ im lặng", "bật im lặng", "tắt im lặng", "silent mode"),
    ),
    ResourceAliases(
      R.string.shortcut_value_task_assistant,
      listOf("mở trợ lý", "mở trợ lý meridian", "giao việc"),
    ),
  )

  private val directAliases: List<DirectAliases> = listOf(
    DirectAliases(
      ExtendedCommandActions.ACTION_OPEN_NOTIFICATION_LIST,
      listOf("danh sách thông báo", "mở thông báo"),
    ),
    DirectAliases(
      ExtendedCommandActions.ACTION_OPEN_NOTIFICATION_HISTORY,
      listOf("lịch sử thông báo"),
    ),
    DirectAliases(
      ExtendedCommandActions.ACTION_SCREEN_ASSISTANT,
      listOf(
        "trợ lý màn hình",
        "trợ lý điều khiển và mô tả màn hình",
        "trợ lý mô tả màn hình",
        "bật tắt mô tả màn hình trực tiếp",
      ),
    ),
    DirectAliases(
      ExtendedCommandActions.ACTION_LIVE_SCREEN_CONTROL,
      listOf(
        "trợ lý điều khiển điện thoại",
        "trợ lý điều khiển màn hình",
        "bật tắt trợ lý điều khiển điện thoại",
        "bật tắt điều khiển màn hình",
      ),
    ),
    DirectAliases(
      ExtendedCommandActions.ACTION_CAMERA_ASSISTANT,
      listOf("trợ lý mô tả camera", "bật tắt mô tả camera trực tiếp"),
    ),
    DirectAliases(
      ExtendedCommandActions.ACTION_LIVE_RECOGNITION_OPEN,
      listOf("nhận diện trực tiếp", "mở nhận diện", "mở camera nhận diện"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "CURRENCY",
      listOf("đọc tiền", "xem tiền", "nhận diện tiền", "đếm tiền", "soi tiền", "read money"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "QR_BARCODE",
      listOf("quét mã qr", "quét qr", "đọc mã vạch", "quét mã vạch", "scan qr"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "TEXT",
      listOf("đọc chữ", "đọc giấy", "đọc tài liệu", "soi chữ", "read text"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "LIGHT",
      listOf("kiểm tra ánh sáng", "kiểm tra đèn", "xem có đèn không", "đo ánh sáng", "light detector"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "FIND_OBJECT",
      listOf("tìm đồ", "tìm đồ vật", "tìm vật", "find object"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "COLOR",
      listOf("nhận diện màu", "xem màu", "màu gì", "detect color"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "LOTTERY_TICKET",
      listOf("dò vé số", "xem vé số", "đọc vé số"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "GUIDED_PHOTO",
      listOf("chụp ảnh", "chụp hình", "chụp ảnh có hướng dẫn", "take photo"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "SCENES",
      listOf("mô tả xung quanh", "xem xung quanh", "xung quanh có gì"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_LIVE_RECOGNITION_MODE + "PEOPLE",
      listOf("tìm người", "xem có ai không", "nhận diện người"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "FLASHLIGHT",
      listOf("đèn pin", "flashlight"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "WIFI",
      listOf("wifi", "wi-fi"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "BLUETOOTH",
      listOf("bluetooth"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "MOBILE_DATA",
      listOf("dữ liệu di động", "mạng di động", "4g", "5g"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "HOTSPOT",
      listOf("điểm phát sóng", "phát wifi"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "DO_NOT_DISTURB",
      listOf("không làm phiền"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "AUTO_ROTATE",
      listOf("xoay màn hình", "xoay tự động"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "BATTERY_SAVER",
      listOf("tiết kiệm pin"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "AIRPLANE_MODE",
      listOf("chế độ máy bay"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "DARK_THEME",
      listOf("giao diện tối", "chế độ tối"),
    ),
    DirectAliases(
      ExtendedCommandActions.PREFIX_QUICK_CONTROL + "LOCATION",
      listOf("định vị", "gps"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:OPEN_DRAWER",
      listOf("ngăn kéo ứng dụng", "mở ngăn kéo ứng dụng", "danh sách ứng dụng"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:OPEN_LAUNCHER_SETTINGS",
      listOf("cài đặt trình khởi chạy", "cài đặt màn hình chính"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:TIME_AND_BATTERY",
      listOf("giờ và pin", "ngày giờ và pin", "xem giờ và pin"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:TOGGLE_RING_VIBRATE",
      listOf("chế độ rung", "bật rung", "đổ chuông", "chuyển rung chuông"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:SPLIT_SCREEN",
      listOf("chia đôi màn hình", "chia màn hình"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:SYSTEM_SETTINGS",
      listOf("cài đặt điện thoại", "mở cài đặt máy", "cài đặt hệ thống"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:ACCESSIBILITY_SETTINGS",
      listOf("cài đặt trợ năng", "mở trợ năng"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:WIFI_SETTINGS",
      listOf("cài đặt wifi", "mở trang wifi"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:BLUETOOTH_SETTINGS",
      listOf("cài đặt bluetooth", "mở trang bluetooth"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:CURRENT_APP",
      listOf("đang ở ứng dụng nào", "ứng dụng hiện tại"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:CURRENT_APP_INFO",
      listOf("thông tin ứng dụng", "thông tin ứng dụng này"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:VOLUME_LEVELS",
      listOf("mức âm lượng", "xem âm lượng", "đọc âm lượng"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:CAMERA",
      listOf("mở máy ảnh", "mở camera"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:DIALER",
      listOf("mở bàn phím gọi", "mở trình quay số"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:SCREEN_RECORDING",
      listOf("quay màn hình hệ thống"),
    ),
    DirectAliases(
      "DEVICE_COMMAND:QUICK_SHARE",
      listOf("chia sẻ nhanh", "quick share"),
    ),
  )

  /** Appends natural spoken aliases for every value present in [existingValues]. */
  @JvmStatic
  fun entriesFor(
    context: Context,
    existingValues: Set<String>,
  ): List<VoiceCommandMatcher.Entry> {
    val result = mutableListOf<VoiceCommandMatcher.Entry>()
    for (group in resourceAliases) {
      val value = runCatching { context.getString(group.valueResId) }.getOrNull() ?: continue
      if (value !in existingValues) continue
      for (phrase in group.phrases) {
        result.add(VoiceCommandMatcher.Entry(phrase, value))
      }
    }
    for (group in directAliases) {
      val legacyControl = group.value == ExtendedCommandActions.ACTION_LIVE_SCREEN_CONTROL &&
        ExtendedCommandActions.ACTION_SCREEN_ASSISTANT in existingValues
      if (group.value !in existingValues && !legacyControl) continue
      for (phrase in group.phrases) {
        result.add(VoiceCommandMatcher.Entry(phrase, group.value))
      }
    }
    return result
  }
}
