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
}
