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

  fun copySample(context: Context, uri: Uri, active: () -> Boolean): Uri =
    TurboLocalTtsBridge.copySample(context, uri, active)

  internal fun deleteSample(uri: Uri?) {
    if (uri?.scheme == "file") uri.path?.let { java.io.File(it).delete() }
  }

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
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(context)) {
      throw IOException("Nhân bản giọng nói yêu cầu bản quyền Meridian đang hoạt động.")
    }
    if (!AiVoiceModels.isCloneReady(context)) {
      throw IOException("Dữ liệu nhân bản giọng chưa sẵn sàng.")
    }
    val model = AiVoiceModels.exactModel(context, AiVoiceModels.CLONE_QUALITY)
      ?: throw IOException("Chưa tải xong mức chất lượng đã chọn.")
    return AiTtsEngine.withCloneResources {
      val result = TurboLocalTtsBridge.encodeClonedVoiceFromUri(
        context = context,
        uri = uri,
        model = model,
        startSeconds = startSeconds,
        endSeconds = endSeconds,
        denoise = denoise,
        isActive = isActive,
        onStage = onStage,
      )
      try {
        onStage("Đang kiểm tra giọng…")
        AiTtsEngine.prepareClone(context, model, result.draftId, isActive)
        ClonedDraft(draftId = result.draftId, notes = result.notes)
      } catch (failure: Throwable) {
        discardDraft(context, result.draftId)
        throw failure
      }
    }
  }

  fun discardDraft(context: Context, draftId: String) {
    TurboLocalTtsBridge.discardClonedDraft(context, draftId)
  }

  fun cleanStaleDrafts(context: Context) {
    TurboLocalTtsBridge.cleanStaleDrafts(context)
  }
}
