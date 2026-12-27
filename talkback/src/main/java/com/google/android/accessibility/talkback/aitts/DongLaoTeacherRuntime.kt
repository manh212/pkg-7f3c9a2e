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
import java.util.Random
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import kotlin.math.sqrt
import org.json.JSONObject
import vn.nghetruyen.app.audio.localtts.SeaPhonemizer

class DongLaoTeacherRuntime(private val directory: File) : Closeable {
  private val env = OrtEnvironment.getEnvironment()
  private val config = JSONObject(File(directory, "config.json").readText())
  private val sessions = mutableListOf<OrtSession>()
  private val prefix: OrtSession
  private val backbone: OrtSession
  private val guide: OrtSession
  private val decoder: OrtSession
  private var phonemizer = 0L
  private val heads = config.getInt("heads")
  private val headDim = config.getInt("head_dim")
  private val layers = config.getInt("layers")
  private val temperature = config.getDouble("temperature")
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
      prefix = session("prefix.onnx")
      backbone = session("backbone_int8.onnx")
      guide = session("guided_head.onnx")
      decoder = session("decoder_stream.onnx")
    } catch (e: Throwable) {
      close()
      throw e
    }
  }

  private fun session(name: String): OrtSession = OrtSession.SessionOptions().use { opts ->
    opts.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
    opts.setInterOpNumThreads(1)
    opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    env.createSession(File(directory, name).absolutePath, opts).also { sessions.add(it) }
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

  private fun branch(prefixInput: OnnxTensor, latent: OnnxTensor, past: OrtSession.Result?, initial: OnnxTensor): OrtSession.Result {
    val feeds = mutableMapOf("prefix" to prefixInput, "latent" to latent)
    pastNames.forEachIndexed { i, name -> feeds[name] = (past?.get(i + 1) as? OnnxTensor) ?: initial }
    return backbone.run(feeds)
  }

  fun synthesize(text: String, voice: String, check: BooleanSupplier, audio: Consumer<ShortArray>) {
    require(voice.matches(Regex("[a-z0-9-]{1,64}")))
    active(check)
    val ids = phonemes(text)
    val frames = voiceFrames.getInt(voice)
    require(frames in 1..80)
    val prompt = readFloats(File(directory, "voices/$voice.f32"), frames * 64)
    val random = Random(42L)
    val zero = FloatArray(0)
    val pending = ArrayList<FloatArray>(4)
    val initialDecoderStates = ArrayList<OnnxTensor>()
    var condPast: OrtSession.Result? = null
    var nullPast: OrtSession.Result? = null
    var decoderPast: OrtSession.Result? = null
    var first = true
    var last: ShortArray? = null
    var remaining = -1
    var generated = 0
    fun emit(final: Boolean = false) {
      if (pending.isNotEmpty()) {
        val count = pending.size
        val flat = FloatArray(count * 64)
        pending.forEachIndexed { i, frame -> frame.copyInto(flat, i * 64) }
        val feeds = mutableMapOf<String, OnnxTensor>()
        for (i in 0 until states.length()) feeds["state_$i"] = (decoderPast?.get(i+1) as? OnnxTensor) ?: initialDecoderStates[i]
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
          last?.let { active(check); audio.accept(it) }
          last = samples
        }
        pending.clear()
      }
      if (final) {
        last?.let { samples ->
          val n = minOf(samples.size, 960)
          for (i in 0 until n) samples[samples.size - n + i] = (samples[samples.size - n + i] * (n - i - 1f) / n).toInt().toShort()
          active(check)
          audio.accept(samples)
        }
        last = null
      }
    }
    try {
      for (i in 0 until states.length()) {
        val dims = states.getJSONArray(i)
        val c = dims.getInt(0)
        val n = dims.getInt(1)
        require(c in 1..4096 && n in 0..8192 && c.toLong()*n <= 8_000_000)
        initialDecoderStates.add(floatTensor(FloatArray(c*n), 1, c.toLong(), n.toLong()))
      }
      OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { tokens ->
        floatTensor(prompt, 1, frames.toLong(), 64).use { voiceTensor ->
          prefix.run(mapOf("tokens" to tokens, "voice" to voiceTensor)).use { pre ->
            floatTensor(nullPrefix, 1, 1, 512).use { nullPre ->
              floatTensor(zero, 1, 0, 512).use { emptyPre ->
                floatTensor(zero, 1, heads.toLong(), 0, headDim.toLong()).use { emptyPast ->
                  var x = bos
                  for (index in 0 until 375) {
                    active(check)
                    val noise = FloatArray(64) { (random.nextGaussian() * sqrt(temperature)).toFloat() }
                    floatTensor(x, 1, 64).use { lat ->
                      val nextCond = branch(if (index == 0) pre[0] as OnnxTensor else emptyPre, lat, condPast, emptyPast)
                      condPast?.close()
                      condPast = nextCond
                      active(check)
                      val nextNull = branch(if (index == 0) nullPre else emptyPre, lat, nullPast, emptyPast)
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
                    if (remaining == 0) break
                    pending.add(x)
                    generated++
                    if (pending.size >= (if (generated <= 4) 2 else 4)) emit()
                  }
                }
              }
            }
          }
        }
      }
      require(generated > 0 && remaining == 0) { "Incomplete synthesis" }
      emit(true)
    } finally {
      condPast?.close()
      nullPast?.close()
      decoderPast?.close()
      initialDecoderStates.forEach { it.close() }
    }
  }

  override fun close() {
    sessions.asReversed().forEach { runCatching { it.close() } }
    sessions.clear()
    if (phonemizer != 0L) {
      SeaPhonemizer.close(phonemizer)
      phonemizer = 0L
    }
  }
}
