package vn.nghetruyen.app.audio.localtts

import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanSpeechTest {
    private val rate = CleanSpeech.RATE
    private fun tone(seconds: Int) = FloatArray(seconds * rate) { (0.18 * sin(it * 0.04)).toFloat() }

    @Test fun removesInteriorClippingSilenceAndBackgroundWithoutTouchingTheFile() {
        val raw = tone(8)
        raw.fill(1f, rate, 2 * rate)
        raw.fill(0f, 3 * rate, 4 * rate)
        val original = raw.copyOf()
        val clean = raw.copyOf().also { it.fill(0f, rate * 5, rate * 6) }
        val activity = FloatArray(250) { 0.95f }
        val parts = CleanSpeech.find(52000L, raw, clean, activity) {}
        assertEquals(listOf(52000L, 54000L, 56000L, 58000L), parts.map { it.at })
        val sample = CleanSpeech.candidates(parts, 30).first { it.seconds == 5.0 }
        val audio = sample.audio()
        assertEquals(5 * rate, audio.size)
        assertTrue((rate until rate + CleanSpeech.SPLICE_GAP).all { audio[it] == 0f })
        assertEquals(58000L to 60000L, sample.intervals().last())
        assertTrue(original.contentEquals(raw))
    }

    @Test fun lowVoiceProbabilityAndNoisyFallbackNeverUseTheUnfilteredSignal() {
        val raw = tone(5)
        assertTrue(CleanSpeech.find(0, raw, raw, FloatArray(157)) {}.isEmpty())
        val clean = FloatArray(raw.size) { raw[it] * 0.3f }
        val bank = CleanSpeech.Bank()
        bank.add(CleanSpeech.find(0, raw, clean, FloatArray(157) { 0.9f }) {})
        val samples = CleanSpeech.candidates(bank.best(), 30)
        assertTrue(samples.isNotEmpty())
        assertTrue(samples.all { it.mix == 1f })
        bank.add(CleanSpeech.find(80000L, raw, raw, null) {})
        assertTrue(bank.best().all { it.at >= 80000L && !it.filteredOnly })
    }

    @Test fun scansPastThirtySecondsAndHonorsTheModelLimit() {
        val bank = CleanSpeech.Bank()
        val raw = tone(8)
        for (i in 0..14) bank.add(CleanSpeech.find(i * 9000L, raw, raw, FloatArray(250) { 0.6f + i * 0.02f }) {})
        assertTrue(bank.best().sumOf { it.raw.size } <= 72 * rate)
        assertEquals(126000L, bank.best().first().at)
        val samples = CleanSpeech.candidates(bank.best(), 30)
        assertTrue(samples.map { it.seconds }.containsAll(listOf(8.0, 10.0, 32.0)))
        assertTrue(samples.size <= 24)
        assertTrue(samples.map { it.mix }.containsAll(listOf(0f, 0.65f, 1f)))
        assertFalse(samples.any { it.mix == 0.35f })
        assertFalse(CleanSpeech.candidates(bank.best(), 10).any { it.seconds > 10 })
    }

    @Test fun rejectsTooLittleUsableSpeechAndNeverRepeatsItToFillTheMinimum() {
        val input = tone(2)
        val bank = CleanSpeech.Bank()
        bank.add(CleanSpeech.find(0, input, input, null) {})
        assertTrue(CleanSpeech.candidates(bank.best(), 30).isEmpty())
    }

    @Test fun levelsQuietPiecesWithoutClipping() {
        val loud = FloatArray(rate) { (0.40 * sin(it * 0.04)).toFloat() }
        val quiet = FloatArray(rate) { (0.04 * sin(it * 0.04)).toFloat() }
        val parts = listOf(
            CleanSpeech.Part(0L, loud, loud, 0.9, false),
            CleanSpeech.Part(3000L, quiet, quiet, 0.9, false),
        )
        val audio = CleanSpeech.Sample(parts, 0, 2 * rate + CleanSpeech.SPLICE_GAP, 1f).audio()
        val firstRms = kotlin.math.sqrt((0 until rate).sumOf { audio[it].toDouble() * audio[it] } / rate)
        val secondStart = rate + CleanSpeech.SPLICE_GAP
        val secondRms = kotlin.math.sqrt((secondStart until secondStart + rate).sumOf { audio[it].toDouble() * audio[it] } / rate)
        assertTrue(kotlin.math.abs(firstRms - secondRms) < 0.03)
        assertTrue(audio.all { kotlin.math.abs(it) <= 0.851f })
    }
}
