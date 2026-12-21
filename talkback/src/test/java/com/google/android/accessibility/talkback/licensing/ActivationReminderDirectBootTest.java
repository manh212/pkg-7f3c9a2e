package com.google.android.accessibility.talkback.licensing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.accessibilityservice.AccessibilityService;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.accessibility.AccessibilityEvent;
import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class ActivationReminderDirectBootTest {
  public static final class ReminderService extends AccessibilityService {
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}
  }

  private ReminderService service;
  private UserManager users;

  @Before
  public void setUp() {
    service = Robolectric.buildService(ReminderService.class).create().get();
    users = service.getSystemService(UserManager.class);
    ActivationReminder.stopService(service);
  }

  @After
  public void tearDown() {
    ActivationReminder.stopService(service);
    shadowOf(users).setUserUnlocked(true);
  }

  @Test
  public void lockedBootDoesNotStartTrialOrExpireBeforeTheUserCanUnlock() throws Exception {
    shadowOf(users).setUserUnlocked(false);

    ActivationReminder.startService(service);
    shadowOf(Looper.getMainLooper()).idleFor(65, TimeUnit.SECONDS);
    assertFalse(DeviceLicenseManager.offlineLocked(service));
    shadowOf(users).setUserUnlocked(true);
    ActivationReminder.startService(service);
    shadowOf(Looper.getMainLooper()).idleFor(130, TimeUnit.SECONDS);
    assertFalse(DeviceLicenseManager.isLicensed(service));
    assertFalse(DeviceLicenseManager.offlineLocked(service));
    assertTrue(AccountSession.device(service).isEmpty());
  }
}
