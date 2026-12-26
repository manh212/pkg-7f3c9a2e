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
import java.util.concurrent.Executors
import org.json.JSONObject

data class UpdateInfo(
  val build: Int,
  val downloadUrl: String,
  val changes: List<String>,
  val move: Boolean = false,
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

  private val fetchExecutor =
    Executors.newCachedThreadPool { runnable ->
      Thread(runnable, "UpdateChecker-fetch").apply { isDaemon = true }
    }

  @WorkerThread
  fun check(context: Context): UpdateInfo? {
    if (FormFactorUtils.isAndroidWear()) throw IOException("Máy chủ chưa có bản cập nhật dành cho đồng hồ.")
    val currentVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    val move = context.packageName == AppIdMove.OLD_PACKAGE
    if (Updater.isDevBuildsEnabled(context)) {
      val betaFuture = fetchExecutor.submit<JSONObject?> {
        runCatching { VpsDistribution.betaUpdate(context) }.getOrNull()
      }
      val stableFuture = fetchExecutor.submit<Result<JSONObject>> {
        runCatching { VpsDistribution.update() }
      }
      val betaPayload = runCatching { betaFuture.get() }.getOrNull()
      val stableResult = runCatching { stableFuture.get() }.getOrElse { Result.failure(it) }
      val betaUpdate =
        betaPayload?.let {
          runCatching {
            parseBetaUpdate(it, currentVersion, move) { installedApkSha256(context) }
          }.getOrNull()
        }
      val stableUpdate =
        stableResult.getOrNull()?.let {
          runCatching { parseUpdate(it, currentVersion, move) }.getOrNull()
        }
      if (betaUpdate != null && (stableUpdate == null || betaUpdate.build >= stableUpdate.build)) {
        return betaUpdate
      }
      if (stableUpdate != null) return stableUpdate
      if (betaPayload != null) return null
      stableResult.getOrThrow()
    }
    return parseUpdate(VpsDistribution.update(), currentVersion, move)
  }

  private fun installedApkSha256(context: Context): String? = runCatching {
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

  @VisibleForTesting
  internal fun parseUpdate(payload: JSONObject, currentVersion: Int, move: Boolean = false): UpdateInfo? {
    val version = payload.getInt("version")
    if (version <= VERSION_BASE) throw IOException("Phiên bản cập nhật không hợp lệ.")
    VpsDistribution.artifact(payload, "meridian.apk")
    if (!move && version <= currentVersion) return null
    return UpdateInfo(version - VERSION_BASE, VpsDistribution.selectedApk(version), emptyList(), move)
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
  ): UpdateInfo? {
    val version = payload.getInt("version")
    if (version <= VERSION_BASE) throw IOException("Phiên bản cập nhật không hợp lệ.")
    val artifact = VpsDistribution.artifact(payload, "meridian-beta.apk")
    if (!move) {
      if (version < currentVersion) return null
      if (version == currentVersion) {
        val installedSha256 = installedApkSha256Provider()
        if (installedSha256 == null || installedSha256.equals(artifact.sha256, ignoreCase = true)) {
          return null
        }
      }
    }
    return UpdateInfo(version - VERSION_BASE, VpsDistribution.selectedBetaApk(version), emptyList(), move)
  }

  internal fun isDataAsset(url: String): Boolean = VpsDistribution.selectedVersion(url) != null
}
