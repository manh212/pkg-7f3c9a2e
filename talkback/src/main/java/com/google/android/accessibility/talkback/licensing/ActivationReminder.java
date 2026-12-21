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
      if (service == null || !UserManagerCompat.isUserUnlocked(service)) return;
      AccountSession.refresh(service);
      MAIN.postDelayed(this, 45000L);
    }
  };

  private ActivationReminder() {}
  public static void startService(AccessibilityService service) {
    MAIN.removeCallbacks(TICK);
    serviceRef = new WeakReference<>(service);
    TICK.run();
  }
  public static void stopService(AccessibilityService service) {
    if (serviceRef.get() == service) {
      serviceRef.clear();
      MAIN.removeCallbacks(TICK);
    }
  }
  public static void resumeSettings(Activity activity) { AccountSession.refresh(activity); }
  public static void pauseSettings(Activity activity) { }
}
