package com.google.android.accessibility.talkback.monitor;

import static android.media.AudioManager.STREAM_ACCESSIBILITY;
import static android.media.AudioManager.STREAM_MUSIC;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MediaVolumeEventsTest {
  private final MediaVolumeEvents changes = new MediaVolumeEvents();

  @Test
  public void matchesOnlyExpectedStreamDirectionAndLevelOnce() {
    changes.record(10, 3, 0);
    assertFalse(changes.consumeVolume(STREAM_ACCESSIBILITY, 10, 3, 10));
    assertTrue(changes.consumeVolume(STREAM_MUSIC, 10, 3, 11));
    assertFalse(changes.consumeVolume(STREAM_MUSIC, 10, 3, 12));
    changes.record(10, 3, 20);
    assertFalse(changes.consumeVolume(STREAM_MUSIC, 3, 10, 21));
    assertFalse(changes.consumeVolume(STREAM_MUSIC, 10, 3, 22));
  }

  @Test
  public void realMuteAndUnmuteStillReachTheUserDuringDucking() {
    changes.record(10, 3, 0);
    assertFalse(changes.consumeMute(STREAM_MUSIC, true, 1));
    changes.record(3, 10, 2);
    assertFalse(changes.consumeMute(STREAM_MUSIC, false, 3));
    changes.record(3, 10, 4);
    assertFalse(changes.consumeVolume(STREAM_MUSIC, 3, 4, 5));
  }

  @Test
  public void matchesBothBroadcastsAcrossRestoreInEitherOrder() {
    changes.record(4, 0, 0);
    changes.record(0, 4, 350);
    assertFalse(changes.consumeMute(STREAM_ACCESSIBILITY, true, 351));
    assertTrue(changes.consumeMute(STREAM_MUSIC, true, 352));
    assertTrue(changes.consumeVolume(STREAM_MUSIC, 4, 0, 353));
    assertTrue(changes.consumeVolume(STREAM_MUSIC, 0, 4, 354));
    assertTrue(changes.consumeMute(STREAM_MUSIC, false, 355));
    assertFalse(changes.consumeMute(STREAM_MUSIC, true, 356));
    assertFalse(changes.consumeMute(STREAM_MUSIC, false, 357));
  }

  @Test
  public void doesNotSuppressWrongMuteDirectionOrStaleWrites() {
    changes.record(0, 4, 0);
    assertFalse(changes.consumeMute(STREAM_MUSIC, true, 1));
    changes.record(5, 2, 2);
    assertFalse(changes.consumeVolume(STREAM_MUSIC, 5, 2, 1002));
    changes.record(0, 4, 1003);
    assertFalse(changes.consumeMute(STREAM_MUSIC, false, 2003));
  }
}
