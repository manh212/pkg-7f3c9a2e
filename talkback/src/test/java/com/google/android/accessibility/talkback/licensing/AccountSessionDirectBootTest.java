package com.google.android.accessibility.talkback.licensing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.content.Context;
import android.os.UserManager;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AccountSessionDirectBootTest {

  @Test
  public void serverReasonsRemainDistinctWhenReopeningSettings() {
    Context context = RuntimeEnvironment.getApplication();
    Shadows.shadowOf(context.getSystemService(UserManager.class)).setUserUnlocked(true);
    android.content.SharedPreferences prefs =
        context.getSharedPreferences("meridian.vps.account", Context.MODE_PRIVATE);
    prefs.edit().putString("last_mode", "none").putString("last_inactive_reason", "revoked").apply();
    assertEquals("Đã thu hồi bản quyền", AccountSession.licenseSummary(context));
    prefs.edit().putString("last_inactive_reason", "locked").apply();
    assertEquals("Tài khoản đang bị khóa", AccountSession.licenseSummary(context));
    prefs.edit().putString("last_inactive_reason", "device_blocked").apply();
    assertEquals("Thiết bị này đã bị chặn truy cập", AccountSession.licenseSummary(context));
    assertFalse(AccountSession.needsSignIn(context));
    prefs.edit().putString("last_inactive_reason", "device_unlinked").apply();
    org.junit.Assert.assertTrue(AccountSession.needsSignIn(context));
    prefs.edit().clear().apply();
  }

  @Test
  public void transportErrorsDoNotReportLicenseExpiry() {
    assertEquals("Mất kết nối với máy chủ. Hãy kiểm tra mạng.",
        AccountSession.connectionFailure(new java.net.UnknownHostException()));
    assertEquals("Máy chủ phản hồi quá chậm. Hãy thử lại.",
        AccountSession.connectionFailure(new java.net.SocketTimeoutException()));
    assertEquals("Không xác minh được kết nối bảo mật.",
        AccountSession.connectionFailure(new javax.net.ssl.SSLException("test")));
  }

  @Test
  public void lockedDirectBootFailsClosedWithoutThrowing() {
    Context context = RuntimeEnvironment.getApplication();
    UserManager um = context.getSystemService(UserManager.class);
    Shadows.shadowOf(um).setUserUnlocked(false);

    assertFalse(AccountSession.hasValidLicense(context));
    assertFalse(AccountSession.allowsFeature(context, "ai"));
    assertFalse(AccountSession.allowsPlugin(context, "ocr", null));
    assertEquals("", AccountSession.device(context));
    assertEquals("", AccountSession.supportDevice(context));
    assertEquals("", AccountSession.username(context));
    assertFalse(DeviceLicenseManager.isLicensed(context));
    assertFalse(ServerAssetVault.isCached(context, "sound_themes", "backtalk.zip"));
  }

  @Test
  public void validCachedLicenseDoesNotRefreshExpiredOnlineCredential() {
    Context context = RuntimeEnvironment.getApplication();
    Shadows.shadowOf(context.getSystemService(UserManager.class)).setUserUnlocked(true);
    android.content.SharedPreferences prefs =
        context.getSharedPreferences("meridian.vps.account", Context.MODE_PRIVATE);
    android.os.SystemClock.setCurrentTimeMillis(1_800_000_000_000L);
    long now = System.currentTimeMillis();
    long day = 24L * 60L * 60L * 1000L;
    prefs.edit().clear().putString("device", "test-device")
        .putBoolean("bound", true).putString("last_mode", "paid")
        .putLong("last_expires_at", (now + 30L * day) / 1000L)
        .putLong("plugin_verified_at", now - 6L * day).commit();
    org.robolectric.util.ReflectionHelpers.setStaticField(AccountSession.class, "bearer", "expired");
    org.robolectric.util.ReflectionHelpers.setStaticField(AccountSession.class, "deadline", 0L);
    org.robolectric.util.ReflectionHelpers.setStaticField(AccountSession.class, "nextCheck", 0L);
    try {
      assertFalse(AccountSession.active());
      org.junit.Assert.assertTrue(AccountSession.hasValidLicense(context));
      for (String legacy : new String[]{"", "ocr", "invalid"}) {
        prefs.edit().putString("plugin_verified_ents", legacy).commit();
        org.junit.Assert.assertTrue(AccountSession.allowsFeature(context, "ai"));
        org.junit.Assert.assertTrue(AccountSession.allowsPlugin(context, "meridian_music", null));
      }
      prefs.edit().remove("plugin_verified_ents").commit();
      AccountSession.refreshIfDue(context);
      AccountSession.onReconnected(context);
      Long nextCheck = org.robolectric.util.ReflectionHelpers.getStaticField(AccountSession.class, "nextCheck");
      assertEquals(0L, nextCheck.longValue());

      org.robolectric.util.ReflectionHelpers.setStaticField(AccountSession.class, "nextCheck", Long.MAX_VALUE);
      prefs.edit().putLong("plugin_verified_at", now - 7L * day - 10000L).commit();
      assertFalse(AccountSession.hasValidLicense(context));
      prefs.edit().putLong("last_expires_at", -1L).commit();
      org.junit.Assert.assertTrue(AccountSession.hasValidLicense(context));
    } finally {
      prefs.edit().clear().commit();
      org.robolectric.util.ReflectionHelpers.setStaticField(AccountSession.class, "bearer", null);
      org.robolectric.util.ReflectionHelpers.setStaticField(AccountSession.class, "deadline", 0L);
      org.robolectric.util.ReflectionHelpers.setStaticField(AccountSession.class, "nextCheck", 0L);
    }
  }
}
