package com.google.android.accessibility.talkback.recognition

import android.content.Context
import android.media.AudioAttributes
import com.google.android.accessibility.talkback.subtitles.SubtitleSettings
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DescriptionSettingsTest {
  @Test fun screenCameraAndTranslationKeepIndependentVoices() {
    val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("voices", Context.MODE_PRIVATE)
    prefs.edit().clear().putString(SubtitleSettings.PRESET, "Leda").apply()
    val screen = DescriptionSettings(gemini = true, voice = "Puck", volume = 37, media = true,
      duck = true, style = DescriptionStyle.CUSTOM, guidance = "Mô tả chuyển động")
    DescriptionTarget.SCREEN.save(prefs, screen)
    assertEquals(DescriptionSettings(), DescriptionTarget.CAMERA.load(prefs))
    val camera = DescriptionSettings(gemini = true, voice = "Aoede", media = false, style = DescriptionStyle.DETAILED)
    DescriptionTarget.CAMERA.save(prefs, camera)
    assertEquals(screen, DescriptionTarget.SCREEN.load(prefs))
    assertEquals(camera, DescriptionTarget.CAMERA.load(prefs))
    assertEquals(AudioAttributes.USAGE_MEDIA, screen.usage)
    assertEquals(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY, camera.usage)
    assertEquals("Leda", prefs.getString(SubtitleSettings.PRESET, null))
  }

  @Test fun invalidSavedValuesFallBackToSupportedSettings() {
    val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("invalid", Context.MODE_PRIVATE)
    DescriptionTarget.CAMERA.save(prefs, DescriptionSettings(voice = "unknown", volume = 122, guidance = "a".repeat(1100)))
    val loaded = DescriptionTarget.CAMERA.load(prefs)
    assertEquals("Kore", loaded.voice)
    assertEquals(100, loaded.volume)
    assertEquals(1000, loaded.guidance.length)
  }

  @Test fun onlyGeminiUsesPresetAndCustomPromptIsOptIn() {
    val settings = DescriptionSettings(gemini = true, voice = "Puck", style = DescriptionStyle.CUSTOM,
      guidance = "Ưu tiên bên trái")
    fun setup(screen: Boolean, profile: DescriptionSettings) =
      JSONObject(GeminiLiveProtocol.setup(GeminiLiveProtocol.MODEL, "vi-VN", screen, profile)).getJSONObject("setup")
    val screen = setup(true, settings)
    assertEquals("Puck", screen.getJSONObject("generationConfig").getJSONObject("speechConfig")
      .getJSONObject("voiceConfig").getJSONObject("prebuiltVoiceConfig").getString("voiceName"))
    assertTrue(screen.getJSONObject("systemInstruction").toString().contains(settings.guidance))
    assertTrue(screen.getJSONObject("systemInstruction").toString().contains("TUYỆT ĐỐI KHÔNG đọc mật khẩu"))
    assertFalse(screen.has("inputAudioTranscription"))
    val camera = setup(false, settings.copy(gemini = false, style = DescriptionStyle.DETAILED))
    assertFalse(camera.getJSONObject("generationConfig").has("speechConfig"))
    assertFalse(camera.toString().contains(settings.guidance))
    assertTrue(camera.toString().contains("tối đa ba câu"))
    assertTrue(camera.has("outputAudioTranscription"))
  }

  @Test fun audioStaysWithinOneAnswerAndRejectsWrongSampleRate() {
    val audio = DescriptionAudio()
    fun chunk(data: String, rate: Int = 24000, thought: Boolean = false) =
      JSONObject("""{"modelTurn":{"parts":[{"thought":$thought,"inlineData":{"mimeType":"audio/pcm;rate=$rate","data":"$data"}}]}}""")
    audio.collect(chunk("AQI="))
    audio.collect(chunk("Bwg=", thought = true))
    audio.collect(chunk("AwQ="))
    assertArrayEquals(byteArrayOf(1, 2, 3, 4), audio.take())
    assertNull(audio.take())
    audio.collect(chunk("AQI="))
    audio.collect(JSONObject().put("interrupted", true))
    assertNull(audio.take())
    audio.collect(chunk("AQI=", rate = 16000))
    assertNull(audio.take())
    audio.collect(chunk("AQI="))
    assertArrayEquals(byteArrayOf(1, 2), audio.take())
  }
}
