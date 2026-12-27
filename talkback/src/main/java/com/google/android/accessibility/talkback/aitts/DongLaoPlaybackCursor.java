package com.google.android.accessibility.talkback.aitts;

final class DongLaoPlaybackCursor {
  private final int origin;
  private int chars;
  private long end;
  private int completed;
  private long previousEnd;
  private int previousChars;

  DongLaoPlaybackCursor(int initialHead) {
    origin = initialHead;
  }

  long frames(int head) {
    return (head - origin) & 0xffffffffL;
  }

  synchronized long append(int written, int length) {
    previousEnd = end;
    previousChars = chars;
    end += written;
    chars += length;
    return previousEnd;
  }

  synchronized int completed(int head) {
    long position = frames(head);
    if (position >= end) completed = chars;
    else if (position >= previousEnd) completed = Math.max(completed, previousChars);
    return completed;
  }

  synchronized long end() {
    return end;
  }
}
