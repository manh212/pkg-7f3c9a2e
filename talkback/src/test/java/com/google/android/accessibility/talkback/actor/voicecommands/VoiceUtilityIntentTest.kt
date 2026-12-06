package com.google.android.accessibility.talkback.actor.voicecommands

import org.junit.Assert.*
import org.junit.Test

class VoiceUtilityIntentTest {
  @Test fun courtesyWordsAreRemovedOnlyFromControlCommands() {
    assertEquals("mở YouTube", VoiceCommandPoliteness.clean("Bạn hãy mở hộ tôi YouTube nhé"))
    assertEquals("tăng tốc độ", VoiceCommandPoliteness.clean("tăng giúp tôi tốc độ"))
    assertEquals("Nhập mở hộ tôi YouTube nhé", VoiceCommandPoliteness.clean("Nhập mở hộ tôi YouTube nhé"))
    assertEquals("Nhắn cho An tăng giúp tôi tốc độ", VoiceCommandPoliteness.clean("Nhắn cho An tăng giúp tôi tốc độ"))
  }

  @Test fun logExamplesChooseTheActualMeridianFeature() {
    assertEquals(VoiceUtilityIntent.Target.LOGS, VoiceUtilityIntent.parse("Mở nhật ký"))
    assertEquals(VoiceUtilityIntent.Target.LOGS, VoiceUtilityIntent.parse("mở hộ tôi nhật ký gỡ lỗi"))
    assertEquals(VoiceUtilityIntent.Target.SUPPORT_LOG, VoiceUtilityIntent.parse("gửi nhật ký cho nhà phát triển"))
    assertEquals(VoiceUtilityIntent.Target.CALL_RECORDER, VoiceUtilityIntent.parse("Mở ghi âm cuộc gọi"))
    assertEquals(VoiceUtilityIntent.Target.ACCESSIBILITY, VoiceUtilityIntent.parse("bật talkback"))
    assertNull(VoiceUtilityIntent.parse("nhắn cho An mở nhật ký"))
    assertNull(VoiceUtilityIntent.parse("đừng mở nhật ký"))
  }

  @Test fun gestureAssignmentKeepsTheGestureSeparateFromTheAction() {
    val request = VoiceGestureIntent.parse("Tôi muốn cử chỉ vuốt sang trái rồi sang phải ứng dụng gần đây")!!
    assertEquals("vuốt sang trái rồi sang phải", request.gesture)
    assertEquals("ứng dụng gần đây", request.action)
    assertNull(VoiceGestureIntent.parse("nhắn cho An cử chỉ vuốt trái mở ứng dụng gần đây"))
  }
}
