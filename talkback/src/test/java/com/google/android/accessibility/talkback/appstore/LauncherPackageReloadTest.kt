package com.google.android.accessibility.talkback.appstore

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherPackageReloadTest {
  @Test
  fun requestsRecreationOnlyOnceWhenInstalledPackageChanges() {
    val reload = LauncherPackageReload()
    reload.loaded(53)
    assertFalse(reload.request(53))
    assertFalse(reload.pending)
    assertTrue(reload.request(54))
    assertTrue(reload.pending)
    assertFalse(reload.request(54))
    reload.loaded(54)
    assertFalse(reload.pending)
    assertFalse(reload.request(54))
  }

  @Test
  fun reloadsAfterRollbackButIgnoresMissingOrUninitializedPackages() {
    val reload = LauncherPackageReload()
    assertFalse(reload.request(54))
    reload.loaded(54)
    assertFalse(reload.request(0))
    assertTrue(reload.request(53))
  }
}
