package com.google.android.accessibility.utils.traversal;

import android.os.SystemClock;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class TraversalBudget {
  private record Limit(long deadline, BooleanSupplier cancelled) {}

  private static final ThreadLocal<Limit> limit = new ThreadLocal<>();

  private TraversalBudget() {}

  public static <T> T run(long deadlineMs, Supplier<T> task) {
    return run(deadlineMs, null, task);
  }

  public static <T> T run(long deadlineMs, BooleanSupplier cancelled, Supplier<T> task) {
    Limit previous = limit.get();
    limit.set(new Limit(deadlineMs, cancelled));
    try {
      check();
      return task.get();
    } finally {
      if (previous == null) limit.remove(); else limit.set(previous);
    }
  }

  public static boolean isActive() {
    return limit.get() != null;
  }

  public static void check() {
    Limit current = limit.get();
    if (current == null) return;
    if (current.cancelled() != null && current.cancelled().getAsBoolean()) {
      throw new CancellationException("Traversal superseded");
    }
    if (SystemClock.uptimeMillis() >= current.deadline()) {
      throw new CancellationException("Traversal time budget exhausted");
    }
  }
}
