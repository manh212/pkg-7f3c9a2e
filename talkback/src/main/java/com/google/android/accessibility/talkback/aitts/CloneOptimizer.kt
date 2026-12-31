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
import vn.nghetruyen.app.audio.localtts.VoiceBalance
import vn.nghetruyen.app.audio.localtts.VoiceTone
import vn.nghetruyen.app.audio.localtts.CloneTrials
import vn.nghetruyen.app.audio.localtts.ClonedVoiceStore
import vn.nghetruyen.app.audio.localtts.EncodedVoice
import vn.nghetruyen.app.audio.localtts.LocalTtsCatalog
import vn.nghetruyen.app.audio.localtts.LocalTtsModel
import vn.nghetruyen.app.audio.localtts.VieNeuTurboRuntime
import vn.nghetruyen.app.audio.localtts.VieNeuVoiceEncoder
import vn.nghetruyen.app.audio.localtts.VoiceCloneDsp
import vn.nghetruyen.app.audio.localtts.VoiceReferenceDecoder
import vn.nghetruyen.app.audio.localtts.VoiceReferenceRange

internal object CloneOptimizer {
  private val busy = AtomicBoolean(false)
  data class Winner(val draftId: String, val preview: FloatArray, val similarity: Double, val label: String = "")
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
      val sortedSources = sources.sortedWith(
        compareByDescending<Source> { minOf(it.encoded.frames, VieNeuTurboRuntime.CUSTOM_REFERENCE_FRAME_LIMIT) }
          .thenByDescending { CloneTrials.cosine(target, it.encoded.speaker) }
      )
      val searchSources = buildList {
        sortedSources.firstOrNull { it.sample.mix in 0.4f..0.75f }?.let(::add)
        sortedSources.firstOrNull { it.sample.mix == 1f && it !in this }?.let(::add)
        sortedSources.firstOrNull { it.sample.mix == 0f && it !in this }?.let(::add)
        for (candidate in sortedSources) {
          if (size >= 3) break
          if (candidate !in this) add(candidate)
        }
      }
      fun concat16k(clips: List<FloatArray>): FloatArray {
        val gap = 2400
        val total = clips.sumOf { it.size } + gap * (clips.size - 1)
        val out = FloatArray(total)
        var pos = 0
        for ((i, clip) in clips.withIndex()) {
          clip.copyInto(out, pos)
          pos += clip.size
          if (i < clips.lastIndex) pos += gap
        }
        return out
      }
      val synth = AiTtsSynthesizer(context)
      val rankedPair = try {
        CloneWordCheck(root, active).use { reader ->
          val levels = mutableMapOf<CloneTrials.Option, MutableList<Double>>()
          fun render(option: CloneTrials.Option, text: String, balance: VoiceBalance? = null, capture: ((FloatArray) -> Unit)? = null): FloatArray? {
            poll()
            val data = searchSources[option.source].encoded
            val id = ClonedVoiceStore.createDraft(context, target, data.codes, data.frames,
              model.upstreamRevision, data.selected, option.sampling, balance = balance)
            try {
              val clip = synth.synthesizeClip(text, id, model, null, captureDry = capture, isActive = active) ?: return null
              if (text.length == 1) {
                if (!CloneTrials.acceptable(clip.pcm, text)) return null
                return VoiceCloneDsp.resample(FloatArray(clip.pcm.size) { clip.pcm[it] / 32768f }, 48000, 16000, poll)
              }
              return verifiedSamples(clip.pcm, text, reader, active)
            } finally {
              try { synth.forgetVoice(id) } finally { ClonedVoiceStore.discardDraft(context, id) }
            }
          }
          val finalists = CloneTrials.selectTop(searchSources.size, active, { n ->
            progress(40 + (n - 40) * 50 / 59)
          }) { option, text ->
            val samples = render(option, text) ?: return@selectTop null
            VoiceBrightness.measure16k(samples)?.let { levels.getOrPut(option) { mutableListOf() }.add(it) }
            CloneTrials.cosine(target, encoder.identify(samples))
          }
          val references = mutableMapOf<Int, Double?>()
          val dryByOption = mutableMapOf<CloneTrials.Option, List<FloatArray>>()
          val prompts = CloneTrials.screening + CloneTrials.validation
          fun adjust(result: CloneTrials.Result, reference: Double?): CloneTrials.Result {
            val dry = mutableListOf<FloatArray>()
            for (text in prompts) {
              render(result.option, text) { dry.add(it.copyOf()) } ?: return result
            }
            if (dry.size != prompts.size) return result
            dryByOption[result.option] = dry
            val brightTarget = reference?.let { maxOf(it, -16.0) }
            val base = VoiceBalance.measure(dry, poll) ?: return result
            val variants = listOf(
              base.copy(tone = base.tone.copy(reductionDb = 0.0)),
              base.copy(brightness = (base.brightness + 0.4).coerceAtMost(1.55),
                tone = base.tone.copy(
                  presenceDb = (base.tone.presenceDb + 0.5).coerceAtMost(2.85),
                  reductionDb = 0.0)),
              base.copy(brightness = (base.brightness * 0.7).coerceAtLeast(0.25), tone = base.tone.copy(
                warmthDb = (base.tone.warmthDb + 0.45).coerceAtMost(2.6),
                presenceDb = (base.tone.presenceDb - 0.25).coerceAtLeast(0.55),
                reductionDb = 0.0)),
              base.copy(tone = base.tone.copy(
                thresholdDb = (base.tone.thresholdDb - 2.0).coerceAtLeast(-22.0),
                ratio = (base.tone.ratio + 0.45).coerceIn(2.6, 3.5),
                makeupDb = (base.tone.makeupDb + 0.9).coerceAtMost(5.2),
                reductionDb = 0.0)),
            )
            val candidates = mutableListOf<CloneTrials.Result>()
            for (setting in variants) {
              val scores = mutableListOf<Double>()
              val chunks = mutableListOf<FloatArray>()
              val bands = mutableListOf<Double>()
              for ((j, samples) in dry.withIndex()) {
                poll()
                val pcm = VieNeuClarity(setting.brightness, setting.tone).toPcm16(samples)
                val checked = verifiedSamples(pcm, prompts[j], reader, active) ?: break
                val score = CloneTrials.cosine(target, encoder.identify(checked))
                if (score !in -1.0..1.0) break
                scores.add(score)
                chunks.add(checked)
                VoiceBrightness.measure16k(checked)?.let { bands.add(it) }
              }
              if (scores.size == prompts.size) {
                val combined = if (chunks.size >= 2) {
                  CloneTrials.cosine(target, encoder.identify(concat16k(chunks)))
                } else {
                  scores.average()
                }
                val scored = if (combined.isFinite() && combined in -1.0..1.0) List(scores.size) { combined } else scores
                candidates.add(CloneTrials.measureBrightness(result.copy(scores = scored,
                  balance = setting, brightnessMatch = null), brightTarget, bands))
              }
            }
            return candidates.filter { it.mean >= result.mean - 0.025 }
              .maxByOrNull { it.rank + 0.06 * (it.brightnessMatch ?: 0.0) } ?: result
          }
          finalists.mapIndexed { index, result ->
            val source = result.option.source
            val reference = references.getOrPut(source) {
              val audio = searchSources[source].sample.audio()
              VoiceBrightness.measure16k(VoiceCloneDsp.resample(audio, CleanSpeech.RATE, 16000, poll))
            }
            val measured = CloneTrials.measureBrightness(result, reference, levels[result.option].orEmpty())
            val adjusted = adjust(measured, reference)
            val checks = listOf("i", "x", "Mở", "Đã bật", "Mở cài đặt").count { text ->
              render(adjusted.option, text, adjusted.balance) != null
            }
            progress(90 + (index + 1) * 9 / finalists.size)
            adjusted.copy(shortChecks = checks)
          }.sortedWith(CloneTrials.playbackOrder) to dryByOption
        }
      } finally {
        synth.close()
      }
      val ranked = rankedPair.first
      val leadDry = ranked.firstOrNull()?.let { rankedPair.second[it.option] }.orEmpty()
      if (ranked.isEmpty()) throw NoMatch()
      val lead = ranked.first()
      val baseBalance = (lead.balance ?: VoiceBalance(VoiceTone(), 0.7)).let {
        it.copy(tone = it.tone.copy(reductionDb = 0.0))
      }
      val transparentBalance = VoiceBalance(
        VoiceTone(
          warmthHz = baseBalance.tone.warmthHz,
          warmthDb = 0.0,
          presenceHz = baseBalance.tone.presenceHz,
          presenceDb = 0.0,
          sibilanceHz = baseBalance.tone.sibilanceHz,
          reductionDb = 0.0,
          thresholdDb = -12.0,
          ratio = 1.0,
          makeupDb = 0.0,
        ),
        0.0,
      )
      val distinctProfiles = listOf(
        "Gần giọng gốc nhất" to transparentBalance,
        "Cân bằng" to baseBalance,
        "Ấm và dày" to baseBalance.copy(
          brightness = (baseBalance.brightness * 0.75).coerceIn(0.45, 0.85),
          tone = baseBalance.tone.copy(
            warmthDb = (baseBalance.tone.warmthDb + 0.65).coerceIn(1.75, 2.55),
            presenceDb = baseBalance.tone.presenceDb.coerceIn(1.15, 1.85),
            reductionDb = 0.0)),
        "Sáng và rõ lời" to baseBalance.copy(
          brightness = (baseBalance.brightness + 0.55).coerceIn(1.15, 1.55),
          tone = baseBalance.tone.copy(
            warmthDb = baseBalance.tone.warmthDb.coerceIn(0.85, 1.45),
            presenceDb = (baseBalance.tone.presenceDb + 0.85).coerceIn(2.10, 3.00),
            reductionDb = 0.0)),
        "Nén chắc đều tiếng" to baseBalance.copy(
          tone = baseBalance.tone.copy(
            thresholdDb = (baseBalance.tone.thresholdDb - 2.0).coerceIn(-21.0, -14.5),
            ratio = (baseBalance.tone.ratio + 0.65).coerceIn(3.10, 3.70),
            makeupDb = (baseBalance.tone.makeupDb + 1.15).coerceIn(3.2, 5.5),
            reductionDb = 0.0)),
      )
      fun scoreProfile(profileBalance: VoiceBalance): Pair<Double, List<Double>> {
        if (leadDry.isEmpty()) return lead.mean to lead.scores
        val scores = mutableListOf<Double>()
        val chunks = mutableListOf<FloatArray>()
        for (clip in leadDry) {
          poll()
          val pcm = VieNeuClarity(profileBalance.brightness, profileBalance.tone).toPcm16(clip)
          val pcm16k = VoiceCloneDsp.resample(FloatArray(pcm.size) { pcm[it] / 32768f }, 48000, 16000, poll)
          val score = CloneTrials.cosine(target, encoder.identify(pcm16k))
          if (score in -1.0..1.0) {
            scores.add(score)
            chunks.add(pcm16k)
          }
        }
        if (scores.isEmpty()) return lead.mean to lead.scores
        val combined = if (chunks.size >= 2) {
          CloneTrials.cosine(target, encoder.identify(concat16k(chunks)))
        } else {
          scores.average()
        }
        val mean = if (combined.isFinite() && combined in -1.0..1.0) combined else scores.average()
        return mean to scores
      }
      val drafts = mutableListOf<String>()
      val previews = mutableMapOf<Int, FloatArray>()
      try {
        val winners = distinctProfiles.mapIndexed { index, (profileLabel, profileBalance) ->
          poll()
          if (!DeviceLicenseManager.isLicensed(context)) throw IOException()
          val source = searchSources[lead.option.source]
          val data = source.encoded
          val (profileMean, profileScores) = scoreProfile(profileBalance)
          val record = JSONObject()
            .put("version", 5)
            .put("profile", profileLabel)
            .put("brightness_match", lead.brightnessMatch ?: JSONObject.NULL)
            .put("position", index + 1)
            .put("metric", "vieneu-speaker-cosine")
            .put("segments_ms", JSONArray().apply {
              for ((a, b) in source.sample.intervals()) put(JSONArray().put(a).put(b))
            })
            .put("seconds", source.sample.seconds)
            .put("denoise", source.sample.mix > 0f)
            .put("denoise_mix", source.sample.mix.toDouble())
            .put("mean", profileMean)
            .put("rank", lead.rank)
            .put("scores", JSONArray(profileScores))
            .put("configurations", lead.attempts)
            .put("short_checks", lead.shortChecks)
          val id = ClonedVoiceStore.createDraft(context, target, data.codes, data.frames,
            model.upstreamRevision, data.selected, lead.option.sampling, record, profileBalance)
          drafts.add(id)
          Winner(id, previews.getOrPut(lead.option.source) { source.sample.audio() }, profileMean, profileLabel)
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
