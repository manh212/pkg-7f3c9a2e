package com.google.android.accessibility.talkback.monitor;

import android.media.AudioManager;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Match only the callbacks for our specific writes. A level broadcast and a mute broadcast
 * are independent and may arrive in either order, even after the opposite write.
 */
final class MediaVolumeEvents {
  private static final long MAX_AGE_MS = 1000;
  private static final int MAX_WRITES = 8;
  private final ArrayDeque<Write> pending = new ArrayDeque<>();

  private static final class Write {
    final int from;
    final int to;
    final long at;
    boolean levelPending = true;
    boolean mutePending;

    Write(int from, int to, long at) {
      this.from = from;
      this.to = to;
      this.at = at;
      mutePending = (from == 0) != (to == 0);
    }
  }

  synchronized void record(int from, int to, long now) {
    if (from == to || from < 0 || to < 0) {
      return;
    }
    if (pending.size() >= MAX_WRITES) {
      pending.removeFirst();
    }
    pending.addLast(new Write(from, to, now));
  }

  boolean consumeVolume(int stream, int from, int to, long now) {
    return stream == AudioManager.STREAM_MUSIC && consume(from, to, false, now);
  }

  boolean consumeMute(int stream, boolean muted, long now) {
    return stream == AudioManager.STREAM_MUSIC && consume(-1, muted ? 0 : 1, true, now);
  }

  private synchronized boolean consume(int from, int to, boolean mute, long now) {
    for (Iterator<Write> it = pending.iterator(); it.hasNext(); ) {
      Write w = it.next();
      if (now - w.at >= MAX_AGE_MS) {
        it.remove();
        continue;
      }
      if (mute && w.mutePending && (w.to == 0) == (to == 0)) {
        w.mutePending = false;
      } else if (!mute && w.levelPending && w.from == from && w.to == to) {
        w.levelPending = false;
      } else {
        continue;
      }
      if (!w.levelPending && !w.mutePending) {
        it.remove();
      }
      return true;
    }
    // Unrelated changes belong to the user. Stale tokens must not swallow a later matching step.
    pending.clear();
    return false;
  }
}
