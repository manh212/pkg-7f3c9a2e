package com.google.android.accessibility.talkback.aitts

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor

internal class VoicePackGate(private val worker: Executor, private val invalidate: () -> Unit) {
  internal class Ticket {
    private val latch = CountDownLatch(1)
    private val listeners = mutableListOf<(Boolean) -> Unit>()
    @Volatile var allowed = false
      private set
    val finished get() = latch.count == 0L

    fun whenReady(action: (Boolean) -> Unit) {
      synchronized(this) {
        if (!finished) {
          listeners.add(action)
          return
        }
      }
      action(allowed)
    }

    fun await(): Boolean = try {
      latch.await()
      allowed
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      false
    }

    fun finish(success: Boolean): List<(Boolean) -> Unit> = synchronized(this) {
      allowed = success
      latch.countDown()
      listeners.toList().also { listeners.clear() }
    }

    companion object {
      fun completed(allowed: Boolean): Ticket = Ticket().also { it.finish(allowed) }
    }
  }

  private class Attempt(val network: Any?, val ticket: Ticket)
  @Volatile private var current: Attempt? = null

  fun permits(ticket: Ticket): Boolean = current?.ticket === ticket && ticket.allowed

  fun request(network: Any?, opening: Boolean, verify: () -> Boolean): Ticket {
    val attempt: Attempt
    val cancel: Boolean
    synchronized(this) {
      val last = current
      if (!opening && last != null && last.network == network &&
        (!last.ticket.finished || last.ticket.allowed)) return last.ticket
      cancel = last?.ticket?.allowed == true
      val pending = last?.ticket?.takeUnless { it.finished }
      attempt = Attempt(network, pending ?: Ticket())
      current = attempt
    }
    if (cancel) invalidate()
    worker.execute {
      if (current !== attempt) return@execute
      val ok = try {
        verify()
      } catch (_: Throwable) {
        false
      }
      val listeners = synchronized(this) {
        if (current !== attempt) return@execute
        attempt.ticket.finish(ok)
      }
      for (listener in listeners) runCatching { listener(ok && permits(attempt.ticket)) }
    }
    return attempt.ticket
  }
}
