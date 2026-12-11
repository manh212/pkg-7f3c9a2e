package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneToolRouterTest {
  @Test
  fun routesLiveCallControlCommandsToDirectCalls() {
    val answer = AssistantToolRouter.route(null, "nghe máy")
    assertTrue(answer is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/answer_call", (answer as AssistantToolRouter.Route.DirectCall).toolId)

    val answerAlt = AssistantToolRouter.route(null, "trả lời cuộc gọi giúp tôi")
    assertTrue(answerAlt is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/answer_call", (answerAlt as AssistantToolRouter.Route.DirectCall).toolId)

    val reject = AssistantToolRouter.route(null, "từ chối cuộc gọi")
    assertTrue(reject is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/reject_call", (reject as AssistantToolRouter.Route.DirectCall).toolId)

    val rejectSms = AssistantToolRouter.route(null, "từ chối cuộc gọi và nhắn tôi đang họp")
    assertTrue(rejectSms is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/reject_call", (rejectSms as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("tôi đang họp", rejectSms.arguments.optString("sms_body"))

    val end = AssistantToolRouter.route(null, "cúp máy")
    assertTrue(end is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/end_call", (end as AssistantToolRouter.Route.DirectCall).toolId)

    val speakerOn = AssistantToolRouter.route(null, "bật loa ngoài")
    assertTrue(speakerOn is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/set_speaker", (speakerOn as AssistantToolRouter.Route.DirectCall).toolId)
    assertTrue(speakerOn.arguments.optBoolean("enabled"))

    val speakerOff = AssistantToolRouter.route(null, "tắt loa ngoài")
    assertTrue(speakerOff is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/set_speaker", (speakerOff as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals(false, speakerOff.arguments.optBoolean("enabled"))

    val muteOn = AssistantToolRouter.route(null, "tắt micro")
    assertTrue(muteOn is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/set_mute", (muteOn as AssistantToolRouter.Route.DirectCall).toolId)
    assertTrue(muteOn.arguments.optBoolean("muted"))

    val muteOff = AssistantToolRouter.route(null, "bật micro")
    assertTrue(muteOff is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/set_mute", (muteOff as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals(false, muteOff.arguments.optBoolean("muted"))

    val status = AssistantToolRouter.route(null, "ai đang gọi đến")
    assertTrue(status is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/call_status", (status as AssistantToolRouter.Route.DirectCall).toolId)

    val waiting = AssistantToolRouter.route(null, "giữ máy này và nghe cuộc gọi chờ")
    assertTrue(waiting is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/call_waiting", (waiting as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("hold_and_answer", waiting.arguments.optString("action"))

    val swap = AssistantToolRouter.route(null, "đổi cuộc gọi")
    assertTrue(swap is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/call_waiting", (swap as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("swap", swap.arguments.optString("action"))

    val merge = AssistantToolRouter.route(null, "gộp cuộc gọi")
    assertTrue(merge is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/call_waiting", (merge as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("merge", merge.arguments.optString("action"))

    val recStart = AssistantToolRouter.route(null, "ghi âm cuộc gọi")
    assertTrue(recStart is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/toggle_recording", (recStart as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("start", recStart.arguments.optString("action"))

    val recStop = AssistantToolRouter.route(null, "dừng ghi âm cuộc gọi")
    assertTrue(recStop is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/toggle_recording", (recStop as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("stop", recStop.arguments.optString("action"))
  }

  @Test
  fun routesHistoryContactsOpenAndConfirmablePhoneCommands() {
    val missed = AssistantToolRouter.route(null, "có ai gọi nhỡ hôm nay không")
    assertTrue(missed is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/missed_calls", (missed as AssistantToolRouter.Route.DirectCall).toolId)
    assertTrue(missed.arguments.optBoolean("today_only"))

    val history = AssistantToolRouter.route(null, "xem lịch sử cuộc gọi của Mẹ")
    assertTrue(history is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/call_history", (history as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("Mẹ", history.arguments.optString("query"))

    val contacts = AssistantToolRouter.route(null, "tìm số điện thoại của Minh")
    assertTrue(contacts is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/search_contacts", (contacts as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("Minh", contacts.arguments.optString("query"))

    val openSettings = AssistantToolRouter.route(null, "mở cài đặt điện thoại")
    assertTrue(openSettings is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/open_phone", (openSettings as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("settings", openSettings.arguments.optString("tab"))

    val openFake = AssistantToolRouter.route(null, "mở cuộc gọi giả")
    assertTrue(openFake is AssistantToolRouter.Route.DirectCall)
    assertEquals("tool:meridian_phone/open_phone", (openFake as AssistantToolRouter.Route.DirectCall).toolId)
    assertEquals("fake", openFake.arguments.optString("tab"))

    assertEquals(AssistantToolRouter.Route.AiToolOnly, AssistantToolRouter.route(null, "gọi cho Mẹ"))
    assertEquals(AssistantToolRouter.Route.AiToolOnly, AssistantToolRouter.route(null, "gọi lại cuộc gọi nhỡ"))
    assertEquals(AssistantToolRouter.Route.AiToolOnly, AssistantToolRouter.route(null, "chặn số vừa gọi"))
    assertEquals(AssistantToolRouter.Route.AiToolOnly, AssistantToolRouter.route(null, "hẹn cuộc gọi giả sau 2 phút"))
    assertEquals(AssistantToolRouter.Route.None, AssistantToolRouter.route(null, "gọi món phở bò"))
    assertEquals(AssistantToolRouter.Route.None, AssistantToolRouter.route(null, "gọi xe grab về nhà"))
  }
}
