package com.google.android.accessibility.talkback.appstore;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import androidx.annotation.Nullable;

final class DocBaoServiceRoute {
  static final String ID = "meridian_docbao";
  static final String DELEGATE = "com.audiobook.blind.DocBaoServiceHost";
  private static final String MODULE = "docbao.service";
  private static final String NEWS = "news";
  private static final String FOOTBALL = "football";
  private static final String DAILY = "daily";
  private static final String PLAY = "vn.docbao.PLAY";

  private DocBaoServiceRoute() {}

  static boolean claims(@Nullable Intent source) {
    return source != null && DELEGATE.equals(source.getStringExtra(PluginProxyService.EXTRA_TARGET_CLASS));
  }

  @Nullable
  static Intent copy(Context context, @Nullable Intent source) {
    if (source == null
        || !ID.equals(source.getStringExtra(PluginProxyService.EXTRA_PLUGIN_ID))
        || !DELEGATE.equals(source.getStringExtra(PluginProxyService.EXTRA_TARGET_CLASS))) return null;
    ComponentName component = source.getComponent();
    if (component == null || !context.getPackageName().equals(component.getPackageName())
        || !(PluginProxyService.class.getName().equals(component.getClassName())
            || DocBaoPlaybackService.class.getName().equals(component.getClassName()))) return null;
    String module = source.getStringExtra(MODULE);
    String action = source.getAction();
    if (DAILY.equals(module)) {
      if (action != null) return null;
    } else if (FOOTBALL.equals(module)) {
      if (action != null && !"stop".equals(action)) return null;
    } else if ((module != null && !NEWS.equals(module)) || !newsAction(action)) {
      return null;
    }
    Intent target = new Intent(context, DocBaoPlaybackService.class)
        .setAction(action)
        .putExtra(PluginProxyService.EXTRA_PLUGIN_ID, ID)
        .putExtra(PluginProxyService.EXTRA_TARGET_CLASS, DELEGATE)
        .putExtra(MODULE, module);
    if (DAILY.equals(module)) {
      target.putExtra("vn.docbao.HOT_ONLY", source.getBooleanExtra("vn.docbao.HOT_ONLY", false));
      target.putExtra("vn.docbao.AUDIO_ONLY", source.getBooleanExtra("vn.docbao.AUDIO_ONLY", false));
    } else if (FOOTBALL.equals(module)) {
      for (String key : new String[] {"id", "date", "selection"}) {
        String value = source.getStringExtra(key);
        if (value != null && value.length() <= 512) target.putExtra(key, value);
      }
    }
    return target;
  }

  private static boolean newsAction(@Nullable String action) {
    return PLAY.equals(action) || "vn.docbao.TOGGLE".equals(action)
        || "vn.docbao.BACK".equals(action) || "vn.docbao.FORWARD".equals(action)
        || "vn.docbao.PREV".equals(action) || "vn.docbao.NEXT".equals(action)
        || "vn.docbao.STOP".equals(action) || "vn.docbao.EXIT".equals(action);
  }

  static boolean needsForeground(Intent command) {
    String module = command.getStringExtra(MODULE);
    return DAILY.equals(module) || FOOTBALL.equals(module) && command.getAction() == null
        || PLAY.equals(command.getAction());
  }

  static int foregroundType(Intent command) {
    return DAILY.equals(command.getStringExtra(MODULE))
        ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        : ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
  }

  static int notificationId(Intent command) {
    String module = command.getStringExtra(MODULE);
    return DAILY.equals(module) ? 16102 : FOOTBALL.equals(module) ? 16103 : 16101;
  }

  static void start(Context context, Intent command) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && needsForeground(command)) {
      context.startForegroundService(command);
    } else {
      context.startService(command);
    }
  }
}
