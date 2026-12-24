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

package com.google.android.accessibility.talkback.translation

import android.content.Context
import android.util.Log
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.appstore.KeyboardStore
import com.google.android.accessibility.talkback.appstore.PluginManager

object OnDeviceTranslations {
  private const val TAG = "OnDeviceTranslations"
  private var version = -1
  private var instance: OnDeviceTranslation? = null

  @JvmStatic
  @Synchronized
  fun refresh() {
    runCatching { instance?.close() }
    instance = null
    version = -1
  }

  @JvmStatic
  @Synchronized
  fun get(): OnDeviceTranslation? {
    val context = PluginManager.applicationContext()
    val active = context?.let { PluginManager.installedVersion(it, FeaturePlugins.OFFLINE_TRANSLATION) } ?: 0
    if (active == version && instance != null) return instance
    runCatching { instance?.close() }
    val replacement = if (context != null && active > 0) loadFeature(context) else null
    version = active
    return replacement.also { instance = it }
  }

  private fun loadFeature(context: Context): OnDeviceTranslation? {
    val id = FeaturePlugins.OFFLINE_TRANSLATION
    val entry = FeaturePlugins.load(context, id, FeaturePlugins.OFFLINE_TRANSLATION_CLASS) ?: return null
    if (!FeaturePlugins.isContractCompatible(entry, OnDeviceTranslation::class.java)) {
      Log.w(TAG, "offline_translation plugin is ABI-incompatible with OnDeviceTranslation; triggering auto-replace")
      KeyboardStore.autoReplaceIncompatiblePlugin(context, id, forceReplace = true)
      return null
    }
    val resources = PluginManager.featureContext(context, id) ?: return null
    return runCatching {
      entry.getConstructor(Context::class.java).newInstance(resources) as OnDeviceTranslation
    }.onFailure {
      if (it is NoSuchMethodException || it is LinkageError) {
        Log.w(TAG, "offline_translation plugin failed ABI instantiation; triggering auto-replace", it)
        KeyboardStore.autoReplaceIncompatiblePlugin(context, id, forceReplace = true)
      }
    }.getOrNull()
  }

  val isAvailable: Boolean get() = get() != null
}
