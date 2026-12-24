package com.google.android.accessibility.talkback.appstore

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.os.UserManagerCompat
import java.util.Locale

internal object VnspeakIntegration {
  const val PLUGIN_ID = "vnspeak_tts"
  const val ENTRY_CLASS = "com.vnspeak.ttsengine.vittt.MeridianVnspeakEngine"
  const val VOICE_PREFIX = "vnspeak-"
  val vietnamese = Locale.forLanguageTag("vi-VN")
  val voices = linkedMapOf(
    "hongvi" to "Đặng Thị Hồng Vi",
    "thithanh" to "Nguyễn Thị Thanh",
    "anhtuan" to "Lê Anh Tuấn",
    "quynhchau" to "Trần Quỳnh Châu",
    "thithao" to "Nguyễn Thị Thảo",
    "thanhtrung" to "Thanh Trung",
  )
  val voiceFiles =
    voices.keys.flatMap { listOf("assets/$it.data", "assets/$it.idx") } +
      listOf("assets/vi.words.txt", "assets/english-vi.tsv", "assets/english.tsv", "assets/foreign.tsv")

  fun voiceId(name: String?): String? =
    name?.takeIf { it.startsWith(VOICE_PREFIX) }?.removePrefix(VOICE_PREFIX)?.takeIf(voices::containsKey)

  fun selectedVoice(context: Context): String {
    if (!UserManagerCompat.isUserUnlocked(context)) return voices.keys.first()
    return runCatching {
      context.getSharedPreferences("vnspeak_voice", Context.MODE_PRIVATE)
        .getString("voice", null)
    }.getOrNull()?.takeIf(voices::containsKey) ?: voices.keys.first()
  }

  fun selectVoice(context: Context, id: String) {
    if (id in voices && UserManagerCompat.isUserUnlocked(context)) {
      runCatching {
        context.getSharedPreferences("vnspeak_voice", Context.MODE_PRIVATE)
          .edit().putString("voice", id).apply()
      }
    }
  }

  @JvmStatic
  fun syncService(context: Context) {
    if (!UserManagerCompat.isUserUnlocked(context)) {
      return
    }
    val manager = context.packageManager
    val service = ComponentName(context, VnspeakTtsService::class.java)
    val next =
      if (PluginManager.isInstalled(context, PLUGIN_ID)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
      else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    if (manager.getComponentEnabledSetting(service) != next) {
      manager.setComponentEnabledSetting(service, next, PackageManager.DONT_KILL_APP)
    }
  }
}
