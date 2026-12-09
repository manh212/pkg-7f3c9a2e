package com.google.android.accessibility.talkback.appstore

internal class LauncherPackageReload {
  private var loadedVersion = 0
  var pending = false
    private set

  fun loaded(version: Int) {
    loadedVersion = version
    pending = false
  }

  fun request(installedVersion: Int): Boolean {
    if (pending || loadedVersion <= 0 || installedVersion <= 0 || installedVersion == loadedVersion) {
      return false
    }
    pending = true
    return true
  }
}
