/*
 * Copyright (C) 2011 The Android Open Source Project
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

package com.google.android.accessibility.talkback.monitor;

import static androidx.core.content.ContextCompat.RECEIVER_EXPORTED;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.view.Display;
import androidx.core.content.ContextCompat;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline.FeedbackReturner;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.appstore.LauncherBadgeReceiver;
import com.google.android.accessibility.talkback.audio.AudioDeviceRouter;
import com.google.android.accessibility.talkback.contextmenu.ListMenuManager;
import com.google.android.accessibility.talkback.controller.TelevisionNavigationController;
import com.google.android.accessibility.talkback.status.StatusReader;
import com.google.android.accessibility.talkback.status.StatusItem;
import com.google.android.accessibility.talkback.timer.Stopwatch;
import com.google.android.accessibility.talkback.utils.DateTimeUtils;
import com.google.android.accessibility.talkback.volume.VolumeKeyManager;
import com.google.android.accessibility.talkback.utils.DateTimeUtils.TimeFeedbackFormat;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.StringBuilderUtils;
import com.google.android.accessibility.utils.broadcast.SameThreadBroadcastReceiver;
import com.google.android.accessibility.utils.monitor.DisplayMonitor;
import com.google.android.accessibility.utils.monitor.DisplayMonitor.DisplayStateChangedListener;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.accessibility.utils.output.SpeechController.UtteranceCompleteRunnable;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.checkerframework.checker.nullness.qual.Nullable;

// TODO: Refactor this class into two separate receivers
// with listener interfaces. This will remove the need to hold dependencies
// and call into other classes.
/** {@link BroadcastReceiver} for receiving updates for our context - device state */
public class RingerModeAndScreenMonitor extends SameThreadBroadcastReceiver
    implements DisplayStateChangedListener {

  private static final String TAG = "RingerModeAndScreenMon";

  private static final long LOCKSCREEN_CLOCK_REPEAT_WINDOW_MS = 3000L;

  private static final Pattern LOCKSCREEN_CLOCK_TEXT_PATTERN =
      Pattern.compile("^(\\d{1,2}):(\\d{2})\\s*([aApP][mM])?$");

  private static volatile long lastScreenOnTimeAnnouncementUptimeMs = -1L;

  /** The intent filter to match phone and screen state changes. */
  private static final IntentFilter STATE_CHANGE_FILTER = new IntentFilter();

  static {
    STATE_CHANGE_FILTER.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
    STATE_CHANGE_FILTER.addAction(Intent.ACTION_SCREEN_ON);
    STATE_CHANGE_FILTER.addAction(Intent.ACTION_SCREEN_OFF);
    STATE_CHANGE_FILTER.addAction(Intent.ACTION_USER_PRESENT);
  }

  private final TalkBackService service;
  private final FeedbackReturner pipeline;
  private final TelevisionNavigationController televisionNavigationController;
  private final AudioManager audioManager;
  private final ListMenuManager menuManager;
  private final CallStateMonitor callStateMonitor;
  private final Set<DialogInterface> openDialogs = new HashSet<>();
  private final boolean isWatch;
  @Nullable private final StatusReader statusReader;

  /** The current ringer mode. */
  private volatile int ringerMode = AudioManager.RINGER_MODE_NORMAL;

  /** The time format of time feedback. */
  @TimeFeedbackFormat private int timeFormat = DateTimeUtils.TIME_FEEDBACK_FORMAT_UNDEFINED;

  // The system will send a screen on or screen off broadcast whenever the interactive state of the
  // device changes.
  private boolean isInteractive;
  // Records the default display state.
  private boolean defaultDisplayOn;

  static final class WakeSpeech {
    private int sequence;
    private boolean started;
    private boolean pending;
    private int attempts;
    private long clockStartedAt = -1L;

    void reset(boolean consumed) {
      sequence++;
      started = consumed;
      pending = false;
      attempts = 0;
      clockStartedAt = -1L;
    }

    boolean hasStarted() {
      return started;
    }

    boolean reserved() {
      return pending || started || attempts >= 2;
    }

    int request() {
      attempts++;
      pending = true;
      return ++sequence;
    }

    boolean awaiting(int ticket) {
      return ticket == sequence && pending;
    }

    boolean start(int ticket, boolean hasTime, long now) {
      if (!awaiting(ticket)) {
        return false;
      }
      pending = false;
      started = true;
      if (hasTime) {
        clockStartedAt = now;
      }
      return true;
    }

    boolean fail(int ticket, boolean retryable) {
      if (!awaiting(ticket)) {
        return false;
      }
      pending = false;
      if (!retryable) {
        attempts = 2;
      }
      return !reserved();
    }

    long clockStartedAt() {
      return clockStartedAt;
    }
  }

  private final WakeSpeech wake = new WakeSpeech();
  private @Nullable UtteranceCompleteRunnable offSpeech;
  private @Nullable UtteranceCompleteRunnable wakeSpeech;
  private @Nullable UtteranceCompleteRunnable unlockSpeech;
  private int transition;
  private boolean locked;
  private final Runnable recheckDisplay = () -> tryInteractiveWake(EVENT_ID_UNTRACKED);

  private final DisplayMonitor displayMonitor;
  private boolean enabledTellingTime = true;

  /** The list containing screen changed listeners from other function callback. */
  private final List<ScreenChangedListener> screenChangedListeners = new CopyOnWriteArrayList<>();

  /** The list containing device unlocked listeners from other function callback. */
  private final List<DeviceUnlockedListener> deviceUnlockedListeners = new CopyOnWriteArrayList<>();

  private volatile boolean monitoring = false;

  private final ExecutorService executor;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());

  @Override
  public void onDisplayStateChanged(boolean displayOn) {
    final boolean previous = defaultDisplayOn;
    defaultDisplayOn = displayOn;
    if (!monitoring || !TalkBackService.isServiceActive()) {
      return;
    }
    boolean interactive = isDeviceInteractive();
    if (!displayOn && !interactive && !locked) {
      resetWake(false);
      return;
    }
    if (displayOn && interactive) {
      enterInteractiveState();
      if (shouldAnnounceForDisplayOn(displayOn, previous, interactive, wake.reserved())) {
        speakForDisplayOn(EVENT_ID_UNTRACKED);
      }
    }
  }

  private boolean readDefaultDisplay() {
    DisplayManager displays = service.getSystemService(DisplayManager.class);
    Display display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
    return display == null ? defaultDisplayOn : display.getState() == Display.STATE_ON;
  }

  private void enterInteractiveState() {
    isInteractive = true;
    locked = false;
    if (offSpeech != null) {
      cancelAnnouncement(offSpeech);
      offSpeech = null;
    }
  }

  private void tryInteractiveWake(EventId eventId) {
    if (!monitoring || !TalkBackService.isServiceActive() || !isDeviceInteractive()) {
      return;
    }
    enterInteractiveState();
    defaultDisplayOn = readDefaultDisplay();
    if (shouldAnnounceForScreenOn(defaultDisplayOn, wake.reserved())) {
      speakForDisplayOn(eventId);
    }
  }

  private void resetWake(boolean consumed) {
    transition++;
    mainHandler.removeCallbacks(recheckDisplay);
    wake.reset(consumed);
    lastScreenOnTimeAnnouncementUptimeMs = -1L;
    cancelAnnouncement(wakeSpeech);
    wakeSpeech = null;
    cancelAnnouncement(unlockSpeech);
    unlockSpeech = null;
  }

  private void cancelAnnouncement(@Nullable UtteranceCompleteRunnable action) {
    if (action != null && service.getSpeechController() != null) {
      service.getSpeechController().cancelScreenAnnouncement(action);
    }
  }


  private boolean isDeviceInteractive() {
    PowerManager powerManager = (PowerManager) service.getSystemService(Context.POWER_SERVICE);
    return powerManager != null ? powerManager.isInteractive() : isInteractive;
  }

  static boolean shouldAnnounceForDisplayOn(
      boolean displayOn, boolean preDisplayOn, boolean interactive, boolean alreadyAnnounced) {
    return displayOn && !preDisplayOn && interactive && !alreadyAnnounced;
  }

  static boolean shouldAnnounceForScreenOn(boolean displayOn, boolean alreadyAnnounced) {
    return displayOn && !alreadyAnnounced;
  }

  public static boolean shouldSuppressLockscreenClockRepeat(CharSequence focusedText) {
    Calendar now = Calendar.getInstance();
    return isLockscreenClockRepeat(
        focusedText,
        lastScreenOnTimeAnnouncementUptimeMs,
        SystemClock.uptimeMillis(),
        now.get(Calendar.HOUR_OF_DAY),
        now.get(Calendar.MINUTE));
  }

  static boolean isLockscreenClockRepeat(
      CharSequence focusedText,
      long announcementUptimeMs,
      long nowUptimeMs,
      int hourOfDay,
      int minute) {
    if (announcementUptimeMs < 0
        || nowUptimeMs < announcementUptimeMs
        || nowUptimeMs - announcementUptimeMs > LOCKSCREEN_CLOCK_REPEAT_WINDOW_MS) {
      return false;
    }
    return isCurrentTimeText(focusedText, hourOfDay, minute);
  }

  static boolean isCurrentTimeText(CharSequence text, int hourOfDay, int minute) {
    if (text == null) {
      return false;
    }
    Matcher matcher = LOCKSCREEN_CLOCK_TEXT_PATTERN.matcher(text.toString().trim());
    if (!matcher.matches()) {
      return false;
    }
    int textHour = Integer.parseInt(matcher.group(1));
    int textMinute = Integer.parseInt(matcher.group(2));
    String amPm = matcher.group(3);
    int nowMinutes = hourOfDay * 60 + minute;
    if (amPm != null) {
      int textHour24 = (textHour % 12) + (amPm.equalsIgnoreCase("pm") ? 12 : 0);
      return minutesBehind(nowMinutes, textHour24 * 60 + textMinute) <= 1;
    }
    if (minutesBehind(nowMinutes, textHour * 60 + textMinute) <= 1) {
      return true;
    }
    int textHourSameHalfDay = (textHour % 12) + (hourOfDay >= 12 ? 12 : 0);
    return minutesBehind(nowMinutes, textHourSameHalfDay * 60 + textMinute) <= 1;
  }

  private static int minutesBehind(int nowMinutesOfDay, int textMinutesOfDay) {
    int diff = nowMinutesOfDay - textMinutesOfDay;
    return diff < 0 ? diff + 24 * 60 : diff;
  }

  /** Creates a new instance. */
  public RingerModeAndScreenMonitor(
      ListMenuManager menuManager,
      FeedbackReturner pipeline,
      CallStateMonitor callStateMonitor,
      DisplayMonitor displayMonitor,
      @Nullable StatusReader statusReader,
      TalkBackService service) {
    if (menuManager == null) {
      throw new IllegalStateException();
    }
    if (pipeline == null) {
      throw new IllegalStateException();
    }

    this.service = service;
    this.menuManager = menuManager;
    this.pipeline = pipeline;
    this.callStateMonitor = callStateMonitor;
    this.displayMonitor = displayMonitor;
    televisionNavigationController = service.getTelevisionNavigationController();

    audioManager = (AudioManager) service.getSystemService(Service.AUDIO_SERVICE);
    // Otherwise the ringer mode stays normal until it changes after Meridian starts.
    ringerMode = audioManager.getRingerMode();
    this.statusReader = statusReader;
    // noinspection deprecation
    isInteractive =
        ((PowerManager) service.getSystemService(Context.POWER_SERVICE)).isInteractive();
    wake.reset(isInteractive);
    isWatch = FormFactorUtils.isAndroidWear();
    executor = Executors.newSingleThreadExecutor();
  }

  public void startMonitoring(Context context) {
    if (!monitoring) {
      ContextCompat.registerReceiver(context, this, STATE_CHANGE_FILTER, RECEIVER_EXPORTED);
      updateScreenState();
      displayMonitor.addDisplayStateChangedListener(this);
      monitoring = true;
    }
  }

  public void stopMonitoring(Context context) {
    clearAnnouncements();
    if (monitoring) {
      monitoring = false;
      context.unregisterReceiver(this);
      displayMonitor.removeDisplayStateChangedListener(this);
    }
  }

  private void clearAnnouncements() {
    resetWake(true);
    cancelAnnouncement(offSpeech);
    offSpeech = null;
    mainHandler.removeCallbacksAndMessages(null);
  }

  public void shutdown() {
    executor.shutdownNow();
    clearAnnouncements();
  }

  public void clearListeners() {
    screenChangedListeners.clear();
    deviceUnlockedListeners.clear();
  }

  @Override
  public void onReceiveIntent(Intent intent) {
    if (!TalkBackService.isServiceActive()) {
      return;
    }

    String action = intent.getAction();
    if (action == null) {
      return;
    }

    EventId eventId = EVENT_ID_UNTRACKED; // Frequently not user-initiated.

    switch (action) {
      case AudioManager.RINGER_MODE_CHANGED_ACTION ->
          handleRingerModeChanged(
              intent.getIntExtra(AudioManager.EXTRA_RINGER_MODE, AudioManager.RINGER_MODE_NORMAL));
      case Intent.ACTION_SCREEN_ON -> {
        if (isDeviceInteractive()) {
          enterInteractiveState();
        }
        service.onTouchExplorationScreenChanged(true);
        AudioDeviceRouter router = AudioDeviceRouter.getInstance();
        if (router != null) {
          router.ensureRouting();
          router.scheduleReassertion();
        }
        handleScreenOn(eventId);
      }
      case Intent.ACTION_SCREEN_OFF -> {
        if (locked || isDeviceInteractive()) {
          return;
        }
        locked = true;
        isInteractive = false;
        resetWake(false);
        service.onTouchExplorationScreenChanged(false);
        VolumeKeyManager.reset();
        AudioDeviceRouter router = AudioDeviceRouter.getInstance();
        if (router != null) {
          router.ensureRouting();
          router.scheduleReassertion();
        }
        handleScreenOff(eventId);
      }
      case Intent.ACTION_USER_PRESENT -> {
        enterInteractiveState();
        mainHandler.removeCallbacks(recheckDisplay);
        lastScreenOnTimeAnnouncementUptimeMs = -1L;
        if (!wake.reserved()) {
          defaultDisplayOn = readDefaultDisplay();
          speakForDisplayOn(eventId);
        }
        LauncherBadgeReceiver.notifyLauncher(service);
        AudioDeviceRouter router = AudioDeviceRouter.getInstance();
        if (router != null) {
          router.ensureRouting();
          router.scheduleReassertion();
        }
        handleDeviceUnlocked(eventId);
      }
    }
  }

  public void updateScreenState() {
    // noinspection deprecation
    isInteractive =
        ((PowerManager) service.getSystemService(Context.POWER_SERVICE)).isInteractive();
    locked = !isInteractive;
    defaultDisplayOn = readDefaultDisplay();
    resetWake(isInteractive);
  }

  public boolean isInteractive() {
    return isInteractive || (defaultDisplayOn && isDeviceInteractive());
  }

  /**
   * The state of the default {@link Display} is on or not.
   *
   * <p>Note: The value returned by {@link PowerManager#isInteractive()} only indicates whether the
   * device is in an interactive state which may have nothing to do with the screen being on or off.
   * To determine the actual state of the screen, use {@link Display#getState()}.
   */
  public boolean isDefaultDisplayOn() {
    return defaultDisplayOn;
  }

  /** Enables or disables telling time feature while waking up the display. */
  public void enableTellingTime(boolean enabled) {
    enabledTellingTime = enabled;
    LogUtils.d(TAG, "enabledTellingTime=" + enabledTellingTime);
  }

  /** Handles when the device is unlocked. Just speaks "unlocked." */
  private void handleDeviceUnlocked(EventId eventId) {
    if (isIdle()) {
      if (isWatch) {
        // REFERTO: Use chime instead of speech on watches, since it happens on every
        // screen wake whether or not the screen lock is enabled.
        pipeline.returnFeedback(eventId, Feedback.sound(R.raw.device_unlocked));
      } else {
        SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
        final SpannableStringBuilder ttsText = new SpannableStringBuilder();
        if (ScreenAnnouncementSettings.isOn(prefs, ScreenAnnouncementSettings.SAY_UNLOCKED)) {
          ttsText.append(service.getString(R.string.value_device_unlocked));
        }
        if (ttsText.length() > 0) {
          int epoch = transition;
          unlockSpeech = status -> {
            if (epoch == transition) {
              unlockSpeech = null;
            }
          };
          SpeakOptions speakOptions =
              SpeakOptions.create()
                  .setQueueMode(SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED)
                  .setFlags(
                      FeedbackItem.FLAG_SKIP_DUPLICATE
                          | FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE
                          | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP
                          | FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)
                  .setCompletedAction(unlockSpeech);
          pipeline.returnFeedback(eventId, Feedback.speech(ttsText, speakOptions));
        }
      }
    }
    for (DeviceUnlockedListener deviceUnlockedListener : deviceUnlockedListeners) {
      deviceUnlockedListener.onDeviceUnlocked();
    }
  }

  enum LockPolicy {
    CONTINUE, FINISH_CURRENT, STOP
  }

  static LockPolicy lockPolicy(boolean continueReading, boolean speaking, boolean announce) {
    if (continueReading && speaking) {
      return LockPolicy.CONTINUE;
    }
    return speaking && announce ? LockPolicy.FINISH_CURRENT : LockPolicy.STOP;
  }

  private void announceScreenOff(EventId eventId) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    boolean announce =
        !isWatch && ScreenAnnouncementSettings.isOn(prefs, ScreenAnnouncementSettings.SAY_SCREEN_OFF);
    boolean speaking =
        service.getSpeechController() != null && service.getSpeechController().isSpeaking();
    LockPolicy policy =
        lockPolicy(
            ScreenAnnouncementSettings.isOn(prefs, ScreenAnnouncementSettings.CONTINUE_READING),
            speaking, announce);
    switch (policy) {
      case STOP -> service.clearQueues();
      case FINISH_CURRENT -> service.finishCurrentSpeechOnLock();
      case CONTINUE -> {}
    }
    if (isWatch) {
      return;
    }
    SpannableStringBuilder text = new SpannableStringBuilder();
    if (announce) {
      text.append(service.getString(R.string.value_screen_off));
    }
    if (isIdle()
        && ScreenAnnouncementSettings.isOn(prefs, ScreenAnnouncementSettings.SCREEN_OFF_RINGER)) {
      appendRingerStateAnnouncement(text);
    }
    if (text.length() > 0) {
      int epoch = transition;
      offSpeech = status -> {
        if (epoch == transition) {
          offSpeech = null;
        }
      };
      SpeakOptions options =
          SpeakOptions.create()
              .setQueueMode(SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH)
              .setFlags(FeedbackItem.FLAG_NO_HISTORY
                  | FeedbackItem.FLAG_SCREEN_OFF
                  | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP
                  | FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE)
              .setCompletedAction(offSpeech);
      pipeline.returnFeedback(eventId, Feedback.speech(text, options));
    }
    if (!speaking && ringerMode == AudioManager.RINGER_MODE_NORMAL && !isInAudioCallMode()) {
      int epoch = transition;
      executor.execute(() -> playLockSound(eventId, epoch));
    }
  }

  @SuppressWarnings("deprecation")
  private void playLockSound(EventId eventId, int epoch) {
    float speechVolume = getStreamVolume(FailoverTextToSpeech.getSpeechAudioStream(service));
    float volume =
        speechVolume > 0 && (audioManager.isWiredHeadsetOn() || audioManager.isBluetoothA2dpOn())
            ? Math.min(1.0f, getStreamVolume(AudioManager.STREAM_RING) / speechVolume)
            : 1.0f;
    mainHandler.post(
        () -> {
          if (epoch == transition && monitoring && !isInteractive && !isDeviceInteractive()
              && TalkBackService.isServiceActive()) {
            pipeline.returnFeedback(eventId,
                Feedback.part().setSound(Feedback.Sound.create(R.raw.screen_off, 1.0f, volume)));
          }
        });
  }


  /** Handles when the screen is turned off. Announces "screen off". */
  @SuppressWarnings("deprecation")
  private void handleScreenOff(EventId eventId) {
    menuManager.dismissAll();

    // Iterate over a copy because dialog dismiss handlers might try to unregister dialogs.
    List<DialogInterface> openDialogsCopy = new ArrayList<>(openDialogs);
    for (DialogInterface dialog : openDialogsCopy) {
      dialog.cancel();
    }
    openDialogs.clear();

    for (ScreenChangedListener screenChangedListener : screenChangedListeners) {
      if (screenChangedListener != null) {
        screenChangedListener.onScreenChanged(isInteractive, eventId);
      }
    }

    if (televisionNavigationController != null) {
      televisionNavigationController.resetToNavigateMode();
    }
    announceScreenOff(eventId);
  }

  /** Handles when the screen is interactive. */
  private void handleScreenOn(EventId eventId) {
    tryInteractiveWake(eventId);
    if (!wake.reserved() && (!isDeviceInteractive() || !defaultDisplayOn)) {
      mainHandler.removeCallbacks(recheckDisplay);
      mainHandler.postDelayed(recheckDisplay, 80L);
      mainHandler.postDelayed(recheckDisplay, 300L);
    }
    if (!isWatch && ringerMode == AudioManager.RINGER_MODE_NORMAL && !isInAudioCallMode()) {
      final float volume;
      final float talkbackVolume =
          getStreamVolume(FailoverTextToSpeech.getSpeechAudioStream(service));
      if ((talkbackVolume > 0)
          && (audioManager.isWiredHeadsetOn() || audioManager.isBluetoothA2dpOn())) {
        final float ringVolume = getStreamVolume(AudioManager.STREAM_RING);
        volume = Math.min(1.0f, (ringVolume / talkbackVolume));
      } else {
        volume = 1.0f;
      }
      pipeline.returnFeedback(
          eventId,
          Feedback.part().setSound(Feedback.Sound.create(R.id.screen_on, 1.0f, volume)));
    }
    for (ScreenChangedListener screenChangedListener : screenChangedListeners) {
      if (screenChangedListener != null) {
        screenChangedListener.onScreenChanged(isInteractive, eventId);
      }
    }
  }

  /**
   * Handles when the display is turned on. Announces the current time and the current ringer state
   * when phone is idle.
   */
  @SuppressWarnings("deprecation")
  private void speakForDisplayOn(EventId eventId) {
    if (!monitoring || !TalkBackService.isServiceActive() || !isIdle() || wake.reserved()) {
      return;
    }
    SpannableStringBuilder text = new SpannableStringBuilder();
    boolean hasTime;
    if (Settings.Secure.getInt(
            service.getContentResolver(), Settings.Secure.DEVICE_PROVISIONED, 0)
        != 0) {
      appendCurrentTimeAnnouncementIfNeeded(text);
      hasTime = text.length() > 0;
      appendStatusAnnouncement(text);
    } else {
      text.append(service.getString(R.string.value_screen_on));
      hasTime = false;
    }
    if (text.length() == 0) {
      return;
    }

    int ticket = wake.request();
    wakeSpeech = status -> {
      if (wake.fail(ticket, status == SpeechController.STATUS_ERROR)) {
        mainHandler.postDelayed(recheckDisplay, 120L);
      }
    };
    SpeakOptions options =
        SpeakOptions.create()
            .setQueueMode(SpeechController.QUEUE_MODE_GLOBALLY_UNINTERRUPTED)
            .setFlags(
                FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE
                    | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP
                    | FeedbackItem.FLAG_PRIORITY_SCREEN_ON_TIME)
            .setStartingAction(
                () -> {
                  if (wake.start(ticket, hasTime, SystemClock.uptimeMillis())) {
                    lastScreenOnTimeAnnouncementUptimeMs = wake.clockStartedAt();
                  }
                })
            .setCompletedAction(wakeSpeech);

    if (!pipeline.returnFeedback(eventId, Feedback.speech(text, options))) {
      if (wake.fail(ticket, true)) {
        mainHandler.postDelayed(recheckDisplay, 120L);
      }
      return;
    }
    mainHandler.postDelayed(
        () -> {
          if (wake.awaiting(ticket)) {
            wake.fail(ticket, false);
            cancelAnnouncement(wakeSpeech);
            wakeSpeech = null;
          }
        },
        2000L);
  }

  /**
   * Appends the status items the user chose for when the screen turns on. They are spoken with the
   * time, in one announcement that the lock screen taking focus cannot interrupt.
   */
  private void appendStatusAnnouncement(SpannableStringBuilder builder) {
    if (statusReader == null) {
      return;
    }
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    List<StatusItem> items = ScreenAnnouncementSettings.screenOnStatusItems(prefs);
    if (items.isEmpty()) {
      return;
    }
    // The screen turning on is not a request, so do not ask for permission over the lock screen.
    String status = statusReader.describe(items, /* askForLocation= */ false);
    if (status.isEmpty()) {
      return;
    }
    // A full stop after the time, and after the status, so that they do not run together.
    if (builder.length() > 0 && builder.charAt(builder.length() - 1) != '.') {
      builder.append('.');
    }
    StringBuilderUtils.appendWithSeparator(builder, status.endsWith(".") ? status : status + ".");
  }

  /**
   * Return current phone's call state is idle or not.
   *
   * @return true when phone is idle
   */
  private boolean isIdle() {
    return callStateMonitor != null
        && callStateMonitor.getCurrentCallState() == TelephonyManager.CALL_STATE_IDLE
        && !isInAudioCallMode();
  }

  private boolean isInAudioCallMode() {
    if (audioManager == null) {
      return false;
    }
    int mode = audioManager.getMode();
    return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION;
  }

  /** Handles when the ringer mode (ex. volume) changes. Announces the current ringer state. */
  private void handleRingerModeChanged(int ringerMode) {
    this.ringerMode = ringerMode;
  }

  /**
   * Appends the current time announcement to a {@link StringBuilder}.
   *
   * @param builder The string to append to.
   */
  @SuppressWarnings("deprecation")
  private void appendCurrentTimeAnnouncementIfNeeded(SpannableStringBuilder builder) {
    if (!enabledTellingTime) {
      return;
    }

    final String currentTime = DateTimeUtils.getCurrentTime(service, timeFormat);
    if (TextUtils.isEmpty(currentTime)) {
      return;
    }
    // While the stopwatch runs, how long it has run is said in place of the time alone.
    String elapsed = Stopwatch.elapsedText(service);
    if (elapsed != null) {
      StringBuilderUtils.appendWithSeparator(
          builder, service.getString(R.string.stopwatch_elapsed_now, elapsed, currentTime));
    } else {
      StringBuilderUtils.appendWithSeparator(builder, currentTime);
    }
  }

  /**
   * Appends the ringer state announcement to a {@link StringBuilder}.
   *
   * @param builder The string to append to.
   */
  private void appendRingerStateAnnouncement(SpannableStringBuilder builder) {
    if (callStateMonitor == null) {
      return;
    }

    final String announcement;

    switch (ringerMode) {
      case AudioManager.RINGER_MODE_SILENT ->
          announcement = service.getString(R.string.value_ringer_silent);
      case AudioManager.RINGER_MODE_VIBRATE ->
          announcement = service.getString(R.string.value_ringer_vibrate);
      case AudioManager.RINGER_MODE_NORMAL -> {
        return;
      }
      default -> {
        LogUtils.e(TAG, "Unknown ringer mode: %d", ringerMode);
        return;
      }
    }

    StringBuilderUtils.appendWithSeparator(builder, announcement);
  }

  /**
   * Returns the volume a stream as a fraction of its maximum volume.
   *
   * @param streamType The stream type for which to return the volume.
   * @return The stream volume as a fraction of its maximum volume.
   */
  private float getStreamVolume(int streamType) {
    final int currentVolume = audioManager.getStreamVolume(streamType);
    final int maxVolume = audioManager.getStreamMaxVolume(streamType);
    return (currentVolume / (float) maxVolume);
  }

  /** Registers a dialog to be auto-cancelled when the screen turns off. */
  public void registerDialog(DialogInterface dialog) {
    openDialogs.add(dialog);
  }

  /** Removes a dialog from the list of dialogs to be auto-cancelled. */
  public void unregisterDialog(DialogInterface dialog) {
    openDialogs.remove(dialog);
  }

  /** Listener interface to callback when screen on/off. */
  public interface ScreenChangedListener {
    void onScreenChanged(boolean isInteractive, EventId eventId);
  }

  /** Add listener which will be called when received screen on/off intent. */
  public void addScreenChangedListener(ScreenChangedListener listener) {
    screenChangedListeners.add(listener);
  }

  /** Listener interface to callback when device is unlocked. */
  public interface DeviceUnlockedListener {
    void onDeviceUnlocked();
  }

  /** Adds listener which will be called when device is unlocked. */
  public void addDeviceUnlockedListener(DeviceUnlockedListener listener) {
    deviceUnlockedListeners.add(listener);
  }

  /** Sets time feedback format. */
  public void setTimeFeedbackFormat(@TimeFeedbackFormat int value) {
    timeFormat = value;
  }

  /** Converts the time feedback preference string value to the variable. */
  @TimeFeedbackFormat
  public static int prefValueToTimeFeedbackFormat(Resources resources, String value) {
    if (TextUtils.equals(
        value, resources.getString(R.string.pref_time_feedback_format_values_12_hour))) {
      return DateTimeUtils.TIME_FEEDBACK_FORMAT_12_HOURS;
    } else if (TextUtils.equals(
        value, resources.getString(R.string.pref_time_feedback_format_values_24_hour))) {
      return DateTimeUtils.TIME_FEEDBACK_FORMAT_24_HOURS;
    }

    return DateTimeUtils.TIME_FEEDBACK_FORMAT_UNDEFINED;
  }
}
