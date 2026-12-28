package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer
import org.json.JSONObject

object DongLaoAudioSrPack {
  private const val TAG = "DongLaoAudioSrPack"
  private const val ID = "donglao-audiosr-v1"
  private const val MODEL_FILE = "lava_bb.onnx"
  private const val CONFIG_FILE = "config.json"
  internal const val MODEL_URL =
    "https://huggingface.co/DongLao/DongLao-AudioSR-v1-onnx/resolve/main/lava_bb.onnx"
  internal const val CONFIG_URL =
    "https://huggingface.co/DongLao/DongLao-AudioSR-v1-onnx/resolve/main/config.json"
  internal const val MODEL_SIZE = 55605500L
  internal const val MODEL_SHA256 =
    "eb7c556a614b35dbb9f2e57b92d973e66187d3efe1f624ae6cbb4d9595a9dddd"
  const val APPROX_SIZE_MB = 53.0
  private const val MAX_CONFIG_BYTES = 16384L
  private const val MAX_REDIRECTS = 6

  fun interface DownloadListener {
    fun onStateChanged(downloading: Boolean, percent: Int, installed: Boolean)
  }

  private val worker = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())
  private val downloading = AtomicBoolean(false)
  private val progressPercent = AtomicInteger(0)
  private val listeners = CopyOnWriteArraySet<DownloadListener>()

  private fun root(context: Context) = File(context.filesDir, ID)

  @JvmStatic fun isInstalled(context: Context): Boolean {
    val dir = root(context)
    return File(dir, ".ready").isFile &&
      File(dir, MODEL_FILE).length() == MODEL_SIZE &&
      File(dir, CONFIG_FILE).isFile
  }

  @JvmStatic fun modelFile(context: Context): File {
    check(isInstalled(context))
    return File(root(context), MODEL_FILE)
  }

  @JvmStatic fun configFile(context: Context): File {
    check(isInstalled(context))
    return File(root(context), CONFIG_FILE)
  }

  @JvmStatic fun isDownloading(): Boolean = downloading.get()

  @JvmStatic fun downloadProgressPercent(): Int = progressPercent.get()

  @JvmStatic fun addListener(listener: DownloadListener) {
    listeners.add(listener)
  }

  @JvmStatic fun removeListener(listener: DownloadListener) {
    listeners.remove(listener)
  }

  private fun notifyListeners(isDownloading: Boolean, percent: Int, installed: Boolean) {
    main.post {
      for (listener in listeners) {
        listener.onStateChanged(isDownloading, percent, installed)
      }
    }
  }

  private fun openFollowRedirects(urlString: String): HttpURLConnection {
    var currentUrl = urlString
    for (hop in 0..MAX_REDIRECTS) {
      val connection = URL(currentUrl).openConnection() as HttpURLConnection
      connection.instanceFollowRedirects = false
      connection.connectTimeout = 15000
      connection.readTimeout = 30000
      connection.setRequestProperty("Accept", "*/*")
      val code = connection.responseCode
      if (code in 301..303 || code == 307 || code == 308) {
        val location = connection.getHeaderField("Location")
        connection.disconnect()
        require(!location.isNullOrBlank()) { "Redirect missing Location header" }
        currentUrl = URL(URL(currentUrl), location).toString()
        continue
      }
      if (code != 200) {
        connection.disconnect()
        error("HTTP $code")
      }
      return connection
    }
    error("Too many redirects")
  }

  private fun downloadConfig(target: File) {
    val connection = openFollowRedirects(CONFIG_URL)
    try {
      val bytes = connection.inputStream.use { readBounded(it, MAX_CONFIG_BYTES) }
      val json = JSONObject(bytes.toString(Charsets.UTF_8))
      require(json.getInt("sample_rate_out") == 48000 && json.getInt("n_fft") == 2048)
      target.parentFile?.mkdirs()
      target.writeBytes(bytes)
    } finally {
      connection.disconnect()
    }
  }

  private fun readBounded(input: InputStream, maxBytes: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0L
    while (true) {
      val n = input.read(buf)
      if (n < 0) break
      total += n
      require(total <= maxBytes)
      out.write(buf, 0, n)
    }
    return out.toByteArray()
  }

  private fun downloadVerifiedModel(target: File, onPercent: (Int) -> Unit) {
    val connection = openFollowRedirects(MODEL_URL)
    try {
      val digest = MessageDigest.getInstance("SHA-256")
      var count = 0L
      var lastPct = -1
      target.parentFile?.mkdirs()
      connection.inputStream.use { input ->
        target.outputStream().buffered().use { out ->
          val buffer = ByteArray(65536)
          while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            count += n
            require(count <= MODEL_SIZE)
            digest.update(buffer, 0, n)
            out.write(buffer, 0, n)
            val pct = ((count * 100L) / MODEL_SIZE).toInt().coerceIn(0, 100)
            if (pct != lastPct) {
              lastPct = pct
              onPercent(pct)
            }
          }
        }
      }
      val actualSha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
      require(count == MODEL_SIZE && actualSha == MODEL_SHA256)
    } finally {
      connection.disconnect()
    }
  }

  private fun install(context: Context) {
    if (isInstalled(context)) return
    val dest = root(context)
    val staging = File(context.filesDir, "$ID-staging")
    val backup = File(context.filesDir, "$ID-backup")
    staging.deleteRecursively()
    if (backup.exists() && !dest.exists()) {
      synchronized(this) { check(backup.renameTo(dest)) }
    } else {
      backup.deleteRecursively()
    }
    require(context.filesDir.usableSpace > MODEL_SIZE * 2) { "Không đủ dung lượng trống." }
    try {
      staging.mkdirs()
      downloadConfig(File(staging, CONFIG_FILE))
      downloadVerifiedModel(File(staging, MODEL_FILE)) { pct ->
        progressPercent.set(pct)
        notifyListeners(true, pct, false)
      }
      File(staging, ".ready").writeText(MODEL_SHA256)
      synchronized(this) {
        val hadExisting = dest.exists()
        if (hadExisting) {
          check(dest.renameTo(backup))
        }
        if (!staging.renameTo(dest)) {
          if (hadExisting && backup.exists()) backup.renameTo(dest)
          error("Không thể lưu mô hình 48 kHz.")
        }
      }
      backup.deleteRecursively()
    } finally {
      staging.deleteRecursively()
    }
  }

  @JvmStatic fun downloadAsync(context: Context, onComplete: Consumer<Boolean>?) {
    val app = context.applicationContext
    if (isInstalled(app)) {
      main.post { onComplete?.accept(true) }
      return
    }
    if (!downloading.compareAndSet(false, true)) {
      return
    }
    progressPercent.set(0)
    notifyListeners(true, 0, false)
    worker.execute {
      val ok = runCatching { install(app) }
        .onFailure { Log.w(TAG, "AudioSR download failed: ${it.javaClass.simpleName}") }
        .isSuccess
      val installed = ok && isInstalled(app)
      downloading.set(false)
      progressPercent.set(if (installed) 100 else 0)
      notifyListeners(false, progressPercent.get(), installed)
      main.post { onComplete?.accept(installed) }
    }
  }
}
