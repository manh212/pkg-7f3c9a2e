/*
 * Copyright (C) 2016 Google Inc.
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

import static android.text.Spanned.SPAN_INCLUSIVE_EXCLUSIVE;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;
import static com.google.android.accessibility.utils.output.FeedbackItem.FLAG_SOURCE_IS_VOLUME_CONTROL;
import static com.google.android.accessibility.utils.output.SpeechCleanupUtils.ALL;
import static com.google.android.accessibility.utils.output.SpeechCleanupUtils.MOST;
import static java.lang.Math.min;
import static java.util.stream.Collectors.toCollection;

import android.accessibilityservice.AccessibilityService;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecordingConfiguration;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeech.Engine;
import android.speech.tts.Voice;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ReplacementSpan;
import android.text.style.TtsSpan;
import android.util.Range;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import com.google.android.accessibility.utils.BuildVersionUtils;
import com.google.android.accessibility.utils.ClipboardHistory;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.Logger;
import com.google.android.accessibility.utils.BatteryUsageTracker;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Performance.PreparedSpeechWork;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.monitor.RecentUserInput;
import com.google.android.accessibility.utils.R;
import com.google.android.accessibility.utils.SpannableUtils;
import com.google.android.accessibility.utils.SpannableUtils.SourceTextSpan;
import com.google.android.accessibility.utils.StringBuilderUtils;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech.FailoverTtsListener;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech.SpeechParam;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech.UtteranceInfoCombo;
import com.google.android.accessibility.utils.output.SpeechCacheManager.LoadSpeechResultNotifier;
import com.google.android.accessibility.utils.output.SpeechCachePlayer.SpeechInfo;
import com.google.android.accessibility.utils.output.SpeechCleanupUtils.PunctuationVerbosity;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import org.checkerframework.checker.initialization.qual.UnknownInitialization;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Handles text-to-speech. It should be operated in the thread initializing the instance. */
public class SpeechControllerImpl implements SpeechController {
  /** Feedback type of speaking capital letter. */
  @IntDef({
    CAPITAL_LETTERS_TYPE_SPEAK_CAP,
    CAPITAL_LETTERS_TYPE_PITCH,
    CAPITAL_LETTERS_TYPE_SOUND_FEEDBACK,
  })
  @Retention(RetentionPolicy.SOURCE)
  public @interface CapitalLetterHandlingMethod {}

  public static final int CAPITAL_LETTERS_TYPE_SPEAK_CAP = 1;
  public static final int CAPITAL_LETTERS_TYPE_PITCH = 2;
  public static final int CAPITAL_LETTERS_TYPE_SOUND_FEEDBACK = 3;

  public static final float DEFAULT_SPEECH_PITCH = 1.0f;

  private static final String TAG = "SpeechControllerImpl";

  public interface SpeechMirrorListener {
    /**
     * Mirrors outgoing speech text to a remote controller.
     * Return {@code true} to suppress local playback on this device.
     */
    boolean onSpeech(CharSequence text, int queueMode, @Nullable Bundle speechParams);
  }

  @Nullable private volatile SpeechMirrorListener speechMirrorListener;

  public void setSpeechMirrorListener(@Nullable SpeechMirrorListener listener) {
    this.speechMirrorListener = listener;
  }

  public interface SpeechFilter {
    @Nullable CharSequence filter(CharSequence text);
  }

  /**
   * Meridian: marks speech from a script or another app, which sets its own rate and pitch and is
   * said as given, without Meridian's speech filter.
   */
  public static final String SPEECH_PARAM_FROM_SCRIPT = "backtalk.fromScript";

  private static volatile @Nullable SpeechFilter speechFilter;

  public static void setSpeechFilter(@Nullable SpeechFilter filter) {
    speechFilter = filter;
  }

  // Meridian: the speech dictionary, which says text the user chose differently.
  private static volatile @Nullable SpeechFilter dictionaryFilter;

  public static void setDictionaryFilter(@Nullable SpeechFilter filter) {
    dictionaryFilter = filter;
  }

  /**
   * Meridian: takes speech to change it before it is spoken, such as Automatic translation, which
   * translates it. Called on the main thread for each utterance, in order.
   */
  public interface SpeechHold {

    boolean hold(CharSequence text, int queueMode, int flags, Consumer<@Nullable CharSequence> release);
  }

  public static final String SPEECH_PARAM_RELEASED = "sandfly.released";
  public static final String SPEECH_PARAM_VOICE_PROFILE = "sandfly.voiceProfile";
  public static final String SPEECH_PARAM_BILINGUAL_SEGMENT = "sandfly.bilingualSegment";
  public static final String SPEECH_PARAM_AUDIO_STREAM = "sandfly.audioStream";
  static final String SPEECH_PARAM_NATIVE_PLAYBACK = "sandfly.nativePlayback";
  private static final long BILINGUAL_PAUSE_MS = 750;
  private long bilingualInterruptionGeneration;
  private long screenSpeechGeneration;
  private final Set<Object> externalSpeech = new HashSet<>();
  private final Set<Object> blockingExternalSpeech = new HashSet<>();
  private boolean keepScreenOnWhileSpeaking;
  /** Whether a voice-dictation session is active; it holds the same screen lock as speaking. */
  private boolean dictationActive;
  private @Nullable PowerManager.WakeLock speakingScreenLock;
  private @Nullable Application screenOnApplication;
  private @Nullable Activity resumedScreenOnActivity;
  private @Nullable View screenOnDecorView;
  private boolean screenOnDecorViewOriginallyEnabled;
  private @Nullable WindowManager screenOnWindowManager;
  private @Nullable View screenOnOverlay;
  private final Application.ActivityLifecycleCallbacks screenOnActivityCallbacks =
      new Application.ActivityLifecycleCallbacks() {
        @Override
        public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) {}

        @Override
        public void onActivityStarted(@NonNull Activity activity) {}

        @Override
        public void onActivityResumed(@NonNull Activity activity) {
          resumedScreenOnActivity = activity;
          updateSpeakingScreenLock(mIsSpeaking || !externalSpeech.isEmpty() || dictationActive);
        }

        @Override
        public void onActivityPaused(@NonNull Activity activity) {
          if (resumedScreenOnActivity == activity) {
            resumedScreenOnActivity = null;
            updateSpeakingScreenLock(mIsSpeaking || !externalSpeech.isEmpty() || dictationActive);
          }
        }

        @Override
        public void onActivityStopped(@NonNull Activity activity) {}

        @Override
        public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) {}

        @Override
        public void onActivityDestroyed(@NonNull Activity activity) {
          if (resumedScreenOnActivity == activity) {
            resumedScreenOnActivity = null;
            updateSpeakingScreenLock(mIsSpeaking || !externalSpeech.isEmpty() || dictationActive);
          }
        }
      };

  private static volatile @Nullable SpeechHold speechHold;

  public static void setSpeechHold(@Nullable SpeechHold hold) {
    speechHold = hold;
  }

  /**
   * A voice that speaks one side of a parallel bilingual reading outside the speech queue, so it
   * is heard at the same time as the side the speech controller speaks.
   */
  public interface ParallelBilingualVoice {

    /** Speaks {@code text} at once with the given voice profile, on the given stream value. */
    void speak(
        CharSequence text, String profileId, String audioStream, Runnable onStart, Runnable onFailure);

    /** Stops the parallel voice if it is speaking. */
    void stop();
  }

  private static volatile @Nullable ParallelBilingualVoice parallelBilingualVoice;

  public static void setParallelBilingualVoice(@Nullable ParallelBilingualVoice voice) {
    parallelBilingualVoice = voice;
  }

  /** Prefix for utterance IDs. */
  private static final String UTTERANCE_ID_PREFIX = "talkback_";

  /** The number of recently-spoken items to keep in history. */
  private static final int MAX_HISTORY_ITEMS = 10;

  /** The longest text the compositor's interruptible-if-long rule leaves uninterruptible. */
  private static final int SHORT_UNINTERRUPTIBLE_MAX_CHARS = 30;

  /**
   * The delay, in ms, after which a recently-spoken item will be considered for duplicate removal
   * in the event that a new feedback item has the flag {@link FeedbackItem#FLAG_SKIP_DUPLICATE}.
   * (The delay does not apply to queued items that haven't been spoken yet or to the currently
   * speaking item; these items will always be considered.)
   */
  private static final int SKIP_DUPLICATES_DELAY = 1000;

  /**
   * Assume the time between the Touch explore interaction start event & Pause gesture event is no
   * greater than this value (milli-second).
   */
  private static final long SAVED_FEEDBACK_FOR_PAUSE_TIME = 800;

  /** Reusable map used for passing parameters to the TextToSpeech. */
  private final HashMap<String, String> mSpeechParametersMap = new HashMap<>();

  /**
   * Priority queue of actions to perform before utterances start, ordered by ascending utterance
   * index.
   */
  private final PriorityQueue<UtteranceStartAction> mUtteranceStartActions = new PriorityQueue<>();

  /**
   * Priority queue of actions to perform when utterances are completed, ordered by ascending
   * utterance index.
   */
  private final PriorityQueue<UtteranceCompleteAction> mUtteranceCompleteActions =
      new PriorityQueue<>();

  /** Maps from utterance index to UtteranceRangeStartCallback. */
  private final HashMap<Integer, UtteranceRangeStartCallback> mUtteranceRangeStartCallbacks =
      new HashMap<>();

  /** The list of items to be spoken. */
  private List<FeedbackItem> feedbackQueue = Collections.synchronizedList(new ArrayList<>());

  public static volatile boolean navigationSpeechInterruptsAnnouncements = true;

  public static volatile boolean windowFocusSpeechInterruptsAnnouncements = true;

  public static volatile boolean speechWaitCapEnabled = true;

  public static volatile boolean pinnedLatencyEnabled = true;

  public static void setPinnedLatencyEnabled(boolean enabled) {
    pinnedLatencyEnabled = enabled;
  }

  static final long SPEECH_WAIT_CAP_MS = 100;

  private static final class SpeechWait {
    @Nullable FeedbackItem capSparedBlocker;
  }

  private final Map<FeedbackItem, SpeechWait> speechWaits = new IdentityHashMap<>();

  /** The list for stopping or resuming voice feedback. */
  private ArrayList<FeedbackItem> savedFeedbackQueue;

  // There are two sets of speeches to be backup. When a speech is interrupted, it will be saved to
  // CACHED set. If the interrupt is caused by a pause command, the CACHED speech will be moved to
  // SAVED set. The SAVED set is the only storage for resume purpose. This will ensure 1: The
  // current speaking item won't get lost by interrupt. 2: If the interrupt is not triggered by
  // pause command, any already SAVED speech is free of destroy.
  private ArrayList<FeedbackItem> cachedFeedbackQueue;
  private @Nullable FeedbackItem cachedFeedbackItem;
  private @Nullable FeedbackFragmentsIterator cachedFragmentIterator = null;

  /** Keep the feedbackSavedTime to correlate it to the Pause gesture */
  private long feedbackSavedTime;

  /** The list of recently-spoken items. */
  private final LinkedList<FeedbackItem> mFeedbackHistory = new LinkedList<>();

  /** Talkback speech deliberately saved by a caller of saveLastUtterance() */
  private @Nullable FeedbackItem savedUtterance;

  private final Context mContext;

  /** The SpeechController delegate, used to provide callbacks. */
  private final Delegate mDelegate;

  /** The audio manager, used to query ringer volume. */
  private final AudioManager audioManager;
  private final MediaStreamDucker mediaStreamDucker;

  /** The feedback controller, used for playing auditory icons and vibration */
  private final FeedbackController feedbackController;

  /** The text-to-speech service, used for speaking. */
  private final FailoverTextToSpeech failoverTts;

  private final boolean removeUnnecessarySpans;

  private boolean shouldHandleTtsCallBackInHandlerThread = true;

  private final boolean catchIndexOutOfBounds;

  /** Listener used for testing. */
  private SpeechControllerListener speechListener;

  private final Set<SpeechController.Observer> observers = new HashSet<>();

  /** An iterator of fragments currently being processed */
  private @Nullable FeedbackFragmentsIterator currentFragmentIterator = null;

  /** An iterator for stopping or resuming voice feedback. */
  private @Nullable FeedbackFragmentsIterator savedFragmentIterator = null;

  /** The item current being spoken, or {@code null} if the TTS is idle. */
  private @Nullable FeedbackItem currentFeedbackItem;

  /** The saved item before initializing the item current being spoken */
  private @Nullable FeedbackItem savedFeedbackItem;

  /** Whether we should request audio focus during speech. */
  private boolean useAudioFocus = false;

  /** The text-to-speech screen overlay. */
  private TextToSpeechOverlay ttsOverlay;

  /** Whether the speech controller should add utterance callbacks to FullScreenReadActor */
  private boolean injectFullScreenReadCallbacks;

  /** The utterance completed callback for FullScreenReadActor */
  private UtteranceCompleteRunnable fullScreenReadNextCallback;

  private final FailoverTtsListener failoverTtsListener;

  /**
   * The next utterance index; each utterance value will be constructed from this ever-increasing
   * index.
   */
  private int mNextUtteranceIndex = 0;

  /** Whether rate and pitch can change. */
  private boolean mUseIntonation = true;

  /** Whether reading punctuation can change. */
  private boolean mUsePunctuation = false;

  /** The options for the generated text formatting feedback. */
  private int formattingOptions = TextFormattingUtils.OPTION_NONE;

  /** The feedback mode for the generated text formatting feedback. */
  private int formattingFeedbackMode = TextFormattingUtils.FEEDBACK_MODE_NONE;

  private int punctuationVerbosity;

  /** The feedback of capital letter (default is "Cap") */
  @CapitalLetterHandlingMethod private int capLetterFeedback = CAPITAL_LETTERS_TYPE_SPEAK_CAP;

  // What to say for a letter when spelling, if not the letter. See setLetterSpeller.
  private @Nullable Function<CharSequence, @Nullable CharSequence> letterSpeller;

  /** The speech pitch adjustment for capital letters. */
  private static final float CAPITAL_LETTER_PITCH_RATE = 1.8f;

  private static final float CAPITAL_LETTER_PITCH_RATE_UPPER_BOUND = 2.0f;

  /** The speech rate adjustment (default is 1.0). */
  private float speechRate = 1.0f;

  private float speechPitch = DEFAULT_SPEECH_PITCH;

  /** The speech volume adjustment (default is 1.0). */
  private float speechVolume = 1.0f;

  /**
   * The TTS Id for an application, only used for retrieving a specific voice policy among sub
   * applications
   */
  @NonNull private String ttsSubAppId = "";

  /**
   * Whether the controller is currently speaking utterances. Used to check consistency of internal
   * speaking state.
   */
  private boolean mIsSpeaking;

  /** Indicates that we want to switch TTS silently, i.e. don't say "Using XYZ engine". */
  private boolean mSkipNextTTSChangeAnnouncement = false;

  private boolean ttsChangeAnnouncementEnabled = true;

  /** Records pause request */
  private boolean requestPause = false;

  /** Whether voice feedback is mute. */
  private boolean isMuteSpeech = false;

  /** Whether muted speech still plays its earcons and haptics, as when the user turned speech off. */
  private boolean playFeedbackWhileMuted = false;

  /** Records whether should silence speech */
  private boolean shouldSilentSpeech = false;
  private volatile boolean feedbackSuppressed;

  /** The cached inline formatting history for the last speech. */
  @VisibleForTesting @Nullable InlineFormattingHistory cachedInlineFormattingHistory = null;

  public SpeechControllerImpl(
      Context context, Delegate delegate, FeedbackController feedbackController) {
    this(
        context,
        delegate,
        feedbackController,
        new FailoverTextToSpeech(context, /* enableSpeechCache= */ false),
        /* removeUnnecessarySpans= */ false,
        /* catchIndexOutOfBounds= */ false,
        /* ttsSubAppId= */ "");
  }

  public SpeechControllerImpl(
      Context context,
      Delegate delegate,
      FeedbackController feedbackController,
      @NonNull String ttsSubAppId) {
    this(
        context,
        delegate,
        feedbackController,
        new FailoverTextToSpeech(context, /* enableSpeechCache= */ false),
        /* removeUnnecessarySpans= */ false,
        /* catchIndexOutOfBounds= */ false,
        ttsSubAppId);
  }

  public SpeechControllerImpl(
      Context context,
      Delegate delegate,
      FeedbackController feedbackController,
      boolean removeUnnecessarySpans,
      boolean catchIndexOutOfBound,
      @NonNull String ttsSubAppId,
      boolean enableSpeechCache) {
    this(
        context,
        delegate,
        feedbackController,
        new FailoverTextToSpeech(context, enableSpeechCache),
        removeUnnecessarySpans,
        catchIndexOutOfBound,
        ttsSubAppId);
  }

  @VisibleForTesting
  public SpeechControllerImpl(
      Context context,
      Delegate delegate,
      FeedbackController feedbackController,
      FailoverTextToSpeech failOverTts,
      boolean removeUnnecessarySpans) {
    this(
        context,
        delegate,
        feedbackController,
        failOverTts,
        removeUnnecessarySpans,
        /* catchIndexOutOfBounds= */ false,
        /* ttsSubAppId= */ "");
  }

  @VisibleForTesting
  public SpeechControllerImpl(
      Context context,
      Delegate delegate,
      FeedbackController feedbackController,
      FailoverTextToSpeech failOverTts,
      boolean removeUnnecessarySpans,
      @NonNull String ttsSubAppId) {
    this(
        context,
        delegate,
        feedbackController,
        failOverTts,
        removeUnnecessarySpans,
        /* catchIndexOutOfBounds= */ false,
        ttsSubAppId);
  }

  private SpeechControllerImpl(
      Context context,
      Delegate delegate,
      FeedbackController feedbackController,
      FailoverTextToSpeech failOverTts,
      boolean removeUnnecessarySpans,
      boolean catchIndexOutOfBounds,
      @NonNull String ttsSubAppId) {
    mContext = context;
    mDelegate = delegate;
    this.ttsSubAppId = ttsSubAppId;

    FormFactorUtils.initialize(mContext);
    audioManager = (AudioManager) mContext.getSystemService(Context.AUDIO_SERVICE);
    mediaStreamDucker = new MediaStreamDucker(mContext, audioManager, mHandler, this::isSpeaking);

    failoverTts = failOverTts;
    failoverTtsListener = createFailoverTtsListener();
    failoverTts.addListener(failoverTtsListener);

    this.feedbackController = feedbackController;
    injectFullScreenReadCallbacks = false;
    this.removeUnnecessarySpans = removeUnnecessarySpans;
    this.catchIndexOutOfBounds = catchIndexOutOfBounds;
    Context applicationContext = mContext.getApplicationContext();
    if (applicationContext instanceof Application) {
      screenOnApplication = (Application) applicationContext;
      screenOnApplication.registerActivityLifecycleCallbacks(screenOnActivityCallbacks);
    }
  }

  private FailoverTtsListener createFailoverTtsListener() {

    return new FailoverTextToSpeech.FailoverTtsListener() {
      @Override
      public void onBeforeUtteranceRequested(
          String utteranceId, UtteranceInfoCombo utteranceInfoCombo) {
        // Do nothing.
      }

      @Override
      public void onTtsInitialized(boolean wasSwitchingEngines, String enginePackageName) {
        SpeechControllerImpl.this.onTtsInitialized(wasSwitchingEngines);
      }

      @Override
      public void onUtteranceStarted(String utteranceId) {
        SpeechControllerImpl.this.onFragmentStarted(utteranceId);
      }

      @Override
      public void onUtteranceRangeStarted(String utteranceId, int start, int end) {
        SpeechControllerImpl.this.onFragmentRangeStarted(utteranceId, start, end);
      }

      @Override
      public void onUtteranceCompleted(String utteranceId, boolean success) {
        // Utterances from FailoverTts are considered fragments in SpeechControllerImpl
        SpeechControllerImpl.this.onFragmentCompleted(
            utteranceId, success, /* advance= */ true, /* notifyObserver= */ true);
      }

      @Override
      public void onDefaultPitchChanged(float pitch) {
        for (SpeechController.Observer observer : observers) {
          observer.onDefaultPitchChanged(pitch);
        }
      }

      @Override
      public void onDefaultRateChanged(float rate) {
        for (SpeechController.Observer observer : observers) {
          observer.onDefaultRateChanged(rate);
        }
      }
    };
  }

  @Override
  public void setTTSChangeAnnouncementEnabled(boolean enabled) {
    ttsChangeAnnouncementEnabled = enabled;
  }

  /**
   * @return {@code true} if the speech controller is currently speaking.
   */
  @Override
  public boolean isSpeaking() {
    return mIsSpeaking;
  }

  public boolean hasOtherSpeech(@UtteranceGroup int group) {
    return !externalSpeech.isEmpty()
        || !blockingExternalSpeech.isEmpty()
        || (currentFeedbackItem != null && currentFeedbackItem.getUtteranceGroup() != group)
        || feedbackQueue.stream().anyMatch(item -> item.getUtteranceGroup() != group);
  }

  public boolean shouldWaitForExternalSpeech(Object source, boolean waitForCurrentSpeech) {
    return waitForCurrentSpeech
        && (isSpeakingOrSpeechQueued()
            || externalSpeech.stream().anyMatch(voice -> voice != source)
            || blockingExternalSpeech.stream().anyMatch(voice -> voice != source));
  }

  public void setExternalSpeechState(Object source, boolean speaking, boolean blocksQueue) {
    if (speaking) externalSpeech.add(source);
    else externalSpeech.remove(source);
    if (blocksQueue) blockingExternalSpeech.add(source);
    else if (blockingExternalSpeech.remove(source)) resumeQueuedSpeechAfterExternalVoice();
    updateSpeakingScreenLock(mIsSpeaking || !externalSpeech.isEmpty() || dictationActive);
  }

  /**
   * Marks a voice-dictation session active or finished. While active, the screen is kept on
   * through the same lock and the same "keep screen on while speaking" switch as speaking: the
   * user is listening for the dictated text instead of speaking it, so the screen must not turn
   * off mid-dictation either.
   */
  public void setDictationActive(boolean active) {
    if (dictationActive == active) {
      return;
    }
    dictationActive = active;
    updateSpeakingScreenLock(mIsSpeaking || !externalSpeech.isEmpty() || dictationActive);
  }

  private void resumeQueuedSpeechAfterExternalVoice() {
    if (!isSpeechQueued() || currentFeedbackItem != null) return;
    mHandler.post(() -> {
      if (currentFeedbackItem == null && isSpeechQueued() && failoverTts.isReady()) {
        speakNextItem();
      }
    });
  }

  public void setKeepScreenOnWhileSpeaking(boolean keepOn) {
    keepScreenOnWhileSpeaking = keepOn;
    if (!keepOn && failoverTts != null) {
      failoverTts.allowDeviceSleep();
    }
    updateSpeakingScreenLock(mIsSpeaking || !externalSpeech.isEmpty() || dictationActive);
  }

  private boolean updateActivityScreenOn(boolean keepOn) {
    View currentView =
        keepOn && resumedScreenOnActivity != null
            ? resumedScreenOnActivity.getWindow().getDecorView()
            : null;
    if (screenOnDecorView != null && screenOnDecorView != currentView) {
      screenOnDecorView.setKeepScreenOn(screenOnDecorViewOriginallyEnabled);
      screenOnDecorView = null;
      LogUtils.d(TAG, "Screen stay-awake: activity view restored");
    }
    if (currentView == null) return false;
    if (screenOnDecorView == null) {
      screenOnDecorViewOriginallyEnabled = currentView.getKeepScreenOn();
      currentView.setKeepScreenOn(true);
      screenOnDecorView = currentView;
      LogUtils.d(TAG, "Screen stay-awake: activity view enabled");
    }
    return true;
  }

  @VisibleForTesting
  static WindowManager.LayoutParams createScreenOnOverlayParams() {
    WindowManager.LayoutParams params =
        new WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT);
    params.gravity = Gravity.TOP | Gravity.START;
    return params;
  }

  private void updateServiceScreenOn(boolean keepOn) {
    if (screenOnOverlay == null && keepOn && mContext instanceof AccessibilityService) {
      WindowManager manager = mContext.getSystemService(WindowManager.class);
      if (manager != null) {
        View view = new View(mContext);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        try {
          manager.addView(view, createScreenOnOverlayParams());
          screenOnWindowManager = manager;
          screenOnOverlay = view;
          LogUtils.d(TAG, "Screen stay-awake: accessibility overlay attached");
        } catch (RuntimeException e) {
          LogUtils.w(TAG, "Screen stay-awake: accessibility overlay unavailable: %s", e);
        }
      }
    }
    if (screenOnOverlay != null && screenOnOverlay.getKeepScreenOn() != keepOn) {
      screenOnOverlay.setKeepScreenOn(keepOn);
      LogUtils.d(TAG, "Screen stay-awake: accessibility overlay keep-on %s", keepOn);
    }
  }

  private void removeServiceScreenOn() {
    if (screenOnWindowManager != null && screenOnOverlay != null) {
      screenOnOverlay.setKeepScreenOn(false);
      try {
        screenOnWindowManager.removeViewImmediate(screenOnOverlay);
      } catch (RuntimeException e) {
        LogUtils.w(TAG, "Screen stay-awake: accessibility overlay removal failed: %s", e);
      }
    }
    screenOnWindowManager = null;
    screenOnOverlay = null;
  }

  @SuppressLint({"WakelockTimeout", "Deprecated"})
  private void updateSpeakingScreenLock(boolean speaking) {
    boolean shouldKeepOn = speaking && keepScreenOnWhileSpeaking;
    boolean activityKeepsOn = updateActivityScreenOn(shouldKeepOn);
    PowerManager power = mContext.getSystemService(PowerManager.class);
    updateServiceScreenOn(
        shouldKeepOn && !activityKeepsOn && power != null && power.isInteractive());
    if (!shouldKeepOn || activityKeepsOn) {
      if (speakingScreenLock != null && speakingScreenLock.isHeld()) {
        speakingScreenLock.release();
        BatteryUsageTracker.onWakeLockRelease("Meridian:ReadingScreen");
        LogUtils.d(TAG, "Screen stay-awake: service wake lock released");
      }
      return;
    }
    if (power == null || !power.isInteractive()) return;
    if (speakingScreenLock == null) {
      speakingScreenLock = power.newWakeLock(
          PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE,
          "Meridian:ReadingScreen");
      speakingScreenLock.setReferenceCounted(false);
    }
    if (!speakingScreenLock.isHeld()) {
      speakingScreenLock.acquire();
      BatteryUsageTracker.onWakeLockAcquire("Meridian:ReadingScreen");
      LogUtils.d(TAG, "Screen stay-awake: service wake lock acquired");
    }
  }

  @Override
  public boolean readyToPause() {
    // Speech is still playing when the pause gesture did not start a new touch interaction, for
    // example right after a swipe. Then pause the current speech, not an older saved copy.
    if (currentFeedbackItem != null) {
      return true;
    }
    long delta = SystemClock.uptimeMillis() - feedbackSavedTime;
    return cachedFeedbackItem != null && delta <= SAVED_FEEDBACK_FOR_PAUSE_TIME;
  }

  @Override
  public void addObserver(@UnknownInitialization(Observer.class) Observer observer) {
    observers.add(observer);
  }

  @Override
  public void removeObserver(SpeechController.Observer observer) {
    observers.remove(observer);
  }

  public void setMediaWriteListener(@Nullable BiConsumer<Integer, Integer> listener) {
    mediaStreamDucker.setMediaWriteListener(listener);
  }

  public int mediaVolumeForControls(int observed) {
    return mediaStreamDucker.volumeForControls(observed);
  }

  public void prepareForMediaAdjustment() {
    mediaStreamDucker.prepareForAdjustment();
  }

  public void setUseAudioFocus(boolean useAudioFocus) {
    this.useAudioFocus = useAudioFocus;
    if (!this.useAudioFocus) {
      mediaStreamDucker.restoreNow();
    }
  }

  public void setUseIntonation(boolean useIntonation) {
    mUseIntonation = useIntonation;
  }

  public void setFormattingOptions(int options) {
    this.formattingOptions = options;
  }

  public void setFormattingFeedbackMode(int feedbackMode) {
    this.formattingFeedbackMode = feedbackMode;
  }

  public void setUsePunctuation(boolean usePunctuation) {
    mUsePunctuation = usePunctuation;
  }

  public void setPunctuationVerbosity(@PunctuationVerbosity int punctuationVerbosity) {
    this.punctuationVerbosity = punctuationVerbosity;
    // TalkBack handles speaking punctuation if Speak punctuation verbosity preference is All or
    // Most except Some.
    mUsePunctuation = punctuationVerbosity == ALL || punctuationVerbosity == MOST;
  }

  public void setCapLetterFeedback(@CapitalLetterHandlingMethod int capLetterFeedback) {
    this.capLetterFeedback = capLetterFeedback;
  }

  public void setSpeechPitch(float speechPitch) {
    if (this.speechPitch != speechPitch) {
      this.speechPitch = speechPitch;
      for (SpeechController.Observer observer : observers) {
        observer.onSpeechPitchChanged(speechPitch);
      }
    }
  }

  public void setSpeechRate(float speechRate) {
    if (this.speechRate != speechRate) {
      this.speechRate = speechRate;
      for (SpeechController.Observer observer : observers) {
        observer.onSpeechRateChanged(speechRate);
      }
    }
  }

  @VisibleForTesting
  public float getSpeechRate() {
    return speechRate;
  }

  public void setSpeechVolume(float speechVolume) {
    this.speechVolume = speechVolume;
  }

  /**
   * @return {@code true} if the speech controller has feedback queued up to speak
   */
  private boolean isSpeechQueued() {
    return !feedbackQueue.isEmpty();
  }

  @Override
  public boolean isSpeakingOrSpeechQueued() {
    return isSpeaking() || isSpeechQueued();
  }

  /** Read-only limited interface for reading speech state from parent SpeechController. */
  public class State {
    public boolean isSpeaking() {
      return SpeechControllerImpl.this.isSpeaking();
    }

    public boolean isSpeakingInUtteranceGroup(@UtteranceGroup int group) {
      return isSpeaking()
          && currentFeedbackItem != null
          && currentFeedbackItem.getUtteranceGroup() == group;
    }

    /**
     * In addition to check any feedback items are queued or spoken by {@link
     * #isSpeakingOrSpeechQueued()}, this method excludes the feedback items which are tagged with
     * {@code FeedbackItem#FLAG_SOURCE_IS_VOLUME_CONTROL}. That is used to identify the items
     * generated by Volume control UI.
     */
    public boolean isSpeakingOrQueuedAndNotSourceIsVolumeAnnouncement() {
      if (isSpeakingNonVolumeControl() || !externalSpeech.isEmpty()) {
        return true;
      }
      synchronized (feedbackQueue) {
        return feedbackQueue.stream().anyMatch(item -> !item.hasFlag(FLAG_SOURCE_IS_VOLUME_CONTROL));
      }
    }

    /**
     * Returns whether speech is actively playing for real content (excluding volume-control
     * percentage announcements tagged with {@code FeedbackItem#FLAG_SOURCE_IS_VOLUME_CONTROL}).
     */
    public boolean isSpeakingNonVolumeControl() {
      return isSpeaking()
          && (currentFeedbackItem == null
              || !currentFeedbackItem.hasFlag(FLAG_SOURCE_IS_VOLUME_CONTROL));
    }

    public @Nullable Set<Voice> getVoices() {
      return SpeechControllerImpl.this.getVoices();
    }

    public @Nullable Set<Locale> getLanguages() {
      return getLanguages("");
    }

    public @Nullable Set<Locale> getLanguages(@NonNull String ttsSubAppId) {
      return SpeechControllerImpl.this.getLanguages(ttsSubAppId);
    }
  }

  /** Read-only interface for reading speech state. */
  public final State state = new State();

  @Override
  public void setSpeechListener(SpeechControllerListener speechListener) {
    this.speechListener = speechListener;
  }

  /** Speaks the usual way from now on, rather than through low-latency audio. */
  public void speakWithoutLowLatencyAudio() {
    failoverTts.speakWithoutLowLatencyAudio();
  }

  @Override
  public void setHandleTtsCallbackInHandlerThread(boolean shouldHandleTtsCallBackInHandlerThread) {
    this.shouldHandleTtsCallBackInHandlerThread = shouldHandleTtsCallBackInHandlerThread;
    failoverTts.setHandleTtsCallbackInHandlerThread(shouldHandleTtsCallBackInHandlerThread);
  }

  /**
   * Sets whether the SpeechControllerImpl should inject utterance completed callbacks for advancing
   * continuous reading.
   */
  @Override
  public void setShouldInjectAutoReadingCallbacks(
      boolean shouldInject, UtteranceCompleteRunnable nextItemCallback) {
    fullScreenReadNextCallback = shouldInject ? nextItemCallback : null;
    injectFullScreenReadCallbacks = shouldInject;

    if (!shouldInject) {
      removeUtteranceCompleteAction(nextItemCallback);
    }
  }

  /**
   * Forces a reload of the user's preferred TTS engine, if it is available and the current TTS
   * engine is not the preferred engine.
   *
   * @param quiet suppresses the "Using XYZ engine" message if the TTS engine changes
   */
  public void updateTtsEngine(boolean quiet) {
    mSkipNextTTSChangeAnnouncement = quiet;
    failoverTts.updateDefaultEngine();
  }

  /**
   * Gets the {@link FailoverTextToSpeech} instance that is serving as a text-to-speech service.
   *
   * @return The text-to-speech service.
   */
  @Override
  public FailoverTextToSpeech getFailoverTts() {
    return failoverTts;
  }

  @Override
  public boolean isTtsReady() {
    return failoverTts.isReady();
  }

  @Override
  public void setVoice(Voice voice) {
    failoverTts.setVoice(voice);
  }

  @Override
  public @Nullable Voice getVoice() {
    try {
      if (failoverTts.isReady()) {
        android.speech.tts.TextToSpeech engine = failoverTts.getEngineInstance();
        return engine != null ? engine.getVoice() : null;
      }

      LogUtils.w(TAG, "Attempted to get voice before TTS was initialized.");
      return null;
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "TTS client crashed while getting voice.");
      e.printStackTrace();
      return null;
    }
  }

  @Override
  public @Nullable Set<Voice> getVoices() {
    try {
      if (failoverTts.isReady()) {
        android.speech.tts.TextToSpeech engine = failoverTts.getEngineInstance();
        if (engine != null) {
          return engine.getVoices();
        }
        if (InternalAiTts.isAiEngine(failoverTts.getCurrentTtsEnginePackage())) {
          return new HashSet<>(InternalAiTts.getVoices(mContext));
        }
        return null;
      }

      LogUtils.w(TAG, "Attempted to get voices before TTS was initialized.");
      return null;
    } catch (Exception e) {
      LogUtils.e(TAG, "TTS client crashed while generating language menu items");
      e.printStackTrace();
      return null;
    }
  }

  @Override
  public @Nullable Set<Voice> getVoices(@NonNull String ttsSubAppId) {
    Set<Voice> voices = getVoices();
    if (voices == null) {
      return null;
    }
    return voices.stream()
        .filter(voice -> voice.getFeatures().contains(ttsSubAppId))
        .collect(toCollection(HashSet::new));
  }

  @Override
  public @Nullable Voice getDefaultVoiceForS2S() {
    try {
      if (failoverTts.isReady()) {
        android.speech.tts.TextToSpeech engine = failoverTts.getEngineInstance();
        return engine != null ? engine.getDefaultVoice() : null;
      }

      LogUtils.w(TAG, "Attempted to get voices before TTS was initialized.");
      return null;
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "TTS client crashed while getting voices");
      e.printStackTrace();
      return null;
    }
  }

  private @Nullable Set<Locale> getLanguages(@NonNull String ttsSubAppId) {
    Set<Voice> voices = getVoices();
    if (voices == null) {
      return null;
    }

    // If caller specified a ttsSubAppId, we should filter the voices by that id. If no voice is
    // found, return null.
    if (!ttsSubAppId.isEmpty()) {
      if (voices.stream().noneMatch(voice -> voice.getFeatures().contains(ttsSubAppId))) {
        return null;
      }
    }

    // Using Set because there are many duplicate Voice in TextToSpeech.getVoices().
    Set<Locale> languagesAvailable = new HashSet<>();

    for (Voice voice : voices) {
      Set<String> features = voice.getFeatures();
      // Filtering the installed voices to add to the menu
      if ((features != null)
          && !features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
          && !voice.isNetworkConnectionRequired()) {
        languagesAvailable.add(voice.getLocale());
      }
    }

    return languagesAvailable;
  }

  /** Repeats the last spoken utterance. */
  public boolean repeatLastUtterance() {
    return repeatUtterance(getLastUtterance());
  }

  /** Copies saved talkback speech to clipboard. */
  public boolean copySavedUtteranceToClipboard(EventId eventId) {
    return copyUtteranceToClipboard(savedUtterance, eventId);
  }

  /** Copies the last phrase spoken by TalkBack to clipboard */
  public boolean copyLastUtteranceToClipboard(EventId eventId) {
    return copyUtteranceToClipboard(getLastUtterance(), eventId);
  }

  /** Copies a phrase spoken by TalkBack to clipboard */
  public boolean copyUtteranceToClipboard(FeedbackItem item, EventId eventId) {
    if (item == null) {
      return false;
    }

    // Copy what was on screen, such as emoji, not the words speech used for it.
    CharSequence copyableText =
        EmojiSpeech.restoreOriginalText(
            SpannableUtils.getCopyableText(item.getAggregateText()));

    return copyTextToClipboard(copyableText, eventId);
  }

  /** Copies text to the clipboard and announces the copy, as for a spoken utterance. */
  public boolean copyTextToClipboard(@Nullable CharSequence text, EventId eventId) {
    if (TextUtils.isEmpty(text)) {
      return false;
    }

    final ClipboardManager clipboard =
        (ClipboardManager) mContext.getSystemService(Context.CLIPBOARD_SERVICE);
    ClipData clip = ClipData.newPlainText(null, text);
    clipboard.setPrimaryClip(clip);
    ClipboardHistory.record(mContext, text);

    // Verify that we actually have the utterance on the clipboard
    if (FeatureSupport.supportReadClipboard()) {
      clip = clipboard.getPrimaryClip();
    }
    if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
      speak(
          mContext.getString(
              R.string.template_text_copied, clip.getItemAt(0).getText().toString()) /* text */,
          QUEUE_MODE_INTERRUPT /* queue mode */,
          FeedbackItem.FLAG_NO_HISTORY /* flags */,
          null /* speech params */,
          eventId);
      return true;
    } else {
      return false;
    }
  }

  /** Saves most recent talkback speech. */
  public void saveLastUtterance() {
    savedUtterance = getLastUtterance();
    LastSpokenTextHolder.setSavedSpokenText(
        (savedUtterance == null) ? null : savedUtterance.getAggregateText());
  }

  /** Returns {@code true} if SpeechControllerImpl should interrupt speech */
  public boolean getShouldSilentSpeech() {
    return shouldSilentSpeech;
  }

  public void setSilenceSpeech(boolean shouldSlientSpeech) {
    this.shouldSilentSpeech = shouldSlientSpeech;
  }

  public void setFeedbackSuppressed(boolean suppressed) {
    feedbackSuppressed = suppressed;
  }

  /** Returns the last spoken utterance. */
  public @Nullable FeedbackItem getLastUtterance() {
    if (mFeedbackHistory.isEmpty()) {
      return null;
    }
    return mFeedbackHistory.getLast();
  }

  /** Re-speaks saved talkback speech. */
  public boolean repeatSavedUtterance() {
    return repeatUtterance(savedUtterance);
  }

  /** Repeats the provided utterance. */
  public boolean repeatUtterance(@Nullable FeedbackItem item) {
    if (item == null) {
      return false;
    }
    /*
     * We copy and speak the last item with history enabled.
     * This guarantees that it is consistently the last item in the history.
     * Otherwise the window title will be spoken when the context menu closes
     * and if the user invokes this action again, it will repeat the window title.
     */
    final FeedbackItem newItem = new FeedbackItem(item);
    newItem.addFlag(
        FeedbackItem.FLAG_FORCE_FEEDBACK_ALL);
    speak(
        /* item= */ newItem,
        /* queueMode= */ QUEUE_MODE_BIT_FLUSH_ALL,
        /* startAction= */ null,
        /* rangeStartCallback= */ null,
        /* completedAction= */ null);
    return true;
  }

  /**
   * Sets what to say for a letter when spelling, such as its phonetic word, or {@code null} to say
   * the letter. The function returns {@code null} for a character to say it as usual.
   */
  public void setLetterSpeller(@Nullable Function<CharSequence, @Nullable CharSequence> speller) {
    letterSpeller = speller;
  }

  /** Spells the last spoken utterance. */
  public boolean spellLastUtterance() {
    FeedbackItem last = getLastUtterance();
    return (last == null) ? false : spellUtterance(last);
  }

  /** Announces the spelling of saved talkback speech. */
  public boolean spellSavedUtterance() {
    return (savedUtterance == null) ? false : spellUtterance(savedUtterance);
  }

  /** Spells the given utterance. */
  public boolean spellUtterance(FeedbackItem utterance) {
    // Spell what was on screen, such as emoji, not the words speech used for it.
    CharSequence text = EmojiSpeech.restoreOriginalText(utterance.getAggregateText());
    /*
     * We spell the utterance then append a copy of the original utterance to the history.
     * This guarantees that it is consistently the last item in the history.
     * Otherwise the window title will be spoken when the context menu closes
     * and if the user invokes this action again, it will spell the window title.
     */
    boolean result = spellUtterance(text);
    final FeedbackItem newUtterance = new FeedbackItem(utterance);
    mFeedbackHistory.addLast(newUtterance);
    return result;
  }

  /** Spells the text. */
  public boolean spellUtterance(CharSequence text) {
    if (TextUtils.isEmpty(text)) {
      return false;
    }

    final SpannableStringBuilder builder = new SpannableStringBuilder();
    for (int i = 0; i < text.length(); i++) {
      // An emoji, which may be many characters, is spelled as one, by its name.
      int emojiEnd = EmojiSpeech.emojiEnd(mContext, text, i);
      if (emojiEnd > i) {
        StringBuilderUtils.appendWithSeparator(builder, text.subSequence(i, emojiEnd));
        i = emojiEnd - 1;
        continue;
      }
      final String cleanedChar = SpeechCleanupUtils.getCleanValueFor(mContext, text.charAt(i));
      @Nullable CharSequence spelledLetter =
          (letterSpeller == null) ? null : letterSpeller.apply(String.valueOf(text.charAt(i)));

      StringBuilderUtils.appendWithSeparator(
          builder, (spelledLetter == null) ? cleanedChar : spelledLetter);
    }
    SpeakOptions options = SpeakOptions.create();
    options.mQueueMode = QUEUE_MODE_BIT_INTERRUPT | QUEUE_MODE_BIT_UNINTERRUPTIBLE_BY_NEW_SPEECH;
    options.mFlags =
        FeedbackItem.FLAG_NO_HISTORY
            | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL;
    options.mUtteranceGroup = UTTERANCE_GROUP_DEFAULT;
    speak(builder, /* eventId= */ null, options);
    return true;
  }

  /** Speaks the name of the currently active TTS engine. */
  private void speakCurrentEngine() {
    final CharSequence engineLabel = failoverTts.getEngineLabel();
    if (TextUtils.isEmpty(engineLabel)) {
      return;
    }

    final String text = mContext.getString(R.string.template_current_tts_engine, engineLabel);

    EventId eventId = EVENT_ID_UNTRACKED; // Not tracking performance for TTS initialization.
    speak(
        text,
        null,
        null,
        0,
        FeedbackItem.FLAG_NO_HISTORY
            | FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE
            | FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_MICROPHONE_ACTIVE,
        UTTERANCE_GROUP_DEFAULT,
        null,
        null,
        eventId);
  }

  /**
   * @see #speak(CharSequence, Set, Set, int, int, int, Bundle, Bundle, UtteranceStartRunnable,
   *     UtteranceRangeStartCallback, UtteranceCompleteRunnable, EventId)
   */
  @Override
  public void speak(
      CharSequence text,
      int queueMode,
      int flags,
      @Nullable Bundle speechParams,
      @Nullable EventId eventId) {
    speak(text, null, null, queueMode, flags, UTTERANCE_GROUP_DEFAULT, speechParams, null, eventId);
  }

  /**
   * @see #speak(CharSequence, Set, Set, int, int, int, Bundle, Bundle, UtteranceStartRunnable,
   *     UtteranceRangeStartCallback, UtteranceCompleteRunnable, EventId)
   */
  @Override
  public void speak(
      CharSequence text,
      int queueMode,
      int flags,
      @Nullable Bundle speechParams,
      @Nullable UtteranceStartRunnable startingAction,
      @Nullable UtteranceRangeStartCallback rangeStartCallback,
      @Nullable UtteranceCompleteRunnable completedAction,
      EventId eventId) {
    speak(
        text,
        null,
        null,
        queueMode,
        flags,
        UTTERANCE_GROUP_DEFAULT,
        speechParams,
        null,
        startingAction,
        rangeStartCallback,
        completedAction,
        eventId);
  }

  /**
   * @see #speak(CharSequence, Set, Set, int, int, int, Bundle, Bundle, UtteranceStartRunnable,
   *     UtteranceRangeStartCallback, UtteranceCompleteRunnable, EventId)
   */
  @Override
  public void speak(
      CharSequence text,
      @Nullable Set<Integer> earcons,
      @Nullable Set<Integer> haptics,
      int queueMode,
      int flags,
      int uttranceGroup,
      @Nullable Bundle speechParams,
      @Nullable Bundle nonSpeechParams,
      @Nullable EventId eventId) {
    speak(
        text,
        earcons,
        haptics,
        queueMode,
        flags,
        uttranceGroup,
        speechParams,
        nonSpeechParams,
        null,
        null,
        null,
        eventId);
  }

  /**
   * @see #speak(CharSequence, Set, Set, int, int, int, Bundle, Bundle, UtteranceStartRunnable,
   *     UtteranceRangeStartCallback, UtteranceCompleteRunnable, EventId)
   */
  @Override
  public void speak(CharSequence text, @Nullable EventId eventId, @Nullable SpeakOptions options) {
    if (options == null) {
      options = SpeakOptions.create();
    }
    speak(
        text,
        options.mEarcons,
        options.mHaptics,
        options.mQueueMode,
        options.mFlags,
        options.mUtteranceGroup,
        options.mSpeechParams,
        options.mNonSpeechParams,
        options.mStartingAction,
        options.mRangeStartCallback,
        options.mCompletedAction,
        eventId);
  }

  @Override
  public void addSpeech(
      CharSequence text,
      LoadSpeechResultNotifier resultNotifier,
      @Nullable Bundle speechParams,
      @Nullable EventId eventId) {
    if (resultNotifier instanceof NavigationPcmCache.PreparationNotifier preparation) {
      if (LatencyExperiments.preparePcm()) {
        prepareNavigationSpeech(text, preparation.getFlags(), speechParams,
            preparation.getGeneration(), preparation.getLocalOnly(), preparation.getAdjacent(),
            preparation.getUrgent());
      }
      return;
    }
    final HashMap<String, String> params = new HashMap<>();

    // Add all custom speech parameters.
    if (speechParams != null) {
      for (String key : speechParams.keySet()) {
        params.put(key, String.valueOf(speechParams.get(key)));
      }
    }

    float pitch =
        speechPitch * (mUseIntonation ? parseFloatParam(params, SpeechParam.PITCH, 1) : 1);
    final float rate =
        speechRate * (mUseIntonation ? parseFloatParam(params, SpeechParam.RATE, 1) : 1);

    failoverTts.addSpeech(text, resultNotifier, pitch, rate, eventId);
  }

  private void prepareNavigationSpeech(
      CharSequence text, int flags, @Nullable Bundle speechParams, long preparationGeneration,
      boolean localOnly, boolean adjacent, boolean urgent) {
    if (isMuteSpeech || speechHold != null || TextUtils.isEmpty(text)) return;
    @Nullable SpeechFilter filter = speechFilter;
    boolean fromScript = speechParams != null && speechParams.containsKey(SPEECH_PARAM_FROM_SCRIPT);
    if (filter != null && !fromScript) {
      @Nullable CharSequence filtered = filter.filter(text);
      if (filtered != null) {
        text = filtered;
      }
    }
    boolean released = speechParams != null && speechParams.containsKey(SPEECH_PARAM_RELEASED);
    @Nullable SpeechFilter dictionary = dictionaryFilter;
    if (dictionary != null && !released && !TextUtils.isEmpty(text)) {
      @Nullable CharSequence said = dictionary.filter(text);
      if (said != null) {
        text = said;
      }
    }
    if (TextUtils.isEmpty(text)) return;
    CharSequence source = EmojiSpeech.process(mContext, replaceSpanByContentDescription(text));
    FeedbackItem prepared = FeedbackProcessingUtils.generateFeedbackItemFromInput(
        mContext, source, mUsePunctuation, cachedInlineFormattingHistory, formattingOptions,
        formattingFeedbackMode, removeUnnecessarySpans, null, null, flags,
        UTTERANCE_GROUP_DEFAULT, speechParams, null, null);
    makeSpeakablePunctuation(prepared);
    // Q11b: fragments per prepared item — the mean (FRAGMENTS_PREPARED / ITEMS_PREPARED)
    // sizes the non-first-fragment slice of TEXT_MISS. Counted once per item generated
    // here, before the loop below prepares only its first non-empty fragment.
    Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.ITEMS_PREPARED);
    Performance.getInstance()
        .onPreparedSpeechWork(PreparedSpeechWork.FRAGMENTS_PREPARED, prepared.getFragments().size());
    for (FeedbackFragment fragment : prepared.getFragments()) {
      if (TextUtils.isEmpty(fragment.getText())) {
        continue;
      }
      Bundle parameters = fragment.getSpeechParams();
      float pitch = speechPitch * (mUseIntonation ? parameters.getFloat(SpeechParam.PITCH, 1f) : 1f);
      float rate = speechRate * (mUseIntonation ? parameters.getFloat(SpeechParam.RATE, 1f) : 1f);
      failoverTts.prepareNavigationPcm(fragment.getText(), fragment.getLocale(), pitch, rate,
          prepared.hasFlag(FeedbackItem.FLAG_RATE_IS_ABSOLUTE), preparationGeneration, localOnly,
          adjacent, urgent);
      break;
    }
  }

  @Override
  public void removeSpeech(SpeechInfo speechInfo) {
    failoverTts.removeSpeech(speechInfo);
  }

  @Override
  public void cleanCache() {
    failoverTts.cleanCache();
  }

  @Override
  public long getCacheSizeMb() {
    return failoverTts.getCacheSizeMb();
  }

  /** Toggle the voice feedback flag with additional state change notification. */
  @Override
  public void toggleVoiceFeedback() {
    if (isMuteSpeech) {
      // Un-mute the speech, then speak the state.
      isMuteSpeech = false;
      playFeedbackWhileMuted = false;
      speak(
          mContext.getString(R.string.function_on),
          QUEUE_MODE_BIT_UNINTERRUPTIBLE_BY_NEW_SPEECH,
          FeedbackItem.FLAG_FORCE_FEEDBACK_ALL,
          /* speechParams= */ null,
          EVENT_ID_UNTRACKED);
    } else {
      // Speak the state before mute the speech feedback.
      speak(
          mContext.getString(R.string.function_off),
          QUEUE_MODE_BIT_UNINTERRUPTIBLE_BY_NEW_SPEECH,
          FeedbackItem.FLAG_FORCE_FEEDBACK_ALL,
          /* speechParams= */ null,
          EVENT_ID_UNTRACKED);
      isMuteSpeech = true;
      playFeedbackWhileMuted = true;
    }
  }

  @Override
  public boolean isMute() {
    return isMuteSpeech;
  }

  @Override
  public void setMute(boolean mute) {
    isMuteSpeech = mute;
    playFeedbackWhileMuted = false;
  }

  /**
   * Cleans up and speaks an <code>utterance</code>. The <code>queueMode</code> determines whether
   * the speech will interrupt or wait on queued speech events.
   *
   * <p>This method does nothing if the text to speak is empty. See {@link
   * TextUtils#isEmpty(CharSequence)} for implementation.
   *
   * <p>See {@link SpeechCleanupUtils#cleanUp} for text clean-up implementation.
   *
   * @param text The text to speak.
   * @param earcons The set of earcon IDs to play.
   * @param haptics The set of vibration patterns to play.
   * @param queueMode The queue mode to use for speaking. One of:
   *     <ul>
   *       <li>{@link #QUEUE_MODE_INTERRUPT}
   *       <li>{@link #QUEUE_MODE_QUEUE}
   *       <li>{@link #QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH}
   *       <li>{@link #QUEUE_MODE_CAN_IGNORE_INTERRUPTS}
   *       <li>{@link #QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH_CAN_IGNORE_INTERRUPTS}
   *       <li>{@link #QUEUE_MODE_INTERRUPT_AND_UNINTERRUPTIBLE_BY_NEW_SPEECH}
   *     </ul>
   *
   * @param flags Bit mask of speaking flags. Use {@code 0} for no flags, or a combination of the
   *     flags defined in {@link FeedbackItem}
   * @param speechParams Speaking parameters. Not all parameters are supported by all engines. One
   *     of:
   *     <ul>
   *       <li>{@link SpeechParam#PITCH}
   *       <li>{@link SpeechParam#RATE}
   *       <li>{@link SpeechParam#VOLUME}
   *     </ul>
   *
   * @param nonSpeechParams Non-Speech parameters. Optional, but can include {@link
   *     Utterance#KEY_METADATA_EARCON_RATE} and {@link Utterance#KEY_METADATA_EARCON_VOLUME}
   * @param startAction The action to run before this utterance starts.
   * @param rangeStartCallback The callback to update the range of utterance being spoken.
   * @param completedAction The action to run after this utterance has been spoken.
   */
  @Override
  public void speak(
      CharSequence text,
      @Nullable Set<Integer> earcons,
      @Nullable Set<Integer> haptics,
      int requestedQueueMode,
      int flags,
      int utteranceGroup,
      @Nullable Bundle speechParams,
      @Nullable Bundle nonSpeechParams,
      @Nullable UtteranceStartRunnable startAction,
      @Nullable UtteranceRangeStartCallback rangeStartCallback,
      @Nullable UtteranceCompleteRunnable completedAction,
      @Nullable EventId eventId) {

    if (feedbackSuppressed) {
      if (completedAction != null) {
        runUtteranceCompleteRunnable(completedAction, STATUS_NOT_SPOKEN);
      }
      return;
    }
    if (isMuteSpeech) {
      LogUtils.v(TAG, "Voice feedback is off.");
      // The sounds and vibrations of the utterance still play, like those that come without
      // speech, such as touching empty space.
      if (playFeedbackWhileMuted) {
        playEarconsAndHaptics(earcons, haptics, nonSpeechParams, eventId);
      }
      return;
    }

    if ((flags & FLAG_SOURCE_IS_VOLUME_CONTROL) != 0
        && state.isSpeakingOrQueuedAndNotSourceIsVolumeAnnouncement()) {
      if (completedAction != null) {
        runUtteranceCompleteRunnable(completedAction, STATUS_INTERRUPTED);
      }
      return;
    }

    int queueMode = requestedQueueMode;
    if (text instanceof BilingualSpeechText bilingual) {
      if ((queueMode & QUEUE_MODE_BIT_INTERRUPT) != 0) {
        bilingualInterruptionGeneration++;
      }
      speakBilingual(
          bilingual, queueMode, flags, utteranceGroup, speechParams, nonSpeechParams,
          startAction, rangeStartCallback, completedAction, eventId);
      return;
    }

    @Nullable SpeechFilter filter = speechFilter;
    boolean fromScript = speechParams != null && speechParams.containsKey(SPEECH_PARAM_FROM_SCRIPT);
    if (filter != null && !fromScript && !TextUtils.isEmpty(text)) {
      @Nullable CharSequence filtered = filter.filter(text);
      if (filtered != null) {
        text = filtered;
      }
    }

    @Nullable SpeechMirrorListener mirror = speechMirrorListener;
    if (mirror != null && !TextUtils.isEmpty(text)) {
      if (mirror.onSpeech(text, queueMode, speechParams)) {
        if (completedAction != null) {
          runUtteranceCompleteRunnable(completedAction, STATUS_SPOKEN);
        }
        return;
      }
    }

    boolean released = speechParams != null && speechParams.containsKey(SPEECH_PARAM_RELEASED);
    if ((queueMode & QUEUE_MODE_BIT_INTERRUPT) != 0
        && (speechParams == null || !speechParams.containsKey(SPEECH_PARAM_BILINGUAL_SEGMENT))) {
      bilingualInterruptionGeneration++;
      // Speech that interrupts also silences a parallel bilingual reading's second voice.
      if (parallelBilingualVoice != null) parallelBilingualVoice.stop();
    }
    // Speech a hold released has been through the dictionary already.
    @Nullable SpeechFilter dictionary = dictionaryFilter;
    if (dictionary != null && !released && !TextUtils.isEmpty(text)) {
      @Nullable CharSequence said = dictionary.filter(text);
      if (said != null) {
        text = said;
      }
    }

    @Nullable SpeechHold hold = speechHold;
    if (hold != null && !fromScript && !released && !TextUtils.isEmpty(text)) {
      @Nullable Bundle heldParams = speechParams;
      long screenGeneration = screenSpeechGeneration;
      boolean held =
          hold.hold(
              text,
              queueMode,
              flags,
              heldText -> {
                if (heldText == null
                    || (screenGeneration != screenSpeechGeneration
                        && (flags & (FeedbackItem.FLAG_SCREEN_OFF
                            | FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)) != 0)) {
                  if (completedAction != null) {
                    completedAction.run(STATUS_INTERRUPTED);
                  }
                  return;
                }
                Bundle releasedParams = heldParams == null ? new Bundle() : new Bundle(heldParams);
                releasedParams.putBoolean(SPEECH_PARAM_RELEASED, true);

                speak(
                    heldText,
                      null,
                      null,
                    queueMode,
                    flags,
                    utteranceGroup,
                    releasedParams,
                    nonSpeechParams,
                    startAction,
                    rangeStartCallback,
                    completedAction,
                    eventId);
              });
      if (held) {

        playEarconsAndHaptics(earcons, haptics, nonSpeechParams, eventId);
        return;
      }
    }

    if (TextUtils.isEmpty(text)
        && (earcons == null || earcons.isEmpty())
        && (haptics == null || haptics.isEmpty())) {
      // don't process request with empty feedback
      if ((flags & FeedbackItem.FLAG_ADVANCE_CONTINUOUS_READING) != 0) {
        tryNotifyFullScreenReaderCallback();
      }
      return;
    }

    text = replaceSpanByContentDescription(text);
    text = EmojiSpeech.process(mContext, text);
    final FeedbackItem pendingItem =
        FeedbackProcessingUtils.generateFeedbackItemFromInput(
            mContext,
            text,
            mUsePunctuation,
            cachedInlineFormattingHistory,
            formattingOptions,
            formattingFeedbackMode,
            removeUnnecessarySpans,
            earcons,
            haptics,
            flags,
            utteranceGroup,
            speechParams,
            nonSpeechParams,
            eventId);
    updateInlineFormattingHistory(text, flags);
    makeSpeakablePunctuation(pendingItem);
    speak(pendingItem, queueMode, startAction, rangeStartCallback, completedAction);
  }

  private void speakBilingual(
      BilingualSpeechText bilingual,
      int queueMode,
      int flags,
      int utteranceGroup,
      @Nullable Bundle speechParams,
      @Nullable Bundle nonSpeechParams,
      @Nullable UtteranceStartRunnable startAction,
      @Nullable UtteranceRangeStartCallback rangeStartCallback,
      @Nullable UtteranceCompleteRunnable completedAction,
      @Nullable EventId eventId) {
    long generation = bilingualInterruptionGeneration;
    if ((queueMode & QUEUE_MODE_BIT_INTERRUPT) != 0) {
      failoverTts.interruptBilingualProfiles();
    }
    ParallelBilingualVoice originalVoice = parallelBilingualVoice;
    if (bilingual.isParallel() && originalVoice != null) {
      Bundle params =
          bilingualParams(speechParams, bilingual.translatedProfile(), bilingual.audioStream());
      Runnable speakTranslation = () -> {
        if (generation != bilingualInterruptionGeneration) {
          if (completedAction != null) completedAction.run(STATUS_INTERRUPTED);
          return;
        }
        speak(
            bilingual.translated(), null, null, queueMode, flags, utteranceGroup, params,
            nonSpeechParams, startAction, rangeStartCallback, completedAction, eventId);
      };
      originalVoice.speak(
          bilingual.original(), bilingual.originalProfile(), bilingual.audioStream(),
          () -> mHandler.postDelayed(speakTranslation, BILINGUAL_PAUSE_MS),
          () -> {
            if (completedAction != null) completedAction.run(STATUS_INTERRUPTED);
          });
      return;
    }
    List<BilingualSpeechText.Segment> segments = bilingual.segments();
    speakBilingualSegment(
        bilingual, segments, 0, generation, queueMode, flags, utteranceGroup, speechParams,
        nonSpeechParams, startAction, rangeStartCallback, completedAction, eventId);
  }

  /** Speaks one bilingual segment, then chains to the next after a short pause. */
  private void speakBilingualSegment(
      BilingualSpeechText bilingual,
      List<BilingualSpeechText.Segment> segments,
      int index,
      long generation,
      int queueMode,
      int flags,
      int utteranceGroup,
      @Nullable Bundle speechParams,
      @Nullable Bundle nonSpeechParams,
      @Nullable UtteranceStartRunnable startAction,
      @Nullable UtteranceRangeStartCallback rangeStartCallback,
      @Nullable UtteranceCompleteRunnable completedAction,
      @Nullable EventId eventId) {
    BilingualSpeechText.Segment segment = segments.get(index);
    boolean last = index == segments.size() - 1;
    Bundle params = bilingualParams(speechParams, segment.profile(), bilingual.audioStream());
    speak(
        segment.text(), null, null,
        index == 0 ? queueMode : QUEUE_MODE_QUEUE, flags, utteranceGroup, params,
        index == 0 ? nonSpeechParams : null,
        index == 0 ? startAction : null,
        index == 0 ? rangeStartCallback : null,
        status -> {
          if (last || status != STATUS_SPOKEN) {
            if (completedAction != null) completedAction.run(status);
            return;
          }
          mHandler.postDelayed(
              () -> {
                if (generation != bilingualInterruptionGeneration) {
                  if (completedAction != null) completedAction.run(STATUS_INTERRUPTED);
                  return;
                }
                speakBilingualSegment(
                    bilingual, segments, index + 1, generation, queueMode, flags, utteranceGroup,
                    speechParams, nonSpeechParams, startAction, rangeStartCallback, completedAction,
                    eventId);
              },
              BILINGUAL_PAUSE_MS);
        },
        eventId);
  }

  private static Bundle bilingualParams(
      @Nullable Bundle original, String profile, String audioStream) {
    Bundle params = original == null ? new Bundle() : new Bundle(original);
    params.putBoolean(SPEECH_PARAM_RELEASED, true);
    params.putBoolean(SPEECH_PARAM_BILINGUAL_SEGMENT, true);
    if (profile.isEmpty()) {
      params.remove(SPEECH_PARAM_VOICE_PROFILE);
    } else {
      params.putString(SPEECH_PARAM_VOICE_PROFILE, profile);
    }
    if (audioStream == null || audioStream.isEmpty()) {
      params.remove(SPEECH_PARAM_AUDIO_STREAM);
    } else {
      params.putString(SPEECH_PARAM_AUDIO_STREAM, audioStream);
    }
    return params;
  }

  private void makeSpeakablePunctuation(FeedbackItem item) {
    if (!mUsePunctuation) {
      return;
    }
    for (FeedbackFragment originalFragment : item.getFragments()) {
      CharSequence sourceText = originalFragment.getText();
      if (TextUtils.isEmpty(sourceText)) {
        continue;
      }
      SpannableStringBuilder builder = new SpannableStringBuilder(sourceText);
      // An exception list to keep the range of each span within the source text. It could help to
      // check any conflict spans for the scanned punctuation.
      List<Range<Integer>> rangeList = new ArrayList<>();
      // Adding the exception cases of reading punctuation.
      // 1. Identifier Span
      // 2. TtsSpan
      // 3. Other span which would conflict to the punctuation should be added into the list
      /* Don't use java.util.stream.Stream in accessibility/utils until it's supported.
      Stream.of(
              ((Spanned) sourceText)
                  .getSpans(0, sourceText.length(), SpannableUtils.IdentifierSpan.class),
              ((Spanned) sourceText).getSpans(0, sourceText.length(), TtsSpan.class))
          .flatMap(Stream::of)
          .forEach(
              s ->
                  rangeList.add(
                      new Range<Integer>(builder.getSpanStart(s), builder.getSpanEnd(s))));
       */
      List<Object> spans = new ArrayList<>();
      Collections.addAll(
          spans,
          ((Spanned) sourceText)
              .getSpans(0, sourceText.length(), SpannableUtils.IdentifierSpan.class));
      Collections.addAll(
          spans, ((Spanned) sourceText).getSpans(0, sourceText.length(), TtsSpan.class));
      for (Object span : spans) {
        rangeList.add(new Range<Integer>(builder.getSpanStart(span), builder.getSpanEnd(span)));
      }

      boolean fragmentChanged = false;
      Locale locale = originalFragment.getLocale();
      Context configurationContext = mContext;
      if (locale != null) {
        // When the fragment's locale is specified, we need to get the punctuation symbol according
        // the this locale, instead of the system's one.
        Configuration configuration = new Configuration(mContext.getResources().getConfiguration());
        configuration.setLocale(locale);
        configurationContext = mContext.createConfigurationContext(configuration);
      }
      // Traverse the entire text and locate for each symbol, which has a punctuation name and is
      // not conflict with existing exception list, then add a tts span with the punctuation name.
      for (int i = 0; i < sourceText.length(); i++) {
        char ch = sourceText.charAt(i);
        @Nullable String cleanValue =
            SpeechCleanupUtils.characterToName(configurationContext, ch, punctuationVerbosity);
        if (cleanValue != null) {
          /* Don't use java.util.stream.Stream in accessibility/utils until it's supported.
          int x = i;
          Optional<Range<Integer>> match =
              rangeList.stream().filter(range -> range.contains(x)).findFirst();
          if (!match.isPresent()) {
            fragmentChanged = true;
            builder.setSpan(
                new TtsSpan.TextBuilder(cleanValue).build(), i, i + 1, SPAN_INCLUSIVE_EXCLUSIVE);
          }
           */
          fragmentChanged |= checkAndInsertSpanForPunctuation(builder, rangeList, i, cleanValue);
        }
      }
      if (fragmentChanged) {
        originalFragment.setText(builder);
      }
    }
  }

  /**
   * Verify if the location of punctuation has conflict to any exception spans.
   *
   * @return true if no conflict and adds a tts span for the mapped term.
   */
  private boolean checkAndInsertSpanForPunctuation(
      SpannableStringBuilder builder,
      List<Range<Integer>> rangeList,
      int index,
      @Nullable String cleanValue) {
    if (cleanValue == null) {
      return false;
    }
    for (Range<Integer> range : rangeList) {
      if (range.contains(index)) {
        return false;
      }
    }
    builder.setSpan(
        new TtsSpan.TextBuilder(cleanValue).build(), index, index + 1, SPAN_INCLUSIVE_EXCLUSIVE);
    return true;
  }

  /** Find and replace any ReplacementSpan, whose content description is not null, with TTS span. */
  private static CharSequence replaceSpanByContentDescription(CharSequence text) {
    if (!FeatureSupport.supportContentDescriptionInReplacementSpan()
        || TextUtils.isEmpty(text)
        || !(text instanceof Spanned)) {
      return text;
    }
    ReplacementSpan[] replacementSpans =
        ((Spanned) text).getSpans(0, text.length(), ReplacementSpan.class);
    if (replacementSpans == null || replacementSpans.length == 0) {
      return text;
    }
    SpannableStringBuilder spannable = new SpannableStringBuilder(text);
    for (ReplacementSpan span : replacementSpans) {
      CharSequence replacementText = span.getContentDescription();
      if (replacementText == null) {
        continue;
      }
      LogUtils.v(TAG, "Replace ReplacementSpan by content description: %s", replacementText);
      int spanToReplaceStart = spannable.getSpanStart(span);
      int spanToReplaceEnd = spannable.getSpanEnd(span);
      int spanToReplaceFlags = spannable.getSpanFlags(span);
      spannable.removeSpan(span);
      spannable.setSpan(
          new TtsSpan.TextBuilder(replacementText.toString()).build(),
          spanToReplaceStart,
          spanToReplaceEnd,
          spanToReplaceFlags);
    }
    return spannable;
  }

  private static final long RECENT_DUPLICATE_GUARD_MS = 450L;
  private static final long RAPID_BOUNCE_DUPLICATE_GUARD_MS = 120L;
  private @Nullable String lastDuplicateGuardText;
  private long lastDuplicateGuardTimeMs;

  private void speak(
      FeedbackItem item,
      int queueMode,
      @Nullable UtteranceStartRunnable startAction,
      @Nullable UtteranceRangeStartCallback rangeStartCallback,
      @Nullable UtteranceCompleteRunnable completedAction) {

    if (feedbackSuppressed) {
      if (completedAction != null) {
        runUtteranceCompleteRunnable(completedAction, STATUS_NOT_SPOKEN);
      }
      return;
    }
    boolean screenTransition = item.hasFlag(FeedbackItem.FLAG_SCREEN_OFF)
        || item.hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME);
    if (!screenTransition && item.getUtteranceGroup() != UTTERANCE_GROUP_KEYBOARD
        && failoverTts.isAlwaysInterruptSpeechOn()) {
      queueMode |= QUEUE_MODE_BIT_INTERRUPT;
    }

    // If this FeedbackItem is flagged as NO_SPEECH, ignore speech and
    // immediately process earcons and haptics without disrupting the speech
    // queue.
    // TODO: Consider refactoring non-speech feedback out of
    // this class entirely.
    if (item.hasFlag(FeedbackItem.FLAG_NO_SPEECH)) {
      for (FeedbackFragment fragment : item.getFragments()) {
        playEarconsFromFragment(fragment, item.getEventId());
        playHapticsFromFragment(fragment, item.getEventId());
      }
      if (item.hasFlag(FeedbackItem.FLAG_ADVANCE_CONTINUOUS_READING)) {
        tryNotifyFullScreenReaderCallback();
      }
      return;
    }

    int[] expectedUtteranceId = new int[1];
    expectedUtteranceId[0] = -1;
    CharSequence aggregateText = item.getAggregateText();
    String guardText = TextUtils.isEmpty(aggregateText) ? null : aggregateText.toString();
    long nowMs = android.os.SystemClock.uptimeMillis();
    long sinceLastGuardMs = nowMs - lastDuplicateGuardTimeMs;
    boolean recentDuplicate =
        guardText != null
            && guardText.equals(lastDuplicateGuardText)
            && sinceLastGuardMs > 0
            && sinceLastGuardMs <= RECENT_DUPLICATE_GUARD_MS;
    boolean rapidBounceDuplicate =
        guardText != null
            && item.getUtteranceGroup() == UTTERANCE_GROUP_DEFAULT
            && guardText.equals(lastDuplicateGuardText)
            && sinceLastGuardMs > 0
            && sinceLastGuardMs <= RAPID_BOUNCE_DUPLICATE_GUARD_MS;
    if ((item.hasFlag(FeedbackItem.FLAG_SKIP_DUPLICATE)
            && (hasItemOnQueueOrSpeaking(item, expectedUtteranceId) || recentDuplicate))
        || (rapidBounceDuplicate && !screenTransition)) {
      Iterator<UtteranceCompleteAction> iterator = mUtteranceCompleteActions.iterator();
      while (iterator.hasNext()) {
        UtteranceCompleteAction utteranceCompleteAction = iterator.next();
        if (utteranceCompleteAction.utteranceIndex == peekNextUtteranceId()) {
          if (expectedUtteranceId[0] != -1) {
            utteranceCompleteAction.utteranceIndex = expectedUtteranceId[0];
          } else {
            iterator.remove();
          }
        }
      }
      return;
    }
    if (guardText != null) {
      lastDuplicateGuardText = guardText;
      lastDuplicateGuardTimeMs = nowMs;
    }

    // Play earcons and haptics immediately for interrupting, gesture, or navigation speech so
    // tactile and auditory feedback never waits behind the speech queue or TTS readiness, then
    // clear them from the fragment so processNextFragmentInternal() can never play them twice.
    if (shouldPlayNonSpeechImmediately(item, queueMode)) {
      List<FeedbackFragment> fragments = item.getFragments();
      if (!fragments.isEmpty()) {
        FeedbackFragment firstFragment = fragments.get(0);
        if (!firstFragment.getEarcons().isEmpty() || !firstFragment.getHaptics().isEmpty()) {
          playEarconsFromFragment(firstFragment, item.getEventId());
          playHapticsFromFragment(firstFragment, item.getEventId());
          firstFragment.clearAllEarcons();
          firstFragment.clearAllHaptics();
        }
      }
    }

    item.setFlushGlobalTtsQueue(
        SpeechController.hasQueueModeFlagSet(queueMode, QUEUE_MODE_BIT_INTERRUPT));
    item.setUninterruptibleByNewSpeech(
        SpeechController.hasQueueModeFlagSet(
            queueMode, QUEUE_MODE_BIT_UNINTERRUPTIBLE_BY_NEW_SPEECH));
    item.setCanIgnoreInterrupts(
        SpeechController.hasQueueModeFlagSet(queueMode, QUEUE_MODE_BIT_CAN_IGNORE_INTERRUPTS));
    item.setGloballyUninterruptible(
        SpeechController.hasQueueModeFlagSet(queueMode, QUEUE_MODE_BIT_GLOBALLY_UNINTERRUPTED));
    item.setStartAction(startAction);
    item.setRangeStartCallback(rangeStartCallback);
    item.setCompletedAction(completedAction);

    boolean currentFeedbackInterrupted = false;
    if (shouldClearQueue(item, queueMode)) {
      FeedbackItemFilter filter = getFeedbackItemFilter(item, queueMode);
      // Call onUtteranceComplete on each queue item to be cleared.
      ListIterator<FeedbackItem> iterator = feedbackQueue.listIterator(0);
      while (iterator.hasNext()) {
        FeedbackItem currentItem = iterator.next();
        if (filter.accept(currentItem)) {
          iterator.remove();
          notifyItemInterrupted(currentItem);
        }
      }

      if (currentFeedbackItem != null && filter.accept(currentFeedbackItem)) {
        // Always flush if current item interrupted.
        item.setFlushGlobalTtsQueue(true);
        notifyItemInterrupted(currentFeedbackItem);
        currentFeedbackInterrupted = true;
      }
    }

    boolean isGestureInterrupt =
        item.getEventId() != null
            && item.getEventId().getEventType() == Performance.EVENT_TYPE_GESTURE;
    if (!currentFeedbackInterrupted
        && currentFeedbackItem != null
        && speechMayCutAnnouncement(item)
        && !currentFeedbackItem.isInterruptibleByNewSpeech()
        && !currentFeedbackItem.isGloballyUninterruptible()
        && (isGestureInterrupt || !isProtectedNotificationOrToast(currentFeedbackItem))) {
      ListIterator<FeedbackItem> iterator = feedbackQueue.listIterator(0);
      while (iterator.hasNext()) {
        FeedbackItem queuedItem = iterator.next();
        if (!queuedItem.isInterruptibleByNewSpeech()
            && !queuedItem.isGloballyUninterruptible()
            && (isGestureInterrupt || !isProtectedNotificationOrToast(queuedItem))) {
          iterator.remove();
          notifyItemInterrupted(queuedItem);
        }
      }
      item.setFlushGlobalTtsQueue(true);
      notifyItemInterrupted(currentFeedbackItem);
      currentFeedbackInterrupted = true;
      if (isGestureInterrupt) {
        Performance.getInstance().onNavigationSpeechInterrupt();
      } else {
        Performance.getInstance().onWindowFocusSpeechInterrupt();
      }
    }

    if (LatencyExperiments.Feature.IMMEDIATE_SPEECH.enabled()
        && Performance.getInstance().isNavigationEvent(item.getEventId())) {
      ListIterator<FeedbackItem> waiting = feedbackQueue.listIterator();
      while (waiting.hasNext()) {
        FeedbackItem older = waiting.next();
        if (!older.isGloballyUninterruptible()
            && !older.hasFlag(FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP)) {
          waiting.remove();
          notifyItemInterrupted(older);
        }
      }
      if (!currentFeedbackInterrupted && currentFeedbackItem != null
          && !currentFeedbackItem.isGloballyUninterruptible()
          && !currentFeedbackItem.hasFlag(FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP)) {
        item.setFlushGlobalTtsQueue(true);
        notifyItemInterrupted(currentFeedbackItem);
        currentFeedbackInterrupted = true;
      }
    }
    Performance.getInstance().onFeedbackComposed(item.getEventId(), item.getFirstSpokenText());
    if (item.hasFlag(FeedbackItem.FLAG_SCREEN_OFF)) {
      feedbackQueue.add(0, item);
    } else if (item.hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)) {
      int insertIndex = 0;
      while (insertIndex < feedbackQueue.size()
          && feedbackQueue.get(insertIndex).hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)) {
        insertIndex++;
      }
      feedbackQueue.add(insertIndex, item);
      if (currentFeedbackItem != null && !currentFeedbackItem.isGloballyUninterruptible()) {
        feedbackQueue.add(insertIndex + 1, currentFeedbackItem);
        currentFeedbackItem = null;
        currentFragmentIterator = null;
        item.setFlushGlobalTtsQueue(true);
      }
    } else {
      feedbackQueue.add(item);
    }
    if (speechListener != null) {
      speechListener.onUtteranceQueued(item);
    }

    // If TTS isn't ready, this should be the only item in the queue.
    if (!failoverTts.isReady()) {
      LogUtils.w(
          TAG, "TTS is not ready; queued item until initialized: " + item);
      return;
    }

    if ((currentFeedbackItem == null) || currentFeedbackInterrupted) {
      currentFragmentIterator = null;
      speakNextItem();
    } else {
      LogUtils.v(
          TAG, "Queued speech item, waiting for \"%s\"", currentFeedbackItem.getUtteranceId());
      Performance.getInstance()
          .recordSpeechWaitBlocker(speechWaitBlockerClass(item, currentFeedbackItem));
      speechWaits.put(item, new SpeechWait());
      if (speechWaitCapEnabled && speechMayCutAnnouncement(item)) {
        mHandler.postDelayed(() -> enforceSpeechWaitCap(item), SPEECH_WAIT_CAP_MS);
      }
    }
  }

  private void enforceSpeechWaitCap(FeedbackItem waiting) {
    if (!pinnedLatencyEnabled) {
      return;
    }
    SpeechWait wait = speechWaits.get(waiting);
    if (wait == null
        || !feedbackQueue.contains(waiting)
        || currentFeedbackItem == null
        || currentFeedbackItem == waiting) {
      return;
    }
    FeedbackItem blocker = currentFeedbackItem;
    boolean waitingIsGesture =
        waiting.getEventId() != null
            && waiting.getEventId().getEventType() == Performance.EVENT_TYPE_GESTURE;
    if (blocker.hasFlag(FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP)
        || (!waitingIsGesture && isProtectedNotificationOrToast(blocker))) {
      if (wait.capSparedBlocker != blocker) {
        wait.capSparedBlocker = blocker;
        Performance.getInstance().onSpeechWaitCapHeld();
      }
      mHandler.postDelayed(() -> enforceSpeechWaitCap(waiting), SPEECH_WAIT_CAP_MS);
      return;
    }
    ListIterator<FeedbackItem> iterator = feedbackQueue.listIterator();
    while (iterator.hasNext()) {
      FeedbackItem queued = iterator.next();
      if (queued == waiting) {
        break;
      }
      if (!queued.isInterruptibleByNewSpeech()
          && !queued.hasFlag(FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP)) {
        iterator.remove();
        notifyItemInterrupted(queued);
      }
    }
    waiting.setFlushGlobalTtsQueue(true);
    notifyItemInterrupted(blocker);
    currentFragmentIterator = null;
    Performance.getInstance().onSpeechWaitCapFlush();
    LogUtils.v(TAG, "Speech wait cap cut the utterance ahead of a waiting navigation item.");
    speakNextItem();
    if (speechWaits.containsKey(waiting)
        && currentFeedbackItem != null
        && currentFeedbackItem != waiting) {
      mHandler.postDelayed(() -> enforceSpeechWaitCap(waiting), SPEECH_WAIT_CAP_MS);
    }
  }

  private boolean shouldPlayNonSpeechImmediately(FeedbackItem item, int queueMode) {
    return true;
  }

  private static boolean isProtectedNotificationOrToast(@Nullable FeedbackItem candidate) {
    if (candidate == null) {
      return false;
    }
    if (candidate.getUtteranceGroup() == UTTERANCE_GROUP_NOTIFICATIONS) {
      return true;
    }
    EventId eventId = candidate.getEventId();
    return eventId != null
        && eventId.getEventType() == Performance.EVENT_TYPE_ACCESSIBILITY
        && eventId.getEventSubtype() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED;
  }

  static boolean speechMayCutAnnouncement(FeedbackItem item) {
    if (!pinnedLatencyEnabled) {
      return false;
    }
    EventId eventId = item.getEventId();
    if (eventId == null) {
      return false;
    }
    if (navigationSpeechInterruptsAnnouncements
        && eventId.getEventType() == Performance.EVENT_TYPE_GESTURE) {
      return true;
    }
    if (windowFocusSpeechInterruptsAnnouncements
        && eventId.getEventType() == Performance.EVENT_TYPE_ACCESSIBILITY) {
      int subtype = eventId.getEventSubtype();
      return subtype == AccessibilityEvent.TYPE_WINDOWS_CHANGED
          || subtype == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
          || subtype == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED;
    }
    return false;
  }

  private void tryNotifyFullScreenReaderCallback() {
    if (injectFullScreenReadCallbacks && fullScreenReadNextCallback != null) {
      if (shouldHandleTtsCallBackInHandlerThread) {
        mHandler.post(
            new Runnable() {
              @Override
              public void run() {
                if (fullScreenReadNextCallback != null) {
                  fullScreenReadNextCallback.run(SpeechController.STATUS_NOT_SPOKEN);
                }
              }
            });
      } else {
        fullScreenReadNextCallback.run(SpeechController.STATUS_NOT_SPOKEN);
      }
    }
  }

  private boolean shouldClearQueue(FeedbackItem item, int queueMode) {
    // QUEUE_MODE_BIT_INTERRUPT, QUEUE_MODE_BIT_FLUSH_ALL, QUEUE_MODE_BIT_CAN_IGNORE_INTERRUPTS and
    // QUEUE_MODE_BIT_UNINTERRUPTIBLE_BY_NEW_SPEECH will clear the queue.
    if (SpeechController.hasQueueModeFlagSet(queueMode, QUEUE_MODE_BIT_INTERRUPT)) {
      return true;
    }

    // If there is utterance group different from SpeechControllerImpl.UTTERANCE_GROUP_DEFAULT
    // and flag FeedbackItem.FLAG_CLEAR_QUEUED_UTTERANCES_WITH_SAME_UTTERANCE_GROUP items
    // from same UTTERANCE_GRPOUP would be cleared from queue
    if (item.getUtteranceGroup() != UTTERANCE_GROUP_DEFAULT
        && item.hasFlag(FeedbackItem.FLAG_CLEAR_QUEUED_UTTERANCES_WITH_SAME_UTTERANCE_GROUP)) {
      return true;
    }

    // If there is utterance group different from SpeechControllerImpl.UTTERANCE_GROUP_DEFAULT
    // and flag FeedbackItem.FLAG_INTERRUPT_CURRENT_UTTERANCE_WITH_SAME_UTTERANCE_GROUP
    // currently speaking item would be interrupted if it has the same utterance group
    if (item.getUtteranceGroup() != UTTERANCE_GROUP_DEFAULT
        && item.hasFlag(FeedbackItem.FLAG_INTERRUPT_CURRENT_UTTERANCE_WITH_SAME_UTTERANCE_GROUP)) {
      return true;
    }

    return false;
  }

  private FeedbackItemFilter getFeedbackItemFilter(FeedbackItem item, int queueMode) {
    FeedbackItemFilter filter = new FeedbackItemFilter();
    if (SpeechController.hasQueueModeFlagSet(queueMode, QUEUE_MODE_BIT_INTERRUPT)) {
      filter.addFeedbackItemPredicate(new FeedbackItemInterruptiblePredicate());

      if (RecentUserInput.isRecent()) {
        filter.addFeedbackItemPredicate(new NotificationBeforeUserInputPredicate());
      }
    }

    if (item.getUtteranceGroup() != UTTERANCE_GROUP_DEFAULT
        && item.hasFlag(FeedbackItem.FLAG_CLEAR_QUEUED_UTTERANCES_WITH_SAME_UTTERANCE_GROUP)) {
      FeedbackItemPredicate notCurrentItemPredicate =
          new FeedbackItemEqualSamplePredicate(currentFeedbackItem, false);
      FeedbackItemPredicate sameUtteranceGroupPredicate =
          new FeedbackItemUtteranceGroupPredicate(item.getUtteranceGroup());
      FeedbackItemPredicate clearQueuePredicate =
          new FeedbackItemConjunctionPredicateSet(
              notCurrentItemPredicate, sameUtteranceGroupPredicate);
      filter.addFeedbackItemPredicate(clearQueuePredicate);
    }

    if (item.getUtteranceGroup() != UTTERANCE_GROUP_DEFAULT
        && item.hasFlag(FeedbackItem.FLAG_INTERRUPT_CURRENT_UTTERANCE_WITH_SAME_UTTERANCE_GROUP)) {
      FeedbackItemPredicate currentItemPredicate =
          new FeedbackItemEqualSamplePredicate(currentFeedbackItem, true);
      FeedbackItemPredicate sameUtteranceGroupPredicate =
          new FeedbackItemUtteranceGroupPredicate(item.getUtteranceGroup());
      FeedbackItemPredicate clearQueuePredicate =
          new FeedbackItemConjunctionPredicateSet(
              currentItemPredicate, sameUtteranceGroupPredicate);
      filter.addFeedbackItemPredicate(clearQueuePredicate);
    }

    return filter;
  }

  private void notifyItemInterrupted(FeedbackItem item) {
    if (item == null) {
      LogUtils.w(TAG, "notifyItemInterrupted: FeedbackItem is null");
      return;
    }
    speechWaits.remove(item);
    Performance.getInstance().onNavigationInterrupted(item.getUtteranceId());
    if ((item.getUtteranceGroup() == UTTERANCE_GROUP_KEYBOARD
            || item.hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME))
        && !item.getUtteranceId().isEmpty()) {
      int utteranceIndex = parseUtteranceId(item.getUtteranceId());
      mUtteranceStartActions.removeIf(action -> action.utteranceIndex == utteranceIndex);
    }

    final UtteranceCompleteRunnable queuedItemCompletedAction = item.getCompletedAction();
    if (queuedItemCompletedAction != null) {
      queuedItemCompletedAction.run(STATUS_INTERRUPTED);
    }
  }

  /**
   * @param item : The item which is about to read.
   * @param expectedUtteranceId : When duplicate happens, this will return the expected utterance
   *     index, or keep unchanged when the associated hint should be dropped.
   * @return whether there is any speech item reading or pending to ready which is duplicate to the
   *     new item.
   */
  private boolean hasItemOnQueueOrSpeaking(FeedbackItem item, int[] expectedUtteranceId) {
    int accumulatedUtterance;
    if (currentFeedbackItem == null) {
      accumulatedUtterance = peekNextUtteranceId();
    } else {
      String utteranceId = currentFeedbackItem.getUtteranceId();
      if (utteranceId.startsWith(UTTERANCE_ID_PREFIX)) {
        accumulatedUtterance =
            Integer.parseInt(utteranceId.substring(UTTERANCE_ID_PREFIX.length()));
      } else {
        LogUtils.e(TAG, "Bad utterance ID: %s", utteranceId);
        return false;
      }
    }
    if (item == null) {
      return false;
    }

    if (feedbackTextEquals(item, currentFeedbackItem)) {
      expectedUtteranceId[0] = accumulatedUtterance;
      return true;
    }

    for (FeedbackItem queuedItem : feedbackQueue) {
      accumulatedUtterance++;
      if (feedbackTextEquals(item, queuedItem)) {
        expectedUtteranceId[0] = accumulatedUtterance;
        return true;
      }
    }

    long currentTime = item.getCreationTime();
    for (FeedbackItem recentItem : mFeedbackHistory) {
      if (currentTime - recentItem.getCreationTime() < SKIP_DUPLICATES_DELAY) {
        if (feedbackTextEquals(item, recentItem)) {
          return true;
        }
      }
    }

    return false;
  }

  /**
   * Compares feedback fragments based on their text only. Ignores other parameters such as earcons
   * and interruptibility.
   */
  private boolean feedbackTextEquals(@Nullable FeedbackItem item1, @Nullable FeedbackItem item2) {
    if (item1 == null || item2 == null) {
      return false;
    }

    List<FeedbackFragment> fragments1 = item1.getFragments();
    List<FeedbackFragment> fragments2 = item2.getFragments();

    if (fragments1.size() != fragments2.size()) {
      return false;
    }

    int size = fragments1.size();
    for (int i = 0; i < size; i++) {
      FeedbackFragment fragment1 = fragments1.get(i);
      FeedbackFragment fragment2 = fragments2.get(i);

      if (fragment1 != null
          && fragment2 != null
          && !TextUtils.equals(fragment1.getText(), fragment2.getText())) {
        return false;
      }

      if ((fragment1 == null && fragment2 != null) || (fragment1 != null && fragment2 == null)) {
        return false;
      }
    }

    return true;
  }

  /**
   * Add a new action that will be run before the given utterance index starts.
   *
   * @param index The index of the utterance that should starts after this action is executed.
   * @param runnable The code to execute.
   */
  @Override
  public void addUtteranceStartAction(int index, UtteranceStartRunnable runnable) {
    final UtteranceStartAction action = new UtteranceStartAction(index, runnable);
    mUtteranceStartActions.add(action);
  }

  @Override
  public void setUtteranceRangeStartCallback(
      int utteranceId, UtteranceRangeStartCallback callback) {
    mUtteranceRangeStartCallbacks.put(utteranceId, callback);
  }

  @Override
  public void addUtteranceCompleteAction(
      int index, @UtteranceGroup int utteranceGroup, UtteranceCompleteRunnable runnable) {
    final UtteranceCompleteAction action =
        new UtteranceCompleteAction(index, utteranceGroup, runnable);
    mUtteranceCompleteActions.add(action);
  }

  /**
   * Removes all instances of the specified runnable from the utterance complete action list.
   *
   * @param runnable The runnable to remove.
   */
  public void removeUtteranceCompleteAction(UtteranceCompleteRunnable runnable) {
    final Iterator<UtteranceCompleteAction> i = mUtteranceCompleteActions.iterator();

    while (i.hasNext()) {
      final UtteranceCompleteAction action = i.next();
      if (action.runnable == runnable) {
        i.remove();
      }
    }
  }

  @Override
  public void clearHintUtteranceCompleteAction() {
    final Iterator<UtteranceCompleteAction> iterator = mUtteranceCompleteActions.iterator();

    while (iterator.hasNext()) {
      final UtteranceCompleteAction action = iterator.next();
      if (action.utteranceGroup == UTTERANCE_GROUP_CONTENT_HINTS) {
        iterator.remove();
      }
    }
  }

  @Override
  public void interrupt(boolean stopTtsSpeechCompletely) {
    interrupt(stopTtsSpeechCompletely, true /* notifyObserver */);
  }

  public boolean holdLocalSpeechForTouch() {
    return mHandler.getLooper().isCurrentThread()
        && !hasPriorityScreenOnTimeItem()
        && failoverTts.holdLocalSpeechForTouch();
  }

  /**
   * Releases the uninterruptible lock on any active or queued screen-on time announcement so that
   * active user interaction (touching/swiping or unlocking the device) is not blocked waiting for
   * the lock-screen clock utterance to finish.
   */
  public void releaseScreenOnTimeProtection() {
    if (mHandler.getLooper().isCurrentThread()) {
      releaseScreenOnTimeProtectionFromHandlerThread();
    } else {
      mHandler.post(this::releaseScreenOnTimeProtectionFromHandlerThread);
    }
  }

  private void releaseScreenOnTimeProtectionFromHandlerThread() {
    if (currentFeedbackItem != null
        && currentFeedbackItem.hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)) {
      clearScreenOnTimeProtection(currentFeedbackItem);
    }
    for (FeedbackItem queued : feedbackQueue) {
      if (queued.hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)) {
        clearScreenOnTimeProtection(queued);
      }
    }
  }

  private static void clearScreenOnTimeProtection(FeedbackItem item) {
    item.setGloballyUninterruptible(false);
    item.setUninterruptibleByNewSpeech(false);
    item.setCanIgnoreInterrupts(false);
    item.clearFlag(FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP);
  }

  @Override
  public void interrupt(boolean stopTtsSpeechCompletely, boolean notifyObserver) {
    interrupt(
        stopTtsSpeechCompletely, notifyObserver, true /* interruptItemsThatCanIgnoreInterrupts */);
  }

  @Override
  public void interrupt(
      boolean stopTtsSpeechCompletely,
      boolean notifyObserver,
      boolean interruptItemsThatCanIgnoreInterrupts) {
    if (mHandler.getLooper().isCurrentThread()) {
      interruptFromHandlerThread(
          stopTtsSpeechCompletely, notifyObserver, interruptItemsThatCanIgnoreInterrupts);
    } else {
      mHandler.post(
          () ->
              interruptFromHandlerThread(
                  stopTtsSpeechCompletely, notifyObserver, interruptItemsThatCanIgnoreInterrupts));
    }
  }

  private void interruptFromHandlerThread(
      boolean stopTtsSpeechCompletely,
      boolean notifyObserver,
      boolean interruptItemsThatCanIgnoreInterrupts) {
    if (!interruptItemsThatCanIgnoreInterrupts) {
      if (!clearCurrentAndQueuedUtterancesThatDontIgnoreInterrupts(notifyObserver)) {
        // If there are speech items that are not removed from the speech queue, or the currently
        // speaking speech should not be interrupted, then TTS should not be stopped.
        return;
      }
    } else if (!stopTtsSpeechCompletely && hasPriorityScreenOnTimeItem()) {
      if (!clearNonPriorityScreenOnTimeUtterances(notifyObserver)) {
        return;
      }
    } else {
      // Clear all current and queued utterances.
      clearCurrentAndQueuedUtterances(notifyObserver);
    }
    bilingualInterruptionGeneration++;
    if (parallelBilingualVoice != null) parallelBilingualVoice.stop();
    LogUtils.v(TAG, "interruptInternal, stopTtsSpeechCompletely=" + stopTtsSpeechCompletely);

    clearUtteranceRangeStartCallbacks();
    mUtteranceStartActions.clear();
    // Clear and post all remaining completion actions.
    clearUtteranceCompletionActions(true);

    if (stopTtsSpeechCompletely) {
      // Stop all TTS audios.
      failoverTts.stopAll();
    } else {
      // Stop TTS audio from TalkBack.
      failoverTts.stopFromTalkBack();
    }
  }

  /**
   * Meridian: stops the speech in {@code utteranceGroup}, whether queued or speaking, and leaves
   * all other speech as it is, so that speech another app asked for can be stopped without
   * stopping Meridian's own.
   */
  public void stopUtteranceGroup(@UtteranceGroup int utteranceGroup) {
    if (!mHandler.getLooper().isCurrentThread()) {
      mHandler.post(() -> stopUtteranceGroup(utteranceGroup));
      return;
    }
    ListIterator<FeedbackItem> iterator = feedbackQueue.listIterator(0);
    while (iterator.hasNext()) {
      FeedbackItem item = iterator.next();
      if (item.getUtteranceGroup() == utteranceGroup) {
        iterator.remove();
        notifyItemInterrupted(item);
      }
    }
    if (currentFeedbackItem == null || currentFeedbackItem.getUtteranceGroup() != utteranceGroup) {
      return;
    }
    stopCurrentItem();
  }

  public void discardQueuedSpeechOnLock() {
    List<FeedbackItem> removed;
    synchronized (feedbackQueue) {
      removed = new ArrayList<>(feedbackQueue);
      feedbackQueue.clear();
    }
    for (FeedbackItem item : removed) {
      notifyItemInterrupted(item);
    }
  }

  public void cancelScreenAnnouncement(UtteranceCompleteRunnable action) {
    screenSpeechGeneration++;
    stopItem(action);
  }

  /**
   * Stops the one item whose completed action is {@code completedAction}, waiting or being spoken,
   * and goes on with the rest of the queue. The action gets {@link #STATUS_INTERRUPTED}.
   */
  public void stopItem(UtteranceCompleteRunnable completedAction) {
    if (!mHandler.getLooper().isCurrentThread()) {
      mHandler.post(() -> stopItem(completedAction));
      return;
    }
    ListIterator<FeedbackItem> iterator = feedbackQueue.listIterator(0);
    while (iterator.hasNext()) {
      FeedbackItem item = iterator.next();
      if (item.getCompletedAction() == completedAction) {
        iterator.remove();
        notifyItemInterrupted(item);
        return;
      }
    }
    if (currentFeedbackItem != null && currentFeedbackItem.getCompletedAction() == completedAction) {
      stopCurrentItem();
    }
  }

  /** Stops the item being spoken and starts the next. */
  private void stopCurrentItem() {
    bilingualInterruptionGeneration++;
    notifyItemInterrupted(currentFeedbackItem);
    currentFragmentIterator = null;
    // Stopped before the next item starts, which would otherwise queue behind it.
    failoverTts.stopFromTalkBack();
    if (!feedbackQueue.isEmpty()) {
      speakNextItem();
    } else {
      final String utteranceId = currentFeedbackItem.getUtteranceId();
      onFragmentCompleted(
          utteranceId, /* success= */ false, /* advance= */ true, /* notifyObserver= */ true);
      currentFeedbackItem = null;
    }
  }

  @NonNull
  public String getTtsSubAppId() {
    return ttsSubAppId;
  }

  public void setTtsSubAppId(@NonNull String ttsSubAppId) {
    this.ttsSubAppId = ttsSubAppId;
  }

  /** Check the last request status and then stop or resume utterance. */
  public void pauseOrResumeUtterance(boolean doPause) {
    if (doPause) {
      bilingualInterruptionGeneration++;
      if (currentFeedbackItem != null) {
        // Save and clear the current speech, as an interrupt at touch start would have.
        clearCurrentAndQueuedUtterances(/* notifyObserver= */ true);
      }
      savedFeedbackQueue = new ArrayList<>(cachedFeedbackQueue);
      savedFeedbackItem = cachedFeedbackItem;
      savedFragmentIterator =
          cachedFragmentIterator != null ? cachedFragmentIterator.deepCopy() : null;
      pause();
    } else {
      resume();
    }
    cachedFeedbackItem = null;
  }

  @Override
  public boolean isContinuousReadingPaused() {
    return (requestPause
        && savedFeedbackItem != null
        && savedFeedbackItem.hasFlag(FeedbackItem.FLAG_ADVANCE_CONTINUOUS_READING));
  }

  @Override
  public void ignorePause() {
    if (savedFeedbackQueue != null && requestPause) {
      resetSavedFeedbackInfo();
    }
  }

  @Override
  public void pause() {
    if (FormFactorUtils.isAndroidXr() && !requestPause) {
      failoverTts.stopFromTalkBack();
    }
    long delta = SystemClock.uptimeMillis() - feedbackSavedTime;
    // The savedFeedbackQueue was copied for the last interrupted speech content. If the delta
    // time between this pause method invoked and the last speech interruption is too long, we can
    // determine the saved feedback is outdated.
    if (savedFeedbackQueue != null && delta <= SAVED_FEEDBACK_FOR_PAUSE_TIME) {
      currentFeedbackItem = null;
      requestPause = true;
      failoverTts.stopFromTalkBack();
      // Low-latency speech held at the touch stays held, to carry on mid-word when resumed.
      failoverTts.keepHeldSpeech();
    }
  }

  @Override
  public void resume() {
    if (savedFeedbackQueue != null && requestPause) {
      loadSavedFeedbackInfo();
      resetSavedFeedbackInfo();
      handleSpeechStarting();
      resumeNextItemInternal();
      processNextFragmentInternal();
    }
    requestPause = false;
  }

  /** Stops speech and shuts down this controller. */
  @Override
  public void shutdown() {
    interrupt(false /* stopTtsSpeechCompletely */);
    mediaStreamDucker.restoreNow();

    failoverTts.shutdown();
    blockingExternalSpeech.clear();
    externalSpeech.clear();
    resumedScreenOnActivity = null;
    updateSpeakingScreenLock(false);
    removeServiceScreenOn();
    if (screenOnApplication != null) {
      screenOnApplication.unregisterActivityLifecycleCallbacks(screenOnActivityCallbacks);
      screenOnApplication = null;
    }

    setOverlayEnabled(false);
  }

  /** Returns the next utterance identifier. */
  @Override
  public int peekNextUtteranceId() {
    return mNextUtteranceIndex;
  }

  /** Returns the next utterance identifier and increments the utterance value. */
  private int getNextUtteranceId() {
    return mNextUtteranceIndex++;
  }

  /**
   * Sets the speech overlay to be used.
   *
   * @param newOverlay The overlay to use.
   */
  public void setOverlay(@Nullable TextToSpeechOverlay newOverlay) {
    if (ttsOverlay == null) {
      ttsOverlay = newOverlay;
    }
  }

  // TODO: Look into removing the need to set the overlay before setting the overlay
  // enabled.
  public void setOverlayEnabled(boolean enabled) {
    if (enabled && ttsOverlay == null) {
      ttsOverlay = new TextToSpeechSimpleOverlay(mContext);
    } else if (!enabled && ttsOverlay != null) {
      ttsOverlay.hide();
      ttsOverlay = null;
    }
  }

  public TextToSpeechOverlay getTtsOverlay() {
    return ttsOverlay;
  }

  /**
   * Returns {@code true} if speech should be silenced. Does not prevent haptic or auditory feedback
   * from occurring. The controller will run utterance completion actions immediately for silenced
   * utterances.
   *
   * <p>Silences speech in the following cases if not forced feedback:
   *
   * <ul>
   *   <li>Speech recognition is active and the user is not using a headset
   *   <li>Mic is recording and the user is not using a headset
   *   <li>Audio is playing
   *   <li>Phone call is active
   * </ul>
   */
  @SuppressWarnings("deprecation")
  private boolean shouldSilenceSpeech(FeedbackItem item) {
    if (mDelegate.isHeldRecordingQuiet()
        || (isAmbientSpeech(item) && mDelegate.isRecordingQuiet())) {
      return true;
    }
    // TODO: remove the legacy flag when all items are updated with the new flags
    if (item.hasFlag(FeedbackItem.FLAG_FORCE_FEEDBACK)) {
      return false;
    }
    if (shouldSilentSpeech) {
      LogUtils.v(TAG, "SilenceSpeechByFlag");
      return true;
    }
    if (shouldSilenceSpeechWhenSsbActive(item)) {
      LogUtils.v(TAG, "SilenceSpeechWhenSsbActive");
      return true;
    }
    if (shouldSilenceSpeechWhenMicrophoneActive(item)) {
      LogUtils.v(TAG, "SilenceSpeechWhenMicrophoneActive");
      return true;
    }
    if (shouldSilenceSpeechWhenAudioPlaybackActive(item)) {
      LogUtils.v(TAG, "SilenceSpeechWhenAudioPlaybackActive");
      return true;
    }
    if (shouldSilenceSpeechWhenPhoneCallActive(item)) {
      LogUtils.v(TAG, "SilenceSpeechWhenPhoneCallActive");
      return true;
    }
    return false;
  }

  private static boolean isAmbientSpeech(FeedbackItem item) {
    if (item.getUtteranceGroup() == SpeechController.UTTERANCE_GROUP_NOTIFICATIONS) {
      return true;
    }
    EventId event = item.getEventId();
    if (event == null || event.getEventType() != Performance.EVENT_TYPE_ACCESSIBILITY) {
      return false;
    }
    return switch (event.getEventSubtype()) {
      case android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT,
          android.view.accessibility.AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED,
          android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
          android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> true;
      default -> false;
    };
  }

  /** Returns {@code true} if speech should be silenced if audio is playing. */
  @SuppressWarnings("deprecation")
  private boolean shouldSilenceSpeechWhenAudioPlaybackActive(FeedbackItem item) {
    return !item.hasFlag(FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE)
        && mDelegate.isAudioPlaybackActive();
  }

  /** Returns {@code true} if speech should be silenced if microphone is recording. */
  @SuppressWarnings("deprecation")
  private boolean shouldSilenceSpeechWhenMicrophoneActive(FeedbackItem item) {
    return !item.hasFlag(FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_MICROPHONE_ACTIVE)
        && mDelegate.isMicrophoneActiveAndHeadphoneOff();
  }

  /** Returns {@code true} if speech should be silenced during speech recognition/dictation. */
  @SuppressWarnings("deprecation")
  private boolean shouldSilenceSpeechWhenSsbActive(FeedbackItem item) {
    return !item.hasFlag(FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_SSB_ACTIVE)
        && mDelegate.isSsbActive();
  }

  /** Returns {@code true} if speech should be silenced during phone call. */
  @SuppressWarnings("deprecation")
  private boolean shouldSilenceSpeechWhenPhoneCallActive(FeedbackItem item) {
    return !item.hasFlag(FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_PHONE_CALL_ACTIVE)
        && mDelegate.isPhoneCallActive();
  }

  /**
   * Sends the specified item to the text-to-speech engine. Manages internal speech controller
   * state.
   *
   * <p>This method should only be called by {@link #speakNextItem()}.
   *
   * @param item The item to speak.
   */
  @SuppressLint("InlinedApi")
  /**
   * Which class of utterance {@code waiting} is stuck behind, for the wait-attribution counts in
   * the performance statistics.
   */
  private static String speechWaitBlockerClass(FeedbackItem waiting, FeedbackItem blocking) {
    if (!waiting.shouldFlushGlobalTtsQueue()) {
      // The waiting item carries no interrupt bit of its own (for example the first focus of a
      // window, which queues by design), so it waits behind whatever is speaking.
      return Performance.SPEECH_WAIT_QUEUED_BY_DESIGN;
    }
    if (!blocking.isInterruptibleByNewSpeech()) {
      CharSequence text = blocking.getFirstSpokenText();
      int length = (text == null) ? 0 : text.length();
      if (blocking.canIgnoreInterrupts() && length <= SHORT_UNINTERRUPTIBLE_MAX_CHARS) {
        // The short-utterance class: announcements and typing echo that the
        // interruptible-if-long rule made uninterruptible.
        return Performance.SPEECH_WAIT_BLOCKER_SHORT_UNINTERRUPTIBLE;
      }
      if (!blocking.isGloballyUninterruptible()) {
        return Performance.SPEECH_WAIT_BLOCKER_UNINTERRUPTIBLE_ANNOUNCEMENT;
      }
    }
    return Performance.SPEECH_WAIT_BLOCKER_OTHER;
  }

  private void speakNextItemInternal(FeedbackItem item) {
    // Q11b: fragments per spoken item — the mean (FRAGMENTS_SPOKEN / ITEMS_SPOKEN) sizes
    // the non-first-fragment slice at speak time. Counted here, once per item entering
    // the fragment loop, so a fragment resumed after a pause is not counted twice.
    Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.ITEMS_SPOKEN);
    Performance.getInstance()
        .onPreparedSpeechWork(PreparedSpeechWork.FRAGMENTS_SPOKEN, item.getFragments().size());
    speechWaits.remove(item);
    final int utteranceIndex = getNextUtteranceId();
    final String utteranceId = UTTERANCE_ID_PREFIX + utteranceIndex;
    item.setUtteranceId(utteranceId);
    currentFragmentIterator =
        new FeedbackFragmentsIterator(item.getFragments().iterator(), utteranceId);

    final UtteranceStartRunnable startAction = item.getStartAction();
    if (startAction != null) {
      addUtteranceStartAction(utteranceIndex, startAction);
    }

    final UtteranceRangeStartCallback rangeStartCallback = item.getRangeStartCallback();
    if (rangeStartCallback != null) {
      setUtteranceRangeStartCallback(utteranceIndex, rangeStartCallback);
    }

    final UtteranceCompleteRunnable completedAction = item.getCompletedAction();
    final int utteranceGroup = item.getUtteranceGroup();
    if (completedAction != null) {
      addUtteranceCompleteAction(utteranceIndex, utteranceGroup, completedAction);
    }

    if (injectFullScreenReadCallbacks
        && item.hasFlag(FeedbackItem.FLAG_ADVANCE_CONTINUOUS_READING)) {
      addUtteranceCompleteAction(utteranceIndex, utteranceGroup, fullScreenReadNextCallback);
    }

    if ((item != null) && !item.hasFlag(FeedbackItem.FLAG_NO_HISTORY)) {
      while (mFeedbackHistory.size() >= MAX_HISTORY_ITEMS) {
        mFeedbackHistory.remove(mFeedbackHistory.peek());
      }
      mFeedbackHistory.addLast(item);
      LastSpokenTextHolder.setLastSpokenText(item.getAggregateText());
    }

    if (speechListener != null) {
      speechListener.onUtteranceStarted(item);
    }

    processNextFragmentInternal();
  }

  // Resumes the speech for continuous reading.
  private void resumeNextItemInternal() {
    FeedbackItem item = currentFeedbackItem;
    if (item == null
        || !injectFullScreenReadCallbacks
        || !item.hasFlag(FeedbackItem.FLAG_ADVANCE_CONTINUOUS_READING)) {
      return;
    }
    final int utteranceGroup = item.getUtteranceGroup();
    final String utteranceId = item.getUtteranceId();
    final int utteranceIndex =
        Integer.parseInt(utteranceId.substring(UTTERANCE_ID_PREFIX.length()));
    addUtteranceCompleteAction(utteranceIndex, utteranceGroup, fullScreenReadNextCallback);
  }

  private boolean processNextFragmentInternal() {
    // Use local variable because currentFragmentIterator could be null by race condition.
    FeedbackFragmentsIterator iterator = currentFragmentIterator;
    if (iterator == null) {
      return false;
    }
    // Use local variable because mCurrentFeedbackItem could be null by race condition.
    // See b/307482287 for more details.
    FeedbackItem feedbackItem = currentFeedbackItem;
    if (feedbackItem == null) {
      // TODO: Probably due to asynchronous overlap of onFragmentCompleted() calling
      // processNextFragmentInternal(), and clearCurrentAndQueuedUtterances() setting
      // mCurrentFeedbackItem to null.
      return false;
    }

    FeedbackFragment fragment = iterator.next();
    if (fragment == null) {
      return false;
    }

    EventId eventId = feedbackItem.getEventId();
    // The rest of a fragment, such as when paused speech resumes, played its earcons and haptics
    // when it started, so they are not played again.
    if (!iterator.nextIsContinuation()) {
      playEarconsFromFragment(fragment, eventId);
      playHapticsFromFragment(fragment, eventId);
    }

    // Reuse the global instance of speech parameters.
    final HashMap<String, String> params = mSpeechParametersMap;
    params.clear();

    // Add all custom speech parameters.
    final Bundle speechParams = fragment.getSpeechParams();
    for (String key : speechParams.keySet()) {
      params.put(key, String.valueOf(speechParams.get(key)));
    }

    // Add sub application identifier if it is set
    if (!ttsSubAppId.isEmpty()) {
      params.put("com.google.android.tts:SubapplicationIdentifierId", ttsSubAppId);
      LogUtils.v(
          TAG,
          "Bundle contains the following sub application identifier: %s",
          params.get("com.google.android.tts:SubapplicationIdentifierId"));
    }

    float volume = speechVolume * parseFloatParam(params, SpeechParam.VOLUME, 1);

    // Utterance ID, stream, and volume override item params. An utterance may name its own
    // stream, as bilingual speech does when the user picked one for it.
    String streamValue = params.get(SPEECH_PARAM_AUDIO_STREAM);
    final int stream = FailoverTextToSpeech.audioStreamForValue(
        FailoverTextToSpeech.profileSpeechStream(
            mContext, params.getOrDefault(SPEECH_PARAM_VOICE_PROFILE, ""), streamValue));
    params.put(Engine.KEY_PARAM_UTTERANCE_ID, feedbackItem.getUtteranceId());
    params.put(Engine.KEY_PARAM_STREAM, String.valueOf(stream));
    params.put(Engine.KEY_PARAM_VOLUME, String.valueOf(volume));
    HashMap<String, Integer> customFlags = new HashMap<>();

    if (feedbackItem.hasFlag(FeedbackItem.FLAG_CHUNKING_APPLIED)) {
      customFlags.put(FailoverTextToSpeech.AGGRESSIVE_CHUNK, FailoverTextToSpeech.VALUE_ON);
    }

    if (feedbackItem.hasFlag(FeedbackItem.FLAG_RATE_IS_ABSOLUTE)) {
      customFlags.put(FailoverTextToSpeech.RATE_PARAMETER_TYPE, FailoverTextToSpeech.ABSOLUTE);
    }

    boolean applyParams = mUseIntonation || params.containsKey(SPEECH_PARAM_FROM_SCRIPT);
    float pitch = speechPitch * (applyParams ? parseFloatParam(params, SpeechParam.PITCH, 1) : 1);
    float rate =
        speechRate * (applyParams ? parseFloatParam(params, SpeechParam.RATE, 1) : 1);
    String profileId = params.get(SPEECH_PARAM_VOICE_PROFILE);
    if (profileId != null && !profileId.isEmpty()) {
      android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(mContext);
      if (VoiceProfiles.ids(prefs).contains(profileId)) {
        VoiceProfiles.VoiceProfile profile = VoiceProfiles.read(prefs, profileId);
        pitch = profile.pitch();
        rate = profile.rate();
        volume = profile.volume() / 100f;
      }
    }
    CharSequence text;

    final boolean shouldSilenceFragment = shouldSilenceSpeech(feedbackItem);
    if (shouldSilenceFragment || TextUtils.isEmpty(fragment.getText())) {
      text = null;
    } else {
      text = fragment.getText();
    }
    final Locale locale = fragment.getLocale();

    final boolean preventDeviceSleep =
        keepScreenOnWhileSpeaking && feedbackItem.hasFlag(FeedbackItem.FLAG_NO_DEVICE_SLEEP);

    // for capital letter, or a phonetic word said in place of one
    if (text != null
        && ((text.length() == 1 && Character.isUpperCase(text.charAt(0)))
            || CapitalLetterSpan.covers(text)
            || CapitalLetterSpan.leads(text))) {
      switch (capLetterFeedback) {
        case CAPITAL_LETTERS_TYPE_SPEAK_CAP -> {
          // To resolve the limitation of [length == 1]. "Say capital" is handled by compositor
          // variable.
        }
        case CAPITAL_LETTERS_TYPE_PITCH ->
            pitch = min(pitch * CAPITAL_LETTER_PITCH_RATE, CAPITAL_LETTER_PITCH_RATE_UPPER_BOUND);
        case CAPITAL_LETTERS_TYPE_SOUND_FEEDBACK -> {
          // TODO: The raw resource of sound feedback is required for capital letter.
          // The window change sound stands in here, so its vibration would feel like a new window.
          if (feedbackController != null) {
            feedbackController.playAuditoryWithoutHaptic(R.raw.window_state, eventId);
          }
        }
        default -> {}
      }
    }

    final String logText = (text == null) ? null : String.format("\"%s\"", text.toString());
    LogUtils.v(
        TAG,
        "Speaking fragment text=%s, utteranceId=%s, TtsSpan=%s, locale=%s, event=%s",
        logText,
        feedbackItem.getUtteranceId(),
        SpannableUtils.spansToStringForLogging(text, TtsSpan.class),
        locale,
        eventId);

    if (text != null && feedbackItem.hasFlag(FeedbackItem.FLAG_FORCE_FEEDBACK)) {
      mDelegate.onSpeakingForcedFeedback();
    }

    // It's okay if the utterance is empty, the fail-over TTS will
    // immediately call the fragment completion listener. This process is
    // important for things like continuous reading.
    failoverTts.speak(
        text,
        locale,
        pitch,
        rate,
        params,
        customFlags,
        stream,
        volume,
        preventDeviceSleep,
        feedbackItem.shouldFlushGlobalTtsQueue(),
        eventId);

    if (ttsOverlay != null) {
      if (eventId != null) {
        ttsOverlay.displayText(text, eventId.getEventSubtype());
      } else {
        ttsOverlay.displayText(text);
      }
    }

    return true;
  }

  private void playEarconsAndHaptics(
      @Nullable Set<Integer> earcons,
      @Nullable Set<Integer> haptics,
      @Nullable Bundle nonSpeechParams,
      @Nullable EventId eventId) {
    if (earcons != null) {
      playEarcons(earcons, nonSpeechParams == null ? Bundle.EMPTY : nonSpeechParams, eventId);
    }
    if (haptics != null && feedbackController != null) {
      for (int keyResId : haptics) {
        feedbackController.playHaptic(keyResId, eventId);
      }
    }
  }

  /**
   * Plays all earcons stored in a {@link FeedbackFragment}.
   *
   * @param fragment The fragment to process
   */
  private void playEarconsFromFragment(FeedbackFragment fragment, @Nullable EventId eventId) {
    playEarcons(fragment.getEarcons(), fragment.getNonSpeechParams(), eventId);
  }

  private void playEarcons(
      Set<Integer> earcons, Bundle nonSpeechParams, @Nullable EventId eventId) {
    final float earconRate = nonSpeechParams.getFloat(Utterance.KEY_METADATA_EARCON_RATE, 1.0f);
    final float earconVolume = nonSpeechParams.getFloat(Utterance.KEY_METADATA_EARCON_VOLUME, 1.0f);
    final float earconX = nonSpeechParams.getFloat(Utterance.KEY_METADATA_EARCON_X, -1.0f);
    final float earconY = nonSpeechParams.getFloat(Utterance.KEY_METADATA_EARCON_Y, -1.0f);
    final boolean earconVibrates =
        nonSpeechParams.getBoolean(Utterance.KEY_METADATA_EARCON_VIBRATES, true);

    if (feedbackController != null) {
      for (int keyResId : earcons) {
        if (earconVibrates) {
          feedbackController.playAuditory(
              keyResId, earconRate, earconVolume, earconX, earconY, eventId);
        } else {
          feedbackController.playAuditoryWithoutHaptic(
              keyResId, earconRate, earconVolume, earconX, earconY, eventId);
        }
      }
    }
  }

  /**
   * Produces all haptic feedback stored in a {@link FeedbackFragment}.
   *
   * @param fragment The fragment to process
   */
  private void playHapticsFromFragment(FeedbackFragment fragment, @Nullable EventId eventId) {
    if (feedbackController != null) {
      for (int keyResId : fragment.getHaptics()) {
        feedbackController.playHaptic(keyResId, eventId);
      }
    }
  }

  /**
   * @return The utterance ID, or -1 if the ID is invalid.
   */
  private static int parseUtteranceId(String utteranceId) {
    // Check for bad utterance ID. This should never happen.
    if (!utteranceId.startsWith(UTTERANCE_ID_PREFIX)) {
      LogUtils.e(TAG, "Bad utterance ID: %s", utteranceId);
      return -1;
    }

    try {
      return Integer.parseInt(utteranceId.substring(UTTERANCE_ID_PREFIX.length()));
    } catch (NumberFormatException e) {
      e.printStackTrace();
      return -1;
    }
  }

  /**
   * Called when transitioning from an idle state to a speaking state, e.g. the queue was empty,
   * there was no current speech, a speech item was added to the queue, and {@link #resume()} is
   * called when status is {@link #STATUS_PAUSE} .
   *
   * @see #handleSpeechCompleted(int status)
   */
  private void handleSpeechStarting() {
    for (SpeechController.Observer observer : observers) {
      observer.onSpeechStarting();
    }

    boolean useAudioFocus = this.useAudioFocus;
    List<AudioRecordingConfiguration> recordConfigurations =
        audioManager.getActiveRecordingConfigurations();
    if (!recordConfigurations.isEmpty()) {
      useAudioFocus = false;
    }
    // An assistant such as Gemini stops its answer for good when it loses focus, even when it
    // could duck, so speech plays alongside it instead.
    if (useAudioFocus && isAssistantPlaying()) {
      useAudioFocus = false;
    }

    // A volume announcement must not itself cause another volume broadcast.
    FeedbackItem starting = currentFeedbackItem;
    if (useAudioFocus && (starting == null || !starting.hasFlag(FLAG_SOURCE_IS_VOLUME_CONTROL))) {
      mediaStreamDucker.duck();
    }

    if (mIsSpeaking) {
      LogUtils.e(TAG, "Started speech while already speaking!");
    }

    mIsSpeaking = true;
    updateSpeakingScreenLock(true);
  }

  /** Returns whether an app is playing assistant audio, such as Gemini speaking an answer. */
  private boolean isAssistantPlaying() {
    for (AudioPlaybackConfiguration config : audioManager.getActivePlaybackConfigurations()) {
      if (config.getAudioAttributes().getUsage() == AudioAttributes.USAGE_ASSISTANT) {
        return true;
      }
    }
    return false;
  }

  /**
   * Called when transitioning from a speaking state to an idle/pause state, e.g. all queued
   * utterances have been spoken, the last utterance has completed and {@link #pause()} is called
   * when {@link #isSpeaking()} is {@code true}
   *
   * @see #handleSpeechStarting()
   */
  private void handleSpeechCompleted(int status) {
    updateSpeakingScreenLock(!externalSpeech.isEmpty() || dictationActive);
    if (!mIsSpeaking) {
      // Speech already completed, such as when an interrupt completes the current item and the
      // engine then reports that it stopped. Audio focus was released then, and observers told,
      // except that a pause that stopped the speech is only known now.
      if (status == STATUS_PAUSE) {
        for (SpeechController.Observer observer : observers) {
          observer.onSpeechPaused();
        }
      }
      return;
    }

    for (SpeechController.Observer observer : observers) {
      if (status == STATUS_PAUSE) {
        observer.onSpeechPaused();

      } else if (status != STATUS_ERROR_DONT_NOTIFY_OBSERVER) {
        observer.onSpeechCompleted();
      }
    }

    mediaStreamDucker.scheduleRestore();

    mIsSpeaking = false;
  }

  /**
   * Clears the speech queue and completes the current speech item, if any.
   *
   * @param notifyObserver Whether to notify the observer about the completion of the current {@link
   *     FeedbackItem}
   */
  private void clearCurrentAndQueuedUtterances(boolean notifyObserver) {
    // We should save some of the feedback information to provide Pause / Resume feedback.
    // Because clearCurrentAndQueuedUtterances() clears all feedback
    // before recognizing the single tap with two fingers gesture.
    saveCurrentFeedbackInfo();

    // TODO: We need to traverse the items in feedbackQueue to keep
    //  item#isGloballyUninterruptible without introducing the issue of checkForComodification in
    //  this clear method.

    feedbackQueue.clear();
    currentFragmentIterator = null;

    if (currentFeedbackItem != null) {
      final String utteranceId = currentFeedbackItem.getUtteranceId();
      onFragmentCompleted(utteranceId, /* success= */ false, /* advance= */ true, notifyObserver);
      currentFeedbackItem = null;
    }
  }

  /**
   * Removes speech items from the speech queue and completes the current speech item if the speech
   * items are in queue modes other than QUEUE_MODE_CAN_IGNORE_INTERRUPTS or
   * QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH_CAN_IGNORE_INTERRUPTS or
   * QUEUE_MODE_GLOBALLY_UNINTERRUPTED.
   *
   * @param notifyObserver Whether to notify the observer about the completion of the current {@link
   *     FeedbackItem}
   * @return {@code true} if speech has been cleared from the speech queue and the currently
   *     speaking speech has been interrupted
   */
  private boolean hasPriorityScreenOnTimeItem() {
    if (currentFeedbackItem != null
        && currentFeedbackItem.hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)) {
      return true;
    }
    for (FeedbackItem queued : feedbackQueue) {
      if (queued.hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)) {
        return true;
      }
    }
    return false;
  }

  private boolean clearNonPriorityScreenOnTimeUtterances(boolean notifyObserver) {
    ListIterator<FeedbackItem> iterator = feedbackQueue.listIterator(0);
    while (iterator.hasNext()) {
      FeedbackItem queued = iterator.next();
      if (!queued.hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)) {
        iterator.remove();
        notifyItemInterrupted(queued);
      }
    }

    if (currentFeedbackItem != null
        && currentFeedbackItem.hasFlag(FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)) {
      return false;
    }

    if (currentFeedbackItem != null) {
      notifyItemInterrupted(currentFeedbackItem);
      currentFragmentIterator = null;
      if (!feedbackQueue.isEmpty()) {
        feedbackQueue.get(0).setFlushGlobalTtsQueue(true);
        speakNextItem();
        return false;
      }
      final String utteranceId = currentFeedbackItem.getUtteranceId();
      onFragmentCompleted(utteranceId, /* success= */ false, /* advance= */ true, notifyObserver);
      currentFeedbackItem = null;
      return true;
    }

    if (!feedbackQueue.isEmpty()) {
      currentFragmentIterator = null;
      speakNextItem();
      return false;
    }
    return true;
  }

  private boolean clearCurrentAndQueuedUtterancesThatDontIgnoreInterrupts(boolean notifyObserver) {

    ListIterator<FeedbackItem> iterator = feedbackQueue.listIterator(0);
    while (iterator.hasNext()) {
      FeedbackItem currentItem = iterator.next();
      if (currentItem.isGloballyUninterruptible()) {
        continue;
      }
      if (!currentItem.canIgnoreInterrupts()) {
        iterator.remove();
        notifyItemInterrupted(currentItem);
      }
    }

    boolean currentFeedbackInterrupted = false;
    if (currentFeedbackItem != null
        && !currentFeedbackItem.isGloballyUninterruptible()
        && !currentFeedbackItem.canIgnoreInterrupts()) {
      notifyItemInterrupted(currentFeedbackItem);
      currentFeedbackInterrupted = true;
    }

    if ((currentFeedbackItem == null) || currentFeedbackInterrupted) {
      currentFragmentIterator = null;
      if (!feedbackQueue.isEmpty()) {
        speakNextItem();
      } else if (currentFeedbackItem != null) {
        final String utteranceId = currentFeedbackItem.getUtteranceId();
        onFragmentCompleted(utteranceId, false /* success */, true /* advance */, notifyObserver);
        currentFeedbackItem = null;
        return true;
      }
    } else {
      LogUtils.v(
          TAG, "Queued speech item, waiting for \"%s\"", currentFeedbackItem.getUtteranceId());
    }
    return false;
  }

  private void clearUtteranceRangeStartCallbacks() {
    mUtteranceRangeStartCallbacks.clear();
  }

  /**
   * Clears (and optionally posts) all pending completion actions.
   *
   * @param execute {@code true} to post actions to the handler.
   */
  private void clearUtteranceCompletionActions(boolean execute) {
    if (!execute) {
      mUtteranceCompleteActions.clear();
      return;
    }

    UtteranceCompleteAction action;
    while ((action = mUtteranceCompleteActions.poll()) != null) {
      UtteranceCompleteRunnable runnable = action.runnable;
      if (runnable != null) {
        runUtteranceCompleteRunnable(runnable, STATUS_INTERRUPTED);
      }
    }

    // Don't call handleSpeechCompleted(int status), it will be called by the TTS when
    // it stops the current current utterance.
  }

  /** Save the current feedback and the contents of the feedback queue. */
  private void saveCurrentFeedbackInfo() {
    // Engines that report no word positions get an estimate, so the saved speech resumes near where
    // it stopped.
    if (failoverTts != null) {
      failoverTts.reportEstimatedProgress();
    }
    feedbackSavedTime = SystemClock.uptimeMillis();
    cachedFeedbackQueue = new ArrayList<>(feedbackQueue);
    cachedFeedbackItem = currentFeedbackItem;
    cachedFragmentIterator =
        currentFragmentIterator != null ? currentFragmentIterator.deepCopy() : null;
  }

  /** Load the saved feedback and the contents of the feedback queue. */
  private void loadSavedFeedbackInfo() {
    if (savedFeedbackQueue == null || savedFragmentIterator == null) {
      return;
    }
    feedbackQueue = savedFeedbackQueue;
    savedFeedbackQueue = null;
    currentFeedbackItem = savedFeedbackItem;
    currentFragmentIterator = savedFragmentIterator;
    savedFragmentIterator = null;
  }

  /** Reset the saved feedback and the contents of the feedback queue. */
  private void resetSavedFeedbackInfo() {
    requestPause = false;
    savedFragmentIterator = null;
    savedFeedbackItem = null;
    cachedFragmentIterator = null;
    cachedFeedbackItem = null;
    if (savedFeedbackQueue != null) {
      savedFeedbackQueue.clear();
    }
    if (cachedFeedbackQueue != null) {
      cachedFeedbackQueue.clear();
    }
  }

  private void onFragmentStarted(String utteranceId) {
    final int utteranceIndex = SpeechControllerImpl.parseUtteranceId(utteranceId);
    onUtteranceStarted(utteranceIndex);
  }

  private void onFragmentRangeStarted(String utteranceId, int start, int end) {
    int offset = 0;
    if (currentFragmentIterator != null) {
      currentFragmentIterator.onFragmentRangeStarted(utteranceId, start, end);
      offset = currentFragmentIterator.getFeedbackItemOffset();
    }
    final int utteranceIndex = SpeechControllerImpl.parseUtteranceId(utteranceId);
    onUtteranceRangeStarted(utteranceIndex, start + offset, end + offset);
  }

  /**
   * Handles completion of a {@link FeedbackFragment}.
   *
   * <p>
   *
   * @param utteranceId The ID of the {@link FeedbackItem} the fragment belongs to.
   * @param success Whether the fragment was spoken successfully.
   * @param advance Whether to advance to the next queue item.
   * @param notifyObserver Whether to notify the Observer about the completion of the {@link
   *     FeedbackFragment}. This parameter is ignored if the corresponding {@link FeedbackFragment}
   *     completed successfully, or it was interrupted by another {@link FeedbackFragment}.
   */
  private void onFragmentCompleted(
      String utteranceId, boolean success, boolean advance, boolean notifyObserver) {
    if (currentFragmentIterator != null) {
      currentFragmentIterator.onFragmentCompleted(utteranceId, success);
    }

    final int utteranceIndex = SpeechControllerImpl.parseUtteranceId(utteranceId);
    final boolean interrupted =
        (currentFeedbackItem != null) && !currentFeedbackItem.getUtteranceId().equals(utteranceId);

    final int status;
    if (interrupted) {
      status = STATUS_INTERRUPTED;
    } else if (requestPause
        && savedFeedbackItem != null
        && utteranceId.equals(savedFeedbackItem.getUtteranceId())) {
      status = STATUS_PAUSE;
    } else if (success) {
      status = STATUS_SPOKEN;
    } else if (!notifyObserver) {
      status = STATUS_ERROR_DONT_NOTIFY_OBSERVER;
    } else {
      status = STATUS_ERROR;
    }

    // Process the next fragment for this FeedbackItem if applicable.
    if ((status != STATUS_SPOKEN) || !processNextFragmentInternal()) {
      // If speaking resulted in an error, was ultimately interrupted, or
      // there are no additional fragments to speak as part of the current
      // FeedbackItem, finish processing of this utterance.
      try {
        onUtteranceCompleted(utteranceIndex, status, interrupted, advance);
      } catch (IndexOutOfBoundsException e) {
        if (!catchIndexOutOfBounds) {
          throw new IndexOutOfBoundsException(
              String.format(
                  "shouldHandleTtsCallBackInHandlerThread=%s , original message=%s",
                  shouldHandleTtsCallBackInHandlerThread, e.getMessage()));
        }
      }
    }
  }

  /**
   * Handles the start of an {@link Utterance}/{@link FeedbackItem}.
   *
   * @param utteranceIndex The ID of the utterance that starts.
   */
  private void onUtteranceStarted(int utteranceIndex) {
    UtteranceStartAction action;
    while (((action = mUtteranceStartActions.peek()) != null)
        && (action.utteranceIndex <= utteranceIndex)) {
      mUtteranceStartActions.remove(action);
      final UtteranceStartRunnable runnable = action.runnable;
      if (runnable != null) {
        if (shouldHandleTtsCallBackInHandlerThread) {
          mHandler.post(
              new Runnable() {
                @Override
                public void run() {
                  runnable.run();
                }
              });
        } else {
          runnable.run();
        }
      }
    }
  }

  private void onUtteranceRangeStarted(int utteranceIndex, final int start, final int end) {
    final UtteranceRangeStartCallback callback = mUtteranceRangeStartCallbacks.get(utteranceIndex);
    if (callback != null) {
      if (shouldHandleTtsCallBackInHandlerThread) {
        mHandler.post(
            new Runnable() {
              @Override
              public void run() {
                callback.onUtteranceRangeStarted(start, end);
              }
            });
      } else {
        callback.onUtteranceRangeStarted(start, end);
      }
    }
  }

  /**
   * Handles the completion of an {@link Utterance}/{@link FeedbackItem}.
   *
   * @param utteranceIndex The ID of the utterance that has completed.
   * @param status One of {@link SpeechControllerImpl#STATUS_ERROR}, {@link
   *     SpeechControllerImpl#STATUS_INTERRUPTED}, or {@link SpeechControllerImpl#STATUS_SPOKEN}
   * @param interrupted {@code true} if the utterance was interrupted, {@code false} otherwise
   * @param advance Whether to advance to the next queue item.
   */
  private void onUtteranceCompleted(
      int utteranceIndex, int status, boolean interrupted, boolean advance) {
    UtteranceCompleteAction action;
    while (((action = mUtteranceCompleteActions.peek()) != null)
        && (action.utteranceIndex <= utteranceIndex)) {
      mUtteranceCompleteActions.remove(action);
      UtteranceCompleteRunnable runnable = action.runnable;
      if (runnable != null) {
        runUtteranceCompleteRunnable(runnable, status);
      }
    }
    UtteranceStartAction startAction;
    while (((startAction = mUtteranceStartActions.peek()) != null)
        && (startAction.utteranceIndex <= utteranceIndex)) {
      mUtteranceStartActions.remove(startAction);
    }

    mUtteranceRangeStartCallbacks.remove(utteranceIndex);

    if (speechListener != null) {
      speechListener.onUtteranceCompleted(utteranceIndex, status);
    }

    if (interrupted) {
      // We finished an utterance, but we weren't expecting to see a
      // completion. This means we interrupted a previous utterance and
      // can safely ignore this callback.
      LogUtils.v(
          TAG,
          "Interrupted %d with %s",
          utteranceIndex,
          (currentFeedbackItem == null) ? null : currentFeedbackItem.getUtteranceId());
      return;
    }

    if (advance && !speakNextItem()) {
      handleSpeechCompleted(status);
    }
  }

  private void onTtsInitialized(boolean wasSwitchingEngines) {
    mDelegate.onTtsReady();
    // The previous engine may not have shut down correctly, so make sure to
    // clear the "current" speech item.
    mHandler.removeCallbacks(speakAfterVoiceProfileEngineWait);
    if (currentFeedbackItem != null) {
      onFragmentCompleted(
          currentFeedbackItem.getUtteranceId(),
          false /* success */,
          false /* advance */,
          true /* notifyObserver */);
      currentFeedbackItem = null;
    }

    if (wasSwitchingEngines
        && ttsChangeAnnouncementEnabled
        && !mSkipNextTTSChangeAnnouncement
        && !failoverTts.isEngineForVoiceProfile()) {
      speakCurrentEngine();
    } else if (!feedbackQueue.isEmpty()) {
      speakNextItem();
    }
    mSkipNextTTSChangeAnnouncement = false;
  }

  private void runUtteranceCompleteRunnable(
      @NonNull UtteranceCompleteRunnable runnable, int status) {
    CompletionRunner runner = new CompletionRunner(runnable, status);
    if (shouldHandleTtsCallBackInHandlerThread) {
      mHandler.post(runner);
    } else {
      runner.run();
    }
  }

  /**
   * Removes and speaks the next {@link FeedbackItem} in the queue, interrupting the current
   * utterance if necessary.
   *
   * @return {@code false} if there are no more queued speech items.
   */
  private int nextSpeakableIndex() {
    if (blockingExternalSpeech.isEmpty()) {
      return feedbackQueue.isEmpty() ? -1 : 0;
    }
    for (int i = 0; i < feedbackQueue.size(); i++) {
      if (feedbackQueue.get(i).getUtteranceGroup() != UTTERANCE_GROUP_NOTIFICATIONS) {
        return i;
      }
    }
    return -1;
  }

  private boolean speakNextItem() {
    int nextIndex = nextSpeakableIndex();
    if (nextIndex < 0) {
      currentFeedbackItem = null;
      return false;
    }
    if (!feedbackQueue.isEmpty() && failoverTts.isStartingVoiceProfileEngine()) {
      currentFeedbackItem = null;
      mHandler.removeCallbacks(speakAfterVoiceProfileEngineWait);
      mHandler.postDelayed(
          speakAfterVoiceProfileEngineWait, failoverTts.voiceProfileEngineWaitLeft() + 1);
      return false;
    }
    final FeedbackItem previousItem = currentFeedbackItem;
    final FeedbackItem nextItem;
    // The queue can be cleared from another thread between the index lookup and the removal.
    final List<FeedbackItem> queue = feedbackQueue;
    synchronized (queue) {
      nextItem = nextIndex < queue.size() ? queue.remove(nextIndex) : null;
    }

    currentFeedbackItem = nextItem;

    if (nextItem == null) {
      LogUtils.v(TAG, "No next item, stopping speech queue");
      return false;
    }

    if (previousItem == null && !shouldSilenceSpeech(nextItem)) {
      handleSpeechStarting();
    }
    speakNextItemInternal(nextItem);
    return true;
  }

  // Version of dump that allows passing in languages. Needed for tts configured sub applications.
  public void dump(Logger dumpLogger, Set<Locale> languages) {
    dumpLogger.log("Speech Controller");
    dumpLanguages(dumpLogger, languages);
    dumpLogger.log(toString());
    dumpLogger.log("");
  }

  // Dump supported languages from TTS voices.
  private void dumpLanguages(Logger dumpLogger, Set<Locale> languages) {
    dumpLogger.log(" supported languages=%s\n", languages);
    getFailoverTts().dump(dumpLogger);
  }

  @Override
  public String toString() {
    return "SpeechControllerImpl{"
        + "formattingOptions:"
        + formattingOptions
        + ", formattingFeedbackMode:"
        + formattingFeedbackMode
        + ", cachedInlineFormattingHistory:"
        + cachedInlineFormattingHistory
        + "}";
  }

  @Override
  public void primeTtsEngine() {
    getFailoverTts().primeTtsEngine();
  }

  /**
   * Attempts to parse a float value from a {@link HashMap} of strings.
   *
   * @param params The map to obtain the value from.
   * @param key The key that the value is assigned to.
   * @param defaultValue The default value.
   * @return The parsed float value, or the default value on failure.
   */
  private static float parseFloatParam(
      HashMap<String, String> params, String key, float defaultValue) {
    final String value = params.get(key);

    if (value == null) {
      return defaultValue;
    }

    try {
      return Float.parseFloat(value);
    } catch (NumberFormatException e) {
      LogUtils.e(TAG, "value '%s' is not a string", value);
    }

    return defaultValue;
  }

  /**
   * The TTS callbacks should be invoked via the thread of this handler by default, otherwise it
   * will be via the binder thread.
   */
  private final Handler mHandler = new Handler();

  private final Runnable speakAfterVoiceProfileEngineWait = this::speakAfterVoiceProfileEngineWait;

  private void speakAfterVoiceProfileEngineWait() {
    if (currentFeedbackItem == null && failoverTts.isReady()) {
      speakNextItem();
    }
  }

  private final AudioManager.OnAudioFocusChangeListener mAudioFocusListener =
      new AudioManager.OnAudioFocusChangeListener() {
        @Override
        public void onAudioFocusChange(int focusChange) {
          LogUtils.d(TAG, "Saw audio focus change: %d", focusChange);
        }
      };

  private final @Nullable AudioFocusRequest mAudioFocusRequest =
      BuildVersionUtils.isAtLeastO()
          ? new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
              .setOnAudioFocusChangeListener(mAudioFocusListener, mHandler)
              .setAudioAttributes(
                  new AudioAttributes.Builder()
                      .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                      .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                      .build())
              .build()
          : null;

  /** An action that should be performed before a particular utterance index starts. */
  private static class UtteranceStartAction implements Comparable<UtteranceStartAction> {
    public UtteranceStartAction(int utteranceIndex, UtteranceStartRunnable runnable) {
      this.utteranceIndex = utteranceIndex;
      this.runnable = runnable;
    }

    /** The maximum utterance index that can be spoken before this action should be performed. */
    public int utteranceIndex;

    /** The action to execute. */
    public UtteranceStartRunnable runnable;

    @Override
    public int compareTo(@NonNull UtteranceStartAction another) {
      return (utteranceIndex - another.utteranceIndex);
    }
  }

  /** An action that should be performed after a particular utterance index completes. */
  private static class UtteranceCompleteAction implements Comparable<UtteranceCompleteAction> {
    public UtteranceCompleteAction(
        int utteranceIndex,
        @UtteranceGroup int utteranceGroup,
        UtteranceCompleteRunnable runnable) {
      this.utteranceIndex = utteranceIndex;
      this.runnable = runnable;
      this.utteranceGroup = utteranceGroup;
    }

    /** The minimum utterance index that must complete before this action should be performed. */
    public int utteranceIndex;

    /** The action to execute. */
    public UtteranceCompleteRunnable runnable;

    /** The group of the utterance. */
    @UtteranceGroup public int utteranceGroup = UTTERANCE_GROUP_DEFAULT;

    @Override
    public int compareTo(@NonNull UtteranceCompleteAction another) {
      return (utteranceIndex - another.utteranceIndex);
    }
  }

  private interface FeedbackItemPredicate {
    public boolean accept(FeedbackItem item);
  }

  private static class FeedbackItemDisjunctionPredicateSet implements FeedbackItemPredicate {
    private FeedbackItemPredicate mPredicate1;
    private FeedbackItemPredicate mPredicate2;

    public FeedbackItemDisjunctionPredicateSet(
        FeedbackItemPredicate predicate1, FeedbackItemPredicate predicate2) {
      mPredicate1 = predicate1;
      mPredicate2 = predicate2;
    }

    @Override
    public boolean accept(FeedbackItem item) {
      return mPredicate1.accept(item) || mPredicate2.accept(item);
    }
  }

  private static class FeedbackItemConjunctionPredicateSet implements FeedbackItemPredicate {
    private FeedbackItemPredicate mPredicate1;
    private FeedbackItemPredicate mPredicate2;

    public FeedbackItemConjunctionPredicateSet(
        FeedbackItemPredicate predicate1, FeedbackItemPredicate predicate2) {
      mPredicate1 = predicate1;
      mPredicate2 = predicate2;
    }

    @Override
    public boolean accept(FeedbackItem item) {
      return mPredicate1.accept(item) && mPredicate2.accept(item);
    }
  }

  private static class NotificationBeforeUserInputPredicate implements FeedbackItemPredicate {
    @Override
    public boolean accept(FeedbackItem item) {
      if (item == null || item.getUtteranceGroup() != UTTERANCE_GROUP_NOTIFICATIONS) {
        return false;
      }

      long age = System.currentTimeMillis() - item.getCreationTime();
      return RecentUserInput.isRecentAfter(SystemClock.uptimeMillis() - age);
    }
  }

  private static class FeedbackItemInterruptiblePredicate implements FeedbackItemPredicate {
    @Override
    public boolean accept(FeedbackItem item) {
      if (item == null) {
        return false;
      }

      return item.isInterruptibleByNewSpeech();
    }
  }

  private static class FeedbackItemEqualSamplePredicate implements FeedbackItemPredicate {

    private final @Nullable FeedbackItem mSample;
    private final boolean mEqual;

    public FeedbackItemEqualSamplePredicate(@Nullable FeedbackItem sample, boolean equal) {
      mSample = sample;
      mEqual = equal;
    }

    @Override
    public boolean accept(FeedbackItem item) {
      if (mEqual) {
        return mSample == item;
      }

      return mSample != item;
    }
  }

  private static class FeedbackItemUtteranceGroupPredicate implements FeedbackItemPredicate {

    private int mUtteranceGroup;

    public FeedbackItemUtteranceGroupPredicate(int utteranceGroup) {
      mUtteranceGroup = utteranceGroup;
    }

    @Override
    public boolean accept(FeedbackItem item) {
      if (item == null) {
        return false;
      }

      return item.getUtteranceGroup() == mUtteranceGroup;
    }
  }

  private static class FeedbackItemFilter {

    private FeedbackItemPredicate mPredicate;

    public void addFeedbackItemPredicate(FeedbackItemPredicate predicate) {
      if (predicate == null) {
        return;
      }

      if (mPredicate == null) {
        mPredicate = predicate;
      } else {
        mPredicate = new FeedbackItemDisjunctionPredicateSet(mPredicate, predicate);
      }
    }

    public boolean accept(FeedbackItem item) {
      return mPredicate != null && mPredicate.accept(item);
    }
  }

  /** Updates the history of inline feedback. */
  private void updateInlineFormattingHistory(CharSequence text, int flags) {
    if (formattingFeedbackMode == TextFormattingUtils.FEEDBACK_MODE_NONE) {
      cachedInlineFormattingHistory = null;
      return;
    }
    if ((flags & FeedbackItem.FLAG_INLINE_FORMATTING) != 0) {
      cachedInlineFormattingHistory = new InlineFormattingHistory(text);
    }
  }

  /** Clears the history of inline feedback. */
  public void clearInlineFormattingHistory() {
    cachedInlineFormattingHistory = null;
  }

  /**
   * The history of inline feedback.
   *
   * <p>The history is used to cache the last source text in previous speech.
   */
  public static class InlineFormattingHistory {
    protected CharSequence lastSourceText;

    public InlineFormattingHistory(CharSequence sourceText) {
      if (TextUtils.isEmpty(sourceText)) {
        lastSourceText = null;
        return;
      }
      SpannableString spannable = new SpannableString(sourceText);
      SourceTextSpan[] spans = spannable.getSpans(0, sourceText.length(), SourceTextSpan.class);
      if (spans.length == 0) {
        lastSourceText = null;
        return;
      }
      lastSourceText =
          sourceText.subSequence(
              spannable.getSpanStart(spans[spans.length - 1]),
              spannable.getSpanEnd(spans[spans.length - 1]));
    }

    /** Returns the last source text. */
    public CharSequence getLastSourceText() {
      return lastSourceText;
    }

    @Override
    public String toString() {
      return "InlineFormattingHistory{LastSourceText:" + lastSourceText + "}";
    }
  }
}
