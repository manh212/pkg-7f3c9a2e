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
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModel
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager
import com.google.android.accessibility.talkback.aitts.AiVoiceModels
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceModels
import com.google.android.accessibility.talkback.commands.UnifiedCommandBindings
import com.google.android.accessibility.talkback.gesture.CustomMenus
import com.google.android.accessibility.talkback.licensing.ServerAssetVault
import com.google.android.accessibility.talkback.soundthemes.BuiltInSoundThemes
import com.google.android.accessibility.talkback.soundthemes.SoundThemes
import com.google.android.accessibility.utils.output.InternalAiTts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.runBlocking
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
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
 * files and the installed sound themes are in it too, each as a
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
  private const val SETTINGS_PROFILES_KEY = "settingsProfiles"
  private const val INSTALLED_PLUGINS_KEY = "installedPlugins"
  private const val SMS_MESSAGES_KEY = "smsMessages"
  private const val PHONE_CALL_LOGS_KEY = "phoneCallLogs"
  private const val PHONE_CONTACTS_KEY = "phoneContacts"
  private const val AI_CLONED_VOICES_KEY = "aiClonedVoices"
  private const val SERVER_ASSETS_KEY = "serverAssets"
  private const val LOCAL_MODELS_KEY = "localModels"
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
   * about 20 MB on its own; 32 MB covers the sounds and themes a phone
   * realistically holds, with room. Larger would need the file streamed instead of held
   * whole in memory: this design holds the JSON tree, its text and its bytes at once,
   * about five times the file, and the app has no large heap. A backup past the limit
   * fails loudly on export and on import, instead of dropping files to fit it.
   */
  private const val MAX_BYTES = 32 * 1024 * 1024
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

  private val SKIPPED_FILES =
    setOf(
      MigrationFiles.STATE_PREFS,
      "meridian_enrollment",
      "meridian.vps.account",
      "meridian.plugin.vault",
      "meridian.role.notifications",
      "meridian_forum_read_state",
      "meridian_forum_draft",
      "meridian_support_private",
      "launcher_recovery",
      DataSyncManager.PREFS_NAME,
      "mode_rollback",
      "screen_light",
    )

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
   * sound theme drafts and other content, not settings.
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
    var pendingIncludePersonalComms = true
    val create =
      fragment.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
      ) { uri ->
        uri?.let {
          val context = fragment.requireContext().applicationContext
          val includeComms = pendingIncludePersonalComms
          write(
            context,
            it,
            { export(context, includeSecrets = false, includePersonalComms = includeComms) },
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
          val includeComms = pendingIncludePersonalComms
          write(
            context,
            it,
            { export(context, includeSecrets = true, includePersonalComms = includeComms) },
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
    val launchFileExport: (Boolean, Boolean) -> Unit = { includeSecrets, includeComms ->
      pendingIncludePersonalComms = includeComms
      val fileName = if (includeSecrets) PRIVATE_FILE_NAME else FILE_NAME
      val launcher = if (includeSecrets) createPrivate else create
      try {
        launcher.launch(fileName)
      } catch (_: ActivityNotFoundException) {
        exportWithFallback(
          fragment,
          fileName,
          { context ->
            export(context, includeSecrets = includeSecrets, includePersonalComms = includeComms)
          },
          R.string.settings_export_done,
          R.string.settings_export_failed,
        )
      }
    }
    val promptPersonalCommsThenExport: (Boolean) -> Unit = { includeSecrets ->
      val uiContext = fragment.requireContext()
      val appCtx = uiContext.applicationContext
      val hasPersonalComms =
        PluginManager.isInstalled(appCtx, "meridian_sms") ||
          PluginManager.isInstalled(appCtx, "meridian_phone")
      if (!hasPersonalComms) {
        launchFileExport(includeSecrets, false)
      } else {
        A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
          .setTitle(R.string.backup_include_personal_comms_title)
          .setMessage(R.string.backup_include_personal_comms_message)
          .setPositiveButton(R.string.backup_include_personal_comms_yes) { _, _ ->
            launchFileExport(includeSecrets, true)
          }
          .setNeutralButton(R.string.backup_include_personal_comms_no) { _, _ ->
            launchFileExport(includeSecrets, false)
          }
          .setNegativeButton(android.R.string.cancel, null)
          .create()
          .show()
      }
    }
    val promptFullExport: () -> Unit = {
      val uiContext = fragment.requireContext()
      A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
        .setTitle(R.string.backup_include_secrets_title)
        .setMessage(R.string.backup_include_secrets_message)
        .setPositiveButton(R.string.backup_include_secrets_yes) { _, _ ->
          promptPersonalCommsThenExport(true)
        }
        .setNeutralButton(R.string.backup_include_secrets_no) { _, _ ->
          promptPersonalCommsThenExport(false)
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
      val actions = arrayOf(
        uiContext.getString(R.string.backup_action_local_export),
        uiContext.getString(R.string.backup_action_local_import),
        uiContext.getString(R.string.backup_action_online_export),
        uiContext.getString(R.string.backup_action_online_import),
      )
      androidx.appcompat.app.AlertDialog.Builder(uiContext)
        .setTitle(R.string.title_pref_backup_restore_all)
        .setItems(actions) { _, which ->
          when (which) {
            0 -> promptFullExport()
            1 -> launchFullImport()
            2 -> onlineBackupAll(fragment)
            3 -> onlineRestoreAll(fragment)
          }
        }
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
        promptFullRestoreFromJson(fragment, appContext, json)
      }
    }
  }

  private fun promptMergeAndSecretsThenRestore(
    fragment: PreferenceFragmentCompat,
    json: String,
    selected: Set<BackupItem>,
    autoIncludeSecrets: Boolean = false,
  ) {
    val appContext = fragment.requireContext().applicationContext
    val hasMergeableList = selected.any { it.supportsMerge }
    if (hasMergeableList && fragment.isAdded) {
      val uiContext = fragment.requireContext()
      A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
        .setTitle(R.string.backup_merge_mode_title)
        .setMessage(R.string.backup_merge_mode_message)
        .setPositiveButton(R.string.backup_merge_mode_merge) { _, _ ->
          promptSecretsThenRestore(
            fragment,
            json,
            selected,
            mergeListItems = true,
            autoIncludeSecrets = autoIncludeSecrets,
          )
        }
        .setNeutralButton(R.string.backup_merge_mode_replace) { _, _ ->
          promptSecretsThenRestore(
            fragment,
            json,
            selected,
            mergeListItems = false,
            autoIncludeSecrets = autoIncludeSecrets,
          )
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        .show()
    } else {
      promptSecretsThenRestore(
        fragment,
        json,
        selected,
        mergeListItems = false,
        autoIncludeSecrets = autoIncludeSecrets,
      )
    }
  }

  private fun promptSecretsThenRestore(
    fragment: PreferenceFragmentCompat,
    json: String,
    selected: Set<BackupItem>,
    mergeListItems: Boolean,
    autoIncludeSecrets: Boolean = false,
  ) {
    val appContext = fragment.requireContext().applicationContext
    if (autoIncludeSecrets) {
      executeSelectedRestore(
        fragment,
        appContext,
        json,
        selected,
        includeSecrets = true,
        mergeListItems = mergeListItems,
      )
      return
    }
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
      val includePlugins = BackupItem.INSTALLED_PLUGINS in selected
      val missingServer =
        if (imported) {
          findMissingServerItemsInBackup(appContext, json, includePlugins = includePlugins)
        } else {
          emptyList()
        }
      val missingLocalModels =
        if (imported && BackupItem.SETTINGS in selected) {
          findMissingLocalModelsInBackup(appContext, json)
        } else {
          emptyList()
        }
      mainHandler.post {
        toast(
          appContext,
          if (imported) R.string.settings_import_done else R.string.settings_import_failed,
        )
        if (imported && fragment.isAdded) {
          promptPostRestoreDownloads(fragment, missingServer, missingLocalModels, json)
        }
      }
    }
  }

  private fun promptFullRestoreFromJson(
    fragment: PreferenceFragmentCompat,
    appContext: Context,
    json: String,
    autoIncludeSecrets: Boolean = false,
  ) {
    val sections = inspectBackupSections(json)
    if (sections.isEmpty()) {
      toast(appContext, R.string.settings_import_failed)
      return
    }
    if (!fragment.isAdded) {
      executeSelectedRestore(
        fragment,
        appContext,
        json,
        sections.toSet(),
        includeSecrets = autoIncludeSecrets,
        mergeListItems = false,
      )
      return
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
            promptMergeAndSecretsThenRestore(fragment, json, chosen, autoIncludeSecrets = autoIncludeSecrets)
          }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        .show()
    } else {
      promptMergeAndSecretsThenRestore(fragment, json, sections.toSet(), autoIncludeSecrets = autoIncludeSecrets)
    }
  }

  private fun onlineBackupAll(fragment: PreferenceFragmentCompat) {
    if (!fragment.isAdded) return
    val uiContext = fragment.requireContext()
    uploadOnlineSlot(
      fragment,
      CloudBackupClient.SLOT_ALL,
      uiContext.getString(R.string.title_pref_backup_restore_all),
    ) { appContext -> export(appContext, includeSecrets = true) }
  }

  internal fun onlineBackupItem(fragment: PreferenceFragmentCompat, item: BackupItem) {
    if (!fragment.isAdded) return
    val uiContext = fragment.requireContext()
    val itemName = uiContext.getString(item.titleRes)
    uploadOnlineSlot(fragment, CloudBackupClient.slotNameFor(item), itemName) { appContext ->
      exportItem(appContext, item)
    }
  }

  private fun uploadOnlineSlot(
    fragment: PreferenceFragmentCompat,
    slot: String,
    displayName: String,
    exportJson: (Context) -> String,
  ) {
    val appContext = fragment.requireContext().applicationContext
    toast(appContext, R.string.backup_online_uploading)
    ioExecutor.execute {
      try {
        val json = exportJson(appContext)
        val meta = CloudBackupClient.upload(appContext, slot, json)
        val sizeText = formatBackupSize(meta.sizeBytes)
        mainHandler.post {
          Toast.makeText(
              appContext,
              appContext.getString(R.string.backup_online_upload_done, displayName, sizeText),
              Toast.LENGTH_LONG,
            )
            .show()
        }
      } catch (e: Throwable) {
        LogUtils.e(TAG, "Online backup failed for slot %s: %s", slot, e)
        val err = e.message?.takeIf { it.isNotBlank() } ?: "Lỗi kết nối máy chủ."
        mainHandler.post {
          Toast.makeText(
              appContext,
              appContext.getString(R.string.backup_online_upload_failed, err),
              Toast.LENGTH_LONG,
            )
            .show()
        }
      }
    }
  }

  private fun onlineRestoreAll(fragment: PreferenceFragmentCompat) {
    val appContext = fragment.requireContext().applicationContext
    val displayName = appContext.getString(R.string.title_pref_backup_restore_all)
    toast(appContext, R.string.backup_online_checking)
    ioExecutor.execute {
      try {
        val listing = CloudBackupClient.list(appContext)
        val meta =
          listing.findSlot(CloudBackupClient.SLOT_ALL)
            ?: throw CloudBackupClient.NotFoundException("Chưa có bản sao lưu toàn bộ trực tuyến.")
        mainHandler.post {
          if (!fragment.isAdded) return@post
          confirmOnlineRestoreMeta(fragment, displayName, meta, fromAllFallback = false) {
            toast(appContext, R.string.backup_online_downloading)
            ioExecutor.execute {
              try {
                val downloaded = CloudBackupClient.download(appContext, CloudBackupClient.SLOT_ALL)
                mainHandler.post { promptFullRestoreFromJson(fragment, appContext, downloaded.json, autoIncludeSecrets = true) }
              } catch (e: Throwable) {
                LogUtils.e(TAG, "Online restore download failed: %s", e)
                val err = e.message?.takeIf { it.isNotBlank() } ?: "Lỗi kết nối máy chủ."
                mainHandler.post {
                  Toast.makeText(
                      appContext,
                      appContext.getString(R.string.backup_online_restore_failed, err),
                      Toast.LENGTH_LONG,
                    )
                    .show()
                }
              }
            }
          }
        }
      } catch (e: Throwable) {
        LogUtils.e(TAG, "Online restore check failed: %s", e)
        val err = e.message?.takeIf { it.isNotBlank() } ?: "Lỗi kết nối máy chủ."
        mainHandler.post {
          Toast.makeText(
              appContext,
              appContext.getString(R.string.backup_online_restore_failed, err),
              Toast.LENGTH_LONG,
            )
            .show()
        }
      }
    }
  }

  internal fun onlineRestoreItem(
    fragment: PreferenceFragmentCompat,
    item: BackupItem,
    merge: Boolean = false,
  ) {
    val appContext = fragment.requireContext().applicationContext
    val itemName = appContext.getString(item.titleRes)
    val slot = CloudBackupClient.slotNameFor(item)
    toast(appContext, R.string.backup_online_checking)
    ioExecutor.execute {
      try {
        val listing = CloudBackupClient.list(appContext)
        val ownMeta = listing.findSlot(slot)
        val fallbackMeta = if (ownMeta == null) listing.findSlot(CloudBackupClient.SLOT_ALL) else null
        val targetMeta =
          ownMeta
            ?: fallbackMeta
            ?: throw CloudBackupClient.NotFoundException("Chưa có bản sao lưu trực tuyến cho mục này.")
        val fromAll = ownMeta == null
        mainHandler.post {
          if (!fragment.isAdded) return@post
          confirmOnlineRestoreMeta(fragment, itemName, targetMeta, fromAllFallback = fromAll) {
            toast(appContext, R.string.backup_online_downloading)
            ioExecutor.execute {
              try {
                val downloaded = CloudBackupClient.download(appContext, targetMeta.slot)
                val ok = importItem(appContext, downloaded.json, item, merge = merge)
                val missingServer =
                  if (ok && item == BackupItem.INSTALLED_PLUGINS) {
                    findMissingServerItemsInBackup(appContext, downloaded.json, includePlugins = true)
                  } else {
                    emptyList()
                  }
                mainHandler.post {
                  if (!ok) {
                    toast(appContext, R.string.backup_item_import_failed, itemName)
                  } else if (item == BackupItem.INSTALLED_PLUGINS) {
                    if (missingServer.isEmpty()) {
                      toast(appContext, R.string.backup_reinstall_plugins_all_installed)
                    } else if (fragment.isAdded) {
                      promptPostRestoreDownloads(fragment, missingServer, emptyList(), downloaded.json)
                    }
                  } else {
                    toast(appContext, R.string.backup_item_import_done, itemName)
                  }
                }
              } catch (e: Throwable) {
                LogUtils.e(TAG, "Online item restore failed for %s: %s", slot, e)
                val err = e.message?.takeIf { it.isNotBlank() } ?: "Lỗi kết nối máy chủ."
                mainHandler.post {
                  Toast.makeText(
                      appContext,
                      appContext.getString(R.string.backup_online_restore_failed, err),
                      Toast.LENGTH_LONG,
                    )
                    .show()
                }
              }
            }
          }
        }
      } catch (e: Throwable) {
        LogUtils.e(TAG, "Online item restore check failed for %s: %s", slot, e)
        val err = e.message?.takeIf { it.isNotBlank() } ?: "Lỗi kết nối máy chủ."
        mainHandler.post {
          Toast.makeText(
              appContext,
              appContext.getString(R.string.backup_online_restore_failed, err),
              Toast.LENGTH_LONG,
            )
            .show()
        }
      }
    }
  }

  private fun confirmOnlineRestoreMeta(
    fragment: PreferenceFragmentCompat,
    displayName: String,
    meta: CloudBackupClient.BackupSlotMeta,
    fromAllFallback: Boolean,
    onConfirm: () -> Unit,
  ) {
    if (!fragment.isAdded) return
    val uiContext = fragment.requireContext()
    val device =
      meta.deviceLabel.ifBlank { uiContext.getString(R.string.backup_online_device_unknown) }
    val timeText = formatBackupTime(meta.updatedAt)
    val sizeText = formatBackupSize(meta.sizeBytes)
    val msgRes =
      if (fromAllFallback) {
        R.string.backup_online_restore_confirm_from_all_message
      } else {
        R.string.backup_online_restore_confirm_message
      }
    A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
      .setTitle(uiContext.getString(R.string.backup_online_restore_confirm_title, displayName))
      .setMessage(uiContext.getString(msgRes, device, timeText, sizeText))
      .setPositiveButton(R.string.backup_online_restore_action) { _, _ -> onConfirm() }
      .setNegativeButton(android.R.string.cancel, null)
      .create()
      .show()
  }

  private fun formatBackupSize(bytes: Long): String =
    when {
      bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
      bytes >= 1024L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
      else -> "$bytes B"
    }

  private fun formatBackupTime(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return ""
    return SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.getDefault()).format(Date(epochSeconds * 1000L))
  }

  sealed interface RestorableServerItem {
    val label: String

    data class Plugin(val id: String, override val label: String) : RestorableServerItem
    data class AiVoiceTier(val quality: Int, override val label: String) : RestorableServerItem
    data class AiCloneAux(override val label: String) : RestorableServerItem
    data class AssistantVoice(override val label: String) : RestorableServerItem
    data class VaultPack(
      val category: String,
      val fileName: String,
      val feature: String,
      override val label: String,
    ) : RestorableServerItem
  }

  private fun promptPostRestoreDownloads(
    fragment: PreferenceFragmentCompat,
    missingServer: List<RestorableServerItem>,
    missingLocalModels: List<LocalModel>,
    backupJson: String?,
  ) {
    if (!fragment.isAdded) return
    if (missingServer.isEmpty()) {
      promptMissingLocalModels(fragment, missingLocalModels)
      return
    }
    val uiContext = fragment.requireContext()
    val displayList = missingServer.joinToString("\n") { "• ${it.label}" }
    A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
      .setTitle(R.string.backup_reinstall_bundle_title)
      .setMessage(
        uiContext.getString(
          R.string.backup_reinstall_bundle_message,
          missingServer.size,
          displayList,
        )
      )
      .setPositiveButton(R.string.backup_reinstall_plugins_yes) { _, _ ->
        runServerBundleInstall(fragment, missingServer, missingLocalModels, backupJson)
      }
      .setNegativeButton(R.string.backup_reinstall_plugins_no) { _, _ ->
        promptMissingLocalModels(fragment, missingLocalModels)
      }
      .create()
      .show()
  }

  private fun runServerBundleInstall(
    fragment: PreferenceFragmentCompat,
    items: List<RestorableServerItem>,
    missingLocalModels: List<LocalModel>,
    backupJson: String?,
  ) {
    val appContext = fragment.requireContext().applicationContext
    val total = items.size
    ioExecutor.execute {
      val failed = ArrayList<RestorableServerItem>()
      var installed = 0
      var pluginsInstalled = 0
      val catalog =
        if (items.any { it is RestorableServerItem.Plugin }) {
          runCatching { KeyboardCatalog(appContext).fetchAll() }.getOrElse { emptyMap() }
        } else {
          emptyMap()
        }
      items.forEachIndexed { index, item ->
        com.google.android.accessibility.talkback.preference.PreferencesActivityUtils.announceText(
          appContext.getString(
            R.string.backup_reinstall_bundle_progress,
            index + 1,
            total,
            item.label,
          ),
          appContext,
        )
        val ok =
          try {
            when (item) {
              is RestorableServerItem.Plugin -> {
                val release = catalog[item.id]
                if (release == null) {
                  false
                } else {
                  KeyboardStore.installPluginBlocking(appContext, release)
                  pluginsInstalled++
                  true
                }
              }
              is RestorableServerItem.AiVoiceTier -> {
                val modelId = AiVoiceModels.modelIdForQuality(item.quality)
                runBlocking { TurboLocalTtsBridge.downloadRemoteModel(appContext, modelId) {} }
                AiVoiceModels.isQualityInstalled(appContext, item.quality)
              }
              is RestorableServerItem.AiCloneAux -> {
                runBlocking { TurboLocalTtsBridge.downloadCloneAuxiliary(appContext) {} }
                TurboLocalTtsBridge.isCloneAuxiliaryInstalled(appContext)
              }
              is RestorableServerItem.AssistantVoice -> {
                val manager = AssistantVoiceModels.get(appContext)
                if (!manager.isDeviceSupported()) {
                  false
                } else {
                  manager.startDownload(useForegroundService = true)
                  true
                }
              }
              is RestorableServerItem.VaultPack -> {
                ServerAssetVault.downloadToVault(
                  appContext,
                  item.category,
                  item.fileName,
                  item.feature,
                )
                if (item.category == "sound_themes" && item.fileName.endsWith(".zip")) {
                  val themeId = item.fileName.removeSuffix(".zip")
                  if (BuiltInSoundThemes.contains(themeId)) {
                    runCatching { BuiltInSoundThemes.directory(appContext, themeId) }
                  }
                }
                true
              }
            }
          } catch (e: Throwable) {
            LogUtils.e(TAG, "Failed to install server item %s: %s", item.label, e)
            false
          }
        if (ok) {
          installed++
        } else {
          failed += item
        }
      }
      if (pluginsInstalled > 0 && backupJson != null) {
        reapplyPluginStateAfterReinstall(appContext, backupJson)
      }
      com.google.android.accessibility.talkback.preference.PreferencesActivityUtils.announceText(
        appContext.getString(R.string.backup_reinstall_bundle_done, installed, total),
        appContext,
      )
      mainHandler.post {
        if (!fragment.isAdded) return@post
        if (failed.isNotEmpty()) {
          val uiContext = fragment.requireContext()
          val failedList = failed.joinToString("\n") { "• ${it.label}" }
          A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
            .setTitle(R.string.backup_reinstall_bundle_retry_title)
            .setMessage(
              uiContext.getString(
                R.string.backup_reinstall_bundle_retry_message,
                installed,
                total,
                failed.size,
                failedList,
              )
            )
            .setPositiveButton(R.string.backup_reinstall_bundle_retry_yes) { _, _ ->
              runServerBundleInstall(fragment, failed, missingLocalModels, backupJson)
            }
            .setNegativeButton(R.string.backup_reinstall_plugins_no) { _, _ ->
              promptMissingLocalModels(fragment, missingLocalModels)
            }
            .create()
            .show()
        } else {
          promptMissingLocalModels(fragment, missingLocalModels)
        }
      }
    }
  }

  private fun promptMissingLocalModels(
    fragment: PreferenceFragmentCompat,
    missingModels: List<LocalModel>,
  ) {
    if (!fragment.isAdded || missingModels.isEmpty()) return
    val uiContext = fragment.requireContext()
    val appContext = uiContext.applicationContext
    val displayList =
      missingModels.joinToString("\n") { model ->
        "• ${model.name} (${formatBackupSize(model.sizeBytes)})"
      }
    A11yAlertDialogWrapper.materialDialogBuilder(uiContext, fragment.parentFragmentManager)
      .setTitle(R.string.backup_reinstall_local_models_title)
      .setMessage(
        uiContext.getString(
          R.string.backup_reinstall_local_models_message,
          missingModels.size,
          displayList,
        )
      )
      .setPositiveButton(R.string.backup_reinstall_local_models_yes) { _, _ ->
        val manager = LocalModelManager.get(appContext)
        missingModels.firstOrNull()?.let { manager.startDownload(it) }
        Toast.makeText(
            appContext,
            appContext.getString(R.string.backup_reinstall_local_models_started, missingModels.size),
            Toast.LENGTH_LONG,
          )
          .show()
      }
      .setNegativeButton(R.string.backup_reinstall_plugins_no, null)
      .create()
      .show()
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
          com.google.android.accessibility.talkback.preference.PreferencesActivityUtils.announceText(
            appContext.getString(
              R.string.backup_reinstall_plugins_done,
              installedCount,
              totalCount,
            ),
            appContext,
          )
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
  fun export(
    context: Context,
    includeSecrets: Boolean = false,
    includePersonalComms: Boolean = true,
  ): String {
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
    if (includePersonalComms) {
      if (PluginManager.isInstalled(context, "meridian_sms")) {
        backupSmsMessagesJson(context)?.let { root.put(SMS_MESSAGES_KEY, it) }
      }
      if (PluginManager.isInstalled(context, "meridian_phone")) {
        backupCallLogsJson(context)?.let { root.put(PHONE_CALL_LOGS_KEY, it) }
        backupContactsJson(context)?.let { root.put(PHONE_CONTACTS_KEY, it) }
      }
    }
    backupAiClonedVoicesJson(context)?.let { root.put(AI_CLONED_VOICES_KEY, it) }
    backupServerAssetsManifest(context)?.let { root.put(SERVER_ASSETS_KEY, it) }
    backupLocalModelsManifest(context)?.let { root.put(LOCAL_MODELS_KEY, it) }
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
        backupAiClonedVoicesJson(context)?.let { root.put(AI_CLONED_VOICES_KEY, it) }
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
        if (isScriptPrefsFile(file)) continue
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
        if (isScriptPrefsFile(file)) continue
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
      reapplyPluginStateAfterReinstall(context, backupJson)
    }
    return installed to pluginIds.size
  }

  internal fun reapplyPluginStateAfterReinstall(context: Context, backupJson: String) {
    try {
      val root = JSONObject(backupJson)
      val files = root.optJSONObject("files") ?: return
      if (files.length() == 0) return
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
      val deviceFiles = files.optJSONObject(DEVICE)
      val defaultValues = deviceFiles?.optJSONObject(DEFAULT_PREFS)
      if (defaultValues != null) {
        val mainPrefs = SharedPreferencesUtils.getSharedPreferences(context)
        val editor = mainPrefs.edit()
        var changed = false
        for (key in defaultValues.keys()) {
          if (isLeftOut(context, defaultName(context), key, forProfile = false, includeSecrets = false)) {
            continue
          }
          val decoded = decode(defaultValues.optJSONObject(key)) ?: continue
          if (key == UnifiedCommandBindings.PREF_PINNED_MERIDIAN_MENU_COMMANDS && decoded is Set<*>) {
            @Suppress("UNCHECKED_CAST")
            editor.putStringSet(key, decoded as Set<String>)
            changed = true
          } else if (key == CustomMenus.PREF_KEY && decoded is String) {
            editor.putString(key, decoded)
            changed = true
          } else if (decoded is String && !PluginStateCleaner.isUninstalledPluginCommand(context, decoded)) {
            val isPluginBinding =
              decoded.startsWith("plugin:") ||
                decoded.startsWith("open_plugin:") ||
                decoded.startsWith("launcher_")
            if (isPluginBinding && !mainPrefs.contains(key)) {
              editor.putString(key, decoded)
              changed = true
            }
          }
        }
        if (changed) {
          editor.commit()
        }
      }
      val shortcutValues =
        deviceFiles?.optJSONObject("meridian_command_shortcuts")
          ?: files.optJSONObject(CREDENTIAL)?.optJSONObject("meridian_command_shortcuts")
      if (shortcutValues != null && shortcutValues.length() > 0) {
        val shortcutPrefs = SharedPreferencesUtils.getSharedPreferences(context, "meridian_command_shortcuts")
        val editor = shortcutPrefs.edit()
        var changed = false
        for (key in shortcutValues.keys()) {
          val decoded = decode(shortcutValues.optJSONObject(key))
          if (decoded is String) {
            editor.putString(key, decoded)
            changed = true
          }
        }
        if (changed) {
          editor.commit()
        }
      }
      PluginStateCleaner.pruneUninstalled(context)
    } catch (e: Throwable) {
      LogUtils.w(TAG, "Failed to re-apply plugin settings after reinstall: %s", e)
    }
  }

  private fun backupAiClonedVoicesJson(context: Context): JSONArray? {
    if (!UserManagerCompat.isUserUnlocked(context)) return null
    return runCatching {
        val arr = JSONArray(TurboLocalTtsBridge.backupClonedVoicesJson(context))
        if (arr.length() > 0) arr else null
      }
      .getOrNull()
  }

  private fun backupServerAssetsManifest(context: Context): JSONObject? {
    if (!UserManagerCompat.isUserUnlocked(context)) return null
    val manifest = JSONObject()
    val tiers = JSONArray()
    for (q in listOf(InternalAiTts.QUALITY_LOW, InternalAiTts.QUALITY_HIGH)) {
      if (runCatching { AiVoiceModels.isQualityInstalled(context, q) }.getOrDefault(false)) {
        tiers.put(q)
      }
    }
    if (tiers.length() > 0) {
      manifest.put("aiVoiceTiers", tiers)
    }
    if (runCatching { TurboLocalTtsBridge.isCloneAuxiliaryInstalled(context) }.getOrDefault(false)) {
      manifest.put("aiCloneAux", true)
    }
    if (runCatching { AssistantVoiceModels.get(context).isInstalled() }.getOrDefault(false)) {
      manifest.put("assistantVoice", true)
    }
    val seenPacks = HashSet<String>()
    val vaultPacks = JSONArray()
    for (pair in ServerAssetVault.listCachedPacks(context)) {
      if (pair.size < 2) continue
      val key = "${pair[0]}/${pair[1]}"
      if (seenPacks.add(key)) {
        vaultPacks.put(JSONObject().put("category", pair[0]).put("file", pair[1]))
      }
    }
    for (id in BuiltInSoundThemes.ids) {
      if (id == BuiltInSoundThemes.DEFAULT) continue
      if (runCatching { BuiltInSoundThemes.isLocallyAvailable(context, id) }.getOrDefault(false)) {
        val fileName = "$id.zip"
        val key = "sound_themes/$fileName"
        if (seenPacks.add(key)) {
          vaultPacks.put(JSONObject().put("category", "sound_themes").put("file", fileName))
        }
      }
    }
    if (vaultPacks.length() > 0) {
      manifest.put("vaultPacks", vaultPacks)
    }
    return if (manifest.length() > 0) manifest else null
  }

  private fun backupLocalModelsManifest(context: Context): JSONArray? {
    if (!UserManagerCompat.isUserUnlocked(context)) return null
    return runCatching {
        val models = LocalModelManager.get(context).store.installedModels()
        if (models.isEmpty()) return null
        val arr = JSONArray()
        for (m in models) {
          arr.put(JSONObject().put("id", m.id).put("name", m.name))
        }
        arr
      }
      .getOrNull()
  }

  fun findMissingServerItemsInBackup(
    context: Context,
    json: String,
    includePlugins: Boolean = true,
  ): List<RestorableServerItem> {
    val result = ArrayList<RestorableServerItem>()
    if (includePlugins) {
      for ((id, name) in findMissingPluginsInBackup(context, json)) {
        result += RestorableServerItem.Plugin(id, name)
      }
    }
    val root = runCatching { JSONObject(json) }.getOrNull() ?: return result
    val assets = root.optJSONObject(SERVER_ASSETS_KEY) ?: return result
    val tiers = assets.optJSONArray("aiVoiceTiers")
    if (tiers != null) {
      val seenTiers = HashSet<Int>()
      for (i in 0 until tiers.length()) {
        val rawQ = tiers.optInt(i, -1)
        if (rawQ !in 0..2) continue
        val q = InternalAiTts.clampQuality(rawQ)
        if (!seenTiers.add(q)) continue
        if (!runCatching { AiVoiceModels.isQualityInstalled(context, q) }.getOrDefault(false)) {
          val label =
            if (q == InternalAiTts.QUALITY_HIGH) {
              "Giọng nói AI (Chất lượng cao)"
            } else {
              "Giọng nói AI (Chất lượng bình thường)"
            }
          result += RestorableServerItem.AiVoiceTier(q, label)
        }
      }
    }
    if (assets.optBoolean("aiCloneAux", false) &&
      !runCatching { TurboLocalTtsBridge.isCloneAuxiliaryInstalled(context) }.getOrDefault(false)
    ) {
      result += RestorableServerItem.AiCloneAux("Dữ liệu nhân bản giọng nói AI")
    }
    if (assets.optBoolean("assistantVoice", false) &&
      runCatching {
        val mgr = AssistantVoiceModels.get(context)
        mgr.isDeviceSupported() && !mgr.isInstalled()
      }.getOrDefault(false)
    ) {
      result += RestorableServerItem.AssistantVoice("Giọng nói trợ lý ngoại tuyến")
    }
    val packs = assets.optJSONArray("vaultPacks")
    if (packs != null) {
      val seenPacks = HashSet<String>()
      for (i in 0 until packs.length()) {
        val entry = packs.optJSONObject(i) ?: continue
        val category = entry.optString("category", "").trim()
        val fileName = entry.optString("file", "").trim()
        val feature = ServerAssetVault.featureForCategory(category)
        if (category.isEmpty() || fileName.isEmpty() || feature.isEmpty()) continue
        if (!seenPacks.add("$category/$fileName")) continue
        val alreadyLocal =
          if (category == "sound_themes" && fileName.endsWith(".zip")) {
            val id = fileName.removeSuffix(".zip")
            BuiltInSoundThemes.contains(id) && BuiltInSoundThemes.isLocallyAvailable(context, id)
          } else {
            ServerAssetVault.isCached(context, category, fileName)
          }
        if (!alreadyLocal) {
          result += RestorableServerItem.VaultPack(category, fileName, feature, labelForVaultPack(category, fileName))
        }
      }
    }
    return result
  }

  fun findMissingLocalModelsInBackup(context: Context, json: String): List<LocalModel> {
    val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
    val arr = root.optJSONArray(LOCAL_MODELS_KEY) ?: return emptyList()
    val store = runCatching { LocalModelManager.get(context).store }.getOrNull() ?: return emptyList()
    val missing = ArrayList<LocalModel>()
    val seen = HashSet<String>()
    for (i in 0 until arr.length()) {
      val id = arr.optJSONObject(i)?.optString("id", "")?.trim().orEmpty()
      if (id.isEmpty() || !seen.add(id)) continue
      val model = LocalModel.entries.firstOrNull { it.id == id } ?: continue
      if (!store.isInstalled(model)) {
        missing += model
      }
    }
    return missing
  }

  private fun labelForVaultPack(category: String, fileName: String): String =
    when (category) {
      "sound_themes" -> {
        val id = fileName.removeSuffix(".zip")
        "Chủ đề âm thanh: ${BuiltInSoundThemes.fallbackName(id)}"
      }
      "brir" -> "Phòng âm thanh 3D (${fileName.substringBeforeLast('.')})"
      "native_libs" -> "Thư viện nhận dạng văn bản OCR"
      "assistant_voice" -> "Dữ liệu giọng nói trợ lý"
      "aitts" -> "Dữ liệu giọng đọc AI"
      "models" -> "Tài nguyên trợ lý (${fileName.substringBeforeLast('.')})"
      else -> "$category/$fileName"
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
    if (restoreSettings) {
      root.optJSONArray(AI_CLONED_VOICES_KEY)?.let {
        filtered.put(AI_CLONED_VOICES_KEY, it)
        addedAny = true
      }
    }
    if (!addedAny) return false
    val ok =
      if (restoreSettings) {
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
    if (ok && !restoreSettings) {
      if (BackupItem.PLUGIN_SMS in items) {
        importPrefSubsetItem(context, root, BackupItem.PLUGIN_SMS, merge = mergeListItems)
      }
      if (BackupItem.PLUGIN_PHONE in items) {
        importPrefSubsetItem(context, root, BackupItem.PLUGIN_PHONE, merge = mergeListItems)
      }
    }
    return ok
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
        root.optJSONArray(AI_CLONED_VOICES_KEY)?.let { single.put(AI_CLONED_VOICES_KEY, it) }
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
    var settingsProfiles: JSONArray? = null
    var installedPlugins: JSONArray? = null
    var smsMessages: JSONArray? = null
    var phoneCallLogs: JSONArray? = null
    var phoneContacts: JSONArray? = null
    var aiClonedVoices: JSONArray? = null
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
        if (root.has(AI_CLONED_VOICES_KEY) && !root.isNull(AI_CLONED_VOICES_KEY)) {
          aiClonedVoices = root.optJSONArray(AI_CLONED_VOICES_KEY) ?: return false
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
    if (aiClonedVoices != null && aiClonedVoices.length() > 0) {
      if (!TurboLocalTtsBridge.restoreClonedVoicesJson(context, aiClonedVoices.toString(), merge = mergeListItems)) {
        return false
      }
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
    name in SKIPPED_FILES || name.startsWith("forum_alerts_") || isScriptPrefsFile(name) || LIBRARY_PREFIXES.any { name.startsWith(it) }

  private fun isScriptPrefsFile(name: String) =
    name == "backtalk_scripts" || name == "script_sources" || name.startsWith("backtalk_script_")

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
    val text = if (arg == null) context.getString(message) else context.getString(message, arg)
    com.google.android.accessibility.talkback.preference.PreferencesActivityUtils.announceText(
      text,
      context,
    )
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

