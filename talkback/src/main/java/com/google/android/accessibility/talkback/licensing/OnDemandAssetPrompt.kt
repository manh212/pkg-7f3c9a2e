package com.google.android.accessibility.talkback.licensing

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Displays an accessible confirmation dialog showing the download size before fetching
 * license-gated feature assets from the VPS via [ServerAssetVault].
 */
object OnDemandAssetPrompt {
  private val worker = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())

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
    if (ServerAssetVault.isCached(app, category, fileName)) {
      onReady.run()
      return
    }
    if (!DeviceLicenseManager.allowsPlugin(app, feature, null)) {
      Toast.makeText(
        activity,
        "Tài khoản chưa kích hoạt hoặc đã hết hạn bản quyền để tải $featureTitle.",
        Toast.LENGTH_LONG,
      ).show()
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
        Toast.makeText(activity, "Đang tải dữ liệu $featureTitle...", Toast.LENGTH_SHORT).show()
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
              Toast.makeText(activity, "Đã tải xong dữ liệu $featureTitle.", Toast.LENGTH_SHORT).show()
              onReady.run()
            } else {
              Toast.makeText(activity, err, Toast.LENGTH_LONG).show()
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

  private fun formatMb(mb: Double): String =
    String.format(Locale.getDefault(), "%.1f MB", mb)
}
