package com.google.android.accessibility.talkback.appstore;

import android.content.Context;
import android.content.Intent;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Broadcast/alarm delegate hosted by {@link PluginProxyReceiver} so plugins do not need new
 * receiver entries in the host manifest.
 */
@Keep
public interface PluginReceiverHost {
  void onReceive(@NonNull Context context, @Nullable Intent intent);
}
