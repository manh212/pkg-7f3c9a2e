package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandChain
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandMatcher
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandMessages
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandPoliteness
import com.google.android.accessibility.talkback.plugins.runtime.OfflineCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AllFiveTiersVoiceAssistantAuditTest {

  @Test
  fun tier1_politenessMatcherChainAndMessagesWorkCleanly() {
    assertEquals("gọi cho anh Hùng", VoiceCommandPoliteness.clean("Hãy gọi cho anh Hùng giúp tôi"))
    assertEquals("nhắn tin cho An", VoiceCommandPoliteness.clean("Vui lòng nhắn tin cho An giúp mình"))
    assertEquals("chụp màn hình", VoiceCommandPoliteness.clean("Làm ơn chụp màn hình giúp tôi"))
    assertEquals("khóa màn hình", VoiceCommandPoliteness.clean("Meridian ơi khóa màn hình nhé"))
    assertEquals("tìm trên Google thời tiết", VoiceCommandPoliteness.clean("Trợ lý ơi tìm trên Google thời tiết giùm tôi"))

    val entries = listOf(
      VoiceCommandMatcher.Entry("đọc từ đầu", "read_from_top"),
      VoiceCommandMatcher.Entry("chụp ảnh màn hình", "take_screenshot"),
      VoiceCommandMatcher.Entry("bật rèm màn hình", "screen_curtain"),
    )
    assertEquals("read_from_top", VoiceCommandMatcher.match("doc tu dau", entries)?.value)
    assertEquals("take_screenshot", VoiceCommandMatcher.match("chup anh man hinh", entries)?.value)

    val chainKw = VoiceCommandChain.Keywords(listOf("rồi", "sau đó"))
    assertEquals(
      listOf("mở zalo", "đọc từ đầu"),
      VoiceCommandChain.split("Mở Zalo rồi đọc từ đầu", chainKw),
    )

    val msgKw = VoiceCommandMessages.Keywords(
      messagePrefixes = listOf("nhắn tin cho", "nhắn cho", "gửi tin nhắn cho", "nhắn tin"),
      describeScreenPrefixes = listOf("gửi mô tả màn hình cho"),
      describeImagePrefixes = listOf("gửi mô tả ảnh cho"),
      appConnectors = listOf("qua", "bằng"),
      zaloNames = listOf("zalo"),
      whatsappNames = listOf("whatsapp"),
      smsNames = listOf("sms", "tin nhắn"),
      textSeparators = listOf("rằng"),
    )
    val parsedMsg = VoiceCommandMessages.parseCommand("nhắn tin cho An qua Zalo", msgKw)
    assertNotNull(parsedMsg)
    assertEquals("An qua Zalo", parsedMsg?.whoAndText)
  }

  @Test
  fun tier2_radioEpgAndChannelRoutingFixesNoLongerSwallowTimeOrVerbs() {
    val cases = listOf(
      "Kênh VOV Giao thông hiện đang phát gì" to ("tool:meridian_radio/radio_schedule_query" to "VOV Giao thông"),
      "Đài VOV1 lúc này đang phát chương trình gì" to ("tool:meridian_radio/radio_schedule_query" to "VOV1"),
      "Xem kênh VTV1 đang phát gì" to ("tool:meridian_radio/radio_schedule_query" to "VTV1"),
      "Nghe xem kênh VOV1 đang phát gì" to ("tool:meridian_radio/radio_schedule_query" to "VOV1"),
      "Mở đài phát thanh VOV1" to ("tool:meridian_radio/radio_play_channel" to "VOV1"),
    )
    for ((utterance, expected) in cases) {
      val route = AssistantToolRouter.route(null, utterance)
      assertTrue("Expected DirectCall for '$utterance' but got $route", route is AssistantToolRouter.Route.DirectCall)
      val call = route as AssistantToolRouter.Route.DirectCall
      assertEquals("Tool mismatch for '$utterance'", expected.first, call.toolId)
      assertEquals("Query mismatch for '$utterance'", expected.second, call.arguments.optString("query"))
    }
    assertEquals(AssistantToolRouter.Route.None, AssistantToolRouter.route(null, "Chuyển sang kênh yêu thích"))
    val favRoute = AssistantToolRouter.route(null, "Xem danh sách kênh yêu thích")
    assertTrue(favRoute is AssistantToolRouter.Route.DirectCall)
    val favCall = favRoute as AssistantToolRouter.Route.DirectCall
    assertEquals("tool:meridian_radio/radio_list_channels", favCall.toolId)
    assertEquals("favorites", favCall.arguments.optString("scope"))
  }

  @Test
  fun tier2_fileManagerDoesNotHijackCommonAppsAndFixesWifiHyphenAndDuplicates() {
    val regularApps = listOf("Mở Zalo", "Mở Messenger", "Mở Camera", "Mở Máy ảnh", "Mở Ảnh", "Mở Ghi âm", "Mở Nhạc")
    for (cmd in regularApps) {
      assertEquals(
        "File manager must NOT hijack '$cmd'",
        AssistantToolRouter.Route.None,
        AssistantToolRouter.route(null, cmd),
      )
    }

    val wifi = AssistantToolRouter.route(null, "Bật chia sẻ tệp qua Wi-Fi")
    assertTrue(wifi is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_file_manager/wifi_share", (wifi as AssistantToolRouter.Route.DirectCall).toolId)

    val dup = AssistantToolRouter.route(null, "Tìm tệp trùng lặp")
    assertTrue(dup is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_file_manager/find_duplicates", (dup as AssistantToolRouter.Route.DirectCall).toolId)
  }

  @Test
  fun tier2_calculatorDoesNotCorruptVietnameseWordXem() {
    assertEquals(AssistantToolRouter.Route.None, AssistantToolRouter.route(null, "Tính xem 10 cộng 5"))
    val calc = AssistantToolRouter.route(null, "Tính 10 cộng 5")
    assertTrue(calc is AssistantToolRouter.Route.DirectCall)
    val call = calc as AssistantToolRouter.Route.DirectCall
    assertTrue(call.toolId == "tool:casio_calculator/calculate" || call.toolId == "tool:math/basic")
    assertEquals("10+5", call.arguments.optString("expression"))
  }

  @Test
  fun tier2_meridianSmsRoutesCoverDirectCallsAndAiToolOnly() {
    val directCases = listOf(
      "Đọc 3 tin nhắn chưa đọc" to "tool:meridian_sms/read_unread",
      "Lấy mã OTP mới nhất" to "tool:meridian_sms/get_latest_otp",
      "Đọc biến động số dư gần nhất" to "tool:meridian_sms/bank_summary",
      "Tìm tin nhắn có từ tiền điện" to "tool:meridian_sms/search_messages",
      "Đánh dấu tất cả tin đã đọc" to "tool:meridian_sms/mark_all_read",
      "Mở hộp thư chưa đọc" to "tool:meridian_sms/open_sms",
    )
    for ((utterance, expectedTool) in directCases) {
      val route = AssistantToolRouter.route(null, utterance)
      assertTrue("Expected DirectCall for '$utterance' but got $route", route is AssistantToolRouter.Route.DirectCall)
      assertEquals(expectedTool, (route as AssistantToolRouter.Route.DirectCall).toolId)
    }
    // Đọc tin gần đây nhất & đọc tin nhắn của ngân hàng đi thẳng vào 1 tầng duy nhất (AssistantToolRouter -> meridian_sms)
    val recentSms = AssistantToolRouter.route(null, "Đọc tin nhắn gần đây nhất") as AssistantToolRouter.Route.DirectCall
    assertEquals("tool:meridian_sms/read_latest", recentSms.toolId)
    val bankSms = AssistantToolRouter.route(null, "Đọc tin nhắn của ngân hàng hôm nay") as AssistantToolRouter.Route.DirectCall
    assertEquals("tool:meridian_sms/bank_summary", bankSms.toolId)
    // Gửi tin cơ bản (SMS/Zalo/Messenger...) nhường gọn cho tầng VoiceCommandMessages, không tạo nhánh trùng
    assertEquals(
      AssistantToolRouter.Route.None,
      AssistantToolRouter.route(null, "Gửi tin nhắn cho anh Hùng bảo tối nay tôi về muộn"),
    )
  }

  @Test
  fun tier3_basicQueriesAndArithmeticWorkAccurately() {
    assertEquals(AssistantBasicQueries.Kind.TIME, AssistantBasicQueries.parse("Bây giờ mấy giờ rồi")?.kind)
    assertEquals(AssistantBasicQueries.Kind.DATE, AssistantBasicQueries.parse("Hôm nay ngày mấy")?.kind)
    assertEquals(AssistantBasicQueries.Kind.BATTERY, AssistantBasicQueries.parse("Pin còn bao nhiêu phần trăm")?.kind)
    assertEquals(AssistantBasicQueries.Kind.MEDIA_VOLUME, AssistantBasicQueries.parse("Âm lượng nhạc bao nhiêu")?.kind)
    assertEquals(AssistantBasicQueries.Kind.BRIGHTNESS, AssistantBasicQueries.parse("Độ sáng màn hình bao nhiêu")?.kind)
    assertEquals(AssistantBasicQueries.Kind.CONNECTION, AssistantBasicQueries.parse("Có kết nối mạng không")?.kind)
    assertEquals("15", AssistantArithmetic.evaluate("10 + 5").decimal().first)
    assertEquals("144", AssistantArithmetic.evaluate("12 * 12").decimal().first)
  }

  @Test
  fun tier4_assistantToolsRegistersAllTenProvidersAndLanguageNormalizationWorks() {
    assertEquals(
      setOf(
        "casio_calculator",
        "meridian_file_manager",
        "meridian_launcher",
        "braille_keyboard",
        "vietnamese_keyboard",
        "meridian_radio",
        "meridian_sms",
        "meridian_phone",
        "meridian_docbao",
        "meridian_music",
      ),
      AssistantTools.PROVIDERS.keys,
    )
    assertEquals("com.audiobook.blind.DocBaoToolProvider", AssistantTools.PROVIDERS["meridian_docbao"])
    assertEquals("com.ngocnhi.meridianmusic.MusicToolProvider", AssistantTools.PROVIDERS["meridian_music"])
    assertTrue(AssistantLanguage.affirmative("Đúng rồi"))
    assertTrue(AssistantLanguage.negative("Không phải"))
    assertTrue(AssistantLanguage.informationQuestion("Hôm nay thứ mấy?"))
  }


  @Test
  fun tier5_offlineCommandParserFixesMediaAndToolDomainGuards() {
    assertEquals(OfflineTaskCommand.Media(false), OfflineTaskCommand.parse("Tạm dừng nhạc"))
    assertEquals(OfflineTaskCommand.Media(true), OfflineTaskCommand.parse("Phát nhạc"))
    assertEquals(OfflineTaskCommand.Media(true), OfflineTaskCommand.parse("Tiếp tục phát nhạc"))

    assertTrue(OfflineCommandParser.isToolDomainCommand("Bật chia sẻ tệp qua Wi-Fi"))
    assertTrue(OfflineCommandParser.isToolDomainCommand("Mở kênh VOV1"))
    assertTrue(OfflineCommandParser.isToolDomainCommand("Kênh VOV Giao thông hiện đang phát gì"))
    assertTrue(OfflineCommandParser.isToolDomainCommand("Đọc tin nhắn chưa đọc"))
    assertTrue(OfflineCommandParser.isToolDomainCommand("Tìm tin nhắn có từ tiền điện"))
    assertNull(OfflineTaskCommand.parse("Mở kênh VOV1"))
    assertNull(OfflineTaskCommand.parse("Tìm tin nhắn có từ tiền điện"))

    assertFalse(OfflineCommandParser.isToolDomainCommand("Mở Zalo"))
    assertEquals(OfflineTaskCommand.Open("Zalo"), OfflineTaskCommand.parse("Mở Zalo"))
    assertEquals(OfflineTaskCommand.Open("Camera"), OfflineTaskCommand.parse("Mở Camera"))
  }
}
