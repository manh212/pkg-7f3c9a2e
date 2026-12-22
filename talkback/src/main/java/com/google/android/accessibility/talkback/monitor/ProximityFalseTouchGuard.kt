package com.google.android.accessibility.talkback.monitor

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.SharedPreferencesUtils

class ProximityFalseTouchGuard @JvmOverloads constructor(
  private val context: Context,
  private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java),
  private val keyguardManager: KeyguardManager? = context.getSystemService(KeyguardManager::class.java),
) : RingerModeAndScreenMonitor.ScreenChangedListener {

  private val proximitySensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
  private val threshold: Float =
    if (proximitySensor != null) {
      minOf(proximitySensor.maximumRange, TYPICAL_PROXIMITY_THRESHOLD)
    } else {
      0f
    }

  @Volatile private var enabled: Boolean = false
  @Volatile private var lockScreenOnly: Boolean = true
  @Volatile private var screenIsOn: Boolean = true
  @Volatile private var isNear: Boolean = false
  @Volatile private var listening: Boolean = false

  private val sensorListener =
    object : SensorEventListener {
      override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.values.isEmpty()) {
          return
        }
        isNear = event.values[0] < threshold
      }

      override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

  fun reloadPreferences(prefs: SharedPreferences) {
    val resources = context.resources
    enabled =
      SharedPreferencesUtils.getBooleanPref(
        prefs,
        resources,
        R.string.pref_proximity_false_touch_prevention_key,
        R.bool.pref_proximity_false_touch_prevention_default,
      )
    lockScreenOnly =
      SharedPreferencesUtils.getBooleanPref(
        prefs,
        resources,
        R.string.pref_proximity_false_touch_lockscreen_only_key,
        R.bool.pref_proximity_false_touch_lockscreen_only_default,
      )
    updateSensorRegistration()
  }

  fun configureForTest(enabled: Boolean, lockScreenOnly: Boolean, screenIsOn: Boolean, isNear: Boolean) {
    this.enabled = enabled
    this.lockScreenOnly = lockScreenOnly
    this.screenIsOn = screenIsOn
    this.isNear = isNear
  }

  override fun onScreenChanged(isInteractive: Boolean, eventId: EventId?) {
    screenIsOn = isInteractive
    if (!isInteractive) {
      isNear = false
    }
    updateSensorRegistration()
  }

  fun shouldBlockTouch(): Boolean {
    if (!enabled || !isNear) {
      return false
    }
    if (lockScreenOnly) {
      return keyguardManager?.isKeyguardLocked == true
    }
    return true
  }

  fun shutdown() {
    enabled = false
    isNear = false
    stopListening()
    if (activeInstance === this) {
      activeInstance = null
    }
  }

  fun attachAsActive() {
    activeInstance = this
  }

  private fun updateSensorRegistration() {
    if (enabled && screenIsOn && proximitySensor != null && TalkBackService.isServiceActive()) {
      startListening()
    } else {
      isNear = false
      stopListening()
    }
  }

  private fun startListening() {
    if (listening || proximitySensor == null || sensorManager == null) {
      return
    }
    listening =
      sensorManager.registerListener(sensorListener, proximitySensor, SensorManager.SENSOR_DELAY_UI)
  }

  private fun stopListening() {
    if (!listening) {
      return
    }
    listening = false
    sensorManager?.unregisterListener(sensorListener)
  }

  companion object {
    private const val TYPICAL_PROXIMITY_THRESHOLD = 5.0f

    @Volatile private var activeInstance: ProximityFalseTouchGuard? = null

    @JvmStatic
    fun shouldBlockTouchActive(): Boolean {
      return activeInstance?.shouldBlockTouch() == true
    }
  }
}
