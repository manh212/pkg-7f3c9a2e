package com.google.android.accessibility.talkback.appstore

internal class LauncherHomeRecoveryPolicy {
  private var deadline = 0L
  private var attempts = 0
  private var nextAttempt = 0L
  private var overviewGraceUntil = 0L

  fun arm(now: Long, remainingMs: Long) {
    deadline = now + remainingMs.coerceIn(0L, 300_000L)
    attempts = 0
    nextAttempt = now
  }

  fun noteOverviewTriggered(now: Long) {
    overviewGraceUntil = maxOf(overviewGraceUntil, now + OVERVIEW_GRACE_MS)
  }

  fun pending(now: Long): Boolean = now < deadline && attempts < 2

  fun shouldRestore(
    now: Long, unlocked: Boolean, isDefault: Boolean, available: Boolean,
    fallbackVisible: Boolean, recentsVisible: Boolean = false,
  ): Boolean {
    if (!isDefault || !available) {
      deadline = 0L
      return false
    }
    if (!pending(now) || now < nextAttempt || !unlocked || !fallbackVisible) return false
    if (recentsVisible || now < overviewGraceUntil) return false
    attempts++
    nextAttempt = now + 2000L
    return true
  }

  fun complete() { deadline = 0L }

  companion object {
    const val OVERVIEW_GRACE_MS = 4000L
  }
}
