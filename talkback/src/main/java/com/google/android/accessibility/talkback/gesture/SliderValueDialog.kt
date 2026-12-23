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

package com.google.android.accessibility.talkback.gesture

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.Role
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper
import com.google.android.accessibility.utils.widget.DialogUtils
import kotlin.math.roundToInt

/**
 * The dialog that lets the user type the exact value a slider should go to. It opens
 * instead of toggling playback when the play/pause gesture is performed while the
 * accessibility focus is on a slider (or via the dedicated adjust-slider-value gesture).
 * The dialog captures the focused slider node and caches focus before showing so that
 * confirming applies the value to the original slider and dismissing restores focus back
 * to it, waiting for the soft keyboard to hide so sliders in the lower half of the screen
 * have re-entered the visible viewport.
 */
object SliderValueDialog {

  private const val INITIAL_APPLY_DELAY_MS = 150L
  private const val RETRY_APPLY_DELAY_MS = 120L
  private const val MAX_APPLY_ATTEMPTS = 12

  @JvmStatic
  fun show(service: TalkBackService) {
    val sliderNode = service.getFocusedSliderNode() ?: return
    val range = sliderNode.rangeInfo ?: return
    if (!(range.max > range.min)) return

    val initialPercent: Int =
      (((range.current - range.min) / (range.max - range.min)) * 100f)
        .roundToInt()
        .coerceIn(0, 100)

    var pendingPercent: Int? = null

    val input =
      EditText(service).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        imeOptions = EditorInfo.IME_ACTION_DONE
        hint = service.getString(R.string.slider_value_dialog_title)
        setText(initialPercent.toString())
        selectAll()
      }

    fun hideIme() {
      val imm = service.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
      imm?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    val dialog =
      A11yAlertDialogWrapper.materialDialogBuilder(service)
        .setTitle(R.string.slider_value_dialog_title)
        .setView(input)
        .setNegativeButton(android.R.string.cancel) { _, _ -> hideIme() }
        .setPositiveButton(android.R.string.ok) { _, _ ->
          pendingPercent = input.text.toString().trim().toIntOrNull()
          hideIme()
        }
        .setCancelable(true)
        .create()

    input.setOnEditorActionListener { _, actionId, event ->
      val isDone =
        actionId == EditorInfo.IME_ACTION_DONE ||
          (event != null &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_ENTER)
      if (isDone) {
        pendingPercent = input.text.toString().trim().toIntOrNull()
        hideIme()
        dialog.dismiss()
        true
      } else {
        false
      }
    }

    service.cacheFocusForDialog(sliderNode)
    service.registerDialog(dialog, /* hasEditText= */ true)
    dialog.setOnDismissListener {
      hideIme()
      service.unregisterDialog(dialog)
      service.restoreFocusOnNextWindow()
      val value = pendingPercent
      pendingPercent = null
      if (value != null) {
        val handler = Handler(Looper.getMainLooper())
        applyWhenVisible(handler, service, sliderNode, value, attempt = 0)
      }
    }
    dialog.window?.setSoftInputMode(
      WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
    )
    DialogUtils.setWindowTypeToDialog(dialog.window)
    dialog.show()
    input.requestFocus()
  }

  private fun applyWhenVisible(
    handler: Handler,
    service: TalkBackService,
    sliderNode: AccessibilityNodeInfoCompat,
    percent: Int,
    attempt: Int,
  ) {
    val delayMs = if (attempt == 0) INITIAL_APPLY_DELAY_MS else RETRY_APPLY_DELAY_MS
    handler.postDelayed(
      {
        val refreshed = sliderNode.refresh()
        val ready =
          refreshed &&
            sliderNode.isVisibleToUser &&
            Role.getRole(sliderNode) == Role.ROLE_SEEK_CONTROL
        if (ready) {
          val applied = service.setSliderToPercent(sliderNode, percent)
          if (applied && !sliderNode.isAccessibilityFocused) {
            sliderNode.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
          }
          if (applied || attempt + 1 >= MAX_APPLY_ATTEMPTS) {
            return@postDelayed
          }
        }
        if (attempt + 1 < MAX_APPLY_ATTEMPTS) {
          applyWhenVisible(handler, service, sliderNode, percent, attempt + 1)
        } else if (refreshed) {
          // Last-resort attempt even if visibility hasn't updated.
          service.setSliderToPercent(sliderNode, percent)
        }
      },
      delayMs,
    )
  }
}
