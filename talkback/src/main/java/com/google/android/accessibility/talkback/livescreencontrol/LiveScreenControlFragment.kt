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
import com.google.android.accessibility.talkback.recognition.ScreenAssistant
import com.google.android.accessibility.talkback.recognition.showDescriptionSettings
import kotlinx.coroutines.launch

open class LiveScreenControlFragment : TalkBackPreferenceFragment(R.xml.live_screen_control_preferences) {
    private lateinit var camera: CheckBoxPreference
    private lateinit var toggle: Preference
    private lateinit var microphone: CheckBoxPreference
    private lateinit var control: CheckBoxPreference
    private var dialog: AlertDialog? = null
    private var wasRunning = false
    private var awaitingStart = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!isAdded || !::microphone.isInitialized) return@registerForActivityResult
        microphone.isChecked = granted
        if (!granted) Toast.makeText(requireContext(), "Chưa cấp quyền micro", Toast.LENGTH_SHORT).show()
        applyOptions()
    }

    override fun getTitle() = "Trợ lý trực tuyến"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        super.onCreatePreferences(savedInstanceState, rootKey)
        camera = requireNotNull(findPreference("pref_online_assistant_camera"))
        toggle = requireNotNull(findPreference(LiveScreenControlSettings.PREF_TOGGLE))
        control = requireNotNull(findPreference("pref_online_assistant_control"))
        microphone = requireNotNull(findPreference("pref_screen_assistant_mic"))
        camera.setOnPreferenceChangeListener { _, _ ->
            val useMicrophone = microphone.isChecked
            awaitingStart = false
            control.isChecked = false
            microphone.isChecked = false
            ScreenAssistant.startCamera(requireContext(), useMicrophone)
            false
        }
        control.setOnPreferenceChangeListener { _, value ->
            if (value == true && !LiveScreenControlSettings.isSupported()) {
                Toast.makeText(requireContext(), R.string.live_screen_control_requires_android_14, Toast.LENGTH_LONG).show()
                return@setOnPreferenceChangeListener false
            }
            control.isChecked = value == true
            applyOptions()
            false
        }
        microphone.setOnPreferenceChangeListener { _, value ->
            if (value == true && requireContext().checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                microphone.isChecked = value == true
                applyOptions()
            }
            false
        }
        toggle.setOnPreferenceClickListener {
            when {
                LiveScreenControlService.isRunning() || LiveScreenControlService.hasPendingStart() ->
                    LiveScreenControlService.stop(requireContext())
                else -> {
                    awaitingStart = true
                    LiveScreenControlActivity.startSession(requireContext(), control.isChecked, microphone.isChecked)
                }
            }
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
            LiveScreenControlService.configure(control.isChecked, microphone.isChecked)
            refresh()
        }
    }

    private fun refresh() {
        val state = LiveScreenControlService.uiState.value
        val running = LiveScreenControlService.isRunning()
        if (running) {
            awaitingStart = false
            control.isChecked = state.control
            microphone.isChecked = state.microphone
        } else if (wasRunning || awaitingStart && !LiveScreenControlService.hasPendingStart()) {
            awaitingStart = false
            microphone.isChecked = false
            control.isChecked = false
        }
        wasRunning = running
        toggle.title = if (running) "Dừng trợ lý" else "Mở trợ lý"
        toggle.summary = state.lastError ?: state.status.takeIf { running }
        camera.isChecked = false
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
