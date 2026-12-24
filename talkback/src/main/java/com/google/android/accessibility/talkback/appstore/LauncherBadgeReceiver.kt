package com.google.android.accessibility.talkback.appstore

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.core.os.UserManagerCompat

class LauncherBadgeReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (!UserManagerCompat.isUserUnlocked(context)) return
    val (pkg, count) = parse(intent) ?: return
    if (pkg == context.packageName) return
    if (runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.isFailure) return
    runCatching {
      context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
        .putInt("count:$pkg", count).putLong("time:$pkg", System.currentTimeMillis()).apply()
    }
    notifyLauncher(context)
  }

  companion object {
    private const val STORE = "launcher_badge_state"
    private const val ACTION_CHANGED = "io.github.aaron_gh.meridian.LAUNCHER_UNREAD_CHANGED"
    private var registered = false
    private val actions = listOf("android.intent.action.BADGE_COUNT_UPDATE",
      "launcher.action.CHANGE_APPLICATION_NOTIFICATION_NUM", "com.oppo.unsettledevent",
      "com.sonyericsson.home.action.UPDATE_BADGE", "com.htc.launcher.action.SET_NOTIFICATION",
      "com.htc.launcher.action.UPDATE_SHORTCUT", "com.anddoes.launcher.COUNTER_CHANGED")

    @JvmStatic fun notifyLauncher(context: Context) {
      context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName))
    }

    @JvmStatic fun notificationChanged(context: Context, pkg: String) {
      if (!UserManagerCompat.isUserUnlocked(context)) return
      runCatching {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
          .putLong("notice:$pkg", System.currentTimeMillis()).apply()
      }
    }

    @JvmStatic @Synchronized fun register(context: Context) {
      if (registered) return
      val app = context.applicationContext
      val filter = IntentFilter().apply { actions.forEach(::addAction) }
      runCatching {
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(LauncherBadgeReceiver(), filter, Context.RECEIVER_EXPORTED)
        else app.registerReceiver(LauncherBadgeReceiver(), filter)
      }.onSuccess { registered = true }
    }

    internal fun parse(intent: Intent): Pair<String, Int>? {
      return runCatching {
        val pkg: String?
        val count: Int
        when (intent.action) {
          actions[0] -> { pkg = intent.getStringExtra("badge_count_package_name"); count = intent.getIntExtra("badge_count", -1) }
          actions[1] -> { pkg = intent.getStringExtra("packageName"); count = intent.getIntExtra("notificationNum", -1) }
          actions[2] -> { pkg = intent.getStringExtra("pakeageName") ?: intent.getStringExtra("packageName"); count = intent.getIntExtra("number", intent.getIntExtra("upgradeNumber", -1)) }
          actions[3] -> {
            pkg = intent.getStringExtra("com.sonyericsson.home.intent.extra.badge.PACKAGE_NAME")
            count = if (!intent.getBooleanExtra("com.sonyericsson.home.intent.extra.badge.SHOW_MESSAGE", true)) 0
              else intent.getStringExtra("com.sonyericsson.home.intent.extra.badge.MESSAGE")?.trim()?.toIntOrNull() ?: return null
          }
          actions[4] -> { pkg = intent.getStringExtra("com.htc.launcher.extra.COMPONENT")?.substringBefore('/'); count = intent.getIntExtra("com.htc.launcher.extra.COUNT", -1) }
          actions[5] -> { pkg = intent.getStringExtra("packagename"); count = intent.getIntExtra("count", -1) }
          actions[6] -> { pkg = intent.getStringExtra("package"); count = intent.getIntExtra("count", -1) }
          else -> return null
        }
        if (pkg.isNullOrBlank() || pkg.length > 255 || !Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+").matches(pkg) || count !in 0..999999) null
        else pkg to count
      }.getOrNull()
    }

    internal fun snapshot(context: Context, now: Long = System.currentTimeMillis()): Bundle {
      if (!UserManagerCompat.isUserUnlocked(context)) return Bundle()
      val prefs = runCatching { context.getSharedPreferences(STORE, Context.MODE_PRIVATE) }.getOrNull() ?: return Bundle()
      val counts = Bundle()
      val times = Bundle()
      val noticeTimes = Bundle()
      for ((key, value) in prefs.all) {
        if (key.startsWith("notice:") && value is Long && now - value in 0..900_000L) {
          noticeTimes.putLong(key.removePrefix("notice:"), value)
        }
        if (!key.startsWith("count:") || value !is Int) continue
        val pkg = key.removePrefix("count:")
        val time = prefs.getLong("time:$pkg", 0)
        if (time > 0 && now - time in 0..900_000L && value in 0..999999) {
          counts.putInt(pkg, value)
          times.putLong(pkg, time)
        }
      }
      return Bundle().apply {
        putBundle("launcher_badge_counts", counts)
        putBundle("launcher_badge_times", times)
        putBundle("launcher_notification_times", noticeTimes)
      }
    }
  }
}
