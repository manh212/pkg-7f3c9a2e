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

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper
import com.google.android.accessibility.utils.widget.DialogUtils
import kotlin.math.roundToInt

/**
 * The dialog that lets the user type the exact value a slider should go to. It opens
 * instead of toggling playback when the play/pause gesture is performed while the
 * accessibility focus is on a slider (or via the dedicated adjust-slider-value gesture).
 * The dialog captures the focused slider node and caches focus before showing so that
 * confirming applies the value to the original slider and dismissing restores focus back
 * to it.
 */
object SliderValueDialog {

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

    val dialog =
      A11yAlertDialogWrapper.materialDialogBuilder(service)
        .setTitle(R.string.slider_value_dialog_title)
        .setView(input)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok) { _, _ ->
          pendingPercent = input.text.toString().trim().toIntOrNull()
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
        dialog.dismiss()
        true
      } else {
        false
      }
    }

    service.cacheFocusForDialog(sliderNode)
    service.registerDialog(dialog, /* hasEditText= */ true)
    dialog.setOnDismissListener {
      service.unregisterDialog(dialog)
      service.restoreFocusOnNextWindow()
      val value = pendingPercent
      pendingPercent = null
      if (value != null) {
        Handler(Looper.getMainLooper()).post {
          service.setSliderToPercent(sliderNode, value)
        }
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
}
