package com.google.android.accessibility.talkback.aitts;

import java.util.Arrays;

final class DongLaoPlaybackStats {
  static final class Level {
    private long count;
    private long energy;
    private int peak;

    void add(short[] samples, int offset, int length) {
      long sum = 0;
      int max = peak;
      for (int i = offset; i < offset + length; i++) {
        int value = samples[i];
        sum += value * value;
        max = Math.max(max, Math.abs(value));
      }
      peak = max;
      energy += sum;
      count += length;
    }

    String describe() {
      long rms = count > 0 ? Math.round(Math.sqrt((double) energy / count)) : 0;
      return count + "/" + peak + "/" + rms;
    }
  }

  static final class Signal {
    final Level source = new Level();
    final Level afterTempo = new Level();
    final Level written = new Level();
  }

  private final String[] recent = new String[6];
  private int next;
  private int size;

  synchronized void record(String engine, boolean cached, Signal signal, float gain, long played,
      int deviceType, boolean cancelled) {
    recent[next] = engine + (cached ? " cache" : " fresh")
        + " source=" + signal.source.describe() + " tempo=" + signal.afterTempo.describe()
        + " written=" + signal.written.describe() + " played=" + played
        + " volume=" + gain + " deviceType=" + deviceType + " interrupted=" + cancelled;
    next = (next + 1) % recent.length;
    size = Math.min(size + 1, recent.length);
  }

  private final long[] uncachedStarts = new long[128];
  private final long[] cachedStarts = new long[128];
  private int uncachedCount;
  private int cachedCount;
  private final long[] predictionStarts = new long[128];
  private final long[] stops = new long[128];
  private int predictionCount;
  private int stopCount;
  private long predictions;
  private long hits;
  private long transitions;
  private long buffered;

  synchronized void prepared() {
    predictions++;
  }

  synchronized void usedPrediction(long elapsed) {
    hits++;
    predictionStarts[predictionCount++ % predictionStarts.length] = elapsed;
  }

  synchronized void stopped(long elapsed) {
    stops[stopCount++ % stops.length] = elapsed;
  }

  synchronized void nextChunk(long lead) {
    transitions++;
    if (lead > 0) buffered++;
  }

  private final long[][] freshStarts = new long[4][128];
  private final int[] freshCounts = new int[4];
  private int lastRatePercent;
  private long stoppedUnderruns;
  private long finishedUnderruns;
  private long feedingUnderruns;
  private long drainUnderruns;
  private int finished;

  synchronized void fresh(boolean clone, int length, float rate, long ms) {
    int group = (clone ? 2 : 0) + (length <= 24 ? 0 : 1);
    freshStarts[group][freshCounts[group]++ % freshStarts[group].length] = ms;
    lastRatePercent = Math.round(rate * 100f);
  }

  private String breakdown() {
    StringBuilder lines = new StringBuilder();
    for (int i = 0; i < freshCounts.length; i++) {
      if (freshCounts[i] == 0) continue;
      lines.append("\nFresh ").append(i < 2 ? "preset" : "clone")
          .append(i % 2 == 0 ? " <=24" : " >24").append(" chars (ms): ")
          .append(latency(freshStarts[i], freshCounts[i]));
    }
    return lines.toString();
  }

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

  synchronized void finish(boolean cancelled, boolean error, int underrunDelta, int beforeDrain) {
    if (cancelled) {
      interrupted++;
      stoppedUnderruns += Math.max(0, underrunDelta);
    } else if (!error) {
      finished++;
      int total = Math.max(0, underrunDelta);
      int feeding = Math.min(total, Math.max(0, beforeDrain));
      finishedUnderruns += total;
      feedingUnderruns += feeding;
      drainUnderruns += total - feeding;
    }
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
    StringBuilder history = new StringBuilder();
    for (int i = 0; i < size; i++) {
      history.append(recent[(next + recent.length - 1 - i) % recent.length]).append('\n');
    }
    return "Last backend=" + backend + " sourceHz=24000 outputHz=" + rate + " performanceMode=" + mode
        + "\nAdjacent prepared=" + predictions + " used=" + hits
        + " transitions=" + transitions + " buffered=" + buffered
        + "\nRequest to first write (ms), adjacent: " + latency(predictionStarts, predictionCount)
        + "\nCancel to worker exit (ms): " + latency(stops, stopCount)
        + "\nTracks created=" + created + " reused=" + reused + " interrupted=" + interrupted
        + " failures=" + failed + " underrunDelta=" + underruns
        + "\nUnderruns finished=" + finishedUnderruns + " over " + finished
        + " interrupted=" + stoppedUnderruns + " over " + interrupted
        + "\nFinished underruns before drain=" + feedingUnderruns + " during drain=" + drainUnderruns
        + "\nLast fresh rate (%)=" + lastRatePercent + breakdown()
        + "\nRequest to first write (ms), synthesized: " + latency(uncachedStarts, uncachedCount)
        + "\nRequest to first write (ms), cache: " + latency(cachedStarts, cachedCount)
        + "\nLast initial frames=" + initialFrames + " max first-to-second PCM gap (ms)=" + worstGapMs
        + "\nInput at PCM rail=" + rail + " output peaks limited=" + limited
        + " output frames processed=" + frames
        + "\nPCM count/peak/RMS, newest first, played in frames:\n" + history + "\n";
  }
}
