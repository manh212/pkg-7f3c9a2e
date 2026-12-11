package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantToolRouterTest {

  @Test
  fun routesBasicFileManagerVoiceCommandsToDirectToolCalls() {
    val recent1 = AssistantToolRouter.route(null, "mở các tệp tin gần đây")
    assertTrue(recent1 is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_file_manager/open", (recent1 as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("recent", recent1.arguments.optString("action"))

    val recent2 = AssistantToolRouter.route(null, "mở các tệp gần đây")
    assertTrue(recent2 is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_file_manager/open", (recent2 as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("recent", recent2.arguments.optString("action"))

    val downloads = AssistantToolRouter.route(null, "mở thư mục tải xuống")
    assertTrue(downloads is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_file_manager/open", (downloads as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("tải xuống", downloads.arguments.optString("path"))

    val nested = AssistantToolRouter.route(null, "vào bộ nhớ trong rồi vào thư mục video")
    assertTrue(nested is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_file_manager/open", (nested as AssistantToolRouter.Route.DirectCall).toolId)

    val storage = AssistantToolRouter.route(null, "kiểm tra dung lượng bộ nhớ")
    assertTrue(storage is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_file_manager/storage", (storage as AssistantToolRouter.Route.DirectCall).toolId)

    val wifiOn = AssistantToolRouter.route(null, "bật chép tệp qua wifi")
    assertTrue(wifiOn is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_file_manager/wifi_share", (wifiOn as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("start", wifiOn.arguments.optString("operation"))
  }

  @Test
  fun routesCalculatorLauncherKeyboardAndDocumentTools() {
    val calc = AssistantToolRouter.route(null, "tính 25 nhân 4")
    assertTrue(calc is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:math/basic", (calc as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("25*4", calc.arguments.optString("expression"))

    val launcher = AssistantToolRouter.route(null, "mở cài đặt màn hình chính")
    assertTrue(launcher is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_launcher/open_settings", (launcher as AssistantToolRouter.Route.DirectCall).toolId)

    val braille = AssistantToolRouter.route(null, "chuyển bảng braille")
    assertTrue(braille is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:braille_keyboard/table", (braille as AssistantToolRouter.Route.DirectCall).toolId)

    val docs = AssistantToolRouter.route(null, "xem danh sách tài liệu đã lưu")
    assertTrue(docs is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:documents/list", (docs as AssistantToolRouter.Route.DirectCall).toolId)
  }

  @Test
  fun routesMultiStepFileWorkflowsToAiToolOnlyNotUiAutomation() {
    val chain = AssistantToolRouter.route(
      null,
      "tìm ảnh chụp màn hình mới nhất rồi đọc chữ lưu thành file trong Documents"
    )
    assertEquals(AssistantToolRouter.Route.AiToolOnly, chain)

    val regularApp = AssistantToolRouter.route(null, "mở YouTube")
    assertEquals(AssistantToolRouter.Route.None, regularApp)
  }
  @Test
  fun routesRadioAndTelevisionVoiceCommands() {
    fun call(goal: String, id: String, key: String? = null, value: String? = null) {
      val result = AssistantToolRouter.route(null, goal) as AssistantToolRouter.Route.DirectCall
      assertEquals("tool:meridian_radio/$id", result.toolId)
      if (key != null) assertEquals(value, result.arguments.optString(key))
    }
    call("mở radio", "radio_open", "tab", "radio")
    call("mở tivi", "radio_open", "tab", "tv")
    call("mở VTV3", "radio_play_channel", "query", "VTV3")
    call("nghe đài VOV1", "radio_play_channel", "query", "VOV1")
    call("mở K+", "radio_play_channel", "query", "K+")
    call("tạm dừng radio", "radio_toggle_pause", "action", "pause")
    call("tiếp tục phát tivi", "radio_toggle_pause", "action", "resume")
    call("bắt đầu ghi âm radio", "radio_toggle_record", "action", "start")
    call("dừng ghi âm radio", "radio_toggle_record", "action", "stop")
    call("thêm kênh này vào yêu thích", "radio_toggle_favorite", "action", "add")
    call("bỏ kênh này khỏi yêu thích", "radio_toggle_favorite", "action", "remove")
    call("tắt tivi", "radio_stop")
    call("chuyển sang kênh tivi tiếp theo", "radio_next_channel", "type", "tv")
    call("đổi nguồn phát", "radio_switch_source")
    call("hẹn giờ tắt radio sau 2 tiếng", "radio_sleep_timer", "minutes", "120")
    call("hủy hẹn giờ tắt radio", "radio_sleep_timer", "minutes", "0")
    call("lịch phát sóng VTV1 ngày mai", "radio_schedule_query", "dayOffset", "1")
    call("VTV3 đang chiếu gì", "radio_schedule_query", "query", "VTV3")
    call("tối nay kênh nào chiếu phim", "radio_search_epg", "query", "phim")
    call("nghe trận đấu Việt Nam", "radio_play_football", "query", "Việt Nam")
    call("nghe lại Đọc truyện đêm khuya", "radio_play_replay", "query", "Đọc truyện đêm khuya")
    call("xem danh sách kênh tivi", "radio_list_channels", "scope", "tv")
    assertEquals(AssistantToolRouter.Route.AiToolOnly, AssistantToolRouter.route(null, "báo thức bằng radio lúc 6 giờ"))
    assertEquals(AssistantToolRouter.Route.AiToolOnly, AssistantToolRouter.route(null, "mở VTV3 rồi tắt radio"))
    assertEquals(AssistantToolRouter.Route.None, AssistantToolRouter.route(null, "hẹn giờ tắt sau 30 phút"))
    assertEquals(AssistantToolRouter.Route.None, AssistantToolRouter.route(null, "YouTube đang phát gì"))
    assertEquals(AssistantToolRouter.Route.None, AssistantToolRouter.route(null, "mở YouTube"))
  }

  @Test
  fun routesFullMeridianSmsControlCommands() {
    fun call(goal: String, id: String, key: String? = null, value: String? = null) {
      val result = AssistantToolRouter.route(null, goal) as AssistantToolRouter.Route.DirectCall
      assertEquals("Goal: $goal", "tool:meridian_sms/$id", result.toolId)
      if (key != null) assertEquals("Goal: $goal ($key)", value, result.arguments.optString(key))
    }

    // Đọc tin nhắn tự nhiên (bao gồm "gần đây nhất", "mới", "vừa đến", "hết tin chưa đọc")
    call("đọc tin nhắn gần đây nhất", "read_latest", "limit", "5")
    call("đọc 3 tin nhắn gần đây nhất", "read_latest", "limit", "3")
    call("đọc tin nhắn mới", "read_latest", "limit", "5")
    call("đọc lại tin nhắn vừa đến", "read_latest", "limit", "5")
    call("đọc hết tin nhắn chưa đọc", "read_unread", "limit", "20")
    call("xem tin chưa đọc", "read_unread", "limit", "5")
    call("có tin nhắn gì mới không", "unread_count")
    call("lấy mã OTP gần đây nhất", "get_latest_otp")
    call("đọc tin nhắn của anh Hùng", "read_latest", "sender", "anh Hùng")
    // Lỗi thứ tự regex đã sửa: "đọc tin nhắn của ngân hàng" -> bank_summary
    call("đọc tin nhắn của ngân hàng", "bank_summary", "days", "1")
    call("xem tin nhắn của ngân hàng hôm nay", "bank_summary", "days", "1")
    call("tóm tắt biến động số dư trong 7 ngày qua", "bank_summary", "days", "7")
    // Trả lời tin nhắn gần đây nhất
    call("trả lời tin nhắn gần đây nhất Tôi đang trên đường về", "reply_latest", "body", "Tôi đang trên đường về")
    // Phân loại thông minh & tin quan trọng
    call("đọc tin nhắn nhà mạng", "read_category", "category", "carrier")
    call("đọc 3 tin nhắn khuyến mãi", "read_category", "category", "promo")
    call("đọc tin nhắn cá nhân", "read_category", "category", "personal")
    call("đọc tin nhắn quan trọng", "important_messages")
    // Chặn số / từ khóa / tin bị chặn
    call("chặn số 0901234567", "manage_block", "action", "block_sender")
    call("bỏ chặn số 0901234567", "manage_block", "action", "unblock_sender")
    call("chặn từ khóa quảng cáo", "manage_block", "action", "add_keyword")
    call("bỏ chặn từ khóa quảng cáo", "manage_block", "action", "remove_keyword")
    call("xem danh sách số đã chặn", "manage_block", "action", "list_senders")
    call("xem từ khóa đã chặn", "manage_block", "action", "list_keywords")
    call("đọc tin bị chặn", "manage_block", "action", "list_blocked_messages")
    // Thùng rác tin nhắn
    call("thùng rác tin nhắn có bao nhiêu tin", "manage_trash", "action", "count")
    call("đọc tin trong thùng rác", "manage_trash", "action", "list")
    call("khôi phục tất cả tin trong thùng rác", "manage_trash", "action", "restore_all")
    call("dọn sạch thùng rác tin nhắn", "manage_trash", "action", "empty")
    // Tin nhắn mẫu & tin hẹn giờ & ghim
    call("đọc danh sách tin nhắn mẫu", "manage_templates", "action", "list")
    call("thêm tin nhắn mẫu Tôi đang họp", "manage_templates", "text", "Tôi đang họp")
    call("xem tin nhắn hẹn giờ", "list_scheduled", "action", "list")
    call("hủy tất cả tin nhắn hẹn giờ", "list_scheduled", "action", "cancel_all")
    call("ghim cuộc trò chuyện với mẹ", "pin_thread", "sender", "mẹ")
    call("bỏ ghim tin nhắn của anh Hùng", "pin_thread", "pin", "false")
    // Cài đặt Tin nhắn Meridian
    call("xem cài đặt tin nhắn", "manage_settings", "setting", "all")
    call("bật tự sao chép mã OTP", "manage_settings", "setting", "auto_copy_otp")
    call("tắt đọc lại tin trước khi gửi", "manage_settings", "setting", "read_back")
    call("bật âm báo tin nhắn", "manage_settings", "setting", "sounds")
    call("đặt thời gian hủy gửi 10 giây", "manage_settings", "value", "10")
    call("tự xóa mã OTP sau 7 ngày", "manage_settings", "value", "7")
    call("tắt tự xóa tin khuyến mãi", "manage_settings", "value", "0")
    // Mở mọi tab, mục và hộp thư trong Tin nhắn Meridian
    call("mở quản lý tin nhắn", "open_sms", "mode", "manage")
    call("mở cài đặt tin nhắn", "open_sms", "mode", "settings")
    call("mở thùng rác tin nhắn", "open_sms", "mode", "trash")
    call("mở tin bị chặn", "open_sms", "mode", "blocked")
    call("mở tin nhắn quan trọng", "open_sms", "mode", "important")
    call("mở tin nhắn mẫu", "open_sms", "mode", "templates")
    call("mở tin nhắn hẹn giờ", "open_sms", "mode", "scheduled")
    call("mở biệt danh tin nhắn", "open_sms", "mode", "aliases")
    call("sao lưu tin nhắn", "open_sms", "mode", "backup")
    call("khôi phục tin nhắn", "open_sms", "mode", "restore")
    call("mở hộp thư ngân hàng", "open_sms", "mode", "box_bank")
    call("mở hộp thư nhà mạng", "open_sms", "mode", "box_carrier")
    call("mở hộp thư khuyến mãi", "open_sms", "mode", "box_promo")
    // Ứng dụng bên ngoài không bị chiếm quyền
    assertEquals(AssistantToolRouter.Route.None, AssistantToolRouter.route(null, "nhắn tin cho anh Hùng qua Zalo"))
  }
}
