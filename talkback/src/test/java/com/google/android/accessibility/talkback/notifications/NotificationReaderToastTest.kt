package com.google.android.accessibility.talkback.notifications

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationReaderToastTest {
  @Before
  fun setUp() {
    NotificationReader.clearRecentToasts()
  }

  @After
  fun tearDown() {
    NotificationReader.clearRecentToasts()
  }

  @Test
  fun duplicateWithinWindowIsDetected() {
    NotificationReader.recordRecentToast("com.example.app", "Saved", 1_000L)
    assertTrue(NotificationReader.isDuplicateToast("com.example.app", "Saved", 1_000L))
    assertTrue(NotificationReader.isDuplicateToast("com.example.app", "Saved", 4_499L))
  }

  @Test
  fun duplicateExpiresAfterWindow() {
    NotificationReader.recordRecentToast("com.example.app", "Saved", 1_000L)
    assertFalse(NotificationReader.isDuplicateToast("com.example.app", "Saved", 4_500L))
  }

  @Test
  fun differentPackageOrTextIsNotDuplicate() {
    NotificationReader.recordRecentToast("com.example.app", "Saved", 1_000L)
    assertFalse(NotificationReader.isDuplicateToast("com.example.other", "Saved", 1_500L))
    assertFalse(NotificationReader.isDuplicateToast("com.example.app", "Deleted", 1_500L))
  }

  @Test
  fun clearRemovesRecordedToasts() {
    NotificationReader.recordRecentToast("com.example.app", "Saved", 1_000L)
    NotificationReader.clearRecentToasts()
    assertFalse(NotificationReader.isDuplicateToast("com.example.app", "Saved", 1_100L))
  }
}
