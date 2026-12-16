package com.google.android.accessibility.talkback.appstore;

import android.app.Service;
import android.content.Intent;
import android.os.Build;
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
  @Nullable private String activeId;
  @Nullable private Runnable releaseReaderWatch;

  @Override
  public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
    if (MusicServiceRoute.claimsMusic(intent)) {
      forwardLegacyMusic(intent, startId);
      return START_NOT_STICKY;
    }
    if (DocBaoServiceRoute.claims(intent)) {
      forwardLegacyDocBao(intent, startId);
      return START_NOT_STICKY;
    }
    boolean newDelegate = false;
    if (intent != null) {
      String pluginId = intent.getStringExtra(EXTRA_PLUGIN_ID);
      String targetClass = intent.getStringExtra(EXTRA_TARGET_CLASS);
      if (!MeridianReaderGate.allowService(this, pluginId, intent.getAction())) {
        if (delegate == null || MeridianReaderGate.closeOnDisable(pluginId) && pluginId.equals(activeId)) {
          stopSelf(startId);
        }
        return START_NOT_STICKY;
      }
      if (pluginId != null && targetClass != null && !targetClass.equals(activeClass)) {
        ensureDelegate(pluginId, targetClass);
        newDelegate = true;
      }
    }
    if (delegate == null) {
      stopSelf(startId);
      return START_NOT_STICKY;
    }
    if (!MeridianReaderGate.allowService(this, activeId, intent == null ? null : intent.getAction())) {
      if (newDelegate || MeridianReaderGate.closeOnDisable(activeId)) stopSelf(startId);
      return START_NOT_STICKY;
    }
    return delegate.onStartCommand(intent, flags, startId);
  }

  private void forwardLegacyMusic(@Nullable Intent intent, int startId) {
    boolean fromForeground = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        && MusicServiceRoute.fromForeground(this, intent);
    boolean temporaryForeground = fromForeground
        && MusicForegroundStart.promoteIfIdle(this, MusicForegroundStart.LEGACY_RELAY_ID);
    try {
      Intent target = MusicServiceRoute.copyToMusic(this, intent);
      if (target != null && MeridianReaderGate.canStart(this, MusicServiceRoute.PLUGIN_ID)) {
        MusicServiceRoute.start(this, target, fromForeground);
      }
    } catch (RuntimeException denied) {
      LogUtils.w(TAG, "Unable to forward a legacy Music command: %s", denied.getClass().getSimpleName());
    } finally {
      if (temporaryForeground) stopForeground(STOP_FOREGROUND_REMOVE);
      if (delegate == null) stopSelf(startId);
    }
  }

  private void forwardLegacyDocBao(@Nullable Intent intent, int startId) {
    Intent target = DocBaoServiceRoute.copy(this, intent);
    boolean temporary = target != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        && DocBaoServiceRoute.needsForeground(target)
        && DocBaoForegroundStart.promoteIfIdle(this, DocBaoForegroundStart.LEGACY_RELAY_ID,
            DocBaoServiceRoute.foregroundType(target));
    try {
      if (target != null && MeridianReaderGate.canStart(this, DocBaoServiceRoute.ID)) {
        DocBaoServiceRoute.start(this, target);
      }
    } catch (RuntimeException denied) {
      LogUtils.w(TAG, "Unable to forward a legacy DocBao command: %s", denied.getClass().getSimpleName());
    } finally {
      if (temporary) stopForeground(STOP_FOREGROUND_REMOVE);
      if (delegate == null) stopSelf(startId);
    }
  }

  private void ensureDelegate(String pluginId, String targetClass) {
    if (releaseReaderWatch != null) releaseReaderWatch.run();
    releaseReaderWatch = null;
    activeId = null;
    activeClass = null;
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
        activeId = pluginId;
        if (MeridianReaderGate.closeOnDisable(pluginId)) {
          releaseReaderWatch = MeridianReaderGate.watch(this, this::stopSelf);
        }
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
    if (releaseReaderWatch != null) releaseReaderWatch.run();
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
    if (MusicServiceRoute.claimsMusic(intent) || DocBaoServiceRoute.claims(intent)) return null;
    if (intent != null && delegate == null) {
      String pluginId = intent.getStringExtra(EXTRA_PLUGIN_ID);
      String targetClass = intent.getStringExtra(EXTRA_TARGET_CLASS);
      if (!MeridianReaderGate.canStart(this, pluginId)) return null;
      if (pluginId != null && targetClass != null) {
        ensureDelegate(pluginId, targetClass);
      }
    }
    return delegate != null && MeridianReaderGate.canStart(this, activeId)
        ? delegate.onBind(intent) : null;
  }
}
