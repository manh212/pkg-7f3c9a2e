package com.google.android.accessibility.talkback.aitts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class DongLaoTtsBetaTest {
  @Test
  fun validPlaybackParametersRejectNonFiniteAndNonPositiveValues() {
    assertTrue(DongLaoTtsBeta.validPlaybackParameters(1.5f, 1.0f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(0f, 1.0f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(-1f, 1.0f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(Float.NaN, 1.0f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(1.0f, Float.POSITIVE_INFINITY))
  }

  @Test
  fun boundedPlaybackParameterClampsToSafeRange() {
    assertEquals(0.5f, DongLaoTtsBeta.boundedPlaybackParameter(0.1f), 0f)
    assertEquals(1.5f, DongLaoTtsBeta.boundedPlaybackParameter(1.5f), 0f)
    assertEquals(2.0f, DongLaoTtsBeta.boundedPlaybackParameter(4.0f), 0f)
  }

  @Test
  fun tempoParameterSupportsExtendedRateAndPitchRange() {
    assertEquals(0.1f, DongLaoTtsBeta.tempoParameter(0.01f), 0f)
    assertEquals(4.5f, DongLaoTtsBeta.tempoParameter(4.5f), 0f)
    assertEquals(8.0f, DongLaoTtsBeta.tempoParameter(12.0f), 0f)
  }

  @Test
  fun splitTextPreservesSurrogatePairs() {
    val chunks = DongLaoTtsBeta.splitText("😀".repeat(401))
    assertEquals(listOf(160, 160, 81), chunks.map { it.codePointCount(0, it.length) })
    assertEquals("😀".repeat(401), chunks.joinToString(""))
  }

  @Test
  fun splitTextForPlaybackKeepsShortTextIntactAndSplitsLongTextEarly() {
    val shortText = "Cài đặt hệ thống."
    assertEquals(listOf(shortText), DongLaoTtsBeta.splitTextForPlayback(shortText))

    val longText = "Bạn có một tin nhắn mới từ ngân hàng, số dư tài khoản vừa thay đổi hai triệu đồng lúc mười giờ sáng nay."
    val chunks = DongLaoTtsBeta.splitTextForPlayback(longText)
    assertTrue(chunks.size >= 2)
    assertTrue(chunks[0].codePointCount(0, chunks[0].length) in 18..64)
    assertEquals(longText, chunks.joinToString(""))
  }

  @Test
  fun audioCacheStoresEvictsAndBoundsEntries() {
    val cache = DongLaoAudioCache(maxBytes = 100)
    val a = ShortArray(30) { it.toShort() }
    val b = ShortArray(30) { (it + 10).toShort() }
    cache.put("bich-tinh", "Cài đặt.", a)
    assertArrayEquals(a, cache.get("bich-tinh", "Cài đặt."))
    assertNull(cache.get("other-voice", "Cài đặt."))
    cache.put("bich-tinh", "Quay lại.", b)
    assertNull(cache.get("bich-tinh", "Cài đặt."))
    assertNotNull(cache.get("bich-tinh", "Quay lại."))
    assertFalse(DongLaoAudioCache.isCacheableText("a".repeat(121)))
  }

  @Test
  fun interruptionsReuseHealthyTracksAndRealFailuresDiscardThem() {
    assertFalse(DongLaoTtsBeta.discardTrack(true, true, false))
    assertFalse(DongLaoTtsBeta.discardTrack(false, false, false))
    assertTrue(DongLaoTtsBeta.discardTrack(true, true, true))
    assertTrue(DongLaoTtsBeta.discardTrack(false, true, false))
    assertEquals(48000, DongLaoTtsBeta.preferredRate("48000"))
    assertEquals(24000, DongLaoTtsBeta.preferredRate("44100"))
    assertEquals(24000, DongLaoTtsBeta.preferredRate(null))
  }

  @Test
  fun streamedAudioMatchesWholeSignalAtEveryBoundary() {
    val input = ShortArray(8501) { ((it * 2347) % 65536 - 32768).toShort() }
    for (rate in listOf(24000, 48000)) {
      val whole = DongLaoPcmOutput(rate).process(input, true)
      val converter = DongLaoPcmOutput(rate)
      var actual = shortArrayOf()
      var offset = 0
      for (end in listOf(1, 2, 15, 16, 17, 120, 1560, 3480, 5400, 8499, 8501)) {
        actual += converter.process(input.copyOfRange(offset, end), false)
        offset = end
      }
      actual += converter.process(shortArrayOf(), true)
      assertEquals(input.size * (rate / 24000), actual.size)
      assertArrayEquals(whole, actual)
      assertTrue(actual.all { kotlin.math.abs(it.toInt()) <= 32400 })
      assertTrue(converter.peaksLimited > 0)
    }
  }

  @Test
  fun firstBurstPlaysWithoutWaitingForAnotherDecoderFrame() {
    val input = ShortArray(1560) { 14000 }
    for (rate in listOf(24000, 48000)) {
      val output = DongLaoPcmOutput(rate)
      val first = output.process(input, false)
      assertTrue(first.size >= rate * 64 / 1000)
      assertEquals(0, first.first().toInt())
      assertEquals(14000, first[rate / 200].toInt())
      assertTrue(first.drop(rate / 100).all { it.toInt() == 14000 })
      assertTrue(input.all { it.toInt() == 14000 })
      assertEquals(0L, output.peaksLimited)
    }
  }

  @Test
  fun upsamplingPreservesSpeechBandPitchAndLevel() {
    for (frequency in listOf(200, 1000, 4000, 8000, 9500)) {
      val step = 2 * Math.PI * frequency / 48000.0
      val signal = ShortArray(4800) { Math.round(16000 * Math.sin(2 * it * step)).toShort() }
      val output = DongLaoPcmOutput(48000).process(signal, true)
      assertEquals(9600, output.size)
      var squaredError = 0.0
      for (i in 480 until 9120) {
        val delta = output[i] - 16000 * Math.sin(i * step)
        squaredError += delta * delta
      }
      assertTrue("frequency=$frequency", Math.sqrt(squaredError / 8640) < 25.0)
    }
  }

  @Test
  fun shortTailAndSilenceNeverLeakIntoNextUtterance() {
    for (n in 0..33) {
      val stream = DongLaoPcmOutput(48000)
      val head = stream.process(ShortArray(n) { Short.MAX_VALUE }, false)
      val tail = stream.process(shortArrayOf(), true)
      assertEquals(2 * n, head.size + tail.size)
      assertEquals(n.toLong(), stream.inputAtRail)
      assertArrayEquals(ShortArray(128), DongLaoPcmOutput(48000).process(ShortArray(64), true))
    }
  }

  @Test
  fun diagnosticsSeparateCacheHitsAndFreshSynthesis() {
    val stats = DongLaoPlaybackStats()
    stats.track(48000, 1, false)
    stats.track(48000, 1, true)
    stats.start("GGUF", true, 5, 3808)
    stats.start("GGUF", false, 134, 3088)
    stats.finish(true, false, 2, -1)
    val report = stats.snapshot()
    assertTrue(report.contains("created=1 reused=1 interrupted=1 failures=0 underrunDelta=2"))
    assertTrue(report.contains("synthesized: n=1 p50=134"))
    assertTrue(report.contains("cache: n=1 p50=5"))
  }

  @Test
  fun signalDiagnosticsDistinguishMissingSilentAndWrittenSamples() {
    val stats = DongLaoPlaybackStats()
    val signal = DongLaoPlaybackStats.Signal()
    signal.source.add(shortArrayOf(0, Short.MIN_VALUE, 0), 1, 1)
    signal.afterTempo.add(ShortArray(6), 0, 6)
    stats.record("GGUF", false, signal, 0.5f, 0L, 2, true)
    val report = stats.snapshot()
    assertTrue(report.contains("GGUF fresh source=1/32768/32768 tempo=6/0/0 written=0/0/0"))
    assertTrue(report.contains("played=0 volume=0.5 deviceType=2 interrupted=true"))
    val pcm = shortArrayOf(3000, -3000, 0, 0)
    signal.written.add(pcm, 0, 1)
    signal.written.add(pcm, 1, 3)
    assertEquals("4/3000/2121", signal.written.describe())
    repeat(6) { stats.record("ONNX", true, signal, 1f, it.toLong(), 2, false) }
    val updated = stats.snapshot()
    assertFalse(updated.contains("GGUF fresh"))
    assertTrue(updated.indexOf("played=5") < updated.indexOf("played=0"))
  }

  @Test fun speechClarityIsContinuousAndDoesNotDelayTheFirstBlock() {
    val input = ShortArray(7680) { (31000 * Math.sin(it * Math.PI / 3)).toInt().toShort() }
    for (rate in listOf(24000, 48000)) {
      val whole = DongLaoPcmOutput.forSpeech(rate).process(input, true)
      val stream = DongLaoPcmOutput.forSpeech(rate)
      val first = stream.process(input.copyOfRange(0, 1560), false)
      assertTrue(first.size >= rate * 64 / 1000)
      assertEquals(0, first.first().toInt())
      assertArrayEquals(whole, first + stream.process(input.copyOfRange(1560, input.size), true))
      assertEquals(input.size * (rate / 24000), whole.size)
      assertTrue(whole.all { kotlin.math.abs(it.toInt()) <= 32400 })
      assertArrayEquals(ShortArray(rate / 100), DongLaoPcmOutput.forSpeech(rate).process(ShortArray(240), true))
    }
  }

  @Test fun speechFilterLiftsPresenceAndLimitsSibilance() {
    fun gain(frequency: Int): Double {
      val input = ShortArray(4800) { (8000 * Math.sin(it * frequency * Math.PI / 12000)).toInt().toShort() }
      val output = DongLaoPcmOutput.forSpeech(24000).process(input, true)
      fun energy(x: ShortArray) = (480 until x.size).sumOf { x[it].toDouble() * x[it] }
      return 10 * Math.log10(energy(output) / energy(input))
    }
    assertTrue(gain(30) < -4.0)
    assertTrue(gain(60) in -1.2..0.0)
    assertTrue(gain(250) in -0.1..0.1)
    assertTrue(gain(3800) in 2.8..4.0)
    assertTrue(gain(6500) in 1.5..2.8)
    assertTrue(gain(9000) in 1.8..3.2)
  }

  @Test
  fun adjacentSkipsSensitiveAndUnboundedLabels() {
    assertTrue(DongLaoAhead.eligible("Cài đặt, nút"))
    for (label in listOf("", " ", "OTP", "Mật khẩu", "Mã xác minh", "Tin nhắn 123",
        "***", "a@example.org", "a".repeat(65))) {
      assertFalse(label, DongLaoAhead.eligible(label))
    }
  }

  @Test
  fun adjacentRequiresExactVoiceLabelModelAndRevisionBeforeExpiry() {
    val prediction = DongLaoAhead("kim-vi", "Trở lại", 1L, 2L, 100L)
    val samples = shortArrayOf(10, -10)
    assertNull(prediction.match("sha", "kim-vi", "Trở lại", 2L, 101L))
    prediction.complete("sha", samples)
    assertArrayEquals(samples, prediction.match("sha", "kim-vi", "Trở lại", 2L, 8099L))
    assertNull(prediction.match("other", "kim-vi", "Trở lại", 2L, 101L))
    assertNull(prediction.match("sha", "other", "Trở lại", 2L, 101L))
    assertNull(prediction.match("sha", "kim-vi", "Trở về", 2L, 101L))
    assertNull(prediction.match("sha", "kim-vi", "Trở lại", 3L, 101L))
    assertNull(prediction.match("sha", "kim-vi", "Trở lại", 2L, 8100L))
  }

  @Test
  fun lookaheadOnlyCountsFullyPlayedChunksAcrossHeadWrap() {
    val cursor = DongLaoPlaybackCursor(-100)
    assertEquals(0L, cursor.append(100, 5))
    assertEquals(100L, cursor.append(200, 7))
    assertEquals(0, cursor.completed(-1))
    assertEquals(5, cursor.completed(0))
    assertEquals(5, cursor.completed(199))
    assertEquals(300L, cursor.append(50, 3))
    assertEquals(12, cursor.completed(200))
    assertEquals(12, cursor.completed(249))
    assertEquals(15, cursor.completed(250))
    assertEquals(350L, cursor.end())
  }

  @Test
  fun diagnosticsDistinguishPredictedStartsFromUnusedPredictions() {
    val stats = DongLaoPlaybackStats()
    stats.prepared()
    stats.prepared()
    stats.usedPrediction(12L)
    stats.stopped(4L)
    stats.nextChunk(20L)
    stats.nextChunk(0L)
    val report = stats.snapshot()
    assertTrue(report.contains("Adjacent prepared=2 used=1 transitions=2 buffered=1"))
    assertTrue(report.contains("adjacent: n=1 p50=12 p90=12"))
    assertTrue(report.contains("Cancel to worker exit (ms): n=1 p50=4 p90=4"))
  }

  @Test
  fun deliveryRejectsAnInterruptedCaller() {
    var count = 0
    val delivery = DongLaoGgufRuntime.Delivery({ true }, { count++ })
    Thread.currentThread().interrupt()
    val failure = try {
      runCatching { delivery.onAudio(shortArrayOf(1)) }.exceptionOrNull()
    } finally {
      Thread.interrupted()
    }
    assertTrue(failure is InterruptedException)
    assertEquals(0, count)
  }

  @Test
  fun diagnosticsSeparateVoiceLengthAndInterruptedPlayback() {
    val stats = DongLaoPlaybackStats()
    stats.fresh(false, 24, 1f, 100)
    stats.fresh(true, 24, 1f, 120)
    stats.fresh(true, 25, 1.5f, 200)
    stats.finish(true, false, 4, -1)
    stats.finish(false, false, 2, 1)
    stats.finish(false, true, 1, -1)
    val report = stats.snapshot()
    assertTrue(report.contains("preset <=24 chars (ms): n=1 p50=100"))
    assertTrue(report.contains("clone <=24 chars (ms): n=1 p50=120"))
    assertTrue(report.contains("clone >24 chars (ms): n=1 p50=200"))
    assertTrue(report.contains("Last fresh rate (%)=150"))
    assertTrue(report.contains("Underruns finished=2 over 1 interrupted=4 over 1"))
  }

  @Test
  fun nativeDeliveryRechecksTheActiveJobBeforeEveryBlock() {
    var active = true
    var count = 0
    val delivery = DongLaoGgufRuntime.Delivery({ active }, { count++ })
    delivery.onAudio(shortArrayOf(12))
    active = false
    assertFalse(delivery.isActive())
    assertTrue(runCatching { delivery.onAudio(shortArrayOf(30)) }.exceptionOrNull() is InterruptedException)
    assertEquals(1, count)
  }

  @Test
  fun checkpointIsBoundToDeviceAndPack() {
    val cache = DongLaoGgufRuntime.TuningCheckpoint("device", "pack")
    val state = "8 4 screen 79 -1 0 0 9040"
    val saved = cache.encode(state)
    assertEquals(state, DongLaoGgufRuntime.TuningCheckpoint("device", "pack").decode(saved))
    assertNull(DongLaoGgufRuntime.TuningCheckpoint("other", "pack").decode(saved))
    assertNull(DongLaoGgufRuntime.TuningCheckpoint("device", "updated").decode(saved))
  }

  @Test
  fun damagedCheckpointDoesNotReplaceColdStart() {
    val cache = DongLaoGgufRuntime.TuningCheckpoint("device", "pack")
    val saved = cache.encode("8 4 done 254 -1")
    assertNull(cache.decode(null))
    assertNull(cache.decode(""))
    assertNull(cache.decode(cache.encode("")))
    assertNull(cache.decode(saved.dropLast(1)))
    assertNull(cache.decode(saved.replace("254", "255")))
    assertNull(cache.decode(cache.encode("1".repeat(8193))))
  }

  @Test
  fun tuningResumesAfterACompletedSliceAndStopsAfterValidation() {
    val schedule = DongLaoGgufRuntime.TuningSchedule()
    repeat(12) { assertEquals(120, schedule.delayAfter(2)) }
    assertEquals(300, schedule.delayAfter(1))
    assertEquals(600, schedule.delayAfter(1))
    assertEquals(120, schedule.delayAfter(2))
    assertEquals(300, schedule.delayAfter(1))
    assertFalse(schedule.finished)
    assertEquals(0, schedule.delayAfter(0))
    assertTrue(schedule.finished)
    assertEquals(0, schedule.delayAfter(2))
  }

  @Test
  fun liveReviewResumesOnlySuccessfulTuningAndKeepsBackoff() {
    val schedule = DongLaoGgufRuntime.TuningSchedule()
    assertEquals(0, schedule.delayAfter(0))
    schedule.requestReview()
    assertFalse(schedule.finished)
    assertEquals(300, schedule.delayAfter(1))
    schedule.requestReview()
    assertEquals(600, schedule.delayAfter(1))
    assertEquals(120, schedule.delayAfter(2))
    assertEquals(0, schedule.delayAfter(-1))
    schedule.requestReview()
    assertTrue(schedule.finished)
    assertEquals(0, schedule.delayAfter(2))
  }

  @Test
  fun busyInputBoundsRetriesButAllowsLaterSpeechToResumeTuning() {
    val schedule = DongLaoGgufRuntime.TuningSchedule()
    repeat(4) { assertTrue(schedule.delayAfter(1) > 0) }
    assertEquals(0, schedule.delayAfter(1))
    assertFalse(schedule.finished)
    assertEquals(120, schedule.delayAfter(2))
    assertEquals(0, schedule.delayAfter(-1))
    assertTrue(schedule.finished)
  }

  @Test
  fun playbackDrainChecksTheLastFramesWithoutPollingThroughoutSpeech() {
    assertEquals(8, DongLaoTtsBeta.drainDelayMs(4800, 48000, 1f))
    assertEquals(1, DongLaoTtsBeta.drainDelayMs(480, 48000, 1f))
    assertEquals(1, DongLaoTtsBeta.drainDelayMs(480, 24000, 2f))
    assertEquals(8, DongLaoTtsBeta.drainDelayMs(480, 24000, 1f))
  }

  @Test
  fun underrunsDuringFinalDrainStaySeparateFromMidSpeechGaps() {
    val stats = DongLaoPlaybackStats()
    stats.finish(false, false, 5, 2)
    stats.finish(true, false, 9, -1)
    stats.finish(false, true, 7, -1)
    stats.finish(false, false, 1, 4)
    stats.finish(false, false, -1, 1)
    val report = stats.snapshot()
    assertTrue(report.contains("Underruns finished=6 over 3 interrupted=9 over 1"))
    assertTrue(report.contains("Finished underruns before drain=3 during drain=3"))
    assertTrue(report.contains("underrunDelta=22"))
  }

  @Test
  fun extraLookaheadRequiresIndependentPlaybackStartThreshold() {
    assertEquals(43200, DongLaoTtsBeta.outputBufferBytes(48000, 4096, 31))
    assertEquals(21600, DongLaoTtsBeta.outputBufferBytes(24000, 4096, 36))
    assertEquals(19200, DongLaoTtsBeta.outputBufferBytes(48000, 4096, 30))
    assertEquals(24576, DongLaoTtsBeta.outputBufferBytes(24000, 24576, 29))
  }

  @Test
  fun dongLaoPrepareInputTextNormalizesNfdAndUiPunctuation() {
    val nfd = java.text.Normalizer.normalize("Cài đặt • Tiếng Việt…", java.text.Normalizer.Form.NFD)
    val prepared = DongLaoTeacherRuntime.prepareInputText(nfd)
    assertEquals("Cài đặt, Tiếng Việt.", prepared)
    assertEquals("Xin chào.", DongLaoTeacherRuntime.prepareInputText("<|emotion_1|> Xin chào"))
  }

  @Test
  fun dongLaoEncodePhonemesUsesLongestMatchAndPunctuationFallback() {
    val symbols = mapOf("tɕ" to 10L, "t" to 1L, "a" to 2L, "," to 3L, "." to 4L, " " to 5L)
    val ids = DongLaoTeacherRuntime.encodePhonemes("tɕa; a…", symbols, 2)
    assertArrayEquals(longArrayOf(10L, 2L, 3L, 5L, 2L, 4L), ids)
  }

  @Test
  fun textNormalizerExpandsTimesDatesAndAvoidsDuplicateUnits() {
    assertEquals("8 giờ.", DongLaoTeacherRuntime.prepareInputText("8h"))
    assertEquals("8 giờ.", DongLaoTeacherRuntime.prepareInputText("8 giờ"))
    assertEquals("8 giờ.", DongLaoTeacherRuntime.prepareInputText("8h giờ"))
    assertEquals("8 giờ.", DongLaoTeacherRuntime.prepareInputText("8 giờ giờ"))
    assertEquals("8 giờ 30 phút.", DongLaoTeacherRuntime.prepareInputText("8h30"))
    assertEquals("8 giờ 30 phút.", DongLaoTeacherRuntime.prepareInputText("8h30p"))
    assertEquals("8 giờ 30 phút.", DongLaoTeacherRuntime.prepareInputText("8h30 phút"))
    assertEquals("8 giờ 30 phút.", DongLaoTeacherRuntime.prepareInputText("8:30"))
    assertEquals("08 giờ 30 phút 15 giây.", DongLaoTeacherRuntime.prepareInputText("08:30:15"))
    assertEquals("8 giờ.", DongLaoTeacherRuntime.prepareInputText("8h00"))
    assertEquals("3 phút.", DongLaoTeacherRuntime.prepareInputText("3p"))
    assertEquals("3 phút.", DongLaoTeacherRuntime.prepareInputText("3p phút"))
    assertEquals("3 phút.", DongLaoTeacherRuntime.prepareInputText("3 phút phút"))
    assertEquals("15 giây.", DongLaoTeacherRuntime.prepareInputText("15s"))
    assertEquals("15 giây.", DongLaoTeacherRuntime.prepareInputText("15s giây"))
    assertEquals("15 giây.", DongLaoTeacherRuntime.prepareInputText("15 giây giây"))
    assertEquals("iPhone 15s.", DongLaoTeacherRuntime.prepareInputText("iPhone 15s"))
    assertEquals("ngày 06 tháng 08 năm 2026.", DongLaoTeacherRuntime.prepareInputText("06/08/2026"))
    assertEquals("ngày 06 tháng 08 năm 2026.", DongLaoTeacherRuntime.prepareInputText("ngày 06/08/2026"))
    assertEquals("ngày ngày đi làm.", DongLaoTeacherRuntime.prepareInputText("ngày ngày đi làm"))
    assertEquals("100 ki lô mét trên giờ.", DongLaoTeacherRuntime.prepareInputText("100 km/h"))
  }

  @Test
  fun textNormalizerCleansUrlsSymbolsAcronymsAndLexicon() {
    assertEquals("vbee chấm vn.", DongLaoTeacherRuntime.prepareInputText("https://vbee.vn/"))
    assertEquals("google chấm com.", DongLaoTeacherRuntime.prepareInputText("www.google.com/search?q=1"))
    assertEquals("abc a còng gmail chấm com.", DongLaoTeacherRuntime.prepareInputText("abc@gmail.com"))
    assertEquals("Xin chào, bạn khỏe không?", DongLaoTeacherRuntime.prepareInputText("Xin chào,,, bạn khỏe không???"))
    assertEquals("Xin chào.", DongLaoTeacherRuntime.prepareInputText("@ # * ~ ^ Xin chào"))
    assertEquals("50.000 đồng.", DongLaoTeacherRuntime.prepareInputText("50.000đ"))
    assertEquals("64 ghi ga bai và TB mới.", DongLaoTeacherRuntime.prepareInputText("64 GB và TB mới"))
    assertEquals("Mã ô tê pê từ da lô và ủy ban nhân dân.", DongLaoTeacherRuntime.prepareInputText("Mã OTP từ Zalo và UBND"))
    assertEquals("thành phố Hồ Chí Minh.", DongLaoTeacherRuntime.prepareInputText("TP.HCM"))
    assertEquals("oai phai và bốn gờ.", DongLaoTeacherRuntime.prepareInputText("Wi-Fi và 4G"))
  }

  @Test
  fun keyBankPinsVietnameseKeyboardKeysAndPersistsToDisk() {
    val cache = DongLaoAudioCache(maxBytes = 200, maxPinnedBytes = 4000)
    val keyPcm = ShortArray(40) { 7 }
    val longPcm = ShortArray(80) { 3 }
    cache.put("bich-tinh", "pê", keyPcm)
    cache.put("bich-tinh", "xóa", keyPcm)
    cache.put("bich-tinh", "dấu cách", keyPcm)
    cache.put("bich-tinh", "Đây là một câu dài hơn hai ký tự để đẩy LRU.", longPcm)
    cache.put("bich-tinh", "Một câu dài khác cũng nằm trong bộ nhớ đệm LRU.", longPcm)
    assertArrayEquals(keyPcm, cache.get("bich-tinh", "Pê"))
    assertArrayEquals(keyPcm, cache.get("bich-tinh", "Xóa"))
    assertArrayEquals(keyPcm, cache.get("bich-tinh", "Dấu cách"))
    assertTrue(DongLaoKeyBank.isPinned("đ"))
    assertTrue(DongLaoKeyBank.isPinned("vê kép"))
    assertTrue(DongLaoKeyBank.isPinned("i dài"))
    assertTrue(DongLaoKeyBank.isPinned("rờ"))
    assertTrue(DongLaoKeyBank.isPinned("hát"))
    assertTrue(DongLaoKeyBank.isPinned("Chữ hoa"))
    assertFalse(DongLaoKeyBank.isPinned("câu dài bình thường"))
    assertEquals("a", DongLaoKeyBank.nextMissing("bich-tinh", cache))

    val dir = java.nio.file.Files.createTempDirectory("donglao_keybank_test").toFile()
    try {
      DongLaoKeyBank.saveToDisk(dir, "abcdef1234567890", "bich-tinh", "pê", keyPcm)
      DongLaoKeyBank.saveToDisk(dir, "abcdef1234567890", "bich-tinh", "Xóa", keyPcm)
      val reloaded = DongLaoAudioCache()
      val count = DongLaoKeyBank.loadFromDisk(dir, "abcdef1234567890", "bich-tinh", reloaded)
      assertEquals(2, count)
      assertArrayEquals(keyPcm, reloaded.get("bich-tinh", "pê"))
      assertArrayEquals(keyPcm, reloaded.get("bich-tinh", "Xóa"))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun singleLatinConsonantReadsWithVietnameseNameAndShortRateAndEosAreProtected() {
    assertEquals("bê.", DongLaoTeacherRuntime.prepareInputText("b"))
    assertEquals("dê.", DongLaoTeacherRuntime.prepareInputText("D"))
    assertEquals("vê kép.", DongLaoTeacherRuntime.prepareInputText("w"))
    assertEquals("bạn.", DongLaoTeacherRuntime.prepareInputText("bạn"))
    assertEquals(1.35f, DongLaoTtsBeta.effectiveSpeechRate(2.28f, "b"), 0.001f)
    assertEquals(1.35f, DongLaoTtsBeta.effectiveSpeechRate(1.86f, "pê"), 0.001f)
    assertEquals(1.35f, DongLaoTtsBeta.effectiveSpeechRate(1.86f, "rờ"), 0.001f)
    assertEquals(1.35f, DongLaoTtsBeta.effectiveSpeechRate(1.86f, "hát"), 0.001f)
    assertEquals(1.35f, DongLaoTtsBeta.effectiveSpeechRate(1.86f, "Xóa"), 0.001f)
    assertEquals(1.35f, DongLaoTtsBeta.effectiveSpeechRate(1.86f, "vê kép"), 0.001f)
    assertEquals(1.20f, DongLaoTtsBeta.effectiveSpeechRate(1.20f, "b"), 0.001f)
    assertEquals(2.28f, DongLaoTtsBeta.effectiveSpeechRate(2.28f, "Xin chào"), 0.001f)
    assertEquals(3, DongLaoTeacherRuntime.eosCountdownFor("i", 2))
    assertEquals(3, DongLaoTeacherRuntime.eosCountdownFor("pê", 2))
    assertEquals(3, DongLaoTeacherRuntime.eosCountdownFor("Xóa", 2))
    assertEquals(2, DongLaoTeacherRuntime.eosCountdownFor("Xin chào bạn", 2))
  }
}
