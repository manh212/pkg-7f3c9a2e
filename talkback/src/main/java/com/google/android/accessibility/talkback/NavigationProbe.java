package com.google.android.accessibility.talkback;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.focusmanagement.record.AccessibilityFocusActionHistory;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class NavigationProbe {
  private static final ScheduledExecutorService worker =
      Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "MeridianNavigationProbe"));
  private static final int[] CHECKS_MS = {24, 72, 156, 272};
  private static final AtomicInteger windows = new AtomicInteger();
  private static final AtomicInteger ready = new AtomicInteger();
  private static final AtomicInteger winCancelled = new AtomicInteger();
  private static final AtomicInteger winTimeout = new AtomicInteger();
  private static final AtomicInteger winNotProbing = new AtomicInteger();
  private static final AtomicInteger winConfirmRejected = new AtomicInteger();
  private static final AtomicInteger winConfirmTotalMs = new AtomicInteger();
  private static final AtomicInteger web = new AtomicInteger();
  private static final AtomicInteger warmed = new AtomicInteger();
  private static final AtomicInteger webCancelled = new AtomicInteger();
  private static final AtomicInteger webNoFocus = new AtomicInteger();
  private static final AtomicInteger webNotNew = new AtomicInteger();
  private static final AtomicInteger webSame = new AtomicInteger();
  private static final AtomicInteger webForeign = new AtomicInteger();
  private static final AtomicInteger webHidden = new AtomicInteger();
  private static final AtomicInteger webExcluded = new AtomicInteger();
  private static final AtomicInteger webUnsupported = new AtomicInteger();
  private static final int WEB_CHECK_MS = 8;
  private static final AtomicInteger webExpired = new AtomicInteger();
  private static final AtomicInteger webWarmTotalMs = new AtomicInteger();
  private static final AtomicInteger failed = new AtomicInteger();
  private final Handler main = new Handler(Looper.getMainLooper());
  private volatile int generation;
  private boolean waitingForWeb;
  private int consecutiveWinTimeouts;
  private int consecutiveUnconfirmed;
  private int lastRejectedCandidate = -1;
  private long winBackoffUntilUptime;

  static String summary() {
    return "Window probes=" + windows + " confirmed=" + ready
        + " (cancelled=" + winCancelled + " timeout=" + winTimeout
        + " not_probing=" + winNotProbing + " rejected=" + winConfirmRejected
        + " confirm_ms=" + winConfirmTotalMs + ")"
        + " web probes=" + web + " warmed=" + warmed
        + " (cancelled=" + webCancelled + " no_focus=" + webNoFocus
        + " not_new=" + webNotNew + " expired=" + webExpired
        + " same=" + webSame + " foreign=" + webForeign + " hidden=" + webHidden
        + " excluded=" + webExcluded + " unsupported=" + webUnsupported
        + " warm_ms=" + webWarmTotalMs + ")"
        + " failures=" + failed + AccessibilityFocusActionHistory.webTraceSummary();
  }

  void cancel() {
    generation++;
    waitingForWeb = false;
  }

  void focusReceived() {
    if (waitingForWeb) cancel();
  }

  static boolean current(int token, int active, long elapsed, long limit) {
    return token == active && elapsed >= 0 && elapsed < limit;
  }

  enum WebFocus { NEW, SAME, FOREIGN, HIDDEN, EXCLUDED, UNSUPPORTED }

  static WebFocus classifyWebFocus(
      AccessibilityNodeInfoCompat start, AccessibilityNodeInfoCompat node) {
    if (node == null || !node.isAccessibilityFocused() || !node.isVisibleToUser()) {
      return WebFocus.HIDDEN;
    }
    if (start.getWindowId() < 0 || start.getWindowId() != node.getWindowId()
        || TextUtils.isEmpty(start.getPackageName())
        || !TextUtils.equals(start.getPackageName(), node.getPackageName())) return WebFocus.FOREIGN;
    if (node.isPassword() || node.isEditable()
        || (Build.VERSION.SDK_INT >= 34 && node.unwrap().isAccessibilityDataSensitive())) {
      return WebFocus.EXCLUDED;
    }
    if (node.equals(start)) return WebFocus.SAME;
    return WebInterfaceUtils.supportsWebActions(node) ? WebFocus.NEW : WebFocus.UNSUPPORTED;
  }

  static boolean isNewWebFocus(AccessibilityNodeInfoCompat start, AccessibilityNodeInfoCompat node) {
    return classifyWebFocus(start, node) == WebFocus.NEW;
  }

  void web(TalkBackService service, AccessibilityNodeInfoCompat pivot) {
    cancel();
    int token = generation;
    waitingForWeb = true;
    long started = SystemClock.uptimeMillis();
    AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(pivot);
    web.incrementAndGet();
    worker.schedule(() -> {
      AccessibilityNodeInfo focus = null;
      try {
        long preElapsed = SystemClock.uptimeMillis() - started;
        if (token != generation) {
          webCancelled.incrementAndGet();
          return;
        }
        if (preElapsed < 0 || preElapsed >= 28) {
          webExpired.incrementAndGet();
          return;
        }
        focus = service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
        long postElapsed = SystemClock.uptimeMillis() - started;
        if (token != generation) {
          webCancelled.incrementAndGet();
          return;
        }
        if (focus == null) {
          webNoFocus.incrementAndGet();
          return;
        }
        if (postElapsed < 0 || postElapsed >= 35) {
          webExpired.incrementAndGet();
          return;
        }
        WebFocus result = classifyWebFocus(copy, AccessibilityNodeInfoCompat.wrap(focus));
        if (result != WebFocus.NEW) {
          switch (result) {
            case SAME -> webSame.incrementAndGet();
            case FOREIGN -> webForeign.incrementAndGet();
            case HIDDEN -> webHidden.incrementAndGet();
            case EXCLUDED -> webExcluded.incrementAndGet();
            case UNSUPPORTED -> webUnsupported.incrementAndGet();
            default -> {}
          }
          webNotNew.incrementAndGet();
          return;
        }
        if (!current(token, generation, SystemClock.uptimeMillis() - started, 35)) {
          webCancelled.incrementAndGet();
          return;
        }
        if (Build.VERSION.SDK_INT >= 33) {
          AccessibilityNodeInfo parent = focus.getParent(AccessibilityNodeInfo.FLAG_PREFETCH_ANCESTORS);
          if (parent != null) parent.recycle();
          if (focus.getChildCount() > 0 && token == generation
              && SystemClock.uptimeMillis() - started < 30) {
            AccessibilityNodeInfo child = focus.getChild(0,
                AccessibilityNodeInfo.FLAG_PREFETCH_SIBLINGS
                    | AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID);
            if (child != null) child.recycle();
          }
        }
        if (token == generation) {
          warmed.incrementAndGet();
          webWarmTotalMs.addAndGet((int) Math.max(0L, SystemClock.uptimeMillis() - started));
          if (waitingForWeb) {
            AccessibilityNodeInfoCompat readyNode = AccessibilityNodeInfoCompat.obtain(
                AccessibilityNodeInfoCompat.wrap(focus));
            main.post(() -> {
              try {
                if (token == generation && waitingForWeb) {
                  service.speakWebFocusFromProbe(readyNode, started);
                }
              } finally {
                readyNode.recycle();
              }
            });
          }
        } else {
          webCancelled.incrementAndGet();
        }
      } catch (RuntimeException unavailable) {
        failed.incrementAndGet();
      } finally {
        if (focus != null) focus.recycle();
        copy.recycle();
      }
    }, WEB_CHECK_MS, TimeUnit.MILLISECONDS);
  }

  void window(TalkBackService service, int previous, long started, EventId eventId) {
    cancel();
    if (previous < 0) return;
    if (winBackoffUntilUptime > 0L && SystemClock.uptimeMillis() < winBackoffUntilUptime) {
      return;
    }
    windows.incrementAndGet();
    lastRejectedCandidate = -1;
    check(service, previous, started, eventId, generation, 0);
  }

  private void recordWinTimeout() {
    winTimeout.incrementAndGet();
    int timeouts = ++consecutiveWinTimeouts;
    if (timeouts >= 3) {
      long backoffMs = Math.min(30_000L, 5_000L * (timeouts - 2));
      winBackoffUntilUptime = SystemClock.uptimeMillis() + backoffMs;
    }
    recordWinUnconfirmed();
  }

  private void recordWinUnconfirmed() {
    int unconfirmed = ++consecutiveUnconfirmed;
    if (ready.get() == 0 && unconfirmed >= 6) {
      long backoffMs = Math.min(120_000L, 15_000L * (unconfirmed - 5));
      long until = SystemClock.uptimeMillis() + backoffMs;
      if (until > winBackoffUntilUptime) {
        winBackoffUntilUptime = until;
      }
    }
  }

  private void check(TalkBackService service, int previous, long started, EventId eventId,
      int token, int step) {
    if (token != generation) {
      winCancelled.incrementAndGet();
      return;
    }
    if (step == CHECKS_MS.length) {
      recordWinTimeout();
      return;
    }
    long delay = Math.max(0L, started + CHECKS_MS[step] - SystemClock.uptimeMillis());
    worker.schedule(() -> {
      long workerElapsed = SystemClock.uptimeMillis() - started;
      if (token != generation) {
        winCancelled.incrementAndGet();
        return;
      }
      if (workerElapsed < 0 || workerElapsed >= 320) {
        recordWinTimeout();
        return;
      }
      int found = -1;
      AccessibilityNodeInfo root = null;
      try {
        root = service.getLauncherImportRoot();
        if (root != null && root.isVisibleToUser() && root.getWindowId() != previous
            && (root.getChildCount() > 0 || root.isFocusable())) found = root.getWindowId();
      } catch (RuntimeException unavailable) {
        failed.incrementAndGet();
      } finally {
        if (root != null) root.recycle();
      }
      final int candidate = found;
      main.post(() -> {
        long mainElapsed = SystemClock.uptimeMillis() - started;
        if (token != generation) {
          winCancelled.incrementAndGet();
          return;
        }
        if (mainElapsed < 0 || mainElapsed >= 350) {
          recordWinTimeout();
          return;
        }
        if (!service.probingWindow(previous)) {
          winNotProbing.incrementAndGet();
          recordWinUnconfirmed();
          return;
        }
        if (candidate >= 0 && candidate != lastRejectedCandidate) {
          if (service.confirmWindow(previous, candidate, started, eventId)) {
            consecutiveWinTimeouts = 0;
            consecutiveUnconfirmed = 0;
            lastRejectedCandidate = -1;
            winBackoffUntilUptime = 0L;
            ready.incrementAndGet();
            winConfirmTotalMs.addAndGet((int) Math.max(0L, SystemClock.uptimeMillis() - started));
            return;
          }
          lastRejectedCandidate = candidate;
          winConfirmRejected.incrementAndGet();
        }
        check(service, previous, started, eventId, token, step + 1);
      });
    }, delay, TimeUnit.MILLISECONDS);
  }
}
