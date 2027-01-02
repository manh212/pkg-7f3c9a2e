package com.google.android.accessibility.talkback.livescreencontrol

import android.content.SharedPreferences
import com.google.android.accessibility.talkback.actor.gemini.AiApiKeyPool
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.accessibility.talkback.actor.gemini.GeminiFailure

internal enum class LiveFailure(val description: String) {
    KEY("Khóa API bị từ chối. Hãy kiểm tra khóa Gemini."),
    ACCESS("Dự án hoặc khóa API chưa có quyền sử dụng trợ lý trực tuyến."),
    QUOTA("Đã đạt hạn mức Gemini Live. Hãy thử lại sau hoặc chọn khóa API còn hạn mức."),
    CONFIG("Dịch vụ không hỗ trợ cấu hình trợ lý này."),
    SESSION("Không xác thực được phiên Meridian. Hãy kiểm tra tài khoản và thử lại."),
    MERIDIAN_ACCESS("Tính năng trợ lý trực tuyến không khả dụng với tài khoản Meridian hiện tại."),
    SERVER_RATE("Bạn đã yêu cầu kết nối trợ lý quá nhiều lần. Hãy thử lại sau."),
    TLS("Không thiết lập được kết nối bảo mật với máy chủ Meridian."),
    POLICY("Gemini từ chối phiên trợ lý theo chính sách của dịch vụ."),
    NETWORK("Không kết nối được với trợ lý. Hãy kiểm tra mạng và thử lại."),
    BUSY("Dịch vụ trợ lý đang bận hoặc tạm thời không khả dụng. Hãy thử lại sau."),
    CLOSED("Dịch vụ đã đóng phiên trợ lý.");

    val recoverable get() = this == NETWORK || this == BUSY || this == CLOSED

    companion object {
        fun classify(code: Int, detail: String, network: Boolean = false): LiveFailure {
            val reason = detail.lowercase().replace('_', ' ')
            return when {
                "meridian session" in reason -> SESSION
                "meridian access denied" in reason -> MERIDIAN_ACCESS
                "meridian rate limited" in reason -> SERVER_RATE
                "meridian capacity" in reason -> BUSY
                "meridian tls" in reason -> TLS
                "upstream policy" in reason -> POLICY
                "idle timeout" in reason -> CLOSED
                "upstream unavailable" in reason -> BUSY
                code == 429 || listOf("quota", "resource exhausted", "rate limit", "too many requests")
                    .any { it in reason } -> QUOTA
                code == 401 || "unauthenticated" in reason || "api key or authentication" in reason ||
                    ("api key" in reason && listOf("invalid", "expired", "not valid", "leaked", "revoked")
                        .any { it in reason }) -> KEY
                code == 403 || "permission denied" in reason || "access denied" in reason ||
                    "not authorized" in reason || "forbidden" in reason -> ACCESS
                code in listOf(400, 404, 1003, 1007) || "invalid argument" in reason ||
                    "not supported" in reason -> CONFIG
                code in 500..599 || code in listOf(1011, 1012, 1013, 1014) -> BUSY
                network || code in listOf(408, 1001, 1006) -> NETWORK
                else -> CLOSED
            }
        }
    }
}

internal class LiveSessionKeys(private val prefs: SharedPreferences, fallback: String) {
    private val provider = AiProvider.GEMINI
    private fun health(key: String) = AiApiKeyPool.healthOfCandidate(prefs, provider, key)
    private val ordered = AiApiKeyPool.candidateKeys(prefs, provider, fallback).distinct()
    private val candidates = ordered.filter { health(it) == AiApiKeyPool.KeyHealth.Ready }
    val initialFailure: LiveFailure? = when {
        candidates.isNotEmpty() || ordered.isEmpty() -> null
        ordered.any { health(it) is AiApiKeyPool.KeyHealth.Cooldown } -> LiveFailure.QUOTA
        else -> LiveFailure.KEY
    }
    private var position = 0
    private var retries = 0
    private var accepted = false
    val key get() = candidates.getOrNull(position).orEmpty()

    fun ready() {
        if (!accepted) AiApiKeyPool.reportSuccess(prefs, provider, key)
        accepted = true
        LiveControlTrace.event("live setup accepted candidate=${position + 1}")
    }

    fun retryDelay(failure: LiveFailure, code: Int): Long? {
        LiveControlTrace.connectionFailure(failure, code, accepted, position + 1)
        when (failure) {
            LiveFailure.KEY -> AiApiKeyPool.reportFailure(prefs, provider, key, GeminiFailure.Kind.API_KEY)
            LiveFailure.QUOTA -> AiApiKeyPool.reportFailure(prefs, provider, key, GeminiFailure.Kind.QUOTA)
            else -> Unit
        }
        if (accepted || key.isBlank()) return null
        when (failure) {
            LiveFailure.KEY, LiveFailure.ACCESS, LiveFailure.QUOTA -> {
                val next = (position + 1 until candidates.size).firstOrNull {
                    health(candidates[it]) == AiApiKeyPool.KeyHealth.Ready
                }
                    ?: return null
                position = next
                return 150L
            }
            LiveFailure.NETWORK, LiveFailure.BUSY, LiveFailure.CLOSED -> {
                if (retries >= 2 || (failure == LiveFailure.CLOSED && code != 1000)) return null
                retries++
                return 600L * retries
            }
            else -> return null
        }
    }
}
