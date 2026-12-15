package com.google.android.accessibility.talkback.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RingerModeAndScreenMonitorPolicyTest {

  @Test
  public void blocksTimeAnnouncementWhenDisplayWakesInNonInteractiveAod() {
    assertFalse(
        RingerModeAndScreenMonitor.shouldAnnounceForDisplayOn(
            /* displayOn= */ true,
            /* preDisplayOn= */ false,
            /* interactive= */ false,
            /* alreadyAnnounced= */ false));
  }

  @Test
  public void announcesWhenDisplayTurnsOnWhileInteractive() {
    assertTrue(
        RingerModeAndScreenMonitor.shouldAnnounceForDisplayOn(
            /* displayOn= */ true,
            /* preDisplayOn= */ false,
            /* interactive= */ true,
            /* alreadyAnnounced= */ false));
  }

  @Test
  public void announcesOnScreenInteractiveAfterAodDisplayWasAlreadyOn() {
    assertTrue(
        RingerModeAndScreenMonitor.shouldAnnounceForScreenOn(
            /* displayOn= */ true, /* alreadyAnnounced= */ false));
    assertFalse(
        RingerModeAndScreenMonitor.shouldAnnounceForScreenOn(
            /* displayOn= */ true, /* alreadyAnnounced= */ true));
    assertFalse(
        RingerModeAndScreenMonitor.shouldAnnounceForScreenOn(
            /* displayOn= */ false, /* alreadyAnnounced= */ false));
  }

  @Test
  public void doesNotDoubleAnnounceOnceAlreadySpoken() {
    assertFalse(
        RingerModeAndScreenMonitor.shouldAnnounceForDisplayOn(
            /* displayOn= */ true,
            /* preDisplayOn= */ false,
            /* interactive= */ true,
            /* alreadyAnnounced= */ true));
  }

  @Test
  public void lockscreenClockRepeat_exactTimeWithinWindow() {
    assertTrue(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "14:07", /* announcementUptimeMs= */ 1000L, /* nowUptimeMs= */ 3999L, 14, 7));
  }

  @Test
  public void lockscreenClockRepeat_outsideWindow() {
    assertFalse(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "14:07", /* announcementUptimeMs= */ 1000L, /* nowUptimeMs= */ 4001L, 14, 7));
  }

  @Test
  public void lockscreenClockRepeat_noAnnouncement() {
    assertFalse(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "14:07", /* announcementUptimeMs= */ -1L, /* nowUptimeMs= */ 1000L, 14, 7));
  }

  @Test
  public void lockscreenClockRepeat_twelveHourForms() {
    assertTrue(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "7:07", /* announcementUptimeMs= */ 1000L, /* nowUptimeMs= */ 2000L, 19, 7));
    assertTrue(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "7:07 PM", /* announcementUptimeMs= */ 1000L, /* nowUptimeMs= */ 2000L, 19, 7));
    assertFalse(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "7:07 AM", /* announcementUptimeMs= */ 1000L, /* nowUptimeMs= */ 2000L, 19, 7));
  }

  @Test
  public void lockscreenClockRepeat_minuteBoundaryOnly() {
    assertTrue(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "14:06", /* announcementUptimeMs= */ 1000L, /* nowUptimeMs= */ 2000L, 14, 7));
    assertFalse(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "14:08", /* announcementUptimeMs= */ 1000L, /* nowUptimeMs= */ 2000L, 14, 7));
  }

  @Test
  public void lockscreenClockRepeat_nonClockText() {
    assertFalse(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "Màn hình khoá", /* announcementUptimeMs= */ 1000L, /* nowUptimeMs= */ 2000L, 14, 7));
    assertFalse(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            "14:07, Tháng 11 27",
            /* announcementUptimeMs= */ 1000L,
            /* nowUptimeMs= */ 2000L,
            14,
            7));
    assertFalse(
        RingerModeAndScreenMonitor.isLockscreenClockRepeat(
            null, /* announcementUptimeMs= */ 1000L, /* nowUptimeMs= */ 2000L, 14, 7));
  }

  @Test
  public void lockReadingAndAnnouncementAreIndependent() {
    for (boolean speaking : new boolean[] {false, true}) {
      for (boolean announce : new boolean[] {false, true}) {
        assertEquals(
            speaking ? RingerModeAndScreenMonitor.LockPolicy.CONTINUE
                : RingerModeAndScreenMonitor.LockPolicy.STOP,
            RingerModeAndScreenMonitor.lockPolicy(true, speaking, announce));
        assertEquals(
            speaking && announce
                ? RingerModeAndScreenMonitor.LockPolicy.FINISH_CURRENT
                : RingerModeAndScreenMonitor.LockPolicy.STOP,
            RingerModeAndScreenMonitor.lockPolicy(false, speaking, announce));
      }
    }
  }

  @Test
  public void clockFocusRemainsEligibleUntilSpeechActuallyStarts() {
    var wake = new RingerModeAndScreenMonitor.WakeSpeech();
    int ticket = wake.request();
    assertTrue(wake.reserved());
    assertFalse(RingerModeAndScreenMonitor.isLockscreenClockRepeat(
        "14:07", wake.clockStartedAt(), 1000L, 14, 7));
    assertTrue(wake.start(ticket, true, 1010L));
    assertTrue(RingerModeAndScreenMonitor.isLockscreenClockRepeat(
        "14:07", wake.clockStartedAt(), 1020L, 14, 7));
    assertFalse(wake.start(ticket, true, 1020L));
    assertFalse(wake.fail(ticket, true));
    assertEquals(1010L, wake.clockStartedAt());
  }

  @Test
  public void statusWithoutTimeNeverSuppressesClockFocus() {
    var wake = new RingerModeAndScreenMonitor.WakeSpeech();
    assertTrue(wake.start(wake.request(), false, 1200L));
    assertEquals(-1L, wake.clockStartedAt());
    assertTrue(wake.reserved());
  }

  @Test
  public void failedStartAllowsOneRetryButNotAfterInterruptionOrUnlock() {
    var wake = new RingerModeAndScreenMonitor.WakeSpeech();
    int first = wake.request();
    assertTrue(wake.fail(first, true));
    assertFalse(wake.reserved());
    int second = wake.request();
    assertFalse(wake.start(first, true, 1000L));
    assertFalse(wake.fail(second, true));
    assertTrue(wake.reserved());
    assertEquals(-1L, wake.clockStartedAt());
    wake.reset(false);
    int cancelled = wake.request();
    assertFalse(wake.fail(cancelled, false));
    assertTrue(wake.reserved());
    wake.reset(false);
    int previous = wake.request();
    wake.reset(true);
    assertTrue(wake.reserved());
    assertFalse(wake.start(previous, true, 1200L));
    assertEquals(-1L, wake.clockStartedAt());
    wake.reset(false);
    assertFalse(wake.reserved());
    assertTrue(wake.start(wake.request(), true, 1250L));
  }

  @Test
  public void oneRequestPerWakeInEitherOrderAndAfterAod() {
    for (boolean displayFirst : new boolean[] {false, true}) {
      var wake = new RingerModeAndScreenMonitor.WakeSpeech();
      assertFalse(RingerModeAndScreenMonitor.shouldAnnounceForDisplayOn(
          true, false, false, wake.reserved()));
      if (displayFirst) {
        assertTrue(RingerModeAndScreenMonitor.shouldAnnounceForScreenOn(true, wake.reserved()));
      } else {
        assertFalse(RingerModeAndScreenMonitor.shouldAnnounceForScreenOn(false, wake.reserved()));
        assertTrue(RingerModeAndScreenMonitor.shouldAnnounceForDisplayOn(
            true, false, true, wake.reserved()));
      }
      int first = wake.request();
      assertFalse(RingerModeAndScreenMonitor.shouldAnnounceForScreenOn(true, wake.reserved()));
      assertFalse(RingerModeAndScreenMonitor.shouldAnnounceForDisplayOn(
          true, false, true, wake.reserved()));
      wake.reset(false);
      int next = wake.request();
      assertFalse(wake.start(first, true, 1000L));
      assertTrue(wake.start(next, true, 1001L));
    }
  }
}
