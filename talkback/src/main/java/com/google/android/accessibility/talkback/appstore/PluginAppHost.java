package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;

@Keep
public interface PluginAppHost {
  View onCreateView(Activity host, @Nullable Bundle savedInstanceState);

  default void onResume() {}

  default void onPause() {}

  default void onDestroy() {}

  default boolean onBackPressed() {
    return false;
  }

  default void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {}

  default void onNewIntent(@Nullable Intent intent) {}

  default boolean onKeyDown(int keyCode, KeyEvent event) {
    return false;
  }

  default void onRequestPermissionsResult(
      int requestCode, String[] permissions, int[] grantResults) {}
}
