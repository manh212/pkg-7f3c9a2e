package com.google.android.accessibility.talkback.appstore

import org.junit.Assert.*
import org.junit.Test

class LauncherHomeRecoveryPolicyTest {
  @Test fun restoresFallbackOnlyWhileMeridianIsDefault() {
    val policy = LauncherHomeRecoveryPolicy().apply { arm(100, 5000) }
    assertFalse(policy.shouldRestore(200, true, true, true, false))
    assertTrue(policy.shouldRestore(300, true, true, true, true))
    assertFalse(policy.shouldRestore(400, true, true, true, true))
    assertTrue(policy.shouldRestore(2300, true, true, true, true))
    assertFalse(policy.shouldRestore(4400, true, true, true, true))
  }

  @Test fun respectsChangedDefaultAndMissingPlugin() {
    for (available in listOf(true, false)) {
      val policy = LauncherHomeRecoveryPolicy().apply { arm(100, 5000) }
      assertFalse(policy.shouldRestore(200, true, false, available, true))
      assertFalse(policy.shouldRestore(300, true, true, true, true))
    }
    val policy = LauncherHomeRecoveryPolicy().apply { arm(100, 5000) }
    assertFalse(policy.shouldRestore(200, true, true, false, true))
  }

  @Test fun waitsForUnlockAndDoesNotStealOtherApps() {
    val policy = LauncherHomeRecoveryPolicy().apply { arm(100, 5000) }
    assertFalse(policy.shouldRestore(200, false, true, true, true))
    assertFalse(policy.shouldRestore(300, true, true, true, false))
    assertTrue(policy.shouldRestore(400, true, true, true, true))
  }

  @Test fun expiresAndCompletesWithoutRepeating() {
    val expired = LauncherHomeRecoveryPolicy().apply { arm(100, 5000) }
    assertFalse(expired.shouldRestore(5100, true, true, true, true))
    val complete = LauncherHomeRecoveryPolicy().apply { arm(100, 5000); complete() }
    assertFalse(complete.shouldRestore(200, true, true, true, true))
  }

  @Test fun doesNotKickOutOfRecentsOrDuringOverviewGrace() {
    val policy = LauncherHomeRecoveryPolicy().apply { arm(100, 10000) }
    assertFalse(policy.shouldRestore(200, true, true, true, true, recentsVisible = true))
    policy.noteOverviewTriggered(300)
    assertFalse(policy.shouldRestore(500, true, true, true, true, recentsVisible = false))
    assertFalse(policy.shouldRestore(4299, true, true, true, true, recentsVisible = false))
    // Neither recentsVisible nor overview grace should burn the 2 restore attempts
    assertTrue(policy.shouldRestore(4300, true, true, true, true, recentsVisible = false))
    assertTrue(policy.shouldRestore(6400, true, true, true, true, recentsVisible = false))
  }
}
