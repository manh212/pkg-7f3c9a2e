package com.google.android.accessibility.utils.output

internal class NativeOutputRecovery {
  @Volatile var profile = 0
    private set
  @Volatile var retryAt = 0L
    private set
  private var requireMmap = false
  private var attempts = 0

  val pending: Boolean get() = profile > 0

  @Synchronized
  fun remember(id: Int, mmap: Boolean) {
    if (pending || id <= 0) return
    profile = id
    requireMmap = mmap
  }

  @Synchronized
  fun opened(id: Int, mmap: Boolean, now: Long, earliest: Long): Long? {
    if (!pending) return null
    if (id == profile && (!requireMmap || mmap)) {
      clear()
      return null
    }
    val delay = when (attempts) {
      0 -> 2_000L
      1 -> 10_000L
      else -> 60_000L
    }
    attempts = minOf(4, attempts + 1)
    retryAt = maxOf(earliest, now + delay)
    return retryAt.takeIf { attempts <= 3 }
  }

  @Synchronized
  fun claim(now: Long): Boolean {
    if (!pending || retryAt == 0L || now < retryAt) return false
    retryAt = 0L
    return true
  }

  @Synchronized
  fun clear() {
    profile = 0
    retryAt = 0L
    requireMmap = false
    attempts = 0
  }
}
