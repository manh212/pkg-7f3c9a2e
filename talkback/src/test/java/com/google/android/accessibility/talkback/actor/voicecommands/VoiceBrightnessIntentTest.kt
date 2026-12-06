package com.google.android.accessibility.talkback.actor.voicecommands

import org.junit.Assert.*
import org.junit.Test

class VoiceBrightnessIntentTest {
  @Test fun brightnessPreservesDestinationAndRelativeAmount() {
    assertEquals(80, VoiceBrightnessIntent.parse("tăng độ sáng lên 80%")!!.absolute)
    assertEquals(-5, VoiceBrightnessIntent.parse("giảm độ sáng đi 5%")!!.delta)
    assertEquals(0, VoiceBrightnessIntent.parse("độ sáng màn hình 0%")!!.absolute)
    assertNotNull(VoiceBrightnessIntent.parse("độ sáng -5%")!!.problem)
    assertNotNull(VoiceBrightnessIntent.parse("độ sáng 101%")!!.problem)
  }

  @Test fun payloadAndScopeCannotBecomeBrightnessChanges() {
    assertNull(VoiceBrightnessIntent.parse("nhắn An tăng độ sáng lên 80%"))
    assertTrue(VoiceCommandScope.cancel("không làm nữa"))
    assertTrue(VoiceCommandScope.negatedAction("đừng mở nhật ký"))
    assertFalse(VoiceCommandScope.negatedAction("nhắn An đừng mở nhật ký"))
    assertNull(VoiceUtilityIntent.parse("mở video nhật ký hành trình trên YouTube"))
  }
}
