/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.actor.voicecommands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandParametersTest {

  private val keywords =
    VoiceCommandParameters.Keywords(
      volume = listOf("âm lượng"),
      mediaVolume = listOf("âm lượng nhạc"),
      speechRate = listOf("tốc độ đọc"),
      percent = listOf("phần trăm"),
      alarm = listOf("báo thức"),
      countdown = listOf("đếm ngược"),
      hours = listOf("giờ"),
      minutes = listOf("phút"),
      seconds = listOf("giây"),
      times = listOf("lần"),
      yesAnswers = listOf("đúng", "có"),
      increase = listOf("tăng"),
      decrease = listOf("giảm"),
      at = listOf("lúc"),
      dayParts = listOf("sáng", "trưa", "chiều", "tối", "đêm"),
      itemGoTo = listOf("đi tới mục", "tới mục", "đến mục"),
      item = listOf("mục"),
      numberWord = listOf("số"),
    )

  /* The same keywords in English: both languages are always active, on any device language. */
  private val englishKeywords =
    VoiceCommandParameters.Keywords(
      volume = listOf("volume"),
      mediaVolume = listOf("media volume"),
      speechRate = listOf("speech rate"),
      percent = listOf("percent"),
      alarm = listOf("alarm"),
      countdown = listOf("countdown"),
      hours = listOf("hours"),
      minutes = listOf("minutes"),
      seconds = listOf("seconds"),
      times = listOf("times"),
      yesAnswers = listOf("yes"),
      increase = listOf("increase", "raise"),
      decrease = listOf("decrease", "lower"),
      at = listOf("at"),
      dayParts = listOf("am", "pm"),
      itemGoTo = listOf("go to item"),
      item = listOf("item"),
      numberWord = listOf("number"),
    )

  @Test
  fun speechVolumePercent() {
    val bare = VoiceCommandParameters.parsePercent("âm lượng 50", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_VOLUME, bare?.kind)
    assertEquals(50, bare?.value)

    val withWord = VoiceCommandParameters.parsePercent("âm lượng 50 phần trăm", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_VOLUME, withWord?.kind)
    assertEquals(50, withWord?.value)

    val noDiacritics = VoiceCommandParameters.parsePercent("am luong 0", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_VOLUME, noDiacritics?.kind)
    assertEquals(0, noDiacritics?.value)
  }

  @Test
  fun mediaVolumePercentIsNotSpeechVolume() {
    val media = VoiceCommandParameters.parsePercent("âm lượng nhạc 30", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.MEDIA_VOLUME, media?.kind)
    assertEquals(30, media?.value)

    val mediaWithWord = VoiceCommandParameters.parsePercent("âm lượng nhạc 30 phần trăm", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.MEDIA_VOLUME, mediaWithWord?.kind)
  }

  @Test
  fun speechRatePercent() {
    val rate = VoiceCommandParameters.parsePercent("tốc độ đọc 80", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_RATE, rate?.kind)
    assertEquals(80, rate?.value)

    val fast = VoiceCommandParameters.parsePercent("tốc độ đọc 150 phần trăm", keywords)
    assertEquals(150, fast?.value)
  }

  @Test
  fun percentRejectsNonNumbersAndOutOfRange() {
    assertNull(VoiceCommandParameters.parsePercent("âm lượng", keywords))
    assertNull(VoiceCommandParameters.parsePercent("âm lượng to", keywords))
    assertNull(VoiceCommandParameters.parsePercent("âm lượng 150", keywords))
    assertNull(VoiceCommandParameters.parsePercent("tăng âm lượng", keywords))
    assertNull(VoiceCommandParameters.parsePercent("đọc từ đầu", keywords))
  }

  @Test
  fun alarmDurations() {
    assertEquals(300_000L, VoiceCommandParameters.parseDurationMillis("báo thức 5 phút", keywords))
    assertEquals(
      5_400_000L, VoiceCommandParameters.parseDurationMillis("đếm ngược 1 giờ 30 phút", keywords))
    assertEquals(90_000L, VoiceCommandParameters.parseDurationMillis("báo thức 90 giây", keywords))
    assertEquals(
      5_410_000L,
      VoiceCommandParameters.parseDurationMillis("báo thức 1 giờ 30 phút 10 giây", keywords))
    assertEquals(
      300_000L, VoiceCommandParameters.parseDurationMillis("bao thuc 5 phut", keywords))
  }

  @Test fun alarmArithmeticRejectsOverflowAndNegativeDurations() {
    assertNull(VoiceCommandParameters.parseDurationMillis("báo thức 9223372036854775807 giây", keywords))
    assertNull(VoiceCommandParameters.parseDurationMillis("báo thức -5 giây", keywords))
    assertEquals(5000L, VoiceCommandParameters.parseDurationMillis("báo thức sau 5 giây", keywords))
    assertNull(VoiceCommandParameters.parseClockAlarmMillis("đếm ngược 7 giờ", keywords, 0L))
  }

  @Test
  fun alarmDurationRejectsInvalid() {
    assertNull(VoiceCommandParameters.parseDurationMillis("báo thức", keywords))
    assertNull(VoiceCommandParameters.parseDurationMillis("báo thức 0 phút", keywords))
    assertNull(VoiceCommandParameters.parseDurationMillis("báo thức 5", keywords))
    assertNull(VoiceCommandParameters.parseDurationMillis("báo thức 100 giờ", keywords))
    assertNull(VoiceCommandParameters.parseDurationMillis("báo thức 5 phút 5 phút", keywords))
    assertNull(VoiceCommandParameters.parseDurationMillis("báo thức 5 ngày", keywords))
  }

  @Test
  fun repeatCounts() {
    val repeat = VoiceCommandParameters.parseRepeat("cuộn xuống 3 lần", keywords)
    assertEquals("cuon xuong", repeat?.text)
    assertEquals(3, repeat?.count)

    val clamped = VoiceCommandParameters.parseRepeat("mục tiếp theo 25 lần", keywords)
    assertEquals(20, clamped?.count)
  }

  @Test
  fun repeatRejectsNonRepeats() {
    assertNull(VoiceCommandParameters.parseRepeat("cuộn xuống", keywords))
    assertNull(VoiceCommandParameters.parseRepeat("cuộn xuống 1 lần", keywords))
    assertNull(VoiceCommandParameters.parseRepeat("cuộn xuống nhiều lần", keywords))
  }

  @Test
  fun yesAnswers() {
    assertTrue(VoiceCommandParameters.isYesAnswer("đúng", keywords))
    assertTrue(VoiceCommandParameters.isYesAnswer("có", keywords))
    assertTrue(VoiceCommandParameters.isYesAnswer("dung", keywords))
    assertTrue(VoiceCommandParameters.isYesAnswer("co", keywords))
    assertTrue(VoiceCommandParameters.isYesAnswer("Đúng!", keywords))
    assertFalse(VoiceCommandParameters.isYesAnswer("không", keywords))
    assertFalse(VoiceCommandParameters.isYesAnswer("xóa", keywords))
    assertFalse(VoiceCommandParameters.isYesAnswer("", keywords))
  }

  @Test
  fun wordNumberPercent() {
    val fifty = VoiceCommandParameters.parsePercent("âm lượng năm mươi phần trăm", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_VOLUME, fifty?.kind)
    assertEquals(50, fifty?.value)

    val media = VoiceCommandParameters.parsePercent("âm lượng nhạc ba mươi", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.MEDIA_VOLUME, media?.kind)
    assertEquals(30, media?.value)

    val rate = VoiceCommandParameters.parsePercent("tốc độ đọc một trăm hai mươi", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_RATE, rate?.kind)
    assertEquals(120, rate?.value)

    val noDiacritics = VoiceCommandParameters.parsePercent("am luong nam muoi", keywords)
    assertEquals(50, noDiacritics?.value)

    val fifteen = VoiceCommandParameters.parsePercent("âm lượng mười lăm phần trăm", keywords)
    assertEquals(15, fifteen?.value)

    val twentyOne = VoiceCommandParameters.parsePercent("âm lượng hai mươi mốt", keywords)
    assertEquals(21, twentyOne?.value)
  }

  @Test
  fun wordNumberDurations() {
    assertEquals(
      5 * 60_000L, VoiceCommandParameters.parseDurationMillis("báo thức năm phút", keywords)
    )
    assertEquals(
      5_400_000L,
      VoiceCommandParameters.parseDurationMillis("đếm ngược một giờ ba mươi phút", keywords),
    )
    assertEquals(
      45_000L, VoiceCommandParameters.parseDurationMillis("bao thuc bon muoi lam giay", keywords)
    )
    assertEquals(
      7_200_000L, VoiceCommandParameters.parseDurationMillis("báo thức hai giờ", keywords)
    )
  }

  @Test
  fun wordNumberRepeats() {
    val repeat = VoiceCommandParameters.parseRepeat("cuộn xuống ba lần", keywords)
    assertEquals("cuon xuong", repeat?.text)
    assertEquals(3, repeat?.count)

    assertNull(VoiceCommandParameters.parseRepeat("cuộn xuống một lần", keywords))
  }

  @Test
  fun wordNumbersLeaveOtherWordsAlone() {
    // A unit word inside an ordinary phrase is not a parameter without its keyword.
    assertNull(VoiceCommandParameters.parsePercent("mở trang năm", keywords))
    assertNull(VoiceCommandParameters.parseDurationMillis("hẹn giờ năm phút", keywords))
    // A bare "không" is a negation, not the number zero.
    assertNull(VoiceCommandParameters.parsePercent("âm lượng không phần trăm", keywords))
  }

  @Test
  fun wordNumberThousands() {
    val repeat = VoiceCommandParameters.parseRepeat("cuộn xuống một nghìn lần", keywords)
    assertEquals("cuon xuong", repeat?.text)
    assertEquals(20, repeat?.count)

    assertEquals(
      1_500_000L,
      VoiceCommandParameters.parseDurationMillis("báo thức một nghìn năm trăm giây", keywords),
    )
    val twoThousandTwentyFive =
      VoiceCommandParameters.parseRepeat("mở mục hai nghìn hai mươi lăm lần", keywords)
    assertEquals("mo muc", twoThousandTwentyFive?.text)
    assertEquals(20, twoThousandTwentyFive?.count)
    assertEquals(
      1_005_000L,
      VoiceCommandParameters.parseDurationMillis("báo thức một nghìn lẻ năm giây", keywords),
    )
  }

  @Test
  fun relativePercents() {
    val up = VoiceCommandParameters.parseRelativePercent("tăng âm lượng 10", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_VOLUME, up?.kind)
    assertEquals(10, up?.delta)

    val downNoNumber = VoiceCommandParameters.parseRelativePercent("giảm âm lượng nhạc", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.MEDIA_VOLUME, downNoNumber?.kind)
    assertEquals(-10, downNoNumber?.delta)

    val rateWords =
      VoiceCommandParameters.parseRelativePercent("tăng tốc độ đọc hai mươi phần trăm", keywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_RATE, rateWords?.kind)
    assertEquals(20, rateWords?.delta)

    assertNull(VoiceCommandParameters.parseRelativePercent("âm lượng 50", keywords))
    assertNull(VoiceCommandParameters.parseRelativePercent("tăng màn hình 10", keywords))
  }

  @Test
  fun clockAlarms() {
    val morning = atTime(2026, 11, 11, 6, 0)
    assertEquals(
      1 * 3_600_000L,
      VoiceCommandParameters.parseClockAlarmMillis("báo thức lúc 7 giờ sáng", keywords, morning),
    )
    assertEquals(
      90 * 60_000L,
      VoiceCommandParameters.parseClockAlarmMillis(
        "báo thức lúc 7 giờ 30 phút sáng", keywords, morning
      ),
    )
    // Already past today: the same time tomorrow (25 hours from 6:00 to 7:00 next day).
    val evening = atTime(2026, 11, 11, 20, 0)
    assertEquals(
      23 * 3_600_000L,
      VoiceCommandParameters.parseClockAlarmMillis("báo thức lúc 7 giờ tối", keywords, evening),
    )
    // 11 at night is 23:00, three hours after 20:00.
    assertEquals(
      3 * 3_600_000L,
      VoiceCommandParameters.parseClockAlarmMillis("báo thức lúc 11 giờ đêm", keywords, evening),
    )
    assertNull(
      VoiceCommandParameters.parseClockAlarmMillis("báo thức 5 phút", keywords, morning)
    )
    assertNull(
      VoiceCommandParameters.parseClockAlarmMillis("báo thức lúc 25 giờ", keywords, morning)
    )
  }

  @Test
  fun itemNumbers() {
    assertEquals(5, VoiceCommandParameters.parseItemNumber("đi tới mục số 5", keywords))
    assertEquals(5, VoiceCommandParameters.parseItemNumber("đi tới mục 5", keywords))
    assertEquals(12, VoiceCommandParameters.parseItemNumber("mục số mười hai", keywords))
    assertEquals(3, VoiceCommandParameters.parseItemNumber("tới mục số ba", keywords))
    assertNull(VoiceCommandParameters.parseItemNumber("đi tới mục số 0", keywords))
    assertNull(VoiceCommandParameters.parseItemNumber("mục tiêu số 5", keywords))
    assertNull(VoiceCommandParameters.parseItemNumber("cuộn xuống 5 lần", keywords))
  }

  @Test
  fun englishParameters() {
    val percent = VoiceCommandParameters.parsePercent("volume 50 percent", englishKeywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_VOLUME, percent?.kind)
    assertEquals(50, percent?.value)
    val media = VoiceCommandParameters.parsePercent("media volume 30", englishKeywords)
    assertEquals(VoiceCommandParameters.PercentKind.MEDIA_VOLUME, media?.kind)
    assertEquals(300_000L, VoiceCommandParameters.parseDurationMillis("alarm 5 minutes", englishKeywords))
    assertEquals(
      5_400_000L,
      VoiceCommandParameters.parseDurationMillis("countdown 1 hours 30 minutes", englishKeywords),
    )
    val repeat = VoiceCommandParameters.parseRepeat("scroll down 3 times", englishKeywords)
    assertEquals(3, repeat?.count)
    assertEquals("scroll down", repeat?.text)
    assertEquals(5, VoiceCommandParameters.parseItemNumber("go to item number 5", englishKeywords))
    val relative = VoiceCommandParameters.parseRelativePercent("increase volume", englishKeywords)
    assertEquals(VoiceCommandParameters.PercentKind.SPEECH_VOLUME, relative?.kind)
    assertEquals(10, relative?.delta)
  }

  private fun atTime(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
    val calendar = java.util.Calendar.getInstance()
    calendar.set(year, month - 1, day, hour, minute, 0)
    calendar.set(java.util.Calendar.MILLISECOND, 0)
    return calendar.timeInMillis
  }
}
