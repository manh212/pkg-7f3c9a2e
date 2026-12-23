package com.google.android.accessibility.talkback.appstore

import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.utils.AppEnhancementPlugins
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Prompts the user at most once per supported third-party app (e.g. Zalo, Facebook)
 * to download its optional accessibility enhancement plugin when it is not yet installed.
 */
object AppEnhancementPrompt {
  private const val PREF_PREFIX = "pref_a11y_prompted_"

  private data class Target(val pluginId: String, val label: String)

  private val TARGETS: Map<String, Target> = mapOf(
    "com.zing.zalo" to Target(AppEnhancementPlugins.ID_ZALO, "Zalo"),
    "com.facebook.katana" to Target(AppEnhancementPlugins.ID_FACEBOOK, "Facebook"),
    "com.facebook.orca" to Target(AppEnhancementPlugins.ID_MESSENGER, "Messenger"),
    "com.zhiliaoapp.musically" to Target(AppEnhancementPlugins.ID_TIKTOK, "TikTok"),
    "com.ss.android.ugc.trill" to Target(AppEnhancementPlugins.ID_TIKTOK, "TikTok"),
    "com.shopee.vn" to Target(AppEnhancementPlugins.ID_SHOPEE, "Shopee"),
    "com.grabtaxi.passenger" to Target(AppEnhancementPlugins.ID_GRAB, "Grab"),
    "xyz.be.customer" to Target(AppEnhancementPlugins.ID_BE, "Be"),
    "com.google.android.youtube" to Target(AppEnhancementPlugins.ID_YOUTUBE, "YouTube"),
    "com.android.vending" to Target(AppEnhancementPlugins.ID_PLAY_STORE, "Cửa hàng Play"),
    "com.openai.chatgpt" to Target(AppEnhancementPlugins.ID_CHATGPT, "ChatGPT"),
    "com.epi" to Target(AppEnhancementPlugins.ID_BAOMOI, "Báo Mới"),
    "com.google.android.apps.messaging" to Target("a11y_google_messages", "Google Tin nhắn"),
    "com.samsung.android.app.contacts" to Target(AppEnhancementPlugins.ID_SAMSUNG_CONTACTS, "Danh bạ Samsung"),
    "com.samsung.android.dialer" to Target(AppEnhancementPlugins.ID_SAMSUNG_CONTACTS, "Danh bạ Samsung"),
  )

  private val mainHandler = Handler(Looper.getMainLooper())
  @Volatile private var lastPackage: String = ""
  @Volatile private var dialogShowing: Boolean = false

  @JvmStatic
  fun onAccessibilityEvent(context: Context, event: AccessibilityEvent) {
    if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
    val pkg = event.packageName?.toString() ?: return
    if (pkg == lastPackage || dialogShowing) return
    lastPackage = pkg
    val target = TARGETS[pkg] ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val key = PREF_PREFIX + target.pluginId
    if (prefs.getBoolean(key, false)) return
    if (PluginManager.isInstalled(context, target.pluginId)) {
      prefs.edit().putBoolean(key, true).apply()
      return
    }
    prefs.edit().putBoolean(key, true).apply()
    val app = context.applicationContext
    mainHandler.post {
      if (dialogShowing) return@post
      try {
        dialogShowing = true
        val dialog = AlertDialog.Builder(context)
          .setTitle("Tải tiện ích cho ${target.label}?")
          .setPositiveButton("Tải") { _, _ ->
            val release = KeyboardStore.state.value?.pluginReleases?.get(target.pluginId)
            if (release != null) {
              KeyboardStore.installPlugin(app, release)
            } else {
              KeyboardStore.refresh(app)
            }
          }
          .setNegativeButton("Không", null)
          .setOnDismissListener { dialogShowing = false }
          .create()
        dialog.window?.setType(
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
          } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
          }
        )
        dialog.show()
      } catch (_: Throwable) {
        dialogShowing = false
      }
    }
  }
}
