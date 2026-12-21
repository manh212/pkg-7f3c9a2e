package com.google.android.accessibility.talkback.appstore

import android.content.Context
import androidx.core.os.UserManagerCompat
import com.google.android.accessibility.talkback.commands.LauncherCommandActions
import com.google.android.accessibility.talkback.commands.PluginCommands
import com.google.android.accessibility.talkback.commands.UnifiedCommandBindings
import com.google.android.accessibility.talkback.gesture.CustomMenus
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.io.File
import org.json.JSONArray

/**
 * Ensures uninstalled `.mpk` plugins leave no stale command bindings, pinned menu entries,
 * custom menu items, pinned shortcut tokens, or leftover plugin preference files behind —
 * especially after restoring a settings backup, migrating, reinstalling, or removing a plugin.
 */
object PluginStateCleaner {
  private const val PREFS_LAUNCHER = "meridian_launcher"
  private const val PREFS_COMMAND_SHORTCUTS = "meridian_command_shortcuts"
  private const val PREFS_VNSPEAK = "vnspeak_voice"
  private const val RADIO_PLUGIN_ID = "meridian_radio"
  private const val PREFS_RADIO = "RadioAppPrefs"
  private const val MUSIC_PLUGIN_ID = "meridian_music"
  private const val PREFS_MUSIC = "meridian_music"

  @JvmStatic
  fun isUninstalledPluginCommand(context: Context, value: String?): Boolean {
    if (value.isNullOrEmpty()) return false
    PluginCommands.parseOpen(value)?.let { pluginId ->
      return !PluginManager.isInstalled(context, pluginId)
    }
    PluginCommands.parseCommand(value)?.let { (pluginId, _) ->
      return !PluginManager.isInstalled(context, pluginId)
    }
    if (LauncherMacroCommands.isAction(value)) {
      return !MeridianLauncherIntegration.isAvailable(context)
    }
    if (value == LauncherCommandActions.Action.OPEN_DRAWER.value ||
      value == LauncherCommandActions.Action.OPEN_LAUNCHER_SETTINGS.value
    ) {
      return !MeridianLauncherIntegration.isAvailable(context)
    }
    return false
  }

  @JvmStatic
  fun isSkippedBackupPrefsFile(context: Context, prefsName: String): Boolean {
    if ((prefsName == PREFS_LAUNCHER || prefsName == LauncherRuntimeBridge.SETTINGS) &&
      !MeridianLauncherIntegration.isAvailable(context)
    ) {
      return true
    }
    if (prefsName == PREFS_VNSPEAK &&
      !PluginManager.isInstalled(context, VnspeakIntegration.PLUGIN_ID)
    ) {
      return true
    }
    if (prefsName == PREFS_RADIO &&
      !PluginManager.isInstalled(context, RADIO_PLUGIN_ID)
    ) {
      return true
    }
    if (prefsName == PREFS_MUSIC &&
      !PluginManager.isInstalled(context, MUSIC_PLUGIN_ID)
    ) {
      return true
    }
    return false
  }

  @JvmStatic
  fun pruneUninstalled(context: Context) {
    if (!UserManagerCompat.isUserUnlocked(context)) {
      return
    }
    val app = context.applicationContext ?: context
    pruneMainPreferences(app)
    prunePluginPreferences(app)
    KeyboardModule.syncComponents(app)
    VnspeakIntegration.syncService(app)
    MeridianLauncherIntegration.syncLauncher(app)
    MeridianAssistantIntegration.syncAssistant(app)
    MeridianSmsIntegration.syncSms(app)
    DocBaoShareActivity.syncComponent(app)
    MusicOpenActivity.syncComponent(app)
    RecorderIntegration.syncRecorder(app)
    PhoneIntegration.syncPhone(app)
  }

  private fun pruneMainPreferences(context: Context) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val all = prefs.all
    if (all.isEmpty()) return

    var changed = false
    val editor = prefs.edit()

    for ((key, raw) in all) {
      if (raw is String && isUninstalledPluginCommand(context, raw)) {
        editor.remove(key)
        changed = true
      }
    }

    val pinned = (all[UnifiedCommandBindings.PREF_PINNED_MERIDIAN_MENU_COMMANDS] as? Set<*>)?.filterIsInstance<String>()
    if (!pinned.isNullOrEmpty()) {
      val kept = pinned.filterNot { isUninstalledPluginCommand(context, it) }.toSet()
      if (kept.size != pinned.size) {
        if (kept.isEmpty()) {
          editor.remove(UnifiedCommandBindings.PREF_PINNED_MERIDIAN_MENU_COMMANDS)
        } else {
          editor.putStringSet(UnifiedCommandBindings.PREF_PINNED_MERIDIAN_MENU_COMMANDS, kept)
        }
        changed = true
      }
    }

    val customMenusRaw = all[CustomMenus.PREF_KEY] as? String
    if (!customMenusRaw.isNullOrEmpty()) {
      val prunedMenus = pruneCustomMenusJson(context, customMenusRaw)
      if (prunedMenus != null) {
        editor.putString(CustomMenus.PREF_KEY, prunedMenus)
        changed = true
      }
    }

    if (changed) {
      editor.apply()
    }
  }

  private fun pruneCustomMenusJson(context: Context, raw: String): String? {
    return runCatching {
      val menus = JSONArray(raw)
      var modified = false
      for (i in 0 until menus.length()) {
        val menu = menus.optJSONObject(i) ?: continue
        val items = menu.optJSONArray("items") ?: continue
        val kept = JSONArray()
        for (j in 0 until items.length()) {
          val item = items.optJSONObject(j) ?: continue
          val value = item.optString("value", "")
          if (isUninstalledPluginCommand(context, value)) {
            modified = true
          } else {
            kept.put(item)
          }
        }
        if (kept.length() != items.length()) {
          menu.put("items", kept)
        }
      }
      if (modified) menus.toString() else null
    }.getOrNull()
  }

  private fun prunePluginPreferences(context: Context) {
    if (!MeridianLauncherIntegration.isAvailable(context)) {
      clearPrefsIfNonEmpty(context, PREFS_LAUNCHER)
      clearPrefsIfNonEmpty(context, LauncherRuntimeBridge.SETTINGS)
    }
    if (!PluginManager.isInstalled(context, VnspeakIntegration.PLUGIN_ID)) {
      clearPrefsIfNonEmpty(context, PREFS_VNSPEAK)
    }
    if (!PluginManager.isInstalled(context, RADIO_PLUGIN_ID)) {
      clearPrefsIfNonEmpty(context, PREFS_RADIO)
      deleteRecursivelyQuietly(File(context.filesDir, "catalog"))
      deleteRecursivelyQuietly(File(context.cacheDir, "epg518"))
    }
    if (!PluginManager.isInstalled(context, MUSIC_PLUGIN_ID)) {
      clearPrefsIfNonEmpty(context, PREFS_MUSIC)
      PluginHostBridge.unregisterBootReceiver(context, MUSIC_PLUGIN_ID)
    }
    val shortcutPrefs = context.getSharedPreferences(PREFS_COMMAND_SHORTCUTS, Context.MODE_PRIVATE)
    val tokens = shortcutPrefs.all
    if (tokens.isNotEmpty()) {
      var modified = false
      val editor = shortcutPrefs.edit()
      for ((token, cmd) in tokens) {
        if (cmd is String && isUninstalledPluginCommand(context, cmd)) {
          editor.remove(token)
          modified = true
        }
      }
      if (modified) {
        editor.apply()
      }
    }
  }

  private fun deleteRecursivelyQuietly(dir: File) {
    runCatching {
      if (dir.exists()) dir.deleteRecursively()
    }
  }

  private fun clearPrefsIfNonEmpty(context: Context, name: String) {
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    if (prefs.all.isNotEmpty()) {
      prefs.edit().clear().apply()
    }
  }
}
