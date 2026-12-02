package com.google.android.accessibility.talkback.dictation

import android.app.Service
import android.content.Intent
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.util.Log
import com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles
import com.google.android.libraries.assistant.soda.Soda
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SodaService : Service() {
  private val worker = Executors.newSingleThreadExecutor { Thread(it, "soda-recognizer") }
  private val feature = lazy {
    FeaturePlugins.newEngine(
      this, FeaturePlugins.DICTATION, FeaturePlugins.SODA_CLASS, OfflineSodaPlugin::class.java,
      arrayOf(File::class.java), cacheDir,
    )
  }
  private var punctuator: VietnamesePunctuator? = null
  private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
    if (message.what == RECOGNIZE) {
      val reply = message.replyTo
      val audio = message.data.getParcelable<ParcelFileDescriptor>(AUDIO)
      val id = message.arg1
      if (reply != null && audio != null) worker.execute { recognize(id, audio, reply) }
      else audio?.close()
    }
    true
  })

  override fun onBind(intent: Intent): IBinder = messenger.binder

  override fun onDestroy() {
    worker.shutdownNow()
    if (feature.isInitialized()) runCatching { feature.value?.close() }
    try {
      punctuator?.close()
    } catch (_: Throwable) {
    }
    punctuator = null
    super.onDestroy()
    Process.killProcess(Process.myPid())
  }

  private fun recordError(detail: String?) {
    try {
      val file = File(cacheDir, "soda-last-error.txt")
      if (detail == null) file.delete() else file.writeText(detail.take(512))
    } catch (_: IOException) {
    }
  }

  private fun reportStage(reply: Messenger, id: Int, stage: String) {
    try {
      reply.send(Message.obtain(null, STAGE).apply {
        arg1 = id
        data = Bundle().apply { putString(STAGE_NAME, stage) }
      })
    } catch (_: RemoteException) {
    }
  }

  private fun ensureLibraryLoaded(models: SodaModels) {
    if (libraryLoaded) return
    if (models.library.inputStream().use(ModelFiles::sha256) != SodaModels.LIBRARY_HASH) {
      throw IOException("SODA engine verification failed")
    }
    System.load(models.library.absolutePath)
    libraryLoaded = true
  }

  private fun pushAudio(
    native: Soda,
    buffer: ByteBuffer,
    length: Int,
    stopped: CountDownLatch,
  ) {
    for (attempt in 0 until ADD_AUDIO_RETRIES) {
      if (Thread.currentThread().isInterrupted) throw InterruptedException()
      if (native.addAudio(buffer, length)) return
      if (stopped.count == 0L) throw IOException("SODA stopped before accepting audio")
      Thread.sleep(ADD_AUDIO_BACKOFF_MS)
    }
    throw IOException("SODA rejected audio")
  }

  private fun recognize(id: Int, audio: ParcelFileDescriptor, reply: Messenger) {
    val models = SodaModels.get(this)
    if (models.isEngineInstalled()) {
      feature.value?.let { plugin ->
        val files = SodaEngineFiles(
          models.library, SodaModels.LIBRARY_HASH, models.languagePack,
          models.punctuationModel.takeIf { models.isPunctuationInstalled() },
          models.punctuationVocab.takeIf { models.isPunctuationInstalled() },
          AudioCapture.MAX_SECONDS,
        )
        plugin.recognize(files, id, audio, reply)
        return
      }
    }
    val failure = AtomicBoolean(false)
    val started = CountDownLatch(1)
    val stopped = CountDownLatch(1)
    val events = AtomicInteger(0)
    val text = SodaTranscript()
    var engine: Soda? = null
    var errorDetail: String? = null
    var stage = "start"
    fun setStage(next: String) {
      stage = next
      reportStage(reply, id, next)
    }

    val answer = try {
      val models = SodaModels.get(this)
      if (!models.isEngineInstalled()) throw IOException("SODA data unavailable")
      setStage("load")
      ensureLibraryLoaded(models)
      setStage("alloc")
      val native = Soda(
        onEvent = { data ->
          events.incrementAndGet()
          try {
            SodaWire.result(data)?.let(text::update)
          } catch (e: IOException) {
            failure.set(true)
            errorDetail = "${e.javaClass.simpleName}: ${e.message}"
            Log.w(TAG, "Invalid SODA event", e)
            stopped.countDown()
          }
        },
        onStopped = { stopped.countDown() },
        onStarted = { started.countDown() },
      )
      engine = native
      val modelPath = models.languagePack.absolutePath + "/"
      val cache = File(cacheDir, "soda-runtime").apply { mkdirs() }
      setStage("init")
      SodaWire.requireSuccess(
        native.initialize(SodaWire.coreConfig(modelPath, cache.absolutePath + "/", Build.MODEL.orEmpty()))
      )
      setStage("capture_start")
      SodaWire.requireSuccess(native.start(SodaWire.captureConfig()))
      val gotStart = started.await(START_WAIT_MS, TimeUnit.MILLISECONDS)
      setStage(if (gotStart) "push" else "push_no_start_cb")
      val buffer = ByteBuffer.allocateDirect(CHUNK_BYTES)
      val bytes = ByteArray(CHUNK_BYTES)
      var carry = 0
      var total = 0L
      ParcelFileDescriptor.AutoCloseInputStream(audio).use { input ->
        while (true) {
          if (Thread.currentThread().isInterrupted) throw InterruptedException()
          val count = input.read(bytes, carry, bytes.size - carry)
          if (count < 0) break
          total += count
          if (total > AudioCapture.MAX_SECONDS * 32000L) throw IOException("Invalid PCM recording")
          val available = carry + count
          val send = available and 1.inv()
          if (send > 0) {
            buffer.clear()
            buffer.put(bytes, 0, send)
            buffer.flip()
            pushAudio(native, buffer, send, stopped)
          }
          carry = available - send
          if (carry == 1) bytes[0] = bytes[send]
        }
        if (carry != 0) throw IOException("Invalid PCM recording")
      }
      // Append short trailing silence so the streaming endpointer and punctuation model flush cleanly.
      val silence = ByteArray(CHUNK_BYTES)
      repeat(TRAILING_SILENCE_CHUNKS) {
        if (stopped.count > 0L) {
          buffer.clear()
          buffer.put(silence)
          buffer.flip()
          pushAudio(native, buffer, CHUNK_BYTES, stopped)
        }
      }
      // Signal MIC_END_OF_DATA in-order at the end of the audio stream (matching SodaAudioPusher).
      setStage("eof")
      if (stopped.count > 0L) {
        buffer.clear()
        buffer.flip()
        native.addAudio(buffer, 0)
      }
      if (!stopped.await(EOF_WAIT_SECONDS, TimeUnit.SECONDS)) {
        setStage("stop_capture")
        native.stop()
        if (!stopped.await(STOP_WAIT_SECONDS, TimeUnit.SECONDS)) {
          val partialOrFinal = text.value()
          if (partialOrFinal.isNotEmpty()) {
            Log.w(TAG, "SODA stop timed out with text ready (events=${events.get()})")
          } else {
            throw IOException("SODA finalization timed out (bytes=$total, events=${events.get()})")
          }
        }
      }
      if (failure.get()) throw IOException("SODA result decoding failed")
      val raw = text.value()
      val formatted =
        if (raw.isNotBlank() && models.isPunctuationInstalled()) {
          setStage("punctuate")
          try {
            val active =
              punctuator
                ?: VietnamesePunctuator(models.punctuationModel, models.punctuationVocab).also {
                  punctuator = it
                }
            active.punctuate(raw)
          } catch (e: Throwable) {
            Log.w(TAG, "Vietnamese punctuation failed, using raw transcript", e)
            raw
          }
        } else {
          raw
        }
      setStage("done")
      recordError(null)
      formatted
    } catch (e: Throwable) {
      errorDetail = "${e.javaClass.simpleName}: ${e.message}"
      recordError("$stage: $errorDetail")
      Log.w(TAG, "SODA recognition failed at stage=$stage", e)
      null
    } finally {
      audio.close()
    }

    // Send the recognition result before native teardown so a slow/blocked nativeDelete
    // cannot stall the client waiting for a reply.
    try {
      reply.send(Message.obtain(null, RESULT).apply {
        arg1 = id
        data = Bundle().apply {
          putString(TEXT, answer)
          putString(STAGE_NAME, stage)
          if (errorDetail != null) putString(ERROR, errorDetail)
        }
      })
    } catch (e: RemoteException) {
      Log.w(TAG, "SODA client disconnected", e)
    }

    try {
      engine?.close()
    } catch (e: Throwable) {
      Log.w(TAG, "SODA cleanup failed", e)
    }
  }

  companion object {
    private const val TAG = "SodaService"
    private const val CHUNK_BYTES = 3200
    private const val TRAILING_SILENCE_CHUNKS = 5
    private const val START_WAIT_MS = 2_000L
    private const val ADD_AUDIO_RETRIES = 20
    private const val ADD_AUDIO_BACKOFF_MS = 25L
    private const val EOF_WAIT_SECONDS = 2L
    private const val STOP_WAIT_SECONDS = 6L
    @Volatile private var libraryLoaded = false
    const val RECOGNIZE = 1
    const val RESULT = 2
    const val STAGE = 3
    const val AUDIO = "audio"
    const val TEXT = "text"
    const val ERROR = "error"
    const val STAGE_NAME = "stage"
  }
}

internal class SodaTranscript {
  private val committed = ArrayList<String>()
  private var partial = ""
  @Synchronized fun update(result: SodaWire.Result) {
    if (result.final) {
      if (result.text.isNotEmpty()) committed += result.text
      partial = ""
    } else {
      partial = result.text
    }
  }
  @Synchronized fun value(): String = (committed + partial).filter { it.isNotEmpty() }.joinToString(" ")
}
