package com.google.android.accessibility.talkback.appstore;

public final class PluginTaskActivities {
  private PluginTaskActivities() {}

  public static final class Music extends PluginProxyActivity {
    @Override String taskPluginId() { return "meridian_music"; }
  }

  public static final class News extends PluginProxyActivity {
    @Override String taskPluginId() { return "meridian_docbao"; }
  }

  public static final class Radio extends PluginProxyActivity {
    @Override String taskPluginId() { return "meridian_radio"; }
  }

  public static final class Lyrics extends PluginProxyActivity {
    @Override String taskPluginId() { return "meridian_lyrics"; }
  }
}
