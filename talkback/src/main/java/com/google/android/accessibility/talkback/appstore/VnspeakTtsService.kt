package com.google.android.accessibility.talkback.appstore

import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File

class VnspeakTtsService : TextToSpeechService() {
  @Volatile private var engine: VnspeakEngine? = null
  private var engineDir: File? = null
  private val loaders = mutableMapOf<File, ClassLoader>()
  private var releaseReaderWatch: Runnable? = null

  override fun onCreate() {
    super.onCreate()
    releaseReaderWatch = MeridianReaderGate.watch(this) {
      synchronized(this) {
        engine?.stop()
        engine = null
        engineDir = null
      }
    }
  }

  override fun onDestroy() {
    releaseReaderWatch?.run()
    releaseReaderWatch = null
    synchronized(this) {
      engine?.stop()
      engine = null
      engineDir = null
    }
    super.onDestroy()
  }

  @Synchronized
  private fun activeEngine(): VnspeakEngine? {
    if (!MeridianReaderGate.isEnabled(this)) {
      engine?.stop()
      engine = null
      engineDir = null
      return null
    }
    val active = PluginManager.activePluginDir(this, VnspeakIntegration.PLUGIN_ID)
    if (active == engineDir && engine != null) return engine
    engine?.stop()
    engine = null
    engineDir = null
    if (active == null) return null
    return runCatching {
        val loader = loaders[active] ?: PluginManager.createLoader(this, VnspeakIntegration.PLUGIN_ID, active)
          ?.also { loaders[active] = it } ?: return null
        val loaded = Class.forName(VnspeakIntegration.ENTRY_CLASS, true, loader)
          .getDeclaredConstructor().newInstance() as VnspeakEngine
        loaded.initialize(applicationContext, File(active, "assets"))
        engine = loaded
        engineDir = active
        loaded
      }
      .onFailure { LogUtils.e("VnspeakTtsService", it, "Could not load the vnSpeak engine") }
      .getOrNull()
  }

  override fun onGetLanguage(): Array<String> = arrayOf("vie", "VNM", "")

  override fun onIsLanguageAvailable(language: String?, country: String?, variant: String?): Int {
    if (language != "vie" && language != "vi") return TextToSpeech.LANG_NOT_SUPPORTED
    if (!PluginManager.isInstalled(this, VnspeakIntegration.PLUGIN_ID)) {
      return TextToSpeech.LANG_MISSING_DATA
    }
    return if (country.isNullOrEmpty() || country == "VN" || country == "VNM") {
      TextToSpeech.LANG_COUNTRY_AVAILABLE
    } else TextToSpeech.LANG_AVAILABLE
  }

  override fun onLoadLanguage(language: String?, country: String?, variant: String?): Int =
    onIsLanguageAvailable(language, country, variant)

  override fun onGetVoices(): List<Voice> =
    if (!PluginManager.isInstalled(this, VnspeakIntegration.PLUGIN_ID)) emptyList()
    else VnspeakIntegration.voices.keys.map { id ->
      Voice(
        VnspeakIntegration.VOICE_PREFIX + id,
        VnspeakIntegration.vietnamese,
        Voice.QUALITY_NORMAL,
        Voice.LATENCY_LOW,
        false,
        emptySet(),
      )
    }

  override fun onGetDefaultVoiceNameFor(language: String?, country: String?, variant: String?): String? =
    if (onIsLanguageAvailable(language, country, variant) < 0) null
    else VnspeakIntegration.VOICE_PREFIX + VnspeakIntegration.selectedVoice(this)

  override fun onIsValidVoiceName(voiceName: String?): Int =
    if (VnspeakIntegration.voiceId(voiceName) != null &&
      PluginManager.isInstalled(this, VnspeakIntegration.PLUGIN_ID)
    ) TextToSpeech.SUCCESS else TextToSpeech.ERROR

  override fun onLoadVoice(voiceName: String?): Int {
    if (!MeridianReaderGate.isEnabled(this)) return TextToSpeech.ERROR
    val id = VnspeakIntegration.voiceId(voiceName) ?: return TextToSpeech.ERROR
    return if (activeEngine()?.loadVoice(id) == true) TextToSpeech.SUCCESS else TextToSpeech.ERROR
  }

  override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
    if (!MeridianReaderGate.canStart(this, VnspeakIntegration.PLUGIN_ID)) {
      engine?.stop()
      callback.error(TextToSpeech.ERROR_SERVICE)
      return
    }
    val active = activeEngine()
    if (active == null) {
      callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET)
      return
    }
    if (onIsLanguageAvailable(request.language, request.country, request.variant) < 0) {
      callback.error(TextToSpeech.ERROR_INVALID_REQUEST)
      return
    }
    val id = VnspeakIntegration.voiceId(request.voiceName) ?: VnspeakIntegration.selectedVoice(this)
    active.synthesize(id, request, callback)
  }

  override fun onStop() {
    engine?.stop()
  }
}
