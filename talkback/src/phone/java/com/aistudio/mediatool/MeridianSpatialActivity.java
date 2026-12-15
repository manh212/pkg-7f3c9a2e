package com.aistudio.mediatool;

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate;

/** Internal phone destination, opened explicitly by the paired Music package. */
public final class MeridianSpatialActivity extends MainActivity {
  @Override
  protected boolean canOpenMusic() {
    return MeridianReaderGate.check(this);
  }

  @Override
  protected Runnable watchMusic(Runnable onDisabled) {
    return MeridianReaderGate.watch(this, onDisabled);
  }
}
