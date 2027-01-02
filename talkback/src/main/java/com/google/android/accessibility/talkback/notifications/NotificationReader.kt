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

import android.app.KeyguardManager
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateFormat
import android.text.style.LocaleSpan
import android.util.LruCache
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.monitor.FullScreenMonitor
import com.google.android.accessibility.talkback.utils.DateTimeUtils
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.compositor.rule.EventTypeNotificationStateChangedFeedbackRule
import com.google.android.accessibility.talkback.notificationlist.NotificationListService
import com.google.android.accessibility.talkback.scripting.Scripts
import com.google.android.accessibility.talkback.timer.CountdownAlarm
import com.google.android.accessibility.talkback.timer.CountdownAlarmEngine
import com.google.android.accessibility.talkback.timer.Stopwatch
import com.google.android.accessibility.talkback.timer.StopwatchEngine
import com.google.android.accessibility.talkback.timer.TimerKeepAliveService
import com.google.android.accessibility.talkback.timer.TimerSounds
import com.google.android.accessibility.talkback.translation.AutomaticTranslation
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.utils.SettingsUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.languageid.LanguageIdentifier
import java.util.Date
import java.util.Locale

/**
 * Reads notifications as the notification settings say: which ones, how, when, and what stops
 * them. Every notification that would be spoken passes through [handle], which reads it, sets it
 * aside for a delay, or leaves it unread, and records it in [NotificationHistory].
 *
 * Calls are handled by CallAnnouncements.
 */
object NotificationReader {
  private const val TAG = "NotificationReader"
  private const val LANGUAGE_WAIT_MS = 600L
  private const val MAX_REPEATING = 10
  private const val VOLUME_KEY_PAIR_MS = 400L
  /** The most notifications set aside for a delay; older ones are dropped in a burst. */
  private const val MAX_WAITING = 20
  /** How often, and for how long at most, another voice waits for Meridian to stop speaking. */
  private const val QUIET_CHECK_MS = 200L
  private const val QUIET_WAIT_MS = 10_000L
  /** The most voice profiles whose engines are kept running for notifications. */
  private const val MAX_VOICES = 8
  /** How long after both volume keys go down their ups are taken. */
  private const val VOLUME_UP_WAIT_MS = 2_000L
  /** Marks the callbacks of readouts that wait for Meridian to be quiet, to drop them on stop. */
  private val QUIET_TOKEN = Any()
  /** Marks the callbacks of notifications waiting for the listener's Do Not Disturb ranking. */
  private val DND_TOKEN = Any()
  /** Marks delayed callbacks from the notification listener waiting for an accessibility event. */
  private val LISTENER_POST_TOKEN = Any()
  /** Marks language-detection timeouts so they are cancelled on stop or detach. */
  private val DETECT_LANG_TOKEN = Any()
  private const val DND_CHECK_MS = 200L
  private const val DND_CHECKS = 5
  /** How long the notification listener waits for a notification's accessibility event. */
  private const val EVENT_WAIT_MS = 350L
  /** How long a notification's accessibility event is remembered, and how many. */
  private const val EVENT_MEMORY_MS = 10_000L
  private const val MAX_RECENT_EVENTS = 50
  private const val TOAST_DEDUPE_MS = 3_500L
  private const val MAX_RECENT_TOASTS = 50
  /** How long after a touch ends the notifications that arrived during it are read. */
  private const val AFTER_TOUCH_MS = 500L
  /**
   * The longest the first notification held for a touch waits for it to end, in case the end is
   * missed. Later ones don't extend it, so a touch that seems never to end doesn't gather them.
   */
  private const val TOUCH_WAIT_MS = 10_000L
  private const val SPEECH_CHECK_MS = 2_000L
  private const val HELD_SPEECH_CHECK_MS = 350L
  private const val SPEECH_QUIET_MS = 6_000L
  private const val START_WAIT_MS = 60_000L

  private val handler = Handler(Looper.getMainLooper())
  private var context: Context? = null
  private var feedback: Pipeline.FeedbackReturner? = null
  private var stopSpeech: Runnable? = null
  /** Stops one notification in Meridian's speech, by its completed action. */
  private var stopSpeechItem: ((SpeechController.UtteranceCompleteRunnable) -> Unit)? = null
  private var stateReader: DeviceStateReader? = null
  private var sensors: StopSensors? = null
  private var languageIdentifier: LanguageIdentifier? = null
  private var schedules: SpokenSchedules? = null
  private var stopwatch: StopwatchEngine? = null
  private var countdown: CountdownAlarmEngine? = null
  private var timerVoice: NotificationVoice? = null
  private var timerVoiceKey = ""
  /** The voices of the voice profiles that notifications are read with, by profile ID. */
  private val voices = HashMap<String, NotificationVoice>()
  /** The voice profile the last summary was read with, empty for Meridian's own voice. */
  private var summaryVoiceKey = ""
  /** Whether a notification summary was recently handed to speech. */
  private var summarySpeaking = false
  private var isSandFlySpeaking: () -> Boolean = { false }
  private var isSilenced: (Boolean, Boolean) -> Boolean = { _, _ -> false }
  private var isTouching: () -> Boolean = { false }
  private var cachedSettings: NotificationSettings? = null
  private val decider = NotificationDecider()
  private val appNames = LruCache<String, String>(100)

  /** The notification being read now. */
  private var reading: Readout? = null
  /** Notifications handed to speech that haven't started. */
  private val queued = mutableListOf<Readout>()
  /** Notifications set aside for a delay. */
  private val waiting = mutableListOf<Readout>()
  /** Notifications for another voice than the one reading, read once it has finished. */
  private val heldForVoice = mutableListOf<Readout>()
  /** Notifications that arrived while Meridian was reading something else, read once it finishes. */
  private val heldForSpeech = mutableListOf<Readout>()
  /** Notifications that arrived while the screen was touched, read once the touch ends. */
  private val heldForTouch = mutableListOf<Readout>()
  private val releaseHeld = Runnable { releaseTouchHeld() }
  /** Notifications read while the screen was off, said again until it turns on. */
  private val repeating = mutableListOf<Readout>()
  private var focusRequest: AudioFocusRequest? = null
  private var volumeUpDownAt = 0L
  private var volumeDownDownAt = 0L
  /** The volume keys whose ups are taken, after both went down to stop speech, and until when. */
  private val swallowVolumeUps = mutableSetOf<Int>()
  private var swallowVolumeUpsUntil = 0L

  private class Readout(
    val info: NotificationInfo,
    val decision: Decision,
    var text: CharSequence,
    val settings: NotificationSettings,
    val recorded: Boolean = true,
    val automatic: Boolean = true,
    val requiresUnlock: Boolean = false,
  ) {
    var started = false
    var cancelled = false
    var done = false
    var silenced = false
    var fellBack = false
    /** The ID of the voice profile it is read with, or empty for Meridian's voice. */
    var voiceKey = ""
    var handedAt = 0L
    var quietSince = 0L
    val speak = Runnable { NotificationReader.speak(this) }

    var translationChecked = false
    var translated = false
    /** Its completed action in Meridian's speech, which identifies it there. */
    var speechAction: SpeechController.UtteranceCompleteRunnable? = null
    /** Its listener in its voice profile's engine, which identifies it there. */
    var voiceListener: NotificationVoice.Listener? = null

    fun copy() =
      Readout(info, decision, text, settings, recorded = false, automatic = automatic,
        requiresUnlock = requiresUnlock).also {
        it.translationChecked = translationChecked
        it.translated = translated
      }
  }

  private var translationEpoch = 0L

  private val stopAfterLimit = Runnable { stop() }
  private val checkSpeech = Runnable { checkSpeech() }
  private val repeat =
    object : Runnable {
      override fun run() {
        val context = context ?: return
        if (repeating.isEmpty() || ScreenState.isOn(context) || !settings(context).enabled) {
          repeating.clear()
          return
        }
        repeating.forEach { speak(it.copy(), repeat = true) }
        val minutes = repeating.first().settings.repeatMinutes
        if (minutes > 0) handler.postDelayed(this, minutes * 60_000L)
      }
    }

  private val screenOnReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        repeating.clear()
        handler.removeCallbacks(repeat)
      }
    }

  private val settingsListener =
    SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
      if (key == null || key.startsWith("pref_notification") || key == NotificationSettings.Companion.Keys.ENABLED) {
        cachedSettings = null
      }
      if (key != null && key.startsWith("pref_notification")) decider.forget()
      if (
        key == NotificationSettings.Companion.Keys.VOICE_PROFILE ||
          key == NotificationSettings.Companion.Keys.APPS ||
          key == NotificationSettings.Companion.Keys.RULES ||
          key == VoiceProfiles.PREF_IDS ||
          VoiceProfiles.isProfileKey(key)
      ) {
        updateVoices(prefs)
      }
      // Turned back on, by any of its switches: the listener may have been released while it was
      // off.
      if (key == NotificationSettings.Companion.Keys.ENABLED) {
        if (prefs.getBoolean(key, true)) context?.let { NotificationListService.onSandFlyStarted(it) }
        else stop()
      }
      // Every clock and timer state change lands in a preference write, so the keep-alive
      // service follows them all from here.
      if (
        key == SpokenSchedules.KEY_CLOCK_ENABLED ||
          (key != null && key.startsWith("pref_notification_clock")) ||
          key == SpokenSchedules.KEY_SUMMARY_DAILY ||
          key == Stopwatch.KEY_STARTED_AT ||
          key == Stopwatch.KEY_PAUSED_AT ||
          key == CountdownAlarm.KEY_ALARMS
      ) {
        context?.let { TimerKeepAliveService.refresh(it) }
      }
    }

  /**
   * Called when Meridian starts, with how to speak and how to stop notification speech, whether
   * Meridian is speaking, and whether its speech is silenced now, such as during a call. The
   * silence check counts audio playback only when its first value is false, and calls only
   * when its second value is false.
   */
  @JvmStatic
  @MainThread
  fun attach(
    context: Context,
    feedback: Pipeline.FeedbackReturner,
    stopSpeech: Runnable,
    stopSpeechItem: (SpeechController.UtteranceCompleteRunnable) -> Unit,
    isSandFlySpeaking: () -> Boolean,
    isSilenced: (overMedia: Boolean, duringCalls: Boolean) -> Boolean,
    isTouching: () -> Boolean,
  ) {
    if (this.context != null) detach()
    val app = context.applicationContext
    this.context = app
    this.feedback = feedback
    this.stopSpeech = stopSpeech
    this.stopSpeechItem = stopSpeechItem
    this.isSandFlySpeaking = isSandFlySpeaking
    this.isSilenced = isSilenced
    this.isTouching = isTouching
    cachedSettings = null
    stateReader = DeviceStateReader(app)
    sensors = StopSensors(app) { stop() }
    ContextCompat.registerReceiver(
      app,
      screenOnReceiver,
      IntentFilter(Intent.ACTION_SCREEN_ON),
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    SharedPreferencesUtils.getSharedPreferences(app).registerOnSharedPreferenceChangeListener(settingsListener)
    schedules =
      SpokenSchedules(
        app,
        {
          if (!TimerSounds.play(app, TimerSounds.Slot.CLOCK)) {
            this.feedback?.returnFeedback(EVENT_ID_UNTRACKED, Feedback.sound(R.raw.clock_announcement))
          }
        },
      ) { text, interrupt -> announceTimer(text, interrupt) }
        .also { it.start() }
    stopwatch =
      StopwatchEngine(app, { text, interrupt -> announceStopwatch(text, interrupt) }) { sound ->
          val slot = when (sound) {
            R.raw.stopwatch_started -> TimerSounds.Slot.STOPWATCH_START
            R.raw.stopwatch_stopped -> TimerSounds.Slot.STOPWATCH_STOP
            else -> TimerSounds.Slot.STOPWATCH
          }
          if (!TimerSounds.play(app, slot)) {
            (context as? TalkBackService)?.feedbackController?.playAuditory(
              sound, EVENT_ID_UNTRACKED)
          }
        }
        .also { it.start() }
    countdown =
      CountdownAlarmEngine(app, { text, interrupt -> announceCountdown(text, interrupt) }) { sound ->
          if (!TimerSounds.play(app, TimerSounds.Slot.COUNTDOWN)) {
            (context as? TalkBackService)?.feedbackController?.playAuditory(
              sound, EVENT_ID_UNTRACKED)
          }
        }
        .also { it.start() }
    TimerKeepAliveService.refresh(app)
    TimerSounds.preload(app)
    updateVoices(SharedPreferencesUtils.getSharedPreferences(app))
  }

  /** Called when Meridian stops. */
  @JvmStatic
  @MainThread
  fun detach() {
    translationEpoch++
    val app = context ?: return
    cancelAll()
    schedules?.stop()
    schedules = null
    stopwatch?.stop()
    stopwatch = null
    countdown?.stop()
    countdown = null
    TimerKeepAliveService.stop(app)
    timerVoice?.shutdown()
    timerVoice = null
    timerVoiceKey = ""
    voices.values.forEach { it.shutdown() }
    voices.clear()
    isSandFlySpeaking = { false }
    isSilenced = { _, _ -> false }
    isTouching = { false }
    cachedSettings = null
    runCatching { app.unregisterReceiver(screenOnReceiver) }
    SharedPreferencesUtils.getSharedPreferences(app).unregisterOnSharedPreferenceChangeListener(settingsListener)
    languageIdentifier?.close()
    languageIdentifier = null
    sensors?.stop()
    sensors = null
    stateReader = null
    feedback = null
    stopSpeech = null
    stopSpeechItem = null
    recentToasts.clear()
    context = null
  }

  /** Starts the stopwatch if it is stopped, and stops it if it is running. */
  @JvmStatic
  @MainThread
  fun toggleStopwatch() {
    stopwatch?.toggle()
  }

  /** Pauses the stopwatch while it runs, and resumes it while it is paused. */
  @JvmStatic
  @MainThread
  fun pauseResumeStopwatch() {
    stopwatch?.pauseOrResume()
  }

  /** Says how long the stopwatch has run, and the time now. */
  @JvmStatic
  @MainThread
  fun speakStopwatchElapsed() {
    stopwatch?.speakElapsed()
  }

  /** Adds a countdown alarm and confirms it in the alarm's voice. */
  @JvmStatic
  @MainThread
  fun addCountdownAlarm(name: String, durationMillis: Long) {
    countdown?.add(name, durationMillis)
  }

  /** The editor displays the result, including a missing exact-alarm permission. */
  @JvmStatic
  @MainThread
  fun addCountdownAlarm(request: CountdownAlarm.Request): CountdownAlarm.Result =
    countdown?.add(request) ?: CountdownAlarm.Result.UNAVAILABLE

  /** Cancels the countdown alarm with [id] and confirms it in the alarm's voice. */
  @JvmStatic
  @MainThread
  fun cancelCountdownAlarm(id: Long) {
    countdown?.cancel(id)
  }

  @JvmStatic
  @MainThread
  fun updateCountdownAlarm(id: Long, request: CountdownAlarm.Request): CountdownAlarm.Result =
    countdown?.update(id, request) ?: CountdownAlarm.Result.UNAVAILABLE

  @JvmStatic
  @MainThread
  fun setCountdownAlarmEnabled(id: Long, enabled: Boolean) {
    countdown?.setEnabled(id, enabled)
  }

  /** The countdown alarms still to fire, the soonest first. */
  @JvmStatic
  fun countdownAlarms(): List<CountdownAlarm.Entry> {
    val app = context ?: return emptyList()
    return CountdownAlarm.alarms(app)
  }

  /** Tells which app is in front, for the rules. */
  @JvmStatic
  fun onActiveApp(packageName: CharSequence?) {
    if (packageName.isNullOrEmpty()) return
    stateReader?.foregroundApp = packageName.toString()
  }

  /** Whether a notification is being read now. */
  @JvmStatic val isReading: Boolean
    get() = reading?.started == true

  /**
   * Reads [notification], posted by [event]'s app, as the settings say, including what happens
   * while the screen is [touching] and while Do Not Disturb, [dnd], is on. Returns
   * false when it is left to the screen reader's usual speech: for calls, and when Meridian isn't
   * running.
   */
  @JvmStatic
  @MainThread
  fun handle(event: AccessibilityEvent, notification: Notification, touching: Boolean, dnd: Boolean): Boolean {
    val packageName = event.packageName?.toString() ?: return false
    if (readsFromListener() && notification.category != Notification.CATEGORY_CALL) {
      // The listener has the whole notification; the event may have only its public version.
      LogUtils.d(TAG, "Leaving a notification of %s to the listener", packageName)
      return true
    }
    noteEvent(packageName, notification)
    return handle(packageName, event, notification, touching, dnd)
  }

  private val recentToasts = ArrayDeque<Pair<String, Long>>()

  private fun toastKey(packageName: String, text: String): String = "$packageName\u0000$text"

  private fun pruneRecentToasts(nowMs: Long) {
    while (recentToasts.isNotEmpty() && nowMs - recentToasts.first().second >= TOAST_DEDUPE_MS) {
      recentToasts.removeFirst()
    }
  }

  @VisibleForTesting
  internal fun isDuplicateToast(packageName: String, text: String, nowMs: Long): Boolean =
    synchronized(recentToasts) {
      pruneRecentToasts(nowMs)
      val key = toastKey(packageName, text)
      recentToasts.any { it.first == key }
    }

  @VisibleForTesting
  internal fun recordRecentToast(packageName: String, text: String, nowMs: Long) {
    synchronized(recentToasts) {
      pruneRecentToasts(nowMs)
      while (recentToasts.size >= MAX_RECENT_TOASTS) {
        recentToasts.removeFirst()
      }
      recentToasts.addLast(toastKey(packageName, text) to nowMs)
    }
  }

  @VisibleForTesting
  internal fun clearRecentToasts() {
    synchronized(recentToasts) {
      recentToasts.clear()
    }
  }

  @JvmStatic
  fun announceOwnToast(context: Context, text: CharSequence): Boolean {
    val cleanText = text.toString().trim()
    if (cleanText.isEmpty()) return false
    if (Looper.myLooper() != Looper.getMainLooper()) {
      if (!TalkBackService.isServiceActive() || this.context == null || feedback == null) {
        return false
      }
      val app = context.applicationContext
      handler.post { announceOwnToast(app, cleanText) }
      return true
    }
    val appContext = this.context ?: return false
    if (!TalkBackService.isServiceActive() || feedback == null) return false
    val pkg = context.packageName
    val nowWall = System.currentTimeMillis()
    recordRecentToast(pkg, cleanText, SystemClock.uptimeMillis())
    val settings = settings(appContext)
    val info =
      NotificationInfo(
        packageName = pkg,
        appName = appName(appContext, pkg),
        text = cleanText,
        postedAtMillis = nowWall,
      )
    val decision = Decision(Outcome.READ, cleanText)
    if (settings.history) {
      NotificationHistory.add(
        NotificationHistory.Entry(info, nowWall, Outcome.WAITING, cleanText, emptyList())
      )
    }
    val readout =
      Readout(info, decision, cleanText, settings, recorded = settings.history, automatic = false)
    speak(readout)
    return true
  }

  @JvmStatic
  @MainThread
  fun handleToast(
    event: AccessibilityEvent,
    text: CharSequence,
    touching: Boolean,
    dnd: Boolean,
  ): Boolean {
    val appContext = this.context ?: return false
    val stateReader = this.stateReader ?: return false
    if (!TalkBackService.isServiceActive() || feedback == null) return false
    val cleanText = text.toString().trim()
    if (cleanText.isEmpty()) return true
    val packageName = event.packageName?.toString().orEmpty()
    val nowUptime = SystemClock.uptimeMillis()
    if (isDuplicateToast(packageName, cleanText, nowUptime)) return true
    if (packageName == appContext.packageName) {
      announceOwnToast(appContext, cleanText)
      return true
    }
    recordRecentToast(packageName, cleanText, nowUptime)
    val nowWall = System.currentTimeMillis()
    val settings = settings(appContext)
    val info =
      NotificationInfo(
        packageName = packageName,
        appName = appName(appContext, packageName),
        text = cleanText,
        postedAtMillis = nowWall,
      )
    if (!settings.enabled) {
      if (settings.history) {
        NotificationHistory.add(
          NotificationHistory.Entry(info, nowWall, Outcome.SPEECH_OFF, cleanText, emptyList())
        )
      }
      return true
    }
    val touchBehavior = settings.touch
    if (touching && touchBehavior == TouchBehavior.SKIP) {
      if (settings.history) {
        NotificationHistory.add(
          NotificationHistory.Entry(info, nowWall, Outcome.TOUCHING, cleanText, emptyList())
        )
      }
      return true
    }
    if (dnd && settings.dnd == DndMode.NONE) {
      if (settings.history) {
        NotificationHistory.add(
          NotificationHistory.Entry(info, nowWall, Outcome.DO_NOT_DISTURB, cleanText, emptyList())
        )
      }
      return true
    }
    val time = DateTimeUtils.formatTime(appContext, nowWall)
    val decision = decider.decide(info, settings, stateReader.read(settings), nowWall, "", time)
    var spokenText: CharSequence = decision.text
    if (decision.read) {
      Scripts.rewriteSpeech(
          AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED, event, null, spokenText)
        ?.let { spokenText = it }
    }
    if (settings.history) {
      val outcome =
        when {
          !decision.read -> decision.outcome
          spokenText.isBlank() -> Outcome.EMPTY
          else -> Outcome.WAITING
        }
      NotificationHistory.add(
        NotificationHistory.Entry(info, nowWall, outcome, spokenText.toString(), decision.rules)
      )
    }
    if (!decision.read || spokenText.isBlank()) return true
    if (!decision.priority && FullScreenMonitor.shouldDeferRegularNotifications(appContext)) {
      return true
    }
    val hold = touching && touchBehavior == TouchBehavior.AFTER_TOUCH
    val readout = Readout(info, decision, spokenText, settings, recorded = settings.history)
    val next = { if (hold) holdForTouch(readout) else schedule(readout) }
    val translated = {
      if (decision.private) {
        readout.translationChecked = true
        next()
      } else {
        translate(appContext, readout, next)
      }
    }
    if (settings.detectLanguage && !decision.private) {
      detectLanguage(appContext, readout) { translated() }
    } else {
      translated()
    }
    return true
  }

  @JvmStatic
  fun speechEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getSharedPreferences(context).getBoolean(
      NotificationSettings.Companion.Keys.ENABLED,
      context.resources.getBoolean(R.bool.pref_speak_notifications_default),
    )

  /**
   * Whether notifications are read as the notification listener receives them, rather than from
   * their accessibility events: while the device is locked, when Android puts only a private
   * notification's public version in the event, which many apps leave out, so the event has no
   * notification at all.
   */
  @JvmStatic
  fun readsFromListener(): Boolean {
    val context = context ?: return false
    return NotificationListService.instance != null &&
      context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
  }

  /**
   * Handles a notification of [packageName], from its accessibility [event], or from the
   * notification listener when Android sent no event for it.
   */
  private fun handle(
    packageName: String,
    event: AccessibilityEvent?,
    notification: Notification,
    touching: Boolean,
    dnd: Boolean,
    maskSms: Boolean = false,
  ): Boolean {
    val context = context ?: return false
    if (stateReader == null) return false
    if (notification.category == Notification.CATEGORY_CALL) return false
    if (NotificationInfo.isSamsungPlaceholder(packageName, notification)) return true
    val touchBehavior = settings(context).touch
    if (touching && touchBehavior == TouchBehavior.SKIP) {
      noteUnread(packageName, notification, Outcome.TOUCHING, maskSms)
      return true
    }
    // Read right away, or held until the touch ends.
    val hold = touching && touchBehavior == TouchBehavior.AFTER_TOUCH
    if (dnd) {
      when (settings(context).dnd) {
        DndMode.ALL -> {}
        DndMode.NONE -> {
          noteUnread(packageName, notification, Outcome.DO_NOT_DISTURB, maskSms)
          return true
        }
        DndMode.ALLOWED -> {
          // The event is used after it is handled.
          @Suppress("DEPRECATION") val copy = event?.let { AccessibilityEvent.obtain(it) }
          whenDndDecided(packageName, notification, 1) { allowed ->
            if (allowed) read(packageName, copy, notification, hold, maskSms)
            else noteUnread(packageName, notification, Outcome.DO_NOT_DISTURB, maskSms)
          }
          return true
        }
      }
    }
    read(packageName, event, notification, hold, maskSms)
    return true
  }

  /** Notifications that came as accessibility events lately, as [eventKey]s, and when. */
  private val recentEvents = ArrayDeque<Pair<String, Long>>()

  private fun eventKey(packageName: String, notification: Notification): String =
    "$packageName|${notification.`when`}|${notification.extras?.getCharSequence(Notification.EXTRA_TITLE)}"

  private fun noteEvent(packageName: String, notification: Notification) {
    val now = SystemClock.uptimeMillis()
    while (recentEvents.isNotEmpty() && now - recentEvents.first().second > EVENT_MEMORY_MS) {
      recentEvents.removeFirst()
    }
    while (recentEvents.size >= MAX_RECENT_EVENTS) recentEvents.removeFirst()
    recentEvents.addLast(eventKey(packageName, notification) to now)
  }

  /**
   * A new notification, or one whose text changed, that the notification listener received.
   * Android sends screen readers no accessibility event for a notification that Do Not Disturb
   * holds back, or for an update posted to alert only once, such as a camera app's latest motion
   * alert replacing the one before. If no event comes for it within [EVENT_WAIT_MS], it is handled
   * as an event would be. Progress and ongoing notifications are left out, as their text changes
   * as they run. [importance] is its channel's.
   */
  @JvmStatic
  @MainThread
  fun onListenerPosted(packageName: String, notification: Notification, importance: Int) {
    if (!TalkBackService.isServiceActive()) return
    val context = context ?: return
    val own = packageName == context.packageName
    if (!NotificationListenerPolicy.accepts(own, notification, importance) || !settings(context).enabled) return
    // The only admitted self-posts are incoming Store SMS. Never expand their private content
    // merely because the user unlocked during the listener or Do Not Disturb wait.
    val maskSms = own && smsLocked(context)
    val key = eventKey(packageName, notification)
    val epoch = translationEpoch
    val delayMs = if (readsFromListener()) 0L else EVENT_WAIT_MS
    handler.postAtTime(
      {
        if (epoch != translationEpoch || this.context == null || !TalkBackService.isServiceActive()) {
          return@postAtTime
        }
        val seen = recentEvents.any { it.first == key }
        if (NotificationListenerPolicy.shouldHandle(own, seen, readsFromListener())) {
          LogUtils.d(TAG, "No accessibility event for a notification of %s; handling it", packageName)
          val dnd = SettingsUtils.getDoNotDisturbState(context) > 0
          handle(packageName, null, notification, touching = isTouching(), dnd = dnd, maskSms = maskSms)
        }
      },
      LISTENER_POST_TOKEN,
      SystemClock.uptimeMillis() + delayMs,
    )
  }

  /**
   * Tells [then] whether Do Not Disturb lets [notification] through. The listener can have the
   * notification's ranking a moment after the accessibility event, so it is asked again a few
   * times. Without notification access, nothing is let through.
   */
  private fun whenDndDecided(packageName: String, notification: Notification, attempt: Int, then: (Boolean) -> Unit) {
    val listener = NotificationListService.instance
    val allowed = listener?.matchesInterruptionFilter(packageName, notification)
    if (listener == null || allowed != null || attempt >= DND_CHECKS) {
      LogUtils.d(TAG, "Do Not Disturb lets a notification of %s through: %s", packageName, allowed)
      then(allowed == true)
      return
    }
    handler.postAtTime(
      { whenDndDecided(packageName, notification, attempt + 1, then) },
      DND_TOKEN,
      SystemClock.uptimeMillis() + DND_CHECK_MS,
    )
  }

  /** Called when a touch of the screen ends, to read the notifications that arrived during it. */
  @JvmStatic
  @MainThread
  fun onTouchEnded() {
    if (heldForTouch.isEmpty()) return
    handler.removeCallbacks(releaseHeld)
    handler.postDelayed(releaseHeld, AFTER_TOUCH_MS)
  }

  private fun releaseTouchHeld() {
    handler.removeCallbacks(releaseHeld)
    val held = heldForTouch.toList()
    heldForTouch.clear()
    LogUtils.d(TAG, "Reading %d notifications held while the screen was touched", held.size)
    held.forEach { schedule(it) }
  }

  private fun read(
    packageName: String,
    event: AccessibilityEvent?,
    notification: Notification,
    holdForTouch: Boolean,
    maskSms: Boolean,
  ) {
    val context = context ?: return
    val stateReader = stateReader ?: return
    val settings = settings(context)
    val sms = packageName == context.packageName && NotificationListenerPolicy.isIncomingSms(notification)
    val redact = maskSms || (sms && smsLocked(context))
    val original = NotificationInfo.from(packageName, appName(context, packageName), notification)
    val categoryName =
      EventTypeNotificationStateChangedFeedbackRule.getNotificationCategoryStateText(context, notification)
        .toString()
    val time = DateTimeUtils.formatTime(context, original.postedAtMillis.takeIf { it > 0 } ?: System.currentTimeMillis())
    // Keep normal word/rule/duplicate checks on the original, but expose no private SMS fields
    // to history, scripts, translation, or speech on the lock screen.
    val result =
      decider.decide(original, settings, stateReader.read(settings), System.currentTimeMillis(), categoryName, time)
    val info = if (redact) NotificationListenerPolicy.redact(original) else original
    val decision =
      if (redact) {
        val label = if (result.private) info.appName else categoryName.ifBlank { info.appName }
        NotificationListenerPolicy.redact(result, notification.visibility, label)
      } else result
    var text: CharSequence = decision.text
    if (decision.read && !redact) {
      // Scripts that change spoken notifications see the text the settings made, also for one
      // from the notification listener, which comes without an event.
      @Suppress("DEPRECATION")
      val scriptEvent =
        event
          ?: AccessibilityEvent.obtain(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED).apply {
            setPackageName(packageName)
            className = Notification::class.java.name
            parcelableData = notification
            notification.extras?.getCharSequence(Notification.EXTRA_TEXT)?.let { this.text.add(it) }
          }
      Scripts.rewriteSpeech(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED, scriptEvent, null, text)
        ?.let { text = it }
    }
    if (settings.history) {
      val outcome =
        when {
          !decision.read -> decision.outcome
          text.isBlank() -> Outcome.EMPTY
          else -> Outcome.WAITING
        }
      NotificationHistory.add(
        NotificationHistory.Entry(info, System.currentTimeMillis(), outcome, text.toString(), decision.rules)
      )
    }
    if (!decision.read || text.isBlank()) {
      LogUtils.d(TAG, "Not reading a notification of %s: %s", packageName, decision.outcome)
      return
    }
    if (!decision.priority && FullScreenMonitor.shouldDeferRegularNotifications(context)) {
      return
    }
    val readout = Readout(info, decision, text, settings, requiresUnlock = sms && !redact)
    val next = { if (holdForTouch) holdForTouch(readout) else schedule(readout) }

    val translated = {
      if (decision.private) {
        readout.translationChecked = true
        next()
      } else translate(context, readout, next)
    }
    if (settings.detectLanguage && !decision.private) {
      detectLanguage(context, readout) { translated() }
    } else {
      translated()
    }
  }

  private fun translate(context: Context, readout: Readout, next: () -> Unit) {
    if (!AutomaticTranslation.translatesNotifications()) return next()
    val original = readout.text
    val epoch = translationEpoch
    AutomaticTranslation.translate(original) { text ->
      if (epoch != translationEpoch || this.context == null || !TalkBackService.isServiceActive()) {
        readout.cancelled = true
        readout.done = true
        record(readout, Outcome.CANCELLED)
        return@translate
      }
      readout.translationChecked = true
      readout.translated = text !== original
      readout.text = text
      next()
    }
  }

  private fun holdForTouch(readout: Readout) {
    while (heldForTouch.size >= MAX_WAITING) record(heldForTouch.removeAt(0), Outcome.TOO_MANY)
    if (!isTouching()) {
      // The touch ended while the language, a translation or Do Not Disturb was looked up.
      handler.removeCallbacks(releaseHeld)
      handler.postDelayed(releaseHeld, AFTER_TOUCH_MS)
    } else if (heldForTouch.isEmpty()) {
      handler.postDelayed(releaseHeld, TOUCH_WAIT_MS)
    }
    heldForTouch += readout
    LogUtils.d(TAG, "Holding a notification of %s until the touch ends", readout.info.packageName)
  }

  /**
   * Records in the history a notification that Meridian left unread before the settings were
   * applied, such as one that arrived while Do Not Disturb was on.
   */
  @JvmStatic
  @MainThread
  fun noteUnread(event: AccessibilityEvent, notification: Notification, outcome: Outcome) {
    val packageName = event.packageName?.toString() ?: return
    noteUnread(packageName, notification, outcome)
  }

  private fun smsLocked(context: Context): Boolean =
    !ScreenState.isOn(context) ||
      context.getSystemService(KeyguardManager::class.java)?.let { it.isDeviceLocked || it.isKeyguardLocked } != false

  private fun noteUnread(
    packageName: String,
    notification: Notification,
    outcome: Outcome,
    maskSms: Boolean = false,
  ) {
    val context = context ?: return
    if (notification.category == Notification.CATEGORY_CALL || !settings(context).history) return
    val original = NotificationInfo.from(packageName, appName(context, packageName), notification)
    val redact = maskSms || (packageName == context.packageName &&
      NotificationListenerPolicy.isIncomingSms(notification) && smsLocked(context))
    val info = if (redact) NotificationListenerPolicy.redact(original) else original
    NotificationHistory.add(NotificationHistory.Entry(info, System.currentTimeMillis(), outcome, info.content, emptyList()))
  }

  private fun isSpeakingNotification(): Boolean {
    if (reading != null || queued.isNotEmpty() || voices.values.any { it.isBusy }) {
      return true
    }
    if (summarySpeaking) {
      if (isSandFlySpeaking()) return true
      summarySpeaking = false
    }
    return false
  }

  /** Reads every notification in the shade, or stops if notification speech is active. */
  @JvmStatic
  @MainThread
  fun readSummary(): Boolean {
    val context = context ?: return false
    if (isSpeakingNotification()) {
      stop()
      return true
    }
    val selected = settings(context)
    summaryVoiceKey = voiceCacheKey(selected.voiceProfile, selected.audioStream)
    summarySpeaking = true
    SpokenSchedules.readSummary(context) { text, interrupt -> announce(text, interrupt) }
    return true
  }

  /**
   * Turns notification speech on or off, or the other way when [on] is null, and says which.
   * Returns the new state.
   */
  @JvmStatic
  @MainThread
  fun setSpeechOn(context: Context, on: Boolean?, announce: Boolean): Boolean {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val key = NotificationSettings.Companion.Keys.ENABLED
    val now = on ?: !prefs.getBoolean(key, true)
    prefs.edit().putBoolean(key, now).apply()
    if (!now) stop()
    if (announce) {
      feedback?.returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.speech(
          context.getString(if (now) R.string.notification_speech_now_on else R.string.notification_speech_now_off),
          SpeakOptions.create()
            .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
            .setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK_ALL),
        ),
      )
    }
    return now
  }

  /** Says again the last notification that was read, or stops if notification speech is active. */
  @JvmStatic
  @MainThread
  fun readLastAgain(): Boolean {
    if (isSpeakingNotification()) {
      stop()
      return true
    }
    val entry = NotificationHistory.lastRead() ?: return false
    val context = context ?: return false
    val settings = settings(context)
    val voiceProfile = settings.app(entry.info.packageName).voiceProfile
    speak(
      Readout(
        entry.info,
        Decision(Outcome.READ, entry.spoken, voiceProfile = voiceProfile,
          audioStream = settings.app(entry.info.packageName).audioStream),
        entry.spoken,
        settings,
        recorded = false,
        automatic = false,
      ),
      repeat = true,
    )
    return true
  }

  /** Stops the notification being read, and those waiting to be. */
  @JvmStatic
  @MainThread
  fun stop() {
    translationEpoch++
    val current = reading
    LogUtils.d(TAG, "Stopping notification speech")
    cancelAll()
    if (current != null) record(current, Outcome.STOPPED)
    summarySpeaking = false
    summaryVoiceKey = ""
    SpokenSchedules.cancelSummary()
    stopSpeech?.run()
    voices.values.forEach { it.stop() }
  }

  @JvmStatic
  @MainThread
  fun onVoiceInputStarted() {
    translationEpoch++
    val handed = listOfNotNull(reading) + queued
    if (handed.isEmpty()) return
    LogUtils.d(TAG, "Voice input started; silencing %d notifications", handed.size)
    handed.forEach {
      it.silenced = true
      it.cancelled = true
    }
    voices.values.forEach { it.stop() }
    stopSpeech?.run()
    handed.forEach { onDone(it, SpeechController.STATUS_INTERRUPTED) }
  }

  /**
   * Called when a notification goes away: a notification being read that the user dismissed, or
   * that its app took back, stops when the settings say so.
   */
  @JvmStatic
  @MainThread
  fun onNotificationRemoved(packageName: String, postedAtMillis: Long, title: String, reason: Int) {
    val context = context ?: return
    val settings = settings(context)
    val byUser =
      reason == NotificationListenerService.REASON_CANCEL ||
        reason == NotificationListenerService.REASON_CLICK ||
        reason == NotificationListenerService.REASON_CANCEL_ALL ||
        (settings.watchDismissStops && reason == NotificationListenerService.REASON_LISTENER_CANCEL)
    val byApp = reason == NotificationListenerService.REASON_APP_CANCEL
    val stops = (byUser && settings.dismissStops) || (byApp && settings.appCancelStops)
    if (!stops) return
    fun matches(readout: Readout) =
      readout.info.packageName == packageName &&
        readout.info.postedAtMillis == postedAtMillis &&
        (title.isEmpty() || readout.info.title == title)
    waiting.filter(::matches).forEach { cancel(it) }
    heldForVoice.filter(::matches).forEach {
      heldForVoice.remove(it)
      record(it, Outcome.CANCELLED)
    }
    heldForSpeech.filter(::matches).forEach {
      heldForSpeech.remove(it)
      record(it, Outcome.CANCELLED)
    }
    queued.filter(::matches).forEach(::stopOne)
    repeating.removeAll(::matches)
    // Only the notification that went; the others waiting are still read.
    reading?.takeIf(::matches)?.let {
      record(it, Outcome.STOPPED)
      stopOne(it)
    }
  }

  @JvmStatic
  @MainThread
  fun onUserAction() {
    stopSummaryInVoice()
    val handed = (listOfNotNull(reading) + queued).filter { it.voiceKey.isNotEmpty() }
    if (handed.isEmpty()) return
    LogUtils.d(TAG, "User action; stopping %d notifications in voice profiles", handed.size)
    handed.forEach { stopOne(it) }
  }

  /**
   * Stops a summary being read in a voice profile's engine. The summary isn't a readout, and the
   * engine isn't Meridian's speech, so nothing else stops it.
   */
  private fun stopSummaryInVoice() {
    val voice = voices[summaryVoiceKey]?.takeIf { it.isBusy } ?: return
    LogUtils.d(TAG, "User action; stopping the summary in a voice profile")
    SpokenSchedules.cancelSummary()
    handler.removeCallbacksAndMessages(QUIET_TOKEN)
    voice.stop()
    summarySpeaking = false
    summaryVoiceKey = ""
  }

  /** Stops [readout] alone, waiting in speech or being read, and goes on with the others. */
  private fun stopOne(readout: Readout) {
    readout.cancelled = true
    heldForSpeech.remove(readout)
    if (readout.voiceKey.isEmpty()) {
      readout.speechAction?.let { stopSpeechItem?.invoke(it) }
    } else {
      // One the engine hasn't been given yet ends when it would be given.
      readout.voiceListener?.let { voices[readout.voiceKey]?.stop(it) }
    }
  }

  /**
   * Stops reading when both volume keys are pressed together, if the settings say so. Returns
   * whether [event] was used.
   */
  @JvmStatic
  @MainThread
  fun onKeyEvent(event: KeyEvent): Boolean {
    val keyCode = event.keyCode
    if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
    if (event.action == KeyEvent.ACTION_UP) {
      if (SystemClock.uptimeMillis() > swallowVolumeUpsUntil) swallowVolumeUps.clear()
      return swallowVolumeUps.remove(keyCode)
    }
    if (event.repeatCount > 0 || !isReading) return false
    val context = context ?: return false
    if (!SharedPreferencesUtils.getSharedPreferences(context)
        .getBoolean(NotificationSettings.Companion.Keys.VOLUME_KEYS, false)) {
      return false
    }
    val now = SystemClock.uptimeMillis()
    val other: Long
    if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
      volumeUpDownAt = now
      other = volumeDownDownAt
    } else {
      volumeDownDownAt = now
      other = volumeUpDownAt
    }
    if (now - other < VOLUME_KEY_PAIR_MS) {
      volumeUpDownAt = 0
      volumeDownDownAt = 0
      // Both keys' ups follow.
      swallowVolumeUps.clear()
      swallowVolumeUps += listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)
      swallowVolumeUpsUntil = now + VOLUME_UP_WAIT_MS
      stop()
      return true
    }
    return false
  }

  private fun schedule(readout: Readout) {
    val delay = readout.settings.delaySeconds * 1000L
    if (delay <= 0) {
      speak(readout)
      return
    }
    while (waiting.size >= MAX_WAITING) cancel(waiting.first(), Outcome.TOO_MANY)
    waiting += readout
    handler.postDelayed(readout.speak, delay)
  }

  private fun relocked(readout: Readout): Boolean =
    readout.requiresUnlock && context?.let { smsLocked(it) } != false

  private fun speak(readout: Readout, repeat: Boolean = false) {
    waiting.remove(readout)
    heldForSpeech.remove(readout)
    if (readout.cancelled || !TalkBackService.isServiceActive()) return
    // The phone can relock while speech is waiting for a touch, a delay or another voice.
    if (relocked(readout)) {
      readout.cancelled = true
      record(readout, Outcome.LOCKED)
      return
    }
    if (readout.automatic && context?.let { settings(it).enabled } != true) {
      readout.cancelled = true
      record(readout, Outcome.SPEECH_OFF)
      return
    }
    val feedback = feedback ?: return
    val settings = readout.settings
    val profileId = readout.decision.voiceProfile ?: settings.voiceProfile
    val stream = readout.decision.audioStream ?: settings.audioStream
    val voice = voiceFor(profileId, stream)
    readout.voiceKey = if (voice == null) "" else voiceCacheKey(profileId, stream)
    // Meridian is reading something that is not a notification. What happens then is a setting
    // of its own; a priority notification does not override it.
    val waitsForReading =
      readout.automatic && !repeat && settings.busyBehavior == BusyBehavior.AFTER
    if (readout.automatic && !repeat && reading == null && isSandFlySpeaking()) {
      if (settings.busyBehavior == BusyBehavior.SKIP) {
        LogUtils.d(TAG, "Not reading a notification while SandFly is reading something else")
        record(readout, Outcome.BUSY)
        return
      }
      if (waitsForReading && voice == null) {
        LogUtils.d(
          TAG,
          "Holding a notification of %s until SandFly finishes reading",
          readout.info.packageName,
        )
        queued.remove(readout)
        while (heldForSpeech.size >= MAX_WAITING) record(heldForSpeech.removeAt(0), Outcome.TOO_MANY)
        heldForSpeech += readout
        watchSpeech()
        return
      }
    }
    // Another voice reading, or about to, would talk over this one.
    val others = (listOfNotNull(reading) + queued).filter { !it.cancelled && it.voiceKey != readout.voiceKey }
    val busy = reading != null || others.isNotEmpty()
    var flags = 0
    var interrupt = false
    if (busy && !repeat) {
      interrupt = readout.decision.priority || settings.queueBehavior == QueueBehavior.INTERRUPT
      if (!interrupt && settings.queueBehavior == QueueBehavior.SKIP) {
        LogUtils.d(TAG, "Not reading a notification while another is read")
        record(readout, Outcome.BUSY)
        return
      }
      if (interrupt) {
        flags =
          FeedbackItem.FLAG_CLEAR_QUEUED_UTTERANCES_WITH_SAME_UTTERANCE_GROUP or
            FeedbackItem.FLAG_INTERRUPT_CURRENT_UTTERANCE_WITH_SAME_UTTERANCE_GROUP
      }
    }
    if (others.isNotEmpty()) {
      if (!interrupt) {
        LogUtils.d(TAG, "Holding a notification of %s until another voice finishes", readout.info.packageName)
        while (heldForVoice.size >= MAX_WAITING) record(heldForVoice.removeAt(0), Outcome.TOO_MANY)
        heldForVoice += readout
        return
      }
      // Queued first: stopping them ends them at once, and what they held back would go ahead.
      queued += readout
      readout.handedAt = SystemClock.uptimeMillis()
      for (key in others.map { it.voiceKey }.toSet()) {
        if (key.isEmpty()) stopSpeech?.run() else voices[key]?.stop()
      }
    }
    // Meridian's speech is silenced while audio plays, unless it is told otherwise.
    val overMedia = settings.media != MediaBehavior.SKIP
    if (overMedia) flags = flags or FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE
    val duringCalls = settings.duringCalls
    if (duringCalls) flags = flags or FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_PHONE_CALL_ACTIVE
    if (readout !in queued) {
      queued += readout
      readout.handedAt = SystemClock.uptimeMillis()
    }
    watchSpeech()
    if (voice != null && !isSilenced(overMedia, duringCalls)) {
      if (settings.soundBefore) feedback.returnFeedback(EVENT_ID_UNTRACKED, Feedback.sound(R.raw.notification_before))
      whenSandFlyIsQuiet(SystemClock.uptimeMillis(), waitsForReading) {
        if (readout.cancelled || relocked(readout) || isSilenced(overMedia, duringCalls)) {
          if (!readout.cancelled) readout.silenced = true
          onDone(readout, SpeechController.STATUS_INTERRUPTED)
          return@whenSandFlyIsQuiet
        }
        voice.speak(
          if (readout.translated) readout.text.toString() else readout.text,
          flush = interrupt,
          locale = if (readout.translated) null else localeOf(readout.text),
          listener =
            object : NotificationVoice.Listener {
              init {
                readout.voiceListener = this
              }

              override fun onStart() = onStarted(readout)

              override fun onDone(spoken: Boolean) =
                onDone(readout, if (spoken) SpeechController.STATUS_SPOKEN else SpeechController.STATUS_INTERRUPTED)

              override fun onUnavailable() {
                if (readout.cancelled) {
                  onDone(readout, SpeechController.STATUS_INTERRUPTED)
                  return
                }
                LogUtils.e(TAG, "Reading a notification of %s in SandFly's voice", readout.info.packageName)
                readout.fellBack = true
                readout.voiceKey = ""
                readout.handedAt = SystemClock.uptimeMillis()
                speakInSandFlyVoice(readout, flags, sound = false)
              }
            },
        )
      }
      return
    }
    speakInSandFlyVoice(readout, flags, sound = settings.soundBefore)
  }

  /**
   * Hands [readout], queued, to Meridian's speech with [flags], after a chime if [sound]. While
   * speech is silenced, such as during a call, it ends unread: Meridian's speech would drop it
   * without saying it ended, and it would hold back the notifications for other voices.
   */
  private fun speakInSandFlyVoice(readout: Readout, flags: Int, sound: Boolean) {
    val feedback = feedback ?: return
    val settings = readout.settings
    if (relocked(readout) || isSilenced(settings.media != MediaBehavior.SKIP, settings.duringCalls)) {
      LogUtils.d(TAG, "Not reading a notification of %s while speech is silenced", readout.info.packageName)
      readout.silenced = true
      onDone(readout, SpeechController.STATUS_INTERRUPTED)
      return
    }
    val options =
      SpeakOptions.create()
        .setQueueMode(SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH)
        .setFlags(flags)
        .setUtteranceGroup(SpeechController.UTTERANCE_GROUP_NOTIFICATIONS)
        .setStartingAction { onStarted(readout) }
        .setCompletedAction(
          SpeechController.UtteranceCompleteRunnable { status -> onDone(readout, status) }
            .also { readout.speechAction = it }
        )
    if (readout.translationChecked) options.setSpeechParams(AutomaticTranslation.untranslated())
    options.setSpeechParams(speechParams(
      options.mSpeechParams,
      readout.decision.voiceProfile ?: settings.voiceProfile,
      readout.decision.audioStream ?: settings.audioStream,
    ))
    val speech = Feedback.speech(readout.text, options)
    if (sound) speech.sound(R.raw.notification_before)
    // Nothing is said while Meridian is paused.
    if (!feedback.returnFeedback(EVENT_ID_UNTRACKED, speech)) {
      LogUtils.d(TAG, "Not reading a notification of %s: SandFly's speech didn't take it", readout.info.packageName)
      readout.silenced = true
      onDone(readout, SpeechController.STATUS_INTERRUPTED)
    }
  }

  private fun onStarted(readout: Readout) {
    if (readout.done) return
    if (readout.cancelled) {
      // Dismissed after it was handed to speech. Meridian's speech is starting it, so it's stopped
      // once that is done.
      if (readout.voiceKey.isEmpty()) handler.post { stopOne(readout) } else stopOne(readout)
      return
    }
    queued.remove(readout)
    LogUtils.d(TAG, "Reading a notification of %s", readout.info.packageName)
    reading = readout
    readout.started = true
    watchSpeech()
    record(readout, if (readout.fellBack) Outcome.READ_IN_SANDFLY_VOICE else Outcome.READ)
    decider.markSpoken(readout.info.packageName, readout.decision, System.currentTimeMillis())
    val settings = readout.settings
    sensors?.start(settings)
    handler.removeCallbacks(stopAfterLimit)
    if (readout.decision.maxSeconds > 0) {
      handler.postDelayed(stopAfterLimit, readout.decision.maxSeconds * 1000L)
    }
    if (settings.media == MediaBehavior.PAUSE) requestFocus()
  }

  private fun onDone(readout: Readout, status: Int) {
    if (!readout.done && !readout.started) {
      val silenced = readout.silenced || status == SpeechController.STATUS_SPOKEN
      record(readout, if (silenced) Outcome.SILENCED else Outcome.CANCELLED)
    }
    readout.done = true
    queued.remove(readout)
    if (reading === readout) {
      reading = null
      sensors?.stop()
      handler.removeCallbacks(stopAfterLimit)
      abandonFocus()
    }
    releaseHeldForVoice()
    releaseHeldForSpeech()
    val context = context ?: return
    val minutes = readout.settings.repeatMinutes
    if (status == SpeechController.STATUS_SPOKEN && readout.started && !readout.cancelled && minutes > 0 &&
      !ScreenState.isOn(context) && repeating.none { it.info === readout.info }) {
      repeating += readout
      while (repeating.size > MAX_REPEATING) repeating.removeAt(0)
      handler.removeCallbacks(repeat)
      handler.postDelayed(repeat, minutes * 60_000L)
    }
  }

  /** Called when Meridian's main speech finishes or pauses so held notifications start immediately. */
  @JvmStatic
  @MainThread
  fun onSandFlySpeechIdle() {
    if (heldForSpeech.isEmpty()) return
    releaseHeldForSpeech()
  }

  private fun watchSpeech() {
    handler.removeCallbacks(checkSpeech)
    if (reading != null || queued.isNotEmpty() || heldForSpeech.isNotEmpty()) {
      val delay = if (heldForSpeech.isNotEmpty()) HELD_SPEECH_CHECK_MS else SPEECH_CHECK_MS
      handler.postDelayed(checkSpeech, delay)
    }
  }

  private fun checkSpeech() {
    val now = SystemClock.uptimeMillis()
    reading?.takeIf { it.voiceKey.isEmpty() }?.let { readout ->
      if (isSandFlySpeaking()) {
        readout.quietSince = 0L
      } else if (readout.quietSince == 0L) {
        readout.quietSince = now
      } else if (now - readout.quietSince >= SPEECH_QUIET_MS) {
        LogUtils.e(TAG, "SandFly's speech stopped reading a notification of %s without ending it", readout.info.packageName)
        onDone(readout, SpeechController.STATUS_INTERRUPTED)
      }
    }
    if (reading == null) {
      queued
        .filter {
          now - it.handedAt >= START_WAIT_MS &&
            !(it.settings.busyBehavior == BusyBehavior.AFTER && isSandFlySpeaking())
        }
        .forEach { readout ->
          if (readout.done || readout.started) return@forEach
          LogUtils.e(TAG, "A notification of %s didn't start within %d ms", readout.info.packageName, now - readout.handedAt)
          readout.cancelled = true
          onDone(readout, SpeechController.STATUS_INTERRUPTED)
        }
    }
    releaseHeldForSpeech()
    watchSpeech()
  }

  /**
   * Says [text] in the notification voice, or Meridian's when there is none: summaries and time
   * announcements.
   */
  /** Reads spoken-clock announcements with their own selected profile and audio stream. */
  private fun announceTimer(text: CharSequence, interrupt: Boolean) {
    val ctx = context ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(ctx)
    announceTimerVoice(
      text,
      interrupt,
      com.google.android.accessibility.talkback.timer.TimerSpeechSettings.profileId(prefs),
      com.google.android.accessibility.talkback.timer.TimerSpeechSettings.stream(prefs),
    )
  }

  /** Reads stopwatch announcements with the stopwatch's own profile and audio stream. */
  private fun announceStopwatch(text: CharSequence, interrupt: Boolean) {
    val ctx = context ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(ctx)
    announceTimerVoice(
      text,
      interrupt,
      com.google.android.accessibility.talkback.timer.TimerSpeechSettings.stopwatchProfileId(prefs),
      com.google.android.accessibility.talkback.timer.TimerSpeechSettings.stopwatchStream(prefs),
    )
  }

  /** Reads countdown alarm announcements with the alarm's own profile and audio stream. */
  private fun announceCountdown(text: CharSequence, interrupt: Boolean) {
    val ctx = context ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(ctx)
    announceTimerVoice(
      text,
      interrupt,
      com.google.android.accessibility.talkback.timer.TimerSpeechSettings.countdownProfileId(prefs),
      com.google.android.accessibility.talkback.timer.TimerSpeechSettings.countdownStream(prefs),
    )
  }

  private fun announceTimerVoice(
    text: CharSequence,
    interrupt: Boolean,
    profileId: String,
    stream: Int,
  ) {
    if (!TalkBackService.isServiceActive()) return
    val ctx = context ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(ctx)
    if (profileId.isEmpty()) {
      timerVoice?.shutdown()
      timerVoice = null
      timerVoiceKey = ""
      val streamValue = when (stream) {
        AudioManager.STREAM_MUSIC -> "media"
        AudioManager.STREAM_RING -> "ring"
        AudioManager.STREAM_VOICE_CALL -> "call"
        else -> "accessibility"
      }
      announce(text, interrupt, "", streamValue)
      return
    }
    val profile = VoiceProfiles.read(prefs, profileId)
    val key = "${profileId}:${stream}"
    if (timerVoice == null || timerVoiceKey != key) {
      timerVoice?.shutdown()
      timerVoice = NotificationVoice(ctx, stream)
      timerVoiceKey = key
    }
    val selectedVoice = timerVoice ?: return
    if (selectedVoice.currentProfile != profile) selectedVoice.use(profile)
    val settings = settings(ctx)
    val overMedia = settings.media != MediaBehavior.SKIP
    val duringCalls = settings.duringCalls
    whenSandFlyIsQuiet(SystemClock.uptimeMillis(), waitForever = false) {
      if (!isSilenced(overMedia, duringCalls)) {
        selectedVoice.speak(text, interrupt, null, null)
      }
    }
  }

  private fun announce(text: CharSequence, interrupt: Boolean, profileId: String? = null, audioStream: String? = null) {
    if (!TalkBackService.isServiceActive()) return
    val context = context ?: return
    val settings = settings(context)
    val selectedProfile = profileId ?: settings.voiceProfile
    val selectedStream = audioStream ?: settings.audioStream
    val overMedia = settings.media != MediaBehavior.SKIP
    val duringCalls = settings.duringCalls
    val voice = voiceFor(selectedProfile, selectedStream)
    if (voice != null && !isSilenced(overMedia, duringCalls)) {
      whenSandFlyIsQuiet(SystemClock.uptimeMillis(), waitForever = false) {
        if (isSilenced(overMedia, duringCalls)) return@whenSandFlyIsQuiet
        voice.speak(text, interrupt, null, null)
      }
      return
    }
    val options =
      SpeakOptions.create()
        .setQueueMode(if (interrupt) SpeechController.QUEUE_MODE_INTERRUPT else SpeechController.QUEUE_MODE_QUEUE)
        .setUtteranceGroup(SpeechController.UTTERANCE_GROUP_NOTIFICATIONS)
        .setFlags(
          (if (overMedia) FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE else 0) or
            (if (duringCalls) FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_PHONE_CALL_ACTIVE else 0) or
            FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP
        )
    options.setSpeechParams(speechParams(options.mSpeechParams, selectedProfile, selectedStream))
    feedback?.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text, options))
  }

  private fun speechParams(original: android.os.Bundle?, profileId: String, stream: String): android.os.Bundle =
    (original?.let { android.os.Bundle(it) } ?: android.os.Bundle()).apply {
      val ctx = context ?: return@apply
      putString(com.google.android.accessibility.utils.output.SpeechControllerImpl.SPEECH_PARAM_AUDIO_STREAM,
        com.google.android.accessibility.utils.output.FailoverTextToSpeech.profileSpeechStream(ctx, profileId, stream))
    }

  private fun voiceCacheKey(id: String, stream: String): String {
    val ctx = context ?: return ""
    val value = com.google.android.accessibility.utils.output.FailoverTextToSpeech.profileSpeechStream(ctx, id, stream)
    return "$id|$value"
  }

  /**
   * The voice of the voice profile [id], or null for Meridian's: when [id] is empty or the profile is
   * gone.
   */
  private fun voiceFor(id: String, stream: String): NotificationVoice? {
    val ctx = context ?: return null
    val prefs = SharedPreferencesUtils.getSharedPreferences(ctx)
    if (id.isEmpty() || id !in VoiceProfiles.ids(prefs)) return null
    val key = voiceCacheKey(id, stream)
    if (key !in voices && voices.size >= MAX_VOICES) {
      val idle = voices.entries.firstOrNull { !it.value.isBusy } ?: return null
      voices.remove(idle.key)?.shutdown()
    }
    val audioStream = com.google.android.accessibility.utils.output.FailoverTextToSpeech.audioStreamForValue(key.substringAfter('|'))
    val voice = voices.getOrPut(key) { NotificationVoice(ctx, audioStream) }
    val profile = VoiceProfiles.read(prefs, id)
    if (voice.currentProfile != profile) voice.use(profile)
    return voice
  }

  /**
   * Sets up, removes or changes the voices of the voice profiles that the settings read notifications
   * with: the one for every notification, and those of apps and rules.
   */
  private fun updateVoices(prefs: SharedPreferences) {
    val context = context ?: return
    val settings = NotificationSettings.read(prefs)
    val ids = VoiceProfiles.ids(prefs)
    val wanted =
      (listOf(settings.voiceProfile) +
          settings.apps.values.mapNotNull { it.voiceProfile } +
          settings.rules.flatMap { rule ->
            rule.actions.filter { it.type == RuleAction.Type.VOICE }.map { it.value }
          })
        .filter { it.isNotEmpty() && it in ids }
        .distinct()
        .take(MAX_VOICES)
    for (key in voices.keys.toList()) {
      val id = key.substringBefore('|')
      val voice = voices[key] ?: continue
      if (id !in wanted) {
        voices.remove(key)?.shutdown()
      } else {
        val profile = VoiceProfiles.read(prefs, id)
        if (voice.currentProfile != profile) voice.use(profile)
      }
    }
  }

  /** Reads the notifications held for another voice, once nothing is read. */
  private fun releaseHeldForVoice() {
    if (reading != null || queued.isNotEmpty() || heldForVoice.isEmpty()) return
    val held = heldForVoice.toList()
    heldForVoice.clear()
    // The first goes to its voice; those for another voice are held again behind it.
    held.forEach { speak(it) }
  }

  /** Reads the notifications held while Meridian was reading something else, once it finishes. */
  private fun releaseHeldForSpeech() {
    if (heldForSpeech.isEmpty() || isSandFlySpeaking()) return
    val held = heldForSpeech.toList()
    heldForSpeech.clear()
    held.forEach { speak(it) }
  }

  /**
   * Runs [then] once Meridian isn't speaking, so another voice doesn't talk over it, or after
   * [QUIET_WAIT_MS] at most. With [waitForever] there is no time limit: [then] runs only once
   * Meridian really has finished.
   */
  private fun whenSandFlyIsQuiet(since: Long, waitForever: Boolean, then: () -> Unit) {
    if (
      !isSandFlySpeaking() ||
        (!waitForever && SystemClock.uptimeMillis() - since >= QUIET_WAIT_MS)
    ) {
      then()
      return
    }
    handler.postAtTime(
      { whenSandFlyIsQuiet(since, waitForever, then) },
      QUIET_TOKEN,
      SystemClock.uptimeMillis() + QUIET_CHECK_MS,
    )
  }

  /** The notification settings, read again only after they change. */
  private fun settings(context: Context): NotificationSettings =
    cachedSettings
      ?: NotificationSettings.read(SharedPreferencesUtils.getSharedPreferences(context)).also { cachedSettings = it }

  /** The language a detected language marked [text] with, or null. */
  private fun localeOf(text: CharSequence): Locale? =
    (text as? Spanned)?.getSpans(0, text.length, LocaleSpan::class.java)?.firstOrNull()?.locale

  private fun cancel(readout: Readout, outcome: Outcome = Outcome.CANCELLED) {
    readout.cancelled = true
    handler.removeCallbacks(readout.speak)
    if (waiting.remove(readout)) record(readout, outcome)
  }

  private fun record(readout: Readout, outcome: Outcome) {
    if (!readout.recorded) return
    LogUtils.d(TAG, "A notification of %s: %s", readout.info.packageName, outcome)
    if (readout.settings.history) NotificationHistory.mark(readout.info, outcome)
  }

  private fun cancelAll() {
    waiting.toList().forEach { cancel(it) }
    queued.forEach { it.cancelled = true }
    queued.clear()
    heldForVoice.forEach { record(it, Outcome.CANCELLED) }
    heldForVoice.clear()
    heldForSpeech.forEach { record(it, Outcome.CANCELLED) }
    heldForSpeech.clear()
    handler.removeCallbacksAndMessages(QUIET_TOKEN)
    handler.removeCallbacksAndMessages(DND_TOKEN)
    handler.removeCallbacksAndMessages(LISTENER_POST_TOKEN)
    handler.removeCallbacksAndMessages(DETECT_LANG_TOKEN)
    heldForTouch.forEach { record(it, Outcome.CANCELLED) }
    heldForTouch.clear()
    handler.removeCallbacks(releaseHeld)
    reading?.cancelled = true
    reading = null
    repeating.clear()
    handler.removeCallbacks(repeat)
    sensors?.stop()
    handler.removeCallbacks(stopAfterLimit)
    handler.removeCallbacks(checkSpeech)
    abandonFocus()
  }

  /** Marks the text with the language it is written in, so it is said in that language. */
  private fun detectLanguage(context: Context, readout: Readout, then: () -> Unit) {
    val identifier =
      languageIdentifier
        ?: try {
          LanguageIdentification.getClient(
              LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.6f).build()
            )
            .also { languageIdentifier = it }
        } catch (e: RuntimeException) {
          LogUtils.w(TAG, "No language identification: %s", e)
          null
        }
    if (identifier == null) {
      then()
      return
    }
    val epoch = translationEpoch
    var done = false
    val finish = Runnable {
      if (!done) {
        done = true
        if (epoch != translationEpoch || this.context == null || readout.cancelled || !TalkBackService.isServiceActive()) {
          readout.cancelled = true
          readout.done = true
          record(readout, Outcome.CANCELLED)
          return@Runnable
        }
        then()
      }
    }
    handler.postAtTime(finish, DETECT_LANG_TOKEN, SystemClock.uptimeMillis() + LANGUAGE_WAIT_MS)
    identifier
      .identifyLanguage(readout.text.toString())
      .addOnSuccessListener { tag ->
        if (!done && epoch == translationEpoch && this.context != null && TalkBackService.isServiceActive() && tag != "und") {
          val locale = Locale.forLanguageTag(tag)
          val current = context.resources.configuration.locales[0]
          if (locale.language != current.language) {
            readout.text =
              SpannableString(readout.text).apply {
                setSpan(LocaleSpan(locale), 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
              }
          }
        }
        handler.removeCallbacks(finish)
        finish.run()
      }
      .addOnFailureListener {
        handler.removeCallbacks(finish)
        finish.run()
      }
  }

  private fun requestFocus() {
    val context = context ?: return
    val audio = context.getSystemService(AudioManager::class.java) ?: return
    val request =
      AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(
          AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        )
        .build()
    if (audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
      focusRequest = request
    }
  }

  private fun abandonFocus() {
    val request = focusRequest ?: return
    focusRequest = null
    context?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(request)
  }

  /** The name of [packageName]'s app, or the package name when it has none. */
  fun appName(context: Context, packageName: String): String {
    appNames.get(packageName)?.let { return it }
    val name =
      try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
      } catch (e: PackageManager.NameNotFoundException) {
        packageName
      }
    appNames.put(packageName, name)
    return name
  }

  /** Whether the screen is on. */
  private object ScreenState {
    fun isOn(context: Context): Boolean =
      context.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
  }
}
