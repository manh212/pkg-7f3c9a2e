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
