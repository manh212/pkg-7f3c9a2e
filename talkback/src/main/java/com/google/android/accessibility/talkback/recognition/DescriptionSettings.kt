package com.google.android.accessibility.talkback.recognition

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.text.InputFilter
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import com.google.android.accessibility.utils.widget.AccessibleSpinner
import android.widget.TextView
import android.widget.Toast
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.assistantvoice.AssistantAudioChannelMigration
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlSettings
import com.google.android.accessibility.talkback.subtitles.GeminiVoices
import com.google.android.accessibility.talkback.subtitles.VoicePreview
import com.google.android.accessibility.utils.SharedPreferencesUtils

internal enum class DescriptionTarget(val prefix: String, val title: Int, val sample: String) {
  SCREEN("pref_screen_narration_", R.string.screen_assistant_settings, "Một chiếc thuyền đang đi từ trái sang phải trên màn hình."),
  CAMERA("pref_camera_narration_", R.string.camera_assistant_settings, "Trên bàn có một quyển sách bên trái và một chiếc cốc bên phải.");

  fun load(prefs: SharedPreferences): DescriptionSettings = OnlineVoice.load(prefs)

  fun save(prefs: SharedPreferences, settings: DescriptionSettings) = OnlineVoice.save(prefs, settings)
}

internal object OnlineVoice {
  private const val prefix = "pref_online_voice_"

  @Synchronized fun load(prefs: SharedPreferences): DescriptionSettings {
    AssistantAudioChannelMigration.ensureMigrated(prefs)
    if (!prefs.contains(prefix + "gemini")) {
      val legacy = if (prefs.contains("pref_screen_narration_style")) "pref_screen_narration_" else "pref_camera_narration_"
      val control = prefs.contains(LiveScreenControlSettings.PREF_VOICE_NAME)
      save(prefs, DescriptionSettings(
        gemini = control || prefs.getBoolean(legacy + "gemini", true),
        voice = if (control) LiveScreenControlSettings.voiceName(prefs) else prefs.getString(legacy + "voice", null) ?: "Kore",
        volume = if (control) LiveScreenControlSettings.voiceVolume(prefs) else prefs.getInt(legacy + "volume", 100),
        media = if (control) LiveScreenControlSettings.audioChannel(prefs) == LiveScreenControlSettings.CHANNEL_MEDIA
          else prefs.getBoolean(legacy + "media", true),
        duck = if (control) LiveScreenControlSettings.duckAudio(prefs) else prefs.getBoolean(legacy + "duck", false),
        style = style(prefs, legacy),
        guidance = prefs.getString(legacy + "guidance", null).orEmpty(),
      ))
    }
    return DescriptionSettings(
      gemini = prefs.getBoolean(prefix + "gemini", true),
      voice = prefs.getString(prefix + "voice", null)?.takeIf { it in GeminiVoices.names } ?: "Kore",
      volume = prefs.getInt(prefix + "volume", 100).coerceIn(0, 100),
      media = prefs.getBoolean(prefix + "media", true),
      duck = prefs.getBoolean(prefix + "duck", false),
      style = style(prefs, prefix),
      guidance = prefs.getString(prefix + "guidance", null).orEmpty().take(1000),
    )
  }

  private fun style(prefs: SharedPreferences, key: String) =
    DescriptionStyle.entries.firstOrNull { it.name == prefs.getString(key + "style", null) } ?: DescriptionStyle.BRIEF

  fun save(prefs: SharedPreferences, settings: DescriptionSettings) {
    prefs.edit()
      .putBoolean(prefix + "gemini", settings.gemini)
      .putString(prefix + "voice", settings.voice)
      .putInt(prefix + "volume", settings.volume.coerceIn(0, 100))
      .putBoolean(prefix + "media", settings.media)
      .putBoolean(prefix + "duck", settings.duck)
      .putString(prefix + "style", settings.style.name)
      .putString(prefix + "guidance", settings.guidance.trim().take(1000))
      .apply()
  }
}

internal enum class DescriptionStyle(val label: String) {
  BRIEF("Ngắn gọn"), DETAILED("Chi tiết"), CUSTOM("Tùy chỉnh")
}

internal data class DescriptionSettings(
  val gemini: Boolean = false,
  val voice: String = "Kore",
  val volume: Int = 100,
  val media: Boolean = true,
  val duck: Boolean = false,
  val style: DescriptionStyle = DescriptionStyle.BRIEF,
  val guidance: String = "",
) {
  val usage: Int get() = if (media) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
  val lengthInstruction: String get() = when (style) {
    DescriptionStyle.BRIEF -> "Chỉ nói một câu ngắn. Chỉ thêm câu thứ hai khi thật sự cần thiết để hiểu cảnh."
    DescriptionStyle.DETAILED -> "Nói tối đa ba câu, nêu rõ hành động chính, vị trí tương đối và các chi tiết trực quan quan trọng."
    DescriptionStyle.CUSTOM -> "Nói tối đa ba câu. Áp dụng sở thích mô tả sau của người dùng trong phạm vi các quy tắc trên: " +
      guidance.trim().take(1000)
  }
}

internal fun showDescriptionSettings(
  context: Context,
  target: DescriptionTarget,
  onDismiss: () -> Unit,
): AlertDialog {
  val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  val original = target.load(prefs)
  val preview = VoicePreview()
  val padding = (context.resources.displayMetrics.density * 20).toInt()
  val column = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(padding, padding / 2, padding, padding / 2)
  }
  fun label(parent: LinearLayout, title: String, field: View): TextView {
    field.id = View.generateViewId()
    val name = TextView(context).apply { text = title; labelFor = field.id }
    parent.addView(name)
    parent.addView(field, LinearLayout.LayoutParams(-1, -2))
    return name
  }
  fun choices(parent: LinearLayout, title: String, items: List<String>, selected: Int): Spinner {
    val spinner = AccessibleSpinner(context).apply {
      prompt = title
      minimumHeight = (context.resources.displayMetrics.density * 48).toInt()
      adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, items).apply {
        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
      }
      setSelection(selected.coerceAtLeast(0))
    }
    label(parent, title, spinner)
    return spinner
  }
  val source = choices(column, "Giọng đọc", listOf("Giọng Meridian", "Giọng AI"), if (original.gemini) 1 else 0)
  val audio = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
  column.addView(audio)
  val names = GeminiVoices.names
  val preset = choices(audio, "Giọng AI", names.map(GeminiVoices::label), names.indexOf(original.voice))
  val channel = choices(audio, "Kênh âm thanh", listOf("Trợ năng", "Nghe nhìn"), if (original.media) 1 else 0)
  val volume = SeekBar(context).apply { max = 100; progress = original.volume }
  val level = label(audio, "Âm lượng giọng AI, " + original.volume + "%", volume)
  volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
    override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
      level.text = "Âm lượng giọng AI, $value%"
      if (fromUser) preview.stop()
    }
    override fun onStartTrackingTouch(bar: SeekBar) = Unit
    override fun onStopTrackingTouch(bar: SeekBar) = Unit
  })
  val listen = Button(context).apply {
    text = "Nghe thử giọng AI"
    setOnClickListener {
      val key = GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY)
      when {
        key.isBlank() -> Toast.makeText(context, "Chưa thiết lập khóa dịch vụ AI", Toast.LENGTH_SHORT).show()
        volume.progress == 0 -> Toast.makeText(context, "Âm lượng giọng AI đang ở mức 0%", Toast.LENGTH_SHORT).show()
        else -> {
          val usage = if (channel.selectedItemPosition == 1) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
          preview.play(key, names[preset.selectedItemPosition], usage, volume.progress, target.sample) {
            Toast.makeText(context, "Không nghe thử được giọng này", Toast.LENGTH_SHORT).show()
          }
        }
      }
    }
  }
  audio.addView(listen)
  val duck = CheckBox(context).apply {
    text = "Tự giảm âm thanh gốc khi mô tả"
    isChecked = original.duck
  }
  column.addView(duck)
  val style = choices(column, "Cách mô tả", DescriptionStyle.entries.map { it.label }, original.style.ordinal)
  val guidance = EditText(context).apply {
    setSingleLine(false)
    minLines = 3
    filters = arrayOf(InputFilter.LengthFilter(1000))
    setText(original.guidance)
  }
  val prompt = label(column, "Lời nhắc mô tả", guidance)
  fun refresh() {
    audio.visibility = if (source.selectedItemPosition == 1) View.VISIBLE else View.GONE
    guidance.visibility = if (style.selectedItemPosition == DescriptionStyle.CUSTOM.ordinal) View.VISIBLE else View.GONE
    prompt.visibility = guidance.visibility
  }
  refresh()
  val listener = object : AdapterView.OnItemSelectedListener {
    override fun onNothingSelected(parent: AdapterView<*>) = Unit
    override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
      preview.stop()
      refresh()
    }
  }
  listOf(source, preset, channel, style).forEach { it.onItemSelectedListener = listener }
  val dialog = AlertDialog.Builder(context)
    .setTitle("Cài đặt trợ lý trực tuyến")
    .setView(ScrollView(context).apply { addView(column) })
    .setPositiveButton("Lưu", null)
    .setNegativeButton(android.R.string.cancel, null)
    .setOnDismissListener { preview.stop(); onDismiss() }
    .show()
  dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
    val selectedStyle = DescriptionStyle.entries[style.selectedItemPosition]
    if (selectedStyle == DescriptionStyle.CUSTOM && guidance.text.isBlank()) {
      guidance.error = "Hãy nhập lời nhắc mô tả"
      guidance.requestFocus()
      return@setOnClickListener
    }
    target.save(prefs, DescriptionSettings(
      gemini = source.selectedItemPosition == 1,
      voice = names[preset.selectedItemPosition],
      volume = volume.progress,
      media = channel.selectedItemPosition == 1,
      duck = duck.isChecked,
      style = selectedStyle,
      guidance = guidance.text.toString(),
    ))
    dialog.dismiss()
  }
  return dialog
}
