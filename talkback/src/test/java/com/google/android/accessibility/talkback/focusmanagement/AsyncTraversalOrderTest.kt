package com.google.android.accessibility.talkback.focusmanagement

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.LatencyExperiments
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Supplier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class AsyncTraversalOrderTest {
  @Before
  fun setUp() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.ASYNC_ORDER, true)
    LatencyExperiments.setPreparationAllowed(true)
    TraversalTreeCache.enabled = true
    TraversalTreeCache.clear("test")
  }

  @After
  fun reset() {
    AsyncTraversalOrder.cancel()
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.ASYNC_ORDER, false)
    LatencyExperiments.setPreparationAllowed(false)
    TraversalTreeCache.clear("test")
  }

  private fun root(): AccessibilityNodeInfoCompat =
    AccessibilityNodeInfoCompat.wrap(AccessibilityNodeInfo.obtain().apply { packageName = "example" })

  private fun await(result: AtomicReference<AsyncTraversalOrder.Result?>): AsyncTraversalOrder.Result {
    val end = System.nanoTime() + 3_000_000_000L
    while (System.nanoTime() < end) {
      shadowOf(Looper.getMainLooper()).idle()
      result.get()?.let { return it }
      Thread.sleep(5)
    }
    fail("Background order did not publish a result at uptime ${SystemClock.uptimeMillis()}")
    throw AssertionError()
  }

  @Test
  fun completeOrderPublishesBeforeTheNavigationCallback() {
    val root = root()
    val result = AtomicReference<AsyncTraversalOrder.Result?>()
    AsyncTraversalOrder.request(root, null) {
      if (it == AsyncTraversalOrder.Result.READY) assertNotNull(TraversalTreeCache.get(root, root))
      result.set(it)
    }
    assertEquals(AsyncTraversalOrder.Result.READY, await(result))
  }

  @Test
  fun changedContentRejectsTheOrderBeforePublishingIt() {
    val result = AtomicReference<AsyncTraversalOrder.Result?>()
    AsyncTraversalOrder.request(root(), null) { result.set(it) }
    val changed = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    TraversalTreeCache.onAccessibilityEvent(changed)
    changed.recycle()
    assertEquals(AsyncTraversalOrder.Result.STALE, await(result))
  }

  @Test
  fun cancellationImmediatelyReleasesTheWaitingNavigation() {
    var callbacks = 0
    val result = AtomicReference<AsyncTraversalOrder.Result?>()
    AsyncTraversalOrder.request(root(), null) { callbacks++; result.set(it) }
    AsyncTraversalOrder.cancel()
    assertEquals(AsyncTraversalOrder.Result.CANCELLED, await(result))
    assertEquals(1, callbacks)
  }
  @Test
  fun newRequestCanCompleteImmediatelyAfterCancellation() {
    val first = AtomicReference<AsyncTraversalOrder.Result?>()
    val next = AtomicReference<AsyncTraversalOrder.Result?>()
    AsyncTraversalOrder.request(root(), null) { first.set(it) }
    AsyncTraversalOrder.cancel()
    AsyncTraversalOrder.request(root(), null) { next.set(it) }
    assertEquals(AsyncTraversalOrder.Result.CANCELLED, first.get())
    assertEquals(AsyncTraversalOrder.Result.READY, await(next))
  }

  // Q6: warm() is called during the focus event's dispatch, before the processor queues
  // the event for the compositor (ProcessorEventQueue posts its SPEAK turn after warm's
  // post). The build must start only after that queued composition turn has run — one
  // extra queue turn, no timer — so the whole-tree walk never overlaps the main thread's
  // composition of the focus event's feedback.
  @Test
  fun warmBuildStartsOnlyAfterTheQueuedCompositionTurn() {
    val order = Collections.synchronizedList(mutableListOf<String>())
    val root = root()
    AsyncTraversalOrder.warm(7, Supplier {
      order.add("build-started")
      root
    })
    // The compositor's turn, queued after warm's post.
    Handler(Looper.getMainLooper()).post { order.add("composed") }
    val shadowLooper = shadowOf(Looper.getMainLooper())
    // First turn: warm's defer task runs and re-posts the real start. No build yet.
    shadowLooper.runOneTask()
    assertEquals(emptyList<String>(), order)
    // Second turn: the compositor's turn runs. Still no build.
    shadowLooper.runOneTask()
    assertEquals(listOf("composed"), order)
    // Third turn: the deferred start runs, and the build starts on the NavigationOrder thread.
    shadowLooper.runOneTask()
    awaitEntry(order, "build-started")
    assertEquals(listOf("composed", "build-started"), order)
  }

  // Q6: calling warm() again before the looper runs replaces the pending defer, so only
  // one build starts.
  @Test
  fun warmCalledTwiceBeforeTheLooperRunsStartsOnlyOneBuild() {
    val starts = AtomicInteger(0)
    val root = root()
    AsyncTraversalOrder.warm(7, Supplier {
      starts.incrementAndGet()
      root
    })
    AsyncTraversalOrder.warm(7, Supplier {
      starts.incrementAndGet()
      root
    })
    shadowOf(Looper.getMainLooper()).idle()
    awaitStarts(starts, 1)
    assertEquals(1, starts.get())
  }

  // Q6: cancel() before any turn drops the pending defer, so no build starts.
  @Test
  fun warmCancelledBeforeTheDeferTurnNeverBuilds() {
    val starts = AtomicInteger(0)
    val root = root()
    AsyncTraversalOrder.warm(7, Supplier {
      starts.incrementAndGet()
      root
    })
    AsyncTraversalOrder.cancel()
    shadowOf(Looper.getMainLooper()).idle()
    Thread.sleep(100)
    assertEquals(0, starts.get())
  }

  // Q6: cancel() after the defer turn ran but before the deferred start drops the start
  // too — the pending task is tracked across the handoff from defer to start.
  @Test
  fun warmCancelledAfterTheDeferTurnNeverBuilds() {
    val starts = AtomicInteger(0)
    val root = root()
    AsyncTraversalOrder.warm(7, Supplier {
      starts.incrementAndGet()
      root
    })
    shadowOf(Looper.getMainLooper()).runOneTask()
    AsyncTraversalOrder.cancel()
    shadowOf(Looper.getMainLooper()).idle()
    Thread.sleep(100)
    assertEquals(0, starts.get())
  }

  // Q3 (a): two warm() calls for the same window while the first is still pending do not
  // re-arm the pending start — the first warm's supplier builds, the second never runs.
  // Under the old re-arm behaviour the second supplier would build instead.
  @Test
  fun warmSameWindowTwiceKeepsTheFirstPendingWarm() {
    val firstStarts = AtomicInteger(0)
    val secondStarts = AtomicInteger(0)
    val root = root()
    AsyncTraversalOrder.warm(7, Supplier {
      firstStarts.incrementAndGet()
      root
    })
    AsyncTraversalOrder.warm(7, Supplier {
      secondStarts.incrementAndGet()
      root
    })
    shadowOf(Looper.getMainLooper()).idle()
    awaitStarts(firstStarts, 1)
    Thread.sleep(100)
    assertEquals(1, firstStarts.get())
    assertEquals(0, secondStarts.get())
  }

  // Q3 (b): warm() for a different window still re-arms — the first window's pending warm
  // is cancelled and the new window's supplier builds.
  @Test
  fun warmDifferentWindowRearmsThePendingWarm() {
    val firstStarts = AtomicInteger(0)
    val secondStarts = AtomicInteger(0)
    val root = root()
    AsyncTraversalOrder.warm(7, Supplier {
      firstStarts.incrementAndGet()
      root
    })
    AsyncTraversalOrder.warm(9, Supplier {
      secondStarts.incrementAndGet()
      root
    })
    shadowOf(Looper.getMainLooper()).idle()
    awaitStarts(secondStarts, 1)
    Thread.sleep(100)
    assertEquals(0, firstStarts.get())
    assertEquals(1, secondStarts.get())
  }

  // Q3 (c): warm() while a build is active queues the warm behind it instead of dropping
  // it — the queued build starts when the active build completes. The first build's root
  // supplier blocks the NavigationOrder thread on a latch, so the active build is still
  // running when the second warm's start task runs; the latch is always released, even if
  // an assertion fails, so a stuck executor cannot stall later tests.
  @Test
  fun warmWhileBuildActiveQueuesBehindIt() {
    val release = CountDownLatch(1)
    val root = root()
    try {
      AsyncTraversalOrder.warm(7, Supplier {
        release.await(10, TimeUnit.SECONDS)
        root
      })
      shadowOf(Looper.getMainLooper()).idle()
      val queuedStarts = AtomicInteger(0)
      AsyncTraversalOrder.warm(7, Supplier {
        queuedStarts.incrementAndGet()
        root
      })
      shadowOf(Looper.getMainLooper()).idle()
      // The queued warm has not started while the first build is still active.
      Thread.sleep(100)
      assertEquals(0, queuedStarts.get())
      release.countDown()
      awaitStartsIdle(queuedStarts, 1)
      assertEquals(1, queuedStarts.get())
    } finally {
      release.countDown()
    }
  }

  // Q3 (d): request() pre-empts a pending warm — the warm never starts and the request's
  // build runs and its callback fires. The first build is a warm whose root supplier
  // blocks the NavigationOrder thread, so the second warm is queued behind it when the
  // request arrives and replaces it.
  @Test
  fun requestPreemptsPendingWarm() {
    val release = CountDownLatch(1)
    val root = root()
    val warmStarts = AtomicInteger(0)
    val result = AtomicReference<AsyncTraversalOrder.Result?>()
    try {
      AsyncTraversalOrder.warm(7, Supplier {
        release.await(10, TimeUnit.SECONDS)
        root
      })
      shadowOf(Looper.getMainLooper()).idle()
      AsyncTraversalOrder.warm(7, Supplier {
        warmStarts.incrementAndGet()
        root
      })
      shadowOf(Looper.getMainLooper()).idle()
      AsyncTraversalOrder.request(root(), null) { result.set(it) }
      release.countDown()
      assertEquals(AsyncTraversalOrder.Result.READY, await(result))
      Thread.sleep(100)
      assertEquals(0, warmStarts.get())
    } finally {
      release.countDown()
    }
  }

  // Q3 (e): a pending request job is NOT clobbered by a later warm — the request's build
  // still runs and its callback fires, and the warm never starts.
  @Test
  fun warmDoesNotClobberPendingRequest() {
    val release = CountDownLatch(1)
    val root = root()
    val warmStarts = AtomicInteger(0)
    val result = AtomicReference<AsyncTraversalOrder.Result?>()
    try {
      AsyncTraversalOrder.warm(7, Supplier {
        release.await(10, TimeUnit.SECONDS)
        root
      })
      shadowOf(Looper.getMainLooper()).idle()
      AsyncTraversalOrder.request(root(), null) { result.set(it) }
      AsyncTraversalOrder.warm(7, Supplier {
        warmStarts.incrementAndGet()
        root
      })
      shadowOf(Looper.getMainLooper()).idle()
      release.countDown()
      assertEquals(AsyncTraversalOrder.Result.READY, await(result))
      Thread.sleep(100)
      assertEquals(0, warmStarts.get())
    } finally {
      release.countDown()
    }
  }

  private fun awaitEntry(order: List<String>, entry: String) {
    val end = System.nanoTime() + 3_000_000_000L
    while (System.nanoTime() < end) {
      if (order.contains(entry)) return
      Thread.sleep(5)
    }
    fail("Warm build did not start: '$entry' was never recorded")
  }

  private fun awaitStarts(starts: AtomicInteger, expected: Int) {
    val end = System.nanoTime() + 3_000_000_000L
    while (System.nanoTime() < end) {
      if (starts.get() == expected) return
      Thread.sleep(5)
    }
    fail("Expected $expected build starts, got ${starts.get()}")
  }

  private fun awaitStartsIdle(starts: AtomicInteger, expected: Int) {
    val shadowLooper = shadowOf(Looper.getMainLooper())
    val end = System.nanoTime() + 3_000_000_000L
    while (System.nanoTime() < end) {
      shadowLooper.idle()
      if (starts.get() == expected) return
      Thread.sleep(5)
    }
    fail("Expected $expected build starts, got ${starts.get()}")
  }

  @Test fun lateOrderCannotReplayTheSwipeAfterItsLocalFallback() {
    val results = mutableListOf<AsyncTraversalOrder.Result>()
    val callback = AsyncTraversalOrder.boundedSwipe { results.add(it) }
    val main = shadowOf(Looper.getMainLooper())
    main.idleFor(AsyncTraversalOrder.SWIPE_WAIT_MS - 1, TimeUnit.MILLISECONDS)
    assertEquals(0, results.size)
    main.idleFor(1, TimeUnit.MILLISECONDS)
    callback.accept(AsyncTraversalOrder.Result.READY)
    assertEquals(listOf(AsyncTraversalOrder.Result.FAILED), results)
  }

  @Test fun completedAndCancelledSwipesCannotAlsoTimeOut() {
    val results = mutableListOf<AsyncTraversalOrder.Result>()
    for (result in listOf(AsyncTraversalOrder.Result.READY, AsyncTraversalOrder.Result.CANCELLED)) {
      val callback = AsyncTraversalOrder.boundedSwipe { results.add(it) }
      callback.accept(result)
    }
    shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
    assertEquals(listOf(AsyncTraversalOrder.Result.READY, AsyncTraversalOrder.Result.CANCELLED), results)
  }

  @Test fun repeatedRequestsShareThePendingBuildWithoutCancellingTheFirstSwipe() {
    val release = CountDownLatch(1)
    val first = AtomicReference<AsyncTraversalOrder.Result?>()
    val second = AtomicReference<AsyncTraversalOrder.Result?>()
    try {
      AsyncTraversalOrder.warm(9, Supplier {
        release.await(10, TimeUnit.SECONDS)
        null
      })
      shadowOf(Looper.getMainLooper()).idle()
      AsyncTraversalOrder.request(root(), null) { first.set(it) }
      AsyncTraversalOrder.request(root(), null) { second.set(it) }
      release.countDown()
      assertEquals(AsyncTraversalOrder.Result.READY, await(first))
      assertEquals(AsyncTraversalOrder.Result.READY, await(second))
    } finally {
      release.countDown()
    }
  }

  @Test fun completedOrderIsDiscardedOnlyWhenTheActivePivotWindowHasChanged() {
    assertEquals(true, FocusProcessorForLogicalNavigation.leftNavigationWindow(3, 3, 7))
    assertEquals(false, FocusProcessorForLogicalNavigation.leftNavigationWindow(3, 3, 3))
    assertEquals(false, FocusProcessorForLogicalNavigation.leftNavigationWindow(3, 3, -1))
    assertEquals(false, FocusProcessorForLogicalNavigation.leftNavigationWindow(3, 7, 7))
    assertEquals(false, FocusProcessorForLogicalNavigation.leftNavigationWindow(-1, -1, 7))
  }
}
