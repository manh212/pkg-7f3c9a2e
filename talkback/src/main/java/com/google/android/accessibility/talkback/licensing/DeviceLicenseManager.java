package com.google.android.accessibility.talkback.licensing;
import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import com.google.android.accessibility.luamemory.LuaMemory;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import io.meridian.licensing.RecoveryProtocol;

public final class DeviceLicenseManager {
  private static final long NONCE_LICENSE = 0x3A7F19C4E8205B6DL;
  private static final long EXPECTED_LICENSE_MASK = 0xDE6483D944D4D69FL;
  private static final long NONCE_FEATURE = 0x71E204B9C658AD3FL;
  private static final long EXPECTED_FEATURE_MASK = 0x37EFA912E7A34D71L;
  private static final long NONCE_PLUGIN = 0x6C4A2F81D90E3B57L;
  private static final long EXPECTED_PLUGIN_MASK = -1842663603505852435L;

  private static final long INTEGRITY_REFRESH_MS = 45_000L;
  private static final ExecutorService INTEGRITY_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
    Thread t = new Thread(r, "m-pool");
    t.setDaemon(true);
    t.setPriority(Thread.MIN_PRIORITY);
    return t;
  });
  private static final AtomicBoolean integrityInFlight = new AtomicBoolean(false);
  private static volatile int cachedIntegrityState;
  private static volatile long lastIntegrityElapsed = -INTEGRITY_REFRESH_MS;

  private DeviceLicenseManager() {}
  public static boolean configured() { return true; }

  private static boolean evaluateRuntimeIntegritySync(Context context) {
    if (!configured()) return false;
    if (ApkSignatureVerifier.runtimeSeal(context) != ApkSignatureVerifier.SEAL_OK) return false;
    if (!LuaMemory.INSTANCE.isAvailable()) return false;
    return LuaMemory.runtimeEnvStatus() == 0x3E7B1D49;
  }

  private static void scheduleIntegrityRefresh(Context context) {
    if (!integrityInFlight.compareAndSet(false, true)) return;
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    INTEGRITY_EXECUTOR.execute(() -> {
      try {
        boolean ok = evaluateRuntimeIntegritySync(target);
        cachedIntegrityState = ok ? 1 : -1;
        lastIntegrityElapsed = SystemClock.elapsedRealtime();
      } catch (Throwable ignored) {
        cachedIntegrityState = -1;
      } finally {
        integrityInFlight.set(false);
      }
    });
  }

  public static boolean verifyRuntimeIntegrity(Context context) {
    if (!configured()) return false;
    int state = cachedIntegrityState;
    long now = SystemClock.elapsedRealtime();
    if (state == 0) {
      Context app = context.getApplicationContext();
      boolean ok = evaluateRuntimeIntegritySync(app != null ? app : context);
      cachedIntegrityState = ok ? 1 : -1;
      lastIntegrityElapsed = now;
      return ok;
    }
    if (state < 0 || now < lastIntegrityElapsed || now - lastIntegrityElapsed >= INTEGRITY_REFRESH_MS) {
      scheduleIntegrityRefresh(context);
    }
    return state == 1;
  }

  public static long integrityGateToken(Context context, long nonce) {
    long mask = LuaMemory.deriveRuntimeMask(nonce);
    if (!verifyRuntimeIntegrity(context)) {
      return mask ^ 0x55AA55AA55AA55AAL;
    }
    return mask;
  }

  public static long runtimeGateToken(Context context, long nonce) {
    long mask = LuaMemory.deriveRuntimeMask(nonce);
    if (!verifyRuntimeIntegrity(context)) {
      return mask ^ 0x55AA55AA55AA55AAL;
    }
    return mask;
  }

  public static String recoveryRequest(Context context) throws Exception {
    return RecoveryProtocol.request(context.getPackageName(),
        Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID));
  }
  public static void prepareDirectBoot(Context context) {
    scheduleIntegrityRefresh(context);
    PluginLicenseVault.ensureAllSealedAsync(context);
  }

  public static boolean verifyPluginRuntime(Context context) {
    return verifyRuntimeIntegrity(context)
        && ApkSignatureVerifier.isOfficial(context)
        && LuaMemory.deriveRuntimeMask(NONCE_PLUGIN) == EXPECTED_PLUGIN_MASK;
  }

  public static boolean offlineLocked(Context context) { return false; }
  public static boolean restricted(Context context) { return !isLicensed(context); }
  public static boolean isLicensed(Context context) {
    return AccountSession.hasValidLicense(context) && verifyRuntimeIntegrity(context)
        && ApkSignatureVerifier.isOfficial(context)
        && LuaMemory.deriveRuntimeMask(NONCE_LICENSE) == EXPECTED_LICENSE_MASK;
  }

  public static boolean allows(Context context, String feature) {
    return isLicensed(context)
        && AccountSession.allowsFeature(context, feature)
        && LuaMemory.deriveRuntimeMask(NONCE_FEATURE) == EXPECTED_FEATURE_MASK;
  }

  public static boolean allowsPlugin(Context context, String pluginId, String feature) {
    if (!PluginLicenseVault.isProtectedPlugin(pluginId)) return true;
    return verifyPluginRuntime(context)
        && AccountSession.allowsPlugin(context, pluginId, feature);
  }

  public static String status(Context context) { return AccountSession.status(); }
}
