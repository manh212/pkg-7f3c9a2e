package com.google.android.accessibility.talkback.recognition

import com.google.android.accessibility.talkback.livescreencontrol.ScreenOptions
import org.junit.Assert.*
import org.junit.Test

class OnlineAssistantTest {
  @Test fun renderKeepsThreeToTwoPhaseAcrossAudioTrackWrites() {
    val pcm = java.nio.ByteBuffer.allocate(480).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    repeat(80) {
      pcm.putShort((-30000).toShort())
      pcm.putShort(1001.toShort())
      pcm.putShort((-500).toShort())
    }
    val frames = mutableListOf<FloatArray>()
    val converter = RenderConverter { frames.add(it.copyOf()) }
    converter.append(pcm.array(), 0, 2, 24000)
    converter.append(pcm.array(), 2, 476, 24000)
    assertTrue(frames.isEmpty())
    converter.append(pcm.array(), 478, 2, 24000)
    val frame = frames.single()
    assertEquals(160, frame.size)
    // First output sample is unfiltered (-30000f); subsequent frames reflect the 3-tap [0.25, 0.5, 0.25] low-pass filter
    assertEquals(-30000f, frame[0], 0.01f)
    assertEquals(-14687.125f, frame[1], 0.01f)
    assertEquals(-7499.75f, frame[2], 0.01f)
    assertEquals(-10999.625f, frame[3], 0.01f)
  }

  @Test fun hardwareDelayUsesTrackCapacityWithBoundsAndFallback() {
    val playback = AssistantPlayback()
    assertEquals(100, playback.delayMs(0))
    assertEquals(20, playback.delayMs(120))
    assertEquals(200, playback.delayMs(4800))
    assertEquals(350, playback.delayMs(9600))
  }

  @Test fun renderQueuePacesFramesEmitsSilenceWhenIdleAndRespectsCapacity() {
    val queue = RenderQueue(maxFrames = 2)
    val idle = queue.pollOrSilence()
    assertEquals(160, idle.size)
    assertFalse(queue.hasAudio(idle))
    queue.enqueue(FloatArray(160) { 100f })
    queue.enqueue(FloatArray(160) { 200f })
    queue.enqueue(FloatArray(160) { 300f })
    assertEquals(2, queue.queuedFrames)
    assertEquals(20, queue.queuedMs)
    val first = queue.pollOrSilence()
    assertEquals(200f, first[0], 0.01f)
    assertTrue(queue.hasAudio(first))
    queue.clear()
    assertEquals(0, queue.queuedFrames)
    assertFalse(queue.hasAudio(queue.pollOrSilence()))
  }

  @Test fun residualDelaySubtractsQueuedRenderFramesAndClampsToHardwareWindow() {
    assertEquals(90, computeResidualDelayMs(170, 160))
    assertEquals(80, computeResidualDelayMs(150, 170))
    assertEquals(250, computeResidualDelayMs(350, 0))
  }

  @Test fun idleProducesDigitalSilenceAndSpeechRecoversOnlyLatestQuarterSecond() {
    val preRoll = SpeechPreRoll()
    val audio = ByteArray(640 * 15) { it.toByte() }
    repeat(15) {
      val chunk = audio.copyOfRange(it * 640, (it + 1) * 640)
      assertArrayEquals(ByteArray(640), preRoll.accept(chunk, false))
    }
    val speech = ByteArray(640) { 7 }
    assertArrayEquals(audio.copyOfRange(audio.size - 8000, audio.size) + speech, preRoll.accept(speech, true))
    assertArrayEquals(speech, preRoll.accept(speech, true))
  }

  @Test fun screenStartsWithNarrationAndBothOptionsOff() {
    val defaults = ScreenOptions()
    assertFalse(defaults.microphone)
    assertFalse(defaults.control)
    assertFalse(defaults.reminder)
    assertFalse(defaults.actions)
    assertTrue(defaults.instruction().contains("Chỉ mô tả màn hình"))
  }

  @Test fun onlyBothOptionsPermitActions() {
    for (mic in listOf(false, true)) for (control in listOf(false, true)) {
      val options = ScreenOptions(control, mic)
      assertEquals(control && mic, options.actions)
      assertEquals(control && !mic, options.reminder)
      assertTrue(options.instruction().contains(if (mic) "Micro bật" else "Micro tắt"))
      if (!options.actions) assertTrue(options.instruction().contains("không gọi công cụ"))
      val ctx = options.stateUpdateContext()
      assertTrue(ctx.startsWith("[INTERNAL_ASSISTANT_STATE]"))
      assertFalse(ctx.contains("quyền", ignoreCase = true))
    }
  }

  @Test fun loudspeakerRejectsWeakEchoButAllowsInterruptionAndKeepsShortPauses() {
    val gate = VoiceGate()
    repeat(10) { gate.update(0.95f, 290f, true, it * 32L) }
    assertFalse(gate.active)
    repeat(3) { gate.update(0.8f, 400f, true, 400L + it * 32L) }
    assertFalse(gate.active)
    gate.update(0.8f, 400f, true, 496)
    assertTrue(gate.active)
    gate.update(0.1f, 0f, true, 995)
    assertTrue(gate.active)
    gate.update(0.1f, 0f, true, 996)
    assertFalse(gate.active)
  }

  @Test fun unconvergedEchoProtectionRaisesLoudspeakerThresholdUntilConverged() {
    val gate = VoiceGate()
    repeat(10) { gate.update(0.85f, 600f, true, it * 32L, echoProtected = false) }
    assertFalse(gate.active)
    repeat(4) { gate.update(0.85f, 1100f, true, 400L + it * 32L, echoProtected = false) }
    assertFalse(gate.active)
    gate.update(0.85f, 1100f, true, 528L, echoProtected = false)
    assertTrue(gate.active)
  }

  @Test fun quietRouteAndFallbackHaveSeparateThresholds() {
    val gate = VoiceGate()
    repeat(2) { gate.update(0.5f, 100f, false, 32L * it) }
    assertTrue(gate.active)
    val fallback = VoiceGate()
    repeat(8) { fallback.update(null, 800f, true, 10L * it) }
    assertFalse(fallback.active)
    repeat(6) { fallback.update(null, 1000f, true, 100L + 10L * it) }
    assertTrue(fallback.active)
  }
}
