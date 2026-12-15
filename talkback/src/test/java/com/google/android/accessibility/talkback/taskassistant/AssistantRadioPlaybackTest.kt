package com.google.android.accessibility.talkback.taskassistant

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AssistantRadioPlaybackTest {
  @Test fun idleRadioRepliesRemainSilentForBothOldAndNewPlugins() {
    for (tool in listOf("radio_stop", "radio_toggle_pause", "radio_now_playing")) {
      val key = "tool:meridian_radio/$tool"
      val oldReply = JSONObject().put("status", "error").put("message", "Hiện chưa có kênh nào đang phát.")
      AssistantRadioPlayback.normalize(key, oldReply)
      assertEquals("success", oldReply.getString("status"))
      assertEquals("", oldReply.getString("message"))
      assertTrue(AssistantRadioPlayback.isSilent(key, oldReply))
      assertTrue(AssistantRadioPlayback.isSilent(key,
        JSONObject().put("message", "").put("data", JSONObject().put("radio_playback", "idle"))))
    }
  }

  @Test fun realRadioFeedbackAndUnrelatedToolsAreNotSilenced() {
    val key = "tool:meridian_radio/radio_now_playing"
    for (speech in listOf("Đang phát VOV1.", "Đã tạm dừng VOV1.", "Đang ghi âm theo lịch: VOV1")) {
      val reply = JSONObject().put("message", speech)
      assertFalse(AssistantRadioPlayback.isSilent(key, reply))
      AssistantRadioPlayback.normalize(key, reply)
      assertEquals(speech, reply.getString("message"))
    }
    val detail = "Hiện không có kênh Radio hay Truyền hình nào đang phát"
    assertFalse(AssistantRadioPlayback.isSilent("tool:meridian_music/music_play_pause",
      JSONObject().put("message", detail)))
    assertTrue(AssistantRadioPlayback.silenceLegacyShortcut("meridian_radio", "announce_now_playing", detail))
    assertFalse(AssistantRadioPlayback.silenceLegacyShortcut("meridian_music", "announce_now_playing", detail))
  }

  @Test fun namedMusicTransportCannotFallThroughToRadioAndExplicitRadioCanStillStart() {
    for ((phrase, action) in listOf(
      "Tạm dừng phát nhạc" to "pause", "Tạm dừng bài hát" to "pause",
      "Phát nhạc" to "play", "Tiếp tục nghe nhạc" to "play",
    )) {
      val route = AssistantToolRouter.route(null, phrase) as AssistantToolRouter.Route.DirectCall
      assertEquals("tool:meridian_music/music_play_pause", route.toolId)
      assertEquals(action, route.arguments.getString("action"))
    }
    val radio = AssistantToolRouter.route(null, "Phát radio") as AssistantToolRouter.Route.DirectCall
    assertEquals("tool:meridian_radio/radio_toggle_pause", radio.toolId)
    assertTrue(radio.arguments.getBoolean("start_if_idle"))
    val paused = AssistantToolRouter.route(null, "Tạm dừng radio") as AssistantToolRouter.Route.DirectCall
    assertEquals("pause", paused.arguments.getString("action"))
    assertFalse(paused.arguments.has("start_if_idle"))
  }
}
