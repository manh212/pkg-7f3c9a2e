package com.google.android.accessibility.talkback.aitts

import java.io.File

object ActivationVoicePrompt {
  @Synchronized
  fun claim(marker: File, previouslyPrompted: Boolean, ready: Boolean, downloading: Boolean): Boolean {
    if (marker.exists() || (!previouslyPrompted && !ready && downloading)) return false
    if (!runCatching { marker.createNewFile() }.getOrDefault(false)) return false
    return !previouslyPrompted && !ready
  }
}
