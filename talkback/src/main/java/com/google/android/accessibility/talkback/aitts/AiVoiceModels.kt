package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import com.google.android.accessibility.talkback.R
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Manages on-demand downloads of the FP32 16-step AI Voice ONNX models (`enc.onnx`, `cfm.onnx`,
 * `dec.onnx`) and the speaker-cloning ONNX model (`campplus.onnx`).
 *
 * No INT8 model is bundled or downloaded. Model files are fetched automatically when the user
 * selects the AI Voice engine (for TTS) or opens Voice Cloning (for `campplus.onnx`).
 *
 * Model weights attribution: tsdocode/trada-tts (CC BY-NC-SA 4.0) & 3D-Speaker CAM++ (Apache 2.0).
 */
object AiVoiceModels {
  private const val TAG = "AiVoiceModels"
  private const val BASE_URL = "https://huggingface.co/tsdocode/trada-tts/resolve/main/onnx/"

  enum class TtsPart(
    val fileName: String,
    val minBytes: Long,
    val maxBytes: Long,
    val expectedBytes: Long,
  ) {
    ENC("enc.onnx", 9_000_000L, 12_000_000L, 10_023_026L),
    CFM("cfm.onnx", 22_000_000L, 26_000_000L, 23_069_257L),
    DEC("dec.onnx", 5_000_000L, 8_000_000L, 6_186_771L),
  }

  private const val CLONE_FILE_NAME = "campplus.onnx"
  private const val CLONE_MIN_BYTES = 25_000_000L
  private const val CLONE_MAX_BYTES = 32_000_000L
  private const val CLONE_EXPECTED_BYTES = 28_303_423L

  sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val percent: Int) : DownloadState
    data object Ready : DownloadState
    data class Failed(val message: String) : DownloadState
  }

  private val main = Handler(Looper.getMainLooper())
  private val ttsExecutor =
    Executors.newSingleThreadExecutor { Thread(it, "ai-tts-fp32-dl").apply { isDaemon = true } }
  private val cloneExecutor =
    Executors.newSingleThreadExecutor { Thread(it, "ai-tts-clone-dl").apply { isDaemon = true } }

  private val ttsListeners = CopyOnWriteArraySet<(DownloadState) -> Unit>()
  private val cloneListeners = CopyOnWriteArraySet<(DownloadState) -> Unit>()

  @Volatile var ttsState: DownloadState = DownloadState.Idle
    private set

  @Volatile var cloneState: DownloadState = DownloadState.Idle
    private set

  private val ttsLock = Any()
  private val cloneLock = Any()

  fun ttsDir(context: Context): File = File(context.applicationContext.filesDir, "ai_tts_fp32")

  fun cloneDir(context: Context): File = File(context.applicationContext.filesDir, "ai_tts_clone")

  fun ttsFile(context: Context, part: TtsPart): File = File(ttsDir(context), part.fileName)

  fun cloneFile(context: Context): File = File(cloneDir(context), CLONE_FILE_NAME)

  fun isTtsPartValid(context: Context, part: TtsPart): Boolean {
    val f = ttsFile(context, part)
    val len = f.length()
    return f.isFile && len in part.minBytes..part.maxBytes
  }

  fun isTtsReady(context: Context): Boolean =
    TtsPart.entries.all { isTtsPartValid(context, it) }

  fun isCloneReady(context: Context): Boolean {
    val f = cloneFile(context)
    val len = f.length()
    return f.isFile && len in CLONE_MIN_BYTES..CLONE_MAX_BYTES
  }

  fun addTtsListener(listener: (DownloadState) -> Unit) {
    ttsListeners.add(listener)
  }

  fun removeTtsListener(listener: (DownloadState) -> Unit) {
    ttsListeners.remove(listener)
  }

  fun addCloneListener(listener: (DownloadState) -> Unit) {
    cloneListeners.add(listener)
  }

  fun removeCloneListener(listener: (DownloadState) -> Unit) {
    cloneListeners.remove(listener)
  }

  fun statusText(context: Context): String? {
    if (isTtsReady(context)) return null
    return when (val s = ttsState) {
      is DownloadState.Downloading -> context.getString(R.string.ai_tts_downloading_model, s.percent)
      is DownloadState.Failed -> context.getString(R.string.ai_tts_download_failed, s.message)
      else -> null
    }
  }

  /**
   * Automatically starts downloading the FP32 16-step TTS model files if not already present.
   * Safe to call repeatedly from any thread.
   */
  fun ensureTtsDownloading(context: Context) {
    val app = context.applicationContext
    if (isTtsReady(app)) {
      updateTtsState(DownloadState.Ready)
      return
    }
    synchronized(ttsLock) {
      if (ttsState is DownloadState.Downloading) return
      updateTtsState(DownloadState.Downloading(0))
    }
    ttsExecutor.execute {
      try {
        val dir = ttsDir(app)
        if (!dir.isDirectory && !dir.mkdirs()) {
          throw IOException("Không tạo được thư mục lưu dữ liệu giọng nói.")
        }
        val totalExpected = TtsPart.entries.sumOf { it.expectedBytes }
        var completedBytes = 0L
        for (part in TtsPart.entries) {
          if (isTtsPartValid(app, part)) {
            completedBytes += part.expectedBytes
            val pct = ((completedBytes * 100L) / totalExpected).toInt().coerceIn(0, 99)
            updateTtsState(DownloadState.Downloading(pct))
            continue
          }
          val baseDone = completedBytes
          downloadAtomic(
            urlString = BASE_URL + part.fileName + "?download=true",
            target = ttsFile(app, part),
            minBytes = part.minBytes,
            maxBytes = part.maxBytes,
          ) { downloadedInFile, _ ->
            val pct = (((baseDone + downloadedInFile) * 100L) / totalExpected).toInt().coerceIn(0, 99)
            updateTtsState(DownloadState.Downloading(pct))
          }
          completedBytes += part.expectedBytes
        }
        if (!isTtsReady(app)) {
          throw IOException("Dữ liệu giọng nói tải về chưa đầy đủ.")
        }
        updateTtsState(DownloadState.Ready)
      } catch (e: Exception) {
        LogUtils.e(TAG, e, "Failed to download voice data")
        updateTtsState(DownloadState.Failed(safeErrorMessage(e)))
      }
    }
  }

  /**
   * Automatically starts downloading the speaker-cloning model (`campplus.onnx`) when the user
   * opens Voice Cloning. Safe to call repeatedly.
   */
  fun ensureCloneDownloading(context: Context) {
    val app = context.applicationContext
    if (isCloneReady(app)) {
      updateCloneState(DownloadState.Ready)
      return
    }
    synchronized(cloneLock) {
      if (cloneState is DownloadState.Downloading) return
      updateCloneState(DownloadState.Downloading(0))
    }
    cloneExecutor.execute {
      try {
        val dir = cloneDir(app)
        if (!dir.isDirectory && !dir.mkdirs()) {
          throw IOException("Không tạo được thư mục lưu dữ liệu giọng nói.")
        }
        downloadAtomic(
          urlString = BASE_URL + CLONE_FILE_NAME + "?download=true",
          target = cloneFile(app),
          minBytes = CLONE_MIN_BYTES,
          maxBytes = CLONE_MAX_BYTES,
        ) { downloaded, total ->
          val denom = if (total > 0L) total else CLONE_EXPECTED_BYTES
          val pct = ((downloaded * 100L) / denom).toInt().coerceIn(0, 99)
          updateCloneState(DownloadState.Downloading(pct))
        }
        if (!isCloneReady(app)) {
          throw IOException("Dữ liệu giọng nói tải về chưa đầy đủ.")
        }
        updateCloneState(DownloadState.Ready)
      } catch (e: Exception) {
        LogUtils.e(TAG, e, "Failed to download voice data")
        updateCloneState(DownloadState.Failed(safeErrorMessage(e)))
      }
    }
  }

  private fun updateTtsState(next: DownloadState) {
    if (ttsState == next) return
    ttsState = next
    main.post {
      for (listener in ttsListeners) listener(next)
    }
  }

  private fun updateCloneState(next: DownloadState) {
    if (cloneState == next) return
    cloneState = next
    main.post {
      for (listener in cloneListeners) listener(next)
    }
  }

  private fun downloadAtomic(
    urlString: String,
    target: File,
    minBytes: Long,
    maxBytes: Long,
    onProgress: (downloaded: Long, total: Long) -> Unit,
  ) {
    var currentUrl = URL(urlString)
    var connection: HttpsURLConnection? = null
    try {
      var code = -1
      for (hop in 0 until 8) {
        val conn = (currentUrl.openConnection() as HttpsURLConnection).apply {
          connectTimeout = 20_000
          readTimeout = 30_000
          instanceFollowRedirects = false
          setRequestProperty("Accept-Encoding", "identity")
        }
        code = conn.responseCode
        if (code in setOf(301, 302, 303, 307, 308)) {
          val location = conn.getHeaderField("Location")
          conn.disconnect()
          if (location.isNullOrBlank()) throw IOException("Chuyển hướng không hợp lệ.")
          currentUrl = URL(currentUrl, location)
          continue
        }
        connection = conn
        break
      }
      val activeConn = connection ?: throw IOException("Quá nhiều chuyển hướng máy chủ.")
      if (code != 200) throw IOException("Máy chủ trả mã $code.")
      val expected = activeConn.contentLengthLong
      if (expected >= 0 && (expected < minBytes || expected > maxBytes)) {
        throw IOException("Dung lượng tệp không hợp lệ.")
      }
      activeConn.inputStream.use { source ->
        // ONNX ModelProto starts with field 1 (ir_version, varint tag = 0x08).
        val first = source.read()
        if (first != 8) throw IOException("Dữ liệu giọng nói tải về không hợp lệ.")
        val atomic = AtomicFile(target)
        val out = atomic.startWrite()
        var complete = false
        try {
          out.write(first)
          val buffer = ByteArray(64 * 1024)
          var count = 1L
          var lastReport = 0L
          while (true) {
            val n = source.read(buffer)
            if (n == -1) break
            count += n
            if (count > maxBytes) throw IOException("Tệp vượt quá dung lượng cho phép.")
            out.write(buffer, 0, n)
            val now = SystemClock.elapsedRealtime()
            if (now - lastReport >= 600L) {
              onProgress(count, expected)
              lastReport = now
            }
          }
          if (count < minBytes || (expected >= 0 && count != expected)) {
            throw IOException("Tệp tải về chưa đủ dung lượng.")
          }
          atomic.finishWrite(out)
          complete = true
        } finally {
          if (!complete) atomic.failWrite(out)
        }
      }
    } finally {
      connection?.disconnect()
    }
  }

  private fun safeErrorMessage(e: Exception): String =
    when (e) {
      is java.net.UnknownHostException,
      is java.net.ConnectException,
      is java.net.SocketTimeoutException,
      is javax.net.ssl.SSLException -> "Vui lòng kiểm tra kết nối mạng."
      else -> {
        val msg = e.message.orEmpty()
        if (msg.isNotEmpty() && !msg.contains("http", ignoreCase = true) && !msg.contains(".co", ignoreCase = true) && !msg.contains("onnx", ignoreCase = true)) {
          msg
        } else {
          "Lỗi kết nối."
        }
      }
    }
}
