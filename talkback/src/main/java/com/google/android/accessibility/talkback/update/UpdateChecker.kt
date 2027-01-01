/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.update

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.utils.FormFactorUtils
import java.io.File
import java.io.IOException
import org.json.JSONObject

data class UpdateInfo(
  val build: Int,
  val downloadUrl: String,
  val changes: List<String>,
  val move: Boolean = false,
  val versionName: String? = null,
)

object UpdateChecker {
  private const val VERSION_BASE = 100000200

  private data class CachedApkHash(
    val path: String,
    val lastModified: Long,
    val length: Long,
    val sha256: String,
  )

  @Volatile private var cachedApkHash: CachedApkHash? = null

  @WorkerThread
  fun check(context: Context): UpdateInfo? {
    if (FormFactorUtils.isAndroidWear()) throw IOException("Máy chủ chưa có bản cập nhật dành cho đồng hồ.")
    val current = context.packageManager.getPackageInfo(context.packageName, 0)
    val currentVersion = current.versionCode
    return checkChannel(
      Updater.isDevBuildsEnabled(context), currentVersion, context.packageName == AppIdMove.OLD_PACKAGE,
      { VpsDistribution.betaUpdate(context) }, { VpsDistribution.update() }, { installedApkSha256(context) }, current.versionName,
    )
  }

  @WorkerThread
  internal fun checkStable(context: Context): UpdateInfo? {
    if (FormFactorUtils.isAndroidWear()) return null
    val current = context.packageManager.getPackageInfo(context.packageName, 0)
    return parseUpdate(VpsDistribution.update(), current.versionCode, context.packageName == AppIdMove.OLD_PACKAGE)
  }

  internal fun signalBuild(version: Int): Int = if (version > VERSION_BASE) version - VERSION_BASE else 0

  internal fun stableBuildAlreadyNotified(build: Int, lastStableBuild: Int): Boolean =
    build <= lastStableBuild

  internal fun stableSignatureAlreadyNotified(update: UpdateInfo, lastSignature: String?): Boolean {
    val hash = VpsDistribution.selectedHash(update.downloadUrl) ?: return false
    return lastSignature?.substringBefore('|') == "app:${update.build}-$hash"
  }

  internal fun checkChannel(
    beta: Boolean,
    currentVersion: Int,
    move: Boolean,
    betaPayload: () -> JSONObject,
    stablePayload: () -> JSONObject,
    installedHash: () -> String?,
    installedName: String? = null,
  ): UpdateInfo? =
    if (beta) parseBetaUpdateWithName(betaPayload(), currentVersion, move, installedName, installedHash)
    else parseUpdate(stablePayload(), currentVersion, move)

  @Synchronized
  internal fun installedApkSha256(context: Context): String? = runCatching {
    val source = context.applicationInfo?.sourceDir ?: return null
    val file = File(source)
    if (!file.isFile) return null
    val modified = file.lastModified()
    val length = file.length()
    cachedApkHash?.let { cached ->
      if (cached.path == source && cached.lastModified == modified && cached.length == length) {
        return cached.sha256
      }
    }
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buf = ByteArray(64 * 1024)
      while (true) {
        val n = input.read(buf)
        if (n < 0) break
        digest.update(buf, 0, n)
      }
    }
    val hash = digest.digest().joinToString("") { "%02x".format(it) }
    cachedApkHash = CachedApkHash(source, modified, length, hash)
    hash
  }.getOrNull()

  private fun versionName(payload: JSONObject): String? =
    payload.optString("version_name", "").takeIf {
      it.length <= 64 && it.matches(Regex("""[0-9]+(?:\.[0-9]+)+(?:-dev\.[0-9]+)?"""))
    }

  @VisibleForTesting
  internal fun parseUpdate(payload: JSONObject, currentVersion: Int, move: Boolean = false): UpdateInfo? {
    val version = payload.getInt("version")
    if (version <= VERSION_BASE) throw IOException("Phiên bản cập nhật không hợp lệ.")
    val artifact = VpsDistribution.artifact(payload, "meridian.apk")
    if (!move && version <= currentVersion) return null
    return UpdateInfo(version - VERSION_BASE, VpsDistribution.bindApk(VpsDistribution.selectedApk(version), artifact.sha256), ReleaseNotes.changes(payload, if (move) 0 else currentVersion), move, versionName(payload))
  }

  @VisibleForTesting
  internal fun parseBetaUpdate(
    payload: JSONObject,
    currentVersion: Int,
    move: Boolean = false,
    installedApkSha256: String? = null,
  ): UpdateInfo? = parseBetaUpdate(payload, currentVersion, move) { installedApkSha256 }

  @VisibleForTesting
  internal fun parseBetaUpdate(
    payload: JSONObject,
    currentVersion: Int,
    move: Boolean = false,
    installedApkSha256Provider: () -> String?,
  ): UpdateInfo? = parseBetaUpdateWithName(payload, currentVersion, move, null, installedApkSha256Provider)

  private fun parseBetaUpdateWithName(
    payload: JSONObject,
    currentVersion: Int,
    move: Boolean,
    installedName: String?,
    installedApkSha256Provider: () -> String?,
  ): UpdateInfo? {
    val version = payload.getInt("version")
    if (version <= VERSION_BASE) throw IOException("Phiên bản cập nhật không hợp lệ.")
    val artifact = VpsDistribution.artifact(payload, "meridian-beta.apk")
    if (!move) {
      if (version < currentVersion) return null
      if (version == currentVersion) {
        val installedSha256 = installedApkSha256Provider()
        if (installedSha256 == null) throw IOException("Không đọc được mã APK đang dùng.")
        if (installedSha256.equals(artifact.sha256, ignoreCase = true)) {
          return null
        }
      }
    }
    return UpdateInfo(version - VERSION_BASE, VpsDistribution.bindApk(VpsDistribution.selectedBetaApk(version), artifact.sha256), ReleaseNotes.changes(payload, if (move) 0 else currentVersion, installedName, true), move, versionName(payload))
  }

  internal fun isDataAsset(url: String): Boolean = VpsDistribution.selectedVersion(url) != null
}
