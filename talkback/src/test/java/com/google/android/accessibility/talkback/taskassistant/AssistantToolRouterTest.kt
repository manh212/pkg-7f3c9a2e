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
}
