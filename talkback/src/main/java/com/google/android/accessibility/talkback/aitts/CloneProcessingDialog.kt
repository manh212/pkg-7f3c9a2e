package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.app.AlertDialog
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ProgressBar

internal class CloneProcessingDialog(activity: Activity, requestStop: () -> Unit) {
  val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
    val pad = (24 * resources.displayMetrics.density).toInt()
    setPadding(pad, pad, pad, pad)
    isIndeterminate = false
    max = 100
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    isFocusableInTouchMode = true
    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
  }
  val dialog = AlertDialog.Builder(activity)
    .setTitle("Đang xử lý")
    .setView(bar)
    .setCancelable(false)
    .create().apply {
      setCanceledOnTouchOutside(false)
      setOnKeyListener { _, key, event ->
        if (key != KeyEvent.KEYCODE_BACK) false
        else {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) requestStop()
          true
        }
      }
    }

  fun show() {
    dialog.show()
    dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    bar.requestFocus()
  }

  fun finish() {
    dialog.dismiss()
  }
}
