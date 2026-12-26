package com.google.android.accessibility.talkback.licensing;

import android.accessibilityservice.AccessibilityService;
import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import androidx.core.os.UserManagerCompat;
import java.lang.ref.WeakReference;

public final class ActivationReminder {
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private static WeakReference<AccessibilityService> serviceRef = new WeakReference<>(null);
  private static final Runnable TICK = new Runnable() {
    @Override public void run() {
      AccessibilityService service = serviceRef.get();
      if (service == null) return;
      if (UserManagerCompat.isUserUnlocked(service)) {
        AccountSession.refreshIfDue(service);
        LicenseWatchClient.accountStateChanged(service);
        InboxPushClient.accountStateChanged(service);
      }
      MAIN.postDelayed(this, 15L * 60L * 1000L);
    }
  };

  private static android.net.ConnectivityManager networkManager;
  private static final android.net.ConnectivityManager.NetworkCallback NETWORK =
      new android.net.ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(android.net.Network network) {
          MAIN.post(() -> {
            AccessibilityService service = serviceRef.get();
            if (service != null && UserManagerCompat.isUserUnlocked(service)) {
              AccountSession.onReconnected(service);
              LicenseWatchClient.accountStateChanged(service);
            }
          });
        }
      };

  private static void stopWatchingNetwork() {
    if (networkManager == null) return;
    try {
      networkManager.unregisterNetworkCallback(NETWORK);
    } catch (RuntimeException ignored) {
    }
    networkManager = null;
  }

  private ActivationReminder() {}
  public static void startService(AccessibilityService service) {
    MAIN.removeCallbacks(TICK);
    stopWatchingNetwork();
    serviceRef = new WeakReference<>(service);
    try {
      networkManager = service.getSystemService(android.net.ConnectivityManager.class);
      if (networkManager != null) networkManager.registerDefaultNetworkCallback(NETWORK);
    } catch (RuntimeException ignored) {
      networkManager = null;
    }
    TICK.run();
    LicenseWatchClient.start(service);
  }
  public static void stopService(AccessibilityService service) {
    if (serviceRef.get() == service) {
      serviceRef.clear();
      stopWatchingNetwork();
      MAIN.removeCallbacks(TICK);
      LicenseWatchClient.stop();
    }
  }
  public static void resumeSettings(Activity activity) { AccountSession.refreshIfDue(activity); }
  public static void pauseSettings(Activity activity) { }
}
