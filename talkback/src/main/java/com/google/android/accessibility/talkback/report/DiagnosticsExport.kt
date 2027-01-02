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

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Environment
import android.os.Process
import android.preference.PreferenceManager
import android.provider.MediaStore
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.appstore.KeyboardIntegration
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.appstore.RecorderHostBridge
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.utils.BatteryUsageTracker
import com.google.android.accessibility.utils.PerformanceHintHelper
import com.google.android.accessibility.utils.LatencyExperiments
import com.google.android.accessibility.talkback.OtherScreenReaderMonitor
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.talkback.eventprocessor.ProcessorEventQueue
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration
import com.google.android.accessibility.talkback.focusmanagement.TraversalTreeCache
import com.google.android.accessibility.talkback.eventprocessor.EventProcessingStats
import com.google.android.accessibility.talkback.migration.MigrationFiles
import com.google.android.accessibility.utils.Logger
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.LowLatencyAudio
import com.google.android.libraries.accessibility.utils.log.DiagnosticCredentials
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.io.IOException
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Builds one diagnostics text out of everything Meridian itself can know: the phone and the app,
 * Meridian's state and audio path, the last crash, a digest of the stored preferences, the
 * performance statistics, and Meridian's recent log. The user saves it to Downloads or copies it,
 * and sends it to whoever is helping. Meridian sends it nowhere itself.
 */
object DiagnosticsExport {
  private const val TAG = "DiagnosticsExport"

  /** The other named preference files read on the cold start, besides the default file. */
  private val OTHER_NAMED_PREFS =
    listOf("braille_keyboard", MigrationFiles.STATE_PREFS)
  private const val LOG_LINES = 10_000
  private const val LOG_MAX_CHARS_COPY = 100_000
  const val EXPORT_BYTES = 50 * 1024 * 1024
  private const val LOG_TIMEOUT_SECONDS = 15L

  /** The whole diagnostics text. Slow: it reads the debug log file, or runs logcat. */
  @WorkerThread
  fun build(context: Context): String = buildWithLogCap(context, LOG_MAX_CHARS_COPY)

  @WorkerThread
  fun writeExport(context: Context, destination: OutputStream, limit: Int = EXPORT_BYTES) {
    val app = context.applicationContext
    DiagnosticCredentialPrefs.refresh(app)
    // Run logcat collection concurrently while snapshot sections and performance stats are gathered.
    val logcatCap = minOf(limit / 5, 2_000_000)
    val rawSystemRef = AtomicReference<String?>()
    val logcatThread = Thread({ rawSystemRef.set(readProcessLogcat(logcatCap)) }, "diag-logcat").apply {
      isDaemon = true
      start()
    }
    val header = buildString {
      appendLine("Meridian diagnostics (API credentials and passwords redacted)")
      appendLine("Generated: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date()))
      appendLine("Debug logging mode: " + if (LogUtils.isEnabled()) "ON" else "OFF")
      append(com.google.android.accessibility.talkback.livescreencontrol.LiveControlTrace.snapshot())
      append(buildSnapshotSections(app))
      append(buildPerformanceStatsSection())
      appendLine("== Recent log of the Meridian process ==")
    }
    try {
      logcatThread.join(TimeUnit.SECONDS.toMillis(LOG_TIMEOUT_SECONDS))
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    }
    openDebugLog(app).use { logs ->
      val rawSystem = rawSystemRef.get()
      val system = if (logs.hasContent()) filterDuplicateTalkBackLogcat(rawSystem) else rawSystem
      logs.write(destination, limit, header, system)
    }
  }

  /**
   * Streams the full diagnostics export into a standard ZIP archive at maximum lossless DEFLATE
   * compression without buffering the uncompressed text in memory.
   */
  @WorkerThread
  fun writeExportZip(
    context: Context,
    destination: OutputStream,
    entryName: String = "meridian-diagnostics.txt",
    limit: Int = EXPORT_BYTES,
  ) {
    val nonClosing = object : FilterOutputStream(destination) {
      override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
      override fun close() = out.flush()
    }
    ZipOutputStream(nonClosing.buffered(65536)).use { zip ->
      zip.setMethod(ZipOutputStream.DEFLATED)
      zip.setLevel(Deflater.BEST_COMPRESSION)
      zip.putNextEntry(ZipEntry(entryName))
      writeExport(context, zip, limit)
      zip.closeEntry()
      zip.finish()
    }
  }

  private val LOGCAT_HEADER_REGEX =
    Regex("""^\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}\s+\d+\s+\d+\s+[VDIWEAF]\s+([^:\s][^:]*):""")

  /**
   * Removes Meridian's own `talkback:` lines from process logcat when `debug-log.txt` is already
   * included, avoiding duplicate lines while keeping 100% of Android framework, ART/native crash,
   * Media3, AudioTrack, and plugin logs.
   */
  internal fun filterDuplicateTalkBackLogcat(logcat: String?): String? {
    if (logcat.isNullOrBlank()) return logcat
    val out = StringBuilder(logcat.length / 2)
    var skippingTalkBackEntry = false
    for (line in logcat.lineSequence()) {
      val match = LOGCAT_HEADER_REGEX.find(line)
      if (match != null) {
        val tag = match.groupValues[1].trim()
        skippingTalkBackEntry = tag.startsWith("talkback")
        if (!skippingTalkBackEntry) {
          if (out.isNotEmpty()) out.append('\n')
          out.append(line)
        }
      } else if (!skippingTalkBackEntry) {
        if (out.isNotEmpty()) out.append('\n')
        out.append(line)
      }
    }
    return if (out.isEmpty()) null else out.toString()
  }

  @WorkerThread
  private fun buildWithLogCap(context: Context, logMaxChars: Int): String {
    val appContext = context.applicationContext
    DiagnosticCredentialPrefs.refresh(appContext)
    val crashText = CrashLog.read(appContext)
    val debugLog = openDebugLog(appContext).use { it.copyTail(logMaxChars) }
    val logcatCap = minOf(logMaxChars / 2, 2_000_000).coerceAtLeast(16_384)
    val rawLogcatLog = readProcessLogcat(logcatCap)
    val logcatLog = if (debugLog != null) filterDuplicateTalkBackLogcat(rawLogcatLog) else rawLogcatLog
    val primaryLog = debugLog ?: rawLogcatLog

    val out = StringBuilder()
    out.append("Meridian diagnostics (API credentials redacted)\n")
    out.append(
      "Privacy: this file contains logs, settings, spoken text, and crash traces for" +
        " troubleshooting. Share it only with people you trust.\n"
    )
    out.append(
      "Generated: " +
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date()) +
        "\n"
    )
    out.append(
      "Debug logging mode: " +
        if (LogUtils.isEnabled()) "ON (full verbose logging)"
        else "OFF (critical errors & crashes only)"
    )
    out.append("\n\n")
    out.append(buildErrorSummarySection(crashText, debugLog, logcatLog))
    out.append(com.google.android.accessibility.talkback.livescreencontrol.LiveControlTrace.snapshot())
    out.append(buildSnapshotSections(appContext))
    out.append(buildPerformanceStatsSection())
    out.append("== Recent log of the Meridian process ==\n")
    if (primaryLog == null) {
      out.append("The log could not be read.\n")
    } else {
      out.append(
        "Source: ${if (debugLog != null) "debug-log.txt" else "logcat"} | " +
          "Lines captured: ${primaryLog.count { it == '\n' }} (at most $logMaxChars characters)\n"
      )
      out.append(primaryLog)
      if (!primaryLog.endsWith("\n")) out.append("\n")
    }
    if (debugLog != null && !logcatLog.isNullOrBlank()) {
      out.append("\n== System & native logcat (process) ==\n")
      out.append(
        "Lines captured: ${logcatLog.count { it == '\n' }} (at most $logcatCap characters)\n"
      )
      out.append(logcatLog)
      if (!logcatLog.endsWith("\n")) out.append("\n")
    }
    return DiagnosticCredentials.redactExport(out.toString())
  }

  /**
   * The snapshot sections of [build] — device and app, Meridian state, audio, last crash,
   * preferences digest — without the recent log. This is the single source of truth for those
   * sections: [build] assembles the export file from it, and [VerboseDiagnosticsLogger] writes
   * it into the log itself while the debug log is on.
   */
  @WorkerThread
  fun buildSnapshotSections(context: Context): String {
    val appContext = context.applicationContext
    val out = StringBuilder()
    deviceAndApp(appContext, out)
    sandFlyState(appContext, out)
    out.append(
      com.google.android.accessibility.talkback.AccessibilityBindingDiagnostics
        .buildDiagnosticsSection(appContext)
    )
    out.append(com.google.android.accessibility.talkback.appstore.LauncherHomeRecovery.diagnostics(appContext))
    out.append("== Braille keyboard visibility ==\n")
    out.append(KeyboardIntegration.brailleDiagnosticStatus(appContext)).append("\n")
    val recLogs = RecorderHostBridge.diagnosticLogs(appContext)
    if (recLogs.isNotEmpty()) {
      out.append("== Meridian Recorder ==\n").append(recLogs).append("\n")
    }
    val pluginDiag = PluginManager.collectDiagnostics(appContext)
    if (pluginDiag.isNotEmpty()) {
      out.append(pluginDiag)
    }
    out.append("== Assistant ==\n")
      .append(com.google.android.accessibility.talkback.taskassistant.TaskAssistant.diagnostics()).append('\n')
      .append(com.google.android.accessibility.talkback.taskassistant.AssistantSpeechInput.diagnostics()).append('\n')
      .append(com.google.android.accessibility.talkback.taskassistant.AssistantWakeService.diagnostics(appContext))
    audioSnapshot(appContext, out)
    aiVoiceSnapshot(appContext, out)
    out.append("== Last crash ==\n")
    out.append(CrashLog.read(appContext) ?: "None recorded in the last 7 days.")
    out.append("\n\n")
    preferencesDigest(appContext, out)
    latencyControls(appContext, out)
    out.append(com.google.android.accessibility.talkback.TalkBackService.navigationProbeSummary())
      .append('\n')
    out.append(EventProcessingStats.snapshot()).append('\n')
    out.append(com.google.android.accessibility.talkback.feedbackpolicy.ScreenFeedbackManager.homeSpeechSummary())
      .append('\n')
    out.append(com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.launchSummary())
    out.append("\n")
    out.append(BatteryUsageTracker.buildCompactSummary(appContext, buildBatteryDiagnosticFlags(appContext)))
    out.append("\n")
    return redactRecentLog(out.toString())
  }

  /** Human-readable values for the developer controls used during swipe-latency experiments. */
  private fun latencyControls(context: Context, out: StringBuilder) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val extrasDisabled =
      prefs.getBoolean(
        context.getString(R.string.pref_disable_latency_extras_key),
        context.resources.getBoolean(R.bool.pref_disable_latency_extras_default))
    val pinnedLatencyEnabled =
      !prefs.getBoolean(
        context.getString(R.string.pref_disable_latency_pinned_key),
        context.resources.getBoolean(R.bool.pref_disable_latency_pinned_default))
    val prepareAdjacent = prefs.getBoolean("pref_prepare_adjacent_speech", true)
    val prepareSecondAhead = prefs.getBoolean("pref_prepare_second_ahead_speech", true)
    val selectedProcessingLevel = prefs.getString("pref_event_processing_level", "low")
    val prepareSpeechActive =
      !extrasDisabled && (prepareAdjacent || prepareSecondAhead)
    out.append("Build: ${BuildConfig.COMMIT_COUNT}\n")
    out.append("== Latency experiments ==\n")
    for (feature in LatencyExperiments.Feature.values()) {
      out.append("${feature.key}: ${prefs.getBoolean(feature.key, feature.defaultEnabled)}\n")
    }
    out.append("PCM preparation enabled by settings: ${!extrasDisabled && (prefs.getBoolean("pref_latency_pcm_adjacent", LatencyExperiments.Feature.PCM_ADJACENT.defaultEnabled) || prefs.getBoolean("pref_latency_pcm_second", LatencyExperiments.Feature.PCM_SECOND.defaultEnabled))}\n")
    out.append(failoverTts()?.navigationCacheSummary() ?: "Navigation PCM cache: unavailable")
    out.append("\n")
    out.append("== Latency controls ==\n")
    out.append("Fast double-tap feedback selected: ${prefs.getBoolean(LatencyExperiments.Feature.FAST_DOUBLE_TAP.key, false)}\n")
    out.append("Stationary touch exploration wait: ${LatencyExperiments.stationaryTouchDelayMs(prefs)} ms\n")
    out.append("Latency extras disabled: $extrasDisabled\n")
    out.append("Pinned latency optimizations: $pinnedLatencyEnabled\n")
    out.append("Speech preparation for adjacent item: $prepareAdjacent\n")
    out.append("Speech preparation for second-ahead item: $prepareSecondAhead\n")
    out.append("Speech preparation enabled by settings: $prepareSpeechActive\n")
    out.append("Split announcements: ${FailoverTextToSpeech.splitAtFirstSeparatorEnabled}\n")
    out.append("Order cache selected: ${prefs.getBoolean("pref_order_cache", true)}\n")
    out.append("Order cache effective: ${TraversalTreeCache.enabled}\n")
    out.append("Split control speech selected: ${prefs.getBoolean("pref_split_control_speech", false)}\n")
    out.append("Event processing level selected: $selectedProcessingLevel\n")
    out.append("Event processing level effective: ${ProcessorEventQueue.getProcessingLevel()}\n\n")
  }

  /**
   * The preferences digest section: the default preferences file's facts and a per-key
   * readable values with credentials redacted, then file facts only for the other
   * named preference files.
   */
  private fun preferencesDigest(context: Context, out: StringBuilder) {
    // Built into a scratch buffer first: this section is a measuring instrument and must never
    // break the diagnostics text it rides in, so any failure lands as one explicit line instead.
    val section = StringBuilder()
    try {
      section.append("== Preferences digest ==\n")
      // The same device-protected context the preferences themselves are read through, so the
      // directory named here is the one holding the file the service loads at the cold start.
      val deContext = ContextCompat.createDeviceProtectedStorageContext(context) ?: context
      val prefsDir = File(deContext.dataDir, "shared_prefs")
      val defaultName = PreferenceManager.getDefaultSharedPreferencesName(deContext)
      val file = File(prefsDir, "$defaultName.xml")
      section.append("File: ${PrefsDigest.fileDescription(file)}\n")
      section.append(
        "Backup file: ${PrefsDigest.fileDescription(File(prefsDir, "$defaultName.xml.bak"))}\n"
      )
      val all = SharedPreferencesUtils.getSharedPreferences(context).all
      section.append("Keys: ${all.size}\n")
      for (line in PrefsDigest.readableLines(all)) {
        section.append(line).append("\n")
      }
      section.append("Other preference files:\n")
      for (name in OTHER_NAMED_PREFS) {
        section.append("${PrefsDigest.fileDescription(File(prefsDir, "$name.xml"))}\n")
      }
    } catch (e: Throwable) {
      out.append("== Preferences digest ==\n")
      out.append("Preferences digest: unavailable (${e.javaClass.simpleName})\n\n")
      return
    }
    section.append("\n")
    out.append(section)
  }

  /**
   * The performance statistics section of [build], captured at the moment the text is built: the
   * collection status line — the same line [VerboseDiagnosticsLogger] writes at the head of its
   * log snapshot — and, when statistics collection is enabled in developer settings, the
   * statistics themselves. Capturing them here, rather than relying on the copies written into
   * the log at VERBOSE, keeps them in the exported text even after those log lines have scrolled
   * out of the log buffer.
   */
  @WorkerThread
  fun buildPerformanceStatsSection(): String {
    val out = StringBuilder()
    out.append("== Performance statistics ==\n")
    out.append(performanceStatsStatusLine()).append("\n")
    if (Performance.getInstance().computeStatsEnabled || LatencyExperiments.Feature.TRACE.enabled() ||
      LatencyExperiments.Feature.STALL_CAPTURE.enabled()) {
      displayPerformanceStats(
        Logger { format, args ->
          val line =
            if (args.isNullOrEmpty()) format else String.format(Locale.ROOT, format, *args)
          out.append(line).append("\n")
        }
      )
    }
    out.append("\n")
    return out.toString()
  }

  /** The one-line statistics collection status, shared by the export text and the log snapshot. */
  fun performanceStatsStatusLine(): String =
    "Performance statistics collection: " +
      if (Performance.getInstance().computeStatsEnabled) "on" else "off"

  /**
   * Sends the current performance statistics to [logger] — the same displays, in the same order,
   * for the export text above and for the log at VERBOSE through [VerboseDiagnosticsLogger], so
   * the two can never drift apart.
   */
  fun displayPerformanceStats(logger: Logger) {
    val performance = Performance.getInstance()
    performance.displayLabelToStats(logger)
    performance.displayStatToLabelCompare(logger)
    performance.displayAllEventStats(logger)
    performance.displayPreparedSpeechStats(logger)
    performance.displayNavigationStats(logger)
    // Q11f: the Navigation PCM cache/work summary, on this same shared display path, so
    // it appears both in the periodic log dumps (VerboseDiagnosticsLogger calls this
    // function) and in the export text (buildPerformanceStatsSection calls it), and the
    // two can never drift apart. When the speech service is not running there is no
    // cache to report, and nothing is logged. The summary already dumps every Work
    // value, so the Q11 failure-cause split appears in the snapshots automatically.
    // (The same summary is also printed once in the snapshot sections by
    // latencyControls, via navigationCacheSummary() — that copy is the at-export-time
    // state line; this one is the periodic series worker 1 found missing.)
    failoverTts()?.navigationCacheSummary()?.lines()?.forEach { logger.log("%s", it) }
    logger.log("Timing: HEARD is first PCM callback, not physical speaker output. Stages overlap.")
    logger.log("AUDIO_SUBMITTED is the first successful AudioTrack write; TTS_START is the engine callback.")
    logger.log("FIRST_SOUND_PCM is the first nonzero PCM block; SOUND_SUBMITTED is its successful write, not acoustic onset.")
    logger.log("NAVIGATION labels include linked focus and scroll responses; time starts after gesture recognition.")
    logger.log("Percentiles use the latest 300 samples; counts and means include all collected samples.")
    logger.log(TraversalTreeCache.buildTimingSummary())
    val orderReused = TraversalTreeCache.orderCacheReused()
    val orderBuilt = TraversalTreeCache.orderCacheBuilt()
    val orderLive = TraversalTreeCache.orderCacheLiveAnswers()
    if (orderReused + orderBuilt + orderLive > 0) {
      logger.log(
        "Order cache: %d reused, %d built, %d live answers",
        orderReused,
        orderBuilt,
        orderLive)
    }
  }

  /**
   * Saves [text] as a file in the public Downloads folder, and returns whether it was saved.
   * Downloads through MediaStore needs Android 10 or later; before that there is no way to write
   * there without a storage permission Meridian does not hold.
   */
  fun buildBatteryDiagnosticFlags(context: Context): BatteryUsageTracker.DiagnosticFlags {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    return BatteryUsageTracker.DiagnosticFlags(
      debugLogOn = LogUtils.isEnabled(),
      performanceStatsOn = Performance.getInstance().getComputeStatsEnabled(),
      backTapEnabled = prefs.getBoolean("pref_back_tap_enabled", false),
      audioKeepWarmEnabled = LatencyExperiments.Feature.AUDIO_KEEP_WARM.enabled(),
      keepScreenOnWhileSpeaking = prefs.getBoolean("pref_keep_screen_on_while_speaking", false),
      prepareAdjacentSpeech = prefs.getBoolean("pref_prepare_adjacent_speech", true),
    )
  }

  fun buildBatteryReport(context: Context): String {
    val app = context.applicationContext
    return BatteryUsageTracker.buildDetailedReport(app, buildBatteryDiagnosticFlags(app))
  }

  @WorkerThread
  fun saveBatteryReportToDownloads(context: Context, text: String): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    val resolver = context.contentResolver
    val name =
      "meridian-battery-" +
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) +
        ".txt"
    val values =
      ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
      }
    val uri =
      try {
        resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
      } catch (_: RuntimeException) {
        null
      } ?: return false
    return try {
      resolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: return false
      true
    } catch (_: Exception) {
      resolver.delete(uri, null, null)
      false
    }
  }

  @WorkerThread
  fun saveToDownloads(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    val resolver = context.contentResolver
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
    val name = "meridian-diagnostics-$stamp.zip"
    val txtEntryName = "meridian-diagnostics-$stamp.txt"
    val values =
      ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "application/zip")
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.Downloads.IS_PENDING, 1)
      }
    val uri =
      try {
        resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
      } catch (e: RuntimeException) {
        LogUtils.w(TAG, "Cannot create the diagnostics file: %s", e)
        null
      } ?: return false
    return try {
      val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
      stream.use { writeExportZip(context, it, txtEntryName, EXPORT_BYTES) }
      val published = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
      if (resolver.update(uri, published, null, null) < 1) throw IOException("Cannot publish diagnostics")
      true
    } catch (e: Exception) {
      // A runtime failure from the resolver must end as a reported failure, not a dead worker.
      LogUtils.w(TAG, "Cannot write the diagnostics file: %s", e)
      try {
        resolver.delete(uri, null, null)
      } catch (ignored: RuntimeException) {}
      false
    }
  }

  private fun deviceAndApp(context: Context, out: StringBuilder) {
    out.append("== Device and app ==\n")
    out.append("Manufacturer: ${Build.MANUFACTURER}\n")
    out.append("Model: ${Build.MODEL}\n")
    out.append("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n")
    out.append("Build fingerprint: ${Build.FINGERPRINT.take(120)}\n")
    try {
      val info = context.packageManager.getPackageInfo(context.packageName, 0)
      val code =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else info.versionCode.toLong()
      out.append("Meridian: ${info.versionName} (version code $code)\n")
    } catch (e: PackageManager.NameNotFoundException) {
      out.append("Meridian: version unknown\n")
    }
    out.append("\n")
  }

  private fun sandFlyState(context: Context, out: StringBuilder) {
    val res = context.resources
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    out.append("== Meridian state ==\n")
    out.append("Debug log: ${if (LogUtils.isEnabled()) "on" else "off"}\n")
    val service = TalkBackService.getInstance()
    val competing = service?.competingScreenReaderName
      ?: OtherScreenReaderMonitor.findCompetingScreenReader(context)
    out.append("Service active: ${TalkBackService.isServiceActive()}\n")
    out.append("Paused: ${PauseController.isPaused()}\n")
    out.append("Yielding to other screen reader: ${service?.isYieldingToOtherScreenReader() ?: false}\n")
    if (competing != null) {
      out.append("Competing screen reader: $competing\n")
    }
    out.append("Touch exploration flag: ${service?.isTouchExplorationFlagSet() ?: "unavailable"}\n")
    out.append("License restricted: ${DeviceLicenseManager.restricted(context)} (offline locked: ${DeviceLicenseManager.offlineLocked(context)})\n")
    out.append("License status: ${DeviceLicenseManager.status(context)}\n")
    val typingMethod =
      SharedPreferencesUtils.getIntFromStringPref(
        prefs,
        res,
        R.string.pref_typing_confirmation_key,
        R.string.pref_typing_confirmation_default,
      )
    out.append("Typing method: $typingMethod (${typingMethodName(typingMethod)})\n")
    val tts = failoverTts()
    if (tts == null) {
      val setting =
        prefs.getBoolean(
          FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY,
          FailoverTextToSpeech.lowLatencyAudioDefault(context),
        )
      out.append("Live speech state: not available; the values below are from settings.\n")
      out.append("Low-latency audio setting: ${if (setting) "on" else "off"}\n")
      out.append("TTS engine: not available while the speech service is not running\n")
    } else {
      out.append("Low-latency audio setting: ${if (tts.isLowLatencyAudioOn) "on" else "off"}\n")
      out.append("ADPF performance hint: ${PerformanceHintHelper.statusSummary()}\n")
      val engine = tts.currentTtsEnginePackage
      if (engine == null) {
        out.append("TTS engine: none running yet\n")
      } else {
        out.append("TTS engine: ${engineLabel(context, engine)} ($engine)\n")
        if (tts.isLowLatencyOffForCurrentEngine) {
          out.append(
            "Low-latency playback for this engine: off" +
              " (reason: ${tts.lowLatencyOffReason ?: "unknown"})\n"
          )
        } else {
          out.append("Low-latency playback for this engine: on\n")
        }
      }
    }
    out.append("\n")
  }

  private fun audioSnapshot(context: Context, out: StringBuilder) {
    out.append("== Audio ==\n")
    val audioManager = context.getSystemService(AudioManager::class.java)
    out.append(
      "System output sample rate: " +
        "${audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) ?: "unknown"}\n"
    )
    out.append(
      "System output frames per buffer: " +
        "${audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER) ?: "unknown"}\n"
    )
    runCatching {
      val stream = FailoverTextToSpeech.getSpeechAudioStream(context)
      val level = audioManager?.getStreamVolume(stream)
      val maximum = audioManager?.getStreamMaxVolume(stream)
      out.append("Speech stream: $stream, level: $level/$maximum\n")
    }
    val players = LowLatencyAudio.players()
    if (players.isEmpty()) {
      out.append("Low-latency player: inactive\n")
      out.append("Why: ${inactiveReason(context)}\n")
    } else {
      players.forEachIndexed { index, player ->
        val snapshot = player.snapshot()
        out.append("Low-latency player ${index + 1} (usage: ${usageName(snapshot.usage)}):\n")
        out.append("  Sample rate: ${snapshot.sampleRate} Hz\n")
        out.append("  Burst: ${snapshot.burstFrames} frames\n")
        out.append("  System burst: ${snapshot.systemBurstFrames} frames\n")
        out.append("  Fast path: ${if (snapshot.fastPath) "yes" else "no"}\n")
        out.append("  AAudio: ${snapshot.aaudioStatus}\n")
        out.append("  Last PCM speech gain: ${snapshot.speechGain}\n")
        if (snapshot.recoveryProfile > 0) {
          out.append("  Recovery target: p${snapshot.recoveryProfile}, retry in ${snapshot.retryInMs} ms\n")
        }
        out.append("  Resumed PCM shortages: ${snapshot.resumedShortages}\n")
        out.append("  End-of-stream PCM waits: ${snapshot.tailWaits}\n")
        out.append("  Interrupted PCM shortages: ${snapshot.interruptedShortages}\n")
        out.append("  Open PCM shortages: ${snapshot.pendingShortages}\n")
        out.append("  DSP/resample writes: ${snapshot.dspWrites}\n")
        out.append("  PCM shortage counters cover this player's lifetime.\n")
        out.append("  PCM shortage duration is not a measured physical speaker gap.\n")
        if (snapshot.bufferSizeInFrames >= 0) {
          val ms = snapshot.bufferSizeInFrames * 1000.0 / snapshot.sampleRate
          out.append(
            "  Buffer: ${snapshot.bufferSizeInFrames} frames" +
              " (${String.format(Locale.ROOT, "%.1f", ms)} ms)\n"
          )
          out.append("  Buffer capacity: ${snapshot.bufferCapacityInFrames} frames\n")
          out.append("  Underruns: ${snapshot.underrunCount}\n")
          out.append("  Callback gaps: ${snapshot.callbackUnderruns}\n")
          out.append("  Active audio gaps: ${snapshot.confirmedGaps}\n")
          out.append("  Buffer increases: ${snapshot.increases}, decreases: ${snapshot.decreases}\n")
          out.append("  Play state: ${playStateName(snapshot.playState)}\n")
        } else {
          out.append("  Track: none (the player has no track now)\n")
        }
        out.append(
          "  Audio thread running: ${if (snapshot.audioThreadRunning) "yes" else "no"}\n"
        )
        out.append("  Gave up: ${if (snapshot.broken) "yes" else "no"}\n")
        out.append("  Shut down: ${if (snapshot.released) "yes" else "no"}\n")
        val deviceType = snapshot.routedDeviceType
        out.append(
          "  Output device: " +
            (if (deviceType == null) "unknown"
            else "${deviceTypeName(deviceType)}${snapshot.routedDeviceName?.let { " ($it)" } ?: ""}") +
            "\n"
        )
      }
    }
    out.append("\n")
  }

  /** Why there is no low-latency player, as far as can be told without making one. */
  private fun inactiveReason(context: Context): String {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val setting =
      prefs.getBoolean(
        FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY,
        FailoverTextToSpeech.lowLatencyAudioDefault(context),
      )
    if (!setting) return "the low-latency audio setting is off"
    if (TalkBackService.getInstance() == null) return "SandFly is not running"
    return "no player has been made yet; a player is made the first time speech or a sound" +
      " uses the low-latency path"
  }

  private fun failoverTts(): FailoverTextToSpeech? {
    val service = TalkBackService.getInstance() ?: return null
    return try {
      service.speechController.failoverTts
    } catch (e: IllegalStateException) {
      null
    }
  }

  private fun engineLabel(context: Context, enginePackage: String): String =
    try {
      val manager = context.packageManager
      manager.getApplicationLabel(manager.getApplicationInfo(enginePackage, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
      enginePackage
    }

  private fun typingMethodName(method: Int): String =
    when (method) {
      FocusProcessorForTapAndTouchExploration.DOUBLE_TAP -> "double tap"
      FocusProcessorForTapAndTouchExploration.LIFT_TO_TYPE -> "lift to type"
      FocusProcessorForTapAndTouchExploration.FORCE_LIFT_TO_TYPE_ON_IME ->
        "lift to type on any key"
      FocusProcessorForTapAndTouchExploration.LIFT_TO_TYPE_EXCEPT_ACTION_KEY ->
        "lift to type except action key"
      FocusProcessorForTapAndTouchExploration.SINGLE_TAP_TO_TYPE -> "direct key input"
      FocusProcessorForTapAndTouchExploration.DIRECT_SILENT_TYPING -> "direct silent typing"
      else -> "unknown"
    }

  private fun usageName(usage: Int): String =
    when (usage) {
      AudioAttributes.USAGE_MEDIA -> "media"
      AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY -> "accessibility"
      AudioAttributes.USAGE_NOTIFICATION -> "notification"
      AudioAttributes.USAGE_ALARM -> "alarm"
      else -> "usage $usage"
    }

  private fun playStateName(state: Int): String =
    when (state) {
      AudioTrack.PLAYSTATE_STOPPED -> "stopped"
      AudioTrack.PLAYSTATE_PAUSED -> "paused"
      AudioTrack.PLAYSTATE_PLAYING -> "playing"
      else -> "unknown ($state)"
    }

  private fun deviceTypeName(type: Int): String =
    when (type) {
      AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
      AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
      AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired headset"
      AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired headphones"
      AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
      AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
      AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
      AudioDeviceInfo.TYPE_HEARING_AID -> "hearing aid"
      else -> "type $type"
    }

  private fun openDebugLog(context: Context): DiagnosticStream {
    LogUtils.flushLogFile()
    val dir = (ContextCompat.createDeviceProtectedStorageContext(context) ?: context).filesDir
    return DiagnosticStream(
      listOf(
        File(dir, LogUtils.ERROR_LOG_FILE_NAME),
        File(dir, LogUtils.LOG_OLD_FILE_NAME),
        File(dir, LogUtils.LOG_FILE_NAME),
      )
    )
  }

  /** Reads this process's Android logcat buffer (captures native, framework, and android.util.Log). */
  @WorkerThread
  private fun readProcessLogcat(logMaxChars: Int): String? {
    val process =
      try {
        ProcessBuilder(
            "logcat",
            "-d",
            "-v",
            "threadtime",
            "-t",
            LOG_LINES.toString(),
            "--pid",
            Process.myPid().toString(),
          )
          .redirectErrorStream(true)
          .start()
      } catch (e: IOException) {
        LogUtils.w(TAG, "Cannot run logcat: %s", e)
        return null
      }
    val read = AtomicReference<String?>()
    val reader =
      Thread {
        read.set(
          try {
            process.inputStream.bufferedReader().use { source ->
              val recent = ArrayDeque<String>()
              var size = 0
              source.forEachLine { line ->
                recent.addLast(line)
                size += line.length + 1
                while (size > logMaxChars && recent.isNotEmpty()) {
                  size -= recent.removeFirst().length + 1
                }
              }
              recent.joinToString("\n")
            }
          } catch (e: IOException) {
            LogUtils.w(TAG, "Cannot read the log: %s", e)
            null
          }
        )
      }
    reader.start()
    return try {
      reader.join(TimeUnit.SECONDS.toMillis(LOG_TIMEOUT_SECONDS))
      if (reader.isAlive) {
        LogUtils.w(TAG, "Reading the log timed out")
        null
      } else {
        read.get()?.let { log ->
          if (log.length <= logMaxChars) log
          else log.takeLast(logMaxChars).substringAfter('\n')
        }
      }
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      null
    } finally {
      process.destroy()
    }
  }

  /** Summarizes crashes, errors (E/A/F), and warnings (W) at the top of the report for fast triage. */
  internal fun buildErrorSummarySection(
    crashText: String?,
    debugLog: String?,
    logcatLog: String?,
  ): String = buildString {
    append("== Errors & warnings summary ==\n")
    val headerLevelRegex = Regex(
      """^(?:\d\d-\d\d )?\d\d:\d\d:\d\d\.\d{3}\s+(?:\[[^\]]*]\s+|\d+\s+\d+\s+)?([VDIWEAF])[ /]"""
    )
    val errorEntries = ArrayList<String>()
    val warnEntries = ArrayList<String>()

    fun collectFrom(source: String?) {
      if (source.isNullOrBlank()) return
      var currentBucket: MutableList<String>? = null
      val currentEntry = StringBuilder()
      fun flush() {
        if (currentBucket != null && currentEntry.isNotEmpty()) {
          currentBucket!!.add(currentEntry.toString().trimEnd())
        }
        currentBucket = null
        currentEntry.setLength(0)
      }
      for (line in source.lineSequence()) {
        val m = headerLevelRegex.find(line)
        if (m != null) {
          flush()
          val level = m.groupValues[1]
          currentBucket = when (level) {
            "E", "A", "F" -> errorEntries
            "W" -> warnEntries
            else -> null
          }
          if (currentBucket != null) {
            currentEntry.append(line).append('\n')
          }
        } else if (currentBucket != null && line.isNotBlank()) {
          // Keep full stack trace / continuation lines attached to their error or warning.
          currentEntry.append(line).append('\n')
        }
      }
      flush()
    }

    collectFrom(debugLog)
    if (logcatLog != null && logcatLog != debugLog) {
      collectFrom(logcatLog)
    }

    append("Last crash recorded: ${if (crashText.isNullOrBlank()) "none" else "YES (see == Last crash ==)"}\n")
    append("Errors (E/A/F): ${errorEntries.size} | Warnings (W): ${warnEntries.size}\n")
    if (errorEntries.isNotEmpty()) {
      val shownErrors = errorEntries.takeLast(100)
      append("--- Recent errors (showing ${shownErrors.size} of ${errorEntries.size}) ---\n")
      for (entry in shownErrors) {
        append(entry).append('\n')
      }
    }
    if (warnEntries.isNotEmpty()) {
      val shownWarns = warnEntries.takeLast(50)
      append("--- Recent warnings (showing ${shownWarns.size} of ${warnEntries.size}) ---\n")
      for (entry in shownWarns) {
        append(entry).append('\n')
      }
    }
    append('\n')
  }

  /** Summarizes built-in AI Voice engine state, quality tiers, and cloned voices. */
  private fun aiVoiceSnapshot(context: Context, out: StringBuilder) {
    out.append("== AI Voice status ==\n")
    try {
      val registered = com.google.android.accessibility.utils.output.InternalAiTts.isRegistered()
      val quality = com.google.android.accessibility.utils.output.InternalAiTts.getGlobalQuality(context)
      val normalInstalled = com.google.android.accessibility.talkback.aitts.AiVoiceModels.isQualityInstalled(
        context, com.google.android.accessibility.utils.output.InternalAiTts.QUALITY_LOW)
      val highInstalled = com.google.android.accessibility.talkback.aitts.AiVoiceModels.isQualityInstalled(
        context, com.google.android.accessibility.utils.output.InternalAiTts.QUALITY_HIGH)
      val cloneReady = com.google.android.accessibility.talkback.aitts.AiVoiceModels.isCloneReady(context)
      val activeQuality = com.google.android.accessibility.utils.output.InternalAiTts.getActiveQuality(context)
      val activeVoiceId = com.google.android.accessibility.talkback.aitts.AiVoiceRegistry.resolveVoiceId(
        context, com.google.android.accessibility.utils.output.InternalAiTts.getActiveVoice(context))
      val activeVoiceLabel = com.google.android.accessibility.talkback.aitts.AiVoiceRegistry.labelFor(context, activeVoiceId)
      val clonedCount = com.google.android.accessibility.talkback.aitts.AiVoiceRegistry.clonedVoices(context).size
      out.append("AI Voice provider registered: $registered\n")
      out.append("Global quality: ${com.google.android.accessibility.talkback.aitts.AiVoiceTrace.tierName(quality)}\n")
      out.append("Active quality: ${com.google.android.accessibility.talkback.aitts.AiVoiceTrace.tierName(activeQuality)}\n")
      out.append("Loaded runtime: ${com.google.android.accessibility.talkback.aitts.AiTtsEngine.runtimeStatus()}\n")
      out.append("Runtime preference: XNNPACK 4 threads, fallback CPU 4 threads, quality check off\n")
      out.append("Active voice: $activeVoiceLabel ($activeVoiceId)\n")
      out.append("Installed tiers: normal=$normalInstalled, high=$highInstalled\n")
      out.append("Voice clone ready: $cloneReady | Cloned voices: $clonedCount\n")
      out.append("Download state: tts=${com.google.android.accessibility.talkback.aitts.AiVoiceModels.ttsState}, clone=${com.google.android.accessibility.talkback.aitts.AiVoiceModels.cloneState}\n\n")
    } catch (e: Throwable) {
      out.append("AI Voice status unavailable: ${e.javaClass.simpleName}: ${e.message}\n\n")
    }
  }

  internal fun redactRecentLog(log: String): String = DiagnosticCredentials.redact(log)

  internal fun redactCrash(trace: String): String = DiagnosticCredentials.redact(trace)
}
