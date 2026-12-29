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

import com.google.android.accessibility.talkback.licensing.AccountSession
import com.google.android.accessibility.talkback.licensing.ProtectedHttpResponse
import com.google.android.accessibility.talkback.licensing.ServerAssetVault
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/** Downloads a model file, resuming a partial download and checking the result. */
class ModelDownloader
internal constructor(
  private val maxRetries: Int,
  private val retryDelayMs: (Int) -> Long,
  private val sleepFn: (Long) -> Unit,
  private val connect: (URL) -> HttpURLConnection,
) {
  constructor(
    connect: (URL) -> HttpURLConnection = { targetUrl ->
      val raw = targetUrl.toString()
      if (ServerAssetVault.isVpsAssetUrl(raw)) {
        ServerAssetVault.openVpsAssetConnection(null, raw)
      } else {
        targetUrl.openConnection() as HttpURLConnection
      }
    }
  ) : this(
    maxRetries = DEFAULT_MAX_RETRIES,
    retryDelayMs = { attempt -> 1_500L * (1 shl attempt.coerceAtMost(3)) },
    sleepFn = Thread::sleep,
    connect = connect,
  )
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
    var retriedAuth = false
    var retries = 0
    while (have < expectedSize) {
      if (isCancelled()) return Result.Cancelled
      val prevHave = have
      var opened: HttpURLConnection? = null
      try {
        val connection = connect(URL(url))
        opened = connection
        activeConnection.set(connection)
        if (isCancelled()) return Result.Cancelled
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        if (have > 0) connection.setRequestProperty("Range", "bytes=$have-")
        val code = ProtectedHttpResponse.protectedResponseCode(connection)
        if (code == HTTP_RANGE_NOT_SATISFIABLE && have > 0 && !retriedRange) {
          part.delete()
          have = 0L
          retriedRange = true
          continue
        }
        if (code == HttpURLConnection.HTTP_UNAUTHORIZED && !retriedAuth && ServerAssetVault.isVpsAssetUrl(url)) {
          retriedAuth = true
          AccountSession.awaitLicenseRecheck()
          if (sleepInterruptible(500L, isCancelled)) return Result.Cancelled
          continue
        }
        if (isRetryableHttp(code) && retries < maxRetries) {
          val delay = retryDelayMs(retries++)
          if (sleepInterruptible(delay, isCancelled)) return Result.Cancelled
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
        val afterCopy = if (part.isFile) part.length() else 0L
        have = afterCopy
        if (have >= expectedSize) {
          break
        }
        // Server closed the connection early before delivering all expected bytes.
        // If progress was made, resume immediately via Range; if 0 bytes arrived, stop and verify.
        if (afterCopy > prevHave) {
          retries = 0
          continue
        }
        break
      } catch (error: IOException) {
        if (isCancelled()) return Result.Cancelled
        if (error is AccountSession.DownloadPermissionDenied) {
          return Result.Failed(ModelFiles.Failure.HTTP)
        }
        have = if (part.isFile) part.length() else 0L
        if (have > prevHave) {
          retries = 0
        }
        if (retries < maxRetries) {
          val delay = retryDelayMs(retries++)
          if (sleepInterruptible(delay, isCancelled)) return Result.Cancelled
          continue
        }
        return Result.Failed(ModelFiles.Failure.NETWORK)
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

  private fun isRetryableHttp(code: Int): Boolean =
    code == HttpURLConnection.HTTP_CLIENT_TIMEOUT ||
      code == HTTP_TOO_MANY_REQUESTS ||
      code == HttpURLConnection.HTTP_INTERNAL_ERROR ||
      code == HttpURLConnection.HTTP_BAD_GATEWAY ||
      code == HttpURLConnection.HTTP_UNAVAILABLE ||
      code == HttpURLConnection.HTTP_GATEWAY_TIMEOUT

  /** Sleeps up to [durationMs] in short slices; returns true if cancelled while waiting. */
  private fun sleepInterruptible(durationMs: Long, isCancelled: () -> Boolean): Boolean {
    var remaining = durationMs
    while (remaining > 0L) {
      if (isCancelled()) return true
      val slice = minOf(remaining, 100L)
      try {
        sleepFn(slice)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return true
      }
      remaining -= slice
    }
    return isCancelled()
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
    const val DEFAULT_MAX_RETRIES = 4
    const val HTTP_RANGE_NOT_SATISFIABLE = 416
    const val HTTP_TOO_MANY_REQUESTS = 429
  }
}
