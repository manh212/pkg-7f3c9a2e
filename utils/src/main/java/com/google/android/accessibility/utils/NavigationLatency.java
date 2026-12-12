package com.google.android.accessibility.utils;

import androidx.annotation.Nullable;
import com.google.android.accessibility.utils.Performance.EventId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongSupplier;

final class NavigationLatency {
  enum Stage {
    RESPONSE, COMPOSED, QUEUED, FIRST_PCM, AUDIO_SUBMITTED, TTS_START,
    PIVOT_READY, ORDER_READY, ACTION_RESULT, SCROLL_REQUEST, SCROLL_READY,
    WEB_REQUEST, WEB_ACCEPTED, WEB_REJECTED, WEB_EVENT, WEB_RECEIVED, WEB_FOCUS, WEB_STATE, WEB_INTERPRETED, WEB_RULE,
    SHOW_REQUEST, SHOW_READY, SCROLL_RETRY,
    SCROLL_SEARCH, SCROLL_ACCEPTED, SCROLL_REJECTED,
    SCROLL_DEFERRED, SCROLL_RESUMED, SCROLL_TARGET, HAPTIC_SENT, CUE_SUBMITTED, CUE_POOL_ACCEPTED,
    FIRST_SOUND_PCM, SOUND_SUBMITTED, SOUND_HEARD, CUE_REQUEST, CUE_DISPATCHED
  }
  private static final int MAX_LINKS = 1024;
  private static final int MAX_SLOW_TURNS = 24;
  private static final long SLOW_TURN_THRESHOLD_MS = 250L;
  private static final Stage[] APP_BUCKET_STAGES = {
    Stage.ACTION_RESULT,
    Stage.RESPONSE,
    Stage.COMPOSED,
    Stage.AUDIO_SUBMITTED,
    Stage.FIRST_SOUND_PCM,
    Stage.SOUND_SUBMITTED,
    Stage.SOUND_HEARD
  };
  private final LongSupplier clock;
  private final Map<EventId, Trace> events = boundedMap();
  private final Map<String, Trace> utterances = boundedMap();
  private final Map<String, Statistics[]> statistics = new TreeMap<>();
  private final Map<String, Statistics[]> splitStatistics = new TreeMap<>();
  private final Map<String, Statistics[]> appStatistics = new TreeMap<>();
  private final Map<String, long[][]> appThresholds = new TreeMap<>();
  private final Map<String, long[][]> violations = new TreeMap<>();
  private final ArrayDeque<Trace> traces = new ArrayDeque<>();
  private final ArrayDeque<String> slowTurns = new ArrayDeque<>();
  private final ArrayDeque<String> stalls = new ArrayDeque<>();
  private int nativePcmHits, nativePcmRequests, webPcmHits, webPcmRequests;
  private long sessionStarted;
  private boolean measurementActive;

  static final class GestureSample {
    final String gesture;
    final String outcome;
    final long inputToCallbackMs;
    final long actionResultMs;
    final long composedMs;
    final long queuedMs;
    final long firstPcmMs;
    final long firstSoundPcmMs;
    final long audioSubmittedMs;
    final long ttsStartMs;
    final long soundSubmittedMs;
    final long soundHeardMs;
    final int pcmCacheHit;

    GestureSample(
        String gesture,
        String outcome,
        long inputToCallbackMs,
        long actionResultMs,
        long composedMs,
        long queuedMs,
        long firstPcmMs,
        long firstSoundPcmMs,
        long audioSubmittedMs,
        long ttsStartMs,
        long soundSubmittedMs,
        long soundHeardMs,
        int pcmCacheHit) {
      this.gesture = gesture;
      this.outcome = outcome;
      this.inputToCallbackMs = inputToCallbackMs;
      this.actionResultMs = actionResultMs;
      this.composedMs = composedMs;
      this.queuedMs = queuedMs;
      this.firstPcmMs = firstPcmMs;
      this.firstSoundPcmMs = firstSoundPcmMs;
      this.audioSubmittedMs = audioSubmittedMs;
      this.ttsStartMs = ttsStartMs;
      this.soundSubmittedMs = soundSubmittedMs;
      this.soundHeardMs = soundHeardMs;
      this.pcmCacheHit = pcmCacheHit;
    }
  }

  private static <K, V> Map<K, V> boundedMap() {
    return new LinkedHashMap<K, V>() {
      @Override protected boolean removeEldestEntry(Map.Entry<K, V> entry) {
        return size() > MAX_LINKS;
      }
    };
  }

  private static final class Trace {
    final EventId origin;
    final long[] elapsed = new long[Stage.values().length];
    final Map<String, Long> details = new LinkedHashMap<>();
    String utterance;
    String outcome = "pending";
    boolean interrupted;
    boolean navigation;
    boolean web;
    boolean slowRecorded;
    @Nullable String sourcePackage;
    @Nullable String targetPackage;
    int sourceWindowId = -1;
    int targetWindowId = -1;
    int actionType = -1;
    int searchDirection = -1;
    int focusSource = -1;
    long motionEnd = -1;
    Trace(EventId origin) {
      this.origin = origin;
      Arrays.fill(elapsed, -1);
    }
  }

  NavigationLatency(LongSupplier clock) {
    this.clock = clock;
    sessionStarted = clock.getAsLong();
  }

  synchronized void start(EventId eventId) {
    if (eventId == null || eventId.getEventType() != Performance.EVENT_TYPE_GESTURE) return;
    Trace trace = new Trace(eventId);
    events.put(eventId, trace);
    if (LatencyExperiments.Feature.TRACE.enabled() || measurementActive) {
      if (traces.size() == MAX_LINKS) traces.removeFirst();
      traces.addLast(trace);
    }
  }

  synchronized void motionEnd(EventId eventId, long uptimeMs) {
    Trace trace = events.get(eventId);
    if (trace != null
        && uptimeMs > 0
        && uptimeMs <= trace.origin.getEventTimeMs()
        && trace.origin.getEventTimeMs() - uptimeMs <= 5_000L) {
      trace.motionEnd = uptimeMs;
    }
  }

  synchronized void link(EventId feedback, EventId origin) {
    Trace trace = events.get(origin);
    if (feedback == null || trace == null || feedback.equals(origin)) return;
    events.put(feedback, trace);
    record(trace, Stage.RESPONSE, clock.getAsLong());
  }

  synchronized void navigationAction(EventId eventId) {
    Trace trace = events.get(eventId);
    if (trace != null) trace.navigation = true;
  }

  synchronized void markWeb(EventId eventId) {
    Trace trace = events.get(eventId);
    if (trace != null) trace.web = true;
  }

  synchronized void setContext(
      @Nullable EventId eventId,
      @Nullable CharSequence sourcePackage,
      int windowId,
      int actionType,
      int searchDirection) {
    Trace trace = events.get(eventId);
    if (trace == null) return;
    if (sourcePackage != null && sourcePackage.length() > 0) {
      trace.sourcePackage = sourcePackage.toString();
    }
    if (windowId >= 0) {
      trace.sourceWindowId = windowId;
    }
    trace.actionType = actionType;
    trace.searchDirection = searchDirection;
  }

  synchronized void setTarget(
      @Nullable EventId eventId,
      @Nullable CharSequence targetPackage,
      int windowId,
      int focusSource) {
    Trace trace = events.get(eventId);
    if (trace == null) return;
    if (targetPackage != null && targetPackage.length() > 0) {
      trace.targetPackage = targetPackage.toString();
    }
    if (windowId >= 0) {
      trace.targetWindowId = windowId;
    }
    trace.focusSource = focusSource;
  }

  static String appBucket(@Nullable CharSequence packageName) {
    if (packageName == null || packageName.length() == 0) {
      return "unknown";
    }
    String pkg = packageName.toString().toLowerCase(Locale.ROOT);
    if ("com.google.android.googlequicksearchbox".equals(pkg)) {
      return "google";
    }
    if (pkg.contains("nekogram") || pkg.contains("nekox")) {
      return "nekogram";
    }
    if (pkg.startsWith("com.android.chrome") || pkg.startsWith("com.chrome.")) {
      return "chrome";
    }
    if (pkg.contains("meridian") || pkg.contains("talkback") || pkg.contains("sandfly")) {
      return "meridian";
    }
    if ("com.android.systemui".equals(pkg) || "android".equals(pkg) || pkg.startsWith("com.android.")) {
      return "systemui";
    }
    return "other";
  }

  private static boolean isAppBucketStage(Stage stage) {
    for (Stage candidate : APP_BUCKET_STAGES) {
      if (candidate == stage) return true;
    }
    return false;
  }

  private void recordAppBucket(String bucket, Stage stage, long elapsed) {
    Statistics[] bucketStats = appStatistics.computeIfAbsent(bucket, unused -> {
      Statistics[] created = new Statistics[Stage.values().length];
      for (int i = 0; i < created.length; i++) created[i] = new Statistics();
      return created;
    });
    bucketStats[stage.ordinal()].increment(elapsed);
    long[][] thresholds = appThresholds.computeIfAbsent(bucket, unused -> new long[Stage.values().length][3]);
    if (elapsed > 250) thresholds[stage.ordinal()][0]++;
    if (elapsed > 500) thresholds[stage.ordinal()][1]++;
    if (elapsed > 1000) thresholds[stage.ordinal()][2]++;
  }

  private void recordSlowTurnIfNeeded(Trace trace, Stage stage, long elapsed) {
    if (trace.slowRecorded || elapsed < SLOW_TURN_THRESHOLD_MS) return;
    if (!(LatencyExperiments.Feature.DETAILED_METRICS.enabled()
        || LatencyExperiments.Feature.TRACE.enabled())) {
      return;
    }
    if (stage != Stage.AUDIO_SUBMITTED
        && stage != Stage.SOUND_SUBMITTED
        && stage != Stage.SOUND_HEARD
        && stage != Stage.ACTION_RESULT) {
      return;
    }
    trace.slowRecorded = true;
    StringBuilder row = new StringBuilder();
    row.append("uptime=").append(trace.origin.getEventTimeMs())
        .append(" gesture=").append(AccessibilityServiceCompatUtils.gestureIdToString(trace.origin.getEventSubtype()))
        .append(" src=").append(appBucket(trace.sourcePackage))
        .append(" dst=").append(appBucket(trace.targetPackage != null ? trace.targetPackage : trace.sourcePackage))
        .append(" win=").append(trace.sourceWindowId).append("->").append(trace.targetWindowId)
        .append(" action=").append(trace.actionType)
        .append(" dir=").append(trace.searchDirection)
        .append(" focus_src=").append(trace.focusSource)
        .append(" web=").append(trace.web)
        .append(" outcome=").append(trace.outcome)
        .append(" trigger=").append(stage)
        .append(" elapsed_ms=").append(elapsed);
    if (trace.motionEnd >= 0) {
      row.append(" input_to_callback_ms=").append(trace.origin.getEventTimeMs() - trace.motionEnd);
    }
    for (Stage s : APP_BUCKET_STAGES) {
      long val = trace.elapsed[s.ordinal()];
      if (val >= 0) {
        row.append(' ').append(s).append('=').append(val);
      }
    }
    if (slowTurns.size() == MAX_SLOW_TURNS) slowTurns.removeFirst();
    slowTurns.addLast(row.toString());
  }

  synchronized boolean hasNavigation(EventId eventId) {
    Trace trace = events.get(eventId);
    return trace != null && trace.navigation;
  }

  synchronized void cacheResult(String utterance, boolean hit) {
    Trace trace = utteranceTrace(utterance);
    if (trace == null || trace.details.putIfAbsent("pcm_cache_hit", hit ? 1L : 0L) != null
        || !trace.navigation) return;
    if (trace.web) {
      webPcmRequests++;
      if (hit) webPcmHits++;
    } else {
      nativePcmRequests++;
      if (hit) nativePcmHits++;
    }
  }

  synchronized void composed(EventId eventId) {
    record(events.get(eventId), Stage.COMPOSED, clock.getAsLong());
  }

  synchronized void queued(EventId eventId, String utterance) {
    Trace trace = events.get(eventId);
    if (trace == null || utterance == null) return;
    if (trace.utterance == null) {
      trace.utterance = utterance;
      utterances.put(utterance, trace);
      record(trace, Stage.QUEUED, clock.getAsLong());
    }
  }

  private Trace utteranceTrace(String utterance) {
    Trace trace = utterances.get(utterance);
    if (trace == null && utterance != null && utterance.endsWith("#chunk0")) {
      trace = utterances.get(utterance.substring(0, utterance.length() - 7));
    }
    return trace;
  }

  synchronized void audio(String utterance, Stage stage, long uptimeMs) {
    Trace trace = utteranceTrace(utterance);
    record(trace, stage, uptimeMs);
    if (trace != null && stage == Stage.AUDIO_SUBMITTED) {
      trace.outcome = trace.interrupted ? "interrupted_after_audio" : "audio_submitted";
    } else if (trace != null && stage == Stage.TTS_START
        && trace.elapsed[Stage.AUDIO_SUBMITTED.ordinal()] < 0) {
      trace.outcome = trace.interrupted ? "interrupted_after_audio" : "tts_started";
    }
  }

  synchronized void interrupted(String utterance) {
    Trace trace = utteranceTrace(utterance);
    if (trace != null) {
      trace.interrupted = true;
      trace.outcome = trace.elapsed[Stage.AUDIO_SUBMITTED.ordinal()] >= 0
          ? "interrupted_after_audio" : "interrupted_before_audio";
    }
  }

  synchronized void commandSoundSubmitted(EventId eventId, long uptimeMs) {
    record(events.get(eventId), Stage.CUE_SUBMITTED, uptimeMs);
  }

  synchronized void webFocus(EventId origin, long occurred, long received) {
    Trace trace = events.get(origin);
    if (trace == null) return;
    long now = clock.getAsLong();
    if (occurred > 0 && occurred <= now) {
      record(trace, Stage.WEB_EVENT, occurred);
      if (received >= occurred && received <= now) record(trace, Stage.WEB_RECEIVED, received);
    }
    record(trace, Stage.WEB_FOCUS, now);
  }

  synchronized void stage(EventId eventId, Stage stage) {
    record(events.get(eventId), stage, clock.getAsLong());
  }

  synchronized void note(EventId eventId, String name, long value) {
    Trace trace = events.get(eventId);
    if (trace != null && trace.details.size() < 64) trace.details.put(name, value);
  }

  synchronized void failed(EventId eventId, String reason) {
    Trace trace = events.get(eventId);
    if (trace != null && trace.elapsed[Stage.AUDIO_SUBMITTED.ordinal()] < 0) trace.outcome = reason;
  }

  synchronized void stall(long durationMs, String stack) {
    if (stalls.size() == 16) stalls.removeFirst();
    stalls.addLast("uptime=" + clock.getAsLong() + " blocked_ms=" + durationMs + " " + stack);
  }

  private void record(Trace trace, Stage stage, long uptimeMs) {
    if (trace == null || trace.elapsed[stage.ordinal()] >= 0) return;
    long elapsed = uptimeMs - trace.origin.getEventTimeMs();
    if (elapsed < 0) return;
    trace.elapsed[stage.ordinal()] = elapsed;
    String label = AccessibilityServiceCompatUtils.gestureIdToString(trace.origin.getEventSubtype());
    Statistics[] values = statistics.computeIfAbsent(label, unused -> {
      Statistics[] created = new Statistics[Stage.values().length];
      for (int i = 0; i < created.length; i++) created[i] = new Statistics();
      return created;
    });
    values[stage.ordinal()].increment(elapsed);
    if (trace.navigation) {
      boolean webStage = stage == Stage.WEB_REQUEST || stage == Stage.WEB_ACCEPTED
          || stage == Stage.WEB_REJECTED || stage == Stage.WEB_EVENT
          || stage == Stage.WEB_RECEIVED || stage == Stage.WEB_FOCUS
          || stage == Stage.WEB_STATE || stage == Stage.WEB_INTERPRETED || stage == Stage.WEB_RULE;
      String bucket = trace.web || webStage ? "WEB" : "NATIVE";
      Statistics[] splitValues = splitStatistics.computeIfAbsent(bucket, unused -> {
        Statistics[] created = new Statistics[Stage.values().length];
        for (int i = 0; i < created.length; i++) created[i] = new Statistics();
        return created;
      });
      splitValues[stage.ordinal()].increment(elapsed);
      if (isAppBucketStage(stage)) {
        String effectivePackage =
            trace.targetPackage != null ? trace.targetPackage : trace.sourcePackage;
        String app = appBucket(effectivePackage);
        recordAppBucket(app, stage, elapsed);
        recordAppBucket("ALL_WITH_GOOGLE", stage, elapsed);
        if (!"google".equals(app)) {
          recordAppBucket("ALL_WITHOUT_GOOGLE", stage, elapsed);
        }
      }
      recordSlowTurnIfNeeded(trace, stage, elapsed);
    }
    if (LatencyExperiments.Feature.TRACE.enabled()) {
      long[][] counts = violations.computeIfAbsent(label, unused -> new long[Stage.values().length][2]);
      if (elapsed > 20) counts[stage.ordinal()][0]++;
      if (elapsed > 50) counts[stage.ordinal()][1]++;
    }
  }

  void display(Logger logger) {
    Map<String, Statistics[]> values = new TreeMap<>();
    Map<String, Statistics[]> splitValues = new TreeMap<>();
    Map<String, Statistics[]> appValues = new TreeMap<>();
    Map<String, long[][]> appOverThresholds = new TreeMap<>();
    Map<String, long[][]> budgets = new TreeMap<>();
    List<String> rows = new ArrayList<>();
    List<String> capturedSlowTurns = new ArrayList<>();
    List<String> capturedStalls;
    boolean detailedEnabled = LatencyExperiments.Feature.DETAILED_METRICS.enabled();
    long started;
    String pcm;
    synchronized (this) {
      pcm = "Navigation PCM hits/requests native=" + nativePcmHits + "/" + nativePcmRequests
          + " web=" + webPcmHits + "/" + webPcmRequests;
      started = sessionStarted;
      for (Map.Entry<String, Statistics[]> entry : statistics.entrySet()) {
        Statistics[] copy = new Statistics[Stage.values().length];
        for (int i = 0; i < copy.length; i++) copy[i] = entry.getValue()[i].snapshot();
        values.put(entry.getKey(), copy);
        long[][] counts = violations.getOrDefault(entry.getKey(), new long[Stage.values().length][2]);
        long[][] countsCopy = new long[counts.length][2];
        for (int i = 0; i < counts.length; i++) countsCopy[i] = counts[i].clone();
        budgets.put(entry.getKey(), countsCopy);
      }
      for (Map.Entry<String, Statistics[]> entry : splitStatistics.entrySet()) {
        Statistics[] copy = new Statistics[Stage.values().length];
        for (int i = 0; i < copy.length; i++) copy[i] = entry.getValue()[i].snapshot();
        splitValues.put(entry.getKey(), copy);
      }
      if (detailedEnabled) {
        for (Map.Entry<String, Statistics[]> entry : appStatistics.entrySet()) {
          Statistics[] copy = new Statistics[Stage.values().length];
          for (int i = 0; i < copy.length; i++) copy[i] = entry.getValue()[i].snapshot();
          appValues.put(entry.getKey(), copy);
          long[][] counts = appThresholds.getOrDefault(entry.getKey(), new long[Stage.values().length][3]);
          long[][] countsCopy = new long[counts.length][3];
          for (int i = 0; i < counts.length; i++) countsCopy[i] = counts[i].clone();
          appOverThresholds.put(entry.getKey(), countsCopy);
        }
      }
      if (detailedEnabled || LatencyExperiments.Feature.TRACE.enabled()) {
        capturedSlowTurns.addAll(slowTurns);
      }
      if (LatencyExperiments.Feature.TRACE.enabled()) {
        for (Trace trace : traces) {
          StringBuilder row = new StringBuilder();
          row.append("gesture_uptime=").append(trace.origin.getEventTimeMs())
              .append(" gesture=").append(trace.origin.getEventSubtype())
              .append(" outcome=").append(trace.outcome);
          if ("pending".equals(trace.outcome)
              && clock.getAsLong() - trace.origin.getEventTimeMs() > 1000) row.append(" overdue=true");
          if (trace.motionEnd >= 0) row.append(" input_to_callback_ms=")
              .append(trace.origin.getEventTimeMs() - trace.motionEnd);
          for (Stage stage : Stage.values()) {
            if (trace.elapsed[stage.ordinal()] >= 0) row.append(' ').append(stage)
                .append('=').append(trace.elapsed[stage.ordinal()]);
          }
          for (Map.Entry<String, Long> detail : trace.details.entrySet()) {
            row.append(' ').append(detail.getKey()).append('=').append(detail.getValue());
          }
          rows.add(row.toString());
        }
      }
      capturedStalls = new ArrayList<>(stalls);
    }
    logger.log("== Linked gesture response latency (uptime milliseconds) ==");
    logger.log("%s", pcm);
    logger.log("Measurement session uptime: %d", started);
    for (Map.Entry<String, Statistics[]> entry : values.entrySet()) {
      for (Stage stage : Stage.values()) {
        Statistics value = entry.getValue()[stage.ordinal()];
        if (value.getCount() == 0) continue;
        logger.log("NAVIGATION_%s/%s", entry.getKey(), stage);
        Performance.displayStatistics(logger, value);
        if (LatencyExperiments.Feature.TRACE.enabled()) {
          long[] counts = budgets.get(entry.getKey())[stage.ordinal()];
          logger.log("    budget: p95=%d ms, max=%d ms, over20=%d, over50=%d",
              value.getPercentile(95), value.getMaximum(), counts[0], counts[1]);
        }
      }
    }
    if (!splitValues.isEmpty()) {
      logger.log("== Navigation latency split (Native vs WebView) ==");
      Stage[] keyStages = {
        Stage.COMPOSED, Stage.QUEUED, Stage.FIRST_PCM, Stage.AUDIO_SUBMITTED, Stage.RESPONSE,
        Stage.SCROLL_DEFERRED, Stage.SCROLL_RESUMED, Stage.SCROLL_REQUEST, Stage.SCROLL_READY,
        Stage.SCROLL_TARGET, Stage.SCROLL_RETRY, Stage.SCROLL_SEARCH, Stage.SHOW_REQUEST,
        Stage.SCROLL_ACCEPTED, Stage.SCROLL_REJECTED, Stage.SHOW_READY,
        Stage.WEB_REQUEST, Stage.WEB_ACCEPTED, Stage.WEB_REJECTED, Stage.WEB_EVENT,
        Stage.WEB_RECEIVED, Stage.WEB_FOCUS,
        Stage.WEB_STATE, Stage.WEB_INTERPRETED, Stage.WEB_RULE,
        Stage.SOUND_SUBMITTED, Stage.SOUND_HEARD
      };
      for (Map.Entry<String, Statistics[]> entry : splitValues.entrySet()) {
        for (Stage stage : keyStages) {
          Statistics value = entry.getValue()[stage.ordinal()];
          if (value.getCount() == 0) continue;
          logger.log("NAVIGATION_%s/%s", entry.getKey(), stage);
          Performance.displayStatistics(logger, value);
        }
      }
    }
    if (!rows.isEmpty()) {
      logger.log("== Per-gesture latency trace (latest %d gestures) ==", rows.size());
      for (String row : rows) logger.log("%s", row);
    }
    if (!appValues.isEmpty()) {
      logger.log("== Navigation latency by app bucket (with/without Google) ==");
      for (Map.Entry<String, Statistics[]> entry : appValues.entrySet()) {
        long[][] thresholds = appOverThresholds.get(entry.getKey());
        for (Stage stage : APP_BUCKET_STAGES) {
          Statistics value = entry.getValue()[stage.ordinal()];
          if (value.getCount() == 0) continue;
          long[] over = thresholds[stage.ordinal()];
          logger.log(
              "APP_%s/%s: count=%d p50=%dms p90=%dms p99=%dms max=%dms >250=%d >500=%d >1000=%d",
              entry.getKey(),
              stage,
              value.getCount(),
              value.getPercentile(50),
              value.getPercentile(90),
              value.getPercentile(99),
              value.getMaximum(),
              over[0],
              over[1],
              over[2]);
        }
      }
    }
    if (!capturedSlowTurns.isEmpty()) {
      logger.log("== Slow navigation turns (>= %d ms, max %d) ==",
          SLOW_TURN_THRESHOLD_MS, MAX_SLOW_TURNS);
      for (String slow : capturedSlowTurns) logger.log("%s", slow);
    }
    if (!capturedStalls.isEmpty()) {
      logger.log("== Captured main-thread stalls ==");
      for (String stall : capturedStalls) logger.log("%s", stall);
    }
  }

  synchronized void clearLinks() {
    events.clear();
    utterances.clear();
  }

  synchronized void reset() {
    clearLinks();
    statistics.clear();
    nativePcmHits = nativePcmRequests = webPcmHits = webPcmRequests = 0;
    splitStatistics.clear();
    appStatistics.clear();
    appThresholds.clear();
    violations.clear();
    traces.clear();
    slowTurns.clear();
    stalls.clear();
    measurementActive = false;
    sessionStarted = clock.getAsLong();
  }

  synchronized void setMeasurementActive(boolean active) {
    measurementActive = active;
  }

  synchronized List<GestureSample> finishMeasurement(int maxSamples) {
    measurementActive = false;
    List<GestureSample> samples = new ArrayList<>();
    for (Trace trace : traces) {
      if (!trace.navigation) {
        continue;
      }
      Long cacheHitVal = trace.details.get("pcm_cache_hit");
      int cacheHit = cacheHitVal == null ? -1 : (cacheHitVal > 0 ? 1 : 0);
      samples.add(
          new GestureSample(
              AccessibilityServiceCompatUtils.gestureIdToString(trace.origin.getEventSubtype()),
              trace.outcome,
              trace.motionEnd < 0 ? -1 : trace.origin.getEventTimeMs() - trace.motionEnd,
              trace.elapsed[Stage.ACTION_RESULT.ordinal()],
              trace.elapsed[Stage.COMPOSED.ordinal()],
              trace.elapsed[Stage.QUEUED.ordinal()],
              trace.elapsed[Stage.FIRST_PCM.ordinal()],
              trace.elapsed[Stage.FIRST_SOUND_PCM.ordinal()],
              trace.elapsed[Stage.AUDIO_SUBMITTED.ordinal()],
              trace.elapsed[Stage.TTS_START.ordinal()],
              trace.elapsed[Stage.SOUND_SUBMITTED.ordinal()],
              trace.elapsed[Stage.SOUND_HEARD.ordinal()],
              cacheHit));
    }
    int start = Math.max(0, samples.size() - Math.max(0, maxSamples));
    return new ArrayList<>(samples.subList(start, samples.size()));
  }
}

