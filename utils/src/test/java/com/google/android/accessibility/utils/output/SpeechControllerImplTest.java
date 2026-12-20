/*
 * Copyright (C) 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.utils.output;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.os.PowerManager;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SpeechControllerImplTest {

  /** A failover TTS that is always ready and records what it is asked to speak. */
  private static final class RecordingFailoverTts extends FailoverTextToSpeech {
    final List<String> spokenTexts = new ArrayList<>();

    RecordingFailoverTts(Context context) {
      super(context, /* enableSpeechCache= */ false);
    }

    @Override
    public boolean isReady() {
      return true;
    }

    @Override
    public void speak(
        CharSequence text,
        Locale locale,
        float pitch,
        float rate,
        Map<String, String> params,
        Map<String, Integer> customFlags,
        int stream,
        float volume,
        boolean preventDeviceSleep,
        boolean flushGlobalTtsQueue,
        EventId eventId) {
      spokenTexts.add(text == null ? null : text.toString());
    }
  }

  private static final SpeechController.Delegate NO_OP_DELEGATE =
      new SpeechController.Delegate() {
        @Override
        public boolean isAudioPlaybackActive() {
          return false;
        }

        @Override
        public boolean isMicrophoneActiveAndHeadphoneOff() {
          return false;
        }

        @Override
        public boolean isSsbActive() {
          return false;
        }

        @Override
        public boolean isPhoneCallActive() {
          return false;
        }

        @Override
        public void onSpeakingForcedFeedback() {}
      };

  private Context context;
  private RecordingFailoverTts failoverTts;
  private SpeechControllerImpl speechController;
  private RecordingFailoverTts activeTts;

  @Before
  public void setUp() {
    context = RuntimeEnvironment.getApplication();
    setAlwaysInterruptPreference(false);
    LastSpokenTextHolder.clearSpokenHistoryForTest();
    failoverTts = new RecordingFailoverTts(context);
    activeTts = failoverTts;
    speechController =
        new SpeechControllerImpl(
            context,
            NO_OP_DELEGATE,
            new FeedbackController(context),
            failoverTts,
            /* removeUnnecessarySpans= */ false);
  }

  @After
  public void tearDown() {
    SpeechControllerImpl.setParallelBilingualVoice(null);
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.IMMEDIATE_SPEECH, false);
    setAlwaysInterruptPreference(false);
    SpeechControllerImpl.navigationSpeechInterruptsAnnouncements = true;
    SpeechControllerImpl.windowFocusSpeechInterruptsAnnouncements = true;
    SpeechControllerImpl.speechWaitCapEnabled = true;
    SpeechControllerImpl.pinnedLatencyEnabled = true;
    Performance.getInstance().setComputeStatsEnabled(false);
    Performance.getInstance().clearAllStats();
  }

  private void setAlwaysInterruptPreference(boolean on) {
    SharedPreferencesUtils.getSharedPreferences(context)
        .edit()
        .putBoolean(FailoverTextToSpeech.PREF_ALWAYS_INTERRUPT_SPEECH_KEY, on)
        .commit();
  }

  /** Builds a controller whose failover TTS reads the current always-interrupt preference. */
  private SpeechControllerImpl controllerWithAlwaysInterrupt(boolean on) {
    setAlwaysInterruptPreference(on);
    activeTts = new RecordingFailoverTts(context);
    assertEquals(on, activeTts.isAlwaysInterruptSpeechOn());
    return new SpeechControllerImpl(
        context,
        NO_OP_DELEGATE,
        new FeedbackController(context),
        activeTts,
        /* removeUnnecessarySpans= */ false);
  }

  private void enablePerformanceStats() {
    Performance performance = Performance.getInstance();
    performance.setComputeStatsEnabled(true);
    performance.clearAllStats();
  }

  private void speak(SpeechControllerImpl controller, String text, int queueMode) {
    controller.speak(text, queueMode, 0 /* flags */, null /* speechParams */,
        Performance.EVENT_ID_UNTRACKED);
  }

  private void speakNotification(SpeechControllerImpl controller, String text) {
    controller.speak(
        text,
        null /* earcons */,
        null /* haptics */,
        SpeechController.QUEUE_MODE_QUEUE,
        0 /* flags */,
        SpeechController.UTTERANCE_GROUP_NOTIFICATIONS,
        null /* speechParams */,
        null /* nonSpeechParams */,
        Performance.EVENT_ID_UNTRACKED);
  }

  private void speakGesture(SpeechControllerImpl controller, String text) {
    controller.speak(
        text,
        SpeechController.QUEUE_MODE_FLUSH_ALL,
        0 /* flags */,
        null /* speechParams */,
        new EventId(0, Performance.EVENT_TYPE_GESTURE, 1));
  }

  private void speakAnnouncement(SpeechControllerImpl controller, String text) {
    controller.speak(
        text,
        SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH,
        0 /* flags */,
        null /* speechParams */,
        new EventId(0, Performance.EVENT_TYPE_ACCESSIBILITY, AccessibilityEvent.TYPE_ANNOUNCEMENT));
  }

  private void speakWindowChange(SpeechControllerImpl controller, String text) {
    controller.speak(
        text,
        SpeechController.QUEUE_MODE_FLUSH_ALL,
        0 /* flags */,
        null /* speechParams */,
        new EventId(
            0, Performance.EVENT_TYPE_ACCESSIBILITY, AccessibilityEvent.TYPE_WINDOWS_CHANGED));
  }

  private void speakFocusFlush(SpeechControllerImpl controller, String text) {
    controller.speak(
        text,
        SpeechController.QUEUE_MODE_FLUSH_ALL,
        0 /* flags */,
        null /* speechParams */,
        new EventId(
            0,
            Performance.EVENT_TYPE_ACCESSIBILITY,
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED));
  }

  @Test
  public void gestureSpeech_interruptsUninterruptibleAnnouncement() {
    enablePerformanceStats();

    speak(
        speechController,
        "an uninterruptible announcement",
        SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH);
    speakGesture(speechController, "swipe target");

    assertEquals(
        List.of("an uninterruptible announcement", "swipe target"), failoverTts.spokenTexts);
    assertEquals(1, Performance.getInstance().getNavigationSpeechInterruptCount());
  }

  @Test
  public void gestureSpeech_switchOff_waitsBehindAnnouncement() {
    SpeechControllerImpl.navigationSpeechInterruptsAnnouncements = false;

    speak(
        speechController,
        "an uninterruptible announcement",
        SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH);
    speakGesture(speechController, "swipe target");

    assertEquals(List.of("an uninterruptible announcement"), failoverTts.spokenTexts);
  }

  @Test
  public void gestureSpeech_neverInterruptsGloballyUninterruptible() {
    speak(speechController, "critical utterance", SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED);
    speakGesture(speechController, "swipe target");

    assertEquals(List.of("critical utterance"), failoverTts.spokenTexts);
  }

  @Test
  public void nonGestureSpeech_stillWaitsBehindAnnouncement() {
    speak(
        speechController,
        "an uninterruptible announcement",
        SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH);
    speak(speechController, "waiting utterance", SpeechController.QUEUE_MODE_FLUSH_ALL);

    assertEquals(List.of("an uninterruptible announcement"), failoverTts.spokenTexts);
  }

  @Test
  public void mainSpeechSpeaksWhileSeparateVoiceIsActive() {
    Object separateVoice = new Object();
    speechController.setExternalSpeechState(separateVoice, true, true);
    speak(speechController, "waiting", SpeechController.QUEUE_MODE_INTERRUPT);
    assertEquals(List.of("waiting"), failoverTts.spokenTexts);
  }

  @Test
  public void notificationSpeechWaitsWhileSeparateVoiceIsActive() {
    Object separateVoice = new Object();
    speechController.setExternalSpeechState(separateVoice, true, true);
    speakNotification(speechController, "notification");
    assertTrue(failoverTts.spokenTexts.isEmpty());

    speechController.setExternalSpeechState(separateVoice, false, false);
    Robolectric.getForegroundThreadScheduler().advanceBy(10, TimeUnit.MILLISECONDS);
    assertEquals(List.of("notification"), failoverTts.spokenTexts);
  }

  @Test
  public void navigationSpeechSkipsBlockedNotification() {
    Object separateVoice = new Object();
    speechController.setExternalSpeechState(separateVoice, true, true);
    speakNotification(speechController, "notification");
    assertTrue(failoverTts.spokenTexts.isEmpty());
    speak(speechController, "navigation", SpeechController.QUEUE_MODE_QUEUE);
    assertEquals(List.of("navigation"), failoverTts.spokenTexts);
  }

  @Test
  public void screenOnOverlayDoesNotCoverOrCaptureApplicationControls() {
    WindowManager.LayoutParams params = SpeechControllerImpl.createScreenOnOverlayParams();
    assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, params.type);
    assertEquals(1, params.width);
    assertEquals(1, params.height);
    assertTrue((params.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);
    assertTrue((params.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
    assertEquals(0, params.flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  @Test
  public void screenStaysAwakeAcrossLongSpeechAndReleasesWhenDisabled() throws Exception {
    PowerManager power = context.getSystemService(PowerManager.class);
    org.robolectric.Shadows.shadowOf(power).setIsInteractive(true);
    speechController.setKeepScreenOnWhileSpeaking(true);
    speak(speechController, "reading", SpeechController.QUEUE_MODE_QUEUE);
    java.lang.reflect.Field field =
        SpeechControllerImpl.class.getDeclaredField("speakingScreenLock");
    field.setAccessible(true);
    PowerManager.WakeLock lock = (PowerManager.WakeLock) field.get(speechController);
    Robolectric.getForegroundThreadScheduler().advanceBy(20, TimeUnit.MINUTES);
    assertTrue(lock.isHeld());

    speechController.setKeepScreenOnWhileSpeaking(false);
    assertTrue(!lock.isHeld());
  }

  @Test
  public void screenStaysAwakeWhileDictatingAndReleasesWhenDictationEnds() throws Exception {
    PowerManager power = context.getSystemService(PowerManager.class);
    org.robolectric.Shadows.shadowOf(power).setIsInteractive(true);
    java.lang.reflect.Field field =
        SpeechControllerImpl.class.getDeclaredField("speakingScreenLock");
    field.setAccessible(true);

    // With the keep-screen-on switch off, dictation holds nothing.
    speechController.setDictationActive(true);
    PowerManager.WakeLock lock = (PowerManager.WakeLock) field.get(speechController);
    assertTrue(lock == null || !lock.isHeld());

    // With the switch on, the lock is held for the whole dictation session, with no timeout.
    speechController.setKeepScreenOnWhileSpeaking(true);
    lock = (PowerManager.WakeLock) field.get(speechController);
    assertTrue(lock.isHeld());
    Robolectric.getForegroundThreadScheduler().advanceBy(20, TimeUnit.MINUTES);
    assertTrue(lock.isHeld());

    // Ending dictation releases it, and turning the switch off does too.
    speechController.setDictationActive(false);
    assertTrue(!lock.isHeld());
    speechController.setDictationActive(true);
    assertTrue(lock.isHeld());
    speechController.setKeepScreenOnWhileSpeaking(false);
    assertTrue(!lock.isHeld());
  }

  @Test
  public void foregroundActivityUsesRecommendedScreenOnViewAndBackgroundUsesWakeLock()
      throws Exception {
    PowerManager power = context.getSystemService(PowerManager.class);
    org.robolectric.Shadows.shadowOf(power).setIsInteractive(true);
    java.lang.reflect.Field field =
        SpeechControllerImpl.class.getDeclaredField("speakingScreenLock");
    field.setAccessible(true);
    speechController.setKeepScreenOnWhileSpeaking(true);
    speechController.setDictationActive(true);
    PowerManager.WakeLock lock = (PowerManager.WakeLock) field.get(speechController);
    assertTrue(lock.isHeld());

    ActivityController<Activity> activityController =
        Robolectric.buildActivity(Activity.class).create().start();
    Activity activity = activityController.resume().get();
    assertTrue(activity.getWindow().getDecorView().getKeepScreenOn());
    assertTrue(!lock.isHeld());

    activityController.pause();
    assertTrue(!activity.getWindow().getDecorView().getKeepScreenOn());
    assertTrue(lock.isHeld());

    speechController.setDictationActive(false);
    assertTrue(!lock.isHeld());
    activityController.stop().destroy();
  }

  @Test
  public void foregroundActivityKeepsItsExistingScreenOnPreferenceAfterDictation() {
    ActivityController<Activity> activityController =
        Robolectric.buildActivity(Activity.class).create().start();
    Activity activity = activityController.get();
    activity.getWindow().getDecorView().setKeepScreenOn(true);
    activityController.resume();

    speechController.setKeepScreenOnWhileSpeaking(true);
    speechController.setDictationActive(true);
    assertTrue(activity.getWindow().getDecorView().getKeepScreenOn());
    speechController.setDictationActive(false);
    assertTrue(activity.getWindow().getDecorView().getKeepScreenOn());

    activityController.pause().stop().destroy();
  }

  @Test
  public void disablingKeepScreenOnDuringDictationRestoresActivityView() {
    ActivityController<Activity> activityController =
        Robolectric.buildActivity(Activity.class).create().start().resume();
    Activity activity = activityController.get();
    speechController.setKeepScreenOnWhileSpeaking(true);
    speechController.setDictationActive(true);
    assertTrue(activity.getWindow().getDecorView().getKeepScreenOn());

    speechController.setKeepScreenOnWhileSpeaking(false);
    assertTrue(!activity.getWindow().getDecorView().getKeepScreenOn());

    speechController.setDictationActive(false);
    activityController.pause().stop().destroy();
  }

  @Test
  public void windowChangeSpeech_interruptsUninterruptibleAnnouncement() {
    enablePerformanceStats();

    speakAnnouncement(speechController, "an uninterruptible announcement");
    speakWindowChange(speechController, "the new window");

    assertEquals(
        List.of("an uninterruptible announcement", "the new window"), failoverTts.spokenTexts);
    assertEquals(1, Performance.getInstance().getWindowFocusSpeechInterruptCount());
    assertEquals(0, Performance.getInstance().getNavigationSpeechInterruptCount());
  }

  @Test
  public void focusSpeech_interruptsUninterruptibleAnnouncement() {
    enablePerformanceStats();

    speakAnnouncement(speechController, "an uninterruptible announcement");
    speakFocusFlush(speechController, "the focused item");

    assertEquals(
        List.of("an uninterruptible announcement", "the focused item"), failoverTts.spokenTexts);
    assertEquals(1, Performance.getInstance().getWindowFocusSpeechInterruptCount());
  }

  @Test
  public void windowChangeSpeech_switchOff_waitsBehindAnnouncement() {
    SpeechControllerImpl.windowFocusSpeechInterruptsAnnouncements = false;

    speakAnnouncement(speechController, "an uninterruptible announcement");
    speakWindowChange(speechController, "the new window");

    assertEquals(List.of("an uninterruptible announcement"), failoverTts.spokenTexts);
  }

  @Test
  public void windowChangeSpeech_neverInterruptsGloballyUninterruptible() {
    speak(speechController, "critical utterance", SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED);
    speakWindowChange(speechController, "the new window");

    assertEquals(List.of("critical utterance"), failoverTts.spokenTexts);
  }

  @Test
  public void screenOnTimePreemptsWindowAndKeepsEarlierSpeechQueued() throws Exception {
    speak(speechController, "window name", SpeechController.QUEUE_MODE_QUEUE);
    speak(speechController, "first item", SpeechController.QUEUE_MODE_QUEUE);
    speechController.speak(
        "seven o'clock",
        SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED,
        FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME
            | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP,
        null,
        Performance.EVENT_ID_UNTRACKED);

    assertEquals(List.of("window name", "seven o'clock"), failoverTts.spokenTexts);

    java.lang.reflect.Field field = SpeechControllerImpl.class.getDeclaredField("feedbackQueue");
    field.setAccessible(true);
    @SuppressWarnings("unchecked")
    List<FeedbackItem> remaining = (List<FeedbackItem>) field.get(speechController);
    assertEquals("window name", remaining.get(0).getAggregateText().toString());
    assertEquals("first item", remaining.get(1).getAggregateText().toString());
  }

  @Test
  public void screenOnTimeIsNotCutByWindowChangesOrTheWaitCap() {
    speechController.speak(
        "seven o'clock",
        SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED,
        FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME
            | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP,
        null,
        Performance.EVENT_ID_UNTRACKED);
    speakWindowChange(speechController, "lock screen");
    speakFocusFlush(speechController, "first item");

    Robolectric.getForegroundThreadScheduler().advanceBy(400, TimeUnit.MILLISECONDS);

    assertEquals(List.of("seven o'clock"), failoverTts.spokenTexts);
  }

  @Test
  public void screenOnTimeIsInterruptedImmediatelyAfterRelease() {
    speechController.speak(
        "seven o'clock",
        SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED,
        FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME
            | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP,
        null,
        Performance.EVENT_ID_UNTRACKED);
    speechController.releaseScreenOnTimeProtection();
    speakFocusFlush(speechController, "WhatsApp");

    assertEquals(List.of("seven o'clock", "WhatsApp"), failoverTts.spokenTexts);
  }

  @Test
  public void screenOnTimeAndUnlockAreNeverInterruptedByGestureTouchOrAlwaysInterrupt()
      throws Exception {
    speechController.speak(
        "seven o'clock",
        SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED,
        FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME
            | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP,
        null,
        Performance.EVENT_ID_UNTRACKED);
    // Focus arrives before unlock, then unlock arrives as priority.
    speakFocusFlush(speechController, "Weather");
    speechController.speak(
        "Device unlocked",
        SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED,
        FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME
            | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP
            | FeedbackItem.FLAG_SKIP_DUPLICATE,
        null,
        Performance.EVENT_ID_UNTRACKED);
    // Gesture, gentle touch interrupt, and speech wait cap must not cut either priority item.
    speakGesture(speechController, "Telegram");
    speechController.interrupt(/* stopTtsSpeechCompletely= */ false);
    Robolectric.getForegroundThreadScheduler().advanceBy(400, TimeUnit.MILLISECONDS);

    assertEquals(List.of("seven o'clock"), failoverTts.spokenTexts);

    java.lang.reflect.Field field = SpeechControllerImpl.class.getDeclaredField("feedbackQueue");
    field.setAccessible(true);
    @SuppressWarnings("unchecked")
    List<FeedbackItem> remaining = (List<FeedbackItem>) field.get(speechController);
    assertEquals(1, remaining.size());
    assertEquals("Device unlocked", remaining.get(0).getAggregateText().toString());
  }

  @Test
  public void unlockPreemptsNormalFocusSpeechWhenTimeIsOff() throws Exception {
    speakFocusFlush(speechController, "Weather");
    speechController.speak(
        "Device unlocked",
        SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED,
        FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME
            | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP
            | FeedbackItem.FLAG_SKIP_DUPLICATE,
        null,
        Performance.EVENT_ID_UNTRACKED);

    assertEquals(List.of("Weather", "Device unlocked"), failoverTts.spokenTexts);

    java.lang.reflect.Field field = SpeechControllerImpl.class.getDeclaredField("feedbackQueue");
    field.setAccessible(true);
    @SuppressWarnings("unchecked")
    List<FeedbackItem> remaining = (List<FeedbackItem>) field.get(speechController);
    assertEquals(1, remaining.size());
    assertEquals("Weather", remaining.get(0).getAggregateText().toString());
  }

  @Test
  public void interruptingSpeechPlaysEarconAndHapticImmediatelyAndNeverTwice() throws Exception {
    List<Integer> playedEarcons = new ArrayList<>();
    List<Integer> playedHaptics = new ArrayList<>();
    FeedbackController recordingFeedback =
        new FeedbackController(context) {
          @Override
          public void playAuditory(
              int resId, float rate, float volume, float x, float y, EventId eventId) {
            playedEarcons.add(resId);
          }

          @Override
          public boolean playHaptic(int resId, EventId eventId) {
            playedHaptics.add(resId);
            return true;
          }
        };
    RecordingFailoverTts tts = new RecordingFailoverTts(context);
    SpeechControllerImpl controller =
        new SpeechControllerImpl(
            context,
            NO_OP_DELEGATE,
            recordingFeedback,
            tts,
            /* removeUnnecessarySpans= */ false);

    // Put an exempt uninterruptible utterance in front so the next item must wait in the queue.
    controller.speak(
        "the speaking clock",
        SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED,
        FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP,
        null,
        null);

    SpeechController.SpeakOptions options =
        SpeechController.SpeakOptions.create()
            .setQueueMode(SpeechController.QUEUE_MODE_FLUSH_ALL)
            .setEarcons(java.util.Set.of(12345))
            .setHaptics(java.util.Set.of(67890));
    controller.speak("Telegram", Performance.EVENT_ID_UNTRACKED, options);

    // Speech is still waiting behind the uninterruptible utterance, yet earcon & haptic fired now.
    assertEquals(List.of("the speaking clock"), tts.spokenTexts);
    assertEquals(List.of(12345), playedEarcons);
    assertEquals(List.of(67890), playedHaptics);

    // When the blocker finishes and "Telegram" actually speaks, earcon & haptic must NOT replay.
    java.lang.reflect.Method onFragmentCompleted =
        SpeechControllerImpl.class.getDeclaredMethod(
            "onFragmentCompleted", String.class, boolean.class, boolean.class, boolean.class);
    onFragmentCompleted.setAccessible(true);
    onFragmentCompleted.invoke(controller, "talkback_0", true, true, true);
    assertEquals(List.of("the speaking clock", "Telegram"), tts.spokenTexts);
    assertEquals(List.of(12345), playedEarcons);
    assertEquals(List.of(67890), playedHaptics);
  }

  @Test
  public void waitCap_cutsGloballyUninterruptibleBlocker_afterCap() {
    enablePerformanceStats();

    speak(speechController, "a globally protected utterance", SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED);
    speakGesture(speechController, "the swiped item");
    assertEquals(List.of("a globally protected utterance"), failoverTts.spokenTexts);

    Robolectric.getForegroundThreadScheduler().advanceBy(200, TimeUnit.MILLISECONDS);

    assertEquals(
        List.of("a globally protected utterance", "the swiped item"), failoverTts.spokenTexts);
    assertEquals(1, Performance.getInstance().getSpeechWaitCapFlushCount());
    assertEquals(0, Performance.getInstance().getSpeechWaitCapHeldCount());
  }

  @Test
  public void waitCap_neverCutsExemptSpeech() {
    enablePerformanceStats();

    speechController.speak(
        "the speaking clock",
        SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED,
        FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP,
        null /* speechParams */,
        null /* eventId */);
    speakGesture(speechController, "the swiped item");

    Robolectric.getForegroundThreadScheduler().advanceBy(400, TimeUnit.MILLISECONDS);

    assertEquals(List.of("the speaking clock"), failoverTts.spokenTexts);
    assertEquals(0, Performance.getInstance().getSpeechWaitCapFlushCount());
    assertEquals(1, Performance.getInstance().getSpeechWaitCapHeldCount());
  }

  @Test
  public void waitCap_switchOff_leavesTheWaitAlone() {
    SpeechControllerImpl.speechWaitCapEnabled = false;
    enablePerformanceStats();

    speak(speechController, "a globally protected utterance", SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED);
    speakGesture(speechController, "the swiped item");

    Robolectric.getForegroundThreadScheduler().advanceBy(400, TimeUnit.MILLISECONDS);

    assertEquals(List.of("a globally protected utterance"), failoverTts.spokenTexts);
    assertEquals(0, Performance.getInstance().getSpeechWaitCapFlushCount());
  }

  @Test
  public void waitCap_waiterGoneBeforeCap_noFlushNoCrash() {
    enablePerformanceStats();

    speak(speechController, "a globally protected utterance", SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED);
    speakGesture(speechController, "the swiped item");
    speechController.interrupt(true);

    Robolectric.getForegroundThreadScheduler().advanceBy(400, TimeUnit.MILLISECONDS);

    assertEquals(List.of("a globally protected utterance"), failoverTts.spokenTexts);
    assertEquals(0, Performance.getInstance().getSpeechWaitCapFlushCount());
  }

  @Test
  public void parallelTranslationWaitsForOriginalPlayback() {
    Runnable originalStarted = startParallelReading();
    Robolectric.getForegroundThreadScheduler().advanceBy(1, TimeUnit.SECONDS);
    assertTrue(failoverTts.spokenTexts.isEmpty());

    originalStarted.run();
    Robolectric.getForegroundThreadScheduler().advanceBy(749, TimeUnit.MILLISECONDS);
    assertTrue(failoverTts.spokenTexts.isEmpty());
    Robolectric.getForegroundThreadScheduler().advanceBy(1, TimeUnit.MILLISECONDS);
    assertEquals(List.of("Bản dịch"), failoverTts.spokenTexts);
  }

  @Test
  public void interruptedParallelReadingDoesNotSpeakDelayedTranslation() {
    Runnable originalStarted = startParallelReading();
    originalStarted.run();
    speechController.interrupt(true);
    Robolectric.getForegroundThreadScheduler().advanceBy(750, TimeUnit.MILLISECONDS);
    assertTrue(failoverTts.spokenTexts.isEmpty());
  }

  private Runnable startParallelReading() {
    List<Runnable> starts = new ArrayList<>();
    SpeechControllerImpl.setParallelBilingualVoice(new SpeechControllerImpl.ParallelBilingualVoice() {
      @Override
      public void speak(
          CharSequence text, String profileId, String audioStream, Runnable onStart,
          Runnable onFailure) {
        assertEquals("Original", text.toString());
        assertEquals("media", audioStream);
        starts.add(onStart);
      }

      @Override
      public void stop() {}
    });
    speechController.speak(
        new BilingualSpeechText("Original", "Bản dịch", "", "", true, true, "media"),
        SpeechController.QUEUE_MODE_INTERRUPT, 0, null, Performance.EVENT_ID_UNTRACKED);
    return starts.get(0);
  }

  @Test
  public void speak_recordsTheUtteranceInHistory() {
    speechController.speak(
        "a real utterance",
        SpeechController.QUEUE_MODE_INTERRUPT,
        0 /* flags */,
        null /* speechParams */,
        Performance.EVENT_ID_UNTRACKED);

    assertEquals(List.of("a real utterance"), failoverTts.spokenTexts);
    assertEquals(List.of("a real utterance"), LastSpokenTextHolder.getSpokenHistory());
  }

  @Test
  public void speak_switchOff_queuedUtteranceWaitsForCurrent() {
    speak(speechController, "first utterance", SpeechController.QUEUE_MODE_QUEUE);
    speak(speechController, "second utterance", SpeechController.QUEUE_MODE_QUEUE);

    assertEquals(List.of("first utterance"), failoverTts.spokenTexts);
  }

  @Test
  public void speak_switchOff_interruptUtteranceInterruptsCurrent() {
    speak(speechController, "first utterance", SpeechController.QUEUE_MODE_QUEUE);
    speak(speechController, "second utterance", SpeechController.QUEUE_MODE_INTERRUPT);

    assertEquals(List.of("first utterance", "second utterance"), failoverTts.spokenTexts);
  }

  @Test
  public void speak_switchOn_queuedUtteranceInterruptsCurrent() {
    SpeechControllerImpl controller = controllerWithAlwaysInterrupt(true);

    speak(controller, "first utterance", SpeechController.QUEUE_MODE_QUEUE);
    speak(controller, "second utterance", SpeechController.QUEUE_MODE_QUEUE);

    assertEquals(List.of("first utterance", "second utterance"), activeTts.spokenTexts);
  }

  @Test
  public void speak_switchOn_uninterruptibleUtteranceStillFinishes() {
    SpeechControllerImpl controller = controllerWithAlwaysInterrupt(true);

    speak(
        controller,
        "uninterruptible announcement",
        SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH);
    speak(controller, "next utterance", SpeechController.QUEUE_MODE_QUEUE);

    // The announcement is uninterruptible by design, so the next utterance still waits.
    assertEquals(List.of("uninterruptible announcement"), activeTts.spokenTexts);
  }

  @Test
  public void speak_waitQueuedByDesign_recordsByDesignClass() {
    enablePerformanceStats();

    speak(speechController, "first utterance", SpeechController.QUEUE_MODE_QUEUE);
    speak(speechController, "second utterance", SpeechController.QUEUE_MODE_QUEUE);

    Performance performance = Performance.getInstance();
    assertEquals(1, performance.getSpeechWaitBlockerCount(Performance.SPEECH_WAIT_QUEUED_BY_DESIGN));
    assertEquals(
        0, performance.getSpeechWaitBlockerCount(Performance.SPEECH_WAIT_BLOCKER_SHORT_UNINTERRUPTIBLE));
    assertEquals(
        0,
        performance.getSpeechWaitBlockerCount(
            Performance.SPEECH_WAIT_BLOCKER_UNINTERRUPTIBLE_ANNOUNCEMENT));
    assertEquals(0, performance.getSpeechWaitBlockerCount(Performance.SPEECH_WAIT_BLOCKER_OTHER));
  }

  @Test
  public void speak_waitBehindShortUninterruptible_recordsShortClass() {
    enablePerformanceStats();

    speak(
        speechController,
        "short",
        SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH
            | SpeechController.QUEUE_MODE_CAN_IGNORE_INTERRUPTS);
    speak(speechController, "waiting utterance", SpeechController.QUEUE_MODE_INTERRUPT);

    assertEquals(List.of("short"), failoverTts.spokenTexts);
    assertEquals(
        1,
        Performance.getInstance()
            .getSpeechWaitBlockerCount(Performance.SPEECH_WAIT_BLOCKER_SHORT_UNINTERRUPTIBLE));
  }

  @Test
  public void speak_waitBehindUninterruptibleAnnouncement_recordsAnnouncementClass() {
    enablePerformanceStats();

    speak(
        speechController,
        "an uninterruptible announcement",
        SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH);
    speak(speechController, "waiting utterance", SpeechController.QUEUE_MODE_INTERRUPT);

    assertEquals(List.of("an uninterruptible announcement"), failoverTts.spokenTexts);
    assertEquals(
        1,
        Performance.getInstance()
            .getSpeechWaitBlockerCount(
                Performance.SPEECH_WAIT_BLOCKER_UNINTERRUPTIBLE_ANNOUNCEMENT));
  }

  @Test
  public void speak_switchOn_recordsNoWait() {
    enablePerformanceStats();
    SpeechControllerImpl controller = controllerWithAlwaysInterrupt(true);

    speak(controller, "first utterance", SpeechController.QUEUE_MODE_QUEUE);
    speak(controller, "second utterance", SpeechController.QUEUE_MODE_QUEUE);

    Performance performance = Performance.getInstance();
    assertEquals(0, performance.getSpeechWaitBlockerCount(Performance.SPEECH_WAIT_QUEUED_BY_DESIGN));
    assertEquals(
        0, performance.getSpeechWaitBlockerCount(Performance.SPEECH_WAIT_BLOCKER_SHORT_UNINTERRUPTIBLE));
    assertEquals(
        0,
        performance.getSpeechWaitBlockerCount(
            Performance.SPEECH_WAIT_BLOCKER_UNINTERRUPTIBLE_ANNOUNCEMENT));
    assertEquals(0, performance.getSpeechWaitBlockerCount(Performance.SPEECH_WAIT_BLOCKER_OTHER));
  }

  @Test
  public void copyTextToClipboard_announcementSpoken_historyKeepsTheCopiedUtterance() {
    LastSpokenTextHolder.setLastSpokenText("hello world");

    assertTrue(speechController.copyTextToClipboard("hello world", Performance.EVENT_ID_UNTRACKED));

    assertEquals(List.of("copied, hello world"), failoverTts.spokenTexts);
    assertEquals(List.of("hello world"), LastSpokenTextHolder.getSpokenHistory());
    assertEquals("hello world", LastSpokenTextHolder.getLastSpokenText());
  }
  private EventId trackedNavigation() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.IMMEDIATE_SPEECH, true);
    EventId event = Performance.getInstance().onGestureEventReceived(1);
    Performance.getInstance().onNavigationActionStarted(event);
    return event;
  }

  @Test
  public void immediateNavigationClearsOldNoncriticalQueuedAnnouncements() {
    SpeechControllerImpl.navigationSpeechInterruptsAnnouncements = false;
    speakAnnouncement(speechController, "current announcement");
    speakAnnouncement(speechController, "older queued announcement");
    speechController.speak("navigation", SpeechController.QUEUE_MODE_FLUSH_ALL,
        0, null, trackedNavigation());
    assertEquals(List.of("current announcement", "navigation"), failoverTts.spokenTexts);
  }

  @Test
  public void immediateNavigationPreservesGloballyUninterruptibleSpeech() {
    speak(speechController, "critical utterance", SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED);
    speechController.speak("navigation", SpeechController.QUEUE_MODE_FLUSH_ALL,
        0, null, trackedNavigation());
    assertEquals(List.of("critical utterance"), failoverTts.spokenTexts);
  }

  @Test
  public void immediateNavigationPreservesWaitCapExemptSpeech() {
    speechController.speak("protected utterance", SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH,
        FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP, null, Performance.EVENT_ID_UNTRACKED);
    SpeechControllerImpl.navigationSpeechInterruptsAnnouncements = false;
    speechController.speak("navigation", SpeechController.QUEUE_MODE_FLUSH_ALL,
        0, null, trackedNavigation());
    assertEquals(List.of("protected utterance"), failoverTts.spokenTexts);
  }

  private void completeItem(SpeechControllerImpl controller, int index) throws Exception {
    var complete = SpeechControllerImpl.class.getDeclaredMethod(
        "onFragmentCompleted", String.class, boolean.class, boolean.class, boolean.class);
    complete.setAccessible(true);
    complete.invoke(controller, "talkback_" + index, true, true, true);
  }

  private SpeechController.UtteranceCompleteRunnable announceLock(SpeechControllerImpl controller) {
    SpeechController.UtteranceCompleteRunnable done = status -> {};
    controller.speak(
        "screen off",
        Performance.EVENT_ID_UNTRACKED,
        SpeechController.SpeakOptions.create()
            .setFlags(FeedbackItem.FLAG_SCREEN_OFF | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP)
            .setQueueMode(SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH)
            .setCompletedAction(done));
    return done;
  }

  @Test
  public void lockFinishesCurrentThenAnnouncesThenContinues() throws Exception {
    speak(speechController, "current", SpeechController.QUEUE_MODE_QUEUE);
    speak(speechController, "next", SpeechController.QUEUE_MODE_QUEUE);
    announceLock(speechController);
    assertEquals(List.of("current"), failoverTts.spokenTexts);
    completeItem(speechController, 0);
    assertEquals(List.of("current", "screen off"), failoverTts.spokenTexts);
    completeItem(speechController, 1);
    assertEquals(List.of("current", "screen off", "next"), failoverTts.spokenTexts);
  }

  @Test
  public void lockWithoutContinuationDropsOnlyWaitingItemsBeforeAnnouncement() throws Exception {
    speak(speechController, "current", SpeechController.QUEUE_MODE_QUEUE);
    speak(speechController, "next", SpeechController.QUEUE_MODE_QUEUE);
    speechController.discardQueuedSpeechOnLock();
    announceLock(speechController);
    assertEquals(List.of("current"), failoverTts.spokenTexts);
    completeItem(speechController, 0);
    completeItem(speechController, 1);
    assertEquals(List.of("current", "screen off"), failoverTts.spokenTexts);
  }

  @Test
  public void lockNeverInterruptsEvenWhenAlwaysInterruptIsEnabled() throws Exception {
    SpeechControllerImpl controller = controllerWithAlwaysInterrupt(true);
    speak(controller, "current", SpeechController.QUEUE_MODE_QUEUE);
    announceLock(controller);
    assertEquals(List.of("current"), activeTts.spokenTexts);
    completeItem(controller, 0);
    assertEquals(List.of("current", "screen off"), activeTts.spokenTexts);
  }

  @Test
  public void lockWhenIdleSpeaksImmediately() {
    announceLock(speechController);
    assertEquals(List.of("screen off"), failoverTts.spokenTexts);
  }

  @Test
  public void fastWakeRemovesOnlyThePendingLockAnnouncement() throws Exception {
    speak(speechController, "current", SpeechController.QUEUE_MODE_QUEUE);
    speak(speechController, "next", SpeechController.QUEUE_MODE_QUEUE);
    var off = announceLock(speechController);
    speechController.cancelScreenAnnouncement(off);
    completeItem(speechController, 0);
    assertEquals(List.of("current", "next"), failoverTts.spokenTexts);
  }
}
