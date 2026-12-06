package com.google.android.accessibility.talkback.appstore

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.accessibility.talkback.TalkBackService

object LauncherVoiceLayout {
  @Volatile private var pending: Bundle? = null
  @Volatile private var expiresAt = 0L
  private val main = Handler(Looper.getMainLooper())

  @JvmStatic fun handle(context: Context, text: String): Boolean {
    val request = LauncherLayoutIntent.parse(text) ?: return false
    val host = runCatching { MeridianLauncherIntegration.createHost(context) }.getOrNull()
    val supported = host != null && runCatching {
      host.javaClass.getMethod("supportsVoiceLayout").invoke(host) == true
    }.getOrDefault(false)
    if (!supported) {
      PluginHostBridge.speak("Hãy cập nhật plugin Trình khởi chạy để dùng lệnh sắp xếp ứng dụng", false)
      return true
    }
    val value = Bundle().apply {
      putString("label", request.label)
      putBoolean("move", request.move)
      putInt("page", request.page)
      putInt("row", request.row)
      putInt("column", request.column)
    }
    expiresAt = SystemClock.uptimeMillis() + 30000
    pending = value
    main.postDelayed({
      if (pending === value) {
        pending = null
        PluginHostBridge.speak("Trình khởi chạy chưa nhận được yêu cầu sắp xếp. Hãy thử lại", false)
      }
    }, 30000)
    val opened = runCatching {
      context.startActivity(Intent(context, MeridianLauncherActivity::class.java)
        .setAction("com.ngocnhi.meridian.APPLY_VOICE_LAYOUT").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!opened) {
      pending = null
      PluginHostBridge.speak("Chưa mở được trình khởi chạy", false)
    }
    return true
  }

  @JvmStatic fun hasPendingWork(): Boolean = pending != null && SystemClock.uptimeMillis() < expiresAt

  @JvmStatic fun cancel() { pending = null }

  @Synchronized internal fun take(context: Context): Bundle? {
    if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true || !TalkBackService.isServiceActive()) return null
    val value = pending
    pending = null
    return value?.takeIf { SystemClock.uptimeMillis() < expiresAt }
  }
}
