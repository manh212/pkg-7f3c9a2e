package com.google.android.accessibility.talkback.livescreencontrol

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.CheckBoxPreference
import androidx.preference.DropDownPreference
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment
import com.google.android.accessibility.talkback.recognition.DescriptionTarget
import com.google.android.accessibility.talkback.recognition.LiveRecognitionActivity
import com.google.android.accessibility.talkback.recognition.RecognitionMode
import com.google.android.accessibility.talkback.recognition.showDescriptionSettings
import kotlinx.coroutines.launch

open class LiveScreenControlFragment : TalkBackPreferenceFragment(R.xml.live_screen_control_preferences) {
    protected open val initialMode: String? = null
    private lateinit var mode: DropDownPreference
    private lateinit var toggle: Preference
    private lateinit var microphone: CheckBoxPreference
    private lateinit var control: CheckBoxPreference
    private lateinit var flash: CheckBoxPreference
    private lateinit var lens: Preference
    private var dialog: AlertDialog? = null
    private var front = false
    private var wasRunning = false
    private var awaitingStart = false
    private val camera get() = mode.value == "camera"
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!isAdded || !::microphone.isInitialized) return@registerForActivityResult
        microphone.isChecked = granted
        if (!granted) Toast.makeText(requireContext(), "Chưa cấp quyền micro", Toast.LENGTH_SHORT).show()
        applyOptions()
    }

    override fun getTitle() = "Trợ lý trực tuyến"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        super.onCreatePreferences(savedInstanceState, rootKey)
        mode = requireNotNull(findPreference("pref_online_assistant_mode"))
        toggle = requireNotNull(findPreference(LiveScreenControlSettings.PREF_TOGGLE))
        control = requireNotNull(findPreference("pref_online_assistant_control"))
        microphone = requireNotNull(findPreference("pref_screen_assistant_mic"))
        flash = requireNotNull(findPreference("pref_online_assistant_flash"))
        lens = requireNotNull(findPreference("pref_online_assistant_lens"))
        if (LiveScreenControlService.isRunning()) mode.value = "screen"
        else if (savedInstanceState == null) initialMode?.let { mode.value = it }
        mode.summaryProvider = androidx.preference.ListPreference.SimpleSummaryProvider.getInstance()
        mode.setOnPreferenceChangeListener { _, value ->
            if (LiveScreenControlService.isRunning() || LiveScreenControlService.hasPendingStart()) {
                LiveScreenControlService.stop(requireContext())
            }
            mode.value = value.toString()
            microphone.isChecked = false
            control.isChecked = false
            flash.isChecked = false
            front = false
            refresh()
            true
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
        lens.setOnPreferenceClickListener {
            front = !front
            flash.isChecked = false
            refresh()
            true
        }
        toggle.setOnPreferenceClickListener {
            when {
                camera -> {
                    startActivity(Intent(requireContext(), LiveRecognitionActivity::class.java)
                        .putExtra(LiveRecognitionActivity.EXTRA_MODE, RecognitionMode.CAMERA_ASSISTANT.name)
                        .putExtra(LiveRecognitionActivity.EXTRA_CAMERA_ASSISTANT_ONLY, true)
                        .putExtra("assistant_front", front)
                        .putExtra("assistant_flash", flash.isChecked)
                        .putExtra("assistant_mic", microphone.isChecked))
                    microphone.isChecked = false
                    flash.isChecked = false
                }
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
                val target = if (camera) DescriptionTarget.CAMERA else DescriptionTarget.SCREEN
                dialog = showDescriptionSettings(requireContext(), target) {
                    dialog = null
                    LiveScreenControlService.refreshSettings()
                }
            }
            true
        }
        refresh()
    }

    private fun applyOptions() {
        if (!camera && LiveScreenControlService.isRunning()) {
            LiveScreenControlService.configure(control.isChecked, microphone.isChecked)
            refresh()
        }
    }

    private fun refresh() {
        val state = LiveScreenControlService.uiState.value
        val running = !camera && LiveScreenControlService.isRunning()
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
        toggle.summary = if (camera) null else state.lastError ?: state.status.takeIf { running }
        control.isVisible = !camera
        flash.isVisible = camera
        lens.isVisible = camera
        lens.title = if (front) "Chuyển sang camera sau" else "Chuyển sang camera trước"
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
