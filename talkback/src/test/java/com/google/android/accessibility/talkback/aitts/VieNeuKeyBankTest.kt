package com.google.android.accessibility.talkback.aitts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend
import java.io.File

class VieNeuKeyBankTest {
  @get:Rule
  val temp = TemporaryFolder()

  @Test
  fun capRateLimitsPinnedKeysOnly() {
    assertEquals(VieNeuKeyBank.SHORT_KEY_MAX_RATE, VieNeuKeyBank.capRate("a", 2.0f), 0.0001f)
    assertEquals(VieNeuKeyBank.SHORT_KEY_MAX_RATE, VieNeuKeyBank.capRate("e lờ", 1.8f), 0.0001f)
    assertEquals(1.0f, VieNeuKeyBank.capRate("a", 1.0f), 0.0001f)
    assertEquals(2.0f, VieNeuKeyBank.capRate("Đây là một câu dài hơn để kiểm tra tốc độ đọc", 2.0f), 0.0001f)
  }

  @Test
  fun padShortKeyAddsExpectedSilence() {
    val samples = shortArrayOf(10, 20, -30)
    val padded = VieNeuKeyBank.padShortKey(samples, addLead = true, addTail = true)
    assertEquals(
      VieNeuKeyBank.SHORT_KEY_LEAD_SILENCE_SAMPLES + samples.size + VieNeuKeyBank.SHORT_KEY_TAIL_SILENCE_SAMPLES,
      padded.size,
    )
    assertEquals(0.toShort(), padded[0])
    assertEquals(10.toShort(), padded[VieNeuKeyBank.SHORT_KEY_LEAD_SILENCE_SAMPLES])
    assertEquals((-30).toShort(), padded[VieNeuKeyBank.SHORT_KEY_LEAD_SILENCE_SAMPLES + 2])
    assertEquals(0.toShort(), padded[padded.size - 1])
  }

  @Test
  fun diskRoundTripAndPruningWork() {
    val root = temp.newFolder("vieneu-keybank")
    val bank = VieNeuKeyBank()
    val modelId = "vieneu-turbo-int4"
    val rev = "rev-1"
    val voice = "Ngọc Huyền"
    val samples = shortArrayOf(100, -200, 300, -400)
    val clip = ReaderAudioCache.Clip(samples, leading = 12, trailing = 34, backend = LocalTtsRuntimeBackend.XNNPACK)

    bank.activate(modelId, rev, voice)
    assertTrue(bank.put(modelId, rev, voice, "e lờ", clip))
    bank.saveToDisk(root, modelId, rev, voice, "e lờ", clip)

    val staleDir = File(root, "v1_oldmodel_oldrev_voice").apply { mkdirs() }
    File(staleDir, "61.pcm").writeBytes(byteArrayOf(0, 1))

    val reloaded = VieNeuKeyBank()
    val count = reloaded.loadFromDisk(root, modelId, rev, voice)
    assertEquals(1, count)
    val hit = reloaded.get(modelId, rev, voice, "E LỜ")
    assertNotNull(hit)
    assertArrayEquals(samples, hit!!.pcm)
    assertEquals(12, hit.leading)
    assertEquals(34, hit.trailing)
    assertNull(reloaded.get(modelId, rev, "other-voice", "e lờ"))
    assertTrue(!staleDir.exists())
  }

  @Test
  fun normalizePreservingCuesKeepsEmotionTags() {
    val input = "Họp lúc 8h giờ <|emotion_2|> tại TP.HCM."
    val output = DongLaoTextNormalizer.normalizePreservingCues(input)
    assertTrue(output.contains("8 giờ"))
    assertTrue(!output.contains("giờ giờ"))
    assertTrue(output.contains("<|emotion_2|>"))
    assertTrue(output.contains("thành phố Hồ Chí Minh"))
  }
}
