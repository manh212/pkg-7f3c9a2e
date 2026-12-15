package com.google.android.accessibility.talkback.appstore;

import android.app.Activity;
import android.os.Build;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

final class PluginActivityBack {
  private PluginActivityBack() {}

  @Nullable
  static Runnable register(Activity activity, Runnable handleBack) {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ? Api33.register(activity, handleBack)
        : null;
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  private static final class Api33 {
    static Runnable register(Activity activity, Runnable handleBack) {
      OnBackInvokedDispatcher dispatcher = activity.getOnBackInvokedDispatcher();
      OnBackInvokedCallback callback = handleBack::run;
      dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
      return () -> dispatcher.unregisterOnBackInvokedCallback(callback);
    }
  }
}
