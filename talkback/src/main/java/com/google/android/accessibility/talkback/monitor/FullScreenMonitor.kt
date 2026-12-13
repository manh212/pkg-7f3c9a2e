package com.google.android.accessibility.talkback.monitor

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.notifications.AppMode
import com.google.android.accessibility.talkback.notifications.NotificationSettings
import com.google.android.accessibility.talkback.translation.OfflineTranslator
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import com.google.android.accessibility.utils.output.SpeechControllerImpl
import com.google.android.accessibility.utils.output.VoiceProfiles
import java.util.ArrayDeque
import java.util.Locale

class FullScreenMonitor(
  private val context: Context,
  private val activeRoot: () -> AccessibilityNodeInfo?,
  private val canRead: () -> Boolean,
) {
  companion object {
    const val KEY_APPS = "pref_full_screen_monitor_apps"
    const val KEY_MANUAL = "pref_full_screen_monitor_manual"
    const val KEY_MANUAL_FROM_GESTURE = "pref_full_screen_monitor_manual_from_gesture"
    const val KEY_VOICE_PROFILE = "pref_full_screen_monitor_voice_profile"
    const val KEY_EVENT_VOICE_PROFILE = "pref_full_screen_monitor_event_voice_profile"
    const val KEY_AUDIO_STREAM = "pref_full_screen_monitor_audio_stream"
    const val KEY_FILTER_NOISE = "pref_full_screen_monitor_filter_noise"
    const val KEY_IGNORE_SHORT = "pref_full_screen_monitor_ignore_short"
    const val KEY_CLEAN_AUTHOR = "pref_full_screen_monitor_clean_author"
    const val KEY_READ_JOINER = "pref_full_screen_monitor_read_joiner"
    const val KEY_READ_VIEWERS = "pref_full_screen_monitor_read_viewers"

    private val TIKTOK_PACKAGES = setOf(
      "com.zhiliaoapp.musically",
      "com.ss.android.ugc.trill",
      "com.ss.android.ugc.aweme",
    )
    private val FACEBOOK_PACKAGES = setOf(
      "com.facebook.katana",
      "com.facebook.lite",
    )
    private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    private val LIVE_PACKAGES = TIKTOK_PACKAGES + FACEBOOK_PACKAGES + YOUTUBE_PACKAGE
    private const val COMMENT_SEPARATOR = " đã bình luận: "

    private const val SUBTITLE_DELAY_MS = 60L
    private const val BATCH_DELAY_MS = 180L
    private const val LIVE_IDLE_DELAY_MS = 700L
    private const val STREAMING_TAIL_DELAY_MS = 600L
    private const val TOUCH_DEFER_DELAY_MS = 250L
    private const val TOUCH_YIELD_MAX_MS = 1500L
    private const val TOUCH_SETTLE_MS = 350L
    private const val LIVE_INTERRUPT_WINDOW_MS = 6000L
    private const val QUIET_SESSION_TTL_MS = 15000L
    private const val SCAN_BUDGET_MS = 35L
    private const val LIVE_CONTEXT_BUDGET_MS = 15L
    private const val LIVE_SCAN_BUDGET_MS = 40L
    private const val MAX_NODES = 360
    private const val MAX_GENERAL_CHARS = 300
    private const val MAX_STREAMING_CHARS = 4000
    private const val LIVE_CONTEXT_MAX_NODES = 180
    private const val LIVE_MAX_NODES = 420
    private const val MAX_RECENT = 400
    private const val MAX_EVENTS = 16
    private const val MAX_FLUSH_ITEMS = 6
    private const val MAX_TRANSLATION_CACHE = 128
    private const val VIEWER_COOLDOWN_MS = 4000L
    private const val YOUTUBE_LIKE_COOLDOWN_MS = 10000L
    private var manualRevision = 0
    @Volatile private var quietSessionActive = false
    @Volatile private var lastQuietSessionUptime = 0L

    fun voiceProfile(prefs: SharedPreferences): String =
      prefs.getString(KEY_VOICE_PROFILE, "").orEmpty()
        .takeIf { it in VoiceProfiles.ids(prefs) }
        .orEmpty()

    fun eventVoiceProfile(prefs: SharedPreferences): String =
      prefs.getString(KEY_EVENT_VOICE_PROFILE, "").orEmpty()
        .takeIf { it in VoiceProfiles.ids(prefs) }
        .orEmpty()

    fun audioStream(prefs: SharedPreferences): String =
      prefs.getString(KEY_AUDIO_STREAM, "").orEmpty().takeIf {
        it == FailoverTextToSpeech.STREAM_VALUE_ACCESSIBILITY ||
          it == FailoverTextToSpeech.STREAM_VALUE_MEDIA ||
          it == FailoverTextToSpeech.STREAM_VALUE_RING
      }.orEmpty()

    fun filterNoise(prefs: SharedPreferences): Boolean =
      prefs.getBoolean(KEY_FILTER_NOISE, true)

    fun ignoreShort(prefs: SharedPreferences): Boolean =
      prefs.getBoolean(KEY_IGNORE_SHORT, true)

    fun cleanAuthor(prefs: SharedPreferences): Boolean =
      prefs.getBoolean(KEY_CLEAN_AUTHOR, true)

    fun readJoiner(prefs: SharedPreferences): Boolean =
      prefs.getBoolean(KEY_READ_JOINER, true)

    fun readViewers(prefs: SharedPreferences): Boolean =
      prefs.getBoolean(KEY_READ_VIEWERS, true)

    @JvmStatic
    fun isLivePackage(packageName: String): Boolean = packageName in LIVE_PACKAGES

    private fun manuallyOrSelectedEnabled(prefs: SharedPreferences, packageName: String): Boolean =
      prefs.getBoolean(KEY_MANUAL, false) ||
        prefs.getStringSet(KEY_APPS, emptySet()).orEmpty().contains(packageName)

    @JvmStatic
    fun enabled(prefs: SharedPreferences, packageName: String): Boolean =
      manuallyOrSelectedEnabled(prefs, packageName) || isLivePackage(packageName)

    @JvmStatic
    fun shouldDeferRegularNotifications(context: Context): Boolean {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      if (!MonitorConfig.deferNotifications(prefs)) return false
      val now = SystemClock.uptimeMillis()
      return quietSessionActive && (now - lastQuietSessionUptime) <= QUIET_SESSION_TTL_MS
    }

    @JvmStatic
    fun toggle(context: Context): Boolean {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      val enabled = !prefs.getBoolean(KEY_MANUAL, false)
      prefs.edit()
        .putBoolean(KEY_MANUAL, enabled)
        .putBoolean(KEY_MANUAL_FROM_GESTURE, enabled)
        .apply()
      manualRevision++
      if (!enabled) quietSessionActive = false
      return enabled
    }

    @JvmStatic
    fun setManualFromSettings(context: Context, enabled: Boolean) {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      prefs.edit()
        .putBoolean(KEY_MANUAL, enabled)
        .putBoolean(KEY_MANUAL_FROM_GESTURE, false)
        .apply()
      manualRevision++
      if (!enabled) quietSessionActive = false
    }

    @JvmStatic
    fun resetGestureToggle(context: Context) {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      if (prefs.getBoolean(KEY_MANUAL_FROM_GESTURE, false)) {
        prefs.edit()
          .putBoolean(KEY_MANUAL, false)
          .putBoolean(KEY_MANUAL_FROM_GESTURE, false)
          .apply()
        manualRevision++
        quietSessionActive = false
      }
    }
  }

  private enum class SpeechRole {
    PRIMARY,
    SECONDARY,
  }

  private data class SpeechEntry(
    val text: String,
    val role: SpeechRole = SpeechRole.PRIMARY,
    val vip: Boolean = false,
  )

  private class LiveScreenContext {
    var isSearchOrDmScreen = false
    var isTikTokInboxTab = false
    var isTikTokLiveRoom = false
    var isYouTubeLiveChat = false
    var hasFacebookCommentBox = false
    var hasFacebookLiveBadge = false
  }

  private class LiveScanResult(
    val context: LiveScreenContext,
    val foundListContainer: Boolean,
    val listItems: List<SpeechEntry>,
    val outsideItems: List<SpeechEntry>,
  )

  private val handler = Handler(Looper.getMainLooper())
  private val prefs by lazy { SharedPreferencesUtils.getSharedPreferences(context) }
  private val translator by lazy { OfflineTranslator(context) }
  private val translationCache =
    object : LinkedHashMap<String, String>(MAX_TRANSLATION_CACHE, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
        size > MAX_TRANSLATION_CACHE
    }
  private val pending = ArrayDeque<AccessibilityEvent>()
  private val recent = LinkedHashSet<String>()
  private val recentFuzzy = LinkedHashSet<String>()
  private val recentNotifications = LinkedHashSet<Pair<String, String>>()
  private var window: Pair<String, Int>? = null
  private var liveWindowActive = false
  private var autoResolvedMode = MonitorMode.GENERAL
  private var hasSpokenLive = false
  private var lastLiveSpokenUptime = 0L
  private var lastLiveListTexts = emptySet<String>()
  private var previousCounts = emptyMap<String, Int>()
  private var previousVisibleLines = emptyList<String>()
  private var lastGeneralSpokenLines = emptySet<String>()
  private var lastStreamingText = ""
  private var spokenStreamingLength = 0
  private var streamingPackage = ""
  private var streamingPipeline: Pipeline.FeedbackReturner? = null
  private var lastViewerText = ""
  private var lastViewerSpokenUptime = 0L
  private var lastYouTubeLikeText = ""
  private var lastYouTubeLikeSpokenUptime = 0L
  private var touchInteractionActive = false
  private var touchStartUptime = 0L
  private var lastTouchEndUptime = 0L
  private var revision = manualRevision
  private var feedback: Pipeline.FeedbackReturner? = null
  private val readBatch = Runnable { flush() }
  private val flushStreamingTail = Runnable { speakRemainingStreamingTail() }

  fun onEvent(event: AccessibilityEvent, feedback: Pipeline.FeedbackReturner) {
    when (event.eventType) {
      AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
        touchInteractionActive = true
        touchStartUptime = SystemClock.uptimeMillis()
        return
      }
      AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
        touchInteractionActive = false
        lastTouchEndUptime = SystemClock.uptimeMillis()
        return
      }
      AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
      AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
      AccessibilityEvent.TYPE_VIEW_SCROLLED,
      AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
      AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> Unit
      else -> return
    }
    val packageName = event.packageName?.toString() ?: return
    if (
      event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
        liveWindowActive &&
        !isLivePackage(packageName) &&
        !isOverlayOrKeyboardPackage(packageName)
    ) {
      exitLiveRoom(feedback)
    }
    if (!monitors(packageName) || event.isPassword || !canRead()) return
    if (revision != manualRevision) stop()
    this.feedback = feedback
    if (pending.isEmpty()) {
      val delay = computeBatchDelay(packageName, event.eventType)
      handler.postDelayed(readBatch, delay)
    }
    if (pending.size == MAX_EVENTS) pending.removeFirst().recycle()
    pending.addLast(AccessibilityEvent.obtain(event))
  }

  fun stop() {
    handler.removeCallbacks(readBatch)
    handler.removeCallbacks(flushStreamingTail)
    feedback = null
    streamingPipeline = null
    while (pending.isNotEmpty()) pending.removeFirst().recycle()
    touchInteractionActive = false
    resetWindowState()
    recentNotifications.clear()
    quietSessionActive = false
    revision = manualRevision
  }

  private fun computeBatchDelay(packageName: String, eventType: Int): Long {
    val configured = MonitorConfig.configuredMode(prefs, packageName)
    if (
      configured == MonitorMode.SUBTITLE ||
        (configured == MonitorMode.AUTO &&
          (MonitorConfig.isSubtitlePackage(packageName) || autoResolvedMode == MonitorMode.SUBTITLE))
    ) {
      return SUBTITLE_DELAY_MS
    }
    if (
      isLivePackage(packageName) &&
        !liveWindowActive &&
        !manuallyOrSelectedEnabled(prefs, packageName) &&
        eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
    ) {
      return LIVE_IDLE_DELAY_MS
    }
    return BATCH_DELAY_MS
  }

  private fun markQuietSession(active: Boolean) {
    quietSessionActive = active
    if (active) {
      lastQuietSessionUptime = SystemClock.uptimeMillis()
    }
  }

  private fun isOverlayOrKeyboardPackage(packageName: String): Boolean {
    val lower = packageName.lowercase(Locale.ROOT)
    return packageName == "com.android.systemui" ||
      lower.contains("inputmethod") ||
      lower.contains("keyboard")
  }

  private fun isTouchYielding(now: Long): Boolean {
    if (touchInteractionActive) {
      if (now - touchStartUptime < TOUCH_YIELD_MAX_MS) return true
      touchInteractionActive = false
    }
    return lastTouchEndUptime > 0L && (now - lastTouchEndUptime) < TOUCH_SETTLE_MS
  }

  private fun exitLiveRoom(pipeline: Pipeline.FeedbackReturner?) {
    val now = SystemClock.uptimeMillis()
    if (
      liveWindowActive &&
        hasSpokenLive &&
        pipeline != null &&
        (now - lastLiveSpokenUptime) <= LIVE_INTERRUPT_WINDOW_MS
    ) {
      pipeline.returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.part().setInterruptAllFeedback(true).setStopTts(true),
      )
    }
    resetWindowState()
  }

  private fun resetWindowState() {
    handler.removeCallbacks(flushStreamingTail)
    window = null
    liveWindowActive = false
    autoResolvedMode = MonitorMode.GENERAL
    hasSpokenLive = false
    lastLiveSpokenUptime = 0L
    lastLiveListTexts = emptySet()
    previousCounts = emptyMap()
    previousVisibleLines = emptyList()
    lastGeneralSpokenLines = emptySet()
    lastStreamingText = ""
    spokenStreamingLength = 0
    streamingPackage = ""
    streamingPipeline = null
    recent.clear()
    recentFuzzy.clear()
    lastViewerText = ""
    lastViewerSpokenUptime = 0L
    lastYouTubeLikeText = ""
    lastYouTubeLikeSpokenUptime = 0L
    quietSessionActive = false
  }

  private fun monitors(packageName: String): Boolean =
    packageName != context.packageName &&
      !isOverlayOrKeyboardPackage(packageName) &&
      enabled(prefs, packageName)

  private fun flush() {
    if (revision != manualRevision || !canRead()) {
      stop()
      return
    }
    val now = SystemClock.uptimeMillis()
    if (isTouchYielding(now)) {
      if (pending.isNotEmpty() && feedback != null) {
        handler.postDelayed(readBatch, TOUCH_DEFER_DELAY_MS)
      }
      return
    }
    val pipeline = feedback ?: return
    feedback = null
    val events = pending.toList()
    pending.clear()
    try {
      readNotifications(events, pipeline)
      val root = activeRoot() ?: return
      try {
        val packageName = root.packageName?.toString() ?: return
        if (!monitors(packageName)) {
          if (liveWindowActive) exitLiveRoom(pipeline)
          return
        }
        val currentWindow = packageName to root.windowId
        val changes = events.filter {
          it.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
            it.packageName?.toString() == packageName &&
            (it.windowId < 0 || currentWindow.second < 0 || it.windowId == currentWindow.second)
        }
        if (changes.isEmpty()) return

        val configuredMode = MonitorConfig.configuredMode(prefs, packageName)
        val isAutoLiveApp = isLivePackage(packageName) && configuredMode == MonitorMode.AUTO
        val isForcedLive = configuredMode == MonitorMode.LIVE
        val allowLiveCheck = isAutoLiveApp || isForcedLive

        if (allowLiveCheck) {
          if (!liveWindowActive && isLivePackage(packageName)) {
            val fastContext = inspectLiveContextFast(
              root,
              SystemClock.uptimeMillis() + LIVE_CONTEXT_BUDGET_MS,
            )
            if (!isInLiveRoom(packageName, fastContext)) {
              if (!manuallyOrSelectedEnabled(prefs, packageName)) return
              flushNonLive(
                root = root,
                currentWindow = currentWindow,
                changes = changes,
                configuredMode = configuredMode,
                pipeline = pipeline,
                deadline = SystemClock.uptimeMillis() + SCAN_BUDGET_MS,
              )
              return
            }
          }

          val liveDeadline = SystemClock.uptimeMillis() + LIVE_SCAN_BUDGET_MS
          val region = MonitorConfig.effectiveRegion(prefs, packageName)
          val scan = scanLiveWindow(
            root = root,
            filterNoiseEnabled = filterNoise(prefs),
            ignoreShortEnabled = ignoreShort(prefs),
            cleanAuthorEnabled = cleanAuthor(prefs),
            region = region,
            deadline = liveDeadline,
          )
          val inLive = if (isLivePackage(packageName)) {
            isInLiveRoom(packageName, scan.context)
          } else {
            !scan.context.isSearchOrDmScreen && scan.foundListContainer
          }
          if (inLive) {
            flushLiveRoom(currentWindow, scan, pipeline)
            return
          }
          if (liveWindowActive) {
            exitLiveRoom(pipeline)
          }
          if (!manuallyOrSelectedEnabled(prefs, packageName)) {
            return
          }
        }

        val deadline = SystemClock.uptimeMillis() + SCAN_BUDGET_MS
        flushNonLive(root, currentWindow, changes, configuredMode, pipeline, deadline)
      } finally {
        root.recycle()
      }
    } finally {
      events.forEach { it.recycle() }
    }
  }

  private fun flushNonLive(
    root: AccessibilityNodeInfo,
    currentWindow: Pair<String, Int>,
    changes: List<AccessibilityEvent>,
    configuredMode: MonitorMode,
    pipeline: Pipeline.FeedbackReturner,
    deadline: Long,
  ) {
    val packageName = currentWindow.first
    val firstSnapshot = window != currentWindow || liveWindowActive
    if (firstSnapshot) {
      resetWindowState()
      window = currentWindow
    }

    val filterNoiseEnabled = filterNoise(prefs)
    val ignoreShortEnabled = ignoreShort(prefs)
    val vipKeywords = MonitorConfig.vipKeywords(prefs)
    val region = MonitorConfig.effectiveRegion(prefs, packageName)
    val screenHeight = context.resources.displayMetrics.heightPixels
    val allowLongStreaming =
      configuredMode == MonitorMode.STREAMING ||
        configuredMode == MonitorMode.AUTO ||
        MonitorConfig.isStreamingPackage(packageName) ||
        autoResolvedMode == MonitorMode.STREAMING
    val maxChars = if (allowLongStreaming) MAX_STREAMING_CHARS else MAX_GENERAL_CHARS
    val rawVisible = collectAccessibleText(root, deadline, region, screenHeight, maxChars)
    val streamingCandidateLines = rawVisible.filter {
      LiveCommentFilter.isValidStreamingLine(it, filterNoiseEnabled)
    }

    val resolvedMode = resolveNonLiveMode(
      packageName = packageName,
      configuredMode = configuredMode,
      visibleLines = streamingCandidateLines,
      firstSnapshot = firstSnapshot,
    )
    autoResolvedMode = resolvedMode
    markQuietSession(resolvedMode == MonitorMode.SUBTITLE)

    val visibleLines = if (resolvedMode == MonitorMode.STREAMING) {
      streamingCandidateLines
    } else {
      rawVisible.map { it.take(MAX_GENERAL_CHARS) }.filter {
        LiveCommentFilter.matchesVipKeyword(it, vipKeywords) ||
          LiveCommentFilter.isValidLine(it, filterNoiseEnabled, ignoreShortEnabled)
      }
    }

    when (resolvedMode) {
      MonitorMode.STREAMING -> {
        flushStreaming(
          packageName = packageName,
          visibleLines = visibleLines,
          firstSnapshot = firstSnapshot,
          pipeline = pipeline,
        )
      }
      MonitorMode.SUBTITLE -> {
        flushSubtitle(
          packageName = packageName,
          root = root,
          changes = changes,
          visibleLines = visibleLines,
          firstSnapshot = firstSnapshot,
          region = region,
          screenHeight = screenHeight,
          filterNoiseEnabled = filterNoiseEnabled,
          ignoreShortEnabled = ignoreShortEnabled,
          pipeline = pipeline,
          deadline = deadline,
        )
      }
      else -> {
        flushGeneral(
          packageName = packageName,
          root = root,
          changes = changes,
          visibleLines = visibleLines,
          firstSnapshot = firstSnapshot,
          region = region,
          screenHeight = screenHeight,
          filterNoiseEnabled = filterNoiseEnabled,
          ignoreShortEnabled = ignoreShortEnabled,
          pipeline = pipeline,
          deadline = deadline,
        )
      }
    }
    previousVisibleLines = visibleLines
  }

  private fun resolveNonLiveMode(
    packageName: String,
    configuredMode: MonitorMode,
    visibleLines: List<String>,
    firstSnapshot: Boolean,
  ): MonitorMode {
    if (configuredMode == MonitorMode.STREAMING) return MonitorMode.STREAMING
    if (configuredMode == MonitorMode.SUBTITLE) return MonitorMode.SUBTITLE
    if (configuredMode == MonitorMode.GENERAL) return MonitorMode.GENERAL
    if (MonitorConfig.isStreamingPackage(packageName)) return MonitorMode.STREAMING
    if (!firstSnapshot && detectInPlaceStreaming(visibleLines)) return MonitorMode.STREAMING
    if (MonitorConfig.isSubtitlePackage(packageName)) return MonitorMode.SUBTITLE
    if (
      !firstSnapshot &&
        visibleLines.size in 1..2 &&
        previousVisibleLines.size in 1..2 &&
        visibleLines.none { it in previousVisibleLines }
    ) {
      return MonitorMode.SUBTITLE
    }
    return MonitorMode.GENERAL
  }

  private fun detectInPlaceStreaming(visibleLines: List<String>): Boolean {
    if (previousVisibleLines.isEmpty() || visibleLines.isEmpty()) return false
    for (line in visibleLines) {
      if (line.length < 12) continue
      for (prev in previousVisibleLines) {
        if (prev.length >= 8 && line.length >= prev.length + 3 && line.startsWith(prev)) {
          return true
        }
      }
    }
    return false
  }

  private fun flushStreaming(
    packageName: String,
    visibleLines: List<String>,
    firstSnapshot: Boolean,
    pipeline: Pipeline.FeedbackReturner,
  ) {
    val vipKeywords = MonitorConfig.vipKeywords(prefs)
    val growing = findStreamingCandidate(visibleLines)
    if (growing == null) {
      if (firstSnapshot) {
        visibleLines.forEach { remember(it) }
      }
      return
    }

    if (firstSnapshot) {
      lastStreamingText = growing
      spokenStreamingLength = growing.length
      streamingPackage = packageName
      streamingPipeline = pipeline
      visibleLines.forEach { remember(it) }
      return
    }

    streamingPackage = packageName
    streamingPipeline = pipeline
    if (lastStreamingText.isNotEmpty() && growing.startsWith(lastStreamingText)) {
      if (growing.length == lastStreamingText.length) return
      lastStreamingText = growing
    } else if (lastStreamingText.isNotEmpty() && lastStreamingText.startsWith(growing)) {
      return
    } else {
      val spokenPrefix = lastGeneralSpokenLines.firstOrNull {
        it.length >= 6 && growing.startsWith(it)
      }
      lastStreamingText = growing
      spokenStreamingLength = spokenPrefix?.length ?: 0
    }

    val delta = lastStreamingText.substring(spokenStreamingLength.coerceAtMost(lastStreamingText.length))
    if (delta.isBlank()) return

    val boundary = findLastSentenceBoundary(delta)
    if (boundary > 0) {
      val chunk = delta.substring(0, boundary).trim()
      spokenStreamingLength += boundary
      handler.removeCallbacks(flushStreamingTail)
      if (chunk.isNotEmpty() && remember(chunk)) {
        val entry = SpeechEntry(
          text = chunk,
          role = SpeechRole.PRIMARY,
          vip = LiveCommentFilter.matchesVipKeyword(chunk, vipKeywords),
        )
        speakEntries(pipeline, packageName, listOf(entry), interruptFirst = entry.vip)
      }
      if (spokenStreamingLength < lastStreamingText.length) {
        handler.postDelayed(flushStreamingTail, STREAMING_TAIL_DELAY_MS)
      }
    } else {
      handler.removeCallbacks(flushStreamingTail)
      handler.postDelayed(flushStreamingTail, STREAMING_TAIL_DELAY_MS)
    }
  }

  private fun findStreamingCandidate(visibleLines: List<String>): String? {
    if (visibleLines.isEmpty()) return null
    if (lastStreamingText.isNotEmpty()) {
      visibleLines.firstOrNull { it.startsWith(lastStreamingText) && it.length > lastStreamingText.length }
        ?.let { return it }
    }
    for (line in visibleLines) {
      for (prev in previousVisibleLines) {
        if (prev.length >= 6 && line.length > prev.length && line.startsWith(prev)) {
          return line
        }
      }
    }
    return visibleLines.lastOrNull { it.length >= 12 } ?: visibleLines.lastOrNull()
  }

  private fun findLastSentenceBoundary(text: String): Int {
    var boundary = -1
    for (index in text.indices) {
      val ch = text[index]
      if (ch == '.' || ch == '?' || ch == '!' || ch == '\n' || ch == ';' || ch == '。' || ch == '？' || ch == '！') {
        if (index >= 2) {
          boundary = index + 1
        }
      }
    }
    return boundary
  }

  private fun speakRemainingStreamingTail() {
    if (revision != manualRevision || !canRead()) return
    val pipeline = streamingPipeline ?: return
    if (spokenStreamingLength >= lastStreamingText.length) return
    val tail = lastStreamingText.substring(spokenStreamingLength).trim()
    spokenStreamingLength = lastStreamingText.length
    if (tail.isEmpty() || !remember(tail)) return
    val vipKeywords = MonitorConfig.vipKeywords(prefs)
    val entry = SpeechEntry(
      text = tail,
      role = SpeechRole.PRIMARY,
      vip = LiveCommentFilter.matchesVipKeyword(tail, vipKeywords),
    )
    speakEntries(pipeline, streamingPackage, listOf(entry), interruptFirst = entry.vip)
  }

  private fun flushSubtitle(
    packageName: String,
    root: AccessibilityNodeInfo,
    changes: List<AccessibilityEvent>,
    visibleLines: List<String>,
    firstSnapshot: Boolean,
    region: MonitorRegion,
    screenHeight: Int,
    filterNoiseEnabled: Boolean,
    ignoreShortEnabled: Boolean,
    pipeline: Pipeline.FeedbackReturner,
    deadline: Long,
  ) {
    val vipKeywords = MonitorConfig.vipKeywords(prefs)
    val newText = newVisibleText(visibleLines, firstSnapshot, allowSubtitleRepeat = true)
    eventText(changes, root, deadline, region, screenHeight)
      .filter {
        LiveCommentFilter.matchesVipKeyword(it, vipKeywords) ||
          LiveCommentFilter.isValidLine(it, filterNoiseEnabled, ignoreShortEnabled)
      }
      .filterTo(newText) { remember(it) }
    val capped = if (newText.size > MAX_FLUSH_ITEMS) newText.takeLast(MAX_FLUSH_ITEMS) else newText
    val entries = capped.map {
      SpeechEntry(it, SpeechRole.PRIMARY, LiveCommentFilter.matchesVipKeyword(it, vipKeywords))
    }
    val interruptOld = MonitorConfig.effectiveInterruptOld(prefs, packageName, MonitorMode.SUBTITLE)
    speakEntries(pipeline, packageName, entries, interruptFirst = interruptOld)
  }

  private fun flushGeneral(
    packageName: String,
    root: AccessibilityNodeInfo,
    changes: List<AccessibilityEvent>,
    visibleLines: List<String>,
    firstSnapshot: Boolean,
    region: MonitorRegion,
    screenHeight: Int,
    filterNoiseEnabled: Boolean,
    ignoreShortEnabled: Boolean,
    pipeline: Pipeline.FeedbackReturner,
    deadline: Long,
  ) {
    val vipKeywords = MonitorConfig.vipKeywords(prefs)
    val allowSubtitleRepeat = visibleLines.size <= 3 ||
      changes.any { it.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED }
    val newText = newVisibleText(visibleLines, firstSnapshot, allowSubtitleRepeat)
    eventText(changes, root, deadline, region, screenHeight)
      .filter {
        LiveCommentFilter.matchesVipKeyword(it, vipKeywords) ||
          LiveCommentFilter.isValidLine(it, filterNoiseEnabled, ignoreShortEnabled)
      }
      .filterTo(newText) { remember(it) }
    val capped = if (newText.size > MAX_FLUSH_ITEMS) newText.takeLast(MAX_FLUSH_ITEMS) else newText
    lastGeneralSpokenLines = capped.toSet()
    val entries = capped.map {
      SpeechEntry(it, SpeechRole.PRIMARY, LiveCommentFilter.matchesVipKeyword(it, vipKeywords))
    }
    val interruptOld = MonitorConfig.effectiveInterruptOld(prefs, packageName, MonitorMode.GENERAL)
    speakEntries(pipeline, packageName, entries, interruptFirst = interruptOld)
  }

  private fun flushLiveRoom(
    currentWindow: Pair<String, Int>,
    scan: LiveScanResult,
    pipeline: Pipeline.FeedbackReturner,
  ) {
    if (!scan.foundListContainer && scan.outsideItems.isEmpty()) {
      if (liveWindowActive) exitLiveRoom(pipeline)
      return
    }

    val packageName = currentWindow.first
    val currentListTexts = scan.listItems.mapTo(LinkedHashSet()) { it.text }
    val switchedRoomSameWindow =
      liveWindowActive &&
        window == currentWindow &&
        lastLiveListTexts.size >= 2 &&
        currentListTexts.size >= 2 &&
        currentListTexts.none { it in lastLiveListTexts }

    val firstSnapshot = window != currentWindow || !liveWindowActive || switchedRoomSameWindow
    if (firstSnapshot) {
      if (
        switchedRoomSameWindow &&
          hasSpokenLive &&
          (SystemClock.uptimeMillis() - lastLiveSpokenUptime) <= LIVE_INTERRUPT_WINDOW_MS
      ) {
        pipeline.returnFeedback(
          EVENT_ID_UNTRACKED,
          Feedback.part().setInterruptAllFeedback(true).setStopTts(true),
        )
      }
      resetWindowState()
      window = currentWindow
      liveWindowActive = true
    }

    markQuietSession(true)
    if (currentListTexts.isNotEmpty()) {
      lastLiveListTexts = currentListTexts
    }

    val readJoinerEnabled = readJoiner(prefs)
    val readViewersEnabled = readViewers(prefs)
    val vipKeywords = MonitorConfig.vipKeywords(prefs)

    if (firstSnapshot && scan.listItems.isNotEmpty()) {
      for (item in scan.listItems) {
        remember(item.text)
      }
      val newest = scan.listItems.last()
      val tagged = newest.copy(vip = LiveCommentFilter.matchesVipKeyword(newest.text, vipKeywords))
      if (
        tagged.role != SpeechRole.SECONDARY ||
          canSpeakSecondaryLiveItem(tagged.text, readJoinerEnabled, readViewersEnabled)
      ) {
        hasSpokenLive = true
        lastLiveSpokenUptime = SystemClock.uptimeMillis()
        speakEntries(pipeline, packageName, listOf(tagged), interruptFirst = tagged.vip)
      }
      return
    }

    val unseenAll = mutableListOf<SpeechEntry>()
    for (item in scan.listItems) {
      val isVip = LiveCommentFilter.matchesVipKeyword(item.text, vipKeywords)
      if (!isVip && LiveCommentFilter.isJoinerText(item.text) && !readJoinerEnabled) continue
      if (
        !isVip &&
          (LiveCommentFilter.isViewerCountText(item.text) || LiveCommentFilter.isLikeEvent(item.text)) &&
          !readViewersEnabled
      ) {
        continue
      }
      if (remember(item.text)) {
        unseenAll.add(item.copy(vip = isVip))
      }
    }

    val now = SystemClock.uptimeMillis()
    for (item in scan.outsideItems) {
      val isVip = LiveCommentFilter.matchesVipKeyword(item.text, vipKeywords)
      if (LiveCommentFilter.isJoinerText(item.text)) {
        if (!isVip && !readJoinerEnabled) continue
        if (remember(item.text)) unseenAll.add(item.copy(vip = isVip))
        continue
      }
      if (LiveCommentFilter.isViewerCountText(item.text)) {
        if (!readViewersEnabled) continue
        if (item.text != lastViewerText && (now - lastViewerSpokenUptime) >= VIEWER_COOLDOWN_MS) {
          lastViewerText = item.text
          lastViewerSpokenUptime = now
          unseenAll.add(item.copy(vip = isVip))
        }
        continue
      }
      if (LiveCommentFilter.isYouTubeLikeCountText(item.text)) {
        if (!readViewersEnabled) continue
        if (
          item.text != lastYouTubeLikeText &&
            (now - lastYouTubeLikeSpokenUptime) >= YOUTUBE_LIKE_COOLDOWN_MS
        ) {
          lastYouTubeLikeText = item.text
          lastYouTubeLikeSpokenUptime = now
          unseenAll.add(item.copy(vip = isVip))
        }
        continue
      }
      if (!isVip && LiveCommentFilter.isLikeEvent(item.text) && !readViewersEnabled) continue
      if (remember(item.text)) unseenAll.add(item.copy(vip = isVip))
    }

    val digest = applyBurstDigest(unseenAll, readJoinerEnabled, readViewersEnabled)
    if (digest.isNotEmpty()) {
      hasSpokenLive = true
      lastLiveSpokenUptime = SystemClock.uptimeMillis()
      val interruptOld = MonitorConfig.effectiveInterruptOld(prefs, packageName, MonitorMode.LIVE)
      speakEntries(pipeline, packageName, digest, interruptFirst = interruptOld)
    }
  }

  private fun applyBurstDigest(
    items: List<SpeechEntry>,
    readJoinerEnabled: Boolean,
    readViewersEnabled: Boolean,
  ): List<SpeechEntry> {
    if (items.size <= MAX_FLUSH_ITEMS) return items

    val vipItems = items.filter { it.vip }
    val nonVip = items.filterNot { it.vip }
    val joiners = nonVip.filter { LiveCommentFilter.isJoinerText(it.text) }
    val likes = nonVip.filter { LiveCommentFilter.isLikeEvent(it.text) }
    val comments = nonVip.filter {
      !LiveCommentFilter.isJoinerText(it.text) && !LiveCommentFilter.isLikeEvent(it.text)
    }

    val result = mutableListOf<SpeechEntry>()
    result.addAll(vipItems)

    val substantive = comments.filter { LiveCommentFilter.isQuestionOrSubstantive(it.text) }
    val others = comments.filterNot { LiveCommentFilter.isQuestionOrSubstantive(it.text) }
    val summaries = mutableListOf<SpeechEntry>()
    if (joiners.size >= 2 && readJoinerEnabled) {
      summaries.add(SpeechEntry("${joiners.size} người vừa tham gia", SpeechRole.SECONDARY))
    } else if (joiners.size == 1 && readJoinerEnabled) {
      summaries.add(joiners.first())
    }
    if (likes.size >= 2 && readViewersEnabled) {
      summaries.add(SpeechEntry("${likes.size} người đã thích phiên live", SpeechRole.SECONDARY))
    } else if (likes.size == 1 && readViewersEnabled) {
      summaries.add(likes.first())
    }

    val remainingSlots = (MAX_FLUSH_ITEMS - result.size - summaries.size).coerceAtLeast(0)
    if (remainingSlots > 0) {
      val prioritized = (substantive + others).takeLast(remainingSlots)
      result.addAll(prioritized)
    }
    result.addAll(summaries)
    return if (result.size > MAX_FLUSH_ITEMS) result.take(MAX_FLUSH_ITEMS) else result
  }

  private fun canSpeakSecondaryLiveItem(
    text: String,
    readJoinerEnabled: Boolean,
    readViewersEnabled: Boolean,
  ): Boolean {
    if (LiveCommentFilter.isJoinerText(text)) return readJoinerEnabled
    if (
      LiveCommentFilter.isViewerCountText(text) ||
        LiveCommentFilter.isYouTubeLikeCountText(text) ||
        LiveCommentFilter.isLikeEvent(text)
    ) {
      return readViewersEnabled
    }
    return true
  }

  private fun isInLiveRoom(packageName: String, ctx: LiveScreenContext): Boolean {
    if (ctx.isSearchOrDmScreen) return false
    return when {
      packageName in TIKTOK_PACKAGES -> !ctx.isTikTokInboxTab && ctx.isTikTokLiveRoom
      packageName == YOUTUBE_PACKAGE -> ctx.isYouTubeLiveChat
      packageName in FACEBOOK_PACKAGES -> ctx.hasFacebookLiveBadge && ctx.hasFacebookCommentBox
      else -> false
    }
  }

  private fun updateLiveContextFromNode(
    node: AccessibilityNodeInfo,
    cls: String,
    screenHeight: Int,
    bounds: Rect,
    ctx: LiveScreenContext,
  ) {
    val txt = node.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
    val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      node.hintText?.toString()?.lowercase(Locale.ROOT).orEmpty()
    } else {
      ""
    }
    val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
    val label = "$txt $hint $desc"

    if (cls.contains("edittext")) {
      if (
        label.contains("tìm kiếm") || label.contains("search") ||
          label.contains("nhắn tin") || label.contains("gửi tin nhắn") ||
          label.contains("soạn tin") || label.contains("direct message")
      ) {
        ctx.isSearchOrDmScreen = true
        return
      }
      if (label.contains("trò chuyện") || label.contains("chat")) {
        ctx.isYouTubeLiveChat = true
      }
      if (label.contains("nói gì đó") || label.contains("say something")) {
        ctx.isTikTokLiveRoom = true
      }
      if (label.contains("bình luận") || label.contains("comment")) {
        ctx.hasFacebookCommentBox = true
      }
    }

    val trimmedTxt = txt.trim()
    val trimmedDesc = desc.trim()
    if (
      trimmedTxt == "hộp thư" || trimmedTxt == "inbox" ||
        trimmedTxt == "hoạt động mới" || trimmedTxt == "new activities" ||
        trimmedTxt == "trang chủ" || trimmedTxt == "hồ sơ" ||
        trimmedDesc == "hộp thư" || trimmedDesc == "inbox" ||
        trimmedDesc == "trang chủ" || trimmedDesc == "hồ sơ"
    ) {
      node.getBoundsInScreen(bounds)
      if (
        bounds.width() > 0 && bounds.height() > 0 &&
          bounds.top >= 0 && (screenHeight <= 0 || bounds.bottom <= screenHeight)
      ) {
        ctx.isTikTokInboxTab = true
      }
    }

    if (
      label.contains("nói gì đó") || label.contains("say something") ||
        label.contains("đã tham gia") || label.contains("joined") ||
        label.contains("phiên live") || label.contains("the live") ||
        label.contains("người xem") || label.contains("đang xem") ||
        label.contains("mắt xem") || label.contains("viewers") ||
        label.contains("chủ phòng") || label.contains("tặng quà") ||
        label.contains("gửi quà") || label.contains("sent a gift") ||
        label.contains("đã tặng") || label.contains("top viewers")
    ) {
      ctx.isTikTokLiveRoom = true
    }

    if (
      label.contains("trò chuyện trực tiếp") || label.contains("live chat") ||
        label.contains("top chat") || label.contains("cuộc trò chuyện hàng đầu") ||
        label.contains("phát lại cuộc trò chuyện") || label.contains("super chat") ||
        label.contains("siêu trò chuyện") || label.contains("chat công khai")
    ) {
      ctx.isYouTubeLiveChat = true
    }

    if (
      trimmedTxt == "trực tiếp" || trimmedTxt == "live" ||
        trimmedDesc == "trực tiếp" || trimmedDesc == "live" ||
        label.contains("đang phát trực tiếp") || label.contains("live video") ||
        label.contains("video trực tiếp") || label.contains("người đang xem") ||
        label.contains("gửi sao") || label.contains("send stars") ||
        label.contains("watching")
    ) {
      ctx.hasFacebookLiveBadge = true
    }
  }

  private fun inspectLiveContextFast(
    root: AccessibilityNodeInfo,
    deadline: Long,
  ): LiveScreenContext {
    val ctx = LiveScreenContext()
    val screenHeight = context.resources.displayMetrics.heightPixels
    val nodes = ArrayDeque<AccessibilityNodeInfo>()
    nodes.add(root)
    var visited = 0
    val bounds = Rect()
    try {
      while (
        nodes.isNotEmpty() &&
          visited < LIVE_CONTEXT_MAX_NODES &&
          SystemClock.uptimeMillis() <= deadline &&
          !ctx.isSearchOrDmScreen
      ) {
        val node = nodes.removeFirst()
        visited++
        try {
          if (node.isPassword || (node !== root && !node.isVisibleToUser)) continue
          val cls = node.className?.toString()?.lowercase(Locale.ROOT).orEmpty()
          updateLiveContextFromNode(node, cls, screenHeight, bounds, ctx)
          if (ctx.isSearchOrDmScreen) break

          val children = node.childCount
          for (index in 0 until children) {
            if (SystemClock.uptimeMillis() > deadline) break
            node.getChild(index)?.let(nodes::addLast)
          }
        } finally {
          if (node !== root) node.recycle()
        }
      }
    } finally {
      while (nodes.isNotEmpty()) {
        val remaining = nodes.removeFirst()
        if (remaining !== root) remaining.recycle()
      }
    }
    return ctx
  }

  private fun scanLiveWindow(
    root: AccessibilityNodeInfo,
    filterNoiseEnabled: Boolean,
    ignoreShortEnabled: Boolean,
    cleanAuthorEnabled: Boolean,
    region: MonitorRegion,
    deadline: Long,
  ): LiveScanResult {
    val ctx = LiveScreenContext()
    val dm = context.resources.displayMetrics
    val screenWidth = dm.widthPixels
    val screenHeight = dm.heightPixels
    val listItems = mutableListOf<SpeechEntry>()
    val outsideItems = mutableListOf<SpeechEntry>()
    var foundListContainer = false

    val nodes = ArrayDeque<AccessibilityNodeInfo>()
    nodes.add(root)
    var visited = 0
    val bounds = Rect()
    try {
      while (
        nodes.isNotEmpty() &&
          visited < LIVE_MAX_NODES &&
          SystemClock.uptimeMillis() <= deadline &&
          !ctx.isSearchOrDmScreen
      ) {
        val node = nodes.removeFirst()
        visited++
        try {
          if (node.isPassword || (node !== root && !node.isVisibleToUser)) continue
          val cls = node.className?.toString()?.lowercase(Locale.ROOT).orEmpty()
          updateLiveContextFromNode(node, cls, screenHeight, bounds, ctx)
          if (ctx.isSearchOrDmScreen) break

          if (cls.contains("recyclerview") || cls.contains("listview")) {
            node.getBoundsInScreen(bounds)
            val tallEnough = bounds.height() >= maxOf(180, (screenHeight * 0.15f).toInt())
            val wideEnough = bounds.width() >= (screenWidth * 0.30f).toInt()
            val notTopHeader = bounds.bottom > (screenHeight * 0.35f).toInt()
            if (tallEnough && wideEnough && notTopHeader) {
              foundListContainer = true
              extractRowsFromList(
                listNode = node,
                filterNoiseEnabled = filterNoiseEnabled,
                ignoreShortEnabled = ignoreShortEnabled,
                cleanAuthorEnabled = cleanAuthorEnabled,
                region = region,
                screenHeight = screenHeight,
                out = listItems,
                deadline = deadline,
              )
              continue
            }
          }

          if (!cls.contains("edittext")) {
            collectOutsideLiveText(node.text, cleanAuthorEnabled, outsideItems)
            collectOutsideLiveText(node.contentDescription, cleanAuthorEnabled, outsideItems)
          }

          val children = node.childCount
          for (index in 0 until children) {
            if (SystemClock.uptimeMillis() > deadline) break
            node.getChild(index)?.let(nodes::addLast)
          }
        } finally {
          if (node !== root) node.recycle()
        }
      }
    } finally {
      while (nodes.isNotEmpty()) {
        val remaining = nodes.removeFirst()
        if (remaining !== root) remaining.recycle()
      }
    }

    return LiveScanResult(ctx, foundListContainer, listItems, outsideItems)
  }

  private fun extractRowsFromList(
    listNode: AccessibilityNodeInfo,
    filterNoiseEnabled: Boolean,
    ignoreShortEnabled: Boolean,
    cleanAuthorEnabled: Boolean,
    region: MonitorRegion,
    screenHeight: Int,
    out: MutableList<SpeechEntry>,
    deadline: Long,
  ) {
    val vipKeywords = MonitorConfig.vipKeywords(prefs)
    val rowBounds = Rect()
    val rowCount = listNode.childCount
    for (index in 0 until rowCount) {
      if (SystemClock.uptimeMillis() > deadline) break
      val row = listNode.getChild(index) ?: continue
      try {
        if (!row.isVisibleToUser) continue
        if (region != MonitorRegion.FULL) {
          row.getBoundsInScreen(rowBounds)
          if (!MonitorConfig.matchesRegion(rowBounds, screenHeight, region)) continue
        }
        val parts = mutableListOf<String>()
        collectRowTextParts(row, filterNoiseEnabled, parts, deadline)
        if (parts.isEmpty()) continue
        val combined = LiveCommentFilter.buildRowSentence(parts, cleanAuthorEnabled)
        val isVip = LiveCommentFilter.matchesVipKeyword(combined, vipKeywords)
        if (isVip || LiveCommentFilter.isValidLine(combined, filterNoiseEnabled, ignoreShortEnabled)) {
          val role = classifyLiveRole(combined)
          out.add(SpeechEntry(combined, role, isVip))
        }
      } finally {
        row.recycle()
      }
    }
  }

  private fun collectRowTextParts(
    rowRoot: AccessibilityNodeInfo,
    filterNoiseEnabled: Boolean,
    parts: MutableList<String>,
    deadline: Long,
  ) {
    val nodes = ArrayDeque<AccessibilityNodeInfo>()
    nodes.add(rowRoot)
    var visited = 0
    try {
      while (nodes.isNotEmpty() && visited < 48 && SystemClock.uptimeMillis() <= deadline) {
        val node = nodes.removeFirst()
        visited++
        try {
          val cls = node.className?.toString()?.lowercase(Locale.ROOT).orEmpty()
          if (cls.contains("edittext") || node.isPassword) continue

          val raw = node.text?.toString()?.takeIf { it.isNotEmpty() }
            ?: node.contentDescription?.toString()?.takeIf { it.isNotEmpty() }
          if (raw != null) {
            val normalized = LiveCommentFilter.normalize(raw)
            val isNoise = filterNoiseEnabled && LiveCommentFilter.isNoisePart(normalized)
            if (normalized.isNotEmpty() && !isNoise && normalized !in parts) {
              parts.add(normalized)
            }
          }

          val children = node.childCount
          for (index in 0 until children) {
            if (SystemClock.uptimeMillis() > deadline) break
            node.getChild(index)?.let(nodes::addLast)
          }
        } finally {
          if (node !== rowRoot) node.recycle()
        }
      }
    } finally {
      while (nodes.isNotEmpty()) {
        val remaining = nodes.removeFirst()
        if (remaining !== rowRoot) remaining.recycle()
      }
    }
  }

  private fun collectOutsideLiveText(
    seq: CharSequence?,
    cleanAuthorEnabled: Boolean,
    out: MutableList<SpeechEntry>,
  ) {
    if (seq.isNullOrEmpty()) return
    val normalized = LiveCommentFilter.normalize(seq.toString())
    if (LiveCommentFilter.isNoisePart(normalized)) return

    when {
      LiveCommentFilter.isJoinerText(normalized) ->
        out.add(
          SpeechEntry(
            LiveCommentFilter.formatSingleLine(normalized, cleanAuthorEnabled),
            SpeechRole.SECONDARY,
          ),
        )
      LiveCommentFilter.isViewerCountText(normalized) ||
        LiveCommentFilter.isYouTubeLikeCountText(normalized) ->
        out.add(SpeechEntry(LiveCommentFilter.stripEmojis(normalized), SpeechRole.SECONDARY))
      LiveCommentFilter.isLikeEvent(normalized) ->
        out.add(
          SpeechEntry(
            LiveCommentFilter.formatSingleLine(normalized, cleanAuthorEnabled),
            SpeechRole.SECONDARY,
          ),
        )
      LiveCommentFilter.isGiftOrShareEvent(normalized) ->
        out.add(
          SpeechEntry(
            LiveCommentFilter.formatSingleLine(normalized, cleanAuthorEnabled),
            SpeechRole.PRIMARY,
          ),
        )
    }
  }

  private fun classifyLiveRole(text: String): SpeechRole =
    if (
      LiveCommentFilter.isJoinerText(text) ||
        LiveCommentFilter.isViewerCountText(text) ||
        LiveCommentFilter.isLikeEvent(text)
    ) {
      SpeechRole.SECONDARY
    } else {
      SpeechRole.PRIMARY
    }

  private fun eventText(
    events: List<AccessibilityEvent>,
    root: AccessibilityNodeInfo,
    deadline: Long,
    region: MonitorRegion,
    screenHeight: Int,
  ): Set<String> {
    val lines = LinkedHashSet<String>()
    val bounds = Rect()
    for (event in events) {
      if (SystemClock.uptimeMillis() > deadline) break
      val source = event.source
      try {
        if (source?.isEditable == true || source?.isPassword == true) continue
        if (source != null && region != MonitorRegion.FULL) {
          source.getBoundsInScreen(bounds)
          if (!MonitorConfig.matchesRegion(bounds, screenHeight, region)) continue
        }
        if (source != null || event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
          event.text.mapNotNullTo(lines) { cleanText(it) }
        }
        if (source != null && source != root) {
          lines.addAll(collectAccessibleText(source, deadline, region, screenHeight))
        }
      } finally {
        source?.recycle()
      }
    }
    return lines
  }

  private fun handledByNotificationReader(packageName: String): Boolean {
    val settings = NotificationSettings.read(prefs)
    if (!settings.enabled) return false
    val mode = settings.app(packageName).mode
    val effective = if (mode == AppMode.DEFAULT) settings.otherApps else mode
    return effective != AppMode.IGNORE
  }

  private fun readNotifications(
    events: List<AccessibilityEvent>,
    pipeline: Pipeline.FeedbackReturner,
  ) {
    val vipKeywords = MonitorConfig.vipKeywords(prefs)
    for (event in events) {
      if (event.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) continue
      val packageName = event.packageName?.toString() ?: continue
      if (
        packageName == context.packageName ||
          isOverlayOrKeyboardPackage(packageName) ||
          !manuallyOrSelectedEnabled(prefs, packageName) ||
          handledByNotificationReader(packageName)
      ) {
        continue
      }
      val text = event.text.mapNotNull { cleanText(it) }
        .filter { recentNotifications.add(packageName to it) }
      while (recentNotifications.size > MAX_RECENT) {
        recentNotifications.remove(recentNotifications.first())
      }
      val entries = text.map {
        SpeechEntry(it, SpeechRole.PRIMARY, LiveCommentFilter.matchesVipKeyword(it, vipKeywords))
      }
      speakEntries(pipeline, packageName, entries)
    }
  }

  private fun newVisibleText(
    lines: List<String>,
    firstSnapshot: Boolean,
    allowSubtitleRepeat: Boolean,
  ): MutableList<String> {
    val seen = mutableMapOf<String, Int>()
    val added = mutableListOf<String>()
    for (line in lines) {
      val count = (seen[line] ?: 0) + 1
      seen[line] = count
      val previous = previousCounts[line] ?: 0
      val wasExactSeen = line in recent
      val isNew = remember(line)
      val isFuzzyDuplicate = !wasExactSeen && !isNew
      if (
        !firstSnapshot &&
          !isFuzzyDuplicate &&
          (isNew || (previous > 0 && count > previous) || (allowSubtitleRepeat && count > previous))
      ) {
        added.add(line)
      }
    }
    previousCounts = seen
    return added
  }

  private fun remember(text: String): Boolean {
    val exactNew = recent.add(text)
    if (recent.size > MAX_RECENT) recent.remove(recent.first())
    val fuzzy = LiveCommentFilter.fuzzyKey(text)
    if (fuzzy.isEmpty()) return exactNew
    val fuzzyNew = recentFuzzy.add(fuzzy)
    if (recentFuzzy.size > MAX_RECENT) recentFuzzy.remove(recentFuzzy.first())
    return exactNew && fuzzyNew
  }

  private fun cleanText(text: CharSequence?, maxChars: Int = MAX_GENERAL_CHARS): String? =
    text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.take(maxChars)

  private fun collectAccessibleText(
    root: AccessibilityNodeInfo,
    deadline: Long = SystemClock.uptimeMillis() + SCAN_BUDGET_MS,
    region: MonitorRegion = MonitorRegion.FULL,
    screenHeight: Int = 0,
    maxChars: Int = MAX_GENERAL_CHARS,
  ): List<String> {
    val lines = mutableListOf<String>()
    val visited = IntArray(1)
    val bounds = Rect()
    collectAccessibleTextRecursive(
      node = root,
      isRoot = true,
      deadline = deadline,
      region = region,
      screenHeight = screenHeight,
      maxChars = maxChars,
      bounds = bounds,
      visited = visited,
      out = lines,
    )
    return lines
  }

  private fun collectAccessibleTextRecursive(
    node: AccessibilityNodeInfo,
    isRoot: Boolean,
    deadline: Long,
    region: MonitorRegion,
    screenHeight: Int,
    maxChars: Int,
    bounds: Rect,
    visited: IntArray,
    out: MutableList<String>,
  ): Boolean {
    if (visited[0] >= MAX_NODES || SystemClock.uptimeMillis() > deadline) return false
    visited[0]++
    if (node.isPassword || node.isEditable || (!isRoot && !node.isVisibleToUser)) return false

    val children = node.childCount
    if (children == 0) {
      if (node.isVisibleToUser) {
        if (region != MonitorRegion.FULL) {
          node.getBoundsInScreen(bounds)
          if (!MonitorConfig.matchesRegion(bounds, screenHeight, region)) return false
        }
        val value = cleanText(node.text, maxChars) ?: cleanText(node.contentDescription, maxChars)
        if (value != null) {
          out.add(value)
          return true
        }
      }
      return false
    }

    var childContributed = false
    for (index in 0 until children) {
      if (visited[0] >= MAX_NODES || SystemClock.uptimeMillis() > deadline) break
      val child = node.getChild(index) ?: continue
      try {
        if (
          collectAccessibleTextRecursive(
            node = child,
            isRoot = false,
            deadline = deadline,
            region = region,
            screenHeight = screenHeight,
            maxChars = maxChars,
            bounds = bounds,
            visited = visited,
            out = out,
          )
        ) {
          childContributed = true
        }
      } finally {
        child.recycle()
      }
    }

    if (!childContributed && !isRoot && node.isVisibleToUser) {
      if (region != MonitorRegion.FULL) {
        node.getBoundsInScreen(bounds)
        if (!MonitorConfig.matchesRegion(bounds, screenHeight, region)) return false
      }
      val containerValue = cleanText(node.text, maxChars) ?: cleanText(node.contentDescription, maxChars)
      if (containerValue != null) {
        out.add(containerValue)
        return true
      }
    }
    return childContributed
  }

  private fun speakEntries(
    pipeline: Pipeline.FeedbackReturner,
    packageName: String,
    entries: List<SpeechEntry>,
    interruptFirst: Boolean = false,
  ) {
    if (entries.isEmpty()) return
    val primaryProfile = voiceProfile(prefs)
    val secondaryProfile = eventVoiceProfile(prefs).ifEmpty { primaryProfile }
    val stream = audioStream(prefs)
    val autoTranslate = MonitorConfig.effectiveAutoTranslate(prefs, packageName)

    val vipFirst = if (entries.any { it.vip } && entries.size > 1) {
      entries.filter { it.vip } + entries.filterNot { it.vip }
    } else {
      entries
    }
    val ordered = if (secondaryProfile != primaryProfile && vipFirst.size > 1) {
      val vips = vipFirst.filter { it.vip }
      val nonVips = vipFirst.filterNot { it.vip }
      vips + nonVips.filter { it.role == SpeechRole.PRIMARY } +
        nonVips.filter { it.role == SpeechRole.SECONDARY }
    } else {
      vipFirst
    }

    ordered.forEachIndexed { index, entry ->
      val profile = if (entry.role == SpeechRole.SECONDARY) secondaryProfile else primaryProfile
      val queueMode = if ((index == 0 && interruptFirst) || (index == 0 && entry.vip)) {
        SpeechController.QUEUE_MODE_INTERRUPT
      } else {
        SpeechController.QUEUE_MODE_QUEUE
      }
      if (autoTranslate && LiveCommentFilter.isLikelyForeign(entry.text)) {
        speakWithTranslation(pipeline, packageName, entry, profile, stream, queueMode)
      } else {
        deliverSpeech(pipeline, packageName, entry.text, entry.vip, profile, stream, queueMode)
      }
    }
  }

  private fun speakWithTranslation(
    pipeline: Pipeline.FeedbackReturner,
    packageName: String,
    entry: SpeechEntry,
    profile: String,
    stream: String,
    queueMode: Int,
  ) {
    val sepIndex = entry.text.indexOf(COMMENT_SEPARATOR)
    val prefix = if (sepIndex >= 0) entry.text.substring(0, sepIndex + COMMENT_SEPARATOR.length) else ""
    val body = if (sepIndex >= 0) entry.text.substring(sepIndex + COMMENT_SEPARATOR.length).trim() else entry.text
    val cached = translationCache[body]
    if (cached != null) {
      deliverSpeech(pipeline, packageName, "$prefix$cached", entry.vip, profile, stream, queueMode)
      return
    }
    val capturedRevision = revision
    translator.translate(
      body,
      object : OfflineTranslator.TranslateCallback {
        override fun onSuccess(translatedText: String) {
          val resolved = translatedText.trim().ifEmpty { body }
          handler.post {
            translationCache[body] = resolved
            if (revision == capturedRevision && canRead()) {
              deliverSpeech(pipeline, packageName, "$prefix$resolved", entry.vip, profile, stream, queueMode)
            }
          }
        }

        override fun onFailure() {
          handler.post {
            if (revision == capturedRevision && canRead()) {
              deliverSpeech(pipeline, packageName, entry.text, entry.vip, profile, stream, queueMode)
            }
          }
        }
      },
    )
  }

  private fun deliverSpeech(
    pipeline: Pipeline.FeedbackReturner,
    packageName: String,
    text: String,
    vip: Boolean,
    profile: String,
    stream: String,
    queueMode: Int,
  ) {
    MonitorHistory.record(text, packageName, vip)
    val speechParams = Bundle().apply {
      putString(SpeechControllerImpl.SPEECH_PARAM_VOICE_PROFILE, profile)
      putString(SpeechControllerImpl.SPEECH_PARAM_AUDIO_STREAM, stream)
    }
    pipeline.returnFeedback(
      EVENT_ID_UNTRACKED,
      Feedback.speech(
        text,
        SpeakOptions.create()
          .setQueueMode(queueMode)
          .setSpeechParams(speechParams)
          .setFlags(
            FeedbackItem.FLAG_NO_HISTORY or
              FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE,
          ),
      ),
    )
  }
}
