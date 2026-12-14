/*
 * Copyright (C) 2016 The Android Open Source Project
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

package com.google.android.accessibility.talkback.compositor;

import static com.google.android.accessibility.talkback.compositor.CompositorConfigs.shouldEarlyAnnounceForLiftToType;

import android.app.Notification;
import android.annotation.SuppressLint;
import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import java.util.Locale;
import java.util.regex.Pattern;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.FocusEventSource;
import com.google.android.accessibility.talkback.compositor.rule.EventTypeViewAccessibilityFocusedFeedbackRule;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.focusmanagement.AsyncTraversalOrder;
import com.google.android.accessibility.talkback.focusmanagement.ColumnWrap;
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget;
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget.TargetType;
import com.google.android.accessibility.talkback.focusmanagement.TraversalTreeCache;
import com.google.android.accessibility.talkback.focusmanagement.action.NavigationAction;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.interpreters.AccessibilityFocusInterpreter;
import com.google.android.accessibility.talkback.calls.CallAnnouncements;
import com.google.android.accessibility.talkback.notifications.NotificationReader;
import com.google.android.accessibility.talkback.notifications.Outcome;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.AccessibilityWindowInfoUtils;
import com.google.android.accessibility.utils.BuildVersionUtils;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Performance.PreparedSpeechWork;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.SettingsUtils;
import com.google.android.accessibility.utils.TelegramChatCell;
import com.google.android.accessibility.utils.TelegramReplyQuote;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.accessibility.utils.WindowUtils;
import com.google.android.accessibility.utils.input.TextEventInterpretation;
import com.google.android.accessibility.utils.input.TextEventInterpreter;
import com.google.android.accessibility.utils.monitor.TouchMonitor;
import com.google.android.accessibility.utils.monitor.VoiceActionDelegate;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategy.SearchDirection;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import com.google.android.accessibility.utils.output.Utterance;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.accessibility.utils.XiaomiRecentsAccessibilityHelper;
import com.google.android.accessibility.utils.AppEnhancementPlugins;
import com.google.android.accessibility.talkback.compositor.rule.EventTypeViewAccessibilityFocusedFeedbackRule.FocusNonSpeech;
import android.os.Bundle;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Determines whether events should be passed on to the compositor. Also interprets events into more
 * specific event types, and extracts data from events.
 */
public class EventFilter {

  private static final String TAG = "EventFilter";
  private static final ThreadPoolExecutor TARGET_READER = createTargetReader();

  ///////////////////////////////////////////////////////////////////////////////////
  // Member variables
  private final Context context;
  private final Compositor compositor;
  private VoiceActionDelegate voiceActionDelegate;

  private AccessibilityFocusEventInterpreter accessibilityFocusEventInterpreter;
  private final GlobalVariables globalVariables;

  private final @NonNull TouchMonitor touchMonitor;
  private AccessibilityNodeInfoCompat lastHoverEnteredNode = null;
  private final EarlyFocusSpeech earlyFocusSpeech;
  private long lastFocusEventTime;
  private @Nullable AccessibilityNodeInfoCompat focusEventNode;
  private @Nullable CharSequence lastFocusEventContentDescription;
  private @Nullable AccessibilityNodeInfoCompat failedFocusNode;
  private long failedFocusTime;
  private @Nullable SpokenFirst spokenFirst;
  private @Nullable AccessibilityNodeInfoCompat earlyNonSpeechNode;
  private long earlyNonSpeechActionTimeMs;
  private static final long EARLY_NON_SPEECH_TTL_MS = 1000L;

  private record SpokenFirst(
      AccessibilityNodeInfoCompat node, GlobalVariables.SavedFocusState previousState,
      boolean spoken) {}

  private static ThreadPoolExecutor createTargetReader() {
    ThreadPoolExecutor executor = new ThreadPoolExecutor(
        2, 2, 2, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8),
        task -> {
          Thread thread = new Thread(task, "SwipeTargetReader");
          thread.setDaemon(true);
          return thread;
        },
        new ThreadPoolExecutor.DiscardOldestPolicy());
    executor.allowCoreThreadTimeOut(true);
    return executor;
  }

  /** Works out which node a swipe from the focused node would most likely reach. */
  public interface TargetPredictor {
    @Nullable AccessibilityNodeInfoCompat predictTarget(
        AccessibilityNodeInfoCompat pivot, @SearchDirection int searchDirection);

    /**
     * Works out which node a swipe from the focused node at the reading control now in effect
     * would most likely reach.
     */
    @Nullable AccessibilityNodeInfoCompat predictTarget(
        AccessibilityNodeInfoCompat pivot,
        @SearchDirection int searchDirection,
        @TargetType int targetType);

    /** The target type of the reading control now in effect. */
    @TargetType int currentTargetType();
  }

  private @Nullable TargetPredictor targetPredictor;
  // Whether a finger is on the screen now.
  private BooleanSupplier fingerDown = () -> false;
  // The node that accessibility focus last moved to, as far as this filter knows.
  private @Nullable AccessibilityNodeInfoCompat lastFocusedNode;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Runnable prepareSwipeTargets = this::prepareSwipeTargets;
  private final Runnable prepareNextSwipeTarget = this::prepareNextSwipeTarget;
  private @Nullable PreparationPass preparationPass;
  private boolean waitingForTouchEnd;
  /** A pass step is waiting out the input-quiet delay before it runs (Q11, round 3). */
  private boolean waitingForIdle;
  /** An order-build wait is already outstanding for this preparation round (Q5). */
  private boolean retriedMissingOrder;
  private int consecutivePreparedMisses;
  private int lastPreparedWindowId = -1;
  private static final int SECOND_AHEAD_MISS_BACKOFF_THRESHOLD = 3;
  private int preferredDirectionIndex;
  private long lastDistinctFocusMs = -1;
  private long deferSecondUntil;
  private volatile long preparationGeneration;
  private int cachedWindowTypeId = -1;
  private boolean cachedWindowIsIme;

  /**
   * How long after focus moves the announcements of the next and previous nodes are prepared: after
   * the app's focus event has been handled, and usually before the next swipe starts.
   */
  private static final long PREPARE_DELAY_MS = 4;
  /** Yield between target preparations so a swipe is not queued behind a whole prefetch pass. */
  private static final long PREPARE_STEP_DELAY_MS = 2;
  private static final long PREPARE_ORDER_RETRY_MS = 48;
  /** Calmer preparation debounce for dynamic chat apps (e.g., Telegram) so RecyclerView settles. */
  private static final long PREPARE_CHAT_DELAY_MS = 8;
  private static final Set<String> DYNAMIC_CHAT_PACKAGES =
      Set.of(
          "org.telegram.messenger",
          "org.telegram.messenger.web",
          "org.telegram.plus",
          "org.thunderdog.challegram",
          "tw.nekomimi.nekogram",
          "nekox.messenger",
          "xyz.nextalone.nagram",
          "org.telegram.BifToGram",
          "org.vidogram.messenger",
          "uz.unnarsx.cherrygram",
          "com.exteragram.messenger",
          "com.radolyn.ayugram",
          "com.whatsapp",
          "com.whatsapp.w4b",
          "com.facebook.orca",
          "com.facebook.mlite",
          "com.zing.zalo",
          "com.discord",
          "org.thoughtcrime.securesms",
          "com.viber.voip",
          "jp.naver.line.android");

  private static boolean isDynamicChatPackage(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    CharSequence pkg = node.getPackageName();
    if (pkg == null) {
      return false;
    }
    String name = pkg.toString();
    return DYNAMIC_CHAT_PACKAGES.contains(name)
        || name.contains("telegram")
        || name.contains("nekogram");
  }

  /**
   * Whether a swipe's target that is only partly on screen is spoken before the swipe has scrolled
   * it into view, rather than from the app's focus event after it has, as TalkBack does.
   */
  private static volatile boolean speakItemsBeforeScroll = false;

  private static volatile boolean latencyExtrasEnabled = true;
  private static volatile boolean prepareAdjacentSpeechEnabled;
  private static volatile boolean prepareSecondAheadSpeechEnabled;

  /** The directions of the swipes whose targets are prepared: to the next and previous node. */
  private static final int[] SWIPE_DIRECTIONS = {
    TraversalStrategy.SEARCH_FOCUS_FORWARD, TraversalStrategy.SEARCH_FOCUS_BACKWARD
  };

  /** Incremental, main-thread cursor for a cooperative speech-preparation pass. */
  private static final class PreparationPass {
    final AccessibilityNodeInfoCompat focusedNode;
    final int maximumDistance;
    final int controlTargetType;
    final int preferredDirectionIndex;
    int targetTypeIndex;
    int directionIndex;
    int distance = 1;
    final AccessibilityNodeInfoCompat[][] adjacent = new AccessibilityNodeInfoCompat[2][2];
    /**
     * Q10 (round 3): predictions that already failed in this pass. Cache failures for the
     * same pivot, direction and target type, without suppressing other reading controls.
     */
    private final Set<FailedPrediction> failedPredictions = new HashSet<>();

    boolean failedBefore(
        AccessibilityNodeInfoCompat pivot,
        @SearchDirection int direction,
        @TargetType int targetType) {
      return failedPredictions.contains(new FailedPrediction(pivot, direction, targetType));
    }

    void noteFailed(
        AccessibilityNodeInfoCompat pivot,
        @SearchDirection int direction,
        @TargetType int targetType) {
      failedPredictions.add(new FailedPrediction(pivot, direction, targetType));
    }

    PreparationPass(
        AccessibilityNodeInfoCompat focusedNode, int maximumDistance, int controlTargetType,
        int preferredDirectionIndex) {
      this.focusedNode = focusedNode;
      this.maximumDistance = maximumDistance;
      this.controlTargetType = controlTargetType;
      this.preferredDirectionIndex = preferredDirectionIndex;
    }

    @TargetType int targetType() {
      return targetTypeIndex == 0 ? controlTargetType : NavigationTarget.TARGET_DEFAULT;
    }

    @SearchDirection int direction() {
      return SWIPE_DIRECTIONS[(preferredDirectionIndex + directionIndex) % SWIPE_DIRECTIONS.length];
    }

    @Nullable AccessibilityNodeInfoCompat pivot() {
      if (distance == 1) {
        return focusedNode;
      }
      return adjacent[targetTypeIndex][directionIndex];
    }

    boolean advance(@Nullable AccessibilityNodeInfoCompat target) {
      if (distance == 1) adjacent[targetTypeIndex][directionIndex] = target;
      if (++directionIndex < SWIPE_DIRECTIONS.length) return true;
      directionIndex = 0;
      if (targetTypeIndex == 0 && controlTargetType != NavigationTarget.TARGET_DEFAULT) {
        targetTypeIndex = 1;
        return true;
      }
      targetTypeIndex = 0;
      return ++distance <= maximumDistance;
    }
  }

  /**
   * A prediction that already failed in a {@link PreparationPass}, keyed by pivot, direction
   * and target type. Equality is the node's own: two wrappers for the same node in the same
   * window are the same pivot, so a re-obtained node still hits the cache.
   */
  private static final class FailedPrediction {
    final AccessibilityNodeInfoCompat pivot;
    final int direction;
    final int targetType;

    FailedPrediction(AccessibilityNodeInfoCompat pivot, int direction, int targetType) {
      this.pivot = pivot;
      this.direction = direction;
      this.targetType = targetType;
    }

    @Override
    public boolean equals(Object other) {
      if (!(other instanceof FailedPrediction)) {
        return false;
      }
      FailedPrediction that = (FailedPrediction) other;
      return pivot.equals(that.pivot)
          && direction == that.direction
          && targetType == that.targetType;
    }

    @Override
    public int hashCode() {
      int result = pivot.hashCode();
      result = result * 31 + direction;
      result = result * 31 + targetType;
      return result;
    }
  }

  // /////////////////////////////////////////////////////////////////////////////////
  // Construction

  public EventFilter(
      Context context,
      Compositor compositor,
      @NonNull TouchMonitor touchMonitor,
      GlobalVariables globalVariables,
      EarlyFocusSpeech earlyFocusSpeech) {
    this.context = context;
    this.compositor = compositor;
    this.touchMonitor = touchMonitor;
    this.globalVariables = globalVariables;
    this.earlyFocusSpeech = earlyFocusSpeech;
  }

  ///////////////////////////////////////////////////////////////////////////////////
  // Methods

  public void setVoiceActionDelegate(VoiceActionDelegate delegate) {
    voiceActionDelegate = delegate;
  }

  public void setTargetPredictor(@Nullable TargetPredictor predictor) {
    targetPredictor = predictor;
  }

  /** Sets how to tell whether a finger is on the screen, so that a swipe never waits for this. */
  public void setFingerDownSupplier(BooleanSupplier supplier) {
    fingerDown = supplier;
  }

  public void setAccessibilityFocusEventInterpreter(
      AccessibilityFocusEventInterpreter interpreter) {
    accessibilityFocusEventInterpreter = interpreter;
  }

  public void sendEvent(AccessibilityEvent event, @Nullable EventId eventId) {
    sendEvent(event, eventId, null);
  }

  public void sendEvent(AccessibilityEvent event, @Nullable EventId eventId,
      @Nullable AccessibilityNodeInfoCompat focusSource) {
    int rawType = event.getEventType();
    if (rawType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        || rawType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
      cachedWindowTypeId = -1;
    }
    if (isTelegramRowDescriptionForFocus(event)) {
      return;
    }
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      long time = event.getEventTime();
      if (time > 0 && time < lastFocusEventTime) return;
      AccessibilityNodeInfoCompat source =
          focusSource != null ? focusSource : FocusEventSource.read(event);
      if (time > 0 && time == lastFocusEventTime && source != null && focusEventNode != null
          && source.equals(focusEventNode)
          && Objects.equals(source.getUniqueId(), focusEventNode.getUniqueId())
          && TextUtils.equals(source.getText(), focusEventNode.getText())
          && TextUtils.equals(source.getContentDescription(), focusEventNode.getContentDescription())) {
        return;
      }
      if (time > 0) lastFocusEventTime = time;
      focusEventNode = source;
      lastFocusEventContentDescription =
          !TextUtils.isEmpty(event.getContentDescription())
              ? event.getContentDescription()
              : (focusEventNode != null ? focusEventNode.getContentDescription() : null);
    }
    EarlyFocusMatch earlyFocus = earlyFocusSpeech.consume(event);
    if (earlyFocus == EarlyFocusMatch.SPOKEN) {
      // Spoken as soon as the focus was set, so this event only goes to the interpreter, which
      // passes it on for other uses, such as image captions.
      lastHoverEnteredNode = null;
      if (accessibilityFocusEventInterpreter != null) {
        accessibilityFocusEventInterpreter.interpret(event);
      }
      return;
    }
    if (earlyFocus == EarlyFocusMatch.STALE) {
      // Focus moved on, and was spoken, after this event was sent. Speaking it now would cut off
      // the newer focus, and its node's captions and state no longer matter.
      LogUtils.d(TAG, "Drop focus event older than the focus spoken early: %s", event);
      return;
    }

    boolean webFocus = rawType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
        && focusEventNode != null && WebInterfaceUtils.supportsWebActions(focusEventNode);
    boolean interpretMarker = webFocus && accessibilityFocusEventInterpreter != null
        && AccessibilityFocusInterpreter.isDecorativeWebMarker(focusEventNode);
    AccessibilityFocusEventInterpretation a11yFocusEventInterpreted =
        interpretMarker ? accessibilityFocusEventInterpreter.interpret(event) : null;
    if (a11yFocusEventInterpreted != null && a11yFocusEventInterpreted.continuedWebNavigation()) {
      Performance.getInstance().onNavigationStage(eventId, "WEB_CONTINUED");
      lastHoverEnteredNode = null;
      globalVariables.resettingSkipFocusProcessing();
      PreparedFocusSpeech.onUnpreparedFocus(focusEventNode);
      if (lastFocusedNode != null && !WebInterfaceUtils.supportsWebActions(lastFocusedNode)) {
        onFocusMoved(focusEventNode);
      } else {
        cancelWebAudio();
      }
      return;
    }

    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      PreparedFocusSpeech.onUnpreparedFocus(focusEventNode);
      @Nullable AccessibilityNodeInfoCompat focused = focusEventNode;
      if (focused != null) {
        onFocusMoved(focused);
      }
    }

    // Update persistent state, unless the focus spoken early already did, but failed to speak.
    if (earlyFocus != EarlyFocusMatch.STATE_UPDATED) {
      if (rawType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED && focusEventNode != null) {
        globalVariables.updateFocusEvent(event, focusEventNode);
      } else {
        globalVariables.updateStateFromEvent(event);
      }
    }

    if (webFocus) Performance.getInstance().onNavigationStage(eventId, "WEB_STATE");

    // Interpret event more specifically, and extract data from event.
    EventInterpretation eventInterpreted =
        new EventInterpretation(Compositor.toCompositorEvent(event));
    if (!interpretMarker && accessibilityFocusEventInterpreter != null) {
      a11yFocusEventInterpreted = accessibilityFocusEventInterpreter.interpret(event);
    }
    if (a11yFocusEventInterpreted != null) {
      eventInterpreted.setEvent(a11yFocusEventInterpreted.getEvent());
      a11yFocusEventInterpreted.setIsEqualsToLastHoverEnterKeyboardEventNode(
          isEqualsToLastHoverEnteredKeyboardNode(event));
      eventInterpreted.setAccessibilityFocusInterpretation(a11yFocusEventInterpreted);
    }

    eventInterpreted.setReadOnly();

    if (webFocus) Performance.getInstance().onNavigationStage(eventId, "WEB_INTERPRETED");
    int eventType = eventInterpreted.getEvent();
    if (eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      // Drop accessibility-focus events based on EventState.
      // TODO: Remove this when focus management is done.
      {
        lastHoverEnteredNode = null;
        if (globalVariables.resettingSkipFocusProcessing()) {
          return;
        }
        if ((a11yFocusEventInterpreted != null)
            && a11yFocusEventInterpreted.getShouldMuteFeedback()) {
          return;
        }
      }
    } else if (eventType == AccessibilityEvent.TYPE_VIEW_HOVER_ENTER) {
      if (globalVariables.isTapToType()
          && AccessibilityEventFeedbackUtils.isEventRelatedToKeyboardKey(event)) {
        // The key is typed without being spoken.
        return;
      }
      AccessibilityNodeInfoCompat node = AccessibilityEventUtils.sourceCompat(event);
      if (shouldEarlyAnnounceForLiftToType(context)
          && AccessibilityEventFeedbackUtils.isEventRelatedToKeyboardKey(event)
          && !Objects.equals(node, lastHoverEnteredNode)) {
        lastHoverEnteredNode = node;
      } else if (node != null) {
        lastHoverEnteredNode = node;
        // For focus fallback events, drop events with a source node.
        return;
      }
    } else if (eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
      // Event notification
      // REFERTO. If the user is touching on screen, skip event.
      // For toast events, the notification parcel is null. (Use event text instead.)
      Notification notification = AccessibilityEventUtils.extractNotification(event);
      // While the device is locked, a private notification's event has only its public version,
      // or none, and the notification listener reads the whole notification instead.
      if (notification == null
          && Notification.class.getName().contentEquals(String.valueOf(event.getClassName()))
          && NotificationReader.readsFromListener()) {
        LogUtils.d(TAG, "Notification without content while locked: read from the listener");
        return;
      }
      boolean isCall =
          (notification != null) && Notification.CATEGORY_CALL.equals(notification.category);
      // Read now: the state kept in GlobalVariables changes only when a setting does.
      boolean dnd = SettingsUtils.getDoNotDisturbState(context) > 0;
      boolean touching = touchMonitor.isUserTouchingScreen();
      if (isCall) {
        CallAnnouncements.onCallNotification(String.valueOf(event.getPackageName()), notification);
        return;
      }
      if ((notification != null) && !globalVariables.getSpeakNotifications()) {
        LogUtils.d(TAG, "Do not announce notification: disabled in settings");
        NotificationReader.noteUnread(event, notification, Outcome.SPEECH_OFF);
        return;
      }
      // Notifications are read as the notification settings say, Do Not Disturb included, and
      // those that arrive while the screen is touched are read after the touch.
      if ((notification != null) && NotificationReader.handle(event, notification, touching, dnd)) {
        return;
      }
      if ((notification != null) && (touching || dnd)) {
        LogUtils.d(TAG, "Do not announce notification: DND is enabled or the screen is touched");
        return;
      }
      if ((voiceActionDelegate != null)
          && voiceActionDelegate.isVoiceRecognitionActive()
          && (Role.getSourceRole(event) == Role.ROLE_TOAST)) {
        LogUtils.d(TAG, "Do not announce the toast: Voice recognition is active.");
        return;
      }
    } else if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        || eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        || eventType == AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY) {
      return; // Text-events only travel through TextEventInterpreter.
    } else if (eventType == AccessibilityEvent.TYPE_VIEW_SELECTED) {
      LogUtils.d(
          TAG,
          "Do not handle TYPE_VIEW_SELECTED by ProcessEventQueue. "
              + "Handled in SelectionEventInterpreter.");
      return;
    } else {
      // Let event go to compositor.
    }

    boolean suppressNonSpeech =
        eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
            && consumeEarlyNonSpeech(focusEventNode);
    if (suppressNonSpeech) {
      globalVariables.setSuppressNextFocusNonSpeech(true);
    }
    try {
      if (rawType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED && focusEventNode != null) {
        if (webFocus) Performance.getInstance().onNavigationStage(eventId, "WEB_DISPATCH");
        compositor.handleEvent(event, focusEventNode, eventId, eventInterpreted, null);
        if (webFocus && a11yFocusEventInterpreted != null) {
          scheduleWebAudio(focusEventNode, a11yFocusEventInterpreted.getDefaultNavigationStep());
        }
      } else {
        compositor.handleEvent(event, eventId, eventInterpreted);
      }
    } finally {
      if (suppressNonSpeech) {
        globalVariables.setSuppressNextFocusNonSpeech(false);
      }
    }
  }

  /**
   * Told when Backtalk has set accessibility focus on {@code node}, before the app's focus event
   * for it arrives. Speaks the focus at once if it can, see {@link #speakFocusEarly}; otherwise
   * makes sure the app's event for it is spoken.
   *
   * @param actionTime when the focus action started, in {@link SystemClock#uptimeMillis()} time
   * @param continuousReading whether continuous reading moved the focus. Its focus is not spoken
   *     early: continuous reading moves on when the speech for a node ends, and gains little from
   *     speaking sooner, so it keeps waiting for the app's event.
   */
  public void onAccessibilityFocusSet(
      AccessibilityNodeInfoCompat node,
      FocusActionInfo info,
      @Nullable EventId eventId,
      long actionTime,
      boolean continuousReading) {
    focusEventNode = null;
    lastFocusEventContentDescription = null;
    SpokenFirst first = spokenFirst;
    spokenFirst = null;
    if (first != null && first.node().equals(node)) {
      earlyNonSpeechNode = null;
      if (first.spoken()) {
        earlyFocusSpeech.addSpoken(first.node(), actionTime);
      } else {
        earlyFocusSpeech.addStateUpdated(first.node(), actionTime);
      }
      onFocusMoved(first.node());
      return;
    }
    if (continuousReading || !speakFocusEarly(node, info, eventId, actionTime)) {
      // A node spoken early before, whose event never came here, must not hide this focus.
      earlyFocusSpeech.forget(node);
      if (!continuousReading) {
        playFocusNonSpeechEarly(node, info, eventId, actionTime);
      } else {
        earlyNonSpeechNode = null;
      }
    } else {
      earlyNonSpeechNode = null;
    }
  }

  private void playFocusNonSpeechEarly(
      AccessibilityNodeInfoCompat node,
      FocusActionInfo info,
      @Nullable EventId eventId,
      long actionTime) {
    earlyNonSpeechNode = null;
    if (info.forceMuteFeedback
        || globalVariables.hasSkipFocusProcessing()
        || (info.sourceAction != FocusActionInfo.LOGICAL_NAVIGATION
            && info.sourceAction != FocusActionInfo.TOUCH_EXPLORATION)
        || AppEnhancementPlugins.shouldSuppressFocusAnnouncement(node, /* isNavigateByUser= */ true)
        || XiaomiRecentsAccessibilityHelper.isSuppressingPostActivationFocus(node)) {
      return;
    }
    boolean currentInScrollable =
        AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(
                node, AccessibilityNodeInfoUtils.FILTER_SCROLLABLE)
            != null;
    FocusNonSpeech nonSpeech =
        EventTypeViewAccessibilityFocusedFeedbackRule.computeFocusNonSpeech(
            node,
            context,
            globalVariables,
            info.columnWrap,
            globalVariables.currentFocusInScrollableNode(),
            currentInScrollable,
            globalVariables.getCurrentWindowId());
    boolean acknowledged = Performance.getInstance().hasNavigationCue(eventId);
    int earcon = Compositor.remainingEarcon(
        acknowledged, nonSpeech.earcon(), nonSpeech.secondEarcon());
    int haptic = Compositor.remainingHaptic(acknowledged, nonSpeech.haptic());
    if (earcon == -1 && haptic == -1) {
      return;
    }
    SpeakOptions speakOptions = SpeakOptions.create();
    if (earcon != -1) {
      Set<Integer> earcons = new LinkedHashSet<>();
      earcons.add(earcon);
      if (nonSpeech.secondEarcon() != -1) {
        earcons.add(nonSpeech.secondEarcon());
      }
      speakOptions.setEarcons(earcons);
      Bundle nonSpeechParams = new Bundle();
      float[] pos = nonSpeech.earconPosition();
      if (pos != null && pos.length >= 2 && pos[0] >= 0 && pos[1] >= 0) {
        nonSpeechParams.putFloat(Utterance.KEY_METADATA_EARCON_X, pos[0]);
        nonSpeechParams.putFloat(Utterance.KEY_METADATA_EARCON_Y, pos[1]);
      }
      if (!nonSpeech.earconVibrates()) {
        nonSpeechParams.putBoolean(Utterance.KEY_METADATA_EARCON_VIBRATES, false);
      }
      speakOptions.setNonSpeechParams(nonSpeechParams);
    }
    if (haptic != -1) {
      Set<Integer> haptics = new HashSet<>();
      haptics.add(haptic);
      speakOptions.setHaptics(haptics);
    }
    compositor.playNonSpeech(eventId, speakOptions);
    earlyNonSpeechNode = AccessibilityNodeInfoCompat.obtain(node);
    earlyNonSpeechActionTimeMs = actionTime;
  }

  private boolean consumeEarlyNonSpeech(@Nullable AccessibilityNodeInfoCompat focusedNode) {
    AccessibilityNodeInfoCompat played = earlyNonSpeechNode;
    if (played == null) {
      return false;
    }
    if (SystemClock.uptimeMillis() - earlyNonSpeechActionTimeMs > EARLY_NON_SPEECH_TTL_MS) {
      earlyNonSpeechNode = null;
      return false;
    }
    if (focusedNode != null && played.equals(focusedNode)) {
      earlyNonSpeechNode = null;
      return true;
    }
    return false;
  }

  public boolean speakBeforeFocusSet(
      AccessibilityNodeInfoCompat target, FocusActionInfo info,
      @Nullable EventId eventId, boolean continuousReading) {
    spokenFirst = null;
    boolean touch = info.sourceAction == FocusActionInfo.TOUCH_EXPLORATION;
    if (continuousReading || info.forceMuteFeedback || globalVariables.hasSkipFocusProcessing()
        || (!touch && !shouldSpeakFocusEarly(info))
        || (target.equals(failedFocusNode)
            && SystemClock.uptimeMillis() - failedFocusTime < 1000)) {
      return false;
    }
    updatePreferredDirection(info);
    if (TelegramChatCell.isDescribedOnFocus(target)) {
      Performance.getInstance().onNavigationStage(eventId, "CHAT_EVENT_REQUIRED");
      return false;
    }
    NavigationAction action = info.navigationAction;
    boolean dynamic = !touch && action != null && isDynamicTimestampOrProgressNode(target);
    PreparedFocusSpeech.@Nullable Prepared prepared =
        !touch && action != null && (!dynamic || canVerifyChatText(target))
            ? PreparedFocusSpeech.takeForNavigation(
                target, action.targetType, info.columnWrap, preparationOrigin(), dynamic) : null;
    AccessibilityNodeInfoCompat node = target;
    if (prepared != null) {
      consecutivePreparedMisses = 0;
      if (dynamic) Performance.getInstance().onNavigationStage(eventId, "CHAT_TEXT_REUSED");
      node = prepared.isCheckedAfterChange() ? target : prepared.getNode();
    } else if (!touch && action != null) {
      if (consecutivePreparedMisses < SECOND_AHEAD_MISS_BACKOFF_THRESHOLD) {
        consecutivePreparedMisses++;
      }
      if (dynamic || !TraversalTreeCache.holdsCurrent(target)) {
        node = AccessibilityNodeInfoCompat.obtain(target);
        if (!node.refresh()) {
          return false;
        }
      }
    } else if (!touch && !TraversalTreeCache.holdsCurrent(target)) {
      node = AccessibilityNodeInfoCompat.obtain(target);
      if (!node.refresh()) {
        return false;
      }
    }
    if (!shouldSpeakFocusBeforeAction(node, touch)) {
      return false;
    }
    AccessibilityEvent event = focusEventFor(node);
    EventInterpretation interpretation = focusInterpretation(info);
    GlobalVariables.SavedFocusState previousState = globalVariables.saveFocusState();
    try {
      globalVariables.updateStateFromFocusedNode(node);
      globalVariables.updateCollectionStateFromFocusedNode(node, event);
      EventFeedback feedback;
      if (prepared != null) {
        feedback = prepared.getFeedback();
        EventTypeViewAccessibilityFocusedFeedbackRule.currentContainerTitle =
            prepared.getContainerTitle();
      } else {
        feedback = touch
            ? compositor.getFeedback(event, node, interpretation)
            : getSwipeTargetFeedback(event, node, interpretation);
      }
      if (!hasSpeech(feedback)) {
        globalVariables.restoreFocusState(previousState);
        return false;
      }
      lastHoverEnteredNode = null;
      boolean spoken = true;
      try {
        compositor.handleEvent(event, node, eventId, interpretation, feedback);
      } catch (RuntimeException failure) {
        LogUtils.e(TAG, "Cannot speak before focus: %s", failure);
        spoken = false;
      }
      if (prepared != null) {
        Performance.getInstance().onPreparedSpeechHit();
      } else {
        Performance.getInstance().onPreparedSpeechMiss();
      }
      spokenFirst = new SpokenFirst(node, previousState, spoken);
      return true;
    } catch (RuntimeException failure) {
      globalVariables.restoreFocusState(previousState);
      LogUtils.e(TAG, "Cannot prepare speech before focus: %s", failure);
      return false;
    }
  }

  public void onAccessibilityFocusNotSet(AccessibilityNodeInfoCompat node) {
    SpokenFirst first = spokenFirst;
    spokenFirst = null;
    if (first != null && first.node().equals(node)) {
      globalVariables.restoreFocusState(first.previousState());
      failedFocusNode = node;
      failedFocusTime = SystemClock.uptimeMillis();
    }
  }

  /**
   * Speaks the accessibility focus that a swipe or other user navigation just set on {@code node},
   * without waiting for the app's focus event, which takes a round trip to the app and every event
   * listener before it would be spoken. The focus event, when it arrives, is then not spoken again.
   *
   * <p>Only focus that stays in the same window is spoken early, so that window changes are still
   * announced from the event. Nodes whose descriptions need details only the event has, such as
   * keyboard keys, sliders, pages and web content, wait for their event.
   *
   * @return whether its node is now remembered, so that the app's focus event for it is handled
   *     by what was done here
   */
  private boolean speakFocusEarly(
      AccessibilityNodeInfoCompat focusedNode,
      FocusActionInfo info,
      @Nullable EventId eventId,
      long actionTime) {
    // The focus is moving, so the prepared announcements are used now or not at all.
    NavigationAction action = info.navigationAction;
    if (action == null || !shouldSpeakFocusEarly(info)) {
      return false;
    }
    updatePreferredDirection(info);
    if (TelegramChatCell.isDescribedOnFocus(focusedNode)) {
      Performance.getInstance().onNavigationStage(eventId, "CHAT_EVENT_REQUIRED");
      return false;
    }
    boolean dynamicNode = isDynamicTimestampOrProgressNode(focusedNode);
    PreparedFocusSpeech.@Nullable Prepared prepared =
        dynamicNode && !canVerifyChatText(focusedNode)
            ? null
            : PreparedFocusSpeech.takeForNavigation(
                focusedNode, action.targetType, info.columnWrap, preparationOrigin(), dynamicNode);
    AccessibilityNodeInfoCompat node;
    @Nullable EventFeedback preparedFeedback;
    @Nullable CharSequence preparedContainerTitle = null;
    if (prepared != null) {
      consecutivePreparedMisses = 0;
      if (dynamicNode) Performance.getInstance().onNavigationStage(eventId, "CHAT_TEXT_REUSED");
      node = prepared.isCheckedAfterChange() ? focusedNode : prepared.getNode();
      preparedFeedback = prepared.getFeedback();
      preparedContainerTitle = prepared.getContainerTitle();
    } else if (!dynamicNode && TraversalTreeCache.holdsCurrent(focusedNode)) {
      // Read from the app with the saved order, and nothing in its window has changed since, so a
      // second read would only wait for the app, which on a watch is often busy scrolling.
      node = focusedNode;
      preparedFeedback = null;
    } else {
      // The node may come from the saved reading order, which keeps nodes for a while after their
      // text or state changes, such as a progress label or a switch the app turned on. Read it
      // again from the app, as its focus event would. If it is gone, leave it to the event.
      @SuppressWarnings("deprecation") // obtain(): copy, so that the saved node is left as it was.
      AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(focusedNode);
      if (!copy.refresh()) {
        return false;
      }
      node = copy;
      preparedFeedback = null;
    }
    if (!shouldSpeakFocusEarly(node)) {
      Performance.getInstance().onNavigationDetail(eventId, "early_focus", 0);
      return false;
    }
    Performance.getInstance().onNavigationDetail(eventId, "early_focus", 1);
    AccessibilityEvent event = focusEventFor(node);
    EventInterpretation eventInterpreted = focusInterpretation(info);

    // The speech is composed from the state that follows focus, so it is updated first, and the
    // app's event must then not update it a second time, whether or not the speech succeeds:
    // moving the collection state twice would lose "list, N items" or "in table".
    globalVariables.updateStateFromFocusedNode(node);
    globalVariables.updateCollectionStateFromFocusedNode(node, event);
    lastHoverEnteredNode = null;
    try {
      EventFeedback feedback;
      if (preparedFeedback != null) {
        feedback = preparedFeedback;
        Performance.getInstance().onPreparedSpeechHit();
        Performance.getInstance().onNavigationDetail(eventId, "prepared_text_hit", 1);
        LogUtils.v(TAG, "Prepared speech hit: %s", node);
        // Working the feedback out would have moved the container title to the node's, as
        // preparing it did before putting it back.
        EventTypeViewAccessibilityFocusedFeedbackRule.currentContainerTitle =
            preparedContainerTitle;
      } else {
        Performance.getInstance().onPreparedSpeechMiss();
        Performance.getInstance().onNavigationDetail(eventId, "prepared_text_hit", 0);
        // No node in this line: formatting it walks the node's properties on the swipe path.
        LogUtils.v(TAG, "Prepared speech miss");
        feedback = getSwipeTargetFeedback(event, node, eventInterpreted);
      }
      if (!hasSpeech(feedback)) {
        // Some nodes only show their content once focused, such as the second notification of a
        // collapsed group, whose text is hidden until then. Nothing to say yet means the app's
        // event, which comes after it shows the content, should say it.
        earlyFocusSpeech.addStateUpdated(node, actionTime);
        onFocusMoved(node);
        return true;
      }
      compositor.handleEvent(event, node, eventId, eventInterpreted, feedback);
    } catch (RuntimeException e) {
      // Something on the way to speech needed more than a Backtalk-made event has. Leave the
      // focus to be spoken from the app's event rather than stop Backtalk.
      LogUtils.e(TAG, "Cannot speak focus early: %s", e);
      earlyFocusSpeech.addStateUpdated(node, actionTime);
      onFocusMoved(node);
      return true;
    }
    earlyFocusSpeech.addSpoken(node, actionTime);
    onFocusMoved(node);
    return true;
  }

  /** Sets whether items are spoken before a swipe scrolls them into view; see the field. */
  public static void setSpeakItemsBeforeScroll(boolean speak) {
    speakItemsBeforeScroll = speak;
  }

  public static void setLatencyExtrasEnabled(boolean enabled) {
    latencyExtrasEnabled = enabled;
    if (!enabled) {
      PreparedFocusSpeech.clear();
    }
  }

  /** Enables independently selectable preparation of the adjacent and second-ahead targets. */
  public static void setPreparedSpeechOptions(boolean adjacent, boolean secondAhead) {
    prepareAdjacentSpeechEnabled = adjacent;
    prepareSecondAheadSpeechEnabled = secondAhead;
    if (!adjacent && !secondAhead) {
      PreparedFocusSpeech.clear();
    }
  }

  /**
   * Works out what focusing {@code node} by a swipe says. This comes before the swipe has scrolled
   * the node into view, so its children still off screen are described as they will be once it has.
   */
  private EventFeedback getSwipeTargetFeedback(
      AccessibilityEvent event, AccessibilityNodeInfoCompat node, EventInterpretation interpreted) {
    globalVariables.setDescribingSwipeTarget(speakItemsBeforeScroll);
    try {
      return compositor.getFeedback(event, node, interpreted);
    } finally {
      globalVariables.setDescribingSwipeTarget(false);
    }
  }

  /** The interpretation of the focus event for focus that user navigation set with {@code info}. */
  private static EventInterpretation focusInterpretation(FocusActionInfo info) {
    AccessibilityFocusEventInterpretation focusInterpretation =
        new AccessibilityFocusEventInterpretation(
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    focusInterpretation.setForceFeedbackEvenIfAudioPlaybackActive(
        info.forceFeedbackEvenIfAudioPlaybackActive());
    focusInterpretation.setForceFeedbackEvenIfMicrophoneActive(
        info.forceFeedbackEvenIfMicrophoneActive());
    focusInterpretation.setForceFeedbackEvenIfSsbActive(info.forceFeedbackEvenIfSsbActive());
    focusInterpretation.setIsNavigateByUser(true);
    focusInterpretation.setColumnWrap(info.columnWrap);
    EventInterpretation eventInterpreted =
        new EventInterpretation(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    eventInterpreted.setAccessibilityFocusInterpretation(focusInterpretation);
    eventInterpreted.setReadOnly();
    return eventInterpreted;
  }

  private void updatePreferredDirection(FocusActionInfo info) {
    NavigationAction action = info.navigationAction;
    if (action != null && action.actionType == NavigationAction.DIRECTIONAL_NAVIGATION) {
      if (action.searchDirection == TraversalStrategy.SEARCH_FOCUS_FORWARD) {
        preferredDirectionIndex = 0;
      } else if (action.searchDirection == TraversalStrategy.SEARCH_FOCUS_BACKWARD) {
        preferredDirectionIndex = 1;
      }
    }
  }

  /** Whether focus set with {@code info} may be spoken early, before looking at its node. */
  private boolean shouldSpeakFocusEarly(FocusActionInfo info) {
    return info.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION
        && info.navigationAction != null
        && !info.forceMuteFeedback
        && !globalVariables.hasSkipFocusProcessing();
  }

  /** Whether focus on {@code node} may be spoken early. */
  private boolean shouldSpeakFocusEarly(AccessibilityNodeInfoCompat node) {
    return shouldSpeakFocusEarly(node, false);
  }

  private boolean shouldSpeakFocusBeforeAction(AccessibilityNodeInfoCompat node, boolean touch) {
    int role = Role.getRole(node);
    boolean namedOnlyByEvent =
        TextUtils.isEmpty(AccessibilityNodeInfoUtils.getNodeText(node))
            && TextUtils.isEmpty(node.getStateDescription())
            && TextUtils.isEmpty(node.getHintText())
            && (node.getChildCount() == 0
                || AccessibilityNodeInfoUtils.isClickableWithOnlyDecorativeChild(node));
    return role != Role.ROLE_WEB_VIEW
        && role != Role.ROLE_SEEK_CONTROL
        && role != Role.ROLE_PROGRESS_BAR
        && !AccessibilityNodeInfoUtils.isPage(node)
        && !(role == Role.ROLE_IMAGE
            && AccessibilityNodeInfoUtils.supportsAction(
                node, AccessibilityNodeInfoCompat.ACTION_SELECT))
        && (!namedOnlyByEvent || isCompose(node))
        && shouldSpeakFocusEarly(node, touch);
  }

  private static boolean isCompose(AccessibilityNodeInfoCompat node) {
    return TextUtils.equals(node.getClassName(), "androidx.compose.ui.platform.ComposeView")
        || TextUtils.equals(node.getClassName(), "androidx.compose.ui.platform.AndroidComposeView")
        || node.unwrap().getAvailableExtraData().contains("androidx.compose.ui.semantics.id");
  }

  private boolean isTelegramRowDescriptionForFocus(AccessibilityEvent event) {
    if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        || event.getContentChangeTypes() != AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION
        || !TelegramReplyQuote.isTelegram(event.getPackageName())) {
      return false;
    }
    AccessibilityNodeInfoCompat source = AccessibilityEventUtils.sourceCompat(event);
    if (source == null || !TelegramChatCell.isDescribedOnFocus(source)) {
      return false;
    }
    boolean focusHandled = source.equals(focusEventNode);
    if (TelegramChatCell.isDescriptionForFocusEvent(
        event.getContentChangeTypes(), true, source.isAccessibilityFocused(), focusHandled)) {
      return true;
    }
    if (focusHandled && source.isAccessibilityFocused()) {
      CharSequence eventDesc =
          !TextUtils.isEmpty(event.getContentDescription())
              ? event.getContentDescription()
              : source.getContentDescription();
      return !TextUtils.isEmpty(eventDesc)
          && TextUtils.equals(eventDesc, lastFocusEventContentDescription);
    }
    return false;
  }

  private boolean shouldSpeakFocusEarly(AccessibilityNodeInfoCompat node, boolean touch) {
    if (node.getWindowId() != globalVariables.getCurrentWindowId()) {
      return false;
    }
    int role = Role.getRole(node);
    boolean preparedControl = LatencyExperiments.Feature.EARLY_CONTROLS.enabled()
        && (!TextUtils.isEmpty(node.getText()) || !TextUtils.isEmpty(node.getContentDescription())
            || node.getRangeInfo() != null);
    if (role == Role.ROLE_TEXT_ENTRY_KEY
        || role == Role.ROLE_KEYBOARD_KEY
        || (!preparedControl && (role == Role.ROLE_SEEK_CONTROL
            || role == Role.ROLE_PROGRESS_BAR || AccessibilityNodeInfoUtils.isPage(node)))
        || WebInterfaceUtils.supportsWebActions(node)) {
      return false;
    }
    // A Telegram/Nekogram chat list row (DialogCell) reuses ViewHolders and only updates its
    // contentDescription when focused, so speaking before TYPE_VIEW_ACCESSIBILITY_FOCUSED
    // reads the previous recycled conversation and triggers a delayed second utterance.
    if (TelegramChatCell.isDescribedOnFocus(node)) {
      return false;
    }

    int windowId = node.getWindowId();
    boolean isIme;
    if (windowId != -1 && windowId == cachedWindowTypeId) {
      isIme = cachedWindowIsIme;
    } else {
      AccessibilityWindowInfo window = AccessibilityNodeInfoUtils.getWindow(node.unwrap());
      isIme =
          AccessibilityWindowInfoUtils.getType(window)
              == AccessibilityWindowInfo.TYPE_INPUT_METHOD;
      if (windowId != -1) {
        cachedWindowTypeId = windowId;
        cachedWindowIsIme = isIme;
      }
    }
    if (isIme) {
      return false;
    }
    // An item only partly on screen, which the swipe is about to scroll into view, can have all
    // its text in children still off screen, which descriptions leave out unless they are spoken
    // as they will be after the scroll. Otherwise the app's event, after the scroll, says it.
    return touch || speakItemsBeforeScroll || !hasChildOffScreen(node);
  }

  /** Whether a child of {@code node} is off screen. */
  private static boolean hasChildOffScreen(AccessibilityNodeInfoCompat node) {
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child != null && !child.isVisibleToUser()) {
        return true;
      }
    }
    return false;
  }

  private PreparedFocusSpeech.Origin preparationOrigin() {
    return new PreparedFocusSpeech.Origin(
        globalVariables.getCurrentWindowId(), globalVariables.currentFocusInScrollableNode(),
        globalVariables.getCollectionRole(),
        String.valueOf(EventTypeViewAccessibilityFocusedFeedbackRule.currentContainerTitle));
  }

  /** Prepares the announcements of the nodes next to {@code node}, which focus just moved to. */
  private void onFocusMoved(AccessibilityNodeInfoCompat node) {
    if (!node.equals(lastFocusedNode)) {
      long now = SystemClock.uptimeMillis();
      if (lastDistinctFocusMs >= 0 && now - lastDistinctFocusMs < 100) {
        deferSecondUntil = now + 100;
      }
      lastDistinctFocusMs = now;
    }
    lastFocusedNode = node;
    schedulePreparation();
  }

  private boolean preparationEnabled() {
    return latencyExtrasEnabled && (prepareAdjacentSpeechEnabled || prepareSecondAheadSpeechEnabled
        || LatencyExperiments.preparePcm());
  }

  private static final int WEB_QUIET_MS = 16;
  private static final int WEB_READ_MS = 18;
  private static final int WEB_LIFETIME_MS = 600;
  private volatile @Nullable WebAudio pendingWeb;

  private static void countWeb(PreparedSpeechWork reason) {
    Performance.getInstance().onPreparedSpeechWork(reason);
  }

  public void cancelWebAudio() {
    WebAudio plan = pendingWeb;
    if (plan != null) plan.finish(PreparedSpeechWork.WEB_STALE);
  }

  static @Nullable String probedWebText(AccessibilityNodeInfoCompat node) {
    if (excludedWebNode(node) || !node.isAccessibilityFocused() || node.getChildCount() != 0
        || TextUtils.isEmpty(node.getPackageName()) || !WebInterfaceUtils.supportsWebActions(node)
        || !WebLookup.simple(node) || !TextUtils.isEmpty(node.getRoleDescription())
        || !TextUtils.isEmpty(node.getContainerTitle())
        || AccessibilityFocusInterpreter.isDecorativeWebMarker(node)) return null;
    return plainText(node);
  }

  public boolean canUseWebProbe(AccessibilityNodeInfoCompat node) {
    return latencyExtrasEnabled && !excludedWebNode(node)
        && node.getWindowId() == globalVariables.getCurrentWindowId()
        && !globalVariables.hasSkipFocusProcessing()
        && !com.google.android.accessibility.utils.NodeOverrides.hasSource()
        && !LatencyExperiments.preparationTouchActive(fingerDown.getAsBoolean());
  }

  public boolean prepareProbedWebAudio(AccessibilityNodeInfoCompat node) {
    if (!preparationEnabled() || !LatencyExperiments.preparePcm()
        || !LatencyExperiments.Feature.PCM_ADJACENT.enabled()
        || LatencyExperiments.preparationInputIsActive(4)) return false;
    String text = probedWebText(node);
    if (text == null) return false;
    compositor.prepareWebText(text, preparationGeneration);
    return true;
  }

  private void scheduleWebAudio(AccessibilityNodeInfoCompat pivot, int step) {
    if (step == 0 || !preparationEnabled() || !LatencyExperiments.preparePcm()
        || !LatencyExperiments.Feature.PCM_ADJACENT.enabled() || excludedWebNode(pivot)) return;
    cancelWebAudio();
    WebAudio plan = new WebAudio(pivot, step);
    pendingWeb = plan;
    countWeb(PreparedSpeechWork.WEB_PLANNED);
    handler.postDelayed(plan, LatencyExperiments.inputQuietDelay(WEB_QUIET_MS));
    handler.postDelayed(plan.expire, WEB_LIFETIME_MS);
  }

  private final class WebAudio implements Runnable {
    final AccessibilityNodeInfoCompat pivot;
    final int step;
    final long generation = preparationGeneration;
    final long changes = PreparedFocusSpeech.changeCount();
    final long expires = SystemClock.uptimeMillis() + WEB_LIFETIME_MS;
    final Runnable expire = () -> finish(PreparedSpeechWork.WEB_EXPIRED);
    boolean awaitingRelease;
    boolean retried;

    WebAudio(AccessibilityNodeInfoCompat pivot, int step) {
      this.pivot = pivot;
      this.step = step;
    }

    void finish(PreparedSpeechWork reason) {
      if (pendingWeb != this) return;
      pendingWeb = null;
      handler.removeCallbacks(this);
      handler.removeCallbacks(expire);
      countWeb(reason);
    }

    boolean ready() {
      if (pendingWeb != this) return false;
      if (generation != preparationGeneration || pivot != lastFocusedNode || pivot != focusEventNode
          || changes != PreparedFocusSpeech.changeCount() || !preparationEnabled()
          || com.google.android.accessibility.utils.NodeOverrides.hasSource()
          || !LatencyExperiments.preparePcm() || !LatencyExperiments.Feature.PCM_ADJACENT.enabled()
          || pivot.getWindowId() != globalVariables.getCurrentWindowId()
          || globalVariables.hasSkipFocusProcessing()) {
        finish(PreparedSpeechWork.WEB_STALE);
        return false;
      }
      if (SystemClock.uptimeMillis() >= expires) {
        finish(PreparedSpeechWork.WEB_EXPIRED);
        return false;
      }
      boolean touching = LatencyExperiments.preparationTouchActive(fingerDown.getAsBoolean())
          || LatencyExperiments.preparationInputIsActive(0);
      if (!touching && !LatencyExperiments.preparationInputIsActive(WEB_QUIET_MS)) return true;
      if (retried) {
        finish(PreparedSpeechWork.WEB_BUSY);
        return false;
      }
      countWeb(PreparedSpeechWork.WEB_DEFERRED);
      awaitingRelease = true;
      if (!touching) released();
      return false;
    }

    void released() {
      if (!awaitingRelease || pendingWeb != this) return;
      awaitingRelease = false;
      retried = true;
      handler.postDelayed(this, LatencyExperiments.inputQuietDelay(WEB_QUIET_MS));
    }

    @Override
    public void run() {
      if (!ready()) return;
      if (retried) countWeb(PreparedSpeechWork.WEB_RESUMED);
      AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(pivot);
      TARGET_READER.execute(() -> {
        long deadline = Math.min(expires, SystemClock.uptimeMillis() + WEB_READ_MS);
        WebLookup lookup = new WebLookup();
        String text;
        try {
          text = lookup.read(copy, step, () -> pendingWeb != this
              || SystemClock.uptimeMillis() >= deadline
              || LatencyExperiments.preparationInputIsActive(WEB_QUIET_MS));
        } catch (RuntimeException unavailable) {
          handler.post(() -> finish(PreparedSpeechWork.WEB_READ_FAILED));
          return;
        } finally {
          copy.recycle();
        }
        if (pendingWeb != this) return;
        boolean timedOut = SystemClock.uptimeMillis() >= deadline;
        handler.post(() -> {
          if (!ready()) return;
          if (timedOut || text == null) {
            finish(timedOut ? PreparedSpeechWork.WEB_EXPIRED : lookup.failure);
            return;
          }
          if (lookup.nested) countWeb(PreparedSpeechWork.WEB_NESTED_TEXT);
          finish(PreparedSpeechWork.WEB_PREPARE_TEXT);
          compositor.prepareWebText(text, generation);
        });
      });
    }
  }

  private static boolean excludedWebNode(AccessibilityNodeInfoCompat node) {
    return node.isPassword() || node.isEditable() || node.getWindowId() < 0
        || (android.os.Build.VERSION.SDK_INT >= 34 && node.unwrap().isAccessibilityDataSensitive());
  }

  static @Nullable String adjacentWebText(
      AccessibilityNodeInfoCompat pivot, int step, BooleanSupplier cancelled) {
    return new WebLookup().read(pivot, step, cancelled);
  }

  private static final class WebLookup {
    private static final int MAX_DEPTH = 3;
    private int remaining = 24;
    private boolean nested;
    private boolean passedMarker;
    private boolean markerOnly;
    private PreparedSpeechWork failure = PreparedSpeechWork.WEB_NO_SIBLING;

    private @Nullable String stop(PreparedSpeechWork reason) {
      failure = reason;
      return null;
    }

    private boolean available(BooleanSupplier cancelled) {
      if (cancelled.getAsBoolean()) {
        failure = PreparedSpeechWork.WEB_BUSY;
        return false;
      }
      if (remaining-- <= 0) {
        failure = PreparedSpeechWork.WEB_READ_LIMIT;
        return false;
      }
      return true;
    }

    private static boolean sameDocument(
        AccessibilityNodeInfoCompat pivot, AccessibilityNodeInfoCompat node) {
      return node.getWindowId() == pivot.getWindowId()
          && TextUtils.equals(node.getPackageName(), pivot.getPackageName())
          && !excludedWebNode(node);
    }

    private static boolean simple(AccessibilityNodeInfoCompat node) {
      return node.isVisibleToUser() && node.isEnabled() && !node.isClickable()
          && !node.isLongClickable() && !node.isCheckable() && !node.isSelected()
          && !node.isHeading() && !node.isTextEntryKey() && !node.isScrollable()
          && TextUtils.isEmpty(node.getStateDescription())
          && !isDynamicTimestampOrProgressNode(node);
    }

    private static boolean wrapper(AccessibilityNodeInfoCompat node) {
      return simple(node) && !node.isFocusable() && !node.isScreenReaderFocusable()
          && TextUtils.isEmpty(node.getText()) && TextUtils.isEmpty(node.getContentDescription())
          && TextUtils.isEmpty(node.getRoleDescription()) && TextUtils.isEmpty(node.getContainerTitle())
          && WebInterfaceUtils.supportsWebActions(node) && Role.getRole(node) != Role.ROLE_WEB_VIEW;
    }

    @Nullable String read(AccessibilityNodeInfoCompat pivot, int step, BooleanSupplier cancelled) {
      if ((step != 1 && step != -1) || excludedWebNode(pivot)
          || !WebInterfaceUtils.supportsWebActions(pivot) || TextUtils.isEmpty(pivot.getPackageName())) {
        return stop(PreparedSpeechWork.WEB_BOUNDARY);
      }
      AccessibilityNodeInfoCompat current = pivot;
      Set<AccessibilityNodeInfoCompat> visited = new HashSet<>();
      visited.add(pivot);
      for (int level = 0; level < MAX_DEPTH; level++) {
        if (!available(cancelled)) return null;
        AccessibilityNodeInfoCompat parent = current.getParent();
        if (parent == null) return null;
        if (!sameDocument(pivot, parent) || !visited.add(parent)) {
          return stop(PreparedSpeechWork.WEB_BOUNDARY);
        }
        int count = parent.getChildCount();
        int start = step > 0 ? 0 : count - 1;
        boolean found = false;
        for (int i = start; i >= 0 && i < count; i += step) {
          if (!available(cancelled)) return null;
          boolean prefetch = i == start && count > 3 && count <= 8 && BuildVersionUtils.isAtLeastT();
          AccessibilityNodeInfoCompat child = prefetch
              ? parent.getChild(i, AccessibilityNodeInfoCompat.FLAG_PREFETCH_SIBLINGS)
              : parent.getChild(i);
          if (child == null) return stop(PreparedSpeechWork.WEB_READ_FAILED);
          if (found) {
            if (skipMarker(pivot, child, visited)) continue;
            String text = descend(pivot, child, step, cancelled, visited);
            if (!markerOnly) return text;
            markerOnly = false;
            continue;
          }
          found = current.equals(child) && Objects.equals(current.getUniqueId(), child.getUniqueId());
        }
        if (!found) return stop(PreparedSpeechWork.WEB_PIVOT_MISSING);
        if (!wrapper(parent)) return null;
        current = parent;
        nested = true;
      }
      return stop(PreparedSpeechWork.WEB_READ_LIMIT);
    }

    private boolean skipMarker(AccessibilityNodeInfoCompat pivot, AccessibilityNodeInfoCompat node,
        Set<AccessibilityNodeInfoCompat> visited) {
      if (passedMarker || !sameDocument(pivot, node)
          || !AccessibilityFocusInterpreter.isDecorativeWebMarker(node)
          || !simple(node) || !WebInterfaceUtils.supportsWebActions(node)
          || !visited.add(node)) return false;
      passedMarker = true;
      return true;
    }

    private @Nullable String descend(AccessibilityNodeInfoCompat pivot,
        AccessibilityNodeInfoCompat node, int step, BooleanSupplier cancelled,
        Set<AccessibilityNodeInfoCompat> visited) {
      boolean singlePath = true;
      for (int depth = 0; depth <= MAX_DEPTH; depth++) {
        if (cancelled.getAsBoolean()) return stop(PreparedSpeechWork.WEB_BUSY);
        if (!sameDocument(pivot, node) || !visited.add(node)) {
          return stop(PreparedSpeechWork.WEB_BOUNDARY);
        }
        int count = node.getChildCount();
        if (count == 0) {
          if (!simple(node) || !WebInterfaceUtils.supportsWebActions(node)) {
            return stop(PreparedSpeechWork.WEB_FILTERED);
          }
          String text = plainText(node);
          return text == null ? stop(PreparedSpeechWork.WEB_FILTERED) : text;
        }
        if (!wrapper(node)) return stop(PreparedSpeechWork.WEB_FILTERED);
        if (depth == MAX_DEPTH) break;
        if (!available(cancelled)) return null;
        int index = step > 0 ? 0 : count - 1;
        AccessibilityNodeInfoCompat child = node.getChild(index);
        if (child == null) return stop(PreparedSpeechWork.WEB_READ_FAILED);
        if (skipMarker(pivot, child, visited)) {
          if (count == 1) {
            markerOnly = singlePath;
            return stop(PreparedSpeechWork.WEB_NO_SIBLING);
          }
          if (!available(cancelled)) return null;
          child = node.getChild(index + step);
          if (child == null) return stop(PreparedSpeechWork.WEB_READ_FAILED);
        }
        singlePath &= count == 1;
        node = child;
        nested = true;
      }
      return stop(PreparedSpeechWork.WEB_READ_LIMIT);
    }
  }

  private static @Nullable String plainText(AccessibilityNodeInfoCompat node) {
    CharSequence text = node.getText();
    if (TextUtils.isEmpty(text)) {
      text = node.getContentDescription();
    } else if (!TextUtils.isEmpty(node.getContentDescription())) {
      return null;
    }
    if (text == null || text.length() < 2 || text.length() > 240
        || (text instanceof android.text.Spanned spans
            && spans.getSpans(0, text.length(), Object.class).length != 0)) return null;
    String value = text.toString().trim();
    return value.isEmpty() ? null : value;
  }

  private void schedulePreparation() {
    cancelWebAudio();
    preparationGeneration = LatencyExperiments.beginFocusPreparation();
    // Q11 (round 3): a deferred preparation that dies here — focus moved again while it was
    // waiting for touch to end, or for input to go quiet — is counted, so the next round can
    // tell a delayed preparation from a lost one.
    if (waitingForTouchEnd) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.TOUCH_DEFERRED_DIED);
      if (consecutivePreparedMisses < SECOND_AHEAD_MISS_BACKOFF_THRESHOLD) {
        consecutivePreparedMisses++;
      }
    }
    if (waitingForIdle) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.IDLE_DEFERRED_DIED);
    }
    preparationPass = null;
    waitingForTouchEnd = false;
    waitingForIdle = false;
    retriedMissingOrder = false;
    handler.removeCallbacks(prepareSwipeTargets);
    handler.removeCallbacks(prepareNextSwipeTarget);
    if (preparationEnabled() && lastFocusedNode != null
        && targetPredictor != null && !WebInterfaceUtils.supportsWebActions(lastFocusedNode)) {
      long delayMs =
          isDynamicChatPackage(lastFocusedNode) ? PREPARE_CHAT_DELAY_MS : PREPARE_DELAY_MS;
      handler.postDelayed(prepareSwipeTargets, delayMs);
    }
  }

  public void onTouchInteractionEnded() {
    if (Looper.myLooper() != handler.getLooper()) {
      handler.post(this::onTouchInteractionEnded);
      return;
    }
    WebAudio plan = pendingWeb;
    if (plan != null) plan.released();
    if (waitingForTouchEnd) {
      waitingForTouchEnd = false;
      Runnable resume = preparationPass == null ? prepareSwipeTargets : prepareNextSwipeTarget;
      handler.removeCallbacks(resume);
      handler.postDelayed(resume, LatencyExperiments.inputQuietDelay(4));
    }
  }

  private boolean waitForTouchEnd() {
    if (!LatencyExperiments.preparationTouchActive(fingerDown.getAsBoolean())) {
      return false;
    }
    waitingForTouchEnd = true;
    Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.WAITING_FOR_TOUCH);
    return true;
  }

  /**
   * Q3: prepares the announcement of the focused item itself, not only the nodes a swipe
   * would reach. The prepared audio is exactly what the user is about to hear from the
   * focused item, and a later return to it can use it. The focused item needs no traversal
   * order, so this runs before the order check in {@link #prepareSwipeTargets}.
   */
  private void prepareFocusedItem(AccessibilityNodeInfoCompat pivot) {
    TargetPredictor predictor = targetPredictor;
    if (predictor == null) {
      return;
    }
    int targetType = predictor.currentTargetType();
    // Foreground speech for the focused item is already captured passively by NavigationPcmCache,
    // so skip queuing it on the background TTS engine and let adjacent targets synthesize first.
    boolean prepareAudio = false;
    boolean storePreparedSpeech =
        (prepareAdjacentSpeechEnabled || prepareSecondAheadSpeechEnabled)
            && PreparedFocusSpeech.shouldPrepare(pivot);
    if (!prepareAudio && !storePreparedSpeech) {
      return;
    }
    PreparedFocusSpeech.Prepared cached =
        storePreparedSpeech ? PreparedFocusSpeech.peekCurrent(pivot, targetType, preparationOrigin()) : null;
    if (cached == null) {
      // Q1 (round 3): the pivot just arrived in a live focus event, so it is current by
      // construction — it is never vetoed as stale, whatever the saved order says.
      prepareFocusSpeech(
          pivot, targetType, prepareAudio, storePreparedSpeech, ColumnWrap.NONE,
          PreparedFocusSpeech.changeCount(), null);
    } else if (prepareAudio) {
      compositor.prepareNavigationFeedback(cached.getFeedback(), preparationGeneration);
    }
  }

  /**
   * Works out the announcements of the nodes that a swipe forward or back from the focused node
   * would most likely reach, while the user listens to the focused node, so that the swipe can
   * speak one at once. Finding them also fetches them from the app, so that the swipe's own search
   * finds them already fetched.
   */
  private boolean prepareLiveAdjacent(AccessibilityNodeInfoCompat pivot, boolean allowRetry) {
    TargetPredictor predictor = targetPredictor;
    if (predictor == null || !LatencyExperiments.Feature.SCOPED_CACHE.enabled()
        || (!prepareAdjacentSpeechEnabled && !LatencyExperiments.Feature.PCM_ADJACENT.enabled())
        || LatencyExperiments.preparationInputIsActive(0)
        || com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation
            .swipeScrollPending()) return false;
    long wait = LatencyExperiments.inputQuietDelay(
        TraversalTreeCache.orderForPrediction(pivot) == null ? 60 : 4);
    if (wait > 0) {
      if (!allowRetry) return false;
      waitingForIdle = true;
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.WAITING_FOR_IDLE);
      handler.removeCallbacks(prepareSwipeTargets);
      handler.postDelayed(prepareSwipeTargets, wait);
      return true;
    }
    int direction = SWIPE_DIRECTIONS[preferredDirectionIndex];
    try {
      int type = predictor.currentTargetType();
      AccessibilityNodeInfoCompat target = type == NavigationTarget.TARGET_DEFAULT
          ? predictor.predictTarget(pivot, direction)
          : predictor.predictTarget(pivot, direction, type);
      if (target == null || !target.isVisibleToUser() || target.getWindowId() != pivot.getWindowId()
          || WebInterfaceUtils.supportsWebActions(target)
          || TelegramChatCell.isDescribedOnFocus(target)
          || (isDynamicTimestampOrProgressNode(target)
              && !(LatencyExperiments.Feature.PCM_ADJACENT.enabled() && chatAudioOnly(target)))
          || target.isEditable() || target.isPassword()) return false;
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.LIVE_ADJACENT);
      prepareSwipeTarget(pivot, target, direction, type,
          LatencyExperiments.Feature.PCM_ADJACENT.enabled(), prepareAdjacentSpeechEnabled);
      return true;
    } catch (RuntimeException failure) {
      return false;
    }
  }

  private void prepareSwipeTargets() {
    boolean allowRetry = !waitingForIdle;
    waitingForIdle = false;
    if (!preparationEnabled()) {
      return;
    }
    @Nullable AccessibilityNodeInfoCompat pivot = lastFocusedNode;
    if (pivot == null || targetPredictor == null || WebInterfaceUtils.supportsWebActions(pivot)
        || waitForTouchEnd()) {
      // A swipe may be starting, and must not wait for this.
      return;
    }
    if (!PreparedFocusSpeech.shouldPrepare(pivot)
        || TraversalTreeCache.shouldUseLiveTraversal(pivot.getWindowId())) {
      if (!prepareLiveAdjacent(pivot, allowRetry)) {
        Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.SUPPRESSED_WINDOW);
      }
      return;
    }
    if (TraversalTreeCache.orderForPrediction(pivot) == null) {
      TraversalTreeCache.rememberPivot(pivot);
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.MISSING_ORDER);
      if (!retriedMissingOrder) {
        retriedMissingOrder = true;
        // Q5: prepare again when the order build completes, instead of after a fixed 48 ms.
        // Registering on the in-flight build also starts one when none is running yet: the
        // build is the same one warm() would have started, and warm() is a no-op while a
        // build is active. Only when no window root can be found at all, or the order cache
        // is off, is there nothing to register on, and the single 48 ms retry is kept for
        // that case.
        int windowId = pivot.getWindowId();
        boolean fresh = TraversalTreeCache.getEnabled() && context instanceof AccessibilityService
            && windowId >= 0;
        @Nullable AccessibilityNodeInfoCompat root =
            !fresh && TraversalTreeCache.getEnabled() ? AccessibilityNodeInfoUtils.getRoot(pivot) : null;
        if (fresh || root != null) {
          long generation = preparationGeneration;
          java.util.function.Consumer<AsyncTraversalOrder.Result> onOrder = result -> {
            if (result == AsyncTraversalOrder.Result.READY
                && generation == preparationGeneration
                && Objects.equals(lastFocusedNode, pivot)) {
              // Drop any steps of the pass that ran without an order (see below) before
              // starting the order-based pass, as schedulePreparation() does.
              handler.removeCallbacks(prepareNextSwipeTarget);
              handler.post(prepareSwipeTargets);
            }
          };
          if (fresh && context instanceof AccessibilityService service) {
            AsyncTraversalOrder.requestFresh(service, windowId, null, onOrder);
          } else {
            AsyncTraversalOrder.request(root, null, onOrder);
          }
        } else {
          handler.postDelayed(prepareSwipeTargets, PREPARE_ORDER_RETRY_MS);
        }
      }
      // Q7 wiring: no return here. The pass below still runs, so predictTarget is reached
      // with no order and its local-neighbour fallback can find the swipe targets at once
      // instead of waiting for the build. Without that fallback predictTarget returns null
      // and the pass prepares nothing; the Q5 re-run above then prepares the order-based
      // targets when the build lands, correcting any local guess (a wrong guess only wastes
      // its prepared speech — the real swipe re-derives its target and never reads it).
    }
    int pivotWindowId = pivot.getWindowId();
    if (pivotWindowId != lastPreparedWindowId) {
      lastPreparedWindowId = pivotWindowId;
      consecutivePreparedMisses = 0;
    }
    boolean allowSecondAhead =
        (prepareSecondAheadSpeechEnabled || LatencyExperiments.Feature.PCM_SECOND.enabled())
            && consecutivePreparedMisses < SECOND_AHEAD_MISS_BACKOFF_THRESHOLD
            && SystemClock.uptimeMillis() >= deferSecondUntil;
    int maximumDistance = allowSecondAhead ? 2 : 1;
    preparationPass =
        new PreparationPass(pivot, maximumDistance, targetPredictor.currentTargetType(),
            preferredDirectionIndex);
    long originGeneration = preparationGeneration;
    prepareNextSwipeTarget.run();
    handler.post(() -> {
      if (originGeneration == preparationGeneration && preparationEnabled()
          && Objects.equals(pivot, lastFocusedNode)
          && !LatencyExperiments.preparationTouchActive(fingerDown.getAsBoolean())) {
        prepareFocusedItem(pivot);
      }
    });
  }

  /** Prepares one predicted node at a time, yielding to input between synchronous app queries. */
  private void prepareNextSwipeTarget() {
    // Q11 (round 3): the idle retry ran — clear the flag first, on every path, so
    // schedulePreparation() only counts attempts whose re-post never ran.
    waitingForIdle = false;
    PreparationPass pass = preparationPass;
    TargetPredictor predictor = targetPredictor;
    if (pass == null
        || !preparationEnabled()
        || predictor == null
        || !Objects.equals(pass.focusedNode, lastFocusedNode)
        || !PreparedFocusSpeech.shouldPrepare(pass.focusedNode)
        || TraversalTreeCache.shouldUseLiveTraversal(pass.focusedNode.getWindowId())) {
      preparationPass = null;
      return;
    }
    if (waitForTouchEnd()) {
      return;
    }
    long waitMs = LatencyExperiments.Feature.INPUT_PRIORITY.enabled()
        ? LatencyExperiments.inputQuietDelay(4) : 0;
    if (waitMs > 0) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.WAITING_FOR_IDLE);
      waitingForIdle = true;
      handler.postDelayed(prepareNextSwipeTarget, waitMs);
      return;
    }
    int targetType = pass.targetType();
    int direction = pass.direction();
    @Nullable AccessibilityNodeInfoCompat currentPivot = pass.pivot();
    @Nullable AccessibilityNodeInfoCompat target = null;
    try {
      if (currentPivot != null) {
        // Repeated failures for the same target type do not rerun the search or count NO_TARGET
        // twice. A different reading control can still have a valid target.
        if (pass.failedBefore(currentPivot, direction, targetType)) {
          Performance.getInstance()
              .onPreparedSpeechWork(PreparedSpeechWork.NULL_PREDICTION_CACHED);
        } else {
          target = targetType == NavigationTarget.TARGET_DEFAULT
                ? predictor.predictTarget(currentPivot, direction)
                : predictor.predictTarget(currentPivot, direction, targetType);
          if (target == null) {
            pass.noteFailed(currentPivot, direction, targetType);
          }
        }
      }
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "Cannot predict swipe target: %s", e);
      preparationPass = null;
      return;
    }

    if (target != null) {
      boolean shouldPrepareSpeech =
          (pass.distance == 1 && (prepareAdjacentSpeechEnabled
              || LatencyExperiments.Feature.PCM_ADJACENT.enabled()))
              || (pass.distance == 2 && (prepareSecondAheadSpeechEnabled
                  || LatencyExperiments.Feature.PCM_SECOND.enabled()));
      if (shouldPrepareSpeech) {
        boolean prepareAudio = pass.distance == 1
            ? LatencyExperiments.Feature.PCM_ADJACENT.enabled()
            : LatencyExperiments.Feature.PCM_SECOND.enabled();
        boolean storePreparedSpeech =
            (pass.distance == 1 ? prepareAdjacentSpeechEnabled : prepareSecondAheadSpeechEnabled)
                && !WebInterfaceUtils.supportsWebActions(target)
                && PreparedFocusSpeech.shouldPrepare(target);
        PreparedFocusSpeech.Prepared cached =
            storePreparedSpeech ? PreparedFocusSpeech.peekCurrent(target, targetType, preparationOrigin()) : null;
        if (cached == null) {
          if (currentPivot != null) {
            prepareSwipeTarget(
                currentPivot, target, direction, targetType, prepareAudio, storePreparedSpeech);
          }
        } else if (prepareAudio) {
          compositor.prepareNavigationFeedback(cached.getFeedback(), preparationGeneration);
        }
      }
    }

    if (!pass.advance(target)) {
      preparationPass = null;
      return;
    }
    long stepDelay = (pass.distance == 1 && pass.directionIndex == 1 && pass.targetTypeIndex == 0)
        ? 0L : PREPARE_STEP_DELAY_MS;
    handler.postDelayed(prepareNextSwipeTarget, stepDelay);
  }

  /**
   * The reading control changed while the focus stayed where it was, so the targets the next
   * swipe would reach changed with it: prepare them around the focused node again.
   */
  public void onGranularityChanged() {
    schedulePreparation();
  }

  /**
   * Level 1 predictive swipe: when horizontal motion starts, immediately prepare the target in
   * {@code direction} so speech/PCM is ready before the OS finishes gesture recognition.
   */
  public void preparePredictedDirection(@SearchDirection int direction) {
    if (!preparationEnabled()) {
      return;
    }
    @Nullable AccessibilityNodeInfoCompat pivot = lastFocusedNode;
    TargetPredictor predictor = targetPredictor;
    if (pivot == null
        || predictor == null
        || !PreparedFocusSpeech.shouldPrepare(pivot)
        || TraversalTreeCache.shouldUseLiveTraversal(pivot.getWindowId())) {
      return;
    }
    int targetType = predictor.currentTargetType();
    @Nullable AccessibilityNodeInfoCompat target =
        targetType == NavigationTarget.TARGET_DEFAULT
            ? predictor.predictTarget(pivot, direction)
            : predictor.predictTarget(pivot, direction, targetType);
    if (target == null) {
      return;
    }
    boolean prepareAudio =
        LatencyExperiments.Feature.PCM_ADJACENT.enabled();
    boolean storePreparedSpeech =
        prepareAdjacentSpeechEnabled
            && !WebInterfaceUtils.supportsWebActions(target)
            && PreparedFocusSpeech.shouldPrepare(target);
    if (!prepareAudio && !storePreparedSpeech) {
      return;
    }
    PreparedFocusSpeech.Prepared cached =
        storePreparedSpeech ? PreparedFocusSpeech.peekCurrent(target, targetType, preparationOrigin()) : null;
    if (cached == null) {
      prepareSwipeTarget(pivot, target, direction, targetType, prepareAudio, storePreparedSpeech);
    } else if (prepareAudio) {
      compositor.prepareNavigationFeedback(cached.getFeedback(), preparationGeneration);
    }
  }

  private void prepareSwipeTarget(
      AccessibilityNodeInfoCompat pivot, AccessibilityNodeInfoCompat target,
      int direction, int targetType, boolean prepareAudio, boolean storePreparedSpeech) {
    if (!prepareAudio && !storePreparedSpeech) return;
    if (target.isPassword() || target.isEditable() || TelegramChatCell.isDescribedOnFocus(target)
        || (isDynamicTimestampOrProgressNode(target)
            && !(prepareAudio && chatAudioOnly(target)))) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.SKIPPED_DYNAMIC);
      return;
    }
    AccessibilityNodeInfoCompat node = AccessibilityNodeInfoCompat.obtain(target);
    long generation = preparationGeneration;
    long changes = PreparedFocusSpeech.changeCount();
    boolean lightweightPrefetch = isDynamicChatPackage(node);
    TARGET_READER.execute(() -> {
      if (generation != preparationGeneration) return;
      List<Object> snapshot;
      try {
        if (!readForAnnouncement(node, lightweightPrefetch) || !node.isVisibleToUser()) {
          Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.READER_FAILED);
          return;
        }
        if (generation != preparationGeneration) return;
        if (node.isPassword() || node.isEditable()) return;
        snapshot = storePreparedSpeech
            && (!isDynamicTimestampOrProgressNode(node) || canVerifyChatText(node))
            ? NodeFingerprint.of(node) : null;
      } catch (RuntimeException failure) {
        LogUtils.e(TAG, "Cannot read swipe target: %s", failure);
        return;
      }
      handler.post(() -> {
        if (generation != preparationGeneration || !preparationEnabled()
            || LatencyExperiments.preparationTouchActive(fingerDown.getAsBoolean())) {
          Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREDICTION_SUPERSEDED);
          return;
        }
        int columnWrap = ColumnWrap.detect(
            pivot, node, direction == TraversalStrategy.SEARCH_FOCUS_FORWARD,
            WindowUtils.isScreenLayoutRTL(context));
        prepareFocusSpeech(
            node, targetType, prepareAudio, storePreparedSpeech, columnWrap, changes, snapshot);
      });
    });
  }

  @SuppressLint("InlinedApi")
  private static boolean readForAnnouncement(
      AccessibilityNodeInfoCompat node, boolean lightweightPrefetch) {
    if (!node.refresh()) {
      return false;
    }
    if (!lightweightPrefetch && BuildVersionUtils.isAtLeastT()) {
      try {
        AccessibilityNodeInfo info = node.unwrap();
        info.getParent(AccessibilityNodeInfo.FLAG_PREFETCH_ANCESTORS);
        if (info.getChildCount() > 0) {
          info.getChild(0, AccessibilityNodeInfo.FLAG_PREFETCH_SIBLINGS
              | AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID);
        }
      } catch (RuntimeException failure) {
        LogUtils.d(TAG, "Could not prefetch swipe target relatives: %s", failure);
      }
    }
    return true;
  }

  private void prepareFocusSpeech(
      AccessibilityNodeInfoCompat node, @TargetType int targetType, boolean prepareAudio,
      boolean storePreparedSpeech, int columnWrap, long changesAtRead,
      @Nullable List<Object> snapshot) {
    boolean dynamic = isDynamicTimestampOrProgressNode(node);
    if (node.isPassword() || node.isEditable() || (dynamic && !(prepareAudio && chatAudioOnly(node)))) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.SKIPPED_DYNAMIC);
      return;
    }
    if (globalVariables.hasSkipFocusProcessing()
        || !shouldSpeakFocusEarly(node)) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.INELIGIBLE_NODE);
      return;
    }
    AccessibilityEvent event = focusEventFor(node);
    FocusActionInfo info =
        FocusActionInfo.builder()
            .setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION)
            .setColumnWrap(columnWrap)
            .build();
    // Working it out moves the focus state to the node, as a swipe would, so put it back after.
    PreparedFocusSpeech.Origin origin = preparationOrigin();
    GlobalVariables.SavedFocusState saved = globalVariables.saveFocusState();
    EventFeedback feedback;
    CharSequence containerTitle;
    try {
      globalVariables.updateStateFromFocusedNode(node);
      globalVariables.updateCollectionStateFromFocusedNode(node, event);
      feedback = getSwipeTargetFeedback(event, node, focusInterpretation(info));
      containerTitle = EventTypeViewAccessibilityFocusedFeedbackRule.currentContainerTitle;
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "Cannot prepare focus speech: %s", e);
      return;
    } finally {
      globalVariables.restoreFocusState(saved);
    }
    if (hasSpeech(feedback)) {
      if (storePreparedSpeech && (!dynamic || (snapshot != null && canVerifyChatText(node)))) {
        PreparedFocusSpeech.putSnapshot(
            node, feedback, containerTitle, targetType, columnWrap, changesAtRead, snapshot, origin,
            dynamic);
      }
      if (prepareAudio) compositor.prepareNavigationFeedback(feedback, preparationGeneration);
    } else {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.EMPTY_SPEECH);
    }
  }

  private static final Pattern RUNNING_TIME_PATTERN =
      Pattern.compile("\\b\\d{1,2}:\\d{2}(?::\\d{2})?\\b");
  private static final Pattern SPOKEN_TIME_VI_PATTERN =
      Pattern.compile(
          "(?:đã phát\\s+\\d+|\\d+\\s+phút\\s+\\d+\\s+giây|\\d+\\s+giờ\\s+\\d+\\s+phút)",
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  private static final String[] DYNAMIC_TIME_VIEW_ID_TOKENS = {
      "timestamp", "time_bar", "time_current", "time_elapsed", "time_remaining",
      "player_time", "chronometer", "elapsed_time", "current_time", "position_text",
      "exo_position", "exo_progress", "seek_bar", "seekbar", "scrubber"
  };

  /**
   * Returns true for live-updating playback timestamps, timers, progress bars, or live regions
   * whose text/contentDescription can advance silently without emitting a structural window change.
   * Those nodes must bypass cached snapshots and call {@link AccessibilityNodeInfoCompat#refresh()}.
   */
  static boolean isDynamicTimestampOrProgressNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    return dynamicControl(node) || hasRunningTimeText(node.getContentDescription())
        || hasRunningTimeText(node.getText());
  }

  static boolean canVerifyChatText(AccessibilityNodeInfoCompat node) {
    return node.getChildCount() == 0 && !TextUtils.isEmpty(node.getText())
        && TextUtils.isEmpty(node.getContentDescription()) && !node.isCheckable()
        && !node.isScrollable() && node.getRangeInfo() == null
        && (android.os.Build.VERSION.SDK_INT < 34 || !node.unwrap().isAccessibilityDataSensitive())
        && !WebInterfaceUtils.supportsWebActions(node) && plainText(node) != null
        && chatAudioOnly(node);
  }

  static boolean chatAudioOnly(AccessibilityNodeInfoCompat node) {
    if (!isDynamicChatPackage(node) || node.isPassword() || node.isEditable()
        || dynamicControl(node) || TelegramChatCell.isDescribedOnFocus(node)) return false;
    CharSequence description = node.getContentDescription();
    CharSequence text = node.getText();
    return (embeddedTimestamp(description) || embeddedTimestamp(text))
        && (description == null || !SPOKEN_TIME_VI_PATTERN.matcher(description).find())
        && (text == null || !SPOKEN_TIME_VI_PATTERN.matcher(text).find());
  }

  private static boolean embeddedTimestamp(@Nullable CharSequence value) {
    if (TextUtils.isEmpty(value)) return false;
    java.util.regex.Matcher time = RUNNING_TIME_PATTERN.matcher(value);
    if (!time.find() || time.group().length() > 5 || time.find()) return false;
    for (int i = 0; i < value.length(); i++) {
      if (Character.isLetter(value.charAt(i))) return true;
    }
    return false;
  }

  private static boolean dynamicControl(AccessibilityNodeInfoCompat node) {
    if (node.getLiveRegion() != View.ACCESSIBILITY_LIVE_REGION_NONE) {
      return true;
    }
    int role = Role.getRole(node);
    if (role == Role.ROLE_SEEK_CONTROL || role == Role.ROLE_PROGRESS_BAR) {
      return true;
    }
    CharSequence className = node.getClassName();
    if (className != null) {
      String cls = className.toString();
      if (cls.endsWith("Chronometer") || cls.endsWith("SeekBar") || cls.endsWith("ProgressBar")) {
        return true;
      }
    }
    String viewId = node.getViewIdResourceName();
    if (!TextUtils.isEmpty(viewId)) {
      int slash = viewId.lastIndexOf('/');
      String idName = (slash >= 0 ? viewId.substring(slash + 1) : viewId).toLowerCase(Locale.ROOT);
      for (String token : DYNAMIC_TIME_VIEW_ID_TOKENS) {
        if (idName.contains(token)) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean hasRunningTimeText(@Nullable CharSequence cs) {
    if (TextUtils.isEmpty(cs)) {
      return false;
    }
    String text = cs.toString();
    return RUNNING_TIME_PATTERN.matcher(text).find()
        || SPOKEN_TIME_VI_PATTERN.matcher(text).find();
  }

  /** Whether {@code feedback} says anything. */
  private static boolean hasSpeech(EventFeedback feedback) {
    return !TextUtils.isEmpty(feedback.ttsOutput().orElse(null));
  }

  /** Makes the focus event the app would send for {@code node}, without its source. */
  @SuppressWarnings("deprecation") // AccessibilityEvent(int) needs Android 11.
  private static AccessibilityEvent focusEventFor(AccessibilityNodeInfoCompat node) {
    AccessibilityEvent event =
        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    event.setEventTime(SystemClock.uptimeMillis());
    event.setClassName(node.getClassName());
    event.setPackageName(node.getPackageName());
    event.setContentDescription(node.getContentDescription());
    if (node.getText() != null) {
      event.getText().add(node.getText());
    }
    event.setEnabled(node.isEnabled());
    event.setChecked(node.isChecked());
    event.setPassword(node.isPassword());
    event.setScrollable(node.isScrollable());
    return event;
  }

  /** Passes text-event-interpretation to compositor. */
  public void accept(TextEventInterpreter.Interpretation textEventInterpreted) {
    AccessibilityEvent event = textEventInterpreted.event;
    globalVariables.setLastTextEditIsPassword(event.isPassword());
    if (textEventInterpreted.spokenFirst) {
      return;
    }

    int eventType =
        (textEventInterpreted.interpretation == null)
            ? Compositor.toCompositorEvent(event)
            : Compositor.toCompositorEvent(textEventInterpreted.interpretation.getEvent());
    EventInterpretation eventInterpreted = new EventInterpretation(eventType);
    eventInterpreted.setTextEventInterpretation(textEventInterpreted.interpretation);
    eventInterpreted.setPackageName(event.getPackageName());
    eventInterpreted.setReadOnly();

    compositor.handleEvent(event, textEventInterpreted.eventId, eventInterpreted);
  }

  /**
   * Speaks a text selection or traversal event that SandFly made for {@code node} before the app
   * makes the move it describes, as {@link #accept} speaks the app's event.
   */
  public void speakTextEvent(
      AccessibilityEvent event,
      AccessibilityNodeInfoCompat node,
      TextEventInterpretation interpretation,
      @Nullable EventId eventId) {
    globalVariables.setLastTextEditIsPassword(event.isPassword());
    EventInterpretation eventInterpreted =
        new EventInterpretation(Compositor.toCompositorEvent(interpretation.getEvent()));
    eventInterpreted.setTextEventInterpretation(interpretation);
    eventInterpreted.setPackageName(event.getPackageName());
    eventInterpreted.setReadOnly();
    compositor.handleEvent(event, node, eventId, eventInterpreted, /* preparedFeedback= */ null);
  }

  private boolean isEqualsToLastHoverEnteredKeyboardNode(@Nullable AccessibilityEvent event) {
    if (!FeatureFlagReader.enableEarlyAnnounceForLiftToType(context)
        || !AccessibilityEventFeedbackUtils.isEventRelatedToKeyboardKey(event)) {
      return false;
    }
    return Objects.equals(lastHoverEnteredNode, AccessibilityEventUtils.sourceCompat(event));
  }
}
