package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.accessibility.talkback.R

class VnspeakSettingsActivity : Activity() {
  private var tts: TextToSpeech? = null
  private var releaseReaderWatch: Runnable? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!MeridianReaderGate.checkStart(this, VnspeakIntegration.PLUGIN_ID)) {
      finish()
      return
    }
    releaseReaderWatch = MeridianReaderGate.watchScreen(this, VnspeakIntegration.PLUGIN_ID)
    title = getString(R.string.vnspeak_title)
    val padding = (16 * resources.displayMetrics.density).toInt()
    val content = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(padding, padding, padding, padding)
    }
    setContentView(ScrollView(this).apply { addView(content) })
    if (!PluginManager.isInstalled(this, VnspeakIntegration.PLUGIN_ID)) {
      content.addView(TextView(this).apply { setText(R.string.vnspeak_not_installed) })
      return
    }
    val voices = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
    val selected = VnspeakIntegration.selectedVoice(this)
    for ((id, name) in VnspeakIntegration.voices) {
      val option = RadioButton(this).apply {
        this.id = View.generateViewId()
        text = name
        setOnClickListener { VnspeakIntegration.selectVoice(this@VnspeakSettingsActivity, id) }
      }
      voices.addView(option)
      if (id == selected) voices.check(option.id)
    }
    content.addView(voices)
    val preview = Button(this).apply {
      setText(R.string.vnspeak_preview)
      isEnabled = false
      setOnClickListener { playPreview() }
    }
    content.addView(preview)
    content.addView(Button(this).apply {
      setText(R.string.vnspeak_android_settings)
      setOnClickListener {
        runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
          .onFailure { showError(R.string.vnspeak_settings_unavailable) }
      }
    })
    tts = TextToSpeech(this, { status ->
      preview.post {
        if (!isDestroyed) {
          preview.isEnabled = status == TextToSpeech.SUCCESS &&
            tts?.voices?.any { VnspeakIntegration.voiceId(it.name) != null } == true
          if (!preview.isEnabled) showError(R.string.vnspeak_preview_failed)
        }
      }
    }, packageName)
    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
      override fun onStart(utteranceId: String?) = Unit

      override fun onDone(utteranceId: String?) = Unit

      @Deprecated("Overrides the original Android error callback")
      override fun onError(utteranceId: String?) {
        runOnUiThread { if (!isDestroyed) showError(R.string.vnspeak_preview_failed) }
      }
    })
  }

  private fun playPreview() {
    val client = tts ?: return
    val selected = VnspeakIntegration.VOICE_PREFIX + VnspeakIntegration.selectedVoice(this)
    val voice = client.voices?.firstOrNull { it.name == selected }
    if (voice == null || client.setVoice(voice) != TextToSpeech.SUCCESS ||
      client.speak(getString(R.string.vnspeak_sample), TextToSpeech.QUEUE_FLUSH, null, "vnspeak-preview") != TextToSpeech.SUCCESS
    ) {
      showError(R.string.vnspeak_preview_failed)
    }
  }

  private fun showError(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

  override fun onStart() {
    super.onStart()
    MeridianReaderGate.canResume(this, VnspeakIntegration.PLUGIN_ID)
  }

  override fun onResume() {
    super.onResume()
    MeridianReaderGate.canResume(this, VnspeakIntegration.PLUGIN_ID)
  }

  override fun onDestroy() {
    releaseReaderWatch?.run()
    releaseReaderWatch = null
    tts?.shutdown()
    tts = null
    super.onDestroy()
  }
}
