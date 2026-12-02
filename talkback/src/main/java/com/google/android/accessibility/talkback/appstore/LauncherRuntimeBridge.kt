package com.google.android.accessibility.talkback.appstore

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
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
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.talkback.notificationlist.NotificationListService
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.libraries.accessibility.utils.log.LogUtils

object LauncherRuntimeBridge {
  const val SETTINGS = "meridian_launcher_runtime"
  const val ENABLED = "keys_runtime_enabled"
  const val SYNC = 0
  const val STATE = 1
  const val RECORD = 2
  const val PLAY = 3
  const val DISMISS = 4
  const val OPEN_PANEL = 5
  const val KEY_NAME = "name"
  const val KEY_PACKAGE = "package"
  const val KEY_CLASS = "class"
  const val KEY_STEPS = "steps"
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

  fun preferences(context: Context): SharedPreferences =
    context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)

  fun isSetting(key: String): Boolean =
    key.startsWith("keys_") || key.startsWith("nav_") || key.startsWith("fn_") ||
      key == "side_mode" || key == "phone_brand"

  @JvmStatic
  fun onEvent(context: Context, event: AccessibilityEvent) {
    if (LauncherLayoutReader.isImporting()) return
    if (event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
      event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
      event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED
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
      runtime?.onAccessibilityEvent(event)
    } catch (e: RuntimeException) {
      reportError(e)
      stop()
    } catch (e: LinkageError) {
      reportError(e)
      stop()
    }
  }

  @JvmStatic
  fun stop() {
    val old = runtime
    runtime = null
    version = 0
    runCatching { old?.disconnect() }.onFailure { reportError(it) }
  }

  @JvmStatic
  fun handle(context: Context, command: Int, fields: Bundle, receiver: ResultReceiver?) {
    val prefs = preferences(context)
    when (command) {
      SYNC -> {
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
      }
      STATE -> if (receiver != null) requestState(context.applicationContext, receiver)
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
      RECORD, PLAY -> {
        val packageName = fields.getString(KEY_PACKAGE).orEmpty()
        if (packageName.isEmpty() || packageName == context.packageName ||
          context.packageManager.getLaunchIntentForPackage(packageName) == null
        ) {
          if (receiver != null) sendResult(receiver, 0, null)
          return
        }
        val active = ensureRuntime(context, true)
        if (active == null) {
          if (receiver != null) sendResult(receiver, 0, null)
          return
        }
        val name = fields.getString(KEY_NAME).orEmpty().take(120)
        val ok = runCatching {
          if (command == RECORD) {
            active.startRecording(packageName, name)
          } else {
            val className = fields.getString(KEY_CLASS).orEmpty()
            active.playMacro(packageName, className, name, fields.getString(KEY_STEPS).orEmpty().take(24_000))
          }
        }.onFailure { reportError(it) }.isSuccess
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

  private fun requestState(context: Context, receiver: ResultReceiver) {
    if (!canReadNotifications(context) || !TalkBackService.isServiceActive()) {
      sendState(context, receiver, null)
      return
    }
    val listener = NotificationListService.instance
    val now = SystemClock.uptimeMillis()
    if (listener != null || now - lastRebindAt >= NOTIFICATION_REBIND_INTERVAL_MS) {
      if (listener == null) lastRebindAt = now
      NotificationListService.keepConnected(context, 8_000)
    }
    if (listener == null) {
      sendState(context, receiver, null)
      return
    }
    if (notificationRequestRunning) {
      sendResult(receiver, 0, null)
      return
    }
    notificationRequestRunning = true
    if (!notificationWorker.post {
        runCatching {
          val notifications = snapshot(context, listener)
          val ready = listener === NotificationListService.instance &&
            TalkBackService.isServiceActive() && canReadNotifications(context)
          sendState(context, receiver, if (ready) notifications else null)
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
    notifications: ArrayList<StatusBarNotification>?,
  ) {
    val prefs = preferences(context)
    val recording = prefs.getString(REC_PENDING, null)
    val data = Bundle().apply {
      putString(MeridianLauncherRuntimeHost.RECORDING, recording)
      putParcelableArrayList(MeridianLauncherRuntimeHost.NOTIFICATIONS, notifications ?: arrayListOf())
      putBoolean(MeridianLauncherRuntimeHost.NOTIFICATIONS_READY, notifications != null)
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

  private fun activeNotifications(context: Context, listener: NotificationListService) =
    listener.activeNotifications.orEmpty().filter {
      it.user == Process.myUserHandle() && it.packageName != context.packageName &&
        it.notification != null
    }

  private fun snapshot(context: Context, listener: NotificationListService): ArrayList<StatusBarNotification> {
    val result = arrayListOf<StatusBarNotification>()
    var bytes = 0
    for (item in activeNotifications(context, listener).sortedByDescending { it.postTime }) {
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

  private fun reportError(error: Throwable) {
    LogUtils.e("LauncherRuntimeBridge", error, "Meridian Launcher runtime operation failed")
  }
}
