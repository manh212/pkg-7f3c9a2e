package com.google.android.accessibility.utils.output;

import static org.junit.Assert.assertEquals;

import android.content.Context;
import android.content.SharedPreferences;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AiVoiceProfileTest {
  @Test
  public void preparationTracksProfileOverridesAndGlobalChanges() {
    SharedPreferences prefs = RuntimeEnvironment.getApplication()
        .getSharedPreferences("ai_voice_profile_test", Context.MODE_PRIVATE);
    prefs.edit().clear().putString(VoiceProfiles.PREF_IDS, "1,2,3").apply();
    InternalAiTts.setProfileQuality(prefs, null, InternalAiTts.QUALITY_LOW);
    InternalAiTts.setProfileQuality(prefs, "1", InternalAiTts.QUALITY_HIGH);
    InternalAiTts.setProfileQuality(prefs, "2", 1);
    assertEquals(InternalAiTts.QUALITY_LOW, InternalAiTts.getProfileQuality(prefs, "2"));
    for (String id : new String[] {"", "1", "2", "3", "1", ""}) {
      prefs.edit().putString(VoiceProfiles.PREF_ACTIVE, id).apply();
      assertEquals(InternalAiTts.getProfileQuality(prefs, id), InternalAiTts.activeQuality(prefs));
    }
    prefs.edit().putString(VoiceProfiles.PREF_ACTIVE, "1").apply();
    InternalAiTts.setProfileQuality(prefs, null, InternalAiTts.QUALITY_HIGH);
    assertEquals(InternalAiTts.QUALITY_HIGH, InternalAiTts.activeQuality(prefs));
    prefs.edit().putString(VoiceProfiles.PREF_ACTIVE, "3").apply();
    assertEquals(InternalAiTts.QUALITY_HIGH, InternalAiTts.activeQuality(prefs));
  }
}
