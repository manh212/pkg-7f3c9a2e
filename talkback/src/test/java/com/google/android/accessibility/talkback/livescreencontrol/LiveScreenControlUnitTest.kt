package com.google.android.accessibility.talkback.livescreencontrol

import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.video.ScreenFrameCapture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.google.android.accessibility.talkback.gesture.DirectTouchReceipt
import org.json.JSONObject
import com.oai.geminilivetranslate.network.GeminiLiveDuplexScreenClient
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
        val duplex = ScreenControlProtocol.interactionsToolsJson()
        val expected = setOf("open_app", "tap_screen", "long_press_screen", "swipe_screen",
            "two_finger_swipe", "pinch_zoom", "type_text", "system_action")
        assertEquals(expected.size, bidi.length())
        assertEquals(expected.size, duplex.length())
        assertEquals(expected, (0 until bidi.length()).map { bidi.getJSONObject(it).getString("name") }.toSet())
        assertEquals(expected, (0 until duplex.length()).map { duplex.getJSONObject(it).getString("name") }.toSet())
        for (index in 0 until duplex.length()) {
            assertEquals("OBJECT", bidi.getJSONObject(index).getJSONObject("parameters").getString("type"))
            val schema = duplex.getJSONObject(index).getJSONObject("parameters")
            assertEquals("object", schema.getString("type"))
            val props = schema.getJSONObject("properties")
            for (key in props.keys()) assertTrue(props.getJSONObject(key).getString("type") in setOf("string", "integer"))
        }
    }

    @Test fun duplexResultCarriesFailureAndCallId() {
        for (ok in listOf(false, true)) {
            val payload = JSONObject(GeminiLiveDuplexScreenClient.toolResult("call42", "open_app", JSONObject().put("ok", ok)))
            assertEquals("function_result", payload.getString("event_type"))
            assertEquals("call42", payload.getString("call_id"))
            assertEquals("open_app", payload.getString("name"))
            assertEquals(!ok, payload.getBoolean("is_error"))
            assertEquals(ok, payload.getJSONObject("result").getBoolean("ok"))
        }
    }

    @Test fun unknownSavedModelMigratesToDuplex() {
        assertEquals("gemini-live-duplex-1", LiveScreenControlSettings.supportedModel("legacy"))
        assertEquals("gemini-live-duplex-1", LiveScreenControlSettings.supportedModel(null))
        assertEquals("gemini-live-1", LiveScreenControlSettings.supportedModel("gemini-live-1"))
    }

    @Test fun bidiNeedsUserTranscription() {
        val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage("tiếng Việt")).getJSONObject("setup")
        assertTrue(setup.has("inputAudioTranscription"))
        assertEquals("models/gemini-live-1", setup.getString("model"))
    }

    @Test fun playbackDoesNotAuthorizeGestures() {
        val mic = ShortArray(800)
        val playback = ShortArray(800) { 24000 }
        val mixed = PcmMix.combine(mic, 800, playback, 800, false)
        assertTrue(mixed.any { it.toInt() != 0 })
        assertFalse(PcmMix.audible(mic, 800))
        val gate = CommandGate()
        gate.onTranscript(1000)
        assertFalse(gate.consume(1200, 2))
    }

    @Test fun speechIsConsumedOnceAndInvalidatedOnChanges() {
        val gate = CommandGate()
        assertTrue(gate.register("a"))
        assertFalse(gate.register("a"))
        gate.onMic(1000, 1)
        gate.onTranscript(1100)
        assertFalse(gate.consume(1110, 2))
        assertTrue(gate.consume(1110, 1))
        assertFalse(gate.consume(1111, 1))
        gate.onMic(2000, 2)
        gate.onTranscript(2100)
        gate.clear(2200)
        assertFalse(gate.consume(2210, 2))
        gate.onMic(3000, 3)
        gate.onTranscript(3100)
        assertFalse(gate.consume(8000, 3))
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
