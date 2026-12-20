/*
 * Copyright 2026 Meridian contributors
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

package com.google.android.accessibility.talkback.floatingkeys

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.commands.Commands
import com.google.android.libraries.accessibility.utils.log.LogUtils
import kotlin.math.roundToInt

/**
 * Renders Meridian's built-in floating side keys (volume/power) and bottom navigation keys
 * directly from [TalkBackService], speaking through Meridian's TTS pipeline and executing
 * commands assigned in Meridian's unified Commands screen.
 */
class FloatingKeysController(
  private val service: TalkBackService,
  private val prefs: SharedPreferences,
) {
  private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
  private val am = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
  private val vibrator = service.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
  private val handler = Handler(Looper.getMainLooper())

  private val sideViews = mutableListOf<View>()
  private val navViews = mutableListOf<View>()
  private var active = false
  private var keyboardShown = false
  private var lastOrientation = service.resources.configuration.orientation

  private val refreshRunnable = Runnable {
    if (!active) return@Runnable
    rebuildAll()
  }

  fun update(shouldBeActive: Boolean) {
    val enabled = shouldBeActive && FloatingKeySettings.isEnabled(prefs)
    if (!enabled) {
      stop()
      return
    }
    if (!active) {
      active = true
      lastOrientation = service.resources.configuration.orientation
      checkKeyboard()
      rebuildAll()
    } else {
      scheduleRefresh()
    }
  }

  fun onPreferenceChanged(key: String?) {
    if (!FloatingKeySettings.isPreferenceKey(key)) return
    if (!FloatingKeySettings.isEnabled(prefs)) {
      stop()
      return
    }
    if (active) {
      scheduleRefresh()
    }
  }

  fun onConfigurationChanged(newConfig: Configuration) {
    if (!active) return
    if (newConfig.orientation != lastOrientation) {
      lastOrientation = newConfig.orientation
      scheduleRefresh()
    }
  }

  private var lastAutoHidden = false

  fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (!active || event == null) return
    val type = event.eventType
    if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
      type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
    ) {
      val hiddenNow = shouldAutoHideOverlay()
      if (hiddenNow != lastAutoHidden) {
        lastAutoHidden = hiddenNow
        scheduleRefresh()
      } else if (!hiddenNow) {
        checkKeyboard()
      }
    }
  }

  fun stop() {
    active = false
    keyboardShown = false
    handler.removeCallbacksAndMessages(null)
    removeNavKeys()
    removeSideKeys()
  }

  private fun scheduleRefresh() {
    handler.removeCallbacks(refreshRunnable)
    handler.post(refreshRunnable)
  }

  private fun shouldAutoHideOverlay(): Boolean {
    if (FloatingKeySettings.isHideLandscape(prefs) &&
      service.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    ) {
      return true
    }
    if (FloatingKeySettings.isHideInCall(prefs)) {
      val mode = am.mode
      if (mode == AudioManager.MODE_IN_CALL ||
        mode == AudioManager.MODE_IN_COMMUNICATION ||
        mode == AudioManager.MODE_RINGTONE
      ) {
        return true
      }
    }
    return false
  }

  private fun rebuildAll() {
    if (shouldAutoHideOverlay()) {
      removeSideKeys()
      removeNavKeys()
      return
    }
    rebuildSideKeys()
    rebuildNavKeys()
  }

  private fun mm(valueMm: Float): Int {
    val dm = service.resources.displayMetrics
    val ppi = if (dm.ydpi in 200f..800f) dm.ydpi else dm.densityDpi.toFloat()
    return (valueMm * ppi / 25.4f).roundToInt()
  }

  private fun rebuildSideKeys() {
    removeSideKeys()
    if (!active || !FloatingKeySettings.isEnabled(prefs) || !FloatingKeySettings.isSideEnabled(prefs)) {
      return
    }
    val offset = FloatingKeySettings.sideOffsetMm(prefs).toFloat()
    addSideKey(FloatingKeySettings.Slot.VOL_UP, mm(VOL_UP_CENTER_MM + offset - VOL_HEIGHT_MM / 2f), mm(VOL_HEIGHT_MM))
    addSideKey(FloatingKeySettings.Slot.VOL_DOWN, mm(VOL_DOWN_CENTER_MM + offset - VOL_HEIGHT_MM / 2f), mm(VOL_HEIGHT_MM))
    addSideKey(FloatingKeySettings.Slot.POWER, mm(POWER_CENTER_MM + offset - POWER_HEIGHT_MM / 2f), mm(POWER_HEIGHT_MM))
  }

  private fun addSideKey(slot: FloatingKeySettings.Slot, y: Int, height: Int) {
    val view = FloatingKeyView(service, slot)
    view.setBackgroundColor(if (slot == FloatingKeySettings.Slot.POWER) 0x66FF5555 else 0x55FFFFFF)
    view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    val lp = WindowManager.LayoutParams(
      mm(KEY_WIDTH_MM),
      height,
      WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or (if (FloatingKeySettings.isSideLeft(prefs)) Gravity.START else Gravity.END)
      x = 0
      this.y = y
    }
    try {
      wm.addView(view, lp)
      sideViews.add(view)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Cannot add side floating key %s: %s", slot.id, e.javaClass.simpleName)
    }
  }

  private fun removeSideKeys() {
    for (view in sideViews) {
      runCatching { wm.removeView(view) }
    }
    sideViews.clear()
  }

  private fun rebuildNavKeys() {
    removeNavKeys()
    if (!active || !FloatingKeySettings.isEnabled(prefs) || !FloatingKeySettings.isNavEnabled(prefs)) {
      return
    }
    if (keyboardShown && FloatingKeySettings.isNavHideKeyboard(prefs)) return

    val dm = service.resources.displayMetrics
    val width = dm.widthPixels
    val height = mm(FloatingKeySettings.navHeightMm(prefs).toFloat())
    val offsetY = mm(FloatingKeySettings.navOffsetMm(prefs).toFloat()).coerceAtLeast(0)
    val reversed = FloatingKeySettings.isNavReversed(prefs)

    val slots = mutableListOf<FloatingKeySettings.Slot>()
    if (reversed) {
      slots.add(FloatingKeySettings.Slot.BACK)
      slots.add(FloatingKeySettings.Slot.HOME)
      slots.add(FloatingKeySettings.Slot.RECENTS)
    } else {
      slots.add(FloatingKeySettings.Slot.RECENTS)
      slots.add(FloatingKeySettings.Slot.HOME)
      slots.add(FloatingKeySettings.Slot.BACK)
    }
    if (FloatingKeySettings.isNavA11yKeyEnabled(prefs)) {
      if (FloatingKeySettings.isNavA11yLeft(prefs)) {
        slots.add(0, FloatingKeySettings.Slot.A11Y)
      } else {
        slots.add(FloatingKeySettings.Slot.A11Y)
      }
    }

    val count = slots.size
    val each = width / count
    for (i in 0 until count) {
      val slot = slots[i]
      val view = FloatingKeyView(service, slot)
      view.setBackgroundColor(
        when (slot) {
          FloatingKeySettings.Slot.HOME -> 0x66FFFFFF
          FloatingKeySettings.Slot.A11Y -> 0x553399FF
          else -> 0x44FFFFFF
        }
      )
      view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
      val lp = WindowManager.LayoutParams(
        if (i == count - 1) width - each * (count - 1) else each,
        height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
          WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
          WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
          WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
      ).apply {
        gravity = Gravity.BOTTOM or Gravity.START
        x = each * i
        y = offsetY
      }
      try {
        wm.addView(view, lp)
        navViews.add(view)
      } catch (e: RuntimeException) {
        LogUtils.w(TAG, "Cannot add nav floating key %s: %s", slot.id, e.javaClass.simpleName)
      }
    }
  }

  private fun removeNavKeys() {
    for (view in navViews) {
      runCatching { wm.removeView(view) }
    }
    navViews.clear()
  }

  private fun checkKeyboard() {
    val shown = runCatching {
      service.windows.orEmpty().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    }.getOrDefault(false)
    if (shown != keyboardShown) {
      keyboardShown = shown
      if (FloatingKeySettings.isNavEnabled(prefs) && FloatingKeySettings.isNavHideKeyboard(prefs)) {
        rebuildNavKeys()
      }
    }
  }

  private fun speak(text: String) {
    if (text.isNotEmpty()) {
      service.speakFloatingKeyFeedback(text)
    }
  }

  private fun buzz(ms: Long) {
    if (!FloatingKeySettings.isHapticFeedbackEnabled(prefs)) return
    val vib = vibrator ?: return
    runCatching {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
      } else {
        @Suppress("DEPRECATION")
        vib.vibrate(ms)
      }
    }
  }

  private fun resolveVolumeStream(): Int {
    return when (FloatingKeySettings.volumeStream(prefs)) {
      FloatingKeySettings.STREAM_MEDIA -> AudioManager.STREAM_MUSIC
      FloatingKeySettings.STREAM_RING -> AudioManager.STREAM_RING
      FloatingKeySettings.STREAM_ACCESSIBILITY ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) AudioManager.STREAM_ACCESSIBILITY
        else AudioManager.STREAM_MUSIC
      else -> {
        val mode = am.mode
        when {
          mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ->
            AudioManager.STREAM_VOICE_CALL
          mode == AudioManager.MODE_RINGTONE -> AudioManager.STREAM_RING
          am.isMusicActive -> AudioManager.STREAM_MUSIC
          else -> AudioManager.STREAM_MUSIC
        }
      }
    }
  }

  private fun streamLabel(stream: Int): String = when (stream) {
    AudioManager.STREAM_MUSIC -> "Phương tiện"
    AudioManager.STREAM_RING -> "Chuông"
    AudioManager.STREAM_VOICE_CALL -> "Cuộc gọi"
    AudioManager.STREAM_ACCESSIBILITY -> "Trợ năng"
    else -> "Âm lượng"
  }

  private fun stepVolume(direction: Int) {
    val stream = resolveVolumeStream()
    val before = am.getStreamVolume(stream)
    val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
    try {
      am.adjustStreamVolume(stream, direction, AudioManager.FLAG_SHOW_UI)
    } catch (_: SecurityException) {
      speak("Không chỉnh được ${streamLabel(stream).lowercase()} khi đang bật Không làm phiền")
      return
    }
    val after = am.getStreamVolume(stream)
    buzz(20)
    val pct = (after * 100f / max).roundToInt()
    val msg = when {
      after == before && direction > 0 -> "${streamLabel(stream)} tối đa, $pct phần trăm"
      after == before && direction < 0 -> "${streamLabel(stream)} tối thiểu, $pct phần trăm"
      else -> "${streamLabel(stream)} $pct phần trăm"
    }
    speak(msg)
  }

  private fun lockScreen() {
    buzz(40)
    service.performUnifiedCommand(service.getString(R.string.shortcut_value_lock_screen))
  }

  private fun openPowerMenu() {
    buzz(55)
    service.performUnifiedCommand(service.getString(R.string.shortcut_value_power_menu))
  }

  private fun hasAssignedCommand(slot: FloatingKeySettings.Slot): Boolean {
    val hold = slot.holdSlot() ?: return false
    val unassigned = service.getString(R.string.shortcut_value_unassigned)
    val value = FloatingKeySettings.assignedCommand(service, prefs, hold)
    return value.isNotEmpty() && value != unassigned
  }

  private fun hasDefaultHold(slot: FloatingKeySettings.Slot): Boolean =
    slot.holdSlot()?.let { !prefs.contains(it.prefKey) } == true

  private fun runAssignedCommand(slot: FloatingKeySettings.Slot) {
    val hold = slot.holdSlot() ?: return
    val unassigned = service.getString(R.string.shortcut_value_unassigned)
    val value = FloatingKeySettings.assignedCommand(service, prefs, hold)
    if (value.isEmpty() || value == unassigned) return
    buzz(40)
    service.performUnifiedCommand(value)
  }

  private fun assignedCommandLabel(slot: FloatingKeySettings.Slot): String? {
    val hold = slot.holdSlot() ?: return null
    val unassigned = service.getString(R.string.shortcut_value_unassigned)
    val value = FloatingKeySettings.assignedCommand(service, prefs, hold)
    if (value.isEmpty() || value == unassigned) return null
    return Commands.label(service, value) ?: value
  }

  private fun keyShortName(slot: FloatingKeySettings.Slot): String = when (slot) {
    FloatingKeySettings.Slot.VOL_UP, FloatingKeySettings.Slot.VOL_UP_HOLD -> "Tăng âm lượng"
    FloatingKeySettings.Slot.VOL_DOWN, FloatingKeySettings.Slot.VOL_DOWN_HOLD -> "Giảm âm lượng"
    FloatingKeySettings.Slot.POWER, FloatingKeySettings.Slot.POWER_HOLD -> "Nguồn"
    FloatingKeySettings.Slot.BACK, FloatingKeySettings.Slot.BACK_HOLD -> "Quay lại"
    FloatingKeySettings.Slot.HOME, FloatingKeySettings.Slot.HOME_HOLD -> "Màn hình chính"
    FloatingKeySettings.Slot.RECENTS, FloatingKeySettings.Slot.RECENTS_HOLD -> "Ứng dụng gần đây"
    FloatingKeySettings.Slot.A11Y, FloatingKeySettings.Slot.A11Y_HOLD -> "Trình đọc màn hình"
  }

  private fun runPrimaryAction(slot: FloatingKeySettings.Slot) {
    val unassigned = service.getString(R.string.shortcut_value_unassigned)
    val command = FloatingKeySettings.assignedCommand(service, prefs, slot)
    if (command.isEmpty() || command == unassigned) return
    if (!prefs.contains(slot.prefKey)) {
      if (slot == FloatingKeySettings.Slot.VOL_UP) {
        stepVolume(AudioManager.ADJUST_RAISE)
        return
      }
      if (slot == FloatingKeySettings.Slot.VOL_DOWN) {
        stepVolume(AudioManager.ADJUST_LOWER)
        return
      }
    }
    buzz(25)
    service.performUnifiedCommand(command)
  }

  private inner class FloatingKeyView(
    context: Context,
    private val slot: FloatingKeySettings.Slot,
  ) : View(context) {
    private var pressing = false
    private var holdReady = false
    private var powerStage = 0
    private var repeating = false

    private val repeatVolume = object : Runnable {
      override fun run() {
        if (!pressing) return
        repeating = true
        stepVolume(
          if (slot == FloatingKeySettings.Slot.VOL_UP) AudioManager.ADJUST_RAISE
          else AudioManager.ADJUST_LOWER
        )
        handler.postDelayed(this, REPEAT_MS)
      }
    }

    private val holdTrigger = Runnable {
      if (!pressing) return@Runnable
      if (slot == FloatingKeySettings.Slot.POWER && !hasAssignedCommand(slot)) {
        powerStage = 1
        buzz(35)
        speak("Nhấc tay để khóa màn hình")
        if (hasDefaultHold(slot)) handler.postDelayed(powerMenuTrigger, POWER_MENU_MS - LOCK_MS)
        return@Runnable
      }
      if (hasAssignedCommand(slot)) {
        holdReady = true
        buzz(35)
        val label = assignedCommandLabel(slot)
        if (label != null) speak("Nhấc tay để $label")
      } else if (hasDefaultHold(slot) &&
        (slot == FloatingKeySettings.Slot.VOL_UP || slot == FloatingKeySettings.Slot.VOL_DOWN)
      ) {
        repeatVolume.run()
      }
    }

    private val powerMenuTrigger = Runnable {
      if (!pressing) return@Runnable
      powerStage = 2
      buzz(50)
      speak("Nhấc tay để mở menu nguồn")
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> beginPress()
        MotionEvent.ACTION_UP -> endPress(isInside(event))
        MotionEvent.ACTION_CANCEL -> cancelTimers()
      }
      return true
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
      if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return super.onHoverEvent(event)
      when (event.actionMasked) {
        MotionEvent.ACTION_HOVER_ENTER -> beginPress()
        MotionEvent.ACTION_HOVER_EXIT -> endPress(isInside(event))
      }
      return true
    }

    override fun onDetachedFromWindow() {
      cancelTimers()
      super.onDetachedFromWindow()
    }

    private fun isInside(event: MotionEvent): Boolean =
      event.x >= 0 && event.y >= 0 && event.x <= width && event.y <= height

    private fun beginPress() {
      if (pressing) return
      pressing = true
      val instantNav = slot.group == FloatingKeySettings.KeyGroup.NAV &&
        FloatingKeySettings.navMode(prefs) == FloatingKeySettings.NAV_MODE_TOUCH
      val instantSide = slot.group == FloatingKeySettings.KeyGroup.SIDE &&
        FloatingKeySettings.sideMode(prefs) == FloatingKeySettings.SIDE_MODE_INSTANT
      if (instantNav) {
        runPrimaryAction(slot)
        pressing = false
        return
      }
      if (instantSide &&
        (slot == FloatingKeySettings.Slot.VOL_UP || slot == FloatingKeySettings.Slot.VOL_DOWN)
      ) {
        runPrimaryAction(slot)
        repeating = true
      } else if (FloatingKeySettings.isSpeakNameEnabled(prefs)) {
        speak(keyShortName(slot))
      }
      handler.postDelayed(holdTrigger, if (slot == FloatingKeySettings.Slot.POWER) LOCK_MS else DWELL_START_MS)
    }

    private fun endPress(activate: Boolean) {
      val wasPressing = pressing
      val wasHold = holdReady
      val stage = powerStage
      val wasRepeating = repeating
      cancelTimers()
      if (!wasPressing || !activate) return
      when {
        wasHold -> runAssignedCommand(slot)
        slot == FloatingKeySettings.Slot.POWER && stage == 2 -> openPowerMenu()
        slot == FloatingKeySettings.Slot.POWER && stage == 1 -> lockScreen()
        slot == FloatingKeySettings.Slot.POWER || wasRepeating -> Unit
        else -> runPrimaryAction(slot)
      }
    }

    private fun cancelTimers() {
      pressing = false
      holdReady = false
      powerStage = 0
      repeating = false
      handler.removeCallbacks(holdTrigger)
      handler.removeCallbacks(powerMenuTrigger)
      handler.removeCallbacks(repeatVolume)
    }
  }

  companion object {
    private const val TAG = "FloatingKeysController"
    private const val DWELL_START_MS = 900L
    private const val REPEAT_MS = 450L
    private const val LOCK_MS = 1000L
    private const val POWER_MENU_MS = 3000L
    private const val VOL_UP_CENTER_MM = 38f
    private const val VOL_DOWN_CENTER_MM = 50f
    private const val POWER_CENTER_MM = 67f
    private const val VOL_HEIGHT_MM = 11f
    private const val POWER_HEIGHT_MM = 12f
    private const val KEY_WIDTH_MM = 6f
  }
}
