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
import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.KeyboardModule
import com.google.android.accessibility.talkback.appstore.MeridianLauncherIntegration
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.appstore.VnspeakIntegration
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper

/**
 * One thing the Backup screen can back up and restore on its own. Section-based items hold
 * top-level JSON sections in the full backup format; preference-subset items filter matching
 * keys inside the "files" preference tree so they can be exported or restored independently
 * from either a per-item file or a full backup. Optional plugin and keyboard module items only
 * appear on the Backup screen when that module or plugin is installed.
 */
enum class BackupItem(
  /** The row's preference key, as a string resource like the other backup rows. */
  @StringRes val keyRes: Int,
  /** The row's title, and the item's name in the done and failed messages. */
  @StringRes val titleRes: Int,
  /** The file name the system file picker offers for this item's backup. */
  val fileName: String,
  /** True when this item is a filtered subset of preference keys inside "files". */
  val isPrefSubset: Boolean = false,
  /** True when restoring this item supports merging into existing list data instead of replacing. */
  val supportsMerge: Boolean = false,
  /** True when this item holds secret credentials such as API keys. */
  val containsSecrets: Boolean = false,
  /** Whether this item should be shown on the Backup screen for the current install. */
  val isAvailable: (Context) -> Boolean = { true },
) {
  SETTINGS(
    R.string.pref_backup_item_settings_key,
    R.string.backup_item_settings,
    "meridian-settings-only.json",
  ),
  EDITOR_DOCUMENTS(
    R.string.pref_backup_item_editor_documents_key,
    R.string.backup_item_editor_documents,
    "meridian-editor-documents.json",
  ),
  CUSTOM_LABELS(
    R.string.pref_backup_item_custom_labels_key,
    R.string.backup_item_custom_labels,
    "meridian-custom-labels.json",
    supportsMerge = true,
  ),
  CLIPBOARD_HISTORY(
    R.string.pref_backup_item_clipboard_history_key,
    R.string.backup_item_clipboard_history,
    "meridian-clipboard-history.json",
    supportsMerge = true,
  ),
  FAVORITE_TEXTS(
    R.string.pref_backup_item_favorite_texts_key,
    R.string.backup_item_favorite_texts,
    "meridian-favorite-texts.json",
    supportsMerge = true,
  ),
  TIMER_SOUNDS(
    R.string.pref_backup_item_timer_sounds_key,
    R.string.backup_item_timer_sounds,
    "meridian-timer-sounds.json",
  ),
  KEY_SOUNDS(
    R.string.pref_backup_item_key_sounds_key,
    R.string.backup_item_key_sounds,
    "meridian-key-sounds.json",
    isAvailable = { ctx -> KeyboardModule.VIETNAMESE.isInstalled(ctx) },
  ),
  SOUND_THEMES(
    R.string.pref_backup_item_sound_themes_key,
    R.string.backup_item_sound_themes,
    "meridian-sound-themes.json",
    supportsMerge = true,
  ),
  SETTINGS_PROFILES(
    R.string.pref_backup_item_settings_profiles_key,
    R.string.backup_item_settings_profiles,
    "meridian-settings-profiles.json",
  ),
  INSTALLED_PLUGINS(
    R.string.pref_backup_item_installed_plugins_key,
    R.string.backup_item_installed_plugins,
    "meridian-installed-plugins.json",
  ),
  API_KEYS(
    R.string.pref_backup_item_api_keys_key,
    R.string.backup_item_api_keys,
    "meridian-api-keys.json",
    isPrefSubset = true,
    containsSecrets = true,
  ),
  GESTURES(
    R.string.pref_backup_item_gestures_key,
    R.string.backup_item_gestures,
    "meridian-gestures.json",
    isPrefSubset = true,
  ),
  GESTURE_PROFILES(
    R.string.pref_backup_item_gesture_profiles_key,
    R.string.backup_item_gesture_profiles,
    "meridian-gesture-profiles.json",
    isPrefSubset = true,
  ),
  VOICE_PROFILES(
    R.string.pref_backup_item_voice_profiles_key,
    R.string.backup_item_voice_profiles,
    "meridian-voice-profiles.json",
    isPrefSubset = true,
  ),
  SPEECH_DICTIONARY(
    R.string.pref_backup_item_speech_dictionary_key,
    R.string.backup_item_speech_dictionary,
    "meridian-speech-dictionary.json",
    isPrefSubset = true,
    supportsMerge = true,
  ),
  KEYBOARD_SHORTCUTS(
    R.string.pref_backup_item_keyboard_shortcuts_key,
    R.string.backup_item_keyboard_shortcuts,
    "meridian-keyboard-shortcuts.json",
    isPrefSubset = true,
  ),
  NOTIFICATION_RULES(
    R.string.pref_backup_item_notification_rules_key,
    R.string.backup_item_notification_rules,
    "meridian-notification-rules.json",
    isPrefSubset = true,
  ),
  VOICE_COMMANDS(
    R.string.pref_backup_item_voice_commands_key,
    R.string.backup_item_voice_commands,
    "meridian-voice-commands.json",
    isPrefSubset = true,
  ),
  CUSTOM_MENUS(
    R.string.pref_backup_item_custom_menus_key,
    R.string.backup_item_custom_menus,
    "meridian-custom-menus.json",
    isPrefSubset = true,
  ),
  DIRECT_TOUCH(
    R.string.pref_backup_item_direct_touch_key,
    R.string.backup_item_direct_touch,
    "meridian-direct-touch.json",
    isPrefSubset = true,
  ),
  BRAILLE_KEYBOARD(
    R.string.pref_backup_item_braille_keyboard_key,
    R.string.backup_item_braille_keyboard,
    "meridian-braille-keyboard.json",
    isPrefSubset = true,
    isAvailable = { ctx -> KeyboardModule.BRAILLE.isInstalled(ctx) },
  ),
  VIETNAMESE_KEYBOARD(
    R.string.pref_backup_item_vietnamese_keyboard_key,
    R.string.backup_item_vietnamese_keyboard,
    "meridian-vietnamese-keyboard.json",
    isPrefSubset = true,
    isAvailable = { ctx -> KeyboardModule.VIETNAMESE.isInstalled(ctx) },
  ),
  PLUGIN_LAUNCHER(
    R.string.pref_backup_item_plugin_launcher_key,
    R.string.backup_item_plugin_launcher,
    "meridian-plugin-launcher.json",
    isPrefSubset = true,
    isAvailable = { ctx -> MeridianLauncherIntegration.isAvailable(ctx) },
  ),
  PLUGIN_VNSPEAK(
    R.string.pref_backup_item_plugin_vnspeak_key,
    R.string.backup_item_plugin_vnspeak,
    "meridian-plugin-vnspeak.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, VnspeakIntegration.PLUGIN_ID) },
  ),
  PLUGIN_RADIO(
    R.string.pref_backup_item_plugin_radio_key,
    R.string.backup_item_plugin_radio,
    "meridian-plugin-radio.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "meridian_radio") },
  ),
  PLUGIN_MUSIC(
    R.string.pref_backup_item_plugin_music_key,
    R.string.backup_item_plugin_music,
    "meridian-plugin-music.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "meridian_music") },
  ),
  PLUGIN_PHONE(
    R.string.pref_backup_item_plugin_phone_key,
    R.string.backup_item_plugin_phone,
    "meridian-plugin-phone.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "meridian_phone") },
  ),
  PLUGIN_SMS(
    R.string.pref_backup_item_plugin_sms_key,
    R.string.backup_item_plugin_sms,
    "meridian-plugin-sms.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "meridian_sms") },
  ),
  PLUGIN_FILE_MANAGER(
    R.string.pref_backup_item_plugin_file_manager_key,
    R.string.backup_item_plugin_file_manager,
    "meridian-plugin-file-manager.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "meridian_file_manager") },
  ),
  PLUGIN_RECORDER(
    R.string.pref_backup_item_plugin_recorder_key,
    R.string.backup_item_plugin_recorder,
    "meridian-plugin-recorder.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "meridian_recorder") },
  ),
  PLUGIN_DOCBAO(
    R.string.pref_backup_item_plugin_docbao_key,
    R.string.backup_item_plugin_docbao,
    "meridian-plugin-docbao.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "meridian_docbao") },
  ),
  PLUGIN_LYRICS(
    R.string.pref_backup_item_plugin_lyrics_key,
    R.string.backup_item_plugin_lyrics,
    "meridian-plugin-lyrics.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "meridian_lyrics") },
  ),
  PLUGIN_STUDIO(
    R.string.pref_backup_item_plugin_studio_key,
    R.string.backup_item_plugin_studio,
    "meridian-plugin-studio.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "meridian_instrumental") },
  ),
  PLUGIN_CALCULATOR(
    R.string.pref_backup_item_plugin_calculator_key,
    R.string.backup_item_plugin_calculator,
    "meridian-plugin-calculator.json",
    isPrefSubset = true,
    isAvailable = { ctx -> PluginManager.isInstalled(ctx, "casio_calculator") },
  ),
}

/**
 * The per-item rows of the Backup screen. Each row opens a dialog with "Sao lưu <mục>" and
 * "Khôi phục <mục>" so each item can be backed up or restored independently without redirecting
 * to another settings screen. Optional keyboard and plugin rows are hidden unless installed.
 */
object BackupItems {
  /** Sets up one row per [BackupItem] in the Backup screen. */
  @JvmStatic
  fun setUpPreferences(fragment: PreferenceFragmentCompat) {
    // Watches have no file picker.
    val wear = FormFactorUtils.isAndroidWear()
    val appContext = fragment.requireContext().applicationContext
    for (item in BackupItem.entries) {
      val row =
        fragment.findPreference<Preference>(fragment.getString(item.keyRes)) ?: continue
      if (wear || !item.isAvailable(appContext)) {
        row.parent?.removePreference(row)
        continue
      }
      var pendingMerge = false
      val create =
        fragment.registerForActivityResult(
          ActivityResultContracts.CreateDocument("application/json")
        ) { uri ->
          uri?.let {
            SettingsBackup.writeItem(fragment.requireContext().applicationContext, it, item)
          }
        }
      val open =
        fragment.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
          uri?.let {
            SettingsBackup.readItem(
              fragment,
              it,
              item,
              merge = pendingMerge,
            )
          }
        }
      val getContent =
        fragment.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
          uri?.let {
            SettingsBackup.readItem(
              fragment,
              it,
              item,
              merge = pendingMerge,
            )
          }
        }
      row.setOnPreferenceClickListener {
        val context = fragment.requireContext()
        val itemName = context.getString(item.titleRes)
        val actions = arrayOf(
          context.getString(R.string.backup_action_local_export),
          context.getString(R.string.backup_action_local_import),
          context.getString(R.string.backup_action_online_export),
          context.getString(R.string.backup_action_online_import),
        )
        androidx.appcompat.app.AlertDialog.Builder(context)
          .setTitle(itemName)
          .setItems(actions) { _, which ->
            when (which) {
              0 -> confirmSecretsIfNeeded(fragment, item) { launchExport(fragment, item, create) }
              1 -> chooseMergeIfNeeded(fragment, item) { merge ->
                pendingMerge = merge
                launchImport(fragment, item, open, getContent, merge = merge)
              }
              2 -> confirmSecretsIfNeeded(fragment, item) {
                SettingsBackup.onlineBackupItem(fragment, item)
              }
              3 -> chooseMergeIfNeeded(fragment, item) { merge ->
                SettingsBackup.onlineRestoreItem(fragment, item, merge = merge)
              }
            }
          }
          .setNegativeButton(android.R.string.cancel, null)
          .create()
          .show()
        true
      }
    }
  }

  private fun confirmSecretsIfNeeded(
    fragment: PreferenceFragmentCompat,
    item: BackupItem,
    proceed: () -> Unit,
  ) {
    if (!item.containsSecrets) {
      proceed()
      return
    }
    val context = fragment.requireContext()
    A11yAlertDialogWrapper.materialDialogBuilder(context, fragment.parentFragmentManager)
      .setTitle(R.string.backup_api_keys_export_warning_title)
      .setMessage(R.string.backup_api_keys_export_warning_message)
      .setPositiveButton(R.string.backup_item_export_action) { _, _ -> proceed() }
      .setNegativeButton(android.R.string.cancel, null)
      .create()
      .show()
  }

  private fun chooseMergeIfNeeded(
    fragment: PreferenceFragmentCompat,
    item: BackupItem,
    proceed: (Boolean) -> Unit,
  ) {
    if (!item.supportsMerge) {
      proceed(false)
      return
    }
    val context = fragment.requireContext()
    A11yAlertDialogWrapper.materialDialogBuilder(context, fragment.parentFragmentManager)
      .setTitle(R.string.backup_merge_mode_title)
      .setMessage(R.string.backup_merge_mode_message)
      .setPositiveButton(R.string.backup_merge_mode_merge) { _, _ -> proceed(true) }
      .setNeutralButton(R.string.backup_merge_mode_replace) { _, _ -> proceed(false) }
      .setNegativeButton(android.R.string.cancel, null)
      .create()
      .show()
  }

  private fun launchExport(
    fragment: PreferenceFragmentCompat,
    item: BackupItem,
    create: ActivityResultLauncher<String>,
  ) {
    val context = fragment.requireContext()
    try {
      create.launch(item.fileName)
    } catch (_: ActivityNotFoundException) {
      val itemName = context.getString(item.titleRes)
      SettingsBackup.exportWithFallback(
        fragment,
        item.fileName,
        { appContext -> SettingsBackup.exportItem(appContext, item) },
        R.string.backup_item_export_done,
        R.string.backup_item_export_failed,
        itemName,
      )
    }
  }

  private fun launchImport(
    fragment: PreferenceFragmentCompat,
    item: BackupItem,
    open: ActivityResultLauncher<Array<String>>,
    getContent: ActivityResultLauncher<String>,
    merge: Boolean,
  ) {
    val context = fragment.requireContext()
    try {
      open.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
    } catch (_: ActivityNotFoundException) {
      val itemName = context.getString(item.titleRes)
      SettingsBackup.importWithFallback(
        fragment,
        getContent,
        { readContext, json -> SettingsBackup.importItem(readContext, json, item, merge = merge) },
        R.string.backup_item_import_done,
        R.string.backup_item_import_failed,
        itemName,
      )
    }
  }
}
