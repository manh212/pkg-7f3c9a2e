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

package com.google.android.accessibility.talkback.appstore

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.google.android.accessibility.talkback.commands.Commands
import org.json.JSONArray

/**
 * Exposes multi-step macros recorded in Meridian Launcher as standard Meridian commands so users
 * can bind them to any gesture, volume key, back tap, keyboard shortcut, or floating key.
 */
object LauncherMacroCommands {
  const val PREFIX = MeridianLauncherRuntimeHost.SAVED_COMMAND_PREFIX
  private const val MAX_JSON_CHARS = 128_000
  const val PREF_MACROS_JSON = "synced_launcher_macros_json"

  data class MacroSpec(
    val id: String,
    val pkg: String,
    val cls: String,
    val name: String,
    val steps: String,
    val kind: String,
  ) {
    val commandValue: String get() = PREFIX + id
  }

  @JvmStatic
  fun isAction(value: String?): Boolean = value != null && value.startsWith(PREFIX)

  @JvmStatic
  fun saveSyncedJson(context: Context, json: String) {
    if (json.length > MAX_JSON_CHARS || runCatching { JSONArray(json) }.isFailure) return
    LauncherRuntimeBridge.preferences(context)
      .edit()
      .putString(PREF_MACROS_JSON, json)
      .apply()
  }

  @JvmStatic
  fun list(context: Context): List<MacroSpec> {
    if (!PluginManager.isInstalled(context, MeridianLauncherIntegration.PLUGIN_ID)) return emptyList()
    val raw = LauncherRuntimeBridge.preferences(context).getString(PREF_MACROS_JSON, null)
      ?: return emptyList()
    return runCatching {
      val arr = JSONArray(raw)
      buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          val id = obj.optString("id").trim()
          val pkg = obj.optString("pkg").trim()
          val cls = obj.optString("cls").trim()
          val name = obj.optString("name").trim()
          val steps = obj.optString("steps")
          val kind = obj.optString("kind", "macro")
          if (id.isNotEmpty() && pkg.isNotEmpty() && name.isNotEmpty() &&
            (kind == "voice" || (kind == "macro" && steps.isNotEmpty()))
          ) {
            add(MacroSpec(id, pkg, cls, name, steps, kind))
          }
        }
      }
    }.getOrDefault(emptyList())
  }

  @JvmStatic
  fun commands(context: Context): List<Commands.Command> =
    list(context).map { spec ->
      Commands.Command(spec.commandValue, spec.name, keyboardAction = null)
    }

  @JvmStatic
  fun label(context: Context, value: String?): String? {
    if (!isAction(value)) return null
    val id = value!!.removePrefix(PREFIX)
    return list(context).firstOrNull { it.id == id }?.name
  }

  @JvmStatic
  fun perform(context: Context, value: String?): Boolean {
    if (!isAction(value)) return false
    val id = value!!.removePrefix(PREFIX)
    val spec = list(context).firstOrNull { it.id == id } ?: return false
    if (spec.kind == "voice") {
      return runCatching {
        context.startActivity(Intent(context, LauncherVoiceSearchActivity::class.java).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          putExtra(LauncherRuntimeBridge.KEY_PACKAGE, spec.pkg)
        })
      }.isSuccess
    }
    val fields = Bundle().apply {
      putString(LauncherRuntimeBridge.KEY_PACKAGE, spec.pkg)
      putString(LauncherRuntimeBridge.KEY_CLASS, spec.cls)
      putString(LauncherRuntimeBridge.KEY_NAME, spec.name)
      putString(LauncherRuntimeBridge.KEY_STEPS, spec.steps)
    }
    LauncherRuntimeBridge.handle(context, LauncherRuntimeBridge.PLAY, fields, null)
    return true
  }
}
