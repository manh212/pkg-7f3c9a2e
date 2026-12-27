package com.google.android.accessibility.talkback.aitts;

import java.util.Arrays;

final class DongLaoPlaybackStats {
  private final long[] uncachedStarts = new long[128];
  private final long[] cachedStarts = new long[128];
  private int uncachedCount;
  private int cachedCount;
  private long created;
  private long reused;
  private long interrupted;
  private long failed;
  private long underruns;
  private long rail;
  private long limited;
  private long frames;
  private int rate;
  private int mode;
  private int initialFrames;
  private int worstGapMs;
  private String backend = "idle";

  synchronized void track(int outputRate, int performanceMode, boolean reuse) {
    if (reuse) reused++;
    else created++;
    rate = outputRate;
    mode = performanceMode;
  }

  synchronized void start(String engine, boolean cached, long elapsed, int firstFrames) {
    backend = engine;
    initialFrames = firstFrames;
    if (cached) cachedStarts[cachedCount++ % cachedStarts.length] = elapsed;
    else uncachedStarts[uncachedCount++ % uncachedStarts.length] = elapsed;
  }

  synchronized void audio(DongLaoPcmOutput pcm, int gapMs) {
    rail += pcm.inputAtRail;
    limited += pcm.peaksLimited;
    frames += pcm.outputFrames;
    worstGapMs = Math.max(gapMs, worstGapMs);
  }

  synchronized void finish(boolean cancelled, boolean error, int underrunDelta) {
    if (cancelled) interrupted++;
    if (error) failed++;
    underruns += Math.max(0, underrunDelta);
  }

  private static String latency(long[] values, int count) {
    int n = Math.min(count, values.length);
    if (n == 0) return "no samples";
    long[] recent = Arrays.copyOf(values, n);
    Arrays.sort(recent);
    return "n=" + n + " p50=" + recent[(n - 1) / 2] + " p90=" + recent[(9 * n - 1) / 10];
  }

  synchronized String snapshot() {
    return "Last backend=" + backend + " sourceHz=24000 outputHz=" + rate + " performanceMode=" + mode
        + "\nTracks created=" + created + " reused=" + reused + " interrupted=" + interrupted
        + " failures=" + failed + " underrunDelta=" + underruns
        + "\nRequest to first write (ms), synthesized: " + latency(uncachedStarts, uncachedCount)
        + "\nRequest to first write (ms), cache: " + latency(cachedStarts, cachedCount)
        + "\nLast initial frames=" + initialFrames + " max first-to-second PCM gap (ms)=" + worstGapMs
        + "\nInput at PCM rail=" + rail + " output peaks limited=" + limited
        + " output frames processed=" + frames + "\n\n";
  }
}
