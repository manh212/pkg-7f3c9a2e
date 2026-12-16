package com.google.android.accessibility.talkback.appstore;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import androidx.annotation.Nullable;
import java.util.Objects;

final class MusicServiceRoute {
  static final String PLUGIN_ID = "meridian_music";
  static final String TARGET_CLASS = "com.ngocnhi.meridianmusic.MusicService";
  static final String SERVICE_CLASS =
      "com.google.android.accessibility.talkback.appstore.MusicPlaybackService";
  static final String EXTRA_FOREGROUND = "meridian.music.foreground";
  static final String EXTRA_SEEK_MS = "seek_ms";
  static final String EXTRA_EXPLICIT = "meridian.music.explicit_command";
  static final String EXTRA_NOTIFICATION_EPOCH = "meridian.music.notification_epoch";
  private static final String PREFIX = "com.ngocnhi.meridianmusic.";
  static final String SEEK = PREFIX + "SEEK";

  private MusicServiceRoute() {}

  static boolean claimsMusic(@Nullable Intent intent) {
    if (intent == null) return false;
    return PLUGIN_ID.equals(intent.getStringExtra(PluginProxyService.EXTRA_PLUGIN_ID))
        || TARGET_CLASS.equals(intent.getStringExtra(PluginProxyService.EXTRA_TARGET_CLASS))
        || isCommand(intent.getAction());
  }

  static boolean exact(@Nullable String id, @Nullable String className) {
    return PLUGIN_ID.equals(id) && TARGET_CLASS.equals(className);
  }

  private static boolean isCommand(@Nullable String action) {
    return (PREFIX + "TOGGLE").equals(action)
        || (PREFIX + "NEXT").equals(action)
        || (PREFIX + "PREV").equals(action)
        || (PREFIX + "STOP").equals(action)
        || SEEK.equals(action);
  }

  static Intent serviceIntent(Context context, @Nullable String action) {
    return new Intent(context, MusicPlaybackService.class)
        .setAction(action)
        .putExtra(PluginProxyService.EXTRA_PLUGIN_ID, PLUGIN_ID)
        .putExtra(PluginProxyService.EXTRA_TARGET_CLASS, TARGET_CLASS);
  }

  static boolean fromForeground(Context context, @Nullable Intent source) {
    return validEnvelope(context, source)
        && source.getBooleanExtra(EXTRA_FOREGROUND, false);
  }

  private static boolean validEnvelope(Context context, @Nullable Intent source) {
    if (source == null || !exact(
        source.getStringExtra(PluginProxyService.EXTRA_PLUGIN_ID),
        source.getStringExtra(PluginProxyService.EXTRA_TARGET_CLASS))) return false;
    ComponentName component = source.getComponent();
    return component != null
        && Objects.equals(context.getPackageName(), component.getPackageName())
        && (SERVICE_CLASS.equals(component.getClassName())
            || PluginProxyService.class.getName().equals(component.getClassName()));
  }

  @Nullable
  static Intent copyToMusic(Context context, @Nullable Intent source) {
    if (!validEnvelope(context, source)) return null;
    String action = source.getAction();
    if (action != null && !isCommand(action)) return null;
    long seek = SEEK.equals(action) ? source.getLongExtra(EXTRA_SEEK_MS, -1L) : -1L;
    if (SEEK.equals(action) && seek < 0L) return null;
    Intent target = serviceIntent(context, action);
    if (seek >= 0L) target.putExtra(EXTRA_SEEK_MS, seek);
    if (action != null && seek < 0L) {
      long epoch = source.getLongExtra(EXTRA_NOTIFICATION_EPOCH, 0L);
      if (epoch > 0L) target.putExtra(EXTRA_NOTIFICATION_EPOCH, epoch);
      else if (source.getBooleanExtra(EXTRA_EXPLICIT, false)) target.putExtra(EXTRA_EXPLICIT, true);
    }
    if (source.getBooleanExtra(EXTRA_FOREGROUND, false)) target.putExtra(EXTRA_FOREGROUND, true);
    return target;
  }

  static void start(Context context, Intent target, boolean foreground) {
    if (foreground && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
      target.putExtra(EXTRA_FOREGROUND, true);
      context.startForegroundService(target);
    } else {
      context.startService(target);
    }
  }
}
