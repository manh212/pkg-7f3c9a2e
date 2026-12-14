package com.google.android.accessibility.talkback.monitor;

import static android.media.AudioManager.STREAM_MUSIC;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech;
import com.google.android.accessibility.utils.output.MediaStreamDucker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class MediaStreamDuckerTest {
  private AudioManager audio;
  private SharedPreferences prefs;
  private MediaStreamDucker ducker;
  private final List<String> writes = new ArrayList<>();

  @Before
  public void setUp() {
    Context context = RuntimeEnvironment.getApplication();
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit()
        .putString(FailoverTextToSpeech.PREF_SPEECH_STREAM_KEY,
            FailoverTextToSpeech.STREAM_VALUE_ACCESSIBILITY)
        .putInt(MediaStreamDucker.PREF_AUDIO_DUCKING_PERCENT_KEY, 30)
        .apply();
    audio = context.getSystemService(AudioManager.class);
    shadowOf(audio).setStreamMinVolume(0);
    shadowOf(audio).setStreamMaxVolume(15);
    shadowOf(audio).setIsMusicActive(true);
    audio.setStreamVolume(STREAM_MUSIC, 10, 0);
    ducker = new MediaStreamDucker(context, audio, new Handler(Looper.getMainLooper()), () -> false);
    ducker.setMediaWriteListener((from, to) -> writes.add(from + ">" + to));
  }

  @After
  public void tearDown() {
    ducker.restoreNow();
  }

  @Test
  public void oneStepNeverMutesEvenAtZeroPercentAndRealMuteStaysMuted() {
    audio.setStreamVolume(STREAM_MUSIC, 1, 0);
    ducker.duck();
    assertEquals(1, audio.getStreamVolume(STREAM_MUSIC));
    prefs.edit().putInt(MediaStreamDucker.PREF_AUDIO_DUCKING_PERCENT_KEY, 0).apply();
    ducker.duck();
    assertEquals(1, audio.getStreamVolume(STREAM_MUSIC));
    audio.setStreamVolume(STREAM_MUSIC, 0, 0);
    ducker.duck();
    ducker.restoreNow();
    assertEquals(0, audio.getStreamVolume(STREAM_MUSIC));
    assertTrue(writes.isEmpty());
  }

  @Test
  public void activePlaybackDucksOnceAndPreviewHasNoSideEffects() {
    ducker.duck();
    ducker.duck();
    assertEquals(3, audio.getStreamVolume(STREAM_MUSIC));
    assertEquals(10, ducker.volumeForControls(3));
    assertEquals(5, ducker.volumeForControls(5));
    assertEquals(List.of("10>3"), writes);
    ducker.scheduleRestore();
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(351));
    assertEquals(10, audio.getStreamVolume(STREAM_MUSIC));
    assertEquals(List.of("10>3", "3>10"), writes);
  }

  @Test
  public void stepDuringDuckUsesBaselineAndPendingRestoreCannotUndoIt() {
    ducker.duck();
    ducker.scheduleRestore();
    ducker.prepareForAdjustment();
    audio.adjustStreamVolume(STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0);
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3));
    assertEquals(11, audio.getStreamVolume(STREAM_MUSIC));
    ducker.duck();
    ducker.prepareForAdjustment();
    audio.adjustStreamVolume(STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0);
    assertEquals(10, audio.getStreamVolume(STREAM_MUSIC));
  }

  @Test
  public void explicitMuteWithRetainedVolumeIndexIsNeverOverridden() {
    audio.adjustStreamVolume(STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
    ducker.duck();
    ducker.restoreNow();
    assertTrue(audio.isStreamMute(STREAM_MUSIC));
    assertTrue(writes.isEmpty());
    audio.adjustStreamVolume(STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
    ducker.duck();
    assertEquals(3, audio.getStreamVolume(STREAM_MUSIC));
    audio.adjustStreamVolume(STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
    ducker.restoreNow();
    assertTrue(audio.isStreamMute(STREAM_MUSIC));
    assertEquals(List.of("10>3"), writes);
  }

  @Test
  public void externalMuteWhileDuckedIsNotRestored() {
    ducker.duck();
    audio.setStreamVolume(STREAM_MUSIC, 0, 0);
    ducker.restoreNow();
    assertEquals(0, audio.getStreamVolume(STREAM_MUSIC));
    assertEquals(List.of("10>3"), writes);
  }

  @Test
  public void doesNotDuckSilentMediaOrSpeechOnMediaStream() {
    shadowOf(audio).setIsMusicActive(false);
    ducker.duck();
    shadowOf(audio).setIsMusicActive(true);
    prefs.edit().putString(FailoverTextToSpeech.PREF_SPEECH_STREAM_KEY,
        FailoverTextToSpeech.STREAM_VALUE_MEDIA).apply();
    ducker.duck();
    assertTrue(writes.isEmpty());
    assertEquals(10, audio.getStreamVolume(STREAM_MUSIC));
  }
}
