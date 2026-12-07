package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.*
import org.junit.Test

class AssistantVoiceActivityTest {
  private class Model(var value: Float) : SpeechProbability {
    var calls = 0
    var closed = false
    override fun predict(samples: FloatArray): Float {
      assertEquals(512, samples.size)
      calls++
      return value
    }
    override fun close() { closed = true }
  }

  private fun pcm(level: Int, frames: Int = 1): ByteArray = ByteArray(1024 * frames).also { data ->
    for (i in data.indices step 2) {
      val value = if (i % 4 == 0) level else -level
      data[i] = value.toByte()
      data[i + 1] = (value shr 8).toByte()
    }
  }

  @Test fun loudBackgroundDoesNotExtendTheSpeechTurn() {
    val model = Model(0.05f)
    val detector = AssistantVoiceActivity(model)
    val noise = pcm(8000)
    repeat(200) { assertFalse(detector.accept(noise, noise.size)) }
    assertTrue(detector.noiseDb > -20)
    val quiet = pcm(20)
    repeat(80) { assertFalse(detector.accept(quiet, quiet.size)) }
    assertTrue(detector.noiseDb < -50)
  }

  @Test fun quietSpeechRemainsDetectableAndLongSpeechIsPreserved() {
    val model = Model(0.95f)
    val detector = AssistantVoiceActivity(model)
    val quietSpeech = pcm(30)
    assertFalse(detector.accept(quietSpeech, quietSpeech.size))
    assertFalse(detector.accept(quietSpeech, quietSpeech.size))
    repeat(3000) { assertTrue(detector.accept(quietSpeech, quietSpeech.size)) }
    model.value = 0.05f
    assertFalse(detector.accept(quietSpeech, quietSpeech.size))
  }

  @Test fun anImpulseDoesNotCountAsSpeech() {
    val model = Model(0.9f)
    val detector = AssistantVoiceActivity(model)
    val frame = pcm(1500)
    assertFalse(detector.accept(frame, frame.size))
    model.value = 0.1f
    repeat(100) { assertFalse(detector.accept(frame, frame.size)) }
  }

  @Test fun acceptsVariableChunkSizesWithoutLosingPcmFrames() {
    val model = Model(0.9f)
    val detector = AssistantVoiceActivity(model)
    val data = pcm(1500, 3)
    assertFalse(detector.accept(data.copyOfRange(0, 600), 600))
    assertTrue(detector.accept(data.copyOfRange(600, data.size), data.size - 600))
    assertEquals(3, model.calls)
    detector.close()
    assertTrue(model.closed)
  }

  @Test(expected = IllegalStateException::class) fun rejectsInvalidModelOutput() {
    val detector = AssistantVoiceActivity(Model(Float.NaN))
    val frame = pcm(1500)
    detector.accept(frame, frame.size)
  }
}
