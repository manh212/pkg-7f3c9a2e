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

package com.google.android.accessibility.talkback.report

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import com.google.android.libraries.accessibility.utils.log.DiagnosticCredentials
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the stack trace of Meridian's last crash, so that a problem report sent after it can include
 * it: the report's log is only of the process that sends it, which starts after the crash.
 */
object CrashLog {
  private const val FILE_NAME = "last_crash.txt"
  private const val LAUNCHER_FILE_NAME = "last_launcher_crash.txt"
  private const val MAX_CHARS = 20_000
  /** A crash older than this is left out of reports. */
  private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

  /** Records uncaught exceptions of this process, then lets the earlier handler run. */
  @JvmStatic
  fun install(context: Context) {
    val process = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName()
      else context.packageName
    val filename = if (process.endsWith(":meridian_launcher")) LAUNCHER_FILE_NAME else FILE_NAME
    val earlier = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
      write(context, filename, process, thread, throwable)
      earlier?.uncaughtException(thread, throwable)
    }
  }

  fun recordLauncherFailure(context: Context, throwable: Throwable) {
    write(context, LAUNCHER_FILE_NAME, "${context.packageName}:meridian_launcher", Thread.currentThread(), throwable)
  }

  private fun write(context: Context, filename: String, process: String, thread: Thread, throwable: Throwable) {
    runCatching {
      val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date())
      val text = DiagnosticCredentials.redact(
        "$time process $process pid ${Process.myPid()} thread ${thread.name}\n" +
          "Meridian ${com.google.android.accessibility.talkback.BuildConfig.MERIDIAN_VERSION} build ${com.google.android.accessibility.talkback.BuildConfig.COMMIT_COUNT}\n" +
          throwable.stackTraceToString()
      )
      val retained = if (text.length <= MAX_CHARS) text else
        text.take(MAX_CHARS / 2 - 40) + "\n... middle of stack omitted ...\n" + text.takeLast(MAX_CHARS / 2)
      file(context, filename).writeText(retained)
    }
  }

  /** The last crash, if it was in the last week, or null. */
  @JvmStatic
  fun read(context: Context): String? {
    return listOf(FILE_NAME, LAUNCHER_FILE_NAME).mapNotNull { recent(context, it) }
      .joinToString("\n\n").takeIf { it.isNotBlank() }
  }

  private fun recent(context: Context, filename: String): String? {
    val file = file(context, filename)
    if (!file.isFile || System.currentTimeMillis() - file.lastModified() > MAX_AGE_MS) return null
    return runCatching { DiagnosticCredentials.redact(file.readText()) }
      .getOrNull()?.takeIf { it.isNotBlank() }
  }

  /** Forgets the last crash, once a report has carried it. */
  @JvmStatic
  fun clear(context: Context) {
    file(context, FILE_NAME).delete()
    file(context, LAUNCHER_FILE_NAME).delete()
  }

  private fun file(context: Context, filename: String) =
    File(context.applicationContext.createDeviceProtectedStorageContext().filesDir, filename)
}
