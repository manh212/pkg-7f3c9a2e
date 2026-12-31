package com.google.android.accessibility.talkback.imagecaption

import android.content.Context
import androidx.lifecycle.MutableLiveData
import com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.update.VpsDistribution
import com.google.android.accessibility.talkback.licensing.PluginLicenseVault
import com.google.android.accessibility.talkback.licensing.AccountSession
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

internal object OfflineModels {
  enum class Group {
    SCREEN_OCR, CAMERA_OCR, CAMERA_VIETOCR, DOCUMENT_LABEL, QR_IDENTITY, CURRENCY, OBJECTS, GUIDED_PHOTO
  }
  data class Status(val progress: Int? = null, val failed: Boolean = false)
  data class Model(val path: String, val url: String, val size: Long, val sha256: String)

  val detector = Model("offline-ocr-v1/inference.onnx",
    "https://vps.meridian.local/api/v1/assets/blob/d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e",
    9_880_512, "d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e")
  val vietnamese = Model("offline-ocr-v1/tessdata/vie.traineddata",
    "https://vps.meridian.local/api/v1/assets/blob/b6b49293d95d0b6dbd8780174627e82c75be957b6f4ed9862155540d6b00bb45",
    12_435_550, "b6b49293d95d0b6dbd8780174627e82c75be957b6f4ed9862155540d6b00bb45")
  private const val VIETOCR_URL = "https://vps.meridian.local/api/v1/assets/blob/"
  val encoder = Model("vietocr-v1/encoder.onnx", "https://vps.meridian.local/api/v1/assets/blob/7375c11ad23d52547a344ec5f53adf89db8302f035ceb3f1e67cff2c04069ae7",
    84_317_562, "7375c11ad23d52547a344ec5f53adf89db8302f035ceb3f1e67cff2c04069ae7")
  val decoder = Model("vietocr-v1/decoder.onnx", "https://vps.meridian.local/api/v1/assets/blob/73b92cd370563952b345703ecdce84d8374a9f0a7018afee062170efe04f21f5",
    5_140_562, "73b92cd370563952b345703ecdce84d8374a9f0a7018afee062170efe04f21f5")
  val vocabulary = Model("vietocr-v1/vietocr.json", "https://vps.meridian.local/api/v1/assets/blob/518345b7672fd36e534fb8ffcf6f6599c687793541259170834789fe2f7dd6e6",
    712, "518345b7672fd36e534fb8ffcf6f6599c687793541259170834789fe2f7dd6e6")
  val currency = Model("recognition-models-v1/currency.tflite",
    VpsDistribution.fileUrl("vn_currency_yolo11n.tflite"),
    3_027_064, "b3d3727f9ca1fb41789071e5590f7677bca83e9dd61505b322580c52251fddd9")
  val objects = Model("recognition-models-v1/objects.tflite",
    "https://vps.meridian.local/api/v1/assets/blob/0720bf247bd76e6594ea28fa9c6f7c5242be774818997dbbeffc4da460c723bb",
    4_602_795, "0720bf247bd76e6594ea28fa9c6f7c5242be774818997dbbeffc4da460c723bb")
  val guidedObjects = Model("recognition-models-v1/guided-objects-lite2.tflite",
    "https://vps.meridian.local/api/v1/assets/blob/b3f50554cb0ea559e90328845f7d9ba4d13c8bff372914d24e06bc8bb72fa896",
    7_515_971, "b3f50554cb0ea559e90328845f7d9ba4d13c8bff372914d24e06bc8bb72fa896")

  private val executor = Executors.newFixedThreadPool(2)
  private val active = ConcurrentHashMap.newKeySet<Group>()
  private val states = ConcurrentHashMap<Group, Status>()
  private val retryAt = ConcurrentHashMap<Group, Long>()
  private val fileLocks = ConcurrentHashMap<String, Any>()
  val status = MutableLiveData<Map<Group, Status>>(emptyMap())

  @JvmStatic
  @JvmOverloads
  fun file(context: Context, model: Model, group: Group? = null): File {
    val packageId = packageFor(context, model, group)
    val bundled = FeaturePlugins.bundledAsset(context, packageId, model.path)
    if (bundled != null && verified(bundled, model)) return bundled
    val cached = privateModelFile(context, model)
    if (verified(cached, model)) return cached
    val target = privateModelFile(context, model.path)
    val required = group ?: when (model) {
      currency -> Group.CURRENCY
      objects -> Group.OBJECTS
      guidedObjects -> Group.GUIDED_PHOTO
      encoder, decoder, vocabulary -> Group.CAMERA_VIETOCR
      else -> Group.CAMERA_OCR
    }
    if (target.exists() || File(PluginLicenseVault.encryptedName(target.path)).exists() ||
      FeaturePlugins.isInstalled(context, packageId)) {
      request(context, required, forceCheck = true)
    }
    return if (target.exists()) File(target.parentFile, target.name + ".unavailable") else target
  }

  private fun packageFor(context: Context, model: Model, group: Group?): String = when {
    group == Group.DOCUMENT_LABEL -> FeaturePlugins.ocrSource(context, FeaturePlugins.DOCUMENT_LABEL)
    group == Group.QR_IDENTITY -> FeaturePlugins.ocrSource(context, FeaturePlugins.QR_BARCODE)
    model == currency -> FeaturePlugins.CURRENCY
    model == objects -> FeaturePlugins.OBJECT_FINDER
    model == guidedObjects -> FeaturePlugins.GUIDED_PHOTO
    else -> FeaturePlugins.OCR
  }

  private data class VerifiedFile(val length: Long, val modified: Long, val digest: String)
  private val verifiedFiles = ConcurrentHashMap<String, VerifiedFile>()

  private fun verified(file: File, model: Model): Boolean {
    if (!file.isFile || file.length() != model.size) return false
    val key = file.absolutePath
    val stamp = VerifiedFile(file.length(), file.lastModified(), model.sha256)
    if (verifiedFiles[key] == stamp) return true
    val matches = runCatching {
      val digest = java.security.MessageDigest.getInstance("SHA-256")
      file.inputStream().buffered().use { input ->
        val bytes = ByteArray(64 * 1024)
        while (true) {
          val count = input.read(bytes)
          if (count < 0) break
          digest.update(bytes, 0, count)
        }
      }
      digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == model.sha256
    }.getOrDefault(false)
    if (matches) verifiedFiles[key] = stamp else verifiedFiles.remove(key)
    return matches
  }

  private fun existingVerifiedFile(context: Context, model: Model, group: Group): File? {
    val bundled = FeaturePlugins.bundledAsset(context, packageFor(context, model, group), model.path)
    if (bundled != null && verified(bundled, model)) return bundled
    val cached = privateModelFile(context, model)
    return cached.takeIf { verified(it, model) }
  }

  @JvmStatic
  fun prepareOcrFiles(context: Context, group: Group): File? {
    val detectorFile = file(context, detector, group)
    val vietnameseFile = file(context, vietnamese, group)
    if (!verified(detectorFile, detector) || !verified(vietnameseFile, vietnamese)) return null
    if (File(detectorFile.parentFile, "tessdata/vie.traineddata") == vietnameseFile) {
      return detectorFile
    }
    val root = File(context.cacheDir, "meridian-asset-vault/runtime-ocr-${group.name}")
    return synchronized(fileLocks.getOrPut("ocr-" + group.name) { Any() }) {
      runCatching {
        fun stage(source: File, model: Model): File {
          val path = model.path.removePrefix("offline-ocr-v1/")
          val target = File(root, path)
          if (!verified(target, model)) {
            target.parentFile?.mkdirs()
            val atomic = android.util.AtomicFile(target)
            val output = atomic.startWrite()
            try {
              source.inputStream().use { input -> input.copyTo(output) }
              atomic.finishWrite(output)
            } catch (failure: Exception) {
              atomic.failWrite(output)
              throw failure
            }
          }
          check(verified(target, model))
          return target
        }
        val stagedDetector = stage(detectorFile, detector)
        stage(vietnameseFile, vietnamese)
        stagedDetector
      }.getOrNull()
    }
  }

  private fun privateModelFile(context: Context, model: Model): File {
    val target = privateModelFile(context, model.path)
    if (!model.path.startsWith("recognition-models-v1/") || target.isFile) return target
    val sealed = File(PluginLicenseVault.encryptedName(target.path))
    if (!sealed.isFile || !AccountSession.hasValidLicense(context)) return target
    return synchronized(fileLocks.getOrPut(model.path) { Any() }) {
      runCatching {
        PluginLicenseVault.materializeDecryptedAsset(context, "recognition", model.sha256, sealed)
      }.getOrDefault(target)
    }
  }

  @JvmStatic fun ocrGroup(featureId: String): Group = when (featureId) {
    FeaturePlugins.DOCUMENT_LABEL -> Group.DOCUMENT_LABEL
    FeaturePlugins.QR_BARCODE -> Group.QR_IDENTITY
    else -> Group.CAMERA_OCR
  }

  fun models(group: Group): List<Model> = when (group) {
    Group.SCREEN_OCR -> listOf(detector, vietnamese)
    Group.CAMERA_OCR, Group.DOCUMENT_LABEL, Group.QR_IDENTITY -> listOf(detector, vietnamese)
    Group.CAMERA_VIETOCR -> listOf(detector, encoder, decoder, vocabulary)
    Group.CURRENCY -> listOf(currency)
    Group.OBJECTS -> listOf(objects)
    Group.GUIDED_PHOTO -> listOf(guidedObjects)
  }

  @JvmStatic fun isReady(context: Context, group: Group): Boolean =
    models(group).all { model ->
      val target = File(context.noBackupFilesDir, model.path)
      val legacy = File(context.filesDir, model.path)
      val encrypted = model.path.startsWith("recognition-models-v1/") &&
        File(PluginLicenseVault.encryptedName(target.path)).length() == model.size + 32L
      encrypted || listOf(target, legacy).any { it.isFile && it.length() == model.size } ||
        com.google.android.accessibility.talkback.appstore.PluginManager.hasModelAsset(
          context, packageFor(context, model, group), model.path, model.size
        )
    } && states[group]?.failed != true && states[group]?.progress == null

  fun state(group: Group): Status = states[group] ?: Status()

  private fun publish(group: Group, value: Status) {
    states[group] = value
    status.postValue(states.toMap())
    if (group == Group.SCREEN_OCR) OcrModelDownload.update(value)
  }

  private fun privateModelFile(context: Context, relativePath: String): File {
    val target = File(context.noBackupFilesDir, relativePath)
    if (!target.isFile) {
      val legacy = File(context.filesDir, relativePath)
      if (legacy.isFile) {
        target.parentFile?.mkdirs()
        if (!legacy.renameTo(target)) {
          return legacy
        }
      }
    }
    return target
  }

  @JvmStatic @JvmOverloads fun request(context: Context, group: Group, forceCheck: Boolean = false) {
    val app = context.applicationContext
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(app)) {
      publish(group, Status(failed = true))
      return
    }
    if ((!forceCheck && isReady(context, group)) ||
      (retryAt[group] ?: 0L) > android.os.SystemClock.elapsedRealtime() ||
      !active.add(group)) return
    com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(app)
    publish(group, Status(progress = 0))
    executor.execute {
      val required = models(group)
      val total = required.sumOf { it.size }
      var completed = 0L
      var shown = -1
      val success = try {
        required.all { model ->
          synchronized(fileLocks.getOrPut(model.path) { Any() }) {
            val ready = existingVerifiedFile(app, model, group) != null
            val target = privateModelFile(app, model.path)
            val downloader = if (model == currency && !ready) {
              val signed = VpsDistribution.artifact(VpsDistribution.catalog(app), "vn_currency_yolo11n.tflite")
              if (signed.size != model.size || signed.sha256 != model.sha256) throw java.io.IOException("Mô hình không khớp bản kê đã ký.")
              ModelDownloader { url -> VpsDistribution.authorizedFileConnection(app, url.toString()) }
            } else ModelDownloader { targetUrl ->
              val raw = targetUrl.toString()
              if (com.google.android.accessibility.talkback.licensing.ServerAssetVault.isVpsAssetUrl(raw)) {
                com.google.android.accessibility.talkback.licensing.ServerAssetVault.openVpsAssetConnection(app, raw)
              } else {
                targetUrl.openConnection() as java.net.HttpURLConnection
              }
            }
            if (!ready && target.isFile && !verified(target, model)) {
              target.delete()
            }
            val result = ready || downloader.download(
              model.url, target, model.size, model.sha256,
              onProgress = { bytes ->
                val progress = ((completed + bytes) * 100 / total).toInt().coerceIn(0, 99)
                if (progress != shown) {
                  shown = progress
                  publish(group, Status(progress = progress))
                }
              },
              isCancelled = { false },
            ) == ModelDownloader.Result.Done
            if (result && !ready && model.path.startsWith("recognition-models-v1/")) {
              PluginLicenseVault.sealRecognitionModel(app, target)
            }
            if (result) completed += model.size
            result
          }
        }
      } catch (_: Exception) {
        false
      }
      if (success) retryAt.remove(group)
      else retryAt[group] = android.os.SystemClock.elapsedRealtime() + 10_000L
      publish(group, Status(failed = !success))
      active.remove(group)
    }
  }
}
