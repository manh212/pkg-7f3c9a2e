package com.google.android.accessibility.talkback.dictation

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader
import com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

internal class SodaModels private constructor(context: Context) {
  sealed interface State {
    data object Idle : State
    data class Downloading(val percent: Int) : State
    data class Failed(val failure: ModelFiles.Failure) : State
  }

  val root = File(context.applicationContext.noBackupFilesDir, "soda-vi-3071")
  val directory = File(root, "installed")
  val library get() = File(directory, LIBRARY)
  val languagePack get() = File(directory, "SODAModels")
  val punctuationModel get() = File(directory, PUNCTUATION_MODEL_NAME)
  val punctuationVocab get() = File(directory, PUNCTUATION_VOCAB_NAME)
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor { Thread(it, "soda-download") }
  private val listeners = CopyOnWriteArraySet<() -> Unit>()
  private val cancelled = AtomicBoolean(false)
  private val downloader = ModelDownloader()
  @Volatile var state: State = State.Idle
    private set

  fun isEngineInstalled(): Boolean {
    val id = File(directory, "complete").readTextOrNull()
    return (id == LEGACY_INSTALL_ID || id == INSTALL_ID) &&
      library.length() == LIBRARY_BYTES &&
      File(languagePack, "metadata").length() == 2365L &&
      File(languagePack, "SODA_punctuation_model.tflite").length() == 872912L
  }

  fun isPunctuationInstalled(): Boolean =
    punctuationModel.length() == PUNCTUATION_MODEL_BYTES &&
      punctuationVocab.length() == PUNCTUATION_VOCAB_BYTES

  fun isInstalled(): Boolean =
    File(directory, "complete").readTextOrNull() == INSTALL_ID &&
      isEngineInstalled() &&
      isPunctuationInstalled()

  fun pendingDownloadBytes(): Long =
    if (isEngineInstalled() && !isPunctuationInstalled()) PUNCTUATION_DOWNLOAD_BYTES else DOWNLOAD_BYTES

  fun addListener(listener: () -> Unit) { listeners.add(listener) }
  fun removeListener(listener: () -> Unit) { listeners.remove(listener) }

  fun startDownload() {
    if (state is State.Downloading) return
    cancelled.set(false)
    update(State.Downloading(0))
    worker.execute {
      try {
        root.mkdirs()
        val engineReady = isEngineInstalled()
        val minSpace = if (engineReady) 220_000_000L else 480_000_000L
        if (StatFs(root.path).availableBytes < minSpace) {
          update(State.Failed(ModelFiles.Failure.LOW_SPACE))
          return@execute
        }

        val apk = File(root, "engine.apk")
        val model = File(root, "vi.crx")
        val punctModelTmp = File(root, "$PUNCTUATION_MODEL_NAME.dl")
        val punctVocabTmp = File(root, "$PUNCTUATION_VOCAB_NAME.dl")

        val plan = ArrayList<Pair<Artifact, File>>(4)
        if (!engineReady) {
          plan.add(ENGINE_ARTIFACTS[0] to apk)
          plan.add(ENGINE_ARTIFACTS[1] to model)
        }
        plan.add(PUNCTUATION_ARTIFACTS[0] to punctModelTmp)
        plan.add(PUNCTUATION_ARTIFACTS[1] to punctVocabTmp)

        val totalBytes = plan.sumOf { it.first.size }
        var completedBytes = 0L
        for ((artifact, target) in plan) {
          if (target.length() == artifact.size && target.inputStream().use(ModelFiles::sha256) == artifact.hash) {
            completedBytes += artifact.size
            update(State.Downloading((completedBytes * 95 / totalBytes).toInt().coerceIn(0, 95)))
            continue
          }
          var reported = 0L
          val base = completedBytes
          val result = downloader.download(
            artifact.url, target, artifact.size, artifact.hash,
            onProgress = { bytes ->
              val now = SystemClock.elapsedRealtime()
              if (now - reported >= 500) {
                reported = now
                update(State.Downloading(((base + bytes) * 95 / totalBytes).toInt().coerceIn(0, 95)))
              }
            },
            isCancelled = cancelled::get,
          )
          when (result) {
            is ModelDownloader.Result.Failed -> {
              update(State.Failed(result.failure))
              return@execute
            }
            ModelDownloader.Result.Cancelled -> {
              update(State.Idle)
              return@execute
            }
            ModelDownloader.Result.Done -> {
              completedBytes += artifact.size
            }
          }
        }

        update(State.Downloading(96))
        if (cancelled.get()) throw InterruptedException()

        if (engineReady) {
          moveFile(punctModelTmp, punctuationModel)
          moveFile(punctVocabTmp, punctuationVocab)
          if (!isPunctuationInstalled()) throw IOException("Punctuation model verification failed")
          File(directory, "complete").writeText(INSTALL_ID)
          update(State.Idle)
        } else {
          val staging = File(root, "staging")
          staging.deleteRecursively()
          staging.mkdirs()
          try {
            ZipFile(apk).use { zip ->
              val entry = zip.getEntry("lib/arm64-v8a/$LIBRARY") ?: throw IOException("Missing SODA engine")
              val output = File(staging, LIBRARY)
              zip.getInputStream(entry).use { input -> output.outputStream().use { input.copyTo(it) } }
              if (output.length() != LIBRARY_BYTES || output.inputStream().use(ModelFiles::sha256) != LIBRARY_HASH) {
                throw IOException("SODA engine verification failed")
              }
              if (!output.setReadOnly()) throw IOException("Cannot protect SODA engine")
            }
            extractModel(model, staging, cancelled::get)
            if (cancelled.get()) throw InterruptedException()
            moveFile(punctModelTmp, File(staging, PUNCTUATION_MODEL_NAME))
            moveFile(punctVocabTmp, File(staging, PUNCTUATION_VOCAB_NAME))
            File(staging, "complete").writeText(INSTALL_ID)
            directory.deleteRecursively()
            if (!staging.renameTo(directory)) throw IOException("Cannot install SODA data")
            apk.delete()
            model.delete()
            update(State.Idle)
          } finally {
            staging.deleteRecursively()
          }
        }
      } catch (_: InterruptedException) {
        update(State.Idle)
      } catch (_: IOException) {
        update(State.Failed(ModelFiles.Failure.STORAGE))
      } catch (_: SecurityException) {
        update(State.Failed(ModelFiles.Failure.STORAGE))
      }
    }
  }

  fun cancelDownload() {
    cancelled.set(true)
    downloader.cancel()
  }

  fun delete() {
    cancelDownload()
    worker.execute {
      root.deleteRecursively()
      update(State.Idle)
    }
  }

  private fun moveFile(source: File, destination: File) {
    destination.parentFile?.mkdirs()
    if (destination.exists() && !destination.delete()) {
      throw IOException("Cannot replace ${destination.name}")
    }
    if (!source.renameTo(destination)) {
      source.inputStream().use { input -> destination.outputStream().use { input.copyTo(it) } }
      source.delete()
    }
  }

  private fun update(next: State) {
    state = next
    main.post { listeners.forEach { it() } }
  }

  private fun File.readTextOrNull(): String? = try { if (isFile) readText() else null } catch (_: IOException) { null }

  companion object {
    const val LIBRARY = "libintegrated_shared_object.so"
    const val LIBRARY_BYTES = 33_995_120L
    const val LIBRARY_HASH = "663d680041624f87bfadc146686b3475781d2e1d84d5f8919df8a56ff097d3ab"
    const val PUNCTUATION_MODEL_NAME = "vibert-capu.int8.onnx"
    const val PUNCTUATION_MODEL_BYTES = 115_707_731L
    const val PUNCTUATION_MODEL_HASH = "67278b23502bbd744538e2bd9a6748b61cce171cfba6c671c2e2a46f892166fa"
    const val PUNCTUATION_VOCAB_NAME = "vibert-capu-vocab.txt"
    const val PUNCTUATION_VOCAB_BYTES = 254_703L
    const val PUNCTUATION_VOCAB_HASH = "b32ccb4ca8bee5eda7a0f55f7adebaa515be742c9f765151ffefcd29fcb542a1"
    const val LEGACY_INSTALL_ID = "pixelboard-1.3.6_soda-vi-1.3071.0"
    const val INSTALL_ID = "pixelboard-1.3.6_soda-vi-1.3071.0_capu-int8"
    const val ENGINE_DOWNLOAD_BYTES = 182_934_930L
    const val PUNCTUATION_DOWNLOAD_BYTES = PUNCTUATION_MODEL_BYTES + PUNCTUATION_VOCAB_BYTES
    const val DOWNLOAD_BYTES = ENGINE_DOWNLOAD_BYTES + PUNCTUATION_DOWNLOAD_BYTES

    private data class Artifact(val url: String, val size: Long, val hash: String)
    private val ENGINE_ARTIFACTS = listOf(
      Artifact(
        "https://vps.meridian.local/api/v1/assets/blob/862ff3a7c277f1e5d6cc2655793a78ad3bfa312e99ebbda60cada4bf918b5760",
        127_683_634,
        "862ff3a7c277f1e5d6cc2655793a78ad3bfa312e99ebbda60cada4bf918b5760",
      ),
      Artifact(
        "https://vps.meridian.local/api/v1/assets/blob/ea7f53a36184517025c598197fee6233ad4970a6965103f68b80a08b3e44fa74",
        55_251_296,
        "ea7f53a36184517025c598197fee6233ad4970a6965103f68b80a08b3e44fa74",
      ),
    )
    private val PUNCTUATION_ARTIFACTS = listOf(
      Artifact(
        "https://vps.meridian.local/api/v1/assets/blob/67278b23502bbd744538e2bd9a6748b61cce171cfba6c671c2e2a46f892166fa",
        PUNCTUATION_MODEL_BYTES,
        PUNCTUATION_MODEL_HASH,
      ),
      Artifact(
        "https://vps.meridian.local/api/v1/assets/blob/b32ccb4ca8bee5eda7a0f55f7adebaa515be742c9f765151ffefcd29fcb542a1",
        PUNCTUATION_VOCAB_BYTES,
        PUNCTUATION_VOCAB_HASH,
      ),
    )

    @Volatile private var instance: SodaModels? = null
    fun get(context: Context): SodaModels = instance ?: synchronized(this) {
      instance ?: SodaModels(context.applicationContext).also { instance = it }
    }
    fun supported(): Boolean = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_ABIS

    internal fun extractModel(archive: File, target: File, cancelled: () -> Boolean) {
      var total = 0L
      var count = 0
      openModelZip(archive, cancelled).use { zip ->
        while (true) {
          val entry = zip.nextEntry ?: break
          if (cancelled()) throw InterruptedException()
          if (entry.isDirectory || !entry.name.startsWith("SODAModels/")) {
            zip.closeEntry()
            continue
          }
          val file = File(target, entry.name).canonicalFile
          if (!file.path.startsWith(File(target, "SODAModels").canonicalPath + File.separator)) {
            throw IOException("Invalid SODA archive path")
          }
          if (++count > 40) throw IOException("Oversized SODA archive")
          file.parentFile?.mkdirs()
          file.outputStream().use { output ->
            val buffer = ByteArray(65536)
            var written = 0L
            while (true) {
              if (cancelled()) throw InterruptedException()
              val length = zip.read(buffer)
              if (length < 0) break
              written += length
              total += length
              if (written > 40_000_000L || total > 56_000_000L) throw IOException("Oversized SODA entry")
              output.write(buffer, 0, length)
            }
            if (written == 0L || (entry.size >= 0L && written != entry.size)) throw IOException("Truncated SODA model")
          }
          zip.closeEntry()
        }
      }
      if (count != 24 || total != 55_237_690L) throw IOException("Incomplete SODA model")
    }

    private fun openModelZip(archive: File, cancelled: () -> Boolean): ZipInputStream {
      val input = DataInputStream(BufferedInputStream(archive.inputStream()))
      try {
        input.mark(12)
        val signature = input.readInt()
        if (signature == 0x43723234) {
          if (Integer.reverseBytes(input.readInt()) != 3) throw IOException("Unsupported SODA component format")
          var header = Integer.reverseBytes(input.readInt())
          if (header !in 1..1_048_576) throw IOException("Invalid SODA component header")
          val buffer = ByteArray(8192)
          while (header > 0) {
            if (cancelled()) throw InterruptedException()
            val read = input.read(buffer, 0, minOf(header, buffer.size))
            if (read < 0) throw IOException("Truncated SODA component header")
            header -= read
          }
        } else {
          input.reset()
        }
        return ZipInputStream(input)
      } catch (failure: Exception) {
        input.close()
        throw failure
      }
    }
  }
}
