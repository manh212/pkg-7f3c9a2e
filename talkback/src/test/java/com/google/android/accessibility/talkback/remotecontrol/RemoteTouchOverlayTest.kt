package com.google.android.accessibility.talkback.remotecontrol

import android.accessibilityservice.AccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class RemoteTouchOverlayTest {
  @Test
  fun computeCentroid_averagesPointerCoordinates() {
    val (cx, cy) = RemoteTouchOverlay.computeCentroid(floatArrayOf(100f, 300f), floatArrayOf(200f, 400f))
    assertEquals(200f, cx, 0.01f)
    assertEquals(300f, cy, 0.01f)
  }

  @Test
  fun classifyMultiFingerSwipe_handlesAllTwoFingerDirections() {
    assertEquals(
      AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT,
      RemoteTouchOverlay.classifyMultiFingerSwipe(2, -180f, 12f),
    )
    assertEquals(
      AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT,
      RemoteTouchOverlay.classifyMultiFingerSwipe(2, 180f, -10f),
    )
    assertEquals(
      AccessibilityService.GESTURE_2_FINGER_SWIPE_UP,
      RemoteTouchOverlay.classifyMultiFingerSwipe(2, 10f, -200f),
    )
    assertEquals(
      AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN,
      RemoteTouchOverlay.classifyMultiFingerSwipe(2, -15f, 200f),
    )
  }

  @Test
  fun classifyMultiFingerTap_handlesTapsAndHoldWithoutApiZeroing() {
    assertEquals(
      AccessibilityService.GESTURE_2_FINGER_SINGLE_TAP,
      RemoteTouchOverlay.classifyMultiFingerTap(2, 1, false),
    )
    assertEquals(
      AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP,
      RemoteTouchOverlay.classifyMultiFingerTap(3, 2, false),
    )
    assertEquals(
      AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP_AND_HOLD,
      RemoteTouchOverlay.classifyMultiFingerTap(4, 2, true),
    )
  }

  @Test
  fun classifySingleSwipe_recognizesStraightAndAngleGestures() {
    assertEquals(
      AccessibilityService.GESTURE_SWIPE_RIGHT,
      RemoteTouchOverlay.classifySingleSwipe(2, 150f, 10f, 0f, 0f, 40f),
    )
    assertEquals(
      AccessibilityService.GESTURE_SWIPE_DOWN_AND_RIGHT,
      RemoteTouchOverlay.classifySingleSwipe(4, 90f, 160f, 100f, 5f, 40f),
    )
    assertEquals(
      AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT,
      RemoteTouchOverlay.classifySingleSwipe(4, -90f, 160f, -100f, 5f, 40f),
    )
  }
}
