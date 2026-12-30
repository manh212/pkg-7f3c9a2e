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
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.collapse.CollapseScript
import com.google.android.accessibility.talkback.collapse.CollapseScripts
import com.google.android.accessibility.talkback.focusmanagement.TraversalTreeCache
import com.google.android.accessibility.utils.AppAccessibilityPlugin
import com.google.android.accessibility.utils.AppEnhancementPlugins
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Dynamically loads installed App Store accessibility-enhancement plugins ({@code a11y_*.mpk}) via
 * [PluginManager] and registers them into [AppEnhancementPlugins] and [CollapseScripts].
 *
 * <p>Updating any {@code a11y_*.mpk} plugin in the App Store reloads its new DEX implementation
 * immediately without requiring a main Meridian APK update. Uninstalled plugins remain completely
 * inactive.
 */
object AppEnhancementIntegration {
  private const val TAG = "AppEnhancementIntegration"
  private const val PLUGIN_PKG = "com.google.android.accessibility.talkback.plugins"

  private data class Spec(val id: String, val flag: Int, val defaultEntryClass: String)

  private val SPECS: List<Spec> = listOf(
    Spec(AppEnhancementPlugins.ID_ZALO, AppEnhancementPlugins.ZALO, "$PLUGIN_PKG.A11yZaloPlugin"),
    Spec(AppEnhancementPlugins.ID_MESSENGER, AppEnhancementPlugins.MESSENGER, "$PLUGIN_PKG.A11yMessengerPlugin"),
    Spec(AppEnhancementPlugins.ID_FACEBOOK, AppEnhancementPlugins.FACEBOOK, "$PLUGIN_PKG.A11yFacebookPlugin"),
    Spec(AppEnhancementPlugins.ID_TIKTOK, AppEnhancementPlugins.TIKTOK, "$PLUGIN_PKG.A11yTikTokPlugin"),
    Spec(AppEnhancementPlugins.ID_SHOPEE, AppEnhancementPlugins.SHOPEE, "$PLUGIN_PKG.A11yShopeePlugin"),
    Spec(AppEnhancementPlugins.ID_GRAB, AppEnhancementPlugins.GRAB, "$PLUGIN_PKG.A11yGrabPlugin"),
    Spec(AppEnhancementPlugins.ID_BE, AppEnhancementPlugins.BE, "$PLUGIN_PKG.A11yBePlugin"),
    Spec(AppEnhancementPlugins.ID_XIAOMI_RECENTS, AppEnhancementPlugins.XIAOMI_RECENTS, "$PLUGIN_PKG.A11yXiaomiRecentsPlugin"),
    Spec(AppEnhancementPlugins.ID_SAMSUNG_CONTACTS, AppEnhancementPlugins.SAMSUNG_CONTACTS, "$PLUGIN_PKG.A11ySamsungContactsPlugin"),
    Spec(AppEnhancementPlugins.ID_YOUTUBE, AppEnhancementPlugins.YOUTUBE, "$PLUGIN_PKG.A11yYouTubePlugin"),
    Spec(AppEnhancementPlugins.ID_PLAY_STORE, AppEnhancementPlugins.PLAY_STORE, "$PLUGIN_PKG.A11yPlayStorePlugin"),
    Spec(AppEnhancementPlugins.ID_CHATGPT, AppEnhancementPlugins.CHATGPT, "$PLUGIN_PKG.A11yChatGptPlugin"),
    Spec(AppEnhancementPlugins.ID_BAOMOI, AppEnhancementPlugins.BAOMOI, "$PLUGIN_PKG.A11yBaoMoiPlugin"),
  )

  @JvmField
  val ALL_PLUGIN_IDS: Set<String> = SPECS.map { it.id }.toSet()

  @JvmStatic
  @Synchronized
  fun sync(context: Context) {
    val app = context.applicationContext
    var installedMask = 0
    var dynamicMask = 0
    val loaded = mutableListOf<AppAccessibilityPlugin>()
    val dynamicCollapse = mutableMapOf<String, CollapseScript>()

    for (spec in SPECS) {
      if (!PluginManager.isInstalled(app, spec.id)) continue
      installedMask = installedMask or spec.flag
      val entryClass =
        PluginManager.readManifest(app, spec.id)?.entryClass?.takeIf { it.isNotBlank() }
          ?: spec.defaultEntryClass
      try {
        val clazz = PluginManager.loadClassOrNull(app, spec.id, entryClass) ?: continue
        val instance = clazz.getDeclaredConstructor().newInstance()
        if (instance is AppAccessibilityPlugin) {
          loaded += instance
          dynamicMask = dynamicMask or spec.flag
          val script = instance.createCollapseScript()
          if (script is CollapseScript) {
            dynamicCollapse[script.packageName()] = script
          }
        }
      } catch (t: Throwable) {
        LogUtils.w(TAG, "Dynamic load fallback for %s (%s): %s", spec.id, entryClass, t)
      }
    }

    // Auto-discover any future a11y_* plugin installed from the App Store so adding new app
    // accessibility plugins in meridian-data never requires a main Meridian APK update.
    for (manifest in PluginManager.listInstalledPlugins(app)) {
      if (!manifest.id.startsWith("a11y_") || manifest.id in ALL_PLUGIN_IDS) continue
      val entryClass = manifest.entryClass?.takeIf { it.isNotBlank() } ?: continue
      try {
        val clazz = PluginManager.loadClassOrNull(app, manifest.id, entryClass) ?: continue
        val instance = clazz.getDeclaredConstructor().newInstance()
        if (instance is AppAccessibilityPlugin) {
          loaded += instance
          val script = instance.createCollapseScript()
          if (script is CollapseScript) {
            dynamicCollapse[script.packageName()] = script
          }
        }
      } catch (t: Throwable) {
        LogUtils.w(TAG, "Dynamic load failed for extra a11y plugin %s (%s): %s", manifest.id, entryClass, t)
      }
    }

    AppEnhancementPlugins.setPlugins(installedMask, dynamicMask, loaded)
    CollapseScripts.setDynamicScripts(dynamicCollapse)
    if (Looper.myLooper() == Looper.getMainLooper()) {
      TraversalTreeCache.clear("app_enhancement_plugins_synced")
    } else {
      Handler(Looper.getMainLooper()).post {
        TraversalTreeCache.clear("app_enhancement_plugins_synced")
      }
    }
  }
}
