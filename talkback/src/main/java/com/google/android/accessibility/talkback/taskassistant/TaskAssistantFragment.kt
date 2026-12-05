package com.google.android.accessibility.talkback.taskassistant

import android.os.Bundle
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment

/**
 * Host shell for "Cài đặt trợ lý". Delegates its entire Settings UI to the dynamically loaded
 * {@code meridian_assistant.mpk} plugin so both UI and Assistant logic can be updated independently
 * through the App Store without updating the main Meridian APK.
 */
class TaskAssistantFragment : TalkBackPreferenceFragment(R.xml.task_assistant_preferences) {

  override fun getTitle(): CharSequence = getText(R.string.title_pref_task_assistant)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    rebuildFromPlugin()
  }

  override fun onResume() {
    super.onResume()
    val ctx = context ?: return
    val plugin = MeridianAssistantIntegration.getPlugin(ctx)
    if (plugin != null) {
      plugin.onSettingsResume(this, MeridianAssistantIntegration.hostCallbacks)
    } else {
      rebuildFromPlugin()
    }
  }

  private fun rebuildFromPlugin() {
    val ctx = context ?: return
    val screen = preferenceScreen ?: return
    screen.removeAll()
    val plugin = MeridianAssistantIntegration.getPlugin(ctx)
    if (plugin != null) {
      plugin.buildSettingsScreen(this, screen, MeridianAssistantIntegration.hostCallbacks)
    } else {
      screen.addPreference(
        Preference(ctx).apply {
          key = "meridian_assistant_install_prompt"
          title = "Cài đặt Trợ lý Meridian"
          summary = "Trợ lý Meridian đã được tách sang Kho ứng dụng để cập nhật nhanh. Nhấn để mở Kho ứng dụng và cài đặt."
          setOnPreferenceClickListener {
            MeridianAssistantIntegration.hostCallbacks.openAppStore(this@TaskAssistantFragment)
            true
          }
        }
      )
    }
  }

  companion object {
    const val PREF_DEFAULT_CALL_PLATFORM = "pref_assistant_default_call_platform"
    const val PREF_DEFAULT_MESSAGE_PLATFORM = "pref_assistant_default_message_platform"
    const val PREF_CONFIRM_BEFORE_SEND = "pref_assistant_confirm_before_send"
  }
}
