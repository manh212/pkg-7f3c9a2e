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

package com.google.android.accessibility.talkback.backup

import android.content.ActivityNotFoundException
import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.pm.PackageManager
import android.provider.CallLog
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.os.UserManagerCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.clipboard.ClipboardHistory
import com.google.android.accessibility.talkback.clipboard.FavoriteTexts
import com.google.android.accessibility.talkback.compositor.UsageHintMode
import com.google.android.accessibility.talkback.labeling.CustomLabelsBackup
import com.google.android.accessibility.talkback.migration.MigrationFiles
import com.google.android.accessibility.talkback.soundthemes.SoundThemes
import com.google.android.accessibility.talkback.texteditor.EditorDocuments
import com.google.android.accessibility.talkback.timer.CountdownAlarm
import com.google.android.accessibility.talkback.timer.TimerKeepAliveService
import com.google.android.accessibility.talkback.timer.TimerSounds
import com.google.android.accessibility.talkback.utils.VerbosityPreferences
import com.google.android.accessibility.talkback.appstore.KeyboardCatalog
import com.google.android.accessibility.talkback.appstore.KeyboardModule
import com.google.android.accessibility.talkback.appstore.KeyboardSoundFiles
import com.google.android.accessibility.talkback.appstore.KeyboardStore
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge
import com.google.android.accessibility.talkback.appstore.PluginStateCleaner
import com.google.android.accessibility.talkback.directtouch.DirectTouchSettings
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.labeling.LabelsTable
import com.google.android.accessibility.utils.output.LowLatencyAudio
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Exports Meridian's settings to a file and imports them from one, so that a phone can be set up
 * like another. The file holds every preference file, in device-protected and in
 * credential-protected storage, except the updater's state, the state of the move from Meridian
 * Aaron, and API keys.
 *
 * Custom labels, the clipboard history and favorites, the timer and key sounds with their
 * files, the installed sound themes and the installed scripts are in it too, each as a
 * section of their own.
 *
 * The Braille keyboard's settings are in it too, except its custom sound choices and its
 * touch calibration, which belong to the phone they were set on.
 *
 * The text editor's documents are in it too, as a section of their own next to the files.
 *
 * Each of those pieces can also be backed up and restored on its own, from the Backup
 * screen: [exportItem] writes one item in this same format, and [importItem] restores
 * only that item from a file, even when the file holds more. The full backup and
 * restore above stay exactly as they are.
 *
 * A settings file exported from Meridian can be imported too.
 *
 * A settings profile holds settings of the main, braille keyboard and braille display preference
 * files, without the state that only this phone has, such as whether a tutorial was shown: see
 * [profileValues]. While profiles are applied, an exported file holds the settings as they are
 * without them.
 */
object SettingsBackup {
  private const val TAG = "SettingsBackup"
  private const val FORMAT = "meridian-settings"
  private const val LEGACY_FORMAT = "sandfly-settings"
  private const val VERSION = 1
  private const val DOCUMENTS_KEY = "editorDocuments"
  private const val LABELS_KEY = "customLabels"
  private const val CLIPBOARD_HISTORY_KEY = "clipboardHistory"
  private const val FAVORITES_KEY = "favoriteTexts"
  private const val TIMER_SOUNDS_KEY = "timerSounds"
  private const val KEY_SOUNDS_KEY = "keySounds"
  private const val SOUND_THEMES_KEY = "soundThemes"
  private const val SCRIPTS_KEY = "scripts"
  private const val SETTINGS_PROFILES_KEY = "settingsProfiles"
  private const val INSTALLED_PLUGINS_KEY = "installedPlugins"
  private const val SMS_MESSAGES_KEY = "smsMessages"
  private const val PHONE_CALL_LOGS_KEY = "phoneCallLogs"
  private const val PHONE_CONTACTS_KEY = "phoneContacts"
  private const val FILE_NAME = "meridian-settings.json"
  private const val PRIVATE_FILE_NAME = "meridian-settings-private.json"
  private const val INCLUDES_SECRETS_KEY = "includesSecrets"
  private const val INITIAL_SETTINGS_FILE = "initial-settings.json"
  private const val BUNDLED_DEFAULTS_APPLIED = "bundled_defaults_applied"
  private const val LEGACY_GESTURE_DEFAULTS_PRESERVED = "legacy_gesture_defaults_preserved"
  private const val EVENT_PROCESSING_LEVEL_RESET = "event_processing_level_reset"
  private const val USAGE_HINTS_RESET = "usage_hints_reset_2"
  private const val SMALL_AUDIO_BUFFER_RESET = "small_audio_buffer_default_off_applied"
  private const val KEY_EVENT_PROCESSING_LEVEL = "pref_event_processing_level"
  /**
   * The most a settings file can be, for export and for import. Sounds and themes ride
   * the file as base64, so a backup with every timer sound chosen at its largest is
   * about 20 MB on its own; 32 MB covers the sounds, themes and scripts a phone
   * realistically holds, with room. Larger would need the file streamed instead of held
   * whole in memory: this design holds the JSON tree, its text and its bytes at once,
   * about five times the file, and the app has no large heap. A backup past the limit
   * fails loudly on export and on import, instead of dropping files to fit it.
   */
  private const val MAX_BYTES = 32 * 1024 * 1024
  /** A script's files, as a backup may hold them: the same limits as a script package. */
  private const val SCRIPTS_MAX_BYTES = 5L * 1024 * 1024
  private const val SCRIPTS_MAX_FILES = 200
  private const val PREFS_SUFFIX = ".xml"

  /** The default preference file, whose name holds the app ID, so a file from another ID fits. */
  private const val DEFAULT_PREFS = "default"
  private const val DEVICE = "device"
  private const val CREDENTIAL = "credential"
  private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "settings-backup").apply { isDaemon = true }
  }
  private val mainHandler = Handler(Looper.getMainLooper())

  /** API keys stay on the phone, since the file can be shared or synced anywhere. */
  @VisibleForTesting
  val SECRET_KEYS = setOf("pref_gemini_api_key", "pref_ai_service_api_key")

  private val SKIPPED_FILES = setOf(MigrationFiles.STATE_PREFS, "meridian_enrollment", "meridian_support_private", "mode_rollback", "screen_light")

  private const val BRAILLE_PREFS = "BraillePhoneBreakthroughV2Prefs"

  private val BRAILLE_PHONE_KEYS =
    setOf(
      "use_custom_sound",
      "custom_sound_uri",
      "custom_sound_capital_uri",
      "custom_sound_space_uri",
      "use_calibrated_points",
      "eight_cal_valid",
    ) + (1..8).flatMap { listOf("cal_x_$it", "cal_y_$it", "eight_cal_x_$it", "eight_cal_y_$it") }

  /**
   * The preference files, besides the default one, that a settings profile holds. Other files keep
   * installed scripts, script sources, sound theme drafts and other content, not settings.
   */
  private val PROFILE_FILES = setOf("braille_keyboard")

  /**
   * Settings that stay as they are when a settings profile is applied: the state of first runs,
   * tutorials, migrations, downloads and counters, which describe this phone and not a profile.
   * Meridian's speech-control answers are not listed here: Meridian has no such feature.
   */
  private val PROFILE_STATE_KEYS =
    setOf(
      "has_training_exit",
      "has_onboarding_exit",
      "pref_direct_touch_seen",
      "pref_audio_outputs_seen",
      "talkback_enabled_count",
      "talkback_off_timestamp",
      "pref_previous_global_window_animation_scale_key",
      "migration_done",
      "migration_attempts",
      "cache_cleanup_version",
      "battery_optimization_check_done",
    )

  /** Parts of the keys of [PROFILE_STATE_KEYS]-like state. */
  private val PROFILE_STATE_FRAGMENTS =
    listOf(
      "_shown_times",
      "first_time",
      "first_update",
      "opt_in_count",
      "_installed",
      "_uninstalled",
      "install_lib",
      "_tutorial_done",
    )

  /** Whether [key] is left out of settings profiles and kept when one is applied. */
  @VisibleForTesting
  fun isKeptOutOfProfiles(key: String): Boolean =
    key in PROFILE_STATE_KEYS ||
      key in BACKTALK_SKIPPED_KEYS ||
      key.endsWith("_shown") ||
      key.endsWith("_shown_key") ||
      PROFILE_STATE_FRAGMENTS.any { key.contains(it) }

  /** Files of libraries, such as Google Play services and WebView, which hold their own state. */
  private val LIBRARY_PREFIXES = listOf("com.google.", "androidx.", "WebView", "Firebase")

  /** Sets up the combined Backup & Restore All row (and legacy export/import rows if present). */
  @JvmStatic
  fun setUpPreferences(fragment: PreferenceFragmentCompat) {
    val allRow =
      fragment.findPreference<Preference>(fragment.getString(R.string.pref_backup_restore_all_key))
    val export =
      fragment.findPreference<Preference>(fragment.getString(R.string.pref_export_settings_key))
    val import =
      fragment.findPreference<Preference>(fragment.getString(R.string.pref_import_settings_key))
    if (allRow == null && (export == null || import == null)) {
      return
    }
    // Watches have no file picker.
    if (FormFactorUtils.isAndroidWear()) {
      allRow?.parent?.removePreference(allRow)
      export?.parent?.removePreference(export)
      import?.parent?.removePreference(import)
      return
    }
    val create =
      fragment.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
      ) { uri ->
        uri?.let {
          val context = fragment.requireContext().applicationContext
          write(
            context,
            it,
            { export(context, includeSecrets = false) },
            R.string.settings_export_done,
            R.string.settings_export_failed,
          )
        }
      }
    val createPrivate =
      fragment.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
      ) { uri ->
        uri?.let {
          val context = fragment.requireContext().applicationContext
          write(
            context,
            it,
            { export(context, includeSecrets = true) },
            R.string.settings_export_done,
            R.string.settings_export_failed,
          )
        }
      }
    val open =
      fragment.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { readAndPromptFullRestore(fragment, it) }
      }
    val getContent =
      fragment.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { readAndPromptFullRestore(fragment, it) }
      }
    val promptFullExport: () -> Unit = {
      val uiContext = fragment.requireContext()
      A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
        .setTitle(R.string.backup_include_secrets_title)
        .setMessage(R.string.backup_include_secrets_message)
        .setPositiveButton(R.string.backup_include_secrets_yes) { _, _ ->
          try {
            createPrivate.launch(PRIVATE_FILE_NAME)
          } catch (_: ActivityNotFoundException) {
            exportWithFallback(
              fragment,
              PRIVATE_FILE_NAME,
              { context -> export(context, includeSecrets = true) },
              R.string.settings_export_done,
              R.string.settings_export_failed,
            )
          }
        }
        .setNeutralButton(R.string.backup_include_secrets_no) { _, _ ->
          try {
            create.launch(FILE_NAME)
          } catch (_: ActivityNotFoundException) {
            exportWithFallback(
              fragment,
              FILE_NAME,
              { context -> export(context, includeSecrets = false) },
              R.string.settings_export_done,
              R.string.settings_export_failed,
            )
          }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        .show()
    }
    val launchFullImport: () -> Unit = {
      try {
        open.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
      } catch (_: ActivityNotFoundException) {
        importFullWithFallback(fragment, getContent)
      }
    }
    allRow?.setOnPreferenceClickListener {
      val uiContext = fragment.requireContext()
      A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
        .setTitle(R.string.title_pref_backup_restore_all)
        .setMessage(R.string.backup_restore_all_dialog_message)
        .setPositiveButton(R.string.title_pref_backup_settings) { _, _ -> promptFullExport() }
        .setNeutralButton(R.string.title_pref_restore_settings) { _, _ -> launchFullImport() }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        .show()
      true
    }
    export?.setOnPreferenceClickListener {
      promptFullExport()
      true
    }
    import?.setOnPreferenceClickListener {
      launchFullImport()
      true
    }
  }

  private fun importFullWithFallback(
    fragment: PreferenceFragmentCompat,
    getContentLauncher: ActivityResultLauncher<String>,
  ) {
    try {
      getContentLauncher.launch("*/*")
      return
    } catch (_: ActivityNotFoundException) {
      // No system/third-party file picker; fall back to in-app backup chooser.
    }
    val appContext = fragment.requireContext().applicationContext
    ioExecutor.execute {
      val files = listLocalBackups(appContext)
      mainHandler.post {
        if (!fragment.isAdded) return@post
        val uiContext = fragment.requireContext()
        if (files.isEmpty()) {
          A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
            .setTitle(R.string.backup_fallback_choose_title)
            .setMessage(R.string.backup_fallback_no_files)
            .setPositiveButton(android.R.string.ok, null)
            .create()
            .show()
          return@post
        }
        val labels = files.map { "${it.displayName} (${it.subtitle})" }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(uiContext)
          .setTitle(R.string.backup_fallback_choose_title)
          .setItems(labels) { _, which -> readAndPromptFullRestore(fragment, files[which].uri) }
          .setNegativeButton(android.R.string.cancel, null)
          .create()
          .show()
      }
    }
  }

  private fun readAndPromptFullRestore(fragment: PreferenceFragmentCompat, uri: Uri) {
    val appContext = fragment.requireContext().applicationContext
    ioExecutor.execute {
      val json =
        try {
          val bytes =
            appContext.contentResolver.openInputStream(uri)?.use { input ->
              val buffer = ByteArray(MAX_BYTES + 1)
              var length = 0
              while (length < buffer.size) {
                val count = input.read(buffer, length, buffer.size - length)
                if (count < 0) break
                length += count
              }
              if (length > MAX_BYTES) throw IOException("The file is too large")
              buffer.copyOf(length)
            }
          bytes?.decodeToString()
        } catch (e: Throwable) {
          LogUtils.e(TAG, "Failed to read backup: %s", e)
          null
        }
      mainHandler.post {
        if (json == null) {
          toast(appContext, R.string.settings_import_failed)
          return@post
        }
        val sections = inspectBackupSections(json)
        if (sections.isEmpty()) {
          toast(appContext, R.string.settings_import_failed)
          return@post
        }
        if (!fragment.isAdded) {
          executeSelectedRestore(
            fragment,
            appContext,
            json,
            sections.toSet(),
            includeSecrets = false,
            mergeListItems = false,
          )
          return@post
        }
        if (sections.size > 1) {
          val uiContext = fragment.requireContext()
          val labels = sections.map { uiContext.getString(it.titleRes) }.toTypedArray()
          val checked = BooleanArray(sections.size) { true }
          androidx.appcompat.app.AlertDialog.Builder(uiContext)
            .setTitle(R.string.backup_select_sections_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
              checked[which] = isChecked
            }
            .setPositiveButton(R.string.backup_select_sections_confirm) { _, _ ->
              val chosen = sections.filterIndexed { index, _ -> checked[index] }.toSet()
              if (chosen.isEmpty()) {
                toast(appContext, R.string.backup_select_sections_empty)
              } else {
                promptMergeAndSecretsThenRestore(fragment, json, chosen)
              }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .show()
        } else {
          promptMergeAndSecretsThenRestore(fragment, json, sections.toSet())
        }
      }
    }
  }

  private fun promptMergeAndSecretsThenRestore(
    fragment: PreferenceFragmentCompat,
    json: String,
    selected: Set<BackupItem>,
  ) {
    val appContext = fragment.requireContext().applicationContext
    val hasMergeableList = selected.any { it.supportsMerge }
    if (hasMergeableList && fragment.isAdded) {
      val uiContext = fragment.requireContext()
      A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
        .setTitle(R.string.backup_merge_mode_title)
        .setMessage(R.string.backup_merge_mode_message)
        .setPositiveButton(R.string.backup_merge_mode_merge) { _, _ ->
          promptSecretsThenRestore(fragment, json, selected, mergeListItems = true)
        }
        .setNeutralButton(R.string.backup_merge_mode_replace) { _, _ ->
          promptSecretsThenRestore(fragment, json, selected, mergeListItems = false)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        .show()
    } else {
      promptSecretsThenRestore(fragment, json, selected, mergeListItems = false)
    }
  }

  private fun promptSecretsThenRestore(
    fragment: PreferenceFragmentCompat,
    json: String,
    selected: Set<BackupItem>,
    mergeListItems: Boolean,
  ) {
    val appContext = fragment.requireContext().applicationContext
    val shouldAskSecrets =
      (BackupItem.SETTINGS in selected || BackupItem.API_KEYS in selected) && containsSecrets(json)
    if (shouldAskSecrets && fragment.isAdded) {
      val uiContext = fragment.requireContext()
      A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
        .setTitle(R.string.backup_restore_secrets_title)
        .setMessage(R.string.backup_restore_secrets_message)
        .setPositiveButton(R.string.backup_restore_secrets_yes) { _, _ ->
          executeSelectedRestore(
            fragment,
            appContext,
            json,
            selected,
            includeSecrets = true,
            mergeListItems = mergeListItems,
          )
        }
        .setNeutralButton(R.string.backup_restore_secrets_no) { _, _ ->
          executeSelectedRestore(
            fragment,
            appContext,
            json,
            selected,
            includeSecrets = false,
            mergeListItems = mergeListItems,
          )
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        .show()
    } else {
      executeSelectedRestore(
        fragment,
        appContext,
        json,
        selected,
        includeSecrets = false,
        mergeListItems = mergeListItems,
      )
    }
  }

  private fun executeSelectedRestore(
    fragment: PreferenceFragmentCompat,
    appContext: Context,
    json: String,
    selected: Set<BackupItem>,
    includeSecrets: Boolean,
    mergeListItems: Boolean,
  ) {
    ioExecutor.execute {
      val imported =
        try {
          importSelected(
            appContext,
            json,
            selected,
            includeSecrets = includeSecrets,
            mergeListItems = mergeListItems,
          )
        } catch (e: Throwable) {
          LogUtils.e(TAG, "Failed to restore selected backup sections: %s", e)
          false
        }
      val missingPlugins =
        if (imported && BackupItem.INSTALLED_PLUGINS in selected) {
          findMissingPluginsInBackup(appContext, json)
        } else {
          emptyList()
        }
      mainHandler.post {
        toast(
          appContext,
          if (imported) R.string.settings_import_done else R.string.settings_import_failed,
        )
        if (missingPlugins.isNotEmpty() && fragment.isAdded) {
          promptReinstallMissingPlugins(fragment, missingPlugins, json)
        }
      }
    }
  }

  internal fun promptReinstallMissingPlugins(
    fragment: PreferenceFragmentCompat,
    missingPlugins: List<Pair<String, String>>,
    backupJson: String?,
  ) {
    if (!fragment.isAdded || missingPlugins.isEmpty()) return
    val uiContext = fragment.requireContext()
    val appContext = uiContext.applicationContext
    val displayList = missingPlugins.joinToString("\n") { "• ${it.second}" }
    val message =
      uiContext.getString(
        R.string.backup_reinstall_plugins_message,
        missingPlugins.size,
        displayList,
      )
    A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
      .setTitle(R.string.backup_reinstall_plugins_title)
      .setMessage(message)
      .setPositiveButton(R.string.backup_reinstall_plugins_yes) { _, _ ->
        toast(
          appContext,
          R.string.backup_reinstall_plugins_started,
          missingPlugins.size.toString(),
        )
        ioExecutor.execute {
          val (installedCount, totalCount) =
            reinstallMissingPlugins(appContext, missingPlugins.map { it.first }, backupJson)
          mainHandler.post {
            Toast.makeText(
                appContext,
                appContext.getString(
                  R.string.backup_reinstall_plugins_done,
                  installedCount,
                  totalCount,
                ),
                Toast.LENGTH_LONG,
              )
              .show()
          }
        }
      }
      .setNegativeButton(R.string.backup_reinstall_plugins_no, null)
      .create()
      .show()
  }

  /**
   * Files can be on a cloud provider, which downloads or uploads before the stream returns, and the
   * settings screen shares its main thread with the screen reader.
   */
  private val executor =
    ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>())

  private fun inBackground(context: Context, @StringRes failed: Int, work: () -> Unit) {
    executor.execute {
      try {
        work()
      } catch (e: Throwable) {
        toast(context, failed)
      }
    }
  }

  internal fun write(
    context: Context,
    uri: Uri,
    json: () -> String,
    @StringRes done: Int,
    @StringRes failed: Int,
    itemName: String? = null,
  ) {
    val appContext = context.applicationContext
    ioExecutor.execute {
      val written =
        try {
          val bytes = json().toByteArray()
          // A file past the import limit would import as "too large", so refuse to
          // write one rather than hand over a backup that cannot be used.
          if (bytes.size > MAX_BYTES) {
            LogUtils.e(TAG, "Backup size %d exceeds MAX_BYTES %d", bytes.size, MAX_BYTES)
            false
          } else {
            val stream =
              try {
                appContext.contentResolver.openOutputStream(uri, "wt")
              } catch (_: IllegalArgumentException) {
                appContext.contentResolver.openOutputStream(uri)
              } catch (_: UnsupportedOperationException) {
                appContext.contentResolver.openOutputStream(uri)
              }
            stream?.use { it.write(bytes) } != null
          }
        } catch (e: Throwable) {
          LogUtils.e(TAG, "Failed to write backup: %s", e)
          false
        }
      mainHandler.post {
        toast(appContext, if (written) done else failed, itemName)
      }
    }
  }

  internal fun read(
    context: Context,
    uri: Uri,
    restore: (Context, String) -> Boolean,
    @StringRes done: Int,
    @StringRes failed: Int,
    itemName: String? = null,
  ) {
    val appContext = context.applicationContext
    ioExecutor.execute {
      val imported =
        try {
          val bytes =
            appContext.contentResolver.openInputStream(uri)?.use { input ->
              val buffer = ByteArray(MAX_BYTES + 1)
              var length = 0
              while (length < buffer.size) {
                val count = input.read(buffer, length, buffer.size - length)
                if (count < 0) break
                length += count
              }
              if (length > MAX_BYTES) throw IOException("The file is too large")
              buffer.copyOf(length)
            }
          bytes != null && restore(appContext, bytes.decodeToString())
        } catch (e: Throwable) {
          LogUtils.e(TAG, "Failed to read backup: %s", e)
          false
        }
      mainHandler.post {
        toast(appContext, if (imported) done else failed, itemName)
      }
    }
  }

  internal data class LocalBackupFile(
    val displayName: String,
    val subtitle: String,
    val uri: Uri,
  )

  private data class FallbackWriteResult(
    val location: String,
    val shareUri: Uri?,
  )

  internal fun exportWithFallback(
    fragment: PreferenceFragmentCompat,
    fileName: String,
    json: (Context) -> String,
    @StringRes done: Int,
    @StringRes failed: Int,
    itemName: String? = null,
  ) {
    val appContext = fragment.requireContext().applicationContext
    ioExecutor.execute {
      val result =
        try {
          val bytes = json(appContext).toByteArray()
          if (bytes.size > MAX_BYTES) {
            LogUtils.e(TAG, "Backup size %d exceeds MAX_BYTES %d", bytes.size, MAX_BYTES)
            null
          } else {
            writeFallbackBackup(appContext, fileName, bytes)
          }
        } catch (e: Throwable) {
          LogUtils.e(TAG, "Failed fallback backup write: %s", e)
          null
        }
      mainHandler.post {
        if (result == null) {
          toast(appContext, failed, itemName)
          return@post
        }
        if (!fragment.isAdded) {
          toast(appContext, done, itemName)
          return@post
        }
        val uiContext = fragment.requireContext()
        val builder =
          A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
            .setTitle(R.string.backup_fallback_saved_title)
            .setMessage(uiContext.getString(R.string.backup_fallback_saved_message, result.location))
            .setPositiveButton(android.R.string.ok, null)
        result.shareUri?.let { shareUri ->
          builder.setNeutralButton(R.string.backup_fallback_share) { _, _ ->
            try {
              val shareIntent =
                Intent(Intent.ACTION_SEND)
                  .setType("application/json")
                  .putExtra(Intent.EXTRA_STREAM, shareUri)
                  .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
              fragment.startActivity(Intent.createChooser(shareIntent, fileName))
            } catch (_: ActivityNotFoundException) {
              toast(appContext, failed, itemName)
            }
          }
        }
        builder.create().show()
      }
    }
  }

  internal fun importWithFallback(
    fragment: PreferenceFragmentCompat,
    getContentLauncher: ActivityResultLauncher<String>,
    restore: (Context, String) -> Boolean,
    @StringRes done: Int,
    @StringRes failed: Int,
    itemName: String? = null,
  ) {
    try {
      getContentLauncher.launch("*/*")
      return
    } catch (_: ActivityNotFoundException) {
      // No system/third-party file picker; fall back to in-app backup chooser.
    }
    val appContext = fragment.requireContext().applicationContext
    ioExecutor.execute {
      val files = listLocalBackups(appContext)
      mainHandler.post {
        if (!fragment.isAdded) return@post
        val uiContext = fragment.requireContext()
        if (files.isEmpty()) {
          A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
            .setTitle(R.string.backup_fallback_choose_title)
            .setMessage(R.string.backup_fallback_no_files)
            .setPositiveButton(android.R.string.ok, null)
            .create()
            .show()
          return@post
        }
        val labels = files.map { "${it.displayName} (${it.subtitle})" }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(uiContext)
          .setTitle(R.string.backup_fallback_choose_title)
          .setItems(labels) { _, which ->
            read(appContext, files[which].uri, restore, done, failed, itemName)
          }
          .setNegativeButton(android.R.string.cancel, null)
          .create()
          .show()
      }
    }
  }

  private fun writeFallbackBackup(
    context: Context,
    fileName: String,
    bytes: ByteArray,
  ): FallbackWriteResult? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      try {
        val values =
          ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(
              MediaStore.MediaColumns.RELATIVE_PATH,
              "${Environment.DIRECTORY_DOWNLOADS}/Meridian",
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
          }
        val uri =
          context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
          context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
          values.clear()
          values.put(MediaStore.MediaColumns.IS_PENDING, 0)
          context.contentResolver.update(uri, values, null, null)
          return FallbackWriteResult("Download/Meridian/$fileName", uri)
        }
      } catch (e: Throwable) {
        LogUtils.w(TAG, "MediaStore backup write failed, falling back to app dir: %s", e)
      }
    }
    val candidateDirs =
      listOfNotNull(
        File(
          Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
          "Meridian",
        ),
        context.getExternalFilesDir(null)?.let { File(it, "backups") },
        File(context.filesDir, "backups"),
      )
    for (dir in candidateDirs) {
      try {
        if (!dir.exists() && !dir.mkdirs()) continue
        val outFile = File(dir, fileName)
        outFile.writeBytes(bytes)
        val shareUri =
          try {
            FileProvider.getUriForFile(
              context,
              "${context.packageName}.providers.FileProvider",
              outFile,
            )
          } catch (_: Throwable) {
            Uri.fromFile(outFile)
          }
        return FallbackWriteResult(outFile.absolutePath, shareUri)
      } catch (e: Throwable) {
        LogUtils.w(TAG, "File backup write failed in %s: %s", dir.absolutePath, e)
      }
    }
    return null
  }

  @VisibleForTesting
  internal fun listLocalBackups(context: Context): List<LocalBackupFile> {
    val results = ArrayList<LocalBackupFile>()
    val seen = HashSet<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      try {
        val projection =
          arrayOf(
            MediaStore.Downloads._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
          )
        context.contentResolver.query(
          MediaStore.Downloads.EXTERNAL_CONTENT_URI,
          projection,
          "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
          arrayOf("%.json"),
          "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
        )?.use { cursor ->
          val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
          val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
          val pathCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
          while (cursor.moveToNext() && results.size < 30) {
            val id = cursor.getLong(idCol)
            val name = cursor.getString(nameCol) ?: continue
            val relPath = (cursor.getString(pathCol) ?: "Download/").trimEnd('/')
            val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
            if (seen.add("$relPath/$name")) {
              results.add(LocalBackupFile(name, relPath, uri))
            }
          }
        }
      } catch (e: Throwable) {
        LogUtils.w(TAG, "MediaStore backup query failed: %s", e)
      }
    }
    val dirs =
      listOfNotNull(
        File(
          Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
          "Meridian",
        ) to "Download/Meridian",
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) to "Download",
        context.getExternalFilesDir(null)?.let { File(it, "backups") } to "App/backups",
        File(context.filesDir, "backups") to "Internal/backups",
      )
    for ((dir, label) in dirs) {
      if (dir == null || !dir.isDirectory) continue
      val files =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json", ignoreCase = true) }
          ?.sortedByDescending { it.lastModified() }
          ?: continue
      for (file in files) {
        if (results.size >= 40) break
        if (seen.add("$label/${file.name}")) {
          results.add(LocalBackupFile(file.name, label, Uri.fromFile(file)))
        }
      }
    }
    return results
  }

  /** Writes one backup item to the file the user picked, for [BackupItems]. */
  internal fun writeItem(context: Context, uri: Uri, item: BackupItem) {
    val appContext = context.applicationContext
    write(
      appContext,
      uri,
      { exportItem(appContext, item) },
      R.string.backup_item_export_done,
      R.string.backup_item_export_failed,
      appContext.getString(item.titleRes),
    )
  }

  /** Reads one backup item from the file the user picked, for [BackupItems]. */
  internal fun readItem(
    fragment: PreferenceFragmentCompat,
    uri: Uri,
    item: BackupItem,
    merge: Boolean = false,
  ) {
    val appContext = fragment.requireContext().applicationContext
    if (item != BackupItem.INSTALLED_PLUGINS) {
      read(
        appContext,
        uri,
        { readContext, json -> importItem(readContext, json, item, merge = merge) },
        R.string.backup_item_import_done,
        R.string.backup_item_import_failed,
        appContext.getString(item.titleRes),
      )
      return
    }
    ioExecutor.execute {
      val json =
        try {
          val bytes =
            appContext.contentResolver.openInputStream(uri)?.use { input ->
              val buffer = ByteArray(MAX_BYTES + 1)
              var length = 0
              while (length < buffer.size) {
                val count = input.read(buffer, length, buffer.size - length)
                if (count < 0) break
                length += count
              }
              if (length > MAX_BYTES) throw IOException("The file is too large")
              buffer.copyOf(length)
            }
          bytes?.decodeToString()
        } catch (e: Throwable) {
          LogUtils.e(TAG, "Failed to read backup: %s", e)
          null
        }
      val valid = json != null && importItem(appContext, json, item, merge = merge)
      val missing = if (valid && json != null) findMissingPluginsInBackup(appContext, json) else emptyList()
      mainHandler.post {
        if (!valid) {
          toast(
            appContext,
            R.string.backup_item_import_failed,
            appContext.getString(item.titleRes),
          )
        } else if (missing.isEmpty()) {
          toast(appContext, R.string.backup_reinstall_plugins_all_installed)
        } else if (fragment.isAdded) {
          promptReinstallMissingPlugins(fragment, missing, json)
        }
      }
    }
  }

  /** Returns every exported setting as JSON, optionally including secret API keys. */
  @JvmOverloads
  fun export(context: Context, includeSecrets: Boolean = false): String {
    val root =
      JSONObject()
        .put("format", FORMAT)
        .put("version", VERSION)
        .put("files", exportFiles(context, includeSecrets = includeSecrets))
    if (includeSecrets) {
      root.put(INCLUDES_SECRETS_KEY, true)
    }
    for (item in BackupItem.entries) {
      if (!item.isPrefSubset && item != BackupItem.SETTINGS) putSection(root, context, item)
    }
    if (PluginManager.isInstalled(context, "meridian_sms")) {
      backupSmsMessagesJson(context)?.let { root.put(SMS_MESSAGES_KEY, it) }
    }
    if (PluginManager.isInstalled(context, "meridian_phone")) {
      backupCallLogsJson(context)?.let { root.put(PHONE_CALL_LOGS_KEY, it) }
      backupContactsJson(context)?.let { root.put(PHONE_CONTACTS_KEY, it) }
    }
    return root.toString(2)
  }

  /**
   * Returns only [item] as JSON, in the same format as [export]: the settings file's
   * format and version, the preference files for [BackupItem.SETTINGS] or a filtered
   * subset of preference keys for preference-subset items, or an empty "files" object
   * with only that item's own section.
   */
  fun exportItem(context: Context, item: BackupItem): String {
    val root = JSONObject().put("format", FORMAT).put("version", VERSION)
    when {
      item == BackupItem.SETTINGS -> {
        root.put("files", exportFiles(context, includeSecrets = false))
      }
      item.isPrefSubset -> {
        root.put(
          "files",
          exportFiles(
            context,
            includeSecrets = item.containsSecrets,
            keyFilter = { file, key -> matchesPrefSubset(item, file, key) },
          ),
        )
        if (item.containsSecrets) {
          root.put(INCLUDES_SECRETS_KEY, true)
        }
        if (item == BackupItem.PLUGIN_SMS) {
          backupSmsMessagesJson(context)?.let { root.put(SMS_MESSAGES_KEY, it) }
        } else if (item == BackupItem.PLUGIN_PHONE) {
          backupCallLogsJson(context)?.let { root.put(PHONE_CALL_LOGS_KEY, it) }
          backupContactsJson(context)?.let { root.put(PHONE_CONTACTS_KEY, it) }
        }
      }
      else -> {
        root.put("files", JSONObject())
        putSection(root, context, item)
      }
    }
    return root.toString(2)
  }

  /** Whether [json] contains secret API keys (marked via includesSecrets or matching secret key names). */
  fun containsSecrets(json: String): Boolean {
    val root =
      try {
        JSONObject(json)
      } catch (_: JSONException) {
        return false
      }
    if (root.optBoolean(INCLUDES_SECRETS_KEY, false)) return true
    val files = root.optJSONObject("files") ?: return false
    for (storage in files.keys()) {
      val storageFiles = files.optJSONObject(storage) ?: continue
      for (file in storageFiles.keys()) {
        val values = storageFiles.optJSONObject(file) ?: continue
        for (key in values.keys()) {
          if (isSecretKey(key)) return true
        }
      }
    }
    return false
  }

  /** Returns the top-level restorable sections present in [json], or empty if invalid. */
  fun inspectBackupSections(json: String): List<BackupItem> {
    val root =
      try {
        JSONObject(json)
      } catch (_: JSONException) {
        return emptyList()
      }
    if (isBacktalkFile(root)) {
      return if (root.optInt("format") == BACKTALK_FORMAT) listOf(BackupItem.SETTINGS) else emptyList()
    }
    val format = root.optString("format")
    if ((format != FORMAT && format != LEGACY_FORMAT) || root.optInt("version") > VERSION) {
      return emptyList()
    }
    val present = ArrayList<BackupItem>()
    val files = root.optJSONObject("files")
    if (files != null && hasAnyPrefEntries(files)) {
      present += BackupItem.SETTINGS
    }
    for (item in BackupItem.entries) {
      val sectionKey = sectionKeyFor(item) ?: continue
      if (root.has(sectionKey) && !root.isNull(sectionKey) && root.optJSONArray(sectionKey) != null) {
        present += item
      }
    }
    if (root.optJSONArray(SMS_MESSAGES_KEY) != null) {
      present += BackupItem.PLUGIN_SMS
    }
    if (root.optJSONArray(PHONE_CALL_LOGS_KEY) != null || root.optJSONArray(PHONE_CONTACTS_KEY) != null) {
      present += BackupItem.PLUGIN_PHONE
    }
    return present
  }

  private fun hasAnyPrefEntries(files: JSONObject): Boolean {
    for (storage in files.keys()) {
      val storageFiles = files.optJSONObject(storage) ?: continue
      for (file in storageFiles.keys()) {
        val values = storageFiles.optJSONObject(file) ?: continue
        if (values.length() > 0) return true
      }
    }
    return false
  }

  /** Every preference file as the backup carries it, in device and credential storage. */
  private fun exportFiles(
    context: Context,
    includeSecrets: Boolean = false,
    keyFilter: ((String, String) -> Boolean)? = null,
  ): JSONObject {
    val base = SettingsProfiles.baseValues(context)
    val files = JSONObject()
    for ((storage, storageContext) in storages(context)) {
      val storageFiles = JSONObject()
      for (name in prefsNames(context, storageContext)) {
        val prefs = storageContext.getSharedPreferences(name, Context.MODE_PRIVATE)
        val exported = exportedName(context, name)
        val replaced = if (storage == DEVICE) base else emptyMap()
        val values = JSONObject()
        val all = prefs.all
        for ((key, value) in all) {
          if (isLeftOut(context, name, key, forProfile = false, includeSecrets = includeSecrets)) continue
          if (keyFilter != null && !keyFilter(exported, key)) continue
          val profileKey = profileKey(exported, key)
          val kept = if (profileKey in replaced) replaced[profileKey] else value
          encode(kept)?.let { values.put(key, it) }
        }
        for ((profileKey, value) in replaced) {
          val (file, key) = splitProfileKey(profileKey) ?: continue
          if (file != exported || key in all) continue
          if (isLeftOut(context, name, key, forProfile = false, includeSecrets = includeSecrets)) continue
          if (keyFilter != null && !keyFilter(exported, key)) continue
          encode(value)?.let { values.put(key, it) }
        }
        if (keyFilter == null || values.length() > 0) {
          storageFiles.put(exported, values)
        }
      }
      if (keyFilter == null || storageFiles.length() > 0) {
        files.put(storage, storageFiles)
      }
    }
    return files
  }

  /** Matches preference keys belonging to a preference-subset [BackupItem]. */
  @VisibleForTesting
  internal fun matchesPrefSubset(item: BackupItem, exportedFile: String, key: String): Boolean =
    when (item) {
      BackupItem.API_KEYS -> isSecretKey(key)
      BackupItem.GESTURES ->
        key.startsWith("pref_shortcut_") ||
          key.startsWith("pref_extended_") ||
          key.startsWith("pref_edge_") ||
          key.startsWith("pref_back_tap_") ||
          (key.startsWith("pref_gesture_") &&
            key != "pref_gesture_profiles" &&
            key != "pref_gesture_profile") ||
          key.startsWith("pref_app_gestures") ||
          key.startsWith("pref_smart_context_") ||
          key.startsWith("pref_two_finger_rotation") ||
          key.startsWith("pref_reverse_swipe_gestures") ||
          key == "pref_multiple_gesture_set_key"
      BackupItem.GESTURE_PROFILES ->
        key == "pref_gesture_profiles" ||
          key == "pref_gesture_profile" ||
          key.startsWith("gesture_profile_row:")
      BackupItem.VOICE_PROFILES ->
        key.startsWith("pref_voice_profile") ||
          key.startsWith("pref_translation_bilingual_") ||
          key == "pref_notification_voice_profile" ||
          key == "pref_call_voice_profile" ||
          key == "pref_timer_voice_profile" ||
          key == "pref_countdown_alarm_voice_profile"
      BackupItem.SPEECH_DICTIONARY -> key == "pref_speech_dictionary"
      BackupItem.KEYBOARD_SHORTCUTS ->
        key.startsWith("new_key_combo_model|") ||
          key.startsWith("default_key_combo_model|") ||
          key.startsWith("pref_key_combo_") ||
          key.startsWith("pref_custom_keymap_") ||
          key.startsWith("pref_keymap") ||
          key.startsWith("pref_select_keymap")
      BackupItem.NOTIFICATION_RULES ->
        key.startsWith("pref_notification_") && key != "pref_notification_voice_profile"
      BackupItem.VOICE_COMMANDS -> key.startsWith("pref_voice_command_")
      BackupItem.CUSTOM_MENUS ->
        key == "pref_custom_menus" ||
          key == "pref_sandfly_menu_order" ||
          key == "pref_reading_controls_order" ||
          key == "pref_quick_settings_key" ||
          key.startsWith("pref_show_context_menu_") ||
          key.startsWith("pref_show_navigation_menu_") ||
          key.startsWith("pref_selector_") ||
          key.startsWith("pref_custom_menu")
      BackupItem.DIRECT_TOUCH ->
        key.startsWith("pref_direct_touch_") || key == "pref_speak_nav_bar_buttons"
      BackupItem.BRAILLE_KEYBOARD ->
        exportedFile == "braille_keyboard" ||
          exportedFile == BRAILLE_PREFS ||
          exportedFile == "BrailleGrade2Custom" ||
          exportedFile == "BrailleGrade2RowEdits" ||
          exportedFile == "BrailleMusicTable" ||
          exportedFile == "braille_speed_test" ||
          key.startsWith("pref_brailleime_")
      BackupItem.VIETNAMESE_KEYBOARD -> key.startsWith("pref_vietnamese_keyboard_")
      BackupItem.PLUGIN_LAUNCHER ->
        exportedFile == "meridian_launcher" ||
          exportedFile == LauncherRuntimeBridge.SETTINGS ||
          exportedFile == "meridian_launcher_badge_seen_v1"
      BackupItem.PLUGIN_VNSPEAK -> exportedFile == "vnspeak_voice"
      BackupItem.PLUGIN_RADIO -> exportedFile == "RadioAppPrefs"
      BackupItem.PLUGIN_MUSIC ->
        exportedFile == "meridian_music" ||
          exportedFile == "music_room_speaker_layout_v1" ||
          exportedFile == "soundstage_3d_prefs" ||
          exportedFile == "spatial_music_transport"
      BackupItem.PLUGIN_PHONE ->
        exportedFile in setOf(
          "phone",
          "blocked",
          "call_timer",
          "caller_notes",
          "contact_alerts",
          "fake_calls",
          "speed_dial",
          "settings",
        )
      BackupItem.PLUGIN_RECORDER ->
        exportedFile == "recorder" || exportedFile == "edit_numbers"
      BackupItem.PLUGIN_DOCBAO ->
        exportedFile == "docbao" ||
          exportedFile.startsWith("docbao_") ||
          exportedFile == "reader" ||
          exportedFile == "hot_alarm"
      BackupItem.PLUGIN_LYRICS -> exportedFile == "meridian_lyrics_review"
      BackupItem.PLUGIN_STUDIO -> exportedFile == "studio"
      BackupItem.PLUGIN_CALCULATOR -> exportedFile == "calculator"
      BackupItem.PLUGIN_SMS -> exportedFile == "tin_nhan"
      BackupItem.PLUGIN_FILE_MANAGER -> exportedFile == "file_manager"
      else -> false
    }

  private fun sectionKeyFor(item: BackupItem): String? =
    when (item) {
      BackupItem.EDITOR_DOCUMENTS -> DOCUMENTS_KEY
      BackupItem.CUSTOM_LABELS -> LABELS_KEY
      BackupItem.CLIPBOARD_HISTORY -> CLIPBOARD_HISTORY_KEY
      BackupItem.FAVORITE_TEXTS -> FAVORITES_KEY
      BackupItem.TIMER_SOUNDS -> TIMER_SOUNDS_KEY
      BackupItem.KEY_SOUNDS -> KEY_SOUNDS_KEY
      BackupItem.SOUND_THEMES -> SOUND_THEMES_KEY
      BackupItem.SCRIPTS -> SCRIPTS_KEY
      BackupItem.SETTINGS_PROFILES -> SETTINGS_PROFILES_KEY
      BackupItem.INSTALLED_PLUGINS -> INSTALLED_PLUGINS_KEY
      else -> null
    }

  /** Adds [item]'s own section to [root], or nothing when the item cannot be read. */
  private fun putSection(root: JSONObject, context: Context, item: BackupItem) {
    when (item) {
      BackupItem.EDITOR_DOCUMENTS ->
        EditorDocuments.backupJson(context)?.let { root.put(DOCUMENTS_KEY, JSONArray(it)) }
      BackupItem.CUSTOM_LABELS ->
        CustomLabelsBackup.backupJson(context)?.let { root.put(LABELS_KEY, JSONArray(it)) }
      BackupItem.CLIPBOARD_HISTORY ->
        ClipboardHistory.backupJson(context)?.let { root.put(CLIPBOARD_HISTORY_KEY, JSONArray(it)) }
      BackupItem.FAVORITE_TEXTS ->
        FavoriteTexts.backupJson(context)?.let { root.put(FAVORITES_KEY, JSONArray(it)) }
      BackupItem.TIMER_SOUNDS ->
        root.put(TIMER_SOUNDS_KEY, JSONArray(TimerSounds.backupJson(context)))
      BackupItem.KEY_SOUNDS ->
        root.put(KEY_SOUNDS_KEY, JSONArray(KeyboardSoundFiles.backupJson(context)))
      BackupItem.SOUND_THEMES ->
        root.put(SOUND_THEMES_KEY, JSONArray(SoundThemes.backupJson(context)))
      BackupItem.SCRIPTS -> root.put(SCRIPTS_KEY, JSONArray(backupScriptsJson(context)))
      BackupItem.SETTINGS_PROFILES ->
        root.put(SETTINGS_PROFILES_KEY, JSONArray(SettingsProfiles.backupJson(context)))
      BackupItem.INSTALLED_PLUGINS ->
        root.put(INSTALLED_PLUGINS_KEY, JSONArray(backupInstalledPluginsJson(context)))
      else -> return
    }
  }

  /** Returns installed plugin IDs and display names as a JSON array for backup. */
  fun backupInstalledPluginsJson(context: Context): String {
    PluginManager.init(context)
    val manifestsById =
      try {
        PluginManager.listInstalledPlugins(context).associateBy { it.id }
      } catch (_: Throwable) {
        emptyMap()
      }
    val ids =
      try {
        PluginManager.installedPluginIds(context).sorted()
      } catch (_: Throwable) {
        emptyList()
      }
    val seen = HashSet<String>()
    val array = JSONArray()
    for (module in KeyboardModule.values()) {
      if (module.isInstalled(context) && seen.add(module.splitName)) {
        val name =
          try {
            context.getString(module.titleRes)
          } catch (_: Throwable) {
            module.splitName
          }
        array.put(JSONObject().put("id", module.splitName).put("name", name))
      }
    }
    for (id in ids) {
      if (!seen.add(id)) continue
      val name = manifestsById[id]?.name?.takeIf { it.isNotBlank() } ?: id
      array.put(JSONObject().put("id", id).put("name", name))
    }
    return array.toString()
  }

  /**
   * Returns `(pluginId, displayName)` pairs for plugins listed in [json]'s `installedPlugins`
   * section that are not yet installed on this device.
   */
  fun findMissingPluginsInBackup(context: Context, json: String): List<Pair<String, String>> {
    val root =
      try {
        JSONObject(json)
      } catch (_: JSONException) {
        return emptyList()
      }
    val array = root.optJSONArray(INSTALLED_PLUGINS_KEY) ?: return emptyList()
    PluginManager.init(context)
    val missing = ArrayList<Pair<String, String>>()
    val seen = HashSet<String>()
    for (i in 0 until array.length()) {
      val entry = array.opt(i) ?: continue
      val (id, name) =
        when (entry) {
          is JSONObject -> {
            val pid = entry.optString("id", "").trim()
            val pname = entry.optString("name", "").trim().ifEmpty { pid }
            pid to pname
          }
          is String -> {
            val pid = entry.trim()
            pid to pid
          }
          else -> continue
        }
      if (id.isEmpty() || !seen.add(id)) continue
      val kbModule = KeyboardModule.values().firstOrNull { it.splitName == id }
      val installed = kbModule?.isInstalled(context) ?: PluginManager.isInstalled(context, id)
      if (!installed) {
        missing += id to name
      }
    }
    return missing
  }

  /**
   * Downloads and installs missing plugins from the Meridian plugin store and re-applies any
   * preference files from [backupJson] that belong to newly installed plugins.
   */
  private fun reinstallMissingPlugins(
    context: Context,
    pluginIds: List<String>,
    backupJson: String?,
  ): Pair<Int, Int> {
    if (pluginIds.isEmpty()) return 0 to 0
    val catalog =
      try {
        KeyboardCatalog(context).fetchAll()
      } catch (e: Throwable) {
        LogUtils.e(TAG, "Failed to fetch plugin catalog for backup restore: %s", e)
        return 0 to pluginIds.size
      }
    var installed = 0
    for (id in pluginIds) {
      val release = catalog[id] ?: continue
      try {
        KeyboardStore.installPluginBlocking(context, release)
        installed++
      } catch (e: Throwable) {
        LogUtils.e(TAG, "Failed to reinstall plugin %s from backup: %s", id, e)
      }
    }
    if (installed > 0 && backupJson != null) {
      // Re-apply only preference files for newly installed plugins without re-running list/data sections.
      try {
        val root = JSONObject(backupJson)
        val files = root.optJSONObject("files")
        if (files != null && files.length() > 0) {
          val prefsOnly =
            JSONObject()
              .put("format", FORMAT)
              .put("version", VERSION)
              .put("files", files)
              .toString()
          importSettings(
            context,
            prefsOnly,
            replaceMissing = false,
            includeSecrets = false,
            mergeListItems = false,
          )
        }
      } catch (e: Throwable) {
        LogUtils.w(TAG, "Failed to re-apply plugin settings after reinstall: %s", e)
      }
    }
    return installed to pluginIds.size
  }

  /** The key of a setting in a settings profile: the exported name of its file, "/" and its key. */
  @JvmStatic fun profileKey(file: String, key: String): String = "$file/$key"

  /** The file and key of [profileKey], or null when it isn't one. */
  @JvmStatic
  fun splitProfileKey(profileKey: String): Pair<String, String>? {
    val slash = profileKey.indexOf('/')
    if (slash <= 0 || slash == profileKey.length - 1) return null
    return profileKey.substring(0, slash) to profileKey.substring(slash + 1)
  }

  /** The preference key of [profileKey]. */
  @JvmStatic fun keyOf(profileKey: String): String = splitProfileKey(profileKey)?.second ?: profileKey

  /**
   * Every setting that a settings profile can hold, by [profileKey]: those of the main, braille
   * keyboard and braille display preference files in device-protected storage, without API keys,
   * the updater's state and the keys of [isKeptOutOfProfiles].
   */
  fun profileValues(context: Context): Map<String, Any> {
    val storage = context.createDeviceProtectedStorageContext()
    val values = mutableMapOf<String, Any>()
    for (name in prefsNames(context, storage)) {
      if (!isProfileFile(context, name)) continue
      val exported = exportedName(context, name)
      for ((key, value) in storage.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
        if (value == null || isLeftOut(context, name, key, forProfile = true)) continue
        values[profileKey(exported, key)] = value
      }
    }
    return values
  }

  /** The preference file of [profileKey], or null when a profile can't hold the setting. */
  private fun profilePrefs(context: Context, profileKey: String): Pair<SharedPreferences, String>? {
    val (file, key) = splitProfileKey(profileKey) ?: return null
    val name = importedName(context, file) ?: return null
    if (!isProfileFile(context, name) || isLeftOut(context, name, key, forProfile = true)) return null
    val storage = context.createDeviceProtectedStorageContext()
    return storage.getSharedPreferences(name, Context.MODE_PRIVATE) to key
  }

  /** Whether a settings profile can hold [profileKey]. */
  fun isProfileKey(context: Context, profileKey: String): Boolean = profilePrefs(context, profileKey) != null

  /** The value of [profileKey], or null when it isn't set or a profile can't hold it. */
  fun readProfileValue(context: Context, profileKey: String): Any? {
    val (prefs, key) = profilePrefs(context, profileKey) ?: return null
    return prefs.all[key]
  }

  /**
   * Whether [value] can be set as [profileKey]: a profile can hold the setting, and the value is of
   * the type Meridian reads it as. Null, for a setting that isn't set, always can.
   */
  fun canSetProfileValue(context: Context, profileKey: String, value: Any?): Boolean {
    val (prefs, key) = profilePrefs(context, profileKey) ?: return false
    return value == null || fits(context, prefs, key, value)
  }

  /** Sets each of [values] by [profileKey], and removes those that are null. */
  fun writeProfileValues(context: Context, values: Map<String, Any?>) {
    val edits = mutableMapOf<SharedPreferences, SharedPreferences.Editor>()
    for ((profileKey, value) in values) {
      val (prefs, key) = profilePrefs(context, profileKey) ?: continue
      val editor = edits.getOrPut(prefs) { prefs.edit() }
      @Suppress("UNCHECKED_CAST")
      when (value) {
        null -> editor.remove(key)
        is Boolean -> editor.putBoolean(key, value)
        is Int -> editor.putInt(key, value)
        is Long -> editor.putLong(key, value)
        is Float -> editor.putFloat(key, value)
        is String -> editor.putString(key, value)
        is Set<*> -> editor.putStringSet(key, value as Set<String>)
      }
    }
    for (editor in edits.values) editor.commit()
  }

  /** The installed scripts as the settings backup carries them: each script's files. */
  private fun backupScriptsJson(context: Context): String {
    val scriptsDir = File(context.filesDir, MigrationFiles.SCRIPTS_DIR)
    val scripts = JSONArray()
    for (dir in scriptsDir
      .listFiles()
      .orEmpty()
      .filter { it.isDirectory && MigrationFiles.isSafeScriptId(it.name) }
      .sortedBy { it.name }) {
      FileTreeBackup.toJson(dir, SCRIPTS_MAX_BYTES, SCRIPTS_MAX_FILES)?.let { files ->
        scripts.put(JSONObject().put("id", dir.name).put("files", files))
      }
    }
    return scripts.toString()
  }

  /**
   * Replaces the settings in each preference file of [json] with the file's. Files that [json]
   * doesn't hold and the updater's state are kept; API keys are kept unless [includeSecrets] is
   * true.
   */
  @JvmOverloads
  fun import(
    context: Context,
    json: String,
    includeSecrets: Boolean = false,
    mergeListItems: Boolean = false,
  ): Boolean {
    // The imported settings are the settings without profiles, which are then applied to them.
    return SettingsProfiles.replacingSettings(context) {
      importSettings(
        context,
        json,
        replaceMissing = true,
        includeSecrets = includeSecrets,
        mergeListItems = mergeListItems,
      )
    }
  }

  /**
   * Restores only the selected [items] from [json], leaving unselected sections untouched.
   */
  @JvmOverloads
  fun importSelected(
    context: Context,
    json: String,
    items: Set<BackupItem>,
    includeSecrets: Boolean = false,
    mergeListItems: Boolean = false,
  ): Boolean {
    if (items.isEmpty()) return false
    val root =
      try {
        JSONObject(json)
      } catch (_: JSONException) {
        return false
      }
    if (isBacktalkFile(root)) {
      if (BackupItem.SETTINGS !in items) return false
      return SettingsProfiles.replacingSettings(context) {
        importBacktalk(backtalkStores(context), root, context)
      }
    }
    val format = root.optString("format")
    if ((format != FORMAT && format != LEGACY_FORMAT) || root.optInt("version") > VERSION) {
      return false
    }
    val filtered = JSONObject().put("format", FORMAT).put("version", VERSION)
    val restoreSettings = BackupItem.SETTINGS in items
    if (restoreSettings) {
      val files = root.optJSONObject("files") ?: JSONObject()
      filtered.put("files", files)
      if (includeSecrets && root.optBoolean(INCLUDES_SECRETS_KEY, false)) {
        filtered.put(INCLUDES_SECRETS_KEY, true)
      }
    } else {
      filtered.put("files", JSONObject())
    }
    var addedAny = restoreSettings
    for (item in items) {
      val sectionKey = sectionKeyFor(item) ?: continue
      val section = root.optJSONArray(sectionKey) ?: continue
      filtered.put(sectionKey, section)
      addedAny = true
    }
    if (BackupItem.PLUGIN_SMS in items || restoreSettings) {
      root.optJSONArray(SMS_MESSAGES_KEY)?.let {
        filtered.put(SMS_MESSAGES_KEY, it)
        addedAny = true
      }
    }
    if (BackupItem.PLUGIN_PHONE in items || restoreSettings) {
      root.optJSONArray(PHONE_CALL_LOGS_KEY)?.let {
        filtered.put(PHONE_CALL_LOGS_KEY, it)
        addedAny = true
      }
      root.optJSONArray(PHONE_CONTACTS_KEY)?.let {
        filtered.put(PHONE_CONTACTS_KEY, it)
        addedAny = true
      }
    }
    if (!addedAny) return false
    return if (restoreSettings) {
      SettingsProfiles.replacingSettings(context) {
        importSettings(
          context,
          filtered.toString(),
          replaceMissing = true,
          includeSecrets = includeSecrets,
          mergeListItems = mergeListItems,
        )
      }
    } else {
      importSettings(
        context,
        filtered.toString(),
        replaceMissing = true,
        reapplyProfiles = true,
        includeSecrets = includeSecrets,
        mergeListItems = mergeListItems,
      )
    }
  }

  /**
   * Restores only [item] from [json], and leaves every other item alone — even when
   * the file holds more than [item], as a full backup does. Returns false when [json]
   * is not a Meridian settings file, or holds nothing of [item], and then changes
   * nothing.
   */
  @JvmOverloads
  fun importItem(
    context: Context,
    json: String,
    item: BackupItem,
    merge: Boolean = false,
  ): Boolean {
    val root =
      try {
        JSONObject(json)
      } catch (_: JSONException) {
        return false
      }
    if (isBacktalkFile(root)) return false
    if (
      item == BackupItem.DIRECT_TOUCH &&
        !root.has("format") &&
        root.optInt("version") == 1 &&
        root.optJSONArray("apps") != null
    ) {
      return DirectTouchSettings.importJson(SharedPreferencesUtils.getSharedPreferences(context), json)
    }
    if (
      item == BackupItem.PLUGIN_SMS &&
        !root.has("format") &&
        root.optJSONArray("messages") != null
    ) {
      return restoreSmsMessagesJson(context, root.optJSONArray("messages")!!)
    }
    val format = root.optString("format")
    if ((format != FORMAT && format != LEGACY_FORMAT) || root.optInt("version") > VERSION) {
      return false
    }
    if (item.isPrefSubset) {
      val prefsOk = importPrefSubsetItem(context, root, item, merge = merge)
      if (item == BackupItem.PLUGIN_SMS) {
        val smsArray = root.optJSONArray(SMS_MESSAGES_KEY)
        val smsOk = smsArray != null && restoreSmsMessagesJson(context, smsArray)
        return prefsOk || smsOk
      }
      if (item == BackupItem.PLUGIN_PHONE) {
        val callsArray = root.optJSONArray(PHONE_CALL_LOGS_KEY)
        val contactsArray = root.optJSONArray(PHONE_CONTACTS_KEY)
        val callsOk = callsArray != null && restoreCallLogsJson(context, callsArray)
        val contactsOk = contactsArray != null && restoreContactsJson(context, contactsArray)
        return prefsOk || callsOk || contactsOk
      }
      return prefsOk
    }
    val single = JSONObject().put("format", FORMAT).put("version", VERSION)
    try {
      if (item == BackupItem.SETTINGS) {
        // A per-item file for another item carries an empty "files" object; it
        // holds no settings to restore, so it is not a settings backup.
        val files = root.optJSONObject("files") ?: return false
        if (files.length() == 0) return false
        single.put("files", files)
      } else {
        single.put("files", JSONObject())
        if (!putItemSection(single, root, item)) return false
      }
    } catch (_: JSONException) {
      return false
    }
    return if (item == BackupItem.SETTINGS) {
      SettingsProfiles.replacingSettings(context) {
        importSettings(
          context,
          single.toString(),
          replaceMissing = true,
          includeSecrets = false,
          mergeListItems = merge,
        )
      }
    } else {
      importSettings(
        context,
        single.toString(),
        replaceMissing = true,
        reapplyProfiles = true,
        includeSecrets = false,
        mergeListItems = merge,
      )
    }
  }

  /** Restores only the matching preference keys for a preference-subset [BackupItem]. */
  private fun importPrefSubsetItem(
    context: Context,
    root: JSONObject,
    item: BackupItem,
    merge: Boolean,
  ): Boolean {
    val files = root.optJSONObject("files") ?: return false
    val edits = mutableListOf<Pair<SharedPreferences, Map<String, Any>>>()
    var matchedCount = 0
    for ((storage, storageContext) in storages(context)) {
      val storageFiles = files.optJSONObject(storage) ?: continue
      for (file in storageFiles.keys()) {
        val name = importedName(context, file) ?: continue
        if (PluginStateCleaner.isSkippedBackupPrefsFile(context, name)) continue
        val values = storageFiles.optJSONObject(file) ?: return false
        val prefs = storageContext.getSharedPreferences(name, Context.MODE_PRIVATE)
        val decoded = mutableMapOf<String, Any>()
        for (key in values.keys()) {
          if (!matchesPrefSubset(item, file, key)) continue
          if (isLeftOut(context, name, key, forProfile = false, includeSecrets = item.containsSecrets)) continue
          val value = decode(values.optJSONObject(key)) ?: return false
          matchedCount++
          if (fits(context, prefs, key, value)) {
            decoded[key] =
              if (item == BackupItem.SPEECH_DICTIONARY && merge && key == "pref_speech_dictionary" && value is String) {
                mergeSpeechDictionaryJson(prefs.getString(key, null), value)
              } else {
                value
              }
          }
        }
        if (decoded.isNotEmpty()) {
          edits += prefs to decoded
        }
      }
    }
    if (matchedCount == 0) return false
    for ((prefs, values) in edits) {
      val editor = prefs.edit()
      for ((key, value) in values) {
        @Suppress("UNCHECKED_CAST")
        when (value) {
          is Boolean -> editor.putBoolean(key, value)
          is Int -> editor.putInt(key, value)
          is Long -> editor.putLong(key, value)
          is Float -> editor.putFloat(key, value)
          is String -> editor.putString(key, value)
          is Set<*> -> editor.putStringSet(key, value as Set<String>)
        }
      }
      if (!editor.commit()) return false
    }
    return true
  }

  /** Copies [item]'s section from [root] into [single]; false when [root] holds none. */
  private fun putItemSection(single: JSONObject, root: JSONObject, item: BackupItem): Boolean {
    val key = sectionKeyFor(item) ?: return true
    val section = root.optJSONArray(key) ?: return false
    single.put(key, section)
    return true
  }

  private fun importSettings(
    context: Context,
    json: String,
    replaceMissing: Boolean,
    reapplyProfiles: Boolean = false,
    includeSecrets: Boolean = false,
    mergeListItems: Boolean = false,
  ): Boolean {
    var documents: JSONArray? = null
    var labels: JSONArray? = null
    var clipboardHistory: JSONArray? = null
    var favorites: JSONArray? = null
    var timerSounds: JSONArray? = null
    var keySounds: JSONArray? = null
    var soundThemes: JSONArray? = null
    var scripts: JSONArray? = null
    var settingsProfiles: JSONArray? = null
    var installedPlugins: JSONArray? = null
    var smsMessages: JSONArray? = null
    var phoneCallLogs: JSONArray? = null
    var phoneContacts: JSONArray? = null
    val files =
      try {
        val root = JSONObject(json)
        if (isBacktalkFile(root)) {
          return importBacktalk(backtalkStores(context), root, context)
        }
        val format = root.optString("format")
        if ((format != FORMAT && format != LEGACY_FORMAT) || root.optInt("version") > VERSION) return false
        if (root.has(DOCUMENTS_KEY) && !root.isNull(DOCUMENTS_KEY)) {
          documents = root.optJSONArray(DOCUMENTS_KEY) ?: return false
        }
        if (root.has(LABELS_KEY) && !root.isNull(LABELS_KEY)) {
          labels = root.optJSONArray(LABELS_KEY) ?: return false
        }
        if (root.has(CLIPBOARD_HISTORY_KEY) && !root.isNull(CLIPBOARD_HISTORY_KEY)) {
          clipboardHistory = root.optJSONArray(CLIPBOARD_HISTORY_KEY) ?: return false
        }
        if (root.has(FAVORITES_KEY) && !root.isNull(FAVORITES_KEY)) {
          favorites = root.optJSONArray(FAVORITES_KEY) ?: return false
        }
        if (root.has(TIMER_SOUNDS_KEY) && !root.isNull(TIMER_SOUNDS_KEY)) {
          timerSounds = root.optJSONArray(TIMER_SOUNDS_KEY) ?: return false
        }
        if (root.has(KEY_SOUNDS_KEY) && !root.isNull(KEY_SOUNDS_KEY)) {
          keySounds = root.optJSONArray(KEY_SOUNDS_KEY) ?: return false
        }
        if (root.has(SOUND_THEMES_KEY) && !root.isNull(SOUND_THEMES_KEY)) {
          soundThemes = root.optJSONArray(SOUND_THEMES_KEY) ?: return false
        }
        if (root.has(SCRIPTS_KEY) && !root.isNull(SCRIPTS_KEY)) {
          scripts = root.optJSONArray(SCRIPTS_KEY) ?: return false
        }
        if (root.has(SETTINGS_PROFILES_KEY) && !root.isNull(SETTINGS_PROFILES_KEY)) {
          settingsProfiles = root.optJSONArray(SETTINGS_PROFILES_KEY) ?: return false
        }
        if (root.has(INSTALLED_PLUGINS_KEY) && !root.isNull(INSTALLED_PLUGINS_KEY)) {
          installedPlugins = root.optJSONArray(INSTALLED_PLUGINS_KEY) ?: return false
        }
        if (root.has(SMS_MESSAGES_KEY) && !root.isNull(SMS_MESSAGES_KEY)) {
          smsMessages = root.optJSONArray(SMS_MESSAGES_KEY) ?: return false
        }
        if (root.has(PHONE_CALL_LOGS_KEY) && !root.isNull(PHONE_CALL_LOGS_KEY)) {
          phoneCallLogs = root.optJSONArray(PHONE_CALL_LOGS_KEY) ?: return false
        }
        if (root.has(PHONE_CONTACTS_KEY) && !root.isNull(PHONE_CONTACTS_KEY)) {
          phoneContacts = root.optJSONArray(PHONE_CONTACTS_KEY) ?: return false
        }
        root.getJSONObject("files")
      } catch (e: JSONException) {
        return false
      }
    val edits = mutableListOf<Pair<SharedPreferences, Map<String, Any>>>()
    for ((storage, storageContext) in storages(context)) {
      val storageFiles = files.optJSONObject(storage) ?: continue
      for (file in storageFiles.keys()) {
        val name = importedName(context, file) ?: continue
        if (PluginStateCleaner.isSkippedBackupPrefsFile(context, name)) continue
        val values = storageFiles.optJSONObject(file) ?: return false
        val prefs = storageContext.getSharedPreferences(name, Context.MODE_PRIVATE)
        val decoded = mutableMapOf<String, Any>()
        for (key in values.keys()) {
          if (isLeftOut(context, name, key, forProfile = false, includeSecrets = includeSecrets)) continue
          val value = decode(values.optJSONObject(key)) ?: return false
          // A value that doesn't fit keeps the phone's own.
          val candidate =
            if (mergeListItems && key == "pref_speech_dictionary" && value is String) {
              mergeSpeechDictionaryJson(prefs.getString(key, null), value)
            } else {
              value
            }
          decoded[key] = if (fits(context, prefs, key, candidate)) candidate else prefs.all[key] ?: continue
        }
        if (name == BRAILLE_PREFS) {
          for (key in BRAILLE_PHONE_KEYS) {
            prefs.all[key]?.let { decoded[key] = it }
          }
        }
        edits += prefs to decoded
      }
    }
    if (documents != null && !validateDocumentsBackup(documents)) {
      return false
    }
    if (labels != null && !validateLabelsBackup(labels)) {
      return false
    }
    if (clipboardHistory != null && !validateStringArrayBackup(clipboardHistory)) {
      return false
    }
    if (favorites != null && !validateStringArrayBackup(favorites)) {
      return false
    }
    if (timerSounds != null && !validateSoundsBackup(timerSounds, TimerSounds.Slot.entries.map { it.fileName }.toSet())) {
      return false
    }
    if (keySounds != null && !validateSoundsBackup(keySounds, KeyboardSoundFiles.fileNames)) {
      return false
    }
    if (soundThemes != null && !validateSoundThemesBackup(soundThemes)) {
      return false
    }
    val parsedScripts =
      if (scripts != null) {
        parseScriptsBackup(scripts) ?: return false
      } else {
        null
      }
    if (settingsProfiles != null && !SettingsProfiles.validateBackup(settingsProfiles)) {
      return false
    }
    if (installedPlugins != null && !validateInstalledPluginsBackup(installedPlugins)) {
      return false
    }
    if (documents != null && !EditorDocuments.restoreBackup(context, documents.toString())) {
      return false
    }
    if (labels != null) {
      val payload =
        if (mergeListItems) mergeLabelsJson(CustomLabelsBackup.backupJson(context), labels)
        else labels.toString()
      if (!CustomLabelsBackup.restoreBackup(context, payload)) return false
    }
    if (clipboardHistory != null) {
      val payload =
        if (mergeListItems) mergeStringArraysJson(clipboardHistory, ClipboardHistory.backupJson(context))
        else clipboardHistory.toString()
      if (!ClipboardHistory.restoreBackup(context, payload)) return false
    }
    if (favorites != null) {
      val payload =
        if (mergeListItems) mergeStringArraysJson(FavoriteTexts.backupJson(context), favorites)
        else favorites.toString()
      if (!FavoriteTexts.restoreBackup(context, payload)) return false
    }
    if (timerSounds != null && !TimerSounds.restoreBackup(context, timerSounds.toString())) {
      return false
    }
    if (keySounds != null && !KeyboardSoundFiles.restoreBackup(context, keySounds.toString())) {
      return false
    }
    if (soundThemes != null && !SoundThemes.restoreBackup(context, soundThemes.toString(), merge = mergeListItems)) {
      return false
    }
    if (parsedScripts != null && !writeScriptsBackup(context, parsedScripts, merge = mergeListItems)) {
      return false
    }
    if (
      settingsProfiles != null &&
        !SettingsProfiles.restoreBackup(context, settingsProfiles.toString(), reapply = reapplyProfiles)
    ) {
      return false
    }
    for ((prefs, values) in edits) {
      val editor = prefs.edit()
      for (key in prefs.all.keys) {
        // Never wipe existing secret keys that were absent from a backup file.
        if (
          replaceMissing &&
            key !in values &&
            !isLeftOut(context, null, key, forProfile = false, includeSecrets = false)
        ) {
          editor.remove(key)
        }
      }
      for ((key, value) in values) {
        if (!replaceMissing && prefs.contains(key)) continue
        @Suppress("UNCHECKED_CAST")
        when (value) {
          is Boolean -> editor.putBoolean(key, value)
          is Int -> editor.putInt(key, value)
          is Long -> editor.putLong(key, value)
          is Float -> editor.putFloat(key, value)
          is String -> editor.putString(key, value)
          is Set<*> -> editor.putStringSet(key, value as Set<String>)
        }
      }
      if (!editor.commit()) return false
    }
    if (smsMessages != null) {
      restoreSmsMessagesJson(context, smsMessages)
    }
    if (phoneCallLogs != null) {
      restoreCallLogsJson(context, phoneCallLogs)
    }
    if (phoneContacts != null) {
      restoreContactsJson(context, phoneContacts)
    }
    PluginStateCleaner.pruneUninstalled(context)
    return true
  }

  private fun mergeLabelsJson(existingJson: String?, incoming: JSONArray): String {
    val byKey = LinkedHashMap<String, JSONObject>()
    fun labelKey(obj: JSONObject): String =
      listOf(
        obj.optString(LabelsTable.KEY_PACKAGE_NAME),
        obj.optString(LabelsTable.KEY_PACKAGE_SIGNATURE),
        obj.optString(LabelsTable.KEY_VIEW_NAME),
        obj.optString(LabelsTable.KEY_LOCALE),
      ).joinToString("|")
    if (!existingJson.isNullOrBlank()) {
      try {
        val existing = JSONArray(existingJson)
        for (i in 0 until existing.length()) {
          val obj = existing.optJSONObject(i) ?: continue
          byKey[labelKey(obj)] = obj
        }
      } catch (_: JSONException) {}
    }
    for (i in 0 until incoming.length()) {
      val obj = incoming.optJSONObject(i) ?: continue
      byKey[labelKey(obj)] = obj
    }
    val merged = JSONArray()
    for (obj in byKey.values) merged.put(obj)
    return merged.toString()
  }

  private fun mergeStringArraysJson(first: JSONArray, secondJson: String?): String {
    val seen = LinkedHashSet<String>()
    for (i in 0 until first.length()) {
      val value = first.optString(i, "")
      if (value.isNotEmpty()) seen.add(value)
    }
    if (!secondJson.isNullOrBlank()) {
      try {
        val second = JSONArray(secondJson)
        for (i in 0 until second.length()) {
          val value = second.optString(i, "")
          if (value.isNotEmpty()) seen.add(value)
        }
      } catch (_: JSONException) {}
    }
    return JSONArray(seen.toList()).toString()
  }

  private fun mergeStringArraysJson(firstJson: String?, second: JSONArray): String {
    val seen = LinkedHashSet<String>()
    if (!firstJson.isNullOrBlank()) {
      try {
        val first = JSONArray(firstJson)
        for (i in 0 until first.length()) {
          val value = first.optString(i, "")
          if (value.isNotEmpty()) seen.add(value)
        }
      } catch (_: JSONException) {}
    }
    for (i in 0 until second.length()) {
      val value = second.optString(i, "")
      if (value.isNotEmpty()) seen.add(value)
    }
    return JSONArray(seen.toList()).toString()
  }

  private fun mergeSpeechDictionaryJson(existingJson: String?, incomingJson: String): String {
    val merged = JSONArray()
    val seen = HashSet<String>()
    fun appendFrom(raw: String?) {
      if (raw.isNullOrBlank()) return
      try {
        val array = JSONArray(raw)
        for (i in 0 until array.length()) {
          val item = array.opt(i) ?: continue
          val signature = item.toString()
          if (seen.add(signature)) merged.put(item)
        }
      } catch (_: JSONException) {}
    }
    appendFrom(existingJson)
    appendFrom(incomingJson)
    return merged.toString()
  }

  /**
   * Replaces the installed scripts with the ones in a settings backup. Every script is
   * read first, so a bad backup changes nothing. A script's manifest is not checked
   * here: reading it lives in the phone flavor, and a script whose manifest cannot be
   * read is skipped when the scripts load. The scripts list in memory stays as it was
   * until the app restarts, like the script index the preferences already restore.
   */
  private fun validateInstalledPluginsBackup(plugins: JSONArray): Boolean {
    for (i in 0 until plugins.length()) {
      val entry = plugins.opt(i) ?: return false
      when (entry) {
        is String -> if (entry.isBlank()) return false
        is JSONObject -> if (entry.optString("id", "").isBlank()) return false
        else -> return false
      }
    }
    return true
  }

  private fun validateDocumentsBackup(documents: JSONArray): Boolean {
    for (i in 0 until documents.length()) {
      if (documents.optJSONObject(i) == null) return false
    }
    return true
  }

  private fun validateLabelsBackup(labels: JSONArray): Boolean {
    val requiredColumns =
      arrayOf(
        LabelsTable.KEY_PACKAGE_NAME,
        LabelsTable.KEY_PACKAGE_SIGNATURE,
        LabelsTable.KEY_VIEW_NAME,
        LabelsTable.KEY_TEXT,
        LabelsTable.KEY_LOCALE,
        LabelsTable.KEY_PACKAGE_VERSION,
        LabelsTable.KEY_TIMESTAMP,
        LabelsTable.KEY_SOURCE_TYPE,
      )
    for (i in 0 until labels.length()) {
      val entry = labels.optJSONObject(i) ?: return false
      for (column in requiredColumns) {
        if (!entry.has(column)) return false
      }
    }
    return true
  }

  private fun validateStringArrayBackup(array: JSONArray): Boolean {
    for (i in 0 until array.length()) {
      if (array.isNull(i) || array.opt(i) !is String) return false
    }
    return true
  }

  private fun validateSoundsBackup(sounds: JSONArray, allowedSlots: Set<String>): Boolean {
    for (i in 0 until sounds.length()) {
      val entry = sounds.optJSONObject(i) ?: return false
      val slot = entry.optString("slot", "")
      val name = entry.optString("name", "")
      val data = entry.optString("data", "")
      if (
        slot !in allowedSlots ||
          !name.startsWith("$slot.") ||
          name.contains('/') ||
          name.contains('\\') ||
          name.contains('\u0000')
      ) {
        return false
      }
      val bytes =
        try {
          Base64.decode(data, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
          return false
        }
      if (bytes.isEmpty() || bytes.size > SoundThemes.MAX_SOUND_BYTES) return false
    }
    return true
  }

  private fun validateSoundThemesBackup(themes: JSONArray): Boolean {
    val seen = HashSet<String>()
    for (i in 0 until themes.length()) {
      val entry = themes.optJSONObject(i) ?: return false
      val id = entry.optString("id", "")
      if (id.isEmpty() || id.startsWith(".") || !seen.add(id)) return false
      if (FileTreeBackup.parse(entry.optJSONArray("files"), SoundThemes.MAX_THEME_BYTES, 1000) == null) {
        return false
      }
    }
    return true
  }

  private fun parseScriptsBackup(scripts: JSONArray): LinkedHashMap<String, List<Pair<String, ByteArray>>>? {
    val wanted = LinkedHashMap<String, List<Pair<String, ByteArray>>>()
    for (i in 0 until scripts.length()) {
      val entry = scripts.optJSONObject(i) ?: return null
      val id = entry.optString("id", "")
      if (!MigrationFiles.isSafeScriptId(id) || wanted.containsKey(id)) return null
      val files =
        FileTreeBackup.parse(entry.optJSONArray("files"), SCRIPTS_MAX_BYTES, SCRIPTS_MAX_FILES)
          ?: return null
      if (files.none { it.first == "main.lua" }) return null
      wanted[id] = files
    }
    return wanted
  }

  private fun writeScriptsBackup(
    context: Context,
    wanted: LinkedHashMap<String, List<Pair<String, ByteArray>>>,
    merge: Boolean = false,
  ): Boolean {
    val scriptsDir = File(context.filesDir, MigrationFiles.SCRIPTS_DIR)
    if (!merge) {
      for (dir in scriptsDir
        .listFiles()
        .orEmpty()
        .filter { it.isDirectory && MigrationFiles.isSafeScriptId(it.name) }) {
        if (dir.name !in wanted) dir.deleteRecursively()
      }
    }
    for ((id, files) in wanted) {
      if (!FileTreeBackup.write(File(scriptsDir, id), files)) return false
    }
    return true
  }

  @JvmStatic
  fun applyInitialDefaultsIfNeeded(context: Context) {
    val deviceContext = context.createDeviceProtectedStorageContext()
    val devicePreferences =
      File(deviceContext.dataDir, "${MigrationFiles.PREFS_DIR}/${defaultName(context)}$PREFS_SUFFIX")
    if (!devicePreferences.exists() && UserManagerCompat.isUserUnlocked(context)) {
      SharedPreferencesUtils.migrateSharedPreferences(context)
    }

    val statePrefs =
      SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    if (statePrefs.getBoolean(BUNDLED_DEFAULTS_APPLIED, false)) {
      preserveLegacyGestureDefaultsIfNeeded(context, statePrefs)
      return
    }

    val currentSettings = readInitialSettings(context, INITIAL_SETTINGS_FILE) ?: return
    if (!importSettings(context, currentSettings, replaceMissing = false)) {
      LogUtils.e(TAG, "Cannot apply the bundled initial settings")
      return
    }
    if (
      !statePrefs
        .edit()
        .putBoolean(BUNDLED_DEFAULTS_APPLIED, true)
        .putBoolean(LEGACY_GESTURE_DEFAULTS_PRESERVED, true)
        .remove("initial_settings_applied")
        .remove("initial_settings_snapshot")
        .commit()
    ) {
      LogUtils.e(TAG, "Cannot record that the bundled initial settings were applied")
    }
  }


  /**
   * Preserves previous uncustomized gesture defaults once for existing installs upgrading to the
   * unified Meridian default gesture map, without overwriting any user-configured gestures. Fresh
   * installs and explicit gesture resets use the new defaults in donottranslate.xml.
   */
  private fun preserveLegacyGestureDefaultsIfNeeded(
    context: Context,
    statePrefs: SharedPreferences,
  ) {
    if (statePrefs.getBoolean(LEGACY_GESTURE_DEFAULTS_PRESERVED, false)) return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val legacyDefaults =
      mapOf(
        "pref_shortcut_up_and_right" to "TALKBACK_BREAKOUT",
        "pref_shortcut_two_finger_double_tap_and_hold" to "UNASSIGNED",
        "pref_shortcut_three_finger_triple_tap_and_hold" to "PASTE",
        "pref_shortcut_three_finger_swipe_up" to "SELECT_PREVIOUS_SETTING",
        "pref_shortcut_three_finger_swipe_down" to "SELECT_NEXT_SETTING",
        "pref_shortcut_four_finger_single_tap" to "BACK",
        "pref_shortcut_four_finger_double_tap" to "HOME",
        "pref_shortcut_four_finger_swipe_up" to "PREVIOUS_WINDOW",
        "pref_shortcut_four_finger_swipe_down" to "NEXT_WINDOW",
        "pref_shortcut_four_finger_swipe_left" to "PREV_CONTAINER",
        "pref_shortcut_four_finger_swipe_right" to "NEXT_CONTAINER",
      )
    val editor = prefs.edit()
    var modified = false
    for ((key, value) in legacyDefaults) {
      if (!prefs.contains(key)) {
        editor.putString(key, value)
        modified = true
      }
    }
    if (modified && !editor.commit()) {
      LogUtils.e(TAG, "Cannot preserve legacy gesture defaults for existing install")
      return
    }
    if (!statePrefs.edit().putBoolean(LEGACY_GESTURE_DEFAULTS_PRESERVED, true).commit()) {
      LogUtils.e(TAG, "Cannot record that legacy gesture defaults were preserved")
    }
  }

  /**
   * Raises every existing install to the low event-processing level, once. Very low drops
   * progress updates and announcements that are not tied to the user's own touch, which left
   * progress bars silent. The reset runs a single time; a level the user picks afterwards in
   * the developer settings is left alone.
   */
  @JvmStatic
  fun applyEventProcessingLevelResetIfNeeded(context: Context) {
    val statePrefs =
      SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    if (statePrefs.getBoolean(EVENT_PROCESSING_LEVEL_RESET, false)) return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    if (!prefs.edit().putString(KEY_EVENT_PROCESSING_LEVEL, "low").commit()) {
      LogUtils.e(TAG, "Cannot raise the event processing level")
      return
    }
    if (!statePrefs.edit().putBoolean(EVENT_PROCESSING_LEVEL_RESET, true).commit()) {
      LogUtils.e(TAG, "Cannot record the event processing level reset")
    }
  }

  /**
   * Sets every existing install to speak usage hints only when the focused item has actions,
   * once. Values stored by the old on/off setting are turned into the matching mode first, so
   * no stored value is left unreadable. The reset runs a single time; a mode the user picks
   * afterwards in the reading settings is left alone.
   */
  @JvmStatic
  fun applyUsageHintsResetIfNeeded(context: Context) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    UsageHintMode.migrate(prefs, context.resources)
    val statePrefs =
      SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    if (statePrefs.getBoolean(USAGE_HINTS_RESET, false)) return
    val key = context.getString(R.string.pref_a11y_hints_key)
    val customKey =
      VerbosityPreferences.toVerbosityPrefKey(
        context.getString(R.string.pref_verbosity_preset_value_custom), key)
    if (!prefs.edit()
        .putString(key, UsageHintMode.ACTIONS_ONLY)
        .putString(customKey, UsageHintMode.OFF)
        .commit()) {
      LogUtils.e(TAG, "Cannot set usage hints to actions only")
      return
    }
    if (!statePrefs.edit().putBoolean(USAGE_HINTS_RESET, true).commit()) {
      LogUtils.e(TAG, "Cannot record the usage hints reset")
    }
  }

  @JvmStatic
  fun applySmallAudioBufferResetIfNeeded(context: Context) {
    val statePrefs = SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    if (statePrefs.getBoolean(SMALL_AUDIO_BUFFER_RESET, false)) return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    if (!prefs.edit().putBoolean(LowLatencyAudio.PREF_SMALL_AUDIO_BUFFER, false).commit()) {
      LogUtils.e(TAG, "Cannot turn off the small audio buffer")
      return
    }
    if (!statePrefs.edit().putBoolean(SMALL_AUDIO_BUFFER_RESET, true).commit()) {
      LogUtils.e(TAG, "Cannot record the small audio buffer reset")
    }
  }

  private fun readInitialSettings(context: Context, fileName: String): String? =
    try {
      context.assets.open(fileName).bufferedReader().use { it.readText() }
    } catch (e: IOException) {
      LogUtils.e(TAG, "Cannot read bundled settings %s: %s", fileName, e)
      null
    }

  /** Meridian's settings file: format 1, with a preference file for each store. */
  private const val BACKTALK_FORMAT = 1

  /** Settings that Meridian leaves out of its file, by part of their key: state and secrets. */
  private val BACKTALK_SKIPPED_FRAGMENTS =
    listOf(
      "api_key",
      "_shown",
      "_installed",
      "_uninstalled",
      "install_lib",
      "first_update",
      "first_time",
      "opt_in_count",
    )

  /** Settings that are state of Meridian's on its phone, not settings to bring over. */
  private val BACKTALK_SKIPPED_KEYS =
    setOf(
      "pref_developer_version_code",
      "brailleime_shared_prefs_version",
      "remembered_devices_with_addresses",
    )

  private fun isBacktalkFile(root: JSONObject) =
    root.opt("format") is Int && root.optJSONObject("stores") != null

  /** Meridian's preference files for the stores in Meridian's file, by their names there. */
  private fun backtalkStores(context: Context): Map<String, SharedPreferences> =
    mapOf(
      "main" to SharedPreferencesUtils.getSharedPreferences(context),
      "braille_keyboard" to SharedPreferencesUtils.getSharedPreferences(context, "braille_keyboard"),
    )

  /**
   * Sets the settings in a file exported from Meridian, [root], in [stores]. Settings that the file
   * doesn't hold, such as Meridian's own, are kept. Returns false if the file can't be read, and then
   * changes nothing.
   */
  @VisibleForTesting
  fun importBacktalk(
    stores: Map<String, SharedPreferences>,
    root: JSONObject,
    context: Context? = null,
  ): Boolean {
    if (root.optInt("format") != BACKTALK_FORMAT) return false
    val storesJson = root.optJSONObject("stores") ?: return false
    val edits = mutableListOf<Pair<SharedPreferences, Map<String, Any>>>()
    for ((name, prefs) in stores) {
      val entries = storesJson.optJSONObject(name) ?: continue
      val decoded = mutableMapOf<String, Any>()
      for (key in entries.keys()) {
        if (!isBacktalkSettingKept(key)) continue
        val value = decodeBacktalk(entries.optJSONObject(key)) ?: return false
        if (fits(context, prefs, key, value)) decoded[key] = value
      }
      edits += prefs to decoded
    }
    for ((prefs, values) in edits) {
      val editor = prefs.edit()
      for ((key, value) in values) {
        @Suppress("UNCHECKED_CAST")
        when (value) {
          is Boolean -> editor.putBoolean(key, value)
          is Int -> editor.putInt(key, value)
          is Long -> editor.putLong(key, value)
          is Float -> editor.putFloat(key, value)
          is String -> editor.putString(key, value)
          is Set<*> -> editor.putStringSet(key, value as Set<String>)
        }
      }
      editor.commit()
    }
    return true
  }

  private fun isBacktalkSettingKept(key: String) =
    !isSecretKey(key) &&
      key !in BACKTALK_SKIPPED_KEYS &&
      key !in MigrationFiles.SKIPPED_PREF_KEYS &&
      BACKTALK_SKIPPED_FRAGMENTS.none { key.contains(it) }

  /** Reads one setting of Meridian's file: its type in "t" and its value in "v". */
  private fun decodeBacktalk(json: JSONObject?): Any? {
    json ?: return null
    return try {
      when (json.getString("t")) {
        "bool" -> json.getBoolean("v")
        "int" -> json.getInt("v")
        "long" -> json.getLong("v")
        "float" -> json.getDouble("v").toFloat()
        "string" -> json.getString("v")
        "set" -> {
          val array = json.getJSONArray("v")
          (0 until array.length()).map { array.getString(it) }.toSet()
        }
        else -> null
      }
    } catch (e: JSONException) {
      null
    }
  }

  /**
   * Whether [value] can be stored under [key] in [prefs]. Meridian reads each setting as one type, so
   * a value of another type, or text where a number is stored as text, would throw when read. The
   * type comes from the setting's current value, or else from its default resource.
   */
  private fun fits(context: Context?, prefs: SharedPreferences, key: String, value: Any): Boolean {
    val expected = prefs.all[key] ?: context?.let { defaultValue(it, key) } ?: return true
    if (expected is Set<*>) return value is Set<*>
    if (expected.javaClass != value.javaClass) return false
    return !(expected is String && expected.toFloatOrNull() != null && (value as String).toFloatOrNull() == null)
  }

  /** The default resource of the setting [key], named after the key with "_default" added. */
  private fun defaultValue(context: Context, key: String): Any? {
    val res = context.resources
    for (type in listOf("bool", "integer", "string")) {
      @Suppress("DiscouragedApi")
      val id = res.getIdentifier(key + "_default", type, context.packageName)
      if (id == 0) continue
      return when (type) {
        "bool" -> res.getBoolean(id)
        "integer" -> res.getInteger(id)
        else -> res.getString(id)
      }
    }
    return null
  }

  private fun storages(context: Context): List<Pair<String, Context>> =
    listOf(DEVICE to context.createDeviceProtectedStorageContext(), CREDENTIAL to context)

  private fun prefsNames(context: Context, storageContext: Context): List<String> {
    val directory = File(storageContext.dataDir, MigrationFiles.PREFS_DIR)
    return directory
      .listFiles()
      .orEmpty()
      .map { it.name }
      .filter { it.endsWith(PREFS_SUFFIX) && it.length > PREFS_SUFFIX.length }
      .map { it.removeSuffix(PREFS_SUFFIX) }
      .filter { name -> name == defaultName(context) || !isOtherFile(name) }
      .sorted()
  }

  /** Whether [name] is a file that isn't exported: the move's state, or a library's. */
  private fun isOtherFile(name: String) =
    name in SKIPPED_FILES || LIBRARY_PREFIXES.any { name.startsWith(it) }

  private fun defaultName(context: Context) = context.packageName + "_preferences"

  private fun exportedName(context: Context, name: String) =
    if (name == defaultName(context)) DEFAULT_PREFS else name

  private fun importedName(context: Context, name: String): String? =
    when {
      name == DEFAULT_PREFS -> defaultName(context)
      !MigrationFiles.isSafeName(name) || isOtherFile(name) -> null
      // Another app ID's default file, which this app doesn't read.
      name.endsWith("_preferences") -> null
      else -> name
    }

  private fun isProfileFile(context: Context, name: String) =
    name == defaultName(context) || name in PROFILE_FILES

  /**
   * Whether [key] of the preference file [name], or of any file for null, is left out of the file
   * or profile, and kept as it is when one is imported or applied.
   */
  private fun isLeftOut(
    context: Context,
    name: String?,
    key: String,
    forProfile: Boolean,
    includeSecrets: Boolean = false,
  ) =
    (!includeSecrets && isSecretKey(key)) || isSkipped(context, name, key) || isBraillePhoneKey(name, key) ||
      (forProfile && isKeptOutOfProfiles(key))

  /**
   * The updater's state stays as it is on this phone, and so do the countdown alarms still to
   * fire: their deadlines belong to this phone's timeline, so a backup never carries them to
   * another phone or brings them back. The timer keep-alive consent is likewise a leave given
   * on this phone, so it stays here too. Null [name] means any file.
   */
  private fun isSkipped(context: Context, name: String?, key: String) =
    (name == null || name == defaultName(context)) &&
      (key in MigrationFiles.SKIPPED_PREF_KEYS ||
        key == CountdownAlarm.KEY_ALARMS ||
        key == TimerKeepAliveService.PREF_ALLOWED)

  private fun isBraillePhoneKey(name: String?, key: String) =
    name == BRAILLE_PREFS && key in BRAILLE_PHONE_KEYS

  private fun isSecretKey(key: String) = key.contains("api_key", ignoreCase = true)

  @VisibleForTesting
  fun encode(value: Any?): JSONObject? =
    when (value) {
      is Boolean -> JSONObject().put("type", "boolean").put("value", value)
      is Int -> JSONObject().put("type", "int").put("value", value)
      is Long -> JSONObject().put("type", "long").put("value", value)
      is Float -> JSONObject().put("type", "float").put("value", value.toString())
      is String -> JSONObject().put("type", "string").put("value", value)
      is Set<*> ->
        JSONObject().put("type", "set").put("value", JSONArray(value.map { it.toString() }))
      else -> null
    }

  @VisibleForTesting
  fun decode(json: JSONObject?): Any? {
    json ?: return null
    return try {
      when (json.getString("type")) {
        "boolean" -> json.getBoolean("value")
        "int" -> json.getInt("value")
        "long" -> json.getLong("value")
        "float" -> json.getString("value").toFloat()
        "string" -> json.getString("value")
        "set" -> {
          val array = json.getJSONArray("value")
          (0 until array.length()).map { array.getString(it) }.toSet()
        }
        else -> null
      }
    } catch (e: JSONException) {
      null
    } catch (e: NumberFormatException) {
      null
    }
  }

  private fun toast(context: Context, @StringRes message: Int, arg: String? = null) {
    Handler(Looper.getMainLooper()).post {
      Toast.makeText(
          context,
          if (arg == null) context.getString(message) else context.getString(message, arg),
          Toast.LENGTH_LONG,
        )
        .show()
    }
  }
  private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

  private fun normalizePhoneKey(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val digits = buildString {
      for (ch in raw) if (ch.isDigit()) append(ch)
    }
    return if (digits.startsWith("84") && digits.length >= 10) "0" + digits.substring(2) else digits
  }

  /** Exports non-draft SMS messages from the system SMS provider when READ_SMS is granted. */
  private fun backupSmsMessagesJson(context: Context): JSONArray? {
    if (!hasPermission(context, Manifest.permission.READ_SMS)) return null
    val uri = Uri.parse("content://sms")
    val cols = arrayOf("address", "body", "date", "type", "read")
    val array = JSONArray()
    return try {
      context.contentResolver.query(uri, cols, "type != 3", null, "date ASC")?.use { cursor ->
        while (cursor.moveToNext()) {
          val obj =
            JSONObject()
              .put("address", cursor.getString(0) ?: "")
              .put("body", cursor.getString(1) ?: "")
              .put("date", cursor.getLong(2))
              .put("type", cursor.getInt(3))
              .put("read", cursor.getInt(4))
          array.put(obj)
        }
      }
      array
    } catch (e: Throwable) {
      LogUtils.w(TAG, "Skipping SMS backup: %s", e.message)
      null
    }
  }

  /** Restores non-duplicate SMS messages into content://sms (requires default SMS role on Android). */
  private fun restoreSmsMessagesJson(context: Context, messages: JSONArray): Boolean {
    val uri = Uri.parse("content://sms")
    val existing = HashSet<String>()
    try {
      if (hasPermission(context, Manifest.permission.READ_SMS)) {
        context.contentResolver.query(uri, arrayOf("address", "date", "body"), null, null, null)?.use { cursor ->
          while (cursor.moveToNext()) {
            val key =
              normalizePhoneKey(cursor.getString(0)) +
                "|" +
                cursor.getLong(1) +
                "|" +
                (cursor.getString(2) ?: "")
            existing.add(key)
          }
        }
      }
      for (i in 0 until messages.length()) {
        val obj = messages.optJSONObject(i) ?: continue
        val address = obj.optString("address", "")
        val body = obj.optString("body", "")
        val date = obj.optLong("date", 0L)
        val key = normalizePhoneKey(address) + "|" + date + "|" + body
        if (!existing.add(key)) continue
        val rawType = obj.optInt("type", 1)
        val type = if (rawType == 4 || rawType == 6) 5 else rawType
        val values =
          ContentValues().apply {
            put("address", address)
            put("body", body)
            put("date", date)
            put("type", type)
            put("read", obj.optInt("read", 1))
          }
        context.contentResolver.insert(uri, values)
      }
      return true
    } catch (e: Throwable) {
      LogUtils.w(TAG, "Skipping SMS restore: %s", e.message)
      return false
    }
  }

  /** Exports call log entries when READ_CALL_LOG is granted. */
  private fun backupCallLogsJson(context: Context): JSONArray? {
    if (!hasPermission(context, Manifest.permission.READ_CALL_LOG)) return null
    val cols =
      arrayOf(
        CallLog.Calls.NUMBER,
        CallLog.Calls.DATE,
        CallLog.Calls.DURATION,
        CallLog.Calls.TYPE,
        CallLog.Calls.CACHED_NAME,
      )
    val array = JSONArray()
    return try {
      context.contentResolver
        .query(CallLog.Calls.CONTENT_URI, cols, null, null, CallLog.Calls.DATE + " DESC")
        ?.use { cursor ->
          while (cursor.moveToNext()) {
            val obj =
              JSONObject()
                .put("number", cursor.getString(0) ?: "")
                .put("date", cursor.getLong(1))
                .put("duration", cursor.getLong(2))
                .put("type", cursor.getInt(3))
                .put("name", cursor.getString(4) ?: "")
            array.put(obj)
          }
        }
      array
    } catch (e: Throwable) {
      LogUtils.w(TAG, "Skipping call log backup: %s", e.message)
      null
    }
  }

  /** Restores non-duplicate call log entries when WRITE_CALL_LOG is granted. */
  private fun restoreCallLogsJson(context: Context, calls: JSONArray): Boolean {
    if (!hasPermission(context, Manifest.permission.WRITE_CALL_LOG)) return false
    val existing = HashSet<String>()
    return try {
      if (hasPermission(context, Manifest.permission.READ_CALL_LOG)) {
        context.contentResolver
          .query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE),
            null,
            null,
            null,
          )
          ?.use { cursor ->
            while (cursor.moveToNext()) {
              existing.add(
                normalizePhoneKey(cursor.getString(0)) +
                  "|" +
                  cursor.getLong(1) +
                  "|" +
                  cursor.getInt(2)
              )
            }
          }
      }
      for (i in 0 until calls.length()) {
        val obj = calls.optJSONObject(i) ?: continue
        val number = obj.optString("number", "")
        val date = obj.optLong("date", 0L)
        val type = obj.optInt("type", CallLog.Calls.INCOMING_TYPE)
        val key = normalizePhoneKey(number) + "|" + date + "|" + type
        if (!existing.add(key)) continue
        val values =
          ContentValues().apply {
            put(CallLog.Calls.NUMBER, number)
            put(CallLog.Calls.DATE, date)
            put(CallLog.Calls.DURATION, obj.optLong("duration", 0L))
            put(CallLog.Calls.TYPE, type)
            val name = obj.optString("name", "")
            if (name.isNotEmpty()) put(CallLog.Calls.CACHED_NAME, name)
          }
        context.contentResolver.insert(CallLog.Calls.CONTENT_URI, values)
      }
      true
    } catch (e: Throwable) {
      LogUtils.w(TAG, "Skipping call log restore: %s", e.message)
      false
    }
  }

  /** Exports phone contacts when READ_CONTACTS is granted. */
  private fun backupContactsJson(context: Context): JSONArray? {
    if (!hasPermission(context, Manifest.permission.READ_CONTACTS)) return null
    val byId = LinkedHashMap<Long, Pair<String, LinkedHashSet<String>>>()
    val cols =
      arrayOf(
        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
        ContactsContract.CommonDataKinds.Phone.NUMBER,
      )
    return try {
      context.contentResolver
        .query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, cols, null, null, null)
        ?.use { cursor ->
          while (cursor.moveToNext()) {
            val id = cursor.getLong(0)
            val name = cursor.getString(1) ?: ""
            val number = cursor.getString(2)?.trim() ?: ""
            if (number.isEmpty()) continue
            val entry = byId.getOrPut(id) { name to LinkedHashSet() }
            entry.second.add(number)
          }
        }
      val array = JSONArray()
      for ((name, numbers) in byId.values) {
        val nums = JSONArray()
        for (n in numbers) nums.put(n)
        array.put(JSONObject().put("name", name).put("numbers", nums))
      }
      array
    } catch (e: Throwable) {
      LogUtils.w(TAG, "Skipping contacts backup: %s", e.message)
      null
    }
  }

  /** Restores non-duplicate phone contacts when WRITE_CONTACTS is granted. */
  private fun restoreContactsJson(context: Context, contacts: JSONArray): Boolean {
    if (!hasPermission(context, Manifest.permission.WRITE_CONTACTS)) return false
    val existingNumbers = HashSet<String>()
    return try {
      if (hasPermission(context, Manifest.permission.READ_CONTACTS)) {
        context.contentResolver
          .query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            null,
            null,
            null,
          )
          ?.use { cursor ->
            while (cursor.moveToNext()) {
              val key = normalizePhoneKey(cursor.getString(0))
              if (key.isNotEmpty()) existingNumbers.add(key)
            }
          }
      }
      for (i in 0 until contacts.length()) {
        val obj = contacts.optJSONObject(i) ?: continue
        val name = obj.optString("name", "").trim()
        val numsArr = obj.optJSONArray("numbers") ?: continue
        val toAdd = ArrayList<String>()
        for (j in 0 until numsArr.length()) {
          val n = numsArr.optString(j, "").trim()
          val key = normalizePhoneKey(n)
          if (n.isNotEmpty() && (key.isEmpty() || key !in existingNumbers)) {
            toAdd.add(n)
          }
        }
        if (toAdd.isEmpty()) continue
        val ops = ArrayList<ContentProviderOperation>()
        ops.add(
          ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
            .build()
        )
        if (name.isNotEmpty()) {
          ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
              .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
              .withValue(
                ContactsContract.Data.MIMETYPE,
                ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
              )
              .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
              .build()
          )
        }
        for (n in toAdd) {
          ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
              .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
              .withValue(
                ContactsContract.Data.MIMETYPE,
                ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
              )
              .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, n)
              .withValue(
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
              )
              .build()
          )
          val key = normalizePhoneKey(n)
          if (key.isNotEmpty()) existingNumbers.add(key)
        }
        context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
      }
      true
    } catch (e: Throwable) {
      LogUtils.w(TAG, "Skipping contacts restore: %s", e.message)
      false
    }
  }

}

