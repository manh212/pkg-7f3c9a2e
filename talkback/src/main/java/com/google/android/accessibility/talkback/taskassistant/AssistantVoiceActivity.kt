package com.google.android.accessibility.talkback.taskassistant

import kotlin.math.log10
import kotlin.math.sqrt

internal interface SpeechProbability : AutoCloseable {
  fun predict(samples: FloatArray): Float
}

internal class AssistantVoiceActivity(private val model: SpeechProbability) : AutoCloseable {
  private val frame = FloatArray(512)
  private var count = 0
  private var candidateFrames = 0
  private var speaking = false
  var noiseDb = -60.0
    private set
  var levelDb = -90.0
    private set
  var probability = 0f
    private set
  var frames = 0L
    private set

  fun accept(pcm: ByteArray, length: Int): Boolean {
    var heard = false
    var offset = 0
    while (offset + 1 < length) {
      frame[count++] = ((pcm[offset + 1].toInt() shl 8) or (pcm[offset].toInt() and 255)).toShort() / 32768f
      offset += 2
      if (count != frame.size) continue
      count = 0
      probability = model.predict(frame)
      check(probability.isFinite() && probability in 0f..1f)
      var power = 0.0
      for (sample in frame) power += sample.toDouble() * sample
      levelDb = 20.0 * log10(sqrt(power / frame.size).coerceAtLeast(0.00001))
      val adaptation = if (levelDb < noiseDb) 0.2 else if (probability < 0.2f) 0.08 else 0.002
      noiseDb += (levelDb - noiseDb) * adaptation
      val margin = levelDb - noiseDb
      val candidate = if (speaking) probability >= 0.35f || probability >= 0.25f && margin >= 3.0
        else probability >= 0.65f || probability >= 0.45f && margin >= 6.0
      candidateFrames = if (candidate) candidateFrames + 1 else 0
      speaking = candidateFrames >= 3
      heard = heard || speaking
      frames++
    }
    return heard
  }

  override fun close() = model.close()
}
