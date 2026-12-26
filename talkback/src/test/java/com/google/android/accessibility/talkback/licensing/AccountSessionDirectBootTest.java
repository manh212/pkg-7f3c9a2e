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
}
