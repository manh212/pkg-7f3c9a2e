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

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.google.android.accessibility.talkback.translation.TranslationFailure.Kind
import com.google.android.accessibility.talkback.translation.TranslationService.GOOGLE_CLOUD
import com.google.android.accessibility.talkback.translation.TranslationService.GOOGLE_TRANSLATE
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** One shared cooldown per service, including across manual, automatic and plugin requests. */
internal class GoogleTranslation(
  private val post: (TranslationApis.Request) -> TranslationApis.Response = { TranslationApis.post(it, false) },
  private val now: () -> Long = SystemClock::elapsedRealtime,
) {
  private val pausedUntil = mutableMapOf<TranslationService, Long>()

  fun translate(
    service: TranslationService,
    key: String,
    text: String,
    from: String?,
    to: String,
    keyless: KeylessConnections? = null,
    cancelled: () -> Boolean = { false },
    androidHeaders: () -> Map<String, String>,
  ): Translation {
    fun stop(): Boolean {
      if (synchronized(pausedUntil) { now() < (pausedUntil[service] ?: 0L) }) {
        throw Translator.FailureException(TranslationFailure(Kind.QUOTA))
      }
      return cancelled() || Thread.currentThread().isInterrupted
    }
    if (stop()) throw java.io.InterruptedIOException()
    val source = if (from.isNullOrBlank() || from.equals("auto", true)) null else language(from)
    val target = language(to)
    val request =
      when (service) {
        GOOGLE_CLOUD -> {
          if (key.isBlank()) throw Translator.FailureException(TranslationFailure(Kind.NOT_SET_UP))
          val basic = TranslationApis.googleCloud(key, text, source, target)
          basic.copy(headers = basic.headers + androidHeaders())
        }
        GOOGLE_TRANSLATE -> TranslationApis.googleTranslate(text, source, target)
        else -> error("Not a Google service")
      }
    val reply = if (service == GOOGLE_TRANSLATE) keyless?.send(request, ::stop) else null
    val response = reply?.response ?: post(request)
    if (response.status != 200) {
      val failure = failure(service, response.status, response.body)
      if (failure.kind == Kind.QUOTA) {
        val deadline = now() + retryDelay(response.retryAfter)
        synchronized(pausedUntil) {
          pausedUntil[service] = maxOf(deadline, pausedUntil[service] ?: 0L)
        }
      }
      throw Translator.FailureException(failure)
    }
    try {
      val translation =
        if (service == GOOGLE_CLOUD) TranslationApis.parseGoogleCloud(response.body, target)
        else TranslationApis.parseGoogleTranslate(response.body, target)
      if (translation.text.isBlank() && text.isNotBlank()) throw JSONException("Empty translation")
      if (stop()) throw java.io.InterruptedIOException()
      if (reply != null && translation.text.isNotBlank()) keyless?.remember(reply)
      return translation
    } catch (_: JSONException) {
      throw Translator.FailureException(TranslationFailure(Kind.OTHER, "Phản hồi không hợp lệ."))
    }
  }

  private fun language(tag: String): String =
    TranslationLanguages.normalize(tag)
      ?: throw Translator.FailureException(TranslationFailure(Kind.OTHER, "Mã ngôn ngữ không được hỗ trợ."))

  private fun retryDelay(header: String?): Long {
    val seconds = header?.trim()?.toLongOrNull()
    if (seconds != null) return seconds.coerceIn(1L, 86400L) * 1000L
    if (header != null) {
      try {
        val date = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
        return (date.toInstant().toEpochMilli() - System.currentTimeMillis()).coerceIn(1000L, 86400000L)
      } catch (_: java.time.DateTimeException) {
        // Not a valid HTTP date.
      }
    }
    return 60000L
  }

  // Never surface an arbitrary response: a server can echo a key, the source text or HTML.
  private fun failure(service: TranslationService, status: Int, body: String): TranslationFailure {
    val error = try { JSONObject(body).optJSONObject("error") } catch (_: JSONException) { null }
    val reasons = mutableSetOf<String>()
    for (name in listOf("errors", "details")) {
      val entries = error?.optJSONArray(name) ?: continue
      for (i in 0 until entries.length()) {
        entries.optJSONObject(i)?.optString("reason")?.let { reasons += it.replace("_", "").lowercase(Locale.ROOT) }
      }
    }
    val message = error?.optString("message").orEmpty().lowercase(Locale.ROOT)
    fun reason(vararg codes: String) = codes.any { it in reasons }
    return when {
      status == 429 || error?.optString("status") == "RESOURCE_EXHAUSTED" ||
        reason("ratelimitexceeded", "userratelimitexceeded", "dailylimitexceeded", "quotaexceeded") ||
        status == 403 && ("limit exceeded" in message || "quota exceeded" in message) ->
        TranslationFailure(Kind.QUOTA)
      status in 500..599 -> TranslationFailure(Kind.OTHER, "Dịch vụ tạm thời không khả dụng (HTTP $status).")
      service == GOOGLE_TRANSLATE ->
        TranslationFailure(Kind.OTHER, "Yêu cầu bị từ chối (HTTP $status). Có thể chọn Google Cloud Translation trong cài đặt Dịch.")
      reason("servicedisabled", "accessnotconfigured") ->
        TranslationFailure(Kind.OTHER, "Kiểm tra xem dự án đã bật Cloud Translation API chưa.")
      reason("billingdisabled", "billingnotactive") ->
        TranslationFailure(Kind.OTHER, "Kiểm tra trạng thái thanh toán của dự án Google Cloud.")
      reason("apikeyandroidappblocked", "apikeyserviceblocked", "apikeyipaddressblocked", "apikeyhttpreferrerblocked") ->
        TranslationFailure(Kind.OTHER, "Kiểm tra giới hạn ứng dụng và dịch vụ của khoá API.")
      status == 401 || reason("apikeyinvalid", "keyinvalid", "apikeyexpired") ||
        "api key not valid" in message || "invalid api key" in message -> TranslationFailure(Kind.API_KEY)
      status == 403 -> TranslationFailure(Kind.OTHER, "Không có quyền truy cập. Kiểm tra dự án và giới hạn khoá API (HTTP 403).")
      status == 400 -> TranslationFailure(Kind.OTHER, "Kiểm tra văn bản và cặp ngôn ngữ dịch (HTTP 400).")
      else -> TranslationFailure(Kind.OTHER, "HTTP $status")
    }
  }

  companion object {
    fun certificateFingerprint(certificate: ByteArray): String =
      MessageDigest.getInstance("SHA-1").digest(certificate).joinToString("") { "%02X".format(Locale.ROOT, it) }

    // https://docs.cloud.google.com/docs/authentication/api-keys (Android app restrictions).
    @Suppress("DEPRECATION")
    fun androidHeaders(context: Context): Map<String, String> {
      val app = context.applicationContext
      val name = app.packageName
      return try {
        val pm = app.packageManager
        val signatures =
          if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
          } else {
            pm.getPackageInfo(name, PackageManager.GET_SIGNATURES).signatures
          }
        val signer = signatures?.singleOrNull() ?: return emptyMap()
        val hex = certificateFingerprint(signer.toByteArray())
        mapOf("X-Android-Package" to name, "X-Android-Cert" to hex)
      } catch (_: PackageManager.NameNotFoundException) {
        emptyMap()
      } catch (_: SecurityException) {
        emptyMap()
      }
    }
  }
}
