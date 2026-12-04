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

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.os.UserManagerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Passive, zero-side-effect recorder of process and [TalkBackService] binding lifecycle events for
 * Meridian diagnostics export. Never modifies settings, never posts notifications, and never
 * triggers recovery actions.
 */
object AccessibilityBindingDiagnostics {
  private val processStartWallMs: Long = System.currentTimeMillis()

  @Volatile private var serviceCreateWallMs: Long = 0L
  @Volatile private var serviceConnectedWallMs: Long = 0L
  @Volatile private var serviceUnbindWallMs: Long = 0L
  @Volatile private var serviceDestroyWallMs: Long = 0L

  private val breadcrumbsLock = Any()
  private val breadcrumbs = ArrayDeque<String>(24)

  @JvmStatic
  fun onApplicationCreate(context: Context) {
    val unlocked = UserManagerCompat.isUserUnlocked(context)
    val inSecure = isEnabledInSecureSettings(context)
    val inAm = isEnabledInAccessibilityManager(context)
    record(
      "Application.onCreate pid=${Process.myPid()} unlocked=$unlocked " +
        "secureEnabled=$inSecure amEnabled=$inAm"
    )
  }

  @JvmStatic
  fun onServiceCreate() {
    serviceCreateWallMs = System.currentTimeMillis()
    record("TalkBackService.onCreate")
  }

  @JvmStatic
  fun onServiceConnected() {
    serviceConnectedWallMs = System.currentTimeMillis()
    record("TalkBackService.onServiceConnected")
  }

  @JvmStatic
  fun onServiceUnbind() {
    serviceUnbindWallMs = System.currentTimeMillis()
    record("TalkBackService.onUnbind")
  }

  @JvmStatic
  fun onServiceDestroy() {
    serviceDestroyWallMs = System.currentTimeMillis()
    record("TalkBackService.onDestroy")
  }

  @JvmStatic
  fun buildDiagnosticsSection(context: Context): String {
    val appContext = context.applicationContext
    val out = StringBuilder()
    out.append("== Accessibility binding diagnostics ==\n")
    val procName =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName()
      else appContext.packageName
    val uptimeSec = ((System.currentTimeMillis() - processStartWallMs) / 1000L).coerceAtLeast(0L)
    out.append("Process: ").append(procName)
      .append(" (pid=").append(Process.myPid())
      .append(", started=").append(formatTime(processStartWallMs))
      .append(", uptime=").append(uptimeSec).append("s)\n")
    out.append("User unlocked: ").append(UserManagerCompat.isUserUnlocked(appContext)).append("\n")
    out.append("TalkBackService.onCreate: ").append(formatOptionalTime(serviceCreateWallMs)).append("\n")
    out.append("TalkBackService.onServiceConnected: ").append(formatOptionalTime(serviceConnectedWallMs)).append("\n")
    out.append("TalkBackService.onUnbind: ").append(formatOptionalTime(serviceUnbindWallMs)).append("\n")
    out.append("TalkBackService.onDestroy: ").append(formatOptionalTime(serviceDestroyWallMs)).append("\n")

    val am = appContext.getSystemService(AccessibilityManager::class.java)
    out.append("AccessibilityManager.isEnabled: ").append(am?.isEnabled ?: "unavailable").append("\n")
    out.append("AccessibilityManager.isTouchExplorationEnabled: ")
      .append(am?.isTouchExplorationEnabled ?: "unavailable").append("\n")

    val a11ySetting =
      runCatching {
        Settings.Secure.getInt(appContext.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, -1)
      }.getOrDefault(-1)
    out.append("Settings.Secure.accessibility_enabled: ").append(a11ySetting).append("\n")

    val secureEntries = readSecureEnabledServices(appContext)
    out.append("Settings.Secure.enabled_accessibility_services contains Meridian: ")
      .append(secureEntries.any { matchesSelf(appContext, it) })
      .append(" (total entries: ").append(secureEntries.size).append(")\n")

    val amEnabled =
      runCatching {
        am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).orEmpty()
      }.getOrDefault(emptyList())
    out.append("AccessibilityManager enabled list contains Meridian: ")
      .append(amEnabled.any { it.resolveInfo?.serviceInfo?.packageName == appContext.packageName })
      .append(" (total entries: ").append(amEnabled.size).append(")\n")

    out.append("TalkBackService component state: ").append(componentStateLabel(appContext)).append("\n")

    val snapshot = synchronized(breadcrumbsLock) { breadcrumbs.toList() }
    if (snapshot.isNotEmpty()) {
      out.append("Lifecycle breadcrumbs:\n")
      for (line in snapshot) {
        out.append("  ").append(line).append("\n")
      }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val exits =
        runCatching {
          val activityManager = appContext.getSystemService(ActivityManager::class.java)
          activityManager?.getHistoricalProcessExitReasons(appContext.packageName, 0, 5).orEmpty()
        }.getOrDefault(emptyList())
      if (exits.isNotEmpty()) {
        out.append("Recent process exits (latest ").append(exits.size).append("):\n")
        for (exit in exits) {
          out.append("  ")
            .append(formatTime(exit.timestamp))
            .append(" pid=").append(exit.pid)
            .append(" proc=").append(exit.processName)
            .append(" reason=").append(exitReasonName(exit.reason))
            .append(" status=").append(exit.status)
          val desc = exit.description?.trim()
          if (!desc.isNullOrEmpty()) {
            out.append(" desc=").append(desc.replace('\n', ' ').take(140))
          }
          out.append("\n")
        }
      }
    }
    out.append("\n")
    return out.toString()
  }

  private fun isEnabledInSecureSettings(context: Context): Boolean =
    readSecureEnabledServices(context).any { matchesSelf(context, it) }

  private fun isEnabledInAccessibilityManager(context: Context): Boolean {
    val am = context.getSystemService(AccessibilityManager::class.java) ?: return false
    val enabled =
      runCatching {
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
      }.getOrNull() ?: return false
    return enabled.any { it.resolveInfo?.serviceInfo?.packageName == context.packageName }
  }

  private fun readSecureEnabledServices(context: Context): List<String> {
    val raw =
      runCatching {
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
      }.getOrNull() ?: return emptyList()
    return raw.split(':').map { it.trim() }.filter { it.isNotEmpty() }
  }

  private fun matchesSelf(context: Context, entry: String): Boolean {
    val cn = ComponentName.unflattenFromString(entry) ?: return false
    return cn.packageName == context.packageName &&
      (cn.className == TalkBackService::class.java.name ||
        cn.className == "com.google.android.marvin.talkback.TalkBackService")
  }

  private fun componentStateLabel(context: Context): String {
    val state =
      runCatching {
        context.packageManager.getComponentEnabledSetting(
          ComponentName(context, TalkBackService::class.java)
        )
      }.getOrDefault(-1)
    return when (state) {
      PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> "DEFAULT"
      PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "ENABLED"
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "DISABLED"
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "DISABLED_USER"
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> "DISABLED_UNTIL_USED"
      else -> "UNKNOWN($state)"
    }
  }

  private fun exitReasonName(reason: Int): String =
    when (reason) {
      1 -> "EXIT_SELF"
      2 -> "SIGNALED"
      3 -> "LOW_MEMORY"
      4 -> "CRASH"
      5 -> "CRASH_NATIVE"
      6 -> "ANR"
      7 -> "INITIALIZATION_FAILURE"
      8 -> "PERMISSION_CHANGE"
      9 -> "EXCESSIVE_RESOURCE_USAGE"
      10 -> "USER_REQUESTED"
      11 -> "USER_STOPPED"
      12 -> "DEPENDENCY_DIED"
      13 -> "OTHER"
      14 -> "FREEZER"
      15 -> "PACKAGE_STATE_CHANGE"
      16 -> "PACKAGE_UPDATED"
      else -> "REASON_$reason"
    }

  private fun record(event: String) {
    val line = "${formatTime(System.currentTimeMillis())} $event"
    synchronized(breadcrumbsLock) {
      if (breadcrumbs.size >= 24) {
        breadcrumbs.removeFirst()
      }
      breadcrumbs.addLast(line)
    }
  }

  private fun formatOptionalTime(wallMs: Long): String =
    if (wallMs == 0L) "not called" else formatTime(wallMs)

  private fun formatTime(wallMs: Long): String =
    SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(wallMs))
}
