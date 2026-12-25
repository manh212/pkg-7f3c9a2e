package com.google.android.accessibility.talkback.remotecontrol

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles the "Hủy gửi" action button on the remote file transfer notification. */
class RemoteFileCancelReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent?) {
    RemoteFileTransfer.cancelActiveTransfer(context)
  }
}
