package com.google.android.accessibility.talkback.licensing;

import static org.junit.Assert.*;
import android.content.Context;
import android.os.UserManager;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class LicenseWatchClientTest {
  @Test
  public void acceptsOnlyVersionedLicenseSignalsAndLegacyUnsupported() {
    assertEquals("license_ready", LicenseWatchClient.signal("{\"t\":\"license_ready\",\"v\":1}"));
    assertEquals("license_changed", LicenseWatchClient.signal("{\"t\":\"license_changed\",\"v\":1}"));
    assertEquals("recheck", LicenseWatchClient.signal("{\"t\":\"err\",\"c\":\"license_recheck\",\"v\":1}"));
    assertEquals("unsupported", LicenseWatchClient.signal("{\"t\":\"err\",\"c\":\"invalid_code\"}"));
    assertEquals("", LicenseWatchClient.signal("{\"t\":\"license_changed\",\"v\":2}"));
    assertEquals("", LicenseWatchClient.signal("{\"t\":\"account_updated\",\"v\":1}"));
    assertEquals("", LicenseWatchClient.signal("{\"t\":\"err\",\"c\":\"busy\",\"v\":1}"));
    assertEquals("", LicenseWatchClient.signal("malformed"));
    assertEquals(15_000L, LicenseWatchClient.retryDelay(0));
    assertEquals(900_000L, LicenseWatchClient.retryDelay(50));
  }

  @Test
  public void knownAccountDenialsAndMarkerTriggerButRoleDenialDoesNot() {
    assertTrue(AccountSession.requiresRecheck(401, null, true));
    assertTrue(AccountSession.requiresRecheck(401, "1", false));
    assertTrue(AccountSession.requiresRecheck(403, "1", false));
    assertFalse(AccountSession.requiresRecheck(403, null, true));
    assertFalse(AccountSession.requiresRecheck(401, null, false));
    assertFalse(AccountSession.requiresRecheck(429, "1", true));
  }

  @Test
  public void forcesOnePendingRecheckForCurrentIdentityWithoutClearingCachedRights() {
    Context context = RuntimeEnvironment.getApplication();
    Shadows.shadowOf(context.getSystemService(UserManager.class)).setUserUnlocked(true);
    android.content.SharedPreferences prefs =
        context.getSharedPreferences("meridian.vps.account", Context.MODE_PRIVATE);
    prefs.edit().clear().putString("device", "device-a").putBoolean("bound", true)
        .putString("last_mode", "paid").putLong("plugin_verified_at", 42L).commit();
    ReflectionHelpers.setStaticField(AccountSession.class, "inactiveReason", "");
    ReflectionHelpers.setStaticField(AccountSession.class, "sessionRequests", 1);
    ReflectionHelpers.setStaticField(AccountSession.class, "pendingRecheck", null);
    ReflectionHelpers.setStaticField(AccountSession.class, "bearer", "token-a");
    try {
      AccountSession.SessionIdentity identity = AccountSession.identity(context);
      assertFalse(AccountSession.protectedResponse(context, "old-token", 401, "1", true));
      assertFalse(AccountSession.protectedResponse(context, "token-a", 403, null, true));
      assertNull(ReflectionHelpers.getStaticField(AccountSession.class, "pendingRecheck"));
      assertTrue(AccountSession.protectedResponse(context, "token-a", 401, "1", true));
      AccountSession.forceRecheck(context, identity);
      AccountSession.SessionIdentity pending = ReflectionHelpers.getStaticField(AccountSession.class, "pendingRecheck");
      assertTrue(identity.same(pending));
      assertTrue(prefs.getBoolean("bound", false));
      assertEquals(42L, prefs.getLong("plugin_verified_at", 0L));

      ReflectionHelpers.setStaticField(AccountSession.class, "pendingRecheck", null);
      prefs.edit().putString("device", "device-b").commit();
      AccountSession.forceRecheck(context, identity);
      assertNull(ReflectionHelpers.getStaticField(AccountSession.class, "pendingRecheck"));

      prefs.edit().putString("last_inactive_reason", "locked").commit();
      assertTrue(AccountSession.backgroundSuppressed(context));
      AccountSession.forceRecheck(context, AccountSession.identity(context));
      assertNull(ReflectionHelpers.getStaticField(AccountSession.class, "pendingRecheck"));
    } finally {
      prefs.edit().clear().commit();
      ReflectionHelpers.setStaticField(AccountSession.class, "sessionRequests", 0);
      ReflectionHelpers.setStaticField(AccountSession.class, "pendingRecheck", null);
      ReflectionHelpers.setStaticField(AccountSession.class, "bearer", null);
    }
  }
}
