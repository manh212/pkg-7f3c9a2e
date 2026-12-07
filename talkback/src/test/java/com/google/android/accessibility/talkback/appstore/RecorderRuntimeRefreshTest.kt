package com.google.android.accessibility.talkback.appstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderRuntimeRefreshTest {
  private var busy = false
  private var suspended = false
  private var stops = 0
  private var loads = 0
  private val tasks = mutableListOf<Pair<Long, () -> Unit>>()
  private val runtime = RecorderRuntimeRefresh(
    busy = { busy },
    suspendMonitor = { suspended = true },
    stopService = { stops++ },
    resumeMonitor = { suspended = false },
    preload = { loads++ },
    schedule = { delay, task -> tasks.add(delay to task); Unit },
  )

  @Test fun repeatedSyncDoesNotCreateDuplicateMonitors() {
    runtime.sync(9)
    runtime.sync(9)
    assertEquals(1, loads)
    assertEquals(0, stops)
    assertTrue(tasks.isEmpty())
  }

  @Test fun updateStopsOldServiceBeforeLoadingNewMonitor() {
    runtime.sync(9)
    runtime.sync(10)
    assertTrue(suspended)
    assertEquals(1, stops)
    assertEquals(1, loads)
    val task = tasks.removeAt(0)
    assertEquals(1000L, task.first)
    task.second()
    assertFalse(suspended)
    assertEquals(2, loads)
  }

  @Test fun activeRecordingFinishesBeforeRuntimeReplacement() {
    runtime.sync(9)
    busy = true
    runtime.sync(10)
    assertEquals(0, stops)
    assertFalse(suspended)
    runtime.sync(10)
    assertEquals(1, tasks.size)
    busy = false
    tasks.removeAt(0).second()
    assertEquals(1, stops)
    tasks.removeAt(0).second()
    assertEquals(2, loads)
  }

  @Test fun rapidUpdatesCoalesceIntoOneReplacement() {
    runtime.sync(9)
    runtime.sync(10)
    runtime.sync(11)
    tasks.removeAt(0).second()
    runtime.sync(11)
    assertEquals(1, stops)
    assertEquals(2, loads)
    assertTrue(tasks.isEmpty())
  }

  @Test fun removalStopsWithoutLoadingMissingPlugin() {
    runtime.sync(9)
    busy = true
    runtime.sync(0)
    assertEquals(1, stops)
    tasks.removeAt(0).second()
    assertEquals(1, loads)
  }

  @Test fun coldStartWithoutPluginDoesNotStartAnything() {
    runtime.sync(0)
    assertEquals(0, loads)
    assertEquals(0, stops)
  }
}
