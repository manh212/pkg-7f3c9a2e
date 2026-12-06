package com.google.android.accessibility.talkback.taskassistant

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal object TaskRetry {
  fun delay(status: Int?, attempt: Int, retryAfter: String?, now: Long = System.currentTimeMillis()): Long? {
    if (attempt >= 2 || status !in setOf(null, 408, 429, 500, 502, 503, 504)) return null
    val requested = retryAfter?.trim()?.let { value ->
      value.toLongOrNull()?.takeIf { it >= 0 }?.let { it.coerceAtMost(Long.MAX_VALUE / 1000) * 1000 }
        ?: runCatching {
          (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now)
            .coerceAtLeast(0)
        }.getOrNull()
    }
    if (requested != null && requested > 10_000) return null
    return maxOf(1000L shl attempt.coerceIn(0, 1), requested ?: 0)
  }
}
