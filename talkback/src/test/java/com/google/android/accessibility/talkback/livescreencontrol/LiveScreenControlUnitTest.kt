package com.google.android.accessibility.talkback.livescreencontrol

import com.google.android.accessibility.talkback.gesture.DirectTouchReceipt
import com.google.android.accessibility.talkback.taskassistant.AssistantVoiceActivity
import com.google.android.accessibility.talkback.taskassistant.SpeechProbability
import com.oai.geminilivetranslate.audio.speechPrebufferDelay
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.network.GeminiScreenDescriptionLiveClient
import com.oai.geminilivetranslate.video.ButtonBox
import com.oai.geminilivetranslate.video.ScreenFrameCapture
import com.oai.geminilivetranslate.video.SentScreenFrame
import com.oai.geminilivetranslate.video.mappingState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveScreenControlUnitTest {
    @Test fun importantActionsDoNotInterruptPreparation() {
        fun classify(label: String, vararg screen: String, suggested: ImportantAction? = null) =
            ImportantActionPolicy.classify(ActionEvidence(labels = listOf(label), screen = screen.toList()), suggested)

        assertEquals(null, classify("Chuyển tiền", "Số dư", "Lịch sử giao dịch"))
        assertEquals(null, classify("Chuyển tiền", "Số tiền", "Người nhận"))
        assertEquals(null, classify("Chuyển tiền", "Số dư", suggested = ImportantAction.PAYMENT))
        assertEquals(null, classify("Tiếp tục", "Số tiền", "Người nhận", suggested = ImportantAction.PAYMENT))
        assertEquals(null, classify("Đặt xe", "Điểm đón", "Điểm đến"))
        assertEquals(null, classify("Gửi tin nhắn", "Danh bạ"))
        assertEquals(null, classify("Cài đặt", "Màn hình chính"))
        assertEquals(null, classify("Xác nhận", "Chọn ngôn ngữ"))
        assertEquals(null, classify("Thêm vào giỏ hàng", "Tổng cộng"))
        assertEquals(null, classify("Xóa", "Danh sách tệp"))
        assertEquals(null, classify("Khôi phục cài đặt gốc", "Cài đặt hệ thống"))
        assertEquals(null, classify("Chia sẻ", "Tìm kiếm"))
        assertEquals(null, ImportantActionPolicy.classify(
            ActionEvidence(labels = listOf("Số tiền"), editable = true), ImportantAction.PAYMENT))
    }

    @Test fun importantActionsRecognizeActualFinalControls() {
        fun classify(label: String, vararg screen: String, suggested: ImportantAction? = null) =
            ImportantActionPolicy.classify(ActionEvidence(labels = listOf(label), screen = screen.toList()), suggested)

        assertEquals(ImportantAction.PAYMENT, classify("Chuyển tiền", "Xác nhận giao dịch", "Số tiền", "Người nhận"))
        assertEquals(ImportantAction.PAYMENT, classify("Xác nhận", "Kiểm tra lại", "Số tiền", "Người nhận"))
        assertEquals(ImportantAction.PAYMENT, classify("Pay now", "Order summary", "Payment method", "Order total"))
        assertEquals(ImportantAction.ORDER, classify("Đặt xe", "Điểm đón", "Điểm đến", "Giá cước"))
        assertEquals(ImportantAction.ORDER, classify("Đặt hàng", "Địa chỉ giao hàng", "Tổng đơn hàng"))
        assertEquals(ImportantAction.MESSAGE, ImportantActionPolicy.classify(
            ActionEvidence(labels = listOf("Gửi"), draft = true)))
        assertEquals(ImportantAction.MESSAGE, ImportantActionPolicy.classify(
            ActionEvidence(resourceId = "app:id/send_button", draft = true)))
        assertEquals(ImportantAction.MESSAGE, ImportantActionPolicy.classify(
            ActionEvidence(keyboardSubmit = true, draft = true), ImportantAction.MESSAGE))
        assertEquals(ImportantAction.PERMISSION, ImportantActionPolicy.classify(ActionEvidence(
            labels = listOf("Chỉ lần này"), packageName = "com.google.android.permissioncontroller")))
        assertEquals(ImportantAction.DELETE, classify("Xóa", "Bạn có chắc", "Không thể hoàn tác"))
        assertEquals(ImportantAction.ACCOUNT, classify("Xác nhận", "Đổi mật khẩu", suggested = ImportantAction.ACCOUNT))
        assertEquals(ImportantAction.AGREEMENT, classify("Đồng ý", "Điều khoản sử dụng"))
        assertEquals(ImportantAction.INSTALL, classify("Cài đặt", "Bạn có muốn cài đặt ứng dụng này"))
        assertEquals(ImportantAction.PUBLISH, classify("Đăng", "Tạo bài viết", suggested = ImportantAction.PUBLISH))
        assertEquals(ImportantAction.CALL, classify("Gọi", suggested = ImportantAction.CALL))
        assertEquals(ImportantAction.PAYMENT, ImportantActionPolicy.classify(
            ActionEvidence(labels = listOf("Vuốt để xác nhận chuyển tiền"), swipe = true,
                screen = listOf("Số tiền", "Người nhận")), ImportantAction.PAYMENT))
        assertEquals(null, ImportantActionPolicy.classify(
            ActionEvidence(labels = listOf("Số tiền"), swipe = true, screen = listOf("Xác nhận giao dịch"))))
    }

    @Test fun confirmationIsolationInvalidatesQueuedActionsButPreservesTheApprovedCall() {
        val sequence = ToolSequence()
        val original = requireNotNull(sequence.register("final"))
        val queued = requireNotNull(sequence.register("queued"))
        val isolated = requireNotNull(sequence.isolate(original))
        assertFalse(sequence.current(queued))
        assertTrue(sequence.superseded(queued))
        assertTrue(sequence.current(isolated))
        assertFalse(sequence.superseded(isolated))
        assertEquals(null, sequence.isolate(queued))
        sequence.cancel()
        assertFalse(sequence.current(isolated))
    }

    @Test fun classifyLiveSetupFailuresWithoutTreatingEveryPolicyCloseAsABadKey() {
        assertEquals(LiveFailure.KEY, LiveFailure.classify(1008, "API_KEY_INVALID"))
        assertEquals(LiveFailure.ACCESS, LiveFailure.classify(403, "Forbidden"))
        assertEquals(LiveFailure.QUOTA, LiveFailure.classify(1008, "RESOURCE_EXHAUSTED"))
        assertEquals(LiveFailure.CONFIG, LiveFailure.classify(1008, "Invalid argument"))
        assertEquals(LiveFailure.CLOSED, LiveFailure.classify(1008, "Policy violation"))
        assertEquals(LiveFailure.NETWORK, LiveFailure.classify(0, "", true))
        assertEquals(LiveFailure.BUSY, LiveFailure.classify(1013, ""))
    }

    @Test fun controlRequiresAndroid14() {
        for (sdk in 26..33) assertFalse(LiveScreenControlSettings.isSupported(sdk))
        for (sdk in 34..36) assertTrue(LiveScreenControlSettings.isSupported(sdk))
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
                assertTrue(field.getString("type") in setOf("STRING", "INTEGER", "BOOLEAN"))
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
            assertTrue(prompt.contains("người khiếm thị"))
            assertFalse(prompt.contains("open_app"))
            assertEquals(enabled, prompt.contains("tap_screen"))
            if (enabled) {
                assertTrue(prompt.contains("100 đơn vị"))
                assertTrue(prompt.contains("khung hình MỚI NHẤT"))
                assertTrue(prompt.contains("TUYỆT ĐỐI KHÔNG bảo người dùng tự chạm"))
                assertTrue(prompt.contains("nearby_centers"))
                assertTrue(prompt.contains("MISS x,y"))
                assertTrue(prompt.contains("screen_blank_or_protected"))
                assertTrue(prompt.contains("repeat_miss_count"))
                assertTrue(prompt.contains("KHÔNG BAO GIỜ tự ý gọi công cụ"))
                assertTrue(prompt.contains("[INTERNAL_OCR_MAP]"))
                assertTrue(prompt.contains("TUYỆT ĐỐI KHÔNG nhắc tới OCR"))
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
            assertTrue(prompt.contains("Đọc ngay màn hình đầu tiên"))
            assertTrue(prompt.contains("Tự động báo ngắn gọn mỗi khi màn hình có thay đổi đáng kể"))
            assertTrue(prompt.contains("không lặp lại nội dung chưa đổi"))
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

    @Test fun blackFrameDetectionIdentifiesFlagSecureScreens() {
        val black = SentScreenFrame(1, 1, 100, IntArray(100) { 0xFF000000.toInt() })
        assertTrue(black.isMostlyBlack())
        val normal = SentScreenFrame(2, 1, 200, IntArray(100) { if (it < 10) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() })
        assertFalse(normal.isMostlyBlack())
    }

    @Test fun deliveryReportsSuccessAndAllowsImmediateFollowUp() {
        val before = SentScreenFrame(1, 1, 100, IntArray(400))
        val result = deliveryResult(before, emptyList())
        assertTrue(result.getBoolean("ok"))
        assertEquals("delivered", result.getString("delivery"))
        assertTrue(result.getBoolean("retry_allowed"))
        assertFalse(result.has("nearby_centers"))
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
        }
    }

    @Test fun deliveryReportsNoChangeRepeatedMissAndProtectedScreen() {
        val before = SentScreenFrame(10, 1, 100, IntArray(100) { 0xFF202020.toInt() })
        val after = SentScreenFrame(11, 1, 250, IntArray(100) { 0xFF202020.toInt() })
        val repeated = deliveryResult(
            before = before,
            after = after,
            visualChange = "no_change_detected",
            centers = listOf(500 to 565),
            nearbyTargets = listOf(NearbyTarget(500, 565, "Age")),
            tappedElement = "Stats",
            tappedCoords = 500 to 700,
            repeatMissCount = 2,
            screenBlank = false,
        )
        assertFalse(repeated.getBoolean("screen_changed"))
        assertEquals("no_change_detected", repeated.getString("visual_change"))
        assertEquals(11L, repeated.getLong("frame_after"))
        assertEquals(2, repeated.getInt("repeat_miss_count"))
        assertEquals("Stats", repeated.getString("tapped_element"))
        assertEquals(500, repeated.getJSONArray("avoid_point").getInt(0))
        assertEquals(700, repeated.getJSONArray("avoid_point").getInt(1))
        assertEquals("Age", repeated.getJSONArray("nearby_targets").getJSONObject(0).getString("label"))
        assertTrue(repeated.getString("message").contains("MISS"))

        val protectedScreen = deliveryResult(
            before = before,
            after = SentScreenFrame(12, 1, 300, IntArray(100) { 0xFF000000.toInt() }),
            visualChange = "screen_changed",
            centers = emptyList(),
            nearbyTargets = emptyList(),
            tappedElement = null,
            tappedCoords = 500 to 440,
            repeatMissCount = 0,
            screenBlank = true,
        )
        assertTrue(protectedScreen.getBoolean("screen_blank_or_protected"))
        assertTrue(protectedScreen.getString("message").contains("FLAG_SECURE"))
    }

    @Test fun portraitMissesReturnNearbyCenterHintsAndDiagonalMatches() {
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
        // Diagonal adjacent icon (e.g. Nekogram next to Threads) is found by nearbyWithin.
        val nekogram = ButtonBox(780, 260, 990, 440)
        val diagonal = requireNotNull(nekogram.nearbyWithin(705, 238, 1280, 2772))
        assertEquals(691 to 126, diagonal)
        val result = deliveryResult(SentScreenFrame(1, 1, 1, intArrayOf(0)), listOf(center))
        val hint = result.getJSONArray("nearby_centers").getJSONArray(0)
        assertEquals(2, hint.length())
        assertEquals(500, hint.getInt(0))
        assertEquals(277, hint.getInt(1))
        assertTrue(result.getBoolean("retry_allowed"))
    }

    @Test fun rotationAllowsMetricsToCatchUpButRejectsPersistentPartialSharing() {
        assertEquals("settling", mappingState(2772, 1280, 1280, 2772, 0))
        assertEquals("ready", mappingState(2772, 1280, 2772, 1280, 4))
        assertEquals("invalid", mappingState(960, 720, 2772, 1280, 20))
        assertEquals("ready", mappingState(1280, 2772, 1280, 2772, 0))
    }

    @Test fun redactSensitiveKeepsNormalSpeechAndMasksPasswordsOnly() {
        assertEquals("Bấm vào nút chơi ngay", LiveControlTrace.redactSensitive("Bấm vào nút chơi ngay"))
        assertEquals("mật khẩu [REDACTED]", LiveControlTrace.redactSensitive("mật khẩu là abc12345"))
        assertEquals("OTP [REDACTED]", LiveControlTrace.redactSensitive("OTP: 482910"))
        assertEquals("[REDACTED_PASSWORD]", LiveControlTrace.redactSensitive("anything", isPasswordContext = true))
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

    @Test fun inactivityDeadlineExtendsOnActivityAndExpiresAtLimit() {
        val idle = SpeechInactivity(30_000L)
        idle.heard(500)
        assertEquals(30_000L, idle.remaining(60_000))
        idle.screenReady(60_000)
        idle.screenReady(89_999)
        assertEquals(1L, idle.remaining(89_999))
        idle.active(89_999)
        assertEquals(30_000L, idle.remaining(89_999))
        assertEquals(0L, idle.remaining(119_999))
        idle.heard(120_001)
        assertEquals(0L, idle.remaining(120_002))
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
    fun fitWithinPreservesAspectRatioUnderMaxEdge() {
        val (w, h) = ScreenFrameCapture.fitWithin(1080, 2400, 1280)
        assertEquals(576, w)
        assertEquals(1280, h)
    }

    @Test fun userCommandGateBlocksAutonomousActionsAndAllowsExplicitCommands() {
        val gate = UserCommandGate(startupGuardMs = 2_500L, modelEchoGuardMs = 700L, followUpWindowMs = 10_000L)
        val tap = JSONObject().put("x", 500).put("y", 500)
        val cancel = JSONObject().put("action", "cancel")

        gate.onConnected(1_000L)
        assertFalse(gate.canExecuteTool("tap_screen", tap, 1_500L))
        assertTrue(gate.canExecuteTool("system_action", cancel, 1_500L))

        // Startup TTS echo via mic must not arm the gate.
        gate.onMicSpeech(2_000L)
        assertFalse(gate.canExecuteTool("tap_screen", tap, 2_100L))

        // Model speaking echo via mic must not arm the gate.
        gate.onModelAudio(4_000L)
        gate.onMicSpeech(4_300L)
        assertFalse(gate.canExecuteTool("tap_screen", tap, 4_400L))

        // Explicit user transcript arms immediately.
        gate.onUserSpeech(5_000L)
        assertTrue(gate.canExecuteTool("tap_screen", tap, 5_100L))

        // Missed tap keeps follow-up window open for retry.
        gate.onToolDispatched()
        gate.onToolFinished(allowFollowUp = true, now = 5_500L)
        gate.onTurnComplete(5_600L)
        assertTrue(gate.canExecuteTool("tap_screen", tap, 6_000L))

        // Successful tap within a multi-step command keeps a bounded chain window open,
        // then disarms once the chain window expires or maxChainSteps is reached.
        gate.onToolDispatched()
        gate.onToolFinished(allowFollowUp = false, now = 6_500L)
        gate.onTurnComplete(6_600L)
        assertTrue(gate.canExecuteTool("tap_screen", tap, 7_000L))
        // After chainWindowMs expires, turnComplete disarms the gate.
        gate.onTurnComplete(18_000L)
        assertFalse(gate.canExecuteTool("tap_screen", tap, 18_100L))

        // Barge-in interruption does not wipe out an active user command.
        gate.onUserSpeech(20_000L)
        gate.onToolDispatched()
        gate.onInterrupted()
        assertTrue(gate.canExecuteTool("tap_screen", tap, 20_500L))
    }

    @Test fun silentOcrFormatsNormalizedCoordinatesAndClientContentSilently() {
        val boxes = listOf(
            RawOcrBox("OK", 400, 1400, 600, 1600, 92),
            RawOcrBox("Age", 450, 1700, 550, 1900, 88),
            RawOcrBox("noise", 0, 0, 10, 10, 20),
            RawOcrBox("   ", 10, 10, 50, 50, 99),
        )
        val targets = convertOcrBoxesToTargets(boxes, bitmapW = 1000, bitmapH = 2000)
        assertEquals(2, targets.size)
        assertEquals("OK", targets[0].text)
        assertEquals(500, targets[0].x)
        assertEquals(750, targets[0].y)
        assertEquals("Age", targets[1].text)
        assertEquals(500, targets[1].x)
        assertEquals(900, targets[1].y)

        val formatted = formatSilentOcrContext(targets)
        assertTrue(formatted.startsWith("[INTERNAL_OCR_MAP"))
        assertTrue(formatted.contains("\"OK\"@(500,750)"))
        assertTrue(formatted.contains("\"Age\"@(500,900)"))

        val wire = JSONObject(GeminiScreenDescriptionLiveClient.createSilentContextMessage(formatted))
        val clientContent = wire.getJSONObject("clientContent")
        assertFalse(clientContent.getBoolean("turnComplete"))
        val turn = clientContent.getJSONArray("turns").getJSONObject(0)
        assertEquals("user", turn.getString("role"))
        assertEquals(formatted, turn.getJSONArray("parts").getJSONObject(0).getString("text"))
    }

    @Test fun blockedAutonomousToolUsesSilentSchedulingAndNonTapNoChangeSkipsMissText() {
        val blockedPayload = JSONObject(GeminiScreenDescriptionLiveClient.createToolResponseMessage(
            "c9", "tap_screen", JSONObject().put("ok", false).put("blocked", "no_user_command").put("message", "no_user_command")))
        val response = blockedPayload.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("SILENT", response.getString("scheduling"))

        val before = SentScreenFrame(10, 1, 100, IntArray(100) { 0xFF202020.toInt() })
        val after = SentScreenFrame(11, 1, 250, IntArray(100) { 0xFF202020.toInt() })
        val backNoChange = deliveryResult(
            before = before,
            after = after,
            visualChange = "no_change_detected",
            centers = emptyList(),
            nearbyTargets = emptyList(),
            tappedElement = null,
            tappedCoords = null,
            repeatMissCount = 0,
            screenBlank = false,
        )
        assertFalse(backNoChange.getString("message").contains("MISS"))
        assertFalse(backNoChange.getString("message").contains("Touch delivered"))
    }

    @Test fun statusBarChangesAreIgnoredByBodyChangeCountAndOcrSimilarity() {
        val beforePixels = IntArray(64 * 64) { 0xFF101010.toInt() }
        val statusBarTick = beforePixels.copyOf().apply {
            for (i in 0 until 64 * 2) this[i] = 0xFFFFFFFF.toInt()
        }
        val before = SentScreenFrame(1, 1, 100, beforePixels)
        val after = SentScreenFrame(2, 1, 200, statusBarTick)
        assertEquals(0, after.changedPixels(before, ignoreTopRows = 3))

        val prevOcr = listOf(SilentOcrTarget("IBITLIFE", 500, 100), SilentOcrTarget("Age", 500, 800))
        val noisyOcr = listOf(SilentOcrTarget("IBITLIEE", 504, 102), SilentOcrTarget("Age", 502, 801))
        assertTrue(isSimilarOcrTargetList(prevOcr, noisyOcr))

        val boxes = listOf(
            RawOcrBox("x", 900, 150, 950, 190, 28),
            RawOcrBox("|", 10, 10, 20, 40, 90),
            RawOcrBox("Play", 400, 500, 600, 600, 75),
        )
        val targets = convertOcrBoxesToTargets(boxes, bitmapW = 1000, bitmapH = 1000)
        assertEquals(listOf("x", "Play"), targets.map { it.text })
    }

    @Test fun labelMatchingSupportsVietnameseDiacriticsAndCommonAliases() {
        assertTrue(LiveScreenTouchDispatcher.labelsMatch("Play Store", "CH Play"))
        assertTrue(LiveScreenTouchDispatcher.labelsMatch("Cài đặt", "Install"))
        assertTrue(LiveScreenTouchDispatcher.labelsMatch("Tìm kiếm", "Search"))
        assertTrue(LiveScreenTouchDispatcher.labelsMatch("Xóa", "Xóa truy vấn"))
        assertFalse(LiveScreenTouchDispatcher.labelsMatch("CH Play", "Claude"))
        assertFalse(LiveScreenTouchDispatcher.labelsMatch("Xóa", "Tìm kiếm bằng giọng nói"))
    }

    @Test fun typeTextSupportsSubmitAndSystemActionSupportsEnter() {
        val decls = ScreenControlProtocol.bidiToolsJson().getJSONObject(0).getJSONArray("functionDeclarations")
        val byName = (0 until decls.length()).associate {
            val obj = decls.getJSONObject(it)
            obj.getString("name") to obj
        }
        val typeProps = byName.getValue("type_text").getJSONObject("parameters").getJSONObject("properties")
        assertEquals("BOOLEAN", typeProps.getJSONObject("submit").getString("type"))
        val actionEnum = byName.getValue("system_action").getJSONObject("parameters")
            .getJSONObject("properties").getJSONObject("action").getJSONArray("enum")
        val actions = (0 until actionEnum.length()).map { actionEnum.getString(it) }
        assertTrue("enter" in actions)
    }
}
