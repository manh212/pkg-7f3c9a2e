package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.view.View
import android.widget.TextView
import com.google.android.accessibility.utils.LatencyExperiments
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.annotation.Config
import vn.nghetruyen.app.audio.localtts.CodecWindowPlanner
import vn.nghetruyen.app.audio.localtts.FrameWindow
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderAudioTest {
  @Test
  fun deletingSavedClonesIsAdjacentToExportAndRequiresConfirmation() {
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    val form = CloneForm(activity)
    activity.setContentView(form)
    assertEquals(View.GONE, form.deleteAll.visibility)
    form.showSaved(true)
    assertSame(form.deleteAll, form.getChildAt(form.indexOfChild(form.exportAll) + 1))
    val node = form.deleteAll.createAccessibilityNodeInfo()
    assertEquals("Xóa tất cả giọng đã nhân bản", node.text.toString())
    assertNull(node.contentDescription)
    var deleted = 0
    form.deleteAll.setOnClickListener { form.confirmDeleteAll(3) { deleted++ } }
    assertTrue(form.deleteAll.performClick())
    val cancel = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    requireNotNull(cancel.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)).performClick()
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    assertEquals(0, deleted)
    form.deleteAll.performClick()
    val confirm = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    requireNotNull(confirm.getButton(android.content.DialogInterface.BUTTON_POSITIVE)).performClick()
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    assertEquals(1, deleted)
    form.showSaved(false)
    assertEquals(View.GONE, form.deleteAll.visibility)
    assertEquals(View.VISIBLE, form.importVoices.visibility)
  }

  @Test
  fun preparationTracksGenerationTimePerModelAndPlaybackSpeed() {
    val policy = SpeechBufferPolicy()
    val second = AiTtsSynthesizer.SAMPLE_RATE
    assertEquals(2, policy.startup("new", 1f))
    policy.observe("fast", 300, second)
    policy.observe("slow", 960, second)
    policy.observe("slow", 1, second)
    assertEquals(1, policy.startup("fast", 1f))
    assertEquals(3, policy.startup("fast", 3f))
    assertEquals(3, policy.startup("slow", 1f))
    assertEquals(5, policy.capacity("slow", 2f))
    assertEquals(3, policy.capacity("fast", 1f))
    assertEquals(2, policy.startup("updated", 1f))
    assertEquals(4, policy.capacity("updated", 1f))
    assertFalse(policy.canStream("fast", 1f, "  Mở   tin nhắn  "))
    assertTrue(policy.canStream("fast", 1f, "Mở tin nhắn mới"))
    assertFalse(policy.canStream("fast", 3f, "Mở tin nhắn mới"))
    assertFalse(policy.canStream("slow", 1f, "Mở tin nhắn mới"))
    assertTrue(policy.shouldStreamChunk(1, "fast", 2.46f, "record_1798375016102_8c1d459f-"))
    assertFalse(policy.shouldStreamChunk(1, "fast", 2.46f, "Tệp"))
    assertFalse(policy.shouldStreamChunk(1, "slow", 1f, "record_1798375016102_8c1d459f-"))
    assertFalse(policy.shouldStreamChunk(1, "fast", 3f, "record_1798375016102_8c1d459f-"))
  }

  @Test
  fun readerStopDoesNotCancelPreviewGenerationAndPreviewStopDoesNotCancelReader() {
    val readerBefore = AiTtsEngine.currentReaderGeneration()
    val previewBefore = AiTtsEngine.currentPreviewGeneration()
    AiTtsEngine.stop()
    assertEquals(readerBefore + 1, AiTtsEngine.currentReaderGeneration())
    assertEquals(previewBefore, AiTtsEngine.currentPreviewGeneration())
    AiTtsEngine.stopPreview()
    assertEquals(readerBefore + 1, AiTtsEngine.currentReaderGeneration())
    assertEquals(previewBefore + 1, AiTtsEngine.currentPreviewGeneration())
  }

  @Test
  fun progressiveGroupsPreserveSampleOrderAndLeaveTheFinalTailForCompletion() {
    var now = 0L
    val output = mutableListOf<FloatArray>()
    val window = FrameWindow(1f, { now }) { output.add(it) }
    val original = FloatArray(20 * 3840) { (it % 8192 - 4096) / 8192f }
    now = 90
    assertFalse(window.due(7))
    assertTrue(window.due(8))
    window.offer(original.copyOf(8 * 3840))
    assertEquals(6 * 3840, window.sent)
    now = 180
    assertTrue(window.due(14))
    window.offer(original.copyOf(14 * 3840))
    assertEquals(12 * 3840, window.sent)
    val full = original.copyOf()
    window.finish(full)
    output.add(full.copyOfRange(window.sent, full.size))
    assertEquals(3, output.size)
    var index = 0
    for (group in output) for (sample in group) {
      assertEquals(original[index++], sample, 0.000001f)
    }
    assertEquals(original.size, index)
  }

  @Test
  fun fastPlaybackNeedsALargerGroupAndSlowOrSilentPrefixesStayBuffered() {
    var now = 0L
    val fast = FrameWindow(2f, { now }) { throw AssertionError() }
    assertFalse(fast.due(8))
    assertTrue(fast.due(10))
    fast.offer(FloatArray(10 * 3840))
    assertEquals(0, fast.sent)
    val slow = FrameWindow(1f, { now }) { throw AssertionError() }
    assertTrue(slow.due(8))
    now = 420
    slow.offer(FloatArray(8 * 3840) { 0.25f })
    assertEquals(0, slow.sent)
    assertFalse(slow.due(14))
    assertFalse(fast.due(18))
  }

  @Test
  fun cachedSourceRequiresCompleteAudioAndMatchingSession() {
    val cache = ReaderAudioCache()
    val session = cache.activate(voice)
    val piece = TurboLocalTtsBridge.SpeechPiece("mười hai", 300)
    cache.remember(session, "12", listOf(piece))
    assertNull(cache.ready(session, "12"))
    cache.put(session, piece.text, clip)
    assertSame(clip, cache.ready(session, "12"))
    cache.remember(session, "12 12", listOf(piece, piece))
    assertNull(cache.ready(session, "12 12"))
    val updated = cache.activate(voice.copy(model = "high"))
    assertNull(cache.plan(session, "12"))
    assertNull(cache.ready(updated, "12"))
  }

  @Test
  fun onlyAnExactPredictionSurvivesTheFocusChangeUntilStopped() {
    val session = ReaderAudioCache.Session(voice)
    val hit = ReaderPrediction(session, "tin")
    hit.stopClaimed()
    assertTrue(hit.useful(false, 30L))
    hit.claim(session, "tin")
    assertTrue(hit.useful(false, 120L))
    hit.stopClaimed()
    assertFalse(hit.useful(false, 121L))
    val miss = ReaderPrediction(session, "tin")
    miss.claim(session, "khác")
    assertFalse(miss.useful(true, 0L))
    val stale = ReaderPrediction(session, "tin")
    stale.claim(ReaderAudioCache.Session(voice), "tin")
    assertFalse(stale.useful(true, 0L))
    val abandoned = ReaderPrediction(session, "tin")
    assertTrue(abandoned.useful(false, 10L))
    assertFalse(abandoned.useful(false, 55L))
  }

  @Test
  fun newestNavigationWinsWithoutDiscardingFragmentsOfTheSameSwipe() {
    val queue = NavigationQueue()
    assertEquals(NavigationQueue.Priority.CONTINUE, queue.priority(-1))
    assertEquals(NavigationQueue.Priority.NEW, queue.priority(120))
    queue.begin(120)
    assertEquals(NavigationQueue.Priority.CONTINUE, queue.priority(120))
    assertEquals(NavigationQueue.Priority.NEW, queue.priority(121))
    queue.begin(121)
    assertEquals(NavigationQueue.Priority.STALE, queue.priority(120))
    queue.stop()
    assertEquals(NavigationQueue.Priority.STALE, queue.priority(120))
    assertEquals(NavigationQueue.Priority.NEW, queue.priority(122))
  }

  @Test
  fun differentNewsAndReaderTiersUseSeparateRuntimesInBothDirections() {
    for (reader in listOf(0, 2)) for (news in listOf(0, 2)) {
      assertEquals(reader != news, separateWavModel(reader, AiVoiceModels.modelIdForQuality(news)))
    }
  }

  @Test
  fun cloneResultsAreLimitedToAvailableChoicesAndClearWithTheSample() {
    val form = CloneForm(RuntimeEnvironment.getApplication())
    fun visible() = (0 until form.childCount).map { form.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
    assertEquals(listOf(form.pick, form.importVoices), visible())
    form.showSample(true)
    assertEquals(listOf(form.pick, form.listen, form.remove, form.importVoices), visible())
    assertEquals(-1, form.selectedIndex)
    form.setOptions(listOf(0.875, 0.75))
    assertEquals(listOf(form.pick, form.listen, form.remove, form.input, form.options, form.preview, form.save, form.importVoices), visible())
    assertEquals("Văn bản nghe thử", form.input.hint.toString())
    assertEquals("Áp dụng", form.save.text.toString())
    assertEquals(2, form.options.childCount)
    assertEquals(0, form.selectedIndex)
    assertEquals("Cấu hình 1, độ giống ước tính 87,5%", (form.options.getChildAt(0) as TextView).text.toString())
    form.showSample(false)
    assertEquals(0, form.options.childCount)
    assertEquals(-1, form.selectedIndex)
    assertEquals(listOf(form.pick, form.importVoices), visible())
  }

  @Test
  fun fourChoicesUseOnePreviewTextAndExactlyOneSelection() {
    val form = CloneForm(RuntimeEnvironment.getApplication())
    form.showSample(true)
    form.input.setText("Mời bạn nghe thử.")
    form.setOptions(listOf(0.96, 0.93, 0.87, 0.75))
    assertEquals(4, form.options.childCount)
    for (i in 0..3) {
      val choice = form.options.getChildAt(i) as android.widget.RadioButton
      choice.performClick()
      assertTrue(choice.isChecked)
      assertEquals(i, form.selectedIndex)
      assertEquals("Mời bạn nghe thử.", form.input.text.toString())
      assertTrue(choice.text.toString().startsWith("Cấu hình ${i + 1},"))
    }
    form.enableControls(false)
    assertFalse(form.options.getChildAt(3).isEnabled)
    assertFalse(form.save.isEnabled)
    form.enableControls(true)
    assertEquals(3, form.selectedIndex)
    form.setOptions(listOf(0.71))
    assertEquals(0, form.selectedIndex)
    assertEquals(1, form.options.childCount)
  }

  @Test
  fun downloadsShowOneGenericDialogAndReleaseItWhenLeaving() {
    val controller = Robolectric.buildActivity(Activity::class.java).setup()
    val activity = controller.get()
    val downloads = VoiceDownloadDialog()
    downloads.onActivityResumed(activity)
    downloads.update(true)
    val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    assertEquals("Đang tải dữ liệu giọng nói", requireNotNull(dialog.findViewById<TextView>(android.R.id.message)).text.toString())
    downloads.update(true)
    assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
    downloads.update(false)
    assertFalse(dialog.isShowing)
    downloads.update(true)
    val next = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    downloads.onActivityPaused(activity)
    assertFalse(next.isShowing)
    controller.pause().stop().destroy()
  }

  @Test
  fun onlyIdleVoicesExpireWhileAnotherProfileKeepsTheModelInUse() {
    var now = 0L
    val deadlines = mutableListOf<Long>()
    val idle = VoiceIdleTimer<String>({ now }) { deadlines.add(it) }
    idle.begin("news")
    idle.begin("reader")
    idle.finish("news")
    assertEquals(listOf(900_000L), deadlines)
    now = 899_999L
    idle.expire { _, _ -> throw AssertionError("early release") }
    now++
    var releases = 0
    idle.expire { expired, retained ->
      assertEquals(setOf("news"), expired)
      assertEquals(setOf("reader"), retained)
      releases++
    }
    now += 1_800_000L
    idle.expire { _, _ -> throw AssertionError("reader still playing") }
    idle.finish("reader")
    assertEquals(now + 900_000L, deadlines.last().toLong())
    now += 900_000L
    idle.expire { expired, retained ->
      assertEquals(setOf("reader"), expired)
      assertTrue(retained.isEmpty())
      releases++
    }
    assertEquals(2, releases)
  }

  @Test
  fun overlappingUsesAndCachedReplayRenewTheDeadlineWithoutStaleUnloads() {
    var now = 0L
    val deadlines = mutableListOf<Long>()
    val idle = VoiceIdleTimer<Unit>({ now }) { deadlines.add(it) }
    idle.begin(Unit)
    idle.begin(Unit)
    idle.finish(Unit)
    assertTrue(deadlines.isEmpty())
    idle.finish(Unit)
    now = 899_500L
    idle.begin(Unit)
    now += 100L
    idle.finish(Unit)
    assertEquals(listOf(900_000L), deadlines)
    now = 900_000L
    idle.expire { _, _ -> throw AssertionError("stale release") }
    assertEquals(listOf(900_000L, 1_799_600L), deadlines)
    now = 1_799_600L
    var count = 0
    idle.expire { _, _ -> count++ }
    idle.begin(Unit)
    idle.finish(Unit)
    now += 950_000L
    idle.expire { _, _ -> count++ }
    assertEquals(2, count)
  }

  @Test
  fun expiredCacheDropsPcmAndTextPlansOnlyForMatchingVoiceAndRevision() {
    val cache = ReaderAudioCache()
    val session = cache.activate(voice)
    cache.remember(session, "12", listOf(TurboLocalTtsBridge.SpeechPiece("twelve", 0)))
    cache.put(session, "twelve", clip)
    cache.forget("another", voice.model, voice.revision)
    cache.forget(voice.voice, "another", voice.revision)
    cache.forget(voice.voice, voice.model, "old")
    assertSame(clip, cache.ready(session, "12"))
    cache.forget(voice.voice, voice.model, voice.revision)
    assertEquals(0, cache.bytes)
    assertNull(cache.plan(session, "12"))
    assertFalse(cache.active(session))
  }

  @Test
  fun failedEncodingReleasesExclusiveCloneSlot() {
    val failed = runCatching {
      AiTtsEngine.withCloneResources { AiTtsEngine.withCloneResources { true } }
    }
    assertTrue(failed.isFailure)
    assertTrue(AiTtsEngine.withCloneResources { true })
  }

  private val voice = ReaderAudioCache.Voice("one", "voice", "model", "revision")
  private val clip = ReaderAudioCache.Clip(ShortArray(128), 0, 0, LocalTtsRuntimeBackend.CPU)

  @Test
  fun evictionIsByByteBudgetAndRecentUse() {
    val cache = ReaderAudioCache(1024)
    val session = cache.activate(voice)
    cache.put(session, "a", clip)
    cache.put(session, "b", clip)
    assertSame(clip, cache.get(session, "a"))
    cache.put(session, "c", clip)
    assertNull(cache.get(session, "b"))
    assertSame(clip, cache.get(session, "a"))
    assertTrue(cache.bytes <= 1024)
    cache.put(session, "oversize", clip.copy(pcm = ShortArray(1024)))
    assertNull(cache.get(session, "oversize"))
  }

  @Test
  fun switchingProfileVoiceOrModelRejectsLatePredictions() {
    for (other in listOf(voice.copy(profile = "two"), voice.copy(voice = "new"),
        voice.copy(model = "medium"), voice.copy(revision = "updated"))) {
      val cache = ReaderAudioCache()
      val original = cache.activate(voice)
      cache.put(original, "đọc giờ", clip)
      assertSame(original, cache.activate(voice))
      val next = cache.activate(other)
      assertNull(cache.activateIfCurrent(voice) { false })
      assertTrue(cache.active(next))
      assertFalse(cache.active(original))
      cache.put(original, "đọc giờ", clip)
      assertEquals(0, cache.bytes)
      assertNull(cache.get(next, "đọc giờ"))
      val returned = cache.activate(voice)
      assertNull(cache.get(returned, "đọc giờ"))
    }
  }

  @Test
  fun spokenLabelsOverFortyCharactersAndMoreThanTwentyFourEntriesAreReusable() {
    val cache = ReaderAudioCache()
    val session = cache.activate(voice)
    repeat(100) { cache.put(session, "nội dung ".repeat(10) + it, clip) }
    assertSame(clip, cache.get(session, "nội dung ".repeat(10) + 0))
    cache.clear()
    assertFalse(cache.active(session))
  }

  @Test
  fun newFocusOrDisabledPreparationCancelsOlderPrediction() {
    val enabled = LatencyExperiments.preparationAllowed()
    val adjacent = LatencyExperiments.Feature.PCM_ADJACENT
    val previous = adjacent.enabled()
    try {
      LatencyExperiments.setPreparationAllowed(true)
      LatencyExperiments.setEnabled(adjacent, true)
      val first = LatencyExperiments.beginFocusPreparation()
      assertTrue(LatencyExperiments.isCurrentPreparation(first))
      val second = LatencyExperiments.beginFocusPreparation()
      assertFalse(LatencyExperiments.isCurrentPreparation(first))
      assertTrue(LatencyExperiments.isCurrentPreparation(second))
      LatencyExperiments.setPreparationAllowed(false)
      assertFalse(LatencyExperiments.isCurrentPreparation(second))
    } finally {
      LatencyExperiments.setPreparationAllowed(enabled)
      LatencyExperiments.setEnabled(adjacent, previous)
    }
  }

  @Test
  fun tempoChangesDurationWithoutChangingCachedPcm() {
    val source = ShortArray(48000) { (12000 * sin(2 * PI * 200 * it / 48000)).toInt().toShort() }
    val copy = source.copyOf()
    assertSame(source, VoiceTempo(1f, 1f).process(source, true))
    for (rate in listOf(0.84f, 1.2f, 2f, 3f)) {
      val tempo = VoiceTempo(rate, 1f)
      val first = tempo.process(source, false)
      val last = tempo.process(source, true)
      val duration = (first.size + last.size) / 48000.0
      assertEquals(2.0 / rate, duration, 0.08)
      assertTrue(first.any { it != 0.toShort() } && last.any { it != 0.toShort() })
    }
    assertTrue(copy.contentEquals(source))
  }

  @Test
  fun screenReaderSplitKeepsFirstChunkShortAndPreservesText() {
    val text = "Hôm nay thời tiết Hà Nội rất đẹp, nắng nhẹ và gió mát, phù hợp để đi dạo quanh hồ Hoàn Kiếm cùng bạn bè vào buổi chiều."
    val pieces = TurboLocalTtsBridge.splitSpeechForScreenReader(text)
    assertTrue(pieces.size >= 2)
    assertTrue(pieces.first().text.length <= 104)
    assertEquals(text, pieces.joinToString(" ") { it.text })
  }

  @Test
  fun overlapAddCodecWindowPlannerPreservesExactSamplesAcrossWindows() {
    val totalFrames = 115
    val perFrame = CodecWindowPlanner.SAMPLES_PER_FRAME
    val full = FloatArray(totalFrames * perFrame) { (it % 4096 - 2048) / 4096f }
    val calls = mutableListOf<Pair<Int, Int>>()
    val out = CodecWindowPlanner.decodeOverlapAdd(0, totalFrames) { start, end ->
      calls.add(start to end)
      full.copyOfRange(start * perFrame, end * perFrame)
    }
    assertTrue(calls.size >= 3)
    assertEquals(full.size, out.size)
    for (i in full.indices) {
      assertEquals(full[i], out[i], 0.00001f)
    }
  }

  @Test
  fun causalFrameWindowEmitsAtEightFramesWithoutLookahead() {
    var now = 0L
    val delivered = ArrayList<FloatArray>()
    val window = FrameWindow(2.71f, clock = { now }) { delivered.add(it) }
    window.enableCausal()
    assertTrue(window.causal)
    assertFalse(window.due(7))
    assertTrue(window.due(8))
    now = 160L
    val first = FloatArray(8 * 3840) { 0.25f }
    window.offerCausal(first)
    assertEquals(1, delivered.size)
    assertEquals(8 * 3840, delivered[0].size)
    assertEquals(8 * 3840, window.sent)
    assertFalse(window.due(15))
    assertTrue(window.due(16))
    now = 240L
    val second = FloatArray(8 * 3840) { 0.5f }
    window.offerCausal(second)
    assertEquals(2, delivered.size)
    assertEquals(16 * 3840, window.sent)
    val full = FloatArray(16 * 3840)
    window.copyPrefixInto(full, full.size)
    assertEquals(0.25f, full[0], 0f)
    assertEquals(0.5f, full[8 * 3840], 0f)
  }

  @Test
  fun fastNativeCausalFrameWindowEmitsAtFourFramesAndAdvancesFromDecodedAnchor() {
    val normalRateWindow = FrameWindow(1.2f, clock = { 0L }) {}
    normalRateWindow.enableCausal(fastNative = true)
    assertTrue(normalRateWindow.causal)
    assertFalse(normalRateWindow.dueAtLeast(3))
    assertTrue(normalRateWindow.dueAtLeast(4))

    var now = 0L
    val delivered = ArrayList<FloatArray>()
    val window = FrameWindow(2.71f, clock = { now }) { delivered.add(it) }
    window.enableCausal(fastNative = true)
    assertTrue(window.causal)
    assertFalse(window.dueAtLeast(5))
    assertTrue(window.dueAtLeast(6))
    now = 55L
    val first = FloatArray(6 * 3840) { 0.3f }
    window.offerCausal(first)
    assertEquals(1, delivered.size)
    assertEquals(6 * 3840, delivered[0].size)
    assertEquals(6 * 3840, window.sent)
    assertFalse(window.dueAtLeast(11))
    assertTrue(window.dueAtLeast(12))
    assertTrue(window.dueAtLeast(13))
    now = 110L
    val second = FloatArray(7 * 3840) { 0.6f }
    window.offerCausal(second)
    assertEquals(2, delivered.size)
    assertEquals(13 * 3840, window.sent)
    assertFalse(window.dueAtLeast(20))
    assertTrue(window.dueAtLeast(21))
  }

  @Test
  fun fastNativeCausalFrameWindowCapsGroupAtEightAndContinuesPast110Frames() {
    var now = 0L
    val delivered = ArrayList<FloatArray>()
    val window = FrameWindow(2.71f, clock = { now }) { delivered.add(it) }
    window.enableCausal(fastNative = true)
    now = 50L
    window.offerCausal(FloatArray(4 * 3840) { 0.3f })
    now = 90L
    window.offerCausal(FloatArray(108 * 3840) { 0.4f })
    assertEquals(112 * 3840, window.sent)
    assertFalse(window.dueAtLeast(119))
    assertTrue(window.dueAtLeast(120))
  }

  @Test
  fun fastNativeCausalFrameWindowStaysBufferedWhenSlowerThanRealTime() {
    var now = 0L
    val delivered = ArrayList<FloatArray>()
    val window = FrameWindow(2.0f, clock = { now }) { delivered.add(it) }
    window.enableCausal(fastNative = true)
    // 4 frames at 2.0x = 160ms audio; budget is 136ms. At 200ms it is slower than real-time.
    now = 200L
    assertFalse(window.dueAtLeast(4))
    window.offerCausal(FloatArray(4 * 3840) { 0.3f })
    assertEquals(0, delivered.size)
    assertEquals(0, window.sent)
  }

  @Test
  fun clarityKeepsSilenceAndUsesVoiceBrightnessWithoutBypassingWarmth() {
    assertTrue(VieNeuClarity().toPcm16(FloatArray(4096)).all { it.toInt() == 0 })
    val tone = FloatArray(4800) { (0.2 * sin(2 * PI * 3300 * it / 48000)).toFloat() }
    fun energy(db: Double) = VieNeuClarity(db).toPcm16(tone).drop(2400).sumOf {
      it.toDouble() * it.toDouble()
    }
    assertTrue(energy(1.6) > energy(0.4))
    assertTrue(energy(0.4) > energy(0.0))
  }

  @Test
  fun vieneuClarityMatchesFullPassAcrossStreamedChunksAndLimitsPeaks() {
    val sampleRate = 48000.0
    val total = 4800
    val signal = FloatArray(total) { i ->
      val t = i / sampleRate
      (0.35 * kotlin.math.sin(2.0 * Math.PI * 220.0 * t) +
          0.25 * kotlin.math.sin(2.0 * Math.PI * 3800.0 * t) +
          0.15 * kotlin.math.sin(2.0 * Math.PI * 7500.0 * t)).toFloat()
    }
    val full = VieNeuClarity().toPcm16(signal)
    val streamed = VieNeuClarity()
    val part1 = streamed.toPcm16(signal.copyOfRange(0, 1920))
    val part2 = streamed.toPcm16(signal.copyOfRange(1920, total))
    assertEquals(full.size, part1.size + part2.size)
    for (i in part1.indices) assertEquals(full[i], part1[i])
    for (i in part2.indices) assertEquals(full[1920 + i], part2[i])

    val hot = FloatArray(1024) { i ->
      kotlin.math.sin(2.0 * Math.PI * 3800.0 * i / sampleRate).toFloat()
    }
    val limited = VieNeuClarity().toPcm16(hot)
    assertTrue(limited.all { kotlin.math.abs(it.toInt()) < 32400 })

    fun rmsOfTone(freq: Double, amp: Double): Double {
      val tone = FloatArray(4800) { i -> (amp * kotlin.math.sin(2.0 * Math.PI * freq * i / sampleRate)).toFloat() }
      val out = VieNeuClarity().toPcm16(tone)
      var sum = 0.0
      for (i in 2400 until out.size) {
        val v = out[i].toDouble() / 32768.0
        sum += v * v
      }
      return kotlin.math.sqrt(sum / (out.size - 2400))
    }
    val refRms = 0.2 / kotlin.math.sqrt(2.0)
    assertTrue(rmsOfTone(155.0, 0.2) > refRms)
    assertTrue(rmsOfTone(3300.0, 0.2) > refRms)
    assertTrue(rmsOfTone(1000.0, 0.8) < 3.5 * rmsOfTone(1000.0, 0.2))
  }

  @Test
  fun transparentClarityPreservesSilenceMatchesStreamingAndLimitsPeaksWithoutEqBoost() {
    assertTrue(VieNeuClarity.transparent().toPcm16(FloatArray(2048)).all { it.toInt() == 0 })
    val sampleRate = 48000.0
    val signal = FloatArray(4800) { i ->
      val t = i / sampleRate
      (0.35 * kotlin.math.sin(2.0 * Math.PI * 220.0 * t) +
          0.20 * kotlin.math.sin(2.0 * Math.PI * 3800.0 * t)).toFloat()
    }
    val full = VieNeuClarity.transparent().toPcm16(signal)
    val streamed = VieNeuClarity.transparent()
    val part1 = streamed.toPcm16(signal.copyOfRange(0, 1920))
    val part2 = streamed.toPcm16(signal.copyOfRange(1920, signal.size))
    assertEquals(full.size, part1.size + part2.size)
    for (i in part1.indices) assertEquals(full[i], part1[i])
    for (i in part2.indices) assertEquals(full[1920 + i], part2[i])

    val hot = FloatArray(2400) { i ->
      kotlin.math.sin(2.0 * Math.PI * 1000.0 * i / sampleRate).toFloat()
    }
    val limited = VieNeuClarity.transparent().toPcm16(hot)
    assertTrue(limited.drop(480).all { kotlin.math.abs(it.toInt()) < 28000 })

    val tone = FloatArray(4800) { (0.2 * sin(2 * PI * 3300 * it / 48000)).toFloat() }
    val cleanEnergy = VieNeuClarity.transparent().toPcm16(tone).drop(2400).sumOf { it.toDouble() * it.toDouble() }
    val boostedEnergy = VieNeuClarity(1.6).toPcm16(tone).drop(2400).sumOf { it.toDouble() * it.toDouble() }
    assertTrue(cleanEnergy < boostedEnergy)
  }

  @Test
  fun voiceReferencePreparationPreservesOriginalAudioWithoutGainOrChannelAlteration() {
    val rate = 48000
    val len = rate * 4
    val quiet = FloatArray(len) { 0.01f * kotlin.math.sin(2.0 * Math.PI * 200.0 * it / rate).toFloat() }
    val silent = FloatArray(len) { 0f }
    val ref = vn.nghetruyen.app.audio.localtts.VoiceReference(quiet, rate, listOf(quiet, silent))
    val prepared = vn.nghetruyen.app.audio.localtts.VoiceReferencePreparation.prepare(ref) {}
    assertEquals("", prepared.notes)
    assertEquals(len, prepared.reference.samples.size)
    assertEquals(2, prepared.reference.channels.size)
    assertEquals(quiet[100], prepared.reference.samples[100], 0f)
  }

  @Test
  fun frameGraphUsesLocalInt8AcousticOnlyAndNeverBorrowsFromHighTier() {
    val root = java.nio.file.Files.createTempDirectory("vieneu-ac-select").toFile()
    try {
      val int4Dir = java.io.File(root, "vieneu-turbo-int4").apply { mkdirs() }
      val highDir = java.io.File(root, "vieneu-turbo-fp32").apply { mkdirs() }
      val frameFile = java.io.File(int4Dir, "vieneu_frame.onnx").apply { writeBytes(byteArrayOf(1)) }
      java.io.File(highDir, "vieneu_acoustic_cached.onnx").apply { writeBytes(byteArrayOf(2)) }

      val withoutLocalInt8 = vn.nghetruyen.app.audio.localtts.VieNeuTurboRuntime.resolveNativeAcousticCandidates(int4Dir, true)
      assertEquals(listOf(frameFile.absolutePath), withoutLocalInt8.map { it.absolutePath })

      val localCached = java.io.File(int4Dir, "vieneu_acoustic_cached.onnx").apply { writeBytes(byteArrayOf(3)) }
      val withLocalInt8 = vn.nghetruyen.app.audio.localtts.VieNeuTurboRuntime.resolveNativeAcousticCandidates(int4Dir, true)
      assertEquals(listOf(localCached.absolutePath, frameFile.absolutePath), withLocalInt8.map { it.absolutePath })
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun blankAndUnspeakableFragmentsCompleteWithoutAbortingRemainingFragments() {
    assertTrue(isBlankUtterance(""))
    assertTrue(isBlankUtterance("\n"))
    assertTrue(isBlankUtterance("\r\n  \t"))
    assertFalse(isBlankUtterance("Tệp\n"))

    assertTrue(shouldTreatEmptyPcmAsSuccess(noSpeakableContent = true, synthesisFailed = false))
    assertFalse(shouldTreatEmptyPcmAsSuccess(noSpeakableContent = false, synthesisFailed = false))
    assertFalse(shouldTreatEmptyPcmAsSuccess(noSpeakableContent = true, synthesisFailed = true))
    assertFalse(hasSpeakableChars("..."))
    assertFalse(hasSpeakableChars("--- •••"))
    assertTrue(hasSpeakableChars("Xin chào"))
    assertTrue(hasSpeakableChars("123"))
    assertEquals(
      "vieneu-turbo-int4",
      AiTtsService.selectWavModelId("vieneu-turbo-int4", 2, "vieneu-turbo-fp32"),
    )
    assertEquals(
      "vieneu-turbo-fp32",
      AiTtsService.selectWavModelId(null, 2, "vieneu-turbo-fp32"),
    )
    assertEquals(
      "vieneu-turbo-int4",
      AiTtsService.selectWavModelId("", 0, "vieneu-turbo-int4"),
    )
  }
}
