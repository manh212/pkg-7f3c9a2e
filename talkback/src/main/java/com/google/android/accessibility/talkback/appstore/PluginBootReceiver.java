package com.google.android.accessibility.talkback.appstore;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.core.os.UserManagerCompat;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.Map;

/**
 * Host receiver that forwards system lifecycle broadcasts (boot, package update, time/timezone
 * changes) to installed plugins that opted in via {@link PluginHostBridge#registerBootReceiver}.
 */
@Keep
public final class PluginBootReceiver extends BroadcastReceiver {
  private static final String TAG = "PluginBootReceiver";
  private static final String PREFS = "meridian_plugin_boot_receivers";

  static boolean register(
      @NonNull Context context, @NonNull String pluginId, @NonNull String targetClass) {
    if (pluginId.isEmpty() || targetClass.isEmpty()) return false;
    Context app = context.getApplicationContext();
    if (!UserManagerCompat.isUserUnlocked(app)) return false;
    try {
      SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
      prefs.edit().putString(pluginId, targetClass).apply();
      return true;
    } catch (IllegalStateException ignored) {
      return false;
    }
  }

  static void unregister(@NonNull Context context, @NonNull String pluginId) {
    if (pluginId.isEmpty()) return;
    Context app = context.getApplicationContext();
    if (!UserManagerCompat.isUserUnlocked(app)) return;
    try {
      SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
      prefs.edit().remove(pluginId).apply();
    } catch (IllegalStateException ignored) {
      // Credential-encrypted storage unavailable during Direct Boot.
    }
  }

  private static boolean isAllowedAction(String action) {
    return Intent.ACTION_BOOT_COMPLETED.equals(action)
        || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
        || "android.intent.action.QUICKBOOT_POWERON".equals(action)
        || Intent.ACTION_TIME_CHANGED.equals(action)
        || Intent.ACTION_TIMEZONE_CHANGED.equals(action);
  }

  @Override
  public void onReceive(Context context, Intent intent) {
    if (context == null || intent == null || !isAllowedAction(intent.getAction())) return;
    Context app = context.getApplicationContext();
    if (!UserManagerCompat.isUserUnlocked(app)) return;
    SharedPreferences prefs;
    try {
      prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    } catch (IllegalStateException ignored) {
      return;
    }
    Map<String, ?> entries = prefs.getAll();
    if (entries == null || entries.isEmpty()) return;
    for (Map.Entry<String, ?> entry : entries.entrySet()) {
      String pluginId = entry.getKey();
      Object value = entry.getValue();
      if (pluginId == null || !(value instanceof String)) continue;
      String targetClass = (String) value;
      if (targetClass.isEmpty()) continue;
      if (!MeridianReaderGate.canStart(app, pluginId)) continue;
      Class<?> loaded = PluginManager.loadClassOrNull(app, pluginId, targetClass);
      if (loaded == null) continue;
      try {
        Object instance = loaded.getDeclaredConstructor().newInstance();
        if (instance instanceof PluginReceiverHost) {
          ((PluginReceiverHost) instance).onReceive(app, intent);
        }
      } catch (Throwable t) {
        LogUtils.e(TAG, t, "Failed to dispatch boot broadcast to %s/%s", pluginId, targetClass);
      }
    }
  }
}
