package com.google.android.accessibility.talkback.aitts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import kotlin.math.sqrt
import org.json.JSONObject
import vn.nghetruyen.app.audio.localtts.SeaPhonemizer

class DongLaoTeacherRuntime(private val directory: File, private val maxThreads: Int, private val extraMemory: Boolean) : Closeable {
  private val config = JSONObject(File(directory, "config.json").readText())
  private val sessions = linkedMapOf<OrtSession, OrtSession.SessionOptions>()
  private var env: OrtEnvironment? = null
  private var prefix: OrtSession? = null
  private var backbone: OrtSession? = null
  private var fastBackbone: OrtSession? = null
  private var guide: OrtSession? = null
  private var decoder: OrtSession? = null
  private var ggufRuntime: DongLaoGgufRuntime? = null
  private var threads = maxThreads.coerceIn(1, 4)
  private var warmedVoice: String? = null
  private var calibrated = false
  private val testedThreads = mutableSetOf(threads)
  private var phonemizer = 0L
  private val heads = config.getInt("heads")
  private val headDim = config.getInt("head_dim")
  private val layers = config.getInt("layers")
  private val temperature = config.getDouble("temperature")
  private val noiseScale = sqrt(temperature)
  private val eosThreshold = config.getDouble("eos_threshold").toFloat()
  private val countdown = config.getInt("eos_countdown")
  private val states = config.optJSONArray("decoder_states")
  private val voiceFrames = config.getJSONObject("voice_frames")
  private val symbols: Map<String, Long>
  private val maxSymbolLength: Int
  private var bos = FloatArray(0)
  private var nullPrefix = FloatArray(0)
  private val pastNames = (0 until layers).flatMap { listOf("past_k_$it", "past_v_$it") }
  private var tunedVoice: String? = null
  private val voicePromptCache = HashMap<String, FloatArray>()
  private val staticTensors = ArrayList<OnnxTensor>()
  private var nullPrefixTensor: OnnxTensor? = null
  private var emptyPrefixTensor: OnnxTensor? = null
  private var emptyPastTensor: OnnxTensor? = null
  private var initialDecoderStates: List<OnnxTensor> = emptyList()
  private var cachedNullStep0: OrtSession.Result? = null

  init {
    val precision = config.getString("precision")
    require(config.getString("variant") == "teacher" && (precision == "int8-backbone-fp32-head-decoder" || precision == "gguf-q8_0"))
    require(layers == 24 && heads == 8 && headDim == 64 && config.getDouble("cfg") == 2.0)
    require(config.getInt("sample_rate") == 24000 && config.getInt("frame_size") == 1920)
    require(countdown == 2 && temperature.isFinite() && temperature > 0.0)
    val vocab = JSONObject(File(directory, "vocab.json").readText()).getJSONArray("symbols")
    symbols = (0 until vocab.length()).associate { vocab.getString(it) to it.toLong() }
    maxSymbolLength = symbols.keys.maxOfOrNull { it.length }?.coerceAtLeast(1) ?: 1
    try {
      check(SeaPhonemizer.ensureLoaded())
      phonemizer = SeaPhonemizer.open(File(directory, "sea_g2p.bin").absolutePath.toByteArray())
      check(phonemizer != 0L)
      val ggufFile = DongLaoGgufRuntime.findModelFile(directory)
      if (ggufFile != null && DongLaoGgufRuntime.ensureLoaded()) {
        ggufRuntime = runCatching { DongLaoGgufRuntime(ggufFile, maxThreads) }.getOrNull()
        if (ggufRuntime != null) {
          Log.i("DongLaoTeacher", "Loaded native GGUF Teacher backend: ${ggufFile.name}")
        }
      }
      if (ggufRuntime == null) {
        bos = readFloats(File(directory, "bos_latent.f32"), 64)
        nullPrefix = readFloats(File(directory, "null_prefix.f32"), 512)
        env = OrtEnvironment.getEnvironment()
        prefix = session("prefix.onnx", 1)
        backbone = session("backbone_int8.onnx", threads)
        guide = session("guided_head.onnx", 1)
        decoder = session("decoder_stream.onnx", if (maxThreads >= 6) 2 else 1)
        val zero = FloatArray(0)
        nullPrefixTensor = floatTensor(nullPrefix, 1, 1, 512).also { staticTensors.add(it) }
        emptyPrefixTensor = floatTensor(zero, 1, 0, 512).also { staticTensors.add(it) }
        emptyPastTensor = floatTensor(zero, 1, heads.toLong(), 0, headDim.toLong()).also { staticTensors.add(it) }
        val stateList = checkNotNull(states)
        val decoderInit = ArrayList<OnnxTensor>(stateList.length())
        for (i in 0 until stateList.length()) {
          val dims = stateList.getJSONArray(i)
          val c = dims.getInt(0)
          val n = dims.getInt(1)
          require(c in 1..4096 && n in 0..8192 && c.toLong() * n <= 8_000_000)
          decoderInit.add(floatTensor(FloatArray(c * n), 1, c.toLong(), n.toLong()).also { staticTensors.add(it) })
        }
        initialDecoderStates = decoderInit
      }
    } catch (e: Throwable) {
      close()
      throw e
    }
  }

  private fun ortEnv(): OrtEnvironment = checkNotNull(env)

  private fun session(name: String, threadCount: Int, fast: Boolean = false): OrtSession {
    val opts = OrtSession.SessionOptions()
    try {
      opts.setIntraOpNumThreads(threadCount)
      opts.setInterOpNumThreads(1)
      opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
      opts.addConfigEntry("session.intra_op.allow_spinning", "0")
      if (fast) opts.setSymbolicDimensionValue("prefix_frames", 0)
      return ortEnv().createSession(File(directory, name).absolutePath, opts).also { sessions[it] = opts }
    } catch (error: Throwable) {
      opts.close()
      throw error
    }
  }

  private fun release(session: OrtSession) {
    val options = sessions.remove(session)
    runCatching { session.close() }
    runCatching { options?.close() }
  }

  fun preparePrompt(context: android.content.Context, voice: String) {
    require(voice.matches(Regex("[a-z0-9-]{1,64}")))
    if (DongLaoVoices.custom(voice) && voice !in voicePromptCache) {
      val profile = DongLaoVoices.profile(context, voice)
      val values = profile.values
      tunedVoice = if (profile.tuned) voice else null
      voicePromptCache.keys.removeAll { DongLaoVoices.custom(it) && it != voice }
      voiceFrames.put(voice, values.size / 64)
      voicePromptCache[voice] = values
    }
    val frames = voiceFrames.getInt(voice)
    require(frames in 1..80)
    voicePrompt(voice, frames)
  }

  private fun voicePrompt(voice: String, frames: Int): FloatArray {
    return voicePromptCache.getOrPut(voice) {
      readFloats(File(directory, "voices/$voice.f32"), frames * 64)
    }
  }

  private fun nullStep0(): OrtSession.Result {
    cachedNullStep0?.let { return it }
    val result = floatTensor(bos, 1, 64).use { bosTensor ->
      branch(checkNotNull(nullPrefixTensor), bosTensor, null, checkNotNull(emptyPastTensor), false)
    }
    cachedNullStep0 = result
    return result
  }

  private fun calibrationInputs(check: BooleanSupplier, use: (List<Map<String, OnnxTensor>>) -> Unit) {
    val ids = phonemes("Cài đặt.")
    val voice = "bich-tinh"
    val frames = voiceFrames.getInt(voice)
    val prompt = voicePrompt(voice, frames)
    val random = Random(42L)
    val owned = mutableListOf<OnnxTensor>()
    var conditioned: OrtSession.Result? = null
    var unconditioned: OrtSession.Result? = null
    var unconditionedOwned = false
    val empty = checkNotNull(emptyPrefixTensor)
    val emptyPast = checkNotNull(emptyPastTensor)
    try {
      OnnxTensor.createTensor(ortEnv(), LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { tokens ->
        floatTensor(prompt, 1, frames.toLong(), 64).use { voiceTensor ->
          checkNotNull(prefix).run(mapOf("tokens" to tokens, "voice" to voiceTensor)).use { pre ->
            var x = bos
            for (index in 0 until 4) {
              active(check)
              floatTensor(x, 1, 64).use { xTensor ->
                val a = branch(if (index == 0) pre[0] as OnnxTensor else empty, xTensor, conditioned, emptyPast, false)
                conditioned?.close()
                conditioned = a
                active(check)
                val b = if (index == 0) {
                  nullStep0()
                } else {
                  branch(empty, xTensor, unconditioned, emptyPast, false)
                }
                if (unconditionedOwned) unconditioned?.close()
                unconditioned = b
                unconditionedOwned = index > 0
                floatTensor(FloatArray(64) { (random.nextGaussian() * noiseScale).toFloat() }, 1, 64).use { noise ->
                  checkNotNull(guide).run(mapOf("conditioned" to a[0] as OnnxTensor, "unconditioned" to b[0] as OnnxTensor, "noise" to noise)).use { out ->
                    x = read(out[0] as OnnxTensor)
                  }
                }
              }
            }
            val latent = floatTensor(x, 1, 64).also { owned.add(it) }
            fun copyInputs(result: OrtSession.Result): Map<String, OnnxTensor> {
              val feeds = mutableMapOf("prefix" to empty, "latent" to latent)
              pastNames.forEachIndexed { index, name ->
                val value = result[index + 1] as OnnxTensor
                feeds[name] = floatTensor(read(value), *value.info.shape).also { owned.add(it) }
              }
              return feeds
            }
            val feeds = listOf(copyInputs(checkNotNull(conditioned)), copyInputs(checkNotNull(unconditioned)))
            conditioned?.close()
            conditioned = null
            if (unconditionedOwned) unconditioned?.close()
            unconditioned = null
            unconditionedOwned = false
            use(feeds)
          }
        }
      }
    } finally {
      conditioned?.close()
      if (unconditionedOwned) unconditioned?.close()
      owned.asReversed().forEach { it.close() }
    }
  }

  fun attachTuning(context: Context, pack: String) {
    val engine = ggufRuntime ?: return
    runCatching {
      val prefs = context.getSharedPreferences("donglao_cpu", Context.MODE_PRIVATE)
      val checkpoint = DongLaoGgufRuntime.TuningCheckpoint(Build.FINGERPRINT, pack)
      engine.attachCheckpoint(checkpoint, prefs.getString("checkpoint", null)) { record ->
        prefs.edit().putString("checkpoint", record).apply()
      }
    }.onFailure { Log.w("DongLaoTeacher", "CPU checkpoint unavailable") }
  }

  private val tuning = DongLaoGgufRuntime.TuningSchedule()
  private val tuningTokens by lazy {
    val ids = phonemes("Cài đặt giọng nói.")
    IntArray(ids.size) { ids[it].toInt() }
  }

  fun tuneIfIdle(check: BooleanSupplier): Int {
    val engine = ggufRuntime ?: return 0
    if (tuning.finished) return 0
    if (!check.asBoolean) return tuning.delayAfter(DongLaoGgufRuntime.TuningSchedule.INTERRUPTED)
    val status = engine.tune(tuningTokens, check)
    if (status < 0) Log.w("DongLaoTeacher", "CPU validation failed, keeping validated settings")
    return tuning.delayAfter(status)
  }

  @Throws(InterruptedException::class)
  fun warmUp(voice: String, check: BooleanSupplier) {
    if (warmedVoice != voice) {
      synthesizeInternal("Xin chào.", voice, check, Consumer { }, true)
    }
    if (ggufRuntime != null || calibrated || !extraMemory) return
    active(check)
    calibrationInputs(check) { feeds ->
      fun measure(candidate: OrtSession): Pair<Long, List<FloatArray>> {
        active(check)
        val outputs = feeds.flatMap { inputs ->
          candidate.run(inputs).use { result ->
            (0..pastNames.size).map { read(result[it] as OnnxTensor) }
          }
        }
        val elapsed = LongArray(3)
        for (i in elapsed.indices) {
          active(check)
          val start = SystemClock.elapsedRealtimeNanos()
          for (inputs in feeds) {
            active(check)
            candidate.run(inputs).use { }
          }
          elapsed[i] = SystemClock.elapsedRealtimeNanos() - start
        }
        elapsed.sort()
        return elapsed[1] to outputs
      }
      fun same(a: List<FloatArray>, b: List<FloatArray>): Boolean =
        a.size == b.size && a.indices.all { n ->
          val x = a[n]
          val y = b[n]
          x.size == y.size && x.indices.all { i ->
            x[i].isFinite() && y[i].isFinite() &&
              kotlin.math.abs(x[i] - y[i]) <= 0.002f + 0.002f * kotlin.math.abs(x[i])
          }
        }
      val baseline = measure(checkNotNull(backbone))
      var best = baseline.first
      val reference = baseline.second
      val candidates = listOf(1, 2, 4, 6, 8).filter { it <= maxThreads && it !in testedThreads }
      for (count in candidates) {
        active(check)
        val candidate = try { session("backbone_int8.onnx", count) }
          catch (_: Exception) { testedThreads.add(count); continue }
        var keep = false
        try {
          val trial = measure(candidate)
          testedThreads.add(count)
          if (same(reference, trial.second) && trial.first < best * 0.95) {
            release(checkNotNull(backbone))
            backbone = candidate
            threads = count
            best = trial.first
            keep = true
          }
        } catch (_: ai.onnxruntime.OrtException) {
          testedThreads.add(count)
        } finally {
          if (!keep) release(candidate)
        }
      }
      active(check)
      val candidate = try { session("backbone_int8.onnx", threads, fast = true) }
        catch (_: Exception) { null }
      if (candidate != null) {
        var keep = false
        try {
          val trial = measure(candidate)
          if (same(reference, trial.second) && trial.first < best * 0.95) {
            fastBackbone = candidate
            keep = true
          }
        } catch (_: ai.onnxruntime.OrtException) {
        } finally {
          if (!keep) release(candidate)
        }
      }
      calibrated = true
      Log.i("DongLaoTeacher", "Calibrated CPU threads=$threads, specialized=${fastBackbone != null}")
    }
  }

  private fun floatTensor(values: FloatArray, vararg shape: Long): OnnxTensor =
    OnnxTensor.createTensor(ortEnv(), FloatBuffer.wrap(values), shape)

  private fun readFloats(file: File, size: Int): FloatArray {
    require(file.length() == size.toLong() * 4)
    val buffer = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    return FloatArray(size).also { buffer.get(it) }
  }

  private fun read(tensor: OnnxTensor): FloatArray {
    val buffer = tensor.floatBuffer
    buffer.rewind()
    return FloatArray(buffer.remaining()).also { buffer.get(it) }
  }

  private fun active(check: BooleanSupplier) {
    if (!check.asBoolean || Thread.currentThread().isInterrupted) throw InterruptedException()
  }

  private fun phonemes(text: String): LongArray {
    val prepared = prepareInputText(text)
    val normalized = SeaPhonemizer.normalize(phonemizer, prepared.toByteArray(Charsets.UTF_8)) ?: error("Normalization failed")
    val phones = SeaPhonemizer.phonemize(phonemizer, normalized)?.toString(Charsets.UTF_8) ?: error("Phonemization failed")
    return encodePhonemes(phones, symbols, maxSymbolLength).also { require(it.isNotEmpty()) }
  }

  private fun branch(prefixInput: OnnxTensor, latent: OnnxTensor, past: OrtSession.Result?, initial: OnnxTensor, incremental: Boolean): OrtSession.Result {
    val feeds = mutableMapOf("prefix" to prefixInput, "latent" to latent)
    pastNames.forEachIndexed { i, name -> feeds[name] = (past?.get(i + 1) as? OnnxTensor) ?: initial }
    val fast = if (incremental) fastBackbone else null
    if (fast != null) {
      try { return fast.run(feeds) } catch (_: ai.onnxruntime.OrtException) {
        fastBackbone = null
      }
    }
    return checkNotNull(backbone).run(feeds)
  }

  internal fun calibrate(
    reference: FloatArray,
    candidates: List<FloatArray>,
    guard: () -> Unit,
    active: BooleanSupplier,
  ): DongLaoPrompt {
    val engine = ggufRuntime ?: return DongLaoPrompt(candidates.first(), false)
    val ids = phonemes("Sáu giờ sáng, tiếng chuông điện thoại vang lên.")
    val tokens = IntArray(ids.size) { ids[it].toInt() }
    return DongLaoCalibration.choose(reference, candidates, guard) { index, prompt ->
      val output = DongLaoPcmOutput.forSpeech(24000)
      val samples = FloatArray(50 * 1920)
      var count = 0
      engine.synthesize(
        tokens, "trial-$index", prompt.values, prompt.values.size / 64, 50,
        prompt.temperature(temperature.toFloat()), prompt.guidance, true,
        eosThreshold, countdown, HOLDBACK_SAMPLES, active,
      ) { block ->
        for (value in output.process(block, false)) samples[count++] = value / 32768f
      }
      samples.copyOf(count)
    }
  }

  fun backendName(): String = if (ggufRuntime != null) "GGUF" else "ONNX"

  @Throws(InterruptedException::class)
  fun synthesize(text: String, voice: String, check: BooleanSupplier, audio: Consumer<ShortArray>) {
    synthesizeInternal(text, voice, check, audio, false)
    if (ggufRuntime?.observeSpeech() == true) tuning.requestReview()
  }

  @Throws(InterruptedException::class)
  fun predict(text: String, voice: String, check: BooleanSupplier, audio: Consumer<ShortArray>) =
    synthesizeInternal(text, voice, check, audio, false)

  private fun synthesizeInternal(text: String, voice: String, check: BooleanSupplier, audio: Consumer<ShortArray>, warming: Boolean) {
    require(voice.matches(Regex("[a-z0-9-]{1,64}")))
    active(check)
    val ids = phonemes(text)
    val frames = voiceFrames.getInt(voice)
    require(frames in 1..80)
    val prompt = voicePrompt(voice, frames)
    val nativeGguf = ggufRuntime
    if (nativeGguf != null) {
      if (voice != warmedVoice) warmedVoice = null
      val intIds = IntArray(ids.size) { ids[it].toInt() }
      nativeGguf.synthesize(
        tokens = intIds,
        voiceId = voice,
        voicePrompt = prompt,
        voiceFrames = frames,
        maxFrames = if (warming) 2 else 375,
        temperature = if (voice == tunedVoice) .45f else temperature.toFloat(),
        guidance = if (voice == tunedVoice) 1.7f else 2f,
        trial = false,
        eosThreshold = eosThreshold,
        eosCountdown = countdown,
        holdbackSamples = HOLDBACK_SAMPLES,
        check = check,
        audio = audio,
      )
      warmedVoice = voice
      return
    }
    val random = Random()
    val pending = ArrayList<FloatArray>(4)
    var condPast: OrtSession.Result? = null
    var nullPast: OrtSession.Result? = null
    var nullPastOwned = false
    var decoderPast: OrtSession.Result? = null
    var tail = ShortArray(0)
    var remaining = -1
    var generated = 0
    val emptyPre = checkNotNull(emptyPrefixTensor)
    val emptyPast = checkNotNull(emptyPastTensor)
    val decoderInit = initialDecoderStates
    val decoderSession = checkNotNull(decoder)
    val prefixSession = checkNotNull(prefix)
    val guideSession = checkNotNull(guide)
    val decoderWorker = DongLaoDecodePipeline(check, { flat ->
      active(check)
      val count = flat.size / 64
      val feeds = mutableMapOf<String, OnnxTensor>()
      val stateCount = checkNotNull(states).length()
      for (i in 0 until stateCount) {
        feeds["state_$i"] = (decoderPast?.get(i + 1) as? OnnxTensor) ?: decoderInit[i]
      }
      floatTensor(flat, 1, count.toLong(), 64).use { latents ->
        feeds["latents"] = latents
        val next = decoderSession.run(feeds)
        decoderPast?.close()
        decoderPast = next
        val wave = read(next[0] as OnnxTensor)
        require(wave.size == count * 1920 && wave.all { it.isFinite() })
        val samples = ShortArray(wave.size) { i ->
          (wave[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        val combined = tail + samples
        val emitCount = (combined.size - HOLDBACK_SAMPLES).coerceAtLeast(0)
        tail = combined.copyOfRange(emitCount, combined.size)
        if (emitCount > 0) {
          active(check)
          audio.accept(combined.copyOfRange(0, emitCount))
        }
      }
    }, {
      val n = tail.size
      for (i in 0 until n) tail[i] = (tail[i] * (n - i - 1f) / n).toInt().toShort()
      if (n > 0) {
        active(check)
        audio.accept(tail)
      }
    }, {
      decoderPast?.close()
    })
    fun emit() {
      if (pending.isEmpty()) return
      val flat = FloatArray(pending.size * 64)
      pending.forEachIndexed { i, frame -> frame.copyInto(flat, i * 64) }
      decoderWorker.submit(flat)
      pending.clear()
    }
    try {
      OnnxTensor.createTensor(ortEnv(), LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { tokens ->
        floatTensor(prompt, 1, frames.toLong(), 64).use { voiceTensor ->
          prefixSession.run(mapOf("tokens" to tokens, "voice" to voiceTensor)).use { pre ->
            var x = bos
            for (index in 0 until (if (warming) 2 else 375)) {
              active(check)
              val noise = FloatArray(64) { (random.nextGaussian() * noiseScale).toFloat() }
              floatTensor(x, 1, 64).use { lat ->
                val nextCond = branch(if (index == 0) pre[0] as OnnxTensor else emptyPre, lat, condPast, emptyPast, index > 0)
                condPast?.close()
                condPast = nextCond
                active(check)
                val nextNull = if (index == 0) {
                  nullStep0()
                } else {
                  branch(emptyPre, lat, nullPast, emptyPast, true)
                }
                if (nullPastOwned) nullPast?.close()
                nullPast = nextNull
                nullPastOwned = index > 0
                floatTensor(noise, 1, 64).use { noiseTensor ->
                  guideSession.run(mapOf("conditioned" to nextCond[0] as OnnxTensor, "unconditioned" to nextNull[0] as OnnxTensor, "noise" to noiseTensor)).use { out ->
                    x = read(out[0] as OnnxTensor)
                    val eos = read(out[1] as OnnxTensor).single()
                    require(x.size == 64 && x.all { it.isFinite() } && eos.isFinite())
                    if (eos > eosThreshold && remaining < 0) remaining = countdown
                  }
                }
              }
              if (remaining > 0) remaining--
              if (remaining == 0 && !warming) break
              pending.add(x)
              generated++
              val batch = when {
                generated <= 4 -> 1
                generated <= 8 -> 2
                else -> 4
              }
              if (pending.size >= batch) emit()
            }
          }
        }
      }
      require(generated > 0 && (remaining == 0 || warming)) { "Incomplete synthesis" }
      emit()
      decoderWorker.complete()
      warmedVoice = voice
    } finally {
      decoderWorker.close()
      condPast?.close()
      if (nullPastOwned) nullPast?.close()
    }
  }

  override fun close() {
    runCatching { ggufRuntime?.close() }
    ggufRuntime = null
    runCatching { cachedNullStep0?.close() }
    cachedNullStep0 = null
    staticTensors.asReversed().forEach { runCatching { it.close() } }
    staticTensors.clear()
    nullPrefixTensor = null
    emptyPrefixTensor = null
    emptyPastTensor = null
    initialDecoderStates = emptyList()
    sessions.keys.toList().asReversed().forEach { release(it) }
    if (phonemizer != 0L) {
      SeaPhonemizer.close(phonemizer)
      phonemizer = 0L
    }
  }

  companion object {

    private val EMOTION_TAG = Regex("<\\|emotion_\\d+\\|>")
    private val PAUSE_PUNCT = Regex("[—–•·|]+")
    private val WHITESPACE = Regex("\\s+")

    internal fun prepareInputText(text: String): String {
      var cleaned = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC)
      cleaned = EMOTION_TAG.replace(cleaned, " ")
      cleaned = cleaned
        .replace('…', '.')
        .replace('“', '"')
        .replace('”', '"')
        .replace('‘', '\'')
        .replace('’', '\'')
      cleaned = PAUSE_PUNCT.replace(cleaned, ", ")
      cleaned = WHITESPACE.replace(cleaned, " ").trim()
      if (cleaned.isEmpty()) return "."
      return if (cleaned.last() in listOf('.', '!', '?', '"', '\'')) cleaned else "$cleaned."
    }

    internal fun encodePhonemes(
      phones: String,
      symbols: Map<String, Long>,
      maxSymbolLength: Int,
    ): LongArray {
      val clean = WHITESPACE.replace(
        java.text.Normalizer.normalize(phones, java.text.Normalizer.Form.NFC),
        " ",
      ).trim()
      val out = ArrayList<Long>(clean.length)
      var i = 0
      while (i < clean.length) {
        var matched: Long? = null
        var step = 1
        val maxLen = minOf(maxSymbolLength, clean.length - i)
        for (len in maxLen downTo 1) {
          val id = symbols[clean.substring(i, i + len)]
          if (id != null) {
            matched = id
            step = len
            break
          }
        }
        if (matched == null) {
          val fallback = when (clean[i]) {
            ';', ':', '—', '–' -> symbols[","]
            '…' -> symbols["."]
            else -> null
          }
          if (fallback != null) matched = fallback
        }
        if (matched != null) out.add(matched)
        i += step
      }
      return out.toLongArray()
    }
  
    private const val HOLDBACK_SAMPLES = 360
  }
}
