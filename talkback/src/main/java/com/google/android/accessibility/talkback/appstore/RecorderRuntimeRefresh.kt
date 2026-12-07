package com.google.android.accessibility.talkback.appstore

internal class RecorderRuntimeRefresh(
  private val busy: () -> Boolean,
  private val suspendMonitor: () -> Unit,
  private val stopService: () -> Unit,
  private val resumeMonitor: () -> Unit,
  private val preload: () -> Unit,
  private val schedule: (Long, () -> Unit) -> Unit,
) {
  private var loadedVersion: Int? = null
  private var requestedVersion = 0
  private var refreshing = false
  private var pollScheduled = false

  fun sync(version: Int) {
    requestedVersion = version
    reconcile()
  }

  private fun reconcile() {
    if (refreshing) return
    if (loadedVersion == null) {
      loadedVersion = requestedVersion
      if (requestedVersion > 0) preload()
      return
    }
    if (loadedVersion == requestedVersion) return
    if (requestedVersion > 0 && busy()) {
      if (!pollScheduled) {
        pollScheduled = true
        schedule(500) {
          pollScheduled = false
          reconcile()
        }
      }
      return
    }
    refreshing = true
    suspendMonitor()
    stopService()
    schedule(1000) {
      loadedVersion = requestedVersion
      resumeMonitor()
      refreshing = false
      if (requestedVersion > 0) preload()
    }
  }
}
