package com.google.android.accessibility.talkback.taskassistant

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

internal class WakeAudioControl<T : AutoCloseable>(
  private val isCurrent: (Long) -> Boolean,
  private val executor: ExecutorService = Executors.newSingleThreadExecutor { task ->
    Thread(task, "meridian-wake-audio").apply { isDaemon = true }
  },
  private val failed: (Throwable) -> Unit = {},
) {
  private val starting = AtomicBoolean()

  fun start(nextToken: () -> Long, create: (Long) -> T?, started: (Long, T) -> Unit): Boolean {
    if (!starting.compareAndSet(false, true)) return false
    val token = nextToken()
    try {
      executor.execute {
        var capture: T? = null
        try {
          if (isCurrent(token)) {
            capture = create(token)
            val ready = capture
            if (ready != null && isCurrent(token)) {
              started(token, ready)
              capture = null
            }
          }
        } catch (error: Throwable) {
          failed(error)
        } finally {
          try {
            capture?.close()
          } catch (error: Throwable) {
            failed(error)
          } finally {
            starting.set(false)
          }
        }
      }
    } catch (_: RejectedExecutionException) {
      starting.set(false)
      return false
    }
    return true
  }

  fun release(capture: T?, after: () -> Unit) {
    val cleanup = Runnable { try { capture?.close() } finally { after() } }
    try {
      executor.execute(cleanup)
    } catch (_: RejectedExecutionException) {
      Thread(cleanup, "meridian-wake-release").apply { isDaemon = true }.start()
    }
  }

  fun shutdown() = executor.shutdown()
}
