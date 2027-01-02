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

package com.google.android.accessibility.talkback.notifications

import android.content.Context
import android.media.AudioManager
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.annotation.MainThread
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.InternalAiTts
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.utils.output.VoiceProfiles.VoiceProfile
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.Locale

/**
 * A speech engine of its own for notifications, set up from one of the user's voice profiles, so
 * that notifications are read in another engine or voice than Meridian's. It plays on the
 * accessibility stream, as Meridian's speech does.
 *
 * The engine is connected only while there is something to say, and released [IDLE_MS] after, as
 * an engine kept connected while idle can be stopped by Android or the engine itself, and the
 * connection doesn't come back. Text the engine fails, or takes without starting to say it, is said
 * in Meridian's voice instead, and text it stops saying without reporting it is ended.
 */
class NotificationVoice(
  private val context: Context,
  private val audioStream: Int? = null,
  private val parallelSpeech: Boolean = false,
) {
  /** Told when an utterance starts and when it ends, on the main thread. */
  interface Listener {
    fun onStart()

    /** [spoken] is false when it was stopped or failed. */
    fun onDone(spoken: Boolean)

    /** The engine didn't start or didn't take the text, so nothing was said. */
    fun onUnavailable()
  }

  private class Request(
    val id: String,
    val text: CharSequence,
    val flush: Boolean,
    val locale: Locale?,
    val listener: Listener?,
  ) {
    /** Whether it was sent again on a new connection after the engine didn't take it. */
    var retried = false
  }

  private class Piece(val request: String, val first: Boolean, val last: Boolean)

  private val handler = Handler(Looper.getMainLooper())
  private var tts: TextToSpeech? = null
  private var profile: VoiceProfile? = null
  private var ready = false
  private val pending = mutableListOf<Request>()
  private val waitingForSpeech = mutableListOf<Request>()
  private val releaseWaiting = Runnable { releaseWhenSpeechEnds() }
  private val listeners = HashMap<String, Listener>()
  /** The piece of a request each utterance the engine speaks is. */
  private val pieces = HashMap<String, Piece>()
  private val unstarted = LinkedHashMap<String, Request>()
  private val speaking = HashSet<String>()
  private val cancelledIds = HashSet<String>()
  private val aiOwner: String get() = if (parallelSpeech) "bilingual" else "notification"
  private var waitingSince = 0L
  private var quietSince = 0L
  private var nextId = 0
  /** The engine's voice named in the profile, found once, since listing voices is slow. */
  private var foundVoice: Voice? = null
  private var foundVoiceName: String? = null
  /**
   * Whether nothing is said or waiting. Text without a listener, such as the summary and the time,
   * is only in [unstarted] and [speaking].
   */
  private val isIdle: Boolean
    get() = listeners.isEmpty() && pending.isEmpty() && waitingForSpeech.isEmpty() &&
      unstarted.isEmpty() && speaking.isEmpty()

  /** Whether text is being said or waits to be said, including text without a listener. */
  val isBusy: Boolean
    get() = !isIdle

  private val release = Runnable {
    if (isIdle) {
      LogUtils.d(TAG, "Releasing %s", profile?.engine)
      disconnect()
    }
  }
  private val initTimeout = Runnable {
    LogUtils.e(TAG, "%s didn't start within %d ms", profile?.engine, INIT_TIMEOUT_MS)
    unavailable()
  }
  private val startTimeout = Runnable { checkStarted() }
  private val speakingCheck = Runnable { checkSpeaking() }

  /** The profile the voice is set up from. */
  val currentProfile: VoiceProfile?
    get() = profile

  /** Sets up the voice from [profile]. A new engine is connected for the next text. */
  @MainThread
  fun use(profile: VoiceProfile) {
    val previous = this.profile
    this.profile = profile
    if (previous?.engine != profile.engine) {
      disconnect()
      if (pending.isNotEmpty()) connect()
    } else if (ready) {
      applyVoice()
      if (audioStream == null && previous?.stream != profile.stream) {
        tts?.let(::applyAudioAttributes)
      }
    }
  }

  private fun resolvedAudioStream(): Int {
    audioStream?.let { return it }
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val profileStream = profile?.stream.orEmpty()
    val value = profileStream.ifEmpty { FailoverTextToSpeech.chosenSpeechStream(prefs) }
    return FailoverTextToSpeech.audioStreamForValue(value)
  }

  private fun applyAudioAttributes(tts: TextToSpeech) {
    val stream = resolvedAudioStream()
    val attributes = AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    if (stream == AudioManager.STREAM_RING) {
      attributes.setLegacyStreamType(AudioManager.STREAM_RING)
    } else {
      attributes.setUsage(FailoverTextToSpeech.audioUsageForStream(stream))
    }
    tts.setAudioAttributes(attributes.build())
  }

  private fun isUsingAi(): Boolean = InternalAiTts.isAiEngine(profile?.engine)

  private fun connect() {
    // A connection starting already takes the pending requests when it's ready.
    val profile = profile ?: return
    if (InternalAiTts.isAiEngine(profile.engine)) {
      ready = true
      val waiting = pending.toList()
      pending.clear()
      waiting.forEach { speakNow(it) }
      releaseWhenIdle()
      return
    }
    if (tts != null) return
    LogUtils.d(TAG, "Connecting %s", profile.engine)
    ready = false
    var connection: TextToSpeech? = null
    connection =
      TextToSpeech(
        context,
        { status -> handler.post { onInit(connection, status) } },
        profile.engine.ifEmpty { null },
      )
    tts = connection
    handler.postDelayed(initTimeout, INIT_TIMEOUT_MS)
  }

  /** Ends the connection, and the requests sent on it. */
  private fun disconnect() {
    handler.removeCallbacks(release)
    handler.removeCallbacks(initTimeout)
    handler.removeCallbacks(startTimeout)
    handler.removeCallbacks(speakingCheck)
    val sent = listeners.values.toList()
    cancelledIds.addAll(listeners.keys)
    listeners.clear()
    pieces.clear()
    unstarted.clear()
    speaking.clear()
    syncSpeechState()
    if (isUsingAi()) InternalAiTts.stop(aiOwner)
    runCatching { tts?.shutdown() }
    tts = null
    ready = false
    foundVoice = null
    foundVoiceName = null
    sent.forEach { it.onDone(false) }
  }

  /** Gives up on the engine for the requests waiting for it. */
  private fun unavailable() {
    val waiting = pending.toList()
    pending.clear()
    disconnect()
    waiting.forEach { it.listener?.onUnavailable() }
  }

  /** Releases the engine once nothing is said or waiting. */
  private fun releaseWhenIdle() {
    syncSpeechState()
    handler.removeCallbacks(release)
    if (isIdle) handler.postDelayed(release, IDLE_MS)
  }

  private fun onInit(connection: TextToSpeech?, status: Int) {
    val tts = tts
    if (tts == null || tts !== connection) return
    handler.removeCallbacks(initTimeout)
    if (!TalkBackService.isServiceActive()) {
      stop()
      disconnect()
      return
    }
    if (status != TextToSpeech.SUCCESS) {
      LogUtils.e(TAG, "%s didn't start: %d", profile?.engine, status)
      unavailable()
      return
    }
    ready = true
    applyAudioAttributes(tts)
    tts.setOnUtteranceProgressListener(
      object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) {
          handler.post {
            val piece = pieces[utteranceId] ?: return@post
            if (!piece.first) return@post
            unstarted.remove(piece.request)
            speaking += piece.request
            handler.removeCallbacks(startTimeout)
            watchSpeaking()
            listeners[piece.request]?.onStart()
          }
        }

        override fun onDone(utteranceId: String) {
          handler.post {
            val piece = pieces.remove(utteranceId) ?: return@post
            if (piece.last) {
              speaking.remove(piece.request)
              listeners.remove(piece.request)?.onDone(true)
              watchStart()
            }
            releaseWhenIdle()
          }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String) {
          handler.post { onFailed(utteranceId, TextToSpeech.ERROR) }
        }

        override fun onError(utteranceId: String, errorCode: Int) {
          handler.post { onFailed(utteranceId, errorCode) }
        }

        override fun onStop(utteranceId: String, interrupted: Boolean) {
          handler.post { endRequest(utteranceId) }
        }
      }
    )
    applyVoice()
    val waiting = pending.toList()
    pending.clear()
    waiting.forEach { speakNow(it) }
    releaseWhenIdle()
  }

  /** Ends the request of a piece that stopped or failed, with the pieces after it. */
  private fun endRequest(utteranceId: String) {
    val request = pieces.remove(utteranceId)?.request ?: return
    pieces.values.removeAll { it.request == request }
    unstarted.remove(request)
    speaking.remove(request)
    listeners.remove(request)?.onDone(false)
    watchStart()
    releaseWhenIdle()
  }

  private fun onFailed(utteranceId: String, errorCode: Int) {
    val request = pieces[utteranceId]?.request?.let { unstarted[it] }
    if (request == null) {
      LogUtils.e(TAG, "%s failed to say %s: %d", profile?.engine, utteranceId, errorCode)
      endRequest(utteranceId)
      return
    }
    LogUtils.e(TAG, "%s failed to say %s, said in SandFly's voice: %d", profile?.engine, request.id, errorCode)
    forget(request.id)
    request.listener?.onUnavailable()
    watchStart()
    releaseWhenIdle()
  }

  private fun forget(id: String) {
    pieces.values.removeAll { it.request == id }
    unstarted.remove(id)
    speaking.remove(id)
    listeners.remove(id)
  }

  private fun watchStart() {
    handler.removeCallbacks(startTimeout)
    if (unstarted.isEmpty() || speaking.isNotEmpty()) return
    waitingSince = SystemClock.uptimeMillis()
    handler.postDelayed(startTimeout, START_TIMEOUT_MS)
  }

  private fun checkStarted() {
    if (unstarted.isEmpty() || speaking.isNotEmpty()) return
    val waited = SystemClock.uptimeMillis() - waitingSince
    val busy = if (isUsingAi()) InternalAiTts.isSpeaking() else runCatching { tts?.isSpeaking }.getOrNull() == true
    if (busy && waited < BUSY_START_TIMEOUT_MS) {
      handler.postDelayed(startTimeout, START_TIMEOUT_MS)
      return
    }
    LogUtils.e(TAG, "%s didn't start saying the text within %d ms", profile?.engine, waited)
    val waiting = unstarted.values.toList()
    waiting.forEach { forget(it.id) }
    disconnect()
    val (again, given) = waiting.partition { !it.retried }
    again.forEach { it.retried = true }
    pending += again
    given.forEach { it.listener?.onUnavailable() }
    if (pending.isNotEmpty()) connect() else releaseWhenIdle()
  }

  private fun watchSpeaking() {
    syncSpeechState()
    handler.removeCallbacks(speakingCheck)
    if (speaking.isEmpty()) return
    quietSince = 0L
    handler.postDelayed(speakingCheck, SPEAKING_CHECK_MS)
  }

  private fun checkSpeaking() {
    if (speaking.isEmpty()) return
    val now = SystemClock.uptimeMillis()
    if (if (isUsingAi()) InternalAiTts.isSpeaking() else runCatching { tts?.isSpeaking }.getOrNull() == true) {
      quietSince = 0L
    } else if (quietSince == 0L) {
      quietSince = now
    } else if (now - quietSince >= QUIET_MS) {
      LogUtils.e(TAG, "%s stopped saying %s without ending it", profile?.engine, speaking.joinToString())
      val ended = speaking.toList()
      speaking.clear()
      ended.forEach { id ->
        pieces.values.removeAll { it.request == id }
        listeners.remove(id)?.onDone(false)
      }
      watchStart()
      releaseWhenIdle()
      return
    }
    handler.postDelayed(speakingCheck, SPEAKING_CHECK_MS)
  }

  /**
   * Sets the profile's voice as Meridian's own speech does: its voice, else its language, else the
   * engine's default voice. Each is tried in turn, since a listed voice can still fail to be set.
   */
  private fun applyVoice() {
    val tts = tts ?: return
    val profile = profile ?: return
    runCatching {
      val voice = findVoice(tts, profile.voice)
      if (voice != null && tts.setVoice(voice) == TextToSpeech.SUCCESS) return
      if (
        profile.language.isNotEmpty() &&
          tts.setLanguage(Locale.forLanguageTag(profile.language)) >= TextToSpeech.LANG_AVAILABLE
      ) {
        return
      }
      tts.defaultVoice?.let { tts.setVoice(it) }
    }
  }

  /** Returns the engine's voice called [name], unless it needs downloading. */
  private fun findVoice(tts: TextToSpeech, name: String): Voice? {
    if (name.isEmpty()) return null
    if (foundVoiceName != name) {
      foundVoiceName = name
      foundVoice = runCatching { tts.voices }.getOrNull()?.firstOrNull { it?.name == name }
    }
    val installed =
      foundVoice?.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
    return foundVoice?.takeIf { installed }
  }

  /**
   * Says [text], after what this voice is saying unless [flush]. [locale] is the language the
   * text is written in, when it was detected. The profile's rate, pitch, volume and phrases apply.
   */
  @MainThread
  fun speak(
    text: CharSequence,
    flush: Boolean,
    locale: Locale?,
    listener: Listener?,
  ) {
    if (!TalkBackService.isServiceActive()) {
      listener?.onDone(false)
      return
    }
    val waitEnabled = !parallelSpeech &&
      NotificationSettings.waitsForCurrentSpeech(SharedPreferencesUtils.getSharedPreferences(context))
    val request = Request("notification_${nextId++}", text, flush && !waitEnabled, locale, listener)
    submit(request)
  }

  private fun speechController() =
    TalkBackService.getInstance()?.let { runCatching { it.speechController }.getOrNull() }

  private fun shouldWaitForSpeech(): Boolean {
    if (parallelSpeech) return false
    val waitEnabled = NotificationSettings.waitsForCurrentSpeech(
      SharedPreferencesUtils.getSharedPreferences(context))
    return speechController()?.shouldWaitForExternalSpeech(this, waitEnabled) == true
  }

  private fun syncSpeechState() {
    speechController()?.setExternalSpeechState(
      this, speaking.isNotEmpty(), !parallelSpeech && (speaking.isNotEmpty() || unstarted.isNotEmpty()),
    )
  }

  private fun releaseWhenSpeechEnds() {
    if (!TalkBackService.isServiceActive()) {
      stop()
      disconnect()
      return
    }
    if (shouldWaitForSpeech()) {
      handler.postDelayed(releaseWaiting, WAIT_FOR_SPEECH_MS)
      return
    }
    val waiting = waitingForSpeech.toList()
    waitingForSpeech.clear()
    waiting.forEach(::submit)
  }

  private fun submit(request: Request) {
    handler.removeCallbacks(release)
    if (shouldWaitForSpeech()) {
      waitingForSpeech += request
      handler.removeCallbacks(releaseWaiting)
      handler.postDelayed(releaseWaiting, WAIT_FOR_SPEECH_MS)
      return
    }
    if (ready) {
      speakNow(request)
      return
    }
    if (request.flush) {
      val dropped = pending.toList()
      pending.clear()
      dropped.forEach { it.listener?.onDone(false) }
    }
    pending += request
    if (tts == null) connect()
  }

  private fun speakNow(request: Request) {
    if (!TalkBackService.isServiceActive()) {
      request.listener?.onDone(false)
      stop()
      disconnect()
      return
    }
    if (shouldWaitForSpeech()) {
      waitingForSpeech += request
      handler.removeCallbacks(releaseWaiting)
      handler.postDelayed(releaseWaiting, WAIT_FOR_SPEECH_MS)
      return
    }
    if (!ready) {
      // A new connection is starting, after the engine didn't take another request.
      pending += request
      if (tts == null) connect()
      return
    }
    val profile = profile
    if (profile != null && InternalAiTts.isAiEngine(profile.engine)) {
      val resolver = context.contentResolver
      val defaultRate = 1f
      val defaultPitch = Settings.Secure.getInt(resolver, Settings.Secure.TTS_DEFAULT_PITCH, 100) / 100f
      val minVolume = context.resources.getInteger(R.integer.pref_speech_volume_min)
      val volume = maxOf(profile.volume, minVolume) / 100f
      val stream = resolvedAudioStream()
      request.listener?.let { listeners[request.id] = it }
      unstarted[request.id] = request
      syncSpeechState()
      val text = request.text.let { if (it.length > MAX_LENGTH) it.subSequence(0, MAX_LENGTH) else it }
      if (request.flush) cancelledIds.addAll(listeners.keys - request.id)
      cancelledIds.remove(request.id)
      InternalAiTts.speak(
        context,
        text.toString(),
        profile.voice,
        (profile.rate * defaultRate).coerceIn(0.5f, 3.0f),
        (profile.pitch * defaultPitch).coerceIn(0.5f, 2.0f),
        volume.coerceIn(0f, VoiceProfiles.MAX_VOLUME / 100f),
        stream,
        request.flush,
        profile.aiQuality,
        request.id,
        object : InternalAiTts.UtteranceCallback {
          override fun owner(): String = aiOwner

          override fun onStart(utteranceId: String?) {
            handler.post {
              unstarted.remove(request.id)
              speaking += request.id
              handler.removeCallbacks(startTimeout)
              watchSpeaking()
              listeners[request.id]?.onStart()
            }
          }

          override fun onDone(utteranceId: String?, success: Boolean) {
            handler.post {
              unstarted.remove(request.id)
              speaking.remove(request.id)
              val wasCancelled = cancelledIds.remove(request.id)
              val cb = listeners.remove(request.id)
              if (!success && !wasCancelled) {
                cb?.onUnavailable()
              } else {
                cb?.onDone(success)
              }
              watchStart()
              releaseWhenIdle()
            }
          }
        },
      )
      return
    }
    val tts = tts
    LogUtils.d(TAG, "Saying %s with %s", request.id, profile?.engine)
    if (tts == null || profile == null) {
      request.listener?.onDone(false)
      releaseWhenIdle()
      return
    }
    // A detected language replaces the profile's for this text only.
    if (request.locale != null && tts.isLanguageAvailable(request.locale) >= TextToSpeech.LANG_AVAILABLE) {
      tts.setLanguage(request.locale)
    } else if (request.locale != null) {
      applyVoice()
    }
    // As Meridian's own speech does, the profile's rate and pitch are multiples of Android's
    // default text-to-speech rate and pitch, which an engine connection of its own doesn't apply.
    val resolver = context.contentResolver
    val defaultRate = 1f
    val defaultPitch = Settings.Secure.getInt(resolver, Settings.Secure.TTS_DEFAULT_PITCH, 100) / 100f
    tts.setSpeechRate((profile.rate * defaultRate).coerceIn(0.1f, 6f))
    tts.setPitch((profile.pitch * defaultPitch).coerceIn(0.2f, 2f))
    val minVolume = context.resources.getInteger(R.integer.pref_speech_volume_min)
    val volume = maxOf(profile.volume, minVolume) / 100f
    val params =
      Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f)) }
    request.listener?.let { listeners[request.id] = it }
    unstarted[request.id] = request
    syncSpeechState()
    val text = request.text.let { if (it.length > MAX_LENGTH) it.subSequence(0, MAX_LENGTH) else it }
    val starts = listOf(0)
    if (starts.size > 1) LogUtils.d(TAG, "speak: %s in %d pieces", request.id, starts.size)
    for (i in starts.indices) {
      val last = i == starts.lastIndex
      val pieceId = if (starts.size == 1) request.id else "${request.id}_$i"
      pieces[pieceId] = Piece(request.id, first = i == 0, last = last)
      val piece = text.subSequence(starts[i], if (last) text.length else starts[i + 1])
      val queueMode =
        if (i == 0 && request.flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
      if (tts.speak(piece, queueMode, params, pieceId) != TextToSpeech.SUCCESS) {
        LogUtils.e(TAG, "%s didn't take %s", profile.engine, pieceId)
        if (i == 0) {
          forget(request.id)
          if (request.retried) {
            request.listener?.onUnavailable()
            releaseWhenIdle()
          } else {
            // The connection is gone, such as after the engine was stopped: send it on a new one.
            request.retried = true
            disconnect()
            pending += request
            connect()
          }
        } else {
          // Finish the request with the pieces that were queued.
          pieces.remove(pieceId)
          val previousId = "${request.id}_${i - 1}"
          pieces[previousId] = Piece(request.id, first = i == 1, last = true)
        }
        break
      }
    }
    // The detected language applies to this text only.
    if (request.locale != null) applyVoice()
    if (unstarted.size == 1 && request.id in unstarted) watchStart()
  }

  /** Stops what the voice is saying and what waits to be said. */
  @MainThread
  fun stop() {
    val dropped = pending.toList() + unstarted.values + waitingForSpeech
    pending.clear()
    waitingForSpeech.clear()
    handler.removeCallbacks(releaseWaiting)
    dropped.forEach {
      cancelledIds.add(it.id)
      forget(it.id)
      it.listener?.onDone(false)
    }
    cancelledIds.addAll(listeners.keys)
    handler.removeCallbacks(startTimeout)
    if (isUsingAi()) InternalAiTts.stop(aiOwner) else if (ready) runCatching { tts?.stop() }
    releaseWhenIdle()
  }

  /**
   * Stops the request of [listener] alone, waiting or being said. The engine's queue can only be
   * stopped whole, so the requests it took and hasn't started are sent to it again.
   */
  @MainThread
  fun stop(listener: Listener) {
    waitingForSpeech.firstOrNull { it.listener === listener }?.let {
      waitingForSpeech.remove(it)
      if (waitingForSpeech.isEmpty()) handler.removeCallbacks(releaseWaiting)
      listener.onDone(false)
      releaseWhenIdle()
      return
    }
    pending.firstOrNull { it.listener === listener }?.let {
      pending.remove(it)
      listener.onDone(false)
      releaseWhenIdle()
      return
    }
    val id = listeners.entries.firstOrNull { it.value === listener }?.key ?: return
    // New IDs, so the engine's late reports about the stopped text don't end them.
    val again =
      unstarted.values
        .filter { it.id != id }
        .map { Request("notification_${nextId++}", it.text, false, it.locale, it.listener) }
    cancelledIds.add(id)
    (unstarted.keys.toList() + id).forEach(::forget)
    handler.removeCallbacks(startTimeout)
    if (isUsingAi()) InternalAiTts.stop(aiOwner) else if (ready) runCatching { tts?.stop() }
    listener.onDone(false)
    again.forEach(::speakNow)
    releaseWhenIdle()
  }

  @MainThread
  fun shutdown() {
    stop()
    disconnect()
    profile = null
  }

  private companion object {
    const val TAG = "NotificationVoice"
    const val WAIT_FOR_SPEECH_MS = 100L
    /** How long the engine stays connected after the last text. */
    const val IDLE_MS = 10_000L
    /** How long the engine has to start before the text is said in Meridian's voice. */
    const val INIT_TIMEOUT_MS = 10_000L
    const val START_TIMEOUT_MS = 5_000L
    const val BUSY_START_TIMEOUT_MS = 20_000L
    const val SPEAKING_CHECK_MS = 2_000L
    const val QUIET_MS = 6_000L
    /** Android's limit on the text of one utterance. */
    val MAX_LENGTH = TextToSpeech.getMaxSpeechInputLength()
  }
}
