package com.google.android.accessibility.talkback.imagecaption

import android.content.Context
import androidx.lifecycle.MutableLiveData
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.appstore.KeyboardStore
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal object OcrModelDownload {
  data class Status(val progress: Int? = null, val failed: Boolean = false)

  val status = MutableLiveData(Status())
  private val pluginInstalling = AtomicBoolean(false)

  fun update(value: OfflineModels.Status) {
    status.postValue(Status(value.progress, value.failed))
  }

  @JvmStatic fun directory(context: Context) = detectorFile(context).parentFile ?: File(context.noBackupFilesDir, "offline-ocr-v1")

  @JvmStatic @JvmOverloads
  fun detectorFile(context: Context, group: OfflineModels.Group = OfflineModels.Group.SCREEN_OCR) =
    OfflineModels.file(context, OfflineModels.detector, group)

  @JvmStatic fun isReady(context: Context): Boolean =
    OfflineModels.isReady(context, OfflineModels.Group.SCREEN_OCR)

  @JvmStatic fun autoStart(context: Context) {
    if (!OfflineModels.state(OfflineModels.Group.SCREEN_OCR).failed) start(context)
  }

  @JvmStatic fun start(context: Context) {
    val app = context.applicationContext
    if (!FeaturePlugins.isOfflineOcrInstalled(app)) {
      if (!KeyboardStore.isBusy() && pluginInstalling.compareAndSet(false, true)) {
        KeyboardStore.installPluginById(
          app,
          FeaturePlugins.OCR,
          app.getString(R.string.optional_offline_ocr),
          forceRefresh = false,
        ) { ok ->
          pluginInstalling.set(false)
          if (ok) {
            OfflineModels.request(app, OfflineModels.Group.SCREEN_OCR)
          }
        }
      }
    }
    OfflineModels.request(app, OfflineModels.Group.SCREEN_OCR)
  }
}
