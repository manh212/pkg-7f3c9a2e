package com.google.android.accessibility.talkback.recognition

import com.google.android.accessibility.talkback.livescreencontrol.ScreenOptions
import org.junit.Assert.*
import org.junit.Test

class OnlineAssistantTest {
  @Test fun onlyBothOptionsPermitActions() {
    for (mic in listOf(false, true)) for (control in listOf(false, true)) {
      val options = ScreenOptions(control, mic)
      assertEquals(control && mic, options.actions)
      assertEquals(control && !mic, options.reminder)
      assertTrue(options.instruction().contains(if (mic) "Micro bật" else "Micro tắt"))
      if (!options.actions) assertTrue(options.instruction().contains("không gọi công cụ"))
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
