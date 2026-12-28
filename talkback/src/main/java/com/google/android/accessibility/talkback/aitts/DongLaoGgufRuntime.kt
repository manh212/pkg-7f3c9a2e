package com.google.android.accessibility.talkback.aitts

import java.io.Closeable
import java.io.File
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.zip.CRC32

internal class DongLaoGgufRuntime(modelFile: File, maxThreads: Int) : Closeable {
  interface StreamCallback {
    fun isActive(): Boolean
    fun onAudio(samples: ShortArray)
  }

  internal class Delivery(
    private val check: BooleanSupplier,
    private val audio: Consumer<ShortArray>,
    private val owner: Thread = Thread.currentThread(),
  ) : StreamCallback {
    override fun isActive(): Boolean =
      !owner.isInterrupted && !Thread.currentThread().isInterrupted && check.asBoolean

    override fun onAudio(samples: ShortArray) {
      if (!isActive()) throw InterruptedException()
      audio.accept(samples)
    }
  }

  internal class TuningSchedule {
    var finished = false
      private set
    private var interruptions = 0
    private var failed = false

    fun requestReview() {
      if (finished && !failed) {
        interruptions = 0
        finished = false
      }
    }

    fun delayAfter(status: Int): Int {
      if (finished) return 0
      when (status) {
        MORE -> {
          interruptions = 0
          return 120
        }
        INTERRUPTED -> {
          if (interruptions >= 4) return 0
          return 300 shl interruptions++
        }
        else -> {
          failed = status < 0
          finished = true
        }
      }
      return 0
    }

    companion object {
      const val INTERRUPTED = 1
      const val MORE = 2
    }
  }

  internal class TuningCheckpoint(device: String, pack: String) {
    private val identity = "gguf-cpu-v1\u0000$device\u0000$pack\u0000".toByteArray()

    fun encode(state: String): String {
      val checksum = CRC32()
      checksum.update(identity)
      checksum.update(state.toByteArray())
      return "${checksum.value}:$state"
    }

    fun decode(record: String?): String? {
      if (record == null || record.length > 8224) return null
      val state = record.substringAfter(':', "")
      return state.takeIf { it.isNotEmpty() && it.length <= 8192 && encode(it) == record }
    }
  }

  private var handle: Long
  private var lastState: String? = null
  private var persist: ((String) -> Unit)? = null

  init {
    check(ensureLoaded())
    handle = nativeCreate(modelFile.absolutePath, maxThreads.coerceIn(1, 8))
    check(handle != 0L)
  }

  @Throws(InterruptedException::class)
  fun synthesize(
    tokens: IntArray,
    voiceId: String,
    voicePrompt: FloatArray,
    voiceFrames: Int,
    maxFrames: Int,
    temperature: Float,
    guidance: Float,
    trial: Boolean,
    eosThreshold: Float,
    eosCountdown: Int,
    holdbackSamples: Int,
    check: BooleanSupplier,
    audio: Consumer<ShortArray>,
  ) {
    val activeHandle = handle
    check(activeHandle != 0L)
    val callback = Delivery(check, audio)
    val status = nativeSynthesize(
      activeHandle,
      tokens,
      voiceId,
      voicePrompt,
      voiceFrames,
      maxFrames,
      temperature,
      guidance,
      trial,
      eosThreshold,
      eosCountdown,
      holdbackSamples,
      callback,
    )
    if (status == 1) throw InterruptedException()
    require(status == 0) { "GGUF synthesis failed" }
  }

  fun attachCheckpoint(checkpoint: TuningCheckpoint, record: String?, save: (String) -> Unit) {
    check(handle != 0L)
    persist = { save(checkpoint.encode(it)) }
    val state = checkpoint.decode(record) ?: return
    if (nativeRestore(handle, state)) lastState = state
  }

  fun tune(tokens: IntArray, check: BooleanSupplier): Int {
    check(handle != 0L)
    val status = nativeTune(handle, tokens, check)
    val save = persist
    if (status >= 0 && save != null) {
      runCatching {
        val state = nativeCheckpoint(handle)
        if (state != null && state != lastState) {
          save(state)
          lastState = state
        }
      }
    }
    return status
  }

  fun observeSpeech(): Boolean = handle != 0L && nativeObserve(handle)

  private external fun nativeRestore(handle: Long, state: String): Boolean
  private external fun nativeCheckpoint(handle: Long): String?
  private external fun nativeObserve(handle: Long): Boolean
  private external fun nativeTune(handle: Long, tokens: IntArray, check: BooleanSupplier): Int

  override fun close() {
    val activeHandle = handle
    if (activeHandle != 0L) {
      handle = 0L
      nativeDestroy(activeHandle)
    }
  }

  private external fun nativeCreate(modelPath: String, maxThreads: Int): Long
  private external fun nativeDestroy(handle: Long)
  private external fun nativeSynthesize(
    handle: Long,
    tokens: IntArray,
    voiceId: String,
    voicePrompt: FloatArray,
    voiceFrames: Int,
    maxFrames: Int,
    temperature: Float,
    guidance: Float,
    trial: Boolean,
    eosThreshold: Float,
    eosCountdown: Int,
    holdbackSamples: Int,
    callback: StreamCallback,
  ): Int

  companion object {
    @JvmStatic private external fun nativeDiagnostics(): String

    @JvmStatic
    fun diagnostics(): String = if (loaded) nativeDiagnostics() + "\n" else ""

    @Volatile private var loadAttempted = false
    @Volatile private var loaded = false

    fun findModelFile(directory: File): File? {
      val candidates = listOf("teacher-q8_0.gguf", "teacher.gguf")
      return candidates.map { File(directory, it) }.firstOrNull { it.isFile && it.length() > 0L }
    }

    fun ensureLoaded(): Boolean {
      if (loaded) return true
      if (loadAttempted) return false
      synchronized(this) {
        if (loaded) return true
        if (loadAttempted) return false
        loadAttempted = true
        loaded = try {
          System.loadLibrary("donglao_teacher_jni")
          true
        } catch (_: Throwable) {
          false
        }
        return loaded
      }
    }
  }
}
