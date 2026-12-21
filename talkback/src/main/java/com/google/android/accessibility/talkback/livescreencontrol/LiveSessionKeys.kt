package com.google.android.accessibility.talkback.livescreencontrol

import android.content.SharedPreferences
import com.google.android.accessibility.talkback.actor.gemini.AiApiKeyPool
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.accessibility.talkback.actor.gemini.GeminiFailure

internal enum class LiveFailure(val description: String) {
    KEY("Khóa API bị từ chối. Hãy kiểm tra khóa Gemini."),
    ACCESS("Dự án hoặc khóa API chưa có quyền sử dụng trợ lý trực tuyến."),
    QUOTA("Đã đạt hạn mức trợ lý trực tuyến. Hãy thử lại sau."),
    CONFIG("Dịch vụ không hỗ trợ cấu hình trợ lý này."),
    NETWORK("Không kết nối được với trợ lý. Hãy kiểm tra mạng và thử lại."),
    BUSY("Dịch vụ trợ lý đang bận. Hãy thử lại sau."),
    CLOSED("Dịch vụ đã đóng phiên trợ lý.");

    companion object {
        fun classify(code: Int, detail: String, network: Boolean = false): LiveFailure {
            val reason = detail.lowercase().replace('_', ' ')
            return when {
                code == 429 || listOf("quota", "resource exhausted", "rate limit", "too many requests")
                    .any { it in reason } -> QUOTA
                code == 401 || "unauthenticated" in reason ||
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
    private val candidates = AiApiKeyPool.candidateKeys(prefs, provider, fallback).distinct()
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
        LiveControlTrace.event("live failure=$failure code=$code accepted=$accepted candidate=${position + 1}")
        when (failure) {
            LiveFailure.KEY -> AiApiKeyPool.reportFailure(prefs, provider, key, GeminiFailure.Kind.API_KEY)
            LiveFailure.QUOTA -> AiApiKeyPool.reportFailure(prefs, provider, key, GeminiFailure.Kind.QUOTA)
            else -> Unit
        }
        if (accepted || key.isBlank()) return null
        when (failure) {
            LiveFailure.KEY, LiveFailure.ACCESS, LiveFailure.QUOTA -> {
                val available = AiApiKeyPool.candidateKeys(prefs, provider, advanceRoundRobin = false)
                val next = (position + 1 until candidates.size).firstOrNull { candidates[it] in available }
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
