package com.google.android.accessibility.utils.gestures;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import androidx.annotation.RequiresApi;
import com.google.android.accessibility.utils.Performance.EventId;
import java.util.Arrays;

/**
 * Recognizes a two-stroke directional gesture performed with {@code fingerCount} (3 or 4) fingers
 * moving together in {@code first} direction and then turning into {@code second} direction.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
public final class MultiFingerDirectionalGesture extends GestureMatcher {
  public static final int UP = 0;
  public static final int DOWN = 1;
  public static final int LEFT = 2;
  public static final int RIGHT = 3;

  private static final long ALL_FINGERS_DOWN_TIMEOUT_MS = 320L;
  private static final long LIFT_COMPLETE_TIMEOUT_MS = 260L;
  private static final long MAX_GESTURE_DURATION_MS = 3500L;

  private final int fingerCount;
  private final int first;
  private final int second;
  private final float minimum;
  private final float slop;
  private final Stroke[] strokes;
  private final int[] ids;
  private final float[] initialRelX;
  private final float[] initialRelY;
  private final float[] curX;
  private final float[] curY;
  private int trackedCount;
  private long startedAt;
  private long liftedAt;
  private boolean allFingersDown;
  private boolean lifting;
  private float initialSpread;

  public MultiFingerDirectionalGesture(
      Context context,
      int fingerCount,
      int id,
      int first,
      int second,
      StateChangeListener listener,
      AnalyticsEventLogger logger) {
    super(id, new Handler(context.getMainLooper()), listener, logger);
    if (fingerCount < 2) {
      throw new IllegalArgumentException("fingerCount must be >= 2");
    }
    this.fingerCount = fingerCount;
    this.first = first;
    this.second = second;
    minimum =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_MM, 6f, context.getResources().getDisplayMetrics());
    slop = Math.max(ViewConfiguration.get(context).getScaledTouchSlop(), minimum / 4f);
    strokes = new Stroke[fingerCount];
    for (int i = 0; i < fingerCount; i++) {
      strokes[i] = new Stroke();
    }
    ids = new int[fingerCount];
    initialRelX = new float[fingerCount];
    initialRelY = new float[fingerCount];
    curX = new float[fingerCount];
    curY = new float[fingerCount];
    clear();
  }

  @Override
  public void clear() {
    Arrays.fill(ids, -1);
    trackedCount = 0;
    allFingersDown = false;
    lifting = false;
    startedAt = 0L;
    liftedAt = 0L;
    initialSpread = 0f;
    super.clear();
  }

  @Override
  protected void onDown(EventId eventId, MotionEvent event) {
    if (event.getPointerCount() != 1 || trackedCount != 0) {
      cancelGesture(event);
      return;
    }
    ids[0] = event.getPointerId(0);
    trackedCount = 1;
    startedAt = event.getEventTime();
    strokes[0].reset(event.getX(), event.getY());
  }

  @Override
  protected void onPointerDown(EventId eventId, MotionEvent event) {
    if (allFingersDown
        || lifting
        || event.getPointerCount() > fingerCount
        || trackedCount == 0
        || event.getEventTime() - startedAt > ALL_FINGERS_DOWN_TIMEOUT_MS) {
      cancelGesture(event);
      return;
    }
    int addedIndex = event.getActionIndex();
    int addedId = event.getPointerId(addedIndex);
    for (int i = 0; i < trackedCount; i++) {
      if (ids[i] == addedId) {
        cancelGesture(event);
        return;
      }
      int idx = event.findPointerIndex(ids[i]);
      if (idx < 0
          || Math.hypot(event.getX(idx) - strokes[i].startX, event.getY(idx) - strokes[i].startY)
              > slop * 2.5f) {
        cancelGesture(event);
        return;
      }
    }
    ids[trackedCount] = addedId;
    strokes[trackedCount].reset(event.getX(addedIndex), event.getY(addedIndex));
    trackedCount++;

    if (trackedCount == fingerCount) {
      float cx = 0f;
      float cy = 0f;
      for (int i = 0; i < fingerCount; i++) {
        int idx = event.findPointerIndex(ids[i]);
        if (idx < 0) {
          cancelGesture(event);
          return;
        }
        curX[i] = event.getX(idx);
        curY[i] = event.getY(idx);
        strokes[i].reset(curX[i], curY[i]);
        cx += curX[i];
        cy += curY[i];
      }
      cx /= fingerCount;
      cy /= fingerCount;
      float spreadSum = 0f;
      for (int i = 0; i < fingerCount; i++) {
        initialRelX[i] = curX[i] - cx;
        initialRelY[i] = curY[i] - cy;
        spreadSum += (float) Math.hypot(initialRelX[i], initialRelY[i]);
      }
      initialSpread = spreadSum / fingerCount;
      allFingersDown = true;
    }
  }

  @Override
  protected void onMove(EventId eventId, MotionEvent event) {
    if (event.getEventTime() - startedAt > MAX_GESTURE_DURATION_MS
        || event.getPointerCount() > fingerCount) {
      cancelGesture(event);
      return;
    }
    if (!allFingersDown) {
      for (int i = 0; i < trackedCount; i++) {
        int idx = event.findPointerIndex(ids[i]);
        if (idx < 0
            || Math.hypot(event.getX(idx) - strokes[i].startX, event.getY(idx) - strokes[i].startY)
                > slop * 2.5f) {
          cancelGesture(event);
          return;
        }
      }
      return;
    }
    if (lifting) {
      return;
    }
    int[] indices = new int[fingerCount];
    for (int i = 0; i < fingerCount; i++) {
      indices[i] = event.findPointerIndex(ids[i]);
      if (indices[i] < 0) {
        cancelGesture(event);
        return;
      }
    }
    int historySize = event.getHistorySize();
    for (int h = 0; h < historySize; h++) {
      for (int i = 0; i < fingerCount; i++) {
        curX[i] = event.getHistoricalX(indices[i], h);
        curY[i] = event.getHistoricalY(indices[i], h);
      }
      if (!coherent() || !updateAll()) {
        cancelGesture(event);
        return;
      }
    }
    for (int i = 0; i < fingerCount; i++) {
      curX[i] = event.getX(indices[i]);
      curY[i] = event.getY(indices[i]);
    }
    if (!coherent() || !updateAll()) {
      cancelGesture(event);
      return;
    }
    if (getState() == STATE_CLEAR && allStarted()) {
      startGesture(event);
    }
  }

  @Override
  protected void onPointerUp(EventId eventId, MotionEvent event) {
    if (!allFingersDown) {
      cancelGesture(event);
      return;
    }
    if (!lifting) {
      if (event.getPointerCount() != fingerCount) {
        cancelGesture(event);
        return;
      }
      onMove(eventId, event);
      if (getState() == STATE_GESTURE_CANCELED) {
        return;
      }
      for (int i = 0; i < fingerCount; i++) {
        if (!strokes[i].complete()) {
          cancelGesture(event);
          return;
        }
      }
      lifting = true;
      liftedAt = event.getEventTime();
      return;
    }
    if (event.getEventTime() - liftedAt > LIFT_COMPLETE_TIMEOUT_MS) {
      cancelGesture(event);
    }
  }

  @Override
  protected void onUp(EventId eventId, MotionEvent event) {
    if (!allFingersDown
        || !lifting
        || event.getEventTime() - liftedAt > LIFT_COMPLETE_TIMEOUT_MS
        || event.getEventTime() - startedAt > MAX_GESTURE_DURATION_MS) {
      cancelGesture(event);
      return;
    }
    completeGesture(eventId, event);
  }

  private boolean updateAll() {
    for (int i = 0; i < fingerCount; i++) {
      if (!strokes[i].move(curX[i], curY[i])) {
        return false;
      }
    }
    return true;
  }

  private boolean allStarted() {
    for (int i = 0; i < fingerCount; i++) {
      if (strokes[i].phase <= 0) {
        return false;
      }
    }
    return true;
  }

  private boolean coherent() {
    float cx = 0f;
    float cy = 0f;
    for (int i = 0; i < fingerCount; i++) {
      cx += curX[i];
      cy += curY[i];
    }
    cx /= fingerCount;
    cy /= fingerCount;
    float spreadSum = 0f;
    for (int i = 0; i < fingerCount; i++) {
      spreadSum += (float) Math.hypot(curX[i] - cx, curY[i] - cy);
    }
    float currentSpread = spreadSum / fingerCount;
    float maxDelta = Math.max(minimum * 1.5f, initialSpread * 0.65f);
    return Math.abs(currentSpread - initialSpread) <= maxDelta;
  }

  private static float along(float dx, float dy, int direction) {
    return switch (direction) {
      case UP -> -dy;
      case DOWN -> dy;
      case LEFT -> -dx;
      default -> dx;
    };
  }

  private static float across(float dx, float dy, int direction) {
    return direction == UP || direction == DOWN ? Math.abs(dx) : Math.abs(dy);
  }

  private final class Stroke {
    float startX, startY, pivotX, pivotY, endX, endY;
    int phase;

    void reset(float x, float y) {
      startX = pivotX = endX = x;
      startY = pivotY = endY = y;
      phase = 0;
    }

    boolean move(float x, float y) {
      endX = x;
      endY = y;
      if (phase == 0) {
        float progress = along(x - startX, y - startY, first);
        if (progress < -slop
            || across(x - startX, y - startY, first) > Math.max(slop * 1.2f, progress * 0.6f)) {
          return false;
        }
        if (progress >= minimum) {
          phase = 1;
          pivotX = x;
          pivotY = y;
        }
        return true;
      }
      float dx = x - pivotX;
      float dy = y - pivotY;
      if (phase == 1) {
        float forward = along(dx, dy, first);
        if (forward > 0 && across(dx, dy, first) < Math.max(slop * 1.2f, forward * 0.6f)) {
          pivotX = x;
          pivotY = y;
          return true;
        }
        float turn = along(dx, dy, second);
        if (turn >= slop && across(dx, dy, second) <= Math.max(slop * 1.2f, turn * 0.6f)) {
          phase = 2;
        } else if (Math.hypot(dx, dy) > slop * 2.5f) {
          return false;
        }
        return true;
      }
      float progress = along(dx, dy, second);
      return progress >= -slop && across(dx, dy, second) <= Math.max(slop * 1.2f, progress * 0.6f);
    }

    boolean complete() {
      return phase == 2 && along(endX - pivotX, endY - pivotY, second) >= minimum;
    }
  }

  @Override
  protected String getGestureName() {
    return "MultiFingerDirectionalGesture:" + fingerCount + ":" + first + ":" + second;
  }
}
