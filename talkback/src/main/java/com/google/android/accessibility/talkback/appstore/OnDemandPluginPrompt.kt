package com.google.android.accessibility.talkback.appstore

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * Automatically downloads and installs an optional on-demand feature plugin from the server
 * (such as offline translation, offline OCR, dictation, assistant, local LLM, or live recognition)
 * without forcing the user into Settings.
 */
object OnDemandPluginPrompt {
  private val mainHandler = Handler(Looper.getMainLooper())

  @JvmStatic
  @JvmOverloads
  fun autoInstall(
    context: Context,
    pluginId: String,
    featureTitle: String,
    forceReplace: Boolean = false,
    onInstalled: Runnable? = null,
  ) {
    val app = context.applicationContext
    if (!forceReplace && PluginManager.isInstalled(app, pluginId)) {
      onInstalled?.run()
      return
    }
    mainHandler.post {
      if (KeyboardStore.isBusy()) {
        Toast.makeText(app, "Đang tải $featureTitle, vui lòng đợi xong rồi thử lại.", Toast.LENGTH_LONG).show()
        return@post
      }
      Toast.makeText(app, "Đang tự động tải $featureTitle...", Toast.LENGTH_SHORT).show()
      KeyboardStore.installPluginById(app, pluginId, featureTitle, forceRefresh = forceReplace) { ok ->
        if (ok) {
          Toast.makeText(app, "Đã cài đặt $featureTitle.", Toast.LENGTH_SHORT).show()
          onInstalled?.run()
        } else {
          Toast.makeText(app, "Không thể tải $featureTitle. Vui lòng kiểm tra mạng và thử lại.", Toast.LENGTH_LONG).show()
        }
      }
    }
  }

  @JvmStatic
  @JvmOverloads
  fun promptAndInstall(
    context: Context,
    pluginId: String,
    featureTitle: String,
    forceReplace: Boolean = false,
    onInstalled: Runnable? = null,
  ) {
    val app = context.applicationContext
    if (!forceReplace && PluginManager.isInstalled(app, pluginId)) {
      onInstalled?.run()
      return
    }
    mainHandler.post {
      if (KeyboardStore.isBusy()) {
        Toast.makeText(
          app,
          "Đang có tiến trình tải khác, vui lòng đợi xong rồi thử lại.",
          Toast.LENGTH_LONG,
        ).show()
        return@post
      }
      val verb = if (forceReplace) "Đang tự động cập nhật" else "Đang tự động tải"
      Toast.makeText(app, "$verb $featureTitle từ máy chủ...", Toast.LENGTH_SHORT).show()
      KeyboardStore.installPluginById(app, pluginId, featureTitle, forceRefresh = forceReplace) { ok ->
        if (ok) {
          onInstalled?.run()
        }
      }
    }
  }

  @JvmStatic
  fun promptAction(
    context: Context,
    title: String,
    message: String,
    onConfirmed: Runnable,
  ) {
    val app = context.applicationContext
    mainHandler.post {
      Toast.makeText(app, "Đang tự động tải $title từ máy chủ...", Toast.LENGTH_SHORT).show()
      onConfirmed.run()
    }
  }
}
