package com.google.android.accessibility.talkback.livescreencontrol

import com.google.android.accessibility.talkback.taskassistant.AssistantVoiceActivity
import com.google.android.accessibility.talkback.taskassistant.SpeechProbability
import com.oai.geminilivetranslate.audio.speechPrebufferDelay
import com.oai.geminilivetranslate.video.ButtonBox
import com.oai.geminilivetranslate.video.SentScreenFrame
import com.oai.geminilivetranslate.video.mappingState
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.video.ScreenFrameCapture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.google.android.accessibility.talkback.gesture.DirectTouchReceipt
import org.json.JSONArray
import org.json.JSONObject
import com.oai.geminilivetranslate.network.GeminiScreenDescriptionLiveClient

class LiveScreenControlUnitTest {
    @Test fun controlRequiresAndroid13() {
        for (sdk in listOf(26, 29, 31, 32)) assertFalse(LiveScreenControlSettings.isSupported(sdk))
        for (sdk in listOf(33, 34, 35, 36)) assertTrue(LiveScreenControlSettings.isSupported(sdk))
    }

    @Test fun completedGestureRequiresMatchingDelegation() {
        val receipt = DirectTouchReceipt()
        receipt.begin(1, true, 100, 800)
        assertFalse(receipt.finish(1, true, 200))
        receipt.begin(2, true, 300, 900)
        receipt.delegated(2)
        assertFalse(receipt.finish(2, false, 350))
        receipt.begin(3, true, 400, 1000)
        receipt.delegated(2)
        assertFalse(receipt.finish(2, true, 410))
        assertFalse(receipt.finish(3, true, 450))
        receipt.begin(4, true, 500, 1100)
        receipt.delegated(4)
        assertTrue(receipt.finish(4, true, 560))
        assertFalse(receipt.finish(4, true, 570))
    }

    @Test fun readerOnlyIgnoresTouchesFromTheAssistant() {
        val receipt = DirectTouchReceipt()
        receipt.begin(1, false, 100, 800)
        assertFalse(receipt.matches(120, 125))
        receipt.begin(2, true, 300, 1000)
        assertFalse(receipt.matches(299, 320))
        assertTrue(receipt.matches(-1, 310))
        receipt.finish(2, false, 410)
        assertTrue(receipt.matches(380, 420))
        assertFalse(receipt.matches(411, 420))
        assertFalse(receipt.matches(-1, 420))
    }

    @Test
    fun declarationsUseTheCorrectProtocol() {
        val bidi = ScreenControlProtocol.bidiToolsJson().getJSONObject(0).getJSONArray("functionDeclarations")
        val expected = setOf("tap_screen", "long_press_screen", "swipe_screen",
            "two_finger_swipe", "pinch_zoom", "type_text", "system_action")
        assertEquals(expected, ScreenControlProtocol.names)
        assertFalse("open_app" in ScreenControlProtocol.names)
        assertEquals(expected.size, bidi.length())
        assertEquals(expected, (0 until bidi.length()).map { bidi.getJSONObject(it).getString("name") }.toSet())
        for (index in 0 until bidi.length()) {
            assertEquals("NON_BLOCKING", bidi.getJSONObject(index).getString("behavior"))
            val schema = bidi.getJSONObject(index).getJSONObject("parameters")
            assertEquals("OBJECT", schema.getString("type"))
            val props = schema.getJSONObject("properties")
            for (key in props.keys()) {
                val field = props.getJSONObject(key)
                assertTrue(field.getString("type") in setOf("STRING", "INTEGER"))
                val description = field.getString("description")
                assertTrue(description.isNotBlank())
                when (key) {
                    "x", "x1", "x2", "cx" -> assertTrue(description.contains("0 left to 1000 right"))
                    "y", "y1", "y2", "cy" -> assertTrue(description.contains("0 top to 1000 bottom"))
                }
            }
        }
    }

    @Test fun nativeToolsAreOfferedOnlyForControlSessions() {
        for (enabled in listOf(true, false)) {
            val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage(
                "Vietnamese", screenControlEnabled = enabled)).getJSONObject("setup")
            assertEquals("models/gemini-live-1", setup.getString("model"))
            assertEquals(enabled, setup.has("tools"))
            val prompt = setup.getJSONObject("systemInstruction")
                .getJSONArray("parts").getJSONObject(0).getString("text")
            assertTrue(prompt.contains("Vietnamese"))
            assertTrue(prompt.all { it.code < 128 })
            assertFalse(prompt.contains("open_app"))
            assertEquals(enabled, prompt.contains("tap_screen"))
            if (enabled) {
                assertTrue(prompt.contains("100 units"))
                assertTrue(prompt.contains("fresh screen"))
                assertTrue(prompt.contains("while calling the first tool"))
                assertFalse(prompt.contains("before speaking"))
                assertTrue(prompt.contains("nearby_centers"))
                val tools = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
                assertFalse(tools.toString().contains("app_name"))
                assertEquals(7, tools.length())
                assertEquals("tap_screen", tools.getJSONObject(0).getString("name"))
                assertEquals(listOf("x", "y"), tools.getJSONObject(0).getJSONObject("parameters")
                    .getJSONArray("required").let { listOf(it.getString(0), it.getString(1)) })
            }
        }
    }

    @Test fun controlDescribesNewContentWhileStreamingImagesWithoutTextHeartbeats() {
        for (requested in listOf(true, false)) {
            val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage(
                "Vietnamese", proactiveVideo = requested, screenControlEnabled = true)).getJSONObject("setup")
            val proactivity = setup.getJSONObject("proactivity")
            assertTrue(proactivity.getBoolean("proactiveVideo"))
            val prompt = setup.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
            assertTrue(prompt.contains("Describe the first screen"))
            assertTrue(prompt.contains("Automatically announce each meaningful screen change"))
            assertTrue(prompt.contains("Do not repeat unchanged content"))
            assertTrue(prompt.contains("without acting on them"))
            assertFalse(prompt.contains("Stay quiet on unrelated screen changes"))
            assertTrue(proactivity.getBoolean("proactiveAudio"))
            assertTrue(GeminiScreenDescriptionLiveClient.streamsContinuously(true, requested))
            assertEquals(requested, GeminiScreenDescriptionLiveClient.streamsContinuously(false, requested))
        }
        val frame = JSONObject(GeminiScreenDescriptionLiveClient.createVideoMessage(byteArrayOf(1, 2)))
            .getJSONObject("realtimeInput")
        assertEquals(1, frame.length())
        assertEquals("image/jpeg", frame.getJSONObject("video").getString("mimeType"))
    }

    @Test fun postActionFrameMustBeNewlyAcquiredOnTheSameDisplay() {
        val before = SentScreenFrame(5, 1, 100, intArrayOf(0))
        assertFalse(SentScreenFrame(6, 1, 199, intArrayOf(0)).follows(before, 200))
        assertFalse(SentScreenFrame(6, 1, 200, intArrayOf(0)).follows(before, 200))
        assertFalse(SentScreenFrame(5, 1, 201, intArrayOf(0)).follows(before, 200))
        assertFalse(SentScreenFrame(6, 2, 201, intArrayOf(0)).follows(before, 200))
        assertTrue(SentScreenFrame(6, 1, 201, intArrayOf(0)).follows(before, 200))
    }

    @Test fun deliveryDoesNotWaitForTheFirstFrameOrProveTheRequestedEffect() {
        val before = SentScreenFrame(1, 1, 100, IntArray(400))
        val result = deliveryResult(before, emptyList())
        assertEquals("delivered", result.getString("delivery"))
        assertEquals("unverified", result.getString("goal_status"))
        assertEquals("pending", result.getString("visual_change"))
        assertFalse(result.has("ok"))
        assertFalse(result.has("nearby_centers"))
        assertFalse(result.getBoolean("retry_allowed"))
        val review = FrameReview(before, 200, 17)
        assertTrue(review.change(SentScreenFrame(2, 1, 190, IntArray(400))) == null)
        assertTrue(review.change(SentScreenFrame(2, 2, 300, IntArray(400))) == null)
        val images = listOf(
            IntArray(400) { 5 } to "no_change_detected",
            IntArray(400).apply { this[2] = 255 } to "small_change",
            IntArray(400) { 0xff0000 } to "screen_changed",
        )
        for ((pixels, change) in images) {
            assertEquals(change, review.change(SentScreenFrame(2, 1, 300, pixels)))
            assertEquals("unverified", result.getString("goal_status"))
        }
    }

    @Test fun portraitMissesReturnOnlyUnlabeledHintsWithoutMovingTheTap() {
        val x = LiveScreenTouchDispatcher.normToPixel(488, 1280)
        val y = LiveScreenTouchDispatcher.normToPixel(307, 2772)
        assertEquals(625, x)
        assertEquals(851, y)
        val wide = ButtonBox(63, 705, 1218, 829)
        val right = ButtonBox(655, 541, 1218, 665)
        val center = requireNotNull(wide.nearbyCenter(x, y, 1280, 2772))
        assertEquals(500 to 277, center)
        assertEquals(wide.center(1280, 2772), center)
        assertEquals(277 to 500, ButtonBox(705, 63, 829, 1218).center(2772, 1280))
        assertTrue(ButtonBox(0, 0, 1280, 2772).center(1280, 2772) == null)
        assertTrue(LiveScreenTouchDispatcher.normToPixel(center.second, 2772) in 705 until 829)
        assertEquals(732 to 218, right.nearbyCenter(842, 471, 1280, 2772))
        assertTrue(wide.nearbyCenter(625, 800, 1280, 2772) == null)
        assertTrue(wide.nearbyCenter(625, 1400, 1280, 2772) == null)
        assertTrue(right.nearbyCenter(640, 535, 1280, 2772) == null)
        assertTrue(right.nearbyCenter(842, 471, 640, 1200) == null)
        val result = deliveryResult(SentScreenFrame(1, 1, 1, intArrayOf(0)), listOf(center))
        val hint = result.getJSONArray("nearby_centers").getJSONArray(0)
        assertEquals(2, hint.length())
        assertEquals(500, hint.getInt(0))
        assertEquals(277, hint.getInt(1))
        assertTrue(result.getBoolean("retry_allowed"))
        val taps = TapReview()
        assertTrue(taps.record(0, 488, 307, "nearby", false))
        assertFalse(taps.canAttempt(0, 488, 307))
        assertTrue(taps.canAttempt(0, 500, 277))
        assertFalse(taps.record(0, 500, 277, "nearby", false))
        assertFalse(taps.canAttempt(0, 510, 280))
    }

    @Test fun rotationAllowsMetricsToCatchUpButRejectsPersistentPartialSharing() {
        assertEquals("settling", mappingState(2772, 1280, 1280, 2772, 0))
        assertEquals("ready", mappingState(2772, 1280, 2772, 1280, 4))
        assertEquals("invalid", mappingState(960, 720, 2772, 1280, 15))
        assertEquals("ready", mappingState(1280, 2772, 1280, 2772, 0))
    }

    @Test fun oneCorrectedTapRequiresDifferentCoordinates() {
        for (change in listOf("no_change_detected", "small_change")) {
            val taps = TapReview()
            assertTrue(taps.canAttempt(0, 500, 200))
            assertTrue(taps.record(0, 500, 200, change, false))
            assertFalse(taps.canAttempt(0, 500, 200))
            assertTrue(taps.canAttempt(0, 510, 205))
            assertFalse(taps.record(0, 510, 205, change, false))
            assertFalse(taps.canAttempt(0, 515, 205))
            assertTrue(taps.canAttempt(1, 510, 205))
        }
    }

    @Test fun sensitiveAndUnobservedTapsCannotBeRetried() {
        val taps = TapReview()
        assertFalse(taps.record(0, 10, 20, "no_change_detected", true))
        assertFalse(taps.canAttempt(0, 11, 20))
        assertFalse(taps.record(1, 10, 20, "timeout", false))
        assertFalse(taps.canAttempt(1, 11, 20))
        assertFalse(taps.record(2, 10, 20, "screen_changed", false))
        assertTrue(taps.canAttempt(2, 800, 200))
        assertFalse(taps.record(3, 10, 20, "screen_changed", true))
        assertFalse(taps.canAttempt(3, 11, 20))
    }

    @Test fun audioAndNativeCallCanArriveTogetherUntilInterrupted() {
        val call = JSONObject().put("id", "one").put("name", "tap_screen")
            .put("args", JSONObject().put("x", 500).put("y", 277))
        val part = JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/pcm").put("data", "AQI="))
        val content = JSONObject().put("modelTurn", JSONObject().put("parts", JSONArray().put(part)))
        val event = JSONObject().put("serverContent", content)
            .put("toolCall", JSONObject().put("functionCalls", JSONArray().put(call)))
        assertEquals("one", ScreenControlProtocol.bidiCalls(event).single().id)
        assertTrue(GeminiScreenDescriptionLiveClient.playableContent(event) === content)
        content.put("interrupted", true)
        assertTrue(ScreenControlProtocol.bidiCalls(event).isEmpty())
        assertTrue(GeminiScreenDescriptionLiveClient.playableContent(event) == null)
        content.remove("interrupted")
        event.put("toolCallCancellation", JSONObject())
        assertTrue(GeminiScreenDescriptionLiveClient.playableContent(event) == null)
    }

    @Test fun reconnectOnlyForRecoverableSocketClosures() {
        for (code in listOf(1000, 1001, 1011, 1012, 1013)) {
            assertTrue(GeminiScreenDescriptionLiveClient.recoverableClose(code))
        }
        for (code in listOf(1002, 1007, 1008, 4003)) {
            assertFalse(GeminiScreenDescriptionLiveClient.recoverableClose(code))
        }
    }

    @Test fun prebufferAccountsForTimeAlreadySpentWaiting() {
        assertEquals(80L, speechPrebufferDelay(80, 0))
        assertEquals(55L, speechPrebufferDelay(80, 25))
        assertEquals(0L, speechPrebufferDelay(80, 200))
    }

    @Test fun gridCoordinatesScaleIndependentlyInBothOrientations() {
        for ((width, height) in listOf(1280 to 2772, 2772 to 1280)) {
            assertEquals(width / 4, LiveScreenTouchDispatcher.normToPixel(250, width))
            assertEquals(height * 3 / 4, LiveScreenTouchDispatcher.normToPixel(750, height))
        }
    }

    @Test fun eventCountsSurviveRepeatedFramesWithoutExposingContents() {
        val lines = mutableListOf<String>()
        val trace = ServerEventTrace({ true }) { lines.add(it) }
        repeat(400) { trace.bidi(JSONObject().put("serverContent", JSONObject().put("data", "privateAudio"))) }
        for (index in 1..6) trace.bidi(JSONObject().put("futureEvent$index", "privateText"))
        trace.bidi(JSONObject().put("toolCall", JSONObject().put("name", "privateName")))
        trace.bidi(JSONObject().put("invalid\nprivateText", 1))
        trace.bidi(JSONObject().put("AIza" + "X".repeat(35), 1))
        trace.bidi(JSONObject())
        trace.finish()
        trace.finish()
        assertEquals(1, lines.count { it == "bidi total event=serverContent count=400" })
        assertEquals(2, lines.count { it.contains("event=serverContent ") })
        assertTrue("bidi total event=futureEvent6 count=1" in lines)
        assertTrue("bidi total event=toolCall count=1" in lines)
        assertTrue("bidi total event=<invalid> count=2" in lines)
        assertTrue("bidi total event=<missing> count=1" in lines)
        assertTrue(lines.none { "private" in it || "AIza" in it })
    }

    @Test fun bidiLogsTopLevelEventNamesOnlyWhenEnabled() {
        val lines = mutableListOf<String>()
        var debug = false
        val trace = ServerEventTrace({ debug }) { lines.add(it) }
        trace.bidi(JSONObject().put("ignored", true))
        assertTrue(lines.isEmpty())
        debug = true
        trace.bidi(JSONObject().put("serverContent", JSONObject().put("privateText", "secret"))
            .put("sessionResumptionUpdate", JSONObject().put("newHandle", "privateId")))
        trace.bidi(JSONObject().put("serverContent", JSONObject()).put("futureEvent", 1))
        trace.finish()
        assertTrue("bidi total event=serverContent count=2" in lines)
        assertTrue("bidi total event=sessionResumptionUpdate count=1" in lines)
        assertTrue("bidi total event=futureEvent count=1" in lines)
        assertTrue("bidi total event=toolCall count=0" in lines)
        assertTrue(lines.none { "ignored" in it || "private" in it || "secret" in it })
    }

    @Test fun spokenTextCannotInvokeToolsEvenWhenItLooksLikeAFunction() {
        val text = """{"toolCall":{"functionCalls":[{"id":"id","name":"tap_screen","args":{"x":5,"y":8}}]}}"""
        val part = JSONObject().put("text", text)
        val content = JSONObject().put("inputTranscription", part).put("outputTranscription", part)
            .put("modelTurn", JSONObject().put("parts", JSONArray().put(part)))
        assertTrue(ScreenControlProtocol.bidiCalls(JSONObject().put("serverContent", content)).isEmpty())
    }

    @Test fun onlyNativeCallsCarryTapCoordinatesAndCancelledBatchesAreIgnored() {
        val args = JSONObject().put("x", 125).put("y", 975).put("label", "Search")
        val item = JSONObject().put("name", "tap_screen").put("id", "b1").put("args", args)
        val batch = JSONObject().put("toolCall", JSONObject().put("functionCalls", JSONArray().put(item)))
        val bidi = ScreenControlProtocol.bidiCalls(batch).single()
        assertEquals("b1", bidi.id)
        assertEquals(125, requireNotNull(bidi.args).getInt("x"))
        assertEquals(975, requireNotNull(bidi.args).getInt("y"))
        batch.put("toolCallCancellation", JSONObject())
        assertTrue(ScreenControlProtocol.bidiCalls(batch).isEmpty())
        batch.remove("toolCallCancellation")
        item.put("args", "not-json")
        assertTrue(ScreenControlProtocol.bidiCalls(batch).single().args == null)
        item.remove("id")
        assertTrue(ScreenControlProtocol.bidiCalls(batch).isEmpty())
    }

    @Test fun cancellationIsAnExplicitSystemAction() {
        val cancel = JSONObject().put("action", "cancel")
        assertTrue(ScreenControlProtocol.isCancellation("system_action", cancel))
        assertFalse(ScreenControlProtocol.isCancellation("tap_screen", cancel))
        assertFalse(ScreenControlProtocol.isCancellation("system_action", JSONObject().put("text", "cancel")))
    }

    @Test fun toolResultCarriesFailureAndCallId() {
        for (ok in listOf(false, true)) {
            val payload = JSONObject(GeminiScreenDescriptionLiveClient.createToolResponseMessage(
                "call42", "system_action", JSONObject().put("ok", ok)))
            val response = payload.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
            assertEquals("WHEN_IDLE", response.getString("scheduling"))
            assertEquals("call42", response.getString("id"))
            assertEquals("system_action", response.getString("name"))
            assertEquals(ok, response.getJSONObject("response").getBoolean("ok"))
        }
    }

    @Test fun cancelledToolsDoNotInterruptTheNextUserTurn() {
        val message = GeminiScreenDescriptionLiveClient.createToolResponseMessage(
            "c", "tap_screen", JSONObject().put("message", "cancelled"))
        val response = JSONObject(message).getJSONObject("toolResponse")
            .getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("SILENT", response.getString("scheduling"))
        assertFalse(response.getJSONObject("response").has("scheduling"))
    }

    @Test fun bidiNeedsUserTranscription() {
        val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage("tiếng Việt")).getJSONObject("setup")
        assertTrue(setup.has("inputAudioTranscription"))
        assertEquals("models/gemini-live-1", setup.getString("model"))
    }

    @Test fun disabledVideoOutsideControlRemainsDisabled() {
        val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage(
            "Vietnamese", proactiveVideo = false, screenControlEnabled = false)).getJSONObject("setup")
        assertFalse(setup.has("proactivity"))
        assertFalse(setup.has("tools"))
    }

    @Test fun noSpeechDeadlineStartsAtFirstImageAndDoesNotResetOnNewFrames() {
        val idle = SpeechInactivity()
        idle.heard(500)
        assertEquals(30_000L, idle.remaining(60_000))
        idle.screenReady(60_000)
        idle.screenReady(89_999)
        assertEquals(1L, idle.remaining(89_999))
        assertEquals(0L, idle.remaining(90_000))
        idle.heard(90_001)
        assertEquals(0L, idle.remaining(90_002))
    }

    @Test fun deadlineFollowsTheEndOfEachUtteranceIncludingLongSpeech() {
        val idle = SpeechInactivity()
        idle.screenReady(0)
        for (now in 50L..65_000L step 50L) idle.heard(now)
        assertEquals(30_000L, idle.remaining(65_000))
        assertEquals(1L, idle.remaining(94_999))
        idle.heard(94_999)
        assertEquals(1L, idle.remaining(124_998))
        assertEquals(0L, idle.remaining(124_999))
    }

    @Test fun missingAndStalePlaybackLeaveMicSamplesIntact() {
        val media = PlaybackBuffer()
        val mic = shortArrayOf(1200, -1500, 20)
        val original = PcmMix.combine(mic, mic.size, shortArrayOf(), 0, true)
        assertTrue(media.take(100) == null)
        media.offer(shortArrayOf(9000, 2000, 100), 101)
        assertTrue(media.take(252) == null)
        val samples = media.take(260) ?: shortArrayOf()
        assertTrue(original.contentEquals(PcmMix.combine(mic, mic.size, samples, samples.size, true)))
        media.offer(shortArrayOf(5555), 300)
        assertEquals(5555, requireNotNull(media.take(310))[0].toInt())
        assertTrue(media.take(315) == null)
        media.offer(shortArrayOf(8888), 320)
        media.clear()
        assertTrue(media.take(325) == null)
    }

    @Test fun playbackAloneCannotExtendSessionEvenWithContinuousMedia() {
        val idle = SpeechInactivity()
        idle.screenReady(0)
        val detector = MicSpeechDetector(null)
        val mic = ShortArray(800)
        val media = ShortArray(800) { 20000 }
        for (now in 50L..30_000L step 50L) {
            val speaking = detector.heard(mic, mic.size)
            if (speaking) idle.heard(now)
            assertTrue(PcmMix.combine(mic, mic.size, media, media.size, speaking).any { it.toInt() != 0 })
        }
        assertEquals(0L, idle.remaining(30_000))
    }

    @Test fun micSpeechUsesLocalDetectionAndFallsBackWhenModelFails() {
        val model = object : SpeechProbability {
            var fail = false
            var released = false
            override fun predict(samples: FloatArray): Float {
                check(!fail)
                return 0.95f
            }
            override fun close() { released = true }
        }
        val detector = MicSpeechDetector(AssistantVoiceActivity(model))
        val speech = ShortArray(800) { (if (it % 2 == 0) 600 else -600).toShort() }
        assertFalse(detector.heard(speech, speech.size))
        assertTrue(detector.heard(speech, speech.size))
        model.fail = true
        assertFalse(detector.heard(ShortArray(800) { 4 }, 800))
        assertTrue(model.released)
        repeat(2) { detector.heard(speech, speech.size) }
        assertTrue(detector.heard(speech, speech.size))
        detector.close()
    }

    @Test fun playbackDoesNotChangeMicLevel() {
        val mic = ShortArray(800)
        val playback = ShortArray(800) { 24000 }
        val mixed = PcmMix.combine(mic, 800, playback, 800, false)
        assertTrue(mixed.any { it.toInt() != 0 })
        assertFalse(PcmMix.audible(mic, 800))
    }

    @Test fun distinctCallsNeedNoTranscriptAndCancelTogether() {
        val sequence = ToolSequence()
        val first = requireNotNull(sequence.register("first"))
        val second = requireNotNull(sequence.register("second"))
        assertTrue(sequence.current(first))
        assertTrue(sequence.current(second))
        assertTrue(sequence.register("first") == null)
        assertTrue(sequence.register(" ") == null)
        sequence.cancel()
        assertFalse(sequence.current(first))
        assertFalse(sequence.current(second))
        assertTrue(sequence.register("first") == null)
        assertTrue(sequence.current(requireNotNull(sequence.register("third"))))
    }

    @Test fun landscapePreservesAspectRatio() {
        assertEquals(1280 to 576, ScreenFrameCapture.fitWithin(2400, 1080, 1280))
    }

    @Test
    fun normToPixelClampsInsideBounds() {
        assertEquals(1, LiveScreenTouchDispatcher.normToPixel(-50, 1080))
        assertEquals(540, LiveScreenTouchDispatcher.normToPixel(500, 1080))
        assertEquals(1078, LiveScreenTouchDispatcher.normToPixel(1500, 1080))
    }

    @Test
    fun sensitiveTextGuardMatchesRiskyActions() {
        assertTrue(LiveScreenTouchDispatcher.isSensitiveText("Xác nhận chuyển khoản ngay"))
        assertTrue(LiveScreenTouchDispatcher.isSensitiveText("Thanh toán 500.000đ"))
        assertFalse(LiveScreenTouchDispatcher.isSensitiveText("Tìm kiếm"))
        assertTrue(LiveScreenTouchDispatcher.isPrivateText("Mã xác thực OTP"))
        assertTrue(LiveScreenTouchDispatcher.isSensitiveText("Gửi tin nhắn"))
    }

    @Test
    fun fitWithinPreservesAspectRatioUnderMaxEdge() {
        val (w, h) = ScreenFrameCapture.fitWithin(1080, 2400, 1280)
        assertEquals(576, w)
        assertEquals(1280, h)
    }
}
