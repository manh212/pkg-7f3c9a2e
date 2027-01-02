package com.google.android.accessibility.talkback.gesture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.TouchInteractionController
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.talkback.TouchInteractionMonitor
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityService

@RunWith(RobolectricTestRunner::class)
@Config(
  sdk = [34],
  shadows = [
    SyntheticTouchesRecoveryTest.TouchShadow::class,
    SyntheticTouchesRecoveryTest.GestureServiceShadow::class,
  ],
)
class SyntheticTouchesRecoveryTest {

  class FakeAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}
  }

  @Implements(AccessibilityService::class)
  class GestureServiceShadow : ShadowAccessibilityService() {
    var dispatchCount = 0
    var onDispatch: ((Int, AccessibilityService.GestureResultCallback?) -> Unit)? = null

    @Implementation
    override fun dispatchGesture(
      gesture: GestureDescription,
      callback: AccessibilityService.GestureResultCallback?,
      handler: Handler?,
    ): Boolean {
      dispatchCount++
      onDispatch?.invoke(dispatchCount, callback)
      return true
    }
  }

  @Implements(TouchInteractionController::class)
  class TouchShadow {
    var callback: TouchInteractionController.Callback? = null

    @Implementation
    protected fun registerCallback(
      executor: Executor?,
      callback: TouchInteractionController.Callback,
    ) {
      this.callback = callback
    }

    @Implementation
    protected fun unregisterCallback(callback: TouchInteractionController.Callback): Boolean {
      this.callback = null
      return true
    }
  }

  private lateinit var service: FakeAccessibilityService
  private lateinit var serviceShadow: GestureServiceShadow
  private lateinit var monitor: TouchInteractionMonitor
  private lateinit var touch: TouchShadow

  @Before
  fun setUp() {
    service = Robolectric.setupService(FakeAccessibilityService::class.java)
    serviceShadow = Shadow.extract(service)
    touch = Shadow.extract(service.getTouchInteractionController(Display.DEFAULT_DISPLAY))
    monitor = TouchInteractionMonitor(service)
    monitor.start()
    SyntheticTouches.rebindRetryDelayMs = 0L
  }

  @After
  fun tearDown() {
    SyntheticTouches.rebindHandler = null
    SyntheticTouches.rebindRetryDelayMs = 80L
    monitor.stop()
  }

  private fun sampleGesture(): GestureDescription {
    val path = Path().apply { moveTo(100f, 100f) }
    return GestureDescription.Builder()
      .addStroke(GestureDescription.StrokeDescription(path, 0L, 45L))
      .build()
  }

  @Test
  fun deliveredGestureDoesNotRebind() {
    var rebindCalls = 0
    SyntheticTouches.rebindHandler = {
      rebindCalls++
      true
    }
    serviceShadow.onDispatch = { _, callback ->
      val token = SyntheticTouches.takeExpectedToken()
      SyntheticTouches.delegated(token)
      callback?.onCompleted(sampleGesture())
    }

    var outcome: SyntheticTouches.Outcome? = null
    assertTrue(SyntheticTouches.dispatchWithResult(service, sampleGesture(), 45L) { outcome = it })

    assertEquals(SyntheticTouches.Outcome.DELIVERED, outcome)
    assertEquals(1, serviceShadow.dispatchCount)
    assertEquals(0, rebindCalls)
  }

  @Test
  fun notDelegatedRebindsAndRetriesOnceToDeliver() {
    var rebindCalls = 0
    SyntheticTouches.rebindHandler = {
      rebindCalls++
      true
    }
    serviceShadow.onDispatch = { attempt, callback ->
      if (attempt == 2) {
        val token = SyntheticTouches.takeExpectedToken()
        SyntheticTouches.delegated(token)
      }
      callback?.onCompleted(sampleGesture())
    }

    var outcome: SyntheticTouches.Outcome? = null
    assertTrue(SyntheticTouches.dispatchWithResult(service, sampleGesture(), 45L) { outcome = it })
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(SyntheticTouches.Outcome.DELIVERED, outcome)
    assertEquals(2, serviceShadow.dispatchCount)
    assertEquals(1, rebindCalls)
  }

  @Test
  fun notDelegatedStopsAfterSingleRetry() {
    var rebindCalls = 0
    SyntheticTouches.rebindHandler = {
      rebindCalls++
      true
    }
    serviceShadow.onDispatch = { _, callback ->
      callback?.onCompleted(sampleGesture())
    }

    var outcome: SyntheticTouches.Outcome? = null
    assertTrue(SyntheticTouches.dispatchWithResult(service, sampleGesture(), 45L) { outcome = it })
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(SyntheticTouches.Outcome.NOT_DELEGATED, outcome)
    assertEquals(2, serviceShadow.dispatchCount)
    assertEquals(1, rebindCalls)
  }

  @Test
  fun notDelegatedDoesNotRetryWhenRebindFails() {
    var rebindCalls = 0
    SyntheticTouches.rebindHandler = {
      rebindCalls++
      false
    }
    serviceShadow.onDispatch = { _, callback ->
      callback?.onCompleted(sampleGesture())
    }

    var outcome: SyntheticTouches.Outcome? = null
    assertTrue(SyntheticTouches.dispatchWithResult(service, sampleGesture(), 45L) { outcome = it })
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(SyntheticTouches.Outcome.NOT_DELEGATED, outcome)
    assertEquals(1, serviceShadow.dispatchCount)
    assertEquals(1, rebindCalls)
  }

  @Test
  fun cancelledGestureDoesNotRebind() {
    var rebindCalls = 0
    SyntheticTouches.rebindHandler = {
      rebindCalls++
      true
    }
    serviceShadow.onDispatch = { _, callback ->
      callback?.onCancelled(sampleGesture())
    }

    var outcome: SyntheticTouches.Outcome? = null
    assertTrue(SyntheticTouches.dispatchWithResult(service, sampleGesture(), 45L) { outcome = it })
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(SyntheticTouches.Outcome.CANCELLED, outcome)
    assertEquals(1, serviceShadow.dispatchCount)
    assertEquals(0, rebindCalls)
  }
}
