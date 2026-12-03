package com.google.android.accessibility.talkback.appstore;

import android.os.ResultReceiver;
import androidx.annotation.Keep;

@Keep
public interface MeridianLauncherRuntimeHost {
  String NOTIFICATIONS = "notifications";
  String NOTIFICATION_COUNTS = "notification_counts";
  String NOTIFICATIONS_READY = "notifications_ready";
  String RECORDING = "recording";
  String TIMER_STATUS = "timer_status";
  String COMMAND_VALUES = "command_values";
  String COMMAND_LABELS = "command_labels";
  String QR_SUGGESTION = "qr_suggestion";
  String DIRECT_TOUCH_ENABLED = "direct_touch_enabled";
  String DIRECT_TOUCH_MASTER_ENABLED = "direct_touch_master_enabled";
  String SAVED_COMMAND_PREFIX = "LAUNCHER_MACRO:";

  void syncLauncherKeys();

  void getLauncherRuntimeState(ResultReceiver receiver);

  void recordLauncherAction(String packageName, String name, ResultReceiver receiver);

  void playLauncherAction(String packageName, String className, String name, String steps);

  void dismissLauncherNotification(String key);

  void openLauncherSystemPanel(boolean quickSettings);

  default void getLauncherSummary(ResultReceiver receiver) {
    getLauncherRuntimeState(receiver);
  }

  default void runMeridianCommand(String commandValue) {}

  default void searchMeridianCommands(String query, ResultReceiver receiver) {
    if (receiver != null) receiver.send(0, null);
  }

  default boolean openMeridianCommands() {
    return false;
  }

  default void syncLauncherMacros(String macrosJson) {}

  default void toggleAppDirectTouch(String packageName, ResultReceiver receiver) {
    if (receiver != null) receiver.send(0, null);
  }

  default void openAppAccessibilitySettings(String packageName, String target) {}

  default void recognizeQrImage(String imagePath, ResultReceiver receiver) {
    if (receiver != null) receiver.send(0, null);
  }
}
