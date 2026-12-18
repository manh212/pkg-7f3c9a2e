package com.google.android.accessibility.talkback.livescreencontrol;

import java.util.LinkedHashSet;

final class CommandGate {
  private static final long NO_SIGNAL = -1;
  private static final long MAX_AGE = 4500;
  private long microphone = NO_SIGNAL;
  private long transcript = NO_SIGNAL;
  private long screen = NO_SIGNAL;
  private long quietUntil;
  private final LinkedHashSet<String> seen = new LinkedHashSet<>();

  synchronized boolean register(String id) {
    if (id == null || id.trim().isEmpty() || !seen.add(id)) return false;
    if (seen.size() > 512) seen.remove(seen.iterator().next());
    return true;
  }

  synchronized void onMic(long now, long version) {
    if (now < quietUntil) return;
    if (now - microphone > 1400 || screen != version) transcript = NO_SIGNAL;
    microphone = now;
    screen = version;
  }

  synchronized void onTranscript(long now) {
    if (hasSignal(now, screen)) transcript = now;
  }

  synchronized boolean hasSignal(long now, long version) {
    return microphone >= 0 && screen == version && now >= microphone && now - microphone <= MAX_AGE;
  }

  synchronized boolean consume(long now, long version) {
    if (!hasSignal(now, version) || transcript < 0 || now < transcript || now - transcript > MAX_AGE)
      return false;
    clear(now);
    return true;
  }

  synchronized void clear(long now) {
    microphone = transcript = screen = NO_SIGNAL;
    quietUntil = now + 350;
  }
}
