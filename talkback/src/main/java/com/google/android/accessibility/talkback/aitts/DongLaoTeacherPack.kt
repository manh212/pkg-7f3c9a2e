package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.google.android.accessibility.talkback.update.Updater
import com.google.android.accessibility.talkback.update.VpsDistribution
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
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

  @JvmStatic fun needsDownloadOrUpdate(context: Context): Boolean =
    !isInstalled(context) || !hasGgufModel(context)

  private fun installedSha256(context: Context): String? {
    val ready = File(root(context), ".ready")
    if (!ready.isFile) return null
    return runCatching { ready.readText().trim() }.getOrNull()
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

  private fun metadata(context: Context): VpsDistribution.Artifact {
    requireAccess(context)
    val connection = VpsDistribution.authorizedFileConnection(context, VpsDistribution.fileUrl(INDEX))
    try {
      check(connection.responseCode == 200) { "Chưa thể tải mô hình DongLao-TTS beta." }
      val raw = connection.inputStream.use { readMetadata(it) }
      require(raw.size <= 2 * 1024 * 1024)
      val payload = VpsDistribution.verifyEnvelope(raw.toString(Charsets.UTF_8))
      require(payload.getString("channel") == "beta" && payload.getString("model") == ID)
      return VpsDistribution.artifact(payload, NAME).also { require(it.size in 1..MAX) }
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
      require(config.getString("variant") == "teacher" && config.getInt("layers") == 24 &&
        config.getString("precision") in supportedPrecisions && config.getDouble("cfg") == 2.0)
      val voices = config.getJSONObject("voice_frames")
      require(voices.length() > 10)
      for (id in voices.keys()) {
        require(voiceFile.matches("voices/$id.f32"))
        require(File(destination, "voices/$id.f32").length() == voices.getInt(id).toLong() * 64 * 4)
      }
    }
  }

  @Synchronized private fun install(context: Context, artifact: VpsDistribution.Artifact, force: Boolean = false) {
    requireAccess(context)
    if (!force && isInstalled(context) && installedSha256(context) == artifact.sha256) return
    val dest = root(context)
    val staging = File(context.filesDir, "$ID-staging")
    val backup = File(context.filesDir, "$ID-backup")
    val zip = File(context.filesDir, "$ID-download.zip")
    staging.deleteRecursively()
    backup.deleteRecursively()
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
      DongLaoTtsBeta.resetRuntime()
      val hadExisting = dest.exists()
      if (hadExisting) {
        check(dest.renameTo(backup)) { "Không thể thay thế gói mô hình cũ." }
      }
      if (!staging.renameTo(dest)) {
        if (hadExisting && backup.exists()) backup.renameTo(dest)
        error("Không thể lưu mô hình trên thiết bị.")
      }
      backup.deleteRecursively()
    } finally {
      staging.deleteRecursively()
      zip.delete()
    }
  }

  @JvmStatic fun confirmDownload(activity: Activity, onReady: Runnable) {
    if (activity.isFinishing || activity.isDestroyed) return
    val app = activity.applicationContext
    val alreadyInstalled = isInstalled(app)
    if (alreadyInstalled && hasGgufModel(app)) {
      onReady.run()
      return
    }
    if (!alreadyInstalled) {
      Toast.makeText(activity, "Đang kiểm tra gói DongLao-TTS...", Toast.LENGTH_SHORT).show()
    }
    worker.execute {
      val result = runCatching { metadata(app) }
      main.post {
        if (activity.isFinishing || activity.isDestroyed) return@post
        val artifact = result.getOrElse {
          if (alreadyInstalled) {
            onReady.run()
          } else {
            Toast.makeText(activity, "Chưa tải được thông tin DongLao-TTS. Hãy thử lại.", Toast.LENGTH_LONG).show()
          }
          return@post
        }
        if (alreadyInstalled && installedSha256(app) == artifact.sha256) {
          onReady.run()
          return@post
        }
        val mb = String.format(java.util.Locale.getDefault(), "%.1f", artifact.size / 1048576.0)
        val title = if (alreadyInstalled) "Cập nhật gói DongLao-TTS" else "Tải gói dữ liệu tính năng"
        val message = if (alreadyInstalled) {
          "Đã có gói DongLao-TTS mới tối ưu tốc độ (khoảng $mb MB). Dữ liệu cũ sẽ được thay thế trực tiếp mà không cần gỡ ứng dụng. Bạn có muốn cập nhật không?"
        } else {
          "DongLao-TTS cần tải lần đầu từ máy chủ (khoảng $mb MB). Sau khi tải xong sẽ chạy ngoại tuyến. Bạn có muốn tải xuống không?"
        }
        val positive = if (alreadyInstalled) "Cập nhật" else "Tải xuống"
        AlertDialog.Builder(activity).setTitle(title)
          .setMessage(message)
          .setNegativeButton("Để sau") { _, _ ->
            if (alreadyInstalled) onReady.run()
          }
          .setPositiveButton(positive) { _, _ ->
            val progressMsg = if (alreadyInstalled) "Đang cập nhật DongLao-TTS..." else "Đang tải DongLao-TTS..."
            Toast.makeText(activity, progressMsg, Toast.LENGTH_LONG).show()
            worker.execute {
              val installed = runCatching { install(app, artifact, force = alreadyInstalled) }.isSuccess
              main.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (installed && Updater.isDevBuildsEnabled(app)) {
                  val doneMsg = if (alreadyInstalled) "Đã cập nhật xong DongLao-TTS." else "Đã tải xong DongLao-TTS."
                  Toast.makeText(activity, doneMsg, Toast.LENGTH_SHORT).show()
                  onReady.run()
                } else {
                  Toast.makeText(activity, "Không cài được DongLao-TTS. Hãy kiểm tra dung lượng, quyền và kết nối rồi thử lại.", Toast.LENGTH_LONG).show()
                  if (alreadyInstalled) onReady.run()
                }
              }
            }
          }.show()
      }
    }
  }
}
