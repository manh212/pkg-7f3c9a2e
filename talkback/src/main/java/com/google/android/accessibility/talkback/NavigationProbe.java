package com.google.android.accessibility.talkback;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.interpreters.AccessibilityFocusInterpreter.WebProbeResult;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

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
  private static final int WEB_RETRY_MS = 8;
  private static final AtomicInteger retries = new AtomicInteger();
  private static final AtomicInteger ineligible = new AtomicInteger();
  private static final AtomicInteger superseded = new AtomicInteger();
  private static final AtomicInteger tooLate = new AtomicInteger();
  private static final AtomicIntegerArray outcomes = new AtomicIntegerArray(WebProbeResult.values().length);
  private static final AtomicInteger webExpired = new AtomicInteger();
  private static final AtomicInteger webWarmTotalMs = new AtomicInteger();
  private static final AtomicInteger failed = new AtomicInteger();
  private final Handler main = new Handler(Looper.getMainLooper());
  private volatile int generation;
  private boolean waitingForWeb;
  private long webActionTime;

  static String summary() {
    StringBuilder results = new StringBuilder();
    for (WebProbeResult result : WebProbeResult.values()) {
      int count = outcomes.get(result.ordinal());
      if (count != 0) results.append(' ').append(result).append('=').append(count);
    }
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
        + " failures=" + failed + " retry=" + retries + " ineligible=" + ineligible
        + " superseded=" + superseded + " late=" + tooLate + results;
  }

  void cancel() {
    generation++;
    waitingForWeb = false;
  }

  void focusReceived(long eventTime) {
    if (waitingForWeb && (eventTime <= 0 || eventTime >= webActionTime)) cancel();
  }

  static boolean canUseWebResult(int token, int active, long started, long observed, long now) {
    return current(token, active, now - started, 35) && observed >= started
        && now >= observed && now - observed <= 8;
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

  void web(TalkBackService service, AccessibilityNodeInfoCompat pivot, EventId eventId,
      long actionTime) {
    cancel();
    int token = generation;
    waitingForWeb = true;
    webActionTime = actionTime;
    web.incrementAndGet();
    scheduleWebCheck(service, pivot, eventId, actionTime, token, SystemClock.uptimeMillis(), 0);
  }

  static long webRetryDelay(boolean first, boolean unchanged, long elapsed) {
    return first && unchanged && elapsed >= 0 && elapsed < WEB_RETRY_MS
        ? WEB_RETRY_MS - elapsed : 0;
  }

  private void scheduleWebCheck(TalkBackService service, AccessibilityNodeInfoCompat pivot,
      EventId eventId, long actionTime, int token, long started, long delay) {
    AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(pivot);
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
        long retry = webRetryDelay(delay == 0, focus == null || copy.unwrap().equals(focus), postElapsed);
        if (retry > 0) {
          retries.incrementAndGet();
          scheduleWebCheck(service, copy, eventId, actionTime, token, started, retry);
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
        AccessibilityNodeInfoCompat observed = AccessibilityNodeInfoCompat.wrap(focus);
        WebFocus result = classifyWebFocus(copy, observed);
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
        if (eventId != null && observed.getChildCount() == 0 && observed.isEnabled()) {
          AccessibilityNodeInfoCompat snapshot = AccessibilityNodeInfoCompat.obtain(observed);
          long foundAt = started + postElapsed;
          main.post(() -> {
            try {
              if (!waitingForWeb || token != generation) {
                superseded.incrementAndGet();
              } else if (!canUseWebResult(token, generation, started, foundAt,
                  SystemClock.uptimeMillis())) {
                tooLate.incrementAndGet();
              } else {
                WebProbeResult resultOnMain = service.onProbedWebFocus(snapshot, eventId, actionTime);
                outcomes.incrementAndGet(resultOnMain.ordinal());
              }
            } catch (RuntimeException unavailable) {
              failed.incrementAndGet();
            } finally {
              snapshot.recycle();
            }
          });
        } else {
          ineligible.incrementAndGet();
        }
        if (Build.VERSION.SDK_INT >= 33 && token == generation) {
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
        } else {
          webCancelled.incrementAndGet();
        }
      } catch (RuntimeException unavailable) {
        failed.incrementAndGet();
      } finally {
        if (focus != null) focus.recycle();
        copy.recycle();
      }
    }, delay, TimeUnit.MILLISECONDS);
  }

  void window(TalkBackService service, int previous, long started, EventId eventId) {
    cancel();
    if (previous < 0) return;
    windows.incrementAndGet();
    check(service, previous, started, eventId, generation, 0);
  }

  private void check(TalkBackService service, int previous, long started, EventId eventId,
      int token, int step) {
    if (token != generation) {
      winCancelled.incrementAndGet();
      return;
    }
    if (step == CHECKS_MS.length) {
      winTimeout.incrementAndGet();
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
        winTimeout.incrementAndGet();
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
          winTimeout.incrementAndGet();
          return;
        }
        if (!service.probingWindow(previous)) {
          winNotProbing.incrementAndGet();
          return;
        }
        if (candidate >= 0) {
          if (service.confirmWindow(previous, candidate, started, eventId)) {
            ready.incrementAndGet();
            winConfirmTotalMs.addAndGet((int) Math.max(0L, SystemClock.uptimeMillis() - started));
            return;
          }
          winConfirmRejected.incrementAndGet();
        }
        check(service, previous, started, eventId, token, step + 1);
      });
    }, delay, TimeUnit.MILLISECONDS);
  }
}
