/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.actor.gemini

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager
import com.google.android.accessibility.talkback.actor.gemini.local.OnDeviceAiSettings
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import org.json.JSONArray
import org.json.JSONObject

internal interface AiTextRequestPerformer {
  fun performRequest(
    urls: List<String>,
    apiKey: String,
    postData: JSONObject,
    callback: GeminiRestRequestPerformer.GeminiRestResponseCallback,
  )

  fun performOnDeviceRequest(
    postData: JSONObject,
    callback: GeminiRestRequestPerformer.GeminiRestResponseCallback,
  )

  fun cancelExistingRequestIfNeeded()
}

class AiTextRequests internal constructor(
  context: Context,
  announce: Consumer<String>,
  private val performer: AiTextRequestPerformer,
  private val canUseFeature: (String) -> Boolean = { feature ->
    (com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.allows(context, feature)
        && com.google.android.accessibility.talkback.licensing.AccountSession.hasValidLicense(context)
        && (!com.google.android.accessibility.luamemory.LuaMemory.isAvailable
            || com.google.android.accessibility.luamemory.LuaMemory.deriveRuntimeMask(-7807605138647828401L) == 0x4B92E945D4F40FA3L))
  },
) {
  constructor(context: Context, announce: Consumer<String>) :
    this(context, announce, LocalGemmaRequestPerformer(context, announce))

  private val appContext = context.applicationContext
  private val prefs = SharedPreferencesUtils.getSharedPreferences(appContext)

  fun ask(prompt: String, json: Boolean, done: (String?, GeminiFailure?) -> Unit) {
    if (!canUseFeature("ai")) {
      done(null, GeminiFailure.other("Giấy phép hiện tại không có tính năng trí tuệ nhân tạo."))
      return
    }
    val request =
      JSONObject()
        .put(
          "contents",
          JSONArray()
            .put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))),
        )
    if (json) request.put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
    val urls = GeminiModel.chain(prefs).map { GEMINI_URL + it + ":generateContent" }
    performer.performRequest(
      urls,
      geminiKey(prefs),
      request,
      object : GeminiRestRequestPerformer.GeminiRestResponseCallback {
        override fun onResponse(response: DataFieldUtils.GeminiResponse) {
          val text = response.text()?.trim().orEmpty()
          if (text.isEmpty()) done(null, GeminiFailure.other("Empty answer")) else done(text, null)
        }

        override fun onFailure(failure: GeminiFailure) = done(null, failure)

        override fun onCancelled() = done(null, null)
      },
    )
  }

  private var imageRequestActive: AtomicBoolean? = null

  fun askImage(prompt: String, jpeg: ByteArray, done: (String?, GeminiFailure?) -> Unit) {
    if (!canUseFeature("ai")) {
      done(null, GeminiFailure.other("Giấy phép hiện tại không có tính năng trí tuệ nhân tạo."))
      return
    }
    imageRequestActive?.set(false)
    val active = AtomicBoolean(true)
    imageRequestActive = active
    val parts = JSONArray()
      .put(JSONObject().put("text", prompt))
      .put(
        JSONObject().put(
          "inlineData",
          JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
        )
      )
    val request = JSONObject()
      .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
      .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
    val urls = GeminiModel.chain(prefs).map { GEMINI_URL + it + ":generateContent" }
    val key = geminiKey(prefs)

    val callback = object : GeminiRestRequestPerformer.GeminiRestResponseCallback {
      private fun finish(text: String?, failure: GeminiFailure?) {
        if (active.compareAndSet(true, false)) done(text, failure)
      }

      override fun onResponse(response: DataFieldUtils.GeminiResponse) {
        val text = response.text()?.trim().orEmpty()
        val json = text.substringAfter('{', "").substringBeforeLast('}', "")
        val structured = if (json.isEmpty()) false else runCatching {
          JSONObject("{$json}").optJSONArray("elements") != null
        }.getOrDefault(false)
        if (structured) finish(text, null)
        else finish(null, GeminiFailure.other("The model did not locate screen elements"))
      }

      override fun onFailure(failure: GeminiFailure) = finish(null, failure)

      override fun onCancelled() = finish(null, null)
    }
    if (OnDeviceAiSettings.isOnDevice(prefs)) {
      performer.performOnDeviceRequest(request, callback)
    } else {
      performer.performRequest(urls, key, request, callback)
    }
  }

  fun cancel() {
    imageRequestActive?.set(false)
    performer.cancelExistingRequestIfNeeded()
  }

  companion object {
    private const val GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/models/"

    @JvmStatic
    fun isSetUp(context: Context): Boolean {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      return LocalModelManager.get(context).answersRequests() ||
        AiService.isSetUp(prefs) ||
        geminiKey(prefs).isNotEmpty()
    }

    private fun geminiKey(prefs: SharedPreferences): String =
      if (AiProvider.active(prefs) != AiProvider.GEMINI) ""
      else GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY)
  }
}

