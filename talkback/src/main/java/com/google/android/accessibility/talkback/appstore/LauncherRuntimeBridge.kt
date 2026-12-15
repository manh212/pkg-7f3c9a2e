package com.google.android.accessibility.talkback.appstore

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.ResultReceiver
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.os.UserManagerCompat
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.talkback.notificationlist.NotificationListService
import com.google.android.accessibility.talkback.notifications.NotificationReader
import android.content.Intent
import android.graphics.BitmapFactory
import com.google.android.accessibility.talkback.commands.AppGestureFragment
import com.google.android.accessibility.talkback.commands.Commands
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.directtouch.DirectTouchSettings
import com.google.android.accessibility.talkback.gesture.TapTextSequenceRunner
import com.google.android.accessibility.talkback.floatingkeys.LegacyFloatingKeyMigration
import com.google.android.accessibility.talkback.labeling.LabelManagerPackageActivity
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.recognition.QrBarcodeRecognizer
import com.google.android.accessibility.talkback.timer.CountdownAlarm
import com.google.android.accessibility.talkback.timer.Stopwatch
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.util.function.Consumer

object LauncherRuntimeBridge {
  const val SETTINGS = "meridian_launcher_runtime"
  const val ENABLED = "keys_runtime_enabled"
  const val SYNC = 0
  const val STATE = 1
  const val RECORD = 2
  const val PLAY = 3
  const val DISMISS = 4
  const val OPEN_PANEL = 5
  const val RUN_COMMAND = 6
  const val SEARCH_COMMANDS = 7
  const val SYNC_MACROS = 8
  const val TOGGLE_DIRECT_TOUCH = 9
  const val OPEN_A11Y_SETTINGS = 10
  const val RECOGNIZE_QR = 11
  const val KEY_NAME = "name"
  const val KEY_PACKAGE = "package"
  const val KEY_CLASS = "class"
  const val KEY_STEPS = "steps"
  const val KEY_COUNTS_ONLY = "counts_only"
  private const val RUNTIME_ENTRY = "com.ngocnhi.meridian.MeridianKeysService"
  private const val REC_PENDING = "rec_pending"
  private const val NOTIFICATION_LIMIT = 200_000
  private const val NOTIFICATION_REBIND_INTERVAL_MS = 4_000L
  private const val PLUGIN_CHECK_INTERVAL_MS = 2_000L
  private val main = Handler(Looper.getMainLooper())
  private val notificationWorker by lazy {
    val thread = HandlerThread("meridian-launcher-notifications", Process.THREAD_PRIORITY_BACKGROUND)
    thread.start()
    Handler(thread.looper)
  }

  private var notificationRequestRunning = false
  private var lastRebindAt = -NOTIFICATION_REBIND_INTERVAL_MS

  private var runtime: MeridianLauncherRuntime? = null
  private var version = 0
  private var checkedAt = -PLUGIN_CHECK_INTERVAL_MS
  private var macroFeedbackSuppressed = false

  fun preferences(context: Context): SharedPreferences =
    context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)

  fun isSetting(key: String): Boolean =
    key.startsWith("keys_") || key.startsWith("nav_") || key.startsWith("fn_") ||
      key == "side_mode" || key == "phone_brand"

  @JvmStatic
  fun hasLegacyFloatingKeys(context: Context): Boolean {
    if (!UserManagerCompat.isUserUnlocked(context)) return false
    return preferences(context).getBoolean(ENABLED, false) &&
      PluginManager.readManifest(context, MeridianLauncherIntegration.PLUGIN_ID)?.minHostApi ==
        MeridianLauncherIntegration.RUNTIME_API
  }

  @JvmStatic
  fun onEvent(context: Context, event: AccessibilityEvent) {
    if (LauncherLayoutReader.isImporting()) return
    if (!UserManagerCompat.isUserUnlocked(context)) return
    if (event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
      event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
      event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED &&
      !(macroFeedbackSuppressed &&
        event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    ) return
    try {
      if (runtime == null && !preferences(context).getBoolean(ENABLED, false)) return
      if (PauseController.isPaused()) {
        stop()
        return
      }
      val now = SystemClock.uptimeMillis()
      if (now - checkedAt >= PLUGIN_CHECK_INTERVAL_MS) {
        checkedAt = now
        ensureRuntime(context, false)
      }
      val active = runtime
      val wasRecording = active?.isRecording() == true
      active?.onAccessibilityEvent(event)
      if (wasRecording && active?.isRecording() != true) {
        TalkBackService.getInstance()?.updateDoubleTapFlag()
      }
    } catch (e: RuntimeException) {
      reportError(e)
      stop()
    } catch (e: LinkageError) {
      reportError(e)
      stop()
    }
  }

  @JvmStatic
  fun isRecording(): Boolean = TapTextSequenceRunner.isRecording() || recordingSafely(runtime)

  private fun recordingSafely(active: MeridianLauncherRuntime?): Boolean =
    try {
      active?.isRecording() == true
    } catch (error: RuntimeException) {
      reportError(error)
      false
    } catch (error: LinkageError) {
      reportError(error)
      false
    }

  @JvmStatic
  fun onUserClick(node: AccessibilityNodeInfo) {
    val active = runtime ?: return
    try {
      if (!active.isRecording()) return
      active.onUserClick(node)
    } catch (e: RuntimeException) {
      reportError(e)
    } catch (e: LinkageError) {
      reportError(e)
    }
  }

  @JvmStatic
  fun stop() {
    val old = runtime
    runtime = null
    version = 0
    val wasRecording = recordingSafely(old)
    TapTextSequenceRunner.stopAll()
    runCatching { old?.disconnect() }.onFailure { reportError(it) }
    setMacroFeedbackSuppressed(false)
    if (wasRecording) TalkBackService.getInstance()?.updateDoubleTapFlag()
  }

  private fun setMacroFeedbackSuppressed(suppressed: Boolean) {
    if (macroFeedbackSuppressed == suppressed) return
    macroFeedbackSuppressed = suppressed
    TalkBackService.getInstance()?.setLauncherMacroFeedbackSuppressed(suppressed)
  }

  @JvmStatic
  fun handle(context: Context, command: Int, fields: Bundle, receiver: ResultReceiver?) {
    val prefs = preferences(context)
    when (command) {
      SYNC -> {
        val installed = PluginManager.readManifest(context, MeridianLauncherIntegration.PLUGIN_ID)
        if ((installed?.minHostApi ?: 0) >= MeridianLauncherIntegration.EXTENDED_RUNTIME_API) {
          LegacyFloatingKeyMigration.migrate(context, fields)
          TalkBackService.getInstance()?.updateFloatingKeys()
          return
        }
        val previous = prefs.all.filterKeys(::isSetting)
        val settings = fields.keySet().filter(::isSetting).mapNotNull { key ->
          when (val value = fields.get(key)) {
            is Boolean, is Float -> key to value
            is String -> key to value.take(512)
            else -> null
          }
        }.toMap()
        if (previous != settings) {
          val edit = prefs.edit()
          (previous.keys - settings.keys).forEach(edit::remove)
          settings.forEach { (key, value) ->
            if (previous[key] == value) return@forEach
            when (value) {
              is Boolean -> edit.putBoolean(key, value)
              is Float -> edit.putFloat(key, value)
              is String -> edit.putString(key, value)
            }
          }
          edit.apply()
          if (previous[ENABLED] == true && settings[ENABLED] != true) stop()
        }
        if (settings[ENABLED] == true) ensureRuntime(context, false)
        TalkBackService.getInstance()?.updateFloatingKeys()
      }
      STATE -> if (receiver != null) requestState(
        context.applicationContext, receiver, fields.getBoolean(KEY_COUNTS_ONLY),
      )
      DISMISS -> {
        if (!canReadNotifications(context)) return
        val listener = NotificationListService.instance ?: return
        val key = fields.getString(KEY_NAME)
        val app = context.applicationContext
        notificationWorker.post {
          runCatching {
            if (canReadNotifications(app)) {
              activeNotifications(app, listener)
                .filter { it.isClearable && (key == null || it.key == key) }
                .forEach { listener.cancelNotification(it.key) }
            }
          }.onFailure(::reportError)
        }
      }
      OPEN_PANEL -> {
        if (!TalkBackService.isServiceActive() || PauseController.isPaused()) return
        TalkBackService.getInstance()?.performGlobalAction(
          if (fields.getBoolean(KEY_NAME)) AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
          else AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
        )
      }
      RUN_COMMAND -> {
        val value = fields.getString(KEY_NAME).orEmpty()
        val canResume = value == context.getString(R.string.shortcut_value_pause_or_resume_feedback)
        if (value.isNotEmpty() && TalkBackService.isServiceActive() && (!PauseController.isPaused() || canResume) &&
          context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true
        ) {
          TalkBackService.getInstance()?.let { service ->
            if (PluginStateCleaner.isUninstalledPluginCommand(service, value)) {
              return@let
            }
            if (Commands.label(service, value) != null) {
              service.performUnifiedCommand(value)
            } else {
              service.speakFloatingKeyFeedback(service.getString(R.string.command_launcher_unavailable))
            }
          }
        }
      }
      SEARCH_COMMANDS -> {
        if (receiver == null) return
        val query = fields.getString(KEY_NAME).orEmpty().take(120)
        val app = context.applicationContext
        notificationWorker.post {
          runCatching {
            val matches = Commands.searchForLauncher(app, query)
            val data = Bundle().apply {
              putStringArrayList(MeridianLauncherRuntimeHost.COMMAND_VALUES, ArrayList(matches.map { it.value }))
              putStringArrayList(MeridianLauncherRuntimeHost.COMMAND_LABELS, ArrayList(matches.map { it.label }))
            }
            sendResult(receiver, 1, data)
          }.onFailure {
            reportError(it)
            sendResult(receiver, 0, null)
          }
        }
      }
      SYNC_MACROS -> {
        LauncherMacroCommands.saveSyncedJson(context.applicationContext, fields.getString(KEY_STEPS).orEmpty())
      }
      TOGGLE_DIRECT_TOUCH -> {
        val pkg = fields.getString(KEY_PACKAGE).orEmpty()
        if (pkg.isEmpty() || pkg == context.packageName ||
          context.packageManager.getLaunchIntentForPackage(pkg) == null
        ) {
          if (receiver != null) sendResult(receiver, 0, null)
          return
        }
        val mainPrefs = SharedPreferencesUtils.getSharedPreferences(context.applicationContext)
        val next = !DirectTouchSettings.isAppEnabled(mainPrefs, pkg)
        DirectTouchSettings.setAppEnabled(mainPrefs, pkg, next)
        if (receiver != null) {
          sendResult(receiver, 1, Bundle().apply {
            putBoolean(MeridianLauncherRuntimeHost.DIRECT_TOUCH_ENABLED, next)
            putBoolean(MeridianLauncherRuntimeHost.DIRECT_TOUCH_MASTER_ENABLED,
              DirectTouchSettings.isMasterEnabled(mainPrefs))
          })
        }
      }
      OPEN_A11Y_SETTINGS -> {
        val pkg = fields.getString(KEY_PACKAGE).orEmpty()
        val target = fields.getString(KEY_NAME).orEmpty()
        if (pkg.isEmpty() || context.packageManager.getLaunchIntentForPackage(pkg) == null) return
        val intent =
          if (target == "custom_labels") {
            Intent(context, LabelManagerPackageActivity::class.java).apply {
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
              putExtra(LabelManagerPackageActivity.EXTRA_PACKAGE_NAME, pkg)
            }
          } else {
            if (target != "app_gestures") return
            Intent(context, TalkBackPreferencesActivity.TalkBackSubSettings::class.java).apply {
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
              putExtra(TalkBackPreferencesActivity.FRAGMENT_NAME, AppGestureFragment::class.java.name)
              putExtra(TalkBackPreferencesActivity.FRAGMENT_ARGS, Bundle().apply {
                putString(AppGestureFragment.ARG_PACKAGE, pkg)
              })
            }
          }
        runCatching { context.startActivity(intent) }.onFailure(::reportError)
      }
      RECOGNIZE_QR -> {
        if (receiver == null) return
        val path = fields.getString(KEY_NAME).orEmpty()
        val app = context.applicationContext
        notificationWorker.post {
          val suggestion = runCatching {
            if (!MeridianReaderGate.isEnabled(app)) return@runCatching null
            val directory = app.filesDir.canonicalFile
            val image = File(path).canonicalFile
            if (image.parentFile != directory || !QR_FILE_NAME.matches(image.name) ||
              image.length() !in 1L..8_000_000L
            ) return@runCatching null
            val bitmapPath = image.path
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(bitmapPath, bounds)
            if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return@runCatching null
            val bmp = BitmapFactory.decodeFile(bitmapPath, BitmapFactory.Options().apply {
              if (maxOf(bounds.outWidth, bounds.outHeight) > 2048) inSampleSize = 2
            }) ?: return@runCatching null
            try {
              QrBarcodeRecognizer(app).decode(bmp)?.spokenText?.take(80)
            } finally {
              bmp.recycle()
            }
          }.onFailure(::reportError).getOrNull()
            ?.takeIf { MeridianReaderGate.isEnabled(app) }
          sendResult(receiver, if (!suggestion.isNullOrBlank()) 1 else 0, Bundle().apply {
            putString(MeridianLauncherRuntimeHost.QR_SUGGESTION, suggestion.orEmpty())
          })
        }
      }
      RECORD, PLAY -> {
        val packageName = fields.getString(KEY_PACKAGE).orEmpty()
        if (packageName.isEmpty() || packageName == context.packageName ||
          context.packageManager.getLaunchIntentForPackage(packageName) == null
        ) {
          if (receiver != null) sendResult(receiver, 0, null)
          return
        }
        val service = TalkBackService.getInstance()
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (service == null || !TalkBackService.isServiceActive() || PauseController.isPaused() ||
          LauncherLayoutReader.isImporting() || DeviceLicenseManager.restricted(service) ||
          keyguard?.isKeyguardLocked == true
        ) {
          if (receiver != null) sendResult(receiver, 0, null)
          return
        }
        val name = fields.getString(KEY_NAME).orEmpty().take(120)
        val ok = runCatching {
          if (command == RECORD) {
            TapTextSequenceRunner.startRecordingForLauncher(service, packageName, name)
            true
          } else {
            val className = fields.getString(KEY_CLASS).orEmpty()
            val steps = fields.getString(KEY_STEPS).orEmpty().take(24_000)
            TapTextSequenceRunner.playLauncherMacro(service, packageName, className, steps)
          }
        }.onFailure { reportError(it) }.getOrDefault(false)
        if (receiver != null) sendResult(receiver, if (ok) 1 else 0, null)
      }
    }
  }

  private fun ensureRuntime(context: Context, forAction: Boolean): MeridianLauncherRuntime? {
    val service = TalkBackService.getInstance()
    val prefs = preferences(context)
    val keyguard = context.getSystemService(KeyguardManager::class.java)
    if (service == null || !TalkBackService.isServiceActive() || PauseController.isPaused() ||
      LauncherLayoutReader.isImporting() || DeviceLicenseManager.restricted(service) || keyguard?.isKeyguardLocked == true
    ) {
      stop()
      return null
    }
    val manifest = PluginManager.readManifest(context, MeridianLauncherIntegration.PLUGIN_ID)
    if (manifest == null || !MeridianLauncherIntegration.isLauncher(manifest) ||
      manifest.minHostApi < MeridianLauncherIntegration.RUNTIME_API
    ) {
      stop()
      return null
    }
    if (runtime != null && version == manifest.versionCode) return runtime
    if (!forAction && !prefs.getBoolean(ENABLED, false)) return null
    stop()
    val active = runCatching {
      val cls = PluginManager.loadClassOrNull(context, manifest.id, RUNTIME_ENTRY) ?: return null
      val next = cls.getDeclaredConstructor(Context::class.java).newInstance(service) as MeridianLauncherRuntime
      try {
        next.connect(service, ComponentName(service, MeridianLauncherActivity::class.java), prefs) {
          runCatching {
            val listener = NotificationListService.instance
            if (listener != null && canReadNotifications(context)) {
              activeNotifications(context, listener).sortedByDescending { it.postTime }
            } else emptyList()
          }.onFailure(::reportError).getOrDefault(emptyList())
        }
        next.setMacroFeedbackListener(::setMacroFeedbackSuppressed)
      } catch (error: Throwable) {
        runCatching { next.disconnect() }.onFailure(::reportError)
        throw error
      }
      next
    }.onFailure { reportError(it) }.getOrNull()
    if (active != null) {
      runtime = active
      version = manifest.versionCode
    }
    return active
  }

  private fun requestState(context: Context, receiver: ResultReceiver, countsOnly: Boolean) {
    LauncherBadgeReceiver.register(context)
    if (!canReadNotifications(context) || !TalkBackService.isServiceActive()) {
      sendState(context, receiver, null, includeLayout = !countsOnly)
      return
    }
    val listener = NotificationListService.instance
    val now = SystemClock.uptimeMillis()
    if (listener != null || now - lastRebindAt >= NOTIFICATION_REBIND_INTERVAL_MS) {
      if (listener == null) lastRebindAt = now
      NotificationListService.keepConnected(context, 8_000)
    }
    if (listener == null) {
      sendState(context, receiver, null, includeLayout = !countsOnly)
      return
    }
    if (notificationRequestRunning) {
      sendResult(receiver, 0, null)
      return
    }
    notificationRequestRunning = true
    if (!notificationWorker.post {
        runCatching {
          val active = activeNotifications(context, listener, includePluginCounts = true)
          val counts = snapshotCounts(context, active)
          // Same-package messages are counted by plugin only. Do not expose their
          // private payloads or PendingIntents to the launcher.
          val notifications = if (countsOnly) arrayListOf() else
            snapshot(active.filterNot { it.packageName == context.packageName })
          val ready = listener === NotificationListService.instance &&
            TalkBackService.isServiceActive() && canReadNotifications(context)
          sendState(context, receiver, if (ready) counts else null, if (ready) notifications else arrayListOf(), includeLayout = !countsOnly)
        }.onFailure {
          reportError(it)
          sendResult(receiver, 0, null)
        }
        main.post { notificationRequestRunning = false }
      }) {
      notificationRequestRunning = false
      sendResult(receiver, 0, null)
    }
  }

  private fun sendState(
    context: Context,
    receiver: ResultReceiver,
    counts: Bundle?,
    notifications: ArrayList<StatusBarNotification> = arrayListOf(),
    includeLayout: Boolean = false,
  ) {
    val prefs = preferences(context)
    val recording = prefs.getString(REC_PENDING, null)
    val timerSummary = buildTimerStatus(context)
    val data = Bundle().apply {
      putString(MeridianLauncherRuntimeHost.RECORDING, recording)
      putBundle(MeridianLauncherRuntimeHost.NOTIFICATION_COUNTS, counts ?: Bundle())
      putParcelableArrayList(MeridianLauncherRuntimeHost.NOTIFICATIONS, notifications)
      putBoolean(MeridianLauncherRuntimeHost.NOTIFICATIONS_READY, counts != null)
      if (includeLayout) LauncherVoiceLayout.take(context)?.let { putBundle("launcher_voice_layout", it) }
      if (counts != null && canReadNotifications(context)) putAll(LauncherBadgeReceiver.snapshot(context))
      if (timerSummary.isNotEmpty()) {
        putString(MeridianLauncherRuntimeHost.TIMER_STATUS, timerSummary)
      }
    }
    if (sendResult(receiver, 1, data)) {
      if (recording != null) {
        main.post {
          if (prefs.getString(REC_PENDING, null) == recording) prefs.edit().remove(REC_PENDING).apply()
        }
      }
    } else {
      sendResult(receiver, 0, null)
    }
  }

  @JvmStatic
  fun sendResult(receiver: ResultReceiver, code: Int, data: Bundle?): Boolean =
    runCatching { receiver.send(code, data) }.onFailure(::reportError).isSuccess

  private fun canReadNotifications(context: Context): Boolean =
    context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true &&
      NotificationListService.isAccessGranted(context)

  private fun notificationBucket(context: Context, item: StatusBarNotification): String? {
    val pkg = item.packageName ?: return null
    if (pkg != context.packageName) return pkg
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
    val ch = item.notification?.channelId ?: return null
    return when {
      ch.startsWith("doc_bao_") -> "plugin:meridian_docbao"
      ch == "tin_moi" || ch == "tin_moi_am_rieng" || ch == "thong_tin" -> "plugin:meridian_sms"
      ch == "incoming" || ch == "ongoing" || ch == "missed" || ch == "blocked" || ch == "sos" -> "plugin:meridian_phone"
      ch == "fm_smart_downloads" || ch == "file_ops" || ch == "wifi_share" -> "plugin:meridian_file_manager"
      ch == "radio_playback" || ch == "radio_notice" -> "plugin:meridian_radio"
      ch == "meridian_music_playback" -> "plugin:meridian_music"
      ch == "recording" || ch == "recording_done" || ch == "recorder_playback" || ch == "call_speaker" -> "plugin:meridian_recorder"
      else -> null
    }
  }

  private fun activeNotifications(
    context: Context,
    listener: NotificationListService,
    includePluginCounts: Boolean = false,
  ) =
    listener.activeNotifications.orEmpty().filter {
      it.user == Process.myUserHandle() && it.notification != null &&
        (it.packageName != context.packageName || (includePluginCounts && notificationBucket(context, it) != null))
    }

  internal fun readLatestNotification(context: Context, speak: Consumer<String>) {
    if (!canReadNotifications(context) || !TalkBackService.isServiceActive()) {
      speak.accept(context.getString(R.string.command_device_notification_access))
      return
    }
    NotificationListService.keepConnected(context, 8_000)
    val app = context.applicationContext
    val delay = if (NotificationListService.instance == null) 1_000L else 0L
    main.postDelayed({
      val listener = NotificationListService.instance
      if (listener == null) {
        speak.accept(app.getString(R.string.command_device_notifications_connecting))
      } else {
        notificationWorker.post {
          val text = runCatching {
            val item = activeNotifications(app, listener)
              .filterNot { it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 }
              .maxByOrNull { it.postTime } ?: return@runCatching null
            val extras = item.notification.extras
            listOfNotNull(
              NotificationReader.appName(app, item.packageName),
              extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.take(240),
              extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.take(400),
            ).filter { it.isNotBlank() }.joinToString(", ")
          }.onFailure(::reportError).getOrNull()
          main.post {
            if (TalkBackService.isServiceActive() && !PauseController.isPaused() &&
              runCatching { canReadNotifications(app) }.getOrDefault(false)
            ) speak.accept(text ?: app.getString(R.string.command_device_no_active_notifications))
          }
        }
      }
    }, delay)
  }

  private fun snapshot(items: List<StatusBarNotification>): ArrayList<StatusBarNotification> {
    val result = arrayListOf<StatusBarNotification>()
    var bytes = 0
    for (item in items.sortedByDescending { it.postTime }) {
      val parcel = Parcel.obtain()
      val size = try {
        item.writeToParcel(parcel, 0)
        parcel.dataSize()
      } catch (_: RuntimeException) {
        continue
      } finally {
        parcel.recycle()
      }
      if (size > NOTIFICATION_LIMIT - bytes) continue
      result.add(item)
      bytes += size
    }
    return result
  }

  private fun snapshotCounts(context: Context, items: List<StatusBarNotification>): Bundle {
    val fresh = HashMap<String, Int>()
    val summaryOnly = HashMap<String, Int>()
    for (item in items) {
      val pkg = notificationBucket(context, item) ?: continue
      val notice = item.notification ?: continue
      if (pkg == "android" || item.isOngoing || !item.isClearable) continue
      val summary = (notice.flags and Notification.FLAG_GROUP_SUMMARY) != 0
      if (summary) {
        if (notice.number > 0) {
          summaryOnly[pkg] = maxOf(summaryOnly[pkg] ?: 0, notice.number)
        }
        continue
      }
      val messages = runCatching {
        @Suppress("DEPRECATION")
        notice.extras?.getParcelableArray(Notification.EXTRA_MESSAGES)
      }.getOrNull()
      val count = if (messages != null && messages.isNotEmpty()) messages.size else maxOf(notice.number, 1)
      fresh[pkg] = (fresh[pkg] ?: 0) + count
    }
    for ((pkg, count) in summaryOnly) {
      fresh.putIfAbsent(pkg, count)
    }
    return Bundle().apply {
      for ((pkg, count) in fresh) {
        putInt(pkg, count)
      }
    }
  }

  private fun buildTimerStatus(context: Context): String {
    val parts = mutableListOf<String>()
    runCatching {
      if (Stopwatch.isRunning(context)) {
        val elapsed = Stopwatch.elapsedText(context)
        if (!elapsed.isNullOrBlank()) parts.add("Bấm giờ $elapsed")
      }
    }
    runCatching {
      val now = System.currentTimeMillis()
      val active = CountdownAlarm.alarms(context).filter { it.deadlineMillis > now }
      if (active.isNotEmpty()) {
        val next = active.minBy { it.deadlineMillis }
        val mins = maxOf(1L, (next.deadlineMillis - now + 59_999L) / 60_000L)
        val label = if (next.name.isNotBlank()) next.name else "Hẹn giờ"
        parts.add("$label còn $mins phút")
      }
    }
    return parts.joinToString(", ")
  }

  private fun reportError(error: Throwable) {
    LogUtils.e("LauncherRuntimeBridge", error, "Meridian Launcher runtime operation failed")
  }

  private val QR_FILE_NAME = Regex("qr_[0-9]+[.]png")
}
