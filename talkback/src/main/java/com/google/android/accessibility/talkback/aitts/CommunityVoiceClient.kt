package com.google.android.accessibility.talkback.aitts

import android.content.Context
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
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject

object CommunityVoiceClient {
  const val MIN_DESCRIPTION_LENGTH = 10
  const val MAX_DESCRIPTION_LENGTH = 500
  const val GENDER_MALE = "male"
  const val GENDER_FEMALE = "female"
  const val REGION_NORTH = "north"
  const val REGION_CENTRAL = "central"
  const val REGION_SOUTH = "south"
  private val VALID_GENDERS = setOf(GENDER_MALE, GENDER_FEMALE)
  private val VALID_REGIONS = setOf(REGION_NORTH, REGION_CENTRAL, REGION_SOUTH)
  const val MAX_VOICE_JSON_BYTES = 1024 * 1024
  private const val CONNECT_TIMEOUT_MS = 20_000
  private const val READ_TIMEOUT_MS = 60_000
  private const val MAX_JSON_RESPONSE_BYTES = 2 * 1024 * 1024
  private const val PREFS_NAME = "ai_community_voices"
  private const val KEY_PREFIX_SERVER_ID = "server_id_"

  data class CommunityVoiceItem(
    val id: String,
    val name: String,
    val gender: String,
    val region: String,
    val description: String,
    val authorName: String,
    val downloads: Int,
    val createdAt: Long,
    val isOwner: Boolean,
  )

  @Throws(IOException::class)
  fun validateGender(gender: String): String {
    val clean = gender.trim().lowercase()
    if (clean !in VALID_GENDERS) {
      throw IOException("Hãy chọn giới tính Nam hoặc Nữ.")
    }
    return clean
  }

  @Throws(IOException::class)
  fun validateRegion(region: String): String {
    val clean = region.trim().lowercase()
    if (clean !in VALID_REGIONS) {
      throw IOException("Hãy chọn vùng miền: Miền Bắc, Miền Trung hoặc Miền Nam.")
    }
    return clean
  }

  @Throws(IOException::class)
  fun validateDescription(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.length < MIN_DESCRIPTION_LENGTH) {
      throw IOException("Mô tả giọng nói phải có ít nhất $MIN_DESCRIPTION_LENGTH ký tự.")
    }
    if (trimmed.length > MAX_DESCRIPTION_LENGTH) {
      throw IOException("Mô tả giọng nói tối đa $MAX_DESCRIPTION_LENGTH ký tự.")
    }
    return trimmed
  }

  fun getUploadedServerId(context: Context, localVoiceId: String): String? {
    if (localVoiceId.isBlank()) return null
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getString(KEY_PREFIX_SERVER_ID + localVoiceId, null)?.takeIf { it.isNotBlank() }
  }

  fun saveUploadedMapping(context: Context, localVoiceId: String, serverId: String) {
    if (localVoiceId.isBlank() || serverId.isBlank()) return
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().putString(KEY_PREFIX_SERVER_ID + localVoiceId, serverId).apply()
  }

  fun clearUploadedMapping(context: Context, localVoiceId: String) {
    if (localVoiceId.isBlank()) return
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().remove(KEY_PREFIX_SERVER_ID + localVoiceId).apply()
  }

  @Throws(IOException::class)
  fun listVoices(context: Context): List<CommunityVoiceItem> {
    val app = context.applicationContext
    val origin = resolveOrigin(app)
    val bearer = optionalBearer(app)
    val conn = openConnection("$origin/api/v1/community-voices", "GET", bearer)
    try {
      val code = conn.responseCode
      if (bearer != null) {
        AccountSession.protectedResponse(
          app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true
        )
      }
      if (code !in 200..299) {
        throw IOException(formatHttpError("Không tải được danh sách giọng nói", code, conn))
      }
      val body = readBounded(conn.inputStream, MAX_JSON_RESPONSE_BYTES).toString(Charsets.UTF_8)
      return parseVoiceList(body)
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun downloadVoiceJson(context: Context, serverId: String): String {
    if (serverId.isBlank()) {
      throw IOException("Mã giọng nói không hợp lệ.")
    }
    val app = context.applicationContext
    val origin = resolveOrigin(app)
    val bearer = optionalBearer(app)
    val encodedId = java.net.URLEncoder.encode(serverId, "UTF-8")
    val conn = openConnection("$origin/api/v1/community-voices/$encodedId/download", "GET", bearer)
    try {
      val code = conn.responseCode
      if (bearer != null) {
        AccountSession.protectedResponse(
          app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true
        )
      }
      if (code == 404) {
        throw IOException("Giọng nói này không còn trên máy chủ.")
      }
      if (code !in 200..299) {
        throw IOException(formatHttpError("Không tải được giọng nói", code, conn))
      }
      val raw = readBounded(conn.inputStream, MAX_VOICE_JSON_BYTES)
      val encoding = conn.getHeaderField("Content-Encoding").orEmpty()
      val bytes = if (encoding.equals("gzip", ignoreCase = true) || isGzip(raw)) {
        gunzipBounded(raw, MAX_VOICE_JSON_BYTES)
      } else {
        raw
      }
      return bytes.toString(Charsets.UTF_8)
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun uploadVoice(
    context: Context,
    localVoiceId: String,
    name: String,
    gender: String,
    region: String,
    description: String,
    voiceJson: String,
  ): CommunityVoiceItem {
    val cleanName = name.trim()
    if (cleanName.isEmpty()) {
      throw IOException("Tên giọng nói không hợp lệ.")
    }
    val cleanGender = validateGender(gender)
    val cleanRegion = validateRegion(region)
    val cleanDescription = validateDescription(description)
    val jsonBytes = voiceJson.toByteArray(Charsets.UTF_8)
    if (jsonBytes.isEmpty() || jsonBytes.size > MAX_VOICE_JSON_BYTES) {
      throw IOException("Dữ liệu giọng nói vượt quá dung lượng cho phép.")
    }
    val compressed = gzip(jsonBytes)
    val payload = JSONObject().apply {
      put("name", cleanName)
      put("gender", cleanGender)
      put("region", cleanRegion)
      put("description", cleanDescription)
      put("voice_json_gzip_base64", Base64.encodeToString(compressed, Base64.NO_WRAP))
    }.toString().toByteArray(Charsets.UTF_8)

    val app = context.applicationContext
    val (origin, bearer) = requireOriginAndBearer(app)
    val conn = openConnection("$origin/api/v1/community-voices", "POST", bearer)
    conn.doOutput = true
    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
    conn.setFixedLengthStreamingMode(payload.size)
    sign(conn, bearer, payload)
    try {
      conn.outputStream.use { it.write(payload) }
      val code = conn.responseCode
      AccountSession.protectedResponse(
        app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true
      )
      if (code !in 200..299) {
        throw IOException(formatHttpError("Không tải được giọng nói lên máy chủ", code, conn))
      }
      val body = readBounded(conn.inputStream, MAX_JSON_RESPONSE_BYTES).toString(Charsets.UTF_8)
      val root = JSONObject(body)
      val itemObj = root.optJSONObject("voice") ?: root
      val item = parseVoiceItem(itemObj)
      if (item.id.isBlank()) {
        throw IOException("Máy chủ không trả về mã giọng nói đã lưu.")
      }
      saveUploadedMapping(app, localVoiceId, item.id)
      return item
    } finally {
      conn.disconnect()
    }
  }

  @Throws(IOException::class)
  fun deleteUploadedVoice(context: Context, localVoiceId: String, serverId: String) {
    if (serverId.isBlank()) {
      throw IOException("Không tìm thấy mã giọng nói trên máy chủ.")
    }
    val app = context.applicationContext
    val (origin, bearer) = requireOriginAndBearer(app)
    val encodedId = java.net.URLEncoder.encode(serverId, "UTF-8")
    val conn = openConnection("$origin/api/v1/community-voices/$encodedId", "DELETE", bearer)
    sign(conn, bearer, null)
    try {
      val code = conn.responseCode
      AccountSession.protectedResponse(
        app, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true
      )
      if (code == 404) {
        clearUploadedMapping(app, localVoiceId)
        return
      }
      if (code !in 200..299) {
        throw IOException(formatHttpError("Không xóa được giọng nói trên máy chủ", code, conn))
      }
      clearUploadedMapping(app, localVoiceId)
    } finally {
      conn.disconnect()
    }
  }

  internal fun parseVoiceList(body: String): List<CommunityVoiceItem> {
    val trimmed = body.trim()
    if (trimmed.isEmpty()) return emptyList()
    val arr: JSONArray = if (trimmed.startsWith("[")) {
      JSONArray(trimmed)
    } else {
      val obj = JSONObject(trimmed)
      obj.optJSONArray("voices") ?: obj.optJSONArray("items") ?: JSONArray()
    }
    val result = ArrayList<CommunityVoiceItem>(arr.length())
    for (i in 0 until arr.length()) {
      val itemObj = arr.optJSONObject(i) ?: continue
      val item = parseVoiceItem(itemObj)
      if (item.id.isNotBlank() && item.name.isNotBlank()) {
        result.add(item)
      }
    }
    return result
  }

  private fun parseVoiceItem(obj: JSONObject): CommunityVoiceItem =
    CommunityVoiceItem(
      id = obj.optString("id", "").trim(),
      name = obj.optString("name", "").trim(),
      gender = obj.optString("gender", "").trim().lowercase(),
      region = obj.optString("region", "").trim().lowercase(),
      description = obj.optString("description", "").trim(),
      authorName = obj.optString("author_name", obj.optString("author", "")).trim(),
      downloads = obj.optInt("downloads", 0).coerceAtLeast(0),
      createdAt = obj.optLong("created_at", 0L),
      isOwner = obj.optBoolean("is_owner", false),
    )

  private fun resolveOrigin(context: Context): String =
    try {
      VpsConnection.resolveOrigin(context)
    } catch (e: Exception) {
      throw IOException("Máy chủ HTTPS chưa được cấu hình.", e)
    }

  private fun optionalBearer(context: Context): String? =
    try {
      AccountSession.distributionBearer(context)?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
      null
    }

  private fun requireOriginAndBearer(context: Context): Pair<String, String> {
    val bearer =
      try {
        AccountSession.distributionBearer(context)
      } catch (_: AccountSession.DownloadPermissionDenied) {
        throw IOException("Bạn cần đăng nhập tài khoản Meridian để thực hiện thao tác này.")
      }
    if (bearer.isNullOrBlank()) {
      throw IOException("Bạn cần đăng nhập tài khoản Meridian để thực hiện thao tác này.")
    }
    return resolveOrigin(context) to bearer
  }

  private fun sign(conn: HttpsURLConnection, bearer: String, payload: ByteArray?) {
    conn.setRequestProperty(
      "X-Meridian-Action",
      VpsConnection.actionProof(conn.requestMethod, conn.url.toString(), bearer, payload, conn),
    )
  }

  private fun openConnection(url: String, method: String, bearer: String?): HttpsURLConnection {
    val conn = URL(url).openConnection() as HttpsURLConnection
    VpsTlsPinning.apply(conn)
    conn.requestMethod = method
    conn.connectTimeout = CONNECT_TIMEOUT_MS
    conn.readTimeout = READ_TIMEOUT_MS
    conn.useCaches = false
    conn.instanceFollowRedirects = false
    if (!bearer.isNullOrBlank()) {
      conn.setRequestProperty("Authorization", "Bearer $bearer")
    }
    conn.setRequestProperty("Accept-Encoding", "identity")
    return conn
  }

  private fun formatHttpError(prefix: String, code: Int, conn: HttpURLConnection): String {
    val detail = readErrorDetail(conn)
    return if (detail.isNotBlank()) "$prefix: $detail" else "$prefix (HTTP $code)."
  }

  private fun readErrorDetail(conn: HttpURLConnection): String {
    val stream = conn.errorStream ?: return ""
    val raw = runCatching { readBounded(stream, 16 * 1024).toString(Charsets.UTF_8) }.getOrNull().orEmpty()
    if (raw.isBlank()) return ""
    return runCatching {
      val obj = JSONObject(raw)
      obj.optString("detail", obj.optString("error", obj.optString("message", ""))).trim()
    }.getOrDefault(raw.trim().take(200))
  }

  private fun gzip(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(data) }
    return out.toByteArray()
  }

  private fun isGzip(data: ByteArray): Boolean =
    data.size >= 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()

  private fun gunzipBounded(data: ByteArray, limit: Int): ByteArray =
    GZIPInputStream(ByteArrayInputStream(data)).use { readBounded(it, limit) }

  private fun readBounded(stream: InputStream, limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    stream.use { input ->
      while (true) {
        val read = input.read(buf)
        if (read < 0) break
        total += read
        if (total > limit) {
          throw IOException("Dữ liệu phản hồi quá lớn.")
        }
        out.write(buf, 0, read)
      }
    }
    return out.toByteArray()
  }
}
