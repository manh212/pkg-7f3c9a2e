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
import android.net.Network
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONException
import org.json.JSONObject

/** A stable release or development build that is newer than the running one. */
data class UpdateInfo(
  /** The build number, which counts the commits since Meridian began numbering its builds. */
  val build: Int,
  /** Where to download the APK. */
  val downloadUrl: String,
  /**
   * What is new: a stable release's notes, line by line, or for a development build the subjects
   * of the commits that are newer than the running build, newest first.
   */
  val changes: List<String>,
  /** True if the build is Meridian, which installs as a new app. */
  val move: Boolean = false,
)

/**
 * Checks GitHub for a newer stable release, and with [Updater.isDevBuildsEnabled] also for a newer
 * development build.
 *
 * Stable releases are the latest release, and development builds the rolling "dev" pre-release.
 * Whichever has the higher build number is offered, so a development build is offered the next
 * stable release. Meridian first checks Meridian's latest release, and offers it as a move
 * whenever there is one.
 *
 * CI writes the release notes as a line "build: <build number>". A development build's notes go on
 * with one line per commit as "- <7-character hash> <subject>", newest first, and a stable
 * release's with its written notes: "## " headings and "* " items. A release is newer only when
 * its build number is higher, so a local build of a newer commit is never offered an older build.
 */
object UpdateChecker {
  private const val TAG = "UpdateChecker"
  private val DATA_RELEASES_URL =
      io.meridian.licensing.DistributionEndpoints.apiDataRepository() + "/releases/"
  private val RELEASES_URL = DATA_RELEASES_URL
    private val DATA_STABLE_RELEASE_URL = DATA_RELEASES_URL + "latest"
    private val DATA_DEV_RELEASE_URL = DATA_RELEASES_URL + "tags/dev"
 
  /** The latest stable release. */
  private val STABLE_RELEASE_URL = RELEASES_URL + "latest"

  /** The rolling pre-release of development builds. */
  private val DEV_RELEASE_URL = RELEASES_URL + "tags/dev"

  /** Meridian's latest stable release, which Meridian moves to. */
  private val MOVE_RELEASE_URL = STABLE_RELEASE_URL

  /** The phone build. */
  @VisibleForTesting const val PHONE_APK_NAME = "meridian.apk"
  /** The watch build, so that a watch never installs the phone app. */
  @VisibleForTesting const val WATCH_APK_NAME = "meridian-wear.apk"
  /** Meridian's phone and watch builds, for the move from Meridian. */
  @VisibleForTesting const val MOVE_PHONE_APK_NAME = PHONE_APK_NAME
  @VisibleForTesting const val MOVE_WATCH_APK_NAME = WATCH_APK_NAME
  private const val SHORT_HASH_LENGTH = 7
  private const val MAX_CHANGES = 50
  private const val TIMEOUT_MS = 30_000

  private val BUILD_LINE = Regex("""build:\s*(\d+)""")

  /**
   * Returns the newer build, or null if this build is current. This blocks on the network.
   *
   * @throws IOException if GitHub cannot be reached or returns an error.
   * @throws JSONException if the release is not in the expected format.
   */
  @WorkerThread
  fun check(context: Context): UpdateInfo? {
    if (context.packageName == AppIdMove.OLD_PACKAGE) {
      checkMove(context)?.let {
        return it
      }
    }
    val urls =
          listOfNotNull(
                    STABLE_RELEASE_URL,
                    DEV_RELEASE_URL.takeIf { Updater.isDevBuildsEnabled(context) },
                    DATA_STABLE_RELEASE_URL,
                    DATA_DEV_RELEASE_URL.takeIf { Updater.isDevBuildsEnabled(context) },
                  )
        val releases = urls.distinct().mapNotNull { safeFetchRelease(context, it) }
    if (releases.isEmpty()) {
      throw IOException("GitHub chưa có bản phát hành Meridian")
    }
    return newest(releases, BuildConfig.COMMIT_COUNT, BuildConfig.COMMIT_HASH, apkName())
  }

  /** Returns the newest of the [releases] that is newer than the running build, or null. */
  @VisibleForTesting
  fun newest(
    releases: List<String>,
    currentBuild: Int,
    currentHash: String,
    apkName: String = PHONE_APK_NAME,
  ): UpdateInfo? {
    var validRelease = false
    var failure: JSONException? = null
    val updates = releases.mapNotNull { release ->
      try {
        val parsed = parseRelease(release, currentBuild, currentHash, apkName)
        validRelease = true
        parsed
      } catch (e: JSONException) {
        failure = e
        LogUtils.w(TAG, "Ignoring invalid application release: %s", e)
        null
      }
    }
    if (!validRelease) failure?.let { throw it }
    return updates.maxByOrNull { it.build }
  }

  /**
   * Returns Meridian's latest release, whatever its build number, since Meridian is always the way
   * forward. Returns null if there is none yet or it cannot be read, so Meridian still gets
   * updates of its own.
   */
  @WorkerThread
  private fun checkMove(context: Context): UpdateInfo? =
    try {
      (safeFetchRelease(context, DATA_STABLE_RELEASE_URL) ?: safeFetchRelease(context, MOVE_RELEASE_URL))
            ?.let { parseMove(it, BuildConfig.COMMIT_HASH, moveApkName()) }
    } catch (e: Exception) {
      LogUtils.w(TAG, "Cannot check for SandFly: %s", e)
      null
    }

  /** Fetches one release, returning null when that repository cannot answer, so one dead mirror never hides the other repository's update. */
    @WorkerThread
    private fun safeFetchRelease(context: Context, url: String): String? =
      try {
              fetchRelease(context, url)
      } catch (e: IOException) {
              LogUtils.w(TAG, "Cannot read release at %s: %s", url, e)
              null
      }
  
  /** Returns the release at [url] as JSON, or null if GitHub has no such release. */
  @WorkerThread
  private fun fetchRelease(context: Context, url: String): String? {
    val connection = openConnection(context, url)
    try {
      connection.setRequestProperty("Accept", "application/vnd.github+json")
      val code = connection.responseCode
      if (code == HttpURLConnection.HTTP_NOT_FOUND) {
        return null
      }
      if (code != HttpURLConnection.HTTP_OK) {
        throw IOException("GitHub returned HTTP $code")
      }
      return connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
      connection.disconnect()
    }
  }

  /** Parses a Meridian release as a move, which is offered whatever its build. */
  @VisibleForTesting
  fun parseMove(
    json: String,
    currentHash: String,
    apkName: String = MOVE_PHONE_APK_NAME,
  ): UpdateInfo? = parseRelease(json, currentBuild = 0, currentHash, apkName)?.copy(move = true)

  /**
   * Opens a connection with the timeouts and user agent that GitHub requests should use, over
   * [network], or the default network if it is null.
   */
  fun openConnection(context: Context, url: String, network: Network? = null): HttpURLConnection {
    val connection =
      (network?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection
    connection.connectTimeout = TIMEOUT_MS
    connection.readTimeout = TIMEOUT_MS
    connection.setRequestProperty("User-Agent", "Meridian/${versionName(context)}")
    return connection
  }

  private fun apkName(): String =
    if (FormFactorUtils.isAndroidWear()) WATCH_APK_NAME else PHONE_APK_NAME

  private fun moveApkName(): String =
    if (FormFactorUtils.isAndroidWear()) MOVE_WATCH_APK_NAME else MOVE_PHONE_APK_NAME

  @VisibleForTesting
  fun parseRelease(
    json: String,
    currentBuild: Int,
    currentHash: String,
    apkName: String = PHONE_APK_NAME,
  ): UpdateInfo? {
    val release = JSONObject(json)
    val lines = release.optString("body").lines().map { it.trim() }
    val build =
      lines.firstNotNullOfOrNull { BUILD_LINE.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
        ?: throw JSONException("The release has no build number")
    if (build <= currentBuild) {
      return null
    }

    val assets = release.getJSONArray("assets")
    val downloadUrl =
      (0 until assets.length())
        .map { assets.getJSONObject(it) }
        .firstOrNull { it.optString("name") == apkName }
        ?.getString("browser_download_url")
        ?: throw JSONException("The release has no $apkName")

    val commits = lines.filter { it.startsWith("- ") }.map { it.removePrefix("- ") }
    val shortHash = currentHash.take(SHORT_HASH_LENGTH)
    val currentIndex =
      if (shortHash.length == SHORT_HASH_LENGTH) {
        commits.indexOfFirst { it.substringBefore(' ') == shortHash }
      } else {
        -1
      }
    val newCommits =
      if (currentIndex >= 0) {
        commits.subList(0, currentIndex)
      } else {
        commits.take((build - currentBuild).coerceAtMost(MAX_CHANGES))
      }
    val notes = if (release.optBoolean("prerelease")) emptyList() else writtenNotes(lines)
    return UpdateInfo(
      build,
      downloadUrl,
      notes.ifEmpty { newCommits.map { it.substringAfter(' ') } },
    )
  }

  /**
   * A stable release's written notes, without the build line, Markdown marks or any list of
   * commits, or nothing when it has none.
   */
  private fun writtenNotes(lines: List<String>): List<String> =
    lines
      .filterNot { it.isEmpty() || BUILD_LINE.matches(it) || it.startsWith("- ") }
      .takeWhile { !it.startsWith("Changes since") }
      .map { it.removePrefix("## ").removePrefix("* ") }

  private fun versionName(context: Context): String =
    try {
      context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (e: Exception) {
      ""
    }
}
