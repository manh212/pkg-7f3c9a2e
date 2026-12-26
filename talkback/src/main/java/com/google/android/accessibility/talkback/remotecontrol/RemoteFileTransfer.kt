package com.google.android.accessibility.talkback.remotecontrol

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream
import org.json.JSONObject

/**
 * Bidirectional, zero-server-retention, unlimited-size file and folder transfer over Remote Control.
 *
 * Features:
 * - WebRTC P2P "file" DataChannel with raw binary frames (64 KiB chunks, event-driven backpressure)
 *   and automatic VPS WebSocket fallback (84 KiB Base64 chunks under the 128 KiB frame cap).
 * - Direct streaming folder transfer (file-by-file with relative paths) and direct streaming
 *   writes into Downloads/MeridianRemote (or MediaStore.Downloads IS_PENDING=1), eliminating
 *   cacheDir zip/temp double-storage overhead.
 * - Offset resume (checkpointing via .meridian_part + SHA-256 prefix verification) and full
 *   SHA-256 end-to-end integrity verification.
 * - Dedicated background writer thread per transfer (off network callbacks) and receiver-side
 *   progress notification with "Hủy nhận" cancel action.
 */
object RemoteFileTransfer {
  private const val P2P_CHUNK_BYTES = 64 * 1024
  private const val WS_CHUNK_BYTES = 84 * 1024
  private const val WS_CHUNK_YIELD_MS = 2L
  private const val BINARY_MAGIC: Byte = 0x4D // 'M'
  private const val DEFAULT_PROGRESS_MIN_BYTES = 2L * 1024L * 1024L // Announce milestones for >= 2 MB
  private const val DEFAULT_ACK_WAIT_MS = 350L
  private const val RECV_QUEUE_CAPACITY = 64
  private const val NOTIF_CHANNEL_ID = "meridian_remote_file_transfer"
  private const val SEND_NOTIF_ID = 94120
  private const val RECV_NOTIF_ID = 94121
  private const val PART_SUFFIX = ".meridian_part"

  private val ioExecutor = Executors.newSingleThreadExecutor()
  private val recvWriterExecutor = Executors.newCachedThreadPool { r ->
    Thread(r, "MeridianFileRecvWriter").apply { isDaemon = true }
  }
  private val activeRecvWriters = java.util.concurrent.atomic.AtomicInteger(0)
  private val activeOutgoingId = AtomicReference<String?>(null)
  private val activeOutgoingBatchId = AtomicReference<String?>(null)
  private val activeOutgoingRoute = AtomicReference<RemoteControlManager.FileRoute?>(null)
  private val cancelledOutgoingIds = ConcurrentHashMap.newKeySet<String>()

  private data class ResumeAck(val offset: Long, val prefixSha: String)
  private class AckWaiter {
    val latch = CountDownLatch(1)
    @Volatile var ack: ResumeAck? = null
  }
  private val pendingAcks = ConcurrentHashMap<String, AckWaiter>()

  @Volatile internal var downloadDirOverrideForTest: File? = null
  @Volatile internal var progressMinBytesForTest: Long = DEFAULT_PROGRESS_MIN_BYTES
  @Volatile internal var progressMilestonesListenerForTest: ((String, Int) -> Unit)? = null
  @Volatile internal var ackWaitMsForTest: Long = DEFAULT_ACK_WAIT_MS

  private sealed class IncomingOp {
    class Chunk(val bytes: ByteArray) : IncomingOp()
    class Finish(val expectedSha256: String) : IncomingOp()
    object Reset : IncomingOp()
    class Abort(val deletePartial: Boolean, val announce: String?) : IncomingOp()
  }

  private class IncomingTransfer(
    val id: String,
    val name: String,
    val relPath: String,
    val isLegacyZipDir: Boolean,
    val expectedBytes: Long,
    val fileKey: String,
    val batchId: String,
    val batchName: String,
    val batchTotal: Long,
    val batchOffset: Long,
    val batchLast: Boolean,
    val partFile: File?,
    val finalTargetFile: File?,
    val mediaStoreUri: Uri?,
    var out: BufferedOutputStream,
    var digest: MessageDigest,
    var bytesReceived: Long = 0L,
    var lastAnnouncedMilestone: Int = 0,
    var lastNotifPct: Int = 0,
    val queue: LinkedBlockingQueue<IncomingOp> = LinkedBlockingQueue(RECV_QUEUE_CAPACITY),
    val closed: AtomicBoolean = AtomicBoolean(false),
  )

  private class BatchRecvState(
    var lastAnnouncedMilestone: Int = 0,
    var lastNotifPct: Int = 0,
  )

  private val incoming = ConcurrentHashMap<String, IncomingTransfer>()
  private val batchRecvStates = ConcurrentHashMap<String, BatchRecvState>()

  fun sendFileOrFolder(context: Context, file: File): Boolean {
    if (!RemoteControlManager.isFileTransferAllowed()) {
      RemoteControlManager.speakLocal("Chế độ kết nối hiện tại không cho phép gửi tệp.", interrupt = true)
      return false
    }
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
    val id = activeOutgoingId.get()
    val batchId = activeOutgoingBatchId.get()
    if (id == null && batchId == null) return false
    if (id != null) cancelledOutgoingIds.add(id)
    if (batchId != null) cancelledOutgoingIds.add(batchId)
    if (id != null) {
      pendingAcks.remove(id)?.latch?.countDown()
      val cancelFrame = JSONObject().put("t", "f_cancel").put("id", id).toString()
      activeOutgoingRoute.get()?.send(cancelFrame)
    }
    if (context != null) {
      dismissTransferNotification(context, SEND_NOTIF_ID)
    }
    RemoteControlManager.speakLocal("Đã hủy gửi tệp.", interrupt = true)
    return true
  }

  /** Cancels all active incoming transfers from the receiver side and notifies the sender. */
  fun cancelActiveIncomingTransfer(context: Context? = null): Boolean {
    val items = incoming.values.toList()
    if (items.isEmpty()) {
      if (context != null) dismissTransferNotification(context, RECV_NOTIF_ID)
      return false
    }
    for (tr in items) {
      if (incoming.remove(tr.id, tr)) {
        tr.closed.set(true)
        tr.queue.clear()
        tr.queue.offer(IncomingOp.Abort(deletePartial = true, announce = null))
        val cancelFrame = JSONObject().put("t", "f_cancel").put("id", tr.id).toString()
        RemoteControlManager.sendFastFrame(cancelFrame)
      }
    }
    batchRecvStates.clear()
    if (context != null) {
      dismissTransferNotification(context, RECV_NOTIF_ID)
    }
    RemoteControlManager.speakLocal("Đã hủy nhận tệp.", interrupt = true)
    return true
  }

  fun hasActiveOutgoingTransfer(): Boolean = activeOutgoingId.get() != null || activeOutgoingBatchId.get() != null

  fun hasActiveIncomingTransfer(): Boolean = incoming.isNotEmpty()

  internal fun sendFileOrFolderSyncForTest(context: Context, file: File): Boolean {
    if (!RemoteControlManager.isFileTransferAllowed()) {
      return false
    }
    val session = RemoteControlManager.captureFileSession() ?: return false
    if (!file.exists()) return false
    sendFileOrFolderInternal(context.applicationContext ?: context, file, session)
    return true
  }

  internal fun enqueueForTest(task: () -> Unit) {
    ioExecutor.execute { task() }
  }

  internal fun awaitIdleForTest(timeoutMs: Long = 5000L): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    val ioLatch = CountDownLatch(1)
    ioExecutor.execute { ioLatch.countDown() }
    if (!ioLatch.await(timeoutMs, TimeUnit.MILLISECONDS)) return false
    while (activeRecvWriters.get() > 0 && System.currentTimeMillis() < deadline) {
      runCatching { Thread.sleep(10L) }
    }
    return activeRecvWriters.get() == 0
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

  internal fun sanitizeRelativePath(rawRel: String): String? {
    val normalized = rawRel.replace('\\', '/').trim('/')
    if (normalized.isEmpty()) return null
    val parts = normalized.split('/')
    val cleanParts = mutableListOf<String>()
    for (part in parts) {
      val trimmed = part.trim()
      if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return null
      val safe = trimmed.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
      if (safe.isEmpty() || safe == "." || safe == "..") return null
      cleanParts.add(safe)
    }
    return cleanParts.joinToString("/")
  }

  internal fun computeFileKey(relOrName: String, size: Long, lastModified: Long): String {
    val md = MessageDigest.getInstance("SHA-256")
    md.update("$relOrName|$size|$lastModified".toByteArray(StandardCharsets.UTF_8))
    return bytesToHex(md.digest()).substring(0, 16)
  }

  private fun bytesToHex(bytes: ByteArray): String {
    val chars = CharArray(bytes.size * 2)
    val hex = "0123456789abcdef"
    for (i in bytes.indices) {
      val v = bytes[i].toInt() and 0xFF
      chars[i * 2] = hex[v ushr 4]
      chars[i * 2 + 1] = hex[v and 0x0F]
    }
    return String(chars)
  }

  private fun sendFileOrFolderInternal(app: Context, file: File, session: RemoteControlManager.FileSession) {
    if (!RemoteControlManager.isCurrentFileSession(session)) {
      RemoteControlManager.speakLocal("Đã hủy gửi ${file.name} vì phiên kết nối đã thay đổi.", interrupt = true)
      return
    }
    try {
      if (file.isDirectory) {
        streamFolderDirectly(app, file, session)
      } else {
        streamSingleFile(
          app = app,
          payloadFile = file,
          displayName = file.name,
          relPath = "",
          session = session,
          batchId = "",
          batchName = "",
          batchTotal = file.length(),
          batchOffset = 0L,
          batchLast = true,
          batchMilestoneState = null,
          batchNotifPctState = null,
        )
      }
    } catch (e: Exception) {
      dismissTransferNotification(app, SEND_NOTIF_ID)
      RemoteControlManager.speakLocal("Không thể gửi ${file.name}: ${e.message ?: "lỗi đọc tệp"}.", interrupt = true)
    }
  }

  private fun streamFolderDirectly(app: Context, folder: File, session: RemoteControlManager.FileSession) {
    val files = mutableListOf<Pair<File, String>>()
    val emptyDirs = mutableListOf<String>()
    fun walk(dir: File, prefix: String) {
      val children = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
      if (children.isEmpty()) {
        emptyDirs.add(prefix)
        return
      }
      for (child in children) {
        val rel = "$prefix/${child.name}"
        if (child.isDirectory) {
          walk(child, rel)
        } else if (child.isFile) {
          files.add(child to rel)
        }
      }
    }
    walk(folder, folder.name)

    val route = RemoteControlManager.openFileRoute(session)
    if (route == null) {
      RemoteControlManager.speakLocal("Đã hủy gửi thư mục ${folder.name} vì phiên kết nối đã thay đổi.", interrupt = true)
      return
    }

    val batchId = UUID.randomUUID().toString().substring(0, 8)
    activeOutgoingBatchId.set(batchId)
    activeOutgoingRoute.set(route)
    cancelledOutgoingIds.remove(batchId)
    val totalBytes = files.sumOf { it.first.length() }
    val milestoneRef = intArrayOf(0)
    val notifPctRef = intArrayOf(0)

    updateTransferNotification(app, SEND_NOTIF_ID, folder.name, 0, isReceive = false)
    RemoteControlManager.speakLocal("Đang gửi thư mục ${folder.name} sang thiết bị kia…", interrupt = true)

    try {
      for (emptyRel in emptyDirs) {
        if (cancelledOutgoingIds.contains(batchId)) return
        val mkdirMsg = JSONObject()
          .put("t", "f_mkdir")
          .put("id", batchId)
          .put("rel", emptyRel)
          .toString()
        route.send(mkdirMsg)
      }

      if (files.isEmpty()) {
        RemoteControlManager.speakLocal("Đã gửi xong thư mục ${folder.name}.", interrupt = true)
        return
      }

      var sentAcrossBatch = 0L
      for (idx in files.indices) {
        if (cancelledOutgoingIds.contains(batchId)) return
        val (childFile, relPath) = files[idx]
        val ok = streamSingleFile(
          app = app,
          payloadFile = childFile,
          displayName = childFile.name,
          relPath = relPath,
          session = session,
          batchId = batchId,
          batchName = folder.name,
          batchTotal = totalBytes,
          batchOffset = sentAcrossBatch,
          batchLast = idx == files.lastIndex,
          batchMilestoneState = milestoneRef,
          batchNotifPctState = notifPctRef,
        )
        if (!ok) return
        sentAcrossBatch += childFile.length()
      }
      if (!cancelledOutgoingIds.contains(batchId)) {
        RemoteControlManager.speakLocal("Đã gửi xong thư mục ${folder.name}.", interrupt = true)
      }
    } finally {
      activeOutgoingBatchId.compareAndSet(batchId, null)
      activeOutgoingRoute.compareAndSet(route, null)
      cancelledOutgoingIds.remove(batchId)
      dismissTransferNotification(app, SEND_NOTIF_ID)
    }
  }

  private fun streamSingleFile(
    app: Context,
    payloadFile: File,
    displayName: String,
    relPath: String,
    session: RemoteControlManager.FileSession,
    batchId: String,
    batchName: String,
    batchTotal: Long,
    batchOffset: Long,
    batchLast: Boolean,
    batchMilestoneState: IntArray?,
    batchNotifPctState: IntArray?,
  ): Boolean {
    val isStandalone = batchId.isEmpty()
    val size = payloadFile.length()
    val id = UUID.randomUUID().toString().substring(0, 8)
    val label = "tệp $displayName"
    val route = RemoteControlManager.openFileRoute(session)
    if (route == null) {
      if (isStandalone) {
        RemoteControlManager.speakLocal("Đã hủy gửi $label vì phiên kết nối đã thay đổi.", interrupt = true)
      }
      return false
    }

    val fileKey = computeFileKey(relPath.ifEmpty { displayName }, size, payloadFile.lastModified())
    val ackWaiter = AckWaiter()
    pendingAcks[id] = ackWaiter

    activeOutgoingId.set(id)
    activeOutgoingRoute.set(route)
    cancelledOutgoingIds.remove(id)
    if (isStandalone) {
      updateTransferNotification(app, SEND_NOTIF_ID, displayName, 0, isReceive = false)
      RemoteControlManager.speakLocal("Đang gửi $label sang thiết bị kia…", interrupt = true)
    }

    try {
      val startMsg = JSONObject()
        .put("t", "f0")
        .put("id", id)
        .put("name", displayName)
        .put("dir", false)
        .put("size", size)
        .put("key", fileKey)
      if (relPath.isNotEmpty()) startMsg.put("rel", relPath)
      if (batchId.isNotEmpty()) {
        startMsg.put("batch", batchId)
        startMsg.put("batchName", batchName)
        startMsg.put("batchTotal", batchTotal)
        startMsg.put("batchOffset", batchOffset)
        startMsg.put("batchLast", batchLast)
      }
      if (!route.send(startMsg.toString())) {
        RemoteControlManager.speakLocal("Mất kết nối khi bắt đầu gửi ${if (isStandalone) label else "thư mục $batchName"}.", interrupt = true)
        return false
      }

      // Wait briefly for receiver's resume checkpoint ACK (f_ack)
      val waitMs = ackWaitMsForTest
      if (waitMs > 0L) {
        runCatching { ackWaiter.latch.await(waitMs, TimeUnit.MILLISECONDS) }
      }
      pendingAcks.remove(id)
      if (isCancelled(id, batchId)) return false

      val useBinaryP2p = route.usesP2p && route.sendBinary != null
      val chunkSize = if (useBinaryP2p) P2P_CHUNK_BYTES else WS_CHUNK_BYTES
      val buf = ByteArray(chunkSize)
      val sha256 = MessageDigest.getInstance("SHA-256")
      var sentBytes = 0L
      val milestoneState = batchMilestoneState ?: intArrayOf(0)
      val notifPctState = batchNotifPctState ?: intArrayOf(0)
      val progressTotal = if (isStandalone) size else batchTotal
      val notifTitleName = if (isStandalone) displayName else batchName

      val ack = ackWaiter.ack
      var resumeOffset = 0L
      if (ack != null && ack.offset in 1L until size && ack.prefixSha.isNotEmpty()) {
        // Verify prefix SHA-256 matches before skipping already-received bytes
        val prefixDigest = MessageDigest.getInstance("SHA-256")
        var remaining = ack.offset
        BufferedInputStream(FileInputStream(payloadFile)).use { verifyIn ->
          while (remaining > 0L) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val n = verifyIn.read(buf, 0, toRead)
            if (n <= 0) break
            prefixDigest.update(buf, 0, n)
            remaining -= n
          }
        }
        val localPrefixSha = bytesToHex(prefixDigest.digest())
        if (remaining == 0L && localPrefixSha.equals(ack.prefixSha, ignoreCase = true)) {
          resumeOffset = ack.offset
        } else {
          // File changed since partial transfer; ask receiver to truncate to 0
          route.send(JSONObject().put("t", "f_reset").put("id", id).toString())
        }
      }

      BufferedInputStream(FileInputStream(payloadFile)).use { input ->
        if (resumeOffset > 0L) {
          var toSkip = resumeOffset
          while (toSkip > 0L) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), toSkip).toInt())
            if (n <= 0) break
            sha256.update(buf, 0, n)
            toSkip -= n
          }
          sentBytes = resumeOffset
        }

        while (true) {
          if (isCancelled(id, batchId)) return false
          val n = input.read(buf)
          if (n <= 0) break
          sha256.update(buf, 0, n)

          if (useBinaryP2p) {
            route.waitForBuffer()
            if (isCancelled(id, batchId)) return false
            val packet = encodeBinaryChunk(id, buf, n)
            if (!route.sendBinary!!.invoke(packet)) {
              if (!isCancelled(id, batchId)) {
                RemoteControlManager.speakLocal("Đã gián đoạn khi gửi ${if (isStandalone) label else "thư mục $batchName"}.", interrupt = true)
              }
              return false
            }
          } else {
            val b64 = Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)
            val chunkMsg = JSONObject()
              .put("t", "f1")
              .put("id", id)
              .put("d", b64)
              .toString()
            if (!route.send(chunkMsg)) {
              if (!isCancelled(id, batchId)) {
                RemoteControlManager.speakLocal("Đã gián đoạn khi gửi ${if (isStandalone) label else "thư mục $batchName"}.", interrupt = true)
              }
              return false
            }
            Thread.sleep(WS_CHUNK_YIELD_MS)
          }

          sentBytes += n
          if (progressTotal > 0L) {
            val cumulative = batchOffset + sentBytes
            val pct = ((cumulative * 100L) / progressTotal).toInt().coerceIn(0, 100)
            if (pct - notifPctState[0] >= 5) {
              notifPctState[0] = pct
              updateTransferNotification(app, SEND_NOTIF_ID, notifTitleName, pct, isReceive = false)
            }
            if (progressTotal >= progressMinBytesForTest) {
              val nextMilestone = nextMilestoneFor(pct, milestoneState[0])
              if (nextMilestone > 0) {
                milestoneState[0] = nextMilestone
                progressMilestonesListenerForTest?.invoke("send", nextMilestone)
                RemoteControlManager.speakLocal("Đã gửi $nextMilestone phần trăm.", interrupt = false)
              }
            }
          }
        }
      }

      if (isCancelled(id, batchId)) return false
      val fullSha256 = bytesToHex(sha256.digest())
      val endMsg = JSONObject()
        .put("t", "f2")
        .put("id", id)
        .put("sha256", fullSha256)
        .toString()
      if (!route.send(endMsg)) {
        RemoteControlManager.speakLocal("Đã gián đoạn khi gửi ${if (isStandalone) label else "thư mục $batchName"}.", interrupt = true)
        return false
      }
      if (isStandalone) {
        RemoteControlManager.speakLocal("Đã gửi xong $label.", interrupt = true)
      }
      return true
    } finally {
      pendingAcks.remove(id)
      activeOutgoingId.compareAndSet(id, null)
      if (isStandalone) {
        activeOutgoingRoute.compareAndSet(route, null)
        dismissTransferNotification(app, SEND_NOTIF_ID)
      }
      cancelledOutgoingIds.remove(id)
    }
  }

  private fun isCancelled(id: String, batchId: String): Boolean =
    cancelledOutgoingIds.contains(id) || (batchId.isNotEmpty() && cancelledOutgoingIds.contains(batchId))

  private fun nextMilestoneFor(pct: Int, lastMilestone: Int): Int = when {
    pct >= 75 && lastMilestone < 75 -> 75
    pct >= 50 && lastMilestone < 50 -> 50
    pct >= 25 && lastMilestone < 25 -> 25
    else -> 0
  }

  /**
   * Non-blocking network callback entry point for binary P2P chunks.
   * Enqueues the chunk onto the transfer's bounded queue for background disk writing.
   */
  fun handleIncomingBinary(context: Context, packet: ByteArray) {
    val decoded = decodeBinaryChunk(packet) ?: return
    val (id, bytes) = decoded
    val tr = incoming[id] ?: return
    if (tr.closed.get()) return
    enqueueIncomingOp(tr, IncomingOp.Chunk(bytes))
  }

  /**
   * Handles incoming file transfer control/data frames without doing blocking disk I/O
   * on the WebRTC/WebSocket callback thread.
   */
  fun handleIncomingFrame(context: Context, type: String, data: JSONObject) {
    val app = context.applicationContext ?: context
    val id = data.optString("id")
    if (!id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) return
    when (type) {
      "f_ack" -> {
        val waiter = pendingAcks[id] ?: return
        waiter.ack = ResumeAck(
          offset = data.optLong("offset", 0L).coerceAtLeast(0L),
          prefixSha = data.optString("prefixSha", ""),
        )
        waiter.latch.countDown()
      }
      "f_mkdir" -> {
        val rel = sanitizeRelativePath(data.optString("rel", "")) ?: return
        activeRecvWriters.incrementAndGet()
        recvWriterExecutor.execute {
          try {
            val root = resolveWritableDownloadDir(app) ?: resolveAppFallbackDir(app)
            runCatching {
              val dir = resolveSafeChild(root, rel)
              dir.mkdirs()
            }
          } finally {
            activeRecvWriters.decrementAndGet()
          }
        }
      }
      "f0" -> {
        val rawName = data.optString("name", "tep_nhan").replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        val safeName = rawName.ifEmpty { "tep_nhan" }
        val isLegacyZipDir = data.optBoolean("dir", false)
        val expectedBytes = data.optLong("size", -1L)
        if (expectedBytes < 0L || incoming.containsKey(id)) return
        if (safeName == "." || safeName == "..") return

        val rawRel = data.optString("rel", "")
        val relPath = if (rawRel.isNotEmpty()) {
          sanitizeRelativePath(rawRel) ?: return
        } else {
          ""
        }
        val rawKey = data.optString("key", "").replace(Regex("[^A-Za-z0-9_-]"), "").take(32)
        val fileKey = rawKey.ifEmpty { id }
        val batchId = data.optString("batch", "")
        val batchName = data.optString("batchName", "").replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        val batchTotal = data.optLong("batchTotal", expectedBytes)
        val batchOffset = data.optLong("batchOffset", 0L)
        val batchLast = data.optBoolean("batchLast", true)

        openIncomingTransfer(
          app = app,
          id = id,
          safeName = safeName,
          relPath = relPath,
          isLegacyZipDir = isLegacyZipDir,
          expectedBytes = expectedBytes,
          fileKey = fileKey,
          batchId = batchId,
          batchName = batchName,
          batchTotal = batchTotal,
          batchOffset = batchOffset,
          batchLast = batchLast,
        )
      }
      "f1" -> {
        val tr = incoming[id] ?: return
        if (tr.closed.get()) return
        val b64 = data.optString("d")
        if (b64.isEmpty()) return
        val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
        enqueueIncomingOp(tr, IncomingOp.Chunk(bytes))
      }
      "f_reset" -> {
        val tr = incoming[id] ?: return
        if (tr.closed.get()) return
        enqueueIncomingOp(tr, IncomingOp.Reset)
      }
      "f_cancel" -> {
        // Could be peer cancelling our outgoing transfer OR peer cancelling their send to us
        if (activeOutgoingId.get() == id) {
          cancelledOutgoingIds.add(id)
          activeOutgoingBatchId.get()?.let { cancelledOutgoingIds.add(it) }
          pendingAcks.remove(id)?.latch?.countDown()
          dismissTransferNotification(app, SEND_NOTIF_ID)
          RemoteControlManager.speakLocal("Thiết bị kia đã hủy nhận tệp.", interrupt = true)
          return
        }
        val tr = incoming.remove(id) ?: return
        tr.closed.set(true)
        tr.queue.clear()
        tr.queue.offer(
          IncomingOp.Abort(
            deletePartial = true,
            announce = "Thiết bị kia đã hủy gửi ${tr.batchName.ifEmpty { tr.name }}.",
          )
        )
      }
      "f2" -> {
        val tr = incoming[id] ?: return
        if (tr.closed.get()) return
        val expectedSha = data.optString("sha256", "")
        enqueueIncomingOp(tr, IncomingOp.Finish(expectedSha))
      }
    }
  }

  private fun openIncomingTransfer(
    app: Context,
    id: String,
    safeName: String,
    relPath: String,
    isLegacyZipDir: Boolean,
    expectedBytes: Long,
    fileKey: String,
    batchId: String,
    batchName: String,
    batchTotal: Long,
    batchOffset: Long,
    batchLast: Boolean,
  ) {
    runCatching {
      val digest = MessageDigest.getInstance("SHA-256")
      var existingOffset = 0L
      var prefixSha = ""
      var partFile: File? = null
      var finalTargetFile: File? = null
      var mediaStoreUri: Uri? = null
      val outStream: OutputStream

      val directDir = resolveWritableDownloadDir(app)
      if (isLegacyZipDir) {
        // Backward compatibility for older peers that send folders as zips
        val temp = File(app.cacheDir, "remote_recv_$id.tmp")
        partFile = temp
        outStream = FileOutputStream(temp)
      } else if (directDir != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        val baseDir = directDir ?: resolveAppFallbackDir(app)
        val targetFile = if (relPath.isNotEmpty()) {
          resolveSafeChild(baseDir, relPath).also { it.parentFile?.mkdirs() }
        } else {
          File(baseDir, safeName)
        }
        val parentDir = targetFile.parentFile ?: baseDir
        parentDir.mkdirs()
        val pFile = File(parentDir, ".${safeName}.${fileKey}$PART_SUFFIX")
        partFile = pFile
        finalTargetFile = targetFile

        if (pFile.exists() && pFile.length() in 1L until expectedBytes) {
          val prefixDigest = MessageDigest.getInstance("SHA-256")
          val buf = ByteArray(64 * 1024)
          BufferedInputStream(FileInputStream(pFile)).use { existingIn ->
            while (true) {
              val n = existingIn.read(buf)
              if (n <= 0) break
              digest.update(buf, 0, n)
              prefixDigest.update(buf, 0, n)
              existingOffset += n
            }
          }
          prefixSha = bytesToHex(prefixDigest.digest())
          outStream = FileOutputStream(pFile, /* append = */ true)
        } else {
          outStream = FileOutputStream(pFile, /* append = */ false)
        }
      } else {
        // Android 10+ scoped storage: stream directly into MediaStore.Downloads (IS_PENDING=1)
        val relSubDir = if (relPath.contains('/')) {
          "${Environment.DIRECTORY_DOWNLOADS}/MeridianRemote/${relPath.substringBeforeLast('/')}"
        } else {
          "${Environment.DIRECTORY_DOWNLOADS}/MeridianRemote"
        }
        val values = ContentValues().apply {
          put(MediaStore.Downloads.DISPLAY_NAME, safeName)
          put(MediaStore.Downloads.RELATIVE_PATH, relSubDir)
          put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
          ?: throw IllegalStateException("không tạo được tệp trong Tải xuống")
        mediaStoreUri = uri
        outStream = app.contentResolver.openOutputStream(uri)
          ?: throw IllegalStateException("không mở được luồng ghi vào Tải xuống")
      }

      val tr = IncomingTransfer(
        id = id,
        name = safeName,
        relPath = relPath,
        isLegacyZipDir = isLegacyZipDir,
        expectedBytes = expectedBytes,
        fileKey = fileKey,
        batchId = batchId,
        batchName = batchName,
        batchTotal = batchTotal,
        batchOffset = batchOffset,
        batchLast = batchLast,
        partFile = partFile,
        finalTargetFile = finalTargetFile,
        mediaStoreUri = mediaStoreUri,
        out = BufferedOutputStream(outStream, 64 * 1024),
        digest = digest,
        bytesReceived = existingOffset,
      )
      incoming[id] = tr

      // Send resume checkpoint ACK back to sender immediately
      val ackMsg = JSONObject()
        .put("t", "f_ack")
        .put("id", id)
        .put("offset", existingOffset)
      if (prefixSha.isNotEmpty()) ackMsg.put("prefixSha", prefixSha)
      RemoteControlManager.sendFastFrame(ackMsg.toString())

      val isFirstInBatch = batchId.isEmpty() || batchRecvStates.putIfAbsent(batchId, BatchRecvState()) == null
      if (isFirstInBatch) {
        val notifName = batchName.ifEmpty { safeName }
        updateTransferNotification(app, RECV_NOTIF_ID, notifName, 0, isReceive = true)
        val label = when {
          batchName.isNotEmpty() -> "thư mục $batchName"
          isLegacyZipDir -> "thư mục $safeName"
          else -> "tệp $safeName"
        }
        RemoteControlManager.speakLocal("Đang nhận $label từ thiết bị kia…", interrupt = true)
      }

      // Start background writer loop for this transfer on recvWriterExecutor
      activeRecvWriters.incrementAndGet()
      recvWriterExecutor.execute {
        try {
          drainIncomingTransfer(app, tr)
        } finally {
          activeRecvWriters.decrementAndGet()
        }
      }
    }
  }

  private fun enqueueIncomingOp(tr: IncomingTransfer, op: IncomingOp) {
    // Bounded queue provides natural backpressure without blocking indefinitely on closed transfers
    while (!tr.closed.get()) {
      if (tr.queue.offer(op, 50L, TimeUnit.MILLISECONDS)) return
    }
  }

  private fun drainIncomingTransfer(app: Context, tr: IncomingTransfer) {
    try {
      while (true) {
        val op = tr.queue.take()
        when (op) {
          is IncomingOp.Chunk -> {
            val bytes = op.bytes
            if (bytes.size.toLong() > tr.expectedBytes - tr.bytesReceived) {
              incoming.remove(tr.id, tr)
              tr.closed.set(true)
              discardIncoming(app, tr, deletePartial = true)
              dismissTransferNotification(app, RECV_NOTIF_ID)
              RemoteControlManager.speakLocal("Không nhận đủ dữ liệu ${tr.name}.", interrupt = true)
              return
            }
            tr.out.write(bytes)
            tr.digest.update(bytes)
            tr.bytesReceived += bytes.size
            reportReceiveProgress(app, tr)
          }

          is IncomingOp.Reset -> {
            runCatching { tr.out.close() }
            val pFile = tr.partFile
            if (pFile != null) {
              tr.out = BufferedOutputStream(FileOutputStream(pFile, /* append = */ false), 64 * 1024)
              tr.digest = MessageDigest.getInstance("SHA-256")
              tr.bytesReceived = 0L
            }
          }

          is IncomingOp.Abort -> {
            incoming.remove(tr.id, tr)
            tr.closed.set(true)
            discardIncoming(app, tr, deletePartial = op.deletePartial)
            if (tr.batchId.isNotEmpty()) batchRecvStates.remove(tr.batchId)
            if (incoming.isEmpty()) dismissTransferNotification(app, RECV_NOTIF_ID)
            if (op.announce != null) {
              RemoteControlManager.speakLocal(op.announce, interrupt = true)
            }
            return
          }

          is IncomingOp.Finish -> {
            incoming.remove(tr.id, tr)
            tr.closed.set(true)
            if (tr.bytesReceived != tr.expectedBytes) {
              discardIncoming(app, tr, deletePartial = true)
              if (tr.batchId.isNotEmpty()) batchRecvStates.remove(tr.batchId)
              if (incoming.isEmpty()) dismissTransferNotification(app, RECV_NOTIF_ID)
              RemoteControlManager.speakLocal("Không nhận đủ dữ liệu ${tr.name}.", interrupt = true)
              return
            }
            val actualSha = bytesToHex(tr.digest.digest())
            if (op.expectedSha256.isNotEmpty() && !actualSha.equals(op.expectedSha256, ignoreCase = true)) {
              discardIncoming(app, tr, deletePartial = true)
              if (tr.batchId.isNotEmpty()) batchRecvStates.remove(tr.batchId)
              if (incoming.isEmpty()) dismissTransferNotification(app, RECV_NOTIF_ID)
              RemoteControlManager.speakLocal("Tệp ${tr.name} bị lỗi kiểm tra toàn vẹn, đã hủy lưu.", interrupt = true)
              return
            }
            try {
              tr.out.flush()
              tr.out.close()
              val savedName = finalizeReceivedPayload(app, tr)
              if (tr.batchId.isEmpty() || tr.batchLast) {
                if (tr.batchId.isNotEmpty()) batchRecvStates.remove(tr.batchId)
                if (incoming.isEmpty()) dismissTransferNotification(app, RECV_NOTIF_ID)
                val label = when {
                  tr.batchName.isNotEmpty() -> "thư mục ${tr.batchName}"
                  tr.isLegacyZipDir -> "thư mục $savedName"
                  else -> "tệp $savedName"
                }
                RemoteControlManager.speakLocal(
                  "Đã nhận xong $label vào thư mục Tải xuống MeridianRemote.",
                  interrupt = true,
                )
              }
            } catch (e: Exception) {
              discardIncoming(app, tr, deletePartial = true)
              if (incoming.isEmpty()) dismissTransferNotification(app, RECV_NOTIF_ID)
              RemoteControlManager.speakLocal("Lỗi lưu dữ liệu nhận được: ${e.message ?: "không rõ"}.", interrupt = true)
            }
            return
          }
        }
      }
    } catch (e: Exception) {
      incoming.remove(tr.id, tr)
      tr.closed.set(true)
      discardIncoming(app, tr, deletePartial = false)
      if (incoming.isEmpty()) dismissTransferNotification(app, RECV_NOTIF_ID)
    }
  }

  private fun reportReceiveProgress(app: Context, tr: IncomingTransfer) {
    val total = if (tr.batchId.isNotEmpty()) tr.batchTotal else tr.expectedBytes
    if (total <= 0L) return
    val cumulative = if (tr.batchId.isNotEmpty()) tr.batchOffset + tr.bytesReceived else tr.bytesReceived
    val pct = ((cumulative * 100L) / total).toInt().coerceIn(0, 100)
    val notifTitleName = tr.batchName.ifEmpty { tr.name }

    val batchState = if (tr.batchId.isNotEmpty()) batchRecvStates[tr.batchId] else null
    val prevNotifPct = batchState?.lastNotifPct ?: tr.lastNotifPct
    if (pct - prevNotifPct >= 5) {
      if (batchState != null) batchState.lastNotifPct = pct else tr.lastNotifPct = pct
      updateTransferNotification(app, RECV_NOTIF_ID, notifTitleName, pct, isReceive = true)
    }

    if (total >= progressMinBytesForTest) {
      val prevMilestone = batchState?.lastAnnouncedMilestone ?: tr.lastAnnouncedMilestone
      val nextMilestone = nextMilestoneFor(pct, prevMilestone)
      if (nextMilestone > 0) {
        if (batchState != null) batchState.lastAnnouncedMilestone = nextMilestone else tr.lastAnnouncedMilestone = nextMilestone
        progressMilestonesListenerForTest?.invoke("recv", nextMilestone)
        RemoteControlManager.speakLocal("Đã nhận $nextMilestone phần trăm.", interrupt = false)
      }
    }
  }

  private fun finalizeReceivedPayload(app: Context, tr: IncomingTransfer): String {
    if (tr.isLegacyZipDir && tr.partFile != null) {
      val targetBase = resolveWritableDownloadDir(app) ?: resolveAppFallbackDir(app)
      val targetDir = uniqueFile(targetBase, tr.name)
      targetDir.mkdirs()
      unzipSafely(tr.partFile, targetDir)
      tr.partFile.delete()
      return targetDir.name
    }

    val uri = tr.mediaStoreUri
    if (uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
      app.contentResolver.update(uri, values, null, null)
      return tr.name
    }

    val part = tr.partFile ?: throw IllegalStateException("thiếu tệp tạm")
    val desired = tr.finalTargetFile ?: throw IllegalStateException("thiếu tệp đích")
    val finalFile = if (tr.relPath.isNotEmpty()) {
      desired
    } else {
      uniqueFile(desired.parentFile ?: resolveAppFallbackDir(app), desired.name)
    }
    finalFile.parentFile?.mkdirs()
    if (finalFile.exists()) finalFile.delete()
    if (!part.renameTo(finalFile)) {
      // Fallback only if renameTo fails across mount points
      part.copyTo(finalFile, overwrite = true)
      part.delete()
    }
    return finalFile.name
  }

  private fun discardIncoming(app: Context, tr: IncomingTransfer, deletePartial: Boolean) {
    runCatching { tr.out.close() }
    if (deletePartial) {
      runCatching { tr.partFile?.delete() }
      tr.mediaStoreUri?.let { uri ->
        runCatching { app.contentResolver.delete(uri, null, null) }
      }
    }
  }

  /**
   * Called on unexpected session disconnect: closes open streams cleanly while preserving
   * `.meridian_part` files on disk so re-sending after reconnect can resume from the saved offset.
   */
  fun cancelAllIncoming() {
    val items = incoming.values.toList()
    incoming.clear()
    batchRecvStates.clear()
    items.forEach { tr ->
      tr.closed.set(true)
      tr.queue.clear()
      tr.queue.offer(IncomingOp.Abort(deletePartial = false, announce = null))
    }
  }

  private fun updateTransferNotification(
    context: Context,
    notifId: Int,
    name: String,
    pct: Int,
    isReceive: Boolean,
  ) {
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
      val cancelIntent = Intent(context, RemoteFileCancelReceiver::class.java).apply {
        putExtra(
          RemoteFileCancelReceiver.EXTRA_DIRECTION,
          if (isReceive) RemoteFileCancelReceiver.DIRECTION_RECV else RemoteFileCancelReceiver.DIRECTION_SEND,
        )
      }
      val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      } else {
        PendingIntent.FLAG_UPDATE_CURRENT
      }
      val reqCode = if (isReceive) 2 else 1
      val cancelPi = PendingIntent.getBroadcast(context, reqCode, cancelIntent, flags)
      val icon = if (isReceive) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_upload
      val title = if (isReceive) "Đang nhận $name ($pct%)" else "Đang gửi $name ($pct%)"
      val cancelLabel = if (isReceive) "Hủy nhận" else "Hủy gửi"
      val notif = NotificationCompat.Builder(context, NOTIF_CHANNEL_ID)
        .setSmallIcon(icon)
        .setContentTitle(title)
        .setProgress(100, pct, pct == 0)
        .setOngoing(true)
        .setSilent(true)
        .addAction(0, cancelLabel, cancelPi)
        .build()
      nm.notify(notifId, notif)
    }
  }

  private fun dismissTransferNotification(context: Context, notifId: Int) {
    runCatching {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      nm.cancel(notifId)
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

  private fun resolveAppFallbackDir(context: Context): File {
    val fallback = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "MeridianRemote")
    fallback.mkdirs()
    return fallback
  }

  private fun resolveSafeChild(root: File, relPath: String): File {
    val canonicalRoot = root.canonicalPath + File.separator
    val target = File(root, relPath)
    val canonicalTarget = target.canonicalPath
    if (!canonicalTarget.startsWith(canonicalRoot) && canonicalTarget != root.canonicalPath) {
      throw SecurityException("Đường dẫn tệp không hợp lệ")
    }
    return target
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
