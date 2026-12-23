package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

@Keep
public final class MeridianReaderGate {
  public static final String DISABLED_MESSAGE =
      "Vui lòng bật trình đọc màn hình để sử dụng ứng dụng này.";
  private static final String READER = "com.google.android.marvin.talkback.TalkBackService";
  private static final String SERVICES = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES;
  private static final String RADIO = "meridian_radio";
  private static final Set<String> SYSTEM_APPS =
      Set.of("meridian_phone", "meridian_sms", "meridian_launcher", "meridian_file_manager",
          "meridian_recorder", "vietnamese_keyboard", "braille_keyboard");
  private static final AtomicBoolean guardInstalled = new AtomicBoolean();
  private static final WeakHashMap<Activity, Runnable> activityWatches = new WeakHashMap<>();

  private MeridianReaderGate() {}

  public static boolean isEnabled(Context context) {
    if (context == null) return false;
    try {
      String enabled = Settings.Secure.getString(context.getContentResolver(), SERVICES);
      if (enabled == null || enabled.isEmpty()) return false;
      ComponentName own = new ComponentName(context.getPackageName(), READER);
      for (String value : enabled.split(":")) {
        if (own.equals(ComponentName.unflattenFromString(value))) return true;
      }
    } catch (RuntimeException unavailable) {
      return false;
    }
    return false;
  }

  public static boolean check(Context context) {
    if (isEnabled(context)) return true;
    if (context != null) {
      Context app = context.getApplicationContext();
      Context target = app != null ? app : context;
      new Handler(Looper.getMainLooper()).post(() ->
          Toast.makeText(target, DISABLED_MESSAGE, Toast.LENGTH_SHORT).show());
    }
    return false;
  }

  public static Runnable watch(Context context, Runnable onDisabled) {
    Handler main = new Handler(Looper.getMainLooper());
    Context app = context.getApplicationContext();
    Context source = app != null ? app : context;
    ContentResolver resolver = source.getContentResolver();
    AtomicBoolean closed = new AtomicBoolean();
    class Watch extends ContentObserver implements Runnable {
      Watch() {
        super(main);
      }

      @Override
      public void run() {
        close(false);
      }

      void close(boolean notify) {
        if (!closed.compareAndSet(false, true)) return;
        try {
          resolver.unregisterContentObserver(this);
        } catch (RuntimeException unavailable) {
        }
        if (notify) onDisabled.run();
      }

      @Override
      public void onChange(boolean selfChange) {
        if (!closed.get() && !isEnabled(source)) close(true);
      }
    }
    Watch watch = new Watch();
    try {
      resolver.registerContentObserver(Settings.Secure.getUriFor(SERVICES), false, watch);
    } catch (RuntimeException unavailable) {
      main.post(() -> watch.close(true));
      return watch;
    }
    main.post(() -> watch.onChange(false));
    return watch;
  }

  public static void installPluginActivityGuard(@Nullable Application application) {
    if (application == null || !guardInstalled.compareAndSet(false, true)) return;
    application.registerActivityLifecycleCallbacks(
        new Application.ActivityLifecycleCallbacks() {
          @Override
          public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) {
            String pluginId = PluginManager.pluginIdForClass(activity.getClass().getName());
            if (pluginId == null) return;
            if (!checkStart(activity, pluginId)) {
              activity.finish();
              return;
            }
            Runnable watch = watchScreen(activity, pluginId);
            synchronized (activityWatches) {
              activityWatches.put(activity, watch);
            }
          }

          @Override
          public void onActivityStarted(@NonNull Activity activity) {
            String pluginId = PluginManager.pluginIdForClass(activity.getClass().getName());
            if (pluginId != null) canResume(activity, pluginId);
          }

          @Override
          public void onActivityResumed(@NonNull Activity activity) {
            String pluginId = PluginManager.pluginIdForClass(activity.getClass().getName());
            if (pluginId != null) canResume(activity, pluginId);
          }

          @Override
          public void onActivityPaused(@NonNull Activity activity) {}

          @Override
          public void onActivityStopped(@NonNull Activity activity) {}

          @Override
          public void onActivitySaveInstanceState(
              @NonNull Activity activity, @NonNull Bundle outState) {}

          @Override
          public void onActivityDestroyed(@NonNull Activity activity) {
            Runnable watch;
            synchronized (activityWatches) {
              watch = activityWatches.remove(activity);
            }
            if (watch != null) watch.run();
          }
        });
  }

  static boolean restricted(String id) {
    return id != null && !id.isEmpty() && !SYSTEM_APPS.contains(id);
  }

  static boolean canStart(Context context, String id) {
    return !restricted(id) || isEnabled(context);
  }

  static boolean checkStart(Context context, String id) {
    return !restricted(id) || check(context);
  }

  static boolean allowService(Context context, String id, String action) {
    if (RADIO.equals(id)
        && ("com.apk.radio.STOP_ALL".equals(action)
            || "com.apk.radio.STOP_BG_REC".equals(action)
            || "com.apk.radio.CLEANUP".equals(action))) return true;
    return canStart(context, id);
  }

  static boolean closeOnDisable(String id) {
    return restricted(id);
  }

  static boolean canResume(Activity activity, String id) {
    if (!closeOnDisable(id)) return true;
    if (activity.isFinishing()) return false;
    if (isEnabled(activity)) return true;
    check(activity);
    activity.finish();
    return false;
  }

  static Runnable watchScreen(Activity activity, String id) {
    if (!closeOnDisable(id)) return () -> {};
    return watch(activity, () -> {
      if (!activity.isFinishing() && !activity.isDestroyed()) {
        check(activity);
        activity.finish();
      }
    });
  }
}
