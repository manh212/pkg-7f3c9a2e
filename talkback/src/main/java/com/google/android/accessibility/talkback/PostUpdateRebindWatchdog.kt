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

package com.google.android.accessibility.talkback

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.os.UserManagerCompat
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.talkback.migration.ComponentLists
import com.google.android.accessibility.talkback.shizuku.ShizukuGrants
import com.google.android.accessibility.talkback.utils.NotificationUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Tracks AccessibilityService binding across APK updates, initializes early file logging so
 * post-update failures are captured even when [TalkBackService.onServiceConnected] never runs,
 * and attempts safe recovery if Android's AccessibilityManagerService leaves the service unbound
 * after an update (observed on Samsung One UI / Android 15-17).
 */
object PostUpdateRebindWatchdog {
  private const val TAG = "PostUpdateRebind"
  private const val PREF_WAS_ACTIVE_BEFORE_UPDATE = "post_update_service_was_active"
  private const val NOTIFICATION_ID = 0x0BAC7A20
  private const val FIRST_CHECK_DELAY_MS = 3_500L
  private const val SECOND_CHECK_DELAY_MS = 8_500L
  private const val SECURE_SETTINGS_TOGGLE_DELAY_MS = 700L
  private const val MAX_BREADCRUMBS = 24

  private val mainHandler = Handler(Looper.getMainLooper())
  private val breadcrumbs = ArrayDeque<String>(MAX_BREADCRUMBS)
  private val lock = Any()

  @Volatile private var processStartWallMs: Long = System.currentTimeMillis()
  @Volatile private var processStartElapsedMs: Long = SystemClock.elapsedRealtime()
  @Volatile private var processNameRecorded: String = "unknown"
  @Volatile private var serviceCreateAtMs: Long = 0L
  @Volatile private var serviceConnectedAtMs: Long = 0L
  @Volatile private var serviceUnbindAtMs: Long = 0L
  @Volatile private var serviceDestroyAtMs: Long = 0L

  @Volatile private var watchdogTrigger: String = "none"
  @Volatile private var watchdogStatus: String = "idle"
  @Volatile private var watchdogAttempts: Int = 0
  @Volatile private var watchdogScheduled: Boolean = false
  @Volatile private var shizukuAttempted: Boolean = false
  @Volatile private var secureSettingsRecovered: Boolean = false

  /**
   * Called at the very start of [TalkBackApplication.onCreate] in the main process.
   * Initializes [LogUtils] early so post-update startup is recorded even if [TalkBackService]
   * never connects, and records a baseline breadcrumb of AccessibilityManager state.
   */
  @JvmStatic
  fun onApplicationCreate(app: Application) {
    processStartWallMs = System.currentTimeMillis()
    processStartElapsedMs = SystemClock.elapsedRealtime()
    processNameRecorded =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Application.getProcessName() ?: app.packageName
      } else {
        app.packageName
      }
    initEarlyLogging(app)
    val inSecure = isInSecureEnabledServices(app)
    val inAm = isInAccessibilityManagerEnabledList(app)
    record(
      "Application.onCreate pid=${Process.myPid()} unlocked=${UserManagerCompat.isUserUnlocked(app)}" +
        " secureEnabled=$inSecure amEnabled=$inAm"
    )
  }

  private fun initEarlyLogging(context: Context) {
    try {
      LogUtils.setTagPrefix("talkback: ")
      LogUtils.setLogFile(LogUtils.defaultLogFile(context))
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      val debugLog =
        SharedPreferencesUtils.getBooleanPref(
          prefs,
          context.resources,
          R.string.pref_debug_log_key,
          R.bool.pref_debug_log_default,
        )
      LogUtils.setEnabled(debugLog)
    } catch (t: Throwable) {
      // Never block Application.onCreate.
    }
  }

  @JvmStatic
  fun onServiceCreate(context: Context) {
    serviceCreateAtMs = System.currentTimeMillis()
    record("TalkBackService.onCreate")
  }

  @JvmStatic
  fun onServiceConnected(context: Context) {
    serviceConnectedAtMs = System.currentTimeMillis()
    watchdogStatus = "service_connected"
    watchdogScheduled = false
    mainHandler.removeCallbacksAndMessages(WATCHDOG_TOKEN)
    cancelRecoveryNotification(context)
    runCatching {
      SharedPreferencesUtils.getSharedPreferences(context)
        .edit()
        .putBoolean(PREF_WAS_ACTIVE_BEFORE_UPDATE, true)
        .apply()
    }
    record("TalkBackService.onServiceConnected")
  }

  @JvmStatic
  fun onServiceUnbind(context: Context) {
    serviceUnbindAtMs = System.currentTimeMillis()
    record("TalkBackService.onUnbind")
  }

  @JvmStatic
  fun onServiceDestroy(context: Context) {
    serviceDestroyAtMs = System.currentTimeMillis()
    record("TalkBackService.onDestroy")
  }

  /**
   * Called after an APK update (from [Intent.ACTION_MY_PACKAGE_REPLACED],
   * `PackageInstaller.STATUS_SUCCESS`, or [PrefsSelfHeal] detecting a version change).
   */
  @JvmStatic
  fun onPackageReplaced(context: Context, trigger: String) {
    val appContext = context.applicationContext ?: context
    record("onPackageReplaced trigger=$trigger active=${TalkBackService.isServiceActive()}")
    if (TalkBackService.getInstance() != null || TalkBackService.isServiceActive()) {
      watchdogTrigger = trigger
      watchdogStatus = "service_already_bound"
      return
    }
    synchronized(lock) {
      watchdogTrigger = trigger
      if (watchdogScheduled) {
        return
      }
      watchdogScheduled = true
      watchdogStatus = "waiting"
    }
    mainHandler.postAtTime(
      { runCheck(appContext, finalAttempt = false) },
      WATCHDOG_TOKEN,
      SystemClock.uptimeMillis() + FIRST_CHECK_DELAY_MS,
    )
    mainHandler.postAtTime(
      { runCheck(appContext, finalAttempt = true) },
      WATCHDOG_TOKEN,
      SystemClock.uptimeMillis() + SECOND_CHECK_DELAY_MS,
    )
  }

  private fun runCheck(context: Context, finalAttempt: Boolean) {
    if (TalkBackService.getInstance() != null || TalkBackService.isServiceActive()) {
      watchdogStatus = "service_connected"
      watchdogScheduled = false
      cancelRecoveryNotification(context)
      record("watchdog check: service already bound")
      return
    }
    watchdogAttempts++
    val inSecure = isInSecureEnabledServices(context)
    val inAm = isInAccessibilityManagerEnabledList(context)
    val wasActive = wasActiveBeforeUpdate(context)
    val canWriteSecure = hasWriteSecureSettings(context)
    record(
      "watchdog attempt=$watchdogAttempts final=$finalAttempt" +
        " secureEnabled=$inSecure amEnabled=$inAm wasActive=$wasActive" +
        " writeSecure=$canWriteSecure"
    )
    if (!inSecure && !wasActive) {
      watchdogStatus = "not_enabled_before_update"
      if (finalAttempt) watchdogScheduled = false
      return
    }

    if (canWriteSecure) {
      if (!secureSettingsRecovered) {
        secureSettingsRecovered = true
        recoverViaSecureSettings(context, inSecure)
      } else if (finalAttempt) {
        watchdogStatus = "still_unbound_after_secure_toggle"
        watchdogScheduled = false
        showRecoveryNotification(context)
      }
      return
    }

    if (!shizukuAttempted && ShizukuGrants.isReady() && ShizukuGrants.hasShizukuPermission()) {
      shizukuAttempted = true
      watchdogStatus = "requesting_write_secure_via_shizuku"
      record("watchdog: requesting WRITE_SECURE_SETTINGS via Shizuku")
      ShizukuGrants.request(context, ShizukuGrants.Grant.WRITE_SECURE_SETTINGS) { granted ->
        record("watchdog: Shizuku WRITE_SECURE_SETTINGS granted=$granted")
        if (granted && TalkBackService.getInstance() == null && !TalkBackService.isServiceActive()) {
          secureSettingsRecovered = true
          recoverViaSecureSettings(context, isInSecureEnabledServices(context))
        } else if (finalAttempt && TalkBackService.getInstance() == null) {
          watchdogStatus = "unbound_shizuku_failed_notified"
          watchdogScheduled = false
          showRecoveryNotification(context)
        }
      }
      return
    }

    if (finalAttempt) {
      watchdogStatus = "unbound_no_permission_notified"
      watchdogScheduled = false
      showRecoveryNotification(context)
    } else {
      watchdogStatus = "unbound_waiting_second_check"
    }
  }

  private fun recoverViaSecureSettings(context: Context, currentlyInSecure: Boolean) {
    val resolver = context.contentResolver
    val serviceName = AppIdMove.serviceName(context.packageName)
    val current =
      runCatching {
        Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
      }.getOrNull()

    if (currentlyInSecure && current != null) {
      // Toggle off and back on so AccessibilityManagerService drops any stuck mBindingServices /
      // mCrashedServices record and issues a fresh bindLocked().
      val withoutMeridian = ComponentLists.remove(current, serviceName) ?: ""
      val removedOk =
        runCatching {
          Settings.Secure.putString(
            resolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            withoutMeridian,
          )
        }.getOrDefault(false)
      record("watchdog: toggle-off ENABLED_ACCESSIBILITY_SERVICES ok=$removedOk")
      watchdogStatus = "toggling_via_secure_settings"
      mainHandler.postAtTime(
        {
          if (TalkBackService.getInstance() != null || TalkBackService.isServiceActive()) {
            watchdogStatus = "service_connected"
            return@postAtTime
          }
          val restoredOk =
            runCatching {
              Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                current,
              )
              Settings.Secure.putString(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, "1")
              true
            }.getOrDefault(false)
          watchdogStatus =
            if (restoredOk) "recovered_toggle_via_secure_settings"
            else "secure_settings_restore_failed"
          record("watchdog: toggle-on ENABLED_ACCESSIBILITY_SERVICES ok=$restoredOk")
        },
        WATCHDOG_TOKEN,
        SystemClock.uptimeMillis() + SECURE_SETTINGS_TOGGLE_DELAY_MS,
      )
    } else {
      // Meridian was dropped from ENABLED_ACCESSIBILITY_SERVICES during update; re-add it.
      val updated =
        if (current.isNullOrBlank()) serviceName
        else if (ComponentLists.contains(current, serviceName)) current
        else "$current:$serviceName"
      val addedOk =
        runCatching {
          Settings.Secure.putString(
            resolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            updated,
          )
          Settings.Secure.putString(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, "1")
          true
        }.getOrDefault(false)
      watchdogStatus =
        if (addedOk) "recovered_reenable_via_secure_settings"
        else "secure_settings_reenable_failed"
      record("watchdog: re-add ENABLED_ACCESSIBILITY_SERVICES ok=$addedOk")
    }
  }

  private fun showRecoveryNotification(context: Context) {
    try {
      val settingsIntent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      val pendingIntent =
        PendingIntent.getActivity(
          context,
          0,
          settingsIntent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      val title = context.getString(R.string.update_rebind_needed_title)
      val text = context.getString(R.string.update_rebind_needed_text)
      val notification =
        NotificationUtils.createDefaultNotificationBuilder(context)
          .setTicker(title)
          .setContentTitle(title)
          .setContentText(text)
          .setContentIntent(pendingIntent)
          .setAutoCancel(true)
          .build()
      context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
      record("watchdog: posted recovery notification")
    } catch (t: Throwable) {
      record("watchdog: failed to post notification: ${t.javaClass.simpleName}")
    }
  }

  private fun cancelRecoveryNotification(context: Context) {
    runCatching {
      context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }
  }

  /** Builds a diagnostic section for [DiagnosticsExport] even when Debug Log is off. */
  @JvmStatic
  fun buildDiagnosticsSection(context: Context): String {
    val out = StringBuilder()
    out.append("== Accessibility binding diagnostics ==\n")
    val uptimeSec = (SystemClock.elapsedRealtime() - processStartElapsedMs) / 1000L
    out.append(
      "Process: $processNameRecorded (pid=${Process.myPid()}," +
        " started=${formatTime(processStartWallMs)}, uptime=${uptimeSec}s)\n"
    )
    out.append("User unlocked: ${UserManagerCompat.isUserUnlocked(context)}\n")
    out.append("TalkBackService.onCreate: ${formatOptionalTime(serviceCreateAtMs)}\n")
    out.append("TalkBackService.onServiceConnected: ${formatOptionalTime(serviceConnectedAtMs)}\n")
    out.append("TalkBackService.onUnbind: ${formatOptionalTime(serviceUnbindAtMs)}\n")
    out.append("TalkBackService.onDestroy: ${formatOptionalTime(serviceDestroyAtMs)}\n")
    out.append("Was active before update: ${wasActiveBeforeUpdate(context)}\n")

    val am = context.getSystemService(AccessibilityManager::class.java)
    out.append("AccessibilityManager.isEnabled: ${am?.isEnabled}\n")
    out.append("AccessibilityManager.isTouchExplorationEnabled: ${am?.isTouchExplorationEnabled}\n")

    val accEnabled =
      runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED)
      }.getOrNull()
    out.append("Settings.Secure.accessibility_enabled: ${accEnabled ?: "null"}\n")

    val secureRaw =
      runCatching {
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
      }.getOrNull()
    val serviceName = AppIdMove.serviceName(context.packageName)
    val secureContains = ComponentLists.contains(secureRaw, serviceName)
    val secureCount =
      secureRaw.orEmpty().split(':').count { it.isNotBlank() }
    out.append(
      "Settings.Secure.enabled_accessibility_services contains Meridian: $secureContains" +
        " (total entries: $secureCount)\n"
    )

    val amEnabledList =
      runCatching {
        am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
      }.getOrNull()
    val amContains =
      amEnabledList?.any { info ->
        val si = info.resolveInfo?.serviceInfo
        si != null &&
          si.packageName == context.packageName &&
          si.name == AppIdMove.SERVICE_CLASS
      } ?: false
    out.append(
      "AccessibilityManager enabled list contains Meridian: $amContains" +
        " (total entries: ${amEnabledList?.size ?: -1})\n"
    )

    out.append("TalkBackService component state: ${serviceComponentStateName(context)}\n")
    out.append("WRITE_SECURE_SETTINGS granted: ${hasWriteSecureSettings(context)}\n")
    out.append(
      "Shizuku ready/permitted: ${ShizukuGrants.isReady()}/${ShizukuGrants.hasShizukuPermission()}\n"
    )
    out.append(
      "Post-update watchdog: status=$watchdogStatus trigger=$watchdogTrigger" +
        " attempts=$watchdogAttempts\n"
    )

    synchronized(lock) {
      if (breadcrumbs.isNotEmpty()) {
        out.append("Lifecycle breadcrumbs:\n")
        for (entry in breadcrumbs) {
          out.append("  $entry\n")
        }
      }
    }

    appendProcessExitReasons(context, out)
    out.append("\n")
    return out.toString()
  }

  private fun appendProcessExitReasons(context: Context, out: StringBuilder) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val exits =
      runCatching {
        val am = context.getSystemService(ActivityManager::class.java)
        am?.getHistoricalProcessExitReasons(context.packageName, 0, 5)
      }.getOrNull()
    if (exits.isNullOrEmpty()) {
      out.append("Recent process exits: none\n")
      return
    }
    out.append("Recent process exits (latest ${exits.size}):\n")
    for (info in exits) {
      val desc = info.description?.take(120) ?: ""
      out.append(
        "  ${formatTime(info.timestamp)} pid=${info.pid} proc=${info.processName}" +
          " reason=${exitReasonName(info.reason)} status=${info.status}" +
          (if (desc.isNotEmpty()) " desc=$desc" else "") +
          "\n"
      )
    }
  }

  private fun exitReasonName(reason: Int): String =
    when (reason) {
      ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
      ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
      ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
      ApplicationExitInfo.REASON_CRASH -> "CRASH"
      ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
      ApplicationExitInfo.REASON_ANR -> "ANR"
      ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
      ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
      ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
      ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
      ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
      ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
      ApplicationExitInfo.REASON_OTHER -> "OTHER"
      else -> "REASON_$reason"
    }

  private fun serviceComponentStateName(context: Context): String {
    val state =
      runCatching {
        context.packageManager.getComponentEnabledSetting(
          ComponentName(context.packageName, AppIdMove.SERVICE_CLASS)
        )
      }.getOrElse { return "error(${it.javaClass.simpleName})" }
    return when (state) {
      PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> "DEFAULT"
      PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "ENABLED"
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "DISABLED"
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "DISABLED_USER"
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> "DISABLED_UNTIL_USED"
      else -> "UNKNOWN($state)"
    }
  }

  private fun isInSecureEnabledServices(context: Context): Boolean {
    val raw =
      runCatching {
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
      }.getOrNull()
    return ComponentLists.contains(raw, AppIdMove.serviceName(context.packageName))
  }

  private fun isInAccessibilityManagerEnabledList(context: Context): Boolean {
    val am = context.getSystemService(AccessibilityManager::class.java) ?: return false
    val list =
      runCatching {
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
      }.getOrNull() ?: return false
    return list.any { info ->
      val si = info.resolveInfo?.serviceInfo
      si != null &&
        si.packageName == context.packageName &&
        si.name == AppIdMove.SERVICE_CLASS
    }
  }

  private fun hasWriteSecureSettings(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
      PackageManager.PERMISSION_GRANTED

  private fun wasActiveBeforeUpdate(context: Context): Boolean =
    runCatching {
      SharedPreferencesUtils.getSharedPreferences(context)
        .getBoolean(PREF_WAS_ACTIVE_BEFORE_UPDATE, false)
    }.getOrDefault(false)

  private fun record(message: String) {
    val stamped = "${formatTime(System.currentTimeMillis())} $message"
    synchronized(lock) {
      if (breadcrumbs.size >= MAX_BREADCRUMBS) {
        breadcrumbs.removeFirst()
      }
      breadcrumbs.addLast(stamped)
    }
    LogUtils.i(TAG, "%s", message)
  }

  private fun formatOptionalTime(timeMs: Long): String =
    if (timeMs <= 0L) "not called" else formatTime(timeMs)

  private fun formatTime(timeMs: Long): String =
    SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(Date(timeMs))

  private val WATCHDOG_TOKEN = Any()
}
