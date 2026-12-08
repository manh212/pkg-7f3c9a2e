package com.google.android.accessibility.utils.output;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaRecorder.AudioSource;
import android.speech.tts.TextToSpeech.Engine;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.monitor.PassiveMicrophoneCapture;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FailoverTextToSpeechPassiveCaptureTest {
  private FailoverTextToSpeech engine;
  private PassiveMicrophoneCapture.Registration registration;
  private final AtomicInteger pauses = new AtomicInteger();

  @Before
  public void setUp() {
    Context context = RuntimeEnvironment.getApplication();
    engine = new FailoverTextToSpeech(context, false);
    registration = PassiveMicrophoneCapture.register(501, AudioSource.VOICE_RECOGNITION,
        () -> pauses.incrementAndGet());
    assertNotNull(registration);
  }

  @After
  public void tearDown() {
    registration.close();
    engine.shutdown();
    ShadowSystemClock.advanceBy(Duration.ofSeconds(6));
    PassiveMicrophoneCapture.isPassiveSession(0, AudioSource.VOICE_RECOGNITION);
  }

  private void speak(String text) {
    Map<String, String> params = new HashMap<>();
    params.put(Engine.KEY_PARAM_UTTERANCE_ID, "passive-test");
    engine.speak(text, null, 1f, 1f, params, new HashMap<>(),
        AudioManager.STREAM_ACCESSIBILITY, 1.1f, false, true, Performance.EVENT_ID_UNTRACKED);
  }

  @Test
  public void foregroundSpeechYieldsThePassiveMicrophoneBeforeReturning() {
    speak("Từ");
    assertEquals(1, pauses.get());
    assertTrue(PassiveMicrophoneCapture.isSpeechPending());
  }

  @Test
  public void emptySpeechDoesNotInterruptWakeListening() {
    speak("");
    assertEquals(0, pauses.get());
    assertFalse(PassiveMicrophoneCapture.isSpeechPending());
  }
}
