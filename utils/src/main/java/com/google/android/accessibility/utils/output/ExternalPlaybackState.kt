package com.google.android.accessibility.utils.output

internal class ExternalPlaybackState {
  @Volatile var active: Boolean = false
    private set

  private var idleSinceMs: Long? = null

  @Synchronized
  fun observe(playing: Boolean, nowMs: Long): Boolean {
    if (playing) {
      active = true
      idleSinceMs = null
      return false
    }
    if (!active) return false
    val idleSince = idleSinceMs ?: nowMs.also { idleSinceMs = it }
    if (nowMs - idleSince < RESTORE_DELAY_MS) return false
    reset()
    return true
  }

  @Synchronized
  fun nextCheckDelayMs(nowMs: Long): Long? {
    if (!active) return null
    return idleSinceMs?.let { (RESTORE_DELAY_MS - (nowMs - it)).coerceAtLeast(0) }
      ?: ACTIVE_CHECK_DELAY_MS
  }

  @Synchronized
  fun reset() {
    active = false
    idleSinceMs = null
  }

  private companion object {
    const val RESTORE_DELAY_MS = 350L
    const val ACTIVE_CHECK_DELAY_MS = 500L
  }
}
