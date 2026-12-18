package com.google.android.accessibility.talkback.taskassistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.preference.ListPreference
import androidx.preference.EditTextPreference
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoicePrefs
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.utils.SharedPreferencesUtils
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlFragment
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlSettings
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment

/**
 * Host shell for "Cài đặt trợ lý". Delegates its entire Settings UI to the dynamically loaded
 * {@code meridian_assistant.mpk} plugin so both UI and Assistant logic can be updated independently
 * through the App Store without updating the main Meridian APK.
 */
class TaskAssistantFragment : TalkBackPreferenceFragment(R.xml.task_assistant_preferences) {

  private var renderedPlugin: com.google.android.accessibility.talkback.appstore.AssistantPluginBridge? = null

  override fun getTitle(): CharSequence = getText(R.string.title_pref_task_assistant)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    rebuildFromPlugin()
  }

  override fun onResume() {
    super.onResume()
    val ctx = context ?: return
    if (AssistantWakeSettings.enabled(ctx) && AssistantWakeSettings.problem(ctx) == null &&
      ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) AssistantWakeService.start(ctx)
    val plugin = MeridianAssistantIntegration.getPlugin(ctx)
    if (plugin !== renderedPlugin) {
      rebuildFromPlugin()
    } else if (plugin != null) {
      plugin.onSettingsResume(this, MeridianAssistantIntegration.hostCallbacks)
      refreshSystemControls()
      refreshLiveScreenControlEntry()
    } else {
      rebuildFromPlugin()
    }
  }

  private fun rebuildFromPlugin() {
    val ctx = context ?: return
    val screen = preferenceScreen ?: return
    screen.removeAll()
    val plugin = MeridianAssistantIntegration.getPlugin(ctx)
    renderedPlugin = plugin
    if (plugin != null) {
      plugin.buildSettingsScreen(this, screen, MeridianAssistantIntegration.hostCallbacks)
      addAudioControls()
      addLiveScreenControlEntry(inMiddle = true)
      addSystemControls()
    } else {
      screen.addPreference(
        Preference(ctx).apply {
          key = "meridian_assistant_install_prompt"
          title = "Cài đặt Trợ lý Meridian"
          order = 10
          setOnPreferenceClickListener {
            MeridianAssistantIntegration.hostCallbacks.openAppStore(this@TaskAssistantFragment)
            true
          }
        }
      )
      addLiveScreenControlEntry(inMiddle = false)
    }
  }

  private val speechChanged: () -> Unit = {
    if (isAdded) renderedPlugin?.onSettingsResume(this, MeridianAssistantIntegration.hostCallbacks)
  }

  override fun onStart() {
    super.onStart()
    val ctx = context ?: return
    com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceModels.get(ctx).addListener(speechChanged)
    SharedPreferencesUtils.getSharedPreferences(ctx).registerOnSharedPreferenceChangeListener(wakeStateChanged)
  }

  override fun onStop() {
    context?.let { ctx ->
      com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceModels.get(ctx).removeListener(speechChanged)
      SharedPreferencesUtils.getSharedPreferences(ctx).unregisterOnSharedPreferenceChangeListener(wakeStateChanged)
    }
    super.onStop()
  }

  private val wakeStateChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
    if (key == AssistantWakeService.STATE && isAdded) refreshSystemControls()
  }

  private var pendingWake = false

  private fun addLiveScreenControlEntry(inMiddle: Boolean) {
    val ctx = context ?: return
    val screen = preferenceScreen ?: return
    if (inMiddle) {
      findPreference<PreferenceCategory>("assistant_category_behavior")?.order = 10
      findPreference<PreferenceCategory>("assistant_category_ai")?.order = 20
      findPreference<PreferenceCategory>("assistant_category_communication")?.order = 40
      findPreference<PreferenceCategory>("assistant_category_customize")?.order = 50
    }
    val category = PreferenceCategory(ctx).apply {
      key = KEY_LIVE_SCREEN_CONTROL_CATEGORY
      title = getString(R.string.live_screen_control_category_entry)
      order = if (inMiddle) 30 else 20
    }
    screen.addPreference(category)
    category.addPreference(
      Preference(ctx).apply {
        key = KEY_LIVE_SCREEN_CONTROL_ENTRY
        title = getString(R.string.title_pref_live_screen_control)
        fragment = LiveScreenControlFragment::class.java.name
      }
    )
    refreshLiveScreenControlEntry()
  }

  private fun refreshLiveScreenControlEntry() {
    val entry = findPreference<Preference>(KEY_LIVE_SCREEN_CONTROL_ENTRY) ?: return
    entry.isEnabled = LiveScreenControlSettings.isSupported()
    entry.summary = getString(when {
      !entry.isEnabled -> R.string.live_screen_control_requires_android_13
      LiveScreenControlService.isRunning() -> R.string.summary_pref_live_screen_control_on
      else -> R.string.summary_pref_live_screen_control_off
    })
  }

  private fun addSystemControls() {
    val ctx = context ?: return
    val category = findPreference<PreferenceCategory>("assistant_category_customize") ?: return
    findPreference<Preference>("assistant_default_system")?.order = 0
    findPreference<Preference>("task_assistant_open")?.order = 3
    category.addPreference(SwitchPreferenceCompat(ctx).apply {
      key = AssistantWakeSettings.ENABLED
      title = "Gọi bằng từ đánh thức"
      order = 1
      isPersistent = false
      setOnPreferenceChangeListener { _, value ->
        if (value == false) { setWake(false); true }
        else if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
          pendingWake = true
          requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
          false
        } else setWake(true)
      }
    })
    category.addPreference(EditTextPreference(ctx).apply {
      key = AssistantWakeSettings.PHRASE
      title = "Từ đánh thức"
      order = 2
      dialogTitle = title
      isPersistent = false
      setOnPreferenceChangeListener { _, value ->
        val phrase = value.toString().trim()
        if (!AssistantWakeSettings.validPhrase(phrase)) {
          Toast.makeText(ctx, "Hãy nhập từ đánh thức từ 2 đến 5 từ, tối đa 60 ký tự", Toast.LENGTH_SHORT).show()
          false
        } else {
          SharedPreferencesUtils.getSharedPreferences(ctx).edit().putString(key, phrase).apply()
          summary = phrase
          true
        }
      }
    })
    refreshSystemControls()
  }

  private fun addAudioControls() {
    val ctx = context ?: return
    findPreference<PreferenceCategory>("assistant_category_behavior")?.addPreference(
      ListPreference(ctx).apply {
        key = AssistantVoicePrefs.PREF_STREAM
        title = "Kênh phát âm thanh trợ lý"
        entries = arrayOf("Trợ năng", "Nhạc", "Chuông", "Cuộc gọi")
        entryValues = arrayOf("accessibility", "media", "ring", "call")
        isPersistent = false
        val selected = AssistantVoicePrefs.stream(ctx)
        value = selected
        setDefaultValue(selected)
        setOnPreferenceChangeListener { _, value ->
          SharedPreferencesUtils.getSharedPreferences(ctx).edit().putString(key, value.toString()).apply()
          true
        }
        summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        order = 1
      })
    findPreference<Preference>("assistant_voice")?.order = 0
    findPreference<Preference>(PREF_CONFIRM_BEFORE_SEND)?.apply {
      title = "Xác nhận trước khi làm việc quan trọng"
      summary = null
    }
  }

  private fun setWake(enabled: Boolean): Boolean {
    val ctx = context ?: return false
    val problem = if (enabled) AssistantWakeSettings.problem(ctx) else null
    if (problem != null) {
      Toast.makeText(ctx, problem, Toast.LENGTH_SHORT).show()
      refreshSystemControls()
      return false
    }
    val prefs = SharedPreferencesUtils.getSharedPreferences(ctx)
    prefs.edit().putBoolean(AssistantWakeSettings.ENABLED, enabled).apply()
    if (enabled && !AssistantWakeService.start(ctx)) {
      prefs.edit().putBoolean(AssistantWakeSettings.ENABLED, false).apply()
      Toast.makeText(ctx, "Chưa khởi động được nghe nền. Hãy thử lại", Toast.LENGTH_SHORT).show()
      refreshSystemControls()
      return false
    }
    if (!enabled) ctx.stopService(Intent(ctx, AssistantWakeService::class.java))
    refreshSystemControls()
    return true
  }

  private fun refreshSystemControls() {
    val ctx = context ?: return
    findPreference<Preference>("assistant_default_system")?.summary =
      if (MeridianVoiceInteractionService.isDefaultAssistant(ctx)) "Meridian" else "Chưa chọn Meridian"
    findPreference<SwitchPreferenceCompat>(AssistantWakeSettings.ENABLED)?.apply {
      isChecked = AssistantWakeSettings.enabled(ctx)
      summary = AssistantWakeService.status(ctx)
    }
    findPreference<EditTextPreference>(AssistantWakeSettings.PHRASE)?.apply {
      text = AssistantWakeSettings.phrase(ctx)
      summary = text
    }
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode == 2 && pendingWake) {
      pendingWake = false
      if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) setWake(true)
    }
  }

  companion object {
    const val PREF_DEFAULT_CALL_PLATFORM = "pref_assistant_default_call_platform"
    const val PREF_DEFAULT_MESSAGE_PLATFORM = "pref_assistant_default_message_platform"
    const val PREF_CONFIRM_BEFORE_SEND = "pref_assistant_confirm_before_send"
    const val KEY_LIVE_SCREEN_CONTROL_CATEGORY = "assistant_category_live_screen_control"
    const val KEY_LIVE_SCREEN_CONTROL_ENTRY = "pref_live_screen_control_entry"
  }
}
