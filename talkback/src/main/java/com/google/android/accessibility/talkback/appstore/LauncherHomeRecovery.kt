package com.google.android.accessibility.talkback.appstore

import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.libraries.accessibility.utils.log.LogUtils

object LauncherHomeRecovery {
  private const val TAG = "LauncherHomeRecovery"
  private val main = Handler(Looper.getMainLooper())
  private val policy = LauncherHomeRecoveryPolicy()
  private val history = ArrayDeque<String>()
  private var checkScheduled = false
  private var armedUpdate = 0L

  private fun homeIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
  private fun component(context: Context) = ComponentName(context, MeridianLauncherActivity::class.java)

  private fun isDefault(context: Context): Boolean = runCatching {
    if (Build.VERSION.SDK_INT >= 29) {
      context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true
    } else {
      context.packageManager.resolveActivity(homeIntent(), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.let { ComponentName(it.packageName, it.name) == component(context) } == true
    }
  }.getOrDefault(false)

  private fun trace(value: String) {
    synchronized(history) {
      history.addLast("${System.currentTimeMillis()} $value")
      while (history.size > 12) history.removeFirst()
    }
    LogUtils.i(TAG, "%s", value)
  }

  @JvmStatic fun applicationStarted(context: Context) {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      main.post { applicationStarted(context.applicationContext) }
      return
    }
    runCatching {
      val app = context.applicationContext
      val updated = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
      val age = System.currentTimeMillis() - updated
      val prefs = app.getSharedPreferences("launcher_recovery", Context.MODE_PRIVATE)
      if (age !in 0L..300_000L || armedUpdate == updated || prefs.getLong("completed_update", 0L) == updated) return
      armedUpdate = updated
      val selected = isDefault(app)
      val available = MeridianLauncherIntegration.isAvailable(app)
      trace("update=$updated; default=$selected; available=$available; component=${app.packageManager.getComponentEnabledSetting(component(app))}")
      if (selected && available) {
        policy.arm(SystemClock.uptimeMillis(), 300_000L - age)
      } else {
        prefs.edit().putLong("completed_update", updated).apply()
      }
    }.onFailure { trace("init_failed=${it.javaClass.simpleName}") }
  }

  @JvmStatic fun noteOverviewTriggered() {
    policy.noteOverviewTriggered(SystemClock.uptimeMillis())
    trace("overview_triggered")
  }

  @JvmStatic fun onAccessibilityEvent(service: TalkBackService, event: AccessibilityEvent) {
    if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
      event.packageName?.toString() == "com.miui.home" &&
      event.className?.toString()?.contains("Recents", ignoreCase = true) == true) {
      policy.noteOverviewTriggered(SystemClock.uptimeMillis())
    }
    if (!policy.pending(SystemClock.uptimeMillis()) || checkScheduled ||
      event.eventType !in setOf(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED)) return
    scheduleCheck(service, 500L)
  }

  private fun scheduleCheck(service: TalkBackService, delay: Long) {
    if (checkScheduled) return
    checkScheduled = true
    main.postDelayed({
      checkScheduled = false
      inspect(service)
    }, delay)
  }

  private fun inspect(service: TalkBackService) {
    val now = SystemClock.uptimeMillis()
    if (!policy.pending(now) || !TalkBackService.isServiceActive() || PauseController.isPaused()) return
    runCatching {
      val root = service.rootInActiveWindow ?: return
      val visible = root.packageName?.toString() ?: return
      val fallback = visible != service.packageName && service.packageManager
        .queryIntentActivities(homeIntent(), 0).any { it.activityInfo.packageName == visible }
      val recentsVisible = isRecentsUi(root)
      val selected = isDefault(service)
      val available = MeridianLauncherIntegration.isAvailable(service)
      val unlocked = service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true
      if (!policy.shouldRestore(now, unlocked, selected, available, fallback, recentsVisible)) return
      trace("restore; visible=$visible; default=$selected; component=${service.packageManager.getComponentEnabledSetting(component(service))}")
      service.startActivity(homeIntent().setComponent(component(service)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      val updated = service.packageManager.getPackageInfo(service.packageName, 0).lastUpdateTime
      main.postDelayed({
        val foreground = service.rootInActiveWindow?.packageName?.toString()
        if (foreground == service.packageName) {
          policy.complete()
          service.getSharedPreferences("launcher_recovery", Context.MODE_PRIVATE).edit()
            .putLong("completed_update", updated).apply()
          trace("restore_visible=true")
        } else {
          trace("restore_visible=false")
          scheduleCheck(service, 1500L)
        }
      }, 700L)
    }.onFailure {
      trace("restore_failed=${it.javaClass.simpleName}")
      scheduleCheck(service, 2000L)
    }
  }

  private fun isRecentsUi(root: AccessibilityNodeInfo): Boolean {
    val pkg = root.packageName?.toString() ?: return false
    if (pkg == "com.miui.home") {
      if (root.findAccessibilityNodeInfosByViewId("com.miui.home:id/clearAnimView").isNotEmpty()) {
        return true
      }
      if (hasRecentsMarkers(root, 0)) {
        return true
      }
    }
    return false
  }

  private fun hasRecentsMarkers(node: AccessibilityNodeInfo?, depth: Int): Boolean {
    if (node == null || depth > 10) return false
    val desc = node.contentDescription?.toString()?.lowercase()
    if (desc != null && (
        desc.endsWith(",đã mở khóa") || desc.endsWith(", đã mở khóa") ||
        desc.endsWith(",đã khóa") || desc.endsWith(", đã khóa") ||
        desc.endsWith(",unlocked") || desc.endsWith(", unlocked") ||
        desc.endsWith(",locked") || desc.endsWith(", locked")
      )) {
      return true
    }
    val text = node.text?.toString()?.lowercase()
    if (text != null && (text.contains("gb trống |") || text.contains("mb trống |") || text.contains("gb available"))) {
      return true
    }
    for (i in 0 until node.childCount) {
      if (hasRecentsMarkers(node.getChild(i), depth + 1)) return true
    }
    return false
  }

  @JvmStatic fun diagnostics(context: Context): String = runCatching {
    val resolved = context.packageManager.resolveActivity(homeIntent(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
    "== Launcher Home ==\ndefault=${isDefault(context)}; component=${context.packageManager.getComponentEnabledSetting(component(context))}; installed=${PluginManager.installedVersion(context, MeridianLauncherIntegration.PLUGIN_ID)}; resolved=${resolved?.packageName}/${resolved?.name}\n" +
      synchronized(history) { history.joinToString("\n") } + "\n\n"
  }.getOrElse { "== Launcher Home ==\nunavailable=${it.javaClass.simpleName}\n\n" }
}
