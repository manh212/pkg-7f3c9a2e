package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.net.Uri
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.talkback.licensing.ServerAssetVault
import com.google.android.accessibility.talkback.taskassistant.AssistantRecognition
import com.google.android.accessibility.talkback.taskassistant.SileroSpeechProbability
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import vn.nghetruyen.app.audio.localtts.CleanSpeech
import vn.nghetruyen.app.audio.localtts.VoiceReference
import vn.nghetruyen.app.audio.localtts.VoiceBrightness
import vn.nghetruyen.app.audio.localtts.VoiceLengthEq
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
  data class Winner(val draftId: String, val preview: FloatArray, val similarity: Double)
  private data class Source(val encoded: EncodedVoice, val sample: CleanSpeech.Sample)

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
    duration: Double,
    active: () -> Boolean,
    progress: (Int) -> Unit,
  ): List<Winner> {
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
      val sources = prepare(context, uri, duration, model, encoder, root, active, poll, progress)
      poll()
      val anchors = sources.filter { it.sample.mix == 1f }.ifEmpty { sources }.map { it.encoded.speaker }
      val center = anchors.maxBy { a -> anchors.sumOf { b -> CloneTrials.cosine(a, b) } }
      val consistent = anchors.filter { CloneTrials.cosine(center, it) >= 0.55 }
      val target = FloatArray(192) { i -> consistent.map { it[i].toDouble() }.average().toFloat() }
      val synth = AiTtsSynthesizer(context)
      val ranked = try {
        CloneWordCheck(root, active).use { reader ->
          val levels = mutableMapOf<CloneTrials.Option, MutableList<Double>>()
          fun render(option: CloneTrials.Option, text: String, db: Double, eq: VoiceLengthEq): FloatArray? {
            poll()
            val data = sources[option.source].encoded
            val id = ClonedVoiceStore.createDraft(context, data.speaker, data.codes, data.frames,
              model.upstreamRevision, data.selected, option.sampling, brightnessDb = db, lengthEq = eq)
            try {
              val clip = synth.synthesizeClip(text, id, model, null, isActive = active) ?: return null
              return verifiedSamples(clip.pcm, text, reader, active)
            } finally {
              try { synth.forgetVoice(id) } finally { ClonedVoiceStore.discardDraft(context, id) }
            }
          }
          fun score(option: CloneTrials.Option, text: String, db: Double,
                    eq: VoiceLengthEq = VoiceLengthEq.NONE, onBand: (Double) -> Unit): Double? {
            val samples = render(option, text, db, eq) ?: return null
            VoiceBrightness.measure16k(samples)?.let(onBand)
            return CloneTrials.cosine(target, encoder.identify(samples))
          }
          val finalists = CloneTrials.selectTop(sources.size, active, { n ->
            progress(40 + (n - 40) * 50 / 59)
          }) { option, text ->
            score(option, text, 0.0) { levels.getOrPut(option) { mutableListOf() }.add(it) }
          }
          val references = mutableMapOf<Int, Double?>()
          finalists.mapIndexed { index, result ->
            val source = result.option.source
            val reference = references.getOrPut(source) {
              val audio = sources[source].sample.audio()
              VoiceBrightness.measure16k(VoiceCloneDsp.resample(audio, CleanSpeech.RATE, 16000, poll))
            }
            val balanced = CloneTrials.balance(result, reference, levels[result.option].orEmpty()) { db, text ->
              var band: Double? = null
              val similarity = score(result.option, text, db) { band = it }
              if (similarity == null) null else band?.let { similarity to it }
            }
            val eq = VoiceLengthEq.calibrate { text, settings ->
              render(result.option, text, balanced.brightnessDb, settings)
            }
            val adjusted = if (eq == VoiceLengthEq.NONE) balanced else {
              val bands = mutableListOf<Double>()
              val prompts = CloneTrials.screening + CloneTrials.validation
              val scores = prompts.mapNotNull { text ->
                score(result.option, text, balanced.brightnessDb, eq) { bands.add(it) }
              }
              if (scores.size == prompts.size && bands.size == prompts.size &&
                scores.average() >= maxOf(result.mean, balanced.mean) - 0.005) {
                balanced.copy(scores = scores, lengthEq = eq,
                  brightnessMatch = reference?.let { VoiceBrightness.match(it, VoiceBrightness.median(bands)) })
              } else balanced
            }
            progress(90 + (index + 1) * 9 / finalists.size)
            adjusted
          }.sortedWith(compareByDescending<CloneTrials.Result> { it.mean }.thenByDescending { it.rank })
        }
      } finally {
        synth.close()
      }
      if (ranked.isEmpty()) throw NoMatch()
      val drafts = mutableListOf<String>()
      val previews = mutableMapOf<Int, FloatArray>()
      try {
        val winners = ranked.mapIndexed { index, best ->
          poll()
          if (!DeviceLicenseManager.isLicensed(context)) throw IOException()
          val source = sources[best.option.source]
          val data = source.encoded
          val record = JSONObject()
            .put("version", 4)
            .put("length_eq_db", best.lengthEq.json())
            .put("brightness_db", best.brightnessDb)
            .put("brightness_match", best.brightnessMatch ?: JSONObject.NULL)
            .put("position", index + 1)
            .put("metric", "vieneu-speaker-cosine")
            .put("segments_ms", JSONArray().apply {
              for ((a, b) in source.sample.intervals()) put(JSONArray().put(a).put(b))
            })
            .put("seconds", source.sample.seconds)
            .put("denoise", source.sample.mix > 0f)
            .put("denoise_mix", source.sample.mix.toDouble())
            .put("mean", best.mean)
            .put("rank", best.rank)
            .put("scores", JSONArray(best.scores))
            .put("configurations", best.attempts)
          val id = ClonedVoiceStore.createDraft(context, data.speaker, data.codes, data.frames,
            model.upstreamRevision, data.selected, best.option.sampling, record, best.brightnessDb, best.lengthEq)
          drafts.add(id)
          Winner(id, previews.getOrPut(best.option.source) { source.sample.audio() }, best.mean)
        }
        poll()
        progress(100)
        return winners
      } catch (error: Throwable) {
        drafts.forEach { id -> runCatching { ClonedVoiceStore.discardDraft(context, id) } }
        throw error
      }
    } finally {
      busy.set(false)
    }
  }

  class NoMatch : IOException()

  private fun scan(
    context: Context,
    uri: Uri,
    duration: Double,
    encoder: VieNeuVoiceEncoder,
    poll: () -> Unit,
    progress: (Int) -> Unit,
  ): List<CleanSpeech.Part> {
    val bank = CleanSpeech.Bank()
    val until = (duration * 1000).toLong()
    require(until >= 3000)
    var cursor = 0L
    val vad = try {
      AssistantRecognition.voiceActivityModel(context)?.let { SileroSpeechProbability(it) }
        ?: ServerAssetVault.openAsset(context, "models", "silero_vad.onnx", "assistant").use {
          SileroSpeechProbability(it.readBytes())
        }
    } catch (_: Exception) {
      null
    }
    try {
      while (cursor < until) {
        poll()
        val next = if (until - cursor <= 12000) until else cursor + 8000
        val bounds = VoiceReferenceRange.fromBounds((cursor / 1000.0).toString(), (next / 1000.0).toString())
        val decoded = try {
          VoiceReferenceDecoder.decode(context, uri, bounds, poll)
        } catch (_: IllegalArgumentException) {
          poll()
          null
        }
        if (decoded != null) {
          val raw = VoiceCloneDsp.resample(decoded.samples, decoded.sampleRate, CleanSpeech.RATE, poll)
          if (raw.any { kotlin.math.abs(it) >= 0.00065f }) {
            val clean = encoder.clean(raw)
            val activity = vad?.let { model ->
              val data = VoiceCloneDsp.resample(clean, CleanSpeech.RATE, 16000, poll)
              val frame = FloatArray(512)
              FloatArray((data.size + 511) / 512) { i ->
                poll()
                frame.fill(0f)
                data.copyInto(frame, 0, i * 512, minOf(data.size, (i + 1) * 512))
                model.predict(frame)
              }
            }
            bank.add(CleanSpeech.find(cursor, raw, clean, activity, poll))
          }
        }
        cursor = next
        progress(9 + (cursor * 16 / until).toInt())
      }
    } finally {
      vad?.close()
    }
    return bank.best()
  }

  private fun prepare(
    context: Context,
    uri: Uri,
    duration: Double,
    model: LocalTtsModel,
    encoder: VieNeuVoiceEncoder,
    root: File,
    active: () -> Boolean,
    poll: () -> Unit,
    progress: (Int) -> Unit,
  ): List<Source> {
    val parts = scan(context, uri, duration, encoder, poll, progress)
    val samples = CleanSpeech.candidates(parts, model.maxVoiceReferenceSeconds)
    val sources = mutableListOf<Source>()
    fun encode(input: FloatArray) = encoder.encode(VoiceReference(input, CleanSpeech.RATE), false) {}
    CloneWordCheck(root, active).use { reader ->
      for ((index, sample) in samples.withIndex()) {
        poll()
        try {
          val input = sample.audio()
          val heard = reader.read(VoiceCloneDsp.resample(input, CleanSpeech.RATE, 16000, poll))
          poll()
          if (heard != null && heard.split(Regex("\\s+")).count { w -> w.any { it.isLetter() } } >= 2) {
            val encoded = if (sample.length == 32 * CleanSpeech.RATE) {
              val half = input.size / 2
              val first = encode(input.copyOfRange(0, half))
              val second = encode(input.copyOfRange(half, input.size))
              require(CloneTrials.cosine(first.speaker, second.speaker) >= 0.45)
              first.copy(speaker = FloatArray(192) { (first.speaker[it] + second.speaker[it]) * 0.5f })
            } else encode(input)
            require(encoded.speaker.any { it != 0f })
            sources.add(Source(encoded, sample))
          }
        } catch (_: IllegalArgumentException) {
          poll()
        }
        progress(25 + (index + 1) * 15 / samples.size)
      }
    }
    require(sources.isNotEmpty())
    return sources
  }
}
