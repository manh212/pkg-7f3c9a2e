package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.*
import org.junit.Test

class TaskRetryTest {
  @Test fun temporaryServerFailuresRetryTwiceAndRespectRetryAfter() {
    assertEquals(1000L, TaskRetry.delay(503, 0, null))
    assertEquals(2000L, TaskRetry.delay(503, 1, null))
    assertNull(TaskRetry.delay(503, 2, null))
    assertEquals(5000L, TaskRetry.delay(429, 0, "5"))
    assertNull(TaskRetry.delay(429, 0, "60"))
    assertNull(TaskRetry.delay(401, 0, null))
    assertNull(TaskRetry.delay(404, 0, null))
  }

  @Test fun httpDateRetryAfterUsesTheServerDeadline() {
    val now = java.time.Instant.parse("2026-12-06T10:00:00Z").toEpochMilli()
    assertEquals(5000L, TaskRetry.delay(503, 0, "Sun, 6 Dec 2026 10:00:05 GMT", now))
  }
}
