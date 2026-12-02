package com.google.android.accessibility.talkback.appstore

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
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
  private const val PLUGIN_CHECK_INTERVAL_MS = 2_000L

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
    val prefs = preferences(context)
    if (!prefs.getBoolean(ENABLED, false) && runtime == null) return
    if (PauseController.isPaused()) {
      stop()
      return
    }
    val now = SystemClock.uptimeMillis()
    if (now - checkedAt >= PLUGIN_CHECK_INTERVAL_MS) {
      checkedAt = now
      ensureRuntime(context, false)
    }
    runCatching { runtime?.onAccessibilityEvent(event) }.onFailure { reportError(it) }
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
        val edit = prefs.edit()
        prefs.all.keys.filter(::isSetting).forEach(edit::remove)
        fields.keySet().filter(::isSetting).forEach { key ->
          when (val value = fields.get(key)) {
            is Boolean -> edit.putBoolean(key, value)
            is Float -> edit.putFloat(key, value)
            is String -> edit.putString(key, value.take(512))
          }
        }
        edit.apply()
        ensureRuntime(context, false)
      }
      STATE -> {
        if (TalkBackService.isServiceActive() && NotificationListService.isAccessGranted(context)) {
          NotificationListService.keepConnected(context, 8_000)
        }
        val recording = prefs.getString(REC_PENDING, null)
        if (recording != null) prefs.edit().remove(REC_PENDING).apply()
        receiver?.send(1, Bundle().apply {
          putString(MeridianLauncherRuntimeHost.RECORDING, recording)
          putParcelableArrayList(MeridianLauncherRuntimeHost.NOTIFICATIONS, snapshot(context))
          putBoolean(MeridianLauncherRuntimeHost.NOTIFICATIONS_READY,
            NotificationListService.isAccessGranted(context) && NotificationListService.instance != null)
        })
      }
      DISMISS -> {
        val listener = NotificationListService.instance ?: return
        val key = fields.getString(KEY_NAME)
        snapshot(context).filter { it.isClearable && (key == null || it.key == key) }.forEach {
          runCatching { listener.cancelNotification(it.key) }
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
          receiver?.send(0, null)
          return
        }
        val active = ensureRuntime(context, true)
        if (active == null) {
          receiver?.send(0, null)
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
        receiver?.send(if (ok) 1 else 0, null)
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
      next.connect(service, ComponentName(service, MeridianLauncherActivity::class.java), prefs) { snapshot(context) }
      next
    }.onFailure { reportError(it) }.getOrNull()
    if (active != null) {
      runtime = active
      version = manifest.versionCode
    }
    return active
  }

  private fun snapshot(context: Context): ArrayList<StatusBarNotification> {
    if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true ||
      !NotificationListService.isAccessGranted(context)
    ) return arrayListOf()
    val candidates = runCatching { NotificationListService.instance?.activeNotifications }
      .getOrNull().orEmpty()
    val result = arrayListOf<StatusBarNotification>()
    var bytes = 0
    for (item in candidates.sortedByDescending { it.postTime }) {
      if (item.user != Process.myUserHandle() || item.packageName == context.packageName) continue
      val parcel = Parcel.obtain()
      try {
        item.writeToParcel(parcel, 0)
        bytes += parcel.dataSize()
      } catch (_: RuntimeException) {
        continue
      } finally {
        parcel.recycle()
      }
      if (bytes > NOTIFICATION_LIMIT) break
      if (item.notification != null) result.add(item)
    }
    return result
  }

  private fun reportError(error: Throwable) {
    LogUtils.e("LauncherRuntimeBridge", error, "Meridian Launcher runtime operation failed")
  }
}
