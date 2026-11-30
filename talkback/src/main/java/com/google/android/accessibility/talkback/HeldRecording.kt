package com.google.android.accessibility.talkback

import android.os.SystemClock
import com.google.android.accessibility.utils.monitor.RecentUserInput

internal class HeldRecording {
  private var heldRecording = false
  private var waitingForLift = false
  private var ignoreInputThrough = 0L

  fun start(holding: Boolean) {
    heldRecording = holding
    waitingForLift = holding
    ignoreInputThrough = SystemClock.uptimeMillis()
  }

  fun onTouchEnded() {
    if (waitingForLift) {
      waitingForLift = false
      ignoreInputThrough = SystemClock.uptimeMillis()
    }
  }

  fun stop() {
    heldRecording = false
    waitingForLift = false
  }

  fun isQuiet(): Boolean =
    heldRecording && (waitingForLift || !RecentUserInput.isRecentAfter(ignoreInputThrough))
}
