package com.google.android.accessibility.talkback.livescreencontrol

import android.content.SharedPreferences
import android.os.Build
import com.google.android.accessibility.talkback.assistantvoice.AssistantAudioChannelMigration
import com.google.android.accessibility.talkback.subtitles.GeminiVoices

object LiveScreenControlSettings {
    @JvmStatic @JvmOverloads fun isSupported(sdk: Int = Build.VERSION.SDK_INT): Boolean =
        sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    const val PREF_TOGGLE = "pref_live_screen_control_toggle"
    const val PREF_MICROPHONE = "pref_screen_assistant_mic"
    const val PREF_CONTROL = "pref_online_assistant_control"
    const val PREF_CAMERA = "pref_online_assistant_camera"
    const val PREF_VOICE_SETTINGS = "pref_live_screen_control_voice_settings"
    const val PREF_AUDIO_CHANNEL = "pref_live_screen_control_audio_channel"
    const val PREF_VOICE_NAME = "pref_live_screen_control_voice"
    const val PREF_VOICE_VOLUME = "pref_live_screen_control_voice_volume"
    const val PREF_DUCK_AUDIO = "pref_live_screen_control_duck_audio"
    const val CHANNEL_ACCESSIBILITY = "accessibility"
    const val CHANNEL_MEDIA = "media"
    const val DEFAULT_VOICE = "Kore"

    fun isMicrophoneEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(PREF_MICROPHONE, false)

    fun setMicrophoneEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_MICROPHONE, enabled).apply()
    }

    fun isCameraEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(PREF_CAMERA, false)

    fun setCameraEnabled(prefs: SharedPreferences, enabled: Boolean) {
        val editor = prefs.edit().putBoolean(PREF_CAMERA, enabled)
        if (enabled) editor.putBoolean(PREF_CONTROL, false)
        editor.apply()
    }

    fun isControlEnabled(prefs: SharedPreferences): Boolean =
        isSupported() && prefs.getBoolean(PREF_CONTROL, false) && !isCameraEnabled(prefs)

    fun setControlEnabled(prefs: SharedPreferences, enabled: Boolean) {
        val safeEnabled = enabled && isSupported()
        val editor = prefs.edit().putBoolean(PREF_CONTROL, safeEnabled)
        if (safeEnabled) editor.putBoolean(PREF_CAMERA, false)
        editor.apply()
    }

    fun audioChannel(prefs: SharedPreferences): String {
        AssistantAudioChannelMigration.ensureMigrated(prefs)
        return prefs.getString(PREF_AUDIO_CHANNEL, CHANNEL_MEDIA) ?: CHANNEL_MEDIA
    }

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
