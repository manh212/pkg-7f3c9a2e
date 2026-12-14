package com.google.android.accessibility.utils.output;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Lowers {@link AudioManager#STREAM_MUSIC} by a user-configured percentage while speech plays on
 * {@link AudioManager#STREAM_ACCESSIBILITY}, and reliably restores the original level afterward.
 */
public final class MediaStreamDucker {
  private static final String TAG = "MediaStreamDucker";

  public static final String PREF_AUDIO_DUCKING_PERCENT_KEY = "pref_audio_ducking_percent";
  public static final int DEFAULT_DUCKING_PERCENT = 30;
  public static final int MIN_DUCKING_PERCENT = 0;
  public static final int MAX_DUCKING_PERCENT = 90;

  private static final String PREF_RECOVERY_ACTIVE = "meridian_duck_recovery_active";
  private static final String PREF_RECOVERY_ORIGINAL = "meridian_duck_recovery_original";
  private static final String PREF_RECOVERY_APPLIED = "meridian_duck_recovery_applied";

  private static final long RESTORE_DELAY_MS = 350L;
  private static final long WATCHDOG_INTERVAL_MS = 2_000L;
  private static final long RETRY_RESTORE_DELAY_MS = 120L;

  private final Context context;
  private final AudioManager audioManager;
  private final Handler handler;
  private final BooleanSupplier isSpeakingSupplier;
  private final SharedPreferences prefs;

  private @Nullable BiConsumer<Integer, Integer> onMediaWrite;
  private boolean isDucked = false;
  private int originalVolume = -1;
  private int appliedDuckedVolume = -1;
  private int restoreRetryCount = 0;

  private final Runnable pendingRestoreRunnable = this::onPendingRestore;
  private final Runnable retryRestore = this::restoreNow;
  private final Runnable watchdogRunnable = this::onWatchdog;

  private void onPendingRestore() {
    if (!isSpeakingSupplier.getAsBoolean()) {
      restoreNow();
    } else {
      scheduleWatchdog();
    }
  }

  private void onWatchdog() {
    if (!isDucked) {
      return;
    }
    if (!isSpeakingSupplier.getAsBoolean() || !isAccessibilitySpeechStream()) {
      restoreNow();
    } else {
      scheduleWatchdog();
    }
  }

  public MediaStreamDucker(
      Context context,
      AudioManager audioManager,
      Handler handler,
      BooleanSupplier isSpeakingSupplier) {
    this.context = context.getApplicationContext();
    this.audioManager = audioManager;
    this.handler = handler;
    this.isSpeakingSupplier = isSpeakingSupplier;
    this.prefs = SharedPreferencesUtils.getSharedPreferences(this.context);
    recoverFromCrashIfNeeded();
  }

  public void setMediaWriteListener(@Nullable BiConsumer<Integer, Integer> listener) {
    onMediaWrite = listener;
  }

  /** Reading controls must show the user's level, not the temporary playback attenuation. */
  public int volumeForControls(int observed) {
    return isDucked && observed == appliedDuckedVolume ? originalVolume : observed;
  }

  /** Restore before an explicit step, and never retry over the user's following adjustment. */
  public void prepareForAdjustment() {
    if (isDucked) {
      restoreNow();
      if (isDucked) {
        handler.removeCallbacks(retryRestore);
        clearStateAndRecovery();
      }
    }
  }

  private boolean musicActive() {
    try {
      return audioManager.isMusicActive();
    } catch (RuntimeException unavailable) {
      // If playback cannot be established, leave the system volume alone.
      return false;
    }
  }

  public boolean isAccessibilitySpeechStream() {
    return FailoverTextToSpeech.getSpeechAudioStream(context) == AudioManager.STREAM_ACCESSIBILITY;
  }

  public void duck() {
    handler.removeCallbacks(retryRestore);
    handler.removeCallbacks(pendingRestoreRunnable);
    handler.removeCallbacks(watchdogRunnable);
    restoreRetryCount = 0;

    if (!isAccessibilitySpeechStream() || !musicActive()) {
      if (isDucked) {
        restoreNow();
      }
      return;
    }

    int currentVol = safeGetMusicVolume();
    if (currentVol < 0) {
      if (isDucked) {
        scheduleWatchdog();
      }
      return;
    }

    if (isDucked) {
      if (currentVol == appliedDuckedVolume) {
        // Still ducked at our exact level; keep ducked and refresh watchdog.
        scheduleWatchdog();
        return;
      }
      // User manually changed media volume while speaking; adopt the new level as baseline.
      clearStateAndRecovery();
    }

    // A temporary attenuation must never switch Android into its muted state. Even a
    // 0% background setting leaves one step; an explicit user mute is still respected.
    int minVol = Math.max(1, safeGetMinMusicVolume());
    if (currentVol <= minVol) {
      return;
    }

    int percent = readDuckingPercent();
    int targetVol = Math.round(currentVol * (percent / 100f));
    if (targetVol < minVol) {
      targetVol = minVol;
    }
    if (percent < 100 && targetVol >= currentVol && currentVol > minVol) {
      targetVol = currentVol - 1;
    }
    if (targetVol >= currentVol) {
      return;
    }

    originalVolume = currentVol;
    appliedDuckedVolume = targetVol;
    isDucked = true;
    saveRecoveryState(originalVolume, appliedDuckedVolume);

    if (!safeSetMusicVolume(currentVol, targetVol)) {
      clearStateAndRecovery();
      return;
    }
    scheduleWatchdog();
  }

  public void scheduleRestore() {
    if (!isDucked) {
      return;
    }
    handler.removeCallbacks(pendingRestoreRunnable);
    handler.postDelayed(pendingRestoreRunnable, RESTORE_DELAY_MS);
  }

  public void restoreNow() {
    handler.removeCallbacks(retryRestore);
    handler.removeCallbacks(pendingRestoreRunnable);
    handler.removeCallbacks(watchdogRunnable);

    if (!isDucked) {
      clearRecoveryPrefs();
      return;
    }

    int savedOriginal = originalVolume;
    int savedApplied = appliedDuckedVolume;
    int currentVol = safeGetMusicVolume();

    // Only restore if the user did not manually change media volume while ducked.
    if (currentVol == savedApplied && savedOriginal >= 0) {
      if (safeSetMusicVolume(currentVol, savedOriginal)) {
        int verifyVol = safeGetMusicVolume();
        if (verifyVol == savedApplied && restoreRetryCount < 2) {
          restoreRetryCount++;
          handler.postDelayed(retryRestore, RETRY_RESTORE_DELAY_MS);
          return;
        }
      }
    }

    clearStateAndRecovery();
  }

  private void recoverFromCrashIfNeeded() {
    if (!prefs.getBoolean(PREF_RECOVERY_ACTIVE, false)) {
      return;
    }
    int savedOriginal = prefs.getInt(PREF_RECOVERY_ORIGINAL, -1);
    int savedApplied = prefs.getInt(PREF_RECOVERY_APPLIED, -1);
    clearRecoveryPrefs();
    if (savedOriginal < 0 || savedApplied < 0) {
      return;
    }
    int currentVol = safeGetMusicVolume();
    if (currentVol == savedApplied) {
      LogUtils.w(TAG, "Recovering media volume from %d to %d after interrupted session.",
          savedApplied, savedOriginal);
      safeSetMusicVolume(currentVol, savedOriginal);
    }
  }

  private int readDuckingPercent() {
    int value = prefs.getInt(PREF_AUDIO_DUCKING_PERCENT_KEY, DEFAULT_DUCKING_PERCENT);
    if (value < MIN_DUCKING_PERCENT) {
      return MIN_DUCKING_PERCENT;
    }
    if (value > MAX_DUCKING_PERCENT) {
      return MAX_DUCKING_PERCENT;
    }
    return value;
  }

  private void scheduleWatchdog() {
    handler.removeCallbacks(watchdogRunnable);
    handler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS);
  }

  private void saveRecoveryState(int orig, int applied) {
    prefs.edit()
        .putBoolean(PREF_RECOVERY_ACTIVE, true)
        .putInt(PREF_RECOVERY_ORIGINAL, orig)
        .putInt(PREF_RECOVERY_APPLIED, applied)
        .apply();
  }

  private void clearRecoveryPrefs() {
    if (prefs.contains(PREF_RECOVERY_ACTIVE)) {
      prefs.edit()
          .remove(PREF_RECOVERY_ACTIVE)
          .remove(PREF_RECOVERY_ORIGINAL)
          .remove(PREF_RECOVERY_APPLIED)
          .apply();
    }
  }

  private void clearStateAndRecovery() {
    isDucked = false;
    originalVolume = -1;
    appliedDuckedVolume = -1;
    restoreRetryCount = 0;
    clearRecoveryPrefs();
  }

  private int safeGetMusicVolume() {
    try {
      // Some routes retain a nonzero index under an explicit mute. Do not unmute them.
      return audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
          ? 0
          : audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "Failed to read STREAM_MUSIC volume: %s", e);
      return -1;
    }
  }

  private int safeGetMinMusicVolume() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      try {
        return audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC);
      } catch (RuntimeException ignored) {
      }
    }
    return 0;
  }

  private boolean safeSetMusicVolume(int previous, int volume) {
    try {
      audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0);
      BiConsumer<Integer, Integer> listener = onMediaWrite;
      if (listener != null) {
        listener.accept(previous, volume);
      }
      return true;
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "Failed to set STREAM_MUSIC volume to %d: %s", volume, e);
      return false;
    }
  }
}
