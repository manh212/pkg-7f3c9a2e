package com.google.android.accessibility.utils.monitor;

import android.os.SystemClock;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.checkerframework.checker.nullness.qual.Nullable;

public final class PassiveMicrophoneCapture {
  private static final String TAG = "PassiveMicrophoneCapture";
  private static final long RELEASED_SESSION_GRACE_MS = 5000;
  private static final long SPEECH_HANDOFF_MS = 500;
  private static final Map<Integer, Registration> sessions = new HashMap<>();
  private static long speechPendingUntil;

  private PassiveMicrophoneCapture() {}

  public static @Nullable Registration register(int sessionId, int source, Runnable pause) {
    synchronized (sessions) {
      long now = SystemClock.uptimeMillis();
      removeExpiredSessions(now);
      if (sessionId <= 0 || now < speechPendingUntil) {
        return null;
      }
      Registration existing = sessions.get(sessionId);
      if (existing != null && existing.pause != null) {
        return null;
      }
      Registration registration = new Registration(sessionId, source, pause);
      sessions.put(sessionId, registration);
      return registration;
    }
  }

  public static boolean isPassiveSession(int sessionId, int source) {
    synchronized (sessions) {
      removeExpiredSessions(SystemClock.uptimeMillis());
      Registration registration = sessions.get(sessionId);
      return registration != null && registration.source == source;
    }
  }

  public static boolean isSpeechPending() {
    synchronized (sessions) {
      long now = SystemClock.uptimeMillis();
      removeExpiredSessions(now);
      return now < speechPendingUntil;
    }
  }

  public static void pauseForSpeech() {
    List<Runnable> pauses = new ArrayList<>();
    synchronized (sessions) {
      long now = SystemClock.uptimeMillis();
      removeExpiredSessions(now);
      speechPendingUntil = now + SPEECH_HANDOFF_MS;
      for (Registration registration : sessions.values()) {
        if (registration.pause != null) {
          pauses.add(registration.pause);
        }
      }
    }
    for (Runnable pause : pauses) {
      try {
        pause.run();
      } catch (RuntimeException error) {
        LogUtils.w(TAG, "Unable to pause passive capture: %s", error.getClass().getSimpleName());
      }
    }
  }

  private static void removeExpiredSessions(long now) {
    if (now >= speechPendingUntil) {
      speechPendingUntil = 0;
    }
    sessions.values().removeIf(registration -> registration.pause == null && now >= registration.expiresAt);
  }

  public static final class Registration implements AutoCloseable {
    private final int sessionId;
    private final int source;
    private @Nullable Runnable pause;
    private long expiresAt;

    private Registration(int sessionId, int source, Runnable pause) {
      this.sessionId = sessionId;
      this.source = source;
      this.pause = pause;
    }

    @Override
    public void close() {
      synchronized (sessions) {
        if (pause == null || sessions.get(sessionId) != this) {
          return;
        }
        pause = null;
        expiresAt = SystemClock.uptimeMillis() + RELEASED_SESSION_GRACE_MS;
      }
    }
  }
}
