package com.google.android.accessibility.talkback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.TouchInteractionController;
import android.content.SharedPreferences;
import android.view.Display;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = TouchInteractionMonitorPredictiveSwipeTest.TouchShadow.class)
public class TouchInteractionMonitorPredictiveSwipeTest {

  public static class TestAccessibilityService extends AccessibilityService {
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}
  }

  @Implements(TouchInteractionController.class)
  public static class TouchShadow {
    int delegatingRequests;

    @Implementation
    protected void requestDelegating() {
      delegatingRequests++;
    }
  }

  private SharedPreferences prefs;
  private TouchShadow controllerShadow;
  private TouchInteractionMonitor monitor;
  private List<Integer> predictedDirections;
  private List<Integer> detectedGestures;

  @Before
  public void setUp() {
    prefs = SharedPreferencesUtils.getSharedPreferences(RuntimeEnvironment.getApplication());
    prefs.edit().clear().commit();
    LatencyExperiments.load(prefs);

    TestAccessibilityService service = Robolectric.setupService(TestAccessibilityService.class);
    TouchInteractionController controller =
        service.getTouchInteractionController(Display.DEFAULT_DISPLAY);
    controllerShadow = Shadow.extract(controller);
    monitor = new TouchInteractionMonitor(service);
    predictedDirections = new ArrayList<>();
    detectedGestures = new ArrayList<>();
    monitor.setPredictiveSwipeListener(
        new TouchInteractionMonitor.PredictiveSwipeListener() {
          @Override
          public void onSwipeDirectionPredicted(int searchDirection) {
            predictedDirections.add(searchDirection);
          }

          @Override
          public void onPredictiveSwipeDetected(int gestureId, long uptimeMs) {
            detectedGestures.add(gestureId);
          }
        });
  }

  @After
  public void tearDown() {
    prefs.edit().clear().commit();
    LatencyExperiments.load(prefs);
  }

  @Test
  public void defaultsAreDisabled_andDistanceSliderIsClamped12To48() {
    assertFalse(LatencyExperiments.Feature.MOTION_PREPREPARE.enabled());
    assertFalse(LatencyExperiments.Feature.PREDICTIVE_SWIPE.enabled());
    assertEquals(24, LatencyExperiments.defaultPredictiveSwipeDp());

    prefs.edit().putInt(LatencyExperiments.PREDICTIVE_SWIPE_DP_KEY, 8).commit();
    assertEquals(12, LatencyExperiments.predictiveSwipeDistanceDp(prefs));

    prefs.edit().putInt(LatencyExperiments.PREDICTIVE_SWIPE_DP_KEY, 80).commit();
    assertEquals(48, LatencyExperiments.predictiveSwipeDistanceDp(prefs));
  }

  @Test
  public void level1_predictsDirectionOnFastHorizontalMove_withoutFiringLevel2() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.MOTION_PREPREPARE, true);
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.PREDICTIVE_SWIPE, false);

    MotionEvent down = MotionEvent.obtain(100, 100, MotionEvent.ACTION_DOWN, 100f, 500f, 0);
    MotionEvent move = MotionEvent.obtain(100, 120, MotionEvent.ACTION_MOVE, 130f, 502f, 0);
    monitor.handleMotionForPredictiveSwipe(down, 2.0f, 100);
    monitor.handleMotionForPredictiveSwipe(move, 2.0f, 120);
    down.recycle();
    move.recycle();

    assertEquals(List.of(TraversalStrategy.SEARCH_FOCUS_FORWARD), predictedDirections);
    assertTrue(detectedGestures.isEmpty());
    assertEquals(0, controllerShadow.delegatingRequests);
  }

  @Test
  public void level2_firesSwipeEarlyPastThreshold_andIgnoresSlowDrag() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.MOTION_PREPREPARE, true);
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.PREDICTIVE_SWIPE, true);
    prefs.edit().putInt(LatencyExperiments.PREDICTIVE_SWIPE_DP_KEY, 16).commit();
    LatencyExperiments.loadPredictiveSwipeDistanceDp(prefs);

    // Slow drag over 400 ms should NOT trigger Level 2.
    MotionEvent slowDown = MotionEvent.obtain(100, 100, MotionEvent.ACTION_DOWN, 200f, 500f, 0);
    MotionEvent slowMove = MotionEvent.obtain(100, 500, MotionEvent.ACTION_MOVE, 140f, 500f, 0);
    monitor.handleMotionForPredictiveSwipe(slowDown, 2.0f, 100);
    monitor.handleMotionForPredictiveSwipe(slowMove, 2.0f, 500);
    slowDown.recycle();
    slowMove.recycle();
    assertTrue(detectedGestures.isEmpty());

    // Fast swipe left (> 16 dp * 2.0 = 32 px in 20 ms) should fire GESTURE_SWIPE_LEFT.
    MotionEvent fastDown = MotionEvent.obtain(600, 600, MotionEvent.ACTION_DOWN, 200f, 500f, 0);
    MotionEvent fastMove = MotionEvent.obtain(600, 620, MotionEvent.ACTION_MOVE, 160f, 501f, 0);
    monitor.handleMotionForPredictiveSwipe(fastDown, 2.0f, 600);
    monitor.handleMotionForPredictiveSwipe(fastMove, 2.0f, 620);
    fastDown.recycle();
    fastMove.recycle();

    assertEquals(List.of(AccessibilityService.GESTURE_SWIPE_LEFT), detectedGestures);
    assertEquals(1, controllerShadow.delegatingRequests);
  }
}
