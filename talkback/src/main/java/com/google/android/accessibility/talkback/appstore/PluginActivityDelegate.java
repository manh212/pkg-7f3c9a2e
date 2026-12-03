package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Lifecycle delegate implemented by plugin UI screens hosted inside {@link PluginProxyActivity} or
 * {@link PluginProxyTranslucentActivity} without declaring new activities in the host manifest.
 */
@Keep
public interface PluginActivityDelegate {
  void onCreate(@NonNull Activity host, @Nullable Bundle savedInstanceState);

  default void onStart() {}

  default void onResume() {}

  default void onPause() {}

  default void onStop() {}

  default void onDestroy() {}

  default void onNewIntent(@NonNull Intent intent) {}

  default void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {}

  default void onRequestPermissionsResult(
      int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {}

  default void onSaveInstanceState(@NonNull Bundle outState) {}

  default boolean onBackPressed() {
    return false;
  }
}
