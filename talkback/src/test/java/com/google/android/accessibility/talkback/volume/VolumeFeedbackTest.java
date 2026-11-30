package com.google.android.accessibility.talkback.volume;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FeedbackItem;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class VolumeFeedbackTest {
  private Context context;

  @Before
  public void setUp() {
    context = RuntimeEnvironment.getApplication();
  }

  @Test
  public void speechInProgressSuppressesVolumeFeedbackWithAnnouncementsEnabled() {
    setVolumeAnnouncements(true);
    assertTrue(VolumeFeedback.shouldAnnounce(context, false));
    assertFalse(VolumeFeedback.shouldAnnounce(context, true));
    assertTrue(
        (VolumeFeedback.speakOptions().mFlags & FeedbackItem.FLAG_SOURCE_IS_VOLUME_CONTROL) != 0);
  }

  @Test
  public void disabledVolumeAnnouncementsStaySilentWhileIdle() {
    setVolumeAnnouncements(false);
    assertFalse(VolumeFeedback.shouldAnnounce(context, false));
  }

  @Test
  public void onlyMarkedMeridianSlidersAreTreatedAsVolume() {
    AccessibilityNodeInfoCompat slider = AccessibilityNodeInfoCompat.obtain();
    try {
      assertFalse(VolumeFeedback.isVolumeSlider(slider));
      slider.getExtras().putBoolean(VolumeFeedback.SLIDER_EXTRA, true);
      assertTrue(VolumeFeedback.isVolumeSlider(slider));
    } finally {
      slider.recycle();
    }
  }

  private void setVolumeAnnouncements(boolean enabled) {
    SharedPreferencesUtils.putBooleanPref(
        SharedPreferencesUtils.getSharedPreferences(context),
        context.getResources(),
        R.string.pref_speak_volume_changes_key,
        enabled);
  }
}
