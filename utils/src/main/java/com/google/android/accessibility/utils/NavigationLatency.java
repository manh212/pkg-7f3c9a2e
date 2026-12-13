package com.google.android.accessibility.utils;

import com.google.android.accessibility.utils.Performance.EventId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongSupplier;

final class NavigationLatency {
  enum Stage {
    RESPONSE, COMPOSED, QUEUED, FIRST_PCM, AUDIO_SUBMITTED, TTS_START,
    PIVOT_READY, ORDER_READY, ACTION_RESULT, SCROLL_REQUEST, SCROLL_READY,
    WEB_REQUEST, WEB_ACCEPTED, WEB_REJECTED, WEB_EVENT, WEB_RECEIVED, WEB_FOCUS, WEB_STATE, WEB_INTERPRETED, WEB_RULE,
    FOCUS_RULE_START, FOCUS_DESCRIPTION, FOCUS_LABEL, FOCUS_TREE, FOCUS_RULE_END,
    SHOW_REQUEST, SHOW_READY, SCROLL_RETRY,
    SCROLL_SEARCH, SCROLL_ACCEPTED, SCROLL_REJECTED, SCROLL_MOTION,
    SCROLL_DEFERRED, SCROLL_RESUMED, SCROLL_TARGET, HAPTIC_SENT, CUE_SUBMITTED, CUE_POOL_ACCEPTED,
    FIRST_SOUND_PCM, SOUND_SUBMITTED, SOUND_HEARD, CUE_REQUEST, CUE_DISPATCHED,
    WEB_CONTINUED, WEB_NEXT_EVENT, WEB_NEXT_RECEIVED, WEB_DISPATCH,
    REVEAL_REQUEST, REVEAL_VISIBLE, REVEAL_FALLBACK, FOCUS_REQUEST,
    FOCUS_LOOKUP, PIVOT_SEARCH, EDGE_CHECKED, TARGET_SEARCHED,
    PAGE_SCAN, PAGE_SCANNED, PAGE_REQUEST, PAGE_VISIBLE, PAGE_NEIGHBOR,
    ORDER_WAIT, ORDER_RESUMED, SOUND_FALLBACK, ROW_READY, PLAN_START, PLAN_ADVANCE, PLAN_LIMIT
  }
  private static final Stage[] STAGES = Stage.values();
  private static final Stage[] APP_STAGES = {
    Stage.PIVOT_READY, Stage.ORDER_READY, Stage.FOCUS_REQUEST,
    Stage.ACTION_RESULT, Stage.RESPONSE, Stage.COMPOSED, Stage.FIRST_SOUND_PCM,
    Stage.SOUND_SUBMITTED, Stage.SOUND_HEARD, Stage.SOUND_FALLBACK
  };
  private static final int RECENT_NAVIGATIONS = 256;
  private final ArrayDeque<Trace> recent = new ArrayDeque<>();
  private static final int MAX_PEAKS = 4;
  private final List<Trace> peaks = new ArrayList<>(MAX_PEAKS);
  private static final int MAX_LINKS = 1024;
  private final LongSupplier clock;
  private final Map<EventId, Trace> events = boundedMap();
  private final Map<String, Trace> utterances = boundedMap();
  private final Map<String, Statistics[]> statistics = new TreeMap<>();
  private final Map<String, Statistics[]> splitStatistics = new TreeMap<>();
  private final Map<String, long[][]> violations = new TreeMap<>();
  private final ArrayDeque<Trace> traces = new ArrayDeque<>();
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
    final long[] elapsed = new long[STAGES.length];
    final Map<String, Long> details = new LinkedHashMap<>();
    final String gestureLabel;
    String app = "unknown";
    long focusEvent = -1;
    long focusReceived = -1;
    long focusMatched = -1;
    String utterance;
    String outcome = "pending";
    boolean interrupted;
    boolean navigation;
    boolean web;
    long motionEnd = -1;
    Trace(EventId origin) {
      this.origin = origin;
      gestureLabel = AccessibilityServiceCompatUtils.gestureIdToString(origin.getEventSubtype());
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
    if (trace == null || trace.navigation) return;
    trace.navigation = true;
    if (recent.size() == RECENT_NAVIGATIONS) recent.removeFirst();
    recent.addLast(trace);
  }

  synchronized void navigationApp(EventId eventId, CharSequence name) {
    Trace trace = events.get(eventId);
    if (trace != null && trace.focusMatched < 0) trace.app = appBucket(name);
  }

  synchronized void focusMatched(EventId eventId, CharSequence name, long occurred, long received) {
    Trace trace = events.get(eventId);
    if (trace == null || !trace.navigation || trace.focusMatched >= 0) return;
    long start = trace.origin.getEventTimeMs();
    long now = clock.getAsLong();
    if (occurred < start || occurred > now) return;
    if (name != null) trace.app = appBucket(name);
    trace.focusEvent = occurred - start;
    if (received >= occurred && received <= now) trace.focusReceived = received - start;
    trace.focusMatched = now - start;
  }

  synchronized boolean awaitingSpeech(EventId eventId) {
    Trace trace = events.get(eventId);
    return trace != null && trace.navigation && !trace.web && trace.utterance == null
        && trace.elapsed[Stage.COMPOSED.ordinal()] < 0 && "pending".equals(trace.outcome);
  }

  private static String appBucket(CharSequence name) {
    if (name == null) return "unknown";
    String pkg = name.toString();
    if (pkg.equals("com.google.android.googlequicksearchbox")) return "google";
    if (pkg.equals("tw.nekomimi.nekogram") || pkg.contains("nekox")) return "nekogram";
    if (pkg.startsWith("com.android.chrome") || pkg.startsWith("com.chrome.")) return "chrome";
    if (pkg.contains("meridian") || pkg.contains("sandfly")) return "meridian";
    if (pkg.startsWith("org.telegram.")) return "telegram";
    return "other";
  }

  synchronized void markWeb(EventId eventId) {
    Trace trace = events.get(eventId);
    if (trace != null) trace.web = true;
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
    boolean continued = trace.elapsed[Stage.WEB_CONTINUED.ordinal()] >= 0;
    if (occurred > 0 && occurred <= now) {
      if (continued && trace.elapsed[Stage.WEB_EVENT.ordinal()] >= 0
          && occurred - trace.origin.getEventTimeMs() > trace.elapsed[Stage.WEB_EVENT.ordinal()]) {
        record(trace, Stage.WEB_NEXT_EVENT, occurred);
        if (received >= occurred && received <= now) record(trace, Stage.WEB_NEXT_RECEIVED, received);
      }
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
    String label = trace.gestureLabel;
    increment(statistics, label, stage, elapsed);
    if (trace.navigation) {
      if (stage == Stage.SOUND_SUBMITTED && elapsed >= 100) {
        int rank = 0;
        while (rank < peaks.size() && peaks.get(rank).elapsed[stage.ordinal()] > elapsed) rank++;
        if (rank < MAX_PEAKS) {
          if (peaks.size() == MAX_PEAKS) peaks.remove(MAX_PEAKS - 1);
          peaks.add(rank, trace);
        }
      }
      boolean webStage = stage == Stage.WEB_REQUEST || stage == Stage.WEB_ACCEPTED
          || stage == Stage.WEB_REJECTED || stage == Stage.WEB_EVENT
          || stage == Stage.WEB_RECEIVED || stage == Stage.WEB_FOCUS
          || stage == Stage.WEB_STATE || stage == Stage.WEB_INTERPRETED || stage == Stage.WEB_RULE
          || stage == Stage.WEB_CONTINUED || stage == Stage.WEB_NEXT_EVENT
          || stage == Stage.WEB_NEXT_RECEIVED || stage == Stage.WEB_DISPATCH;
      String bucket = trace.web || webStage ? "WEB" : "NATIVE";
      increment(splitStatistics, bucket, stage, elapsed);
    }
    if (LatencyExperiments.Feature.TRACE.enabled()) {
      long[][] counts = violations.computeIfAbsent(label, unused -> new long[STAGES.length][2]);
      if (elapsed > 20) counts[stage.ordinal()][0]++;
      if (elapsed > 50) counts[stage.ordinal()][1]++;
    }
  }

  private static void increment(Map<String, Statistics[]> groups, String label, Stage stage, long ms) {
    Statistics[] group = groups.computeIfAbsent(label, unused -> new Statistics[STAGES.length]);
    int index = stage.ordinal();
    if (group[index] == null) group[index] = new Statistics();
    group[index].increment(ms);
  }

  private record Sample(String app, long[] elapsed, long event, long received, long matched,
      long start, String outcome, long pcmHit, long pageNodes, long pageLocal) {
    long waitTime(Stage start, Stage end) {
      long from = elapsed[start.ordinal()];
      long to = elapsed[end.ordinal()];
      return from >= 0 && to >= from ? to - from : -1;
    }

    Sample(Trace trace) {
      this(trace.app, trace.elapsed.clone(), trace.focusEvent, trace.focusReceived,
          trace.focusMatched, trace.origin.getEventTimeMs(), trace.outcome,
          trace.details.getOrDefault("pcm_cache_hit", -1L),
          trace.details.getOrDefault("page_nodes", -1L),
          trace.details.getOrDefault("page_local", -1L));
    }
  }

  private static void displayRecent(
      Logger logger, List<Sample> samples, List<Sample> peaks, long now) {
    if (samples.isEmpty()) return;
    Map<String, Statistics> summary = new TreeMap<>();
    ArrayDeque<Sample> slow = new ArrayDeque<>();
    for (Sample sample : samples) {
      for (Stage stage : APP_STAGES) {
        long ms = sample.elapsed()[stage.ordinal()];
        if (ms < 0) continue;
        summary.computeIfAbsent(sample.app() + "/" + stage, key -> new Statistics()).increment(ms);
        if (!"google".equals(sample.app())) {
          summary.computeIfAbsent("ALL_WITHOUT_GOOGLE/" + stage, key -> new Statistics()).increment(ms);
        }
      }
      long submitted = sample.elapsed()[Stage.SOUND_SUBMITTED.ordinal()];
      long heard = sample.elapsed()[Stage.SOUND_HEARD.ordinal()];
      if (Math.max(submitted, heard) >= 100
          || (submitted < 0 && now - sample.start() >= 1000
              && !"scroll_coalesced".equals(sample.outcome()))) {
        if (slow.size() == 24) slow.removeFirst();
        slow.addLast(sample);
      }
    }
    logger.log("== Recent navigation by app (latest %d moves, ms) ==", samples.size());
    for (Map.Entry<String, Statistics> entry : summary.entrySet()) {
      Statistics stats = entry.getValue();
      logger.log("APP_%s: count=%d p50=%dms p90=%dms max=%dms", entry.getKey(),
          stats.getCount(), stats.getPercentile(50), stats.getPercentile(90), stats.getMaximum());
    }
    for (Sample sample : samples) {
      long[] times = sample.elapsed();
      if (times[Stage.SCROLL_REQUEST.ordinal()] >= 0 || times[Stage.SCROLL_DEFERRED.ordinal()] >= 0
          || times[Stage.SCROLL_SEARCH.ordinal()] >= 0 || times[Stage.SCROLL_READY.ordinal()] >= 0
          || times[Stage.SCROLL_MOTION.ordinal()] >= 0 || times[Stage.SCROLL_TARGET.ordinal()] >= 0
          || times[Stage.SHOW_REQUEST.ordinal()] >= 0 || times[Stage.SHOW_READY.ordinal()] >= 0
          || times[Stage.REVEAL_REQUEST.ordinal()] >= 0) {
        logger.log("SCROLL_PATH uptime=%d app=%s outcome=%s deferred=%d resumed=%d request=%d"
                + " accepted=%d motion=%d ready=%d search=%d target=%d composed=%d"
                + " submitted=%d heard=%d pcm_hit=%d show=%d shown=%d reveal=%d visible=%d fallback=%d focus_request=%d"
                + " retry=%d plan_start=%d plan_advance=%d plan_limit=%d row_ready=%d sound_fallback=%d",
            sample.start(), sample.app(), sample.outcome(), times[Stage.SCROLL_DEFERRED.ordinal()],
            times[Stage.SCROLL_RESUMED.ordinal()], times[Stage.SCROLL_REQUEST.ordinal()],
            times[Stage.SCROLL_ACCEPTED.ordinal()], times[Stage.SCROLL_MOTION.ordinal()],
            times[Stage.SCROLL_READY.ordinal()], times[Stage.SCROLL_SEARCH.ordinal()],
            times[Stage.SCROLL_TARGET.ordinal()], times[Stage.COMPOSED.ordinal()],
            times[Stage.SOUND_SUBMITTED.ordinal()], times[Stage.SOUND_HEARD.ordinal()], sample.pcmHit(),
            times[Stage.SHOW_REQUEST.ordinal()], times[Stage.SHOW_READY.ordinal()],
            times[Stage.REVEAL_REQUEST.ordinal()], times[Stage.REVEAL_VISIBLE.ordinal()],
            times[Stage.REVEAL_FALLBACK.ordinal()], times[Stage.FOCUS_REQUEST.ordinal()],
            times[Stage.SCROLL_RETRY.ordinal()], times[Stage.PLAN_START.ordinal()],
            times[Stage.PLAN_ADVANCE.ordinal()], times[Stage.PLAN_LIMIT.ordinal()],
            times[Stage.ROW_READY.ordinal()], times[Stage.SOUND_FALLBACK.ordinal()]);
      }
      if (times[Stage.WEB_REQUEST.ordinal()] < 0 && times[Stage.WEB_FOCUS.ordinal()] < 0) continue;
      logger.log("WEB_PATH uptime=%d outcome=%s request=%d accepted=%d rejected=%d"
              + " event=%d received=%d focus=%d state=%d interpreted=%d rule=%d"
              + " first_pcm=%d submitted=%d pcm_hit=%d rule_start=%d description=%d label=%d tree=%d heard=%d"
              + " continued=%d next_event=%d next_received=%d dispatch=%d",
          sample.start(), sample.outcome(), times[Stage.WEB_REQUEST.ordinal()],
          times[Stage.WEB_ACCEPTED.ordinal()], times[Stage.WEB_REJECTED.ordinal()],
          times[Stage.WEB_EVENT.ordinal()], times[Stage.WEB_RECEIVED.ordinal()],
          times[Stage.WEB_FOCUS.ordinal()], times[Stage.WEB_STATE.ordinal()],
          times[Stage.WEB_INTERPRETED.ordinal()], times[Stage.WEB_RULE.ordinal()],
          times[Stage.FIRST_PCM.ordinal()], times[Stage.SOUND_SUBMITTED.ordinal()], sample.pcmHit(),
          times[Stage.FOCUS_RULE_START.ordinal()], times[Stage.FOCUS_DESCRIPTION.ordinal()],
          times[Stage.FOCUS_LABEL.ordinal()], times[Stage.FOCUS_TREE.ordinal()],
          times[Stage.SOUND_HEARD.ordinal()], times[Stage.WEB_CONTINUED.ordinal()],
          times[Stage.WEB_NEXT_EVENT.ordinal()], times[Stage.WEB_NEXT_RECEIVED.ordinal()],
          times[Stage.WEB_DISPATCH.ordinal()]);
    }
    for (Sample peak : peaks) {
      if (slow.stream().noneMatch(sample -> sample.start() == peak.start())) slow.addLast(peak);
    }
    for (Sample sample : slow) {
      long[] times = sample.elapsed();
      logger.log("NAV_DELAY uptime=%d app=%s outcome=%s action=%d event=%d received=%d"
              + " matched=%d composed=%d submitted=%d heard=%d pcm_hit=%d pivot=%d order=%d"
              + " response=%d rule_start=%d description=%d label=%d tree=%d rule_end=%d"
              + " queued=%d first_pcm=%d first_sound=%d focus_request=%d"
              + " lookup=%d recovery=%d edge=%d target_search=%d page_scan=%d page_scanned=%d"
              + " page_request=%d page_visible=%d page_nodes=%d page_local=%d page_neighbor=%d"
              + " order_wait_ms=%d scroll_wait_ms=%d sound_fallback=%d retry=%d",
          sample.start(), sample.app(), sample.outcome(), times[Stage.ACTION_RESULT.ordinal()],
          sample.event(), sample.received(), sample.matched(), times[Stage.COMPOSED.ordinal()],
          times[Stage.SOUND_SUBMITTED.ordinal()], times[Stage.SOUND_HEARD.ordinal()], sample.pcmHit(),
          times[Stage.PIVOT_READY.ordinal()], times[Stage.ORDER_READY.ordinal()],
          times[Stage.RESPONSE.ordinal()], times[Stage.FOCUS_RULE_START.ordinal()],
          times[Stage.FOCUS_DESCRIPTION.ordinal()], times[Stage.FOCUS_LABEL.ordinal()],
          times[Stage.FOCUS_TREE.ordinal()], times[Stage.FOCUS_RULE_END.ordinal()],
          times[Stage.QUEUED.ordinal()], times[Stage.FIRST_PCM.ordinal()],
          times[Stage.FIRST_SOUND_PCM.ordinal()], times[Stage.FOCUS_REQUEST.ordinal()],
          times[Stage.FOCUS_LOOKUP.ordinal()], times[Stage.PIVOT_SEARCH.ordinal()],
          times[Stage.EDGE_CHECKED.ordinal()], times[Stage.TARGET_SEARCHED.ordinal()],
          times[Stage.PAGE_SCAN.ordinal()], times[Stage.PAGE_SCANNED.ordinal()],
          times[Stage.PAGE_REQUEST.ordinal()], times[Stage.PAGE_VISIBLE.ordinal()],
          sample.pageNodes(), sample.pageLocal(), times[Stage.PAGE_NEIGHBOR.ordinal()],
          sample.waitTime(Stage.ORDER_WAIT, Stage.ORDER_RESUMED),
          sample.waitTime(Stage.SCROLL_DEFERRED, Stage.SCROLL_RESUMED),
          times[Stage.SOUND_FALLBACK.ordinal()], times[Stage.SCROLL_RETRY.ordinal()]);
    }
  }

  void display(Logger logger) {
    Map<String, Statistics[]> values = new TreeMap<>();
    Map<String, Statistics[]> splitValues = new TreeMap<>();
    Map<String, long[][]> budgets = new TreeMap<>();
    List<String> rows = new ArrayList<>();
    List<Sample> samples = new ArrayList<>();
    List<Sample> peakSamples = new ArrayList<>();
    List<String> capturedStalls;
    long started;
    String pcm;
    synchronized (this) {
      pcm = "Navigation PCM hits/requests native=" + nativePcmHits + "/" + nativePcmRequests
          + " web=" + webPcmHits + "/" + webPcmRequests;
      started = sessionStarted;
      for (Trace trace : recent) samples.add(new Sample(trace));
      for (Trace trace : peaks) peakSamples.add(new Sample(trace));
      for (Map.Entry<String, Statistics[]> entry : statistics.entrySet()) {
        Statistics[] copy = new Statistics[STAGES.length];
        for (int i = 0; i < copy.length; i++) {
          if (entry.getValue()[i] != null) copy[i] = entry.getValue()[i].snapshot();
        }
        values.put(entry.getKey(), copy);
        long[][] counts = violations.getOrDefault(entry.getKey(), new long[STAGES.length][2]);
        long[][] countsCopy = new long[counts.length][2];
        for (int i = 0; i < counts.length; i++) countsCopy[i] = counts[i].clone();
        budgets.put(entry.getKey(), countsCopy);
      }
      for (Map.Entry<String, Statistics[]> entry : splitStatistics.entrySet()) {
        Statistics[] copy = new Statistics[STAGES.length];
        for (int i = 0; i < copy.length; i++) {
          if (entry.getValue()[i] != null) copy[i] = entry.getValue()[i].snapshot();
        }
        splitValues.put(entry.getKey(), copy);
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
          for (Stage stage : STAGES) {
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
      for (Stage stage : STAGES) {
        Statistics value = entry.getValue()[stage.ordinal()];
        if (value == null || value.getCount() == 0) continue;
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
        Stage.SCROLL_MOTION, Stage.SCROLL_TARGET, Stage.SCROLL_RETRY, Stage.SCROLL_SEARCH, Stage.SHOW_REQUEST,
        Stage.SCROLL_ACCEPTED, Stage.SCROLL_REJECTED, Stage.SHOW_READY,
        Stage.REVEAL_REQUEST, Stage.REVEAL_VISIBLE, Stage.REVEAL_FALLBACK, Stage.FOCUS_REQUEST,
        Stage.WEB_REQUEST, Stage.WEB_ACCEPTED, Stage.WEB_REJECTED, Stage.WEB_EVENT,
        Stage.WEB_RECEIVED, Stage.WEB_FOCUS,
        Stage.WEB_STATE, Stage.WEB_INTERPRETED, Stage.WEB_RULE,
        Stage.WEB_CONTINUED, Stage.WEB_NEXT_EVENT, Stage.WEB_NEXT_RECEIVED, Stage.WEB_DISPATCH,
        Stage.SOUND_SUBMITTED, Stage.SOUND_HEARD, Stage.SOUND_FALLBACK,
        Stage.PLAN_START, Stage.PLAN_ADVANCE, Stage.PLAN_LIMIT, Stage.ROW_READY
      };
      for (Map.Entry<String, Statistics[]> entry : splitValues.entrySet()) {
        for (Stage stage : keyStages) {
          Statistics value = entry.getValue()[stage.ordinal()];
          if (value == null || value.getCount() == 0) continue;
          logger.log("NAVIGATION_%s/%s", entry.getKey(), stage);
          Performance.displayStatistics(logger, value);
        }
      }
    }
    displayRecent(logger, samples, peakSamples, clock.getAsLong());
    if (!rows.isEmpty()) {
      logger.log("== Per-gesture latency trace (latest %d gestures) ==", rows.size());
      for (String row : rows) logger.log("%s", row);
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
    violations.clear();
    traces.clear();
    recent.clear();
    peaks.clear();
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

