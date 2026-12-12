package com.google.android.accessibility.talkback.selector;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.WeakHashMap;

final class ReadingControlWindows implements Application.ActivityLifecycleCallbacks {
  private final WeakHashMap<Activity, String> resumed = new WeakHashMap<>();

  void register(Context context) {
    if (context.getApplicationContext() instanceof Application) {
      ((Application) context.getApplicationContext()).registerActivityLifecycleCallbacks(this);
    }
  }

  void unregister(Context context) {
    if (context.getApplicationContext() instanceof Application) {
      ((Application) context.getApplicationContext()).unregisterActivityLifecycleCallbacks(this);
    }
    resumed.clear();
  }

  String appForWindow(int id) {
    for (Activity activity : resumed.keySet()) {
      if (activity.getWindow() == null || activity.getWindow().peekDecorView() == null) {
        continue;
      }
      AccessibilityNodeInfo root = activity.getWindow().peekDecorView().createAccessibilityNodeInfo();
      if (root != null && root.getWindowId() == id) {
        return resumed.get(activity);
      }
    }
    return "";
  }

  static String appId(String name, String plugin) {
    if (name.startsWith("com.khiemthi.dienthoai.")) return "meridian_phone";
    if (name.startsWith("vn.ghiam.cuocgoi.")) return "meridian_recorder";
    if (name.startsWith("com.ngocnhi.tinnhan.") || name.endsWith(".MeridianSmsActivity")) {
      return "meridian_sms";
    }
    if (name.startsWith("com.ngocnhi.meridian.") || name.endsWith(".MeridianLauncherActivity")) {
      return "meridian_launcher";
    }
    return plugin == null ? "" : plugin;
  }

  @Override
  public void onActivityResumed(Activity activity) {
    String plugin = null;
    String name = activity.getComponentName().getClassName();
    if (activity.getIntent() != null
        && (name.endsWith(".PluginAppActivity") || name.contains(".PluginProxy"))) {
      plugin = activity.getIntent().getStringExtra("meridian_plugin_id");
      if (plugin == null) plugin = activity.getIntent().getStringExtra("meridian.plugin.id");
    }
    String id = appId(name, plugin);
    if (!id.isEmpty()) resumed.put(activity, id);
  }

  @Override public void onActivityPaused(Activity activity) { resumed.remove(activity); }
  @Override public void onActivityCreated(Activity activity, Bundle state) {}
  @Override public void onActivityStarted(Activity activity) {}
  @Override public void onActivityStopped(Activity activity) {}
  @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
  @Override public void onActivityDestroyed(Activity activity) { resumed.remove(activity); }
}
