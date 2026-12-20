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

package com.google.android.accessibility.talkback.translation

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class Translation(val text: String, val from: String?, val to: String)

data class TranslationFailure(val kind: Kind, val detail: String = "") {
  enum class Kind {

    CONNECTION,
    API_KEY,
    QUOTA,

    LANGUAGE,

    NOT_DETECTED,

    DOWNLOADING,

    DETECTION_DOWNLOADING,

    NOT_SET_UP,
    OTHER,
  }
}

object TranslationApis {

  const val MAX_TEXT = 5_000
  private const val TIMEOUT_MS = 15_000
  private const val MAX_RESPONSE_BYTES = 1024 * 1024

  private const val GOOGLE_CLOUD_URL = "https://translation.googleapis.com/language/translate/v2"
  private const val DEEPL_URL = "https://api.deepl.com/v2/translate"
  private const val DEEPL_FREE_URL = "https://api-free.deepl.com/v2/translate"
  private const val MICROSOFT_URL = "https://api.cognitive.microsofttranslator.com/translate"

  private val BRITISH_ENGLISH = setOf("GB", "IE", "AU", "NZ", "ZA", "IN", "PK", "NG", "KE", "SG", "MT")

  data class Request(val url: String, val headers: Map<String, String>, val body: String)

  fun googleTranslate(text: String, from: String?, to: String): Request {
    val sl = if (from == null) "auto" else googleCode(from)
    val tl = googleCode(to)
    val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sl&tl=$tl&dt=t"
    val body = "q=" + java.net.URLEncoder.encode(text, "UTF-8")
    return Request(url, mapOf("Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8"), body)
  }

  @Throws(JSONException::class)
  fun parseGoogleTranslate(body: String, to: String): Translation {
    val root = JSONArray(body)
    val parts = root.getJSONArray(0)
    val out = StringBuilder()
    for (i in 0 until parts.length()) {
      if (parts.isNull(i)) continue
      val item = parts.getJSONArray(i)
      // Optional metadata rows have no translated text. Never speak an object or number as text.
      if (!item.isNull(0)) out.append(item.opt(0) as? String ?: throw JSONException("Invalid translation segment"))
    }
    val detected = TranslationLanguages.normalize(root.optString(2))
    return Translation(out.toString().trim(), detected, to)
  }

  fun googleCloud(apiKey: String, text: String, from: String?, to: String): Request {
    val body = JSONObject().put("q", text).put("target", googleCode(to)).put("format", "text")
    if (from != null) body.put("source", googleCode(from))

    return Request(GOOGLE_CLOUD_URL, mapOf("X-Goog-Api-Key" to apiKey), body.toString())
  }

  @Throws(JSONException::class)
  fun parseGoogleCloud(body: String, to: String): Translation {
    val translation = JSONObject(body).getJSONObject("data").getJSONArray("translations").getJSONObject(0)
    val text = translation.opt("translatedText") as? String ?: throw JSONException("Missing translatedText")
    return Translation(
      text,
      TranslationLanguages.normalize(translation.optString("detectedSourceLanguage")),
      to,
    )
  }

  fun deepL(apiKey: String, text: String, from: String?, to: String, locale: Locale): Request {
    val body = JSONObject().put("text", JSONArray().put(text)).put("target_lang", deepLTarget(to, locale))
    if (from != null) body.put("source_lang", deepLSource(from))

    val url = if (apiKey.endsWith(":fx")) DEEPL_FREE_URL else DEEPL_URL
    return Request(url, mapOf("Authorization" to "DeepL-Auth-Key $apiKey"), body.toString())
  }

  @Throws(JSONException::class)
  fun parseDeepL(body: String, to: String): Translation {
    val translation = JSONObject(body).getJSONArray("translations").getJSONObject(0)
    return Translation(
      translation.getString("text"),
      TranslationLanguages.normalize(translation.optString("detected_source_language")),
      to,
    )
  }

  fun microsoft(apiKey: String, region: String, text: String, from: String?, to: String): Request {
    var url = "$MICROSOFT_URL?api-version=3.0&to=${microsoftCode(to)}"
    if (from != null) url += "&from=${microsoftCode(from)}"
    val headers = buildMap {
      put("Ocp-Apim-Subscription-Key", apiKey)
      if (region.isNotEmpty()) put("Ocp-Apim-Subscription-Region", region)
    }
    return Request(url, headers, JSONArray().put(JSONObject().put("Text", text)).toString())
  }

  @Throws(JSONException::class)
  fun parseMicrosoft(body: String, to: String): Translation {
    val result = JSONArray(body).getJSONObject(0)
    return Translation(
      result.getJSONArray("translations").getJSONObject(0).getString("text"),
      TranslationLanguages.normalize(result.optJSONObject("detectedLanguage")?.optString("language")),
      to,
    )
  }

  fun libreTranslate(address: String, apiKey: String, text: String, from: String?, to: String): Request {
    val body =
      JSONObject()
        .put("q", text)
        .put("source", from?.let { libreCode(it) } ?: "auto")
        .put("target", libreCode(to))
        .put("format", "text")
    if (apiKey.isNotEmpty()) body.put("api_key", apiKey)
    return Request(address.trim().trimEnd('/') + "/translate", emptyMap(), body.toString())
  }

  @Throws(JSONException::class)
  fun parseLibreTranslate(body: String, to: String): Translation {
    val json = JSONObject(body)
    return Translation(
      json.getString("translatedText"),
      TranslationLanguages.normalize(json.optJSONObject("detectedLanguage")?.optString("language")),
      to,
    )
  }

  fun failure(status: Int, body: String): TranslationFailure {
    val message = errorMessage(body)
    val kind =
      when (status) {
        401, 403 -> TranslationFailure.Kind.API_KEY

        429, 456 -> TranslationFailure.Kind.QUOTA
        else -> TranslationFailure.Kind.OTHER
      }
    return TranslationFailure(kind, message.ifEmpty { "HTTP $status" })
  }

  fun errorMessage(body: String): String =
    try {
      val json = JSONObject(body)
      val error = json.opt("error")
      when {
        error is JSONObject -> error.optString("message")
        error is String -> error
        else -> json.optString("message")
      }.trim().take(200)
    } catch (e: JSONException) {
      ""
    }

  internal data class Response(val status: Int, val body: String, val retryAfter: String? = null)

  @Throws(IOException::class)
  fun send(request: Request): Pair<Int, String> {
    val response = post(request, followRedirects = true)
    return response.status to response.body
  }

  @Throws(IOException::class)
  internal fun post(request: Request, followRedirects: Boolean): Response {
    val connection = URL(request.url).openConnection() as HttpURLConnection
    try {
      if (!followRedirects) connection.instanceFollowRedirects = false
      connection.connectTimeout = TIMEOUT_MS
      connection.readTimeout = TIMEOUT_MS
      connection.requestMethod = "POST"
      connection.doOutput = true
      connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
      connection.setRequestProperty("Accept", "application/json")
      for ((name, value) in request.headers) connection.setRequestProperty(name, value)
      connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
      val status = connection.responseCode
      val stream = if (status in 200..299) connection.inputStream else connection.errorStream
      val body = stream?.use { read(it) }.orEmpty()
      return Response(status, body, connection.getHeaderField("Retry-After"))
    } finally {
      connection.disconnect()
    }
  }

  internal fun read(input: InputStream): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
      val count = input.read(buffer)
      if (count < 0) break
      out.write(buffer, 0, count)
      if (out.size() > MAX_RESPONSE_BYTES) throw IOException("The answer is too long")
    }
    return out.toString("UTF-8")
  }

  fun googleCode(code: String): String =
    when (code) {
      TranslationLanguages.CHINESE_SIMPLIFIED -> "zh-CN"
      TranslationLanguages.CHINESE_TRADITIONAL -> "zh-TW"
      "mni" -> "mni-Mtei"
      else -> code
    }

  fun deepLTarget(code: String, locale: Locale): String =
    when (code) {

      "en" -> if (locale.country in BRITISH_ENGLISH) "EN-GB" else "EN-US"
      "pt" -> if (locale.country == "BR" || locale.country.isEmpty()) "PT-BR" else "PT-PT"
      TranslationLanguages.CHINESE_SIMPLIFIED -> "ZH-HANS"
      TranslationLanguages.CHINESE_TRADITIONAL -> "ZH-HANT"
      else -> code.uppercase(Locale.ROOT)
    }

  fun deepLSource(code: String): String = code.substringBefore('-').uppercase(Locale.ROOT)

  fun microsoftCode(code: String): String =
    when (code) {
      "no" -> "nb"

      "ckb" -> "ku"
      "ku" -> "kmr"
      else -> code
    }

  fun libreCode(code: String): String =
    when (code) {
      "fil" -> "tl"
      "no" -> "nb"
      else -> code
    }
}
