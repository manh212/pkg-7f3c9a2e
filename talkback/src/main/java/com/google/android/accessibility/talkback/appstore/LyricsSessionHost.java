package com.google.android.accessibility.talkback.appstore;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.utils.monitor.AudioPlaybackMonitor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public final class LyricsSessionHost extends BroadcastReceiver {
  @Nullable private static LyricsSessionHost current;
  private final TalkBackService service;
  private final Object owner;
  private final BooleanSupplier volumeEnabled;
  private final IntConsumer step;
  private final Consumer<Intent> event;
  private final Runnable stopped;
  private final AudioPlaybackMonitor playbackMonitor;

  private LyricsSessionHost(TalkBackService service, Object owner, BooleanSupplier volumeEnabled,
      IntConsumer step, Consumer<Intent> event, Runnable stopped) {
    this.service = service;
    this.owner = owner;
    this.volumeEnabled = volumeEnabled;
    this.step = step;
    this.event = event;
    this.stopped = stopped;
    playbackMonitor = new AudioPlaybackMonitor(service);
  }

  @Nullable
  static Runnable bind(TalkBackService service, Object owner, BooleanSupplier volumeEnabled,
      IntConsumer step, Consumer<Intent> event, Runnable stopped) {
    clear();
    LyricsSessionHost session = new LyricsSessionHost(service, owner, volumeEnabled, step, event, stopped);
    IntentFilter filter = new IntentFilter("com.ngocnhi.meridianmusic.PLAYBACK_STATE");
    filter.addAction(Intent.ACTION_SCREEN_OFF);
    filter.addAction(Intent.ACTION_SCREEN_ON);
    filter.addAction(Intent.ACTION_USER_PRESENT);
    try {
      ContextCompat.registerReceiver(service, session, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    } catch (RuntimeException unavailable) {
      return null;
    }
    current = session;
    return session::release;
  }

  public static void clear() {
    LyricsSessionHost session = current;
    if (session != null) session.release();
  }

  private void release() {
    if (current != this) return;
    current = null;
    try {
      service.unregisterReceiver(this);
    } catch (IllegalArgumentException detached) {
    }
    try {
      stopped.run();
    } catch (RuntimeException | LinkageError unavailable) {
    }
  }

  private boolean active() {
    return current == this && service == TalkBackService.getInstance()
        && RecorderHostBridge.isScreenReaderActive();
  }

  static boolean canSpeak(Object owner) {
    LyricsSessionHost session = current;
    try {
      return Looper.myLooper() == Looper.getMainLooper() && session != null
          && session.owner == owner && session.active() && !session.service.isPhoneCallActive()
          && !session.playbackMonitor.isPlaybackSourceActive(
              AudioPlaybackMonitor.PlaybackSource.USAGE_ALARM);
    } catch (RuntimeException unavailable) {
      return false;
    }
  }

  @Override
  public void onReceive(Context context, Intent intent) {
    if (intent == null || current != this) return;
    try {
      event.accept(intent);
    } catch (RuntimeException | LinkageError unavailable) {
      release();
    }
  }

  private boolean acceptsTap() {
    try {
      return active() && volumeEnabled.getAsBoolean();
    } catch (RuntimeException | LinkageError unavailable) {
      release();
      return false;
    }
  }

  @Nullable
  public static Runnable tap(boolean up) {
    if (Looper.myLooper() != Looper.getMainLooper()) return null;
    LyricsSessionHost session = current;
    if (session == null || !session.acceptsTap()) return null;
    return () -> {
      if (!session.acceptsTap()) return;
      try {
        session.step.accept(up ? 1 : -1);
      } catch (RuntimeException | LinkageError unavailable) {
        session.release();
      }
    };
  }
}
