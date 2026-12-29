package com.google.android.accessibility.talkback.backup

import android.content.Context
import android.os.Build
import android.util.Base64
import com.google.android.accessibility.talkback.licensing.AccountSession
import io.meridian.licensing.VpsConnection
import io.meridian.licensing.VpsTlsPinning
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

object CloudBackupClient {
  const val SLOT_ALL = "all"
  const val MAX_UPLOAD_BYTES = 32 * 1024 * 1024
  const val MAX_UNCOMPRESSED_BYTES = 32 * 1024 * 1024
  private const val CONNECT_TIMEOUT_MS = 20_000
  private const val READ_TIMEOUT_MS = 60_000
  private const val MAX_JSON_RESPONSE_BYTES = 1024 * 1024
  private val SLOT_PATTERN = Regex("^[a-z][a-z0-9_]{1,47}$")

  open class BackupException(message: String, cause: Throwable? = null) : IOException(message, cause)
  class AccessDeniedException(message: String) : BackupException(message)
  class NotFoundException(message: String) : BackupException(message)
  class QuotaExceededException(message: String) : BackupException(message)

  data class BackupSlotMeta(
    val slot: String,
    val sizeBytes: Long,
    val sha256: String,
    val deviceLabel: String,
    val updatedAt: Long,
  )

  data class AccountBackupList(
    val slots: List<BackupSlotMeta>,
    val usedBytes: Long,
    val quotaBytes: Long,
    val maxUploadBytes: Long,
  ) {
    fun findSlot(slot: String): BackupSlotMeta? = slots.firstOrNull { it.slot == slot }
  }

  data class DownloadedBackup(
    val slot: String,
    val json: String,
    val sizeBytes: Long,
    val deviceLabel: String,
    val updatedAt: Long,
  )

  data class AccountDevice(
    val id: String,
    val label: String,
    val lastSeen: Long,
    val isCurrent: Boolean,
  )

  data class SyncRelayItem(
    val id: Long,
    val kind: String,
    val slot: String,
    val fromDeviceLabel: String,
    val payloadBytes: ByteArray?,
    val text: String?,
    val createdAt: Long,
  )

  fun slotNameFor(item: BackupItem?): String =
    item?.name?.lowercase(Locale.ROOT) ?: SLOT_ALL

  fun isValidSlot(slot: String): Boolean = SLOT_PATTERN.matches(slot)

  fun compressGzip(plain: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(plain.size.coerceAtMost(256 * 1024))
    GZIPOutputStream(out).use { it.write(plain) }
    return out.toByteArray()
  }

  fun decompressGzip(compressed: ByteArray, maxBytes: Int = MAX_UNCOMPRESSED_BYTES): ByteArray {
    GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
      return readBounded(gzip, maxBytes)
    }
  }

  fun sha256Hex(data: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(data)
    val sb = StringBuilder(digest.size * 2)
    for (b in digest) {
      sb.append(String.format(Locale.ROOT, "%02x", b))
    }
    return sb.toString()
  }

  fun deviceLabel(): String {
    val manufacturer = (Build.MANUFACTURER ?: "").trim()
    val model = (Build.MODEL ?: "").trim()
    val combined =
      when {
        manufacturer.isEmpty() -> model
        model.isEmpty() -> manufacturer
        model.startsWith(manufacturer, ignoreCase = true) -> model
        else -> "$manufacturer $model"
      }
    return combined.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(120)
  }

  @Throws(IOException::class)
  fun list(context: Context): AccountBackupList {
    val app = context.applicationContext ?: context
    val (origin, bearer) = requireOriginAndBearer(app)
    val conn = openConnection("$origin/api/v1/backups", "GET", bearer)
    try {
      sign(conn, bearer, null)
      val code = conn.responseCode
      AccountSession.protectedResponse(app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)
      if (code != HttpURLConnection.HTTP_OK) {
        throw mapError(code, readErrorDetail(conn), routeMissing = true)
      }
      val body = readBounded(conn.inputStream, MAX_JSON_RESPONSE_BYTES).toString(Charsets.UTF_8)
      val doc = JSONObject(body)
      val arr = doc.optJSONArray("items") ?: doc.optJSONArray("slots")
      val list = ArrayList<BackupSlotMeta>()
      if (arr != null) {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          list += parseSlotMeta(obj)
        }
      }
      return AccountBackupList(
        slots = list,
        usedBytes = if (doc.has("total_bytes")) doc.optLong("total_bytes", 0L) else doc.optLong("used_bytes", 0L),
        quotaBytes =
          if (doc.has("max_total_bytes")) {
            doc.optLong("max_total_bytes", 100L * 1024 * 1024)
          } else {
            doc.optLong("quota_bytes", 100L * 1024 * 1024)
          },
        maxUploadBytes = doc.optLong("max_upload_bytes", MAX_UPLOAD_BYTES.toLong()),
      )
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun upload(context: Context, slot: String, json: String): BackupSlotMeta {
    require(isValidSlot(slot)) { "Invalid backup slot: $slot" }
    val app = context.applicationContext ?: context
    val (origin, bearer) = requireOriginAndBearer(app)
    val plainBytes = json.toByteArray(Charsets.UTF_8)
    if (plainBytes.size > MAX_UNCOMPRESSED_BYTES) {
      throw QuotaExceededException("Bản sao lưu vượt quá giới hạn 32 MB.")
    }
    val compressed = compressGzip(plainBytes)
    if (compressed.size > MAX_UPLOAD_BYTES) {
      throw QuotaExceededException("Bản sao lưu nén vượt quá giới hạn 32 MB mỗi lần tải lên.")
    }
    val sha256 = sha256Hex(compressed)
    val conn = openConnection("$origin/api/v1/backups/$slot", "PUT", bearer)
    try {
      conn.doOutput = true
      conn.setFixedLengthStreamingMode(compressed.size)
      conn.setRequestProperty("Content-Type", "application/gzip")
      conn.setRequestProperty("X-Meridian-Backup-Sha256", sha256)
      conn.setRequestProperty("X-Meridian-Schema-Version", "1")
      val label = deviceLabel()
      if (label.isNotEmpty()) {
        conn.setRequestProperty("X-Meridian-Device-Label", label)
      }
      sign(conn, bearer, compressed)
      conn.outputStream.use { it.write(compressed) }
      val code = conn.responseCode
      AccountSession.protectedResponse(app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)
      if (code != HttpURLConnection.HTTP_OK) {
        throw mapError(code, readErrorDetail(conn), routeMissing = true)
      }
      val body = readBounded(conn.inputStream, MAX_JSON_RESPONSE_BYTES).toString(Charsets.UTF_8)
      return parseSlotMeta(JSONObject(body))
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun download(context: Context, slot: String): DownloadedBackup {
    require(isValidSlot(slot)) { "Invalid backup slot: $slot" }
    val app = context.applicationContext ?: context
    val (origin, bearer) = requireOriginAndBearer(app)
    val conn = openConnection("$origin/api/v1/backups/$slot", "GET", bearer)
    try {
      conn.setRequestProperty("Accept", "application/gzip")
      sign(conn, bearer, null)
      val code = conn.responseCode
      AccountSession.protectedResponse(app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)
      if (code != HttpURLConnection.HTTP_OK) {
        throw mapError(code, readErrorDetail(conn))
      }
      val expectedSha =
        (conn.getHeaderField("X-Meridian-Backup-Sha256") ?: conn.getHeaderField("X-Backup-Sha256"))
          ?.trim()
          ?.lowercase(Locale.ROOT)
      val deviceLabel =
        (conn.getHeaderField("X-Meridian-Device-Label") ?: conn.getHeaderField("X-Device-Label"))
          ?.trim()
          .orEmpty()
      val updatedAt =
        (conn.getHeaderField("X-Meridian-Backup-Updated-At")
            ?: conn.getHeaderField("X-Backup-Updated-At"))
          ?.trim()
          ?.toLongOrNull() ?: 0L
      val compressed = readBounded(conn.inputStream, MAX_UPLOAD_BYTES)
      if (!expectedSha.isNullOrEmpty() && expectedSha.length == 64) {
        val actualSha = sha256Hex(compressed)
        if (actualSha != expectedSha) {
          throw IOException("Bản sao lưu tải về không khớp mã kiểm tra toàn vẹn.")
        }
      }
      val plain = decompressGzip(compressed, MAX_UNCOMPRESSED_BYTES)
      return DownloadedBackup(
        slot = slot,
        json = plain.toString(Charsets.UTF_8),
        sizeBytes = compressed.size.toLong(),
        deviceLabel = deviceLabel,
        updatedAt = updatedAt,
      )
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun downloadWithFallback(context: Context, slot: String): DownloadedBackup {
    return try {
      download(context, slot)
    } catch (missing: NotFoundException) {
      if (slot == SLOT_ALL) throw missing
      download(context, SLOT_ALL)
    }
  }

  @Throws(IOException::class)
  fun delete(context: Context, slot: String): Boolean {
    require(isValidSlot(slot)) { "Invalid backup slot: $slot" }
    val app = context.applicationContext ?: context
    val (origin, bearer) = requireOriginAndBearer(app)
    val conn = openConnection("$origin/api/v1/backups/$slot", "DELETE", bearer)
    try {
      sign(conn, bearer, null)
      val code = conn.responseCode
      AccountSession.protectedResponse(app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)
      if (code == HttpURLConnection.HTTP_NOT_FOUND) return false
      if (code != HttpURLConnection.HTTP_OK) {
        throw mapError(code, readErrorDetail(conn))
      }
      return true
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun listDevices(context: Context): List<AccountDevice> {
    val app = context.applicationContext ?: context
    val (origin, bearer) = requireOriginAndBearer(app)
    val conn = openConnection("$origin/api/v1/backups/devices", "GET", bearer)
    try {
      sign(conn, bearer, null)
      val code = conn.responseCode
      AccountSession.protectedResponse(app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)
      if (code != HttpURLConnection.HTTP_OK) {
        throw mapError(code, readErrorDetail(conn), routeMissing = true)
      }
      val body = readBounded(conn.inputStream, MAX_JSON_RESPONSE_BYTES).toString(Charsets.UTF_8)
      val doc = JSONObject(body)
      val arr = doc.optJSONArray("devices") ?: return emptyList()
      val out = ArrayList<AccountDevice>(arr.length())
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) continue
        out +=
          AccountDevice(
            id = id,
            label = obj.optString("label", "").trim(),
            lastSeen = obj.optLong("last_seen", 0L),
            isCurrent = obj.optBoolean("is_current", false),
          )
      }
      return out
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun pushSyncSlot(context: Context, slot: String, json: String): Int {
    require(isValidSlot(slot)) { "Invalid sync slot: $slot" }
    val app = context.applicationContext ?: context
    val (origin, bearer) = requireOriginAndBearer(app)
    val plainBytes = json.toByteArray(Charsets.UTF_8)
    val compressed = compressGzip(plainBytes)
    if (compressed.size > 8 * 1024 * 1024) {
      throw QuotaExceededException("Dữ liệu đồng bộ vượt quá giới hạn 8 MB.")
    }
    val conn = openConnection("$origin/api/v1/backups/sync_relay", "PUT", bearer)
    try {
      conn.doOutput = true
      conn.setFixedLengthStreamingMode(compressed.size)
      conn.setRequestProperty("Content-Type", "application/gzip")
      conn.setRequestProperty("X-Meridian-Relay-Kind", "sync_slot")
      conn.setRequestProperty("X-Meridian-Relay-Slot", slot)
      conn.setRequestProperty("X-Meridian-Relay-Target", "*")
      val label = deviceLabel()
      if (label.isNotEmpty()) {
        conn.setRequestProperty("X-Meridian-Device-Label", label)
      }
      sign(conn, bearer, compressed)
      conn.outputStream.use { it.write(compressed) }
      val code = conn.responseCode
      AccountSession.protectedResponse(app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)
      if (code != HttpURLConnection.HTTP_OK) {
        throw mapError(code, readErrorDetail(conn), routeMissing = true)
      }
      val body = readBounded(conn.inputStream, MAX_JSON_RESPONSE_BYTES).toString(Charsets.UTF_8)
      return JSONObject(body).optInt("queued", 0)
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun sendTextToDevice(
    context: Context,
    toDeviceId: String,
    target: String,
    text: String,
  ): Boolean {
    val app = context.applicationContext ?: context
    val (origin, bearer) = requireOriginAndBearer(app)
    val payload =
      JSONObject()
        .put("target", target)
        .put("to_device_id", toDeviceId)
        .put("text", text)
        .put("from_device_label", deviceLabel())
        .toString()
        .toByteArray(Charsets.UTF_8)
    val conn = openConnection("$origin/api/v1/backups/sync_relay", "PUT", bearer)
    try {
      conn.doOutput = true
      conn.setFixedLengthStreamingMode(payload.size)
      conn.setRequestProperty("Content-Type", "application/json")
      val label = deviceLabel()
      if (label.isNotEmpty()) {
        conn.setRequestProperty("X-Meridian-Device-Label", label)
      }
      sign(conn, bearer, payload)
      conn.outputStream.use { it.write(payload) }
      val code = conn.responseCode
      AccountSession.protectedResponse(app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)
      if (code != HttpURLConnection.HTTP_OK) {
        throw mapError(code, readErrorDetail(conn), routeMissing = true)
      }
      val body = readBounded(conn.inputStream, MAX_JSON_RESPONSE_BYTES).toString(Charsets.UTF_8)
      return JSONObject(body).optInt("queued", 0) > 0
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun pollSyncRelays(context: Context): List<SyncRelayItem> {
    val app = context.applicationContext ?: context
    val (origin, bearer) = requireOriginAndBearer(app)
    val conn = openConnection("$origin/api/v1/backups/sync_relay", "GET", bearer)
    try {
      sign(conn, bearer, null)
      val code = conn.responseCode
      AccountSession.protectedResponse(app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)
      if (code != HttpURLConnection.HTTP_OK) {
        throw mapError(code, readErrorDetail(conn), routeMissing = true)
      }
      val body = readBounded(conn.inputStream, 12 * 1024 * 1024).toString(Charsets.UTF_8)
      val doc = JSONObject(body)
      val arr = doc.optJSONArray("items") ?: return emptyList()
      val out = ArrayList<SyncRelayItem>(arr.length())
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val id = obj.optLong("id", 0L)
        if (id <= 0L) continue
        val kind = obj.optString("kind", "")
        val b64 = obj.optString("payload_b64", "")
        val payloadBytes =
          if (b64.isNotEmpty()) runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() else null
        out +=
          SyncRelayItem(
            id = id,
            kind = kind,
            slot = obj.optString("slot", ""),
            fromDeviceLabel = obj.optString("from_device_label", ""),
            payloadBytes = payloadBytes,
            text = if (obj.has("text")) obj.optString("text", "") else null,
            createdAt = obj.optLong("created_at", 0L),
          )
      }
      return out
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun ackSyncRelays(context: Context, upToId: Long) {
    val app = context.applicationContext ?: context
    val (origin, bearer) = requireOriginAndBearer(app)
    val conn = openConnection("$origin/api/v1/backups/sync_relay", "DELETE", bearer)
    try {
      if (upToId > 0L) {
        conn.setRequestProperty("X-Meridian-Relay-Up-To", upToId.toString())
      }
      sign(conn, bearer, null)
      val code = conn.responseCode
      AccountSession.protectedResponse(app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)
      if (code != HttpURLConnection.HTTP_OK) {
        throw mapError(code, readErrorDetail(conn), routeMissing = true)
      }
    } finally {
      conn.disconnect()
    }
  }

    private fun requireOriginAndBearer(context: Context): Pair<String, String> {
    val bearer =
      try {
        AccountSession.distributionBearer(context)
      } catch (_: AccountSession.DownloadPermissionDenied) {
        throw AccessDeniedException(
          "Sao lưu trực tuyến chỉ dành cho tài khoản dùng thử hoặc trả phí đang hoạt động."
        )
      }
    if (bearer.isNullOrBlank()) {
      throw AccessDeniedException(
        "Sao lưu trực tuyến chỉ dành cho tài khoản dùng thử hoặc trả phí đang hoạt động."
      )
    }
    val origin =
      try {
        VpsConnection.resolveOrigin(context)
      } catch (e: Exception) {
        throw IOException("Máy chủ HTTPS chưa được cấu hình.", e)
      }
    return origin to bearer
  }

  private fun sign(conn: HttpsURLConnection, bearer: String, payload: ByteArray?) {
    conn.setRequestProperty("X-Meridian-Action", VpsConnection.actionProof(
      conn.requestMethod, conn.url.toString(), bearer, payload, conn))
  }

  private fun openConnection(url: String, method: String, bearer: String): HttpsURLConnection {
    val conn = URL(url).openConnection() as HttpsURLConnection
    VpsTlsPinning.apply(conn)
    conn.requestMethod = method
    conn.connectTimeout = CONNECT_TIMEOUT_MS
    conn.readTimeout = READ_TIMEOUT_MS
    conn.useCaches = false
    conn.instanceFollowRedirects = false
    conn.setRequestProperty("Authorization", "Bearer $bearer")
    conn.setRequestProperty("Accept-Encoding", "identity")
    return conn
  }

  private fun parseSlotMeta(obj: JSONObject): BackupSlotMeta =
    BackupSlotMeta(
      slot = obj.optString("slot", ""),
      sizeBytes = obj.optLong("size_bytes", 0L),
      sha256 = obj.optString("sha256", ""),
      deviceLabel = obj.optString("device_label", ""),
      updatedAt = obj.optLong("updated_at", 0L),
    )

  private fun readErrorDetail(conn: HttpURLConnection): String {
    val stream = conn.errorStream ?: return ""
    val raw = runCatching { readBounded(stream, 16 * 1024).toString(Charsets.UTF_8) }.getOrNull().orEmpty()
    if (raw.isBlank()) return ""
    return runCatching { JSONObject(raw).optString("detail", "") }.getOrNull().orEmpty().ifBlank { raw.take(200) }
  }

  private fun mapError(code: Int, detail: String, routeMissing: Boolean = false): BackupException =
    when (code) {
      401, 403 ->
        AccessDeniedException(
          "Sao lưu trực tuyến chỉ dành cho tài khoản dùng thử hoặc trả phí đang hoạt động."
        )
      404 ->
        if (routeMissing) {
          BackupException(
            "Máy chủ chưa mở đường sao lưu trực tuyến (HTTP 404). Hãy cập nhật máy chủ và bấm Mở đường nhận và tải trong Meridian Manager."
          )
        } else {
          NotFoundException("Chưa có bản sao lưu trực tuyến cho mục này.")
        }
      413 ->
        QuotaExceededException(
          if (detail.contains("quota", ignoreCase = true)) {
            "Đã vượt quá giới hạn 100 MB dung lượng sao lưu trực tuyến của tài khoản."
          } else {
            "Bản sao lưu vượt quá giới hạn 32 MB mỗi lần tải lên."
          }
        )
      429 -> BackupException("Thao tác quá nhanh. Vui lòng thử lại sau ít phút.")
      else -> BackupException("Không kết nối được máy chủ sao lưu (HTTP $code).")
    }

  private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
    input.use { stream ->
      val out = ByteArrayOutputStream()
      val buf = ByteArray(8192)
      var total = 0
      while (true) {
        val count = stream.read(buf)
        if (count < 0) break
        total += count
        if (total > maxBytes) {
          throw QuotaExceededException("Dữ liệu sao lưu vượt quá giới hạn 32 MB.")
        }
        out.write(buf, 0, count)
      }
      return out.toByteArray()
    }
  }
}
