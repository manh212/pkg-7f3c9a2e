package com.google.android.accessibility.talkback.monitor

import android.app.KeyguardManager
import android.content.Context
import android.hardware.SensorManager
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@RunWith(JUnit4::class)
class ProximityFalseTouchGuardTest {

  private var guard: ProximityFalseTouchGuard? = null

  @After
  fun tearDown() {
    guard?.shutdown()
  }

  @Test
  fun blocksOnlyWhenEnabledAndNearAndMatchingLockScreenRule() {
    val context = mock(Context::class.java)
    val sensorManager = mock(SensorManager::class.java)
    val keyguardManager = mock(KeyguardManager::class.java)
    `when`(keyguardManager.isKeyguardLocked).thenReturn(true)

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

    `when`(keyguardManager.isKeyguardLocked).thenReturn(false)
    assertFalse(instance.shouldBlockTouch())

    instance.configureForTest(enabled = true, lockScreenOnly = false, screenIsOn = true, isNear = true)
    assertTrue(instance.shouldBlockTouch())

    instance.onScreenChanged(false, null)
    assertFalse(instance.shouldBlockTouch())
  }
}
