package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;
import androidx.annotation.Keep;
import java.util.concurrent.atomic.AtomicBoolean;

@Keep
public final class MeridianReaderGate {
  private static final String READER = "com.google.android.marvin.talkback.TalkBackService";
  private static final String SERVICES = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES;
  private static final String DOC_BAO = "meridian_docbao";
  private static final String CASIO = "casio_calculator";
  private static final String RADIO = "meridian_radio";
  private static final String LYRICS = "meridian_lyrics";
  private static final String STUDIO = "meridian_instrumental";
  private static final String MUSIC = "meridian_music";
  private static final String VNSPEAK = "vnspeak_tts";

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
      if (app != null) {
        new Handler(Looper.getMainLooper()).post(() ->
            Toast.makeText(app, "Tính năng này không khả dụng khi trình đọc màn hình Meridian đang tắt.",
                Toast.LENGTH_SHORT).show());
      }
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

  static boolean restricted(String id) {
    return DOC_BAO.equals(id) || CASIO.equals(id) || RADIO.equals(id) || LYRICS.equals(id) || MUSIC.equals(id) || STUDIO.equals(id) || VNSPEAK.equals(id);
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
    return DOC_BAO.equals(id) || CASIO.equals(id) || MUSIC.equals(id) || STUDIO.equals(id) || VNSPEAK.equals(id);
  }

  static boolean canResume(Activity activity, String id) {
    if (!closeOnDisable(id)) return true;
    if (activity.isFinishing()) return false;
    if (isEnabled(activity)) return true;
    activity.finish();
    return false;
  }

  static Runnable watchScreen(Activity activity, String id) {
    if (!closeOnDisable(id)) return () -> {};
    return watch(activity, () -> {
      if (!activity.isFinishing() && !activity.isDestroyed()) activity.finish();
    });
  }
}
