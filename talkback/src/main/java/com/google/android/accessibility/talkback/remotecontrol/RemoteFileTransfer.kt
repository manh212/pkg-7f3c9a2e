package com.google.android.accessibility.talkback.remotecontrol

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import android.util.Base64
import android.provider.DocumentsContract
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONObject

/**
 * Bidirectional, zero-server-retention file and folder transfer over the active Remote Control
 * WebSocket. Uses 48KB raw chunks (~64KB base64, well below the 128KB frame cap) with tiny pacing
 * yields so remote navigation, touch exploration, and speech stay ultra-responsive.
 */
object RemoteFileTransfer {
  private const val CHUNK_BYTES = 48 * 1024
  private const val MAX_TRANSFER_BYTES = 100L * 1024L * 1024L // 100 MB safety cap
  private const val CHUNK_YIELD_MS = 6L

  private val ioExecutor = Executors.newSingleThreadExecutor()

  private class IncomingTransfer(
    val id: String,
    val name: String,
    val isDir: Boolean,
    val tempFile: File,
    val out: BufferedOutputStream,
    var bytesReceived: Long = 0L,
  )

  private val incoming = ConcurrentHashMap<String, IncomingTransfer>()

  fun sendFileOrFolder(context: Context, file: File): Boolean {
    if (!RemoteControlManager.isConnected() || !file.exists()) return false
    val app = context.applicationContext
    ioExecutor.execute {
      try {
        val isDir = file.isDirectory
        val payloadFile = if (isDir) zipLocalFolder(app, file) else file
        try {
          streamFile(app, payloadFile, file.name, isDir)
        } finally {
          if (isDir) runCatching { payloadFile.delete() }
        }
      } catch (e: Exception) {
        RemoteControlManager.speakLocal("Không thể gửi ${file.name}: ${e.message ?: "lỗi đọc tệp"}.", interrupt = true)
      }
    }
    return true
  }

  fun sendDocumentUri(context: Context, uri: Uri): Boolean {
    if (!RemoteControlManager.isConnected()) return false
    val app = context.applicationContext
    ioExecutor.execute {
      try {
        val name = queryDisplayName(app, uri) ?: "tep_gui_${System.currentTimeMillis()}"
        val temp = File(app.cacheDir, "remote_send_${UUID.randomUUID()}.bin")
        try {
          app.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(temp).use { output ->
              copyLimited(input, output)
            }
          } ?: throw IllegalStateException("không mở được tệp")
          streamFile(app, temp, name, isDir = false)
        } finally {
          runCatching { temp.delete() }
        }
      } catch (e: Exception) {
        RemoteControlManager.speakLocal("Không thể gửi tệp: ${e.message ?: "lỗi đọc tệp"}.", interrupt = true)
      }
    }
    return true
  }

  fun sendFolderTreeUri(context: Context, treeUri: Uri): Boolean {
    if (!RemoteControlManager.isConnected()) return false
    val app = context.applicationContext
    ioExecutor.execute {
      try {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val folderName = queryDisplayName(app, rootDocUri)?.takeIf { it.isNotBlank() }
          ?: rootDocId.substringAfterLast('/').substringAfterLast(':').ifBlank { "ThuMuc_${System.currentTimeMillis()}" }
        val zipFile = File(app.cacheDir, "remote_dir_${UUID.randomUUID()}.zip")
        try {
          ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            zipDocumentTree(app, treeUri, rootDocId, "", zos)
          }
          streamFile(app, zipFile, folderName, isDir = true)
        } finally {
          runCatching { zipFile.delete() }
        }
      } catch (e: Exception) {
        RemoteControlManager.speakLocal("Không thể gửi thư mục: ${e.message ?: "lỗi nén thư mục"}.", interrupt = true)
      }
    }
    return true
  }

  private fun streamFile(app: Context, payloadFile: File, displayName: String, isDir: Boolean) {
    val size = payloadFile.length()
    if (size > MAX_TRANSFER_BYTES) {
      RemoteControlManager.speakLocal("Tệp $displayName vượt quá giới hạn 100 MB.", interrupt = true)
      return
    }
    val id = UUID.randomUUID().toString().substring(0, 8)
    val label = if (isDir) "thư mục $displayName" else "tệp $displayName"
    RemoteControlManager.speakLocal("Đang gửi $label sang thiết bị kia…", interrupt = true)

    val startMsg = JSONObject()
      .put("t", "f0")
      .put("id", id)
      .put("name", displayName)
      .put("dir", isDir)
      .put("size", size)
      .toString()
    if (!RemoteControlManager.sendRawFrame(startMsg)) {
      RemoteControlManager.speakLocal("Mất kết nối khi bắt đầu gửi $label.", interrupt = true)
      return
    }

    val buf = ByteArray(CHUNK_BYTES)
    BufferedInputStream(FileInputStream(payloadFile)).use { input ->
      while (true) {
        val n = input.read(buf)
        if (n <= 0) break
        val b64 = Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)
        val chunkMsg = JSONObject()
          .put("t", "f1")
          .put("id", id)
          .put("d", b64)
          .toString()
        if (!RemoteControlManager.sendRawFrame(chunkMsg)) {
          RemoteControlManager.speakLocal("Đã gián đoạn khi gửi $label.", interrupt = true)
          return
        }
        Thread.sleep(CHUNK_YIELD_MS)
      }
    }

    val endMsg = JSONObject().put("t", "f2").put("id", id).toString()
    RemoteControlManager.sendRawFrame(endMsg)
    RemoteControlManager.speakLocal("Đã gửi xong $label.", interrupt = true)
  }

  fun handleIncomingFrame(context: Context, type: String, data: JSONObject) {
    val id = data.optString("id")
    if (id.isBlank()) return
    when (type) {
      "f0" -> {
        val rawName = data.optString("name", "tep_nhan").replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        val safeName = rawName.ifEmpty { "tep_nhan" }
        val isDir = data.optBoolean("dir", false)
        val temp = File(context.cacheDir, "remote_recv_$id.tmp")
        runCatching {
          val out = BufferedOutputStream(FileOutputStream(temp))
          incoming[id] = IncomingTransfer(id, safeName, isDir, temp, out)
          val label = if (isDir) "thư mục $safeName" else "tệp $safeName"
          RemoteControlManager.speakLocal("Đang nhận $label từ thiết bị kia…", interrupt = true)
        }
      }
      "f1" -> {
        val tr = incoming[id] ?: return
        val b64 = data.optString("d")
        if (b64.isEmpty()) return
        runCatching {
          val bytes = Base64.decode(b64, Base64.DEFAULT)
          tr.bytesReceived += bytes.size
          if (tr.bytesReceived <= MAX_TRANSFER_BYTES) {
            tr.out.write(bytes)
          }
        }
      }
      "f2" -> {
        val tr = incoming.remove(id) ?: return
        ioExecutor.execute {
          try {
            tr.out.flush()
            tr.out.close()
            val destRoot = resolveDownloadDir(context)
            val savedPath = if (tr.isDir) {
              val targetDir = uniqueFile(destRoot, tr.name)
              targetDir.mkdirs()
              unzipSafely(tr.tempFile, targetDir)
              tr.tempFile.delete()
              targetDir
            } else {
              val targetFile = uniqueFile(destRoot, tr.name)
              tr.tempFile.copyTo(targetFile, overwrite = true)
              tr.tempFile.delete()
              targetFile
            }
            val label = if (tr.isDir) "thư mục ${savedPath.name}" else "tệp ${savedPath.name}"
            RemoteControlManager.speakLocal("Đã nhận xong $label vào thư mục Tải xuống MeridianRemote.", interrupt = true)
          } catch (e: Exception) {
            runCatching { tr.tempFile.delete() }
            RemoteControlManager.speakLocal("Lỗi lưu dữ liệu nhận được: ${e.message ?: "không rõ"}.", interrupt = true)
          }
        }
      }
    }
  }

  fun cancelAllIncoming() {
    val items = incoming.values.toList()
    incoming.clear()
    items.forEach {
      runCatching { it.out.close() }
      runCatching { it.tempFile.delete() }
    }
  }

  private fun resolveDownloadDir(context: Context): File {
    val pub = runCatching {
      File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MeridianRemote")
    }.getOrNull()
    if (pub != null && (pub.exists() || pub.mkdirs()) && pub.canWrite()) {
      return pub
    }
    val fallback = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "MeridianRemote")
    fallback.mkdirs()
    return fallback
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
    var total = 0L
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
            total += child.length()
            if (total > MAX_TRANSFER_BYTES) throw IllegalStateException("vượt quá 100 MB")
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

  private fun zipDocumentTree(context: Context, treeUri: Uri, parentDocId: String, prefix: String, zos: ZipOutputStream) {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val projection = arrayOf(
      DocumentsContract.Document.COLUMN_DOCUMENT_ID,
      DocumentsContract.Document.COLUMN_DISPLAY_NAME,
      DocumentsContract.Document.COLUMN_MIME_TYPE,
    )
    context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
      while (c.moveToNext()) {
        val docId = c.getString(0) ?: continue
        val name = c.getString(1) ?: continue
        val mime = c.getString(2) ?: ""
        val entryName = if (prefix.isEmpty()) name else "$prefix/$name"
        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
          zos.putNextEntry(ZipEntry("$entryName/"))
          zos.closeEntry()
          zipDocumentTree(context, treeUri, docId, entryName, zos)
        } else {
          val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
          zos.putNextEntry(ZipEntry(entryName))
          context.contentResolver.openInputStream(docUri)?.use { it.copyTo(zos) }
          zos.closeEntry()
        }
      }
    }
  }

  private fun unzipSafely(zipFile: File, targetDir: File) {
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

  private fun copyLimited(input: InputStream, output: FileOutputStream) {
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
      val n = input.read(buf)
      if (n <= 0) break
      total += n
      if (total > MAX_TRANSFER_BYTES) throw IllegalStateException("vượt quá 100 MB")
      output.write(buf, 0, n)
    }
  }

  private fun queryDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
      }
    }.getOrNull()
  }
}
