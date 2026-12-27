package com.google.android.accessibility.talkback.aitts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.utils.output.InternalDongLaoTts
import java.io.File
import java.net.URL
import java.nio.FloatBuffer
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import vn.nghetruyen.app.audio.localtts.VoiceCloneDsp
import vn.nghetruyen.app.audio.localtts.VoiceReferenceDecoder
import vn.nghetruyen.app.audio.localtts.VoiceReferencePreparation
import vn.nghetruyen.app.audio.localtts.VoiceReferenceRange

internal object DongLaoEncoder {
  private const val REVISION = "2208bf6ac92f4677afdfef1c64a14078ddcc7d54"
  private data class Asset(val name: String, val size: Long, val hash: String)
  private val assets = listOf(
    Asset("encoder.onnx", 186412L, "35176b7a85e1fa36b5ddb7d224106b8915da23043c49222c9acbfad6ba03d53b"),
    Asset("encoder.weights", 326627328L, "2b287617d0f279c85c37e0669423bb508cf8609aee426bb9880bc49d95170afa"),
  )

  fun allowed(context: Context) = InternalDongLaoTts.allowed(context) &&
    DeviceLicenseManager.isLicensed(context) && DongLaoTeacherPack.isInstalled(context)

  private fun directory(context: Context) = File(context.applicationContext.noBackupFilesDir, "donglao-encoder-$REVISION")

  fun ready(context: Context) = assets.all { File(directory(context), it.name).length() == it.size }

  private fun verify(file: File, asset: Asset, active: () -> Boolean): Boolean {
    if (file.length() != asset.size) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(131072)
      while (true) {
        if (!active()) throw InterruptedException()
        val count = input.read(buffer)
        if (count < 0) break
        digest.update(buffer, 0, count)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) } == asset.hash
  }

  @Synchronized fun download(context: Context, active: () -> Boolean) {
    check(allowed(context))
    val root = directory(context)
    root.mkdirs()
    for (asset in assets) {
      val dest = File(root, asset.name)
      if (verify(dest, asset, active)) continue
      val tmp = File(root, asset.name + ".part")
      val address = "https://huggingface.co/DongLao/DongLao-TTS-v1-onnx/resolve/$REVISION/" + asset.name
      val connection = URL(address).openConnection() as HttpsURLConnection
      try {
        connection.connectTimeout = 20000
        connection.readTimeout = 60000
        connection.setRequestProperty("Accept-Encoding", "identity")
        check(connection.responseCode == 200)
        connection.inputStream.use { input ->
          tmp.outputStream().use { out ->
            val bytes = ByteArray(131072)
            var total = 0L
            while (true) {
              if (!active()) throw InterruptedException()
              val count = input.read(bytes)
              if (count < 0) break
              total += count
              check(total <= asset.size)
              out.write(bytes, 0, count)
            }
          }
        }
        check(verify(tmp, asset, active) && allowed(context) && tmp.renameTo(dest))
      } finally {
        connection.disconnect()
        tmp.delete()
      }
    }
  }

  @Synchronized fun encode(context: Context, uri: Uri, start: Int, end: Int, denoise: Boolean,
      active: () -> Boolean, stage: (String) -> Unit): AiVoiceCloner.ClonedDraft {
    check(allowed(context))
    val guard: () -> Unit = { if (!active()) throw InterruptedException() }
    stage("Đang đọc đoạn mẫu…")
    val range = VoiceReferenceRange.fromBounds(start.toString(), end.toString())
    val prepared = VoiceReferencePreparation.prepare(VoiceReferenceDecoder.decode(context, uri, range, guard), guard)
    val reference = prepared.reference
    stage("Đang chọn đoạn giọng rõ nhất…")
    val source = VoiceCloneDsp.resample(reference.samples, reference.sampleRate, 24000, guard)
    val windows = DongLaoReference.candidates(source, denoise, guard)
    val native = DongLaoGgufRuntime.findModelFile(DongLaoTeacherPack.directory(context)) != null
    val waves = if (native) {
      listOf(windows.first()) + windows.map { DongLaoCalibration.brighten(it) }
    } else listOf(windows.first())
    val root = directory(context)
    stage("Đang kiểm tra bộ mã hóa…")
    for (asset in assets) {
      val file = File(root, asset.name)
      if (!verify(file, asset, active)) {
        file.delete()
        error("Invalid encoder")
      }
    }
    stage("Đang nhân bản giọng DongLao…")
    val env = OrtEnvironment.getEnvironment()
    val values = OrtSession.SessionOptions().use { options ->
      options.setIntraOpNumThreads(2)
      options.setInterOpNumThreads(1)
      options.addConfigEntry("session.intra_op.allow_spinning", "0")
      env.createSession(File(root, "encoder.onnx").absolutePath, options).use { session ->
        waves.map { wave ->
          guard()
          OnnxTensor.createTensor(env, FloatBuffer.wrap(wave), longArrayOf(1, 1, wave.size.toLong())).use { input ->
            session.run(mapOf("wave" to input)).use { result ->
              val buffer = (result[0] as OnnxTensor).floatBuffer
              buffer.rewind()
              check(buffer.remaining() == wave.size / 1920 * 64)
              FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
          }
        }.filter { data -> data.all { it.isFinite() } && data.any { it != 0f } }
      }
    }
    guard()
    check(allowed(context) && values.isNotEmpty())
    val selected = if (native) {
      val runtime = synchronized(DongLaoTeacherPack) {
        DongLaoTeacherRuntime(DongLaoTeacherPack.directory(context), 2, false)
      }
      runtime.use { model ->
        model.calibrate(source, values, guard) { active() && allowed(context) }
      }
    } else DongLaoPrompt(values.first(), false)
    guard()
    check(allowed(context))
    return AiVoiceCloner.ClonedDraft(DongLaoVoices.draft(selected), prepared.notes)
  }
}
