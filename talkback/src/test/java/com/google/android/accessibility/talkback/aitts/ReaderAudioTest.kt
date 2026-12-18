package com.google.android.accessibility.talkback.aitts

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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderAudioTest {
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
    assertEquals(8, policy.capacity("slow", 2f))
    assertEquals(4, policy.capacity("fast", 1f))
    assertEquals(2, policy.startup("updated", 1f))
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
}
