package com.google.android.accessibility.talkback.liveaudio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

internal class TranslationDucking(context: Context) {
  private val manager = context.getSystemService(AudioManager::class.java)
  private val main = Handler(Looper.getMainLooper())
  private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
      .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    .setOnAudioFocusChangeListener({ change ->
      if (change == AudioManager.AUDIOFOCUS_LOSS) release()
    }, main)
    .build()
  private val end = Runnable { release() }
  private var held = false
  private var until = 0L
  private var utterance: Any? = null
  private var closed = false

  fun pcm(bytes: Int) {
    main.post {
      if (closed || bytes <= 0) return@post
      val now = SystemClock.uptimeMillis()
      until = minOf(now + 15000L, maxOf(until, now) + bytes * 1000L / 48000)
      acquire(until - now + 300L)
    }
  }

  fun begin(token: Any) {
    main.post {
      if (!closed) {
        utterance = token
        acquire(30000L)
      }
    }
  }

  fun end(token: Any) {
    main.post { if (utterance === token) release() }
  }

  private fun acquire(duration: Long) {
    if (!held) {
      held = runCatching { manager?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
        .getOrDefault(false)
    }
    main.removeCallbacks(end)
    main.postDelayed(end, duration)
  }

  fun reset() { main.post { release() } }

  fun close() {
    closed = true
    release()
  }

  private fun release() {
    main.removeCallbacks(end)
    if (held) runCatching { manager?.abandonAudioFocusRequest(focus) }
    held = false
    until = 0L
    utterance = null
  }
}
