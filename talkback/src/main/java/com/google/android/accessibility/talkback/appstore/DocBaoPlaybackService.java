package com.google.android.accessibility.talkback.appstore;

import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import androidx.annotation.Nullable;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

public class DocBaoPlaybackService extends Service {
  @Nullable private PluginServiceHost delegate;
  @Nullable private Runnable releaseReaderWatch;

  @Override
  public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
    Intent command = DocBaoServiceRoute.copy(this, intent);
    boolean starting = command != null && DocBaoServiceRoute.needsForeground(command);
    boolean temporary = starting && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        && DocBaoForegroundStart.promoteIfIdle(this, DocBaoServiceRoute.notificationId(command),
            DocBaoServiceRoute.foregroundType(command));
    if (!MeridianReaderGate.canStart(this, DocBaoServiceRoute.ID)) {
      if (temporary) removeForeground();
      stopSelf(startId);
      return START_NOT_STICKY;
    }
    if (command == null || delegate == null && !starting) {
      if (delegate == null) stopSelf(startId);
      return START_NOT_STICKY;
    }
    try {
      Class<?> type = loadDelegate();
      if (type == null || !PluginServiceHost.class.isAssignableFrom(type)) {
        release();
        removeForeground();
        stopSelf(startId);
        return START_NOT_STICKY;
      }
      if (delegate != null && delegate.getClass() != type) {
        release();
        if (!starting) {
          removeForeground();
          stopSelf(startId);
          return START_NOT_STICKY;
        }
      }
      if (delegate == null) {
        delegate = (PluginServiceHost) type.getDeclaredConstructor().newInstance();
        delegate.onCreate(this);
        releaseReaderWatch = MeridianReaderGate.watch(this, this::stopSelf);
      }
      return delegate.onStartCommand(command, flags, startId);
    } catch (ReflectiveOperationException | RuntimeException | LinkageError failed) {
      LogUtils.e("DocBaoPlaybackService", failed, "Unable to start the installed DocBao service");
      release();
      removeForeground();
      stopSelf(startId);
      return START_NOT_STICKY;
    }
  }

  @Nullable
  Class<?> loadDelegate() {
    return PluginManager.loadClassOrNull(this, DocBaoServiceRoute.ID, DocBaoServiceRoute.DELEGATE);
  }

  @Override
  public void onTimeout(int startId, int fgsType) {
    try {
      if (delegate != null) {
        delegate.onTimeout(startId, fgsType);
        return;
      }
    } catch (RuntimeException | LinkageError failed) {
      LogUtils.w("DocBaoPlaybackService", "Unable to finish DocBao work");
    }
    stopSelf(startId);
  }

  @Override
  public void onDestroy() {
    release();
    super.onDestroy();
  }

  private void release() {
    if (releaseReaderWatch != null) releaseReaderWatch.run();
    releaseReaderWatch = null;
    PluginServiceHost ending = delegate;
    delegate = null;
    if (ending != null) {
      try {
        ending.onDestroy();
      } catch (RuntimeException | LinkageError failed) {
        LogUtils.w("DocBaoPlaybackService", "Unable to release DocBao");
      }
    }
  }

  @SuppressWarnings("deprecation")
  private void removeForeground() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      stopForeground(STOP_FOREGROUND_REMOVE);
    } else {
      stopForeground(true);
    }
  }

  @Nullable
  @Override
  public IBinder onBind(@Nullable Intent unused) {
    return null;
  }
}
