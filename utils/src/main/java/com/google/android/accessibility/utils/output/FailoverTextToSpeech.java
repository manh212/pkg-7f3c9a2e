/*
 * Copyright (C) 2015 The Android Open Source Project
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

import static android.speech.tts.TextToSpeech.LANG_AVAILABLE;
import static android.speech.tts.TextToSpeech.LANG_COUNTRY_AVAILABLE;
import static android.speech.tts.TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE;
import static android.speech.tts.TextToSpeech.QUEUE_ADD;
import static androidx.core.content.ContextCompat.RECEIVER_EXPORTED;
import static androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED;
import static com.google.android.accessibility.utils.output.SpeechCacheManager.CACHE_UTTERANCE_ID_PREFIX;
import static java.util.Locale.forLanguageTag;

import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Message;
import android.os.PowerManager;
import android.os.PowerManager.WakeLock;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings.Secure;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeech.Engine;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import androidx.core.os.UserManagerCompat;
import android.telephony.TelephonyManager;
import android.text.Spannable;
import android.text.TextUtils;
import android.text.style.LocaleSpan;
import android.text.style.TtsSpan;
import android.util.Log;
import android.util.Pair;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import androidx.core.content.ContextCompat;
import com.google.android.accessibility.utils.BuildVersionUtils;
import com.google.android.accessibility.utils.Logger;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.BatteryUsageTracker;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance.ChangeLocaleAction;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Performance.PreparedSpeechWork;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.SpannableUtils.IdentifierSpan;
import com.google.android.accessibility.utils.WeakReferenceHandler;
import com.google.android.accessibility.utils.broadcast.SameThreadBroadcastReceiver;
import com.google.android.accessibility.utils.compat.provider.SettingsCompatUtils.SecureCompatUtils;
import com.google.android.accessibility.utils.compat.speech.tts.TextToSpeechCompatUtils;
import com.google.android.accessibility.utils.monitor.PassiveMicrophoneCapture;
import com.google.android.accessibility.utils.output.SpeechCacheManager.LoadSpeechResultNotifier;
import com.google.android.accessibility.utils.output.SpeechCachePlayer.PlaybackStateListener;
import com.google.android.accessibility.utils.output.SpeechCachePlayer.SpeechInfo;
import com.google.android.accessibility.utils.output.VoiceProfiles.VoiceProfile;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.auto.value.AutoValue;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.FutureTask;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Wrapper for {@link TextToSpeech} that handles fail-over when a specific engine does not work.
 *
 * <p>Does <strong>NOT</strong> implement queuing! Every call to {@link #speak} flushes the global
 * speech queue.
 *
 * <p>This wrapper handles the following:
 *
 * <ul>
 *   <li>Fail-over from a failing TTS to a working one
 *   <li>Splitting utterances into &lt;4k character chunks
 *   <li>Switching to the system TTS when media is unmounted
 *   <li>Utterance-specific pitch and rate changes
 *   <li>Pitch and rate changes relative to the user preference
 * </ul>
 */
@SuppressWarnings("deprecation")
public class FailoverTextToSpeech {
  public interface PcmObserver {
    void render(int sampleRate, byte[] pcm);
  }

  public static final java.util.concurrent.atomic.AtomicReference<PcmObserver> assistantPcm =
      new java.util.concurrent.atomic.AtomicReference<>();
  private volatile int assistantSampleRate;

  private static final String TAG = "FailoverTextToSpeech";

  /** The package name for the Google TTS engine. */
  private static final String PACKAGE_GOOGLE_TTS = "com.google.android.tts";

  /** Package name for community-repackaged legacy Google TTS (e.g. Legacy 17). */
  private static final String PACKAGE_GOOGLE_TTS_LEGACY = "org.google.android.tts";

  static boolean isGoogleTtsEngine(@Nullable String engine) {
    return PACKAGE_GOOGLE_TTS.equals(engine) || PACKAGE_GOOGLE_TTS_LEGACY.equals(engine);
  }

  /** Number of times a TTS engine can fail before switching. */
  private static final int MAX_TTS_FAILURES = 3;

  /** Maximum number of TTS error messages to print to the log. */
  private static final int MAX_LOG_MESSAGES = 10;

  public static final String AGGRESSIVE_CHUNK = "AggressiveChunk";

  public static final int VALUE_ON = 1;

  // Some apps have their own rate setting and send the absolute rate
  // Others have rate increase/decrease controls and just send the multiplier
  public static final String RATE_PARAMETER_TYPE = "RateParameterType";
  public static final int MULTIPLIER = 0; // This is the default
  public static final int ABSOLUTE = 1;

  /**
   * Ensure the consecutive manipulation is thread safe. For example, to synthesize file with give
   * locale, we need to invoke {@link TextToSpeech#setLanguage(Locale)} and {@link
   * TextToSpeech#synthesizeToFile(CharSequence, Bundle, File, String)}.
   */
  private final Object ttsLock = new Object();

  /** Removes the speech from the speech cache with the given {@link SpeechInfo}. */
  void removeSpeech(SpeechInfo speechInfo) {
    if (speechCacheManager != null) {
      speechCacheManager.removeSpeech(speechInfo);
    }
  }

  /** Clears the entire in-memory speech cache. */
  void cleanCache() {
    if (speechCacheManager != null) {
      speechCacheManager.cleanCache();
    }
  }

  /**
   * Sets the voice for the TTS engine.
   *
   * @param voice The voice to set.
   */
  public void setVoice(Voice voice) {
    cachedTtsVoiceName = null;
    cachedTtsVoiceEngine = null;
    if (navigationPcmCache != null) navigationPcmCache.invalidate();
    if (tts != null) {
      synchronized (ttsLock) {
        tts.setVoice(voice);
      }
    }
  }

  public @Nullable String cycleVoice(boolean next) {
    if (!isReady() || !Objects.equals(ttsEngine, getTargetEngine())) return null;
    if (InternalAiTts.isAiEngine(ttsEngine)) {
      SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
      VoiceProfile profile = VoiceProfiles.readActive(prefs);
      String configured = profile == null
          ? prefs.getString(VoiceSwitching.selectedKey(ttsEngine), "") : profile.voice();
      List<Voice> aiVoices = InternalAiTts.getVoices(context);
      Voice chosen = VoiceSwitching.adjacent(
          VoiceSwitching.candidates(aiVoices, null, VoiceSwitching.readOrder(prefs, ttsEngine)),
          configured, next);
      if (chosen == null) return null;
      if (profile == null) {
        prefs.edit().putString(VoiceSwitching.selectedKey(ttsEngine), chosen.getName()).apply();
      } else {
        prefs.edit().putString(VoiceProfiles.key(profile.id(), VoiceProfiles.VOICE), chosen.getName())
            .putString(VoiceProfiles.key(profile.id(), VoiceProfiles.LANGUAGE),
                chosen.getLocale().toLanguageTag()).apply();
      }
      LanguageSwitch.setVoiceLanguage(chosen.getLocale());
      return chosen.getName();
    }
    if (tts == null) return null;
    synchronized (ttsLock) {
      try {
        SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
        Voice current = tts.getVoice();
        VoiceProfile profile = VoiceProfiles.readActive(prefs);
        String configured = profile == null
            ? prefs.getString(VoiceSwitching.selectedKey(ttsEngine), "") : profile.voice();
        Voice logical = findVoice(configured);
        if (logical == null) logical = current;
        Voice chosen = VoiceSwitching.adjacent(
            VoiceSwitching.candidates(tts.getVoices(),
                logical == null ? null : logical.getLocale(),
                VoiceSwitching.readOrder(prefs, ttsEngine)),
            logical == null ? null : logical.getName(), next);
        if (chosen == null) return null;
        if (tts.setVoice(chosen) != TextToSpeech.SUCCESS) {
          if (current != null) tts.setVoice(current);
          return null;
        }
        Voice actual = tts.getVoice();
        if (actual == null || !chosen.getName().equals(actual.getName())) {
          if (current != null) tts.setVoice(current);
          return null;
        }
        cachedTtsVoiceName = null;
    cachedTtsVoiceEngine = null;
    if (navigationPcmCache != null) navigationPcmCache.invalidate();
        if (speechCacheManager != null) speechCacheManager.stopSpeaking();
        cachedTtsLocale = chosen.getLocale();
        localeInUse = chosen.getLocale();
        mLastUtteranceLocale = null;
        missingVoice = null;
        if (profile == null) {
          prefs.edit().putString(VoiceSwitching.selectedKey(ttsEngine), chosen.getName()).apply();
        } else {
          prefs.edit().putString(VoiceProfiles.key(profile.id(), VoiceProfiles.VOICE), chosen.getName())
              .putString(VoiceProfiles.key(profile.id(), VoiceProfiles.LANGUAGE),
                  chosen.getLocale().toLanguageTag()).apply();
        }
        LanguageSwitch.setVoiceLanguage(chosen.getLocale());
        return chosen.getName();
      } catch (RuntimeException e) {
        LogUtils.e(TAG, "Failed to switch voice: %s", e.toString());
        return null;
      }
    }
  }

  private boolean hasSelectedEngineVoice() {
    return ttsEngine != null && !SharedPreferencesUtils.getSharedPreferences(context)
        .getString(VoiceSwitching.selectedKey(ttsEngine), "").isEmpty();
  }

  private @Nullable Locale restoreSelectedEngineVoice(@Nullable Locale requested) {
    if (tts == null || ttsEngine == null) return null;
    String name = SharedPreferencesUtils.getSharedPreferences(context)
        .getString(VoiceSwitching.selectedKey(ttsEngine), "");
    if (name.isEmpty()) return null;
    try {
      Voice chosen = findVoice(name);
      if (chosen == null || (requested != null && !requested.equals(chosen.getLocale()))) return null;
      if (tts.setVoice(chosen) != TextToSpeech.SUCCESS) return null;
      cachedTtsLocale = chosen.getLocale();
      mLastUtteranceLocale = null;
      LanguageSwitch.setVoiceLanguage(chosen.getLocale());
      return chosen.getLocale();
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "Failed to restore selected voice: %s", e.toString());
      return null;
    }
  }

  public long getCacheSizeMb() {
    if (speechCacheManager != null) {
      return speechCacheManager.getCacheSizeMb();
    }
    return -1;
  }

  /** Class defining constants used for describing speech parameters. */
  public static final class SpeechParam {
    /** Float parameter for controlling speech volume. Range is {0 ... 2}. */
    public static final String VOLUME = Engine.KEY_PARAM_VOLUME;

    /** Float parameter for controlling speech rate. Range is {0 ... 2}. */
    public static final String RATE = "rate";

    /** Float parameter for controlling speech pitch. Range is {0 ... 2}. */
    public static final String PITCH = "pitch";

    public static final String FALLBACK_LOCALE =
        "com.google.android.tts:EnableEnUsVoiceSelectionFallback";

    private SpeechParam() {}
  }

  /**
   * Constant to flush speech globally. The constant corresponds to the non-public API {@link
   * TextToSpeech#QUEUE_DESTROY}. To avoid a bug, we always need to use {@link
   * TextToSpeech#QUEUE_FLUSH} before using {@link #SPEECH_FLUSH_ALL} -- on Android version M only.
   */
  static final int SPEECH_FLUSH_ALL = 2;

  public static volatile boolean splitAtFirstSeparatorEnabled = false;

  /**
   * What fraction of the volume seekbar corresponds to a doubling of audio volume.
   *
   * <p>During a phone call, TalkBack speech is redirected from STREAM_MUSIC to STREAM_VOICE_CALL,
   * causing an unexpected change in TalkBack speech volume. During a phone call, we reduce the
   * TalkBack speech volume based on the volume difference between STREAM_MUSIC and
   * STREAM_VOICE_CALL. VOLUME_FRAC_PER_DOUBLING controls the amount of volume reduction per
   * difference of STREAM_MUSIC vs STREAM_VOICE_CALL.
   *
   * <p>On nexus 6, volume doubles every 11% volume seekbar step. On samsung s5, volume doubles
   * every 27% volume step. Setting adjustment too aggressively (too low) causes effective volume to
   * go down when call volume is higher -- the call volume seekbar would work in reverse for
   * TalkBack speech. Setting this adjustment too conservatively (too high) causes the original
   * volume jump to continue, though in lesser degree.
   */
  private static final float VOLUME_FRAC_PER_DOUBLING = 0.25f;

  /**
   * {@link BroadcastReceiver} for determining changes in the media state used for switching the TTS
   * engine.
   */
  private final MediaMountStateMonitor mediaStateMonitor = new MediaMountStateMonitor(action -> this.mHandler.onMediaStateChanged(action));

  /** A list of installed TTS engines. */
  private final LinkedList<String> installedTtsEngines = new LinkedList<>();

  private final Context context;
  private final ContentResolver resolver;

  /** The TTS engine. */
  private TextToSpeech tts;
  private @Nullable NavigationPcmCache navigationPcmCache;
  private final Set<String> preparedAudioUtterances = ConcurrentHashMap.newKeySet();

  /** The engine loaded into the current TTS. */
  private String ttsEngine;
  private volatile @Nullable String cachedTtsVoiceName;
  private volatile @Nullable String cachedTtsVoiceEngine;

  public static final String PREF_TTS_ENGINE_KEY = "pref_tts_engine";

  /**
   * The speech rate, pitch, and preferred language. These live in TalkBack's resources
   * ({@code R.string.pref_speech_rate_key}, {@code R.string.pref_speech_pitch_key},
   * {@code R.string.pref_speech_rate_seekbar_key_int},
   * {@code R.string.pref_speech_pitch_seekbar_key_int}, and
   * {@code R.string.pref_talkback_prefer_locale_key}), which this module cannot see, so the
   * values are repeated here, like {@link #PREF_TTS_ENGINE_KEY}. They matter here because
   * changing any of them can change the prepared navigation speech: the rate and pitch are
   * part of its cache key, and the preferred language can change its locale.
   */
  public static final String PREF_SPEECH_RATE_KEY = "pref_rate_volume";
  public static final String PREF_SPEECH_PITCH_KEY = "pref_pitch_volume";
  public static final String PREF_SPEECH_RATE_SEEKBAR_KEY = "pref_speech_rate_seekbar_key_int";
  public static final String PREF_SPEECH_PITCH_SEEKBAR_KEY = "pref_speech_pitch_seekbar_key_int";
  public static final String PREF_TALKBACK_PREFER_LOCALE_KEY = "pref_talkback_prefer_locale";

  public static final String PREF_USE_ACCESSIBILITY_STREAM_KEY = "pref_use_accessibility_stream";

  /**
   * The volume speech and sounds use: one of the STREAM_ values below. Before it, the switch above
   * chose between the accessibility volume and the media volume, and it is read while this is
   * unset.
   */
  public static final String PREF_SPEECH_STREAM_KEY = "pref_speech_stream";

  public static final String STREAM_VALUE_ACCESSIBILITY = "accessibility";
  public static final String STREAM_VALUE_MEDIA = "media";
  public static final String STREAM_VALUE_RING = "ring";
  public static final String STREAM_VALUE_CALL = "call";

  /** The volumes speech can use, in the order the reading control goes through them. */
  public static final List<String> STREAM_VALUES =
      List.of(STREAM_VALUE_ACCESSIBILITY, STREAM_VALUE_MEDIA, STREAM_VALUE_RING, STREAM_VALUE_CALL);

  /**
   * Set while Meridian routes its audio to a chosen device, which only accessibility audio follows.
   * Not a user setting.
   */
  public static final String PREF_ROUTE_FORCED_KEY = "pref_audio_route_forced";
  private static final boolean USE_ACCESSIBILITY_STREAM_DEFAULT = true;
  public static final String PREF_SPEAK_IN_PHRASES_KEY = "pref_speak_in_phrases";

  /** Plays speech through {@link LowLatencyAudio}, which reaches the speaker sooner. */
  public static final String PREF_LOW_LATENCY_AUDIO_KEY = "pref_low_latency_audio";

  private volatile boolean lowLatencyAudio = false;
  private boolean speechAmplificationAllowed = true;

  /** Makes each new utterance interrupt the one speaking and clear those waiting. */
  public static final String PREF_ALWAYS_INTERRUPT_SPEECH_KEY = "pref_always_interrupt_speech";

  private volatile boolean alwaysInterruptSpeech = false;

  /** Why low-latency playback was last turned off for the current engine, or null. */
  private volatile @Nullable String lowLatencyOffReason;

  private volatile int @Nullable [] equalizerGains;

  private volatile SpeechCompressor.@Nullable Settings compressorSettings;

  /**
   * Returns whether low-latency audio is on when the user hasn't chosen. It's off on watches,
   * whose settings don't have the switch.
   */
  public static boolean lowLatencyAudioDefault(Context context) {
    return !context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
  }

  /** The package of the engine speaking now, or null before one is running. */
  public @Nullable String getCurrentTtsEnginePackage() {
    return ttsEngine;
  }

  /** Whether the low-latency audio setting is on. */
  public boolean isLowLatencyAudioOn() {
    return lowLatencyAudio;
  }

  /** Whether each new utterance interrupts the one speaking and clears those waiting. */
  public boolean isAlwaysInterruptSpeechOn() {
    return alwaysInterruptSpeech;
  }

  /** Whether the current engine speaks the usual way because low-latency playback failed on it. */
  public boolean isLowLatencyOffForCurrentEngine() {
    return isEngineLowLatencyBlocked(ttsEngine, SystemClock.uptimeMillis());
  }

  /** Why low-latency playback was turned off for the current engine, or null if it wasn't. */
  public @Nullable String getLowLatencyOffReason() {
    return isLowLatencyOffForCurrentEngine() ? lowLatencyOffReason : null;
  }

  /** Temporary cooldown deadlines (uptime ms) before retrying low-latency playback on an engine. */
  private final Map<String, Long> engineLowLatencyCooldownUntilMs = new ConcurrentHashMap<>();

  /** Consecutive low-latency disable strikes per engine; reset upon any successful playback. */
  private final Map<String, Integer> engineLowLatencyStrikes = new ConcurrentHashMap<>();

  static final long LOW_LATENCY_COOLDOWN_BASE_MS = 30_000L;
  static final long LOW_LATENCY_COOLDOWN_MAX_MS = 120_000L;
  private static final int MAX_COOLDOWN_STEP = 3;
  static final long ENGINE_PROBE_TIMEOUT_MS = 250L;

  boolean isEngineLowLatencyBlocked(@Nullable String engine, long nowMs) {
    if (engine == null) return false;
    @Nullable Long until = engineLowLatencyCooldownUntilMs.get(engine);
    if (until == null) return false;
    if (nowMs < until) return true;
    engineLowLatencyCooldownUntilMs.remove(engine, until);
    return false;
  }

  static long computeLowLatencyCooldownMs(int strikeCount) {
    if (strikeCount <= 0) return 0L;
    int shift = Math.min(strikeCount - 1, 3);
    return Math.min(LOW_LATENCY_COOLDOWN_BASE_MS << shift, LOW_LATENCY_COOLDOWN_MAX_MS);
  }

  static boolean hasSpeakableContent(@Nullable CharSequence text) {
    if (text == null || text.length() == 0) return false;
    for (int i = 0; i < text.length(); i++) {
      if (Character.isLetterOrDigit(text.charAt(i))) return true;
    }
    return false;
  }

  /**
   * Utterances sent to the engine to synthesize for {@link LowLatencyAudio}, by ID, until the
   * engine finishes with them. The engine's callbacks for these go to their streams, and the streams
   * report the utterance's progress as it plays.
   */
  private final Map<String, LowLatencyAudio.SpeechStream> lowLatencyStreams =
      new ConcurrentHashMap<>();

  private static final int MAX_LOW_LATENCY_STREAMS = 100;

  /**
   * The utterance whose low-latency speech is held, mid-word, since a touch interrupted it, or null.
   * If the pause gesture follows, it stays held until speech resumes, and carries on from exactly
   * where it stopped. Otherwise it is dropped after {@link #HELD_SPEECH_TIMEOUT_MS}.
   */
  private volatile @Nullable String heldUtteranceId;

  /**
   * The player holding {@link #heldUtteranceId}'s speech. Kept, rather than got again, because the
   * player for speech changes with the speech volume setting.
   */
  private volatile @Nullable LowLatencyAudio heldPlayer;

  /** When speech was held, so that the pause is not counted as speaking time. */
  private volatile long heldSinceMs;

  /** How long held speech waits for the pause gesture, as long as saved speech waits for it. */
  private static final long HELD_SPEECH_TIMEOUT_MS = 800;

  private final Runnable dropHeldSpeech = this::dropHeldSpeech;

  /** How many utterances {@link #flattenedTexts} keeps, as a flushed one may never end. */
  private static final int MAX_FLATTENED_TEXTS = 32;

  /**
   * Utterances whose text spans, such as punctuation names, were written into their text for
   * engines that ignore spans, by ID, so that word positions are reported in the text as given.
   */
  private final Map<String, TtsSpanText> flattenedTexts =
      Collections.synchronizedMap(
          new LinkedHashMap<String, TtsSpanText>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, TtsSpanText> eldest) {
              return size() > MAX_FLATTENED_TEXTS;
            }
          });

  private static final long CALL_END_WAIT_MS = 3_000;

  private static final long CALL_END_POLL_MS = 50;

  private static final long CALL_SEEN_MS = 10_000;

  private long phoneCallSeenAt;

  /**
   * Whether speech already waited out the call audio mode in place now, which stayed after the
   * call: some phones keep MODE_IN_CALL with no call. Speech doesn't wait for it again until the
   * mode changes or another call starts.
   */
  private boolean callModeOutlasted;

  /** Speech waiting for the audio mode to leave a phone call that ended, in order. */
  private final List<Runnable> afterCallSpeech = new ArrayList<>();

  private long afterCallWaitSince;

  private final Runnable speakAfterCall = this::speakAfterCall;

  /** The text of recent utterances, by ID, to match a resumed utterance with its held speech. */
  private final Map<String, CharSequence> utteranceTexts = recentMap();

  private static final class PendingAiFallback {
    final CharSequence text;
    final @Nullable Locale locale;
    final float pitch;
    final float rate;
    final Map<String, String> params;
    final int stream;
    final float volume;
    final boolean flush;
    final @Nullable String utteranceId;
    boolean retried;

    PendingAiFallback(
        CharSequence text,
        @Nullable Locale locale,
        float pitch,
        float rate,
        Map<String, String> params,
        int stream,
        float volume,
        boolean flush,
        @Nullable String utteranceId) {
      this.text = text;
      this.locale = locale;
      this.pitch = pitch;
      this.rate = rate;
      this.params = params;
      this.stream = stream;
      this.volume = volume;
      this.flush = flush;
      this.utteranceId = utteranceId;
    }
  }

  private final Map<String, PendingAiFallback> pendingAiUtterances =
      new java.util.concurrent.ConcurrentHashMap<>();
  private final java.util.Set<String> cancelledAiUtterances =
      java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
  private @Nullable TextToSpeech aiFallbackTts;
  private @Nullable String aiFallbackEngine;
  private boolean aiFallbackReady;
  private final List<Runnable> aiFallbackQueue = new ArrayList<>();

  /**
   * How far into its text a resumed utterance's held speech carried on, by utterance ID, for recent
   * utterances. Meridian resumes with the rest of the text, so word positions in the held speech
   * are reported from there.
   */
  private final Map<String, Integer> resumeOffsets = recentMap();

  /** A map that keeps only the last few entries put in it, since only recent speech can resume. */
  private static <V> Map<String, V> recentMap() {
    return Collections.synchronizedMap(
        new java.util.LinkedHashMap<String, V>(16, 0.75f, false) {
          @Override
          protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
            return size() > 8;
          }
        });
  }

  /** The audio mode last seen. */
  private volatile int lastAudioMode;
  private volatile boolean audioModeListenerRegistered;
  private @Nullable Object audioModeChangedListener;

  private @Nullable SpeechOutput lastLoggedSpeechOutput;

  private record SpeechOutput(
      int stream, int level, float requestedGain, float appliedGain, boolean pcm, String reason,
      boolean equalizer, boolean compressor) {}

  /** Utterances the engine has taken but not yet reported finishing, stopping or failing. */
  private final Set<String> unfinishedUtterances = ConcurrentHashMap.newKeySet();

  /** What each low-latency utterance said, to say it again the usual way if it gives no audio. */
  private record LowLatencyRequest(
      CharSequence text, Bundle bundle, long generation, NavigationPcmCache.@Nullable Playback saved) {}
  private final AtomicLong speechGeneration = new AtomicLong();
  private final Map<String, LowLatencyRequest> lowLatencyRequests =
      new ConcurrentHashMap<>();

  /**
   * Low-latency utterances being said again the usual way, by ID. The engine can still report on
   * the silent first try, which must not reach Meridian as the utterance's progress, or Meridian
   * would take it as done before it is heard. So the second try has its own ID, {@link
   * #RESPOKEN_ID_PREFIX} and the utterance's, and reports on the first try are dropped.
   */
  private final Set<String> respokenUtterances = ConcurrentHashMap.newKeySet();

  private static final String RESPOKEN_ID_PREFIX = "respoken:";
  public static final String PREF_SWITCH_LANGUAGES_KEY = "pref_switch_languages";
  public static final String PREF_SWITCH_DIALECTS_KEY = "pref_switch_dialects";
  private static final boolean SWITCH_LANGUAGES_DEFAULT = false;
  private static final boolean SWITCH_DIALECTS_DEFAULT = false;
  private @Nullable String preferredTtsEngine;

  private final OnSharedPreferenceChangeListener preferenceChangeListener =
      (sharedPrefs, key) -> {
        if (PREF_TTS_ENGINE_KEY.equals(key)) {
          preferredTtsEngine = readPreferredEngine(sharedPrefs);
          updateDefaultEngine();
          updateWarmEngines();
        } else if (PREF_USE_ACCESSIBILITY_STREAM_KEY.equals(key)
            || PREF_SPEECH_STREAM_KEY.equals(key)
            || PREF_ROUTE_FORCED_KEY.equals(key)) {
          applyAudioAttributes();
        } else if (PREF_LOW_LATENCY_AUDIO_KEY.equals(key)) {
          boolean wasOn = lowLatencyAudio;
          lowLatencyAudio =
              sharedPrefs.getBoolean(
                  key, lowLatencyAudioDefault(FailoverTextToSpeech.this.context));
          if (wasOn && !lowLatencyAudio) {
            turnOffLowLatencyAudio();
          } else if (!wasOn && lowLatencyAudio) {
            // Turned on again: engines that failed it before get another chance.
            engineLowLatencyCooldownUntilMs.clear();
            engineLowLatencyStrikes.clear();
          }
        } else if (PREF_ALWAYS_INTERRUPT_SPEECH_KEY.equals(key)) {
          alwaysInterruptSpeech = sharedPrefs.getBoolean(key, true);
        } else if (PREF_SWITCH_LANGUAGES_KEY.equals(key)
            || PREF_SWITCH_DIALECTS_KEY.equals(key)) {
          readLanguageSwitches(sharedPrefs);
        } else if (key != null && key.startsWith(VoiceSwitching.SELECTED_PREFIX)) {
          if (key.equals(VoiceSwitching.selectedKey(InternalAiTts.ENGINE_ID))
              && InternalAiTts.isAiEngine(ttsEngine)) {
            InternalAiTts.clearReaderCache();
            InternalAiTts.ensureTtsModelDownloading(FailoverTextToSpeech.this.context);
          }
          cachedTtsVoiceName = null;
    cachedTtsVoiceEngine = null;
    if (navigationPcmCache != null) navigationPcmCache.invalidate();
          synchronized (ttsLock) {
            localeInUse = ensureSupportedLocale();
          }
        } else if (InternalAiTts.PREF_AI_QUALITY.equals(key)) {
          InternalAiTts.clearReaderCache();
        } else if (SpeechEqualizer.isKey(key)) {
          equalizerGains = SpeechEqualizer.inUse(sharedPrefs);
        } else if (SpeechCompressor.isKey(key)) {
          compressorSettings = SpeechCompressor.inUse(sharedPrefs);
        } else if (VoiceProfiles.isProfileKey(key)) {
          clearBilingualEngines();
          readVoiceProfile(sharedPrefs);
          applyAudioAttributes();
          updateWarmEngines();
          equalizerGains = SpeechEqualizer.inUse(sharedPrefs);
          compressorSettings = SpeechCompressor.inUse(sharedPrefs);
        }
      };

  /** The number of time the current TTS has failed consecutively. */
  private int ttsFailures;

  /** The package name of the preferred TTS engine. */
  private String defaultTtsEngine;

  /** The package name of the system TTS engine. */
  private String systemTtsEngine;

  /** A temporary TTS used for switching engines. */
  private @Nullable TextToSpeech tempTts;

  /** The engine loading into the temporary TTS. */
  private @Nullable String tempTtsEngine;

  private int tempTtsGeneration;

  private boolean switchingForVoiceProfile;

  private boolean tempTtsForVoiceProfile;

  private boolean engineForVoiceProfile;

  private static final long MAX_VOICE_PROFILE_ENGINE_WAIT_MS = 3000;

  private long voiceProfileEngineWaitEnd;

  private final Map<String, TextToSpeech> warmEngines = new HashMap<>();
  private final Map<String, ProfileSpeechEngine> bilingualEngines = new HashMap<>();
  private int bilingualSpeechGeneration;
  private @Nullable Locale failoverLocale;

  private static final class ProfileSpeechEngine {
    final VoiceProfile profile;
    final List<Runnable> pending = new ArrayList<>();
    TextToSpeech engine;
    boolean ready;
    int stream = -1;

    ProfileSpeechEngine(VoiceProfile profile) {
      this.profile = profile;
    }
  }

  private @Nullable String previousEngine;

  private boolean screenOn = true;

  private final BroadcastReceiver screenReceiver =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
          screenOn = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
          updateWarmEngines();
        }
      };

  private final Set<String> warmEnginesReady = new HashSet<>();

  private final Map<String, Set<Voice>> warmEngineVoices = new HashMap<>();

  /** The rate adjustment specified in {@link Settings}. */
  private float defaultRate;

  /** The pitch adjustment specified in {@link Settings}. */
  private float defaultPitch;

  private final List<FailoverTtsListener> listeners = new ArrayList<>();

  /** Wake lock for keeping the device unlocked while reading */
  private WakeLock wakeLock;

  private final AudioManager audioManager;
  private final TelephonyManager telephonyManager;

  private boolean shouldHandleTtsCallbackInHandlerThread = true;

  /**
   * A buffer of N most recent utterance ids, used to ensure that a recent utterance's completion
   * handler does not unlock a WakeLock used by the currently speaking utterance.
   */
  private final Deque<String> recentUtteranceIds =
      new ConcurrentLinkedDeque<>(); // may contain nulls

  private final @Nullable SpeechCacheManager speechCacheManager;

  public FailoverTextToSpeech(Context context) {
    this(context, /* enableSpeechCache= */ false);
  }

  /**
   * Constructs a {@link FailoverTextToSpeech} instance.
   *
   * @param context the context to use
   * @param enableSpeechCache whether to enable local speech cache
   */
  public FailoverTextToSpeech(Context context, boolean enableSpeechCache) {
    this.context = context;
    ContextCompat.registerReceiver(
        context, mediaStateMonitor, mediaStateMonitor.getFilter(), RECEIVER_EXPORTED);
    if (enableSpeechCache) {
      HandlerThread handlerThread =
          new HandlerThread("SpeechCacheManager", Process.THREAD_PRIORITY_AUDIO);
      handlerThread.start();
      Looper looper = handlerThread.getLooper();
      speechCacheManager = new SpeechCacheManager(context, looper);
    } else {
      speechCacheManager = null;
    }

    final Uri defaultSynth = Secure.getUriFor(Secure.TTS_DEFAULT_SYNTH);
    final Uri defaultPitch = Secure.getUriFor(Secure.TTS_DEFAULT_PITCH);
    final Uri defaultRate = Secure.getUriFor(Secure.TTS_DEFAULT_RATE);

    resolver = context.getContentResolver();
    resolver.registerContentObserver(defaultSynth, false, mSynthObserver);
    resolver.registerContentObserver(defaultPitch, false, mPitchObserver);
    resolver.registerContentObserver(defaultRate, false, mRateObserver);

    registerGoogleTtsFixCallbacks();

    updateDefaultPitch();
    updateDefaultRate();

    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    preferredTtsEngine = readPreferredEngine(prefs);
    lowLatencyAudio = prefs.getBoolean(PREF_LOW_LATENCY_AUDIO_KEY, lowLatencyAudioDefault(context));
    alwaysInterruptSpeech = prefs.getBoolean(PREF_ALWAYS_INTERRUPT_SPEECH_KEY, true);
    readLanguageSwitches(prefs);
    VoiceProfiles.setActive(VoiceProfiles.readActive(prefs));
    equalizerGains = SpeechEqualizer.inUse(prefs);
    compressorSettings = SpeechCompressor.inUse(prefs);
    prefs.registerOnSharedPreferenceChangeListener(preferenceChangeListener);
    PowerManager power = context.getSystemService(PowerManager.class);
    screenOn = power == null || power.isInteractive();
    IntentFilter screenFilter = new IntentFilter(Intent.ACTION_SCREEN_ON);
    screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
    ContextCompat.registerReceiver(context, screenReceiver, screenFilter, RECEIVER_NOT_EXPORTED);

    // Updating the default engine reloads the list of installed engines and
    // the system engine. This also loads the default engine.
    updateDefaultEngine();

    // connect to system services
    initWakeLock(context);
    audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
    lastAudioMode = audioManager.getMode();
    registerAudioModeListener();
    telephonyManager = (TelephonyManager) this.context.getSystemService(Context.TELEPHONY_SERVICE);
  }

  @VisibleForTesting(otherwise = VisibleForTesting.NONE)
  protected @Nullable Looper getSpeechCacheManagerLooper() {
    return speechCacheManager == null ? null : speechCacheManager.getLooper();
  }

  /** Separate function for overriding in unit tests, because WakeLock cannot be mocked. */
  protected void initWakeLock(Context context) {
    wakeLock =
        ((PowerManager) context.getSystemService(Context.POWER_SERVICE))
            .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE, TAG);
  }

  /**
   * Adds a new listener for changes in speaking state.
   *
   * @param listener The listener to add.
   */
  public void addListener(FailoverTtsListener listener) {
    listeners.add(listener);
  }

  /**
   * Removes the given listener.
   *
   * @param listener The listener to remove.
   */
  public void removeListener(FailoverTtsListener listener) {
    listeners.remove(listener);
  }

  /**
   * Whether the text-to-speech engine is ready to speak.
   *
   * @return {@code true} if calling {@link #speak} is expected to succeed.
   */
  public boolean isReady() {
    return (tts != null) || InternalAiTts.isAiEngine(ttsEngine);
  }

  /**
   * Returns the label for the current text-to-speech engine.
   *
   * @return The localized name of the current engine.
   */
  public @Nullable CharSequence getEngineLabel() {
    if (InternalAiTts.isAiEngine(ttsEngine)) {
      return InternalAiTts.getDisplayName(context);
    }
    return TextToSpeechUtils.getLabelForEngine(context, ttsEngine);
  }

  public static List<String> getInstalledTtsEngines(PackageManager pm) {
    List<String> engines = new ArrayList<>();
    TextToSpeechUtils.reloadInstalledTtsEngines(pm, engines);
    if (InternalAiTts.isRegistered() && !engines.contains(InternalAiTts.ENGINE_ID)) {
      engines.add(InternalAiTts.ENGINE_ID);
    }
    return engines;
  }

  public static List<String> getInstalledTtsEngines(Context context) {
    List<String> engines = new ArrayList<>();
    TextToSpeechUtils.reloadInstalledTtsEngines(context.getPackageManager(), engines);
    if (InternalAiTts.isRegistered()
        && InternalAiTts.isLicensed(context)
        && !engines.contains(InternalAiTts.ENGINE_ID)) {
      engines.add(InternalAiTts.ENGINE_ID);
    }
    return engines;
  }

  public static String getEngineDisplayName(Context context, String enginePackage) {
    if (InternalAiTts.isAiEngine(enginePackage)) {
      return InternalAiTts.getDisplayName(context);
    }
    CharSequence label = TextToSpeechUtils.getLabelForEngine(context, enginePackage);
    return (label == null) ? enginePackage : label.toString();
  }

  public static boolean shouldUseAccessibilityStream(Context context) {
    return STREAM_VALUE_ACCESSIBILITY.equals(speechStream(context));
  }

  /** The volume the user chose for speech and sounds, one of {@link #STREAM_VALUES}. */
  public static String chosenSpeechStream(SharedPreferences prefs) {
    String chosen = prefs.getString(PREF_SPEECH_STREAM_KEY, null);
    if (chosen != null && STREAM_VALUES.contains(chosen)) {
      return chosen;
    }
    return prefs.getBoolean(PREF_USE_ACCESSIBILITY_STREAM_KEY, USE_ACCESSIBILITY_STREAM_DEFAULT)
        ? STREAM_VALUE_ACCESSIBILITY
        : STREAM_VALUE_MEDIA;
  }

  /** The volume speech and sounds use now, one of {@link #STREAM_VALUES}. */
  public static String speechStream(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    // Only accessibility audio follows a device that Meridian routes to. While it routes nowhere,
    // as with the phone speaker chosen and nothing else connected, the user's choice stands.
    if (prefs.getBoolean(PREF_ROUTE_FORCED_KEY, false)) {
      return STREAM_VALUE_ACCESSIBILITY;
    }
    String profileStream = VoiceProfiles.stream(prefs, VoiceProfiles.activeId(prefs));
    return profileStream.isEmpty() ? chosenSpeechStream(prefs) : profileStream;
  }

  @androidx.annotation.Keep
  public static String profileSpeechStream(Context context, String profileId, String override) {
    if (override != null && STREAM_VALUES.contains(override)) return override;
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    String selected = VoiceProfiles.stream(prefs, profileId);
    return selected.isEmpty() ? speechStream(context) : selected;
  }

  /**
   * The audio usage of speech and sounds. The ring volume plays like a ringtone, and the call
   * volume like a call, on the earpiece when no headset is connected.
   */
  public static int speechUsage(Context context) {
    return audioUsageForStream(getSpeechAudioStream(context));
  }

  public static int audioUsageForStream(int stream) {
    return switch (stream) {
      case AudioManager.STREAM_MUSIC -> AudioAttributes.USAGE_MEDIA;
      case AudioManager.STREAM_RING -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE;
      case AudioManager.STREAM_VOICE_CALL -> AudioAttributes.USAGE_VOICE_COMMUNICATION;
      default -> AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY;
    };
  }

  public static int getSpeechAudioStream(Context context) {
    return audioStreamForValue(speechStream(context));
  }

  /** The audio stream a stream value from {@link #STREAM_VALUES} names. */
  public static int audioStreamForValue(String value) {
    return switch (value) {
      case STREAM_VALUE_MEDIA -> AudioManager.STREAM_MUSIC;
      case STREAM_VALUE_RING -> AudioManager.STREAM_RING;
      case STREAM_VALUE_CALL -> AudioManager.STREAM_VOICE_CALL;
      default -> AudioManager.STREAM_ACCESSIBILITY;
    };
  }

  public static @Nullable String getSelectedEngine(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    String preferred = readPreferredEngine(prefs);
    if ("meridian_donglao_tts_beta".equals(preferred)
        || (InternalAiTts.isAiEngine(preferred) && !InternalAiTts.isLicensed(context))) {
      preferred = null;
    }
    return (preferred != null)
        ? preferred
        : Secure.getString(context.getContentResolver(), Secure.TTS_DEFAULT_SYNTH);
  }

  private static @Nullable String readPreferredEngine(SharedPreferences prefs) {
    String engine = prefs.getString(PREF_TTS_ENGINE_KEY, "");
    return TextUtils.isEmpty(engine) ? null : engine;
  }

  /**
   * Returns the {@link TextToSpeech} instance that is currently being used as the engine.
   *
   * @return The engine instance.
   */
  @SuppressWarnings("UnusedDeclaration") // Used by analytics
  public TextToSpeech getEngineInstance() {
    return tts;
  }

  /**
   * Sets whether to handle TTS callback in handler thread. If {@code false}, the callback will be
   * handled in binder thread.
   */
  public void setHandleTtsCallbackInHandlerThread(boolean shouldHandleTtsCallbackInHandlerThread) {
    this.shouldHandleTtsCallbackInHandlerThread = shouldHandleTtsCallbackInHandlerThread;
  }

  /**
   * Speak the specified text.
   *
   * @param text The text to speak.
   * @param locale Language of the text.
   * @param pitch The pitch adjustment, in the range [0 ... 1].
   * @param rate The rate adjustment, in the range [0 ... 1].
   * @param params The parameters to pass to the text-to-speech engine.
   * @param customFlags to adapt information such as performance features.
   * @param flushGlobalTtsQueue Whether to flush the global TTS queue.
   * @param eventId {@link EventTypeId}
   */
  public void speak(
      CharSequence text,
      @Nullable Locale locale,
      float pitch,
      float rate,
      Map<String, String> params,
      Map<String, Integer> customFlags,
      int stream,
      float volume,
      boolean preventDeviceSleep,
      boolean flushGlobalTtsQueue,
      EventId eventId) {
    if (!TextUtils.isEmpty(text) && (!afterCallSpeech.isEmpty() || callAudioEnding())) {
      if (afterCallSpeech.isEmpty()) {
        afterCallWaitSince = SystemClock.uptimeMillis();
        mHandler.postDelayed(speakAfterCall, CALL_END_POLL_MS);
      }
      LogUtils.d(
          TAG,
          "Speech %s waits for the ended call's audio",
          params.get(Engine.KEY_PARAM_UTTERANCE_ID));
      // Copies: the speech controller fills the same maps again for each later utterance, which
      // would be spoken under this one's ID otherwise.
      Map<String, String> paramsCopy = new HashMap<>(params);
      Map<String, Integer> flagsCopy = customFlags == null ? null : new HashMap<>(customFlags);
      afterCallSpeech.add(
          () ->
              speakNow(
                  text,
                  locale,
                  pitch,
                  rate,
                  paramsCopy,
                  flagsCopy,
                  stream,
                  volume,
                  preventDeviceSleep,
                  flushGlobalTtsQueue,
                  eventId));
      return;
    }
    speakNow(
        text,
        locale,
        pitch,
        rate,
        params,
        customFlags,
        stream,
        volume,
        preventDeviceSleep,
        flushGlobalTtsQueue,
        eventId);
  }

  private void speakNow(
      CharSequence text,
      @Nullable Locale locale,
      float pitch,
      float rate,
      Map<String, String> params,
      Map<String, Integer> customFlags,
      int stream,
      float volume,
      boolean preventDeviceSleep,
      boolean flushGlobalTtsQueue,
      EventId eventId) {
    String utteranceId = params.get(Engine.KEY_PARAM_UTTERANCE_ID);
    addRecentUtteranceId(utteranceId);

    // Handle empty text immediately.
    if (TextUtils.isEmpty(text)) {
      mHandler.onUtteranceCompleted(params.get(Engine.KEY_PARAM_UTTERANCE_ID), /* success= */ true);
      return;
    }
    PassiveMicrophoneCapture.pauseForSpeech();
    String profileId = params.get(SpeechControllerImpl.SPEECH_PARAM_VOICE_PROFILE);
    text = withSpanTextWritten(utteranceId, text, profileId);

    LogUtils.i(TAG, "Speak: %s", text);
    BatteryUsageTracker.onTtsSpeakRequest(ttsEngine, text.length(), /* fromCache= */ false);

    if (flushGlobalTtsQueue
        && !params.containsKey(SpeechControllerImpl.SPEECH_PARAM_BILINGUAL_SEGMENT)) {
      stopBilingualSpeech();
    }

    volume *= calculateVolumeAdjustment();

    if (preventDeviceSleep && wakeLock != null && !wakeLock.isHeld()) {
      wakeLock.acquire(10 * 60 * 1000L /*10 minutes*/);
      BatteryUsageTracker.onWakeLockAcquire("FailoverTextToSpeech:WakeLock");
    }

    dispatchLocalSpeech(text, locale, pitch, rate, params, customFlags, stream, volume,
        preventDeviceSleep, flushGlobalTtsQueue, eventId);
  }

  private void dispatchLocalSpeech(CharSequence text, @Nullable Locale locale, float pitch,
      float rate, Map<String, String> params, Map<String, Integer> customFlags, int stream,
      float volume, boolean preventDeviceSleep, boolean flushGlobalTtsQueue, EventId eventId) {
    int result;
    String profileId = params.get(SpeechControllerImpl.SPEECH_PARAM_VOICE_PROFILE);
    if (profileId != null && !profileId.isEmpty()
        && VoiceProfiles.ids(SharedPreferencesUtils.getSharedPreferences(context)).contains(profileId)) {
      speakWithBilingualProfile(
          profileId, text, locale, pitch, rate, new HashMap<>(params),
          new HashMap<>(customFlags), stream, volume, preventDeviceSleep,
          flushGlobalTtsQueue, eventId);
      return;
    }

    Exception failureException = null;
    try {
      result =
          trySpeak(
              text,
              locale,
              pitch,
              rate,
              params,
              customFlags,
              stream,
              volume,
              flushGlobalTtsQueue,
              eventId);
    } catch (Exception e) {
      failureException = e;
      result = TextToSpeech.ERROR;
      allowDeviceSleep();
    }

    if (result == TextToSpeech.ERROR) {
      attemptTtsFailover(ttsEngine);
    }

    if ((result != TextToSpeech.SUCCESS) && params.containsKey(Engine.KEY_PARAM_UTTERANCE_ID)) {
      if (failureException != null) {
        LogUtils.w(TAG, "Failed to speak %s due to an exception", text);
        failureException.printStackTrace();
      } else {
        LogUtils.w(TAG, "Failed to speak %s", text);
      }

      mHandler.onUtteranceCompleted(params.get(Engine.KEY_PARAM_UTTERANCE_ID), /* success= */ true);
    }
  }

  /**
   * Returns {@code text} with its {@link android.text.style.TtsSpan} texts, such as punctuation
   * names, written in as words. Engines other than Google's and Samsung's read only the plain text,
   * so they would say the punctuation mark itself, or nothing. Held speech carried on with the rest
   * of its text reports positions from the start of the rest, so the rest's own positions map them.
   */
  private CharSequence withSpanTextWritten(@Nullable String utteranceId, CharSequence text) {
    return withSpanTextWritten(utteranceId, text, null);
  }

  private CharSequence withSpanTextWritten(
      @Nullable String utteranceId, CharSequence text, @Nullable String profileId) {
    boolean targetAi = InternalAiTts.isAiEngine(ttsEngine);
    if (!targetAi && profileId != null && !profileId.isEmpty()) {
      SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
      if (VoiceProfiles.ids(prefs).contains(profileId)) {
        VoiceProfile p = VoiceProfiles.read(prefs, profileId);
        targetAi = InternalAiTts.isAiEngine(engineToUse(p.engine()));
      }
    }
    if (!targetAi && isGoogleTtsEngine(ttsEngine)) {
      if (utteranceId != null) {
        flattenedTexts.remove(utteranceId);
      }
      return text;
    }
    @Nullable TtsSpanText flattened = TtsSpanText.flatten(text);
    CharSequence said = flattened == null ? text : flattened.getText();
    if (utteranceId != null) {
      if (flattened == null) {
        flattenedTexts.remove(utteranceId);
      } else {
        flattenedTexts.put(utteranceId, flattened);
      }
    }
    return said;
  }

  private void speakWithBilingualProfile(
      String id,
      CharSequence text,
      @Nullable Locale locale,
      float pitch,
      float rate,
      Map<String, String> params,
      Map<String, Integer> flags,
      int stream,
      float volume,
      boolean preventDeviceSleep,
      boolean flush,
      EventId eventId) {
    VoiceProfile directProfile = VoiceProfiles.read(
        SharedPreferencesUtils.getSharedPreferences(context), id);
    if (InternalAiTts.isAiEngine(engineToUse(directProfile.engine()))) {
      String utteranceId = params.get(Engine.KEY_PARAM_UTTERANCE_ID);
      if (heldUtteranceId != null) {
        if (resumeHeldSpeech(utteranceId, text)) {
          return;
        }
        dropHeldSpeech();
      }
      boolean isParallel = params.containsKey(SpeechControllerImpl.SPEECH_PARAM_BILINGUAL_SEGMENT);
      if (flush && !isParallel) {
        stopLowLatencySpeech();
        if (tts != null) {
          try { tts.stop(); } catch (Exception ignored) {}
        }
      }
      String qualityScope = "bilingual";
      InternalAiTts.speak(
          context,
          text.toString(),
          directProfile.voice(),
          directProfile.rate(),
          directProfile.pitch(),
          directProfile.volume() / 100f,
          stream,
          flush && !isParallel,
          InternalAiTts.getProfileQuality(
              SharedPreferencesUtils.getSharedPreferences(context), id),
          utteranceId,
          new InternalAiTts.UtteranceCallback() {
            @Override
            public String owner() {
              return "bilingual";
            }

            @Override
            public long navigationUptimeMs() {
              return Performance.getInstance().navigationOriginUptimeMs(eventId);
            }

            @Override
            public String qualitySource() {
              return qualityScope;
            }

            @Override
            public void onRangeStart(@Nullable String uid, int start, int end) {
              notifyAiUtteranceRange(uid, start, end);
            }

            @Override
            public void onStart(@Nullable String uid) {
              notifyAiUtteranceStarted(uid);
            }

            @Override
            public void onDone(@Nullable String uid, boolean success) {
              notifyAiUtteranceCompleted(uid, success);
            }
          });
      return;
    }
    ProfileSpeechEngine selected = bilingualEngines.get(id);
    if (selected == null) {
      VoiceProfile profile = directProfile;
      selected = new ProfileSpeechEngine(profile);
      bilingualEngines.put(id, selected);
      ProfileSpeechEngine created = selected;
      String engineName = engineToUse(profile.engine());
      TextToSpeech[] started = new TextToSpeech[1];
      started[0] = new TextToSpeech(
          context,
          status -> mHandler.post(
              () -> onBilingualEngineReady(id, created, started[0], status)),
          engineName);
      created.engine = started[0];
      mHandler.postDelayed(
          () -> {
            if (bilingualEngines.get(id) == created && !created.ready) {
              onBilingualEngineReady(id, created, created.engine, TextToSpeech.ERROR);
            }
          },
          4000);
    }
    ProfileSpeechEngine profileEngine = selected;
    int generation = bilingualSpeechGeneration;
    Runnable request = () -> {
      if (generation != bilingualSpeechGeneration) return;
      if (profileEngine.ready) {
        try {
          if (flush) {
            stopLowLatencySpeech();
            if (tts != null) {
              tts.stop();
            }
          }
          TextToSpeech voice = profileEngine.engine;
          if (profileEngine.stream != stream
              && voice.setAudioAttributes(speechAttributes(stream)) == TextToSpeech.SUCCESS) {
            profileEngine.stream = stream;
          }
          voice.setSpeechRate(rate * defaultRate);
          voice.setPitch(pitch * defaultPitch);
          Bundle bundle = new Bundle();
          for (Map.Entry<String, String> param : params.entrySet()) {
            bundle.putString(param.getKey(), param.getValue());
          }
          bundle.putInt(Engine.KEY_PARAM_STREAM, stream);
          bundle.putFloat(SpeechParam.VOLUME, Math.max(0f, Math.min(1f, volume)));
          int spoken = voice.speak(
              text, flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD,
              bundle, params.get(Engine.KEY_PARAM_UTTERANCE_ID));
          if (spoken == TextToSpeech.SUCCESS) return;
        } catch (RuntimeException e) {
          LogUtils.w(TAG, "Bilingual voice profile speech failed: %s", e);
        }
      }
      Map<String, String> fallbackParams = new HashMap<>(params);
      fallbackParams.remove(SpeechControllerImpl.SPEECH_PARAM_VOICE_PROFILE);
      speakNow(
          text, locale, pitch, rate, fallbackParams, flags, stream, volume,
          preventDeviceSleep, flush, eventId);
    };
    if (selected.ready) request.run();
    else selected.pending.add(request);
  }

  private void onBilingualEngineReady(
      String id, ProfileSpeechEngine selected, TextToSpeech engine, int status) {
    if (bilingualEngines.get(id) != selected) {
      TextToSpeechUtils.attemptTtsShutdown(engine);
      return;
    }
    if (status == TextToSpeech.SUCCESS && engine != null) {
      selected.ready = true;
      engine.setOnUtteranceProgressListener(lowLatencyRouter);
      VoiceProfile profile = selected.profile;
      boolean found = false;
      try {
        if (!profile.voice().isEmpty()) {
          Set<Voice> voices = engine.getVoices();
          if (voices != null) {
            for (Voice voice : voices) {
              if (profile.voice().equals(voice.getName())
                  && engine.setVoice(voice) == TextToSpeech.SUCCESS) {
                found = true;
                break;
              }
            }
          }
        }
        if (!found && !profile.language().isEmpty()) {
          found = !isNotAvailableStatus(
              engine.setLanguage(Locale.forLanguageTag(profile.language())));
        }
        if (!found && engine.getDefaultVoice() != null) {
          engine.setVoice(engine.getDefaultVoice());
        }
      } catch (RuntimeException e) {
        LogUtils.w(TAG, "Bilingual voice profile could not select voice: %s", e);
      }
    } else {
      bilingualEngines.remove(id);
      TextToSpeechUtils.attemptTtsShutdown(engine);
    }
    List<Runnable> waiting = new ArrayList<>(selected.pending);
    selected.pending.clear();
    for (Runnable speech : waiting) speech.run();
  }

  public void interruptBilingualProfiles() {
    stopBilingualSpeech();
  }

  private void stopBilingualSpeech() {
    bilingualSpeechGeneration++;
    for (ProfileSpeechEngine profile : bilingualEngines.values()) {
      profile.pending.clear();
      if (profile.ready) {
        try {
          profile.engine.stop();
        } catch (RuntimeException e) {
          LogUtils.w(TAG, "Could not stop bilingual voice profile: %s", e);
        }
      }
    }
  }

  private void clearBilingualEngines() {
    stopBilingualSpeech();
    for (ProfileSpeechEngine profile : bilingualEngines.values()) {
      TextToSpeechUtils.attemptTtsShutdown(profile.engine);
    }
    bilingualEngines.clear();
  }

  private boolean callAudioEnding() {
    int mode = getCachedAudioMode();
    if (mode != AudioManager.MODE_IN_CALL && mode != AudioManager.MODE_IN_COMMUNICATION) {
      callModeOutlasted = false;
      return false;
    }
    int callState;
    try {
      callState =
          telephonyManager == null ? TelephonyManager.CALL_STATE_IDLE : telephonyManager.getCallState();
    } catch (SecurityException e) {
      return false;
    }
    long now = SystemClock.uptimeMillis();
    if (callState != TelephonyManager.CALL_STATE_IDLE) {
      phoneCallSeenAt = now;
      callModeOutlasted = false;
      return false;
    }
    if (callModeOutlasted) {
      return false;
    }
    return mode == AudioManager.MODE_IN_CALL
        || (phoneCallSeenAt != 0 && now - phoneCallSeenAt < CALL_SEEN_MS);
  }

  private void speakAfterCall() {
    long waited = SystemClock.uptimeMillis() - afterCallWaitSince;
    if (inCall() && waited < CALL_END_WAIT_MS) {
      mHandler.postDelayed(speakAfterCall, CALL_END_POLL_MS);
      return;
    }
    if (inCall()) {
      phoneCallSeenAt = 0;
      callModeOutlasted = true;
    }
    LogUtils.d(TAG, "Speaking %d utterances after %d ms for the ended call's audio", afterCallSpeech.size(), waited);
    List<Runnable> waiting = new ArrayList<>(afterCallSpeech);
    afterCallSpeech.clear();
    for (Runnable speech : waiting) {
      speech.run();
    }
  }

  private void dropAfterCallSpeech() {
    afterCallSpeech.clear();
    mHandler.removeCallbacks(speakAfterCall);
  }

  /** Adjust volume if we are in a phone call and speaking with phone audio stream */
  private float calculateVolumeAdjustment() {
    float multiple = 1.0f;

    // Accessibility services will eventually have their own audio stream, making this
    // adjustment unnecessary.
    if (!BuildVersionUtils.isAtLeastN()) {

      // If we are in a phone call...
      // (Phone call state is often reported late, missing the first utterance.)
      if (telephonyManager != null) {
        int callState = telephonyManager.getCallState();
        if (callState != TelephonyManager.CALL_STATE_IDLE) {
          // find audio stream volumes
          if (audioManager != null) {
            int volumeMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (volumeMusic <= 0) {
              return 0.0f;
            }
            int volumeVoice = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL);
            int maxVolMusic = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int maxVolVoice = audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL);
            float volumeMusicFrac =
                (maxVolMusic <= 0) ? -1.0f : (float) volumeMusic / (float) maxVolMusic;
            float volumeVoiceCallFrac =
                (maxVolVoice <= 0) ? -1.0f : (float) volumeVoice / (float) maxVolVoice;
            // If phone volume is higher than talkback/media volume...
            if (0.0f <= volumeMusicFrac && volumeMusicFrac < volumeVoiceCallFrac) {
              // Reduce effective volume closer to media volume.
              // The UI volume seekbars have an exponential effect on volume,
              // but text-to-speech volume multiple has a linear effect.
              // So take the Nth root of the volume difference to reduce speech
              // volume multiplier exponentially, to match the volume seekbar effect.
              float diff = volumeVoiceCallFrac - volumeMusicFrac;
              float numberDoublingSteps = diff / VOLUME_FRAC_PER_DOUBLING;
              multiple = (float) Math.pow(2.0f, -numberDoublingSteps);
            }
          }
        }
      }
    }
    return multiple;
  }

  /** Releases the {@link WakeLock} */
  void allowDeviceSleep() {
    allowDeviceSleep(null);
  }

  private void allowDeviceSleep(@Nullable String completedUtteranceId) {
    if (wakeLock != null && wakeLock.isHeld()) {
      boolean isRecent = recentUtteranceIds.contains(completedUtteranceId);
      boolean isLast = Objects.equals(recentUtteranceIds.peekLast(), completedUtteranceId);
      if (completedUtteranceId == null || isLast || !isRecent) {
        try {
          wakeLock.release();
          BatteryUsageTracker.onWakeLockRelease("FailoverTextToSpeech:WakeLock");
        } catch (RuntimeException unused) {
          // Ignore: already released by timeout.
          // TODO: Log this exception from GoogleLogger.
        }
      }
    }
  }

  private void addRecentUtteranceId(String utteranceId) {
    recentUtteranceIds.add(utteranceId);
    while (recentUtteranceIds.size() > 10) {
      recentUtteranceIds.poll();
    }
  }

  @VisibleForTesting
  public List<String> getRecentUtteranceIds() {
    return Collections.unmodifiableList(new ArrayList<>(recentUtteranceIds));
  }

  /** Stops speech from all applications. No utterance callbacks will be sent. */
  public void stopAll() {
    speechGeneration.incrementAndGet();
    InternalAiTts.stop();
    cancelledAiUtterances.addAll(pendingAiUtterances.keySet());
    pendingAiUtterances.clear();
    synchronized (aiFallbackQueue) {
      aiFallbackQueue.clear();
    }
    if (aiFallbackTts != null) {
      try { aiFallbackTts.stop(); } catch (Exception ignored) {}
    }
    stopBilingualSpeech();
    dropAfterCallSpeech();
    dropHeldSpeech();
    stopLowLatencySpeech();
    speechChunks.clear();
    try {
      allowDeviceSleep();
      ensureQueueFlush();
      tts.speak("", SPEECH_FLUSH_ALL, null);
      unfinishedUtterances.clear();
    } catch (Exception e) {
      // Don't care, we're not speaking.
    }
  }

  /** Stops all speech that originated from TalkBack. No utterance callbacks will be sent. */
  public void stopFromTalkBack() {
    cancelledAiUtterances.addAll(pendingAiUtterances.keySet());
    pendingAiUtterances.clear();
    synchronized (aiFallbackQueue) {
      aiFallbackQueue.clear();
    }
    if (aiFallbackTts != null) {
      try { aiFallbackTts.stop(); } catch (Exception ignored) {}
    }
    InternalAiTts.stop("talkback");
    stopBilingualSpeech();
    dropAfterCallSpeech();
    boolean hadActiveSpeech = hasActiveLowLatencyStream() || !unfinishedUtterances.isEmpty();
    if (holdLowLatencySpeech()) {
      if (hadActiveSpeech) {
        BatteryUsageTracker.onTtsInterrupted();
      }
      // The engine keeps making the held speech, so it can carry on if speech is paused.
      allowDeviceSleep();
      return;
    }
    if (hadActiveSpeech) {
      BatteryUsageTracker.onTtsInterrupted();
    }
    speechGeneration.incrementAndGet();
    stopLowLatencySpeech();
    try {
      allowDeviceSleep();
      if (hadActiveSpeech && tts != null) tts.stop();
      unfinishedUtterances.clear();
    } catch (Exception e) {
      // Don't care, we're not speaking.
    }
  }

  /**
   * Unregisters receivers, observers, and shuts down the text-to-speech engine. No calls should be
   * made to this object after calling this method.
   */
  public void shutdown() {
    pendingAiUtterances.clear();
    cancelledAiUtterances.clear();
    aiFallbackQueue.clear();
    if (aiFallbackTts != null) {
      TextToSpeechUtils.attemptTtsShutdown(aiFallbackTts);
      aiFallbackTts = null;
      aiFallbackEngine = null;
      aiFallbackReady = false;
    }
    InternalAiTts.release();
    if (navigationPcmCache != null) navigationPcmCache.shutdown();
    navigationPcmCache = null;
    LatencyExperiments.setInputListener(null);
    // The player outlives this engine, so speech it holds or waits for must not block the next.
    releaseLowLatencyAudio();
    speechChunks.clear();
    allowDeviceSleep();
    unregisterAudioModeListener();
    context.unregisterReceiver(mediaStateMonitor);
    context.unregisterReceiver(screenReceiver);
    unregisterGoogleTtsFixCallbacks();
    mHandler.removeCallbacksAndMessages(null);

    resolver.unregisterContentObserver(mSynthObserver);
    resolver.unregisterContentObserver(mPitchObserver);
    resolver.unregisterContentObserver(mRateObserver);

    SharedPreferencesUtils.getSharedPreferences(context)
        .unregisterOnSharedPreferenceChangeListener(preferenceChangeListener);

    TextToSpeechUtils.attemptTtsShutdown(tts);
    tts = null;

    TextToSpeechUtils.attemptTtsShutdown(tempTts);
    tempTts = null;
    for (TextToSpeech warm : warmEngines.values()) {
      TextToSpeechUtils.attemptTtsShutdown(warm);
    }
    clearBilingualEngines();
    warmEngines.clear();
    warmEnginesReady.clear();
    warmEngineVoices.clear();
    if (speechCacheManager != null) {
      speechCacheManager.shutDown();
    }
  }

  /**
   * Primes the TTS engine for the selected voice. This is recommended to minimize latency on first
   * synthesis.
   */
  public void primeTtsEngine() {
    if (tts == null) {
      addListener(
          new FailoverTtsListener() {
            @Override
            public void onTtsInitialized(boolean wasSwitchingEngines, String enginePackageName) {
              primeTtsEngineInternal();
            }

            @Override
            public void onUtteranceRangeStarted(String utteranceId, int start, int end) {}

            @Override
            public void onUtteranceCompleted(String utteranceId, boolean success) {}
          });
    } else {
      primeTtsEngineInternal();
    }
  }

  private void primeTtsEngineInternal() {
    if (tts == null) {
      return;
    }
    try {
      File tempFile = File.createTempFile("tmpsynthesize", null, context.getCacheDir());
      tts.synthesizeToFile("1 2 3", null, tempFile, "tmpsynthesize");
      tempFile.delete();
    } catch (IOException e) {
      LogUtils.w(TAG, "Exception during TTS init:", e);
    }
  }

  /**
   * Attempts to speak the specified text.
   *
   * @param text to speak, must be under 3999 chars.
   * @param locale language to speak with. Use default language if it's null.
   * @param pitch to speak text in.
   * @param rate to speak text in.
   * @param params to the TTS.
   * @param customFlags to adapt information such as performance features.
   * @param flushGlobalTtsQueue If the global TTS queue should be flushed.
   * @param eventId event id
   * @return The result of speaking the specified text.
   */
  private int trySpeak(
      CharSequence text,
      @Nullable Locale locale,
      float pitch,
      float rate,
      Map<String, String> params,
      Map<String, Integer> customFlags,
      int stream,
      float volume,
      boolean flushGlobalTtsQueue,
      EventId eventId) {
    if (InternalAiTts.isAiEngine(ttsEngine)) {
      float aiRate = (customFlags.containsKey(RATE_PARAMETER_TYPE)
          && customFlags.get(RATE_PARAMETER_TYPE) == ABSOLUTE)
          ? rate
          : (rate * defaultRate);
      float aiPitch = pitch * defaultPitch;
      requestRate = aiRate;
      String utteranceId = params.get(Engine.KEY_PARAM_UTTERANCE_ID);
      if (heldUtteranceId != null) {
        if (resumeHeldSpeech(utteranceId, text)) {
          return TextToSpeech.SUCCESS;
        }
        dropHeldSpeech();
      }
      PendingAiFallback fallbackReq = new PendingAiFallback(
          text, locale, aiPitch, aiRate, new HashMap<>(params), stream, volume,
          flushGlobalTtsQueue, utteranceId);
      if (!UserManagerCompat.isUserUnlocked(context) || !InternalAiTts.isLicensed(context)) {
        speakWithAiFallbackSystemTts(fallbackReq);
        return TextToSpeech.SUCCESS;
      }
      if (utteranceId != null) {
        utteranceTexts.put(utteranceId, text);
        progressEstimator.onQueued(utteranceId, text, aiRate, InternalAiTts.ENGINE_ID);
        if (flushGlobalTtsQueue) {
          cancelledAiUtterances.addAll(pendingAiUtterances.keySet());
          pendingAiUtterances.clear();
        }
        cancelledAiUtterances.remove(utteranceId);
        pendingAiUtterances.put(utteranceId, fallbackReq);
      }
      SharedPreferences aiPrefs = SharedPreferencesUtils.getSharedPreferences(context);
      VoiceProfile activeProfile = VoiceProfiles.active();
      String chosenVoice = (activeProfile != null && InternalAiTts.isAiEngine(activeProfile.engine()))
          ? activeProfile.voice()
          : aiPrefs.getString(VoiceSwitching.selectedKey(InternalAiTts.ENGINE_ID), "");
      int aiQuality = InternalAiTts.getProfileQuality(
          aiPrefs, activeProfile != null ? activeProfile.id() : null);
      String qualityScope = activeProfile == null ? "global" : "profile";
      InternalAiTts.speak(
          context,
          text.toString(),
          chosenVoice,
          aiRate,
          aiPitch,
          volume,
          stream,
          flushGlobalTtsQueue,
          aiQuality,
          utteranceId,
          new InternalAiTts.UtteranceCallback() {
            @Override
            public String owner() {
              return "talkback";
            }

            @Override
            public String readerProfileId() {
              return activeProfile == null ? "" : activeProfile.id();
            }

            @Override
            public long navigationUptimeMs() {
              return Performance.getInstance().navigationOriginUptimeMs(eventId);
            }

            @Override
            public String qualitySource() {
              return qualityScope;
            }

            @Override
            public void onRangeStart(@Nullable String uid, int start, int end) {
              notifyAiUtteranceRange(uid, start, end);
            }

            @Override
            public void onStart(@Nullable String uid) {
              notifyAiUtteranceStarted(uid);
            }

            @Override
            public void onDone(@Nullable String uid, boolean success) {
              if (uid != null) {
                PendingAiFallback pending = pendingAiUtterances.remove(uid);
                boolean cancelled = cancelledAiUtterances.remove(uid);
                if (!success && !cancelled && pending != null && !pending.retried) {
                  pending.retried = true;
                  if (shouldHandleTtsCallbackInHandlerThread) {
                    mHandler.post(() -> speakWithAiFallbackSystemTts(pending));
                  } else {
                    speakWithAiFallbackSystemTts(pending);
                  }
                  return;
                }
              }
              notifyAiUtteranceCompleted(uid, success);
            }
          });
      return TextToSpeech.SUCCESS;
    }
    if (tts == null) {
      return TextToSpeech.ERROR;
    }

    float effectivePitch = (pitch * defaultPitch);
    float effectiveRate;
    if (customFlags.containsKey(RATE_PARAMETER_TYPE)
        && customFlags.get(RATE_PARAMETER_TYPE) == ABSOLUTE) {
      effectiveRate = rate;
    } else {
      effectiveRate = rate * defaultRate;
    }

    requestRate = effectiveRate;
    synchronized (ttsLock) {
      locale = localeToSpeak(locale);
      String utteranceId = params.get(Engine.KEY_PARAM_UTTERANCE_ID);
      boolean isLocaleAttached = locale != null;
      Locale previousLocale = getUsedLocale();
      boolean changeLocale = false;
      int queueMode = flushGlobalTtsQueue ? SPEECH_FLUSH_ALL : QUEUE_ADD;
      SpeechCacheManager speechCacheManager =
          stream == getSpeechAudioStream(context) ? usableSpeechCache() : null;
      if (isLocaleAttached
          && speechCacheManager != null
          && speechCacheManager.hasCache(
              utteranceId, text, locale, queueMode, effectivePitch, effectiveRate)) {
        LogUtils.d(TAG, "cached speech available, don't need to change locale");
      } else if (isLocaleAttached && !locale.equals(mLastUtteranceLocale)) {
        localeInUse = attemptSetLanguage(locale);
        if (localeInUse != null) {
          mLastUtteranceLocale = locale;
        }
        changeLocale = true;
      } else if (!isLocaleAttached && (mLastUtteranceLocale != null)) {
        localeInUse = ensureSupportedLocale();
        mLastUtteranceLocale = null;
        changeLocale = true;
      }
      int changeLocaleAction = Performance.CHANGE_LOCALE_NONE;
      if (changeLocale) {
        changeLocaleAction = getChangeLocaleAction(previousLocale);
      }
      UtteranceInfoCombo.Builder utteranceInfoCombo =
          UtteranceInfoCombo.builder(text, localeInUse, isLocaleAttached, changeLocaleAction)
              .setFlushGlobalTtsQueue(flushGlobalTtsQueue);

      if ((text instanceof Spannable spannable)) {
        IdentifierSpan[] identifierSpans =
            spannable.getSpans(0, text.length(), IdentifierSpan.class);
        if (identifierSpans.length > 0) {
          utteranceInfoCombo.setIsSeparatorInUtterance(true);
          int firstSeparatorEnd = Integer.MAX_VALUE;
          for (IdentifierSpan identifierSpan : identifierSpans) {
            firstSeparatorEnd =
                Math.min(firstSeparatorEnd, spannable.getSpanEnd(identifierSpan));
            spannable.removeSpan(identifierSpan);
          }
          if (firstSeparatorEnd != Integer.MAX_VALUE) {
            utteranceInfoCombo.setFirstSeparatorEnd(firstSeparatorEnd);
          }
        }
      }

      if (customFlags.get(AGGRESSIVE_CHUNK) != null
          && customFlags.get(AGGRESSIVE_CHUNK) == VALUE_ON) {
        utteranceInfoCombo.setIsAggressiveChunking(true);
      }
      UtteranceInfoCombo utteranceInfo = utteranceInfoCombo.build();
      for (FailoverTtsListener mListener : listeners) {
        mListener.onBeforeUtteranceRequested(utteranceId, utteranceInfo);
      }
      int result =
          speak(
              text,
              locale,
              params,
              utteranceId,
              effectivePitch,
              effectiveRate,
              stream,
              volume,
              utteranceInfo,
              eventId);

      if (result != TextToSpeech.SUCCESS) {
        localeInUse = ensureSupportedLocale();
      }

      LogUtils.d(TAG, "Speak call for %s returned %d", utteranceId, result);
      return result;
    }
  }

  @ChangeLocaleAction
  private int getChangeLocaleAction(Locale previousLocale) {
    if (Objects.equals(localeInUse, previousLocale)) {
      return Performance.CHANGE_LOCALE_SAME;
    }
    if (localeInUse == null) {
      return Performance.CHANGE_LOCALE_UNDEFINED;
    }
    if (previousLocale != null
        && Objects.equals(previousLocale.getLanguage(), localeInUse.getLanguage())) {
      return Performance.CHANGE_LOCALE_SAME_LANGUAGE;
    }
    return Performance.CHANGE_LOCALE_DIFFERENT;
  }

  private int speak(
      CharSequence text,
      Locale locale,
      Map<String, String> params,
      String utteranceId,
      float pitch,
      float rate,
      int stream,
      float volume,
      UtteranceInfoCombo utteranceInfoCombo,
      EventId eventId) {
    Bundle bundle = new Bundle();

    if (params != null) {
      for (String key : params.keySet()) {
        bundle.putString(key, params.get(key));
      }
    }

    bundle.putInt(SpeechParam.PITCH, (int) (pitch * 100));
    bundle.putInt(SpeechParam.RATE, (int) (rate * 100));
    bundle.putInt(Engine.KEY_PARAM_STREAM, stream);
    bundle.putFloat(SpeechParam.VOLUME, volume);
    // When the language in use in not available, TTS will use en-us as the fallback locale.
    bundle.putString(SpeechParam.FALLBACK_LOCALE, "true");

    ensureQueueFlush();

    int queueMode =
        utteranceInfoCombo.flushGlobalTtsQueue() ? SPEECH_FLUSH_ALL : TextToSpeech.QUEUE_ADD;

    // Track latency from event received to feedback queued.
    if (eventId != null && utteranceId != null) {
      Performance.getInstance().onFeedbackQueued(eventId, utteranceId, utteranceInfoCombo);
    }

    if (bundle.containsKey(SpeechControllerImpl.SPEECH_PARAM_NATIVE_PLAYBACK)) {
      bundle.remove(SpeechControllerImpl.SPEECH_PARAM_NATIVE_PLAYBACK);
      if (queueMode != QUEUE_ADD) stopLowLatencySpeech();
      bundle.putFloat(SpeechParam.VOLUME, Math.max(0f, Math.min(1f, volume)));
      return speakOnRequestedStream(text, queueMode, bundle, utteranceId);
    }

    if (locale == null) {
      locale = getUsedLocale();
    }

    int firstChunkEnd =
        splitAtFirstSeparatorEnabled
                && eventId != null
                && (eventId.getEventType() == Performance.EVENT_TYPE_GESTURE
                    || (eventId.getEventType() == Performance.EVENT_TYPE_ACCESSIBILITY
                        && eventId.getEventSubtype()
                            == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED))
                && utteranceInfoCombo.flushGlobalTtsQueue()
            ? utteranceInfoCombo.firstSeparatorEnd()
            : 0;
    return speakWithCacheOrTts(utteranceId, text, queueMode, locale, bundle, firstChunkEnd);
  }

  private static void readLanguageSwitches(SharedPreferences prefs) {
    LanguageSwitch.setSwitches(false, false);
  }

  /** Returns the language to speak text marked as {@code locale} in, by the language switches. */
  private static @Nullable Locale localeToSpeak(@Nullable Locale locale) {
    Locale toSpeak = LanguageSwitch.localeToSpeak(locale);
    if (!Objects.equals(toSpeak, locale)) {
      LogUtils.v(TAG, "Speaking text marked as %s in %s", locale, toSpeak);
    }
    return toSpeak;
  }

  /** Tells LanguageSwitch the language attemptRestorePreferredLocale speaks unmarked text in. */
  private void updateVoiceLanguage() {
    LanguageSwitch.setVoiceLanguage(mDefaultLocale != null ? mDefaultLocale : mSystemLocale);
  }

  /** The current engine's voices, for {@link #findVoice}, or null until they're needed. */
  private @Nullable Set<Voice> engineVoices;

  /**
   * A voice {@link #findVoice} didn't find even after listing the voices again, so that it isn't
   * listed again for every utterance. Cleared with {@link #engineVoices}, when the engine changes.
   */
  private @Nullable String missingVoice;

  /**
   * The voice profile's voice that couldn't be set on the engine in use, or null. An engine that has
   * just started may not have loaded its voices yet, so it lists none or refuses the voice, and its
   * default voice is used instead; {@link #retryProfileVoice} sets the voice again until it works.
   */
  private @Nullable String unsetProfileVoice;

  /** How many times {@link #unsetProfileVoice} has been set again. */
  private int profileVoiceRetries;

  /** Times {@link #unsetProfileVoice} is set again: every 250 ms for 2 s, then every second. */
  private static final int PROFILE_VOICE_FAST_RETRIES = 8;

  private static final int PROFILE_VOICE_MAX_RETRIES = 21;

  private final Runnable retryProfileVoice = this::retryProfileVoice;

  /** Stops setting {@link #unsetProfileVoice} again. Call with {@link #ttsLock}. */
  private void clearUnsetProfileVoice() {
    unsetProfileVoice = null;
    profileVoiceRetries = 0;
    mHandler.removeCallbacks(retryProfileVoice);
  }

  private void scheduleProfileVoiceRetry() {
    mHandler.postDelayed(
        retryProfileVoice, profileVoiceRetries < PROFILE_VOICE_FAST_RETRIES ? 250 : 1000);
  }

  /** Sets the voice profile's voice again, if it couldn't be set when its engine started. */
  private void retryProfileVoice() {
    VoiceProfile profile = VoiceProfiles.active();
    synchronized (ttsLock) {
      if (unsetProfileVoice == null) {
        return;
      }
      if (tts == null || profile == null || !unsetProfileVoice.equals(profile.voice())) {
        clearUnsetProfileVoice();
        return;
      }
      profileVoiceRetries++;
      // The engine may have listed its voices before it loaded them all.
      engineVoices = null;
      missingVoice = null;
      localeInUse = attemptSetProfileVoice(profile);
      if (unsetProfileVoice == null) {
        LogUtils.i(TAG, "Voice profile voice set after %d retries", profileVoiceRetries);
      } else if (profileVoiceRetries >= PROFILE_VOICE_MAX_RETRIES) {
        // Kept, so that it isn't tried again until the engine or voice profile changes.
        LogUtils.w(TAG, "Gave up setting voice profile voice %s", unsetProfileVoice);
      } else {
        scheduleProfileVoiceRetry();
      }
    }
  }

  /**
   * Returns the speech cache, or null if there is none, a voice profile is in use or the speech
   * adjustment is set. The cache keeps speech by language, not by voice, so it could play speech
   * made in another voice, and plays it on its own track, which the adjustment doesn't filter.
   */
  private @Nullable SpeechCacheManager usableSpeechCache() {
    return VoiceProfiles.isProfileActive()
            || hasSelectedEngineVoice()
            || equalizerGains != null
            || compressorSettings != null
            || (lowLatencyAudio && !isLowLatencyOffForCurrentEngine())
        ? null
        : speechCacheManager;
  }

  /**
   * Reads the voice profile in use, and moves to its engine and voice if they changed. Changes to
   * its volume, rate and pitch are applied by the speech controller.
   */
  private void readVoiceProfile(SharedPreferences prefs) {
    VoiceProfile previous = VoiceProfiles.active();
    VoiceProfile profile = VoiceProfiles.readActive(prefs);
    boolean qualityChanged = profile != null && previous != null
        && profile.id().equals(previous.id())
        && profile.aiQuality() != previous.aiQuality();
    boolean changed = (profile == null ? previous != null : previous == null
        || !profile.id().equals(previous.id()) || !profile.sameVoiceAs(previous))
        || qualityChanged;
    if (changed) InternalAiTts.clearReaderCache();
    VoiceProfiles.setActive(profile);
    if (changed && InternalAiTts.isAiEngine(profile == null ? getTargetEngine() : profile.engine())) {
      InternalAiTts.ensureTtsModelDownloading(context);
    }
    if (qualityChanged && navigationPcmCache != null) {
      navigationPcmCache.invalidate();
    }
    if (profile == null ? previous == null : profile.sameVoiceAs(previous)) {
      return;
    }
    // Only a changed engine, language or voice drops the prepared navigation speech. A
    // profile change that keeps the same voice (a renamed profile, or a rate or pitch
    // change) leaves it usable: the rate and pitch are part of its cache key, so the
    // next preparation misses instead of serving speech made at the old settings.
    cachedTtsVoiceName = null;
    cachedTtsVoiceEngine = null;
    if (navigationPcmCache != null) navigationPcmCache.invalidate();
    LogUtils.i(TAG, "Voice profile: %s", profile == null ? "default" : profile.name());
    synchronized (ttsLock) {
      clearUnsetProfileVoice();
    }
    if (profile != null && speechCacheManager != null) {
      // Speech from the cache was made in the voice in use until now, and speech queued behind it
      // would set its language over the profile's voice.
      notifyInterruptedForSuspendQueue();
      speechCacheManager.stopSpeaking();
    }
    cancelEngineSwitchAwayFrom(getTargetEngine());
    // A new engine sets its voice once it starts.
    switchingForVoiceProfile = true;
    try {
      updateDefaultEngine();
    } finally {
      switchingForVoiceProfile = false;
    }
    if (tts != null && isStartingVoiceProfileEngine()) {
      stopFromTalkBack();
    }
    if (tts != null && tempTts == null) {
      synchronized (ttsLock) {
        cachedTtsLocale = null;
        mLastUtteranceLocale = null;
        missingVoice = null;
        if (profile == null) {
          // Meridian default sets only a language, which can fail, so start from the engine's own
          // voice rather than keep the profile's.
          try {
            Voice engineDefault = tts.getDefaultVoice();
            if (engineDefault != null) {
              tts.setVoice(engineDefault);
            }
          } catch (RuntimeException e) {
            // The engine may have stopped.
            LogUtils.e(TAG, "Failed to reset the voice: %s", e.toString());
          }
        }
      }
      localeInUse = ensureSupportedLocale();
    }
  }

  /**
   * Sets the voice of a voice profile: its voice, else its language's default voice, else the
   * engine's default voice.
   *
   * @return the voice's language, or null if no voice could be set
   */
  private @Nullable Locale attemptSetProfileVoice(VoiceProfile profile) {
    if (tts == null) {
      return null;
    }
    synchronized (ttsLock) {
      mLastUtteranceLocale = null;
      cachedTtsLocale = null;
      try {
        // Each step is tried in turn, since a voice the engine lists can still fail to be set,
        // and the engine would otherwise keep the voice it had, such as another profile's.
        Voice voice = findVoice(profile.voice());
        if (voice != null && tts.setVoice(voice) == TextToSpeech.SUCCESS) {
          LogUtils.i(TAG, "Voice profile voice: %s", voice.getName());
          clearUnsetProfileVoice();
          cachedTtsLocale = voice.getLocale();
          return cachedTtsLocale;
        }
        if (!profile.voice().isEmpty() && !profile.voice().equals(unsetProfileVoice)) {
          clearUnsetProfileVoice();
          unsetProfileVoice = profile.voice();
          scheduleProfileVoiceRetry();
        }
        if (!profile.language().isEmpty()) {
          Locale language = Locale.forLanguageTag(profile.language());
          if (!isNotAvailableStatus(tts.setLanguage(language))) {
            LogUtils.i(TAG, "Voice profile language: %s", language);
            cachedTtsLocale = language;
            return language;
          }
          LogUtils.w(TAG, "Voice profile language %s is not available", language);
        }
        if (profile.language().isEmpty() && failoverLocale != null
            && !isNotAvailableStatus(tts.setLanguage(failoverLocale))) {
          cachedTtsLocale = failoverLocale;
          return cachedTtsLocale;
        }
        Voice engineDefault = tts.getDefaultVoice();
        if (engineDefault != null && tts.setVoice(engineDefault) == TextToSpeech.SUCCESS) {
          LogUtils.i(TAG, "Voice profile voice: engine default %s", engineDefault.getName());
          cachedTtsLocale = engineDefault.getLocale();
          return cachedTtsLocale;
        }
      } catch (RuntimeException e) {
        // The engine may have stopped.
        LogUtils.e(TAG, "Failed to set the voice profile's voice: %s", e.toString());
      }
    }
    LogUtils.e(TAG, "No voice for voice profile %s", profile.name());
    return null;
  }

  /**
   * Returns the current engine's installed voice called {@code name}, or null if it has none. The
   * engine's voices are kept from the last time they were needed, as listing them is slow, and
   * listed again only if the voice isn't there, as it may have been installed since. A voice still
   * missing after that isn't looked for again until the engine changes. Call with {@link
   * #ttsLock}.
   */
  private @Nullable Voice findVoice(String name) {
    if (name.isEmpty() || name.equals(missingVoice)) {
      return null;
    }
    boolean listed = false;
    if (engineVoices == null) {
      engineVoices = tts.getVoices();
      listed = true;
    }
    Voice voice = findVoice(engineVoices, name);
    if (voice == null && !listed) {
      engineVoices = tts.getVoices();
      voice = findVoice(engineVoices, name);
    }
    if (voice == null) {
      LogUtils.w(TAG, "Voice %s is not installed", name);
      missingVoice = name;
    }
    return voice;
  }

  /** Returns the voice called {@code name} in {@code voices}, unless it needs downloading. */
  private static @Nullable Voice findVoice(@Nullable Set<Voice> voices, String name) {
    if (voices != null) {
      for (Voice voice : voices) {
        if (voice != null && name.equals(voice.getName())) {
          Set<String> features = voice.getFeatures();
          boolean installed =
              features == null
                  || !features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED);
          return installed ? voice : null;
        }
      }
    }
    return null;
  }

  private Locale getUsedLocale() {
    synchronized (ttsLock) {
      return cachedTtsLocale;
    }
  }

  private final PlaybackStateListener playbackStateListener =
      new PlaybackStateListener() {
        @Override
        public void onStateChanged(@Nullable String utteranceId, int state) {
          if ((state == SpeechCachePlayer.STATE_START)) {
            utteranceProgressCallback.onStart(utteranceId);
          } else if (state == SpeechCachePlayer.STATE_READY) {
            utteranceProgressCallback.onAudioCacheAvailable(utteranceId);
          } else if (state == SpeechCachePlayer.STATE_COMPLETED) {
            // Consume the speeches with queue_MODE_ADD.
            List<SpeakRequest> suspendQueueCopy = new ArrayList<>(suspendQueue);
            suspendQueue.clear();
            for (SpeakRequest speakRequest : suspendQueueCopy) {
              LogUtils.d(TAG, "consume suspend queue speakRequest= %s: ", speakRequest);
              mHandler.post(
                  () -> {
                    if (tts != null) {
                      attemptSetLanguage(speakRequest.locale);
                      // Q11a: the suspend queue re-speaks the whole utterance text, so
                      // this lookup is chunk 0; its original chunk index was not retained.
                      ttsSpeak(
                          speakRequest.text,
                          speakRequest.queueMode,
                          speakRequest.bundle,
                          speakRequest.utteranceId,
                          /* chunkIndex= */ 0);
                    }
                  });
            }
            mHandler.onUtteranceCompleted(utteranceId, /* success= */ true);
          } else if (state == SpeechCachePlayer.STATE_STOPPED) {
            mHandler.onUtteranceCompleted(utteranceId, /* success= */ false);
          }
        }
      };

  private final List<SpeakRequest> suspendQueue = Collections.synchronizedList(new ArrayList<>());

  /**
   * Speaks the text with cache if possible, otherwiase fallback to {@link
   * TextToSpeech#speak(CharSequence, int, Bundle, String)}} and drop the suspend queue if needed.
   * If the queue mode is {@link TextToSpeech#QUEUE_ADD} and the cache is speaking, the speech will
   * be added to the {@link #suspendQueue} and speaks until the cache is spoken completed.
   *
   * @param utteranceId the id to know status of the utterance when the callback is called.
   * @param text the text to speak
   * @param queueMode The queue mode to use.
   * @param locale the locale to use
   * @param bundle The bundle to use.
   * @return The result of speaking the text.
   */
  private int speakWithCacheOrTts(
      String utteranceId,
      CharSequence text,
      int queueMode,
      Locale locale,
      Bundle bundle,
      int firstChunkEnd) {
    if (heldUtteranceId != null) {
      if (resumeHeldSpeech(utteranceId, text)) {
        return TextToSpeech.SUCCESS;
      }
      // New speech ends a pause.
      dropHeldSpeech();
    }
    if (utteranceId != null) {
      utteranceTexts.put(utteranceId, text);
    }
    int globalStream = getSpeechAudioStream(context);
    SpeechCacheManager speechCacheManager =
        bundle.getInt(Engine.KEY_PARAM_STREAM, globalStream) == globalStream
            ? usableSpeechCache() : null;
    if (speechCacheManager == null) {
      return speakInChunks(text, queueMode, bundle, utteranceId, locale, firstChunkEnd);
    }

    if (speechCacheManager.isSpeaking()) {
      if (queueMode == TextToSpeech.QUEUE_ADD) {
        LogUtils.d(TAG, "speakWithCacheOrTts -- speaking cache, play %s later", utteranceId);
        SpeakRequest speakRequest = new SpeakRequest(locale, text, queueMode, bundle, utteranceId);
        suspendQueue.add(speakRequest);
        return TextToSpeech.SUCCESS;
      } else {
        LogUtils.d(
            TAG,
            "speaking cache, speak %s now and clean queue size %s: ",
            utteranceId,
            suspendQueue.size());
        notifyInterruptedForSuspendQueue();
        // speak next speech immediately
        if (speechCacheManager.speakWithSpeechCachePlayer(
            utteranceId, queueMode, text, bundle, playbackStateListener, locale)) {
          if (!unfinishedUtterances.isEmpty()) {
            unfinishedUtterances.clear();
            tts.speak("", SPEECH_FLUSH_ALL, null);
          }
          return TextToSpeech.SUCCESS;
        }
        LogUtils.d(TAG, "tts.speak, utteranceId =" + utteranceId);
        return speakInChunks(text, queueMode, bundle, utteranceId, locale, firstChunkEnd);
      }
    } else {
      if (speechCacheManager.speakWithSpeechCachePlayer(
          utteranceId, queueMode, text, bundle, playbackStateListener, locale)) {
        if (!unfinishedUtterances.isEmpty()) {
          unfinishedUtterances.clear();
          tts.speak("", SPEECH_FLUSH_ALL, null);
        }
        return TextToSpeech.SUCCESS;
      }
      LogUtils.d(TAG, "tts.speak, utteranceId =" + utteranceId);
      return speakInChunks(text, queueMode, bundle, utteranceId, locale, firstChunkEnd);
    }
  }

  /** Marks the utterance ID of one piece of a split utterance. */
  private static final String CHUNK_ID_SEPARATOR = "#chunk";

  /** One queued piece of a split utterance, by its own utterance ID. */
  private record SpeechChunk(String utteranceId, int offset, boolean first, boolean last) {}

  private static final int MAX_SPEECH_CHUNKS = 256;

  private final Map<String, SpeechChunk> speechChunks =
      Collections.synchronizedMap(
          new LinkedHashMap<String, SpeechChunk>(64, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, SpeechChunk> eldest) {
              return size() > MAX_SPEECH_CHUNKS;
            }
          });

  /** Estimates progress through speech from engines that report no word positions. */
  private final SpeechProgressEstimator progressEstimator = new SpeechProgressEstimator();

  /** The rate of the speech being sent, for {@link #progressEstimator}. */
  private volatile float requestRate = 1f;

  /**
   * Reports an estimate of how far the speaking utterance has got, as a word range, so that paused
   * speech resumes near where it stopped. Does nothing when the engine reports word positions
   * itself, or the speech was sent in pieces, which report their own progress. Call this on the
   * thread that handles utterance callbacks, just before saving the speech to resume.
   */
  public void reportEstimatedProgress() {
    String utteranceId = progressEstimator.currentUtteranceId();
    int offset = progressEstimator.estimateResumeOffset(SystemClock.uptimeMillis());
    // Held speech that resumed is reported from where it resumed, not the start of its text.
    @Nullable Integer resumedAt = utteranceId == null ? null : resumeOffsets.get(utteranceId);
    if (resumedAt != null) {
      offset -= resumedAt;
    }
    if (utteranceId != null && offset > 0) {
      handleUtteranceRangeStarted(utteranceId, offset, offset);
    }
  }

  private int speakInChunks(
      CharSequence text,
      int queueMode,
      Bundle bundle,
      String utteranceId,
      Locale locale,
      int firstChunkEnd) {
    List<Integer> starts =
        utteranceId == null
            ? Collections.singletonList(0)
            : speechChunkStarts(text, locale, firstChunkEnd);
    if (starts.size() <= 1) {
      if (utteranceId != null) {
        progressEstimator.onQueued(utteranceId, text, requestRate, ttsEngine);
      }
      return ttsSpeak(text, queueMode, bundle, utteranceId, /* chunkIndex= */ 0);
    }
    for (int i = 0; i < starts.size(); i++) {
      int start = starts.get(i);
      boolean last = i == starts.size() - 1;
      int end = last ? text.length() : starts.get(i + 1);
      String chunkId = utteranceId + CHUNK_ID_SEPARATOR + i;
      speechChunks.put(chunkId, new SpeechChunk(utteranceId, start, i == 0, last));
      int result =
          ttsSpeak(text.subSequence(start, end), i == 0 ? queueMode : QUEUE_ADD, bundle, chunkId, i);
      if (result != TextToSpeech.SUCCESS) {
        speechChunks.remove(chunkId);
        if (i == 0) {
          return result;
        }
        // Finish the utterance with the pieces that were queued.
        String previousId = utteranceId + CHUNK_ID_SEPARATOR + (i - 1);
        SpeechChunk previous = speechChunks.get(previousId);
        if (previous != null) {
          speechChunks.put(
              previousId, new SpeechChunk(utteranceId, previous.offset(), previous.first(), true));
        }
        break;
      }
    }
    LogUtils.d(TAG, "speakInChunks: %s in %d pieces", utteranceId, starts.size());
    return TextToSpeech.SUCCESS;
  }

  /**
   * Whether a changed preference key can change the engine, voice, locale, speech rate or
   * speech pitch, so prepared navigation speech made with the old settings must be dropped.
   * A null key means every preference may have changed. Any other key, such as the stopwatch
   * or selector state, leaves the prepared speech usable: it was synthesized for the same
   * voice at the same rate and pitch, and {@link NavigationPcmCache#prepare} also drops
   * prepared speech whose engine, voice or locale no longer matches.
   */
  static boolean isVoiceRelevantKey(@Nullable String key) {
    if (key == null) return true;
    if (PREF_TTS_ENGINE_KEY.equals(key)
        || PREF_SPEECH_RATE_KEY.equals(key)
        || PREF_SPEECH_RATE_SEEKBAR_KEY.equals(key)
        || PREF_SPEECH_PITCH_KEY.equals(key)
        || PREF_SPEECH_PITCH_SEEKBAR_KEY.equals(key)
        || PREF_SWITCH_LANGUAGES_KEY.equals(key)
        || PREF_SWITCH_DIALECTS_KEY.equals(key)
        || PREF_TALKBACK_PREFER_LOCALE_KEY.equals(key)) {
      return true;
    }
    if (key.startsWith(VoiceSwitching.SELECTED_PREFIX)) return true;
    if (key.startsWith("pref_speech_dictionary")) return true;
    return isVoiceRelevantProfileKey(key);
  }

  /**
   * Whether a voice profile key names a setting that can change the voice, language, rate or
   * pitch of the speech. Switching the profile in use, or the list it is chosen from, can
   * change the voice. Of one profile's settings, only its engine, language, voice, rate and
   * pitch change speech; its name, volume, phrases, equalizer and compressor settings do not.
   */
  private static boolean isVoiceRelevantProfileKey(String key) {
    if (key.equals(VoiceProfiles.PREF_ACTIVE) || key.equals(VoiceProfiles.PREF_IDS)) {
      return true;
    }
    if (!VoiceProfiles.isProfileKey(key)) return false;
    String field = key.substring(key.lastIndexOf('_') + 1);
    return field.equals(VoiceProfiles.ENGINE)
        || field.equals(VoiceProfiles.LANGUAGE)
        || field.equals(VoiceProfiles.VOICE)
        || field.equals(VoiceProfiles.RATE)
        || field.equals(VoiceProfiles.PITCH);
  }

  /**
   * Drops the prepared navigation speech when the changed preference can change the voice,
   * or shuts the navigation cache down when prepared speech is now disabled. A null key
   * means every preference may have changed. Unrelated preference writes, such as the
   * stopwatch or selector state, no longer drop speech prepared for the voice still in use.
   */
  public void refreshNavigationCache(@Nullable String key) {
    if (navigationPcmCache == null) return;
    if (!LatencyExperiments.preparePcm()) {
      navigationPcmCache.shutdown();
      navigationPcmCache = null;
      LatencyExperiments.setInputListener(null);
      return;
    }
    if (isVoiceRelevantKey(key)) {
      cachedTtsVoiceName = null;
      cachedTtsVoiceEngine = null;
      navigationPcmCache.invalidate();
    }
  }

  /** Drops the prepared navigation speech, whatever changed. */
  public void refreshNavigationCache() {
    refreshNavigationCache(null);
  }

  public void resetNavigationCacheStatistics() {
    if (navigationPcmCache != null) navigationPcmCache.resetStatistics();
  }

  public String navigationCacheSummary() {
    if (InternalAiTts.isAiEngine(ttsEngine)) {
      return "AI voice navigation preparation: " + LatencyExperiments.preparePcm();
    }
    String state = !LatencyExperiments.preparePcm() ? "disabled by settings"
        : lowLatencyPlayer() == null ? "requires local audio playback"
        : navigationPcmCache == null ? "waiting for eligible preparation" : "active";
    return "Navigation PCM availability: " + state + "\n"
        + (navigationPcmCache == null ? "Navigation PCM cache: inactive" : navigationPcmCache.summary());
  }

  void prepareNavigationPcm(CharSequence text, @Nullable Locale locale, float pitch,
      float rate, boolean absoluteRate, long preparationGeneration, boolean localOnly) {
    prepareNavigationPcm(text, locale, pitch, rate, absoluteRate, preparationGeneration, localOnly, false);
  }

  void prepareNavigationPcm(CharSequence text, @Nullable Locale locale, float pitch,
      float rate, boolean absoluteRate, long preparationGeneration, boolean localOnly, boolean adjacent) {
    prepareNavigationPcm(
        text, locale, pitch, rate, absoluteRate, preparationGeneration, localOnly, adjacent, false);
  }

  void prepareNavigationPcm(CharSequence text, @Nullable Locale locale, float pitch,
      float rate, boolean absoluteRate, long preparationGeneration, boolean localOnly,
      boolean adjacent, boolean urgent) {
    // Q11d: one counter (PREPARE_DROP_PCM_GATE) for every gate bail-out below. The
    // feature-off return is not counted: with preparation disabled nothing is dropped.
    // Performance.onPreparedSpeechWork is synchronized, so counting here — this runs on
    // the main thread — is thread-safe.
    if (!LatencyExperiments.preparePcm()) return;
    VoiceProfile activeProfile = VoiceProfiles.active();
    String activeEngine = activeProfile == null ? preferredTtsEngine : activeProfile.engine();
    if (InternalAiTts.isAiEngine(ttsEngine) || InternalAiTts.isAiEngine(activeEngine)) {
      if (!TextUtils.isEmpty(text) && LatencyExperiments.isCurrentPreparation(preparationGeneration)) {
        InternalAiTts.prepareReaderSpeech(context, text.toString(), preparationGeneration);
      }
      return;
    }
    if (!isReady() || tts == null
        || TextUtils.isEmpty(text) || ttsEngine == null) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_PCM_GATE);
      return;
    }
    if (text instanceof android.text.Spanned spanned
        && spanned.getSpans(0, text.length(), TtsSpan.class).length > 0) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_PCM_GATE);
      return;
    }
    LowLatencyAudio player = lowLatencyPlayer();
    if (player == null) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_PCM_GATE);
      return;
    }
    Locale spokenLocale = getUsedLocale();
    Locale requestedLocale = LanguageSwitch.localeToSpeak(locale);
    if (spokenLocale == null
        || (requestedLocale != null && !requestedLocale.equals(spokenLocale))) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_PCM_GATE);
      return;
    }
    if (navigationPcmCache == null) {
      navigationPcmCache = new NavigationPcmCache(context);
      LatencyExperiments.setInputListener(
          navigationPcmCache::onInput, navigationPcmCache::advanceGeneration);
    }
    Bundle params = new Bundle();
    params.putInt(SpeechParam.PITCH, (int) (pitch * defaultPitch * 100));
    params.putInt(SpeechParam.RATE, (int) ((absoluteRate ? rate : rate * defaultRate) * 100));
    params.putString(SpeechParam.FALLBACK_LOCALE, "true");
    int firstSeparatorEnd = 0;
    if (splitAtFirstSeparatorEnabled && text instanceof android.text.Spanned spanned) {
      int firstEnd = text.length();
      for (IdentifierSpan separator : spanned.getSpans(0, text.length(), IdentifierSpan.class)) {
        firstEnd = Math.min(firstEnd, spanned.getSpanEnd(separator));
      }
      if (firstEnd < text.length()) {
        firstSeparatorEnd = firstEnd;
      }
    }
    List<Integer> starts = speechChunkStarts(text, spokenLocale, firstSeparatorEnd);
    CharSequence first = starts.size() > 1 ? text.subSequence(0, starts.get(1)) : text;
    navigationPcmCache.prepare(
        tts, ttsEngine, first, spokenLocale, params, player.getSampleRate(), preparationGeneration,
        localOnly, adjacent, urgent);
  }

  private List<Integer> speechChunkStarts(
      CharSequence text, @Nullable Locale locale, int firstChunkEnd) {
    Locale chunkLocale = locale == null ? Locale.getDefault() : locale;
    if (firstChunkEnd > 0) {
      return SpeechChunker.chunkStartsFromFirstCut(text, chunkLocale, firstChunkEnd, false);
    }
    if (text.length() > NavigationPcmCache.MAX_PREFETCH_TEXT_CHARS) {
      return SpeechChunker.firstSplitForLongText(
          text, chunkLocale, NavigationPcmCache.MAX_PREFETCH_TEXT_CHARS);
    }
    return Collections.singletonList(0);
  }

  /**
   * Speaks text with the engine, through {@link LowLatencyAudio} if the setting is on and it can.
   * Then the engine synthesizes the speech and Meridian plays it, so that it reaches the speaker
   * sooner than the engine's own playback.
   */
  private boolean hasActiveLowLatencyStream() {
    for (LowLatencyAudio.SpeechStream s : lowLatencyStreams.values()) {
      if (!s.isFinished()) {
        return true;
      }
    }
    return false;
  }

  private int ttsSpeak(
      CharSequence text, int queueMode, Bundle bundle, @Nullable String utteranceId,
      int chunkIndex) {
    long generation = chunkIndex == 0 ? speechGeneration.incrementAndGet() : speechGeneration.get();
    NavigationPcmCache cache = navigationPcmCache;
    if (cache != null) {
      cache.onForegroundSpeech(utteranceId);
    }
    int requestedStream = bundle.getInt(Engine.KEY_PARAM_STREAM, getSpeechAudioStream(context));
    float requestedGain = floatParam(bundle, SpeechParam.VOLUME, 1f);
    @Nullable LowLatencyAudio player =
        lowLatencyPlayer(requestedGain > 1f || !lowLatencyRequests.isEmpty(), requestedStream);
    if (player == null || utteranceId == null || TextUtils.isEmpty(text)) {
      if (queueMode != QUEUE_ADD) {
        stopLowLatencySpeech();
      }
      return speakWithDirectOutput(text, queueMode, bundle, utteranceId);
    }
    boolean pcmCacheEligible =
        requestedStream == getSpeechAudioStream(context)
            && equalizerGains == null
            && compressorSettings == null
            && ttsEngine != null
            && LatencyExperiments.preparePcm()
            && (!(text instanceof android.text.Spanned spanned)
                || spanned.getSpans(0, text.length(), TtsSpan.class).length == 0);
    if (pcmCacheEligible && cache == null) {
      cache = new NavigationPcmCache(context);
      navigationPcmCache = cache;
      LatencyExperiments.setInputListener(cache::onInput, cache::advanceGeneration);
      cache.onForegroundSpeech(utteranceId);
    }
    NavigationPcmCache.@Nullable Playback saved = null;
    @Nullable String cacheVoiceName = null;
    @Nullable Locale cacheLocale = null;
    if (pcmCacheEligible && cache != null) {
      cacheLocale = getUsedLocale();
      if (Objects.equals(cachedTtsVoiceEngine, ttsEngine) && cachedTtsVoiceName != null) {
        cacheVoiceName = cachedTtsVoiceName;
      } else {
        try {
          Voice currentVoice = tts != null ? tts.getVoice() : null;
          if (currentVoice != null) {
            cacheVoiceName = currentVoice.getName();
            cachedTtsVoiceEngine = ttsEngine;
            cachedTtsVoiceName = cacheVoiceName;
          }
        } catch (RuntimeException ignored) {
        }
      }
      // An unnamed voice must not reuse another profile's prepared speech.
      float[] prepared = cacheVoiceName == null ? null : cache.find(
          text, ttsEngine, cacheLocale, bundle, player.getSampleRate(), chunkIndex, cacheVoiceName);
      if (cacheVoiceName != null && cacheLocale != null && chunkIndex == 0 && requestedGain > 0f) {
        saved = cache.playback(text, ttsEngine, cacheLocale, bundle, player.getSampleRate(), cacheVoiceName, prepared);
      }
      Performance.getInstance().onNavigationPcmCacheResult(utteranceId, prepared != null);
      if (prepared != null) {
        if (queueMode != QUEUE_ADD) {
          if (hasActiveLowLatencyStream() || !unfinishedUtterances.isEmpty()) {
            BatteryUsageTracker.onTtsInterrupted();
          }
          LowLatencyAudio.stopAllStreams();
        }
        LowLatencyAudio.@Nullable SpeechStream stream = player.openStream(utteranceId,
            floatParam(bundle, SpeechParam.VOLUME, 1f),
            floatParam(bundle, Engine.KEY_PARAM_PAN, 0f), null, null, lowLatencyListener);
        if (stream == null) {
          watchForEngineHang(queueMode, utteranceId);
          return speakWithDirectOutput(text, queueMode, bundle, utteranceId);
        }
        logSpeechOutput(requestedStream, requestedGain, requestedGain, true);
        BatteryUsageTracker.onTtsCacheHitReclassify();
        lowLatencyStreams.put(utteranceId, stream);
        lowLatencyRequests.put(utteranceId, new LowLatencyRequest(text, bundle, generation, saved));
        Performance.getInstance().onFeedbackAudioAvailable(utteranceId, SystemClock.uptimeMillis());
        Performance.getInstance().onFeedbackOutput(utteranceId, true);
        preparedAudioUtterances.add(utteranceId);
        stream.writePrepared(prepared);
        cache.onForegroundAudio(utteranceId);
        if (queueMode != QUEUE_ADD && !unfinishedUtterances.isEmpty()) {
          unfinishedUtterances.clear();
          tts.speak("", SPEECH_FLUSH_ALL, null, null);
        }
        return TextToSpeech.SUCCESS;
      }
    }
    watchForEngineHang(queueMode, utteranceId);
    if (queueMode != QUEUE_ADD) {
      if (hasActiveLowLatencyStream() || !unfinishedUtterances.isEmpty()) {
        BatteryUsageTracker.onTtsInterrupted();
      }
      // The engine flushes its own queue for this queue mode. Every player, since the player for
      // speech changes with the speech volume setting.
      LowLatencyAudio.stopAllStreams();
    }
    int captureLimitFloats = 0;
    kotlin.jvm.functions.Function1<float[], kotlin.Unit> onCaptured = null;
    if (pcmCacheEligible
        && cache != null
        && cacheLocale != null
        && cacheVoiceName != null
        && text.length() <= NavigationPcmCache.MAX_PASSIVE_CAPTURE_TEXT_CHARS) {
      final NavigationPcmCache targetCache = cache;
      final long capturedConfig = targetCache.captureConfiguration();
      final String capturedText = text.toString();
      final String capturedEngine = ttsEngine;
      final Locale capturedLocale = cacheLocale;
      final Bundle capturedParams = new Bundle(bundle);
      final int capturedRate = player.getSampleRate();
      final @Nullable String capturedVoice = cacheVoiceName;
      captureLimitFloats = capturedRate * 2 * 8;
      onCaptured = pcm -> {
        targetCache.putCaptured(
            capturedText,
            capturedEngine,
            capturedLocale,
            capturedParams,
            capturedRate,
            pcm,
            capturedVoice,
            capturedConfig);
        return kotlin.Unit.INSTANCE;
      };
    }
    LowLatencyAudio.@Nullable SpeechStream stream =
        player.openStream(
            utteranceId,
            floatParam(bundle, SpeechParam.VOLUME, 1f),
            floatParam(bundle, Engine.KEY_PARAM_PAN, 0f),
            equalizerGains,
            compressorSettings,
            lowLatencyListener,
            captureLimitFloats,
            onCaptured);
    if (stream == null) {
      return speakWithDirectOutput(text, queueMode, bundle, utteranceId);
    }
    logSpeechOutput(requestedStream, requestedGain, requestedGain, true);
    lowLatencyStreams.put(utteranceId, stream);
    lowLatencyRequests.put(utteranceId, new LowLatencyRequest(text, bundle, generation, saved));
    // A flush makes the engine drop queued pieces without a callback, so their finished streams
    // would stay. They are kept for a while, so that late callbacks are still ignored.
    if (lowLatencyStreams.size() > MAX_LOW_LATENCY_STREAMS) {
      lowLatencyStreams.entrySet().removeIf(
          entry -> {
            if (!entry.getValue().isFinished()) {
              return false;
            }
            lowLatencyRequests.remove(entry.getKey());
            return true;
          });
    }
    // The engine speaks as usual but at no volume, and Meridian plays the copy of its audio that
    // Android gives it. As the engine is still playing audio, Android and phone makers' battery
    // savers keep it running, which they do not do for an engine only making audio for an app.
    Bundle silent = new Bundle(bundle);
    silent.putFloat(SpeechParam.VOLUME, 0f);
    int result = tts.speak(text, queueMode, silent, utteranceId);
    if (result != TextToSpeech.SUCCESS) {
      stream.discard();
      lowLatencyStreams.remove(utteranceId);
      lowLatencyRequests.remove(utteranceId);
      return speakWithDirectOutput(text, queueMode, bundle, utteranceId);
    }
    return result;
  }

  private int speakWithDirectOutput(
      CharSequence text, int queueMode, Bundle params, @Nullable String utteranceId) {
    float requestedGain = floatParam(params, SpeechParam.VOLUME, 1f);
    float directGain = Math.max(0f, Math.min(1f, requestedGain));
    int stream = params.getInt(Engine.KEY_PARAM_STREAM, getSpeechAudioStream(context));
    logSpeechOutput(stream, requestedGain, directGain, false);
    Bundle direct = new Bundle(params);
    direct.putFloat(SpeechParam.VOLUME, directGain);
    return speakOnRequestedStream(text, queueMode, direct, utteranceId);
  }

  private void logSpeechOutput(int stream, float requested, float applied, boolean pcm) {
    if (!LogUtils.shouldLog(Log.DEBUG)) return;
    int level = -1;
    try {
      level = audioManager.getStreamVolume(stream);
    } catch (RuntimeException ignored) {
    }
    String reason = pcm ? "pcm" : LowLatencyAudio.isMicrophoneInUse() ? "recording"
        : isLowLatencyOffForCurrentEngine() ? "engine_cooldown"
        : "engine_or_pcm_unavailable";
    SpeechOutput output = new SpeechOutput(stream, level, requested, applied, pcm, reason,
        equalizerGains != null, compressorSettings != null);
    if (output.equals(lastLoggedSpeechOutput)) return;
    lastLoggedSpeechOutput = output;
    LogUtils.d(TAG,
        "Speech output=%s stream=%d level=%d gain=%s applied=%s reason=%s equalizer=%b compressor=%b",
        pcm ? "PCM" : "direct", stream, level, requested, applied, reason,
        pcm && equalizerGains != null, pcm && compressorSettings != null);
  }

  private void registerAudioModeListener() {
    if (audioManager == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
      return;
    }
    try {
      AudioManager.OnModeChangedListener listener = mode -> lastAudioMode = mode;
      audioManager.addOnModeChangedListener(Runnable::run, listener);
      audioModeChangedListener = listener;
      audioModeListenerRegistered = true;
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "Cannot register audio mode listener: %s", e);
    }
  }

  private void unregisterAudioModeListener() {
    if (audioManager == null
        || audioModeChangedListener == null
        || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
      return;
    }
    try {
      audioManager.removeOnModeChangedListener(
          (AudioManager.OnModeChangedListener) audioModeChangedListener);
    } catch (RuntimeException ignored) {
    } finally {
      audioModeChangedListener = null;
      audioModeListenerRegistered = false;
    }
  }

  /** Returns the cached audio mode on API 31+ to avoid blocking the main thread on Binder IPC. */
  private int getCachedAudioMode() {
    if (audioModeListenerRegistered) {
      return lastAudioMode;
    }
    return audioManager == null ? AudioManager.MODE_NORMAL : audioManager.getMode();
  }

  /** Whether a phone or voice call has the audio mode. */
  private boolean inCall() {
    int mode = getCachedAudioMode();
    return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION;
  }

  /** The player for speech, or null if speech should play the usual way. */
  private @Nullable LowLatencyAudio lowLatencyPlayer() {
    return lowLatencyPlayer(false, getSpeechAudioStream(context));
  }

  private @Nullable LowLatencyAudio lowLatencyPlayer(boolean amplify, int stream) {
    if ((!lowLatencyAudio && !(amplify && speechAmplificationAllowed))
        || LowLatencyAudio.isMicrophoneInUse()
        || android.os.Build.VERSION.SDK_INT
            < (amplify ? android.os.Build.VERSION_CODES.O : android.os.Build.VERSION_CODES.R)
        || isEngineLowLatencyBlocked(ttsEngine, SystemClock.uptimeMillis())) {
      return null;
    }
    return LowLatencyAudio.get(context, speechAttributes(stream));
  }

  private int speakOnRequestedStream(
      CharSequence text, int queueMode, Bundle params, @Nullable String utteranceId) {
    synchronized (ttsLock) {
      int globalStream = getSpeechAudioStream(context);
      int stream = params.getInt(Engine.KEY_PARAM_STREAM, globalStream);
      if (stream == globalStream) {
        return tts.speak(text, queueMode, params, utteranceId);
      }
      tts.setAudioAttributes(speechAttributes(stream));
      try {
        return tts.speak(text, queueMode, params, utteranceId);
      } finally {
        applyAudioAttributes();
      }
    }
  }

  private static AudioAttributes speechAttributes(int stream) {
    return new AudioAttributes.Builder()
        .setUsage(audioUsageForStream(stream))
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build();
  }

  /** Reads a number parameter, which can be a float or a string. */
  private static float floatParam(Bundle bundle, String key, float defaultValue) {
    Object value = bundle.get(key);
    if (value instanceof Number number) {
      return number.floatValue();
    }
    if (value instanceof String string) {
      try {
        return Float.parseFloat(string);
      } catch (NumberFormatException e) {
        return defaultValue;
      }
    }
    return defaultValue;
  }

  /**
   * Holds the low-latency speech playing now, and returns whether there was any. Speech that is
   * held already stays held.
   */
  private boolean holdLowLatencySpeech() {
    if (heldUtteranceId != null) {
      return true;
    }
    if (lowLatencyStreams.isEmpty() && lowLatencyRequests.isEmpty()) {
      return false;
    }
    // Whichever player has the speech, since the player for speech changes with the speech volume
    // setting. Got without making a player.
    @Nullable LowLatencyAudio player = null;
    @Nullable String head = null;
    for (LowLatencyAudio candidate : LowLatencyAudio.players()) {
      head = candidate.hold();
      if (head != null) {
        player = candidate;
        break;
      }
    }
    if (player == null || head == null) {
      return false;
    }
    heldPlayer = player;
    heldSinceMs = SystemClock.uptimeMillis();
    heldUtteranceId = parentUtteranceId(head);
    mHandler.removeCallbacks(dropHeldSpeech);
    mHandler.postDelayed(dropHeldSpeech, HELD_SPEECH_TIMEOUT_MS);
    LogUtils.d(TAG, "Holding speech of %s", heldUtteranceId);
    return true;
  }

  boolean holdLocalSpeechForTouch() {
    return heldUtteranceId == null && holdLowLatencySpeech();
  }

  /**
   * Keeps held speech held until speech resumes, for the pause gesture, and returns whether there is
   * any.
   */
  public boolean keepHeldSpeech() {
    mHandler.removeCallbacks(dropHeldSpeech);
    return heldUtteranceId != null;
  }

  /**
   * Carries on held speech from exactly where it stopped, if {@code utteranceId} is the held
   * utterance and {@code text} is the rest of its text, as Meridian resumes it. Returns whether it
   * did.
   */
  private boolean resumeHeldSpeech(@Nullable String utteranceId, CharSequence text) {
    @Nullable String held = heldUtteranceId;
    @Nullable CharSequence fullText = held == null ? null : utteranceTexts.get(held);
    if (held == null
        || !held.equals(utteranceId)
        || fullText == null
        || !fullText.toString().endsWith(text.toString())) {
      return false;
    }
    int offset = fullText.length() - text.length();
    // Word positions are reported from the start of the rest of the text, which Meridian now holds.
    // Pieces are already moved by the offset of any earlier resume.
    @Nullable Integer earlier = resumeOffsets.put(held, offset);
    int moved = offset - (earlier == null ? 0 : earlier);
    synchronized (speechChunks) {
      for (Map.Entry<String, SpeechChunk> entry : speechChunks.entrySet()) {
        SpeechChunk chunk = entry.getValue();
        if (held.equals(chunk.utteranceId())) {
          entry.setValue(
              new SpeechChunk(held, chunk.offset() - moved, chunk.first(), chunk.last()));
        }
      }
    }
    // The pause is not speaking time, for the speed learned from this utterance.
    progressEstimator.onPaused(held, SystemClock.uptimeMillis() - heldSinceMs);
    mHandler.removeCallbacks(dropHeldSpeech);
    heldUtteranceId = null;
    @Nullable LowLatencyAudio player = heldPlayer;
    heldPlayer = null;
    if (player != null) {
      player.resume();
    }
    LogUtils.d(TAG, "Resuming held speech of %s from %d", held, offset);
    return true;
  }

  /** Drops held speech, and stops the engine making the rest of it. */
  private void dropHeldSpeech() {
    mHandler.removeCallbacks(dropHeldSpeech);
    if (heldUtteranceId == null) {
      return;
    }
    LogUtils.d(TAG, "Dropping held speech of %s", heldUtteranceId);
    heldUtteranceId = null;
    @Nullable LowLatencyAudio player = heldPlayer;
    heldPlayer = null;
    if (player != null) {
      // Stopping its streams ends the hold, even if the player for speech has changed since.
      player.stopStreams();
    }
    stopLowLatencySpeech();
    try {
      // Stopping rather than speaking nothing, which would queue ahead of new speech.
      tts.stop();
      unfinishedUtterances.clear();
    } catch (Exception e) {
      // Not speaking.
    }
  }

  private static String parentUtteranceId(String utteranceId) {
    int separator = utteranceId.indexOf(CHUNK_ID_SEPARATOR);
    return separator < 0 ? utteranceId : utteranceId.substring(0, separator);
  }

  /**
   * Speaks the usual way from now on, rather than through {@link LowLatencyAudio}, until the
   * setting is read again.
   */
  public void speakWithoutLowLatencyAudio() {
    speechAmplificationAllowed = false;
    if (lowLatencyAudio || !lowLatencyStreams.isEmpty() || !lowLatencyRequests.isEmpty()) {
      lowLatencyAudio = false;
      turnOffLowLatencyAudio();
    }
  }

  /** Stops the speech playing through {@link LowLatencyAudio}. */
  private void stopLowLatencySpeech() {
    // Speech the engine has finished making may still be playing, until it reports finishing.
    // Every player, since the player for speech changes with the speech volume setting.
    if (!lowLatencyStreams.isEmpty() || !lowLatencyRequests.isEmpty()) {
      LowLatencyAudio.stopAllStreams();
    }
  }

  /**
   * Stops low-latency speech and frees the players, for when the setting is turned off. Speech
   * playing reports that it stopped. Its streams stay in {@link #lowLatencyStreams}, finished, so
   * that the engine's own callbacks for it are ignored rather than reported a second time.
   */
  private void turnOffLowLatencyAudio() {
    dropHeldSpeech();
    unfinishedUtterances.clear();
    boolean speaking = !lowLatencyStreams.isEmpty();
    LowLatencyAudio.shutdownAll();
    if (speaking && tts != null) {
      try {
        // The engine is still making that speech, at no volume.
        tts.stop();
      } catch (Exception e) {
        // Not speaking.
      }
    }
  }

  /**
   * Stops all low-latency speech and frees the players, for when the engine goes away. Speech that
   * was waiting on the engine must not block the next.
   */
  private void releaseLowLatencyAudio() {
    speechGeneration.incrementAndGet();
    mHandler.removeCallbacks(dropHeldSpeech);
    heldUtteranceId = null;
    heldPlayer = null;
    lowLatencyStreams.clear();
    preparedAudioUtterances.clear();
    lowLatencyRequests.clear();
    startedLowLatencyUtterances.clear();
    respokenUtterances.clear();
    unfinishedUtterances.clear();
    LowLatencyAudio.shutdownAll();
  }

  /** Utterances whose low-latency stream has already started playing audio to the user. */
  private final Set<String> startedLowLatencyUtterances =
      java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());

  /** How many utterances in a row have ended without the engine giving them audio. */
  private int noAudioInARow = 0;

  /** How many utterances in a row without audio mean that the engine plays its own audio. */
  private static final int NO_AUDIO_IN_A_ROW_LIMIT = 3;

  /** Reports the progress of low-latency speech as it plays, as the engine would. */
  private final LowLatencyAudio.StreamListener lowLatencyListener =
      new LowLatencyAudio.StreamListener() {
        @Override
        public void onAudioSubmitted(String id, long uptimeMs) {
          recordPlaybackStart(id, uptimeMs, true);
          LowLatencyRequest request = lowLatencyRequests.get(id);
          if (request != null && request.saved() != null) request.saved().submitted();
        }

        @Override
        public void onStarted(String id) {
          noAudioInARow = 0;
          String currentEngine = ttsEngine;
          if (currentEngine != null) {
            engineLowLatencyStrikes.remove(currentEngine);
            engineLowLatencyCooldownUntilMs.remove(currentEngine);
          }
          startedLowLatencyUtterances.add(id);
          utteranceProgressCallback.onStart(id);
        }

        @Override
        public void onRange(String id, int start, int end) {
          // Pieces of a split utterance have their starts moved instead.
          @Nullable Integer offset = id.contains(CHUNK_ID_SEPARATOR) ? null : resumeOffsets.get(id);
          if (offset != null) {
            start -= offset;
            end -= offset;
            if (end < 0) {
              return;
            }
          }
          utteranceProgressCallback.onRangeStart(id, start, end, /* frame= */ 0);
        }

        @Override
        public void onFinished(String id, boolean completed) {
          startedLowLatencyUtterances.remove(id);
          if (preparedAudioUtterances.remove(id)) lowLatencyStreams.remove(id);
          lowLatencyRequests.remove(id);
          if (completed) {
            utteranceProgressCallback.onDone(id);
          } else {
            utteranceProgressCallback.onStop(id, /* interrupted= */ true);
          }
        }

        @Override
        public void onSilent(String id) {
          // The engine applied the zero volume to its audio itself. Say it the usual way, and
          // speak the usual way with this engine from now on.
          mHandler.post(
              () -> {
                LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(id);
                speakAgainWithoutLowLatency(id, stream, /* engineAtFault= */ true);
              });
        }

        @Override
        public void onHoldFull(String id) {
          // The pause went on too long to keep all the speech. Resuming says it the usual way.
          mHandler.post(FailoverTextToSpeech.this::dropHeldSpeech);
        }

        @Override
        public void onStalled(String id) {
          boolean alreadyStarted = startedLowLatencyUtterances.remove(id);
          if (alreadyStarted) {
            // Audio already played to the user before stalling mid-utterance; complete cleanly
            // instead of restarting the entire paragraph from the beginning.
            mHandler.post(
                () -> {
                  lowLatencyStreams.remove(id);
                  preparedAudioUtterances.remove(id);
                  lowLatencyRequests.remove(id);
                  LogUtils.w(
                      TAG,
                      "Low-latency stream %s stalled after speech started; completing without repeating",
                      id);
                  utteranceProgressCallback.onDone(id);
                });
            return;
          }
          // Say it the usual way. Only an engine that is idle and still sends nothing is at
          // fault: one saying another app's speech, which shares it, or speech still ahead in its
          // queue, just hasn't come to this yet, and low latency stays on for it.
          mHandler.post(
              () ->
                  speakAgainWithoutLowLatency(
                      id, /* stream= */ null, /* engineAtFault= */ Boolean.FALSE.equals(engineSpeakingStatus())));
        }

        @Override
        public void onPlayerFailed(String id) {
          // Say it the usual way. The player is not used again until it is made again, but the
          // engine is not at fault, so a new player may use low latency with it.
          mHandler.post(
              () ->
                  speakAgainWithoutLowLatency(id, /* stream= */ null, /* engineAtFault= */ false));
        }

        @Override
        public void onNoAudio(String id) {
          // The engine may play its own audio rather than give it to Meridian, so it was heard
          // already. But an utterance with nothing to say (such as a pause or bare punctuation) has
          // no audio either, so ignore non-alphanumeric utterances and only count real silent ones.
          startedLowLatencyUtterances.remove(id);
          @Nullable LowLatencyRequest request = lowLatencyRequests.remove(id);
          if (request == null || hasSpeakableContent(request.text())) {
            noAudioInARow++;
            if (noAudioInARow >= NO_AUDIO_IN_A_ROW_LIMIT) {
              noAudioInARow = 0;
              stopUsingLowLatencyAudio("no audio " + NO_AUDIO_IN_A_ROW_LIMIT + " times in a row");
            }
          }
          utteranceProgressCallback.onDone(id);
        }
      };

  /** Tracks {@code utteranceId} as in flight for the current engine. */
  private void watchForEngineHang(int queueMode, @Nullable String utteranceId) {
    if (utteranceId == null) {
      return;
    }
    if (queueMode != QUEUE_ADD) {
      // The engine may never report on the speech this flushes.
      unfinishedUtterances.clear();
    }
    unfinishedUtterances.add(utteranceId);
  }
  private static final ThreadPoolExecutor ENGINE_PROBES =
      new ThreadPoolExecutor(0, 4, 10, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
        Thread thread = new Thread(runnable, "MeridianTtsProbe");
        thread.setDaemon(true);
        return thread;
      });
  private @Nullable FutureTask<Boolean> engineProbe;
  private @Nullable TextToSpeech probedEngine;
  private long engineProbeStartedAtMs = 0L;

  private @Nullable Boolean engineSpeakingStatus() {
    TextToSpeech engine = tts;
    if (engine == null) return false;
    long now = SystemClock.uptimeMillis();
    if (engine != probedEngine || engineProbe == null) {
      FutureTask<Boolean> probe = new FutureTask<>(engine::isSpeaking);
      try {
        ENGINE_PROBES.execute(probe);
      } catch (java.util.concurrent.RejectedExecutionException e) {
        return null;
      }
      engineProbe = probe;
      probedEngine = engine;
      engineProbeStartedAtMs = now;
      return null;
    }
    if (!engineProbe.isDone()) {
      if (now - engineProbeStartedAtMs >= ENGINE_PROBE_TIMEOUT_MS) {
        engineProbe.cancel(/* mayInterruptIfRunning= */ true);
        engineProbe = null;
        return false;
      }
      return null;
    }
    try {
      return engineProbe.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    } catch (java.util.concurrent.ExecutionException e) {
      return null;
    } finally {
      engineProbe = null;
    }
  }

  /** Notes that the engine reported progress or completion for {@code utteranceId}. */
  private void engineResponded(String utteranceId, boolean finished) {
    if (finished) {
      unfinishedUtterances.remove(utteranceId);
    }
  }

  void stopUsingLowLatencyAudio(String reason) {
    stopUsingLowLatencyAudioAt(ttsEngine, reason, SystemClock.uptimeMillis());
  }

  void stopUsingLowLatencyAudioAt(@Nullable String engine, String reason, long nowMs) {
    lowLatencyOffReason = reason;
    if (engine != null) {
      int step =
          engineLowLatencyStrikes.merge(
              engine, 1, (old, delta) -> Math.min(old + delta, MAX_COOLDOWN_STEP));
      long cooldownMs = computeLowLatencyCooldownMs(step);
      engineLowLatencyCooldownUntilMs.put(engine, nowMs + cooldownMs);
      LogUtils.w(
          TAG,
          "Low-latency playback paused for %s for %d ms (step %d): %s",
          engine,
          cooldownMs,
          step,
          reason);
    } else {
      LogUtils.e(TAG, "Low-latency playback off: %s", reason);
    }
  }

  /**
   * Says a low-latency utterance that failed again the usual way. If {@code engineAtFault}, the
   * engine speaks the usual way from now on.
   */
  private void speakAgainWithoutLowLatency(
      String utteranceId, LowLatencyAudio.@Nullable SpeechStream stream, boolean engineAtFault) {
    // A stream that stalled has left its player already.
    if (stream != null) {
      stream.discard();
    }
    startedLowLatencyUtterances.remove(utteranceId);
    lowLatencyStreams.remove(utteranceId);
    preparedAudioUtterances.remove(utteranceId);
    @Nullable LowLatencyRequest request = lowLatencyRequests.remove(utteranceId);
    if (request == null || tts == null || request.generation() != speechGeneration.get()) {
      utteranceProgressCallback.onError(utteranceId);
      return;
    }
    if (engineAtFault) {
      stopUsingLowLatencyAudio(stream == null ? "no audio in time" : "engine error");
    } else if (LowLatencyAudio.isMicrophoneInUse()) {
      LogUtils.i(TAG, "Speech %s switched to the engine while the microphone is active", utteranceId);
    } else {
      LogUtils.e(TAG, "Low-latency player failed, so %s is said the usual way", utteranceId);
    }
    respokenUtterances.add(utteranceId);
    mHandler.post(
        () -> {
          if (tts == null || request.generation() != speechGeneration.get()) {
            respokenUtterances.remove(utteranceId);
            utteranceProgressCallback.onError(utteranceId);
            return;
          }
          // The silent first try may still be in the engine, which would hold up the second try
          // for as long as it takes. Stop it, unless other speech waits in the engine too, which
          // stopping would lose.
          boolean onlyThis =
              unfinishedUtterances.isEmpty()
                  || (unfinishedUtterances.size() == 1
                      && unfinishedUtterances.contains(utteranceId));
          if (onlyThis) {
            tts.stop();
          }
          String retryId = RESPOKEN_ID_PREFIX + utteranceId;
          watchForEngineHang(QUEUE_ADD, retryId);
          if (speakWithDirectOutput(request.text(), QUEUE_ADD, request.bundle(), retryId)
              != TextToSpeech.SUCCESS) {
            lowLatencyRouter.onError(retryId);
          }
        });
  }

  /** Whether {@code utteranceId} is the silent first try of an utterance said again. */
  private boolean isRespokenFirstTry(@Nullable String utteranceId) {
    return utteranceId != null && respokenUtterances.contains(utteranceId);
  }

  /**
   * Returns the ID to report the engine's callback for {@code utteranceId} under: the utterance's
   * own ID for its second try, said the usual way. See {@link #respokenUtterances}.
   */
  private @Nullable String reportedId(@Nullable String utteranceId, boolean finished) {
    if (utteranceId == null || !utteranceId.startsWith(RESPOKEN_ID_PREFIX)) {
      return utteranceId;
    }
    String original = utteranceId.substring(RESPOKEN_ID_PREFIX.length());
    if (finished) {
      respokenUtterances.remove(original);
    }
    return original;
  }

  /**
   * Sends the engine's callbacks for low-latency utterances to their streams, and the rest to
   * {@link #utteranceProgressCallback}.
   */
  private final UtteranceProgressListener lowLatencyRouter =
      new UtteranceProgressListener() {
        @Override
        public void onStart(String utteranceId) {
          engineResponded(utteranceId, /* finished= */ false);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ false);
          if (!lowLatencyStreams.containsKey(utteranceId)) {
            recordPlaybackStart(reported, SystemClock.uptimeMillis(), false);
            utteranceProgressCallback.onStart(reported);
          }
        }

        @Override
        public void onBeginSynthesis(
            String utteranceId, int sampleRateInHz, int audioFormat, int channelCount) {
          engineResponded(utteranceId, /* finished= */ false);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          assistantSampleRate =
              audioFormat == android.media.AudioFormat.ENCODING_PCM_16BIT && channelCount == 1
                  ? sampleRateInHz : 0;
          String reported = reportedId(utteranceId, /* finished= */ false);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null) {
            stream.begin(sampleRateInHz, audioFormat, channelCount);
            LowLatencyRequest request = lowLatencyRequests.get(utteranceId);
            if (request != null && request.saved() != null) {
              request.saved().begin(sampleRateInHz, audioFormat, channelCount);
            }
          } else {
            utteranceProgressCallback.onBeginSynthesis(
                reported, sampleRateInHz, audioFormat, channelCount);
          }
        }

        @Override
        public void onAudioAvailable(String utteranceId, byte[] audio) {
          long availableAt = SystemClock.uptimeMillis();
          engineResponded(utteranceId, /* finished= */ false);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ false);
          PcmObserver observer = assistantPcm.get();
          if (observer != null && assistantSampleRate > 0 && audio.length > 0) {
            observer.render(assistantSampleRate, audio);
          }
          SpeechChunk timingChunk = toOriginal(reported);
          Performance.getInstance().onFeedbackAudioAvailable(
              timingChunk == null ? reported : timingChunk.utteranceId(), availableAt);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null) {
            stream.write(audio);
            LowLatencyRequest request = lowLatencyRequests.get(utteranceId);
            if (request != null && request.saved() != null) request.saved().append(audio);
            NavigationPcmCache cache = navigationPcmCache;
            if (cache != null && audio.length > 0) cache.onForegroundAudio(utteranceId);
          }
          utteranceProgressCallback.onAudioAvailable(reported, audio);
        }

        @Override
        public void onRangeStart(String utteranceId, int start, int end, int frame) {
          engineResponded(utteranceId, /* finished= */ false);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ false);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null) {
            stream.range(start, end, frame);
          } else {
            utteranceProgressCallback.onRangeStart(reported, start, end, frame);
          }
        }

        @Override
        public void onDone(String utteranceId) {
          engineResponded(utteranceId, /* finished= */ true);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ true);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.remove(utteranceId);
          if (stream != null) {
            LowLatencyRequest request = lowLatencyRequests.get(utteranceId);
            if (request != null && request.saved() != null) request.saved().finish();
            stream.end();
          } else {
            utteranceProgressCallback.onDone(reported);
          }
        }

        @Override
        public void onStop(String utteranceId, boolean interrupted) {
          engineResponded(utteranceId, /* finished= */ true);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ true);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.remove(utteranceId);
          if (stream != null) {
            stream.stop();
          } else {
            utteranceProgressCallback.onStop(reported, interrupted);
          }
        }

        @Override
        public void onError(String utteranceId) {
          engineResponded(utteranceId, /* finished= */ true);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ true);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.remove(utteranceId);
          if (stream != null) {
            // Not for speech that was stopped already, and reported so.
            if (!stream.isFinished()) {
              speakAgainWithoutLowLatency(utteranceId, stream, /* engineAtFault= */ true);
            }
          } else {
            utteranceProgressCallback.onError(reported);
          }
        }

        @Override
        public void onError(String utteranceId, int errorCode) {
          engineResponded(utteranceId, /* finished= */ true);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ true);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.remove(utteranceId);
          if (stream != null) {
            // Not for speech that was stopped already, and reported so.
            if (!stream.isFinished()) {
              speakAgainWithoutLowLatency(utteranceId, stream, /* engineAtFault= */ true);
            }
          } else {
            utteranceProgressCallback.onError(reported, errorCode);
          }
        }
      };

  private void recordPlaybackStart(String id, long uptimeMs, boolean audioSubmitted) {
    int separator = id.indexOf(CHUNK_ID_SEPARATOR);
    if (separator >= 0) {
      SpeechChunk chunk = speechChunks.get(id);
      if (chunk != null) {
        if (!chunk.first() || chunk.utteranceId() == null) return;
        id = chunk.utteranceId();
      } else {
        if (!id.substring(separator).equals(CHUNK_ID_SEPARATOR + "0")) return;
        id = id.substring(0, separator);
      }
    }
    Performance.getInstance().onFeedbackPlaybackStarted(id, uptimeMs, audioSubmitted);
  }

  /**
   * Returns the piece for a split utterance's progress callback, or {@code null} if {@code
   * utteranceId} is not a piece. A piece of an utterance that already ended, by a stop or an error
   * on another piece, returns a piece with a {@code null} utterance ID, and its callback is dropped.
   */
  private @Nullable SpeechChunk toOriginal(@Nullable String utteranceId) {
    if (utteranceId == null || !utteranceId.contains(CHUNK_ID_SEPARATOR)) {
      return null;
    }
    SpeechChunk chunk = speechChunks.get(utteranceId);
    return chunk != null ? chunk : new SpeechChunk(null, 0, false, false);
  }

  /** Forgets every piece of {@code utteranceId}, once it has ended. */
  private void forgetChunks(String utteranceId) {
    String prefix = utteranceId + CHUNK_ID_SEPARATOR;
    speechChunks.keySet().removeIf(id -> id.startsWith(prefix));
  }

  private void notifyInterruptedForSuspendQueue() {
    List<SpeakRequest> suspendQueueCopy = new ArrayList<>(suspendQueue);
    suspendQueue.clear();
    LogUtils.d(TAG, "notifyInterruptedForSuspendQueue suspendQueueCopy = %s", suspendQueueCopy);
    suspendQueueCopy.forEach(
        speakRequest -> utteranceProgressCallback.onStop(speakRequest.utteranceId, true));
  }

  /**
   * Flushes the TextToSpeech queue for fast speech queueing, needed only on Android M.
   * REFERTO
   */
  private void ensureQueueFlush() {
    if (BuildVersionUtils.isM()) {
      tts.speak("", TextToSpeech.QUEUE_FLUSH, null, null);
    }
  }

  /**
   * Stops starting another engine if {@code engine} is the one in use, such as when switching to a
   * profile with another engine and back before it has started. Otherwise that engine would take
   * over once it started.
   */
  private void cancelEngineSwitchAwayFrom(@Nullable String engine) {
    if (tempTts == null || engine == null || !engine.equals(ttsEngine)
        || engine.equals(tempTtsEngine)) {
      return;
    }
    LogUtils.i(TAG, "Not switching to TTS engine %s, staying with %s", tempTtsEngine, engine);
    TextToSpeechUtils.attemptTtsShutdown(tempTts);
    tempTts = null;
    tempTtsEngine = null;
    // Its start-up callback is ignored.
    tempTtsGeneration++;
  }

  /**
   * Try to switch the TTS engine.
   *
   * @param engine The package name of the desired TTS engine
   */
  private void setTtsEngine(String engine, boolean resetFailures) {
    if (resetFailures) {
      ttsFailures = 0;
    }

    TextToSpeechUtils.attemptTtsShutdown(tempTts);

    LogUtils.logWithLimit(
        TAG, Log.INFO, ttsFailures, MAX_LOG_MESSAGES, "Switching to TTS engine: %s", engine);

    final int generation = ++tempTtsGeneration;
    if (InternalAiTts.isAiEngine(engine)) {
      if (!UserManagerCompat.isUserUnlocked(context) || !InternalAiTts.isLicensed(context)) {
        String fallback = null;
        for (String candidate : installedTtsEngines) {
          if (candidate != null && !InternalAiTts.isAiEngine(candidate)) {
            fallback = candidate;
            break;
          }
        }
        if (fallback == null && systemTtsEngine != null && !InternalAiTts.isAiEngine(systemTtsEngine)) {
          fallback = systemTtsEngine;
        }
        if (fallback != null) {
          LogUtils.w(TAG, "AI TTS unlicensed; falling back to %s", fallback);
          setTtsEngine(fallback, false);
        }
        return;
      }
      InternalAiTts.ensureTtsModelDownloading(context);
      tempTts = null;
      tempTtsEngine = null;
      tempTtsForVoiceProfile = false;
      final boolean wasSwitching = (tts != null || ttsEngine != null);
      if (ttsEngine != null && !ttsEngine.equals(engine)) {
        previousEngine = ttsEngine;
      }
      if (tts != null) {
        TextToSpeechUtils.attemptTtsShutdown(tts);
        tts = null;
      }
      ttsEngine = InternalAiTts.ENGINE_ID;
      synchronized (ttsLock) {
        Locale viLocale = new Locale("vi", "VN");
        cachedTtsLocale = viLocale;
        mLastUtteranceLocale = null;
        engineVoices = new java.util.HashSet<>(InternalAiTts.getVoices(context));
        missingVoice = null;
        LanguageSwitch.setVoiceLanguage(viLocale);
      }
      mHandler.post(() -> {
        for (FailoverTtsListener listener : listeners) {
          listener.onTtsInitialized(wasSwitching, InternalAiTts.ENGINE_ID);
        }
      });
      return;
    }
    if (InternalAiTts.isAiEngine(ttsEngine)) InternalAiTts.clearReaderCache();
    tempTtsEngine = engine;
    tempTtsForVoiceProfile = switchingForVoiceProfile;
    if (switchingForVoiceProfile) {
      voiceProfileEngineWaitEnd = SystemClock.uptimeMillis() + MAX_VOICE_PROFILE_ENGINE_WAIT_MS;
    }
    tempTts =
        new TextToSpeech(context, status -> mHandler.onTtsInitialized(status, generation), engine);
  }

  /**
   * Assumes the current engine has failed and attempts to start the next available engine.
   *
   * @param failedEngine The package name of the engine to switch from.
   */
  private void attemptTtsFailover(String failedEngine) {
    LogUtils.logWithLimit(
        TAG,
        Log.ERROR,
        ttsFailures,
        MAX_LOG_MESSAGES,
        "Attempting TTS failover from %s",
        failedEngine);

    ttsFailures++;

    // If there is only one installed engine, or if the current engine
    // hasn't failed enough times, just restart the current engine.
    if ((installedTtsEngines.size() <= 1) || (ttsFailures < MAX_TTS_FAILURES)) {
      setTtsEngine(failedEngine, false);
      return;
    }

    // Move the engine to the back of the list.
    if (failedEngine != null) {
      installedTtsEngines.remove(failedEngine);
      installedTtsEngines.addLast(failedEngine);
    }

    final String nextEngine = installedTtsEngines.getFirst();
    if (failoverLocale == null && tts != null) {
      VoiceProfile profile = VoiceProfiles.active();
      Locale currentLocale = getUsedLocale();
      failoverLocale = profile != null && !profile.language().isEmpty()
          ? Locale.forLanguageTag(profile.language())
          : currentLocale != null ? currentLocale : mDefaultLocale;
    }
    setTtsEngine(nextEngine, true);
  }

  /**
   * Handles TTS engine initialization.
   *
   * @param status The status returned by the TTS engine.
   */
  @SuppressWarnings("deprecation")
  private void handleTtsInitialized(int status, int generation) {
    if (generation != tempTtsGeneration) {
      LogUtils.v(TAG, "Ignoring init of an abandoned TTS engine");
      return;
    }
    if (tempTts == null) {
      LogUtils.e(TAG, "Attempted to initialize TTS more than once!");
      return;
    }

    final TextToSpeech tempTts = this.tempTts;
    final String tempTtsEngine = this.tempTtsEngine;

    this.tempTts = null;
    this.tempTtsEngine = null;

    if (status != TextToSpeech.SUCCESS) {
      synchronized (ttsLock) {
        cachedTtsLocale = null;
        engineVoices = null;
        missingVoice = null;
      }
      attemptTtsFailover(tempTtsEngine);
      return;
    }

    useEngine(tempTts, tempTtsEngine, tempTtsForVoiceProfile, null);
  }

  @SuppressWarnings("deprecation")
  private void useEngine(
      TextToSpeech newTts,
      @Nullable String engine,
      boolean forVoiceProfile,
      @Nullable Set<Voice> voices) {
    final Set<Voice> oldVoices;
    synchronized (ttsLock) {
      oldVoices = engineVoices;
      cachedTtsLocale = null;
      mLastUtteranceLocale = null;
      engineVoices = voices;
      missingVoice = null;
      clearUnsetProfileVoice();
    }

    final boolean isSwitchingEngines = (tts != null);

    if (isSwitchingEngines) {
      if (ttsEngine != null && !ttsEngine.equals(engine)) {
        previousEngine = ttsEngine;
      }
      retireEngine(tts, ttsEngine, oldVoices, engine);
    }
    // Speech from an engine that is gone never finishes, so it must not hold up the new engine's.
    mHandler.removeCallbacks(dropHeldSpeech);
    heldUtteranceId = null;
    heldPlayer = null;
    lowLatencyStreams.clear();
    preparedAudioUtterances.clear();
    lowLatencyRequests.clear();
    startedLowLatencyUtterances.clear();
    respokenUtterances.clear();
    LowLatencyAudio.stopAllStreams();
    unfinishedUtterances.clear();
    speechChunks.clear();

    tts = newTts;
    tts.setOnUtteranceProgressListener(lowLatencyRouter);

    cachedTtsVoiceName = null;
    cachedTtsVoiceEngine = null;
    if (navigationPcmCache != null) navigationPcmCache.invalidate();
    if (engine == null) {
      ttsEngine = TextToSpeechCompatUtils.getCurrentEngine(tts);
    } else {
      ttsEngine = engine;
    }

    if (Objects.equals(ttsEngine, getTargetEngine())) {
      failoverLocale = null;
    }
    updateDefaultLocale();

    applyAudioAttributes();

    LogUtils.i(TAG, "Switched to TTS engine: %s", engine);

    engineForVoiceProfile = forVoiceProfile;
    for (FailoverTtsListener mListener : listeners) {
      mListener.onTtsInitialized(isSwitchingEngines, engine);
    }
    updateWarmEngines();
  }

  /**
   * Adds a speech to the speech cache.
   *
   * @param text the text to be spoken
   * @param pitch the pitch of the utterance
   * @param rate the speech rate of the utterance
   * @param resultNotifier the callback to notify whether the speech cache is loaded or failed.
   * @param eventId the event id triggering this action, used for logging
   */
  void addSpeech(
      CharSequence text,
      LoadSpeechResultNotifier resultNotifier,
      float pitch,
      float rate,
      @Nullable EventId eventId) {
    if (!isReady() || tts == null) {
      LogUtils.e(TAG, "addSpeech TTS is not ready: text=" + text);
      resultNotifier.onFinished(
          new SpeechInfo(text, /* utteranceId= */ null, /* locale= */ null, pitch, rate), false);
      return;
    }
    if (speechCacheManager == null) {
      return;
    }
    if (usableSpeechCache() == null) {
      resultNotifier.onFinished(
          new SpeechInfo(text, /* utteranceId= */ null, /* locale= */ null, pitch, rate), false);
      return;
    }
    Locale locale = null;
    if (text instanceof Spannable spannable) {
      TtsSpan[] ttsSpans = spannable.getSpans(0, text.length(), TtsSpan.class);
      if (ttsSpans.length > 0) {
        resultNotifier.onFinished(null, false);
        return;
      }
      LocaleSpan[] spans = spannable.getSpans(0, text.length(), LocaleSpan.class);
      if (spans.length > 1) {
        return;
      }
      if (spans.length == 1) {
        locale = localeToSpeak(spans[0].getLocale());
      }
    }
    if (locale == null) {
      locale = getUsedLocale();
    }

    Bundle bundle = new Bundle();
    float effectiveRate = rate * defaultRate;
    float effectivePitch = pitch * defaultPitch;
    bundle.putInt(FailoverTextToSpeech.SpeechParam.PITCH, (int) (effectivePitch * 100));
    bundle.putInt(FailoverTextToSpeech.SpeechParam.RATE, (int) (effectiveRate * 100));
    bundle.putFloat(FailoverTextToSpeech.SpeechParam.VOLUME, 1.0f);
    speechCacheManager.addSpeechCache(this, text, locale, resultNotifier, bundle, ttsEngine);
  }

  /**
   * Method that's called by TTS whenever an utterance starts.
   *
   * @param utteranceId The utteranceId from the onUtteranceStarted callback - we expect this to
   *     consist of UTTERANCE_ID_PREFIX followed by the utterance index.
   * @param delay The time in milliseconds elapsed between {@link
   *     UtteranceProgressListener#onStart(String)} invoked and the callback dispatched by {@link
   *     SpeechHandler}.
   */
  private void handleUtteranceStarted(String utteranceId, long delay) {
    for (FailoverTtsListener mListener : listeners) {
      mListener.onUtteranceStarted(utteranceId, delay);
    }
  }

  /**
   * Method that's called by TTS to update the range of utterance being spoken.
   *
   * @param utteranceId The utteranceId from the onUtteranceStarted callback - we expect this to
   *     consist of UTTERANCE_ID_PREFIX followed by the utterance index.
   * @param start The start index of the range in the utterance text.
   * @param end The end index of the range in the utterance text.
   */
  private void handleUtteranceRangeStarted(String utteranceId, int start, int end) {
    @Nullable TtsSpanText flattened = flattenedTexts.get(utteranceId);
    if (flattened != null) {
      int originalStart = flattened.toOriginal(start);
      end = end > start ? flattened.toOriginal(end - 1) + 1 : originalStart;
      start = originalStart;
    }
    for (FailoverTtsListener mListener : listeners) {
      mListener.onUtteranceRangeStarted(utteranceId, start, end);
    }
  }

  /**
   * Method that's called by TTS whenever an utterance is completed. Do common tasks and execute any
   * UtteranceCompleteActions associate with this utterance index (or an earlier index, in case one
   * was accidentally dropped).
   *
   * @param utteranceId The utteranceId from the onUtteranceCompleted callback - we expect this to
   *     consist of UTTERANCE_ID_PREFIX followed by the utterance index.
   * @param success {@code true} if the utterance was spoken successfully.
   */
  private void handleUtteranceCompleted(String utteranceId, boolean success) {
    if (success) {
      ttsFailures = 0;
    }
    allowDeviceSleep(utteranceId);
    flattenedTexts.remove(utteranceId);
    for (FailoverTtsListener mListener : listeners) {
      mListener.onUtteranceCompleted(utteranceId, success);
    }
  }

  private void notifyAiUtteranceStarted(@Nullable String uid) {
    if (uid == null) return;
    if (shouldHandleTtsCallbackInHandlerThread) {
      mHandler.onUtteranceStarted(uid);
    } else {
      handleUtteranceStarted(uid, 0L);
    }
  }

  private void notifyAiUtteranceRange(@Nullable String uid, int start, int end) {
    if (uid == null) return;
    if (shouldHandleTtsCallbackInHandlerThread) {
      mHandler.onUtteranceRangeStarted(uid, start, end);
    } else {
      handleUtteranceRangeStarted(uid, start, end);
    }
  }

  private void notifyAiUtteranceCompleted(@Nullable String uid, boolean success) {
    if (uid == null) return;
    if (shouldHandleTtsCallbackInHandlerThread) {
      mHandler.onUtteranceCompleted(uid, success);
    } else {
      handleUtteranceCompleted(uid, success);
    }
  }

  private @Nullable String resolveFallbackSystemEngine() {
    for (String candidate : installedTtsEngines) {
      if (candidate != null && !InternalAiTts.isAiEngine(candidate)) {
        return candidate;
      }
    }
    if (systemTtsEngine != null && !InternalAiTts.isAiEngine(systemTtsEngine)) {
      return systemTtsEngine;
    }
    return null;
  }

  private void speakWithAiFallbackSystemTts(PendingAiFallback req) {
    String fallbackEngine = resolveFallbackSystemEngine();
    if (fallbackEngine == null) {
      notifyAiUtteranceCompleted(req.utteranceId, false);
      return;
    }
    if (aiFallbackTts != null && aiFallbackReady && TextUtils.equals(aiFallbackEngine, fallbackEngine)) {
      dispatchAiFallbackNow(aiFallbackTts, req);
      return;
    }
    synchronized (aiFallbackQueue) {
      if (req.flush) {
        aiFallbackQueue.clear();
      }
      aiFallbackQueue.add(() -> {
        TextToSpeech engine = aiFallbackTts;
        if (engine != null && aiFallbackReady) {
          dispatchAiFallbackNow(engine, req);
        } else {
          notifyAiUtteranceCompleted(req.utteranceId, false);
        }
      });
      if (aiFallbackTts != null && TextUtils.equals(aiFallbackEngine, fallbackEngine)) {
        return;
      }
      if (aiFallbackTts != null) {
        TextToSpeechUtils.attemptTtsShutdown(aiFallbackTts);
      }
      aiFallbackReady = false;
      aiFallbackEngine = fallbackEngine;
      TextToSpeech[] holder = new TextToSpeech[1];
      holder[0] = new TextToSpeech(
          context,
          status -> {
            List<Runnable> pending;
            synchronized (aiFallbackQueue) {
              if (aiFallbackTts != holder[0]) {
                TextToSpeechUtils.attemptTtsShutdown(holder[0]);
                return;
              }
              aiFallbackReady = (status == TextToSpeech.SUCCESS);
              if (aiFallbackReady) {
                holder[0].setOnUtteranceProgressListener(
                    new android.speech.tts.UtteranceProgressListener() {
                      @Override
                      public void onStart(String utteranceId) {
                        notifyAiUtteranceStarted(utteranceId);
                      }

                      @Override
                      public void onDone(String utteranceId) {
                        notifyAiUtteranceCompleted(utteranceId, true);
                      }

                      @Override
                      public void onError(String utteranceId) {
                        notifyAiUtteranceCompleted(utteranceId, false);
                      }
                    });
              }
              pending = new ArrayList<>(aiFallbackQueue);
              aiFallbackQueue.clear();
            }
            for (Runnable action : pending) {
              action.run();
            }
          },
          fallbackEngine);
      aiFallbackTts = holder[0];
    }
  }

  private void dispatchAiFallbackNow(TextToSpeech engine, PendingAiFallback req) {
    try {
      Locale target = req.locale != null ? req.locale : (mDefaultLocale != null ? mDefaultLocale : Locale.getDefault());
      if (target != null && engine.isLanguageAvailable(target) >= TextToSpeech.LANG_AVAILABLE) {
        engine.setLanguage(target);
      }
      engine.setSpeechRate(req.rate > 0f ? req.rate : 1.0f);
      engine.setPitch(req.pitch > 0f ? req.pitch : 1.0f);
      Bundle bundle = new Bundle();
      bundle.putInt(Engine.KEY_PARAM_STREAM, req.stream);
      bundle.putFloat(Engine.KEY_PARAM_VOLUME, req.volume);
      if (req.utteranceId != null) {
        bundle.putString(Engine.KEY_PARAM_UTTERANCE_ID, req.utteranceId);
      }
      int queueMode = req.flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
      int res = engine.speak(req.text, queueMode, bundle, req.utteranceId);
      if (res != TextToSpeech.SUCCESS) {
        notifyAiUtteranceCompleted(req.utteranceId, false);
      }
    } catch (Exception e) {
      notifyAiUtteranceCompleted(req.utteranceId, false);
    }
  }

  /**
   * Handles media state changes.
   *
   * @param action The current media state.
   */
  private void handleMediaStateChanged(String action) {
    if (Intent.ACTION_MEDIA_UNMOUNTED.equals(action)) {
      if (!TextUtils.equals(systemTtsEngine, ttsEngine)) {
        // Temporarily switch to the system TTS engine.
        LogUtils.v(TAG, "Saw media unmount");
        setTtsEngine(systemTtsEngine, true);
      }
    }

    if (Intent.ACTION_MEDIA_MOUNTED.equals(action)) {
      final String targetEngine = getTargetEngine();
      if (!TextUtils.equals(targetEngine, ttsEngine)) {
        // Try to switch back to the preferred or default engine.
        LogUtils.v(TAG, "Saw media mount");
        setTtsEngine(targetEngine, true);
      }
    }
  }

  private void applyAudioAttributes() {
    if (tts == null) {
      return;
    }
    int usage = speechUsage(context);
    tts.setAudioAttributes(
        new AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setFlags(AudioAttributes.FLAG_LOW_LATENCY)
            .build());
  }

  private @Nullable String getTargetEngine() {
    VoiceProfile profile = VoiceProfiles.active();
    return engineToUse(profile != null ? profile.engine() : preferredTtsEngine,
        profile == null ? "" : profile.id());
  }

  private @Nullable String engineToUse(@Nullable String preferred) {
    return engineToUse(preferred, "");
  }

  private @Nullable String engineToUse(@Nullable String preferred, String profileId) {
    if ("meridian_donglao_tts_beta".equals(preferred)) {
      preferred = null;
    }
    return (preferred != null && installedTtsEngines.contains(preferred))
        ? preferred
        : defaultTtsEngine;
  }

  private Set<String> voiceProfileEngines() {
    Set<String> targets = new HashSet<>();
    if (!screenOn || previousEngine == null) {
      return targets;
    }
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    List<String> ids = VoiceProfiles.ids(prefs);
    if (ids.isEmpty()) {
      return targets;
    }
    boolean used = previousEngine.equals(engineToUse(preferredTtsEngine));
    for (String id : ids) {
      used |= previousEngine.equals(engineToUse(VoiceProfiles.read(prefs, id).engine(), id));
    }
    if (used) {
      targets.add(previousEngine);
    }
    return targets;
  }

  private void updateWarmEngines() {
    if (tts == null) {
      return;
    }
    Set<String> targets = voiceProfileEngines();
    targets.remove(ttsEngine);
    targets.remove(tempTtsEngine);
    for (String engine : new ArrayList<>(warmEngines.keySet())) {
      if (!targets.contains(engine)) {
        dropWarmEngine(engine);
      } else if (warmEnginesReady.contains(engine) && !isConnected(warmEngines.get(engine))) {
        LogUtils.w(TAG, "TTS engine for voice profiles stopped: %s", engine);
        dropWarmEngine(engine);
      }
    }
    for (String engine : targets) {
      if (!warmEngines.containsKey(engine)) {
        LogUtils.i(TAG, "Starting TTS engine for voice profiles: %s", engine);
        TextToSpeech[] started = new TextToSpeech[1];
        started[0] =
            new TextToSpeech(
                context,
                status -> mHandler.post(() -> handleWarmEngineStarted(engine, started[0], status)),
                engine);
        warmEngines.put(engine, started[0]);
      }
    }
  }

  private void dropWarmEngine(String engine) {
    TextToSpeechUtils.attemptTtsShutdown(warmEngines.remove(engine));
    warmEnginesReady.remove(engine);
    warmEngineVoices.remove(engine);
  }

  private static boolean isConnected(TextToSpeech engine) {
    try {
      return engine.stop() == TextToSpeech.SUCCESS;
    } catch (RuntimeException e) {
      return false;
    }
  }

  private void handleWarmEngineStarted(String engine, TextToSpeech started, int status) {
    if (warmEngines.get(engine) != started) {
      return;
    }
    if (status != TextToSpeech.SUCCESS) {
      LogUtils.w(TAG, "TTS engine for voice profiles failed to start: %s", engine);
      warmEngines.remove(engine);
      TextToSpeechUtils.attemptTtsShutdown(started);
      return;
    }
    warmEnginesReady.add(engine);
    try {
      warmEngineVoices.put(engine, started.getVoices());
    } catch (RuntimeException e) {
    }
  }

  private boolean useWarmEngine(String engine) {
    if (tts == null || !warmEnginesReady.contains(engine)) {
      return false;
    }
    if (!isConnected(warmEngines.get(engine))) {
      LogUtils.w(TAG, "TTS engine for voice profiles stopped: %s", engine);
      dropWarmEngine(engine);
      return false;
    }
    TextToSpeech warm = warmEngines.remove(engine);
    warmEnginesReady.remove(engine);
    Set<Voice> voices = warmEngineVoices.remove(engine);
    if (tempTts != null) {
      TextToSpeechUtils.attemptTtsShutdown(tempTts);
      tempTts = null;
      tempTtsEngine = null;
      tempTtsGeneration++;
    }
    ttsFailures = 0;
    LogUtils.i(TAG, "Using started TTS engine: %s", engine);
    useEngine(warm, engine, switchingForVoiceProfile, voices);
    return true;
  }

  private void retireEngine(
      TextToSpeech retired,
      @Nullable String engine,
      @Nullable Set<Voice> voices,
      @Nullable String newEngine) {
    if (engine == null
        || engine.equals(newEngine)
        || warmEngines.containsKey(engine)
        || !voiceProfileEngines().contains(engine)) {
      TextToSpeechUtils.attemptTtsShutdown(retired);
      return;
    }
    try {
      retired.setOnUtteranceProgressListener(null);
      retired.stop();
    } catch (RuntimeException e) {
      TextToSpeechUtils.attemptTtsShutdown(retired);
      return;
    }
    warmEngines.put(engine, retired);
    warmEnginesReady.add(engine);
    warmEngineVoices.put(engine, voices);
  }

  public boolean isStartingVoiceProfileEngine() {
    return tempTts != null
        && tempTtsForVoiceProfile
        && SystemClock.uptimeMillis() < voiceProfileEngineWaitEnd;
  }

  public long voiceProfileEngineWaitLeft() {
    return Math.max(0, voiceProfileEngineWaitEnd - SystemClock.uptimeMillis());
  }

  public boolean isEngineForVoiceProfile() {
    return engineForVoiceProfile;
  }

  public void updateDefaultEngine() {
    final ContentResolver resolver = context.getContentResolver();

    // Always refresh the list of available engines, since the user may have
    // installed a new TTS and then switched to it.
    installedTtsEngines.clear();
    systemTtsEngine =
        TextToSpeechUtils.reloadInstalledTtsEngines(
            context.getPackageManager(), installedTtsEngines);
    if (InternalAiTts.isRegistered() && !installedTtsEngines.contains(InternalAiTts.ENGINE_ID)) {
      installedTtsEngines.add(InternalAiTts.ENGINE_ID);
    }

    // This may be null if the user hasn't specified an engine.
    defaultTtsEngine = Secure.getString(resolver, Secure.TTS_DEFAULT_SYNTH);

    // Switch engines when the target engine changes and it's not the current engine.
    final String targetEngine = getTargetEngine();
    if (targetEngine != null && targetEngine.equals(tempTtsEngine)) {
      return;
    }
    if (ttsEngine == null || !ttsEngine.equals(targetEngine)) {
      if (installedTtsEngines.contains(targetEngine)) {
        if (!useWarmEngine(targetEngine)) {
          setTtsEngine(targetEngine, true);
        }
      } else if (!installedTtsEngines.isEmpty()) {
        // We'll take whatever TTS we can get.
        setTtsEngine(installedTtsEngines.getFirst(), true);
      }
    }
  }

  /**
   * Loads the default pitch adjustment from {@link Secure#TTS_DEFAULT_PITCH}. This will take effect
   * during the next call to {@link #trySpeak}.
   */
  private void updateDefaultPitch() {
    defaultPitch = (Secure.getInt(resolver, Secure.TTS_DEFAULT_PITCH, 100) / 100.0f);
    cachedTtsVoiceName = null;
    cachedTtsVoiceEngine = null;
    if (navigationPcmCache != null) navigationPcmCache.invalidate();
    for (FailoverTtsListener listener : listeners) {
      listener.onDefaultPitchChanged(defaultPitch);
    }
  }

  /**
   * Loads the default rate adjustment from {@link Secure#TTS_DEFAULT_RATE}. This will take effect
   * during the next call to {@link #trySpeak}.
   */
  private void updateDefaultRate() {
    defaultRate = 1.0f;
    cachedTtsVoiceName = null;
    cachedTtsVoiceEngine = null;
    if (navigationPcmCache != null) navigationPcmCache.invalidate();
    for (FailoverTtsListener listener : listeners) {
      listener.onDefaultRateChanged(defaultRate);
    }
  }

  /** Preferred locale for fallback language. */
  private static final Locale PREFERRED_FALLBACK_LOCALE = Locale.US;

  /** The system's default locale. */
  private Locale mSystemLocale = Locale.getDefault();

  /**
   * The current engine's default locale. This will be {@code null} if the user never specified a
   * preference.
   */
  private @Nullable Locale mDefaultLocale = null;

  /**
   * The locale specified by the last utterance with {@link #speak(CharSequence, Locale, float,
   * float, HashMap, int, float, boolean, boolean)}.
   */
  private @Nullable Locale mLastUtteranceLocale = null;

  // TODO: Replace it with cachedTtsLocale.
  /**
   * Keep the recently in used locale by TTS. Querying current TTS' language is time-consuming, we
   * use this cache variable to save time.
   */
  private @Nullable Locale localeInUse = null;

  /**
   * Caches the locale previously set using {@link TextToSpeech#setLanguage(Locale)}. Since setting
   * the language on a `TextToSpeech` instance can be a time-consuming operation, this cache helps
   * to avoid redundant calls and improve performance.
   */
  private @Nullable Locale cachedTtsLocale;

  /**
   * Helper method that ensures the text-to-speech engine works even when the user is using the
   * Google TTS and has the system set to a non-embedded language.
   *
   * <p>This method should be called whenever the TTS engine is loaded, the system locale changes,
   * or the default TTS locale changes.
   */
  private @Nullable Locale ensureSupportedLocale() {
    VoiceProfile profile = VoiceProfiles.active();
    if (profile != null) {
      return attemptSetProfileVoice(profile);
    }
    if (failoverLocale != null) {
      Locale preserved = attemptSetLanguage(failoverLocale);
      if (preserved != null) {
        LanguageSwitch.setVoiceLanguage(preserved);
        return preserved;
      }
    }
    Locale selected = restoreSelectedEngineVoice(null);
    if (selected != null) return selected;
    if (needsFallbackLocale()) {
      return attemptSetFallbackLanguage();
    } else {
      // We might need to restore the system locale. Or, if we've ever
      // explicitly set the locale, we'll need to work around a bug where
      // there's no way to tell the TTS engine to use whatever it thinks
      // the default language should be.
      return attemptRestorePreferredLocale();
    }
  }

  /** Returns whether we need to attempt to use a fallback language. */
  private boolean needsFallbackLocale() {
    // If the user isn't using Google TTS, or if they set a preferred
    // locale, we do not need to check locale support.
    if (!isGoogleTtsEngine(ttsEngine) || (mDefaultLocale != null)) {
      return false;
    }

    if (tts == null) {
      return false;
    }

    // Otherwise, the TTS engine will attempt to use the system locale which
    // may not be supported. If the locale is embedded or advertised as
    // available, we're fine.
    final Set<String> features = tts.getFeatures(mSystemLocale);
    return !(((features != null) && features.contains(Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS))
        || !isNotAvailableStatus(tts.isLanguageAvailable(mSystemLocale)));
  }

  /** Attempts to obtain and set a fallback TTS locale. */
  private @Nullable Locale attemptSetFallbackLanguage() {
    final Locale fallbackLocale = getBestAvailableLocale();
    if (fallbackLocale == null) {
      LogUtils.e(TAG, "Failed to find fallback locale");
      return null;
    }
    LogUtils.v(TAG, "Attempt setting fallback TTS locale.");
    LogUtils.v(TAG, "attemptSetFallbackLanguage fallback tts locale.");
    return attemptSetLanguage(fallbackLocale);
  }

  /**
   * Attempts to set a TTS locale.
   *
   * @param locale TTS locale to set.
   * @return {@code true} if successfully set the TTS locale.
   */
  private @Nullable Locale attemptSetLanguage(@Nullable Locale locale) {
    if (locale == null) {
      LogUtils.w(TAG, "Cannot set null locale.");
      return null;
    }
    if (!VoiceProfiles.isProfileActive()) {
      Locale selected = restoreSelectedEngineVoice(locale);
      if (selected != null) return selected;
    }
    if (navigationPcmCache != null && !locale.equals(cachedTtsLocale)) navigationPcmCache.invalidate();
    if (tts == null) {
      LogUtils.e(TAG, "mTts null when setting locale.");
      return null;
    }

    final int status = setTtsLocale(locale);
    if (isNotAvailableStatus(status)) {
      LogUtils.e(TAG, "Failed to set locale to %s", locale);
      return null;
    }

    LogUtils.v(TAG, "attemptSetLanguage- Set locale to %s", locale);
    return locale;
  }

  /**
   * Synthesizes the speech to file with the given locale. If the locale is not set, then it will be
   * {@link #cachedTtsLocale}, the current locale used in {@link TextToSpeech}.
   */
  @WorkerThread
  protected boolean synthesizeToFile(
      final CharSequence text,
      @Nullable Locale textLocale,
      final Bundle params,
      final File file,
      final String utteranceId) {
    if (tts == null) {
      return false;
    }
    synchronized (ttsLock) {
      if (textLocale != null) {
        Locale actualLocale = attemptSetLanguage(textLocale);
        if (actualLocale == null) {
          return false;
        }
        mLastUtteranceLocale = actualLocale;
      }
      // Use getter to override it in testing.
      if (getEngineInstance().synthesizeToFile(text, params, file, utteranceId)
          == TextToSpeech.SUCCESS) {
        return true;
      }
      return false;
    }
  }

  private int setTtsLocale(Locale locale) {
    synchronized (ttsLock) {
      if (cachedTtsLocale != null && cachedTtsLocale.equals(locale)) {
        return LANG_AVAILABLE;
      }

      int status = tts.setLanguage(locale);
      LogUtils.d(TAG, "set ttsLocale: %s with status %s", locale, status);
      if (!isNotAvailableStatus(status)) {
        cachedTtsLocale = locale;
      }
      return status;
    }
  }

  /** Dumps the important variables for debugging. */
  public void dump(Logger dumpLogger) {
    dumpLogger.log(" cachedTtsLocale=%s", getUsedLocale());
    dumpLogger.log(" mDefaultLocale=%s", toLanguageTag(mDefaultLocale));
    dumpLogger.log(" mSystemLocale=%s", toLanguageTag(mSystemLocale));
    dumpLogger.log(" mLastUtteranceLocale=%s", toLanguageTag(mLastUtteranceLocale));
    dumpLogger.log(" getVoice=%s", getTtsVoice());
    if (speechCacheManager != null) {
      speechCacheManager.dumpCachedSpeechInfo(dumpLogger);
    }
  }

  private String toLanguageTag(@Nullable Locale locale) {
    return locale != null ? locale.toLanguageTag() : "null";
  }

  private @Nullable Voice getTtsVoice() {
    return tts != null ? tts.getVoice() : null;
  }

  /**
   * Attempts to obtain a supported TTS locale with preference given to {@link
   * #PREFERRED_FALLBACK_LOCALE}. The resulting locale may not be optimal for the user, but it will
   * likely be enough to understand what's on the screen.
   */
  private @Nullable Locale getBestAvailableLocale() {
    if (tts == null) {
      return null;
    }

    // Always attempt to use the preferred locale first.
    if (tts.isLanguageAvailable(PREFERRED_FALLBACK_LOCALE) >= 0) {
      return PREFERRED_FALLBACK_LOCALE;
    }

    // Since there's no way to query available languages from an engine,
    // we'll need to check every locale supported by the device.
    Locale bestLocale = null;
    int bestScore = -1;

    final Locale[] locales = Locale.getAvailableLocales();
    for (Locale locale : locales) {
      final int status = tts.isLanguageAvailable(locale);
      if (isNotAvailableStatus(status)) {
        continue;
      }

      final int score = compareLocales(mSystemLocale, locale);
      if (score > bestScore) {
        bestLocale = locale;
        bestScore = score;
      }
    }

    return bestLocale;
  }

  /**
   * Attempts to restore the user's preferred TTS locale, if set. Otherwise attempts to restore the
   * system locale.
   */
  private @Nullable Locale attemptRestorePreferredLocale() {
    if (tts == null) {
      return null;
    }
    mLastUtteranceLocale = null;
    final Locale preferredLocale = (mDefaultLocale != null ? mDefaultLocale : mSystemLocale);
    try {
      final int status = setTtsLocale(preferredLocale);
      if (!isNotAvailableStatus(status)) {
        LogUtils.i(TAG, "Restored TTS locale to %s", preferredLocale);
        return preferredLocale;
      }
    } catch (Exception e) {
      LogUtils.e(TAG, "Failed to setLanguage(): %s", e.toString());
    }

    LogUtils.e(TAG, "Failed to restore TTS locale to %s", preferredLocale);
    return null;
  }

  /** Handles updating the default locale. */
  private void updateDefaultLocale() {
    final String defaultLocale = TextToSpeechUtils.getDefaultLocaleForEngine(resolver, ttsEngine);
    mDefaultLocale = !TextUtils.isEmpty(defaultLocale) ? forLanguageTag(defaultLocale) : null;
    updateVoiceLanguage();

    // The default locale changed, which may mean we can restore the user's
    // preferred locale.
    localeInUse = ensureSupportedLocale();
    cachedTtsVoiceName = null;
    cachedTtsVoiceEngine = null;
    if (navigationPcmCache != null) navigationPcmCache.invalidate();
  }

  /** Handles updating the system locale. */
  private void onConfigurationChanged(Configuration newConfig) {
    final Locale newLocale = newConfig.locale;
    if (newLocale.equals(mSystemLocale)) {
      return;
    }

    mSystemLocale = newLocale;
    updateVoiceLanguage();

    // The system locale changed, which may mean we need to override the
    // current TTS locale.
    localeInUse = ensureSupportedLocale();
    cachedTtsVoiceName = null;
    cachedTtsVoiceEngine = null;
    if (navigationPcmCache != null) navigationPcmCache.invalidate();
  }

  /** Registers the configuration change callback. */
  private void registerGoogleTtsFixCallbacks() {
    final Uri defaultLocaleUri = Secure.getUriFor(SecureCompatUtils.TTS_DEFAULT_LOCALE);
    resolver.registerContentObserver(defaultLocaleUri, false, mLocaleObserver);
    context.registerComponentCallbacks(mComponentCallbacks);
  }

  /** Unregisters the configuration change callback. */
  private void unregisterGoogleTtsFixCallbacks() {
    resolver.unregisterContentObserver(mLocaleObserver);
    context.unregisterComponentCallbacks(mComponentCallbacks);
  }

  /**
   * Compares a locale against a primary locale. Returns higher values for closer matches. A return
   * value of 3 indicates that the locale is an exact match for the primary locale's language,
   * country, and variant.
   *
   * @param primary The primary locale for comparison.
   * @param other The other locale to compare against the primary locale.
   * @return A value indicating how well the other locale matches the primary locale. Higher is
   *     better.
   */
  private static int compareLocales(Locale primary, Locale other) {
    final String lang = primary.getLanguage();
    if ((lang == null) || !lang.equals(other.getLanguage())) {
      return 0;
    }

    final String country = primary.getCountry();
    if ((country == null) || !country.equals(other.getCountry())) {
      return 1;
    }

    final String variant = primary.getVariant();
    if ((variant == null) || !variant.equals(other.getVariant())) {
      return 2;
    }

    return 3;
  }

  /**
   * Returns {@code true} if the specified status indicates that the language is available.
   *
   * @param status A language availability code, as returned from {@link
   *     TextToSpeech#isLanguageAvailable}.
   * @return {@code true} if the status indicates that the language is available.
   */
  private static boolean isNotAvailableStatus(int status) {
    return (status != LANG_AVAILABLE)
        && (status != LANG_COUNTRY_AVAILABLE)
        && (status != LANG_COUNTRY_VAR_AVAILABLE);
  }

  private final SpeechHandler mHandler = new SpeechHandler(this);

  /** Handles changes to the default TTS engine. */
  private final ContentObserver mSynthObserver =
      new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
          updateDefaultEngine();
        }
      };

  private final ContentObserver mPitchObserver =
      new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
          updateDefaultPitch();
        }
      };

  private final ContentObserver mRateObserver =
      new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
          updateDefaultRate();
        }
      };

  /** Callbacks used to observe changes to the TTS locale. */
  private final ContentObserver mLocaleObserver =
      new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
          updateDefaultLocale();
        }
      };

  /**
   * A callback for speech progress of {@link TextToSpeech} and {@link SpeechCacheManager}.
   *
   * <p><strong>Note: </strong> By default, the callback is invoked in TTS thread and we hand over
   * the message to handler thread for processing. In some special cases when we want to handle the
   * callback in TTS thread, call {@link #setHandleTtsCallbackInHandlerThread(boolean)}.
   */
  private class UtteranceProgressCallback extends UtteranceProgressListener {
    private @Nullable String lastUpdatedUtteranceId = null;

    private void updatePerformanceMetrics(String utteranceId, boolean localCache) {
      // Update performance for this utterance, only if we did not recently update
      // for the same utterance.
      if (utteranceId != null && !utteranceId.equals(lastUpdatedUtteranceId)) {
        Performance.getInstance().onFeedbackOutput(utteranceId, localCache);
      }
      lastUpdatedUtteranceId = utteranceId;
    }

    @Override
    public void onStart(String utteranceId) {
      progressEstimator.onStarted(utteranceId, SystemClock.uptimeMillis());
      if (utteranceId.startsWith(CACHE_UTTERANCE_ID_PREFIX)) {
        return;
      }
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        if (!chunk.first()) {
          // A later piece starting to play is progress through the utterance. Report it as a
          // range, so pausing resumes from this piece with engines that report no word ranges.
          if (shouldHandleTtsCallbackInHandlerThread) {
            mHandler.onUtteranceRangeStarted(chunk.utteranceId(), chunk.offset(), chunk.offset());
          } else {
            FailoverTextToSpeech.this.handleUtteranceRangeStarted(
                chunk.utteranceId(), chunk.offset(), chunk.offset());
          }
          return;
        }
        utteranceId = chunk.utteranceId();
      }
      Performance.getInstance().onFeedbackReady(utteranceId);
      if (shouldHandleTtsCallbackInHandlerThread) {
        mHandler.onUtteranceStarted(utteranceId);
      } else {
        FailoverTextToSpeech.this.handleUtteranceStarted(utteranceId, /* delay= */ 0);
      }
    }

    @Override
    public void onAudioAvailable(String utteranceId, byte[] audio) {
      if (audio != null && audio.length > 0) {
        BatteryUsageTracker.onTtsAudioChunk(audio.length);
      }
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        utteranceId = chunk.utteranceId();
      }
      // onAudioAvailable() is usually called many times per utterance,
      // once for each audio chunk.
      updatePerformanceMetrics(utteranceId, /* localCache= */ false);
    }

    void onAudioCacheAvailable(String utteranceId) {
      BatteryUsageTracker.onTtsSpeakRequest(ttsEngine, 0, /* fromCache= */ true);
      // onAudioAvailable() is usually called many times per utterance,
      // once for each audio chunk.
      updatePerformanceMetrics(utteranceId, /* localCache= */ true);
    }

    @Override
    public void onRangeStart(String utteranceId, int start, int end, int frame) {
      progressEstimator.onRange(utteranceId);
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        utteranceId = chunk.utteranceId();
        start += chunk.offset();
        end += chunk.offset();
      }
      Performance.getInstance().onFeedbackRangeStarted(utteranceId);
      if (shouldHandleTtsCallbackInHandlerThread) {
        mHandler.onUtteranceRangeStarted(utteranceId, start, end);
      } else {
        FailoverTextToSpeech.this.handleUtteranceRangeStarted(utteranceId, start, end);
      }
    }

    @Override
    public void onStop(String utteranceId, boolean interrupted) {
      progressEstimator.onFinished(utteranceId, SystemClock.uptimeMillis(), /* completed= */ false);
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        utteranceId = chunk.utteranceId();
        forgetChunks(utteranceId);
      }
      if (speechCacheManager != null && speechCacheManager.handleOnStop(utteranceId, interrupted)) {
        return;
      }
      reportUtteranceCompleted(utteranceId, /* success= */ !interrupted);
    }

    @Override
    public void onError(String utteranceId) {
      progressEstimator.onFinished(utteranceId, SystemClock.uptimeMillis(), /* completed= */ false);
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        utteranceId = chunk.utteranceId();
        forgetChunks(utteranceId);
      }
      if (speechCacheManager != null && speechCacheManager.handleOnError(utteranceId)) {
        return;
      }
      reportUtteranceCompleted(utteranceId, /* success= */ false);
    }

    @Override
    public void onDone(String utteranceId) {
      progressEstimator.onFinished(utteranceId, SystemClock.uptimeMillis(), /* completed= */ true);
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        speechChunks.remove(utteranceId);
        if (chunk.utteranceId() == null || !chunk.last()) {
          return;
        }
        utteranceId = chunk.utteranceId();
        forgetChunks(utteranceId);
      }
      if (speechCacheManager != null && speechCacheManager.handleOnDone(utteranceId)) {
        return;
      }
      reportUtteranceCompleted(utteranceId, /* success= */ true);
    }

    /**
     * Hands the end of an utterance over to the handler thread, as its start is, since the speech
     * controller starts the next utterance from it and is not safe to use from two threads.
     */
    private void reportUtteranceCompleted(String utteranceId, boolean success) {
      if (shouldHandleTtsCallbackInHandlerThread) {
        mHandler.onUtteranceCompleted(utteranceId, success);
      } else {
        handleUtteranceCompleted(utteranceId, success);
      }
    }
  }

  private final UtteranceProgressCallback utteranceProgressCallback =
      new UtteranceProgressCallback();

  /** Callbacks used to observe configuration changes. */
  private final ComponentCallbacks mComponentCallbacks =
      new ComponentCallbacks() {
        @Override
        public void onLowMemory() {
          // Do nothing.
        }

        @Override
        public void onConfigurationChanged(Configuration newConfig) {
          FailoverTextToSpeech.this.onConfigurationChanged(newConfig);
        }
      };



  /** Handler used to return to the main thread from the TTS thread. */
  private static class SpeechHandler extends WeakReferenceHandler<FailoverTextToSpeech> {
    /** Hand-off engine initialized. */
    private static final int MSG_INITIALIZED = 1;

    /** Hand-off utterance started. */
    private static final int MSG_UTTERANCE_STARTED = 2;

    /** Hand-off utterance completed. */
    private static final int MSG_UTTERANCE_COMPLETED = 3;

    /** Hand-off media state changes. */
    private static final int MSG_MEDIA_STATE_CHANGED = 4;

    /** Hand-off a range of utterance started. */
    private static final int MSG_UTTERANCE_RANGE_STARTED = 5;

    public SpeechHandler(FailoverTextToSpeech parent) {
      super(parent);
    }

    @SuppressWarnings("unchecked")
    @Override
    public void handleMessage(Message msg, FailoverTextToSpeech parent) {
      switch (msg.what) {
        case MSG_INITIALIZED -> parent.handleTtsInitialized(msg.arg1, msg.arg2);
        case MSG_UTTERANCE_STARTED -> {
          long talkbackDelay = SystemClock.uptimeMillis() - msg.getWhen();
          parent.handleUtteranceStarted((String) msg.obj, talkbackDelay);
        }
        case MSG_UTTERANCE_COMPLETED -> {
          Pair<String, Boolean> data = (Pair<String, Boolean>) msg.obj;
          parent.handleUtteranceCompleted(
              /* utteranceId= */ data.first, /* success= */ data.second);
        }
        case MSG_MEDIA_STATE_CHANGED -> parent.handleMediaStateChanged((String) msg.obj);
        case MSG_UTTERANCE_RANGE_STARTED ->
            parent.handleUtteranceRangeStarted((String) msg.obj, msg.arg1, msg.arg2);
        default -> {}
      }
    }

    public void onTtsInitialized(int status, int generation) {
      obtainMessage(MSG_INITIALIZED, status, generation).sendToTarget();
    }

    public void onUtteranceStarted(String utteranceId) {
      obtainMessage(MSG_UTTERANCE_STARTED, utteranceId).sendToTarget();
    }

    public void onUtteranceRangeStarted(String utteranceId, int start, int end) {
      obtainMessage(MSG_UTTERANCE_RANGE_STARTED, start, end, utteranceId).sendToTarget();
    }

    public void onUtteranceCompleted(String utteranceId, boolean success) {
      obtainMessage(MSG_UTTERANCE_COMPLETED, Pair.create(utteranceId, success)).sendToTarget();
    }

    public void onMediaStateChanged(String action) {
      obtainMessage(MSG_MEDIA_STATE_CHANGED, action).sendToTarget();
    }
  }

  /** Listener for TTS events. */
  public interface FailoverTtsListener {
    /** Called after the class has initialized with a tts engine. */
    default void onTtsInitialized(boolean wasSwitchingEngines, String enginePackageName) {}

    /** Called before an utterance is sent to the TTS engine. */
    default void onBeforeUtteranceRequested(
        String utteranceId, UtteranceInfoCombo utteranceInfoCombo) {}

    /*
     * Called before an utterance starts speaking.
     */
    default void onUtteranceStarted(String utteranceId) {}

    /**
     * Called before an utterance starts speaking.
     *
     * @param delay The time (in milliseconds) elapsed between {@link
     *     UtteranceProgressListener#onStart(String)} invoked and the callback dispatched by {@link
     *     SpeechHandler}.
     */
    default void onUtteranceStarted(String utteranceId, long delay) {
      onUtteranceStarted(utteranceId);
    }

    /*
     * Called before speaking the range of an utterance.
     */
    void onUtteranceRangeStarted(String utteranceId, int start, int end);

    /*
     * Called after an utterance has completed speaking.
     */
    void onUtteranceCompleted(String utteranceId, boolean success);

    /** Called when the default pitch changes. */
    default void onDefaultPitchChanged(float pitch) {}

    /** Called when the default rate changes. */
    default void onDefaultRateChanged(float rate) {}
  }

  /** Details of the utterance that is sent to the TTS engine. */
  @AutoValue
  public abstract static class UtteranceInfoCombo {
    public abstract CharSequence text();

    public abstract @Nullable Locale locale();

    public abstract boolean isLocaleAttached();

    public abstract boolean isSeparatorInUtterance();

    public abstract int firstSeparatorEnd();

    public abstract boolean isAggressiveChunking();

    public abstract boolean flushGlobalTtsQueue();

    @ChangeLocaleAction
    public abstract int changeLocaleAction();

    public static Builder builder(
        CharSequence text, @Nullable Locale locale, boolean isLocaleAttached) {
      return builder(text, locale, isLocaleAttached, Performance.CHANGE_LOCALE_NONE);
    }

    public static Builder builder(
        CharSequence text,
        @Nullable Locale locale,
        boolean isLocaleAttached,
        @ChangeLocaleAction int changeLocaleAction) {
      return new AutoValue_FailoverTextToSpeech_UtteranceInfoCombo.Builder()
          .setText(text)
          .setLocale(locale)
          .setIsLocaleAttached(isLocaleAttached)
          .setIsSeparatorInUtterance(false)
          .setFirstSeparatorEnd(0)
          .setIsAggressiveChunking(false)
          .setFlushGlobalTtsQueue(true)
          .setChangeLocaleAction(changeLocaleAction);
    }

    /** Builders of the utterance info combo. */
    @AutoValue.Builder
    public abstract static class Builder {
      public abstract Builder setText(CharSequence text);

      public abstract Builder setLocale(@Nullable Locale locale);

      public abstract Builder setIsLocaleAttached(boolean value);

      public abstract Builder setIsSeparatorInUtterance(boolean value);

      public abstract Builder setFirstSeparatorEnd(int value);

      public abstract Builder setIsAggressiveChunking(boolean value);

      public abstract Builder setFlushGlobalTtsQueue(boolean value);

      public abstract Builder setChangeLocaleAction(@ChangeLocaleAction int changeLocaleAction);

      public abstract UtteranceInfoCombo build();
    }
  }

  /** Details of the utterance that is sent to the TTS engine. */
  public record SpeakRequest(
      Locale locale, CharSequence text, int queueMode, Bundle bundle, String utteranceId) {}

}

