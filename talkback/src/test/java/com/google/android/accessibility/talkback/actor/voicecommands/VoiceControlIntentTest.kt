package com.google.android.accessibility.talkback.actor.voicecommands

import org.junit.Assert.*
import org.junit.Test

class VoiceControlIntentTest {
  private val rate = VoiceCommandParameters.PercentKind.SPEECH_RATE

  @Test fun politeWordsDoNotNeedSeparateCommandTemplates() {
    for (command in listOf("tăng tốc", "tăng giúp tốc độ giọng nói", "tăng hộ tôi tốc độ đọc", "tốc độ đọc tăng", "đọc nhanh hơn")) {
      val result = VoiceControlIntent.parse(command)!!
      assertEquals(command, rate, result.kind)
      assertEquals(command, 10, result.delta)
    }
    for (command in listOf("tăng lên", "tăng giúp", "tăng hộ")) {
      assertEquals(command, 10, VoiceControlIntent.parse(command, rate)!!.delta)
    }
    assertNotNull(VoiceControlIntent.parse("tăng giúp")!!.problem)
  }

  @Test fun destinationAndRelativeChangesHaveDifferentMeanings() {
    assertEquals(5, VoiceControlIntent.parse("giảm tốc độ giọng nói xuống 5%")!!.absolute)
    assertEquals(-5, VoiceControlIntent.parse("giảm tốc độ đọc đi 5%")!!.delta)
    assertEquals(150, VoiceControlIntent.parse("tăng tốc độ giọng nói lên 150 phần trăm")!!.absolute)
    assertEquals(5, VoiceControlIntent.parse("tăng âm lượng nhạc thêm năm phần trăm")!!.delta)
    assertEquals(VoiceCommandParameters.PercentKind.MEDIA_VOLUME, VoiceControlIntent.parse("chỉnh âm lượng video về 40%")!!.kind)
  }

  @Test fun payloadsNegationAndAmbiguityCannotChangeSettings() {
    for (command in listOf("nhắn cho An tăng tốc độ lên 150%", "tìm video tăng tốc", "mở tốc độ đọc", "tăng tốc xe lên 50", "tăng tốc độ và xóa tin nhắn")) {
      assertNull(command, VoiceControlIntent.parse(command))
    }
    for (command in listOf("đừng tăng tốc độ", "không giảm âm lượng", "tăng rồi giảm tốc độ", "chỉnh tốc độ và âm lượng 50%", "đặt âm lượng 101%", "đặt tốc độ về 0%")) {
      assertNotNull(command, VoiceControlIntent.parse(command)!!.problem)
    }
  }
}
