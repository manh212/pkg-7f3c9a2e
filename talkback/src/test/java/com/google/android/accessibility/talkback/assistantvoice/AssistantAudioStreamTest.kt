package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioTrack
import android.os.Bundle
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechControllerImpl
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistantAudioStreamTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()

  @Before fun applyAssistantAudioMigration() {
    AssistantAudioChannelMigration.ensureMigrated(SharedPreferencesUtils.getSharedPreferences(context))
  }

  @Test fun allFourAssistantStreamsAreIndependentOfTheReaderAndTutorial() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().putString(FailoverTextToSpeech.PREF_SPEECH_STREAM_KEY, "ring").commit()
    val expected = mapOf("accessibility" to AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY,
      "media" to AudioAttributes.USAGE_MEDIA, "ring" to AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
      "call" to AudioAttributes.USAGE_VOICE_COMMUNICATION)
    for ((value, usage) in expected) {
      prefs.edit().putString(AssistantVoicePrefs.PREF_STREAM, value).commit()
      assertEquals(usage, AssistantVoicePrefs.usage(context, AssistantVoiceSpeaker.OWNER_ASSISTANT))
      assertEquals("ring", FailoverTextToSpeech.chosenSpeechStream(prefs))
      assertEquals(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY,
        AssistantVoicePrefs.usage(context, AssistantVoiceSpeaker.OWNER_TUTORIAL))
    }
    prefs.edit().putString(AssistantVoicePrefs.PREF_STREAM, "unknown").commit()
    assertEquals("media", AssistantVoicePrefs.stream(context))
  }

  @Test fun fallbackVoiceUsesAssistantStreamAndPreservesExistingSpeechOptions() {
    SharedPreferencesUtils.getSharedPreferences(context).edit()
      .putString(AssistantVoicePrefs.PREF_STREAM, "media").commit()
    val source = Bundle().apply { putFloat("volume", .7f) }
    val options = SpeechController.SpeakOptions.create().setQueueMode(SpeechController.QUEUE_MODE_QUEUE)
      .setFlags(17).setSpeechParams(source)
    assertSame(options, AssistantVoicePrefs.speechOptions(context, options))
    assertEquals("media", options.mSpeechParams!!.getString(SpeechControllerImpl.SPEECH_PARAM_AUDIO_STREAM))
    assertEquals(.7f, options.mSpeechParams!!.getFloat("volume"), .001f)
    assertEquals(17, options.mFlags)
    assertFalse(source.containsKey(SpeechControllerImpl.SPEECH_PARAM_AUDIO_STREAM))
  }

  @Test fun cachedAudioTrackIsRecreatedWhenTheAssistantStreamChanges() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val speaker = AssistantVoiceSpeaker.get(context)
    val method = AssistantVoiceSpeaker::class.java.getDeclaredMethod("obtainTrack",
      Long::class.javaPrimitiveType, String::class.java).apply { isAccessible = true }
    val release = AssistantVoiceSpeaker::class.java.getDeclaredMethod("releaseTrack").apply { isAccessible = true }
    try {
      prefs.edit().putString(AssistantVoicePrefs.PREF_STREAM, "media").commit()
      val media = method.invoke(speaker, 0L, AssistantVoiceSpeaker.OWNER_ASSISTANT) as AudioTrack
      assertEquals(AudioAttributes.USAGE_MEDIA, media.audioAttributes.usage)
      assertSame(media, method.invoke(speaker, 0L, AssistantVoiceSpeaker.OWNER_ASSISTANT))
      prefs.edit().putString(AssistantVoicePrefs.PREF_STREAM, "ring").commit()
      val ring = method.invoke(speaker, 0L, AssistantVoiceSpeaker.OWNER_ASSISTANT) as AudioTrack
      assertNotSame(media, ring)
      assertEquals(AudioAttributes.USAGE_NOTIFICATION_RINGTONE, ring.audioAttributes.usage)
    } finally { release.invoke(speaker) }
  }
}
