package com.google.android.accessibility.talkback.taskassistant

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.preference.BasePreferencesActivity

class AssistantSystemSettingsActivity : Activity() {
  override fun onCreate(state: Bundle?) {
    super.onCreate(state)
    if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true) {
      startActivity(Intent(this, TalkBackPreferencesActivity::class.java)
        .putExtra(BasePreferencesActivity.FRAGMENT_NAME, TaskAssistantFragment::class.java.name))
    }
    finish()
  }
}

internal object AssistantSystemSettings {
  val actions = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS)

  fun open(context: Context) {
    for (action in actions) {
      if (runCatching { context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
    Toast.makeText(context, "Chưa mở được cài đặt hệ thống", Toast.LENGTH_SHORT).show()
  }
}

object AssistantWakeSettings {
  const val ENABLED = "pref_assistant_wake_enabled"
  const val PHRASE = "pref_assistant_wake_phrase"
  fun enabled(context: android.content.Context): Boolean = SharedPreferencesUtils.getSharedPreferences(context).getBoolean(ENABLED, false)
  const val DEFAULT_PHRASE = "Trợ lý ơi"
  fun phrase(context: android.content.Context): String = resolvePhrase(
    SharedPreferencesUtils.getSharedPreferences(context).getString(PHRASE, null))
  fun resolvePhrase(saved: String?): String =
    if (saved == null || normalized(saved) == "meridian oi") DEFAULT_PHRASE else saved
  fun normalized(text: String): String = TaskProtocol.normalize(text).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
  fun validPhrase(text: String): Boolean = text.length <= 60 && normalized(text).split(" ").size in 2..5
  fun matches(text: String, phrase: String): Boolean {
    if (!validPhrase(phrase)) return false
    val words = normalized(text)
    val key = normalized(phrase)
    return words == key || words.startsWith("$key ")
  }
  fun problem(context: android.content.Context): String? = when {
    !AssistantAvailability.available(context) -> "Hãy bật trình đọc màn hình Meridian trước"
    !MeridianVoiceInteractionService.isDefaultAssistant(context) -> "Hãy chọn Meridian làm trợ lý mặc định trước"
    !ZipformerModels.get(context).isInstalled() -> "Hãy cài hoặc cập nhật Nhập giọng nói ngoại tuyến trong Kho ứng dụng"
    !com.google.android.accessibility.talkback.appstore.FeaturePlugins.isOfflineDictationInstalled(context) -> "Hãy cài Nhập giọng nói ngoại tuyến trong Kho ứng dụng"
    !validPhrase(phrase(context)) -> "Từ đánh thức chưa hợp lệ"
    else -> null
  }
}
