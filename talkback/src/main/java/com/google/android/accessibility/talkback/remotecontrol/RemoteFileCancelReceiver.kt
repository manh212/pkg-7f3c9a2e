package com.google.android.accessibility.talkback.remotecontrol

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles the "Hủy gửi" and "Hủy nhận" action buttons on remote file transfer notifications. */
class RemoteFileCancelReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent?) {
    val direction = intent?.getStringExtra(EXTRA_DIRECTION) ?: DIRECTION_SEND
    if (direction == DIRECTION_RECV) {
      RemoteFileTransfer.cancelActiveIncomingTransfer(context)
    } else {
      RemoteFileTransfer.cancelActiveTransfer(context)
    }
  }

  companion object {
    const val EXTRA_DIRECTION = "direction"
    const val DIRECTION_SEND = "send"
    const val DIRECTION_RECV = "recv"
  }
}
