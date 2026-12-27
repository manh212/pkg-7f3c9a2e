package com.google.android.accessibility.talkback.aitts

import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier

internal class DongLaoDecodePipeline(
  private val active: BooleanSupplier,
  private val consume: (FloatArray) -> Unit,
  private val finish: () -> Unit,
  private val cleanup: () -> Unit,
) : Closeable {
  private val queue = ArrayBlockingQueue<FloatArray>(2)
  private val end = FloatArray(0)
  private val failure = AtomicReference<Throwable?>()
  private val worker = Thread({
    try {
      while (active.asBoolean && !Thread.currentThread().isInterrupted) {
        val batch = queue.take()
        if (batch === end) {
          finish()
          break
        }
        consume(batch)
      }
    } catch (error: Throwable) {
      failure.set(error)
    } finally {
      try { cleanup() } catch (error: Throwable) { failure.compareAndSet(null, error) }
    }
  }, "DongLao-decoder").apply { start() }

  private fun checkActive() {
    failure.get()?.let { throw it }
    if (!active.asBoolean || Thread.currentThread().isInterrupted || !worker.isAlive) {
      throw InterruptedException()
    }
  }

  fun submit(batch: FloatArray) {
    require(batch.isNotEmpty())
    enqueue(batch)
  }

  private fun enqueue(batch: FloatArray) {
    while (true) {
      checkActive()
      if (queue.offer(batch, 25, TimeUnit.MILLISECONDS)) return
    }
  }

  fun complete() {
    enqueue(end)
    while (worker.isAlive) {
      if (!active.asBoolean || Thread.currentThread().isInterrupted) throw InterruptedException()
      worker.join(25)
    }
    failure.get()?.let { throw it }
  }

  override fun close() {
    worker.interrupt()
    var interrupted = Thread.interrupted()
    while (worker.isAlive) {
      try { worker.join() } catch (_: InterruptedException) { interrupted = true }
    }
    if (interrupted) Thread.currentThread().interrupt()
  }
}
