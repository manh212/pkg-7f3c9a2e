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
    fun catalogHasExactlyThreeModelsAndTwoVoicesEach() {
        val catalogJson = JSONObject(assetFile("aitts/catalog.json").readText(Charsets.UTF_8))
        val models = catalogJson.getJSONArray("models")
        assertEquals(3, models.length())

        val ids = (0 until models.length()).map { models.getJSONObject(it).getString("id") }
        assertEquals(
            listOf(
                TurboLocalTtsBridge.MODEL_LOW_ID,
                TurboLocalTtsBridge.MODEL_MEDIUM_ID,
                TurboLocalTtsBridge.MODEL_HIGH_ID,
            ),
            ids,
        )

        for (i in 0 until models.length()) {
            val m = models.getJSONObject(i)
            assertEquals("Ngọc Huyền", m.getString("defaultVoice"))
            val voices = m.getJSONArray("voices")
            assertEquals("Model ${m.getString("id")} must have strictly 2 voices", 2, voices.length())
            assertEquals("Ngọc Huyền", voices.getJSONObject(0).getString("id"))
            assertEquals("Giọng nữ", voices.getJSONObject(0).getString("name"))
            assertEquals("Đức Trí", voices.getJSONObject(1).getString("id"))
            assertEquals("Giọng nam", voices.getJSONObject(1).getString("name"))
        }

        assertEquals(
            "https://github.com/manh212/meridian-data/releases/download/vieneu-int4-cb10-r6/manifest.json",
            RemoteModelRelease.manifestUrl(catalogJson, TurboLocalTtsBridge.MODEL_LOW_ID),
        )
        assertTrue(
            RemoteModelRelease.manifestUrl(catalogJson, TurboLocalTtsBridge.MODEL_MEDIUM_ID)
                .contains("1DKLkT5zjOkVU7zZSOUQ7kOFL5vXHBOCf"),
        )
        assertTrue(
            RemoteModelRelease.manifestUrl(catalogJson, TurboLocalTtsBridge.MODEL_HIGH_ID)
                .contains("1DKLkT5zjOkVU7zZSOUQ7kOFL5vXHBOCf"),
        )
    }

    @Test
    fun lowTierR5AcceptsEightGeneratedCodebooksAndTenReferenceFrames() {
        TurboFrameState.validatePolicy(8, 10)
        TurboFrameState.validatePolicy(14, 16)
        TurboFrameState.validatePolicy(16, 16)
        assertTrue(runCatching { TurboFrameState.validatePolicy(14, 10) }.isFailure)
        assertTrue(runCatching { TurboFrameState.validatePolicy(8, 9) }.isFailure)
        val codes = IntArray(16) { if (it < 8) it else 1024 }
        val histories = Array(16) { IntArray(1024) }
        val queues = Array(16) { java.util.ArrayDeque<Int>() }
        TurboFrameState.update(codes, histories, queues, 1024, 8)
        for (i in codes.indices) {
            assertEquals(if (i < 8) 1 else 0, histories[i].sum())
            assertEquals(if (i < 8) 1 else 0, queues[i].size)
        }
        codes[8] = 0
        assertTrue(runCatching { TurboFrameState.update(codes, histories, queues, 1024, 8) }.isFailure)
    }

    @Test
    fun cb10UsesTenHistoriesAndKeepsTheRemainingChannelsPadded() {
        TurboFrameState.validatePolicy(10, 10)
        assertTrue(runCatching { TurboFrameState.validatePolicy(10, 9) }.isFailure)
        val codes = IntArray(16) { if (it < 10) it else 1024 }
        val histories = Array(16) { IntArray(1024) }
        val queues = Array(16) { java.util.ArrayDeque<Int>() }
        TurboFrameState.update(codes, histories, queues, 1024, 10)
        for (i in codes.indices) assertEquals(if (i < 10) 1 else 0, histories[i].sum())
        assertTrue(AiVoiceModels.needsUpgrade(InternalAiTts.QUALITY_LOW, 5L))
        assertFalse(AiVoiceModels.needsUpgrade(InternalAiTts.QUALITY_LOW, 6L))
        assertFalse(AiVoiceModels.needsUpgrade(InternalAiTts.QUALITY_MEDIUM, 5L))
        assertFalse(AiVoiceModels.needsUpgrade(InternalAiTts.QUALITY_HIGH, 5L))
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
    fun cb8UpgradeRequiresIntactSharedFiles() {
        val dir = java.nio.file.Files.createTempDirectory("cb8-upgrade").toFile()
        try {
            val shared = File(dir, "voices.json").apply { writeText("abc") }
            val file = LocalModelFile("voices.json", "", 3L, RemoteModelPackage.hash(shared))
            val old = LocalTtsModel(TurboInt8Variants.INT4_ID, "test", "test", "r5", "test", 48000,
                emptyList(), listOf(file), "test", "test", "test", remoteRelease = 5L)
            val url = "https://github.com/manh212/meridian-data/releases/download/vieneu-int4-cb10-r6/"
            val part = RemotePackagePart(url + "full.zip", 9L, "a".repeat(64))
            val patch = JSONObject().put("fromRelease", 5).put("url", url + "cb8-to-cb10.zip")
                .put("size", 4).put("sha256", "b".repeat(64))
                .put("files", org.json.JSONArray(listOf("config.json", "vieneu_frame.onnx", "codec/moss_audio_tokenizer_decode_full.onnx")))
            val descriptor = JSONObject().put("package", JSONObject().put("delta", patch)).toString()
            val next = RemoteModelRelease(old.copy(revision = "r6", remoteRelease = 6L), 6L, listOf(part), part.sha256, descriptor)
            assertNotNull(LocalTtsRemoteModels.verifiedUpgrade(next, old, dir) {})
            assertTrue(LocalTtsRemoteModels.verifiedUpgrade(next, null, dir) {} == null)
            shared.writeText("abd")
            assertTrue(LocalTtsRemoteModels.verifiedUpgrade(next, old, dir) {} == null)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bundledVoiceCloneAndProjectionAssetsExist() {
        val vcJson = JSONObject(assetFile("aitts/voice_clone.json").readText(Charsets.UTF_8))
        assertTrue(vcJson.getString("revision").isNotBlank())
        assertEquals(4, vcJson.getJSONArray("files").length())
        assertTrue(assetFile("aitts/moss_audio_tokenizer_encode_blocked.onnx").length() > 100_000L)
        assertTrue(assetFile("aitts/turbo_projection.onnx").length() > 100L)
        assertTrue(assetFile("aitts/turbo_projection_gemm.onnx").length() > 100L)
    }

    @Test
    fun qualityTierMapsToExpectedModelsAndClamps() {
        assertEquals(-1, InternalAiTts.QUALITY_DEFAULT)
        assertEquals(0, InternalAiTts.QUALITY_LOW)
        assertEquals(TurboLocalTtsBridge.MODEL_LOW_ID, AiVoiceModels.modelIdForQuality(InternalAiTts.QUALITY_LOW))
        assertEquals(TurboLocalTtsBridge.MODEL_MEDIUM_ID, AiVoiceModels.modelIdForQuality(InternalAiTts.QUALITY_MEDIUM))
        assertEquals(TurboLocalTtsBridge.MODEL_HIGH_ID, AiVoiceModels.modelIdForQuality(InternalAiTts.QUALITY_HIGH))
        assertEquals(InternalAiTts.QUALITY_LOW, InternalAiTts.clampQuality(-5))
        assertEquals(InternalAiTts.QUALITY_LOW, InternalAiTts.clampQuality(99))
    }

    @Test
    fun hardwareAndRuntimePoliciesMatchPerModelOptimizations() {
        assertEquals("aitts/turbo_projection.onnx", TurboInt8Variants.projectionAsset(TurboLocalTtsBridge.MODEL_LOW_ID))
        assertEquals("aitts/turbo_projection_gemm.onnx", TurboInt8Variants.projectionAsset(TurboLocalTtsBridge.MODEL_MEDIUM_ID))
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
        val ids = listOf(TurboLocalTtsBridge.MODEL_LOW_ID, TurboLocalTtsBridge.MODEL_MEDIUM_ID, TurboLocalTtsBridge.MODEL_HIGH_ID)
        for (tier in listOf(0, 2, 1, 0, 1, 2, 0)) {
            val reads = mutableListOf<String>()
            val selected = AiVoiceModels.selectInstalled(tier) { id ->
                reads.add(id)
                id.takeIf { it in ids }
            }
            assertEquals(ids[tier], selected)
            assertEquals(listOf(ids[tier]), reads)
        }
        assertEquals(ids[1], AiVoiceModels.selectInstalled(2) { it.takeIf { id -> id != ids[2] } })
        assertEquals(ids[0], AiVoiceModels.selectInstalled(1) { it.takeIf { id -> id != ids[1] } })
        assertEquals(ids[2], AiVoiceModels.selectInstalled(0) { it.takeIf { id -> id == ids[2] } })
        assertTrue(AiVoiceModels.selectInstalled<String>(1) { null } == null)
    }

    @Test
    fun allTiersUseFourThreadsOnXnnpackAndOnCpuFallback() {
        for (tier in 0..2) {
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
            "sea-g2p", "huggingface", "google drive", "nghetruyen",
        )
        for (path in listOf("values/ai_tts_strings.xml", "values-vi/ai_tts_strings.xml")) {
            val xml = resFile(path).readText(Charsets.UTF_8).lowercase()
            for (term in forbidden) {
                assertFalse("Leaked term '$term' found in $path", xml.contains(term))
            }
        }
    }
}
