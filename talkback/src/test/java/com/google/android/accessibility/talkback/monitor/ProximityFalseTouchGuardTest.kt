package com.google.android.accessibility.talkback.monitor

import android.app.KeyguardManager
import android.hardware.SensorManager
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProximityFalseTouchGuardTest {

  private var guard: ProximityFalseTouchGuard? = null

  @After
  fun tearDown() {
    guard?.shutdown()
  }

  @Test
  fun blocksOnlyWhenEnabledAndNearAndMatchingLockScreenRule() {
    val context = RuntimeEnvironment.getApplication()
    val sensorManager = context.getSystemService(SensorManager::class.java)
    val keyguardManager = context.getSystemService(KeyguardManager::class.java)
    shadowOf(keyguardManager).setKeyguardLocked(true)

    val instance = ProximityFalseTouchGuard(context, sensorManager, keyguardManager)
    guard = instance
    instance.attachAsActive()

    instance.configureForTest(enabled = false, lockScreenOnly = true, screenIsOn = true, isNear = true)
    assertFalse(instance.shouldBlockTouch())
    assertFalse(ProximityFalseTouchGuard.shouldBlockTouchActive())

    instance.configureForTest(enabled = true, lockScreenOnly = true, screenIsOn = true, isNear = false)
    assertFalse(instance.shouldBlockTouch())

    instance.configureForTest(enabled = true, lockScreenOnly = true, screenIsOn = true, isNear = true)
    assertTrue(instance.shouldBlockTouch())
    assertTrue(ProximityFalseTouchGuard.shouldBlockTouchActive())

    shadowOf(keyguardManager).setKeyguardLocked(false)
    assertFalse(instance.shouldBlockTouch())

    instance.configureForTest(enabled = true, lockScreenOnly = false, screenIsOn = true, isNear = true)
    assertTrue(instance.shouldBlockTouch())

    instance.onScreenChanged(false, null)
    assertFalse(instance.shouldBlockTouch())
  }
}
