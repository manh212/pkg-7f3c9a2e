package com.google.android.accessibility.talkback.appstore;

import android.content.ComponentName;
import android.os.ResultReceiver;
import androidx.annotation.Keep;

@Keep
public interface MeridianLauncherImportHost {
  int RESULT_OK = 1;
  int RESULT_SERVICE_OFF = 2;
  int RESULT_NO_APPS = 3;
  int RESULT_UNAVAILABLE = 4;
  int RESULT_READY = 5;
  String KEY_SCREEN = "screens";
  String KEY_DOCK = "dock";

  void importLayout(ComponentName previousLauncher, ResultReceiver receiver);

  boolean openMeridianNotifications();
}
