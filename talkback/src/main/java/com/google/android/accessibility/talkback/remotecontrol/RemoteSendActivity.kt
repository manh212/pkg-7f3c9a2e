package com.google.android.accessibility.talkback.remotecontrol

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle

/**
 * Share-sheet entry ("Gửi sang thiết bị đang kết nối") allowing the Meridian File Manager or any
 * Android file browser to send one or more files directly over an active Remote Control session.
 */
class RemoteSendActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!RemoteControlManager.isConnected()) {
      RemoteControlManager.speakLocal("Chưa có phiên điều khiển từ xa đang kết nối.", interrupt = true)
      finish()
      return
    }
    val action = intent?.action
    if (action == Intent.ACTION_SEND) {
      val uri = getParcelableUri(intent, Intent.EXTRA_STREAM)
      if (uri != null) {
        RemoteFileTransfer.sendDocumentUri(this, uri)
      } else {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (!text.isNullOrEmpty()) {
          RemoteControlManager.sendTextToPeer(text)
        }
      }
    } else if (action == Intent.ACTION_SEND_MULTIPLE) {
      val uris = getParcelableUriList(intent, Intent.EXTRA_STREAM)
      uris?.forEach { RemoteFileTransfer.sendDocumentUri(this, it) }
    }
    finish()
  }

  @Suppress("DEPRECATION")
  private fun getParcelableUri(intent: Intent, key: String): Uri? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      intent.getParcelableExtra(key, Uri::class.java)
    } else {
      intent.getParcelableExtra(key)
    }
  }

  @Suppress("DEPRECATION")
  private fun getParcelableUriList(intent: Intent, key: String): ArrayList<Uri>? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      intent.getParcelableArrayListExtra(key, Uri::class.java)
    } else {
      intent.getParcelableArrayListExtra(key)
    }
  }
}
