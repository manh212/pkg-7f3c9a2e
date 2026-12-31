package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class CloneProcessingDialogTest {
  @Test fun progressRemainsUntilTheWorkerFinishes() {
    val controller = Robolectric.buildActivity(Activity::class.java).setup()
    val activity = controller.get()
    var stopping = false
    val progress = CloneProcessingDialog(activity) { stopping = true }
    progress.show()
    try {
      progress.bar.progress = 62
      assertEquals(62, progress.bar.progress)
      assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, progress.bar.accessibilityLiveRegion)
      progress.dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
      assertTrue(stopping)
      assertTrue(progress.dialog.isShowing)
    } finally {
      progress.finish()
      controller.pause().stop().destroy()
    }
    assertFalse(progress.dialog.isShowing)
  }

  @Test fun selectedAudioPlaysWithoutReadingOutsideTheChosenRegions() {
    ChosenSample(floatArrayOf(0f, 1f, -1f)).use { clip ->
      val bytes = ByteArray(64)
      assertEquals(50L, clip.size)
      assertEquals(50, clip.readAt(0L, bytes, 0, bytes.size))
      assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
      assertEquals(-1, clip.readAt(50L, bytes, 0, 2))
      assertEquals(2, clip.readAt(48L, bytes, 0, 4))
    }
  }
}
