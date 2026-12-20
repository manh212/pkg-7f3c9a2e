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

import com.google.android.accessibility.talkback.translation.KeylessConnections.Route
import com.google.android.accessibility.talkback.translation.TranslationApis.Response
import com.google.android.accessibility.talkback.translation.TranslationService.GOOGLE_TRANSLATE
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeylessConnectionsTest {
  private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("synthetic_routes", 0)
  private val google = GoogleTranslation({ error("Unexpected provider") }, { time })
  private var time = 1000L
  private var cancelled = false
  private val success = Response(200, """[[["Xin chào","Hello"]],null,"en"]""")
  private val seen = mutableListOf<Route>()
  private val request = TranslationApis.googleTranslate("Hello + & 🌐", "en", "vi")
  private val first = Route.PLATFORM
  private val second = Route.OKHTTP

  private fun translate(reply: (Route) -> Response?): Translation {
    // Recreate the connections for every request: no in-memory preference is relied on.
    val path = KeylessConnections(prefs, { time }) { route, posted, timeout, _ ->
      assertEquals(request, posted)
      assertTrue(timeout in 1..15000)
      seen += route
      reply(route)
    }
    return google.translate(GOOGLE_TRANSLATE, "", "Hello + & 🌐", "en", "vi", path, { cancelled }) {
      error("Unexpected cloud headers")
    }
  }

  private fun trySecond() {
    assertEquals("Xin chào", translate { if (it == first) null else success }.text)
    assertEquals(listOf(first, second), seen)
    seen.clear()
  }

  @Test fun successfulConnectionPersistsAndCanChangeBack() {
    trySecond()
    assertEquals(setOf("okhttp", time), prefs.all.values.toSet())
    translate { success }
    assertEquals(listOf(second), seen)
    seen.clear()
    translate { if (it == second) null else success }
    assertEquals(listOf(second, first), seen)
    assertEquals(setOf("platform", time), prefs.all.values.toSet())
    seen.clear()
    translate { success }
    assertEquals(listOf(first), seen)
  }

  @Test fun expiredOrUnavailableRouteStartsWithPlatformAndNeverUsesExternalAddress() {
    trySecond()
    time += 86400000
    translate { success }
    assertEquals(listOf(first), seen)
    prefs.edit().putString("google_translate_transport_v1", "unknown").apply()
    seen.clear()
    translate { success }
    assertEquals(listOf(first), seen)
    val connections = KeylessConnections(prefs, { time }) { _, _, _, _ -> error("Unexpected network") }
    for (bad in listOf(
      request.copy(url = "http://example.invalid/"),
      request.copy(url = request.url + "&extra=sensitive"),
      request.copy(headers = mapOf("Authorization" to "test-only")),
      request.copy(body = "q=" + "a".repeat(100001)),
    )) {
      try {
        connections.send(bad) { false }
        throw AssertionError("Unexpected dispatch")
      } catch (_: IllegalArgumentException) {}
    }
  }

  @Test fun unsuccessfulConnectionsStopAfterExactlyOnePass() {
    try { translate { null }; throw AssertionError() } catch (_: IOException) {}
    assertEquals(listOf(first, second), seen)
    assertTrue(prefs.all.isEmpty())
  }

  @Test fun malformedOrRejectedResponseDoesNotPromoteOrRetry() {
    for (response in listOf(
      Response(200, "[]"), Response(200, """[[["  "]]]"""), Response(200, "<html>"),
      Response(302, ""), Response(400, ""), Response(403, ""), Response(503, ""),
    )) {
      seen.clear()
      try { translate { response }; throw AssertionError() } catch (_: Translator.FailureException) {}
      assertEquals(listOf(first), seen)
      assertTrue(prefs.all.isEmpty())
    }
  }

  @Test fun quotaNeverTriesAnotherConnectionAndSurvivesNewInstanceOfConnectionManager() {
    trySecond()
    repeat(2) {
      try { translate { Response(429, "", "75") }; throw AssertionError() }
      catch (e: Translator.FailureException) { assertEquals(TranslationFailure.Kind.QUOTA, e.failure.kind) }
    }
    assertEquals(listOf(second), seen)
    time += 75000
    translate { success }
    assertEquals(listOf(second, second), seen)
  }

  @Test fun cancelBeforeFallbackOrBeforeParsingNeverPromotes() {
    for (reply in listOf(null, success)) {
      seen.clear()
      cancelled = false
      try { translate { cancelled = true; reply }; throw AssertionError() } catch (_: InterruptedIOException) {}
      assertEquals(listOf(first), seen)
      assertTrue(prefs.all.isEmpty())
    }
  }

  @Test fun tlsTimeoutOrAmbiguousIoIsTerminal() {
    for (failure in listOf(SSLHandshakeException("test"), SocketTimeoutException(), IOException())) {
      seen.clear()
      try { translate { throw failure }; throw AssertionError() } catch (_: IOException) {}
      assertEquals(listOf(first), seen)
    }
  }

  private inner class Fake(url: URL) : HttpsURLConnection(url) {
    val sent = ByteArrayOutputStream()
    var before: IOException? = null
    var after: IOException? = null
    var body = success.body
    override fun getCipherSuite() = "fake"
    override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
    override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
    override fun connect() { before?.let { throw it } }
    override fun disconnect() {}
    override fun usingProxy() = false
    override fun getOutputStream() = sent
    override fun getInputStream() = body.byteInputStream()
    override fun getHeaderField(name: String?): String? = null
    override fun getResponseCode(): Int { after?.let { throw it }; return 200 }
  }

  @Test fun platformSignalsUnsentOnlyDuringInitialDnsOrTcpConnection() {
    val fake = Fake(URL(request.url))
    fake.before = UnknownHostException()
    assertNull(KeylessConnections.platform(request, 15000, { false }) { fake })
    assertEquals(0, fake.sent.size())
    fake.before = null
    fake.after = ConnectException()
    try {
      KeylessConnections.platform(request, 15000, { false }) { fake }
      throw AssertionError()
    } catch (_: ConnectException) {}
    assertEquals(request.body, fake.sent.toString("UTF-8"))
    fake.after = null
    fake.body = "X".repeat(1024 * 1024 + 1)
    try {
      KeylessConnections.platform(request, 15000, { false }) { fake }
      throw AssertionError()
    } catch (_: IOException) {}
  }

  @Test fun twoTransportStacksUseSamePostAndIdentity() {
    val fake = Fake(URL(request.url))
    assertEquals(success, KeylessConnections.platform(request, 15000, { false }) { fake })
    assertFalse(fake.instanceFollowRedirects)
    assertEquals("POST", fake.requestMethod)
    val client = OkHttpClient.Builder().addInterceptor { chain ->
      val posted = chain.request()
      assertEquals(fake.url.toString(), posted.url().toString())
      assertEquals(fake.requestMethod, posted.method())
      assertEquals("Meridian/1.1", posted.header("User-Agent"))
      assertEquals(fake.getRequestProperty("User-Agent"), posted.header("User-Agent"))
      assertEquals(fake.getRequestProperty("Content-Type"), posted.body()!!.contentType().toString())
      val sent = okio.Buffer()
      posted.body()!!.writeTo(sent)
      assertEquals(fake.sent.toString("UTF-8"), sent.readUtf8())
      okhttp3.Response.Builder().request(posted).code(200).message("OK")
        .protocol(okhttp3.Protocol.HTTP_1_1).body(okhttp3.ResponseBody.create(null, success.body)).build()
    }.build()
    assertEquals(success, KeylessConnections.okHttp(request, 15000, { false }, client))
  }

  @Test fun nonKeylessProviderNeverUsesRememberedConnection() {
    trySecond()
    val previous = prefs.all.toMap()
    val connections = KeylessConnections(prefs, { time }) { _, _, _, _ -> error("Wrong provider") }
    val cloud = GoogleTranslation({ Response(200, """{"data":{"translations":[{"translatedText":"OK"}]}}""") })
    assertEquals("OK", cloud.translate(TranslationService.GOOGLE_CLOUD, "synthetic", "hi", null, "vi", connections) { emptyMap() }.text)
    assertEquals(previous, prefs.all)
  }
}
