package com.google.android.accessibility.talkback.tutorial

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.R

object LiveAppCoach {
  private const val CHANNEL_ID = "meridian_live_coach"
  private const val NOTIFICATION_ID = 9301
  private const val ACTION_REPEAT = "io.github.aaron_gh.meridian.COACH_REPEAT"
  private const val ACTION_RETURN = "io.github.aaron_gh.meridian.COACH_RETURN"
  private const val MIN_ANNOUNCE_GAP_MS = 2800L

  @Volatile var active: Boolean = false
    private set

  private var activeScript: RealAppCoachScript? = null
  private var returnChapterId: String? = null
  private var stage: AppCoachStage = AppCoachStage.ENTER_APP
  private var seenList = false
  private var seenDetail = false
  private var lastPrompt: String = ""
  private var lastSpokenAtMs = 0L
  private var receiverRegistered = false
  private var receiverContext: Context? = null

  private val controlReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent?) {
        if (!active) return
        when (intent?.action) {
          ACTION_REPEAT -> repeatCurrentStep(context)
          ACTION_RETURN -> returnToTutorial(context)
        }
      }
    }

  internal fun classifyScreen(
    textSample: String,
    listMarkers: List<String>,
    detailMarkers: List<String>,
  ): AppCoachStage? {
    val lower = textSample.lowercase()
    if (detailMarkers.any { lower.contains(it.lowercase()) }) {
      return AppCoachStage.DETAIL_SCREEN
    }
    if (listMarkers.any { lower.contains(it.lowercase()) }) {
      return AppCoachStage.LIST_SCREEN
    }
    return null
  }

  internal fun nextStageAfterVisit(
    current: AppCoachStage,
    detected: AppCoachStage?,
    visitedList: Boolean,
    visitedDetail: Boolean,
    hasDistinctDetail: Boolean,
  ): AppCoachStage {
    if (current == AppCoachStage.DONE) return AppCoachStage.DONE
    if (hasDistinctDetail && visitedList && visitedDetail) {
      return AppCoachStage.DONE
    }
    if (!hasDistinctDetail && (visitedList || visitedDetail)) {
      return AppCoachStage.DONE
    }
    return detected ?: current
  }

  @JvmStatic
  fun start(context: Context, script: RealAppCoachScript, chapterId: String) {
    val app = context.applicationContext
    active = true
    activeScript = script
    returnChapterId = chapterId
    stage = AppCoachStage.ENTER_APP
    seenList = false
    seenDetail = false
    lastSpokenAtMs = 0L
    lastPrompt = app.getString(script.enterRes)
    registerReceiver(app)
    postNotification(app, script, lastPrompt)
    TutorialVoice.speakAfterFocus(app, lastPrompt, delayMs = 800L)
  }

  @JvmStatic
  fun repeatCurrentStep(context: Context) {
    if (!active || lastPrompt.isBlank()) return
    TutorialVoice.speak(context.applicationContext, lastPrompt, interrupt = true)
  }

  @JvmStatic
  fun returnToTutorial(context: Context) {
    val app = context.applicationContext
    val chapter = returnChapterId
    stop(app)
    val intent =
      MeridianTutorialActivity.intent(app, chapterId = chapter, openMap = false).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      }
    runCatching { app.startActivity(intent) }
  }

  @JvmStatic
  fun stop(context: Context) {
    val app = context.applicationContext
    active = false
    activeScript = null
    returnChapterId = null
    stage = AppCoachStage.ENTER_APP
    seenList = false
    seenDetail = false
    lastPrompt = ""
    cancelNotification(app)
    unregisterReceiver()
    TutorialVoice.stop(app)
  }

  @JvmStatic
  fun onAccessibilityEvent(context: Context, event: AccessibilityEvent?) {
    if (!active || event == null) return
    val script = activeScript ?: return
    val pkg = event.packageName?.toString() ?: return
    if (pkg == context.packageName) {
      return
    }
    if (pkg !in script.packageNames) {
      return
    }
    val type = event.eventType
    if (
      type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
        type != AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED &&
        type != AccessibilityEvent.TYPE_VIEW_CLICKED
    ) {
      return
    }
    val sample = buildEventText(event)
    if (sample.isBlank()) return
    val detected = classifyScreen(sample, script.listMarkers, script.detailMarkers)
    if (detected == AppCoachStage.LIST_SCREEN) seenList = true
    if (detected == AppCoachStage.DETAIL_SCREEN) seenDetail = true
    val hasDistinctDetail = script.detailMarkers.isNotEmpty() && script.detailCoachRes != 0
    val next =
      nextStageAfterVisit(
        current = stage,
        detected = detected,
        visitedList = seenList,
        visitedDetail = seenDetail,
        hasDistinctDetail = hasDistinctDetail,
      )
    if (next == stage) return
    val now = SystemClock.uptimeMillis()
    if (now - lastSpokenAtMs < MIN_ANNOUNCE_GAP_MS && next != AppCoachStage.DONE) return
    stage = next
    val promptRes =
      when (next) {
        AppCoachStage.ENTER_APP -> script.enterRes
        AppCoachStage.LIST_SCREEN -> script.listCoachRes
        AppCoachStage.DETAIL_SCREEN -> script.detailCoachRes
        AppCoachStage.DONE -> script.doneRes
      }
    if (promptRes == 0) return
    val prompt = context.getString(promptRes)
    lastPrompt = prompt
    lastSpokenAtMs = now
    postNotification(context, script, prompt)
    TutorialVoice.speakAfterFocus(context, prompt, delayMs = 700L)
  }

  private fun buildEventText(event: AccessibilityEvent): String {
    val sb = StringBuilder()
    event.contentDescription?.let { sb.append(it).append(' ') }
    for (item in event.text) {
      if (!item.isNullOrBlank()) sb.append(item).append(' ')
    }
    event.className?.let { sb.append(it).append(' ') }
    val source = runCatching { event.source }.getOrNull()
    if (source != null) {
      try {
        source.viewIdResourceName?.let { sb.append(it).append(' ') }
        source.contentDescription?.let { sb.append(it).append(' ') }
        source.text?.let { sb.append(it).append(' ') }
      } finally {
        runCatching { source.recycle() }
      }
    }
    return sb.toString()
  }

  private fun registerReceiver(app: Context) {
    if (receiverRegistered) return
    val filter =
      IntentFilter().apply {
        addAction(ACTION_REPEAT)
        addAction(ACTION_RETURN)
      }
    runCatching {
      ContextCompat.registerReceiver(app, controlReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
      receiverRegistered = true
      receiverContext = app
    }
  }

  private fun unregisterReceiver() {
    if (!receiverRegistered) return
    runCatching { receiverContext?.unregisterReceiver(controlReceiver) }
    receiverRegistered = false
    receiverContext = null
  }

  private fun postNotification(app: Context, script: RealAppCoachScript, body: String) {
    val nm = app.getSystemService(NotificationManager::class.java) ?: return
    if (!nm.areNotificationsEnabled()) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val ch =
        NotificationChannel(
          CHANNEL_ID,
          app.getString(R.string.mtut_live_coach_channel),
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          setSound(null, null)
          enableVibration(false)
        }
      nm.createNotificationChannel(ch)
    }
    val repeatPi =
      PendingIntent.getBroadcast(
        app,
        9302,
        Intent(ACTION_REPEAT).setPackage(app.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val returnPi =
      PendingIntent.getBroadcast(
        app,
        9303,
        Intent(ACTION_RETURN).setPackage(app.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val title = app.getString(R.string.mtut_live_coach_title, app.getString(script.appNameRes))
    val builder =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Notification.Builder(app, CHANNEL_ID)
      } else {
        Notification.Builder(app)
      }
    val notif =
      builder
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(Notification.BigTextStyle().bigText(body))
        .setContentIntent(returnPi)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .addAction(0, app.getString(R.string.mtut_btn_repeat), repeatPi)
        .addAction(0, app.getString(R.string.mtut_btn_back_to_tutorial), returnPi)
        .build()
    runCatching { nm.notify(NOTIFICATION_ID, notif) }
  }

  private fun cancelNotification(app: Context) {
    runCatching {
      app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }
  }
}
