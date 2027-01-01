package vn.nghetruyen.app.audio.localtts

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloneTrialsTest {
    @Test fun expandedSearchIsAutomaticAndPreservesSettings() {
        for (n in listOf(1, 2, 3, 6)) {
            val choices = CloneTrials.schedule(n)
            assertEquals(n * 6, choices.size)
            assertEquals(n * 6, choices.distinct().size)
            assertTrue(choices.map { it.sampling.style }.toSet().containsAll(listOf(16, 17)))
            for (source in 0 until n) {
                val keys = choices.filter { it.source == source }.map { it.sampling.topK }
                assertTrue(keys.containsAll(listOf(8, 10)))
            }
            for (choice in choices) {
                assertTrue(choice.sampling.useReference)
                assertTrue(choice.sampling.style in listOf(16, 17))
                assertEquals(0.95f, choice.sampling.topP)
                assertTrue(choice.sampling.penalty in 1.10f..1.20f)
                val stored = JSONObject().put("tuning", CloneTrials.tuning(choice.sampling))
                assertEquals(choice.sampling, VoiceTuning.parse(stored)?.normal)
            }
        }
    }

    @Test fun fineTuningCanWinAndDoesNotRepeatTheOriginalChoices() {
        val all = mutableSetOf<CloneTrials.Option>()
        val initial = CloneTrials.schedule(3)
        val styleWinner = initial.first { it.sampling.style == 17 }
        val improved = styleWinner.copy(sampling = styleWinner.sampling.copy(temperature = styleWinner.sampling.temperature - 0.04f))
        val winner = CloneTrials.selectTop(3, { true }, {}) { option, prompt ->
            if (prompt == CloneTrials.screening.first()) assertTrue(all.add(option))
            when (option) {
                improved -> 0.88
                styleWinner -> 0.82
                else -> 0.65
            }
        }
        assertEquals(initial.size + CloneTrials.REFINEMENTS, all.size)
        assertEquals(17, winner.first().option.sampling.style)
        assertEquals(improved, winner.first().option)
    }

    @Test fun strictTranscriptAndAudioGate() {
        assertTrue(CloneTrials.matches("Cảm ơn!", "CẢM ƠN"))
        assertFalse(CloneTrials.matches("Cảm ơn!", "Cảm ơn nhé"))
        assertFalse(CloneTrials.matches("Cảm ơn!", "Cảm ơn cảm ơn"))
        assertFalse(CloneTrials.matches("Cảm ơn!", "Cám ơn"))
        assertFalse(CloneTrials.matches("Cảm ơn!", null))
        assertTrue(CloneTrials.matches("Hôm qua tôi gặp lại một người bạn cũ.", "Hôm qua tôi gặp lại một người bạn"))
        assertTrue(CloneTrials.matches("Hôm qua tôi gặp lại một người bạn cũ.", "Hôm qua tôi gặp lại 1 người bạn cũ"))
        assertFalse(CloneTrials.matches("Hôm qua tôi gặp lại một người bạn cũ.", "Hôm qua tôi đi đâu vậy"))
        assertFalse(CloneTrials.acceptable(ShortArray(48000), "Cảm ơn"))
        val random = java.util.Random(34)
        val part = ShortArray(24000) { if (it < 21120) (random.nextInt(10000) - 5000).toShort() else 0 }
        assertTrue(CloneTrials.acceptable(part, "Cảm ơn"))
        assertFalse(CloneTrials.acceptable(part + part, "Cảm ơn"))
        assertEquals(1.0, CloneTrials.cosine(floatArrayOf(1f, 2f), floatArrayOf(2f, 4f)), 0.00001)
    }

    @Test fun aHighScoreNeverOverridesARejectedSentence() {
        val steps = mutableListOf<Int>()
        val options = CloneTrials.schedule(2)
        val best = CloneTrials.selectTop(2, { true }, { steps.add(it) }) { option, text ->
            when (option) {
                options[0] -> if (text == CloneTrials.validation.last()) null else 1.0
                options[1] -> 0.7
                else -> 0.4
            }
        }
        assertEquals(options[1], best.first().option)
        assertEquals(2, best.size)
        assertFalse(best.any { it.option == options[0] })
        assertEquals(options.size + CloneTrials.REFINEMENTS, best.first().attempts)
        assertEquals(CloneTrials.screening.size + CloneTrials.validation.size, best.first().scores.size)
        assertTrue(steps.zipWithNext().all { it.second >= it.first })
        assertEquals(99, steps.last())
        assertTrue(CloneTrials.selectTop(2, { true }, {}) { _, _ -> null }.isEmpty())
    }

    @Test(expected = InterruptedException::class)
    fun cancellationDoesNotReturnAnIncompleteWinner() {
        var count = 0
        CloneTrials.selectTop(3, { count < 10 }, {}) { _, _ -> count += 1; 0.8 }
    }

    @Test fun onlyReturnsQualifiedDistinctProfilesInScoreOrder() {
        val options = CloneTrials.schedule(1).take(6)
        val scores = listOf(0.57, 0.94, 0.76, 0.83, 0.78, 0.85)
        for (n in 1..6) {
            val available = options.take(n).zip(scores).toMap()
            val result = CloneTrials.selectTop(1, { true }, {}) { option, _ -> available[option] }
            assertEquals(available.keys.sortedByDescending { available[it] }.take(2), result.map { it.option })
            assertTrue(result.all { it.scores.size == CloneTrials.screening.size + CloneTrials.validation.size })
        }
    }

    @Test fun validatesOnlyTopCandidatesToReduceLatency() {
        val validated = mutableSetOf<CloneTrials.Option>()
        val result = CloneTrials.selectTop(3, { true }, {}) { option, prompt ->
            if (prompt in CloneTrials.validation) validated.add(option)
            0.75
        }
        assertEquals(CloneTrials.VALIDATION_LIMIT, validated.size)
        assertEquals(CloneTrials.FINALISTS_LIMIT, result.size)
    }

    @Test fun rejectsIncompleteOrChangedDownload() {
        val file = File.createTempFile("voice-check", ".bin")
        try {
            file.writeText("abc")
            val digest = RemoteModelPackage.hash(file)
            assertTrue(CloneTrials.verifiedFile(file, 3L, digest) {})
            assertFalse(CloneTrials.verifiedFile(file, 4L, digest) {})
            file.writeText("xyz")
            assertFalse(CloneTrials.verifiedFile(file, 3L, digest) {})
        } finally {
            file.delete()
        }
    }
}
