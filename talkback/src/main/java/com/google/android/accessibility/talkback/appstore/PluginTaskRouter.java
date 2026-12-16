package com.google.android.accessibility.talkback.appstore;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import androidx.annotation.Nullable;

final class PluginTaskRouter {
  private enum Entry {
    MUSIC("meridian_music", "com.ngocnhi.meridianmusic.MusicActivity", PluginTaskActivities.Music.class),
    NEWS("meridian_docbao", "com.audiobook.blind.DocBaoRouterActivity", PluginTaskActivities.News.class),
    RADIO("meridian_radio", "com.apk.radio.RadioActivityDelegate", PluginTaskActivities.Radio.class),
    LYRICS("meridian_lyrics", "com.loibaihat.LyricsPlugin$Screen", PluginTaskActivities.Lyrics.class);

    final String pluginId;
    final String delegateClass;
    final Class<? extends PluginProxyActivity> activityClass;

    Entry(String pluginId, String delegateClass, Class<? extends PluginProxyActivity> activityClass) {
      this.pluginId = pluginId;
      this.delegateClass = delegateClass;
      this.activityClass = activityClass;
    }
  }

  private PluginTaskRouter() {}

  @Nullable
  private static Entry entry(@Nullable String pluginId) {
    for (Entry entry : Entry.values()) {
      if (entry.pluginId.equals(pluginId)) return entry;
    }
    return null;
  }

  static boolean owns(@Nullable String pluginId, @Nullable Intent intent) {
    Entry entry = entry(pluginId);
    return entry != null && intent != null
        && entry.pluginId.equals(intent.getStringExtra(PluginProxyActivity.EXTRA_PLUGIN_ID))
        && entry.delegateClass.equals(intent.getStringExtra(PluginProxyActivity.EXTRA_TARGET_CLASS));
  }

  @Nullable
  static Intent appIntent(Context context, @Nullable String pluginId, @Nullable Intent legacyShell) {
    Entry entry = entry(pluginId);
    if (entry == null) return null;
    Intent open = legacyShell == null ? new Intent() : new Intent(legacyShell);
    if ("meridian-plugin".equals(open.getScheme())) open.setData(null);
    open.removeExtra(PluginAppActivity.EXTRA_PLUGIN_ID);
    if (open.getData() == null && (open.getExtras() == null || open.getExtras().isEmpty())) {
      open.setAction(Intent.ACTION_MAIN);
    }
    open.putExtra(PluginProxyActivity.EXTRA_PLUGIN_ID, entry.pluginId);
    open.putExtra(PluginProxyActivity.EXTRA_TARGET_CLASS, entry.delegateClass);
    return separateTask(context, open, entry);
  }

  @Nullable
  static Intent routeProxy(Context context, @Nullable Intent source) {
    if (source == null) return null;
    ComponentName component = source.getComponent();
    if (component == null || !context.getPackageName().equals(component.getPackageName())
        || !PluginProxyActivity.class.getName().equals(component.getClassName())) return null;
    String pluginId = source.getStringExtra(PluginProxyActivity.EXTRA_PLUGIN_ID);
    if (!owns(pluginId, source)) return null;
    return separateTask(context, new Intent(source), entry(pluginId));
  }

  static boolean isPlainReopen(Intent intent) {
    return Intent.ACTION_MAIN.equals(intent.getAction()) && intent.getData() == null
        && intent.getClipData() == null && intent.getExtras() != null && intent.getExtras().size() == 2;
  }

  private static Intent separateTask(Context context, Intent intent, Entry entry) {
    int taskFlags = Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
        | Intent.FLAG_ACTIVITY_TASK_ON_HOME | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS;
    return intent.setClass(context, entry.activityClass)
        .setFlags((intent.getFlags() & ~taskFlags)
            | Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
  }
}
