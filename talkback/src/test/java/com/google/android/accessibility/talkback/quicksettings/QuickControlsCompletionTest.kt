package com.google.android.accessibility.talkback.quicksettings

import android.content.Context
import android.provider.Settings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickControlsCompletionTest {
  @Test fun aQuantizedBrightnessTargetCompletesAtTheActualSystemSetting() {
    val context: Context = RuntimeEnvironment.getApplication()
    val controls = QuickControls(context)
    val curve = BrightnessCurve.forDevice()
    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, curve.toSetting(0.01))

    assertNotEquals(1, controls.slider(QuickControl.BRIGHTNESS)!!.value)
    assertTrue(controls.isSliderAt(QuickControl.BRIGHTNESS, 1))
  }

  @Test fun aDifferentBrightnessSettingDoesNotCompleteTheTarget() {
    val context: Context = RuntimeEnvironment.getApplication()
    val controls = QuickControls(context)
    val curve = BrightnessCurve.forDevice()
    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, curve.toSetting(0.80))

    assertFalse(controls.isSliderAt(QuickControl.BRIGHTNESS, 1))
    assertTrue(controls.isSliderAt(QuickControl.BRIGHTNESS, 80))
  }
}
