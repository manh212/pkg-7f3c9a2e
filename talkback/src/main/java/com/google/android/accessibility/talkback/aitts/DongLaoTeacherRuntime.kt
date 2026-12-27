package com.google.android.accessibility.talkback.aitts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import android.os.SystemClock
import android.util.Log
import java.util.Random
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import kotlin.math.sqrt
import org.json.JSONObject
import vn.nghetruyen.app.audio.localtts.SeaPhonemizer

class DongLaoTeacherRuntime(private val directory: File, private val maxThreads: Int, private val extraMemory: Boolean) : Closeable {
  private val env = OrtEnvironment.getEnvironment()
  private val config = JSONObject(File(directory, "config.json").readText())
  private val sessions = linkedMapOf<OrtSession, OrtSession.SessionOptions>()
  private val prefix: OrtSession
  private var backbone: OrtSession
  private var fastBackbone: OrtSession? = null
  private var threads = maxThreads.coerceIn(1, 4)
  private var warmed = false
  private var calibrated = false
  private val testedThreads = mutableSetOf(threads)
  private val guide: OrtSession
  private val decoder: OrtSession
  private var phonemizer = 0L
  private val heads = config.getInt("heads")
  private val headDim = config.getInt("head_dim")
  private val layers = config.getInt("layers")
  private val temperature = config.getDouble("temperature")
  private val noiseScale = sqrt(temperature)
  private val eosThreshold = config.getDouble("eos_threshold").toFloat()
  private val countdown = config.getInt("eos_countdown")
  private val states = config.getJSONArray("decoder_states")
  private val voiceFrames = config.getJSONObject("voice_frames")
  private val symbols: Map<String, Long>
  private val bos = readFloats(File(directory, "bos_latent.f32"), 64)
  private val nullPrefix = readFloats(File(directory, "null_prefix.f32"), 512)
  private val pastNames = (0 until layers).flatMap { listOf("past_k_$it", "past_v_$it") }

  init {
    require(config.getString("variant") == "teacher" && config.getString("precision") == "int8-backbone-fp32-head-decoder")
    require(layers == 24 && heads == 8 && headDim == 64 && config.getDouble("cfg") == 2.0)
    require(config.getInt("sample_rate") == 24000 && config.getInt("frame_size") == 1920)
    require(countdown == 2 && temperature.isFinite() && temperature > 0.0)
    val vocab = JSONObject(File(directory, "vocab.json").readText()).getJSONArray("symbols")
    symbols = (0 until vocab.length()).associate { vocab.getString(it) to it.toLong() }
    try {
      check(SeaPhonemizer.ensureLoaded())
      phonemizer = SeaPhonemizer.open(File(directory, "sea_g2p.bin").absolutePath.toByteArray())
      check(phonemizer != 0L)
      prefix = session("prefix.onnx", 1)
      backbone = session("backbone_int8.onnx", threads)
      guide = session("guided_head.onnx", 1)
      decoder = session("decoder_stream.onnx", if (maxThreads >= 6) 2 else 1)
    } catch (e: Throwable) {
      close()
      throw e
    }
  }

  private fun session(name: String, threadCount: Int, fast: Boolean = false): OrtSession {
    val opts = OrtSession.SessionOptions()
    try {
      opts.setIntraOpNumThreads(threadCount)
      opts.setInterOpNumThreads(1)
      opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
      opts.addConfigEntry("session.intra_op.allow_spinning", "0")
      if (fast) opts.setSymbolicDimensionValue("prefix_frames", 0)
      return env.createSession(File(directory, name).absolutePath, opts).also { sessions[it] = opts }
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

  private fun calibrationInputs(check: BooleanSupplier, use: (List<Map<String, OnnxTensor>>) -> Unit) {
    val ids = phonemes("Cài đặt.")
    val voice = "bich-tinh"
    val frames = voiceFrames.getInt(voice)
    val prompt = readFloats(File(directory, "voices/$voice.f32"), frames * 64)
    val random = Random(42L)
    val zero = FloatArray(0)
    val owned = mutableListOf<OnnxTensor>()
    var conditioned: OrtSession.Result? = null
    var unconditioned: OrtSession.Result? = null
    try {
      OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { tokens ->
        floatTensor(prompt, 1, frames.toLong(), 64).use { voiceTensor ->
          prefix.run(mapOf("tokens" to tokens, "voice" to voiceTensor)).use { pre ->
            floatTensor(nullPrefix, 1, 1, 512).use { nullPre ->
              val empty = floatTensor(zero, 1, 0, 512).also { owned.add(it) }
              floatTensor(zero, 1, heads.toLong(), 0, headDim.toLong()).use { emptyPast ->
                var x = bos
                for (index in 0 until 4) {
                  active(check)
                  floatTensor(x, 1, 64).use { xTensor ->
                    val a = branch(if (index == 0) pre[0] as OnnxTensor else empty, xTensor, conditioned, emptyPast, false)
                    conditioned?.close()
                    conditioned = a
                    active(check)
                    val b = branch(if (index == 0) nullPre else empty, xTensor, unconditioned, emptyPast, false)
                    unconditioned?.close()
                    unconditioned = b
                    floatTensor(FloatArray(64) { (random.nextGaussian() * noiseScale).toFloat() }, 1, 64).use { noise ->
                      guide.run(mapOf("conditioned" to a[0] as OnnxTensor, "unconditioned" to b[0] as OnnxTensor, "noise" to noise)).use { out ->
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
                unconditioned?.close()
                unconditioned = null
                use(feeds)
              }
            }
          }
        }
      }
    } finally {
      conditioned?.close()
      unconditioned?.close()
      owned.asReversed().forEach { it.close() }
    }
  }

  @Throws(InterruptedException::class)
  fun warmUp(check: BooleanSupplier) {
    if (!warmed) {
      synthesizeInternal("Xin chào.", "bich-tinh", check, Consumer { }, true)
      warmed = true
    }
    if (calibrated || !extraMemory) return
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
      val baseline = measure(backbone)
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
            release(backbone)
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
    OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape)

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
    val prepared = text.trim().let { if (it.lastOrNull() in listOf('.', '!', '?', '…', '"', '\'')) it else "$it." }
    val normalized = SeaPhonemizer.normalize(phonemizer, prepared.toByteArray()) ?: error("Normalization failed")
    val phones = SeaPhonemizer.phonemize(phonemizer, normalized)?.toString(Charsets.UTF_8) ?: error("Phonemization failed")
    return phones.trim().replace(Regex("\\s+"), " ").mapNotNull { symbols[it.toString()] }.toLongArray().also { require(it.isNotEmpty()) }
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
    return backbone.run(feeds)
  }

  fun synthesize(text: String, voice: String, check: BooleanSupplier, audio: Consumer<ShortArray>) =
    synthesizeInternal(text, voice, check, audio, false)

  private fun synthesizeInternal(text: String, voice: String, check: BooleanSupplier, audio: Consumer<ShortArray>, warming: Boolean) {
    require(voice.matches(Regex("[a-z0-9-]{1,64}")))
    active(check)
    val ids = phonemes(text)
    val frames = voiceFrames.getInt(voice)
    require(frames in 1..80)
    val prompt = readFloats(File(directory, "voices/$voice.f32"), frames * 64)
    val random = Random()
    val zero = FloatArray(0)
    val pending = ArrayList<FloatArray>(4)
    val initialDecoderStates = ArrayList<OnnxTensor>()
    var condPast: OrtSession.Result? = null
    var nullPast: OrtSession.Result? = null
    var decoderPast: OrtSession.Result? = null
    var first = true
    var tail = ShortArray(0)
    var remaining = -1
    var generated = 0
    try {
      for (i in 0 until states.length()) {
        val dims = states.getJSONArray(i)
        val c = dims.getInt(0)
        val n = dims.getInt(1)
        require(c in 1..4096 && n in 0..8192 && c.toLong()*n <= 8_000_000)
        initialDecoderStates.add(floatTensor(FloatArray(c*n), 1, c.toLong(), n.toLong()))
      }
    } catch (error: Throwable) {
      initialDecoderStates.forEach { it.close() }
      throw error
    }
    val decoderWorker = DongLaoDecodePipeline(check, { flat ->
      active(check)
      val count = flat.size / 64
      val feeds = mutableMapOf<String, OnnxTensor>()
      for (i in 0 until states.length()) {
        feeds["state_$i"] = (decoderPast?.get(i+1) as? OnnxTensor) ?: initialDecoderStates[i]
      }
      floatTensor(flat, 1, count.toLong(), 64).use { latents ->
        feeds["latents"] = latents
        val next = decoder.run(feeds)
        decoderPast?.close()
        decoderPast = next
        val wave = read(next[0] as OnnxTensor)
        require(wave.size == count * 1920 && wave.all { it.isFinite() })
        val samples = ShortArray(wave.size) { i ->
          val fade = if (first && i < 480) i / 480f else 1f
          (wave[i].coerceIn(-1f, 1f) * 32767f * fade).toInt().toShort()
        }
        first = false
        val combined = tail + samples
        val emitCount = (combined.size - 960).coerceAtLeast(0)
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
      initialDecoderStates.forEach { it.close() }
    })
    fun emit() {
      if (pending.isEmpty()) return
      val flat = FloatArray(pending.size * 64)
      pending.forEachIndexed { i, frame -> frame.copyInto(flat, i * 64) }
      decoderWorker.submit(flat)
      pending.clear()
    }
    try {
      OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { tokens ->
        floatTensor(prompt, 1, frames.toLong(), 64).use { voiceTensor ->
          prefix.run(mapOf("tokens" to tokens, "voice" to voiceTensor)).use { pre ->
            floatTensor(nullPrefix, 1, 1, 512).use { nullPre ->
              floatTensor(zero, 1, 0, 512).use { emptyPre ->
                floatTensor(zero, 1, heads.toLong(), 0, headDim.toLong()).use { emptyPast ->
                  var x = bos
                  for (index in 0 until (if (warming) 2 else 375)) {
                    active(check)
                    val noise = FloatArray(64) { (random.nextGaussian() * noiseScale).toFloat() }
                    floatTensor(x, 1, 64).use { lat ->
                      val nextCond = branch(if (index == 0) pre[0] as OnnxTensor else emptyPre, lat, condPast, emptyPast, index > 0)
                      condPast?.close()
                      condPast = nextCond
                      active(check)
                      val nextNull = branch(if (index == 0) nullPre else emptyPre, lat, nullPast, emptyPast, index > 0)
                      nullPast?.close()
                      nullPast = nextNull
                      floatTensor(noise, 1, 64).use { noiseTensor ->
                        guide.run(mapOf("conditioned" to nextCond[0] as OnnxTensor, "unconditioned" to nextNull[0] as OnnxTensor, "noise" to noiseTensor)).use { out ->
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
                    if (pending.size >= (if (generated <= 2) 1 else 4)) emit()
                  }
                }
              }
            }
          }
        }
      }
      require(generated > 0 && (remaining == 0 || warming)) { "Incomplete synthesis" }
      emit()
      decoderWorker.complete()
      warmed = true
    } finally {
      decoderWorker.close()
      condPast?.close()
      nullPast?.close()
    }
  }

  override fun close() {
    sessions.keys.toList().asReversed().forEach { release(it) }
    if (phonemizer != 0L) {
      SeaPhonemizer.close(phonemizer)
      phonemizer = 0L
    }
  }
}

