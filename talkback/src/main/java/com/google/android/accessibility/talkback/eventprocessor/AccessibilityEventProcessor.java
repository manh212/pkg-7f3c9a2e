/*
 * Copyright (C) 2012 The Android Open Source Project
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

package com.google.android.accessibility.talkback.eventprocessor;

import static com.google.android.accessibility.talkback.eventprocessor.EventState.EVENT_SKIP_FOCUS_SYNC_FROM_VIEW_FOCUSED;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.Trace;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityRecord;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.accessibility.AccessibilityEventCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityRecordCompat;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.VoiceActionMonitor;
import com.google.android.accessibility.talkback.monitor.RingerModeAndScreenMonitor;
import com.google.android.accessibility.utils.AccessibilityEventListener;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.AppEnhancementPlugins;
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Performance.EventIdAnd;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.TelegramReplyQuote;
import com.google.android.accessibility.utils.WeakReferenceHandler;
import com.google.android.accessibility.utils.monitor.DisplayMonitor;
import com.google.android.accessibility.utils.monitor.DisplayMonitor.DisplayStateChangedListener;
import com.google.android.accessibility.utils.output.Utterance;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.checkerframework.checker.initialization.qual.UnderInitialization;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Runs a collection of AccessibilityEventListeners on each event. */
public class AccessibilityEventProcessor implements DisplayStateChangedListener {
  private static final String TAG = "A11yEventProcessor";
  private static final String DUMP_EVENT_LOG_FORMAT = "A11yEventDumper: %s, source=%s";
  private TalkBackListener testingListener;

  /** Event types to drop after receiving a window state change. */
  public static final int AUTOMATIC_AFTER_STATE_CHANGE =
      AccessibilityEvent.TYPE_VIEW_FOCUSED
          | AccessibilityEvent.TYPE_VIEW_SELECTED
          | AccessibilityEvent.TYPE_VIEW_SCROLLED;

  /**
   * Event types that signal a change in touch interaction state and should be dropped on {@link
   * Configuration#TOUCHSCREEN_NOTOUCH} devices
   */
  private static final int MASK_EVENT_TYPES_TOUCH_STATE_CHANGES =
      AccessibilityEventCompat.TYPE_GESTURE_DETECTION_START
          | AccessibilityEventCompat.TYPE_GESTURE_DETECTION_END
          | AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START
          | AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END
          | AccessibilityEventCompat.TYPE_TOUCH_INTERACTION_START
          | AccessibilityEventCompat.TYPE_TOUCH_INTERACTION_END
          | AccessibilityEvent.TYPE_VIEW_HOVER_ENTER
          | AccessibilityEvent.TYPE_VIEW_HOVER_EXIT;

  /**
   * Event types that should be processed with a very minor delay in order to wait for state to
   * catch up. The delay time is specified by {@link #EVENT_PROCESSING_DELAY}.
   */
  private static final int MASK_DELAYED_EVENT_TYPES = AccessibilityEvent.TYPE_VIEW_CLICKED;

  /**
   * The minimum delay between window state change and automatic events. Note that this delay
   * doesn't affect response to user actions, so it is OK if it is a tad long.
   */
  public static final long DELAY_AUTO_AFTER_STATE = 200;

  /**
   * The minimum delay after a focus event that a selected event can be processed on the same branch
   * of the accessibility node tree. Note that this delay doesn't affect response to user actions,
   * so it is OK if it is a tad long.
   */
  public static final long DELAY_SELECTED_AFTER_FOCUS = 200;

  /**
   * How long after a selected event the same one again is dropped. Some apps send the same
   * selected event over and over, such as Samsung's equalizer about every 10 ms, and each one
   * would be spoken. Each repeat starts the time over, so a steady stream stays quiet.
   */
  @VisibleForTesting static final long REPEATED_SELECTED_MS = 2000;
  private static final int MAX_RECENT_SELECTED_SIGNATURES = 8;
  private static final String MESSENGER_PACKAGE = "com.facebook.orca";
  private static final long DELAY_LYNX_SELECTED_AFTER_A11Y_FOCUS_MS = 250;
  private static final String LYNX_CLASS_PREFIX = "com.lynx.tasm.";
  private static final long REPEATED_PANE_MS = 2000L;
  private static final int PANE_APPEARANCE_CHANGE_MASK =
      AccessibilityEventCompat.CONTENT_CHANGE_TYPE_PANE_APPEARED
          | AccessibilityEventCompat.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED;

  /**
   * Delay (ms) to wait for the state to catch up before processing events that match the mask
   * {@link #MASK_DELAYED_EVENT_TYPES}. This delay should be nearly imperceptible; practical testing
   * has determined that the minimum delay is ~150ms, but a 150ms delay should be barely
   * perceptible. The 150ms delay has been tested on a variety of Nexus/non-Nexus devices.
   */
  public static final long EVENT_PROCESSING_DELAY = 150;

  static final String CLASS_DIALER = "com.android.incallui.InCallActivity";

  private final TalkBackService service;
  private ActorState actorState;
  private final AccessibilityManager accessibilityManager;
  private VoiceActionMonitor voiceActionMonitor;
  private RingerModeAndScreenMonitor ringerModeAndScreenMonitor;
  private final DelayedEventHandler handler;

  private static Method getSourceNodeIdMethod;

  private long lastClearedSourceId = -1;
  private int lastClearedWindowId = -1;
  private long lastClearA11yFocus = System.currentTimeMillis();
  private long lastPronouncedSourceId = -1;
  private int lastPronouncedWindowId = -1;

  // If the same node is cleared and set inside this time we ignore the events
  private static final long CLEAR_SET_A11Y_FOCUS_WINDOW = 1000;

  static {
    try {
      getSourceNodeIdMethod = AccessibilityRecord.class.getDeclaredMethod("getSourceNodeId");
      getSourceNodeIdMethod.setAccessible(true);
    } catch (NoSuchMethodException e) {
      LogUtils.d(TAG, "Error setting up fields: " + e.toString());
      e.printStackTrace();
    }
  }

  /**
   * List of passive event processors. All processors in the list are sent the event in the order
   * they were added.
   */
  private final List<AccessibilityEventListener> accessibilityEventListeners =
      new CopyOnWriteArrayList<>();

  private long lastWindowStateChanged;
  private int lastWindowStateChangedWindowId = -1;
  private int lastWindowStateChangedContentTypes = 0;
  private int lastPaneWindowId = -1;
  private @Nullable String lastPaneTitle;
  private long lastPaneEventTimeMs = 0L;
  private int lastStickyComposerPaneWindowId = -1;
  private AccessibilityEvent lastFocusedEvent;
  private long lastA11yFocusedTimeMs = 0L;
  @Nullable private CharSequence lastA11yFocusedPackage;
  private final RecentSelectedTracker recentSelectedTracker =
      new RecentSelectedTracker(REPEATED_SELECTED_MS, MAX_RECENT_SELECTED_SIGNATURES);

  private boolean speakWhenScreenOff = false;

  // Use bit mask to note what types of accessibility events should dump.
  private int dumpEventMask = 0;

  // Default is true since we assume when it receive a11y event without callback invocation, the
  // default display should be on.
  private boolean defaultDisplayOn = true;
  private final DisplayMonitor displayMonitor;
  private final @Nullable PowerManager powerManager;
  private static final long POWER_INTERACTIVE_CACHE_MS = 250L;
  private @Nullable Boolean cachedPowerInteractive;
  private long cachedPowerInteractiveAtMs = -1L;

  /**
   * Callback interface for the idle state when {@link AccessibilityEventProcessor} doesn't receive
   * {@link AccessibilityEvent} for a while.
   */
  public interface AccessibilityEventIdleListener {
    /** The time threshold of idle state for not receiving any {@link AccessibilityEvent}. */
    int ACCESSIBILITY_EVENT_IDLE_STATE_MS = 3000;

    /** Callback method for the idle state. */
    void onIdle();
  }

  public AccessibilityEventProcessor(TalkBackService service, DisplayMonitor displayMonitor) {
    accessibilityManager =
        (AccessibilityManager) service.getSystemService(Context.ACCESSIBILITY_SERVICE);
    powerManager = (PowerManager) service.getSystemService(Context.POWER_SERVICE);

    this.service = service;
    this.displayMonitor = displayMonitor;
    initDumpEventMask();
    handler = new DelayedEventHandler(this);
  }

  /** Read dump event configuration from preferences. */
  private void initDumpEventMask() {
    int[] eventTypes = AccessibilityEventUtils.getAllEventTypes();
    SharedPreferences sharedPreferences = SharedPreferencesUtils.getSharedPreferences(service);
    for (int type : eventTypes) {
      String prefKey = service.getString(R.string.pref_dump_event_key_prefix, type);
      if (sharedPreferences.getBoolean(prefKey, false)) {
        dumpEventMask |= type;
      }
    }
  }

  public void onResumeInfrastructure() {
    displayMonitor.addDisplayStateChangedListener(this);
  }

  public void onSuspendInfrastructure() {
    displayMonitor.removeDisplayStateChangedListener(this);
  }

  public void setActorState(ActorState actorState) {
    this.actorState = actorState;
  }

  public void setSpeakWhenScreenOff(boolean speak) {
    speakWhenScreenOff = speak;
  }

  /* Used to cache instance of VoiceActionMonitor. */
  public void setVoiceActionMonitor(VoiceActionMonitor voiceActionMonitor) {
    this.voiceActionMonitor = voiceActionMonitor;
  }

  public void setRingerModeAndScreenMonitor(RingerModeAndScreenMonitor ringerModeAndScreenMonitor) {
    this.ringerModeAndScreenMonitor = ringerModeAndScreenMonitor;
  }

  public void setAccessibilityEventIdleListener(AccessibilityEventIdleListener listener) {
    handler.setAccessibilityEventIdleListener(listener);
  }

  public void onAccessibilityEvent(AccessibilityEvent event, EventId eventId) {

    if (testingListener != null) {
      testingListener.onAccessibilityEvent(event);
    }

    if ((dumpEventMask & event.getEventType()) != 0
        && !(event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            && LatencyExperiments.inputIsActive(250))) {
      LogUtils.v(TAG, "event=%s package=%s window=%d time=%d changes=%x",
          AccessibilityEvent.eventTypeToString(event.getEventType()), event.getPackageName(),
          event.getWindowId(), event.getEventTime(), event.getContentChangeTypes());
    }

    if (shouldDropRefocusEvent(event)) {
      EventProcessingStats.dropped(event);
      return;
    }

    if (shouldDropEvent(event)) {
      EventProcessingStats.dropped(event);
      return;
    }

    if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
      lastWindowStateChanged = SystemClock.uptimeMillis();
      lastWindowStateChangedWindowId = event.getWindowId();
      lastWindowStateChangedContentTypes = event.getContentChangeTypes();
      if (event.getWindowId() != -1 && event.getWindowId() != lastPaneWindowId) {
        lastPaneWindowId = -1;
        lastPaneTitle = null;
        lastPaneEventTimeMs = 0L;
      }
      if (event.getWindowId() != -1 && event.getWindowId() != lastStickyComposerPaneWindowId) {
        lastStickyComposerPaneWindowId = -1;
      }
    }

    if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        || event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        || event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
      service.markRootDirtyForEvent(event);
    }

    // We need to save the last focused event so that we can filter out related selected events.
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
      lastFocusedEvent = AccessibilityEvent.obtain(event);
    } else if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      lastA11yFocusedTimeMs = event.getEventTime();
      lastA11yFocusedPackage = event.getPackageName();
    }

    if (AccessibilityEventUtils.eventMatchesAnyType(event, MASK_DELAYED_EVENT_TYPES)) {
      handler.postProcessEvent(event, eventId);
    } else {
      processEvent(event, eventId);
    }

    if (testingListener != null) {
      testingListener.afterAccessibilityEvent(event);
    }

    if (defaultDisplayOn) {
      handler.refreshIdleMessage();
    }
  }

  @Override
  public void onDisplayStateChanged(boolean displayOn) {
    defaultDisplayOn = displayOn;
    cachedPowerInteractiveAtMs = -1L;
    if (!defaultDisplayOn) {
      // If the display is off, we don't need to do it anymore.
      handler.removeIdleMessage();
    }
  }

  /**
   * Returns whether the device should drop this event due to refocus issue. Sometimes TalkBack will
   * receive four consecutive events from one single node:. 1. Accessibility_Focus_Cleared 2.
   * Accessibility_Focused 3. Accessibility_Focus_Cleared 4. Accessibility_Focused
   *
   * <p>The cause of this issue could be: i. Chrome clears and set a11y focus for each scroll event.
   * If it is an action to navigate to previous/next element and causes view scrolling. The first
   * two events are caused by navigation, and the last two events are caused by chrome refocus
   * issue. The last two events are not intended to be spoken. If it is a scroll action. It might
   * cause a lot of a11y_focus_cleared and a11y_focused events. In this case all the events are not
   * intended to be spoken.
   *
   * <p>ii. User taps on screen to refocus on the a11y focused node. In this case event 2 and 4
   * should be spoken to the user.
   *
   * @param event The current event.
   * @return {@code true} if the event should be dropped.
   */
  private boolean shouldDropRefocusEvent(AccessibilityEvent event) {
    int eventType = event.getEventType();
    if (eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED) {
      if (getSourceNodeIdMethod != null) {
        try {
          lastClearedSourceId = (long) getSourceNodeIdMethod.invoke(event);
          lastClearedWindowId = event.getWindowId();
          lastClearA11yFocus = System.currentTimeMillis();
          if (lastClearedSourceId != lastPronouncedSourceId
              || lastClearedWindowId != lastPronouncedWindowId) {
            // something strange. not accessibility focused node sends clear focus event
            // REFERTO
            lastClearedSourceId = -1;
            lastClearedWindowId = -1;
            lastClearA11yFocus = 0;
          }
        } catch (Exception e) {
          LogUtils.d(TAG, "Exception accessing field: " + e.toString());
        }
      }
      return true;
    }

    if (eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      if (getSourceNodeIdMethod != null
          && !EventState.getInstance().checkAndClearRecentFlag(EventState.EVENT_NODE_REFOCUSED)) {
        try {
          long sourceId = (long) getSourceNodeIdMethod.invoke(event);
          int windowId = event.getWindowId();
          // If this event is fired by the "clear and set a11y focus" issue of Chrome,
          // ignore and don't speak to the user, otherwise update the node and window IDs
          // and then process the event.
          if (System.currentTimeMillis() - lastClearA11yFocus < CLEAR_SET_A11Y_FOCUS_WINDOW
              && sourceId == lastClearedSourceId
              && windowId == lastClearedWindowId
              && !actorState.getFocusHistory().isEventFromFocusManagement(event)) {
            return true;
          } else {
            lastPronouncedSourceId = sourceId;
            lastPronouncedWindowId = windowId;
          }
        } catch (Exception e) {
          LogUtils.d(TAG, "Exception accessing field: " + e.toString());
        }
      }
    }
    return false;
  }

  /**
   * Returns whether the device should drop this event. Caches notifications if necessary.
   *
   * @param event The current event.
   * @return {@code true} if the event should be dropped.
   */
  private boolean shouldDropEvent(AccessibilityEvent event) {
    // Always drop null events.
    if (event == null) {
      return true;
    }

    // Always drop events if the service is suspended.
    if (!TalkBackService.isServiceActive()) {
      return true;
    }

    // Do not drop TYPE_SPEECH_STATE_CHANGE event to avoid SpeechStateMonitor has any missing.
    if (event.getEventType() == AccessibilityEvent.TYPE_SPEECH_STATE_CHANGE) {
      return false;
    }

    // Telegram sends a focus event of its own for the part of a message under the finger, without
    // moving focus. A reply quote is read with its message, which keeps focus.
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
        && TelegramReplyQuote.isTelegram(event.getPackageName())) {
      AccessibilityNodeInfoCompat source = AccessibilityEventUtils.sourceCompat(event);
      if (source != null && TelegramReplyQuote.isReplyQuote(source)) {
        LogUtils.v(TAG, "Drop focus event of a Telegram reply quote");
        return true;
      }
    }

    // Drop rapid repeated PANE_APPEARED/PANE_DISAPPEARED flickers for the same (windowId, title)
    // across all apps (e.g. inline composers/sticky banners during RecyclerView scrolling), which
    // otherwise reset lastWindowStateChanged (dropping TYPE_VIEW_SCROLLED and breaking AutoScroll)
    // and spam repeated pane announcements.
    if (shouldDropRepeatedPaneEvent(event)) {
      LogUtils.v(TAG, "Drop repeated pane appearance/disappearance event on same window");
      return true;
    }

    if (AppEnhancementPlugins.isEnabled(AppEnhancementPlugins.MESSENGER)
        && isBlockedMessengerNewMessageEvent(event)) {
      LogUtils.v(TAG, "Drop blocked Messenger 'new message from' event");
      return true;
    }

    // If touch exploration is enabled, drop automatically generated events
    // that are sent immediately after a window state change... unless we
    // decide to keep the event.
    if (accessibilityManager.isTouchExplorationEnabled()
        && ((event.getEventType() & AUTOMATIC_AFTER_STATE_CHANGE) != 0)
        && ((event.getEventTime() - lastWindowStateChanged) < DELAY_AUTO_AFTER_STATE)
        && !shouldKeepAutomaticEvent(event)) {
      LogUtils.v(
          TAG,
          "Drop event after window state change (event=%s, lastWindowStateChanged=%d)",
          event,
          lastWindowStateChanged);
      return true;
    }

    // Some view-selected events are spurious if sent immediately after a focused event.
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_SELECTED
        && !shouldKeepViewSelectedEvent(event)) {
      LogUtils.v(TAG, "Drop selected event after focused event");
      return true;
    }

    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_SELECTED
        && isRepeatedSelectedEvent(event)) {
      LogUtils.v(TAG, "Drop selected event that repeats the last one");
      return true;
    }

    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_FOCUSED
        && EventState.getInstance()
            .checkAndClearRecentFlag(EVENT_SKIP_FOCUS_SYNC_FROM_VIEW_FOCUSED)) {
      LogUtils.v(TAG, "Drop view focused event due to EventState");
      return true;
    }

    // TYPE_VIEW_FOCUSED is received even if the input focus is on a non-focused window.
    // On TV, we want to ignore such events. Since the Accessibility API does not correctly report
    // the window focus, we have to work around that. One of the rare cases where we have multiple
    // windows open, is when the picture-in-picture mode is active.
    if (FormFactorUtils.isAndroidTv()
        && event.getEventType() == AccessibilityEvent.TYPE_VIEW_FOCUSED
        && isPipFocused()
        && event.getSource() != null
        && event.getSource().getWindowId()
            != AccessibilityServiceCompatUtils.getPipWindow(service).getId()) {
      LogUtils.v(
          TAG, "Drop view focused event due to focus being on PIP and event not coming from PIP");
      return true;
    }

    boolean isPhoneRinging =
        voiceActionMonitor != null
            && voiceActionMonitor.getCurrentCallState() == TelephonyManager.CALL_STATE_RINGING;

    // Sometimes the dialer's window-state-changed event gets sent right before the
    // TelephonyManager transitions to CALL_STATE_RINGING, so we need to check isDialerEvent().
    isPhoneRinging |= isDialerEvent(event);

    // In most of the cases, Android system will drop all touch event when the screen is off (not
    // interactive). So, TalkBack also drops accessibility events because the phone is unusable to
    // users in this case.
    // One exception is AoD (always on display) mode, the screen state is off (not interactive) but
    // users may still be able to interact with the screen. For example, charging on a Pixel Stand.
    // In that kind of cases we use the state of Display to check the screen is interactive or not.
    // REFERTO for details.
    // System UI placed live regions in keyguard screen. When device put in pixel stand, it will
    // announce the charging status for any changes which is regarded as annoying.
    // Has communicated with owner who's going to fix in R. So the AOD support should be put off
    // until R.
    // REFERTO for details
    boolean monitorInteractive =
        ringerModeAndScreenMonitor == null || ringerModeAndScreenMonitor.isInteractive();
    @Nullable Boolean liveInteractive = null;
    if (monitorInteractive && powerManager != null) {
      long nowMs = SystemClock.uptimeMillis();
      if (cachedPowerInteractiveAtMs < 0
          || nowMs - cachedPowerInteractiveAtMs >= POWER_INTERACTIVE_CACHE_MS) {
        cachedPowerInteractive = powerManager.isInteractive();
        cachedPowerInteractiveAtMs = nowMs;
      }
      liveInteractive = cachedPowerInteractive;
    }
    boolean isScreenInteractive = isScreenTrulyInteractive(monitorInteractive, liveInteractive);

    if (!isScreenInteractive && !isPhoneRinging) {
      boolean isNotification = AccessibilityEventUtils.isNotificationEvent(event);
      if (!speakWhenScreenOff) {
        // If the user doesn't allow speech when the screen is
        // off, drop the event immediately.
        LogUtils.v(TAG, "Drop event due to screen state and user pref");
        return true;
      } else if (!isNotification) {
        // If the user allows speech when the screen is off, drop
        // all non-notification events.
        LogUtils.v(TAG, "Drop non-notification event due to screen state");
        return true;
      }
    }

    final int touchscreenState = service.getResources().getConfiguration().touchscreen;
    final boolean isTouchInteractionStateChange =
        AccessibilityEventUtils.eventMatchesAnyType(event, MASK_EVENT_TYPES_TOUCH_STATE_CHANGES);

    // Drop all events related to touch interaction state on devices that don't support touch.
    return (touchscreenState == Configuration.TOUCHSCREEN_NOTOUCH) && isTouchInteractionStateChange;
  }

  @VisibleForTesting
  static boolean isScreenTrulyInteractive(
      boolean monitorInteractive, @Nullable Boolean powerManagerInteractive) {
    return monitorInteractive && (powerManagerInteractive == null || powerManagerInteractive);
  }

  /** Helper method for checking if the pip window is both open and focused. */
  @VisibleForTesting
  boolean isPipFocused() {
    AccessibilityWindowInfo window = AccessibilityServiceCompatUtils.getPipWindow(service);
    return (window != null)
        && (window.getRoot() != null)
        && (window.getRoot().findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) != null);
  }

  /**
   * Helper method for {@link #shouldDropEvent} that handles events that automatically occur
   * immediately after a window state change.
   *
   * @param event The automatically generated event to consider retaining.
   * @return Whether to retain the event.
   */
  private boolean shouldKeepAutomaticEvent(AccessibilityEvent event) {
    final AccessibilityRecordCompat record = AccessibilityEventCompat.asRecord(event);

    // Don't drop focus events from EditTexts.
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_FOCUSED) {

      AccessibilityNodeInfoCompat node = record.getSource();
      if (Role.getRole(node) == Role.ROLE_EDIT_TEXT) {
        return true;
      }
    }

    // Never drop TYPE_VIEW_SCROLLED right after a same-window pane appearance/disappearance
    // event in any app, otherwise AutoScroll times out and ejects focus out of the list.
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_SCROLLED
        && (lastWindowStateChangedContentTypes & PANE_APPEARANCE_CHANGE_MASK) != 0
        && event.getWindowId() != -1
        && event.getWindowId() == lastWindowStateChangedWindowId) {
      return true;
    }

    return false;
  }

  private boolean shouldDropRepeatedPaneEvent(AccessibilityEvent event) {
    if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
      return false;
    }
    int changeTypes = event.getContentChangeTypes();
    if ((changeTypes & PANE_APPEARANCE_CHANGE_MASK) == 0) {
      return false;
    }
    int windowId = event.getWindowId();
    if (windowId == -1) {
      return false;
    }
    CharSequence rawTitle = extractPaneTitle(event);
    if (TextUtils.isEmpty(rawTitle)) {
      return false;
    }
    String title = rawTitle.toString().trim();
    if (title.isEmpty()) {
      return false;
    }
    long now = event.getEventTime();
    if (isStickyComposerPaneTitle(title)) {
      if (windowId == lastStickyComposerPaneWindowId) {
        lastPaneWindowId = windowId;
        lastPaneTitle = title;
        lastPaneEventTimeMs = now;
        return true;
      }
      if ((changeTypes & AccessibilityEventCompat.CONTENT_CHANGE_TYPE_PANE_APPEARED) != 0) {
        lastStickyComposerPaneWindowId = windowId;
        lastPaneWindowId = windowId;
        lastPaneTitle = title;
        lastPaneEventTimeMs = now;
        return false;
      }
      return true;
    }

    boolean samePane = windowId == lastPaneWindowId && title.equals(lastPaneTitle);
    if (samePane && (now - lastPaneEventTimeMs) >= 0L && (now - lastPaneEventTimeMs) <= REPEATED_PANE_MS) {
      lastPaneEventTimeMs = now;
      return true;
    }
    lastPaneWindowId = windowId;
    lastPaneTitle = title;
    lastPaneEventTimeMs = now;
    return false;
  }

  private static @Nullable CharSequence extractPaneTitle(AccessibilityEvent event) {
    List<CharSequence> texts = event.getText();
    if (texts != null) {
      for (CharSequence text : texts) {
        if (!TextUtils.isEmpty(text)) {
          return text;
        }
      }
    }
    AccessibilityNodeInfoCompat source = AccessibilityEventUtils.sourceCompat(event);
    return source != null ? source.getPaneTitle() : null;
  }

  private static boolean isStickyComposerPaneTitle(String title) {
    return title.equalsIgnoreCase("Công cụ soạn bình luận")
        || title.equalsIgnoreCase("Comment composer");
  }

  /**
   * Helper method for {@link #shouldDropEvent} that filters out selected events that occur in close
   * proximity to focused events.
   *
   * <p>A selected event should be kept if: - The most recent focused event occurred over {@link
   * #DELAY_SELECTED_AFTER_FOCUS} ms ago. - The most recent focused event occurred on a different
   * branch of the accessibility node tree, i.e., not in an ancestor or descendant of the selected
   * event. - The most recent focused event occurred on a collection (list or grid).
   *
   * @param event The view-selected event to consider retaining.
   * @return Whether to retain the event.
   */
  /**
   * Returns whether a selected event says nothing new: the same item, with the same text and
   * position, within {@link #REPEATED_SELECTED_MS} of the last selected event.
   */
  private boolean isRepeatedSelectedEvent(AccessibilityEvent event) {
    if (!hasSelectedAnnouncementText(event.getContentDescription(), event.getText())) {
      return false;
    }
    return recentSelectedTracker.recordAndCheckRepeated(
        selectedSignature(event), event.getEventTime());
  }

  @VisibleForTesting
  static boolean hasSelectedAnnouncementText(
      @Nullable CharSequence contentDescription, @Nullable List<? extends CharSequence> text) {
    if (contentDescription != null && contentDescription.toString().trim().length() > 0) {
      return true;
    }
    if (text != null) {
      for (CharSequence item : text) {
        if (item != null && item.toString().trim().length() > 0) {
          return true;
        }
      }
    }
    return false;
  }

  @VisibleForTesting
  static final class RecentSelectedTracker {
    private final long windowMs;
    private final int maxEntries;
    private final LinkedHashMap<String, Long> recentTimes = new LinkedHashMap<>();

    RecentSelectedTracker(long windowMs, int maxEntries) {
      this.windowMs = windowMs;
      this.maxEntries = maxEntries;
    }

    boolean recordAndCheckRepeated(String signature, long eventTimeMs) {
      Long previousTime = recentTimes.remove(signature);
      boolean repeated =
          previousTime != null
              && eventTimeMs >= previousTime
              && (eventTimeMs - previousTime) < windowMs;
      Iterator<Map.Entry<String, Long>> it = recentTimes.entrySet().iterator();
      while (it.hasNext()) {
        Map.Entry<String, Long> entry = it.next();
        long age = eventTimeMs - entry.getValue();
        if (age < 0 || age >= windowMs) {
          it.remove();
        }
      }
      recentTimes.put(signature, eventTimeMs);
      while (recentTimes.size() > maxEntries) {
        Iterator<String> oldest = recentTimes.keySet().iterator();
        if (oldest.hasNext()) {
          oldest.next();
          oldest.remove();
        }
      }
      return repeated;
    }
  }

  private static String selectedSignature(AccessibilityEvent event) {
    return event.getPackageName()
        + "\u0000"
        + event.getWindowId()
        + "\u0000"
        + event.getClassName()
        + "\u0000"
        + event.getText()
        + "\u0000"
        + event.getContentDescription()
        + "\u0000"
        + event.getItemCount()
        + "\u0000"
        + event.getCurrentItemIndex()
        + "\u0000"
        + event.getFromIndex()
        + "\u0000"
        + event.getToIndex()
        + "\u0000"
        + event.isChecked();
  }

  private boolean isSpuriousLynxSelectedAfterA11yFocus(final AccessibilityEvent event) {
    long deltaMs = event.getEventTime() - lastA11yFocusedTimeMs;
    if (deltaMs < 0 || deltaMs > DELAY_LYNX_SELECTED_AFTER_A11Y_FOCUS_MS) {
      return false;
    }
    if (!TextUtils.equals(event.getPackageName(), lastA11yFocusedPackage)) {
      return false;
    }
    if (event.getAction() == AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS) {
      return true;
    }
    CharSequence className = event.getClassName();
    return className != null && className.toString().startsWith(LYNX_CLASS_PREFIX);
  }

  private boolean isBlockedMessengerNewMessageEvent(final AccessibilityEvent event) {
    CharSequence packageName = event.getPackageName();
    if (packageName == null || !MESSENGER_PACKAGE.contentEquals(packageName)) {
      return false;
    }
    int eventType = event.getEventType();
    if (!isMessengerAutoSpeechEventType(eventType)) {
      return false;
    }
    if (isBlockedMessengerNewMessagePhrase(
        packageName, eventType, event.getContentDescription(), event.getText())) {
      return true;
    }
    if (eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT
        || eventType == AccessibilityEvent.TYPE_VIEW_SELECTED) {
      AccessibilityNodeInfo source = event.getSource();
      if (source != null) {
        CharSequence sourceText = source.getText();
        List<CharSequence> sourceTexts =
            sourceText == null ? null : java.util.Collections.singletonList(sourceText);
        return isBlockedMessengerNewMessagePhrase(
            packageName, eventType, source.getContentDescription(), sourceTexts);
      }
    }
    return false;
  }

  private static boolean isMessengerAutoSpeechEventType(int eventType) {
    return eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT
        || eventType == AccessibilityEvent.TYPE_VIEW_SELECTED
        || eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
        || eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        || eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
  }

  @VisibleForTesting
  static boolean isBlockedMessengerNewMessagePhrase(
      @Nullable CharSequence packageName,
      int eventType,
      @Nullable CharSequence contentDescription,
      @Nullable List<? extends CharSequence> texts) {
    if (packageName == null || !MESSENGER_PACKAGE.contentEquals(packageName)) {
      return false;
    }
    if (!isMessengerAutoSpeechEventType(eventType)) {
      return false;
    }
    if (containsBlockedMessengerPhrase(contentDescription)) {
      return true;
    }
    if (texts != null) {
      for (CharSequence text : texts) {
        if (containsBlockedMessengerPhrase(text)) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean containsBlockedMessengerPhrase(@Nullable CharSequence raw) {
    if (raw == null) {
      return false;
    }
    String normalized = raw.toString().trim().toLowerCase(java.util.Locale.ROOT).replaceAll("\s+", " ");
    return normalized.contains("tin nhắn mới từ") || normalized.contains("new message from");
  }

  private boolean isUnsolicitedMessengerSelectedEvent(final AccessibilityEvent event) {
    CharSequence packageName = event.getPackageName();
    if (packageName == null || !MESSENGER_PACKAGE.contentEquals(packageName)) {
      return false;
    }
    AccessibilityNodeInfo source = event.getSource();
    int role = Role.ROLE_NONE;
    boolean isKeyboard = false;
    if (source != null) {
      AccessibilityNodeInfoCompat sourceCompat = AccessibilityNodeInfoUtils.toCompat(source);
      role = Role.getRole(sourceCompat);
      isKeyboard = AccessibilityNodeInfoUtils.isKeyboard(sourceCompat);
    }
    return isUnsolicitedMessengerSelectedEvent(
        packageName,
        role,
        event.getClassName(),
        isKeyboard,
        event.getItemCount(),
        event.getCurrentItemIndex());
  }

  @VisibleForTesting
  static boolean isUnsolicitedMessengerSelectedEvent(
      @Nullable CharSequence packageName,
      int role,
      @Nullable CharSequence className,
      boolean isKeyboard,
      int itemCount,
      int currentItemIndex) {
    if (packageName == null || !MESSENGER_PACKAGE.contentEquals(packageName)) {
      return false;
    }
    if (isKeyboard) {
      return false;
    }
    if (role == Role.ROLE_PROGRESS_BAR
        || role == Role.ROLE_SEEK_CONTROL
        || role == Role.ROLE_EDIT_TEXT
        || role == Role.ROLE_DROP_DOWN_LIST
        || role == Role.ROLE_NUMBER_PICKER) {
      return false;
    }
    if (className != null) {
      String name = className.toString();
      if (name.contains("SeekBar")
          || name.contains("ProgressBar")
          || name.contains("Spinner")
          || name.contains("Picker")
          || name.contains("EditText")) {
        return false;
      }
    }
    return itemCount < 0 && currentItemIndex < 0;
  }

  private boolean shouldKeepViewSelectedEvent(final AccessibilityEvent event) {
    if (isSpuriousLynxSelectedAfterA11yFocus(event)) {
      return false;
    }
    if (isUnsolicitedMessengerSelectedEvent(event)) {
      return false;
    }
    if (lastFocusedEvent == null) {
      return true;
    }

    if (event.getEventTime() - lastFocusedEvent.getEventTime() > DELAY_SELECTED_AFTER_FOCUS) {
      return true;
    }
    AccessibilityNodeInfo selectedSource = event.getSource();
    AccessibilityNodeInfo focusedSource = lastFocusedEvent.getSource();

    if (selectedSource != null && focusedSource != null) {
      AccessibilityNodeInfoCompat selectedSourceCompat =
          AccessibilityNodeInfoUtils.toCompat(selectedSource);
      AccessibilityNodeInfoCompat focusedSourceCompat =
          AccessibilityNodeInfoUtils.toCompat(focusedSource);
      int focusedRole = Role.getRole(focusedSourceCompat);
      if ((focusedRole != Role.ROLE_LIST && focusedRole != Role.ROLE_GRID)
          && AccessibilityNodeInfoUtils.areInSameBranch(
              selectedSourceCompat, focusedSourceCompat)) {
        return false;
      }
    }

    // In different branch (or we could not check branches of accessibility node tree).
    return true;
  }

  /**
   * Helper method for {@link #shouldDropEvent} to determine whether an event is the phone dialer
   * appearing for an incoming call.
   *
   * @param event The event to check.
   * @return Whether the event represents an incoming call on the phone dialer.
   */
  private boolean isDialerEvent(final AccessibilityEvent event) {
    return event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        && TextUtils.equals(CLASS_DIALER, event.getClassName());
  }

  /**
   * Passes the event to all registered {@link AccessibilityEventListener}s in the order they were
   * added.
   *
   * @param event The current event.
   */
  private void processEvent(AccessibilityEvent event, EventId eventId) {
    // Send events to the only those processors which handle them.
    boolean trace = LogUtils.shouldLog(Log.DEBUG);
    if (trace) {
      Trace.beginSection(AccessibilityEvent.eventTypeToString(event.getEventType()));
    }
    Iterator<AccessibilityEventListener> iterator = accessibilityEventListeners.iterator();
    while (iterator.hasNext()) {
      AccessibilityEventListener eventProcessor = iterator.next();
      int eventTypesHandled = eventProcessor.getEventTypes();
      if (AccessibilityEventUtils.eventMatchesAnyType(event, eventTypesHandled)) {
        if (trace) {
          Trace.beginSection(eventProcessor.getClass().getSimpleName());
        }
        eventProcessor.onAccessibilityEvent(event, eventId);
        if (trace) {
          Trace.endSection();
        }
      }
    }
    if (trace) {
      Trace.endSection();
    }
  }

  public void addAccessibilityEventListener(AccessibilityEventListener listener) {
    accessibilityEventListeners.add(listener);
  }

  public void postRemoveAccessibilityEventListener(final AccessibilityEventListener listener) {
    if (!accessibilityEventListeners.contains(listener)) {
      return;
    }
    new Handler()
        .post(
            new Runnable() {
              @Override
              public void run() {
                accessibilityEventListeners.remove(listener);
              }
            });
  }

  public void setDumpEventMask(int dumpEventMask) {
    this.dumpEventMask = dumpEventMask;
  }

  public void setTestingListener(TalkBackListener testingListener) {
    this.testingListener = testingListener;
  }

  /** Interface that provides talkback callback */
  public interface TalkBackListener {
    void onAccessibilityEvent(AccessibilityEvent event);

    void afterAccessibilityEvent(AccessibilityEvent event);

    // TODO: Solve this by making a fake tts and look for calls into it instead
    void onUtteranceQueued(Utterance utterance);
  }

  private static class DelayedEventHandler
      extends WeakReferenceHandler<AccessibilityEventProcessor> {

    public static final int MESSAGE_WHAT_PROCESS_EVENT = 1;
    public static final int MESSAGE_WHAT_PROCESSOR_IDLE = 2;

    private AccessibilityEventIdleListener accessibilityEventIdleListener;

    DelayedEventHandler(@UnderInitialization AccessibilityEventProcessor parent) {
      super(parent, Looper.myLooper());
    }

    @Override
    public void handleMessage(Message message, AccessibilityEventProcessor parent) {
      switch (message.what) {
        case MESSAGE_WHAT_PROCESS_EVENT -> {
          if (message.obj == null) {
            return;
          }
          @SuppressWarnings("unchecked")
          EventIdAnd<AccessibilityEvent> eventAndId = (EventIdAnd<AccessibilityEvent>) message.obj;
          AccessibilityEvent event = eventAndId.object;
          parent.processEvent(event, eventAndId.eventId);
        }
        case MESSAGE_WHAT_PROCESSOR_IDLE -> {
          if (accessibilityEventIdleListener != null) {
            LogUtils.d(TAG, "Processor idle state.");
            accessibilityEventIdleListener.onIdle();
          }
        }
      }
    }

    public void postProcessEvent(AccessibilityEvent event, EventId eventId) {
      AccessibilityEvent eventCopy = AccessibilityEvent.obtain(event);
      EventIdAnd<AccessibilityEvent> eventAndId =
          new EventIdAnd<AccessibilityEvent>(eventCopy, eventId);
      Message msg = obtainMessage(MESSAGE_WHAT_PROCESS_EVENT, eventAndId);
      sendMessageDelayed(msg, EVENT_PROCESSING_DELAY);
    }

    public void refreshIdleMessage() {
      removeMessages(MESSAGE_WHAT_PROCESSOR_IDLE);
      sendEmptyMessageDelayed(
          MESSAGE_WHAT_PROCESSOR_IDLE,
          AccessibilityEventIdleListener.ACCESSIBILITY_EVENT_IDLE_STATE_MS);
    }

    public void removeIdleMessage() {
      removeMessages(MESSAGE_WHAT_PROCESSOR_IDLE);
    }

    public void setAccessibilityEventIdleListener(AccessibilityEventIdleListener listener) {
      accessibilityEventIdleListener = listener;
    }
  }
}
