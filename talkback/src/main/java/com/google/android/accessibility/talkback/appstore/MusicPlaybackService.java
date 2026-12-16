package com.google.android.accessibility.talkback.appstore;

import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

@Keep
public class MusicPlaybackService extends Service {
  private static final String TAG = "MusicPlaybackService";
  @Nullable private PluginServiceHost delegate;
  @Nullable private Runnable releaseReaderWatch;
  private boolean releaseFailed;

  @Keep
  public static boolean supportsNotificationEpoch() {
    return true;
  }

  @Override
  public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
    boolean accepted = MeridianReaderGate.canStart(this, MusicServiceRoute.PLUGIN_ID);
    Intent command = MusicServiceRoute.copyToMusic(this, intent);
    boolean fromForeground = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        && MusicServiceRoute.fromForeground(this, intent);
    boolean promoted = fromForeground
        && MusicForegroundStart.promoteIfIdle(this, MusicForegroundStart.MUSIC_NOTIFICATION_ID);
    if (command == null || !accepted || releaseFailed) {
      if (promoted) removeForegroundNotification();
      if (!accepted || delegate == null || releaseFailed) stopSelf(startId);
      return START_NOT_STICKY;
    }
    try {
      Class<?> type = loadDelegateClass();
      if (type == null || !PluginServiceHost.class.isAssignableFrom(type)) {
        releaseDelegate();
        if (promoted) removeForegroundNotification();
        stopSelf(startId);
        return START_NOT_STICKY;
      }
      if (delegate == null || delegate.getClass() != type) {
        releaseDelegate();
        if (releaseFailed) {
          removeForegroundNotification();
          stopSelf(startId);
          return START_NOT_STICKY;
        }
        delegate = (PluginServiceHost) type.getDeclaredConstructor().newInstance();
        delegate.onCreate(this);
        releaseReaderWatch = MeridianReaderGate.watch(this, this::stopSelf);
      }
      delegate.onStartCommand(command, flags, startId);
    } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
      LogUtils.e(TAG, failure, "Unable to start the installed Meridian Music service");
      releaseDelegate();
      removeForegroundNotification();
      stopSelf(startId);
    }
    return START_NOT_STICKY;
  }

  @Nullable
  Class<?> loadDelegateClass() {
    return PluginManager.loadClassOrNull(this, MusicServiceRoute.PLUGIN_ID, MusicServiceRoute.TARGET_CLASS);
  }

  static boolean isMusicTask(Context context, @Nullable Intent root) {
    return root != null && new ComponentName(context, PluginTaskActivities.Music.class)
        .equals(root.getComponent());
  }

  @Override
  public void onTaskRemoved(@Nullable Intent rootIntent) {
    if (delegate == null || !isMusicTask(this, rootIntent)) return;
    try {
      delegate.getClass().getMethod("onMusicTaskRemoved").invoke(delegate);
    } catch (NoSuchMethodException olderPackage) {
    } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
      LogUtils.w(TAG, "Unable to close idle Music task: %s", failure.getClass().getSimpleName());
    }
  }

  @Override
  public void onTimeout(int startId, int fgsType) {
    try {
      if (delegate != null) delegate.onTimeout(startId, fgsType);
    } catch (RuntimeException | LinkageError failure) {
      LogUtils.w(TAG, "Unable to finish the music service: %s", failure.getClass().getSimpleName());
    } finally {
      stopSelf(startId);
    }
  }

  @Override
  public void onDestroy() {
    releaseDelegate();
    super.onDestroy();
  }

  @SuppressWarnings("deprecation")
  private void removeForegroundNotification() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      stopForeground(STOP_FOREGROUND_REMOVE);
    } else {
      stopForeground(true);
    }
  }

  private void releaseDelegate() {
    if (releaseReaderWatch != null) releaseReaderWatch.run();
    releaseReaderWatch = null;
    PluginServiceHost ending = delegate;
    delegate = null;
    if (ending != null) {
      try {
        ending.onDestroy();
      } catch (RuntimeException | LinkageError failure) {
        releaseFailed = true;
        LogUtils.w(TAG, "Unable to release the music delegate: %s",
            failure.getClass().getSimpleName());
      }
    }
  }

  @Nullable
  @Override
  public IBinder onBind(@Nullable Intent intent) {
    return null;
  }
}
