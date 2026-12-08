package com.google.android.accessibility.talkback.appstore;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Service delegate hosted inside {@link PluginProxyService} so plugins can run foreground or
 * background services without declaring new services in the host manifest.
 */
@Keep
public interface PluginServiceHost {
  void onCreate(@NonNull Service host);

  int onStartCommand(@Nullable Intent intent, int flags, int startId);

  default void onDestroy() {}

  default void onTimeout(int startId, int fgsType) {}

  @Nullable
  default IBinder onBind(@Nullable Intent intent) {
    return null;
  }
}
