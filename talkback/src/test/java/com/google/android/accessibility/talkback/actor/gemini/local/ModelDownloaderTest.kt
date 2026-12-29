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

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ModelDownloaderTest {
  private val data = ByteArray(300_000) { (it * 31).toByte() }
  private val sha = ModelFiles.sha256(data.inputStream())
  private lateinit var server: HttpServer
  private lateinit var dir: File
  private val rangeRequests = mutableListOf<String?>()
  private var ignoreRange = false

  @Before
  fun setUp() {
    dir = Files.createTempDirectory("models").toFile()
    server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/model") { ex ->
      val range = ex.requestHeaders.getFirst("Range")
      rangeRequests.add(range)
      val start =
        if (range != null && !ignoreRange) range.removePrefix("bytes=").removeSuffix("-").toInt()
        else 0
      val body = data.copyOfRange(start, data.size)
      ex.sendResponseHeaders(if (start > 0) 206 else 200, body.size.toLong())
      ex.responseBody.use { it.write(body) }
    }
    server.createContext("/missing") { ex ->
      ex.sendResponseHeaders(404, -1)
      ex.close()
    }
    server.start()
  }

  @After
  fun tearDown() {
    server.stop(0)
    dir.deleteRecursively()
  }

  private fun run(
    target: File = File(dir, "m.litertlm"),
    size: Long = data.size.toLong(),
    hash: String = sha,
    path: String = "/model",
    cancelAfter: Long = Long.MAX_VALUE,
  ): ModelDownloader.Result {
    var bytes = 0L
    return ModelDownloader()
      .download(
        "http://127.0.0.1:${server.address.port}$path",
        target,
        size,
        hash,
        { bytes = it },
        { bytes >= cancelAfter },
      )
  }

  @Test
  fun openingFailureKeepsPartialFileAndAllowsRetry() {
    val target = File(dir, "retry.bin")
    val partial = ModelFiles.partFile(target)
    partial.writeBytes(data.copyOf(100))
    var fail = true
    val downloader = ModelDownloader(
      maxRetries = 1,
      retryDelayMs = { 0L },
      sleepFn = {},
      connect = { url ->
        if (fail) throw java.io.IOException("Opening failed")
        url.openConnection() as java.net.HttpURLConnection
      },
    )
    fun download() = downloader.download(
      "http://127.0.0.1:${server.address.port}/model", target, data.size.toLong(), sha, {}, { false }
    )
    assertEquals(ModelDownloader.Result.Failed(ModelFiles.Failure.NETWORK), download())
    assertEquals(100L, partial.length())
    assertFalse(target.exists())
    fail = false
    assertEquals(ModelDownloader.Result.Done, download())
    assertEquals("bytes=100-", rangeRequests.single())
    assertTrue(data.contentEquals(target.readBytes()))
  }

  @Test
  fun deniedConnectionAndCancellationNeverInstallOrThrow() {
    val target = File(dir, "denied.bin")
    var cancelled = false
    fun download(cancel: Boolean) = ModelDownloader {
      cancelled = cancel
      throw SecurityException("Denied")
    }.download("https://example.invalid/model", target, data.size.toLong(), sha, {}, { cancelled })
    assertEquals(ModelDownloader.Result.Failed(ModelFiles.Failure.HTTP), download(false))
    assertEquals(ModelDownloader.Result.Cancelled, download(true))
    assertFalse(target.exists())
  }

  @Test
  fun downloadsAndInstallsAVerifiedFile() {
    val target = File(dir, "m.litertlm")
    assertEquals(ModelDownloader.Result.Done, run(target))
    assertTrue(data.contentEquals(target.readBytes()))
    assertFalse(ModelFiles.partFile(target).exists())
  }

  @Test
  fun cancelKeepsThePartAndTheNextRunResumesIt() {
    val target = File(dir, "m.litertlm")
    assertEquals(ModelDownloader.Result.Cancelled, run(target, cancelAfter = 100_000))
    val partial = ModelFiles.partFile(target).length()
    assertTrue(partial in 1 until data.size)
    assertFalse(target.exists())

    rangeRequests.clear()
    assertEquals(ModelDownloader.Result.Done, run(target))
    assertEquals("bytes=$partial-", rangeRequests.single())
    assertTrue(data.contentEquals(target.readBytes()))
  }

  @Test
  fun restartsWhenTheServerIgnoresTheRange() {
    val target = File(dir, "m.litertlm")
    run(target, cancelAfter = 100_000)
    ignoreRange = true
    assertEquals(ModelDownloader.Result.Done, run(target))
    assertTrue(data.contentEquals(target.readBytes()))
  }

  @Test
  fun aWrongHashDeletesTheFile() {
    val target = File(dir, "m.litertlm")
    val result = run(target, hash = "0".repeat(64))
    assertEquals(ModelDownloader.Result.Failed(ModelFiles.Failure.HASH_MISMATCH), result)
    assertFalse(target.exists())
    assertFalse(ModelFiles.partFile(target).exists())
  }

  @Test
  fun aWrongSizeIsRejected() {
    val result = run(size = data.size.toLong() + 1)
    assertEquals(ModelDownloader.Result.Failed(ModelFiles.Failure.SIZE_MISMATCH), result)
  }

  @Test
  fun anHttpErrorFails() {
    val result = run(path = "/missing")
    assertEquals(ModelDownloader.Result.Failed(ModelFiles.Failure.HTTP), result)
  }

  @Test
  fun anUnreachableServerIsANetworkFailure() {
    server.stop(0)
    val downloader = ModelDownloader(maxRetries = 1, retryDelayMs = { 0L }, sleepFn = {}, connect = { it.openConnection() as java.net.HttpURLConnection })
    val target = File(dir, "unreachable.bin")
    assertEquals(
      ModelDownloader.Result.Failed(ModelFiles.Failure.NETWORK),
      downloader.download("http://127.0.0.1:${server.address.port}/model", target, data.size.toLong(), sha, {}, { false }),
    )
  }

  @Test
  fun retriesTransientIoFailureAndResumesPartialFile() {
    val target = File(dir, "transient.bin")
    val partial = ModelFiles.partFile(target)
    partial.writeBytes(data.copyOf(50_000))
    var attempts = 0
    val downloader = ModelDownloader(
      maxRetries = 3,
      retryDelayMs = { 0L },
      sleepFn = {},
      connect = { url ->
        attempts++
        if (attempts <= 2) throw java.io.IOException("Transient drop")
        url.openConnection() as java.net.HttpURLConnection
      },
    )
    val result = downloader.download(
      "http://127.0.0.1:${server.address.port}/model",
      target,
      data.size.toLong(),
      sha,
      {},
      { false },
    )
    assertEquals(ModelDownloader.Result.Done, result)
    assertEquals(3, attempts)
    assertEquals("bytes=50000-", rangeRequests.single())
    assertTrue(data.contentEquals(target.readBytes()))
  }

  @Test
  fun resumesWhenServerTruncatesStreamEarlyWithoutError() {
    var calls = 0
    server.createContext("/truncated") { ex ->
      calls++
      val range = ex.requestHeaders.getFirst("Range")
      val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
      val end = if (calls == 1) minOf(start + 120_000, data.size) else data.size
      val body = data.copyOfRange(start, end)
      ex.sendResponseHeaders(if (start > 0) 206 else 200, body.size.toLong())
      ex.responseBody.use { it.write(body) }
    }
    val target = File(dir, "truncated.bin")
    val downloader = ModelDownloader(maxRetries = 2, retryDelayMs = { 0L }, sleepFn = {}, connect = { it.openConnection() as java.net.HttpURLConnection })
    val result = downloader.download(
      "http://127.0.0.1:${server.address.port}/truncated",
      target,
      data.size.toLong(),
      sha,
      {},
      { false },
    )
    assertEquals(ModelDownloader.Result.Done, result)
    assertEquals(2, calls)
    assertTrue(data.contentEquals(target.readBytes()))
  }
}
