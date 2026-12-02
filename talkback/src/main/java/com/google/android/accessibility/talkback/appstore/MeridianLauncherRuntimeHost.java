package com.google.android.accessibility.talkback.appstore;

import android.os.ResultReceiver;
import androidx.annotation.Keep;

@Keep
public interface MeridianLauncherRuntimeHost {
  String NOTIFICATIONS = "notifications";
  String NOTIFICATIONS_READY = "notifications_ready";
  String RECORDING = "recording";

  void syncLauncherKeys();

  void getLauncherRuntimeState(ResultReceiver receiver);

  void recordLauncherAction(String packageName, String name, ResultReceiver receiver);

  void playLauncherAction(String packageName, String className, String name, String steps);

  void dismissLauncherNotification(String key);

  void openLauncherSystemPanel(boolean quickSettings);
}
