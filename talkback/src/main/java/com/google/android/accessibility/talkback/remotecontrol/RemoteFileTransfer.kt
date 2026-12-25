package com.google.android.accessibility.talkback.remotecontrol

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.core.app.NotificationCompat
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONObject

/**
 * Bidirectional, zero-server-retention, unlimited-size file and folder transfer over Remote Control.
 *
 * Uses the dedicated WebRTC P2P "file" DataChannel with raw binary frames (64 KiB chunks, zero
 * Base64 overhead, zero artificial sleep, backpressure-paced for multi-MB/s speed) and falls back
 * automatically to the VPS WebSocket (84 KiB Base64 chunks, 2ms yield, under the 128 KiB frame cap).
 *
 * Saves received files and unzipped folders directly into public Downloads/MeridianRemote
 * (using direct storage when permitted or MediaStore.Downloads on Android 10+ when scoped),
 * so the receiving phone NEVER needs Meridian File Manager installed.
 */
object RemoteFileTransfer {
  private const val P2P_CHUNK_BYTES = 64 * 1024
  private const val WS_CHUNK_BYTES = 84 * 1024
  private const val WS_CHUNK_YIELD_MS = 2L
  private const val BINARY_MAGIC: Byte = 0x4D // 'M'
  private const val DEFAULT_PROGRESS_MIN_BYTES = 2L * 1024L * 1024L // Announce milestones for >= 2 MB
  private const val NOTIF_CHANNEL_ID = "meridian_remote_file_transfer"
  private const val NOTIF_ID = 94120

  private val ioExecutor = Executors.newSingleThreadExecutor()
  private val activeOutgoingId = AtomicReference<String?>(null)
  private val activeOutgoingRoute = AtomicReference<RemoteControlManager.FileRoute?>(null)
  private val cancelledOutgoingIds = ConcurrentHashMap.newKeySet<String>()

  @Volatile internal var downloadDirOverrideForTest: File? = null
  @Volatile internal var progressMinBytesForTest: Long = DEFAULT_PROGRESS_MIN_BYTES
  @Volatile internal var progressMilestonesListenerForTest: ((String, Int) -> Unit)? = null

  private class IncomingTransfer(
    val id: String,
    val name: String,
    val isDir: Boolean,
    val expectedBytes: Long,
    val tempFile: File,
    val out: BufferedOutputStream,
    var bytesReceived: Long = 0L,
    var lastAnnouncedMilestone: Int = 0,
  )

  private val incoming = ConcurrentHashMap<String, IncomingTransfer>()

  fun sendFileOrFolder(context: Context, file: File): Boolean {
    val session = RemoteControlManager.captureFileSession() ?: return false
    if (!file.exists()) return false
    val app = context.applicationContext
    ioExecutor.execute {
      sendFileOrFolderInternal(app, file, session)
    }
    return true
  }

  /** Cancels the currently running outgoing file/folder transfer, if any. */
  fun cancelActiveTransfer(context: Context? = null): Boolean {
    val id = activeOutgoingId.get() ?: return false
    cancelledOutgoingIds.add(id)
    val cancelFrame = JSONObject().put("t", "f_cancel").put("id", id).toString()
    activeOutgoingRoute.get()?.send(cancelFrame)
    if (context != null) {
      dismissTransferNotification(context)
    }
    RemoteControlManager.speakLocal("Đã hủy gửi tệp.", interrupt = true)
    return true
  }

  fun hasActiveOutgoingTransfer(): Boolean = activeOutgoingId.get() != null

  internal fun sendFileOrFolderSyncForTest(context: Context, file: File): Boolean {
    val session = RemoteControlManager.captureFileSession() ?: return false
    if (!file.exists()) return false
    sendFileOrFolderInternal(context.applicationContext ?: context, file, session)
    return true
  }

  internal fun enqueueForTest(task: () -> Unit) {
    ioExecutor.execute { task() }
  }

  internal fun awaitIdleForTest(timeoutMs: Long = 5000L): Boolean {
    val latch = CountDownLatch(1)
    ioExecutor.execute { latch.countDown() }
    return latch.await(timeoutMs, TimeUnit.MILLISECONDS)
  }

  internal fun encodeBinaryChunk(id: String, data: ByteArray, length: Int): ByteArray {
    val idBytes = id.toByteArray(StandardCharsets.US_ASCII)
    require(idBytes.size in 1..64) { "Invalid transfer id length" }
    val out = ByteArray(2 + idBytes.size + length)
    out[0] = BINARY_MAGIC
    out[1] = idBytes.size.toByte()
    System.arraycopy(idBytes, 0, out, 2, idBytes.size)
    System.arraycopy(data, 0, out, 2 + idBytes.size, length)
    return out
  }

  internal fun decodeBinaryChunk(packet: ByteArray): Pair<String, ByteArray>? {
    if (packet.size < 3 || packet[0] != BINARY_MAGIC) return null
    val idLen = packet[1].toInt() and 0xFF
    if (idLen !in 1..64 || packet.size < 2 + idLen) return null
    val id = String(packet, 2, idLen, StandardCharsets.US_ASCII)
    val payloadLen = packet.size - (2 + idLen)
    val payload = ByteArray(payloadLen)
    System.arraycopy(packet, 2 + idLen, payload, 0, payloadLen)
    return id to payload
  }

  private fun sendFileOrFolderInternal(app: Context, file: File, session: RemoteControlManager.FileSession) {
    if (!RemoteControlManager.isCurrentFileSession(session)) {
      RemoteControlManager.speakLocal("Đã hủy gửi ${file.name} vì phiên kết nối đã thay đổi.", interrupt = true)
      return
    }
    try {
      val isDir = file.isDirectory
      val payloadFile = if (isDir) zipLocalFolder(app, file) else file
      try {
        streamFile(app, payloadFile, file.name, isDir, session)
      } finally {
        if (isDir) runCatching { payloadFile.delete() }
      }
    } catch (e: Exception) {
      dismissTransferNotification(app)
      RemoteControlManager.speakLocal("Không thể gửi ${file.name}: ${e.message ?: "lỗi đọc tệp"}.", interrupt = true)
    }
  }

  private fun streamFile(
    app: Context,
    payloadFile: File,
    displayName: String,
    isDir: Boolean,
    session: RemoteControlManager.FileSession,
  ) {
    val size = payloadFile.length()
    val id = UUID.randomUUID().toString().substring(0, 8)
    val label = if (isDir) "thư mục $displayName" else "tệp $displayName"
    val route = RemoteControlManager.openFileRoute(session)
    if (route == null) {
      RemoteControlManager.speakLocal("Đã hủy gửi $label vì phiên kết nối đã thay đổi.", interrupt = true)
      return
    }

    activeOutgoingId.set(id)
    activeOutgoingRoute.set(route)
    cancelledOutgoingIds.remove(id)
    updateTransferNotification(app, displayName, 0)
    RemoteControlManager.speakLocal("Đang gửi $label sang thiết bị kia…", interrupt = true)

    try {
      val startMsg = JSONObject()
        .put("t", "f0")
        .put("id", id)
        .put("name", displayName)
        .put("dir", isDir)
        .put("size", size)
        .toString()
      if (!route.send(startMsg)) {
        RemoteControlManager.speakLocal("Mất kết nối khi bắt đầu gửi $label.", interrupt = true)
        return
      }

      val useBinaryP2p = route.usesP2p && route.sendBinary != null
      val chunkSize = if (useBinaryP2p) P2P_CHUNK_BYTES else WS_CHUNK_BYTES
      val buf = ByteArray(chunkSize)
      var sentBytes = 0L
      var lastMilestone = 0
      var lastNotifPct = 0

      BufferedInputStream(FileInputStream(payloadFile)).use { input ->
        while (true) {
          if (cancelledOutgoingIds.contains(id)) {
            return
          }
          val n = input.read(buf)
          if (n <= 0) break

          if (useBinaryP2p) {
            route.waitForBuffer()
            if (cancelledOutgoingIds.contains(id)) return
            val packet = encodeBinaryChunk(id, buf, n)
            if (!route.sendBinary!!.invoke(packet)) {
              if (!cancelledOutgoingIds.contains(id)) {
                RemoteControlManager.speakLocal("Đã gián đoạn khi gửi $label.", interrupt = true)
              }
              return
            }
          } else {
            val b64 = Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)
            val chunkMsg = JSONObject()
              .put("t", "f1")
              .put("id", id)
              .put("d", b64)
              .toString()
            if (!route.send(chunkMsg)) {
              if (!cancelledOutgoingIds.contains(id)) {
                RemoteControlManager.speakLocal("Đã gián đoạn khi gửi $label.", interrupt = true)
              }
              return
            }
            Thread.sleep(WS_CHUNK_YIELD_MS)
          }

          sentBytes += n
          if (size > 0L) {
            val pct = ((sentBytes * 100L) / size).toInt().coerceIn(0, 100)
            if (pct - lastNotifPct >= 5) {
              lastNotifPct = pct
              updateTransferNotification(app, displayName, pct)
            }
            if (size >= progressMinBytesForTest) {
              val nextMilestone = nextMilestoneFor(pct, lastMilestone)
              if (nextMilestone > 0) {
                lastMilestone = nextMilestone
                progressMilestonesListenerForTest?.invoke("send", nextMilestone)
                RemoteControlManager.speakLocal("Đã gửi $nextMilestone phần trăm.", interrupt = false)
              }
            }
          }
        }
      }

      if (cancelledOutgoingIds.contains(id)) return
      val endMsg = JSONObject().put("t", "f2").put("id", id).toString()
      if (!route.send(endMsg)) {
        RemoteControlManager.speakLocal("Đã gián đoạn khi gửi $label.", interrupt = true)
        return
      }
      RemoteControlManager.speakLocal("Đã gửi xong $label.", interrupt = true)
    } finally {
      activeOutgoingId.compareAndSet(id, null)
      activeOutgoingRoute.compareAndSet(route, null)
      cancelledOutgoingIds.remove(id)
      dismissTransferNotification(app)
    }
  }

  private fun nextMilestoneFor(pct: Int, lastMilestone: Int): Int = when {
    pct >= 75 && lastMilestone < 75 -> 75
    pct >= 50 && lastMilestone < 50 -> 50
    pct >= 25 && lastMilestone < 25 -> 25
    else -> 0
  }

  @Synchronized
  fun handleIncomingBinary(context: Context, packet: ByteArray) {
    val decoded = decodeBinaryChunk(packet) ?: return
    val (id, bytes) = decoded
    appendIncomingBytes(id, bytes)
  }

  @Synchronized
  fun handleIncomingFrame(context: Context, type: String, data: JSONObject) {
    val id = data.optString("id")
    if (!id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) return
    when (type) {
      "f0" -> {
        val rawName = data.optString("name", "tep_nhan").replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        val safeName = rawName.ifEmpty { "tep_nhan" }
        val isDir = data.optBoolean("dir", false)
        val expectedBytes = data.optLong("size", -1L)
        if (expectedBytes < 0L || incoming.containsKey(id)) return
        if (safeName == "." || safeName == "..") return
        val temp = File(context.cacheDir, "remote_recv_$id.tmp")
        runCatching {
          val out = BufferedOutputStream(FileOutputStream(temp))
          incoming[id] = IncomingTransfer(id, safeName, isDir, expectedBytes, temp, out)
          val label = if (isDir) "thư mục $safeName" else "tệp $safeName"
          RemoteControlManager.speakLocal("Đang nhận $label từ thiết bị kia…", interrupt = true)
        }
      }
      "f1" -> {
        val b64 = data.optString("d")
        if (b64.isEmpty()) return
        val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
        appendIncomingBytes(id, bytes)
      }
      "f_cancel" -> {
        val tr = incoming.remove(id) ?: return
        discardIncoming(tr)
        RemoteControlManager.speakLocal("Thiết bị kia đã hủy gửi ${tr.name}.", interrupt = true)
      }
      "f2" -> {
        val tr = incoming.remove(id) ?: return
        if (tr.bytesReceived != tr.expectedBytes) {
          discardIncoming(tr)
          RemoteControlManager.speakLocal("Không nhận đủ dữ liệu ${tr.name}.", interrupt = true)
          return
        }
        ioExecutor.execute {
          try {
            tr.out.flush()
            tr.out.close()
            val savedName = saveReceivedPayload(context, tr)
            val label = if (tr.isDir) "thư mục $savedName" else "tệp $savedName"
            RemoteControlManager.speakLocal("Đã nhận xong $label vào thư mục Tải xuống MeridianRemote.", interrupt = true)
          } catch (e: Exception) {
            runCatching { tr.tempFile.delete() }
            RemoteControlManager.speakLocal("Lỗi lưu dữ liệu nhận được: ${e.message ?: "không rõ"}.", interrupt = true)
          }
        }
      }
    }
  }

  private fun appendIncomingBytes(id: String, bytes: ByteArray) {
    val tr = incoming[id] ?: return
    val written = runCatching {
      if (bytes.size.toLong() > tr.expectedBytes - tr.bytesReceived) {
        throw IllegalArgumentException("Dữ liệu vượt quá kích thước đã công bố")
      }
      tr.out.write(bytes)
      tr.bytesReceived += bytes.size
    }.isSuccess
    if (!written) {
      incoming.remove(id)
      discardIncoming(tr)
      RemoteControlManager.speakLocal("Không nhận đủ dữ liệu ${tr.name}.", interrupt = true)
      return
    }
    if (tr.expectedBytes >= progressMinBytesForTest && tr.expectedBytes > 0L) {
      val pct = ((tr.bytesReceived * 100L) / tr.expectedBytes).toInt().coerceIn(0, 100)
      val nextMilestone = nextMilestoneFor(pct, tr.lastAnnouncedMilestone)
      if (nextMilestone > 0) {
        tr.lastAnnouncedMilestone = nextMilestone
        progressMilestonesListenerForTest?.invoke("recv", nextMilestone)
        RemoteControlManager.speakLocal("Đã nhận $nextMilestone phần trăm.", interrupt = false)
      }
    }
  }

  private fun updateTransferNotification(context: Context, name: String, pct: Int) {
    runCatching {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val ch = NotificationChannel(
          NOTIF_CHANNEL_ID,
          "Truyền tệp điều khiển thiết bị",
          NotificationManager.IMPORTANCE_LOW,
        ).apply { setSound(null, null) }
        nm.createNotificationChannel(ch)
      }
      val cancelIntent = Intent(context, RemoteFileCancelReceiver::class.java)
      val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      } else {
        PendingIntent.FLAG_UPDATE_CURRENT
      }
      val cancelPi = PendingIntent.getBroadcast(context, 1, cancelIntent, flags)
      val notif = NotificationCompat.Builder(context, NOTIF_CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_upload)
        .setContentTitle("Đang gửi $name ($pct%)")
        .setProgress(100, pct, pct == 0)
        .setOngoing(true)
        .setSilent(true)
        .addAction(0, "Hủy gửi", cancelPi)
        .build()
      nm.notify(NOTIF_ID, notif)
    }
  }

  private fun dismissTransferNotification(context: Context) {
    runCatching {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      nm.cancel(NOTIF_ID)
    }
  }

  private fun saveReceivedPayload(context: Context, tr: IncomingTransfer): String {
    val directDir = resolveWritableDownloadDir(context)
    if (directDir != null) {
      return if (tr.isDir) {
        val targetDir = uniqueFile(directDir, tr.name)
        targetDir.mkdirs()
        unzipSafely(tr.tempFile, targetDir)
        tr.tempFile.delete()
        targetDir.name
      } else {
        val targetFile = uniqueFile(directDir, tr.name)
        tr.tempFile.copyTo(targetFile, overwrite = true)
        tr.tempFile.delete()
        targetFile.name
      }
    }

    // Android 10+ scoped storage fallback: write straight into public Downloads/MeridianRemote via MediaStore
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      if (tr.isDir) {
        val staging = File(context.cacheDir, "remote_unzip_${tr.id}")
        try {
          staging.mkdirs()
          unzipSafely(tr.tempFile, staging)
          saveDirectoryToMediaStore(context, staging, "${Environment.DIRECTORY_DOWNLOADS}/MeridianRemote/${tr.name}")
          return tr.name
        } finally {
          runCatching { staging.deleteRecursively() }
          runCatching { tr.tempFile.delete() }
        }
      } else {
        try {
          saveFileToMediaStore(context, tr.tempFile, "${Environment.DIRECTORY_DOWNLOADS}/MeridianRemote", tr.name)
          return tr.name
        } finally {
          runCatching { tr.tempFile.delete() }
        }
      }
    }

    // Final fallback: app-scoped external Downloads/MeridianRemote
    val fallback = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "MeridianRemote")
    fallback.mkdirs()
    return if (tr.isDir) {
      val targetDir = uniqueFile(fallback, tr.name)
      targetDir.mkdirs()
      unzipSafely(tr.tempFile, targetDir)
      tr.tempFile.delete()
      targetDir.name
    } else {
      val targetFile = uniqueFile(fallback, tr.name)
      tr.tempFile.copyTo(targetFile, overwrite = true)
      tr.tempFile.delete()
      targetFile.name
    }
  }

  private fun saveDirectoryToMediaStore(context: Context, dir: File, relBase: String) {
    val children = dir.listFiles() ?: return
    for (child in children) {
      if (child.isDirectory) {
        saveDirectoryToMediaStore(context, child, "$relBase/${child.name}")
      } else {
        saveFileToMediaStore(context, child, relBase, child.name)
      }
    }
  }

  private fun saveFileToMediaStore(context: Context, src: File, relPath: String, displayName: String) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val values = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, displayName)
      put(MediaStore.Downloads.RELATIVE_PATH, relPath)
      put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
      ?: throw IllegalStateException("không tạo được tệp trong Tải xuống")
    try {
      resolver.openOutputStream(uri)?.use { out ->
        FileInputStream(src).use { input -> input.copyTo(out) }
      } ?: throw IllegalStateException("không ghi được vào Tải xuống")
      values.clear()
      values.put(MediaStore.Downloads.IS_PENDING, 0)
      resolver.update(uri, values, null, null)
    } catch (e: Exception) {
      runCatching { resolver.delete(uri, null, null) }
      throw e
    }
  }

  private fun discardIncoming(tr: IncomingTransfer) {
    runCatching { tr.out.close() }
    runCatching { tr.tempFile.delete() }
  }

  @Synchronized
  fun cancelAllIncoming() {
    val items = incoming.values.toList()
    incoming.clear()
    items.forEach {
      runCatching { it.out.close() }
      runCatching { it.tempFile.delete() }
    }
  }

  private fun resolveWritableDownloadDir(context: Context): File? {
    downloadDirOverrideForTest?.let { override ->
      override.mkdirs()
      return override
    }
    val pub = runCatching {
      File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MeridianRemote")
    }.getOrNull()
    if (pub != null && (pub.exists() || pub.mkdirs()) && pub.canWrite()) {
      return pub
    }
    return null
  }

  private fun uniqueFile(dir: File, name: String): File {
    var candidate = File(dir, name)
    if (!candidate.exists()) return candidate
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var idx = 1
    while (candidate.exists()) {
      candidate = File(dir, "$base ($idx)$ext")
      idx++
    }
    return candidate
  }

  private fun zipLocalFolder(context: Context, folder: File): File {
    val zipFile = File(context.cacheDir, "remote_dir_${UUID.randomUUID()}.zip")
    ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
      fun walk(dir: File, prefix: String) {
        val children = dir.listFiles() ?: return
        for (child in children) {
          val entryName = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
          if (child.isDirectory) {
            zos.putNextEntry(ZipEntry("$entryName/"))
            zos.closeEntry()
            walk(child, entryName)
          } else {
            zos.putNextEntry(ZipEntry(entryName))
            FileInputStream(child).use { it.copyTo(zos) }
            zos.closeEntry()
          }
        }
      }
      walk(folder, "")
    }
    return zipFile
  }

  internal fun unzipSafely(zipFile: File, targetDir: File) {
    val canonicalTarget = targetDir.canonicalPath + File.separator
    ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
      var entry = zis.nextEntry
      while (entry != null) {
        val outFile = File(targetDir, entry.name)
        val canonicalOut = outFile.canonicalPath
        if (!canonicalOut.startsWith(canonicalTarget) && canonicalOut != targetDir.canonicalPath) {
          throw SecurityException("Đường dẫn nén không hợp lệ")
        }
        if (entry.isDirectory) {
          outFile.mkdirs()
        } else {
          outFile.parentFile?.mkdirs()
          FileOutputStream(outFile).use { zis.copyTo(it) }
        }
        zis.closeEntry()
        entry = zis.nextEntry
      }
    }
  }
}
