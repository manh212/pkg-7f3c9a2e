package com.google.android.accessibility.talkback.update

import android.content.Context
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.io.IOException

internal object UpdateVerification {
  private fun state(context: Context) =
    context.getSharedPreferences("meridian_install_verification", Context.MODE_PRIVATE)

  @Synchronized
  fun remember(context: Context, version: Int, sha256: String) {
    val current = context.packageManager.getPackageInfo(context.packageName, 0)
    val saved = state(context).edit().clear()
      .putLong("before", current.lastUpdateTime)
      .putInt("version", version)
      .putString("sha256", sha256)
      .commit()
    if (!saved) throw IOException("Không lưu được thông tin kiểm tra APK.")
  }

  @Synchronized
  fun verify(
    context: Context,
    installedHash: () -> String? = { UpdateChecker.installedApkSha256(context) },
  ): Boolean? {
    val prefs = state(context)
    val expected = prefs.getString("sha256", null) ?: return null
    val current = context.packageManager.getPackageInfo(context.packageName, 0)
    if (current.lastUpdateTime == prefs.getLong("before", -1L)) return null
    val actual = installedHash() ?: return null
    val matches = current.versionCode == prefs.getInt("version", -1) && actual == expected
    if (!matches) {
      SharedPreferencesUtils.getSharedPreferences(context).edit()
        .remove(Updater.PREF_LAST_NOTIFIED_SIGNATURE)
        .remove(Updater.PREF_LAST_NOTIFIED_BUILD)
        .apply()
    }
    prefs.edit().clear().putLong("checked", current.lastUpdateTime)
      .putBoolean("matches", matches).apply()
    return matches
  }

  fun status(context: Context, includeSuccess: Boolean = true): String {
    val prefs = state(context)
    val current = context.packageManager.getPackageInfo(context.packageName, 0)
    if (prefs.getLong("checked", -1L) != current.lastUpdateTime) return ""
    return if (prefs.getBoolean("matches", false)) {
      if (includeSuccess) "Đã xác minh APK" else ""
    } else {
      "APK đã cài khác bản đã chọn"
    }
  }
}
