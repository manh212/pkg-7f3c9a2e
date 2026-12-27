package com.google.android.accessibility.talkback.aitts

import java.io.File
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DongLaoCloneTest {
  @get:Rule val folder = TemporaryFolder()

  private fun tone(seconds: Int) = FloatArray(24000 * seconds) {
    (.22 * sin(2 * PI * 220 * it / 24000) + .03 * sin(2 * PI * 600 * it / 24000)).toFloat()
  }

  @Test fun laterCleanSpeechBeatsClippedOpeningAndLongGaps() {
    val broken = FloatArray(120000) { if (it % 100 < 50) 1f else -1f }
    val wave = broken + FloatArray(48000) + tone(6)
    val result = DongLaoReference.select(wave, false) {}
    assertTrue(wave.take(120000).all { abs(it) == 1f })
    assertTrue(result.all { abs(it) < .3f })
    assertTrue(result.count { abs(it) > .01f } > 90000)
    assertEquals(0, result.size % 1920)
    assertTrue(result.size <= 120000)
    assertEquals(0f, result.last(), 0f)
  }

  @Test fun cleanInputPreservesTimbreAndRejectsInvalidReferences() {
    for (seconds in listOf(3, 5, 30)) {
      val input = tone(seconds)
      val clean = DongLaoReference.select(input, false) {}
      assertArrayEquals(clean, DongLaoReference.select(input, true) {}, 0f)
      assertTrue(clean.size in 37 * 1920..62 * 1920)
    }
    for (input in listOf(FloatArray(72000), FloatArray(72000) { .2f }, tone(2), tone(4).apply { this[0] = Float.NaN })) {
      assertTrue(runCatching { DongLaoReference.select(input, true) {} }.isFailure)
    }
    assertTrue(runCatching { DongLaoReference.select(tone(4), true) { throw InterruptedException() } }.exceptionOrNull() is InterruptedException)
  }

  @Test fun quietIntervalsAllowConservativeNoiseReduction() {
    val input = tone(4)
    val random = java.util.Random(45)
    for (i in input.indices) {
      if (i % 24000 < 5200) input[i] = 0f
      input[i] += (random.nextGaussian() * .005).toFloat()
    }
    val original = DongLaoReference.select(input, false) {}
    val clean = DongLaoReference.select(input, true) {}
    assertEquals(original.size, clean.size)
    fun level(x: FloatArray, quiet: Boolean) = x.indices.filter { it in 500 until x.size - 1000 &&
      (if (quiet) abs(original[it]) < .015 else abs(original[it]) > .08) }.sumOf { x[it].toDouble().pow(2) }
    assertTrue(level(clean, true) < level(original, true))
    assertTrue(level(clean, false) / level(original, false) in .95..1.05)
  }

  @Test fun privateVoiceSurvivesRenameAndPackReplacementWithoutLoss() {
    val root = folder.newFolder("clones")
    val store = DongLaoLibrary(root)
    val id = "dc-" + "a".repeat(32)
    val data = FloatArray(62 * 64) { it.toFloat() / 8192 }
    store.write(id, "Giọng mới", data)
    store.write(id, "Giọng đã đổi", store.read(id).second)
    val reopened = DongLaoLibrary(root)
    assertEquals("Giọng đã đổi", reopened.list().single().label)
    assertArrayEquals(data, reopened.read(id).second, 0f)
    for (bad in listOf("kim-vi", "../other", "dc-../draft")) {
      assertTrue(runCatching { store.write(bad, "Khác", data) }.isFailure)
    }
    assertTrue(runCatching { store.write(id, "NaN", FloatArray(64) { Float.NaN }) }.isFailure)
    File(root, id).appendBytes(byteArrayOf(1))
    assertTrue(store.list().isEmpty())
    store.delete(id)
    assertFalse(File(root, id).exists())
  }
}
