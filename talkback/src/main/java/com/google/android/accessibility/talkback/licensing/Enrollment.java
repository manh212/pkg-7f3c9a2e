package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import io.meridian.licensing.VpsStore;

final class Enrollment {
  private Enrollment() {}

  static VpsStore service(Context context) throws Exception {
    return new VpsStore(context, AccountSession.device(context));
  }

  static VpsStore support(Context context) throws Exception {
    return new VpsStore(context, AccountSession.supportDevice(context));
  }
}
