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

package com.google.android.accessibility.talkback.actor.gemini.local

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.appstore.KeyboardStore
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Automatically downloads the on-device vision engine plugin ([FeaturePlugins.LOCAL_LLM]) and the
 * best vision-capable [LocalModel] for the current device when the user invokes Image Description
 * or Full-Screen Description without a configured AI model, avoiding sending the user into Settings.
 */
object OnDeviceVisionAutoSetup {
  private const val PREF_AUTO_ENABLE_ON_DEVICE = "pref_on_device_ai_auto_enable_after_download"
  private val pluginInstallInFlight = AtomicBoolean(false)

  enum class Outcome {
    READY,
    STARTED_DOWNLOAD,
    ALREADY_DOWNLOADING,
    UNSUPPORTED_CPU,
    LOW_SPACE,
  }

  data class Result(
    val outcome: Outcome,
    val model: LocalModel? = null,
    val progressPercent: Int = 0,
  ) {
    fun message(context: Context): String =
      when (outcome) {
        Outcome.READY ->
          "Mô hình mô tả hình ảnh đã sẵn sàng. Vui lòng thử lại."
        Outcome.STARTED_DOWNLOAD ->
          "Đang tự động tải công cụ và mô hình ${model?.name ?: "AI trên thiết bị"} về máy. Bạn sẽ được thông báo khi tải xong."
        Outcome.ALREADY_DOWNLOADING ->
          if (progressPercent > 0) {
            "Đang tải mô hình mô tả hình ảnh ($progressPercent%). Vui lòng đợi tải xong."
          } else {
            "Đang tải công cụ và mô hình mô tả hình ảnh về máy. Vui lòng đợi tải xong."
          }
        Outcome.LOW_SPACE ->
          "Không đủ bộ nhớ trống để tải mô hình mô tả hình ảnh."
        Outcome.UNSUPPORTED_CPU ->
          context.getString(R.string.pref_on_device_ai_unsupported_cpu)
      }
  }

  private fun totalRamBytes(context: Context): Long {
    val memory = ActivityManager.MemoryInfo()
    (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(memory)
    return memory.totalMem
  }

  @JvmStatic
  fun pickVisionModel(context: Context): LocalModel {
    val app = context.applicationContext
    val prefs = SharedPreferencesUtils.getSharedPreferences(app)
    val ram = totalRamBytes(app)
    val preferred = OnDeviceAiSettings.preferredModel(prefs, ram)
    return if (preferred.supportsVision) preferred else OnDeviceAiSettings.defaultModel(ram)
  }

  @JvmStatic
  fun markAutoEnablePending(prefs: SharedPreferences) {
    prefs.edit().putBoolean(PREF_AUTO_ENABLE_ON_DEVICE, true).apply()
  }

  @JvmStatic
  fun consumeAutoEnablePending(prefs: SharedPreferences): Boolean {
    if (!prefs.getBoolean(PREF_AUTO_ENABLE_ON_DEVICE, false)) return false
    prefs.edit().remove(PREF_AUTO_ENABLE_ON_DEVICE).apply()
    return true
  }

  @JvmStatic
  fun ensureReadyOrStartDownload(context: Context): Result {
    val app = context.applicationContext
    val prefs = SharedPreferencesUtils.getSharedPreferences(app)
    val model = pickVisionModel(app)
    val ram = totalRamBytes(app)
    if (OnDeviceAiSettings.support(model, ram, Build.SUPPORTED_ABIS.toList()) ==
      OnDeviceAiSettings.Support.UNSUPPORTED_CPU
    ) {
      return Result(Outcome.UNSUPPORTED_CPU, model)
    }

    val manager = LocalModelManager.get(app)
    val engineInstalled = PluginManager.isInstalled(app, FeaturePlugins.LOCAL_LLM)
    val modelInstalled = manager.store.isInstalled(model)

    if (engineInstalled && modelInstalled) {
      if (!OnDeviceAiSettings.isOnDevice(prefs)) {
        OnDeviceAiSettings.setPreferredModel(prefs, model)
        OnDeviceAiSettings.setOnDevice(prefs, true)
      }
      return Result(Outcome.READY, model, 100)
    }

    OnDeviceAiSettings.setPreferredModel(prefs, model)
    markAutoEnablePending(prefs)

    var startedAnything = false
    if (!engineInstalled && !KeyboardStore.isBusy() && pluginInstallInFlight.compareAndSet(false, true)) {
      startedAnything = true
      KeyboardStore.installPluginById(
        app,
        FeaturePlugins.LOCAL_LLM,
        app.getString(R.string.title_pref_on_device_ai),
        forceRefresh = false,
      ) { ok ->
        pluginInstallInFlight.set(false)
        if (ok && manager.store.isInstalled(model)) {
          OnDeviceAiSettings.setOnDevice(prefs, true)
        }
      }
    }

    val currentState = manager.state
    if (currentState is LocalModelManager.State.Downloading) {
      val pct = DownloadProgress.percent(currentState.bytes, currentState.model.sizeBytes)
      return Result(Outcome.ALREADY_DOWNLOADING, currentState.model, pct)
    }

    if (!modelInstalled) {
      manager.startDownload(model)
      val afterState = manager.state
      if (afterState is LocalModelManager.State.Failed &&
        afterState.failure == ModelFiles.Failure.LOW_SPACE
      ) {
        return Result(Outcome.LOW_SPACE, model)
      }
      startedAnything = true
    }

    return if (startedAnything) {
      Result(Outcome.STARTED_DOWNLOAD, model, 0)
    } else {
      Result(Outcome.ALREADY_DOWNLOADING, model, 0)
    }
  }
}
