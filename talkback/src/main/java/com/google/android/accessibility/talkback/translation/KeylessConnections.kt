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

import android.content.SharedPreferences
import android.os.SystemClock
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody

/** Only the transport changes. The host, form data and application identity are identical. */
internal class KeylessConnections(
  private val prefs: SharedPreferences,
  private val now: () -> Long = System::currentTimeMillis,
  private val exchange: (Route, TranslationApis.Request, Int, () -> Boolean) -> TranslationApis.Response? =
    { route, request, timeout, stop ->
      when (route) {
        Route.PLATFORM -> platform(request, timeout, stop)
        Route.OKHTTP -> okHttp(request, timeout, stop)
      }
    },
) {
  internal enum class Route(val id: String) {
    PLATFORM("platform"), OKHTTP("okhttp")
  }

  internal data class Reply(val route: Route, val response: TranslationApis.Response)

  fun send(request: TranslationApis.Request, stop: () -> Boolean): Reply {
    require(ENDPOINT.matches(request.url))
    require(request.headers == mapOf("Content-Type" to FORM) && request.body.startsWith("q="))
    require(request.body.toByteArray(Charsets.UTF_8).size <= 100000)
    val saved = prefs.getLong(SAVED_AT, -1L)
    val time = now()
    val recent = saved >= 0L && saved <= time && time - saved < DAY_MS
    val preferOkHttp = recent && prefs.getString(ROUTE, null) == Route.OKHTTP.id
    val order = if (preferOkHttp) Route.entries.reversed() else Route.entries
    val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
    for (route in order) {
      ensureActive(stop)
      val remaining = deadline - SystemClock.elapsedRealtime()
      if (remaining <= 0) throw InterruptedIOException()
      // null means DNS/TCP failed before any submission. All other failures terminate the request.
      val response = exchange(route, request, remaining.toInt(), stop) ?: continue
      return Reply(route, response)
    }
    throw IOException("No connection")
  }

  /** Called only after parsing and validating a non-empty successful translation. */
  fun remember(reply: Reply) {
    check(reply.response.status == 200)
    prefs.edit().putString(ROUTE, reply.route.id).putLong(SAVED_AT, now()).apply()
  }

  companion object {
    private const val ROUTE = "google_translate_transport_v1"
    private const val SAVED_AT = "google_translate_transport_verified_at_v1"
    private const val DAY_MS = 86400000L
    private const val TIMEOUT_MS = 15000L
    private const val FORM = "application/x-www-form-urlencoded; charset=UTF-8"
    private const val USER_AGENT = "Meridian/1.1"
    private val ENDPOINT =
      Regex("""https://translate\.googleapis\.com/translate_a/single\?client=gtx&sl=[A-Za-z-]+&tl=[A-Za-z-]+&dt=t""")

    private fun ensureActive(stop: () -> Boolean) {
      if (stop() || Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    private fun notConnected(error: IOException): Boolean =
      error is UnknownHostException || error is ConnectException || error is NoRouteToHostException

    internal fun platform(
      request: TranslationApis.Request,
      timeout: Int,
      stop: () -> Boolean,
      open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
    ): TranslationApis.Response? {
      val bytes = request.body.toByteArray(Charsets.UTF_8)
      val connection = open(URL(request.url))
      try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = timeout
        connection.readTimeout = timeout
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.setRequestProperty("Content-Type", FORM)
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", USER_AGENT)
        ensureActive(stop)
        try {
          connection.connect()
        } catch (e: IOException) {
          if (notConnected(e)) return null
          throw e
        }
        ensureActive(stop)
        connection.outputStream.use {
          ensureActive(stop)
          it.write(bytes)
        }
        val status = connection.responseCode
        val stream = when {
          status == 429 -> null
          status == 200 -> connection.inputStream
          else -> connection.errorStream
        }
        return TranslationApis.Response(status, stream?.use { TranslationApis.read(it) }.orEmpty(), connection.getHeaderField("Retry-After"))
      } finally {
        connection.disconnect()
      }
    }

    private val client by lazy { OkHttpClient() }

    internal fun okHttp(
      request: TranslationApis.Request,
      timeout: Int,
      stop: () -> Boolean,
      base: OkHttpClient = client,
    ): TranslationApis.Response? {
      val startedTls = AtomicBoolean()
      val submitted = AtomicBoolean()
      val singleCall = base.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
        .connectTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
        .eventListener(object : EventListener() {
          override fun secureConnectStart(call: Call) { startedTls.set(true) }
        })
        .addNetworkInterceptor { chain ->
          // Reject even a library-generated HTTP follow-up (e.g. HTTP 503 Retry-After: 0).
          if (!submitted.compareAndSet(false, true)) throw IOException("No replay")
          ensureActive(stop)
          chain.proceed(chain.request())
        }.build()
      val post = okhttp3.Request.Builder()
        .url(request.url)
        .header("Accept", "application/json")
        .header("User-Agent", USER_AGENT)
        .post(RequestBody.create(MediaType.parse(FORM), request.body.toByteArray(Charsets.UTF_8)))
        .build()
      ensureActive(stop)
      try {
        singleCall.newCall(post).execute().use { response ->
          val status = response.code()
          val body = if (status == 429) "" else response.body()?.byteStream()?.use { TranslationApis.read(it) }.orEmpty()
          return TranslationApis.Response(status, body, response.header("Retry-After"))
        }
      } catch (e: IOException) {
        if (!submitted.get() && !startedTls.get() && notConnected(e)) return null
        throw e
      }
    }
  }
}
