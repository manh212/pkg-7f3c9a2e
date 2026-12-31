package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.net.Uri
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import vn.nghetruyen.app.audio.localtts.CloneTrials
import vn.nghetruyen.app.audio.localtts.ClonedVoiceStore
import vn.nghetruyen.app.audio.localtts.EncodedVoice
import vn.nghetruyen.app.audio.localtts.LocalTtsCatalog
import vn.nghetruyen.app.audio.localtts.LocalTtsModel
import vn.nghetruyen.app.audio.localtts.VieNeuVoiceEncoder
import vn.nghetruyen.app.audio.localtts.VoiceCloneDsp
import vn.nghetruyen.app.audio.localtts.VoiceReferenceDecoder
import vn.nghetruyen.app.audio.localtts.VoiceReferenceRange

internal object CloneOptimizer {
  private val busy = AtomicBoolean(false)
  private data class Source(val encoded: EncodedVoice, val start: Float, val seconds: Float, val clean: Boolean)

  private fun ensureActive(active: () -> Boolean) {
    if (!active()) throw InterruptedException()
  }

  private fun languageFiles(context: Context, active: () -> Boolean, progress: (Int) -> Unit): File {
    val models = ZipformerModels.get(context)
    if (!models.isInstalled()) {
      models.startDownload()
      while (true) {
        ensureActive(active)
        val state = models.state
        if (state !is ZipformerModels.State.Downloading) break
        progress(1 + models.percent(state) * 7 / 100)
        Thread.sleep(250)
      }
    }
    val root = models.directory
    for (part in ZipformerModels.Part.entries) {
      ensureActive(active)
      val file = File(root, part.fileName)
      if (!CloneTrials.verifiedFile(file, part.sizeBytes, part.sha256) { ensureActive(active) }) {
        throw IOException("Không tải được dữ liệu kiểm tra giọng.")
      }
    }
    return root
  }

  private fun verifiedSamples(
    pcm: ShortArray,
    text: String,
    reader: CloneWordCheck,
    active: () -> Boolean,
  ): FloatArray? {
    ensureActive(active)
    if (!CloneTrials.acceptable(pcm, text)) return null
    val input = VoiceCloneDsp.resample(FloatArray(pcm.size) { pcm[it] / 32768f }, 48000, 16000) { ensureActive(active) }
    val heard = reader.read(input)
    ensureActive(active)
    return input.takeIf { CloneTrials.matches(text, heard) }
  }

  fun verifyPreview(context: Context, text: String, pcm: ShortArray, active: () -> Boolean): Boolean {
    val root = languageFiles(context, active) {}
    return CloneWordCheck(root, active).use { verifiedSamples(pcm, text, it, active) != null }
  }

  fun run(
    context: Context,
    uri: Uri,
    start: Float,
    end: Float,
    include32: Boolean,
    denoise: Boolean,
    active: () -> Boolean,
    progress: (Int) -> Unit,
  ): AiVoiceCloner.ClonedDraft {
    check(busy.compareAndSet(false, true))
    try {
      ensureActive(active)
      if (!DeviceLicenseManager.isLicensed(context) || !AiVoiceModels.isCloneReady(context)) throw IOException()
      val model = AiVoiceModels.exactModel(context, AiVoiceModels.CLONE_QUALITY) ?: throw IOException()
      val root = languageFiles(context, active, progress)
      val aux = LocalTtsCatalog.voiceCloneAuxiliary(context)
      val directory = LocalTtsCatalog.directory(context, aux)
      val poll = { ensureActive(active) }
      for (file in aux.files) {
        if (!CloneTrials.verifiedFile(File(directory, file.path), file.size, file.sha256, poll)) {
          File(directory, "installed").delete()
          throw IOException()
        }
      }
      progress(9)
      val encoder = VieNeuVoiceEncoder(directory, poll, LocalTtsCatalog.blockedCodecGraph(context, directory))
      val sources = prepare(context, uri, start, end, include32, denoise, model, encoder, poll, progress)
      poll()
      val anchors = sources.filter { !it.clean }.ifEmpty { sources }.map { it.encoded.speaker }
      val target = FloatArray(192) { i -> anchors.map { it[i].toDouble() }.average().toFloat() }
      val synth = AiTtsSynthesizer(context)
      val best = try {
        CloneWordCheck(root, active).use { reader ->
          CloneTrials.select(sources.size, active, progress) { option, text ->
            poll()
            val data = sources[option.source].encoded
            val id = ClonedVoiceStore.createDraft(context, data.speaker, data.codes, data.frames,
              model.upstreamRevision, data.selected, option.sampling)
            try {
              val clip = synth.synthesizeClip(text, id, model, null, isActive = active)
              poll()
              val samples = clip?.let { verifiedSamples(it.pcm, text, reader, active) }
              samples?.let { CloneTrials.cosine(target, encoder.identify(it)) }
            } finally {
              try { synth.forgetVoice(id) } finally { ClonedVoiceStore.discardDraft(context, id) }
            }
          }
        }
      } finally {
        synth.close()
      } ?: throw NoMatch()
      poll()
      if (!DeviceLicenseManager.isLicensed(context)) throw IOException()
      val source = sources[best.option.source]
      val data = source.encoded
      val record = JSONObject()
        .put("version", 1)
        .put("metric", "vieneu-speaker-cosine")
        .put("start", source.start.toDouble())
        .put("seconds", source.seconds.toDouble())
        .put("denoise", source.clean)
        .put("mean", best.mean)
        .put("rank", best.rank)
        .put("scores", JSONArray(best.scores))
        .put("configurations", CloneTrials.LIMIT)
      val id = ClonedVoiceStore.createDraft(context, data.speaker, data.codes, data.frames,
        model.upstreamRevision, data.selected, best.option.sampling, record)
      try {
        poll()
        progress(100)
        return AiVoiceCloner.ClonedDraft(id, data.preparationNotes)
      } catch (error: Throwable) {
        ClonedVoiceStore.discardDraft(context, id)
        throw error
      }
    } finally {
      busy.set(false)
    }
  }

  class NoMatch : IOException()

  private fun prepare(
    context: Context,
    uri: Uri,
    start: Float,
    end: Float,
    include32: Boolean,
    denoise: Boolean,
    model: LocalTtsModel,
    encoder: VieNeuVoiceEncoder,
    poll: () -> Unit,
    progress: (Int) -> Unit,
  ): List<Source> {
    val seconds = end - start
    val windows = linkedSetOf<Pair<Float, Float>>()
    for (n in listOf(8f, 10f, 5f, 16f, seconds)) {
      if (n <= seconds && n <= model.maxVoiceReferenceSeconds) windows.add(start to (start + n).coerceAtMost(end))
    }
    if (seconds > 8f) windows.add((end - 8f) to end)
    val sources = mutableListOf<Source>()
    fun encode(from: Float, to: Float, clean: Boolean): EncodedVoice {
      poll()
      val range = VoiceReferenceRange.fromBounds(from.toString(), to.toString())
      range.requireWithinLimit(model.maxVoiceReferenceSeconds, "")
      return encoder.encode(VoiceReferenceDecoder.decode(context, uri, range, poll), clean) {}
    }
    val filters = if (denoise) listOf(true) else listOf(false, true)
    for ((index, window) in windows.withIndex()) {
      val (from, to) = window
      for (clean in filters) {
        poll()
        try {
          val encoded = encode(from, to, clean)
          sources.add(Source(encoded, from, to - from, clean))
        } catch (_: IllegalArgumentException) {
          poll()
        }
      }
      progress(10 + (index + 1) * 8 / windows.size)
    }
    if (include32 && start == 0f && model.maxVoiceReferenceSeconds >= 16) {
      for (clean in filters) {
        val first = sources.firstOrNull { it.start == 0f && it.seconds == 16f && it.clean == clean } ?: continue
        try {
          val second = encode(16f, 32f, clean)
          val a = first.encoded
          val pooled = FloatArray(192) { (a.speaker[it] + second.speaker[it]) * 0.5f }
          sources.add(Source(a.copy(speaker = pooled), 0f, 32f, clean))
        } catch (_: IllegalArgumentException) {
          poll()
        }
      }
    }
    require(sources.isNotEmpty())
    progress(20)
    return sources
  }
}
