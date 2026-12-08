package com.google.android.accessibility.talkback.dictation

import android.os.Handler
import android.os.SystemClock
import android.speech.SpeechRecognizer
import com.google.android.libraries.accessibility.utils.log.LogUtils

internal class GoogleSpeechLanguageQuery(
  private val handler: Handler,
  private val onLanguages: (List<String>?) -> Unit,
) {
  interface Request {
    fun check(callback: Callback)
    fun close()
  }

  interface Callback {
    fun onResult(languages: List<String>)
    fun onError(error: Int)
  }

  private var active: Pending? = null
  private var currentKey: String? = null
  private var failedKey: String? = null
  private var retryAt = 0L

  fun refresh(key: String, create: () -> Request, onDone: () -> Unit) {
    if (currentKey != key) {
      currentKey = key
      failedKey = null
      retryAt = 0L
      onLanguages(null)
    }
    val current = active
    if (current?.key == key) {
      current.callbacks.add(onDone)
      return
    }
    if (current == null && key == failedKey && SystemClock.uptimeMillis() < retryAt) {
      notifyDone(onDone)
      return
    }
    val callbacks = current?.callbacks?.toMutableList() ?: mutableListOf()
    callbacks.add(onDone)
    if (current != null) {
      active = null
      close(current)
    }
    val pending = Pending(key, callbacks)
    active = pending
    handler.postDelayed(pending.timeout, QUERY_TIMEOUT_MS)
    try {
      val request = create()
      pending.request = request
      request.check(
        object : Callback {
          override fun onResult(languages: List<String>) {
            finish(pending, languages.toList())
          }

          override fun onError(error: Int) {
            if (active !== pending) return
            if (error == SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT) {
              pending.retryDelay = UNSUPPORTED_RETRY_DELAY_MS
            }
            if (!pending.errorReported) {
              pending.errorReported = true
              LogUtils.i(TAG, "Language support query unavailable: %d", error)
            }
          }
        }
      )
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Language support query failed: %s", e.javaClass.simpleName)
      finish(pending, null)
    }
  }

  fun invalidate() {
    currentKey = null
    failedKey = null
    retryAt = 0L
    val pending = active
    active = null
    if (pending != null) close(pending)
    onLanguages(null)
    pending?.callbacks?.forEach(::notifyDone)
  }

  private fun finish(pending: Pending, languages: List<String>?) {
    if (active !== pending) return
    active = null
    failedKey = if (languages == null) pending.key else null
    retryAt = if (languages == null) SystemClock.uptimeMillis() + pending.retryDelay else 0L
    close(pending)
    onLanguages(languages)
    pending.callbacks.forEach(::notifyDone)
  }

  private fun close(pending: Pending) {
    handler.removeCallbacks(pending.timeout)
    try {
      pending.request?.close()
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Language support query cleanup failed: %s", e.javaClass.simpleName)
    }
  }

  private fun notifyDone(callback: () -> Unit) {
    try {
      callback()
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Language support callback failed: %s", e.javaClass.simpleName)
    }
  }

  private inner class Pending(val key: String, val callbacks: MutableList<() -> Unit>) {
    var request: Request? = null
    var retryDelay = RETRY_DELAY_MS
    var errorReported = false
    val timeout = Runnable { finish(this, null) }
  }

  private companion object {
    const val TAG = "GoogleSpeechLanguages"
    const val QUERY_TIMEOUT_MS = 5_000L
    const val RETRY_DELAY_MS = 30_000L
    const val UNSUPPORTED_RETRY_DELAY_MS = 300_000L
  }
}
