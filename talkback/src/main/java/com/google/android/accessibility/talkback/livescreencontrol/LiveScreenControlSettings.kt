package com.google.android.accessibility.talkback.livescreencontrol

import android.content.SharedPreferences
import android.os.Build
import com.google.android.accessibility.talkback.subtitles.GeminiVoices
import com.oai.geminilivetranslate.network.GeminiLiveDuplexScreenClient
import com.oai.geminilivetranslate.network.GeminiScreenDescriptionLiveClient

object LiveScreenControlSettings {
    internal fun isSupported(sdk: Int = Build.VERSION.SDK_INT): Boolean =
        sdk >= Build.VERSION_CODES.TIRAMISU

    const val PREF_TOGGLE = "pref_live_screen_control_toggle"
    const val PREF_MODEL = "pref_live_screen_control_model"
    const val PREF_VOICE_SETTINGS = "pref_live_screen_control_voice_settings"
    const val PREF_AUDIO_CHANNEL = "pref_live_screen_control_audio_channel"
    const val PREF_VOICE_NAME = "pref_live_screen_control_voice"
    const val PREF_VOICE_VOLUME = "pref_live_screen_control_voice_volume"
    const val PREF_DUCK_AUDIO = "pref_live_screen_control_duck_audio"
    const val MODEL_DUPLEX = GeminiLiveDuplexScreenClient.MODEL
    const val MODEL_BIDI = GeminiScreenDescriptionLiveClient.MODEL
    const val CHANNEL_ACCESSIBILITY = "accessibility"
    const val CHANNEL_MEDIA = "media"
    const val DEFAULT_VOICE = "Kore"

    internal fun supportedModel(value: String?): String =
        if (value == MODEL_BIDI) MODEL_BIDI else MODEL_DUPLEX

    fun model(prefs: SharedPreferences): String = supportedModel(prefs.getString(PREF_MODEL, null)).also {
        if (prefs.getString(PREF_MODEL, null) != it) prefs.edit().putString(PREF_MODEL, it).apply()
    }

    fun audioChannel(prefs: SharedPreferences): String =
        prefs.getString(PREF_AUDIO_CHANNEL, CHANNEL_ACCESSIBILITY) ?: CHANNEL_ACCESSIBILITY

    fun voiceName(prefs: SharedPreferences): String =
        prefs.getString(PREF_VOICE_NAME, null)?.takeIf { it in GeminiVoices.names } ?: DEFAULT_VOICE

    fun voiceVolume(prefs: SharedPreferences): Int =
        prefs.getInt(PREF_VOICE_VOLUME, 100).coerceIn(0, 100)

    fun duckAudio(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(PREF_DUCK_AUDIO, false)

    fun saveVoiceSettings(
        prefs: SharedPreferences,
        voice: String,
        isMediaChannel: Boolean,
        volume: Int,
        duck: Boolean,
    ) {
        val safeVoice = voice.takeIf { it in GeminiVoices.names } ?: DEFAULT_VOICE
        prefs.edit()
            .putString(PREF_VOICE_NAME, safeVoice)
            .putString(PREF_AUDIO_CHANNEL, if (isMediaChannel) CHANNEL_MEDIA else CHANNEL_ACCESSIBILITY)
            .putInt(PREF_VOICE_VOLUME, volume.coerceIn(0, 100))
            .putBoolean(PREF_DUCK_AUDIO, duck)
            .apply()
    }
}
