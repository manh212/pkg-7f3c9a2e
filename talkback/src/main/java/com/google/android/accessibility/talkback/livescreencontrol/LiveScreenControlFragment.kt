package com.google.android.accessibility.talkback.livescreencontrol

import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.media.AudioAttributes
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment
import com.google.android.accessibility.talkback.subtitles.GeminiVoices
import com.google.android.accessibility.talkback.subtitles.VoicePreview
import com.google.android.accessibility.utils.SharedPreferencesUtils
import kotlinx.coroutines.launch

class LiveScreenControlFragment : TalkBackPreferenceFragment(R.xml.live_screen_control_preferences) {

    private var voiceDialog: AlertDialog? = null

    override fun getTitle(): CharSequence = getText(R.string.title_pref_live_screen_control)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        if (!LiveScreenControlSettings.isSupported()) {
            super.onCreatePreferences(savedInstanceState, rootKey)
            preferenceScreen?.removeAll()
            preferenceScreen?.addPreference(Preference(requireContext()).apply {
                title = getString(R.string.live_screen_control_requires_android_13)
                isEnabled = false
            })
            return
        }
        LiveScreenControlSettings.model(SharedPreferencesUtils.getSharedPreferences(requireContext()))
        super.onCreatePreferences(savedInstanceState, rootKey)

        findPreference<SwitchPreferenceCompat>(LiveScreenControlSettings.PREF_TOGGLE)?.apply {
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val ctx = context
                val enable = newValue == true
                if (!enable) {
                    LiveScreenControlService.stop(ctx)
                    true
                } else {
                    if (!TalkBackService.isServiceActive()) {
                        Toast.makeText(ctx, R.string.live_screen_control_need_service, Toast.LENGTH_SHORT).show()
                        return@setOnPreferenceChangeListener false
                    }
                    val prefs = SharedPreferencesUtils.getSharedPreferences(ctx)
                    if (GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY).isBlank()) {
                        Toast.makeText(ctx, R.string.live_screen_control_need_shared_api_key, Toast.LENGTH_LONG).show()
                        return@setOnPreferenceChangeListener false
                    }
                    if (!LiveScreenControlService.hasPendingStart()) {
                        AlertDialog.Builder(requireContext())
                            .setTitle("Bắt đầu điều khiển điện thoại?")
                            .setMessage("Meridian gửi toàn màn hình, micro và âm thanh ứng dụng được phép thu đến Google, kể cả khi đổi ứng dụng. AI có thể chạm, vuốt, nhập chữ và điều hướng theo lệnh. Phiên có thể tính phí. Dùng tai nghe, tránh nội dung riêng tư. Chọn Dừng trong thông báo để kết thúc.")
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton("Bắt đầu") { _, _ -> LiveScreenControlActivity.startSession(ctx) }
                            .show()
                    }
                    false
                }
            }
        }

        findPreference<Preference>(LiveScreenControlSettings.PREF_VOICE_SETTINGS)?.setOnPreferenceClickListener {
            if (voiceDialog == null) {
                voiceDialog = showLiveScreenVoiceSettings(requireContext()) {
                    voiceDialog = null
                    updateVoiceSummary()
                }
            }
            true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!LiveScreenControlSettings.isSupported()) return
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                LiveScreenControlService.uiState.collect { state ->
                    updateToggleUi(state)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!LiveScreenControlSettings.isSupported()) return
        updateToggleUi(LiveScreenControlService.uiState.value)
        updateSharedApiKeySummary()
        updateVoiceSummary()
    }

    override fun onStop() {
        voiceDialog?.dismiss()
        voiceDialog = null
        super.onStop()
    }

    private fun updateToggleUi(state: LiveScreenControlService.UiState) {
        findPreference<SwitchPreferenceCompat>(LiveScreenControlSettings.PREF_TOGGLE)?.apply {
            isChecked = state.running
            summary = state.lastError ?: state.status
        }
    }

    private fun updateSharedApiKeySummary() {
        val ctx = context ?: return
        val prefs = SharedPreferencesUtils.getSharedPreferences(ctx)
        val hasKey = GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY).isNotBlank()
        findPreference<Preference>("pref_live_screen_control_shared_api_key")?.summary = getString(
            if (hasKey) {
                R.string.live_screen_control_api_key_shared_ready
            } else {
                R.string.live_screen_control_api_key_shared_missing
            },
        )
    }

    private fun updateVoiceSummary() {
        val ctx = context ?: return
        val prefs = SharedPreferencesUtils.getSharedPreferences(ctx)
        val voice = LiveScreenControlSettings.voiceName(prefs)
        val channelLabel = if (LiveScreenControlSettings.audioChannel(prefs) == LiveScreenControlSettings.CHANNEL_MEDIA) {
            "Nghe nhìn"
        } else {
            "Trợ năng"
        }
        val volume = LiveScreenControlSettings.voiceVolume(prefs)
        val duckText = if (LiveScreenControlSettings.duckAudio(prefs)) " · Tự giảm âm gốc" else ""
        findPreference<Preference>(LiveScreenControlSettings.PREF_VOICE_SETTINGS)?.summary =
            "${GeminiVoices.label(voice)} · $channelLabel · $volume%$duckText"
    }

    private fun showLiveScreenVoiceSettings(
        context: Context,
        onDismiss: () -> Unit,
    ): AlertDialog {
        val prefs = SharedPreferencesUtils.getSharedPreferences(context)
        val currentVoice = LiveScreenControlSettings.voiceName(prefs)
        val currentMedia = LiveScreenControlSettings.audioChannel(prefs) == LiveScreenControlSettings.CHANNEL_MEDIA
        val currentVolume = LiveScreenControlSettings.voiceVolume(prefs)
        val currentDuck = LiveScreenControlSettings.duckAudio(prefs)
        val preview = VoicePreview()

        val padding = (context.resources.displayMetrics.density * 20).toInt()
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, padding / 2)
        }
        fun label(parent: LinearLayout, title: String, field: View): TextView {
            field.id = View.generateViewId()
            val name = TextView(context).apply {
                text = title
                labelFor = field.id
            }
            parent.addView(name)
            parent.addView(field, LinearLayout.LayoutParams(-1, -2))
            return name
        }
        fun choices(parent: LinearLayout, title: String, items: List<String>, selected: Int): Spinner {
            val spinner = Spinner(context).apply {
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

        val names = GeminiVoices.names
        val preset = choices(column, "Giọng AI", names.map(GeminiVoices::label), names.indexOf(currentVoice))
        val channel = choices(column, "Kênh âm thanh", listOf("Trợ năng", "Nghe nhìn"), if (currentMedia) 1 else 0)
        val volume = SeekBar(context).apply {
            max = 100
            progress = currentVolume
        }
        val level = label(column, "Âm lượng giọng AI, $currentVolume%", volume)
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
                        val usage = if (channel.selectedItemPosition == 1) {
                            AudioAttributes.USAGE_MEDIA
                        } else {
                            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
                        }
                        preview.play(
                            key,
                            names[preset.selectedItemPosition],
                            usage,
                            volume.progress,
                            SAMPLE_TEXT,
                        ) {
                            Toast.makeText(context, "Không nghe thử được giọng này", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        column.addView(listen)
        val duck = CheckBox(context).apply {
            text = "Tự giảm âm thanh gốc khi nói"
            isChecked = currentDuck
        }
        column.addView(duck)

        val listener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                preview.stop()
            }
        }
        listOf(preset, channel).forEach { it.onItemSelectedListener = listener }

        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.live_screen_control_voice_settings_title)
            .setView(ScrollView(context).apply { addView(column) })
            .setPositiveButton("Lưu", null)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener {
                preview.stop()
                onDismiss()
            }
            .show()

        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            LiveScreenControlSettings.saveVoiceSettings(
                prefs = prefs,
                voice = names[preset.selectedItemPosition],
                isMediaChannel = channel.selectedItemPosition == 1,
                volume = volume.progress,
                duck = duck.isChecked,
            )
            dialog.dismiss()
        }
        return dialog
    }

    companion object {
        private const val SAMPLE_TEXT = "Đang ở màn hình chính, có nút Cài đặt ở giữa."
    }
}
