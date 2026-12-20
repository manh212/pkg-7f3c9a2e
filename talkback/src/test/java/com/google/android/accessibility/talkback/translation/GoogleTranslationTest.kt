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

import com.google.android.accessibility.talkback.translation.TranslationApis.Response
import com.google.android.accessibility.talkback.translation.TranslationFailure.Kind
import com.google.android.accessibility.talkback.translation.TranslationService.GOOGLE_CLOUD
import com.google.android.accessibility.talkback.translation.TranslationService.GOOGLE_TRANSLATE
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoogleTranslationTest {
  private val prefs = SharedPreferencesUtils.getSharedPreferences(RuntimeEnvironment.getApplication())
  private var now = 0L
  private var response = Response(200, """{"data":{"translations":[{"translatedText":"Xin chào","detectedSourceLanguage":"en"}]}}""")
  private val requests = mutableListOf<TranslationApis.Request>()
  private val google = GoogleTranslation({ requests.add(it); response }, { now })

  private fun run(service: TranslationService = GOOGLE_CLOUD, key: String = "test-only", from: String? = null) =
    google.translate(service, key, "Hello & 🌐", from, "vi-VN") {
      assertEquals(GOOGLE_CLOUD, service)
      mapOf("X-Android-Package" to "synthetic.package", "X-Android-Cert" to "A".repeat(40))
    }

  private fun failure(service: TranslationService = GOOGLE_CLOUD, key: String = "test-only"): TranslationFailure =
    try {
      run(service, key)
      throw AssertionError("Expected failure")
    } catch (e: Translator.FailureException) {
      e.failure
    }

  @Test
  fun androidCertificateIdentityIsFortyUppercaseHexDigitsWithoutSeparators() {
    assertEquals("A9993E364706816ABA3E25717850C26C9CD0D89D", GoogleTranslation.certificateFingerprint("abc".toByteArray()))
  }

  @Test
  fun settingsDistinguishManualAutomaticAndExplicitOffline() {
    TranslationSettings.setService(prefs, GOOGLE_CLOUD)
    TranslationSettings.setAutoService(prefs, GOOGLE_TRANSLATE)
    assertEquals(GOOGLE_CLOUD, TranslationSettings.service(prefs, true))
    assertEquals(GOOGLE_TRANSLATE, TranslationSettings.autoService(prefs, true))
    assertEquals(TranslationSettings.Missing.API_KEY, TranslationSettings.missing(prefs, GOOGLE_CLOUD))
    assertEquals(null, TranslationSettings.missing(prefs, GOOGLE_TRANSLATE))
    TranslationSettings.setApiKey(prefs, GOOGLE_CLOUD, " test-only ")
    assertEquals("test-only", TranslationSettings.apiKey(prefs, GOOGLE_CLOUD))
    assertEquals(null, TranslationSettings.missing(prefs, GOOGLE_CLOUD))
    TranslationSettings.setAutoService(prefs, TranslationService.ON_DEVICE)
    assertEquals(TranslationService.ON_DEVICE, TranslationSettings.autoService(prefs, false))
  }

  @Test
  fun basicUsesDocumentedEndpointAndOwnAppHeadersWithoutPuttingKeyInUrlOrBody() {
    assertEquals(Kind.NOT_SET_UP, failure(key = "").kind)
    assertTrue(requests.isEmpty())
    assertEquals(Translation("Xin chào", "en", "vi"), run(from = "auto"))
    val request = requests.single()
    assertEquals("https://translation.googleapis.com/language/translate/v2", request.url)
    assertFalse(request.body.contains("test-only"))
    assertEquals("test-only", request.headers["X-Goog-Api-Key"])
    assertEquals("synthetic.package", request.headers["X-Android-Package"])
    assertEquals("A".repeat(40), request.headers["X-Android-Cert"])
    val body = JSONObject(request.body)
    assertEquals("Hello & 🌐", body.getString("q"))
    assertFalse(body.has("source"))
    assertEquals("vi", body.getString("target"))
    assertEquals("text", body.getString("format"))
    run(from = "en-US")
    assertEquals("en", JSONObject(requests.last().body).getString("source"))
    assertTrue(TranslationLanguages.ALL.all { TranslationLanguages.normalize(TranslationApis.googleCode(it)) == it })
  }

  @Test
  fun keylessSegmentsIgnoreEmptyMetadataAndRejectNonTextInsteadOfSpeakingJson() {
    response = Response(200, """[[["Xin ","Hello "],[null,null,"metadata"],["chào","world"]],null,"en"]""")
    assertEquals("Xin chào", run(GOOGLE_TRANSLATE, key = "").text)
    for (bad in listOf("""[{"meta":"synthetic"}]""", "[123]", """{"meta":"synthetic"}""")) {
      response = Response(200, """[[["Xin ","Hello "],$bad],null,"en"]""")
      val error = failure(GOOGLE_TRANSLATE, key = "")
      assertEquals(Kind.OTHER, error.kind)
      assertFalse(error.detail.contains("synthetic"))
    }
  }

  @Test
  fun noKeyNeverSendsCloudHeadersOrRetriesAnotherEndpoint() {
    response = Response(403, "Forbidden")
    assertEquals(Kind.OTHER, failure(GOOGLE_TRANSLATE).kind)
    response = Response(429, "Too many requests", "90")
    assertEquals(Kind.QUOTA, failure(GOOGLE_TRANSLATE).kind)
    now = 89999
    assertEquals(Kind.QUOTA, failure(GOOGLE_TRANSLATE).kind)
    assertEquals(2, requests.size)
    assertTrue(requests.all { it.headers.keys == setOf("Content-Type") })
    response = Response(200, """[[["Xin chào","Hello"]],null,"en"]""")
    now++
    assertEquals(Translation("Xin chào", "en", "vi"), run(GOOGLE_TRANSLATE))
    assertEquals(3, requests.size)
  }

  @Test
  fun officialQuota403And429DoNotReportBadKeysOrSwitchServices() {
    for ((code, body) in listOf(
      403 to """{"error":{"message":"Daily Limit Exceeded"}}""",
      403 to """{"error":{"message":"User Rate Limit Exceeded"}}""",
      403 to """{"error":{"errors":[{"reason":"rateLimitExceeded"}]}}""",
      429 to "busy",
    )) {
      response = Response(code, body)
      requests.clear()
      assertEquals(Kind.QUOTA, failure().kind)
      assertEquals(Kind.QUOTA, failure().kind)
      assertEquals(1, requests.size)
      response = Response(200, """[[["Xin chào","Hello"]],null,"en"]""")
      assertEquals("Xin chào", run(GOOGLE_TRANSLATE).text)
      now += 60000
    }
  }

  @Test
  fun authApiConfigurationAndServerFailuresAreDistinctAndDoNotReflectText() {
    response = Response(400, """{"error":{"details":[{"reason":"API_KEY_INVALID"}]}}""")
    assertEquals(Kind.API_KEY, failure().kind)
    response = Response(401, "unauthenticated")
    assertEquals(Kind.API_KEY, failure().kind)
    val messages = listOf("BILLING_DISABLED", "SERVICE_DISABLED", "API_KEY_ANDROID_APP_BLOCKED").map {
      response = Response(403, """{"error":{"details":[{"reason":"$it"}]}}""")
      failure().detail
    }
    assertEquals(3, messages.toSet().size)
    for (code in listOf(400, 403, 500, 503, 302, 200)) {
      response = Response(code, """{"error":{"message":"test-only"}}""")
      val error = failure()
      assertEquals(Kind.OTHER, error.kind)
      assertFalse(error.detail.contains("test-only"))
    }
    response = Response(200, """{"data":{"translations":[{"translatedText":null}]}}""")
    assertEquals(Kind.OTHER, failure().kind)
  }
}
