package com.google.android.accessibility.talkback.notifications

import androidx.preference.ListPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.calls.CallSettings
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.SpeechControllerImpl
import com.google.android.accessibility.utils.output.VoiceProfiles
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeatureSpeechChannelsTest {
  private val context: android.content.Context = RuntimeEnvironment.getApplication()
  private val prefs get() = SharedPreferencesUtils.getSharedPreferences(context)

  @Before fun reset() {
    prefs.edit().clear().commit()
    FormFactorUtils.initialize(context)
  }

  @Test fun explicitFeatureChannelWinsThenProfileThenReaderDefault() {
    val profile = VoiceProfiles.create(prefs, "Riêng", "", "100", "1", "1", false)
    prefs.edit().putString(FailoverTextToSpeech.PREF_SPEECH_STREAM_KEY, "media")
      .putString(VoiceProfiles.key(profile, VoiceProfiles.STREAM), "ring").commit()
    assertEquals("accessibility", FailoverTextToSpeech.profileSpeechStream(context, profile, "accessibility"))
    assertEquals("ring", FailoverTextToSpeech.profileSpeechStream(context, profile, ""))
    assertEquals("media", FailoverTextToSpeech.profileSpeechStream(context, "", ""))
    prefs.edit().putString(VoiceProfiles.PREF_ACTIVE, profile).commit()
    assertEquals("ring", FailoverTextToSpeech.speechStream(context))
    assertEquals("media", FailoverTextToSpeech.chosenSpeechStream(prefs))
    prefs.edit().putString(VoiceProfiles.key(profile, VoiceProfiles.STREAM), "broken").commit()
    assertEquals("media", FailoverTextToSpeech.profileSpeechStream(context, profile, ""))
    VoiceProfiles.delete(prefs, profile)
    assertFalse(prefs.contains(VoiceProfiles.key(profile, VoiceProfiles.STREAM)))
  }

  @Test fun callFallbackUsesCallChannelWithOrWithoutAnotherProfile() {
    prefs.edit().putString(CallSettings.AUDIO_STREAM, "media").commit()
    assertEquals("media", CallSettings.speechParams(context).getString(SpeechControllerImpl.SPEECH_PARAM_AUDIO_STREAM))
    val profile = VoiceProfiles.create(prefs, "Cuộc gọi", "", "100", "1", "1", false)
    prefs.edit().putString(CallSettings.VOICE, profile)
      .putString(VoiceProfiles.key(profile, VoiceProfiles.STREAM), "ring").commit()
    assertEquals("media", CallSettings.speechParams(context).getString(SpeechControllerImpl.SPEECH_PARAM_AUDIO_STREAM))
    prefs.edit().putString(CallSettings.AUDIO_STREAM, "").commit()
    assertEquals("ring", CallSettings.speechParams(context).getString(SpeechControllerImpl.SPEECH_PARAM_AUDIO_STREAM))
  }

  @Test fun notificationChannelIsBesideVoiceAndWorksWithReaderVoiceSelected() {
    val activity = Robolectric.buildActivity(androidx.fragment.app.FragmentActivity::class.java).setup().get()
    val fragment = NotificationReadingFragment()
    activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
    val voice = fragment.findPreference<ListPreference>(NotificationSettings.Companion.Keys.VOICE_PROFILE)!!
    val stream = fragment.findPreference<ListPreference>(NotificationSettings.Companion.Keys.AUDIO_STREAM)!!
    assertEquals(voice.order + 1, stream.order)
    assertTrue(stream.isEnabled)
    stream.value = "media"
    assertEquals("", NotificationSettings.read(prefs).voiceProfile)
    assertEquals("media", NotificationSettings.read(prefs).audioStream)
    assertEquals(listOf("", "accessibility", "media", "ring", "call"), stream.entryValues.map { it.toString() })
  }
}
