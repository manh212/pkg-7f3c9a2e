package com.google.android.accessibility.talkback.actor.gemini

import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandAi

import android.content.Context
import com.google.android.accessibility.talkback.actor.gemini.AiTextRequestPerformer
import com.google.android.accessibility.talkback.actor.gemini.AiTextRequests
import com.google.android.accessibility.talkback.actor.gemini.GeminiFailure
import com.google.android.accessibility.talkback.actor.gemini.GeminiRestRequestPerformer
import java.util.function.Consumer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceCommandAiRequestTest {
  @Test fun networkFailuresRemainDistinctAndCancellationReachesTheRequest() {
    var cancelled = false
    val performer = object : AiTextRequestPerformer {
      override fun performRequest(urls: List<String>, apiKey: String, postData: JSONObject,
        callback: GeminiRestRequestPerformer.GeminiRestResponseCallback) {
        callback.onFailure(GeminiFailure(GeminiFailure.Kind.BUSY, 503))
      }
      override fun performOnDeviceRequest(postData: JSONObject,
        callback: GeminiRestRequestPerformer.GeminiRestResponseCallback) = error("Unexpected local call")
      override fun cancelExistingRequestIfNeeded() { cancelled = true }
    }
    val context: Context = RuntimeEnvironment.getApplication()
    val request = AiTextRequests(context, Consumer<String> {}, performer) { true }
    val field = VoiceCommandAi::class.java.getDeclaredField("requests").apply { isAccessible = true }
    val previous = field.get(null)
    try {
      field.set(null, request)
      var result: VoiceCommandAi.Interpretation? = null
      VoiceCommandAi.interpret(context, "lệnh thử", emptyList()) { result = it }
      assertEquals(GeminiFailure.Kind.BUSY, (result as VoiceCommandAi.Interpretation.Failure).failure.kind)
      VoiceCommandAi.cancel()
      assertTrue(cancelled)
    } finally { field.set(null, previous) }
  }
}
