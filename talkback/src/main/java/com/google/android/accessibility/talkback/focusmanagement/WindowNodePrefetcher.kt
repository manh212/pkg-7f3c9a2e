/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.focusmanagement

import android.os.Build
import android.os.SystemClock
import android.os.Process
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.BatteryUsageTracker
import com.google.android.accessibility.utils.LatencyExperiments
import com.google.android.accessibility.utils.PerformanceHintHelper
import com.google.android.accessibility.utils.LongItem
import com.google.android.accessibility.utils.WebInterfaceUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import java.util.function.Supplier
import kotlin.concurrent.withLock

/**
 * Reads the nodes of a window from the app on several threads at once, before the reading order is
 * built from them on the main thread.
 *
 * Building the order asks the app for one node at a time. Each request waits until the app's main
 * thread has finished what it is doing, and an app that redraws on every frame, such as One UI's
 * notification shade with five or more silent notifications, answers each one only after its next
 * frame: about 8 ms at 120 Hz, or over half a second for the shade. Requests from several threads
 * arrive together and are answered after the same frame, and each answer carries up to 50 nodes.
 * Android drops the extra nodes of an ordinary request when the next request has already been sent,
 * which during a build it always has, so these requests ask for them to be sent with the answer.
 *
 * The nodes land in Android's node cache. Events clear that cache on the main thread, so they stay
 * there until the build on the main thread is done.
 */
object WindowNodePrefetcher {
  private const val TAG = "BacktalkPrefetch"

  @Volatile private var enabled = true

  @JvmStatic fun setEnabled(value: Boolean) { enabled = value }

  private const val THREADS = 8

  /** How long the main thread waits for the nodes before it reads the rest itself. */
  private const val MAX_WAIT_MS = 300L

  /** Stops a window with a very large or looped tree. */
  private const val MAX_NODES = 5000

  private const val FLAGS =
    AccessibilityNodeInfo.FLAG_PREFETCH_SIBLINGS or
      AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID or
      AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE

  /** Android keeps a request client for every thread that asks for nodes, so the threads stay. */
  private val executor by lazy {
    val number = AtomicInteger()
    Executors.newFixedThreadPool(THREADS) { runnable ->
      Thread(
        {
          try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
          } catch (_: SecurityException) {
          } catch (_: IllegalArgumentException) {
          }
          PerformanceHintHelper.registerWorkerThread(Process.myTid())
          runnable.run()
        },
        "$TAG-${number.incrementAndGet()}",
      ).apply { isDaemon = true }
    }
  }

  /** Threads reading nodes now. All of them can still be waiting for an app that stopped answering. */
  private val running = AtomicInteger()

  /** Whether a background read is still warming the cache. */
  private val backgroundRunning = AtomicBoolean()

  /**
   * A background read in flight, and the window it is reading. Recorded when the read is
   * accepted, so a synchronous [prefetch] of the same window can wait for this read instead of
   * walking the same tree a second time.
   */
  private class BackgroundRead(@Volatile var windowId: Int) {
    val finished = CountDownLatch(1)
  }

  @Volatile private var backgroundRead: BackgroundRead? = null

  /**
   * Reads the nodes below [root] into Android's node cache, waiting at most [MAX_WAIT_MS]. Does
   * nothing for a window of [ownPackage]: its requests are answered on the main thread, which is
   * waiting here. Does nothing either while every thread is still waiting for an earlier window,
   * since none of them could start on this one.
   *
   * While a background read of this same window is still in flight — the usual case is a swipe
   * right after the reading order was thrown away, which starts such a read — this waits for
   * that read, never longer than a walk of its own would have waited, instead of walking the
   * same tree twice.
   */
  @JvmStatic
  fun prefetch(root: AccessibilityNodeInfoCompat, ownPackage: String) {
    if (
      !enabled || LatencyExperiments.Feature.NONBLOCKING_PREFETCH.enabled() ||
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        TextUtils.equals(root.packageName, ownPackage)
    ) {
      return
    }
    val background = backgroundRead
    if (background != null && background.windowId == root.windowId) {
      try {
        background.finished.await(MAX_WAIT_MS, TimeUnit.MILLISECONDS)
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
      }
      return
    }
    if (running.get() >= THREADS) {
      return
    }
    val start = SystemClock.uptimeMillis()
    val walk = Walk(start + MAX_WAIT_MS)
    walk.submit(root.unwrap(), inLongItem = LongItem.isInLongItem(root) || LongItem.isLongItem(root))
    walk.await()
    if (LogUtils.shouldLog(Log.DEBUG)) {
      Log.d(TAG, "Read ${walk.nodes.get()} nodes in ${SystemClock.uptimeMillis() - start} ms")
    }
  }

  @JvmStatic
  fun prefetchForBackgroundBuild(root: AccessibilityNodeInfoCompat, deadlineMs: Long) {
    if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
      return
    }
    val remainingMs = deadlineMs - SystemClock.uptimeMillis()
    if (remainingMs <= 0L) {
      return
    }
    val background = backgroundRead
    if (background != null && background.windowId == root.windowId) {
      try {
        background.finished.await(minOf(MAX_WAIT_MS, remainingMs), TimeUnit.MILLISECONDS)
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
      }
      return
    }
    if (running.get() >= THREADS) {
      return
    }
    val start = SystemClock.uptimeMillis()
    val walkDeadline = minOf(start + MAX_WAIT_MS, deadlineMs)
    val walk = Walk(walkDeadline)
    walk.submit(root.unwrap(), inLongItem = LongItem.isInLongItem(root) || LongItem.isLongItem(root))
    walk.await()
    if (LogUtils.shouldLog(Log.DEBUG)) {
      Log.d(TAG, "Background build read ${walk.nodes.get()} nodes in ${SystemClock.uptimeMillis() - start} ms")
    }
  }

  /**
   * Reads the nodes below the root that [rootSupplier] returns into Android's node cache without
   * waiting for them, so that a reading order built soon after finds them already read. The
   * supplier runs on this executor, never on the calling thread: finding the root costs binder
   * calls the caller should not pay for. Takes ownership of the supplied root, which is recycled
   * once the read ends. Does nothing while an earlier background read is still running, and under
   * the same conditions as [prefetch]; a call that does nothing never invokes the supplier.
   *
   * The read is recorded under [windowId] as soon as it is accepted, so that a synchronous
   * [prefetch] of that window waits for this read instead of walking the same tree again. The
   * supplier may fall back to another window's root; the record is corrected to that root's
   * window once it is resolved.
   */
  @JvmStatic
  fun prefetchInBackground(
    windowId: Int,
    rootSupplier: Supplier<AccessibilityNodeInfoCompat?>,
    ownPackage: String,
  ) {
    if (
      !enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        running.get() >= THREADS ||
        !backgroundRunning.compareAndSet(false, true)
    ) {
      return
    }
    BatteryUsageTracker.onWindowPrefetch()
    val read = BackgroundRead(windowId)
    backgroundRead = read
    try {
      executor.execute {
        try {
          val root = rootSupplier.get()
          if (root != null) {
            try {
              if (!TextUtils.equals(root.packageName, ownPackage)) {
                read.windowId = root.windowId
                val walk = Walk(SystemClock.uptimeMillis() + MAX_WAIT_MS)
                walk.submit(root.unwrap(), LongItem.isInLongItem(root) || LongItem.isLongItem(root))
                walk.await()
              }
            } finally {
              root.recycle()
            }
          }
        } finally {
          read.finished.countDown()
          if (backgroundRead === read) {
            backgroundRead = null
          }
          backgroundRunning.set(false)
        }
      }
    } catch (e: RejectedExecutionException) {
      read.finished.countDown()
      if (backgroundRead === read) {
        backgroundRead = null
      }
      backgroundRunning.set(false)
    }
  }

  private const val SIBLING_PREFETCH_WAIT_MS = 75L
  private val siblingPrefetchRunning = AtomicBoolean()

  @JvmStatic
  fun prefetchChildren(parents: List<AccessibilityNodeInfoCompat?>) {
    if (!enabled || LatencyExperiments.Feature.NONBLOCKING_PREFETCH.enabled() ||
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || running.get() >= THREADS) return
    val read = parents.asSequence().filterNotNull().filter { it.childCount > 1 }.take(32)
      .map { it.unwrap() }.toList()
    if (read.isEmpty() || !siblingPrefetchRunning.compareAndSet(false, true)) return
    val done = CountDownLatch(read.size)
    val expires = SystemClock.uptimeMillis() + SIBLING_PREFETCH_WAIT_MS
    val flags = AccessibilityNodeInfo.FLAG_PREFETCH_SIBLINGS or
      AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE
    for (parent in read) {
      executor.execute {
        running.incrementAndGet()
        try {
          if (SystemClock.uptimeMillis() < expires) parent.getChild(0, flags)
        } catch (e: RuntimeException) {
          Log.w(TAG, "Could not read children", e)
        } finally {
          running.decrementAndGet()
          done.countDown()
          if (done.count == 0L) siblingPrefetchRunning.set(false)
        }
      }
    }
    try {
      done.await(SIBLING_PREFETCH_WAIT_MS, TimeUnit.MILLISECONDS)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
    }
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  private class Walk(private val deadline: Long) {
    private val lock = ReentrantLock()
    private val finished = lock.newCondition()
    private var pending = 0
    @Volatile private var stopped = false
    /** Nodes compare by window and node ID. */
    private val seen = ConcurrentHashMap.newKeySet<AccessibilityNodeInfo>()
    val nodes = AtomicInteger()

    fun submit(node: AccessibilityNodeInfo, inLongItem: Boolean) {
      lock.withLock { pending++ }
      try {
        executor.execute {
          running.incrementAndGet()
          try {
            readChildren(node, inLongItem)
          } catch (e: RuntimeException) {
            Log.w(TAG, "Could not read nodes", e)
          } finally {
            running.decrementAndGet()
            done()
          }
        }
      } catch (e: RejectedExecutionException) {
        done()
      }
    }

    private fun done() {
      lock.withLock {
        pending--
        if (pending == 0) {
          finished.signalAll()
        }
      }
    }

    private fun readChildren(node: AccessibilityNodeInfo, inLongItem: Boolean) {
      // The order reads only the paragraphs in view of a long item. Reading all of them, over 400 in
      // a long ChatGPT answer, took the whole wait after every scroll.
      if (inLongItem && node.childCount > LongItem.MANY_CHILDREN) {
        return
      }
      for (i in 0 until node.childCount) {
        if (stopped) {
          return
        }
        val child = node.getChild(i, FLAGS) ?: continue
        if (nodes.incrementAndGet() >= MAX_NODES) {
          stopped = true
          return
        }
        val compat = AccessibilityNodeInfoCompat.wrap(child)
        // The order is not built inside web content, which is read through its own actions.
        if (child.childCount > 0 && seen.add(child) && !WebInterfaceUtils.supportsWebActions(compat)) {
          submit(child, inLongItem || LongItem.isLongItem(compat))
        }
      }
    }

    fun await() {
      lock.withLock {
        while (pending > 0) {
          val left = deadline - SystemClock.uptimeMillis()
          if (left <= 0) {
            break
          }
          finished.await(left, TimeUnit.MILLISECONDS)
        }
      }
      stopped = true
    }
  }
}
