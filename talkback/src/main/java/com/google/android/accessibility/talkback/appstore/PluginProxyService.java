package com.google.android.accessibility.talkback.appstore;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

/**
 * Generic host Service that delegates lifecycle calls to a plugin {@link PluginServiceHost}
 * without declaring per-plugin services in AndroidManifest.xml.
 */
@Keep
public final class PluginProxyService extends Service {
  private static final String TAG = "PluginProxyService";
  public static final String EXTRA_PLUGIN_ID = PluginProxyActivity.EXTRA_PLUGIN_ID;
  public static final String EXTRA_TARGET_CLASS = PluginProxyActivity.EXTRA_TARGET_CLASS;

  @Nullable private PluginServiceHost delegate;
  @Nullable private String activeClass;

  @Override
  public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
    if (intent != null) {
      String pluginId = intent.getStringExtra(EXTRA_PLUGIN_ID);
      String targetClass = intent.getStringExtra(EXTRA_TARGET_CLASS);
      if (pluginId != null && targetClass != null && !targetClass.equals(activeClass)) {
        ensureDelegate(pluginId, targetClass);
      }
    }
    if (delegate == null) {
      stopSelf(startId);
      return START_NOT_STICKY;
    }
    return delegate.onStartCommand(intent, flags, startId);
  }

  private void ensureDelegate(String pluginId, String targetClass) {
    if (delegate != null) {
      try {
        delegate.onDestroy();
      } catch (Throwable ignored) {
      }
      delegate = null;
    }
    Class<?> loaded = PluginManager.loadClassOrNull(this, pluginId, targetClass);
    if (loaded == null) return;
    try {
      Object instance = loaded.getDeclaredConstructor().newInstance();
      if (instance instanceof PluginServiceHost) {
        delegate = (PluginServiceHost) instance;
        activeClass = targetClass;
        delegate.onCreate(this);
      }
    } catch (Throwable t) {
      LogUtils.e(TAG, t, "Failed to start plugin service %s/%s", pluginId, targetClass);
    }
  }

  @Override
  public void onTimeout(int startId, int fgsType) {
    if (delegate != null) {
      try {
        delegate.onTimeout(startId, fgsType);
      } catch (Throwable ignored) {
      }
    }
    stopSelf(startId);
  }

  @Override
  public void onDestroy() {
    if (delegate != null) {
      try {
        delegate.onDestroy();
      } catch (Throwable ignored) {
      }
      delegate = null;
    }
    super.onDestroy();
  }

  @Nullable
  @Override
  public IBinder onBind(@Nullable Intent intent) {
    if (intent != null && delegate == null) {
      String pluginId = intent.getStringExtra(EXTRA_PLUGIN_ID);
      String targetClass = intent.getStringExtra(EXTRA_TARGET_CLASS);
      if (pluginId != null && targetClass != null) {
        ensureDelegate(pluginId, targetClass);
      }
    }
    return delegate != null ? delegate.onBind(intent) : null;
  }
}
