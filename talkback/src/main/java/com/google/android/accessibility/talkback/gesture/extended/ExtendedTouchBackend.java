package com.google.android.accessibility.talkback.gesture.extended;

import android.accessibilityservice.AccessibilityGestureEvent;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.TouchInteractionController;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.widget.Toast;
import android.view.Display;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.TouchInteractionMonitor;
import com.google.android.accessibility.talkback.focusmanagement.FocusFeedbackMapper;
import com.google.android.accessibility.talkback.gesture.GestureController;
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping;
import com.google.android.accessibility.talkback.appstore.KeyboardIntegration;
import com.google.android.accessibility.talkback.gesture.TwoFingerRotationTracker;
import com.google.android.accessibility.talkback.tutorial.TutorialHooks;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.gestures.GestureConfiguration;
import com.google.android.accessibility.utils.gestures.GestureManifold;
import com.google.android.accessibility.utils.gestures.MultiFingerDirectionalGesture;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.common.collect.ImmutableList;
import java.util.ArrayDeque;

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
final class ExtendedTouchBackend implements TouchInteractionController.Callback, GestureManifold.Listener {
  private static final String TAG = "ExtendedTouchBackend";
  private static final int MAX_PENDING_MOTION_EVENTS = 128;
  private static final int MIN_STATUS_BAR_HEIGHT_DP = 24;
  private final TalkBackService service;
  private final TouchInteractionController controller;
  private final GestureManifold detector;
  private @Nullable EdgeGestureInput edgeInput;
  private final Runnable claimEdge = this::claimEdge;
  private final Handler handler;
  private static final int LOW_LATENCY_STATIONARY_THRESHOLD_MS = 100;
  private static final float EARLY_MOTION_SLOP_RATIO = 0.38f;
  private static final float EARLY_VELOCITY_MIN_DISPLACEMENT_RATIO = 0.15f;
  private static final float EARLY_MOTION_VELOCITY_DP_PER_SEC = 70f;
  private static final long EARLY_MOTION_GRACE_MS = 65L;

  private final float dragSlop;
  private final float doubleTapSlop;
  private final float earlyMotionVelocityPxPerMs;
  private int dragPointerId = -1;
  private int otherPointerId = -1;
  private float dragStartX;
  private float dragStartY;
  private float otherStartX;
  private float otherStartY;
  private boolean twoFingerTracking;
  private boolean pinchConsumed;
  private boolean notificationShadeGesture;
  private float statusBarHeight;
  private final Runnable failure;
  private final boolean rotationEnabled;
  private final boolean extendedThreeFingerEnabled;
  private final boolean extendedFourFingerEnabled;
  private final boolean fastDoubleTapEnabled;
  private final TwoFingerRotationTracker rotationTracker;
  private final ArrayDeque<MotionEvent> queued = new ArrayDeque<>();
  private final float[] downY = new float[32];
  private final float[] downX = new float[32];
  private boolean completedInteraction;
  private boolean active;
  private boolean transitionPending;
  private int transitionTargetState = -1;
  private long transitionContactId;
  private long contactId;
  private int touchPointerCount;
  private boolean singlePointerContact;
  private int explorationRetries;
  private @Nullable MotionEvent contactDown;
  private @Nullable MotionEvent transitionDown;
  private boolean waitForTouchDown;
  private boolean gestureStarted;
  private boolean firstPointerOnly;
  private boolean virtualOverlayExploration;
  private int lastPointerX = Integer.MIN_VALUE;
  private int lastPointerY = Integer.MIN_VALUE;
  private boolean stationaryExplorationPending;
  private boolean lowLatencyTouchActive;
  private boolean earlyMotionDeferred;
  private float lastStationaryMoveX;
  private float lastStationaryMoveY;
  private long lastStationaryMoveTimeMs;
  private long lastSingleTapUpTimeMs = -1L;
  private float lastSingleTapUpX;
  private float lastSingleTapUpY;
  private boolean kbTwoFingerActive;
  private boolean kbTwoFingerMoved;
  private float kbTwoFingerStartX;
  private float kbTwoFingerStartY;
  private float kbTwoFingerLastX;
  private float kbTwoFingerLastY;
  private long movingTouchExplorationAt;
  private int minimumTouchExplorationMoveTimeMs;
  private int state = TouchInteractionController.STATE_CLEAR;
  private final Runnable transitionTimeout = () -> recoverTransition("no state callback");
  private final Runnable explore = () -> {
    if (active && !gestureStarted && controllerState() == TouchInteractionController.STATE_TOUCH_INTERACTING) {
      requestExploration();
    }
  };
  private final Runnable exploreStationaryTouch = this::exploreStationaryTouch;

  private void exploreStationaryTouch() {
    cancelStationaryTouchExploration();
    if (active && firstPointerOnly && !gestureStarted && !transitionPending
        && controllerState() == TouchInteractionController.STATE_TOUCH_INTERACTING) {
      requestExploration();
    }
  }

  ExtendedTouchBackend(TalkBackService service, Runnable failure) {
    this(service, failure, false, false, false, false);
  }

  ExtendedTouchBackend(
      TalkBackService service, Runnable failure, boolean rotationEnabled, boolean extendedEnabled) {
    this(service, failure, rotationEnabled, extendedEnabled, extendedEnabled, false);
  }

  ExtendedTouchBackend(
      TalkBackService service,
      Runnable failure,
      boolean rotationEnabled,
      boolean extendedEnabled,
      boolean fastDoubleTapEnabled) {
    this(service, failure, rotationEnabled, extendedEnabled, extendedEnabled, fastDoubleTapEnabled);
  }

  ExtendedTouchBackend(
      TalkBackService service,
      Runnable failure,
      boolean rotationEnabled,
      boolean extendedThreeFingerEnabled,
      boolean extendedFourFingerEnabled,
      boolean fastDoubleTapEnabled) {
    this.service = service;
    this.failure = failure;
    this.rotationEnabled = rotationEnabled;
    this.extendedThreeFingerEnabled = extendedThreeFingerEnabled;
    this.extendedFourFingerEnabled = extendedFourFingerEnabled;
    this.fastDoubleTapEnabled = fastDoubleTapEnabled;
    float touchSlop = ViewConfiguration.get(service).getScaledTouchSlop();
    rotationTracker =
        new TwoFingerRotationTracker(
            touchSlop * 2,
            touchSlop,
            clockwise ->
                service.onGesture(new AccessibilityGestureEvent(
                    clockwise
                        ? com.google.android.accessibility.talkback.gesture.GestureShortcutMapping.ROTATE_CLOCKWISE
                        : com.google.android.accessibility.talkback.gesture.GestureShortcutMapping.ROTATE_COUNTERCLOCKWISE,
                    Display.DEFAULT_DISPLAY, java.util.Collections.emptyList())),
            this::onPinch);
    handler = new Handler(service.getMainLooper());
    ViewConfiguration viewConfiguration = ViewConfiguration.get(service);
    dragSlop = touchSlop;
    doubleTapSlop = viewConfiguration.getScaledDoubleTapSlop();
    earlyMotionVelocityPxPerMs =
        (EARLY_MOTION_VELOCITY_DP_PER_SEC * service.getResources().getDisplayMetrics().density)
            / 1000f;
    controller = service.getTouchInteractionController(Display.DEFAULT_DISPLAY);
    if (controller == null) throw new IllegalStateException("No touch controller");
    detector = new GestureManifold(service, this, new GestureManifold.GestureConfigProvider() {
      @Override public boolean getSpeedUpTouchExploreState() { return true; }
      @Override public int minimumTouchExplorationMoveTimeMs() {
        return ExtendedTouchBackend.this.minimumTouchExplorationMoveTimeMs;
      }
      @Override public boolean isGestureAssigned(int gestureId) {
        return ExtendedTouchBackend.this.isGestureAssigned(gestureId);
      }
      @Override public boolean tapsRunWhenNothingFollows() {
        // Practice gestures and the tutorial's practice lesson say every gesture
        // performed, assigned or not.
        return !GestureController.trainingTakesGestures()
            && !TutorialHooks.takesAllGestures();
      }
    }, event -> {}, Display.DEFAULT_DISPLAY,
        ImmutableList.copyOf(service.getResources().getStringArray(R.array.extended_standard_gestures)));
    detector.setMultiFingerGesturesEnabled(true);
    detector.setTwoFingerPassthroughEnabled(true);
    if (extendedThreeFingerEnabled) {
      for (int id = ExtendedGestures.FIRST_THREE_FINGER_ID;
          id <= ExtendedGestures.LAST_THREE_FINGER_ID;
          id++) {
        detector.addGestureMatcher(new MultiFingerDirectionalGesture(service, 3, id,
            ExtendedGestures.first(id), ExtendedGestures.second(id), detector, event -> {}));
      }
    }
    if (extendedFourFingerEnabled) {
      for (int id = ExtendedGestures.FIRST_FOUR_FINGER_ID;
          id <= ExtendedGestures.LAST_FOUR_FINGER_ID;
          id++) {
        detector.addGestureMatcher(new MultiFingerDirectionalGesture(service, 4, id,
            ExtendedGestures.first(id), ExtendedGestures.second(id), detector, event -> {}));
      }
    }
  }

  void start() {
    updateStatusBarHeight();
    active = true;
    try {
      controller.registerCallback(Runnable::run, this);
    } catch (RuntimeException error) {
      active = false;
      try { controller.unregisterCallback(this); } catch (RuntimeException ignored) {}
      throw error;
    }
  }

  boolean performClick() {
    if (!active || transitionPending
        || controllerState() == TouchInteractionController.STATE_DELEGATING
        || controllerState() == TouchInteractionController.STATE_DRAGGING) return false;
    try {
      controller.performClick();
      return true;
    } catch (RuntimeException error) {
      return false;
    }
  }

  void stop() {
    active = false;
    handler.removeCallbacks(failure);
    finishTransition();
    resetTouchInteraction(false);
    try { controller.unregisterCallback(this); } catch (RuntimeException ignored) {}
  }

  private void resetTouchInteraction(boolean preserveEdgeTaps) {
    LatencyExperiments.resetTouchControllerContact();
    endVirtualOverlayExploration();
    lastPointerX = Integer.MIN_VALUE;
    lastPointerY = Integer.MIN_VALUE;
    firstPointerOnly = false;
    touchPointerCount = 0;
    singlePointerContact = false;
    explorationRetries = 0;
    if (contactDown != null) {
      contactDown.recycle();
      contactDown = null;
    }
    if (transitionDown != null) {
      transitionDown.recycle();
      transitionDown = null;
    }
    completedInteraction = false;
    notificationShadeGesture = false;
    gestureStarted = false;
    handler.removeCallbacks(explore);
    movingTouchExplorationAt = 0;
    cancelStationaryTouchExploration();
    resetTwoFingerTracking();
    if (preserveEdgeTaps && edgeInput != null) {
      edgeInput.clearStroke();
    } else {
      resetEdge();
    }
    detector.clear();
    rotationTracker.clear();
    clearQueue();
  }

  void configurationChanged(Configuration configuration) {
    if (active) {
      updateStatusBarHeight();
      if (edgeInput != null) {
        edgeInput.refreshArea();
      }
      detector.onConfigurationChanged(service);
    }
  }

  void updateEdgeGestures(boolean enabled) {
    if (!enabled) {
      resetEdge();
      edgeInput = null;
      return;
    }
    if (edgeInput == null) {
      edgeInput = new EdgeGestureInput(service);
    }
    edgeInput.reload();
  }

  private void resetEdge() {
    if (edgeInput != null) {
      edgeInput.reset();
    }
  }

  private void claimEdge() {
    completedInteraction = true;
    gestureStarted = false;
    handler.removeCallbacks(explore);
    cancelStationaryTouchExploration();
    detector.clear();
  }

  @Override public void onMotionEvent(MotionEvent event) {
    if (!active) return;
    int action = event.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      contactId++;
      singlePointerContact = true;
      explorationRetries = 0;
      if (contactDown != null) {
        contactDown.recycle();
      }
      contactDown = MotionEvent.obtainNoHistory(event);
    }
    if (event.getPointerCount() > 1
        || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      singlePointerContact = false;
    }
    touchPointerCount = switch (action) {
      case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 0;
      case MotionEvent.ACTION_POINTER_UP -> event.getPointerCount() - 1;
      default -> event.getPointerCount();
    };
    handleMotionEvent(event);
  }

  private void handleMotionEvent(MotionEvent event) {
    handleMotionEvent(event, false);
  }

  private void handleMotionEvent(MotionEvent event, boolean preserveExplorationGesture) {
    service.onVolumeTouchMotion(event);
    int action = event.getActionMasked();
    if (event.getPointerCount() == 1
        && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE)) {
      lastPointerX = Math.round(event.getRawX());
      lastPointerY = Math.round(event.getRawY());
      if (!virtualOverlayExploration || action != MotionEvent.ACTION_MOVE) {
        TouchInteractionMonitor.recordObservedMotionEvent(event);
      }
    }
    if (virtualOverlayExploration) {
      if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1) {
        service.onVirtualOverlayExplorationMove(lastPointerX, lastPointerY);
        return;
      }
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        endVirtualOverlayExploration();
        LatencyExperiments.onTouchControllerContact(false);
        firstPointerOnly = false;
        completedInteraction = true;
        gestureStarted = false;
        resetTwoFingerTracking();
        detector.clear();
        return;
      }
      if (action == MotionEvent.ACTION_POINTER_DOWN) {
        endVirtualOverlayExploration();
      }
    }
    if (notificationShadeGesture && action != MotionEvent.ACTION_DOWN) {
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        notificationShadeGesture = false;
        LatencyExperiments.resetTouchControllerContact();
      }
      return;
    }
    notificationShadeGesture = false;
    if (waitForTouchDown && action != MotionEvent.ACTION_DOWN) return;
    if (action == MotionEvent.ACTION_DOWN) {
      waitForTouchDown = false;
      LatencyExperiments.onTouchControllerContact(true);
    }
    if (transitionPending) {
      if (queued.size() >= MAX_PENDING_MOTION_EVENTS) {
        recoverTransition("motion queue full");
        return;
      }
      queued.add(MotionEvent.obtain(event));
      return;
    }
    try {
      if (action == MotionEvent.ACTION_DOWN
          && service.isInDirectTouchRegion(event.getX(), event.getY())) {
        handler.removeCallbacks(explore);
        cancelStationaryTouchExploration();
        resetEdge();
        detector.clear();
        rotationTracker.clear();
        gestureStarted = false;
        completedInteraction = false;
        delegate();
        return;
      }
      if (action == MotionEvent.ACTION_UP && canDetectGesture()) {
        LatencyExperiments.onTouchControllerContact(false);
        service.onGestureFingerReleased();
      }
      if (stationaryExplorationPending) {
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
            || (action == MotionEvent.ACTION_MOVE && movedBeyondTouchSlop(event))) {
          cancelStationaryTouchExploration();
          if (action == MotionEvent.ACTION_UP) {
            handler.postDelayed(explore, GestureConfiguration.DOUBLE_TAP_TIMEOUT_MS);
          } else if (action == MotionEvent.ACTION_MOVE) {
            handler.postAtTime(explore, movingTouchExplorationAt);
          }
        } else if (action == MotionEvent.ACTION_MOVE && lowLatencyTouchActive) {
          if (!earlyMotionDeferred && hasEarlySwipeMotion(event)) {
            earlyMotionDeferred = true;
            long deferredAt = Math.min(
                movingTouchExplorationAt, SystemClock.uptimeMillis() + EARLY_MOTION_GRACE_MS);
            handler.removeCallbacks(exploreStationaryTouch);
            handler.postAtTime(exploreStationaryTouch, deferredAt);
          }
          if (event.getPointerCount() == 1) {
            lastStationaryMoveX = event.getX();
            lastStationaryMoveY = event.getY();
            lastStationaryMoveTimeMs = event.getEventTime();
          }
        }
      }
      if (edgeInput != null && (firstPointerOnly || edgeInput.isTrackingTap())
          && canDetectGesture()
          && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_POINTER_UP
              || action == MotionEvent.ACTION_UP)
          && edgeInput.moveOrUp(event, claimEdge)) {
        if (action == MotionEvent.ACTION_UP) {
          firstPointerOnly = false;
        }
        return;
      }
      if (action == MotionEvent.ACTION_MOVE && firstPointerOnly && event.getPointerCount() == 1
          && rotationEnabled && LatencyExperiments.Feature.FAST_SINGLE_FINGER_SWIPE.enabled()
          && canDetectGesture()) {
        detector.onSinglePointerMove(Performance.EVENT_ID_UNTRACKED, event);
        return;
      }
      if (action == MotionEvent.ACTION_DOWN) {
        kbTwoFingerActive = false;
        kbTwoFingerMoved = false;
        firstPointerOnly = true;
        cancelStationaryTouchExploration();
        if (completedInteraction
            && state == TouchInteractionController.STATE_TOUCH_INTERACTING
            && LatencyExperiments.Feature.EARLY_TOUCH_SPEECH.enabled()
            && FocusFeedbackMapper.isTouchStopsSpeechEnabled()) {
          service.onContinuedGestureTouchDown(event.getEventTime());
        }
        resetTwoFingerTracking();
        if (completedInteraction || state == TouchInteractionController.STATE_CLEAR) {
          detector.clear();
          gestureStarted = completedInteraction = false;
        }
        boolean potentialFollowUpTap = isPotentialFollowUpTap(event);
        recordPointerDown(event.getPointerId(0), event.getX(), event.getY());
        lastStationaryMoveX = event.getX();
        lastStationaryMoveY = event.getY();
        lastStationaryMoveTimeMs = event.getEventTime();
        if (edgeInput != null && canDetectGesture()) {
          edgeInput.down(event);
        }
        if (!gestureStarted) {
          scheduleExploration(potentialFollowUpTap);
        }
      } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
        if (edgeInput != null && (!canDetectGesture() || !edgeInput.onPointerDown(event))) {
          edgeInput.clearStroke();
        }
        firstPointerOnly = false;
        int index = event.getActionIndex();
        handler.removeCallbacks(explore);
        cancelStationaryTouchExploration();
        recordPointerDown(event.getPointerId(index), event.getX(index), event.getY(index));
        if (state == TouchInteractionController.STATE_TOUCH_EXPLORING
            && !preserveExplorationGesture) detector.clear();
        if (event.getPointerCount() == 2) {
          beginTwoFingerTracking(event);
          if (KeyboardIntegration.takesVietnameseTwoFingerGestures()) {
            kbTwoFingerActive = true;
            kbTwoFingerMoved = false;
            kbTwoFingerStartX = (event.getX(0) + event.getX(1)) / 2f;
            kbTwoFingerStartY = (event.getY(0) + event.getY(1)) / 2f;
            kbTwoFingerLastX = kbTwoFingerStartX;
            kbTwoFingerLastY = kbTwoFingerStartY;
          }
        } else {
          resetTwoFingerTracking();
          kbTwoFingerActive = false;
          kbTwoFingerMoved = false;
        }
      }
      if (rotationEnabled
          && state != TouchInteractionController.STATE_DELEGATING
          && state != TouchInteractionController.STATE_DRAGGING
          && (rotationTracker.isRotating()
              || state != TouchInteractionController.STATE_TOUCH_EXPLORING)) {
        boolean wasRotating = rotationTracker.isRotating();
        if (rotationTracker.onMotionEvent(event)) {
          handler.removeCallbacks(explore);
          resetTwoFingerTracking();
          if (!wasRotating) {
            detector.clear();
            gestureStarted = true;
          }
          if (event.getActionMasked() == MotionEvent.ACTION_UP
              || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            completedInteraction = true;
            gestureStarted = false;
          }
          return;
        }
        if (rotationTracker.isScroll()
            && !KeyboardIntegration.takesVietnameseTwoFingerGestures()
            && state == TouchInteractionController.STATE_TOUCH_INTERACTING
            && event.getPointerCount() == 2) {
          if (action != MotionEvent.ACTION_MOVE || !trackTwoFingerScroll(event)) {
            requestDrag(event.getPointerId(0));
          }
          return;
        }
      }
      if (pinchConsumed && action == MotionEvent.ACTION_MOVE) {
        return;
      }
      if (event.getPointerCount() == 2
          && event.getActionMasked() == MotionEvent.ACTION_MOVE
          && !KeyboardIntegration.takesVietnameseTwoFingerGestures()
          && !(rotationEnabled && rotationTracker.isPossibleRotation())
          && distorted(event)) {
        delegate();
        return;
      }
      if (event.getPointerCount() == 3 && bottomEdge(event)
          && (edgeInput == null || !edgeInput.isTrackingBottomMultiFingerTap())) {
        delegate();
        return;
      }
      if (kbTwoFingerActive && action == MotionEvent.ACTION_MOVE && event.getPointerCount() >= 2) {
        float avgX = (event.getX(0) + event.getX(1)) / 2f;
        float avgY = (event.getY(0) + event.getY(1)) / 2f;
        kbTwoFingerLastX = avgX;
        kbTwoFingerLastY = avgY;
        float minSwipePx = 24f * service.getResources().getDisplayMetrics().density;
        if (Math.hypot(avgX - kbTwoFingerStartX, avgY - kbTwoFingerStartY) >= minSwipePx) {
          kbTwoFingerMoved = true;
        }
      }
      if (event.getActionMasked() == MotionEvent.ACTION_MOVE && trackTwoFingerScroll(event)) return;
      if (canDetectGesture()) {
        if ((extendedThreeFingerEnabled || extendedFourFingerEnabled) && event.getPointerCount() == 1) {
          detector.onSingleFingerMotionEvent(Performance.EVENT_ID_UNTRACKED, event);
        } else {
          detector.onMotionEvent(Performance.EVENT_ID_UNTRACKED, event);
        }
      }
      if (event.getActionMasked() == MotionEvent.ACTION_POINTER_UP
          || action == MotionEvent.ACTION_UP) {
        if (kbTwoFingerActive && kbTwoFingerMoved) {
          float dx = kbTwoFingerLastX - kbTwoFingerStartX;
          float dy = kbTwoFingerLastY - kbTwoFingerStartY;
          int gestureId = Math.abs(dx) > Math.abs(dy)
              ? (dx >= 0f ? AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT
                          : AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT)
              : (dy >= 0f ? AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN
                          : AccessibilityService.GESTURE_2_FINGER_SWIPE_UP);
          kbTwoFingerActive = false;
          kbTwoFingerMoved = false;
          detector.clear();
          KeyboardIntegration.handleVietnameseTwoFingerGesture(gestureId);
        } else if (action == MotionEvent.ACTION_UP) {
          kbTwoFingerActive = false;
          kbTwoFingerMoved = false;
        }
      }
      if (event.getActionMasked() == MotionEvent.ACTION_POINTER_UP) {
        twoFingerTracking = false;
      }
      if (action == MotionEvent.ACTION_UP && firstPointerOnly && !gestureStarted
          && !completedInteraction && event.getPointerCount() == 1) {
        lastSingleTapUpTimeMs = event.getEventTime();
        lastSingleTapUpX = event.getX();
        lastSingleTapUpY = event.getY();
      }
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        firstPointerOnly = false;
        resetTwoFingerTracking();
      }
      if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
        lastSingleTapUpTimeMs = -1L;
        resetEdge();
        LatencyExperiments.resetTouchControllerContact();
        detector.clear();
        rotationTracker.clear();
        gestureStarted = false;
        handler.removeCallbacks(explore);
      }
    } catch (RuntimeException error) {
      fail("handling motion action " + action, error);
    }
  }

  private boolean canDetectGesture() {
    return state == TouchInteractionController.STATE_TOUCH_INTERACTING
        || state == TouchInteractionController.STATE_TOUCH_EXPLORING
        || state == TouchInteractionController.STATE_CLEAR;
  }

  private void scheduleExploration(boolean potentialFollowUpTap) {
    handler.removeCallbacks(explore);
    int selectedDelayMs = LatencyExperiments.stationaryTouchDelayMs();
    if (edgeInput != null && edgeInput.isTrackingTap()) {
      selectedDelayMs = Math.max(selectedDelayMs, (int) EdgeTapTracker.MAX_TAP_HOLD_MS);
    }
    if (potentialFollowUpTap && selectedDelayMs < LOW_LATENCY_STATIONARY_THRESHOLD_MS) {
      selectedDelayMs = LOW_LATENCY_STATIONARY_THRESHOLD_MS;
    }
    long now = SystemClock.uptimeMillis();
    movingTouchExplorationAt = now + Math.max(150, GestureConfiguration.DOUBLE_TAP_TIMEOUT_MS);
    stationaryExplorationPending = true;
    lowLatencyTouchActive = selectedDelayMs < LOW_LATENCY_STATIONARY_THRESHOLD_MS;
    earlyMotionDeferred = false;
    minimumTouchExplorationMoveTimeMs = selectedDelayMs;
    handler.postAtTime(exploreStationaryTouch, now + selectedDelayMs);
  }

  private void cancelStationaryTouchExploration() {
    if (stationaryExplorationPending) {
      stationaryExplorationPending = false;
      lowLatencyTouchActive = false;
      earlyMotionDeferred = false;
      minimumTouchExplorationMoveTimeMs = 0;
      handler.removeCallbacks(exploreStationaryTouch);
    }
  }

  private boolean isPotentialFollowUpTap(MotionEvent event) {
    if (lastSingleTapUpTimeMs < 0L || event.getPointerCount() != 1) {
      return false;
    }
    long elapsed = event.getEventTime() - lastSingleTapUpTimeMs;
    if (elapsed < 0L || elapsed > GestureConfiguration.DOUBLE_TAP_TIMEOUT_MS) {
      return false;
    }
    return Math.hypot(event.getX() - lastSingleTapUpX, event.getY() - lastSingleTapUpY)
        <= doubleTapSlop;
  }

  private boolean hasEarlySwipeMotion(MotionEvent event) {
    if (event.getPointerCount() != 1) {
      return true;
    }
    int pointerId = event.getPointerId(0);
    if (!isValidPointerId(pointerId)) {
      return true;
    }
    float startX = downX[pointerId];
    float startY = downY[pointerId];
    float earlySlop = dragSlop * EARLY_MOTION_SLOP_RATIO;
    float minVelocityDisp = dragSlop * EARLY_VELOCITY_MIN_DISPLACEMENT_RATIO;
    float prevX = lastStationaryMoveX;
    float prevY = lastStationaryMoveY;
    long prevTime = lastStationaryMoveTimeMs;
    for (int i = 0; i < event.getHistorySize(); i++) {
      float x = event.getHistoricalX(i);
      float y = event.getHistoricalY(i);
      long t = event.getHistoricalEventTime(i);
      double disp = Math.hypot(x - startX, y - startY);
      if (disp > earlySlop) {
        return true;
      }
      long dt = t - prevTime;
      if (dt > 0L && disp > minVelocityDisp
          && Math.hypot(x - prevX, y - prevY) / dt >= earlyMotionVelocityPxPerMs) {
        return true;
      }
      prevX = x;
      prevY = y;
      prevTime = t;
    }
    float x = event.getX();
    float y = event.getY();
    long t = event.getEventTime();
    double disp = Math.hypot(x - startX, y - startY);
    if (disp > earlySlop) {
      return true;
    }
    long dt = t - prevTime;
    return dt > 0L && disp > minVelocityDisp
        && Math.hypot(x - prevX, y - prevY) / dt >= earlyMotionVelocityPxPerMs;
  }

  private void recordPointerDown(int pointerId, float x, float y) {
    if (isValidPointerId(pointerId)) {
      downX[pointerId] = x;
      downY[pointerId] = y;
    }
  }

  private boolean isValidPointerId(int pointerId) {
    return pointerId >= 0 && pointerId < downX.length;
  }

  private boolean movedBeyondTouchSlop(MotionEvent event) {
    if (event.getPointerCount() != 1) {
      return true;
    }
    int pointerId = event.getPointerId(0);
    if (!isValidPointerId(pointerId)) {
      return true;
    }
    float startX = downX[pointerId];
    float startY = downY[pointerId];
    for (int i = 0; i < event.getHistorySize(); i++) {
      if (Math.hypot(event.getHistoricalX(i) - startX, event.getHistoricalY(i) - startY) > dragSlop) {
        return true;
      }
    }
    return Math.hypot(event.getX() - startX, event.getY() - startY) > dragSlop;
  }

  @Override public void onStateChanged(int next) {
    if (!active) return;
    if (next == TouchInteractionController.STATE_TOUCH_EXPLORING
        && state == next && !transitionPending) return;
    if (state == TouchInteractionController.STATE_CLEAR && next != state) {
      detector.clear();
      gestureStarted = completedInteraction = false;
    }
    state = next;
    finishTransition();
    if (next == TouchInteractionController.STATE_CLEAR) {
      resetTouchInteraction(true);
      return;
    }
    handler.removeCallbacks(explore);
    cancelStationaryTouchExploration();
    if (next == TouchInteractionController.STATE_TOUCH_EXPLORING) {
      resetEdge();
      detector.clear();
      replayQueuedExplorationPointers();
      return;
    }
    if (next == TouchInteractionController.STATE_DELEGATING
        || next == TouchInteractionController.STATE_DRAGGING) {
      resetEdge();
      LatencyExperiments.resetTouchControllerContact();
      resetTwoFingerTracking();
      detector.clear();
      rotationTracker.clear();
      clearQueue();
      return;
    }
    while (active && !transitionPending && !queued.isEmpty()) {
      MotionEvent event = queued.removeFirst();
      try { handleMotionEvent(event); } finally { event.recycle(); }
    }
  }

  private void replayQueuedExplorationPointers() {
    boolean multiplePointers = false;
    MotionEvent sequenceDown = transitionDown;
    transitionDown = null;
    try {
      while (active && !transitionPending && !queued.isEmpty()) {
        MotionEvent event = queued.removeFirst();
        int action = event.getActionMasked();
        try {
          if (action == MotionEvent.ACTION_DOWN) {
            multiplePointers = false;
            if (sequenceDown != null) sequenceDown.recycle();
            sequenceDown = MotionEvent.obtainNoHistory(event);
          }
          if (action == MotionEvent.ACTION_POINTER_DOWN && !multiplePointers) {
            detector.clear();
            gestureStarted = false;
            completedInteraction = false;
            if (sequenceDown != null) {
              recordPointerDown(
                  sequenceDown.getPointerId(0), sequenceDown.getX(), sequenceDown.getY());
              detector.onMotionEvent(Performance.EVENT_ID_UNTRACKED, sequenceDown);
            }
            multiplePointers = true;
          }
          if (multiplePointers) {
            handleMotionEvent(event, true);
          }
          if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            multiplePointers = false;
            if (sequenceDown != null) sequenceDown.recycle();
            sequenceDown = null;
          }
        } finally {
          event.recycle();
        }
      }
    } finally {
      if (sequenceDown != null) sequenceDown.recycle();
    }
  }

  @Override public void onGestureStarted(int gestureId) {
    gestureStarted = true;
    handler.removeCallbacks(explore);
    cancelStationaryTouchExploration();
  }

  @Override public void onGestureCancelled(int gestureId) {}

  @Override public void onGestureCompleted(AccessibilityGestureEvent event) {
    try {
      completeGesture(event);
    } catch (RuntimeException error) {
      fail("completing gesture " + event.getGestureId(), error);
    }
  }

  private void completeGesture(AccessibilityGestureEvent event) {
    if (!active || completedInteraction || state == TouchInteractionController.STATE_DELEGATING || state == TouchInteractionController.STATE_DRAGGING) return;
    int id = event.getGestureId();
    handler.removeCallbacks(explore);
    cancelStationaryTouchExploration();
    if (id == GestureManifold.GESTURE_TOUCH_EXPLORE || id == GestureManifold.GESTURE_TAP_UP_TOUCH_EXPLORE) {
      requestExploration();
      return;
    }
    completedInteraction = true;
    lastSingleTapUpTimeMs = -1L;
    if (id == AccessibilityService.GESTURE_DOUBLE_TAP) {
      AccessibilityServiceInfo info = service.getServiceInfo();
      if (fastDoubleTapEnabled
          || (info != null && (info.flags & AccessibilityServiceInfo.FLAG_SERVICE_HANDLES_DOUBLE_TAP) != 0)) {
        dispatch(event);
      } else {
        controller.performClick();
      }
    } else if (id == AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD) {
      controller.performLongClickAndStartDrag();
    } else if (id == GestureManifold.GESTURE_FAKED_SPLIT_TYPING) {
      service.performCatalogAction(service.getString(R.string.shortcut_value_split_typing));
    } else {
      dispatch(event);
    }
    gestureStarted = false;
  }

  private void dispatch(AccessibilityGestureEvent event) {
    if (active && !com.google.android.accessibility.talkback.pause.PauseController.isPaused()) {
      try {
        service.onGesture(event);
      } catch (RuntimeException error) {
        if (LogUtils.isEnabled()) {
          LogUtils.e(TAG, error, "Gesture action failed: %d", event.getGestureId());
        } else {
          Log.e(TAG, "Gesture action failed: " + event.getGestureId(), error);
        }
        handler.post(() -> Toast.makeText(service, R.string.gesture_action_failed, Toast.LENGTH_SHORT).show());
      }
    }
  }

  private void onPinch(boolean inward) {
    int gestureId =
        inward ? GestureShortcutMapping.PINCH_IN : GestureShortcutMapping.PINCH_OUT;
    if (!isGestureAssigned(gestureId)) {
      return;
    }
    pinchConsumed = true;
    service.onGesture(new AccessibilityGestureEvent(
        gestureId, Display.DEFAULT_DISPLAY, java.util.Collections.emptyList()));
  }

  private boolean isGestureAssigned(int gestureId) {
    if (KeyboardIntegration.takesVietnameseTwoFingerGestures()
        && (gestureId == AccessibilityService.GESTURE_2_FINGER_SINGLE_TAP
            || gestureId == AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP
            || gestureId == AccessibilityService.GESTURE_2_FINGER_SWIPE_UP
            || gestureId == AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN
            || gestureId == AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT
            || gestureId == AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT)) {
      return true;
    }
    GestureShortcutMapping mapping = service.getGestureShortcutMapping();
    if (mapping == null) {
      return false;
    }
    return !TextUtils.equals(mapping.getActionKeyFromGestureId(gestureId),
        service.getString(R.string.shortcut_value_unassigned));
  }

  private boolean canTrackTwoFingers() {
    int currentState = controllerState();
    return currentState == TouchInteractionController.STATE_TOUCH_INTERACTING
        || currentState == TouchInteractionController.STATE_TOUCH_EXPLORING;
  }

  private void beginTwoFingerTracking(MotionEvent event) {
    resetTwoFingerTracking();
    if (!canTrackTwoFingers()) return;
    twoFingerTracking = true;
    dragPointerId = event.getPointerId(0);
    otherPointerId = event.getPointerId(1);
    dragStartX = event.getX(0);
    dragStartY = event.getY(0);
    otherStartX = event.getX(1);
    otherStartY = event.getY(1);
  }

  private boolean trackTwoFingerScroll(MotionEvent event) {
    if (!twoFingerTracking || event.getPointerCount() != 2
        || KeyboardIntegration.takesVietnameseTwoFingerGestures()
        || controllerState() != TouchInteractionController.STATE_TOUCH_INTERACTING) return false;
    int first = event.findPointerIndex(dragPointerId);
    int second = event.findPointerIndex(otherPointerId);
    if (first < 0 || second < 0) return false;
    float dx1 = event.getX(first) - dragStartX;
    float dy1 = event.getY(first) - dragStartY;
    float dx2 = event.getX(second) - otherStartX;
    float dy2 = event.getY(second) - otherStartY;
    float distance1 = (float) Math.hypot(dx1, dy1);
    float distance2 = (float) Math.hypot(dx2, dy2);
    if (distance1 < dragSlop || distance2 < dragSlop) return false;
    if ((dx1 * dx2 + dy1 * dy2) / (distance1 * distance2) < .7f) return false;
    if (startsNotificationShade(dragStartY, otherStartY, dx1, dy1, dx2, dy2, statusBarHeight)
        && service.openSystemNotificationShade()) {
      notificationShadeGesture = true;
      claimEdge();
      resetTwoFingerTracking();
      return true;
    }
    requestDrag(dragPointerId);
    return true;
  }

  private void updateStatusBarHeight() {
    statusBarHeight = service.getResources().getDisplayMetrics().density * MIN_STATUS_BAR_HEIGHT_DP;
    WindowManager windowManager = service.getSystemService(WindowManager.class);
    if (windowManager == null) {
      return;
    }
    try {
      int top = windowManager.getCurrentWindowMetrics().getWindowInsets()
          .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout())
          .top;
      statusBarHeight = Math.max(statusBarHeight, top);
    } catch (RuntimeException ignored) {
    }
  }

  static boolean startsNotificationShade(
      float firstY, float secondY, float dx1, float dy1, float dx2, float dy2, float topBandPx) {
    return firstY <= topBandPx
        && secondY <= topBandPx
        && dy1 > Math.abs(dx1) * 1.5f
        && dy2 > Math.abs(dx2) * 1.5f;
  }

  private void requestDrag(int pointerId) {
    if (!active || transitionPending
        || controllerState() != TouchInteractionController.STATE_TOUCH_INTERACTING) return;
    beginTransition(TouchInteractionController.STATE_DRAGGING);
    resetTwoFingerTracking();
    detector.clear();
    service.onDragStarted();
    try { controller.requestDragging(pointerId); }
    catch (RuntimeException error) { fail("requesting dragging", error); }
  }

  private void resetTwoFingerTracking() {
    twoFingerTracking = false;
    pinchConsumed = false;
    dragPointerId = -1;
    otherPointerId = -1;
  }

  private int controllerState() { return controller.getState(); }

  private void requestExploration() {
    if (!active || transitionPending
        || controllerState() != TouchInteractionController.STATE_TOUCH_INTERACTING) return;
    handler.removeCallbacks(explore);
    if (firstPointerOnly
        && lastPointerX != Integer.MIN_VALUE
        && lastPointerY != Integer.MIN_VALUE
        && service.tryStartVirtualOverlayExploration(lastPointerX, lastPointerY)) {
      cancelStationaryTouchExploration();
      resetEdge();
      detector.clear();
      if (firstPointerOnly) {
        virtualOverlayExploration = true;
      } else {
        service.onVirtualOverlayExplorationEnd();
      }
      return;
    }
    beginTransition(TouchInteractionController.STATE_TOUCH_EXPLORING);
    try {
      controller.requestTouchExploration();
    } catch (IllegalStateException error) {
      LogUtils.w(TAG, "Touch exploration request rejected: %s", error);
      recoverTransition("touch exploration request rejected");
    } catch (RuntimeException error) {
      fail("requesting touch exploration", error);
    }
  }

  private void endVirtualOverlayExploration() {
    if (virtualOverlayExploration) {
      virtualOverlayExploration = false;
      service.onVirtualOverlayExplorationEnd();
    }
  }

  private void delegate() {
    if (!active || transitionPending || controllerState() != TouchInteractionController.STATE_TOUCH_INTERACTING) return;
    beginTransition(TouchInteractionController.STATE_DELEGATING);
    resetTwoFingerTracking();
    try { controller.requestDelegating(); }
    catch (RuntimeException error) { fail("requesting delegation", error); }
  }

  private void beginTransition(int targetState) {
    transitionPending = true;
    transitionTargetState = targetState;
    transitionContactId = contactId;
    if (transitionDown != null) transitionDown.recycle();
    transitionDown =
        targetState == TouchInteractionController.STATE_TOUCH_EXPLORING && contactDown != null
            ? MotionEvent.obtainNoHistory(contactDown)
            : null;
    handler.postDelayed(transitionTimeout, ViewConfiguration.getDoubleTapTimeout());
  }

  private void finishTransition() {
    transitionPending = false;
    transitionTargetState = -1;
    handler.removeCallbacks(transitionTimeout);
  }

  private void recoverTransition(String reason) {
    if (!active || !transitionPending) return;
    int reportedState = controllerState();
    int targetState = transitionTargetState;
    long requestedContactId = transitionContactId;
    if (reportedState == targetState) {
      finishTransition();
      onStateChanged(reportedState);
      return;
    }
    LogUtils.w(TAG,
        "Recover touch after %s, state=%d, controllerState=%d, target=%d, pointers=%d, retry=%d, queued=%d",
        reason, state, reportedState, targetState, touchPointerCount, explorationRetries, queued.size());
    finishTransition();
    if (reportedState != TouchInteractionController.STATE_TOUCH_INTERACTING) {
      onStateChanged(reportedState);
      return;
    }
    state = reportedState;
    if (targetState == TouchInteractionController.STATE_TOUCH_EXPLORING
        && touchPointerCount == 1 && singlePointerContact && firstPointerOnly
        && contactId == requestedContactId
        && explorationRetries == 0) {
      explorationRetries++;
      clearQueue();
      resetEdge();
      detector.clear();
      gestureStarted = false;
      beginTransition(TouchInteractionController.STATE_TOUCH_EXPLORING);
      try {
        controller.requestTouchExploration();
      } catch (RuntimeException error) {
        LogUtils.w(TAG, "Touch exploration retry failed: %s", error);
        recoverTransition("touch exploration retry rejected");
      }
      return;
    }
    waitForTouchDown = true;
    resetTouchInteraction(false);
  }

  private boolean distorted(MotionEvent event) {
    int a = event.getPointerId(0), b = event.getPointerId(1);
    if (!isValidPointerId(a) || !isValidPointerId(b)) {
      return false;
    }
    float dx = downX[b] - downX[a], dy = downY[b] - downY[a];
    float currentX = event.getX(1) - event.getX(0), currentY = event.getY(1) - event.getY(0);
    float initial = (float) Math.hypot(dx, dy), current = (float) Math.hypot(currentX, currentY);
    float margin = service.getResources().getDisplayMetrics().density * 30f;
    return Math.abs(current - initial) > Math.max(margin, initial * .5f) ||
        (initial > margin && current > margin && (dx * currentX + dy * currentY) / (initial * current) < .75f);
  }

  private boolean bottomEdge(MotionEvent event) {
    float edge = service.getResources().getDisplayMetrics().heightPixels -
        service.getResources().getDisplayMetrics().ydpi / 2.54f;
    for (int index = 0; index < event.getPointerCount(); index++) {
      int id = event.getPointerId(index);
      if (id < 0 || id >= downY.length || downY[id] < edge) return false;
    }
    return true;
  }

  private void clearQueue() { while (!queued.isEmpty()) queued.removeFirst().recycle(); }

  private void fail(String operation, @Nullable RuntimeException error) {
    if (!active) return;
    LogUtils.w(TAG, "Touch controller failed while %s, state=%d, error=%s", operation, state, error);
    stop();
    handler.post(failure);
  }
}
