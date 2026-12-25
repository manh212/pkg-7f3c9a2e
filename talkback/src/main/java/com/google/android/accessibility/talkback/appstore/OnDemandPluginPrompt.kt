package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import java.util.Locale

/**
 * Prompts the user before downloading an optional on-demand feature plugin (such as
 * offline translation, offline OCR, dictation, assistant, local LLM, or live recognition).
 * Works from both Activity and AccessibilityService contexts.
 */
object OnDemandPluginPrompt {
  private val mainHandler = Handler(Looper.getMainLooper())
  @Volatile private var showing = false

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
      if (showing) return@post
      val dialogContext =
        when {
          context is Activity -> context
          context is android.accessibilityservice.AccessibilityService -> context
          else -> com.google.android.accessibility.talkback.TalkBackService.getInstance() ?: context
        }
      val isActivity = dialogContext is Activity
      if (isActivity && (dialogContext.isFinishing || dialogContext.isDestroyed)) return@post
      val cached = KeyboardStore.state.value?.pluginReleases?.get(pluginId)
      val sizeSuffix =
        if (cached != null && cached.bytes > 0L) {
          val mb = cached.bytes / (1024.0 * 1024.0)
          String.format(Locale.getDefault(), " (khoảng %.1f MB)", mb)
        } else {
          ""
        }
      try {
        showing = true
        val titleText = if (forceReplace) "Cập nhật $featureTitle" else "Tải tính năng $featureTitle"
        val messageText =
          if (forceReplace) {
            "Dữ liệu $featureTitle hiện có trên máy đã cũ hoặc không còn tương thích$sizeSuffix. Bạn có muốn tải bản mới nhất từ máy chủ để thay thế ngay không?"
          } else {
            "Tính năng $featureTitle chưa được tải về máy$sizeSuffix. Bạn có muốn tải xuống và cài đặt ngay không?"
          }
        val positiveText = if (forceReplace) "Cập nhật ngay" else "Tải xuống"
        val dialog =
          AlertDialog.Builder(dialogContext)
            .setTitle(titleText)
            .setMessage(messageText)
            .setNegativeButton("Để sau", null)
            .setPositiveButton(positiveText) { _, _ ->
              if (KeyboardStore.isBusy()) {
                Toast.makeText(app, "Đang có tiến trình tải khác, vui lòng đợi xong rồi thử lại.", Toast.LENGTH_LONG).show()
                return@setPositiveButton
              }
              Toast.makeText(app, "Đang tải $featureTitle...", Toast.LENGTH_SHORT).show()
              KeyboardStore.installPluginById(app, pluginId, featureTitle, forceRefresh = forceReplace) { ok ->
                if (ok) {
                  onInstalled?.run()
                }
              }
            }
            .setOnDismissListener { showing = false }
            .create()
        if (!isActivity) {
          dialog.window?.setType(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
              WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
              @Suppress("DEPRECATION")
              WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            }
          )
        }
        dialog.show()
      } catch (_: Throwable) {
        showing = false
        Toast.makeText(
          app,
          "Không thể mở hộp thoại tải $featureTitle. Hãy mở từ Cài đặt Meridian.",
          Toast.LENGTH_LONG,
        ).show()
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
    mainHandler.post {
      if (showing) return@post
      val dialogContext =
        when {
          context is Activity -> context
          context is android.accessibilityservice.AccessibilityService -> context
          else -> com.google.android.accessibility.talkback.TalkBackService.getInstance() ?: context
        }
      val isActivity = dialogContext is Activity
      if (isActivity && (dialogContext.isFinishing || dialogContext.isDestroyed)) return@post
      try {
        showing = true
        val dialog =
          AlertDialog.Builder(dialogContext)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Để sau", null)
            .setPositiveButton("Tải xuống") { _, _ -> onConfirmed.run() }
            .setOnDismissListener { showing = false }
            .create()
        if (!isActivity) {
          dialog.window?.setType(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
              WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
              @Suppress("DEPRECATION")
              WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            }
          )
        }
        dialog.show()
      } catch (_: Throwable) {
        showing = false
      }
    }
  }
}
