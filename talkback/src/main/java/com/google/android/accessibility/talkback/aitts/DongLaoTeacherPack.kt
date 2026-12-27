package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.google.android.accessibility.talkback.update.Updater
import com.google.android.accessibility.talkback.update.VpsDistribution
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.function.BooleanSupplier
import java.util.zip.ZipFile
import org.json.JSONObject

object DongLaoTeacherPack {
  private const val NAME = "donglao-teacher-int8-beta.zip"
  private const val INDEX = "donglao-teacher-int8-beta.json"
  private const val ID = "donglao-teacher-int8-v1"
  private const val MAX = 700L * 1024 * 1024
  private val commonFiles = setOf("config.json", "vocab.json", "voices.json",
    "verification.json", "LICENSE", "NOTICE", "SEA_G2P_LICENSE", "sea_g2p.bin")
  private val onnxFiles = setOf("prefix.onnx", "backbone_int8.onnx", "guided_head.onnx",
    "decoder_stream.onnx", "bos_latent.f32", "null_prefix.f32")
  private val ggufFiles = setOf("teacher-q8_0.gguf", "teacher.gguf")
  private val allowedFiles = commonFiles + onnxFiles + ggufFiles
  private val supportedPrecisions = setOf("int8-backbone-fp32-head-decoder", "gguf-q8_0")
  private val voiceFile = Regex("voices/[a-z0-9-]{1,64}\\.f32")
  private val shaPattern = Regex("[a-f0-9]{64}")
  private val worker = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())

  private fun root(context: Context) = File(context.filesDir, ID)

  @JvmStatic fun isInstalled(context: Context): Boolean {
    val dir = root(context)
    if (!File(dir, ".ready").isFile || !commonFiles.all { File(dir, it).isFile }) return false
    val hasOnnx = onnxFiles.all { File(dir, it).isFile }
    val hasGguf = ggufFiles.any { File(dir, it).isFile }
    return hasOnnx || hasGguf
  }

  @JvmStatic fun hasGgufModel(context: Context): Boolean {
    val dir = root(context)
    return isInstalled(context) && ggufFiles.any { File(dir, it).isFile }
  }

  @JvmStatic fun installedSha256(context: Context): String? {
    val ready = File(root(context), ".ready")
    if (!ready.isFile) return null
    return runCatching { ready.readText().trim().takeIf { it.matches(shaPattern) } }.getOrNull()
  }

  internal data class Release(val version: Long, val artifact: VpsDistribution.Artifact)

  internal fun releaseFromPayload(payload: JSONObject): Release {
    require(payload.getString("channel") == "beta" && payload.getString("model") == ID)
    val version = payload.getLong("version")
    require(version > 0)
    val artifact = VpsDistribution.artifact(payload, NAME)
    require(artifact.size in 1..MAX)
    return Release(version, artifact)
  }

  internal fun installedVersion(context: Context): Long? {
    if (!isInstalled(context)) return null
    val sha = installedSha256(context) ?: return null
    return runCatching {
      val fields = File(root(context), ".version").readText().trim().split(':')
      if (fields.size == 2 && fields[0] == sha) fields[1].toLongOrNull()?.takeIf { it > 0 } else null
    }.getOrNull()
  }

  private fun recordVersion(dir: File, release: Release) {
    val marker = File(dir, ".version")
    val temp = File(dir, ".version.tmp")
    try {
      temp.writeText("${release.artifact.sha256}:${release.version}")
      check(temp.renameTo(marker))
    } finally {
      temp.delete()
    }
  }

  internal fun matchesInstalledRelease(context: Context, release: Release): Boolean {
    if (!isInstalled(context) || installedSha256(context) != release.artifact.sha256) return false
    if (installedVersion(context) != release.version) {
      runCatching { recordVersion(root(context), release) }
    }
    return true
  }

  @JvmStatic fun installedDescription(context: Context): String {
    if (!isInstalled(context)) return "Chưa tải"
    val format = if (hasGgufModel(context)) "GGUF Q8_0" else "ONNX INT8"
    val version = installedVersion(context)
    return if (version != null) "$format, phiên bản $version" else "$format, chưa xác định phiên bản"
  }

  @JvmStatic fun directory(context: Context): File {
    check(isInstalled(context))
    return root(context)
  }

  private fun requireAccess(context: Context) {
    check(Updater.isDevBuildsEnabled(context)) { "Chỉ tài khoản nhà phát triển trên kênh beta được tải gói này." }
  }

  private fun readMetadata(input: InputStream): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
      val n = input.read(buffer)
      if (n < 0) break
      require(out.size() + n <= 2 * 1024 * 1024)
      out.write(buffer, 0, n)
    }
    return out.toByteArray()
  }

  private fun metadata(context: Context): Release {
    requireAccess(context)
    val connection = VpsDistribution.authorizedFileConnection(context, VpsDistribution.fileUrl(INDEX))
    try {
      connection.connectTimeout = 8000
      connection.readTimeout = 10000
      val status = connection.responseCode
      if (status != 200) Log.w("DongLaoTeacherPack", "Model metadata HTTP $status")
      check(status == 200) { "Chưa thể tải mô hình DongLao-TTS beta." }
      val raw = connection.inputStream.use { readMetadata(it) }
      require(raw.size <= 2 * 1024 * 1024)
      return releaseFromPayload(VpsDistribution.verifyEnvelope(raw.toString(Charsets.UTF_8)))
    } finally {
      connection.disconnect()
    }
  }

  private fun copyVerified(input: InputStream, file: File, size: Long, sha: String) {
    require(size in 1..MAX && sha.matches(shaPattern))
    val digest = MessageDigest.getInstance("SHA-256")
    var count = 0L
    file.parentFile?.mkdirs()
    file.outputStream().buffered().use { out ->
      val bytes = ByteArray(65536)
      while (true) {
        val n = input.read(bytes)
        if (n < 0) break
        count += n
        require(count <= size)
        digest.update(bytes, 0, n)
        out.write(bytes, 0, n)
      }
    }
    require(count == size && digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == sha)
  }

  private fun unpack(zip: File, destination: File) {
    ZipFile(zip).use { pack ->
      val entries = pack.entries().asSequence().toList()
      val names = entries.map { it.name }.toSet()
      val hasOnnx = names.containsAll(onnxFiles)
      val hasGguf = ggufFiles.any { it in names }
      require(entries.size == names.size && entries.size <= 700 && names.containsAll(commonFiles + "manifest.json") && (hasOnnx || hasGguf))
      require(entries.all { !it.isDirectory && it.size in 1..MAX && (it.name in allowedFiles || it.name == "manifest.json" || voiceFile.matches(it.name)) })
      require(entries.sumOf { it.size } <= MAX)
      val manifestEntry = pack.getEntry("manifest.json")
      require(manifestEntry.size <= 2 * 1024 * 1024)
      val manifest = JSONObject(pack.getInputStream(manifestEntry).use { readMetadata(it) }.toString(Charsets.UTF_8))
      require(manifest.getInt("format") == 1 && manifest.getString("id") == ID)
      val files = manifest.getJSONArray("files")
      val seen = mutableSetOf<String>()
      for (i in 0 until files.length()) {
        val item = files.getJSONObject(i)
        val name = item.getString("path")
        require(name != "manifest.json" && name in names && seen.add(name))
        val entry = pack.getEntry(name)
        require(entry.size == item.getLong("size"))
        pack.getInputStream(entry).use { copyVerified(it, File(destination, name), entry.size, item.getString("sha256")) }
      }
      require(seen == names - "manifest.json")
      val config = JSONObject(File(destination, "config.json").readText())
      val precision = config.getString("precision")
      require(config.getString("variant") == "teacher" && config.getInt("layers") == 24 &&
        precision in supportedPrecisions && config.getDouble("cfg") == 2.0 &&
        (if (precision == "gguf-q8_0") hasGguf else hasOnnx && !hasGguf))
      val voices = config.getJSONObject("voice_frames")
      require(voices.length() > 10)
      for (id in voices.keys()) {
        require(voiceFile.matches("voices/$id.f32"))
        require(File(destination, "voices/$id.f32").length() == voices.getInt(id).toLong() * 64 * 4)
      }
    }
  }

  private fun install(context: Context, release: Release) {
    requireAccess(context)
    if (matchesInstalledRelease(context, release)) return
    val artifact = release.artifact
    val dest = root(context)
    val staging = File(context.filesDir, "$ID-staging")
    val backup = File(context.filesDir, "$ID-backup")
    val zip = File(context.filesDir, "$ID-download.zip")
    staging.deleteRecursively()
    if (backup.exists() && !dest.exists()) {
      synchronized(this) { check(backup.renameTo(dest)) }
    } else {
      backup.deleteRecursively()
    }
    zip.delete()
    require(context.filesDir.usableSpace > artifact.size + MAX) { "Không đủ dung lượng để cài mô hình." }
    try {
      val connection = VpsDistribution.authorizedFileConnection(context, VpsDistribution.fileUrl(NAME))
      try {
        check(connection.responseCode == 200) { "Không thể tải dữ liệu DongLao-TTS." }
        connection.inputStream.use { copyVerified(it, zip, artifact.size, artifact.sha256) }
      } finally {
        connection.disconnect()
      }
      requireAccess(context)
      staging.mkdirs()
      unpack(zip, staging)
      requireAccess(context)
      File(staging, ".ready").writeText(artifact.sha256)
      recordVersion(staging, release)
      synchronized(this) {
        requireAccess(context)
        val hadExisting = dest.exists()
        if (hadExisting) {
          check(dest.renameTo(backup)) { "Không thể thay thế gói mô hình cũ." }
        }
        if (!staging.renameTo(dest)) {
          if (hadExisting && backup.exists()) backup.renameTo(dest)
          error("Không thể lưu mô hình trên thiết bị.")
        }
      }
      DongLaoTtsBeta.resetRuntime()
      backup.deleteRecursively()
    } finally {
      staging.deleteRecursively()
      zip.delete()
    }
  }

  @JvmStatic fun confirmDownload(
    activity: Activity,
    isRelevant: BooleanSupplier,
    onReady: Runnable,
    onFinished: Runnable,
  ) {
    fun active() = !activity.isFinishing && !activity.isDestroyed &&
      isRelevant.asBoolean && Updater.isDevBuildsEnabled(activity.applicationContext)
    fun finish(useInstalled: Boolean) {
      try {
        if (useInstalled && active()) onReady.run()
      } finally {
        onFinished.run()
      }
    }

    if (!active()) {
      finish(false)
      return
    }
    val app = activity.applicationContext
    if (!isInstalled(app)) {
      Toast.makeText(activity, "Đang kiểm tra gói DongLao-TTS...", Toast.LENGTH_SHORT).show()
    }
    worker.execute {
      val result = runCatching {
        val release = metadata(app)
        requireAccess(app)
        release to matchesInstalledRelease(app, release)
      }
      main.post {
        if (!active()) {
          finish(false)
          return@post
        }
        val alreadyInstalled = isInstalled(app)
        val (release, matches) = result.getOrElse {
          Log.w("DongLaoTeacherPack", "Model update check failed: ${it.javaClass.simpleName}")
          val message = if (alreadyInstalled) {
            "Không kiểm tra được cập nhật DongLao-TTS. Giữ gói đang cài."
          } else {
            "Chưa tải được thông tin DongLao-TTS. Hãy thử lại."
          }
          Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
          finish(alreadyInstalled)
          return@post
        }
        if (matches) {
          finish(true)
          return@post
        }
        val mb = String.format(java.util.Locale.getDefault(), "%.1f", release.artifact.size / 1048576.0)
        val title = if (alreadyInstalled) "Cập nhật gói DongLao-TTS" else "Tải gói dữ liệu tính năng"
        val message = if (alreadyInstalled) {
          "Có gói DongLao-TTS phiên bản ${release.version} (khoảng $mb MB). Bạn có muốn cập nhật không? Giọng đọc và thiết lập sẽ được giữ nguyên."
        } else {
          "DongLao-TTS phiên bản ${release.version} cần tải khoảng $mb MB. Sau đó có thể đọc ngoại tuyến. Bạn có muốn tải xuống không?"
        }
        val positive = if (alreadyInstalled) "Cập nhật" else "Tải xuống"
        var downloading = false
        var useExisting = false
        AlertDialog.Builder(activity).setTitle(title)
          .setMessage(message)
          .setNegativeButton("Để sau") { _, _ -> useExisting = alreadyInstalled }
          .setPositiveButton(positive) { _, _ ->
            if (!active()) return@setPositiveButton
            downloading = true
            val progressMsg = if (alreadyInstalled) "Đang cập nhật DongLao-TTS..." else "Đang tải DongLao-TTS..."
            Toast.makeText(activity, progressMsg, Toast.LENGTH_LONG).show()
            worker.execute {
              val installed = runCatching { install(app, release) }.onFailure {
                Log.w("DongLaoTeacherPack", "Model installation failed: ${it.javaClass.simpleName}")
              }.isSuccess
              main.post {
                if (active()) {
                  val doneMsg = if (installed) {
                    if (alreadyInstalled) "Đã cập nhật DongLao-TTS." else "Đã tải xong DongLao-TTS."
                  } else {
                    "Không cài được DongLao-TTS. Hãy kiểm tra dung lượng, quyền và kết nối rồi thử lại."
                  }
                  Toast.makeText(activity, doneMsg, Toast.LENGTH_LONG).show()
                }
                finish(installed || isInstalled(app))
              }
            }
          }
          .setOnDismissListener {
            if (!downloading) finish(useExisting)
          }
          .show()
      }
    }
  }
}
