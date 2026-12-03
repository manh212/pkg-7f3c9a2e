package com.google.android.accessibility.talkback.appstore;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import androidx.annotation.Keep;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

/**
 * Generic BroadcastReceiver that routes intents to a plugin {@link PluginReceiverHost} without
 * declaring per-plugin receivers in AndroidManifest.xml.
 */
@Keep
public final class PluginProxyReceiver extends BroadcastReceiver {
  private static final String TAG = "PluginProxyReceiver";
  public static final String EXTRA_PLUGIN_ID = PluginProxyActivity.EXTRA_PLUGIN_ID;
  public static final String EXTRA_TARGET_CLASS = PluginProxyActivity.EXTRA_TARGET_CLASS;

  @Override
  public void onReceive(Context context, Intent intent) {
    if (context == null || intent == null) return;
    String pluginId = intent.getStringExtra(EXTRA_PLUGIN_ID);
    String targetClass = intent.getStringExtra(EXTRA_TARGET_CLASS);
    if (pluginId == null || pluginId.isEmpty() || targetClass == null || targetClass.isEmpty()) {
      return;
    }
    Class<?> loaded = PluginManager.loadClassOrNull(context, pluginId, targetClass);
    if (loaded == null) return;
    try {
      Object instance = loaded.getDeclaredConstructor().newInstance();
      if (instance instanceof PluginReceiverHost) {
        ((PluginReceiverHost) instance).onReceive(context, intent);
      }
    } catch (Throwable t) {
      LogUtils.e(TAG, t, "Failed to dispatch plugin receiver %s/%s", pluginId, targetClass);
    }
  }
}
