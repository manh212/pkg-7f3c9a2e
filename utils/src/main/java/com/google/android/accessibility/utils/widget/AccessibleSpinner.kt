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

package com.google.android.accessibility.utils.widget

import android.content.Context
import android.util.AttributeSet
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Spinner

/**
 * A [Spinner] that always opens its choices in a standard scrollable dialog ([Spinner.MODE_DIALOG])
 * instead of a [android.widget.ListPopupWindow] dropdown, avoiding TalkBack/Meridian scroll and
 * focus-loss issues on long lists. It also ensures that setting a label or [contentDescription]
 * never hides the currently selected item text from screen readers.
 */
open class AccessibleSpinner : Spinner {

  /** Optional label spoken before the currently selected item without hiding the selection. */
  var accessibleLabel: CharSequence? = null

  constructor(context: Context) : super(context, MODE_DIALOG)

  constructor(context: Context, mode: Int) : super(context, MODE_DIALOG)

  constructor(context: Context, attrs: AttributeSet?) :
    super(context, attrs, android.R.attr.spinnerStyle, MODE_DIALOG)

  constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) :
    super(context, attrs, defStyleAttr, MODE_DIALOG)

  override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
    super.onInitializeAccessibilityNodeInfo(info)
    val selectedText = selectedItem?.toString()?.trim().orEmpty()
    val baseLabel =
      (accessibleLabel ?: info.contentDescription ?: prompt)?.toString()?.trim().orEmpty()
    if (selectedText.isNotEmpty() && baseLabel.isNotEmpty()) {
      if (!baseLabel.contains(selectedText, ignoreCase = true)) {
        info.contentDescription = "$baseLabel, $selectedText"
      }
    }
  }
}
