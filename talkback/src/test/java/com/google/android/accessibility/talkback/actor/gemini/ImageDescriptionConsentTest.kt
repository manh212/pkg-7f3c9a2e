package com.google.android.accessibility.talkback.actor.gemini

import android.content.Context
import com.android.volley.Network
import com.android.volley.RequestQueue
import com.android.volley.toolbox.NoCache
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.actor.gemini.local.OnDeviceAiSettings
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImageDescriptionConsentTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  private val key = context.getString(R.string.pref_detailed_image_description_key)

  @Before
  fun resetConsent() {
    prefs.edit()
      .remove(key)
      .remove(context.getString(R.string.pref_gemini_repeat_opt_in_count_key))
      .remove(context.getString(R.string.pref_gemini_repeat_opt_in_pop_key))
      .apply()
    OnDeviceAiSettings.setOnDevice(prefs, false)
    GeminiFunctionUtils.setImageDescriptionOfflineRequested(prefs, false)
  }

  @Test
  fun missingConsentBlocksTheImageBeforeCallingThePerformer() {
    assertFalse(GeminiFunctionUtils.hasOnlineImageDescriptionConsent(context, prefs))
    assertTrue(GeminiFunctionUtils.shouldAskForOnlineImageDescriptionConsent(context, prefs))
    assertBlockedWithoutNetworkDispatch()
  }

  @Test
  fun aDismissedOrDeclinedPromptDoesNotRepeatAndDoesNotGrantConsent() {
    GeminiFunctionUtils.recordOnlineImageDescriptionPromptShown(context, prefs)
    assertFalse(GeminiFunctionUtils.shouldAskForOnlineImageDescriptionConsent(context, prefs))
    assertFalse(GeminiFunctionUtils.hasOnlineImageDescriptionConsent(context, prefs))
    prefs.edit().putBoolean(key, false).apply()
    assertFalse(GeminiFunctionUtils.shouldAskForOnlineImageDescriptionConsent(context, prefs))
    assertBlockedWithoutNetworkDispatch()
  }

  @Test
  fun previouslySavedApprovalRemainsValidWithoutAnotherPrompt() {
    prefs.edit().putBoolean(key, true).apply()
    assertTrue(GeminiFunctionUtils.hasOnlineImageDescriptionConsent(context, prefs))
    assertFalse(GeminiFunctionUtils.shouldAskForOnlineImageDescriptionConsent(context, prefs))
  }

  @Test
  fun anUnavailableOfflineModelCannotSendAnImageEvenWithPriorApproval() {
    OnDeviceAiSettings.setOnDevice(prefs, true)
    prefs.edit().putBoolean(key, true).apply()
    assertFalse(GeminiFunctionUtils.canOfferOnlineImageDescription(context))
    assertBlockedWithoutNetworkDispatch()
  }

  @Test
  fun explicitOfflineWhileDownloadIsPendingDoesNotAskOrUploadWithPriorApproval() {
    GeminiFunctionUtils.setImageDescriptionOfflineRequested(prefs, true)
    assertFalse(OnDeviceAiSettings.isOnDevice(prefs))
    assertFalse(GeminiFunctionUtils.shouldAskForOnlineImageDescriptionConsent(context, prefs))
    assertFalse(GeminiFunctionUtils.canOfferOnlineImageDescription(context))
    prefs.edit().putBoolean(key, true).apply()
    assertBlockedWithoutNetworkDispatch()
    GeminiFunctionUtils.setImageDescriptionOfflineRequested(prefs, false)
    assertFalse(GeminiFunctionUtils.requiresOnDeviceImageDescription(prefs))
    assertTrue(GeminiFunctionUtils.hasOnlineImageDescriptionConsent(context, prefs))
  }

  private fun assertBlockedWithoutNetworkDispatch() {
    val performer = RecordingPerformer()
    var error: GeminiActor.ErrorReason? = null
    val listener = object : GeminiActor.GeminiResponseListener {
      override fun onResponse(finishReason: GeminiActor.FinishReason, response: String) {
        throw AssertionError("Unexpected response")
      }

      override fun onError(errorReason: GeminiActor.ErrorReason) {
        error = errorReason
      }
    }
    val endpoint = GeminiRestEndpoint(context, "fake-test-key", performer)
    val accepted = endpoint.createRequestGeminiCommand(
      GeminiCommand.CommonRequest(
        GeminiActor.Action.IMAGE_DESCRIPTION,
        "Describe the test image",
        byteArrayOf(1, 2, 3),
        true,
        listener,
      ),
    )
    assertFalse(accepted)
    assertEquals(GeminiActor.ErrorReason.DISABLED, error)
    assertEquals(0, performer.networkCalls)
  }

  private class RecordingPerformer : GeminiRestRequestPerformer(
    RequestQueue(NoCache(), Network { throw AssertionError("The test must never use a network") }),
  ) {
    var networkCalls = 0

    override fun performRequest(
      urls: List<String>,
      apiKey: String,
      postData: JSONObject,
      callback: GeminiRestResponseCallback,
    ) {
      networkCalls++
    }
  }
}
