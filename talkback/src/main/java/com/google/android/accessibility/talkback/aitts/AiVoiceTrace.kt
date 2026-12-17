package com.google.android.accessibility.talkback.aitts

import android.os.SystemClock
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.atomic.AtomicLong
import vn.nghetruyen.app.audio.localtts.LocalTtsModel

internal class AiVoiceTrace private constructor(
  private val kind: String,
  private val navigationMs: Long,
) {
  private val start = SystemClock.uptimeMillis()
  private val id = nextId.incrementAndGet()

  fun mark(stage: String, detail: String = "", at: Long = SystemClock.uptimeMillis()) {
    if (!LogUtils.isEnabled()) return
    val nav = if (navigationMs in 1..at) " navigationMs=${at - navigationMs}" else ""
    LogUtils.i("AiVoice", "%s", "request=$id kind=$kind stage=$stage uptimeMs=$at elapsedMs=${at - start}$nav $detail")
  }

  fun selected(quality: Int, model: LocalTtsModel?) {
    val requested = AiVoiceModels.modelIdForQuality(quality)
    val actual = model?.id
    val reason = when (actual) {
      null -> "unavailable"
      requested -> "exact"
      else -> "requested_not_installed"
    }
    val tier = when (actual) {
      null -> "none"
      else -> (0..2).firstOrNull { AiVoiceModels.modelIdForQuality(it) == actual }?.let { tierName(it) } ?: "unknown"
    }
    mark("selection", "requested=${tierName(quality)} requestedModel=$requested actual=$tier model=$actual revision=${model?.revision} reason=$reason")
  }

  companion object {
    private val nextId = AtomicLong()
    fun start(kind: String, navigationMs: Long = -1L): AiVoiceTrace? =
      if (LogUtils.isEnabled()) AiVoiceTrace(kind, navigationMs) else null

    fun tierName(quality: Int): String = when (quality) {
      0 -> "low"
      1 -> "medium"
      2 -> "high"
      else -> "unspecified"
    }
  }
}
