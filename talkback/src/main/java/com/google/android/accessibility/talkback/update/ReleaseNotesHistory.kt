package com.google.android.accessibility.talkback.update

import android.app.Activity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

object ReleaseNotesHistory {
  @JvmStatic
  fun open(activity: Activity) {
    val beta = Updater.isDevBuildsEnabled(activity)
    val loading = MaterialAlertDialogBuilder(activity)
      .setTitle("Lịch sử cập nhật")
      .setMessage("Đang tải nhật ký cập nhật…")
      .setNegativeButton("Hủy", null)
      .show()
    Thread {
      val result = runCatching {
        ReleaseNotes.read(if (beta) VpsDistribution.betaUpdate(activity) else VpsDistribution.update())
      }
      activity.runOnUiThread {
        if (activity.isFinishing || activity.isDestroyed || !loading.isShowing) return@runOnUiThread
        loading.dismiss()
        result.onSuccess { versions ->
          showVersions(activity, versions, 0)
        }.onFailure {
          MaterialAlertDialogBuilder(activity)
            .setTitle("Lịch sử cập nhật")
            .setMessage("Không tải được lịch sử cập nhật.")
            .setNegativeButton("Đóng", null)
            .setPositiveButton("Thử lại") { _, _ -> open(activity) }
            .show()
        }
      }
    }.start()
  }

  private fun showVersions(activity: Activity, versions: List<ReleaseNotes.Version>, selected: Int) {
    if (activity.isFinishing || activity.isDestroyed) return
    val builder = MaterialAlertDialogBuilder(activity).setTitle("Lịch sử cập nhật")
      .setNegativeButton("Đóng", null)
    if (versions.isEmpty()) builder.setMessage("Chưa có nhật ký cập nhật.")
    else builder.setItems(versions.map { "Phiên bản ${it.name}" }.toTypedArray()) { _, i ->
      val version = versions[i]
      MaterialAlertDialogBuilder(activity)
        .setTitle("Phiên bản ${version.name}")
        .setMessage(version.entries.joinToString("\n\n") { it.text }.ifBlank { "Chưa có nhật ký cập nhật." })
        .setPositiveButton("Quay lại") { _, _ -> showVersions(activity, versions, i) }
        .setOnCancelListener { showVersions(activity, versions, i) }
        .show()
    }
    val dialog = builder.show()
    if (versions.isNotEmpty()) dialog.listView?.setSelection(selected)
  }
}
