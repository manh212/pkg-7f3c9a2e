package vn.nghetruyen.app.audio.localtts

import com.google.android.accessibility.talkback.aitts.AiVoiceModels
import com.google.android.accessibility.utils.output.InternalAiTts
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * End-to-end JVM unit tests for the 3-model AI Voice upgrade:
 * - Pure-Kotlin ByteLevelBpeTokenizer exact token parity
 * - catalog.json 3-model & strictly 2-voice (Giọng nữ / Giọng nam) integrity
 * - voice_clone.json & bundled ONNX assets integrity
 * - Quality-tier mapping, hardware session policies, Vietnamese chunking & audio pause alignment
 * - Voice cloning 3..30s trim bounds validation
 * - Stealth UI string audit (zero leaked model/technical names)
 */
class AiVoicePipelineTest {

    @Test
    fun cloningRequiresHighRegardlessOfPlaybackTier() {
        assertEquals(InternalAiTts.QUALITY_HIGH, AiVoiceModels.CLONE_QUALITY)
        assertEquals(TurboLocalTtsBridge.MODEL_HIGH_ID, AiVoiceModels.modelIdForQuality(AiVoiceModels.CLONE_QUALITY))
    }

    @Test
    fun sampleCopyCleansUpAfterCancellationAndPreservesSourceBytes() {
        val directory = java.nio.file.Files.createTempDirectory("sample").toFile()
        try {
            val target = File(directory, "sample.audio")
            val bytes = ByteArray(90000) { it.toByte() }
            var checks = 0
            val cancelled = runCatching {
                VoiceOriginalFile.copy(bytes.inputStream(), target) {
                    if (++checks == 2) throw InterruptedException()
                }
            }
            assertTrue(cancelled.exceptionOrNull() is InterruptedException)
            assertTrue(directory.listFiles()!!.isEmpty())
            VoiceOriginalFile.copy(bytes.inputStream(), target) {}
            assertArrayEquals(bytes, target.readBytes())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun assetFile(relPath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relPath"),
            File("talkback/src/main/assets/$relPath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Asset not found: $relPath (cwd=${File(".").absolutePath})")
    }

    private fun resFile(relPath: String): File {
        val candidates = listOf(
            File("src/main/res/$relPath"),
            File("talkback/src/main/res/$relPath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Res file not found: $relPath")
    }

    @Test
    fun catalogHasExactlyTwoModelsAndTwoVoicesEach() {
        val catalogJson = JSONObject(assetFile("aitts/catalog.json").readText(Charsets.UTF_8))
        val models = catalogJson.getJSONArray("models")
        assertEquals(2, models.length())

        val ids = (0 until models.length()).map { models.getJSONObject(it).getString("id") }
        assertEquals(
            listOf(
                TurboLocalTtsBridge.MODEL_LOW_ID,
                TurboLocalTtsBridge.MODEL_HIGH_ID,
            ),
            ids,
        )

        for (i in 0 until models.length()) {
            val m = models.getJSONObject(i)
            assertEquals("Đức Trí", m.getString("defaultVoice"))
            val voices = m.getJSONArray("voices")
            assertEquals("Model ${m.getString("id")} must have strictly 2 voices", 2, voices.length())
            assertEquals("Ngọc Huyền", voices.getJSONObject(0).getString("id"))
            assertEquals("Giọng nữ", voices.getJSONObject(0).getString("name"))
            assertEquals("Đức Trí", voices.getJSONObject(1).getString("id"))
            assertEquals("Giọng nam", voices.getJSONObject(1).getString("name"))
        }

        assertTrue(
            RemoteModelRelease.manifestUrl(catalogJson, TurboLocalTtsBridge.MODEL_LOW_ID)
                .contains("/api/v1/assets/voice-manifest"),
        )
        assertTrue(
            RemoteModelRelease.manifestUrl(catalogJson, TurboLocalTtsBridge.MODEL_HIGH_ID)
                .contains("/api/v1/assets/voice-manifest"),
        )
    }

    @Test
    fun staticCueReceivesSamplesBeforePlaybackAndPitchRises() {
        var writes = 0
        assertTrue(AiVoiceModels.prepareStaticCue(android.media.AudioTrack.STATE_NO_STATIC_DATA, 32) {
            writes++
            32
        })
        assertEquals(1, writes)
        assertFalse(AiVoiceModels.prepareStaticCue(android.media.AudioTrack.STATE_UNINITIALIZED, 32) {
            error("Uninitialized track")
        })
        assertFalse(AiVoiceModels.prepareStaticCue(android.media.AudioTrack.STATE_INITIALIZED, 32) { 10 })
        for (i in 1..100) assertTrue(AiVoiceModels.progressPitch(i) > AiVoiceModels.progressPitch(i - 1))
    }

    @Test
    fun onlyWithdrawnLowTierArchivesAreExcludedFromInstalledVoices() {
        val low = TurboLocalTtsBridge.MODEL_LOW_ID
        val archived = listOf(
            "52b7921b92650c150ec25f144153b26e7b747f61e5afa0494324884accbcd96e",
            "a595a6ac3b86db1863320dedd5f0fcbd0c01086aa5c9695f6282a1429ea27a73",
            "04c338a170781dd2375da22888ba4b1ad51f2f006a1d438f1b9884a56be9c17b",
        )
        for (hash in archived) {
            assertTrue(RemoteModelStore.isRetiredArchive(low, hash))
            assertFalse(RemoteModelStore.isRetiredArchive(TurboLocalTtsBridge.MODEL_HIGH_ID, hash))
        }
        assertFalse(RemoteModelStore.isRetiredArchive(low, "7dd0152ad6d0950e04a8f2eda771dfc7537046a60269856b2aa0e1e2090113d2"))
    }

    @Test
    fun bundledVoiceCloneAndProjectionAssetsExist() {
        val vcJson = JSONObject(assetFile("aitts/voice_clone.json").readText(Charsets.UTF_8))
        assertTrue(vcJson.getString("revision").isNotBlank())
        assertEquals(4, vcJson.getJSONArray("files").length())
        assertTrue(assetFile("aitts/turbo_projection.onnx").length() > 100L)
        assertTrue(assetFile("aitts/turbo_projection_gemm.onnx").length() > 100L)
    }

    @Test
    fun qualityTierMapsToExpectedModelsAndClamps() {
        assertEquals(-1, InternalAiTts.QUALITY_DEFAULT)
        assertEquals(0, InternalAiTts.QUALITY_LOW)
        assertEquals(TurboLocalTtsBridge.MODEL_LOW_ID, AiVoiceModels.modelIdForQuality(InternalAiTts.QUALITY_LOW))
        assertEquals(TurboLocalTtsBridge.MODEL_LOW_ID, AiVoiceModels.modelIdForQuality(1))
        assertEquals(TurboLocalTtsBridge.MODEL_HIGH_ID, AiVoiceModels.modelIdForQuality(InternalAiTts.QUALITY_HIGH))
        assertEquals(InternalAiTts.QUALITY_LOW, InternalAiTts.clampQuality(-5))
        assertEquals(InternalAiTts.QUALITY_LOW, InternalAiTts.clampQuality(1))
        assertEquals(InternalAiTts.QUALITY_LOW, InternalAiTts.clampQuality(99))
    }

    @Test
    fun hardwareAndRuntimePoliciesMatchPerModelOptimizations() {
        assertEquals("aitts/turbo_projection.onnx", TurboInt8Variants.projectionAsset(TurboLocalTtsBridge.MODEL_LOW_ID))
        assertEquals("aitts/turbo_projection_gemm.onnx", TurboInt8Variants.projectionAsset(TurboLocalTtsBridge.MODEL_HIGH_ID))

        val int4Policy = TurboSessionPolicy.resolve(
            LocalTtsRuntimeProfile(engine = "vieneu-turbo", modelId = TurboLocalTtsBridge.MODEL_LOW_ID, modelRevision = "r4", backend = LocalTtsRuntimeBackend.CPU, threads = 2, deviceFingerprint = "test"),
            "vieneu_frame.onnx",
        )
        assertEquals(LocalTtsRuntimeBackend.CPU, int4Policy.backend)
        assertTrue(int4Policy.threads >= 1)

        val fp32Policy = TurboSessionPolicy.resolve(
            LocalTtsRuntimeProfile(engine = "vieneu-turbo", modelId = TurboLocalTtsBridge.MODEL_HIGH_ID, modelRevision = "r1", backend = LocalTtsRuntimeBackend.CPU, threads = 4, deviceFingerprint = "test"),
            "vieneu_prefill.onnx",
        )
        assertTrue(fp32Policy.threads >= 1)
    }

    @Test
    fun allInstalledTiersFollowEachRequestWithoutCheckingOtherModels() {
        val normal = TurboLocalTtsBridge.MODEL_LOW_ID
        val high = TurboLocalTtsBridge.MODEL_HIGH_ID
        val ids = setOf(normal, high)
        for ((tier, expected) in listOf(0 to normal, 2 to high, 1 to normal, 0 to normal, 2 to high)) {
            val reads = mutableListOf<String>()
            val selected = AiVoiceModels.selectInstalled(tier) { id ->
                reads.add(id)
                id.takeIf { it in ids }
            }
            assertEquals(expected, selected)
            assertEquals(listOf(expected), reads)
        }
        assertEquals(normal, AiVoiceModels.selectInstalled(2) { it.takeIf { id -> id != high } })
        assertEquals(high, AiVoiceModels.selectInstalled(0) { it.takeIf { id -> id == high } })
        assertTrue(AiVoiceModels.selectInstalled<String>(0) { null } == null)
    }

    @Test
    fun allTiersUseFourThreadsOnXnnpackAndOnCpuFallback() {
        for (tier in listOf(0, 2)) {
            val model = LocalTtsModel(
                id = AiVoiceModels.modelIdForQuality(tier), engine = "vieneu-turbo", name = "test",
                revision = "r1", defaultVoice = "test", sampleRate = 48000, voices = emptyList(),
                files = emptyList(), familyId = "turbo", familyName = "turbo", variantLabel = "test",
                runtimeDefaults = RemoteRuntimeDefaults("CPU", 2, 1, "projection.onnx"),
            )
            val opened = mutableListOf<LocalTtsRuntimeBackend>()
            val afterFailure = LocalTtsRuntimeProfiles.openVoice(model, null, { true }) { profile, reason ->
                opened.add(profile.backend)
                if (reason == null) throw XnnpackSetupFailure("projection", IllegalStateException())
                assertTrue(reason.contains("projection"))
                profile
            }
            assertEquals(listOf(LocalTtsRuntimeBackend.XNNPACK, LocalTtsRuntimeBackend.CPU), opened)
            assertEquals(4, afterFailure.threads)
            val missing = LocalTtsRuntimeProfiles.openVoice(model, null, { false }) { profile, reason ->
                assertEquals("provider_unavailable", reason)
                profile
            }
            assertEquals(LocalTtsRuntimeBackend.CPU, missing.backend)
            assertEquals(4, missing.threads)
            val preferred = LocalTtsRuntimeProfiles.openVoice(model, null, { true }) { profile, reason ->
                assertTrue(reason == null)
                profile
            }
            val fallback = LocalTtsRuntimeProfiles.cpuFallback(model)
            assertEquals(model.id, fallback.modelId)
            assertEquals(model.revision, fallback.modelRevision)
            for (stage in listOf("vieneu_prefill.onnx", "vieneu_decode_step.onnx", "vieneu_frame.onnx",
                "vieneu_acoustic_cached.onnx", "projection", "codec/moss_audio_tokenizer_decode_full.onnx")) {
                val primary = TurboSessionPolicy.resolve(preferred, stage)
                assertEquals(LocalTtsRuntimeBackend.XNNPACK, primary.backend)
                assertEquals(4, primary.xnnpackThreads)
                assertEquals(1, primary.ortThreads)
                val cpu = TurboSessionPolicy.resolve(fallback, stage)
                assertEquals(LocalTtsRuntimeBackend.CPU, cpu.backend)
                assertEquals(4, cpu.ortThreads)
                assertEquals(0, cpu.xnnpackThreads)
            }
        }
    }

    @Test
    fun normalSpeechKeepsACompleteGreetingTogether() {
        val text = "Xin chào các bạn. Hôm nay chúng ta cùng nghe thử giọng đọc tiếng Việt."
        assertEquals(text, TurboLocalTtsBridge.splitSpeech(text, 140).single().text)
        val longer = List(5) { text }.joinToString(" ")
        val pieces = TurboLocalTtsBridge.splitSpeech(longer, 140)
        assertTrue(pieces.first().text.length > 48)
        assertEquals(longer, pieces.joinToString(" ") { it.text })
    }

    @Test
    fun longFileNamesSplitIntoShortChunksWithoutLosingTrailingMetadata() {
        val text = "Tệp\n\nrecord_1798375016102_8c1d459f-a948-4b4d-8b7d-153655ba42ed.wav\n2,0 MB ｜ 27 tháng 12 19:37"
        val pieces = TurboLocalTtsBridge.splitSpeechForScreenReader(text)
        assertTrue(pieces.size >= 4)
        assertEquals("Tệp", pieces.first().text)
        assertEquals("2,0 MB ｜ 27 tháng 12 19:37", pieces.last().text)
        val filePieces = pieces.subList(1, pieces.size - 1)
        assertTrue(filePieces.size >= 2)
        assertTrue(filePieces.all { it.text.length <= 36 })
        assertEquals(
            "record_1798375016102_8c1d459f-a948-4b4d-8b7d-153655ba42ed.wav",
            filePieces.joinToString("") { it.text },
        )
    }

    @Test
    fun vietnameseSpeechChunkerAndAudioQualityWork() {
        val text = "Xin chào bạn. Đây là câu kiểm thử thứ nhất, có dấu phẩy để ngắt nhịp! Còn đây là câu thứ hai?"
        val pieces = TurboLocalTtsBridge.splitSpeech(text, 60)
        assertTrue(pieces.size >= 2)
        assertTrue(pieces.all { it.text.isNotBlank() })

        val tone = FloatArray(4800) { i -> if (i in 480..4320) 0.25f else 0f }
        val tail = TurboLocalTtsBridge.trailingSilenceSamples(tone, 48_000)
        assertTrue(tail >= 0)
        val pad = TurboLocalTtsBridge.pausePaddingSamples(tail, tone, 48_000, 120)
        assertTrue(pad >= 0)
    }

    @Test
    fun voiceReferenceRangeEnforcesThreeToThirtySeconds() {
        val valid = VoiceReferenceRange.fromBounds("0.00", "30.00")
        assertEquals(0L, valid.startUs)
        assertEquals(30_000_000L, valid.endUs)
        valid.requireWithinLimit(30, "")

        val mid = VoiceReferenceRange.fromBounds("5.50", "12.50")
        assertEquals(7.0, mid.durationSeconds, 0.01)

        try {
            VoiceReferenceRange.fromBounds("0.00", "2.00")
            fail("Expected IllegalArgumentException for < 3s")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            VoiceReferenceRange.fromBounds("0.00", "31.00")
            fail("Expected IllegalArgumentException for > 30s")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun byteLevelBpeTokenizerMatchesExactReferenceIds() {
        val sampleTokenizer = File("/tmp/vieneu_tokenizer.json")
        if (!sampleTokenizer.isFile) return
        val tok = ByteLevelBpeTokenizer.load(sampleTokenizer)
        tok.use {
            assertArrayEquals(
                longArrayOf(159, 149, 154, 93, 358, 245, 193, 141, 327, 163, 94),
                it.encode("sin1 tɕaːw2"),
            )
            assertArrayEquals(
                longArrayOf(3, 159, 149, 154, 93, 358, 245, 193, 141, 327, 163, 94, 4),
                it.encode("<|TEXT_PROMPT_START|>sin1 tɕaːw2<|TEXT_PROMPT_END|>"),
            )
            assertArrayEquals(
                longArrayOf(116, 145, 152, 152, 155, 88, 361, 155, 158, 152, 144, 77, 76, 93, 94, 95),
                it.encode("Hello, world! 123"),
            )
        }
    }

    @Test
    fun byteLevelBpeTokenizerParsesAndEncodesWithoutUnicodeClassFlag() {
        val minimalJson = """
            {
              "model": {
                "vocab": {
                  "h": 1,
                  "i": 2,
                  "hi": 3,
                  "Ġ": 4,
                  "1": 5,
                  "<|START|>": 10
                },
                "merges": ["h i"]
              },
              "added_tokens": [
                {"id": 10, "content": "<|START|>"}
              ],
              "normalizer": {"type": "NFC"},
              "pre_tokenizer": {
                "type": "Sequence",
                "pretokenizers": [
                  {
                    "type": "Split",
                    "pattern": {
                      "Regex": "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}| ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+"
                    }
                  },
                  {"type": "ByteLevel", "add_prefix_space": false}
                ]
              }
            }
        """.trimIndent()
        ByteLevelBpeTokenizer.parse(minimalJson).use { tok ->
            assertArrayEquals(longArrayOf(10, 3, 4, 5), tok.encode("<|START|>hi 1"))
        }
        assertNotNull(ByteLevelBpeTokenizer.compileSplitPattern("\\p{L}+|\\p{N}|\\s+"))
    }

    @Test
    fun userFacingStringsContainNoLeakedModelOrTechNames() {
        val forbidden = listOf(
            "vieneu", "turbo", "onnx", "int4", "int8", "fp32", "moss",
            "sea-g2p", "huggingface", "google drive", "nghetruyen", "donglao", "lượng tử",
        )
        for (path in listOf("values/ai_tts_strings.xml", "values-vi/ai_tts_strings.xml")) {
            val xml = resFile(path).readText(Charsets.UTF_8).lowercase()
            for (term in forbidden) {
                assertFalse("Leaked term '$term' found in $path", xml.contains(term))
            }
        }
    }

    @Test
    fun referenceQualityKeepsCleanShortClipIntact() {
        val rate = 24000
        val wave = FloatArray(rate * 5) { (0.3 * kotlin.math.sin(2.0 * Math.PI * 220.0 * it / rate)).toFloat() }
        val result = VoiceReferenceQuality.selectForCodec(wave, rate)
        assertFalse(result.trimmed)
        assertEquals(0, result.clippedFrames)
        assertEquals(wave.size, result.samples.size)
    }

    @Test
    fun referenceQualityAvoidsClippedSegmentAndTrimsLongClip() {
        val rate = 24000
        val total = rate * 14
        val wave = FloatArray(total) { i ->
            val sec = i.toDouble() / rate
            when {
                sec < 3.0 -> 1.0f
                sec in 3.0..3.4 -> 0.0f
                sec in 3.4..11.2 -> (0.3 * kotlin.math.sin(2.0 * Math.PI * 200.0 * i / rate)).toFloat()
                sec in 11.2..11.6 -> 0.0f
                else -> 1.0f
            }
        }
        val codec = VoiceReferenceQuality.selectForCodec(wave, rate)
        assertTrue(codec.trimmed)
        assertTrue(codec.clippedFrames > 0)
        assertTrue(codec.startSample >= (2.9 * rate).toInt())
        assertTrue(codec.endSample <= (11.7 * rate).toInt())
        assertTrue(codec.samples.size <= 8 * rate)
        assertEquals(0f, codec.samples.first(), 1e-6f)
        assertEquals(0f, codec.samples.last(), 1e-6f)
        val speaker = VoiceReferenceQuality.selectForSpeaker(wave, rate)
        assertTrue(speaker.startSample >= (2.9 * rate).toInt())
        assertTrue(speaker.endSample <= (11.7 * rate).toInt())
        assertEquals(100, VieNeuTurboRuntime.CUSTOM_REFERENCE_FRAME_LIMIT)
    }
}
