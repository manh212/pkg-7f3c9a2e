package com.google.android.accessibility.talkback.taskassistant

import android.content.Intent
import android.os.BatteryManager
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantBasicQueriesTest {
  private val now = ZonedDateTime.parse("2026-12-31T23:07:00+07:00[Asia/Ho_Chi_Minh]")
  private fun answer(text: String): String = AssistantBasicQueries.generalAnswer(requireNotNull(AssistantBasicQueries.parse(text)), now)!!

  @Test fun timeQuestionsUseDeviceTimeWithoutAiOrPhraseEnumeration() {
    for (text in listOf("Bây giờ là mấy giờ?", "bây giờ mấy giờ rồi", "Mấy giờ rồi?", "gio la bao nhieu", "Cho tôi hỏi bây giờ là mấy giờ nhé", "Trợ lý ơi, đọc giờ hiện tại giúp tôi")) {
      assertEquals(text, "Bây giờ là 23 giờ 7 phút", answer(text))
    }
    val otherZone = now.withZoneSameInstant(java.time.ZoneId.of("UTC"))
    assertEquals("Bây giờ là 16 giờ 7 phút", AssistantBasicQueries.generalAnswer(AssistantBasicQueries.parse("mấy giờ")!!, otherZone))
  }

  @Test fun dateQueriesHonorRelativeDaysAndYearBoundaries() {
    assertTrue(answer("Hôm nay là thứ mấy?").contains("31 tháng 12 năm 2026"))
    assertTrue(answer("Ngày mai ngày bao nhiêu").contains("1 tháng 1 năm 2027"))
    assertTrue(answer("Ngày tháng hôm qua").contains("30 tháng 12 năm 2026"))
    assertTrue(answer("Đọc ngày giờ hiện tại").startsWith("23 giờ 7 phút,"))
  }

  @Test fun payloadsAndOtherTopicsCannotBeMisclassifiedAsBasicQuestions() {
    for (text in listOf("Nhắn An bây giờ là mấy giờ", "Tìm trên Google mấy giờ rồi", "Mở ứng dụng Đồng hồ", "Đặt báo thức 7 giờ", "Thời tiết ngày mai", "Âm lịch hôm nay ngày bao nhiêu", "Ngày này năm xưa", "Giờ ở London là mấy giờ", "Mã PIN của tôi là bao nhiêu", "2 cộng 3 rồi mở Telegram", "Đừng đọc giờ", "hôm nay ngày mai thứ mấy")) {
      assertNull(text, AssistantBasicQueries.parse(text))
    }
  }

  @Test fun basicArithmeticIsDeterministicAndHandlesInvalidDivision() {
    assertEquals("Kết quả là 5", answer("hai cộng ba bằng bao nhiêu"))
    assertEquals("Kết quả là 0,3", answer("Tính 0,1 + 0,2"))
    assertEquals("Kết quả là -7", answer("âm hai trừ năm"))
    assertEquals("Kết quả là 12", answer("ba nhân với bốn"))
    assertEquals("Không thể chia cho không", answer("hai chia cho không"))
  }

  @Test fun deviceQuestionsRequireUnlockButClockCalendarAndArithmeticDoNot() {
    val context = RuntimeEnvironment.getApplication()
    for (text in listOf("Pin còn bao nhiêu phần trăm", "Máy đang sạc không", "Âm lượng chuông bao nhiêu", "Âm lượng giọng đọc bao nhiêu", "Tốc độ giọng nói bao nhiêu", "Độ sáng màn hình bao nhiêu", "Có mạng không")) {
      val reply = requireNotNull(AssistantBasicQueries.answer(context, text, true, now))
      assertTrue(text, reply.needsUnlock)
      assertTrue(reply.message.contains("mở khóa"))
    }
    assertFalse(AssistantBasicQueries.answer(context, "mấy giờ", true, now)!!.needsUnlock)
    assertFalse(AssistantBasicQueries.answer(context, "hôm nay thứ mấy", true, now)!!.needsUnlock)
    assertFalse(AssistantBasicQueries.answer(context, "2 + 3", true, now)!!.needsUnlock)
  }

  @Test fun batteryAnswersUseFreshSystemDataIncludingChargingAndUnknownValues() {
    val context = RuntimeEnvironment.getApplication()
    context.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED)
      .putExtra(BatteryManager.EXTRA_LEVEL, 45).putExtra(BatteryManager.EXTRA_SCALE, 50)
      .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING))
    assertEquals("Pin 90 phần trăm. Đang sạc", AssistantBasicQueries.answer(context, "pin còn bao nhiêu", false, now)!!.message)
    context.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED)
      .putExtra(BatteryManager.EXTRA_LEVEL, -1).putExtra(BatteryManager.EXTRA_SCALE, 0))
    assertTrue(AssistantBasicQueries.answer(context, "mức pin", false, now)!!.message.startsWith("Chưa đọc được phần trăm pin"))
  }
  @Test fun mixedSpokenArithmeticAndFollowUpsWorkWithoutTheOptionalCalculator() {
    val context = RuntimeEnvironment.getApplication()
    assertEquals("Kết quả là 9", AssistantBasicQueries.answer(context, "mười trừ ba, sau đó cộng hai", false, now)!!.message)
    assertEquals("Kết quả là 27", AssistantBasicQueries.answer(context, "kết quả trước nhân ba", false, now)!!.message)
    assertEquals("Kết quả là 1", AssistantBasicQueries.answer(context, "1/3 + 1/3 + 1/3", false, now)!!.message)
  }

}
