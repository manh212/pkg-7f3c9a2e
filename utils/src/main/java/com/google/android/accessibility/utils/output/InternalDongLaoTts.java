package com.google.android.accessibility.utils.output;

import android.content.Context;
import android.content.SharedPreferences;
import android.speech.tts.Voice;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.VoiceProfiles.VoiceProfile;
import java.util.Collections;
import java.util.List;
import java.util.function.BiConsumer;

public final class InternalDongLaoTts {
  public static final String ENGINE_ID = "meridian_donglao_tts_beta";
  public static final String DISPLAY_NAME = "DongLao-TTS (ngoại tuyến, miền Bắc)";
  public static final int QUALITY_LOW = 0;
  public static final int QUALITY_HIGH = 1;
  public static final String PREF_QUALITY = "pref_donglao_tts_quality";
  public static final String PROFILE_FIELD_QUALITY = "donglaoquality";
  private static final String PREFIX = "pref_donglao_beta_fallback_";
  private static volatile Provider provider;
  private InternalDongLaoTts() {}

  public interface Provider {
    boolean allowed(Context context);
    List<Voice> voices(Context context);
    String label(Context context, String id);
    boolean speak(Context context, String text, String voice, float rate, float pitch,
        float volume, int stream, Runnable started, BiConsumer<Boolean, Integer> completed);
    default void prepare(Context context) {}
    default void prepareAdjacent(Context context, String text, long generation) {}
    void stop();
  }

  public static void register(Provider p) { provider = p; }
  public static boolean isEngine(String engine) { return ENGINE_ID.equals(engine); }
  public static boolean allowed(Context c) {
    Provider p = provider;
    return p != null && p.allowed(c);
  }
  public static List<Voice> voices(Context c) {
    Provider p = provider;
    return p != null && p.allowed(c) ? p.voices(c) : Collections.emptyList();
  }
  public static String label(Context c, String id) {
    Provider p = provider;
    return p == null ? id : p.label(c, id);
  }
  public static boolean speak(Context c, String text, String voice, float rate, float pitch,
      float volume, int stream, Runnable started, BiConsumer<Boolean, Integer> completed) {
    Provider p = provider;
    return p != null && p.allowed(c) && p.speak(c, text, voice, rate, pitch, volume,
        stream, started, completed);
  }
  public static void prepare(Context c) {
    Provider p = provider;
    if (p != null && p.allowed(c)) p.prepare(c);
  }
  public static int clampQuality(int quality) {
    return quality == QUALITY_HIGH ? QUALITY_HIGH : QUALITY_LOW;
  }
  public static int getActiveQuality(Context context) {
    return activeQuality(SharedPreferencesUtils.getSharedPreferences(context));
  }
  public static int activeQuality(SharedPreferences prefs) {
    return getProfileQuality(prefs, VoiceProfiles.activeId(prefs));
  }
  public static int getProfileQuality(SharedPreferences prefs, String profileId) {
    String raw;
    if (profileId == null || profileId.isEmpty() || "default".equals(profileId)) {
      raw = prefs.getString(PREF_QUALITY, String.valueOf(QUALITY_LOW));
    } else {
      String key = VoiceProfiles.key(profileId, PROFILE_FIELD_QUALITY);
      raw = prefs.getString(key, prefs.getString(PREF_QUALITY, String.valueOf(QUALITY_LOW)));
    }
    return parseQuality(raw);
  }
  public static void setProfileQuality(SharedPreferences prefs, String profileId, int quality) {
    String val = String.valueOf(clampQuality(quality));
    if (profileId == null || profileId.isEmpty() || "default".equals(profileId)) {
      prefs.edit().putString(PREF_QUALITY, val).apply();
    } else {
      prefs.edit().putString(VoiceProfiles.key(profileId, PROFILE_FIELD_QUALITY), val).apply();
    }
  }
  private static int parseQuality(String raw) {
    if (raw == null || raw.isEmpty()) return QUALITY_LOW;
    try {
      return clampQuality(Integer.parseInt(raw.trim()));
    } catch (NumberFormatException ignored) {
      return QUALITY_LOW;
    }
  }
  public static String selectedVoice(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    VoiceProfile profile = VoiceProfiles.readActive(prefs);
    if (!isEngine(profile == null ? prefs.getString(FailoverTextToSpeech.PREF_TTS_ENGINE_KEY, "")
        : profile.engine())) return null;
    String voice = profile == null ? prefs.getString(VoiceSwitching.selectedKey(ENGINE_ID), "")
        : profile.voice();
    return voice == null || voice.isEmpty() ? "bich-tinh" : voice;
  }
  static void prepareAdjacent(Context context, String text, long generation) {
    Provider p = provider;
    if (p != null && p.allowed(context)) p.prepareAdjacent(context, text, generation);
  }
  public static void stop() {
    Provider p = provider;
    if (p != null) p.stop();
  }
  private static String key(String id, String field) {
    return PREFIX + (id == null ? "" : id) + "_" + field;
  }
  public static void saveFallback(SharedPreferences prefs, String id, String engine,
      String voice, String language) {
    if (isEngine(engine)) return;
    prefs.edit().putString(key(id, "engine"), engine == null ? "" : engine)
        .putString(key(id, "voice"), voice == null ? "" : voice)
        .putString(key(id, "language"), language == null ? "" : language).apply();
  }
  public static String fallbackEngine(SharedPreferences prefs, String id) {
    String value = prefs.getString(key(id, "engine"), "");
    return isEngine(value) ? "" : value;
  }
  public static String fallbackVoice(SharedPreferences prefs, String id) {
    return prefs.getString(key(id, "voice"), "");
  }
  public static VoiceProfile localProfile(Context c, VoiceProfile profile) {
    if (profile == null || !isEngine(profile.engine())) return profile;
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(c);
    return new VoiceProfile(profile.id(), profile.name(), fallbackEngine(prefs, profile.id()),
        prefs.getString(key(profile.id(), "language"), ""), fallbackVoice(prefs, profile.id()),
        profile.volume(), profile.rate(), profile.pitch(), profile.phrases());
  }
}
