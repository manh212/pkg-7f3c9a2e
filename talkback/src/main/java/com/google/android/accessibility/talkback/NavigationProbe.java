package com.google.android.accessibility.talkback;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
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
  private static final AtomicInteger web = new AtomicInteger();
  private static final AtomicInteger warmed = new AtomicInteger();
  private static final AtomicInteger failed = new AtomicInteger();
  private final Handler main = new Handler(Looper.getMainLooper());
  private volatile int generation;
  private boolean waitingForWeb;

  static String summary() {
    return "Window probes=" + windows + " confirmed=" + ready
        + " web probes=" + web + " warmed=" + warmed + " failures=" + failed;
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

  static boolean isNewWebFocus(AccessibilityNodeInfoCompat start, AccessibilityNodeInfoCompat node) {
    return node != null && node.isAccessibilityFocused() && node.isVisibleToUser()
        && !node.isPassword() && !node.isEditable() && !node.equals(start)
        && start.getWindowId() >= 0 && start.getWindowId() == node.getWindowId()
        && !TextUtils.isEmpty(start.getPackageName())
        && TextUtils.equals(start.getPackageName(), node.getPackageName())
        && WebInterfaceUtils.supportsWebActions(node);
  }

  void web(TalkBackService service, AccessibilityNodeInfoCompat pivot) {
    cancel();
    int token = generation;
    waitingForWeb = true;
    long started = SystemClock.uptimeMillis();
    AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(pivot);
    web.incrementAndGet();
    worker.execute(() -> {
      AccessibilityNodeInfo focus = null;
      try {
        if (!current(token, generation, SystemClock.uptimeMillis() - started, 28)) return;
        focus = service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
        if (focus == null || !current(token, generation, SystemClock.uptimeMillis() - started, 35)
            || !isNewWebFocus(copy, AccessibilityNodeInfoCompat.wrap(focus))) return;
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
        if (token == generation) warmed.incrementAndGet();
      } catch (RuntimeException unavailable) {
        failed.incrementAndGet();
      } finally {
        if (focus != null) focus.recycle();
        copy.recycle();
      }
    });
  }

  void window(TalkBackService service, int previous, long started, EventId eventId) {
    cancel();
    if (previous < 0) return;
    windows.incrementAndGet();
    check(service, previous, started, eventId, generation, 0);
  }

  private void check(TalkBackService service, int previous, long started, EventId eventId,
      int token, int step) {
    if (step == CHECKS_MS.length || token != generation) return;
    long delay = Math.max(0L, started + CHECKS_MS[step] - SystemClock.uptimeMillis());
    worker.schedule(() -> {
      if (!current(token, generation, SystemClock.uptimeMillis() - started, 320)) return;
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
        if (!current(token, generation, SystemClock.uptimeMillis() - started, 350)
            || !service.probingWindow(previous)) return;
        if (candidate >= 0 && service.confirmWindow(previous, candidate, started, eventId)) {
          ready.incrementAndGet();
          return;
        }
        check(service, previous, started, eventId, token, step + 1);
      });
    }, delay, TimeUnit.MILLISECONDS);
  }
}
