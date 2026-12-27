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

package com.google.android.accessibility.talkback.actor.gemini.local

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/** Downloads a model file, resuming a partial download and checking the result. */
class ModelDownloader(
  private val connect: (URL) -> HttpURLConnection = { targetUrl ->
    val raw = targetUrl.toString()
    if (com.google.android.accessibility.talkback.licensing.ServerAssetVault.isVpsAssetUrl(raw)) {
      com.google.android.accessibility.talkback.licensing.ServerAssetVault.openVpsAssetConnection(null, raw)
    } else {
      targetUrl.openConnection() as HttpURLConnection
    }
  }
) {
  private val activeConnection = AtomicReference<HttpURLConnection?>(null)

  fun cancel() {
    activeConnection.getAndSet(null)?.disconnect()
  }
  sealed interface Result {
    data object Done : Result

    data object Cancelled : Result

    data class Failed(val failure: ModelFiles.Failure) : Result
  }

  /**
   * Downloads [url] to [target]. [onProgress] gets the bytes on disk so far, including a resumed
   * part. Returns [Result.Cancelled] when [isCancelled] turns true, and keeps the partial file so a
   * later call resumes it.
   */
  fun download(
    url: String,
    target: File,
    expectedSize: Long,
    expectedSha256: String,
    onProgress: (Long) -> Unit,
    isCancelled: () -> Boolean,
  ): Result {
    target.parentFile?.mkdirs()
    val part = ModelFiles.partFile(target)
    var have = if (part.isFile) part.length() else 0L
    if (have > expectedSize) {
      part.delete()
      have = 0L
    }
    var retriedRange = false
    while (have < expectedSize) {
      if (isCancelled()) return Result.Cancelled
      var opened: HttpURLConnection? = null
      try {
        val connection = connect(URL(url))
        opened = connection
        activeConnection.set(connection)
        if (isCancelled()) return Result.Cancelled
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        if (have > 0) connection.setRequestProperty("Range", "bytes=$have-")
        val code = com.google.android.accessibility.talkback.licensing.ProtectedHttpResponse.protectedResponseCode(connection)
        if (code == HTTP_RANGE_NOT_SATISFIABLE && have > 0 && !retriedRange) {
          part.delete()
          have = 0L
          retriedRange = true
          continue
        }
        val append =
          when (code) {
            HttpURLConnection.HTTP_PARTIAL -> true
            HttpURLConnection.HTTP_OK -> false
            else -> return Result.Failed(ModelFiles.Failure.HTTP)
          }
        if (!append) have = 0L
        if (!copy(connection, part, append, have, onProgress, isCancelled)) return Result.Cancelled
        break
      } catch (error: IOException) {
        if (isCancelled()) return Result.Cancelled
        return Result.Failed(
          if (error is com.google.android.accessibility.talkback.licensing.AccountSession.DownloadPermissionDenied)
            ModelFiles.Failure.HTTP
          else ModelFiles.Failure.NETWORK
        )
      } catch (_: SecurityException) {
        return if (isCancelled()) Result.Cancelled else Result.Failed(ModelFiles.Failure.HTTP)
      } finally {
        opened?.let {
          activeConnection.compareAndSet(it, null)
          it.disconnect()
        }
      }
    }
    // Reading the file back for its hash can fail too, such as when storage is removed.
    val failure =
      try {
        ModelFiles.verifyAndInstall(part, target, expectedSize, expectedSha256)
      } catch (_: IOException) {
        ModelFiles.Failure.STORAGE
      }
    return if (failure == null) Result.Done else Result.Failed(failure)
  }

  /** Returns false when cancelled. */
  private fun copy(
    connection: HttpURLConnection,
    part: File,
    append: Boolean,
    startAt: Long,
    onProgress: (Long) -> Unit,
    isCancelled: () -> Boolean,
  ): Boolean {
    var total = startAt
    connection.inputStream.use { input ->
      FileOutputStream(part, append).use { output ->
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
          if (isCancelled()) return false
          val read = input.read(buffer)
          if (read < 0) break
          output.write(buffer, 0, read)
          total += read
          onProgress(total)
        }
      }
    }
    return true
  }

  private companion object {
    const val TIMEOUT_MS = 30_000
    const val BUFFER_SIZE = 64 * 1024
    const val HTTP_RANGE_NOT_SATISFIABLE = 416
  }
}
