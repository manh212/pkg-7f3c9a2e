package com.google.android.accessibility.talkback.recognition

import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.soundthemes.OriginalFeatureSounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidedPhotoOriginalSoundsTest {
  @Test fun cameraUsesItsBeforeDecemberSevenSoundsAndCountdownPitches() {
    val cues = OriginalFeatureSounds.PhotoCue.entries
    assertEquals(13, cues.size)
    assertEquals(R.raw.lib_new_camera_click, OriginalFeatureSounds.PhotoCue.SHUTTER.originalResId)
    assertEquals(R.raw.lib_new_window_state, OriginalFeatureSounds.PhotoCue.READY.originalResId)
    assertEquals(R.raw.complete, OriginalFeatureSounds.PhotoCue.SAVED.originalResId)
    assertEquals(R.raw.lib_new_cancel, OriginalFeatureSounds.PhotoCue.ERROR.originalResId)
    assertEquals(R.raw.chime_up, OriginalFeatureSounds.PhotoCue.FOUND.originalResId)
    assertEquals(R.raw.chime_down, OriginalFeatureSounds.PhotoCue.CANCELLED.originalResId)
    for (cue in cues.filter { it.key.startsWith("photo_alignment_") || it.key == "photo_countdown" }) {
      assertTrue(cue.key, cue.eventResId != 0 && cue.originalResId != 0)
    }
    assertEquals(R.raw.lib_new_tick, OriginalFeatureSounds.PhotoCue.COUNT_ONE.originalResId)
    assertEquals(0.95f, OriginalFeatureSounds.PhotoCue.COUNT_THREE.rate)
    assertEquals(1.08f, OriginalFeatureSounds.PhotoCue.COUNT_TWO.rate)
    assertEquals(1.22f, OriginalFeatureSounds.PhotoCue.COUNT_ONE.rate)
    assertEquals(0.85f, OriginalFeatureSounds.PhotoCue.OUTER.rate)
    assertEquals(1.12f, OriginalFeatureSounds.PhotoCue.NEAR.rate)
    assertEquals(1.18f, OriginalFeatureSounds.PhotoCue.LOCKED.rate)
    assertEquals(R.raw.lib_new_camera_click, OriginalFeatureSounds.originalResource("photo_shutter"))
    assertTrue(OriginalFeatureSounds.preserveDefault("asst_success"))
    assertFalse(OriginalFeatureSounds.preserveDefault("notification_before"))
  }
}
