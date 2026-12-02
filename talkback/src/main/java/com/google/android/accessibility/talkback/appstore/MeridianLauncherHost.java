package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.content.Intent;
import android.view.KeyEvent;
import androidx.annotation.Keep;

/**
 * Host contract implemented by the optional {@code meridian_launcher} plugin package (`.mpk`).
 *
 * <p>Extends {@link PluginAppHost} with Home launcher lifecycle callbacks and shortcut pinning so
 * the launcher runs inside Meridian's isolated {@code :meridian_launcher} process without requiring
 * a separate AccessibilityService or NotificationListenerService.
 */
@Keep
public interface MeridianLauncherHost extends PluginAppHost {
  default void onNewIntent(Intent intent) {}

  default void onWindowFocusChanged(boolean hasFocus) {}

  default boolean onKeyDown(int keyCode, KeyEvent event) {
    return false;
  }

  default void onPinShortcutIntent(Activity host, Intent intent) {}
}
