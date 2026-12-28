/*
 * Copyright 2026 Meridian contributors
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

import android.content.Context;
import android.content.SharedPreferences;
import android.speech.tts.Voice;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import java.util.Collections;
import java.util.List;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Bridge between {@link FailoverTextToSpeech} (in {@code utils}) and the exclusive built-in AI
 * voice engine (in {@code talkback}). The AI engine is never registered as a system Android
 * {@code TTS_SERVICE}, so it appears only inside the screen reader's own engine and voice pickers.
 */
public final class InternalAiTts {

  /** Internal virtual engine identifier used in preferences and voice profiles. */
  public static final String ENGINE_ID = "meridian_internal_ai_tts";

  /** AI voice quality levels: Low (fastest), Medium (balanced default), High (smoothest). */
  public static final int QUALITY_DEFAULT = -1;
  public static final int QUALITY_LOW = 0;
  public static final int QUALITY_MEDIUM = 1;
  public static final int QUALITY_HIGH = 2;

  public static final String PREF_AI_QUALITY = "pref_ai_tts_quality";
  public static final String PROFILE_FIELD_AI_QUALITY = "aiquality";
  public static final String PREF_AI_MEDIUM_FAST = "pref_ai_tts_medium_fast";
  public static final String PREF_AI_LOW_FAST = "pref_ai_tts_low_fast";

  /** Callback for utterance lifecycle events emitted by the internal AI engine. */
  public interface UtteranceCallback {
    default @Nullable String readerProfileId() {
      return null;
    }

    default long navigationUptimeMs() {
      return -1L;
    }

    default String qualitySource() {
      return "explicit";
    }

    void onStart(@Nullable String utteranceId);

    void onDone(@Nullable String utteranceId, boolean success);
  }

  /** Listener for FP32 TTS model download progress and completion events. */
  public interface DownloadListener {
    void onDownloadStatusChanged(@Nullable String statusText, int percent, boolean ready, boolean failed);
  }

  /** Concrete implementation supplied by the {@code talkback} module at application startup. */
  public interface Provider {
    String getDisplayName(Context context);

    List<Voice> getVoices(Context context);

    String getVoiceDisplayLabel(Context context, String voiceId);

    void ensureTtsModelDownloading(Context context);

    default void ensureTtsModelDownloading(Context context, int quality) {
      ensureTtsModelDownloading(context);
    }

    boolean isTtsModelReady(Context context);

    @Nullable
    String getDownloadStatusText(Context context);

    void addDownloadListener(Context context, DownloadListener listener);

    void removeDownloadListener(DownloadListener listener);

    void speak(
        Context context,
        String text,
        @Nullable String voiceId,
        float rate,
        float pitch,
        float volume,
        int stream,
        boolean flush,
        int quality,
        @Nullable String utteranceId,
        UtteranceCallback callback);

    default void prepareReaderSpeech(Context context, String text, long generation) {}

    default void clearReaderCache() {}

    void stop();

    boolean isSpeaking();

    void openCloneVoice(Context context);

    default boolean isLicensed(Context context) {
      return true;
    }
  }

  private static volatile @Nullable Provider provider;

  private InternalAiTts() {}

  public static void register(@Nullable Provider instance) {
    provider = instance;
  }

  public static boolean isRegistered() {
    return provider != null;
  }

  public static boolean isAiEngine(@Nullable String engine) {
    return ENGINE_ID.equals(engine);
  }

  public static boolean isLicensed(Context context) {
    Provider p = provider;
    return p != null && p.isLicensed(context);
  }

  public static int clampQuality(int quality) {
    if (quality < QUALITY_LOW || quality > QUALITY_HIGH) {
      return QUALITY_LOW;
    }
    return quality;
  }

  public static int getGlobalQuality(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    return parseQuality(prefs.getString(PREF_AI_QUALITY, String.valueOf(QUALITY_LOW)));
  }

  public static int getActiveQuality(Context context) {
    return activeQuality(SharedPreferencesUtils.getSharedPreferences(context));
  }

  static int activeQuality(SharedPreferences prefs) {
    return getProfileQuality(prefs, VoiceProfiles.activeId(prefs));
  }

  public static @Nullable String getActiveVoice(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    VoiceProfiles.VoiceProfile profile = VoiceProfiles.readActive(prefs);
    return profile != null && isAiEngine(profile.engine())
        ? profile.voice()
        : prefs.getString(VoiceSwitching.selectedKey(ENGINE_ID), "");
  }

  public static void setGlobalQuality(Context context, int quality) {
    int clamped = clampQuality(quality);
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().putString(PREF_AI_QUALITY, String.valueOf(clamped)).apply();
    ensureTtsModelDownloading(context, clamped);
  }

  public static boolean isMediumFastEnabled(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    return prefs.getBoolean(PREF_AI_MEDIUM_FAST, true);
  }

  public static void setMediumFastEnabled(Context context, boolean enabled) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().putBoolean(PREF_AI_MEDIUM_FAST, enabled).apply();
    clearReaderCache();
  }

  public static boolean isLowFastEnabled(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    return prefs.getBoolean(PREF_AI_LOW_FAST, true);
  }

  public static void setLowFastEnabled(Context context, boolean enabled) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().putBoolean(PREF_AI_LOW_FAST, enabled).apply();
    clearReaderCache();
  }

  public static int getProfileQuality(SharedPreferences prefs, @Nullable String profileId) {
    String raw;
    if (profileId == null || profileId.isEmpty() || "default".equals(profileId)) {
      raw = prefs.getString(PREF_AI_QUALITY, String.valueOf(QUALITY_LOW));
    } else {
      String key = VoiceProfiles.key(profileId, PROFILE_FIELD_AI_QUALITY);
      raw = prefs.getString(key, prefs.getString(PREF_AI_QUALITY, String.valueOf(QUALITY_LOW)));
    }
    return parseQuality(raw);
  }

  public static void setProfileQuality(
      SharedPreferences prefs, @Nullable String profileId, int quality) {
    String val = String.valueOf(clampQuality(quality));
    if (profileId == null || profileId.isEmpty() || "default".equals(profileId)) {
      prefs.edit().putString(PREF_AI_QUALITY, val).apply();
    } else {
      prefs.edit().putString(VoiceProfiles.key(profileId, PROFILE_FIELD_AI_QUALITY), val).apply();
    }
  }

  private static int parseQuality(@Nullable String raw) {
    if (raw == null || raw.isEmpty()) return QUALITY_LOW;
    try {
      return clampQuality(Integer.parseInt(raw.trim()));
    } catch (NumberFormatException ignored) {
      return QUALITY_LOW;
    }
  }

  public static String getDisplayName(Context context) {
    Provider p = provider;
    return p != null ? p.getDisplayName(context) : "Giọng nói AI";
  }

  public static List<Voice> getVoices(Context context) {
    Provider p = provider;
    return p != null ? p.getVoices(context) : Collections.emptyList();
  }

  public static String getVoiceDisplayLabel(Context context, String voiceId) {
    Provider p = provider;
    return p != null ? p.getVoiceDisplayLabel(context, voiceId) : voiceId;
  }

  public static void ensureTtsModelDownloading(Context context) {
    Provider p = provider;
    if (p != null) {
      p.ensureTtsModelDownloading(context);
    }
  }

  public static void ensureTtsModelDownloading(Context context, int quality) {
    Provider p = provider;
    if (p != null) {
      p.ensureTtsModelDownloading(context, clampQuality(quality));
    }
  }

  public static boolean isTtsModelReady(Context context) {
    Provider p = provider;
    return p != null && p.isTtsModelReady(context);
  }

  public static @Nullable String getDownloadStatusText(Context context) {
    Provider p = provider;
    return p != null ? p.getDownloadStatusText(context) : null;
  }

  public static void addDownloadListener(Context context, DownloadListener listener) {
    Provider p = provider;
    if (p != null) {
      p.addDownloadListener(context, listener);
    }
  }

  public static void removeDownloadListener(DownloadListener listener) {
    Provider p = provider;
    if (p != null) {
      p.removeDownloadListener(listener);
    }
  }

  public static void speak(
      Context context,
      String text,
      @Nullable String voiceId,
      float rate,
      float pitch,
      float volume,
      int stream,
      boolean flush,
      @Nullable String utteranceId,
      UtteranceCallback callback) {
    speak(
        context,
        text,
        voiceId,
        rate,
        pitch,
        volume,
        stream,
        flush,
        QUALITY_DEFAULT,
        utteranceId,
        callback);
  }

  public static void speak(
      Context context,
      String text,
      @Nullable String voiceId,
      float rate,
      float pitch,
      float volume,
      int stream,
      boolean flush,
      int quality,
      @Nullable String utteranceId,
      UtteranceCallback callback) {
    Provider p = provider;
    if (p == null) {
      callback.onDone(utteranceId, false);
      return;
    }
    p.speak(
        context, text, voiceId, rate, pitch, volume, stream, flush, quality, utteranceId, callback);
  }

  static void prepareReaderSpeech(Context context, String text, long generation) {
    Provider p = provider;
    if (p != null) p.prepareReaderSpeech(context, text, generation);
  }

  static void clearReaderCache() {
    Provider p = provider;
    if (p != null) p.clearReaderCache();
  }

  public static void stop() {
    Provider p = provider;
    if (p != null) {
      p.stop();
    }
  }

  public static boolean isSpeaking() {
    Provider p = provider;
    return p != null && p.isSpeaking();
  }

  public static void openCloneVoice(Context context) {
    Provider p = provider;
    if (p != null) {
      p.openCloneVoice(context);
    }
  }
}
