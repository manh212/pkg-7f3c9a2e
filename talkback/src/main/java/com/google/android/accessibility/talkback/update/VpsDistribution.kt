package com.google.android.accessibility.talkback.update

import android.content.Context
import android.net.Network
import com.google.android.accessibility.talkback.licensing.AccountSession
import com.google.android.accessibility.talkback.licensing.ProtectedHttpResponse
import android.os.SystemClock
import com.google.android.libraries.accessibility.utils.log.LogUtils
import com.google.crypto.tink.subtle.Ed25519Verify
import java.io.ByteArrayOutputStream
import java.io.IOException
import io.meridian.licensing.VpsTlsPinning
import java.net.HttpURLConnection
import javax.net.ssl.HttpsURLConnection
import java.net.URL
import java.security.GeneralSecurityException
import java.util.Base64
import org.json.JSONObject

object VpsDistribution {
  val ROOT = io.meridian.licensing.EndpointCodec.decode("HeDHooIqAGFcvJjk2D4WaFSzkOzTMioRPAzyla_JOFI8B-fAuJJ6WiQD5Q", 117)
  private const val TAG = "VpsDistribution"
  private const val MAX_ENVELOPE = 8 * 1024 * 1024
  private const val MAX_PAYLOAD = 4 * 1024 * 1024
  private const val FILE_CONNECT_TIMEOUT_MS = 30_000
  private const val FILE_READ_TIMEOUT_MS = 30_000
  private const val METADATA_CONNECT_TIMEOUT_MS = 8_000
  private const val METADATA_READ_TIMEOUT_MS = 10_000
  private val pinnedKey = Base64.getDecoder().decode("HoASgBV/drWoT04p3eZMsvRsPs+rhz09Ta6+XHY506c=")
  private val domain = "MERIDIAN-PUBLICATION-V1\n".toByteArray(Charsets.UTF_8)
  private val sessionDomain = "MERIDIAN-ACCOUNT-SESSION-V1\n".toByteArray(Charsets.UTF_8)
  private val filePattern = Regex("[A-Za-z0-9._-]{1,160}")
  private val hashPattern = Regex("[a-f0-9]{64}")
  private val apkSelection = Regex(Regex.escape(ROOT) + "/file/meridian\\.apk#([1-9][0-9]{0,9})(?:-([a-f0-9]{64}))?")
  private val betaApkSelection = Regex(Regex.escape(ROOT) + "/file/meridian-beta\\.apk#([1-9][0-9]{0,9})(?:-([a-f0-9]{64}))?")

  data class Artifact(val name: String, val size: Long, val sha256: String)
  class AccessDenied(message: String = "Tài khoản chưa có quyền tải.") : IOException(message)

  fun fileUrl(name: String): String {
    require(name.matches(filePattern) && name != "." && name != "..")
    return "$ROOT/file/$name"
  }

  fun selectedApk(version: Int): String {
    require(version > 0)
    return fileUrl("meridian.apk") + "#$version"
  }

  fun selectedBetaApk(version: Int): String {
    require(version > 0)
    return fileUrl("meridian-beta.apk") + "#$version"
  }

  fun bindApk(url: String, sha256: String): String {
    require(selectedVersion(url) != null && selectedHash(url) == null && hashPattern.matches(sha256))
    return "$url-$sha256"
  }

  fun selectedHash(url: String): String? =
    (apkSelection.matchEntire(url) ?: betaApkSelection.matchEntire(url))?.groups?.get(2)?.value

  fun isBetaApkUrl(url: String): Boolean = betaApkSelection.matches(url)

  fun selectedVersion(url: String): Int? =
    (apkSelection.matchEntire(url) ?: betaApkSelection.matchEntire(url))?.groupValues?.get(1)?.toIntOrNull()

  fun verifyEnvelope(envelope: String, publicKey: ByteArray = pinnedKey): JSONObject {
    val doc = JSONObject(envelope)
    val raw = Base64.getDecoder().decode(doc.getString("signed_payload"))
    val signature = Base64.getDecoder().decode(doc.getString("signature"))
    if (raw.isEmpty() || raw.size > MAX_PAYLOAD || signature.size != 64) throw IOException("Bản kê không hợp lệ.")
    try {
      Ed25519Verify(publicKey).verify(signature, domain + raw)
    } catch (e: GeneralSecurityException) {
      throw IOException("Chữ ký bản kê không hợp lệ.", e)
    }
    return JSONObject(raw.toString(Charsets.UTF_8))
  }

  @JvmStatic
  @JvmOverloads
  @Throws(IOException::class)
  fun verifySessionProof(reply: JSONObject, expectedChallengeId: String, publicKey: ByteArray = pinnedKey) {
    val cid = reply.optString("challenge_id", "")
    if (cid != expectedChallengeId) throw IOException("Phiên xác thực không khớp yêu cầu.")
    val sigB64 = reply.optString("session_signature", "")
    if (sigB64.isEmpty()) throw IOException("Thiếu chữ ký phiên từ máy chủ.")
    val signature = try {
      Base64.getDecoder().decode(sigB64)
    } catch (e: IllegalArgumentException) {
      throw IOException("Chữ ký phiên không hợp lệ.", e)
    }
    if (signature.size != 64) throw IOException("Chữ ký phiên không hợp lệ.")
    val expiresAt = if (reply.isNull("expires_at")) "null" else reply.getLong("expires_at").toString()
    val sb = StringBuilder(256)
    sb.append('{')
    val hasToken = reply.has("access_token") && !reply.isNull("access_token")
    if (hasToken) {
      sb.append("\"access_token\":")
      sb.append(JSONObject.quote(reply.getString("access_token")))
      sb.append(',')
    }
    sb.append("\"account_id\":")
    sb.append(JSONObject.quote(reply.getString("account_id")))
    sb.append(",\"bound\":")
    sb.append(reply.getBoolean("bound"))
    sb.append(",\"challenge_id\":")
    sb.append(JSONObject.quote(cid))
    sb.append(",\"device_id\":")
    sb.append(JSONObject.quote(reply.getString("device_id")))
    sb.append(",\"device_limit\":")
    sb.append(reply.getInt("device_limit"))
    if (reply.has("entitlements") && !reply.isNull("entitlements")) {
      val ents = reply.getJSONArray("entitlements")
      sb.append(",\"entitlements\":[")
      for (i in 0 until ents.length()) {
        if (i > 0) sb.append(',')
        sb.append(JSONObject.quote(ents.getString(i)))
      }
      sb.append(']')
    }
    sb.append(",\"expires_at\":")
    sb.append(expiresAt)
    if (hasToken) {
      sb.append(",\"expires_in\":")
      sb.append(reply.getInt("expires_in"))
    }
    sb.append(",\"format\":1,\"state\":")
    sb.append(JSONObject.quote(reply.getString("state")))
    sb.append('}')
    val raw = sb.toString().toByteArray(Charsets.UTF_8)
    try {
      Ed25519Verify(publicKey).verify(signature, sessionDomain + raw)
    } catch (e: GeneralSecurityException) {
      throw IOException("Chữ ký phiên không hợp lệ.", e)
    }
  }

  fun artifact(payload: JSONObject, name: String): Artifact {
    val entries = payload.getJSONArray("files")
    val matching = (0 until entries.length()).map { entries.getJSONObject(it) }.filter { it.getString("name") == name }
    if (matching.size != 1) throw IOException("Không tìm thấy tệp đã xác minh.")
    val entry = matching.single()
    val size = entry.getLong("size")
    val hash = entry.getString("sha256")
    if (!name.matches(filePattern) || name == "." || name == ".." || size !in 1L..(2L * 1024 * 1024 * 1024) || !hash.matches(hashPattern)) {
      throw IOException("Thông tin tệp không hợp lệ.")
    }
    return Artifact(name, size, hash)
  }

  fun connection(
    url: String,
    network: Network? = null,
    token: String? = null,
    connectTimeoutMs: Int = FILE_CONNECT_TIMEOUT_MS,
    readTimeoutMs: Int = FILE_READ_TIMEOUT_MS,
    context: Context? = null,
  ): HttpURLConnection {
    val valid = url == "$ROOT/update" || url == "$ROOT/update/beta" || url == "$ROOT/catalog" ||
      (url.startsWith("$ROOT/file/") && runCatching { fileUrl(url.removePrefix("$ROOT/file/")) == url }.getOrDefault(false))
    if (!valid) throw IOException("Nguồn tải không hợp lệ.")
    val target = URL(url)
    if (target.protocol != "https") throw IOException("Nguồn tải phải sử dụng HTTPS.")
    val connection = (network?.openConnection(target) ?: target.openConnection()) as? HttpsURLConnection
      ?: throw IOException("Nguồn tải phải sử dụng HTTPS.")
    VpsTlsPinning.apply(connection)
    connection.connectTimeout = connectTimeoutMs
    connection.readTimeout = readTimeoutMs
    connection.useCaches = false
    connection.instanceFollowRedirects = false
    connection.setRequestProperty("Accept-Encoding", "identity")
    if (token != null) {
      connection.setRequestProperty("X-Meridian-Proof", AccountSession.downloadProof(checkNotNull(context), url, token))
      connection.setRequestProperty("Authorization", "Bearer $token")
    }
    return connection
  }

  @JvmOverloads
  fun authorizedFileConnection(context: Context, url: String, network: Network? = null): HttpURLConnection {
    val token = AccountSession.distributionBearer(context)
    return connection(url, network = network, token = token, context = context).also {
      ProtectedHttpResponse.trackProtectedConnection(context, it, token)
    }
  }

  fun update(network: Network? = null): JSONObject = fetch("$ROOT/update", null, network)

  fun betaUpdate(context: Context, network: Network? = null): JSONObject {
    val token = try {
      AccountSession.distributionBearer(context)
    } catch (_: AccountSession.DownloadPermissionDenied) {
      throw AccessDenied()
    }
    return fetch("$ROOT/file/update-beta.json", token, network, context)
  }

  fun catalog(context: Context): JSONObject {
    val token = try {
      AccountSession.distributionBearer(context)
    } catch (_: AccountSession.DownloadPermissionDenied) {
      throw AccessDenied()
    }
    if (Updater.isDevBuildsEnabled(context)) {
      runCatching { return fetch("$ROOT/file/catalog-beta.json", token, context = context) }
    }
    return fetch("$ROOT/catalog", token, context = context)
  }

  private fun fetch(url: String, token: String?, network: Network? = null, context: Context? = null): JSONObject {
    val label = url.removePrefix(ROOT).ifEmpty { "/" }
    val startedAt = SystemClock.elapsedRealtime()
    val connection =
      connection(
        url,
        network = network,
        token = token,
        context = context,
        connectTimeoutMs = METADATA_CONNECT_TIMEOUT_MS,
        readTimeoutMs = METADATA_READ_TIMEOUT_MS,
      )
    try {
      val code = connection.responseCode
      if (context != null && token != null) AccountSession.protectedResponse(context, token, code,
        connection.getHeaderField("X-Meridian-License-Recheck"), true)
      if (token != null && (code == 401 || code == 403)) {
        LogUtils.w(TAG, "fetch %s denied (HTTP %d) in %dms", label, code, SystemClock.elapsedRealtime() - startedAt)
        throw AccessDenied(AccountSession.denialMessage(connection.getHeaderField("X-Meridian-Reason"), code))
      }
      if (code != HttpURLConnection.HTTP_OK) {
        LogUtils.w(TAG, "fetch %s HTTP %d in %dms", label, code, SystemClock.elapsedRealtime() - startedAt)
        throw IOException("Máy chủ chưa cung cấp bản tải hợp lệ.")
      }
      val bytes = connection.inputStream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
          val count = input.read(buffer)
          if (count == -1) break
          if (out.size() + count > MAX_ENVELOPE) throw IOException("Bản kê quá lớn.")
          out.write(buffer, 0, count)
        }
        out.toByteArray()
      }
      val result = verifyEnvelope(bytes.toString(Charsets.UTF_8))
      LogUtils.i(TAG, "fetch %s OK (%d bytes) in %dms", label, bytes.size, SystemClock.elapsedRealtime() - startedAt)
      return result
    } catch (e: IOException) {
      LogUtils.w(
        TAG,
        "fetch %s failed (%s) in %dms",
        label,
        e.javaClass.simpleName,
        SystemClock.elapsedRealtime() - startedAt,
      )
      throw e
    } finally {
      connection.disconnect()
    }
  }
}
