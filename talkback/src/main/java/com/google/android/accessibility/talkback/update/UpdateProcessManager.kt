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

package com.google.android.accessibility.talkback.update

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelService
import com.google.android.accessibility.talkback.dictation.SodaService
import com.google.android.accessibility.talkback.imagecaption.OcrService
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Manages Meridian's own auxiliary processes around self-updates so that:
 *
 * 1. Before handing an update APK to the system installer, idle helper processes (`:ocr`, `:soda`,
 *    `:ondeviceai`, `:plugin_app`, `:Tutorial`, `:reply`) are stopped cleanly and
 *    `:meridian_launcher` unbinds from [com.google.android.accessibility.talkback.ipc.IpcService].
 * 2. Immediately after a package update (`PackageInfo.lastUpdateTime` within
 *    [POST_UPDATE_IPC_QUIESCE_MS]), auxiliary processes such as `:meridian_launcher` defer
 *    `bindService(IpcService, BIND_AUTO_CREATE)` so they do not wake the main process early
 *    between Android's `killDueToPackageUpdate` freeze and the asynchronous `ACTION_PACKAGE_REMOVED`
 *    (`pkg removed`) force-stop pass.
 */
object UpdateProcessManager {
  private const val TAG = "UpdateProcessManager"

  /** Internal broadcast telling auxiliary processes to drop IPC bindings before a self-update. */
  const val ACTION_PREPARE_SELF_UPDATE =
    "com.google.android.accessibility.talkback.update.PREPARE_SELF_UPDATE"

  /**
   * Quiet window after `PackageInfo.lastUpdateTime` during which auxiliary processes defer
   * `BIND_AUTO_CREATE` calls to the main process, letting Android finish package-replacement
   * cleanup and AccessibilityManagerService rebind TalkBackService undisturbed.
   */
  private const val POST_UPDATE_IPC_QUIESCE_MS = 3500L

  private val PRESERVED_PROCESS_SUFFIXES = setOf(":meridian_launcher", ":vnspeak_tts")

  /**
   * Tears down Meridian's own background helper processes and asks `:meridian_launcher` to unbind
   * `IpcService` immediately before launching a same-package update.
   */
  @JvmStatic
  fun prepareForSelfUpdate(context: Context) {
    val appContext = context.applicationContext
    val pkg = appContext.packageName

    runCatching {
      appContext.sendBroadcast(
        Intent(ACTION_PREPARE_SELF_UPDATE).setPackage(pkg)
      )
    }

    for (serviceClass in listOf(
      OcrService::class.java,
      LocalModelService::class.java,
      SodaService::class.java,
    )) {
      runCatching { appContext.stopService(Intent(appContext, serviceClass)) }
    }

    val am = appContext.getSystemService(ActivityManager::class.java) ?: return
    val myPid = Process.myPid()
    val prefix = "$pkg:"
    val processes = runCatching { am.runningAppProcesses }.getOrNull().orEmpty()
    for (proc in processes) {
      val name = proc.processName ?: continue
      if (proc.pid == myPid || !name.startsWith(prefix)) continue
      val suffix = name.substring(pkg.length)
      if (suffix in PRESERVED_PROCESS_SUFFIXES) continue
      LogUtils.i(TAG, "Stopping auxiliary process before self-update: %s (pid=%d)", name, proc.pid)
      runCatching { Process.killProcess(proc.pid) }
    }
  }

  /**
   * Returns the remaining milliseconds to wait before an auxiliary process should bind to the main
   * process with `BIND_AUTO_CREATE` right after a package update, or `0` outside the post-update
   * window.
   */
  @JvmStatic
  fun postUpdateQuiesceRemainingMs(context: Context): Long {
    val lastUpdateTime =
      runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          pm.getPackageInfo(
            context.packageName,
            android.content.pm.PackageManager.PackageInfoFlags.of(0),
          ).lastUpdateTime
        } else {
          @Suppress("DEPRECATION")
          pm.getPackageInfo(context.packageName, 0).lastUpdateTime
        }
      }.getOrNull() ?: return 0L

    val elapsed = System.currentTimeMillis() - lastUpdateTime
    if (elapsed in 0 until POST_UPDATE_IPC_QUIESCE_MS) {
      return POST_UPDATE_IPC_QUIESCE_MS - elapsed
    }
    return 0L
  }
}
