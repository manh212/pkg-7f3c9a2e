package com.google.android.accessibility.talkback;

import android.view.accessibility.AccessibilityEvent;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import org.checkerframework.checker.nullness.qual.Nullable;

public final class FocusEventSource {
  private static final ThreadLocal<FocusEventSource> current = new ThreadLocal<>();
  private final AccessibilityEvent event;
  private @Nullable AccessibilityNodeInfoCompat source;

  private FocusEventSource(AccessibilityEvent event) {
    this.event = event;
  }

  static void dispatch(AccessibilityEvent event, Runnable work) {
    FocusEventSource outer = current.get();
    FocusEventSource scope = new FocusEventSource(event);
    current.set(scope);
    try {
      work.run();
    } finally {
      if (outer == null) current.remove();
      else current.set(outer);
      if (scope.source != null) scope.source.recycle();
    }
  }

  public static @Nullable AccessibilityNodeInfoCompat read(AccessibilityEvent event) {
    FocusEventSource scope = current.get();
    if (scope == null || scope.event != event) return AccessibilityEventUtils.sourceCompat(event);
    if (scope.source == null) scope.source = AccessibilityEventUtils.sourceCompat(event);
    return scope.source == null ? null : AccessibilityNodeInfoCompat.obtain(scope.source);
  }
}
