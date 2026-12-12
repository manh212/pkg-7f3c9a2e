package com.google.android.accessibility.talkback.eventprocessor;

import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.Nullable;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.Performance;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

public final class EventProcessingStats {
  private static final int MAX_ROWS = 128;
  private static final Map<String, Row> rows = new LinkedHashMap<>();
  private static long startedAt = SystemClock.uptimeMillis();
  private static int maximumQueueDepth;

  private static final int MAX_SLOW_HOVERS = 24;
  private static final long SLOW_HOVER_THRESHOLD_MS = 100L;

  private static long webFocusCount;
  private static long precedingCount;
  private static long precedingMs;
  private static long precedingMaxMs;

  private static long hoverSourceCount;
  private static long hoverSourceTotalMs;
  private static long hoverSourceMaxMs;
  private static long hoverResolveCount;
  private static long hoverResolveTotalMs;
  private static long hoverResolveMaxMs;
  private static long hoverPendingFlushCount;
  private static long hoverPendingFlushTotalMs;
  private static long hoverPendingFlushMaxMs;
  private static long hoverDispatchCount;
  private static long hoverDispatchTotalMs;
  private static long hoverDispatchMaxMs;
  private static long hoverExitMismatchSkipped;
  private static long hoverQueueDroppedOverload;
  private static final ArrayDeque<String> slowHovers = new ArrayDeque<>();

  private static final class QueueSummary {
    long dequeued;
    long waitTotalMs;
    long waitMaxMs;
    long serviceMaxMs;
  }

  private static boolean hoverStatsEnabled() {
    return Performance.getInstance().getComputeStatsEnabled()
        || LatencyExperiments.Feature.DETAILED_METRICS.enabled();
  }

  private static String packageBucket(@Nullable CharSequence packageName) {
    if (packageName == null || packageName.length() == 0 || "null".contentEquals(packageName)) {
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

  public static synchronized void recordHoverTiming(
      @Nullable CharSequence packageName,
      int windowId,
      long sessionId,
      int seq,
      String phase,
      int nodeHash,
      long sourceMs,
      long resolveMs,
      long flushMs,
      long dispatchMs,
      long totalMs) {
    if (!hoverStatsEnabled()) return;
    if (sourceMs >= 0) {
      hoverSourceCount++;
      hoverSourceTotalMs += sourceMs;
      hoverSourceMaxMs = Math.max(hoverSourceMaxMs, sourceMs);
    }
    if (resolveMs >= 0) {
      hoverResolveCount++;
      hoverResolveTotalMs += resolveMs;
      hoverResolveMaxMs = Math.max(hoverResolveMaxMs, resolveMs);
    }
    if (flushMs >= 0) {
      hoverPendingFlushCount++;
      hoverPendingFlushTotalMs += flushMs;
      hoverPendingFlushMaxMs = Math.max(hoverPendingFlushMaxMs, flushMs);
    }
    if (dispatchMs >= 0) {
      hoverDispatchCount++;
      hoverDispatchTotalMs += dispatchMs;
      hoverDispatchMaxMs = Math.max(hoverDispatchMaxMs, dispatchMs);
    }
    if (totalMs >= SLOW_HOVER_THRESHOLD_MS) {
      String entry = String.format(
          Locale.ROOT,
          "uptime=%d app=%s win=%d session=%d seq=%d phase=%s node=#%08x total=%dms src=%d resolve=%d flush=%d dispatch=%d",
          SystemClock.uptimeMillis(),
          packageBucket(packageName),
          windowId,
          sessionId,
          seq,
          phase,
          nodeHash,
          totalMs,
          Math.max(0L, sourceMs),
          Math.max(0L, resolveMs),
          Math.max(0L, flushMs),
          Math.max(0L, dispatchMs));
      if (slowHovers.size() == MAX_SLOW_HOVERS) {
        slowHovers.removeFirst();
      }
      slowHovers.addLast(entry);
    }
  }

  public static synchronized void hoverExitMismatchSkipped() {
    if (hoverStatsEnabled()) {
      hoverExitMismatchSkipped++;
    }
  }

  public static synchronized void hoverQueueDroppedOverload() {
    if (hoverStatsEnabled()) {
      hoverQueueDroppedOverload++;
    }
  }

  public static synchronized void beforeWebFocus(int count, long duration) {
    if (!Performance.getInstance().getComputeStatsEnabled()) return;
    webFocusCount++;
    precedingCount += count;
    precedingMs += duration;
    precedingMaxMs = Math.max(precedingMaxMs, duration);
  }

  public static synchronized void entryWork(AccessibilityEvent event, long duration) {
    Row values = row(event);
    values.entryTotalMs += duration;
    values.entryMaxMs = Math.max(values.entryMaxMs, duration);
  }

  private static final class Row {
    long entryTotalMs;
    long entryMaxMs;
    long received;
    long deferred;
    long coalesced;
    long admitted;
    long gateWaitTotalMs;
    long gateWaitMaxMs;
    long serviceTotalMs;
    long serviceMaxMs;
    long dequeued;
    long queueWaitTotalMs;
    long queueWaitMaxMs;
    long compositorTotalMs;
    long dropped;
    long cacheOnly;
  }

  private EventProcessingStats() {}

  private static Row row(AccessibilityEvent event) {
    String key = String.valueOf(event.getPackageName()) + "/"
        + AccessibilityEvent.eventTypeToString(event.getEventType());
    if (!rows.containsKey(key) && rows.size() >= MAX_ROWS) {
      key = "other";
    }
    return rows.computeIfAbsent(key, unused -> new Row());
  }

  public static synchronized void received(AccessibilityEvent event) {
    if (Performance.getInstance().getComputeStatsEnabled()) {
      row(event).received++;
    }
  }

  public static synchronized void deferred(AccessibilityEvent event) {
    if (Performance.getInstance().getComputeStatsEnabled()) {
      row(event).deferred++;
    }
  }

  public static synchronized void coalesced(AccessibilityEvent event) {
    if (Performance.getInstance().getComputeStatsEnabled()) {
      row(event).coalesced++;
    }
  }

  public static synchronized void dropped(AccessibilityEvent event) {
    if (Performance.getInstance().getComputeStatsEnabled()) row(event).dropped++;
  }

  public static synchronized void cacheOnly(AccessibilityEvent event) {
    if (Performance.getInstance().getComputeStatsEnabled()) row(event).cacheOnly++;
  }

  public static synchronized void admitted(AccessibilityEvent event, long waitMs) {
    if (Performance.getInstance().getComputeStatsEnabled()) {
      Row values = row(event);
      values.admitted++;
      values.gateWaitTotalMs += waitMs;
      values.gateWaitMaxMs = Math.max(values.gateWaitMaxMs, waitMs);
    }
  }

  public static synchronized void handled(AccessibilityEvent event, long durationMs) {
    if (Performance.getInstance().getComputeStatsEnabled()) {
      Row values = row(event);
      values.serviceTotalMs += durationMs;
      values.serviceMaxMs = Math.max(values.serviceMaxMs, durationMs);
    }
  }

  public static synchronized void dequeued(AccessibilityEvent event, long waitMs, int depth) {
    if (Performance.getInstance().getComputeStatsEnabled()) {
      Row values = row(event);
      values.dequeued++;
      values.queueWaitTotalMs += waitMs;
      values.queueWaitMaxMs = Math.max(values.queueWaitMaxMs, waitMs);
      maximumQueueDepth = Math.max(maximumQueueDepth, depth);
    }
  }

  public static synchronized void compositorHandled(AccessibilityEvent event, long durationMs) {
    if (Performance.getInstance().getComputeStatsEnabled()) {
      row(event).compositorTotalMs += durationMs;
    }
  }

  public static synchronized void reset() {
    rows.clear();
    startedAt = SystemClock.uptimeMillis();
    webFocusCount = precedingCount = precedingMs = precedingMaxMs = 0;
    maximumQueueDepth = 0;
    hoverSourceCount = hoverSourceTotalMs = hoverSourceMaxMs = 0;
    hoverResolveCount = hoverResolveTotalMs = hoverResolveMaxMs = 0;
    hoverPendingFlushCount = hoverPendingFlushTotalMs = hoverPendingFlushMaxMs = 0;
    hoverDispatchCount = hoverDispatchTotalMs = hoverDispatchMaxMs = 0;
    hoverExitMismatchSkipped = 0;
    hoverQueueDroppedOverload = 0;
    slowHovers.clear();
  }

  public static synchronized String snapshot() {
    StringBuilder out = new StringBuilder("== Event processing ==\n");
    out.append("Interval: ").append(SystemClock.uptimeMillis() - startedAt).append(" ms\n");
    out.append("Background limit: ")
        .append("very_low".equals(ProcessorEventQueue.getProcessingLevel())
            ? "restricted subscription; passive updates only invalidate caches"
            : "off")
        .append('\n');
    out.append("Counts start at service entry; Android can still deliver suppressed events.\n");
    out.append("Admitted passes the early gate; later filters may still drop it.\n");
    out.append("Web focus count/preceding events/total ms/max ms: ")
        .append(webFocusCount).append('/').append(precedingCount).append('/')
        .append(precedingMs).append('/').append(precedingMaxMs).append('\n');
    out.append("Maximum compositor queue depth: ").append(maximumQueueDepth).append('\n');
    out.append("source/type: received deferred coalesced dropped cache_only admitted gate_wait_total/max_ms "
        + "service_total/max_ms dequeued queue_wait_total/max_ms compositor_total_ms entry_total/max_ms\n");
    for (Map.Entry<String, Row> entry : rows.entrySet()) {
      Row v = entry.getValue();
      out.append(String.format(Locale.ROOT,
          "%s: %d %d %d %d %d %d %d/%d %d/%d %d %d/%d %d %d/%d%n", entry.getKey(),
          v.received, v.deferred, v.coalesced, v.dropped, v.cacheOnly, v.admitted,
          v.gateWaitTotalMs, v.gateWaitMaxMs, v.serviceTotalMs, v.serviceMaxMs,
          v.dequeued, v.queueWaitTotalMs, v.queueWaitMaxMs, v.compositorTotalMs, v.entryTotalMs, v.entryMaxMs));
    }
    appendQueueSummary(out);
    appendTouchBreakdown(out);
    return out.append('\n').toString();
  }

  private static void appendQueueSummary(StringBuilder out) {
    Map<String, QueueSummary> hoverSummary = new TreeMap<>();
    for (Map.Entry<String, Row> entry : rows.entrySet()) {
      String key = entry.getKey();
      int slash = key.indexOf('/');
      if (slash < 0) continue;
      String pkg = key.substring(0, slash);
      String type = key.substring(slash + 1);
      if (!"TYPE_VIEW_HOVER_ENTER".equals(type) && !"TYPE_VIEW_HOVER_EXIT".equals(type)) {
        continue;
      }
      Row row = entry.getValue();
      if (row.dequeued == 0 && row.serviceMaxMs == 0) continue;
      String bucket = packageBucket(pkg);
      accumulateSummary(hoverSummary, bucket + "/" + type, row);
      accumulateSummary(hoverSummary, "ALL_WITH_GOOGLE/" + type, row);
      if (!"google".equals(bucket)) {
        accumulateSummary(hoverSummary, "ALL_WITHOUT_GOOGLE/" + type, row);
      }
    }
    if (hoverSummary.isEmpty()) return;
    out.append("== Event queue wait summary (hover, with/without Google) ==\n");
    for (Map.Entry<String, QueueSummary> entry : hoverSummary.entrySet()) {
      QueueSummary s = entry.getValue();
      long avgWait = s.dequeued > 0 ? s.waitTotalMs / s.dequeued : 0;
      out.append(String.format(Locale.ROOT,
          "%s: dequeued=%d avg_wait=%dms max_wait=%dms service_max=%dms%n",
          entry.getKey(), s.dequeued, avgWait, s.waitMaxMs, s.serviceMaxMs));
    }
  }

  private static void accumulateSummary(Map<String, QueueSummary> map, String key, Row row) {
    QueueSummary summary = map.computeIfAbsent(key, unused -> new QueueSummary());
    summary.dequeued += row.dequeued;
    summary.waitTotalMs += row.queueWaitTotalMs;
    summary.waitMaxMs = Math.max(summary.waitMaxMs, row.queueWaitMaxMs);
    summary.serviceMaxMs = Math.max(summary.serviceMaxMs, row.serviceMaxMs);
  }

  private static void appendTouchBreakdown(StringBuilder out) {
    boolean hasData = hoverSourceCount > 0 || hoverResolveCount > 0
        || hoverPendingFlushCount > 0 || hoverDispatchCount > 0
        || hoverExitMismatchSkipped > 0 || hoverQueueDroppedOverload > 0
        || !slowHovers.isEmpty();
    if (!hasData) return;
    out.append("== Touch exploration breakdown ==\n");
    out.append(String.format(Locale.ROOT,
        "hover_source: count=%d total=%dms max=%dms%n",
        hoverSourceCount, hoverSourceTotalMs, hoverSourceMaxMs));
    out.append(String.format(Locale.ROOT,
        "hover_resolve: count=%d total=%dms max=%dms%n",
        hoverResolveCount, hoverResolveTotalMs, hoverResolveMaxMs));
    out.append(String.format(Locale.ROOT,
        "hover_pending_flush: count=%d total=%dms max=%dms%n",
        hoverPendingFlushCount, hoverPendingFlushTotalMs, hoverPendingFlushMaxMs));
    out.append(String.format(Locale.ROOT,
        "hover_dispatch: count=%d total=%dms max=%dms%n",
        hoverDispatchCount, hoverDispatchTotalMs, hoverDispatchMaxMs));
    out.append(String.format(Locale.ROOT,
        "hover_exit_mismatch_skipped=%d hover_queue_dropped_overload=%d%n",
        hoverExitMismatchSkipped, hoverQueueDroppedOverload));
    if (!slowHovers.isEmpty()) {
      out.append(String.format(Locale.ROOT,
          "== Slow hover events (>= %d ms, max %d) ==%n",
          SLOW_HOVER_THRESHOLD_MS, MAX_SLOW_HOVERS));
      for (String slow : slowHovers) {
        out.append(slow).append('\n');
      }
    }
  }
}
