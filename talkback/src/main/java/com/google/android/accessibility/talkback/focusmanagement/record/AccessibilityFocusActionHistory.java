/*
 * Copyright (C) 2017 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.focusmanagement.record;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.VisibleForTesting;
import androidx.collection.LruCache;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.FocusEventSource;
import com.google.android.accessibility.talkback.focusmanagement.action.NavigationAction;
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenState;
import com.google.android.accessibility.talkback.focusmanagement.memory.FocusRestoreCoordinator;
import com.google.android.accessibility.talkback.focusmanagement.memory.FocusTargetFingerprint;
import com.google.android.accessibility.talkback.focusmanagement.memory.ScreenFocusMemoryStore;
import com.google.android.accessibility.talkback.focusmanagement.memory.SemanticScreenKey;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.AccessibilityWindowInfoUtils;
import com.google.android.accessibility.utils.FocusFinder;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.PackageManagerUtils;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.auto.value.AutoValue;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * A data structure to cache and query history of accessibility focus action.
 *
 * <p>Accessibility service performs {@link AccessibilityNodeInfoCompat#ACTION_ACCESSIBILITY_FOCUS}
 * on nodes via framework, and receives the result {@link
 * AccessibilityEvent#TYPE_VIEW_ACCESSIBILITY_FOCUSED} event from framework. These two processes are
 * asynchronous. Sometimes we need the information of source action when generating feedback for the
 * result event. This class is used to fill in the gap between actions and events.
 *
 * <p><strong>Usage:</strong>The service should call {@link
 * #onAccessibilityFocusAction(AccessibilityNodeInfoCompat, FocusActionInfo, long, ScreenState)}
 * every time when successfully performing focus action, and query action information with {@link
 * #matchFocusActionRecordFromEvent(AccessibilityEvent)}, {@link
 * #getLastFocusActionRecordInWindow(int, CharSequence)} and {@link
 * #getLastEditableFocusActionRecord()}.
 */
public final class AccessibilityFocusActionHistory {
  private static final String TAG = "AccessibilityFocusActionHistory";

  //////////////////////////////////////////////////////////////////////////////////////////
  // Restricted read-only interface, for use in actor-state pass-back to interpreters

  /** Read-only limited interface. */
  public class Reader {

    public ScreenFocusMemoryStore getMemoryStore() {
      return AccessibilityFocusActionHistory.this.getMemoryStore();
    }

    public FocusRestoreCoordinator getRestoreCoordinator() {
      return AccessibilityFocusActionHistory.this.getRestoreCoordinator();
    }

    public boolean isEventFromFocusManagement(AccessibilityEvent event) {
      return matchFocusActionRecordFromEvent(event) != null;
    }

    public @Nullable FocusActionInfo getFocusActionInfoFromEvent(AccessibilityEvent event) {
      FocusActionRecord record = matchFocusActionRecordFromEvent(event);
      return (record == null) ? null : record.getExtraInfo();
    }

    public @Nullable FocusActionInfo getFocusActionInfoFromEvent(
        AccessibilityEvent event, @Nullable AccessibilityNodeInfoCompat source) {
      FocusActionRecord record =
          AccessibilityFocusActionHistory.this.matchFocusActionRecordFromEvent(event, source);
      return record == null ? null : record.getExtraInfo();
    }

    public FocusActionRecord matchFocusActionRecordFromEvent(AccessibilityEvent event) {
      return AccessibilityFocusActionHistory.this.matchFocusActionRecordFromEvent(event);
    }

    public @Nullable FocusActionRecord webReadingPosition(int window, long now) {
      return AccessibilityFocusActionHistory.this.webReadingPosition(window, now);
    }

    public @Nullable AccessibilityNodeInfoCompat recoverWebDrift(
        AccessibilityNodeInfoCompat current, long now, long transitionStart) {
      if (current == null || current.isEditable() || current.getUniqueId() == null
          || !WebInterfaceUtils.supportsWebActions(current)
          || WebInterfaceUtils.isWebDocumentRoot(current)) return null;
      FocusActionRecord position = webReadingPosition(current.getWindowId(), now);
      if (position == null || position.getActionTime() < transitionStart
          || FocusActionRecord.sameWebNode(position.getFocusedNode(), current)
          || !TextUtils.equals(position.getFocusedNode().getPackageName(), current.getPackageName())
          || newWebTargetPending(current, now)) return null;
      boolean known = earlierWebItems.contains(current.getUniqueId())
          || laterWebItems.contains(current.getUniqueId());
      if (!known && (now - position.getActionTime() > 2000L
          || !position.isOppositeWebTarget(current, WebInterfaceUtils.DIRECTION_FORWARD, true))) {
        return null;
      }
      return position.recoverFromWebItem(current);
    }

    private boolean newWebTargetPending(AccessibilityNodeInfoCompat current, long now) {
      Iterator<WebMove> moves = pendingWebMoves.descendingIterator();
      while (moves.hasNext()) {
        WebMove move = moves.next();
        if (matchesWebMove(move, current, now)) {
          return !move.expectsWebElement() || isExpectedWebTarget(move, current);
        }
      }
      return false;
    }

    public long pendingWebMoveTime(int window, long eventTime) {
      Iterator<WebMove> moves = pendingWebMoves.descendingIterator();
      while (moves.hasNext()) {
        WebMove move = moves.next();
        long elapsed = eventTime - move.time();
        if (move.window() == window && elapsed >= 0 && elapsed < WEB_TIMEOUT_TOLERANCE_MS) {
          return move.time();
        }
      }
      return -1;
    }

    public AccessibilityNodeInfoCompat webStart(
        AccessibilityNodeInfoCompat requested, NavigationAction action, long now) {
      if (requested == null || !WebInterfaceUtils.isWebDocumentRoot(requested)
          || action == null || action.actionType != NavigationAction.DIRECTIONAL_NAVIGATION) {
        return requested;
      }
      AccessibilityNodeInfoCompat anchor = recoverWebRoot(requested, now);
      if (anchor == null) {
        traceWeb("enter-root", requested, action, now);
        return requested;
      }
      traceWeb("redirect-root", anchor, action, now);
      return anchor;
    }

    public void traceRootEvent(AccessibilityNodeInfoCompat root, long time, int source) {
      traceWeb("root-event-" + source, root, null, time);
    }

    public void traceWebFocusChange(AccessibilityNodeInfoCompat current, long time, boolean repair) {
      traceWeb(repair ? "restore" : "changed", current, null, time);
    }

    public void onWebActivation(int window, long time) {
      discardWebPosition(window, time);
    }

    public void onManualWebScroll(int window, long time) {
      discardWebPosition(window, time);
    }

    public boolean isUnconfirmedWebRootEvent(
        AccessibilityEvent event, @Nullable AccessibilityNodeInfoCompat node) {
      return AccessibilityFocusActionHistory.this.isUnconfirmedWebRootEvent(event, node);
    }

    public @Nullable FocusActionRecord getLastFocusActionRecordInWindow(
        WindowIdentifier windowIdentifier) {
      return AccessibilityFocusActionHistory.this.getLastFocusActionRecordInWindow(
          windowIdentifier);
    }

    public @Nullable FocusActionRecord getLastFocusActionRecordInWindow(int windowId) {
      return AccessibilityFocusActionHistory.this.getLastFocusActionRecordInWindow(windowId);
    }

    public @Nullable FocusActionRecord getLastEditableFocusActionRecord() {
      return AccessibilityFocusActionHistory.this.getLastEditableFocusActionRecord();
    }

    /**
     * Returns {@link FocusActionRecord#getFocusableNodeFromFocusRecord}, or null without a search
     * if the record's node was not found in the window of {@code root} since {@link
     * AccessibilityFocusActionHistory#startRefocus}. The search has a time limit only between
     * {@link AccessibilityFocusActionHistory#startRefocus} and {@link
     * AccessibilityFocusActionHistory#endRefocus}.
     */
    public @Nullable AccessibilityNodeInfoCompat getFocusableNodeFromFocusRecord(
        @Nullable AccessibilityNodeInfoCompat root,
        @NonNull FocusFinder focusFinder,
        @NonNull FocusActionRecord record) {
      return AccessibilityFocusActionHistory.this.getFocusableNodeFromFocusRecord(
          root, focusFinder, record);
    }

    public @Nullable FocusActionRecord getLastFocusActionRecord() {
      return AccessibilityFocusActionHistory.this.getLastFocusActionRecord();
    }

    public @Nullable FocusActionRecord getLatestFocusActionRecordIncludingPending() {
      return AccessibilityFocusActionHistory.this.getLatestFocusActionRecordIncludingPending();
    }

    public @Nullable NodePathDescription getLastFocusAncestorIdentityPath() {
      return AccessibilityFocusActionHistory.this.getLastFocusAncestorIdentityPath();
    }

    public boolean lastAccessibilityFocusedNodeEquals(AccessibilityNodeInfoCompat targetNode) {
      return AccessibilityFocusActionHistory.this.lastAccessibilityFocusedNodeEquals(targetNode);
    }

    public boolean focusOnTalkBackUiBeforeWindowTransition() {
      return AccessibilityFocusActionHistory.this.focusOnTalkBackUiBeforeWindowTransition();
    }
  }

  /** Restricted-access interface for reading focus state. */
  public final Reader reader = new Reader();

  //////////////////////////////////////////////////////////////////////////////////////////
  // Constants

  /** Maximum size of {@link #windowIdentifierToFocusActionRecordMap} */
  @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
  static final int MAXIMUM_WINDOW_MAP_SIZE = 40;

  /** Maximum size of {@link #focusActionRecordList} */
  @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
  static final int MAXIMUM_RECORD_QUEUE_SIZE = 5;

  /**
   * Maximum difference between action time and event time within which we think the event might
   * result from the action.
   */
  @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
  static final int TIMEOUT_TOLERANCE_MS = 300;

  /**
   * Maximum difference between action time and event time within which we think the event might
   * result from the action.
   *
   * <p>It needs more time for webview to focus on the new element.
   */
  static final int WEB_TIMEOUT_TOLERANCE_MS = 800;

  /**
   * Maximum difference between action time and event time on TV, within which we think the event
   * might result from the action.
   *
   * <p>On TV, specially Sony TV, the customized ATV contains rich animiation on FOCUS action. Thus
   * it needs more tolerance than others platform.
   */
  @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
  static final int TV_TIMEOUT_TOLERANCE_MS = 400;

  //////////////////////////////////////////////////////////////////////////////////////////
  // Member variables

  private final ScreenFocusMemoryStore memoryStore = new ScreenFocusMemoryStore();
  private final FocusRestoreCoordinator restoreCoordinator =
      new FocusRestoreCoordinator(memoryStore);

  public ScreenFocusMemoryStore getMemoryStore() {
    return memoryStore;
  }

  public FocusRestoreCoordinator getRestoreCoordinator() {
    return restoreCoordinator;
  }

  /**
   * A queue of {@link FocusActionRecord} with maximum size of {@link #MAXIMUM_RECORD_QUEUE_SIZE}.
   * The earliest record will be dropped when the queue grows up to its maximum size.
   */
  private final Deque<FocusActionRecord> focusActionRecordList;
  private final Deque<FocusActionRecord> pendingImmediateFocusRecords =
      new java.util.ArrayDeque<>();

  /**
   * Keeps the last focus action record in each window. Map from window ID and title pair to {@link
   * FocusActionRecord} in each window with maximum size of {@link #MAXIMUM_WINDOW_MAP_SIZE}. The
   * eldest-accessed record will be removed when the map grows up to its maximum size.
   */
  private final LruCache<WindowIdentifier, FocusActionRecord>
      windowIdentifierToFocusActionRecordMap;

  /** The last {@link FocusActionRecord} on an editable node. */
  private @Nullable FocusActionRecord lastEditableFocusActionRecord;

  private @Nullable AccessibilityNodeInfoCompat cachedNodeToRestoreFocus;

  private record WebMove(FocusActionInfo info, long time, @Nullable ScreenState screen,
      @Nullable EventId origin, int window, @Nullable String app, boolean expectsWebElement,
      @Nullable AccessibilityNodeInfoCompat start) {}

  private static final Deque<String> webTrace = new ArrayDeque<>();

  public static String webTraceSummary() {
    synchronized (webTrace) {
      if (!LogUtils.isEnabled() || webTrace.isEmpty()) return "";
      return "\n" + String.join("\n", webTrace);
    }
  }

  private static void traceWeb(String stage, AccessibilityNodeInfoCompat node,
      @Nullable NavigationAction action, long time) {
    if (!LogUtils.isEnabled() || node.isPassword() || node.isEditable()) return;
    String line = "WEB_FOCUS " + stage + " time=" + time + " window=" + node.getWindowId()
        + " node=" + node.hashCode() + " root=" + WebInterfaceUtils.isWebDocumentRoot(node)
        + (action == null ? "" : " direction=" + action.searchDirection + " target=" + action.targetType);
    synchronized (webTrace) {
      if (line.equals(webTrace.peekLast())) return;
      if (webTrace.size() >= 96) webTrace.removeFirst();
      webTrace.addLast(line);
    }
  }

  private final Context context;
  private final Deque<String> earlierWebItems = new ArrayDeque<>();
  private final Deque<String> laterWebItems = new ArrayDeque<>();
  private @Nullable FocusActionRecord readingPosition;

  private void clearWebOrder() {
    earlierWebItems.clear();
    laterWebItems.clear();
  }

  private boolean continuesReading(WebMove move) {
    FocusActionRecord position = readingPosition;
    if (position == null || move.start() == null || move.start().getUniqueId() == null
        || move.time() < position.getActionTime()
        || move.time() - position.getActionTime() >= 10_000L
        || (move.screen() != null
            && position.getActionTime() < move.screen().getScreenTransitionStartTime())) return false;
    return FocusActionRecord.sameWebNode(position.getFocusedNode(), move.start());
  }

  private int webDirection(WebMove move) {
    return WebInterfaceUtils.searchDirectionToWebNavigationDirection(
        context, move.info().navigationAction.searchDirection);
  }

  private void advanceWebOrder(WebMove move, AccessibilityNodeInfoCompat node) {
    if (!continuesReading(move)) clearWebOrder();
    if (!move.expectsWebElement() || move.start() == null
        || move.start().getUniqueId() == null || node.getUniqueId() == null
        || WebInterfaceUtils.isWebDocumentRoot(move.start()) || webDirection(move) == 0) {
      clearWebOrder();
      return;
    }
    boolean forward = webDirection(move) == WebInterfaceUtils.DIRECTION_FORWARD;
    Deque<String> behind = forward ? earlierWebItems : laterWebItems;
    Deque<String> ahead = forward ? laterWebItems : earlierWebItems;
    if (ahead.contains(node.getUniqueId())) {
      while (!ahead.isEmpty()) {
        String crossed = ahead.removeLast();
        if (crossed.equals(node.getUniqueId())) break;
      }
    } else {
      ahead.clear();
    }
    behind.addLast(move.start().getUniqueId());
    if (behind.size() > 96) behind.removeFirst();
  }

  private boolean contradictsWebMove(WebMove move, AccessibilityNodeInfoCompat node) {
    if (!continuesReading(move) || node.getUniqueId() == null || node.isEditable()) return false;
    int direction = webDirection(move);
    if (direction == 0) return false;
    Deque<String> behind = direction > 0 ? earlierWebItems : laterWebItems;
    if (behind.contains(node.getUniqueId())) return true;
    return readingPosition.isOppositeWebTarget(node, direction, false);
  }

  public @Nullable AccessibilityNodeInfoCompat recoverWebRoot(
      AccessibilityNodeInfoCompat root, long now) {
    if (!WebInterfaceUtils.isWebDocumentRoot(root)) return null;
    FocusActionRecord position = webReadingPosition(root.getWindowId(), now);
    if (position == null || !TextUtils.equals(
        position.getFocusedNode().getPackageName(), root.getPackageName())) return null;
    AccessibilityNodeInfoCompat anchor = position.getSurvivingWebPivot(root);
    if (anchor == null) anchor = position.liveWebItemInRoot(root);
    if (anchor == null) traceWeb("anchor-unavailable", position.getFocusedNode(), null, now);
    return anchor;
  }

  public static boolean automaticWebRoot(AccessibilityNodeInfoCompat node, FocusActionInfo info) {
    return (info.sourceAction == FocusActionInfo.ENSURE_ON_SCREEN
        || info.sourceAction == FocusActionInfo.SCREEN_STATE_CHANGE
        || info.sourceAction == FocusActionInfo.FOCUS_SYNCHRONIZATION
        || info.sourceAction == FocusActionInfo.MANUAL_SCROLL)
        && WebInterfaceUtils.isWebDocumentRoot(node);
  }

  private long lastPositionChange = -1;

  private void rememberReadingPosition(FocusActionRecord record) {
    long time = record.getActionTime();
    if (time < lastPositionChange) return;
    AccessibilityNodeInfoCompat node = record.getFocusedNode();
    FocusActionInfo info = record.getExtraInfo();
    if (info.isSourceEnsureOnScreen() && readingPosition != null
        && readingPosition.getFocusedNode().getWindowId() == node.getWindowId()) return;
    if (readingPosition != null && automaticWebRoot(node, info)
        && readingPosition.getFocusedNode().getWindowId() == node.getWindowId()
        && TextUtils.equals(readingPosition.getFocusedNode().getPackageName(), node.getPackageName())) {
      traceWeb("automatic-root-" + info.sourceAction, node, null, time);
      return;
    }
    lastPositionChange = time;
    readingPosition = info.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION
        && info.navigationAction != null
        && info.navigationAction.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
        && WebInterfaceUtils.supportsWebActions(node)
        && !WebInterfaceUtils.isWebDocumentRoot(node) && !node.isEditable() ? record : null;
    if (readingPosition == null) {
      if (WebInterfaceUtils.isWebDocumentRoot(node)) {
        traceWeb("reset-" + info.sourceAction, node, info.navigationAction, time);
      }
      clearWebOrder();
    }
  }

  private void discardWebPosition(int window, long time) {
    pendingWebMoves.removeIf(move -> move.window() == window && move.time() <= time);
    if (readingPosition != null && readingPosition.getFocusedNode().getWindowId() == window
        && readingPosition.getActionTime() <= time) {
      traceWeb("manual-reset", readingPosition.getFocusedNode(), null, time);
      readingPosition = null;
      clearWebOrder();
      lastPositionChange = Math.max(lastPositionChange, time + 1);
    }
  }

  public @Nullable FocusActionRecord webReadingPosition(int window, long now) {
    FocusActionRecord record = readingPosition;
    if (record == null || record.getFocusedNode().getWindowId() != window) return null;
    long age = now - record.getActionTime();
    return age >= 0 && age < 10_000L ? record : null;
  }

  private final Handler historyHandler = new Handler(Looper.getMainLooper());
  private volatile long historyGeneration;
  private final Deque<WebMove> pendingWebMoves = new ArrayDeque<>();
  private boolean focusOnTalkBackUiBeforeWindowTransition = false;

  private int refocusDepth = 0;

  private @Nullable FocusActionRecord recordNotFound;

  private int windowIdNotFound;

  /** The window (id, title, pane) of the last focus action recorded, or null if none. */
  private @Nullable WindowIdentifier lastRecordWindowIdentifier;

  //////////////////////////////////////////////////////////////////////////////////////////
  // Construction

  public AccessibilityFocusActionHistory(Context context) {
    this.context = context;
    focusActionRecordList = new ArrayDeque<>();
    windowIdentifierToFocusActionRecordMap = new LruCache<>(MAXIMUM_WINDOW_MAP_SIZE);
  }

  //////////////////////////////////////////////////////////////////////////////////////////
  // Methods

  /**
   * Registers the action information. Called immediately after an accessibility focus action is
   * performed.
   *
   * @param node Node being accessibility focused.
   * @param extraData Extra information of the action.
   * @param actionTime {@link SystemClock#uptimeMillis()} right before performing focus action.
   * @param currentScreenState Current {@link ScreenState}.
   */
  public void onAccessibilityFocusAction(
      @NonNull AccessibilityNodeInfoCompat node,
      @NonNull FocusActionInfo extraData,
      long actionTime,
      @Nullable ScreenState currentScreenState) {
    onAccessibilityFocusAction(node, extraData, actionTime, currentScreenState, null);
  }

  /**
   * Synchronously registers a zero-IPC focus record so incoming TYPE_VIEW_ACCESSIBILITY_FOCUSED
   * events can match TalkBack-initiated actions even when they arrive ahead of the posted full
   * history recording.
   */
  public void onImmediateAccessibilityFocusAction(
      @NonNull AccessibilityNodeInfoCompat node,
      @NonNull FocusActionInfo extraData,
      long actionTime,
      @Nullable EventId originEventId) {
    if (extraData.sourceAction == FocusActionInfo.TOUCH_EXPLORATION
        || extraData.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION
        || extraData.sourceAction == FocusActionInfo.SCREEN_STATE_CHANGE) {
      pendingWebMoves.removeIf(move -> move.time() <= actionTime);
    }
    FocusActionRecord record =
        FocusActionRecord.createWithoutPath(node, extraData, actionTime, originEventId);
    rememberReadingPosition(record);
    pendingImmediateFocusRecords.offer(record);
    if (pendingImmediateFocusRecords.size() > MAXIMUM_RECORD_QUEUE_SIZE) {
      pendingImmediateFocusRecords.pollFirst();
    }
  }

  public void recordAfterFeedback(
      @NonNull AccessibilityNodeInfoCompat node, @NonNull FocusActionInfo info, long actionTime,
      @Nullable ScreenState screen, @Nullable EventId origin) {
    AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(node);
    onImmediateAccessibilityFocusAction(copy, info, actionTime, origin);
    FocusActionRecord token = pendingImmediateFocusRecords.getLast();
    historyHandler.post(() -> {
      boolean pending = false;
      for (FocusActionRecord candidate : pendingImmediateFocusRecords) {
        if (candidate == token) {
          pending = true;
          break;
        }
      }
      if (!pending) return;
      FocusActionRecord latest = focusActionRecordList.peekLast();
      if (latest != null && latest.getActionTime() > actionTime) return;
      onAccessibilityFocusAction(copy, info, actionTime, screen, origin);
    });
  }

  public void onAccessibilityFocusAction(
      @NonNull AccessibilityNodeInfoCompat node,
      @NonNull FocusActionInfo extraData,
      long actionTime,
      @Nullable ScreenState currentScreenState,
      @Nullable EventId originEventId) {
    // FocusActionRecord handles making a copy of 'node'. We don't nee to call obtain() here.
    FocusActionRecord record = new FocusActionRecord(node, extraData, actionTime, originEventId);

    Iterator<FocusActionRecord> pendingIter = pendingImmediateFocusRecords.iterator();
    while (pendingIter.hasNext()) {
      FocusActionRecord pending = pendingIter.next();
      if (pending.getActionTime() == actionTime && node.equals(pending.getFocusedNode())) {
        pendingIter.remove();
        break;
      }
    }

    FocusActionRecord lastFocus = getLastFocusActionRecord();
    if (lastFocus != null) {
      AccessibilityNodeInfoCompat lastFocusedNode = lastFocus.getFocusedNode();
      focusOnTalkBackUiBeforeWindowTransition =
          node.getWindowId() != lastFocusedNode.getWindowId()
              && PackageManagerUtils.isTalkBackPackage(lastFocusedNode.getPackageName());
    }

    // Add to the record queue.
    rememberReadingPosition(record);
    focusActionRecordList.offer(record);
    if (focusActionRecordList.size() > MAXIMUM_RECORD_QUEUE_SIZE) {
      // Poll the eldest order if the queue grows up its maximum size.
      FocusActionRecord evicted = focusActionRecordList.pollFirst();
      if (evicted != null && evicted.isPathCapturePending() && !isPathCaptureKept(evicted)) {
        evicted.cancelPathCapture();
      }
    }

    final int windowId = node.getWindowId();
    WindowIdentifier windowIdentifier = WindowIdentifier.create(windowId, currentScreenState);
    lastRecordWindowIdentifier = windowIdentifier;
    // Add to the window record map.
    windowIdentifierToFocusActionRecordMap.put(windowIdentifier, FocusActionRecord.copy(record));

    if (ScreenFocusMemoryStore.isUserIntentionalSource(extraData)
        && !WebInterfaceUtils.isWebDocumentRoot(node)
        && !PackageManagerUtils.isTalkBackPackage(node.getPackageName())
        && currentScreenState != null
        && currentScreenState.getActiveWindow() != null
        && currentScreenState.getActiveWindow().getId() == windowId) {
      FocusTargetFingerprint preCaptured = FocusTargetFingerprint.capture(node, actionTime);
      scheduleMemoryStoreRecord(
          AccessibilityNodeInfoCompat.obtain(node),
          preCaptured,
          extraData,
          currentScreenState,
          windowIdentifier,
          windowId,
          actionTime);
    }

    // Update the last editable node focus action.
    if (node.isEditable() || (Role.getRole(node) == Role.ROLE_EDIT_TEXT)) {
      lastEditableFocusActionRecord = FocusActionRecord.copy(record);
    }
  }

  private static final ExecutorService MEMORY_RECORD_EXECUTOR =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "FocusMemoryRecord");
            t.setDaemon(true);
            return t;
          });

  private final Object pendingMemoryLock = new Object();
  private final LinkedHashMap<Integer, Runnable> pendingMemoryRecordsByWindow =
      new LinkedHashMap<>();
  private boolean memoryRecordWorkerRunning = false;
  private final LruCache<WindowIdentifier, SemanticScreenKey> lastKnownScreenKeyByWindow =
      new LruCache<>(MAXIMUM_WINDOW_MAP_SIZE);

  private void scheduleMemoryStoreRecord(
      @NonNull AccessibilityNodeInfoCompat nodeCopy,
      @Nullable FocusTargetFingerprint preCaptured,
      @NonNull FocusActionInfo extraData,
      @NonNull ScreenState currentScreenState,
      @NonNull WindowIdentifier windowIdentifier,
      int windowId,
      long actionTime) {
    long generation = historyGeneration;
    Runnable task =
        () -> {
          try {
            if (generation != historyGeneration
                || PackageManagerUtils.isTalkBackPackage(nodeCopy.getPackageName())) {
              return;
            }
            boolean sameActiveWindow =
                currentScreenState.getActiveWindow() != null
                    && currentScreenState.getActiveWindow().getId() == windowId;
            AccessibilityNodeInfoCompat activeRoot =
                sameActiveWindow
                    ? AccessibilityWindowInfoUtils.getRootCompat(
                        currentScreenState.getActiveWindow())
                    : null;
            if (generation != historyGeneration) {
              return;
            }
            boolean visible = nodeCopy.refresh() && nodeCopy.isVisibleToUser();
            if (generation != historyGeneration) {
              return;
            }
            int refreshedWindowId = nodeCopy.getWindowId();
            boolean validWindow = refreshedWindowId == -1 || refreshedWindowId == windowId;
            if (activeRoot != null && visible && validWindow) {
              if (!nodeCopy.equals(activeRoot) && refreshedWindowId != windowId) {
                AccessibilityNodeInfoCompat nodeRoot = AccessibilityNodeInfoUtils.getRoot(nodeCopy);
                if (nodeRoot == null || !nodeRoot.equals(activeRoot)) {
                  return;
                }
              }
              if (generation != historyGeneration) {
                return;
              }
              SemanticScreenKey recordedKey =
                  preCaptured != null
                      ? memoryStore.recordPreCaptured(
                          activeRoot, preCaptured, currentScreenState, windowId, actionTime)
                      : memoryStore.recordIfUserIntentional(
                          activeRoot, nodeCopy, extraData, currentScreenState, windowId, actionTime);
              if (recordedKey != null && generation == historyGeneration) {
                lastKnownScreenKeyByWindow.put(windowIdentifier, recordedKey);
                restoreCoordinator.noteUserFocusedScreen(recordedKey, actionTime);
              }
              return;
            }
            if (preCaptured != null) {
              SemanticScreenKey cachedKey = lastKnownScreenKeyByWindow.get(windowIdentifier);
              CharSequence pkg = nodeCopy.getPackageName();
              String normalizedPkg =
                  pkg == null ? "" : pkg.toString().trim().toLowerCase(java.util.Locale.ROOT);
              if (cachedKey != null
                  && (normalizedPkg.isEmpty()
                      || cachedKey.getPackageName().equals(normalizedPkg))) {
                SemanticScreenKey recordedKey =
                    memoryStore.recordForKey(cachedKey, preCaptured, actionTime);
                if (recordedKey != null && generation == historyGeneration) {
                  restoreCoordinator.noteUserFocusedScreen(recordedKey, actionTime);
                }
              }
            }
          } catch (RuntimeException e) {
            LogUtils.d(TAG, "Skipped background focus memory record: %s", e.getMessage());
          }
        };
    boolean startWorker;
    synchronized (pendingMemoryLock) {
      pendingMemoryRecordsByWindow.put(windowId, task);
      startWorker = !memoryRecordWorkerRunning;
      if (startWorker) {
        memoryRecordWorkerRunning = true;
      }
    }
    if (startWorker) {
      MEMORY_RECORD_EXECUTOR.execute(
          () -> {
            while (true) {
              Runnable next;
              synchronized (pendingMemoryLock) {
                Iterator<Map.Entry<Integer, Runnable>> iterator =
                    pendingMemoryRecordsByWindow.entrySet().iterator();
                if (!iterator.hasNext()) {
                  memoryRecordWorkerRunning = false;
                  return;
                }
                next = iterator.next().getValue();
                iterator.remove();
              }
              next.run();
            }
          });
    }
  }

  /** Whether a record outside the action queue shares the web path capture of {@code record}. */
  private boolean isPathCaptureKept(FocusActionRecord record) {
    if (record.sharesPathCapture(lastEditableFocusActionRecord)
        || record.sharesPathCapture(recordNotFound)) {
      return true;
    }
    for (FocusActionRecord kept : windowIdentifierToFocusActionRecordMap.snapshot().values()) {
      if (record.sharesPathCapture(kept)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Registers the action information on WebView element when the new focus is known.
   *
   * @param extraData Extra information of the action.
   * @param actionTime {@link SystemClock#uptimeMillis()} right before performing focus action.
   */
  public void onPendingAccessibilityFocusActionOnWebElement(
      FocusActionInfo extraData, long actionTime, ScreenState currentScreenState) {
    onPendingAccessibilityFocusActionOnWebElement(extraData, actionTime, currentScreenState, null);
  }

  public void onPendingAccessibilityFocusActionOnWebElement(
      FocusActionInfo extraData, long actionTime, ScreenState currentScreenState,
      @Nullable EventId originEventId) {
    onPendingAccessibilityFocusActionOnWebElement(
        extraData, actionTime, currentScreenState, originEventId, null);
  }

  public void onPendingAccessibilityFocusActionOnWebElement(
      FocusActionInfo extraData, long actionTime, @Nullable ScreenState currentScreenState,
      @Nullable EventId originEventId, @Nullable AccessibilityNodeInfoCompat pivot) {
    CharSequence app = pivot == null ? null : pivot.getPackageName();
    NavigationAction action = extraData.navigationAction;
    boolean expectsWebElement =
        action != null
            && action.actionType == NavigationAction.DIRECTIONAL_NAVIGATION
            && (action.targetType != NavigationTarget.TARGET_DEFAULT
                || (WebInterfaceUtils.supportsWebActions(pivot)
                    && !WebInterfaceUtils.isWebDocumentRoot(pivot)));
    if (pivot != null && action != null) {
      traceWeb("request", pivot, action, actionTime);
    }
    pendingWebMoves.offer(new WebMove(extraData, actionTime, currentScreenState, originEventId,
        pivot == null ? -1 : pivot.getWindowId(), app == null ? null : app.toString(),
        expectsWebElement, expectsWebElement && pivot != null
            ? AccessibilityNodeInfoCompat.obtain(pivot) : null));
    if (pendingWebMoves.size() > MAXIMUM_RECORD_QUEUE_SIZE) pendingWebMoves.pollFirst();
  }

  public @Nullable FocusActionRecord getLastFocusActionRecordInWindow(
      WindowIdentifier windowIdentifier) {
    return windowIdentifierToFocusActionRecordMap.get(windowIdentifier);
  }

  /**
   * Starts a refocus after the screen changed. Until {@link #endRefocus}, the search for a record's
   * node has a time limit, and a record whose node is not found in a window is not sought in that
   * window again: restoring focus and its failover both seek the last record's node, and each
   * search asks the app for many nodes. A search stopped at its time limit is not counted as not
   * found.
   */
  public void startRefocus() {
    refocusDepth++;
  }

  public void endRefocus() {
    if (refocusDepth > 0) {
      refocusDepth--;
    }
    if (refocusDepth == 0) {
      recordNotFound = null;
    }
  }

  private @Nullable AccessibilityNodeInfoCompat getFocusableNodeFromFocusRecord(
      @Nullable AccessibilityNodeInfoCompat root,
      @NonNull FocusFinder focusFinder,
      @NonNull FocusActionRecord record) {
    boolean refocusing = (refocusDepth > 0) && (root != null);
    if (refocusing
        && (root.getWindowId() == windowIdNotFound)
        && record.equals(recordNotFound)) {
      LogUtils.d(TAG, "Focus record not sought again in window %d", windowIdNotFound);
      return null;
    }
    AtomicBoolean stopped = new AtomicBoolean(false);
    @Nullable AccessibilityNodeInfoCompat node =
        FocusActionRecord.getFocusableNodeFromFocusRecord(
            root, focusFinder, record, /* timeLimited= */ refocusing, stopped);
    if (refocusing && (node == null) && !stopped.get()) {
      recordNotFound = record;
      windowIdNotFound = root.getWindowId();
    }
    return node;
  }

  public boolean focusOnTalkBackUiBeforeWindowTransition() {
    return focusOnTalkBackUiBeforeWindowTransition;
  }

  public @Nullable FocusActionRecord getLastFocusActionRecordInWindow(int windowId) {
    Map<WindowIdentifier, FocusActionRecord> orderedMap =
        windowIdentifierToFocusActionRecordMap.snapshot();
    // LRU reads change access order; select by actual action time instead.
    FocusActionRecord latestRecord = null;
    for (Map.Entry<WindowIdentifier, FocusActionRecord> entry : orderedMap.entrySet()) {
      if (entry.getKey().windowId() == windowId
          && (latestRecord == null
              || entry.getValue().getActionTime() >= latestRecord.getActionTime())) {
        latestRecord = entry.getValue();
      }
    }
    return latestRecord;
  }

  /** Returns the last focus action. */
  public @Nullable FocusActionRecord getLastFocusActionRecord() {
    return focusActionRecordList.peekLast();
  }

  /**
   * Returns the most recent focus action, including zero-IPC immediate records whose posted
   * {@link #onAccessibilityFocusAction} runnable has not executed yet.
   */
  public @Nullable FocusActionRecord getLatestFocusActionRecordIncludingPending() {
    FocusActionRecord latest = focusActionRecordList.peekLast();
    for (FocusActionRecord pending : pendingImmediateFocusRecords) {
      if (latest == null || pending.getActionTime() >= latest.getActionTime()) {
        latest = pending;
      }
    }
    return latest;
  }

  /** Returns the window of the last focus action recorded, or null if none was recorded. */
  public @Nullable WindowIdentifier getLastRecordWindowIdentifier() {
    return lastRecordWindowIdentifier;
  }

  @Nullable NodePathDescription getLastFocusAncestorIdentityPath() {
    @Nullable FocusActionRecord record = getLastFocusActionRecord();
    return (record == null) ? null : record.getAncestorIdentityPath();
  }

  /** Returns the last focus action on editable node. */
  public @Nullable FocusActionRecord getLastEditableFocusActionRecord() {
    return lastEditableFocusActionRecord;
  }

  /** Returns {@code true} if last accessibility focus is the same as targetNode. */
  public boolean lastAccessibilityFocusedNodeEquals(AccessibilityNodeInfoCompat targetNode) {
    @Nullable FocusActionRecord record = getLastFocusActionRecord();
    return (record != null) && record.focusedNodeEquals(targetNode);
  }

  /**
   * Matches {@link AccessibilityEvent#TYPE_VIEW_ACCESSIBILITY_FOCUSED} event to the source action.
   *
   * @param event The {@link AccessibilityEvent} queried.
   * @return The matched FocusActionRecord or null.
   */
  public @Nullable FocusActionRecord matchFocusActionRecordFromEvent(AccessibilityEvent event) {
    if (!AccessibilityEventUtils.eventMatchesAnyType(
        event, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)) {
      return null;
    }
    return matchFocusActionRecordFromEvent(event, FocusEventSource.read(event));
  }

  private @Nullable FocusActionRecord matchFocusActionRecordFromEvent(
      AccessibilityEvent event, @Nullable AccessibilityNodeInfoCompat eventNode) {
    if (eventNode == null || event.getEventType() != AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      return null;
    }
    long eventTime = SystemClock.uptimeMillis();
    tryMatchingPendingFocusAction(eventNode, eventTime, event);
    if (isUnconfirmedWebRootEvent(event, eventNode)) {
      return null;
    }

    int tolerance = getTimeoutToleranceMs(eventNode);
    long rawTime = event.getEventTime();
    long occurred = rawTime > 0 && rawTime <= eventTime ? rawTime : eventTime;
    FocusActionRecord best = newestMatch(
        pendingImmediateFocusRecords, eventNode, occurred, eventTime, tolerance, null);
    best = newestMatch(focusActionRecordList, eventNode, occurred, eventTime, tolerance, best);
    FocusActionRecord result = best == null ? null : FocusActionRecord.copy(best);
    if (result != null) {
      Performance performance = Performance.getInstance();
      performance.linkFocusEvent(event, result.getOriginEventId());
    }
    return result;
  }

  private static @Nullable FocusActionRecord newestMatch(
      Deque<FocusActionRecord> records, AccessibilityNodeInfoCompat node, long occurred,
      long delivered, int tolerance, @Nullable FocusActionRecord best) {
    Iterator<FocusActionRecord> iterator = records.descendingIterator();
    while (iterator.hasNext()) {
      FocusActionRecord record = iterator.next();
      long action = record.getActionTime();
      if (action > occurred || occurred - action >= tolerance || delivered - action >= 2500L
          || (best != null && action <= best.getActionTime())) continue;
      AccessibilityNodeInfoCompat candidate = record.getFocusedNode();
      if (candidate.getWindowId() == node.getWindowId() && candidate.equals(node)
          && !record.conflictsWithRecordedIdentity(node)
          && (candidate.getPackageName() == null || node.getPackageName() == null
              || TextUtils.equals(candidate.getPackageName(), node.getPackageName()))) {
        best = record;
      }
    }
    return best;
  }

  private void tryMatchingPendingFocusAction(
      @NonNull AccessibilityNodeInfoCompat node, long now, AccessibilityEvent event) {
    long rawTime = event.getEventTime();
    if (pendingWebMoves.isEmpty()) return;
    while (!pendingWebMoves.isEmpty() && now - pendingWebMoves.getFirst().time() >= 2500L) {
      pendingWebMoves.removeFirst();
    }
    if (pendingWebMoves.isEmpty() || !WebInterfaceUtils.supportsWebActions(node)) return;
    long eventTime = rawTime > 0 && rawTime <= now ? rawTime : now;
    Iterator<WebMove> moves = pendingWebMoves.descendingIterator();
    while (moves.hasNext()) {
      WebMove move = moves.next();
      if (!matchesWebMove(move, node, eventTime)) {
        continue;
      }
      if (move.expectsWebElement() && !isExpectedWebTarget(move, node)) {
        traceWeb("intermediate", node, null, eventTime);
        return;
      }
      if (readingPosition != null && move.time() < readingPosition.getActionTime()) return;
      advanceWebOrder(move, node);
      traceWeb("confirmed", node, null, eventTime);
      Performance.getInstance().onNavigationWebFocus(move.origin(), event);
      moves.remove();
      pendingWebMoves.removeIf(older -> older.window() == move.window()
          && Objects.equals(older.app(), move.app()) && older.time() <= move.time());
      recordAfterFeedback(node, move.info(), move.time(), move.screen(), move.origin());
      return;
    }
  }

  private boolean isExpectedWebTarget(WebMove move, AccessibilityNodeInfoCompat node) {
    if (WebInterfaceUtils.isWebDocumentRoot(node) || node.equals(move.start())
        || contradictsWebMove(move, node)) return false;
    if (move.info().navigationAction.targetType == NavigationTarget.TARGET_DEFAULT) return true;
    CharSequence role = AccessibilityNodeInfoUtils.getChromeRole(node);
    if (TextUtils.isEmpty(role)) return true;
    int target = move.info().navigationAction.targetType;
    return switch (target) {
      case NavigationTarget.TARGET_HEADING, NavigationTarget.TARGET_HTML_ELEMENT_HEADING_1,
          NavigationTarget.TARGET_HTML_ELEMENT_HEADING_2, NavigationTarget.TARGET_HTML_ELEMENT_HEADING_3,
          NavigationTarget.TARGET_HTML_ELEMENT_HEADING_4, NavigationTarget.TARGET_HTML_ELEMENT_HEADING_5,
          NavigationTarget.TARGET_HTML_ELEMENT_HEADING_6 ->
          node.isHeading() || TextUtils.equals(role, "heading");
      case NavigationTarget.TARGET_LINK, NavigationTarget.TARGET_HTML_ELEMENT_VISITED_LINK,
          NavigationTarget.TARGET_HTML_ELEMENT_UNVISITED_LINK ->
          TextUtils.equals(role, "link") || AccessibilityNodeInfoUtils.FILTER_LINK.accept(node);
      default -> true;
    };
  }

  private static boolean matchesWebMove(
      WebMove move, AccessibilityNodeInfoCompat node, long eventTime) {
    long elapsed = eventTime - move.time();
    return elapsed >= 0 && elapsed < WEB_TIMEOUT_TOLERANCE_MS
        && (move.window() < 0 || move.window() == node.getWindowId())
        && (move.app() == null || TextUtils.equals(move.app(), node.getPackageName()));
  }

  private boolean isUnconfirmedWebRootEvent(
      AccessibilityEvent event, @Nullable AccessibilityNodeInfoCompat node) {
    if (pendingWebMoves.isEmpty() || node == null || (!WebInterfaceUtils.isWebDocumentRoot(node)
        && !WebInterfaceUtils.supportsWebActions(node))) return false;
    long now = SystemClock.uptimeMillis();
    long raw = event.getEventTime();
    long eventTime = raw > 0 && raw <= now ? raw : now;
    Iterator<WebMove> moves = pendingWebMoves.descendingIterator();
    while (moves.hasNext()) {
      WebMove move = moves.next();
      if (now - move.time() < 2500L && matchesWebMove(move, node, eventTime)) {
        return move.expectsWebElement() && !isExpectedWebTarget(move, node);
      }
    }
    return false;
  }

  public boolean hasRecentPendingWebMove(int windowId, long now) {
    return reader.pendingWebMoveTime(windowId, now) >= 0;
  }

  /**
   * Caches current focused node especially for context menu and dialogs, which is used to restore
   * focus when context menu or dialog closes.
   */
  public void cacheNodeToRestoreFocus(AccessibilityNodeInfoCompat focus) {
    cachedNodeToRestoreFocus = focus;
  }

  /** Returns the cached node for context menu/dialog closes and clears it. */
  public @Nullable AccessibilityNodeInfoCompat popCachedNodeToRestoreFocus() {
    AccessibilityNodeInfoCompat nodeToReturn = cachedNodeToRestoreFocus;
    cachedNodeToRestoreFocus = null;
    return nodeToReturn;
  }

  /** Clears all the action records. */
  public void clear() {
    synchronized (webTrace) {
      webTrace.clear();
    }
    historyGeneration++;
    historyHandler.removeCallbacksAndMessages(null);
    synchronized (pendingMemoryLock) {
      pendingMemoryRecordsByWindow.clear();
    }
    lastKnownScreenKeyByWindow.evictAll();
    for (FocusActionRecord record : focusActionRecordList) {
      if (record.isPathCapturePending()) record.cancelPathCapture();
    }
    focusActionRecordList.clear();
    pendingImmediateFocusRecords.clear();
    readingPosition = null;
    clearWebOrder();
    lastPositionChange = -1;

    // Clear the LruCache.
    windowIdentifierToFocusActionRecordMap.evictAll();

    // Clear editable node focus record.
    lastEditableFocusActionRecord = null;
    cachedNodeToRestoreFocus = null;
    recordNotFound = null;
    lastRecordWindowIdentifier = null;

    clearPendingFocusAction();
  }

  private void clearPendingFocusAction() {
    pendingWebMoves.clear();
  }

  private int getTimeoutToleranceMs(AccessibilityNodeInfoCompat node) {
    if (WebInterfaceUtils.supportsWebActions(node)) {
      return WEB_TIMEOUT_TOLERANCE_MS;
    }
    if (FormFactorUtils.isAndroidTv()) {
      return TV_TIMEOUT_TOLERANCE_MS;
    }
    return TIMEOUT_TOLERANCE_MS;
  }

  // For verification at
  // navigateToHtmlElement_hasNoNewFocusNode_updatePendingWebAccessibilityFocusActionInfo() of
  // FocusActorTest if pendingWebFocusActionInfo is updated by
  // onPendingAccessibilityFocusActionOnWebElement()
  @VisibleForTesting
  public FocusActionInfo getPendingWebFocusActionInfo() {
    return pendingWebMoves.isEmpty() ? null : pendingWebMoves.getLast().info();
  }

  /** An identifier for essential accessibility data pertaining to a window. */
  @AutoValue
  public abstract static class WindowIdentifier {
    abstract int windowId();

    abstract CharSequence windowTitle();

    abstract CharSequence accessibilityPaneTitle();

    public static WindowIdentifier create(int windowId, ScreenState screenState) {
      CharSequence windowTitle = "";
      CharSequence accessibilityPaneTitle = "";
      if (screenState != null) {
        CharSequence winTitleCandidate = screenState.getWindowTitle(windowId);
        if (winTitleCandidate != null) {
          windowTitle = winTitleCandidate;
        }
        accessibilityPaneTitle = screenState.getAccessibilityPaneTitle(windowId);
      }

      return new AutoValue_AccessibilityFocusActionHistory_WindowIdentifier(
          windowId, windowTitle, accessibilityPaneTitle);
    }

    @Override
    public final boolean equals(Object object) {
      if (this == object) {
        return true;
      }
      if (!(object instanceof WindowIdentifier windowIdentifier)) {
        return false;
      }
      boolean result =
          windowIdentifier.windowId() == windowId()
              && TextUtils.equals(windowIdentifier.windowTitle(), windowTitle())
              && TextUtils.equals(
                  windowIdentifier.accessibilityPaneTitle(), accessibilityPaneTitle());
      return result;
    }

    @Override
    public final int hashCode() {
      return Objects.hash(
          windowId(), windowTitle().toString(), accessibilityPaneTitle().toString());
    }
  }
}
