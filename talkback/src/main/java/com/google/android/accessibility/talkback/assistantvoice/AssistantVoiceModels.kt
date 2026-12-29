package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import com.google.android.accessibility.talkback.actor.gemini.local.DownloadProgress
import com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader
import com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class AssistantVoiceModels private constructor(context: Context) {
  enum class Part(
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
  ) {
    MODEL(
      "kokoro_vi.onnx",
      "https://vps.meridian.local/api/v1/assets/blob/da191277f58633649a9c0d2ae8012e80ef57ea8e2a56e30323c0f7df1ca29087",
      325_731_953L,
      "da191277f58633649a9c0d2ae8012e80ef57ea8e2a56e30323c0f7df1ca29087",
    ),
    G2P_DICT(
      "sea_g2p.bin",
      "https://vps.meridian.local/api/v1/assets/blob/4346e690d0711ebc5231e7a42c5c88aaf6e40377e894b4617c018fd81c6f4096",
      62_829_820L,
      "4346e690d0711ebc5231e7a42c5c88aaf6e40377e894b4617c018fd81c6f4096",
    ),
  }

  sealed interface State {
    data object Idle : State

    data class Downloading(val bytes: Long) : State

    data class Failed(val failure: ModelFiles.Failure) : State
  }

  private val appContext = context.applicationContext
  val directory = File(appContext.noBackupFilesDir, "assistant_voice")

  init {
    migrateLegacyDirectory()
    com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(appContext)
  }

  private fun migrateLegacyDirectory() {
    val legacy = File(appContext.filesDir, "assistant_voice")
    if (!legacy.isDirectory) return
    if (!directory.exists()) {
      directory.parentFile?.mkdirs()
      if (legacy.renameTo(directory)) return
    }
    directory.mkdirs()
    legacy.listFiles()?.forEach { child ->
      val dest = File(directory, child.name)
      if (!dest.exists()) {
        child.renameTo(dest)
      }
    }
    if (legacy.listFiles().isNullOrEmpty()) {
      legacy.delete()
    }
  }
  private val main = Handler(Looper.getMainLooper())
  private val worker =
    Executors.newSingleThreadExecutor {
      Thread(it, "assistant-voice-model").apply { isDaemon = true }
    }
  private val listeners = CopyOnWriteArraySet<() -> Unit>()
  private val cancelled = AtomicBoolean(false)
  private val activeDownloader = AtomicReference<ModelDownloader?>(null)

  @Volatile
  var state: State = State.Idle
    private set

  fun addListener(listener: () -> Unit) {
    listeners.add(listener)
  }

  fun removeListener(listener: () -> Unit) {
    listeners.remove(listener)
  }

  fun file(part: Part): File = File(directory, part.fileName)

  fun isDeviceSupported(): Boolean = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }

  fun isInstalled(): Boolean =
    isDeviceSupported() && Part.entries.all { file(it).length() == it.sizeBytes }

  @Synchronized
  fun startDownload(useForegroundService: Boolean = true) {
    com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(appContext)
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(appContext)) {
      setState(State.Failed(ModelFiles.Failure.HTTP))
      return
    }
    if (!isDeviceSupported() || state is State.Downloading) return
    if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
      setState(State.Failed(ModelFiles.Failure.STORAGE))
      return
    }
    val remaining =
      Part.entries
        .filter { file(it).length() != it.sizeBytes }
        .sumOf { (it.sizeBytes - ModelFiles.partFile(file(it)).length()).coerceAtLeast(0L) }
    val availableBytes =
      runCatching { StatFs(directory.path).availableBytes }.getOrElse {
        setState(State.Failed(ModelFiles.Failure.STORAGE))
        return
      }
    if (availableBytes < remaining + remaining / 10) {
      setState(State.Failed(ModelFiles.Failure.LOW_SPACE))
      return
    }
    cancelled.set(false)
    setState(State.Downloading(downloadedBytes()))
    if (useForegroundService) {
      AssistantVoiceDownloadService.start(appContext)
    }
    worker.execute {
      var failure: ModelFiles.Failure? = null
      try {
        for (part in Part.entries) {
          if (cancelled.get()) break
          if (file(part).length() == part.sizeBytes) continue
          var lastReport = SystemClock.elapsedRealtime()
          val base =
            Part.entries
              .filter { it != part }
              .sumOf { other ->
                if (file(other).length() == other.sizeBytes) other.sizeBytes
                else ModelFiles.partFile(file(other)).length()
              }
          val downloader = ModelDownloader()
          activeDownloader.set(downloader)
          val result =
            try {
              downloader.download(
                part.url,
                file(part),
                part.sizeBytes,
                part.sha256,
                onProgress = { bytes ->
                  val now = SystemClock.elapsedRealtime()
                  if (now - lastReport >= PROGRESS_INTERVAL_MS) {
                    lastReport = now
                    setState(State.Downloading(base + bytes))
                  }
                },
                isCancelled = { cancelled.get() },
              )
            } finally {
              activeDownloader.compareAndSet(downloader, null)
            }
          if (result is ModelDownloader.Result.Failed) {
            failure = result.failure
            break
          }
        }
      } catch (_: Throwable) {
        if (!cancelled.get()) {
          failure = ModelFiles.Failure.NETWORK
        }
      } finally {
        activeDownloader.set(null)
      }
      setState(if (failure != null) State.Failed(failure) else State.Idle)
      if (failure == null && !cancelled.get() && isInstalled()) {
        runCatching { AssistantGreetings.startBackgroundPrebake(appContext) }
      }
    }
  }

  fun cancelDownload() {
    cancelled.set(true)
    activeDownloader.get()?.cancel()
  }

  fun delete(onComplete: (() -> Unit)? = null) {
    cancelled.set(true)
    worker.execute {
      Part.entries.forEach {
        file(it).delete()
        ModelFiles.partFile(file(it)).delete()
      }
      setState(State.Idle)
      if (onComplete != null) {
        main.post(onComplete)
      }
    }
  }

  fun percent(state: State.Downloading): Int = DownloadProgress.percent(state.bytes, TOTAL_BYTES)

  private fun downloadedBytes(): Long =
    Part.entries.sumOf { part ->
      when {
        file(part).length() == part.sizeBytes -> part.sizeBytes
        else -> ModelFiles.partFile(file(part)).length()
      }
    }

  private fun setState(newState: State) {
    state = newState
    main.post { listeners.forEach { it() } }
  }

  companion object {
    val TOTAL_BYTES: Long = Part.entries.sumOf { it.sizeBytes }
    private const val PROGRESS_INTERVAL_MS = 500L

    @Volatile private var instance: AssistantVoiceModels? = null

    @JvmStatic
    fun get(context: Context): AssistantVoiceModels =
      instance
        ?: synchronized(this) {
          instance ?: AssistantVoiceModels(context).also { instance = it }
        }
  }
}
