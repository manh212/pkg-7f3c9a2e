package com.google.android.accessibility.talkback.taskassistant

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.utils.SharedPreferencesUtils

class AssistantSystemSettingsActivity : Activity() {
  private lateinit var wake: Switch
  private lateinit var status: TextView
  private lateinit var phrase: EditText
  private var refreshing = false
  private val models by lazy { ZipformerModels.get(this) }
  private val modelChanged: () -> Unit = { refresh() }

  override fun onCreate(state: Bundle?) {
    super.onCreate(state)
    if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) { finish(); return }
    val column = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      val pad = (16 * resources.displayMetrics.density).toInt()
      setPadding(pad, pad, pad, pad)
    }
    fun button(name: String, action: () -> Unit) = Button(this).apply { text = name; setOnClickListener { action() }; column.addView(this) }
    column.addView(TextView(this).apply { text = "Trợ lý hệ thống và đánh thức"; textSize = 22f })
    status = TextView(this).also { column.addView(it) }
    button("Chọn trợ lý mặc định") {
      if (Build.VERSION.SDK_INT >= 29) {
        val roles = getSystemService(RoleManager::class.java)
        if (roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true) {
          startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT), 1)
          return@button
        }
      }
      runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
        .onFailure { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
    }
    wake = Switch(this).apply {
      text = "Gọi bằng từ đánh thức"
      isChecked = AssistantWakeSettings.enabled(this@AssistantSystemSettingsActivity)
      setOnCheckedChangeListener { _, enabled ->
        if (refreshing) return@setOnCheckedChangeListener
        if (enabled && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
          isChecked = false
          requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        } else if (enabled && AssistantWakeSettings.problem(this@AssistantSystemSettingsActivity) != null) {
          isChecked = false
          Toast.makeText(this@AssistantSystemSettingsActivity, AssistantWakeSettings.problem(this@AssistantSystemSettingsActivity), Toast.LENGTH_LONG).show()
        } else {
          SharedPreferencesUtils.getSharedPreferences(this@AssistantSystemSettingsActivity).edit()
            .putBoolean(AssistantWakeSettings.ENABLED, enabled).apply()
          if (enabled) {
            if (!AssistantWakeService.start(this@AssistantSystemSettingsActivity)) {
            SharedPreferencesUtils.getSharedPreferences(this@AssistantSystemSettingsActivity).edit()
              .putBoolean(AssistantWakeSettings.ENABLED, false).apply()
            isChecked = false
            Toast.makeText(this@AssistantSystemSettingsActivity, "Chưa khởi động được nghe nền. Hãy thử lại", Toast.LENGTH_LONG).show()
          }
          } else stopService(Intent(this@AssistantSystemSettingsActivity, AssistantWakeService::class.java))
        }
      }
    }
    column.addView(wake)
    phrase = EditText(this).apply { hint = "Từ đánh thức"; setText(AssistantWakeSettings.phrase(this@AssistantSystemSettingsActivity)) }
    column.addView(phrase)
    button("Lưu từ đánh thức") {
      val value = phrase.text.toString().trim()
      if (!AssistantWakeSettings.validPhrase(value)) Toast.makeText(this, "Hãy nhập từ đánh thức từ 2 đến 5 từ, tối đa 60 ký tự", Toast.LENGTH_LONG).show()
      else {
        SharedPreferencesUtils.getSharedPreferences(this).edit().putString(AssistantWakeSettings.PHRASE, value).apply()
        Toast.makeText(this, "Đã lưu từ đánh thức", Toast.LENGTH_SHORT).show()
      }
    }
    column.addView(TextView(this).apply { text = "Nhận diện trên điện thoại. Chỉ hoạt động khi trình đọc màn hình Meridian đang bật. Khi nghe nền có thông báo để dừng. Chưa tải mô hình hoặc chưa cài Nhập giọng nói ngoại tuyến thì chưa thể bật." })
    button("Tải mô hình giọng nói") { models.startDownload(); refresh() }
    button("Chọn AI hỏi đáp") {
      val picker = TaskAiPicker(this)
      android.app.AlertDialog.Builder(this).setTitle("AI của trợ lý").setView(picker)
        .setPositiveButton("Đóng", null).show()
    }
    button("Đóng") { finish() }
    setContentView(ScrollView(this).apply { addView(column) })
    models.addListener(modelChanged)
    refresh()
  }

  private fun refresh() {
    if (!::status.isInitialized) return
    val model = when (val state = models.state) {
      is ZipformerModels.State.Downloading -> "Đang tải giọng nói: ${models.percent(state)}%"
      is ZipformerModels.State.Failed -> "Tải mô hình chưa hoàn tất"
      else -> if (models.isInstalled()) "Đã có mô hình giọng nói" else "Chưa tải mô hình giọng nói"
    }
    status.text = (if (MeridianVoiceInteractionService.isDefaultAssistant(this)) "Meridian là trợ lý mặc định. " else "Chưa chọn Meridian làm trợ lý mặc định. ") + model
    if (::wake.isInitialized) { refreshing = true; wake.isChecked = AssistantWakeSettings.enabled(this); refreshing = false }
  }

  override fun onResume() { super.onResume(); refresh() }
  override fun onDestroy() { if (::status.isInitialized) models.removeListener(modelChanged); super.onDestroy() }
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
    !ZipformerModels.get(context).isInstalled() -> "Hãy tải mô hình giọng nói trước"
    !com.google.android.accessibility.talkback.appstore.FeaturePlugins.isOfflineDictationInstalled(context) -> "Hãy cài Nhập giọng nói ngoại tuyến trong Kho ứng dụng"
    !validPhrase(phrase(context)) -> "Từ đánh thức chưa hợp lệ"
    else -> null
  }
}
