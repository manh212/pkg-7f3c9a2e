package com.google.android.accessibility.talkback.appstore;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.SharedPreferences;
import android.service.notification.StatusBarNotification;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.annotation.Keep;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

@Keep
public interface MeridianLauncherRuntime {
  void connect(
      AccessibilityService service,
      ComponentName launcher,
      SharedPreferences preferences,
      Supplier<List<StatusBarNotification>> notifications);

  void disconnect();

  void onAccessibilityEvent(AccessibilityEvent event);

  void startRecording(String packageName, String name);

  default boolean isRecording() {
    return false;
  }

  default void onUserClick(AccessibilityNodeInfo node) {}

  default void setMacroFeedbackListener(Consumer<Boolean> listener) {}

  void playMacro(String packageName, String className, String name, String steps);
}
