package com.google.android.accessibility.talkback.appstore;

import android.content.Context;
import android.content.Intent;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;

/**
 * Host contract implemented by the optional {@code meridian_sms} plugin package (`.mpk`).
 *
 * <p>Mirrors {@link MeridianLauncherHost} so Tin nhắn Meridian can act as Android's default SMS
 * app while keeping all messaging code inside the optional `.mpk` plugin.
 */
@Keep
public interface MeridianSmsHost {
  @Keep
  interface Delegate extends PluginActivityDelegate {
    default void onWindowFocusChanged(boolean hasFocus) {}
  }

  @NonNull
  PluginActivityDelegate createConversationsDelegate();

  @NonNull
  PluginActivityDelegate createThreadDelegate();

  default void onSmsDeliver(@NonNull Context context, @NonNull Intent intent) {}

  default void onMmsDeliver(@NonNull Context context, @NonNull Intent intent) {}

  default void onActionBroadcast(
      @NonNull Context context, @NonNull Intent intent, int resultCode) {}

  default void onRespondViaMessage(@NonNull Context context, @NonNull Intent intent) {}
}
