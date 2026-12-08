package com.google.android.accessibility.talkback.dictation

import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoogleSpeechLanguageQueryTest {
  private lateinit var query: GoogleSpeechLanguageQuery
  private val requests = mutableListOf<FakeRequest>()
  private var languages: List<String>? = null
  private var completions = 0

  @Before
  fun setUp() {
    query = GoogleSpeechLanguageQuery(Handler(Looper.getMainLooper())) { languages = it }
  }

  @Test
  fun concurrentRefreshesShareOneRecognizerAndCompleteEachCaller() {
    refresh()
    refresh()
    assertEquals(1, requests.size)

    requests.single().callback.onResult(listOf("vi-VN"))

    assertEquals(listOf("vi-VN"), languages)
    assertEquals(2, completions)
    assertEquals(1, requests.single().closed)
    advance(6)
    assertEquals(2, completions)
  }

  @Test
  fun errorFourteenCanStillBeFollowedByAValidResult() {
    refresh()
    requests.single().callback.onError(SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT)
    advance(1)
    assertEquals(0, completions)
    requests.single().callback.onResult(listOf("vi-VN"))

    assertEquals(listOf("vi-VN"), languages)
    assertEquals(1, completions)
    refresh()
    assertEquals(2, requests.size)
  }

  @Test
  fun unsupportedQueriesRemainUnknownAndBackOffUntilRetry() {
    refresh()
    requests.single().callback.onError(SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT)
    advance(5)
    refresh()

    assertNull(languages)
    assertEquals(1, requests.size)
    assertEquals(2, completions)

    advance(301)
    refresh()
    assertEquals(2, requests.size)
  }

  @Test
  fun transientFailureUsesAShorterRetryDelay() {
    refresh()
    requests.single().callback.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
    advance(5)
    refresh()
    assertEquals(1, requests.size)

    advance(31)
    refresh()
    assertEquals(2, requests.size)
  }

  @Test
  fun providerOrLocaleChangeCanRetryImmediately() {
    refresh("vi-VN:1")
    requests.single().callback.onError(SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT)
    advance(5)

    refresh("vi-VN:2")

    assertEquals(2, requests.size)
    requests.last().callback.onResult(listOf("vi-VN"))
    assertEquals(listOf("vi-VN"), languages)
  }

  @Test
  fun changedQueryIgnoresLateResultsAndPreservesWaitingCallers() {
    refresh("vi-VN:1")
    val first = requests.single()
    refresh("en-US:1")
    first.callback.onResult(listOf("vi-VN"))
    assertNull(languages)
    assertEquals(0, completions)
    assertEquals(1, first.closed)

    requests.last().callback.onResult(listOf("en-US"))

    assertEquals(listOf("en-US"), languages)
    assertEquals(2, completions)
  }

  @Test
  fun aNewProviderDoesNotExposeThePreviousProvidersLanguages() {
    refresh("vi-VN:1")
    requests.single().callback.onResult(listOf("vi-VN"))

    refresh("vi-VN:2")

    assertNull(languages)
    requests.last().callback.onResult(listOf("en-US"))
    assertEquals(listOf("en-US"), languages)
  }

  @Test
  fun oneFailedCallbackDoesNotPreventOtherWaitersFromCompleting() {
    query.refresh("vi-VN:1", { FakeRequest().also(requests::add) }) {
      throw IllegalStateException("Closed screen")
    }
    refresh()
    requests.single().callback.onResult(listOf("vi-VN"))

    assertEquals(1, completions)
    assertEquals(listOf("vi-VN"), languages)
  }

  @Test
  fun aThrownRequestClosesAndCompletesAllWaiters() {
    val failed = FakeRequest(throwsOnCheck = true)
    query.refresh("vi-VN:1", { failed }) { completions++ }

    assertEquals(1, failed.closed)
    assertEquals(1, completions)
    assertNull(languages)
    advance(6)
    assertEquals(1, completions)
  }

  @Test
  fun invalidationAllowsRetryAndRejectsOldResults() {
    refresh()
    val first = requests.single()
    query.invalidate()
    first.callback.onResult(listOf("vi-VN"))
    assertNull(languages)
    assertEquals(1, completions)
    assertEquals(1, first.closed)

    refresh()
    assertEquals(2, requests.size)
  }

  private fun refresh(key: String = "vi-VN:1") {
    query.refresh(key, { FakeRequest().also(requests::add) }) { completions++ }
  }

  private fun advance(seconds: Long) {
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
  }

  private class FakeRequest(private val throwsOnCheck: Boolean = false) : GoogleSpeechLanguageQuery.Request {
    lateinit var callback: GoogleSpeechLanguageQuery.Callback
    var closed = 0

    override fun check(callback: GoogleSpeechLanguageQuery.Callback) {
      this.callback = callback
      if (throwsOnCheck) throw IllegalStateException("Service unavailable")
    }

    override fun close() {
      closed++
    }
  }
}
