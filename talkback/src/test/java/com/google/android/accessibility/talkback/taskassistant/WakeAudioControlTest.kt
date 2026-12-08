package com.google.android.accessibility.talkback.taskassistant

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class WakeAudioControlTest {
  @Test fun slowMicrophoneCreationDoesNotBlockCallerOrQueueDuplicateStarts() {
    val version = AtomicLong()
    val entered = CountDownLatch(1)
    val unblock = CountDownLatch(1)
    val closed = CountDownLatch(1)
    val published = AtomicInteger()
    val controller = WakeAudioControl<AutoCloseable>({ it == version.get() })
    try {
      assertTrue(controller.start({ version.incrementAndGet() }, {
        entered.countDown()
        check(unblock.await(5, TimeUnit.SECONDS))
        AutoCloseable { closed.countDown() }
      }, { _, _ -> published.incrementAndGet() }))
      assertTrue(entered.await(3, TimeUnit.SECONDS))
      assertFalse(controller.start({ version.incrementAndGet() }, { error("duplicate") }, { _, _ -> }))
      assertEquals(1L, version.get())
      version.incrementAndGet()
      unblock.countDown()
      assertTrue(closed.await(3, TimeUnit.SECONDS))
      assertEquals(0, published.get())
    } finally {
      unblock.countDown()
      controller.shutdown()
    }
  }

  @Test fun slowStopDoesNotBlockSpeechCallerAndFinishesBeforeNextCapture() {
    val stopEntered = CountDownLatch(1)
    val stopUnblock = CountDownLatch(1)
    val created = CountDownLatch(1)
    val callerReturned = CountDownLatch(1)
    val stopped = CountDownLatch(1)
    val caller = Executors.newSingleThreadExecutor()
    val controller = WakeAudioControl<AutoCloseable>({ true })
    try {
      caller.execute {
        controller.release(AutoCloseable {
          stopEntered.countDown()
          check(stopUnblock.await(5, TimeUnit.SECONDS))
        }) { stopped.countDown() }
        callerReturned.countDown()
      }
      assertTrue(callerReturned.await(2, TimeUnit.SECONDS))
      assertTrue(stopEntered.await(2, TimeUnit.SECONDS))
      assertTrue(controller.start({ 1L }, {
        created.countDown()
        AutoCloseable { }
      }, { _, capture -> capture.close() }))
      assertEquals(1L, created.count)
      stopUnblock.countDown()
      assertTrue(stopped.await(2, TimeUnit.SECONDS))
      assertTrue(created.await(2, TimeUnit.SECONDS))
    } finally {
      stopUnblock.countDown()
      caller.shutdownNow()
      controller.shutdown()
    }
  }

  @Test fun stoppingDuringQueuedStartPreventsOpeningTheMicrophone() {
    val version = AtomicLong()
    val blocker = CountDownLatch(1)
    val done = CountDownLatch(1)
    val opens = AtomicInteger()
    val executor = Executors.newSingleThreadExecutor()
    executor.execute { blocker.await(5, TimeUnit.SECONDS) }
    val controller = WakeAudioControl<AutoCloseable>({ it == version.get() }, executor)
    try {
      assertTrue(controller.start({ version.incrementAndGet() }, {
        opens.incrementAndGet()
        AutoCloseable { }
      }, { _, capture -> capture.close() }))
      version.incrementAndGet()
      controller.release(null) { done.countDown() }
      blocker.countDown()
      assertTrue(done.await(3, TimeUnit.SECONDS))
      assertEquals(0, opens.get())
    } finally {
      blocker.countDown()
      controller.shutdown()
    }
  }

  @Test fun lateCleanupStillRunsAfterControllerShutdown() {
    val closed = CountDownLatch(1)
    val controller = WakeAudioControl<AutoCloseable>({ true })
    controller.shutdown()
    assertFalse(controller.start({ 1L }, { error("closed") }, { _, _ -> }))
    controller.release(AutoCloseable { closed.countDown() }) { }
    assertTrue(closed.await(3, TimeUnit.SECONDS))
  }
}
