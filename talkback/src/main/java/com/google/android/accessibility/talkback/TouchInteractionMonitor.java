package com.google.android.accessibility.talkback;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.TouchInteractionController;
import android.os.Build;
import android.os.SystemClock;
import android.view.Display;
import androidx.annotation.Nullable;
import android.view.MotionEvent;
import androidx.annotation.RequiresApi;
import com.google.android.accessibility.talkback.gesture.SyntheticTouches;
import com.google.android.accessibility.talkback.appstore.KeyboardIntegration;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;

/**
 * Tracks whether the framework is currently passing a touch to the app, such as the hold of a
 * double-tap and hold.
 *
 * <p>Ported from Meridian's {@code TouchInteractionMonitor} (commit c4929e605, "Leave focus alone
 * while an app records or has the touch"): only the touch-passed-to-app state is ported, not
 * Meridian's gesture machine — Meridian keeps its own touch-exploration path, and the only other
 * {@link TouchInteractionController} consumer here, the extended-gestures backend, runs only
 * while extended gestures are enabled. {@link
 * com.google.android.accessibility.talkback.actor.FocusManagerInternal} consults {@link
 * #isTouchPassedToApp()} before restoring focus, so a content change while the user holds a
 * control (a voice-message record button, for example) does not place focus elsewhere and speak
 * it into the recording.
 *
 * <p>A future full port of Meridian's {@code TouchInteractionMonitor} would merge into this class
 * rather than replace it: the static state and its getter are the ported contract.
 *
 * <p>One piece of Meridian's touch handling is ported here: a touch Meridian sent itself, such as
 * the swipe of pull to refresh, goes to the app as it is. {@link SyntheticTouches} marks the
 * touch Meridian is about to send, and this monitor hands the next touch down to the app and
 * leaves the rest of that touch alone, so touch exploration does not take it as a gesture.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
public class TouchInteractionMonitor implements TouchInteractionController.Callback {

  /** Listener notified as the finger moves during single-finger touch exploration. */
  public interface TouchMoveListener {
    void onTouchMove(int rawX, int rawY, long uptimeMs);
  }

  /** Listener for early horizontal swipe prediction (Level 1) and immediate firing (Level 2). */
  public interface PredictiveSwipeListener {
    void onSwipeDirectionPredicted(@TraversalStrategy.SearchDirection int searchDirection);

    void onPredictiveSwipeDetected(int gestureId, long uptimeMs);
  }

  private static final float LEVEL1_PREPREPARE_MIN_DP = 14f;
  private static final float LEVEL1_MIN_VELOCITY_DP_PER_SEC = 220f;
  private static final float LEVEL2_MIN_VELOCITY_DP_PER_SEC = 350f;
  private static final long LEVEL2_MAX_DURATION_MS = 180L;

  /** Whether the monitor is currently registered on TouchInteractionController. */
  private static volatile boolean active;

  /** Whether a touch is passed to the app, such as the hold of a double-tap and hold. */
  private static volatile boolean touchPassedToApp;
  private static volatile long lastAppScrollGesture = -1L;

  public static long lastAppScrollGesture() {
    return lastAppScrollGesture;
  }

  private static volatile int lastTouchX = Integer.MIN_VALUE;
  private static volatile int lastTouchY = Integer.MIN_VALUE;
  private static volatile long lastTouchUptimeMs = 0L;
  private static volatile boolean exploringTouch = false;
  @Nullable private static volatile TouchMoveListener touchMoveListener;

  /** Whether the touch in progress is one Meridian sent, which goes to the app as it is. */
  private volatile long syntheticToken;

  private final AccessibilityService service;
  private final TouchInteractionController controller;
  private boolean kbTwoFingerActive;
  private boolean kbTwoFingerMoved;
  private float kbTwoFingerStartX;
  private float kbTwoFingerStartY;
  private float kbTwoFingerLastX;
  private float kbTwoFingerLastY;
  private final java.util.function.Consumer<MotionEvent> touchObserver;
  private @Nullable PredictiveSwipeListener predictiveSwipeListener;
  private float swipeStartX;
  private float swipeStartY;
  private long swipeStartUptimeMs;
  private boolean swipePreprepared;
  private boolean predictiveSwipeFired;
  private boolean swipeCancelledByHoldOrMulti;

  public TouchInteractionMonitor(AccessibilityService service) {
    this(service, event -> {});
  }

  public TouchInteractionMonitor(
      AccessibilityService service, java.util.function.Consumer<MotionEvent> touchObserver) {
    this.service = service;
    this.touchObserver = touchObserver;
    controller = service.getTouchInteractionController(Display.DEFAULT_DISPLAY);
    if (controller == null) {
      throw new IllegalStateException("No touch controller");
    }
  }

  /** Starts listening for touch-interaction state changes. */
  public void start() {
    controller.registerCallback(Runnable::run, this);
    active = true;
  }

  /** Stops listening and clears the passed-to-app state. */
  public void stop() {
    active = false;
    lastAppScrollGesture = -1L;
    try {
      controller.unregisterCallback(this);
    } catch (RuntimeException ignored) {
      // The controller may already be gone when the service goes away.
    }
    syntheticToken = 0L;
    touchPassedToApp = false;
    exploringTouch = false;
    lastTouchX = Integer.MIN_VALUE;
    lastTouchY = Integer.MIN_VALUE;
    lastTouchUptimeMs = 0L;
  }

  /** Returns whether this monitor is currently registered on TouchInteractionController. */
  public static boolean isActive() {
    return active;
  }

  public static int getLastTouchX() {
    return lastTouchX;
  }

  public static int getLastTouchY() {
    return lastTouchY;
  }

  public static long getLastTouchUptimeMs() {
    return lastTouchUptimeMs;
  }

  public static void setTouchMoveListener(@Nullable TouchMoveListener listener) {
    touchMoveListener = listener;
  }

  public void setPredictiveSwipeListener(@Nullable PredictiveSwipeListener listener) {
    predictiveSwipeListener = listener;
  }

  /**
   * Records pointer coordinates passively observed via {@link
   * AccessibilityService#onMotionEvent(MotionEvent)} (API 34+), which fires during normal touch
   * exploration even when {@code FLAG_SEND_MOTION_EVENTS} is off.
   */
  public static void recordObservedMotionEvent(MotionEvent event) {
    if (event == null || touchPassedToApp || event.getPointerCount() != 1) {
      return;
    }
    int action = event.getActionMasked();
    boolean isPositionEvent =
        action == MotionEvent.ACTION_DOWN
            || action == MotionEvent.ACTION_MOVE
            || action == MotionEvent.ACTION_HOVER_ENTER
            || action == MotionEvent.ACTION_HOVER_MOVE;
    if (!isPositionEvent) {
      return;
    }
    int x = Math.round(event.getRawX());
    int y = Math.round(event.getRawY());
    long now = SystemClock.uptimeMillis();
    lastTouchX = x;
    lastTouchY = y;
    lastTouchUptimeMs = now;
    TouchMoveListener listener = touchMoveListener;
    if ((action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE)
        && listener != null) {
      listener.onTouchMove(x, y, now);
    }
  }

  /**
   * Returns whether a touch is passed to the app now, such as the hold of a double-tap and hold.
   */
  public static boolean isTouchPassedToApp() {
    return touchPassedToApp;
  }

  @Override
  public void onStateChanged(int state) {
    touchPassedToApp = state == TouchInteractionController.STATE_DELEGATING;
    exploringTouch = state == TouchInteractionController.STATE_TOUCH_EXPLORING;
    if (touchPassedToApp || state == TouchInteractionController.STATE_DRAGGING) {
      lastAppScrollGesture = SystemClock.uptimeMillis();
    }
    if (touchPassedToApp && syntheticToken != 0L) {
      SyntheticTouches.delegated(syntheticToken);
    }
    if (state == TouchInteractionController.STATE_DRAGGING && service instanceof TalkBackService) {
      ((TalkBackService) service).onDragStarted();
    }
    if (state == TouchInteractionController.STATE_CLEAR) {
      syntheticToken = 0L;
    }
  }

  @Override
  public void onMotionEvent(MotionEvent event) {
    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
      syntheticToken = SyntheticTouches.takeExpectedToken();
      if (syntheticToken != 0L) {
        try {
          controller.requestDelegating();
        } catch (IllegalStateException ignored) {
          return;
        }
        return;
      }
    }
    if (syntheticToken != 0L) {
      if (event.getActionMasked() == MotionEvent.ACTION_UP
          || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
        syntheticToken = 0L;
      }
      return;
    }
    if (com.google.android.accessibility.talkback.monitor.ProximityFalseTouchGuard.shouldBlockTouchActive()) {
      return;
    }
    touchObserver.accept(event);
    int action = event.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      kbTwoFingerActive = false;
      kbTwoFingerMoved = false;
    } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
      if (event.getPointerCount() == 2
          && KeyboardIntegration.takesVietnameseTwoFingerGestures()) {
        kbTwoFingerActive = true;
        kbTwoFingerMoved = false;
        kbTwoFingerStartX = (event.getX(0) + event.getX(1)) / 2f;
        kbTwoFingerStartY = (event.getY(0) + event.getY(1)) / 2f;
        kbTwoFingerLastX = kbTwoFingerStartX;
        kbTwoFingerLastY = kbTwoFingerStartY;
      } else {
        kbTwoFingerActive = false;
        kbTwoFingerMoved = false;
      }
    } else if (kbTwoFingerActive && action == MotionEvent.ACTION_MOVE && event.getPointerCount() >= 2) {
      float avgX = (event.getX(0) + event.getX(1)) / 2f;
      float avgY = (event.getY(0) + event.getY(1)) / 2f;
      kbTwoFingerLastX = avgX;
      kbTwoFingerLastY = avgY;
      float minSwipePx = 24f * service.getResources().getDisplayMetrics().density;
      if (Math.hypot(avgX - kbTwoFingerStartX, avgY - kbTwoFingerStartY) >= minSwipePx) {
        kbTwoFingerMoved = true;
      }
    } else if ((action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP)
        && kbTwoFingerActive) {
      if (kbTwoFingerMoved) {
        float dx = kbTwoFingerLastX - kbTwoFingerStartX;
        float dy = kbTwoFingerLastY - kbTwoFingerStartY;
        int gestureId = Math.abs(dx) > Math.abs(dy)
            ? (dx >= 0f ? AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT
                        : AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT)
            : (dy >= 0f ? AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN
                        : AccessibilityService.GESTURE_2_FINGER_SWIPE_UP);
        KeyboardIntegration.handleVietnameseTwoFingerGesture(gestureId);
      }
      kbTwoFingerActive = false;
      kbTwoFingerMoved = false;
    } else if (action == MotionEvent.ACTION_CANCEL) {
      kbTwoFingerActive = false;
      kbTwoFingerMoved = false;
    }
    long now = SystemClock.uptimeMillis();
    if (event.getPointerCount() == 1
        && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE)) {
      int x = Math.round(event.getRawX());
      int y = Math.round(event.getRawY());
      lastTouchX = x;
      lastTouchY = y;
      lastTouchUptimeMs = now;
      TouchMoveListener listener = touchMoveListener;
      if (action == MotionEvent.ACTION_MOVE && exploringTouch && listener != null) {
        listener.onTouchMove(x, y, now);
      }
    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      exploringTouch = false;
    }
    handleMotionForPredictiveSwipe(
        event, service.getResources().getDisplayMetrics().density, now);
  }

  void handleMotionForPredictiveSwipe(MotionEvent event, float density, long now) {
    PredictiveSwipeListener listener = predictiveSwipeListener;
    if (listener == null) {
      return;
    }
    boolean level1 = LatencyExperiments.Feature.MOTION_PREPREPARE.enabled();
    boolean level2 = LatencyExperiments.Feature.PREDICTIVE_SWIPE.enabled();
    if (!level1 && !level2) {
      return;
    }
    int action = event.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      swipeStartX = event.getRawX();
      swipeStartY = event.getRawY();
      swipeStartUptimeMs = now;
      swipePreprepared = false;
      predictiveSwipeFired = false;
      swipeCancelledByHoldOrMulti = false;
      return;
    }
    if (action == MotionEvent.ACTION_POINTER_DOWN || event.getPointerCount() > 1) {
      swipeCancelledByHoldOrMulti = true;
      return;
    }
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      swipePreprepared = false;
      predictiveSwipeFired = false;
      swipeCancelledByHoldOrMulti = false;
      return;
    }
    if (action != MotionEvent.ACTION_MOVE
        || swipeCancelledByHoldOrMulti
        || kbTwoFingerActive
        || touchPassedToApp
        || density <= 0f) {
      return;
    }
    float dx = event.getRawX() - swipeStartX;
    float dy = event.getRawY() - swipeStartY;
    float absDx = Math.abs(dx);
    float absDy = Math.abs(dy);
    if (absDx <= absDy * 2.0f) {
      return;
    }
    long dtMs = Math.max(1L, now - swipeStartUptimeMs);
    float velocityDpPerSec = (absDx / density) / (dtMs / 1000f);

    if (level1
        && !swipePreprepared
        && !predictiveSwipeFired
        && absDx >= LEVEL1_PREPREPARE_MIN_DP * density
        && velocityDpPerSec >= LEVEL1_MIN_VELOCITY_DP_PER_SEC) {
      swipePreprepared = true;
      int direction =
          dx >= 0f
              ? TraversalStrategy.SEARCH_FOCUS_FORWARD
              : TraversalStrategy.SEARCH_FOCUS_BACKWARD;
      listener.onSwipeDirectionPredicted(direction);
    }

    if (level2
        && !predictiveSwipeFired
        && dtMs <= LEVEL2_MAX_DURATION_MS
        && absDx >= LatencyExperiments.predictiveSwipeDistanceDp() * density
        && velocityDpPerSec >= LEVEL2_MIN_VELOCITY_DP_PER_SEC) {
      predictiveSwipeFired = true;
      try {
        controller.requestDelegating();
      } catch (IllegalStateException ignored) {
        // Fallback to OS gesture deduplication in TalkBackService.
      }
      int gestureId =
          dx >= 0f
              ? AccessibilityService.GESTURE_SWIPE_RIGHT
              : AccessibilityService.GESTURE_SWIPE_LEFT;
      listener.onPredictiveSwipeDetected(gestureId, now);
    }
  }
}
