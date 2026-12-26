package com.google.android.accessibility.talkback.tutorial

import com.google.android.accessibility.talkback.R

object MeridianQuestCatalog {
  val lessons = listOf(
    Lesson("core_touch_safety", "Chạm và mở", listOf(
      LessonStep(Skill.FIND, "Rê một ngón tay trên màn hình để tìm Đồng hồ. Khi nghe tên nút, nhấc tay lên.", "Rê chậm một ngón tay đến khi nghe Đồng hồ."),
      LessonStep(Skill.OPEN, "Bạn đã tìm thấy Đồng hồ. Chạm nhanh hai lần bằng một ngón tay để mở.", "Chạm hai lần liên tiếp ở vị trí thuận tay. Không cần tìm lại nút."),
    )),
    Lesson("core_move", "Vuốt qua các mục", listOf(
      LessonStep(Skill.FORWARD, "Bắt đầu ở Điện thoại. %s để đến Tin nhắn.", "Đặt một ngón tay xuống, vuốt nhanh rồi nhấc tay lên."),
      LessonStep(Skill.LAST, "%s thêm một lần để đến Danh bạ.", "Từ Tin nhắn, vuốt đến mục kế tiếp."),
      LessonStep(Skill.PREVIOUS, "Bây giờ, %s để trở về Tin nhắn.", "Vuốt theo chiều ngược lại để lùi một mục."),
    )),
    Lesson("core_back", "Quay lại và ngắt đọc", listOf(
      LessonStep(Skill.BACK, "Bạn đang ở trang mẫu. %s để quay lại bài học.", "Lệnh Quay lại chỉ đóng trang mẫu đang mở."),
      LessonStep(Skill.STOP, "Khi nghe đoạn văn, %s để ngắt lời đọc.", "Chọn Nghe đoạn văn mẫu rồi chạm nhanh hai lần để thử lại."),
    )),
    Lesson("core_up_down_unified", "Vuốt theo ngữ cảnh", listOf(
      LessonStep(Skill.LETTER, "Trên dòng chữ, %s để nghe ký tự tiếp theo.", "Tìm dòng Hẹn lúc ba giờ rồi dùng cử chỉ vừa nghe."),
      LessonStep(Skill.SLIDER, "Trên thanh âm lượng mẫu, %s để tăng một mức.", "Tìm thanh trượt rồi tăng từ 50 lên 60 phần trăm."),
      LessonStep(Skill.PIN, "Trên tin nhắn của Minh, %s để chọn Ghim.", "Nghe tên Ghim rồi chạm nhanh hai lần vào màn hình."),
      LessonStep(Skill.ANSWER, "Lan đang gọi trong bài tập. %s để chọn Trả lời.", "Nghe Trả lời rồi chạm nhanh hai lần. Đây là cuộc gọi mẫu."),
      LessonStep(Skill.WORD, "Đang đọc theo ký tự. %s để đổi công cụ đọc sang Từ.", "Đổi công cụ đọc, sau đó bạn có thể nghe từng từ."),
    )),
    Lesson("core_read", "Đọc liên tục", listOf(
      LessonStep(Skill.READ, "Chọn đoạn văn bên dưới. %s để đọc liên tục từ đó.", "Chạm vào đoạn văn, nhấc tay rồi dùng lệnh đọc từ mục đang chọn."),
    )),
    Lesson("core_menu", "Mở menu Meridian", listOf(
      LessonStep(Skill.MENU, "%s để mở menu Meridian trong bài tập.", "Menu tập hợp các lệnh thường dùng của Meridian."),
      LessonStep(Skill.DISMISS, "Bạn đã mở menu. %s để đóng menu và kết thúc bài học.", "Dùng lệnh Quay lại như ở bài ba."),
    )),
  )
  val settingsTourTopics: List<SettingsTourTopic> =
    listOf(
      SettingsTourTopic("tts", R.string.mtut_tour_voice),
      SettingsTourTopic("speech", R.string.mtut_tour_reading_content),
      SettingsTourTopic("navigation", R.string.mtut_tour_navigation),
      SettingsTourTopic("commands", R.string.mtut_tour_commands),
      SettingsTourTopic("input_settings", R.string.mtut_tour_input),
      SettingsTourTopic("selector_menu", R.string.mtut_tour_selector_menu),
      SettingsTourTopic("sound_and_vibration", R.string.mtut_tour_sound),
      SettingsTourTopic("notifications", R.string.mtut_tour_notifications),
      SettingsTourTopic("typing", R.string.mtut_tour_typing),
      SettingsTourTopic("call", R.string.mtut_tour_calls),
      SettingsTourTopic("screen_info", R.string.mtut_tour_ai),
      SettingsTourTopic("tools", R.string.mtut_tour_tools),
      SettingsTourTopic("profiles", R.string.mtut_tour_profiles),
      SettingsTourTopic("advanced", R.string.mtut_tour_backup),
      SettingsTourTopic("keyboard_store", R.string.mtut_tour_store),
    )

}
