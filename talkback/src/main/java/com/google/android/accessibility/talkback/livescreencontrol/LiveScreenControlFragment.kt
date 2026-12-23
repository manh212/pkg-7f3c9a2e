package com.google.android.accessibility.talkback.livescreencontrol

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment
import com.google.android.accessibility.talkback.recognition.DescriptionTarget
import com.google.android.accessibility.talkback.recognition.LiveRecognition
import com.google.android.accessibility.talkback.recognition.ScreenAssistant
import com.google.android.accessibility.talkback.recognition.showDescriptionSettings
import com.google.android.accessibility.utils.SharedPreferencesUtils
import kotlinx.coroutines.launch

open class LiveScreenControlFragment : TalkBackPreferenceFragment(R.xml.live_screen_control_preferences) {
    private lateinit var camera: CheckBoxPreference
    private lateinit var toggle: Preference
    private lateinit var microphone: CheckBoxPreference
    private lateinit var control: CheckBoxPreference
    private var dialog: AlertDialog? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!isAdded || !::microphone.isInitialized) return@registerForActivityResult
        val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
        LiveScreenControlSettings.setMicrophoneEnabled(prefs, granted)
        if (!granted) Toast.makeText(requireContext(), "Chưa cấp quyền micro", Toast.LENGTH_SHORT).show()
        applyOptions()
        refresh()
    }

    override fun getTitle() = "Trợ lý trực tuyến"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        super.onCreatePreferences(savedInstanceState, rootKey)
        camera = requireNotNull(findPreference(LiveScreenControlSettings.PREF_CAMERA))
        toggle = requireNotNull(findPreference(LiveScreenControlSettings.PREF_TOGGLE))
        control = requireNotNull(findPreference(LiveScreenControlSettings.PREF_CONTROL))
        microphone = requireNotNull(findPreference(LiveScreenControlSettings.PREF_MICROPHONE))
        camera.setOnPreferenceChangeListener { _, value ->
            val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
            LiveScreenControlSettings.setCameraEnabled(prefs, value == true)
            applyOptions()
            refresh()
            false
        }
        control.setOnPreferenceChangeListener { _, value ->
            if (value == true && !LiveScreenControlSettings.isSupported()) {
                Toast.makeText(requireContext(), R.string.live_screen_control_requires_android_14, Toast.LENGTH_LONG).show()
                return@setOnPreferenceChangeListener false
            }
            val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
            LiveScreenControlSettings.setControlEnabled(prefs, value == true)
            applyOptions()
            refresh()
            false
        }
        microphone.setOnPreferenceChangeListener { _, value ->
            if (value == true && requireContext().checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
                LiveScreenControlSettings.setMicrophoneEnabled(prefs, value == true)
                applyOptions()
                refresh()
            }
            false
        }
        toggle.setOnPreferenceClickListener {
            ScreenAssistant.toggleOnline(requireContext())
            refresh()
            true
        }
        findPreference<Preference>(LiveScreenControlSettings.PREF_VOICE_SETTINGS)?.setOnPreferenceClickListener {
            if (dialog == null) {
                dialog = showDescriptionSettings(requireContext(), DescriptionTarget.SCREEN) {
                    dialog = null
                    LiveScreenControlService.refreshSettings()
                }
            }
            true
        }
        refresh()
    }

    private fun applyOptions() {
        if (LiveScreenControlService.isRunning()) {
            val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
            LiveScreenControlService.configure(
                LiveScreenControlSettings.isControlEnabled(prefs),
                LiveScreenControlSettings.isMicrophoneEnabled(prefs),
            )
        }
    }

    private fun refresh() {
        val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
        val state = LiveScreenControlService.uiState.value
        val screenRunning = LiveScreenControlService.isRunning()
        val cameraRunning = LiveRecognition.assistantCamera() != null
        val running = screenRunning || cameraRunning
        microphone.isChecked = LiveScreenControlSettings.isMicrophoneEnabled(prefs)
        control.isChecked = LiveScreenControlSettings.isControlEnabled(prefs)
        camera.isChecked = LiveScreenControlSettings.isCameraEnabled(prefs)
        toggle.title = if (running) "Dừng trợ lý" else "Mở trợ lý"
        toggle.summary = state.lastError ?: state.status.takeIf { screenRunning }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                LiveScreenControlService.uiState.collect { refresh() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onStop() {
        dialog?.dismiss()
        dialog = null
        super.onStop()
    }
}
