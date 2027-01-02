package com.google.android.accessibility.talkback.licensing

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.google.android.accessibility.talkback.notifications.NotificationReader
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Coordinates on-demand downloads from the VPS:
 * - [confirmAndDownload]: prompts with MB size before downloading heavy vault assets (e.g. OpenCV).
 * - [confirmAction]: prompts with MB size before triggering heavy model downloads (e.g. AI TTS, Voice Cloning).
 * - [downloadSilently]: downloads small license-gated assets (e.g. sound themes) without a confirmation dialog.
 */
object OnDemandAssetPrompt {
  private val worker = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())

  @JvmStatic
  fun prepareOpenCv(activity: Activity, onFinished: (Boolean) -> Unit) {
    if (activity.isFinishing || activity.isDestroyed) return
    if (ServerAssetVault.isOpenCvLoaded()) {
      onFinished(true)
      return
    }
    val app = activity.applicationContext
    val category = "native_libs"
    val file = "libopencv_java4.so"
    val finish: (Boolean) -> Unit = { ready ->
      main.post {
        if (!activity.isFinishing && !activity.isDestroyed) onFinished(ready)
      }
    }
    val prepare: () -> Unit = {
      worker.execute {
        val ready = runCatching {
          ServerAssetVault.downloadToVault(app, category, file, "ocr")
          ServerAssetVault.ensureOpenCvLoaded(app)
        }.getOrDefault(false)
        finish(ready)
      }
    }
    worker.execute {
      if (ServerAssetVault.ensureOpenCvLoaded(app)) {
        finish(true)
      } else if (ServerAssetVault.wasDownloaded(app, category, file)) {
        prepare()
      } else {
        main.post {
          if (activity.isFinishing || activity.isDestroyed) return@post
          if (!DeviceLicenseManager.allowsPlugin(app, "ocr", null)) {
            onFinished(false)
            return@post
          }
          AlertDialog.Builder(activity)
            .setTitle("Tải gói dữ liệu tính năng")
            .setMessage("Cần tải dữ liệu căn lề tài liệu một lần để sử dụng ngoại tuyến.")
            .setNegativeButton("Để sau") { _, _ -> onFinished(false) }
            .setPositiveButton("Tải xuống") { _, _ -> prepare() }
            .setOnCancelListener { onFinished(false) }
            .show()
        }
      }
    }
  }

  @JvmStatic
  fun downloadSilently(
    activity: Activity,
    featureTitle: String,
    category: String,
    fileName: String,
    feature: String,
    onReady: Runnable,
  ) {
    if (activity.isFinishing || activity.isDestroyed) return
    val app = activity.applicationContext
    if (ServerAssetVault.wasDownloaded(app, category, fileName)) {
      worker.execute {
        val result = runCatching { ServerAssetVault.downloadToVault(app, category, fileName, feature) }
        main.post {
          if (activity.isFinishing || activity.isDestroyed) return@post
          if (result.isSuccess) onReady.run()
          else showToast(activity, "Không thể khôi phục dữ liệu $featureTitle.", Toast.LENGTH_LONG)
        }
      }
      return
    }
    if (!DeviceLicenseManager.allowsPlugin(app, feature, null)) {
      showToast(
        activity,
        "Tài khoản chưa kích hoạt hoặc đã hết hạn bản quyền để tải $featureTitle.",
        Toast.LENGTH_LONG,
      )
      return
    }
    showToast(activity, "Đang tải $featureTitle...", Toast.LENGTH_SHORT)
    worker.execute {
      val err = try {
        ServerAssetVault.downloadToVault(app, category, fileName, feature)
        null
      } catch (e: Exception) {
        e.message ?: "Không thể tải $featureTitle từ máy chủ."
      }
      main.post {
        if (activity.isFinishing || activity.isDestroyed) return@post
        if (err == null) {
          onReady.run()
        } else {
          showToast(activity, err, Toast.LENGTH_LONG)
        }
      }
    }
  }

  @JvmStatic
  fun confirmAction(
    activity: Activity,
    featureTitle: String,
    approxSizeMb: Double,
    onConfirmed: Runnable,
  ) {
    if (activity.isFinishing || activity.isDestroyed) return
    val sizeText = formatMb(approxSizeMb)
    AlertDialog.Builder(activity)
      .setTitle("Tải gói dữ liệu tính năng")
      .setMessage(
        "Tính năng $featureTitle cần tải dữ liệu lần đầu từ máy chủ (khoảng $sizeText). " +
          "Sau khi tải xong sẽ chạy ngoại tuyến. Bạn có muốn tải xuống không?"
      )
      .setNegativeButton("Để sau", null)
      .setPositiveButton("Tải xuống") { _, _ -> onConfirmed.run() }
      .show()
  }

  @JvmStatic
  fun confirmAndDownload(
    activity: Activity,
    featureTitle: String,
    category: String,
    fileName: String,
    feature: String,
    fallbackSizeMb: Double,
    onReady: Runnable,
  ) {
    if (activity.isFinishing || activity.isDestroyed) return
    val app = activity.applicationContext
    if (ServerAssetVault.wasDownloaded(app, category, fileName)) {
      worker.execute {
        val result = runCatching { ServerAssetVault.downloadToVault(app, category, fileName, feature) }
        main.post {
          if (activity.isFinishing || activity.isDestroyed) return@post
          if (result.isSuccess) onReady.run()
          else showToast(activity, "Không thể khôi phục dữ liệu $featureTitle.", Toast.LENGTH_LONG)
        }
      }
      return
    }
    if (!DeviceLicenseManager.allowsPlugin(app, feature, null)) {
      showToast(
        activity,
        "Tài khoản chưa kích hoạt hoặc đã hết hạn bản quyền để tải $featureTitle.",
        Toast.LENGTH_LONG,
      )
      return
    }

    val initialSizeText = formatMb(fallbackSizeMb)
    val dialog = AlertDialog.Builder(activity)
      .setTitle("Tải gói dữ liệu tính năng")
      .setMessage(
        "Tính năng $featureTitle cần tải dữ liệu lần đầu từ máy chủ (khoảng $initialSizeText). " +
          "Sau khi tải xong sẽ chạy ngoại tuyến. Bạn có muốn tải xuống không?"
      )
      .setNegativeButton("Để sau", null)
      .setPositiveButton("Tải xuống") { _, _ ->
        showToast(activity, "Đang tải dữ liệu $featureTitle...", Toast.LENGTH_SHORT)
        worker.execute {
          val err = try {
            ServerAssetVault.downloadToVault(app, category, fileName, feature)
            null
          } catch (e: Exception) {
            e.message ?: "Không thể tải gói dữ liệu từ máy chủ."
          }
          main.post {
            if (activity.isFinishing || activity.isDestroyed) return@post
            if (err == null) {
              showToast(activity, "Đã tải xong dữ liệu $featureTitle.", Toast.LENGTH_SHORT)
              onReady.run()
            } else {
              showToast(activity, err, Toast.LENGTH_LONG)
            }
          }
        }
      }
      .create()
    dialog.show()

    // Query exact byte size from VPS in background and refine the dialog text if still showing.
    worker.execute {
      val exactBytes = ServerAssetVault.queryPackSizeBytes(app, category, fileName)
      if (exactBytes > 0L) {
        val exactText = formatMb(exactBytes / (1024.0 * 1024.0))
        main.post {
          if (dialog.isShowing && !activity.isFinishing && !activity.isDestroyed) {
            dialog.setMessage(
              "Tính năng $featureTitle cần tải dữ liệu lần đầu từ máy chủ (dung lượng $exactText). " +
                "Sau khi tải xong sẽ chạy ngoại tuyến. Bạn có muốn tải xuống không?"
            )
          }
        }
      }
    }
  }

  @JvmStatic
  fun approxAiTtsSizeMb(quality: Int): Double = when (quality) {
    2 -> 220.0
    else -> 85.0
  }

  private fun showToast(activity: Activity, message: String, duration: Int) {
    NotificationReader.announceOwnToast(activity, message)
    Toast.makeText(activity, message, duration).show()
  }

  private fun formatMb(mb: Double): String =
    String.format(Locale.getDefault(), "%.1f MB", mb)
}
