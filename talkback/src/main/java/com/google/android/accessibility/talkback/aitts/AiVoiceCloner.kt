package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.net.Uri
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
import java.io.IOException

/**
 * Voice cloning pipeline backed by the ported speaker encoder, denoiser, and 16-codebook audio
 * tokenizer. Supports up to 30 seconds of reference audio with start/end trimming and optional
 * neural noise reduction.
 */
object AiVoiceCloner {
  const val MAX_REFERENCE_SECONDS = TurboLocalTtsBridge.MAX_VOICE_REFERENCE_SECONDS // 30
  const val MIN_REFERENCE_SECONDS = 3

  data class ClonedDraft(
    val draftId: String,
    val notes: String,
  )

  fun probeDurationSeconds(context: Context, uri: Uri): Double? =
    TurboLocalTtsBridge.probeAudioDurationSeconds(context, uri)

  @Throws(IOException::class)
  fun encodeFromUri(
    context: Context,
    uri: Uri,
    startSeconds: Float,
    endSeconds: Float,
    denoise: Boolean,
    isActive: () -> Boolean,
    onStage: (String) -> Unit,
  ): ClonedDraft {
    if (!AiVoiceModels.isCloneReady(context)) {
      throw IOException("Dữ liệu nhân bản giọng chưa sẵn sàng.")
    }
    try {
      val result = TurboLocalTtsBridge.encodeClonedVoiceFromUri(
        context = context,
        uri = uri,
        startSeconds = startSeconds,
        endSeconds = endSeconds,
        denoise = denoise,
        isActive = isActive,
        onStage = onStage,
      )
      return ClonedDraft(draftId = result.draftId, notes = result.notes)
    } catch (e: IOException) {
      throw e
    } catch (e: IllegalArgumentException) {
      throw IOException(e.message ?: "Đoạn âm thanh mẫu không hợp lệ.", e)
    } catch (e: Exception) {
      throw IOException(e.message ?: "Không xử lý được tệp âm thanh.", e)
    }
  }

  fun discardDraft(context: Context, draftId: String) {
    TurboLocalTtsBridge.discardClonedDraft(context, draftId)
  }

  fun cleanStaleDrafts(context: Context) {
    TurboLocalTtsBridge.cleanStaleDrafts(context)
  }
}
