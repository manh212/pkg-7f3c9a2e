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

package com.google.android.accessibility.talkback.actor;

import static android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY;
import static android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.INITIAL_FOCUS_FIRST_CONTENT;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.INITIAL_FOCUS_FOLLOW_INPUT;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.INITIAL_FOCUS_RESTORE;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.ActorStateWritable;
import com.google.android.accessibility.talkback.CursorGranularityManager;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Feedback.Focus;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.TouchInteractionMonitor;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.talkback.actor.helper.FocusActorHelper;
import com.google.android.accessibility.talkback.collapse.CollapseEngine;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForScreenStateChange;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenState;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenStateMonitor;
import com.google.android.accessibility.talkback.focusmanagement.memory.FocusRestoreCoordinator;
import com.google.android.accessibility.talkback.focusmanagement.memory.SemanticScreenKey;
import com.google.android.accessibility.talkback.focusmanagement.record.AccessibilityFocusActionHistory;
import com.google.android.accessibility.talkback.focusmanagement.record.AccessibilityFocusActionHistory.WindowIdentifier;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionRecord;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils;
import com.google.android.accessibility.utils.AccessibilityWindowInfoUtils;
import com.google.android.accessibility.utils.AppEnhancementPlugins;
import com.google.android.accessibility.utils.Filter;
import com.google.android.accessibility.utils.FocusFinder;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.accessibility.utils.input.CursorGranularity;
import com.google.android.accessibility.utils.input.WindowEventInterpreter;
import com.google.android.accessibility.utils.monitor.InputModeTracker;
import com.google.android.accessibility.utils.output.LowLatencyAudio;
import com.google.android.accessibility.utils.traversal.OrderedTraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategyUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Helps FocusActor execute focus actions. */
// TODO: Merge FocusActor with FocusManagerInternal.
public class FocusManagerInternal {

  private static final String TAG = "FocusManagerInternal";

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Member variables

  private final AccessibilityService service;
  private final FocusFinder focusFinder;
  private final ScreenStateMonitor.State screenState;

  @VisibleForTesting protected boolean muteNextFocus = false;

  /** Writable focus-history. */
  private final AccessibilityFocusActionHistory history;

  /** Actor-state passed in from pipeline, which encapsulates {@code history}. */
  private ActorStateWritable actorState;

  private final AccessibilityFocusMonitor accessibilityFocusMonitor;

  private Pipeline.FeedbackReturner pipeline;

  // To avoid the endless repeat of Ensure A11y focus-on-screen, the [sourceAction] is recorded and
  // validate before doing so. In case the focused node disappears by user's operation but framework
  // does not report the a11y focus clear, the ensure focus procedure will escape unexpectedly. Here
  // the new flag to determine the validity of source action; suppose when user touch the screen,
  // the ensure focus would need perform again.
  private boolean skipRefocus = false;
  private long skipRefocusSetUptimeMs = 0L;

  // Cooldown to avoid flooding WebView/Chrome with synchronous findFocusCompat Binder IPC on
  // every SUBTREE_CHANGED burst when focus was just confirmed inside the same WebView window.
  private static final long WEB_ENSURE_ON_SCREEN_COOLDOWN_MS = 450L;
  private long lastConfirmedWebFocusUptimeMs = 0L;
  private int lastConfirmedWebFocusWindowId = AccessibilityWindowInfoUtils.WINDOW_ID_NONE;

  // The pane (window id, title, pane title) last checked by ensureFocusOnScreen for a
  // pane-record restore after a pane change. A pane change is checked once, when it is
  // first seen; later subtree changes in the same pane keep the app's landing.
  private @Nullable WindowIdentifier paneIdentifierLastCheckedForRestore;

  // Whether the last requestA11yFocusFromLastFocusRecord() call was stopped by skipRefocus
  // rather than by failing to find a node. The failovers in ensureAccessibilityFocusOnScreen must
  // not run in that case: they record a different source action, which re-arms the request and
  // repeats the focus announcement after every subtree change.
  private boolean ensureRequestBlockedBySkipRefocus = false;

  // An app that draws an item again and again, as Facebook does while images load, takes focus
  // off it each time. Focus returns to the same item this many times between touches.
  private static final int MAX_SAME_ITEM_RESTORES = 3;
  private int sameItemRestores = 0;

  @VisibleForTesting static final long USER_INTENT_FOCUS_GUARD_MS = 500L;
  @VisibleForTesting static final long USER_INTENT_CLICK_GUARD_MS = 800L;
  private long lastUserIntentFocusUptimeMs = 0L;
  private int lastUserIntentWindowId = AccessibilityWindowInfoUtils.WINDOW_ID_NONE;
  private @Nullable AccessibilityNodeInfoCompat lastUserIntentFocusedNode;
  private boolean lastUserIntentFocusInImeWindow = false;
  private long lastUserIntentClickUptimeMs = 0L;
  private int lastUserIntentClickWindowId = AccessibilityWindowInfoUtils.WINDOW_ID_NONE;
  private @Nullable AccessibilityNodeInfoCompat lastUserIntentClickedNode;

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Construction methods

  public FocusManagerInternal(
      AccessibilityService service,
      FocusFinder focusFinder,
      ScreenStateMonitor.State screenState,
      AccessibilityFocusActionHistory history,
      AccessibilityFocusMonitor accessibilityFocusMonitor) {
    this.service = service;
    this.focusFinder = focusFinder;
    this.screenState = screenState;
    this.history = history;
    this.accessibilityFocusMonitor = accessibilityFocusMonitor;
  }

  public void setActorState(ActorStateWritable actorState) {
    this.actorState = actorState;
  }

  public void setPipeline(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  /** Told when accessibility focus has been set, before the app's focus event for it arrives. */
  public interface FocusSetListener {
    default boolean beforeAccessibilityFocusSet(
        AccessibilityNodeInfoCompat node, FocusActionInfo info, @Nullable EventId eventId) {
      return false;
    }

    default void onAccessibilityFocusNotSet(AccessibilityNodeInfoCompat node) {}

    /**
     * @param actionTime when the focus action started, in {@link SystemClock#uptimeMillis()} time,
     *     before the app could send its focus event for it
     */
    void onAccessibilityFocusSet(
        AccessibilityNodeInfoCompat node,
        FocusActionInfo info,
        @Nullable EventId eventId,
        long actionTime);
  }

  private @Nullable FocusSetListener focusSetListener;

  public void setFocusSetListener(@Nullable FocusSetListener listener) {
    focusSetListener = listener;
  }

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Methods

  public void setMuteNextFocus() {
    muteNextFocus = true;
  }

  public void renewEnsureFocus() {
    skipRefocus = false;
    skipRefocusSetUptimeMs = 0L;
    sameItemRestores = 0;
    paneCheckGeneration++;
    history.getRestoreCoordinator().cancelOnUserInteraction();
  }

  /**
   * Tries to set accessibility focus on the given node. It's used by {@link FocusActor} to set
   * accessibility focus.
   *
   * <p>This method attempts to focus the node only when the node is not accessibility focus or when
   * {@code forceRefocusIfAlreadyFocused} is {@code true}.
   *
   * @param node Node to be focused.
   * @param forceRefocusIfAlreadyFocused Whether we should perform ACTION_ACCESSIBILITY_FOCUS if the
   *     node is already accessibility focused.
   * @param eventId The EventId for performance tracking.
   * @return Whether the node is already accessibility focused or we successfully put accessibility
   *     focus on the node.
   */
  boolean setAccessibilityFocus(
      @NonNull AccessibilityNodeInfoCompat node,
      boolean forceRefocusIfAlreadyFocused,
      @NonNull FocusActionInfo focusActionInfo,
      @Nullable EventId eventId) {
    if (history != null && AccessibilityFocusActionHistory.automaticWebRoot(node, focusActionInfo)
        && !TouchInteractionMonitor.isTouchPassedToApp()) {
      AccessibilityNodeInfoCompat item = history.recoverWebRoot(node, SystemClock.uptimeMillis());
      if (item != null) {
        history.reader.traceWebFocusChange(node, SystemClock.uptimeMillis(), false);
        if (item.isAccessibilityFocused()) return true;
        return focusSameItem(item, eventId);
      }
    }
    if (focusActionInfo.sourceAction == FocusActionInfo.FOCUS_SYNCHRONIZATION) {
      long now = SystemClock.uptimeMillis();
      if (history.getRestoreCoordinator().shouldSuppressInputFocusSync(node.getWindowId(), now)
          || shouldSuppressInputFocusSyncForUserIntent(node, now)) {
        LogUtils.d(TAG, "Suppressing FOCUS_SYNCHRONIZATION right after FocusMemoryV2 restore or user intent.");
        return false;
      }
    }
    if (shouldKeepRecordingFocus(node, focusActionInfo)) {
      return false;
    }
    if (isAccessibilityFocused(node)) {
      // The isAccessibilityFocused() method for a node inside a WebView sometimes does not work
      // correctly, so always clearing a11y focus then performing an a11y focused action on the node
      // to ensure the Talkback focus indicator can move to the expected node.
      if (forceRefocusIfAlreadyFocused || WebInterfaceUtils.isWebContainer(node)) {
        pipeline.returnFeedback(
            eventId,
            Feedback.nodeAction(
                node, AccessibilityNodeInfoCompat.ACTION_CLEAR_ACCESSIBILITY_FOCUS));
      } else {
        return true;
      }
    }

    // Setting input focus first to decrease lag between a11y focus moving and input focus moving.
    boolean shouldSyncInputFocus =
        FocusActorHelper.shouldSyncInputFocusToAccessibilityFocus(service, node, focusActionInfo);
    if (shouldSyncInputFocus) {
      setFocus(eventId, node);
    }

    boolean isAccessibilityFocusActionPerformedSuccessfully =
        performAccessibilityFocusActionInternal(node, focusActionInfo, eventId);
    if (isAccessibilityFocusActionPerformedSuccessfully
        && !shouldSyncInputFocus
        && FocusActorHelper.shouldClearFocusAfterSetAccessibilityFocus(service, focusActionInfo)) {
      clearFocus(eventId, /* includeEditable= */ false);
    }
    return isAccessibilityFocusActionPerformedSuccessfully;
  }

  void updateFocusHistory(
      @NonNull AccessibilityNodeInfoCompat pivot, @NonNull FocusActionInfo focusActionInfo) {
    updateFocusHistory(pivot, focusActionInfo, null);
  }

  void updateFocusHistory(
      @NonNull AccessibilityNodeInfoCompat pivot, @NonNull FocusActionInfo focusActionInfo,
      @Nullable EventId eventId) {
    updateFocusHistory(pivot, focusActionInfo, eventId, SystemClock.uptimeMillis());
  }

  void updateFocusHistory(
      @NonNull AccessibilityNodeInfoCompat pivot, @NonNull FocusActionInfo focusActionInfo,
      @Nullable EventId eventId, long currentTime) {
    boolean needsTarget = focusActionInfo.navigationAction != null
        && focusActionInfo.navigationAction.originalNavigationGranularity != null
        && focusActionInfo.navigationAction.originalNavigationGranularity.isMicroGranularity();
    boolean awaitEvent = !needsTarget && pivot.getWindowId() >= 0
        && WebInterfaceUtils.supportsWebActions(pivot);
    AccessibilityNodeInfoCompat newFocus =
        awaitEvent ? null : focusFinder.findFocusCompat(FOCUS_ACCESSIBILITY);

    LogUtils.d(
        TAG,
        "Navigate in web:result=%s\nNode:%s\nFocusActionInfo:%s",
        newFocus,
        pivot,
        focusActionInfo);

    FocusActionInfo updatedFocusActionInfo =
        updateFocusActionInfoIfNecessary(focusActionInfo, newFocus);

    if (newFocus == null || pivot.equals(newFocus)
        || (pivot.getWindowId() >= 0 && newFocus.getWindowId() != pivot.getWindowId())
        || (WebInterfaceUtils.supportsWebActions(pivot)
            && !WebInterfaceUtils.isWebDocumentRoot(pivot)
            && WebInterfaceUtils.isWebDocumentRoot(newFocus))) {
      // The focus should have been changed, otherwise we have to wait for the next
      // TYPE_VIEW_ACCESSIBILITY_FOCUSED event to get the correct focused node.
      // Usually this logic will not be invoked. A known case for this is navigating in Firefox.
      history.onPendingAccessibilityFocusActionOnWebElement(
          updatedFocusActionInfo, currentTime, screenState.getStableScreenState(), eventId, pivot);
    } else {
      history.recordAfterFeedback(
          newFocus, updatedFocusActionInfo, currentTime, screenState.getStableScreenState(), eventId);
    }
  }

  /**
   * Checks the accessibility focus on the current screen. If no focused is found, requests the
   * initial focus by the following order:
   *
   * <ol>
   *   <li>Restore focus from the last focus record
   *   <li>Restore focus on the active window
   *   <li>Input focus on editable view (or any view on TV).
   *   <li>The first non-title content on the active window.
   * </ol>
   */
  /** Cooldown after a manual scroll inside Meridian's own UI to avoid same-process IPC stalls. */
  private static final long OWN_PACKAGE_MANUAL_SCROLL_COOLDOWN_MS = 1500L;

  private boolean isOwnPackageNode(@Nullable AccessibilityNodeInfoCompat node) {
    return node != null && TextUtils.equals(node.getPackageName(), service.getPackageName());
  }

  private boolean isActiveWindowOwnPackage(@Nullable ScreenState state) {
    if (state == null || state.getActiveWindow() == null) {
      return false;
    }
    int activeId = state.getActiveWindow().getId();
    FocusActionRecord lastRecord = history.getLastFocusActionRecord();
    if (lastRecord != null && lastRecord.getFocusedNode() != null) {
      AccessibilityNodeInfoCompat lastNode = lastRecord.getFocusedNode();
      if (lastNode.getWindowId() == activeId) {
        return isOwnPackageNode(lastNode);
      }
    }
    return false;
  }

  /**
   * Refreshes {@code node} unless it belongs to Meridian's own process. Calling {@code refresh()}
   * on an own-package node forces an uncached Binder IPC back onto this same main thread, which
   * deadlocks until Android's 2-second AccessibilityInteractionClient timeout fires.
   */
  private boolean safeRefresh(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    if (isOwnPackageNode(node)) {
      return true;
    }
    return node.refresh();
  }

  boolean ensureAccessibilityFocusOnScreen(EventId eventId) {
    history.startRefocus();
    try {
      return ensureFocusOnScreen(eventId);
    } finally {
      history.endRefocus();
    }
  }

  private boolean ensureFocusOnScreen(EventId eventId) {
    final String subTag = "EnsureOnScreen";
    if (pipeline == null
        || !screenState.areMainWindowsStable()
        || screenState.getStableScreenState() == null) {
      LogUtils.d(TAG, String.format("%s: Return, windows are not stable yet.", subTag));
      return false;
    }

    ScreenState state = screenState.getStableScreenState();
    long windowEventInterpreterDelayTimeMs =
        SystemClock.uptimeMillis() - state.getScreenTransitionStartTime();
    long focusDelayMs = WindowEventInterpreter.getWindowChangeDelayMs();
    long stableDelayMs =
        WindowEventInterpreter.getStableTransitionDelayMs(state.getScreenTransitionStartTime());
    if (stableDelayMs >= 0) {
      // The interpreter already assumed this transition's windows stable, so the wait ends
      // with the window announcement instead of the full delay.
      focusDelayMs = Math.min(focusDelayMs, stableDelayMs);
    }
    if (windowEventInterpreterDelayTimeMs <= focusDelayMs) {
      LogUtils.d(TAG, String.format("%s: Return, the initial focus is not stable yet.", subTag));
      return false;
    }

    long nowUptimeMs = SystemClock.uptimeMillis();
    AccessibilityWindowInfo activeWindow = state.getActiveWindow();
    int activeWindowId =
        activeWindow != null
            ? activeWindow.getId()
            : AccessibilityWindowInfoUtils.WINDOW_ID_NONE;
    if (history.hasRecentPendingWebMove(activeWindowId, nowUptimeMs)) {
      return true;
    }
    if (activeWindowId != AccessibilityWindowInfoUtils.WINDOW_ID_NONE
        && activeWindowId == lastConfirmedWebFocusWindowId
        && (nowUptimeMs - lastConfirmedWebFocusUptimeMs) < WEB_ENSURE_ON_SCREEN_COOLDOWN_MS) {
      FocusActionRecord lastRecord = history.getLastFocusActionRecord();
      if (lastRecord != null
          && lastRecord.getFocusedNode() != null
          && lastRecord.getFocusedNode().getWindowId() == activeWindowId) {
        LogUtils.d(
            TAG,
            String.format("%s: Return, recent WebView focus still active (throttled).", subTag));
        return true;
      }
    }

    if (isActiveWindowOwnPackage(state)) {
      if (TouchInteractionMonitor.isTouchPassedToApp()) {
        LogUtils.d(TAG, String.format("%s: Return, own window has active touch pass-through.", subTag));
        return false;
      }
      FocusActionRecord lastOwnRecord = history.getLastFocusActionRecord();
      if (lastOwnRecord != null
          && lastOwnRecord.getExtraInfo().sourceAction == FocusActionInfo.MANUAL_SCROLL
          && (nowUptimeMs - lastOwnRecord.getActionTime()) < OWN_PACKAGE_MANUAL_SCROLL_COOLDOWN_MS) {
        LogUtils.d(TAG, String.format("%s: Return, own window recently manually scrolled.", subTag));
        return false;
      }
    }

    AccessibilityNodeInfoCompat currentFocus = focusFinder.findFocusCompat(FOCUS_ACCESSIBILITY);
    if ((currentFocus == null || WebInterfaceUtils.isWebDocumentRoot(currentFocus))
        && activeWindowId != AccessibilityWindowInfoUtils.WINDOW_ID_NONE) {
      FocusActionRecord position = history.webReadingPosition(activeWindowId, nowUptimeMs);
      if (position != null && position.getActionTime() >= state.getScreenTransitionStartTime()
          && (currentFocus == null || currentFocus.getWindowId() == activeWindowId)
          && !TouchInteractionMonitor.isTouchPassedToApp() && !LatencyExperiments.inputIsActive(0)
          && !FocusProcessorForLogicalNavigation.swipeScrollPending()
          && !LowLatencyAudio.isMicrophoneInUse()) {
        AccessibilityNodeInfoCompat item = position.getSurvivingWebPivot(currentFocus);
        if (item != null && item.isVisibleToUser()) {
          lastConfirmedWebFocusUptimeMs = nowUptimeMs;
          lastConfirmedWebFocusWindowId = activeWindowId;
          return focusSameItem(item, eventId);
        }
        if (nowUptimeMs - position.getActionTime() < RECENT_USER_NAV_PANE_RESTORE_GUARD_MS) {
          return true;
        }
      }
    }
    if (currentFocus != null) {
      // Has focus on screen. But when the pane changed since the last recorded focus — BACK
      // out of a chat returns to the list in the same window, so no window change runs the
      // restore — the app's landing may be the wrong item; restore the pane record instead.
      schedulePaneRestoreIfNeeded(state, currentFocus, eventId);
      if (WebInterfaceUtils.supportsWebActions(currentFocus)
          && !WebInterfaceUtils.isWebDocumentRoot(currentFocus)) {
        lastConfirmedWebFocusUptimeMs = nowUptimeMs;
        lastConfirmedWebFocusWindowId = currentFocus.getWindowId();
      } else {
        lastConfirmedWebFocusUptimeMs = 0L;
      }
      LogUtils.d(TAG, String.format("%s: Return, accessibility focus is already there.", subTag));
      return true;
    }
    lastConfirmedWebFocusUptimeMs = 0L;

    if (FocusProcessorForLogicalNavigation.swipeScrollPending()) {
      LogUtils.d(TAG, String.format("%s: Return, a swipe's scroll is still to focus an item.", subTag));
      return false;
    }

    // An app changing its controls while it records, such as a voice message's record button
    // giving way to the recording's controls, would otherwise get focus placed elsewhere and
    // spoken, into the recording.
    if (LowLatencyAudio.isMicrophoneInUse()
        || TouchInteractionMonitor.isTouchPassedToApp()
        || LatencyExperiments.inputIsActive(0)) {
      LogUtils.d(TAG, String.format("%s: Return, an app records or user is touching.", subTag));
      return false;
    }

    FocusActionRecord recentManualRecord = history.getLastFocusActionRecord();
    if (recentManualRecord != null
        && recentManualRecord.getExtraInfo().sourceAction == FocusActionInfo.MANUAL_SCROLL
        && (nowUptimeMs - recentManualRecord.getActionTime()) < 500L) {
      LogUtils.d(TAG, String.format("%s: Return, recent manual scroll in progress.", subTag));
      return false;
    }

    if (isLastFocusInImeWindowSinceScreenChange(state)) {
      // The keyboard redraws itself while typing, which can drop accessibility focus from the
      // key without any window change. Placing focus back here would re-announce the key after
      // every burst of subtree changes, so leave it to the next touch or swipe instead.
      LogUtils.d(
          TAG, String.format("%s: Return, last focus is in the input method window.", subTag));
      return false;
    }

    // Typing can take focus off the text field, such as when a new line makes the field taller.
    if (refocusEditField(eventId)) {
      return true;
    }

    if (!FocusProcessorForScreenStateChange.focusesNewWindows()) {
      // Only replace focus that was lost on this screen, such as when the focused item is removed.
      return focusedSinceScreenChange(state) && requestA11yFocusFromLastFocusRecord(eventId);
    }

    // On TV, we only try to follow input focus.
    if (FormFactorUtils.isAndroidTv()) {
      return pipeline.returnFeedback(
          Feedback.create(eventId, toFeedbackPart(INITIAL_FOCUS_FOLLOW_INPUT, state)));
    }

    // TODO: Consider to use the information of subtree change event to find the
    // initial focus.

    // Try to generate the focus on the same window with the last focused node. It avoids the focus
    // jumping to another window after a node tree changed. (Especially on IME windows.)
    if (requestA11yFocusFromLastFocusRecord(eventId)) {
      return true;
    }

    // No focus record could be restored, including when skipRefocus blocked the record search.
    // Give a pending semantic restore a chance before the failovers or early return.
    if (tryRestoreSemanticMemory(state, /* root= */ null, eventId)) {
      return true;
    }

    if (ensureRequestBlockedBySkipRefocus) {
      // Ensure-focus already placed the last focus and nothing has touched the screen since.
      // Running the failovers would place it again under a different source action, which
      // re-arms the request above and repeats the announcement on the next subtree change.
      return false;
    }

    com.google.android.accessibility.utils.output.ScrollActionRecord activeScroll =
        (actorState != null && actorState.scrollState != null) ? actorState.scrollState.get() : null;
    com.google.android.accessibility.utils.output.ScrollActionRecord finishedScroll =
        (actorState != null && actorState.scrollState != null)
            ? actorState.scrollState.getFinishedScrollActionRecord()
            : null;
    @Nullable FocusActionRecord lastRecordForScroll = history.getLastFocusActionRecord();
    int lastFocusWindowId =
        (lastRecordForScroll != null && lastRecordForScroll.getFocusedNode() != null)
            ? lastRecordForScroll.getFocusedNode().getWindowId()
            : -1;
    boolean recentAutoScroll =
        (activeScroll != null && (nowUptimeMs - activeScroll.autoScrolledTime) < 600L)
            || (finishedScroll != null && (nowUptimeMs - finishedScroll.autoScrolledTime) < 600L)
            || com.google.android.accessibility.talkback.focusmanagement.ScrollAhead
                .recentlyScrolledAhead(lastFocusWindowId, nowUptimeMs);
    if (focusedSinceScreenChange(state) && recentAutoScroll) {
      LogUtils.d(TAG, String.format("%s: Return, skip first-content jump right after scroll.", subTag));
      return false;
    }

    ArrayList<Feedback.Part> feedbackFailovers = new ArrayList<>();
    // If couldn't get the last focus record, find the initial focus in the same way with handling
    // window changes.
    feedbackFailovers.add(
        toFeedbackPart(INITIAL_FOCUS_RESTORE, screenState.getStableScreenState()));
    feedbackFailovers.add(
        toFeedbackPart(INITIAL_FOCUS_FOLLOW_INPUT, screenState.getStableScreenState()));
    feedbackFailovers.add(
        toFeedbackPart(INITIAL_FOCUS_FIRST_CONTENT, screenState.getStableScreenState()));

    return pipeline.returnFeedback(Feedback.create(eventId, feedbackFailovers));
  }

  /**
   * Puts focus back on the text field with input focus when focus was last on a text field in that
   * window, without speaking it again.
   *
   * @return true if accessibility focus was placed on the text field
   */
  private boolean refocusEditField(EventId eventId) {
    @Nullable FocusActionRecord record = history.getLastFocusActionRecord();
    if (record == null) {
      return false;
    }
    AccessibilityNodeInfoCompat lastFocus = record.getFocusedNode();
    if (lastFocus == null) {
      return false;
    }
    AccessibilityNodeInfoCompat editField = focusFinder.findFocusCompat(FOCUS_INPUT);
    if (editField == null || !editField.isEditable() || !editField.isVisibleToUser()) {
      return false;
    }
    boolean wasOnEditField =
        lastFocus.isEditable() && editField.getWindowId() == lastFocus.getWindowId();
    // Gboard moves focus to its suggestions during physical typing, and Enter removes them.
    boolean wasOnKeyboardWhileTyping =
        isKeyboardInput()
            && AccessibilityWindowInfoUtils.isImeWindow(
                AccessibilityNodeInfoUtils.getWindow(lastFocus));
    if (!wasOnEditField && !wasOnKeyboardWhileTyping) {
      return false;
    }
    LogUtils.d(TAG, "EnsureOnScreen: Focus returns to the text field.");
    FocusActionInfo focusActionInfo =
        FocusActionInfo.builder()
            .setForceMuteFeedback(true)
            .setSourceAction(FocusActionInfo.ENSURE_ON_SCREEN)
            .build();
    return pipeline.returnFeedback(
        eventId,
        Focus.builder()
            .setAction(Focus.Action.FOCUS)
            .setFocusActionInfo(focusActionInfo)
            .setTarget(editField));
  }

  /** Returns whether the last input was from a physical keyboard. */
  private boolean isKeyboardInput() {
    return service instanceof TalkBackService talkBack
        && talkBack.getInputModeTracker().getInputMode() == InputModeTracker.INPUT_MODE_KEYBOARD;
  }

  /** Returns whether focus was last placed after the windows changed. */
  private boolean focusedSinceScreenChange(@Nullable ScreenState state) {
    if (state == null) {
      return false;
    }
    @Nullable FocusActionRecord record = history.getLastFocusActionRecord();
    return record != null && record.getActionTime() > state.getScreenTransitionStartTime();
  }

  /**
   * Returns whether the last accessibility focus was placed in the input method window after
   * the current screen state began, while that window is still on screen. The windows have not
   * changed since then, so losing that focus is churn within the same screen, such as the
   * keyboard redrawing while typing, and not a move to a new window. Once the keyboard is gone
   * the IME node is dead, so this no longer applies: giving up then would strand focus instead
   * of letting {@link #refocusEditField} and the restore failovers bring it back to the edit
   * field.
   */
  private boolean isLastFocusInImeWindowSinceScreenChange(ScreenState state) {
    if (!focusedSinceScreenChange(state)) {
      return false;
    }
    @Nullable FocusActionRecord record = history.getLastFocusActionRecord();
    AccessibilityNodeInfoCompat lastFocus = (record == null) ? null : record.getFocusedNode();
    if (lastFocus == null
        || !AccessibilityWindowInfoUtils.isImeWindow(
            AccessibilityNodeInfoUtils.getWindow(lastFocus))) {
      return false;
    }
    // Only give up while the keyboard is still up. After it closes the IME node is gone, and
    // refocusEditField below is exactly what should bring focus back to the edit field.
    return AccessibilityServiceCompatUtils.isInputWindowOnScreen(service);
  }

  /**
   * Finds a focusable node from the last {@link FocusActionRecord} for accessibility focus. At
   * first it will try to restore the accessibility focus from the record. If restoring fail, then
   * try to report the input focus node. Finally, reports the node with {@link
   * AccessibilityNodeInfoCompat#hasRequestInitialAccessibilityFocus()} or the first non-title node
   * under the same root.
   *
   * @return true if accessibility focus is successfully found and assigned
   */
  private static final long SAME_ITEM_RESTORE_COOLDOWN_MS = 1500L;
  private long lastSameItemRestoreTimeMs;

  private boolean requestA11yFocusFromLastFocusRecord(EventId eventId) {
    ensureRequestBlockedBySkipRefocus = false;
    @Nullable FocusActionRecord record = history.getLastFocusActionRecord();
    if (record == null) {
      return false;
    }

    AccessibilityNodeInfoCompat lastFocus = record.getFocusedNode();
    if (lastFocus == null) {
      return false;
    }

    final String subTag = "EnsureOnScreen";
    long nowMs = SystemClock.uptimeMillis();
    boolean cooldownElapsed =
        (nowMs - Math.max(skipRefocusSetUptimeMs, lastSameItemRestoreTimeMs))
            >= SAME_ITEM_RESTORE_COOLDOWN_MS;
    if (sameItemRestores > 0 && (nowMs - lastSameItemRestoreTimeMs) >= SAME_ITEM_RESTORE_COOLDOWN_MS) {
      sameItemRestores = 0;
    }
    boolean silentRecovery = false;
    if (skipRefocus
        && record.getExtraInfo().isSourceEnsureOnScreen()
        && sameItemRestores < MAX_SAME_ITEM_RESTORES) {
      AccessibilityNodeInfoCompat sameRoot = AccessibilityNodeInfoUtils.getRoot(lastFocus);
      AccessibilityNodeInfoCompat sameItem =
          (sameRoot != null && safeRefresh(sameRoot)) ? findSameItemNearby(sameRoot, lastFocus) : null;
      if (sameItem != null) {
        lastSameItemRestoreTimeMs = nowMs;
        sameItemRestores++;
        LogUtils.d(TAG, "%s: Focus returns again to the item drawn again as a new node.", subTag);
        return focusSameItem(sameItem, eventId);
      }
    }
    if (skipRefocus && record.getExtraInfo().isSourceEnsureOnScreen()) {
      if (cooldownElapsed) {
        sameItemRestores = 0;
        skipRefocusSetUptimeMs = nowMs;
        silentRecovery = true;
      } else {
        ensureRequestBlockedBySkipRefocus = true;
        LogUtils.w(
            TAG,
            String.format(
                "%s: App UI (%s) is not stable so stop searching focus on it.",
                subTag, lastFocus.getPackageName()));
        return false;
      }
    }
    skipRefocus = true;
    skipRefocusSetUptimeMs = nowMs;

    AccessibilityNodeInfoCompat root = AccessibilityNodeInfoUtils.getRoot(lastFocus);
    if (root == null || !safeRefresh(root)) {
      return false;
    }

    // Try to restore focus by the focus record.
    ScreenState stableScreenState = screenState.getStableScreenState();
    AtomicInteger type = new AtomicInteger(FocusActionInfo.UNDEFINED);
    AccessibilityNodeInfoCompat nodeToFocus =
        findInitialFocusFromTargetWindowRoot(
            service, root, stableScreenState, actorState.focusHistory, focusFinder, type);
    if (type.get() != FocusActionInfo.RESTORED_LAST_FOCUS) {
      // An app that draws its views again, as Facebook does while its lists scroll, takes focus
      // off a node and shows the same item as a new node, which the record's path doesn't find.
      // The window's first item would send the user back to the top of the screen.
      AccessibilityNodeInfoCompat sameItem = findSameItemNearby(root, lastFocus);
      if (sameItem != null) {
        LogUtils.d(TAG, "%s: Focus returns to the item drawn again as a new node.", subTag);
        lastSameItemRestoreTimeMs = nowMs;
        sameItemRestores++;
        return focusSameItem(sameItem, eventId);
      }
      // The record lookup failed. Try semantic memory before using the input or first node.
      if (tryRestoreSemanticMemory(stableScreenState, root, eventId, silentRecovery)) {
        return true;
      }
    }
    if (nodeToFocus == null) {
      return false;
    }

    boolean lostInSwipe =
        com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation
            .lostInSwipeScroll(record, root.getWindowId());
    boolean recentScrollInWindow =
        lostInSwipe
            || isRecentScrollInProgress(nowMs)
            || com.google.android.accessibility.talkback.focusmanagement.ScrollAhead
                .recentlyScrolledAhead(root.getWindowId(), nowMs);
    boolean alreadyFocusedOnScreen = focusedSinceScreenChange(stableScreenState);
    if ((type.get() == FocusActionInfo.FIRST_FOCUSABLE_NODE && lostInSwipe)
        || shouldSuppressPostScrollFallbackFocus(
            type.get(), alreadyFocusedOnScreen, recentScrollInWindow)
        || shouldSuppressUnrelatedInputFocusFallback(
            type.get(), alreadyFocusedOnScreen, lastFocus, nodeToFocus)
        || (alreadyFocusedOnScreen
            && record.getExtraInfo().sourceAction == FocusActionInfo.LOGICAL_NAVIGATION
            && WebInterfaceUtils.supportsWebActions(lastFocus)
            && !WebInterfaceUtils.isWebDocumentRoot(lastFocus)
            && nowMs >= record.getActionTime()
            && nowMs - record.getActionTime() < RECENT_USER_NAV_PANE_RESTORE_GUARD_MS
            && type.get() != FocusActionInfo.RESTORED_LAST_FOCUS)) {
      LogUtils.d(
          TAG,
          "%s: Skip fallback focus (type=%d) in window %d.",
          subTag,
          type.get(),
          root.getWindowId());
      return true;
    }
    return focusNodeFoundFromRecord(
        nodeToFocus, type.get(), stableScreenState, eventId, silentRecovery);
  }

  /**
   * Returns whether {@link #requestA11yFocusFromLastFocusRecord} should suppress a fallback focus
   * jump (to an unrelated input-focused field, requested-initial node, or first focusable node)
   * because the user already had focus on this screen and a scroll just occurred in this window.
   */
  @VisibleForTesting
  static boolean shouldSuppressPostScrollFallbackFocus(
      int initialFocusType,
      boolean focusedSinceScreenChange,
      boolean recentScrollInWindow) {
    if (!focusedSinceScreenChange || !recentScrollInWindow) {
      return false;
    }
    return initialFocusType == FocusActionInfo.SYNCED_INPUT_FOCUS
        || initialFocusType == FocusActionInfo.REQUESTED_INITIAL_NODE
        || initialFocusType == FocusActionInfo.FIRST_FOCUSABLE_NODE;
  }

  /**
   * Returns whether {@link #requestA11yFocusFromLastFocusRecord} should suppress jumping to an
   * unrelated input-focused node (such as a chat message composer EditText) when the user was
   * already focused on a different non-editable item on the same screen.
   */
  @VisibleForTesting
  static boolean shouldSuppressUnrelatedInputFocusFallback(
      int initialFocusType,
      boolean focusedSinceScreenChange,
      @Nullable AccessibilityNodeInfoCompat lastFocus,
      @Nullable AccessibilityNodeInfoCompat nodeToFocus) {
    if (initialFocusType != FocusActionInfo.SYNCED_INPUT_FOCUS
        || !focusedSinceScreenChange
        || lastFocus == null
        || nodeToFocus == null) {
      return false;
    }
    if (lastFocus.equals(nodeToFocus)) {
      return false;
    }
    return !lastFocus.isEditable() && Role.getRole(lastFocus) != Role.ROLE_EDIT_TEXT;
  }

  private static final long RECENT_USER_NAV_PANE_RESTORE_GUARD_MS = 1500L;
  private static final long RECENT_SCROLL_RESTORE_GUARD_MS = 1200L;

  private boolean isRecentScrollInProgress(long nowMs) {
    if (actorState != null && actorState.scrollState != null) {
      com.google.android.accessibility.utils.output.ScrollActionRecord activeScroll =
          actorState.scrollState.get();
      if (activeScroll != null && (nowMs - activeScroll.autoScrolledTime) < RECENT_SCROLL_RESTORE_GUARD_MS) {
        return true;
      }
      com.google.android.accessibility.utils.output.ScrollActionRecord finishedScroll =
          actorState.scrollState.getFinishedScrollActionRecord();
      if (finishedScroll != null
          && (nowMs - finishedScroll.autoScrolledTime) < RECENT_SCROLL_RESTORE_GUARD_MS) {
        return true;
      }
    }
    FocusActionRecord latestRecord = history.reader.getLatestFocusActionRecordIncludingPending();
    return latestRecord != null
        && latestRecord.getExtraInfo().sourceAction == FocusActionInfo.MANUAL_SCROLL
        && nowMs >= latestRecord.getActionTime()
        && (nowMs - latestRecord.getActionTime()) < RECENT_SCROLL_RESTORE_GUARD_MS;
  }

  static boolean isInsidePagerContainer(@Nullable AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat cursor = node;
    for (int depth = 0; cursor != null && depth < 6; depth++) {
      if (Role.getRole(cursor) == Role.ROLE_PAGER) {
        return true;
      }
      cursor = cursor.getParent();
    }
    return false;
  }

  static boolean hasInvalidOffscreenBounds(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return true;
    }
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    if (bounds.right < bounds.left || bounds.bottom < bounds.top) {
      return true;
    }
    return (bounds.left < 0 && bounds.right <= 0) || (bounds.top < 0 && bounds.bottom <= 0);
  }

  private boolean isRecentUserNavigationInWindow(int windowId, long nowMs) {
    FocusActionRecord latestRecord = history.reader.getLatestFocusActionRecordIncludingPending();
    if (latestRecord == null) {
      return false;
    }
    int sourceAction = latestRecord.getExtraInfo().sourceAction;
    if (sourceAction != FocusActionInfo.LOGICAL_NAVIGATION
        && sourceAction != FocusActionInfo.TOUCH_EXPLORATION
        && sourceAction != FocusActionInfo.MANUAL_SCROLL) {
      return false;
    }
    AccessibilityNodeInfoCompat focusedNode = latestRecord.getFocusedNode();
    return focusedNode != null
        && focusedNode.getWindowId() == windowId
        && nowMs >= latestRecord.getActionTime()
        && (nowMs - latestRecord.getActionTime()) < RECENT_USER_NAV_PANE_RESTORE_GUARD_MS;
  }

  private boolean tryRestoreSemanticMemory(
      @Nullable ScreenState state, @Nullable AccessibilityNodeInfoCompat root, EventId eventId) {
    return tryRestoreSemanticMemory(state, root, eventId, false);
  }

  private boolean tryRestoreSemanticMemory(
      @Nullable ScreenState state,
      @Nullable AccessibilityNodeInfoCompat root,
      EventId eventId,
      boolean forceMuteOverride) {
    if (state == null
        || !FocusProcessorForScreenStateChange.focusesNewWindows()
        || history.getMemoryStore().isEmpty()) {
      return false;
    }
    AccessibilityWindowInfo activeWindow = state.getActiveWindow();
    if (activeWindow == null || AccessibilityWindowInfoUtils.isImeWindow(activeWindow)) {
      return false;
    }
    long nowMs = SystemClock.uptimeMillis();
    if (!history.getRestoreCoordinator().hasPendingRestore(nowMs)
        && (isRecentUserNavigationInWindow(activeWindow.getId(), nowMs)
            || isRecentScrollInProgress(nowMs))) {
      return false;
    }
    if (root == null || root.getWindowId() != activeWindow.getId()) {
      root = AccessibilityWindowInfoUtils.getRootCompat(activeWindow);
      if (root == null || !safeRefresh(root)) {
        return false;
      }
    }
    AccessibilityNodeInfoCompat nodeToFocus =
        history
            .getRestoreCoordinator()
            .tryResolvePendingOrPaneChange(
                root, /* currentFocus= */ null, state, activeWindow.getId(), nowMs);
    if (nodeToFocus == null) {
      return false;
    }
    skipRefocus = true;
    skipRefocusSetUptimeMs = nowMs;
    return focusNodeFoundFromRecord(
        nodeToFocus, FocusActionInfo.RESTORED_LAST_FOCUS, state, eventId, forceMuteOverride);
  }

  private boolean focusNodeFoundFromRecord(
      @Nullable AccessibilityNodeInfoCompat nodeToFocus,
      int initialFocusType,
      @Nullable ScreenState stableScreenState,
      EventId eventId) {
    return focusNodeFoundFromRecord(
        nodeToFocus, initialFocusType, stableScreenState, eventId, false);
  }

  private boolean focusNodeFoundFromRecord(
      @Nullable AccessibilityNodeInfoCompat nodeToFocus,
      int initialFocusType,
      @Nullable ScreenState stableScreenState,
      EventId eventId,
      boolean forceMuteOverride) {
    if (nodeToFocus == null) {
      return false;
    }
    if ((initialFocusType == FocusActionInfo.RESTORED_LAST_FOCUS
            || initialFocusType == FocusActionInfo.FIRST_FOCUSABLE_NODE)
        && (!safeRefresh(nodeToFocus)
            || !nodeToFocus.isVisibleToUser()
            || hasInvalidOffscreenBounds(nodeToFocus))) {
      return false;
    }
    AccessibilityNodeInfoCompat collapsedRep = CollapseEngine.touchTarget(service, nodeToFocus);
    if (collapsedRep != null && collapsedRep.isVisibleToUser()) {
      nodeToFocus = collapsedRep;
    }

    boolean firstTime =
        stableScreenState != null && stableScreenState.isInterpretFirstTimeWhenWakeUp();
    boolean forceMuteFeedback =
        forceMuteOverride
            || FocusActorHelper.shouldMuteFeedbackForFocusedNode(nodeToFocus, stableScreenState);

    FocusActionInfo focusActionInfo =
        FocusActionInfo.builder()
            .setForceMuteFeedback(forceMuteFeedback)
            .setSourceAction(FocusActionInfo.ENSURE_ON_SCREEN)
            .setInitialFocusType(initialFocusType)
            .build();

    boolean success =
        pipeline.returnFeedback(
            eventId,
            Focus.builder()
                .setAction(Focus.Action.FOCUS)
                .setFocusActionInfo(focusActionInfo)
                .setTarget(nodeToFocus));

    if (firstTime && success) {
      stableScreenState.consumeInterpretFirstTimeWhenWakeUp();
    }
    return success;
  }

  /**
   * When focus is already on screen but the pane changed since the last recorded focus, the
   * app's landing is often the wrong item: BACK out of a chat returns to the list in the same
   * window, so no window change runs the restore, and the app puts focus on whatever it likes
   * (another conversation, the toolbar search button). If this pane has a focus record and the
   * current focus is not that recorded node, restore the recorded node. When the record cannot
   * be found — the row scrolled off-screen and is unbound — the app's landing stands; this
   * never falls back to the first focusable node.
   *
   * <p>Runs at most once per pane arrival: the pane is remembered after the first check, and a
   * successful restore records the restored node, so later subtree changes in the same pane
   * keep the app's landing. It does not run while the user has turned off moving focus to new
   * windows, while the microphone is in use, while touch is passed to the app, while a swipe's
   * scroll is still to focus an item, or in the input method window.
   */
  private static final long PENDING_PANE_RETRY_THROTTLE_MS = 150L;
  private static final long MAX_PANE_CHECK_AGE_MS = 1500L;
  private static final ExecutorService PANE_CHECK_EXECUTOR =
      Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "FocusPaneCheck");
        thread.setDaemon(true);
        return thread;
      });
  private static final ExecutorService ASYNC_FOCUS_EXECUTOR =
      Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "AsyncFocusAction");
        thread.setDaemon(true);
        return thread;
      });
  private final Handler paneCheckHandler = new Handler(Looper.getMainLooper());
  private final Handler asyncFocusHandler = new Handler(Looper.getMainLooper());
  private long paneCheckGeneration;
  private boolean paneCheckInFlight;
  private long lastSamePaneCheckUptimeMs;
  private long lastPaneCheckedTransitionTime = Long.MIN_VALUE;
  @Nullable private WindowIdentifier lastSemanticCheckedPane;
  @Nullable private AccessibilityNodeInfoCompat lastPaneCheckedFocus;


  /**
   * Returns whether pane-change focus restoration is allowed for {@code currentFocus} relative to
   * {@code activeWindow}. Never steals accessibility focus when the user is currently focused in a
   * different window (such as the Navigation Bar, Status Bar, IME keyboard, or system overlay) or
   * any non-application window.
   */
  static boolean shouldAllowPaneRestoreForFocusedNode(
      @Nullable AccessibilityNodeInfoCompat currentFocus,
      @Nullable AccessibilityWindowInfo activeWindow) {
    if (currentFocus == null || activeWindow == null) {
      return false;
    }
    if (currentFocus.getWindowId() != activeWindow.getId()) {
      return false;
    }
    if (activeWindow.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
      return false;
    }
    AccessibilityWindowInfo focusedWindow =
        AccessibilityNodeInfoUtils.getWindow(currentFocus.unwrap());
    if (focusedWindow != null
        && focusedWindow.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
      return false;
    }
    return true;
  }
  @VisibleForTesting
  static boolean isSelectedTabNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null || !node.isSelected()) {
      return false;
    }
    return isTabClassName(node) || isInsideTabBar(node);
  }

  private static boolean isTabClassName(@NonNull AccessibilityNodeInfoCompat node) {
    CharSequence className = node.getClassName();
    if (className == null) {
      return false;
    }
    String name = className.toString();
    return name.contains("TabView")
        || name.contains("TabLayout$Tab")
        || name.contains("BottomNavigationItemView")
        || name.contains("NavigationBarItemView");
  }

  private static boolean isInsideTabBar(@NonNull AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat cursor = node.getParent();
    for (int depth = 0; cursor != null && depth < 3; depth++) {
      if (Role.getRole(cursor) == Role.ROLE_TAB_BAR) {
        return true;
      }
      CharSequence className = cursor.getClassName();
      if (className != null) {
        String name = className.toString();
        if (name.contains("TabLayout")
            || name.contains("TabWidget")
            || name.contains("BottomNavigation")
            || name.contains("NavigationBar")) {
          return true;
        }
      }
      cursor = cursor.getParent();
    }
    return false;
  }

  private void schedulePaneRestoreIfNeeded(
      ScreenState state, AccessibilityNodeInfoCompat currentFocus, EventId eventId) {
    if (!FocusProcessorForScreenStateChange.focusesNewWindows()) {
      return;
    }
    if (LowLatencyAudio.isMicrophoneInUse() || TouchInteractionMonitor.isTouchPassedToApp()) {
      return;
    }
    if (FocusProcessorForLogicalNavigation.swipeScrollPending()) {
      return;
    }
    AccessibilityWindowInfo activeWindow = state.getActiveWindow();
    if (activeWindow == null || AccessibilityWindowInfoUtils.isImeWindow(activeWindow)) {
      return;
    }
    if (!shouldAllowPaneRestoreForFocusedNode(currentFocus, activeWindow)) {
      return;
    }
    WindowIdentifier currentPane = WindowIdentifier.create(activeWindow.getId(), state);
    long nowMs = SystemClock.uptimeMillis();
    boolean hasPendingSemanticRestore = history.getRestoreCoordinator().hasPendingRestore(nowMs);
    if (!hasPendingSemanticRestore
        && (WebInterfaceUtils.supportsWebActions(currentFocus)
            || WebInterfaceUtils.isWebDocumentRoot(currentFocus)
            || isOwnPackageNode(currentFocus)
            || isSelectedTabNode(currentFocus))) {
      rememberPaneCheck(state, currentPane, currentFocus, nowMs);
      return;
    }
    if (LatencyExperiments.inputIsActive(0) || isRecentScrollInProgress(nowMs)
        || isInsidePagerContainer(currentFocus)) {
      return;
    }
    if (!hasPendingSemanticRestore) {
      FocusActionRecord latestRecord = history.reader.getLatestFocusActionRecordIncludingPending();
      if (latestRecord != null
          && (latestRecord.getExtraInfo().sourceAction == FocusActionInfo.LOGICAL_NAVIGATION
              || latestRecord.getExtraInfo().sourceAction == FocusActionInfo.TOUCH_EXPLORATION
              || latestRecord.getExtraInfo().sourceAction == FocusActionInfo.MANUAL_SCROLL)) {
        boolean sameNode = samePaneFocus(currentFocus, latestRecord.getFocusedNode());
        boolean recentSamePaneNav =
            latestRecord.getFocusedNode() != null
                && latestRecord.getFocusedNode().getWindowId() == activeWindow.getId()
                && nowMs >= latestRecord.getActionTime()
                && (nowMs - latestRecord.getActionTime()) < RECENT_USER_NAV_PANE_RESTORE_GUARD_MS
                && currentPane.equals(history.getLastRecordWindowIdentifier());
        if (sameNode || recentSamePaneNav) {
          if (sameNode) {
            rememberPaneCheck(state, currentPane, currentFocus, nowMs);
          }
          return;
        }
      }
    }
    boolean sameCheck = currentPane.equals(lastSemanticCheckedPane)
        && samePaneFocus(currentFocus, lastPaneCheckedFocus)
        && state.getScreenTransitionStartTime() == lastPaneCheckedTransitionTime;
    if (!shouldSchedulePaneCheck(
        paneCheckInFlight, sameCheck, hasPendingSemanticRestore,
        nowMs - lastSamePaneCheckUptimeMs)) {
      return;
    }
    rememberPaneCheck(state, currentPane, currentFocus, nowMs);
    long generation = paneCheckGeneration;
    FocusActionRecord focusAtStart = history.reader.getLatestFocusActionRecordIncludingPending();
    AccessibilityNodeInfoCompat focusCopy = AccessibilityNodeInfoCompat.obtain(currentFocus);
    boolean needSemanticKey = history.getMemoryStore().hasAnyEntryForPackage(
        currentFocus.getPackageName());
    paneCheckInFlight = true;
    PANE_CHECK_EXECUTOR.execute(() -> {
      AccessibilityNodeInfoCompat root = null;
      SemanticScreenKey key = null;
      FocusRestoreCoordinator.PreparedMatch match = null;
      try {
        root = AccessibilityWindowInfoUtils.getRootCompat(activeWindow);
        if (root != null && !safeRefresh(root)) {
          root = null;
        }
        if (root != null && needSemanticKey) {
          key = SemanticScreenKey.create(root, state, activeWindow.getId());
          match = history.getRestoreCoordinator().prepareVisibleMatch(
              root, focusCopy, key, hasPendingSemanticRestore);
        }
      } catch (RuntimeException e) {
        root = null;
        LogUtils.d(TAG, "Pane focus snapshot unavailable.");
      }
      AccessibilityNodeInfoCompat preparedRoot = root;
      SemanticScreenKey preparedKey = key;
      FocusRestoreCoordinator.PreparedMatch preparedMatch = match;
      paneCheckHandler.post(() -> finishPaneCheck(
          state, currentPane, focusCopy, focusAtStart, preparedRoot, preparedKey, preparedMatch,
          generation, nowMs, eventId));
    });
  }

  private void rememberPaneCheck(
      ScreenState state, WindowIdentifier pane, AccessibilityNodeInfoCompat focus, long now) {
    lastSemanticCheckedPane = pane;
    lastPaneCheckedFocus = focus;
    lastPaneCheckedTransitionTime = state.getScreenTransitionStartTime();
    lastSamePaneCheckUptimeMs = now;
  }

  @VisibleForTesting
  static boolean shouldSchedulePaneCheck(
      boolean inFlight, boolean sameCheck, boolean pending, long elapsedMs) {
    return !inFlight && (!sameCheck || (pending && elapsedMs >= PENDING_PANE_RETRY_THROTTLE_MS));
  }

  @VisibleForTesting
  static boolean samePaneFocus(
      @Nullable AccessibilityNodeInfoCompat first, @Nullable AccessibilityNodeInfoCompat second) {
    return first != null && second != null
        && first.getWindowId() == second.getWindowId()
        && first.equals(second)
        && TextUtils.equals(first.getPackageName(), second.getPackageName())
        && TextUtils.equals(first.getUniqueId(), second.getUniqueId())
        && (first.getUniqueId() != null
            || (TextUtils.equals(first.getClassName(), second.getClassName())
                && TextUtils.equals(first.getViewIdResourceName(), second.getViewIdResourceName())
                && TextUtils.equals(first.getText(), second.getText())
                && TextUtils.equals(first.getContentDescription(), second.getContentDescription())));
  }

  private void finishPaneCheck(
      ScreenState originalState, WindowIdentifier currentPane,
      AccessibilityNodeInfoCompat checkedFocus, @Nullable FocusActionRecord focusAtStart,
      @Nullable AccessibilityNodeInfoCompat root, @Nullable SemanticScreenKey key,
      FocusRestoreCoordinator.@Nullable PreparedMatch match,
      long generation, long startedAt, EventId eventId) {
    paneCheckInFlight = false;
    long nowMs = SystemClock.uptimeMillis();
    ScreenState state = screenState.getStableScreenState();
    if (generation != paneCheckGeneration
        || root == null || state == null || !screenState.areMainWindowsStable()
        || nowMs - startedAt > MAX_PANE_CHECK_AGE_MS
        || state.getScreenTransitionStartTime() != originalState.getScreenTransitionStartTime()
        || state.getActiveWindow() == null
        || root.getWindowId() != state.getActiveWindow().getId()
        || !currentPane.equals(WindowIdentifier.create(root.getWindowId(), state))
        || !FocusProcessorForScreenStateChange.focusesNewWindows()
        || LowLatencyAudio.isMicrophoneInUse() || TouchInteractionMonitor.isTouchPassedToApp()
        || LatencyExperiments.inputIsActive(0) || isRecentScrollInProgress(nowMs)
        || FocusProcessorForLogicalNavigation.swipeScrollPending()
        || history.hasRecentPendingWebMove(root.getWindowId(), nowMs)) {
      return;
    }
    FocusActionRecord latest = history.reader.getLatestFocusActionRecordIncludingPending();
    if ((focusAtStart == null) != (latest == null)
        || (latest != null && focusAtStart != null
            && (latest.getActionTime() != focusAtStart.getActionTime()
                || !samePaneFocus(latest.getFocusedNode(), focusAtStart.getFocusedNode())))) {
      return;
    }
    AccessibilityNodeInfoCompat currentFocus = focusFinder.findFocusCompat(FOCUS_ACCESSIBILITY);
    if (currentFocus == null || !samePaneFocus(checkedFocus, currentFocus)
        || !shouldAllowPaneRestoreForFocusedNode(currentFocus, state.getActiveWindow())
        || (currentFocus.isEditable() && currentFocus.isFocused())) {
      return;
    }
    applyPaneCheck(root, key, match, currentFocus, state, currentPane, nowMs, eventId);
  }

  private boolean applyPaneCheck(
      AccessibilityNodeInfoCompat root, @Nullable SemanticScreenKey key,
      FocusRestoreCoordinator.@Nullable PreparedMatch match,
      AccessibilityNodeInfoCompat currentFocus, ScreenState state, WindowIdentifier currentPane,
      long nowMs, EventId eventId) {
    AccessibilityNodeInfoCompat semanticTarget =
        history.getRestoreCoordinator().tryResolvePreparedScreen(
            root, currentFocus, key, root.getWindowId(), nowMs, match);
    if (semanticTarget != null && !LatencyExperiments.inputIsActive(0)) {
      skipRefocus = true;
      skipRefocusSetUptimeMs = nowMs;
      return focusNodeFoundFromRecord(
          semanticTarget, FocusActionInfo.RESTORED_LAST_FOCUS, state, eventId);
    }

    if (currentFocus.isEditable() && currentFocus.isFocused()) {
      paneIdentifierLastCheckedForRestore = currentPane;
      return false;
    }
    if (WebInterfaceUtils.isWebDocumentRoot(currentFocus)
        || WebInterfaceUtils.supportsWebActions(currentFocus)
        || currentPane.equals(paneIdentifierLastCheckedForRestore)) {
      return false;
    }
    paneIdentifierLastCheckedForRestore = currentPane;
    WindowIdentifier lastRecordPane = history.getLastRecordWindowIdentifier();
    if (lastRecordPane == null || currentPane.equals(lastRecordPane)) {
      return false;
    }
    FocusActionRecord paneRecord =
        history.reader.getLastFocusActionRecordInWindow(currentPane);
    if (paneRecord == null || paneRecord.describesNode(currentFocus)) {
      return false;
    }
    // The restore is ensure-on-screen sourced, so a later loss of focus in this pane must
    // not re-announce the same node after every redraw; skipRefocus is re-armed by the
    // next touch or swipe.
    AccessibilityNodeInfoCompat nodeToFocus;
    history.startRefocus();
    try {
      nodeToFocus = history.reader.getFocusableNodeFromFocusRecord(root, focusFinder, paneRecord);
    } finally {
      history.endRefocus();
    }
    if (nodeToFocus == null || !nodeToFocus.isVisibleToUser()
        || LatencyExperiments.inputIsActive(0)) {
      return false;
    }
    skipRefocus = true;
    skipRefocusSetUptimeMs = nowMs;
    LogUtils.d(
        TAG,
        "EnsureOnScreen: pane changed since last focus, restoring pane record instead of the app's landing.");
    return focusNodeFoundFromRecord(
        nodeToFocus, FocusActionInfo.RESTORED_LAST_FOCUS, state, eventId);
  }

  /** Focuses {@code item}, the focused item drawn again, without speaking it again. */
  private boolean focusSameItem(AccessibilityNodeInfoCompat item, EventId eventId) {
    FocusActionInfo focusActionInfo =
        FocusActionInfo.builder()
            .setForceMuteFeedback(true)
            .setSourceAction(FocusActionInfo.ENSURE_ON_SCREEN)
            .setInitialFocusType(FocusActionInfo.RESTORED_LAST_FOCUS)
            .build();
    return pipeline.returnFeedback(
        eventId,
        Focus.builder()
            .setAction(Focus.Action.FOCUS)
            .setFocusActionInfo(focusActionInfo)
            .setTarget(item));
  }

  /** Most nodes read to find the item that lost focus drawn again. */
  private static final int MAX_SAME_ITEM_NODES = 1500;

  /** Finding the item that lost focus drawn again stops after this long. */
  private static final long MAX_SAME_ITEM_SEARCH_MS = 40;

  /**
   * Returns the only node under {@code root} other than {@code lastFocus} with its class and its
   * content description, or text, on screen within a quarter of the window's height of where {@code
   * lastFocus} was when it was focused, or null if there is none or more than one.
   */
  private static @Nullable AccessibilityNodeInfoCompat findSameItemNearby(
      AccessibilityNodeInfoCompat root, AccessibilityNodeInfoCompat lastFocus) {
    CharSequence label = lastFocus.getContentDescription();
    if (TextUtils.isEmpty(label)) {
      label = lastFocus.getText();
    }
    CharSequence className = lastFocus.getClassName();
    if (TextUtils.isEmpty(label) || className == null) {
      return null;
    }
    Rect last = new Rect();
    lastFocus.getBoundsInScreen(last);
    Rect window = new Rect();
    root.getBoundsInScreen(window);
    if (last.isEmpty() || window.isEmpty()) {
      return null;
    }
    int maxDistance = window.height() / 4;
    String wanted = label.toString();
    AccessibilityNodeInfoCompat best = null;
    int bestDistance = Integer.MAX_VALUE;
    int matches = 0;
    Rect bounds = new Rect();
    ArrayDeque<AccessibilityNodeInfoCompat> queue = new ArrayDeque<>();
    queue.add(root);
    int read = 0;
    long deadline = SystemClock.uptimeMillis() + MAX_SAME_ITEM_SEARCH_MS;
    while (!queue.isEmpty() && read < MAX_SAME_ITEM_NODES) {
      if (SystemClock.uptimeMillis() > deadline) {
        return null;
      }
      AccessibilityNodeInfoCompat node = queue.poll();
      int count = node.getChildCount();
      for (int i = 0; i < count && read < MAX_SAME_ITEM_NODES; i++) {
        AccessibilityNodeInfoCompat child = node.getChild(i);
        read++;
        if (child == null || !child.isVisibleToUser()) {
          continue;
        }
        queue.add(child);
        if (child.equals(lastFocus) || !className.equals(child.getClassName())) {
          continue;
        }
        CharSequence childLabel = child.getContentDescription();
        if (TextUtils.isEmpty(childLabel)) {
          childLabel = child.getText();
        }
        if (childLabel == null
            || !wanted.equals(childLabel.toString())
            || !child.isVisibleToUser()
            || !AccessibilityNodeInfoUtils.shouldFocusNode(child)) {
          continue;
        }
        child.getBoundsInScreen(bounds);
        int distance = Math.abs(bounds.centerY() - last.centerY());
        if (distance > maxDistance) {
          continue;
        }
        matches++;
        if (distance < bestDistance) {
          best = child;
          bestDistance = distance;
        }
      }
    }
    // Several items with the label nearby, such as the Add Friend buttons of a list of people:
    // which one is the focused item can't be told.
    return matches == 1 ? best : null;
  }

  /**
   * Finds the initial focus from the specified window root for accessibility focus. At first it
   * will try to restore the accessibility focus from the record. If restoring fail, then try to
   * report the input focus node. Finally, reports the node with {@link
   * AccessibilityNodeInfoCompat#hasRequestInitialAccessibilityFocus()} or the first focusable node
   * under the same root. It also updates {@code initialFocusType} with the type.
   *
   * @return the node to focus
   */
  public static @Nullable AccessibilityNodeInfoCompat findInitialFocusFromTargetWindowRoot(
      AccessibilityService service,
      AccessibilityNodeInfoCompat windowRoot,
      ScreenState screenState,
      AccessibilityFocusActionHistory.Reader history,
      FocusFinder focusFinder,
      AtomicInteger initialFocusType) {
    AccessibilityNodeInfoCompat nodeToFocus = null;
    if (service == null || windowRoot == null || focusFinder == null || initialFocusType == null) {
      return null;
    }
    if (history != null) {
      final WindowIdentifier windowIdentifier =
          WindowIdentifier.create(windowRoot.getWindowId(), screenState);
      // The previous focus record may come from a different pane in the same window, it needs to
      // get the right record from the WindowIdentifier to restore.
      FocusActionRecord windowIdentifierRecord =
          history.getLastFocusActionRecordInWindow(windowIdentifier);
      if (windowIdentifierRecord != null) {
        initialFocusType.set(FocusActionInfo.RESTORED_LAST_FOCUS);
        nodeToFocus =
            history.getFocusableNodeFromFocusRecord(
                windowRoot, focusFinder, windowIdentifierRecord);
      }
    }

    if (nodeToFocus == null) {
      Filter<AccessibilityNodeInfoCompat> nodeFilter =
          Filter.node((node) -> AccessibilityNodeInfoUtils.shouldFocusNode(node));
      if (FormFactorUtils.isAndroidWear()) {
        nodeFilter =
            AccessibilityNodeInfoUtils.getFilterExcludingSmallTopAndBottomBorderNode(service)
                .and(nodeFilter);
      }

      @Nullable CharSequence windowTitle =
          screenState != null ? screenState.getWindowTitle(windowRoot.getWindowId()) : null;
      nodeFilter =
          FocusActorForScreenStateChange.createWindowTitleExcludingFilter(
              service, focusFinder, windowTitle, nodeFilter);

      AccessibilityNodeInfoCompat inputFocusNode =
          focusFinder.findFocusCompat(AccessibilityNodeInfo.FOCUS_INPUT);
      boolean allowInputSync =
          inputFocusNode != null
              && (FormFactorUtils.isAndroidTv()
                  || inputFocusNode.isEditable()
                  || Role.getRole(inputFocusNode) == Role.ROLE_EDIT_TEXT);
      if (allowInputSync
          && AccessibilityNodeInfoUtils.hasAncestor(inputFocusNode, windowRoot)
          && nodeFilter.accept(inputFocusNode)) {
        nodeToFocus = inputFocusNode;
        initialFocusType.set(FocusActionInfo.SYNCED_INPUT_FOCUS);
      } else {
        OrderedTraversalStrategy strategy = new OrderedTraversalStrategy(windowRoot);
        nodeToFocus = strategy.focusInitial(windowRoot);
        initialFocusType.set(FocusActionInfo.REQUESTED_INITIAL_NODE);

        if (nodeToFocus == null || !nodeFilter.accept(nodeToFocus)) {
          nodeToFocus =
              TraversalStrategyUtils.findFirstFocusInNodeTree(
                  strategy, windowRoot, TraversalStrategy.SEARCH_FOCUS_FORWARD, nodeFilter);
          nodeToFocus = com.google.android.accessibility.talkback.focusmanagement.TikTokFeed
              .firstContentAfterCover(nodeToFocus, windowRoot, strategy, nodeFilter);
          nodeToFocus = AppEnhancementPlugins.preferInitialFocus(nodeToFocus, windowRoot);
          initialFocusType.set(FocusActionInfo.FIRST_FOCUSABLE_NODE);
        }
      }
    }
    return nodeToFocus;
  }

  /**
   * Creates {@link Feedback.Part} for focus actions.
   *
   * @param action The focus action
   * @param state Current screen state, it can't be null
   * @return Feedback.Part for the pipeline
   */
  private Feedback.Part toFeedbackPart(Focus.Action action, ScreenState state) {
    return Feedback.part().setFocus(Feedback.focus(action).setScreenState(state).build()).build();
  }

  /**
   * Returns whether the node is accessibility focused.
   *
   * <p><strong>Note:</strong> {@link #setAccessibilityFocus(AccessibilityNodeInfoCompat, boolean,
   * FocusActionInfo, EventId)} should use this method instead of directly invoking {@link
   * AccessibilityNodeInfoCompat#isAccessibilityFocused()}. This is in case that if we want to
   * bypass framework's touch exploration and maintain our own accessibility focus, we can easily
   * override this method.
   */
  private boolean isAccessibilityFocused(@Nullable AccessibilityNodeInfoCompat node) {
    return node != null && node.isAccessibilityFocused();
  }

  /**
   * Performs {@link AccessibilityNodeInfoCompat#ACTION_ACCESSIBILITY_FOCUS} on the node. Saves the
   * record if the action is successfully performed.
   *
   * @return {@code true} if the action is successfully performed.
   */
  @VisibleForTesting
  protected boolean performAccessibilityFocusActionInternal(
      @NonNull AccessibilityNodeInfoCompat node,
      @NonNull FocusActionInfo focusActionInfo,
      @Nullable EventId eventId) {
    if (shouldKeepRecordingFocus(node, focusActionInfo)) {
      return false;
    }
    long currentTime = SystemClock.uptimeMillis();
    boolean spokenFirst =
        focusSetListener != null
            && !muteNextFocus
            && !shouldMuteFeedbackForMicroGranularityNavigation(focusActionInfo, node)
            && (history == null || !history.lastAccessibilityFocusedNodeEquals(node))
            && focusSetListener.beforeAccessibilityFocusSet(node, focusActionInfo, eventId);
    if (spokenFirst && LatencyExperiments.Feature.ASYNC_FOCUS_ACTION.enabled()) {
      focusActionInfo = updateFocusActionInfoIfNecessary(focusActionInfo, node);
      if (focusSetListener != null) {
        focusSetListener.onAccessibilityFocusSet(node, focusActionInfo, eventId, currentTime);
      }
      recordUserIntentFocusIfApplicable(node, focusActionInfo, currentTime);
      history.recordAfterFeedback(
          node, focusActionInfo, currentTime, screenState.getStableScreenState(), eventId);
      AccessibilityNodeInfoCompat actionNode = AccessibilityNodeInfoCompat.obtain(node);
      AccessibilityNodeInfoCompat callbackNode = AccessibilityNodeInfoCompat.obtain(node);
      FocusSetListener listener = focusSetListener;
      ASYNC_FOCUS_EXECUTOR.execute(
          () -> {
            boolean performed;
            try {
              performed =
                  actionNode.performAction(AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS);
              if (!performed && actionNode.refresh() && actionNode.isAccessibilityFocused()) {
                performed = true;
              }
            } finally {
              actionNode.recycle();
            }
            if (!performed) {
              asyncFocusHandler.post(
                  () -> {
                    pipeline.returnFeedback(eventId, Feedback.part().setInterruptAllFeedback(true));
                    if (listener != null) {
                      listener.onAccessibilityFocusNotSet(callbackNode);
                    }
                  });
            }
          });
      return true;
    }
    boolean result =
        pipeline.returnFeedback(
            eventId,
            Feedback.nodeAction(node, AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS));
    if (!result && spokenFirst && focusSetListener != null) {
      AccessibilityNodeInfoCompat current = AccessibilityNodeInfoCompat.obtain(node);
      if (current.refresh() && current.isAccessibilityFocused()) {
        focusSetListener.onAccessibilityFocusSet(node, focusActionInfo, eventId, currentTime);
      } else {
        pipeline.returnFeedback(eventId, Feedback.part().setInterruptAllFeedback(true));
        focusSetListener.onAccessibilityFocusNotSet(node);
      }
    }
    if (result) {
      focusActionInfo = updateFocusActionInfoIfNecessary(focusActionInfo, node);
      // Told first, so that speech can start before the history walks the node's ancestors. The
      // history only has to be ready by the time the app's focus event arrives.
      if (focusSetListener != null) {
        focusSetListener.onAccessibilityFocusSet(node, focusActionInfo, eventId, currentTime);
      }
      // Building the record walks the node's ancestors, an IPC per level, so it is posted
      // instead of built inside the swipe. The post is queued ahead of the app's focus event,
      // which still has to come back through the event queue, so the record is in place before
      // any interpreter matches that event against the history. The history keeps the node it
      // is given, so it is given an obtain() copy of its own.
      recordUserIntentFocusIfApplicable(node, focusActionInfo, currentTime);
      history.recordAfterFeedback(
          node, focusActionInfo, currentTime, screenState.getStableScreenState(), eventId);
    }
    LogUtils.d(
        TAG,
        "Set accessibility focus:result=%s\nNode:%s\nFocusActionInfo:%s",
        result,
        node,
        focusActionInfo);
    return result;
  }

  public void recordUserIntentClick(@Nullable AccessibilityNodeInfoCompat target) {
    recordUserIntentClick(target, SystemClock.uptimeMillis());
  }

  @VisibleForTesting
  void recordUserIntentClick(@Nullable AccessibilityNodeInfoCompat target, long clickTimeMs) {
    if (target == null
        || target.isEditable()
        || Role.getRole(target) == Role.ROLE_EDIT_TEXT) {
      return;
    }
    lastUserIntentClickUptimeMs = clickTimeMs;
    lastUserIntentClickWindowId = target.getWindowId();
    lastUserIntentClickedNode = target;
  }

  @VisibleForTesting
  boolean shouldSuppressInputFocusSyncForUserIntent(
      @NonNull AccessibilityNodeInfoCompat node, long nowUptimeMs) {
    if (shouldSuppressInputFocusSyncWhileImeFocused(node)) {
      return true;
    }
    if (shouldSuppressInputFocusSyncAfterUserClick(node, nowUptimeMs)) {
      return true;
    }
    if (lastUserIntentFocusUptimeMs <= 0L
        || lastUserIntentWindowId == AccessibilityWindowInfoUtils.WINDOW_ID_NONE
        || node.getWindowId() != lastUserIntentWindowId) {
      return false;
    }
    if ((node.isEditable() || Role.getRole(node) == Role.ROLE_EDIT_TEXT)
        && lastUserIntentFocusedNode != null
        && lastUserIntentFocusedNode.equals(node)) {
      return false;
    }
    long elapsed = nowUptimeMs - lastUserIntentFocusUptimeMs;
    return elapsed >= 0L && elapsed <= USER_INTENT_FOCUS_GUARD_MS;
  }

  private boolean shouldSuppressInputFocusSyncWhileImeFocused(
      @NonNull AccessibilityNodeInfoCompat node) {
    if (FormFactorUtils.isAndroidTv() || isKeyboardInput() || !lastUserIntentFocusInImeWindow) {
      return false;
    }
    if (AccessibilityWindowInfoUtils.isImeWindow(AccessibilityNodeInfoUtils.getWindow(node))) {
      return false;
    }
    return AccessibilityServiceCompatUtils.isInputWindowOnScreen(service);
  }

  private boolean shouldSuppressInputFocusSyncAfterUserClick(
      @NonNull AccessibilityNodeInfoCompat node, long nowUptimeMs) {
    if (FormFactorUtils.isAndroidTv() || isKeyboardInput()) {
      return false;
    }
    if (lastUserIntentClickUptimeMs <= 0L
        || lastUserIntentClickWindowId == AccessibilityWindowInfoUtils.WINDOW_ID_NONE
        || node.getWindowId() != lastUserIntentClickWindowId
        || lastUserIntentClickedNode == null
        || lastUserIntentClickedNode.equals(node)) {
      return false;
    }
    long elapsed = nowUptimeMs - lastUserIntentClickUptimeMs;
    if (elapsed < 0L || elapsed > USER_INTENT_CLICK_GUARD_MS) {
      return false;
    }
    return safeRefresh(lastUserIntentClickedNode) && lastUserIntentClickedNode.isVisibleToUser();
  }

  private void recordUserIntentFocusIfApplicable(
      @NonNull AccessibilityNodeInfoCompat node,
      @NonNull FocusActionInfo focusActionInfo,
      long actionTimeMs) {
    if (focusActionInfo.sourceAction == FocusActionInfo.TOUCH_EXPLORATION
        || focusActionInfo.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION) {
      lastUserIntentFocusUptimeMs = actionTimeMs;
      lastUserIntentWindowId = node.getWindowId();
      lastUserIntentFocusedNode = AccessibilityNodeInfoCompat.obtain(node);
      lastUserIntentFocusInImeWindow =
          AccessibilityWindowInfoUtils.isImeWindow(AccessibilityNodeInfoUtils.getWindow(node));
    } else if (focusActionInfo.sourceAction == FocusActionInfo.SCREEN_STATE_CHANGE) {
      lastUserIntentFocusUptimeMs = 0L;
      lastUserIntentWindowId = AccessibilityWindowInfoUtils.WINDOW_ID_NONE;
      lastUserIntentFocusedNode = null;
      lastUserIntentFocusInImeWindow = false;
      lastUserIntentClickUptimeMs = 0L;
      lastUserIntentClickWindowId = AccessibilityWindowInfoUtils.WINDOW_ID_NONE;
      lastUserIntentClickedNode = null;
    }
  }

  private boolean shouldKeepRecordingFocus(
      AccessibilityNodeInfoCompat node, FocusActionInfo info) {
    return service instanceof com.google.android.accessibility.talkback.TalkBackService talkBack
        && talkBack.shouldKeepRecordingFocus(node.getWindowId(), info.sourceAction);
  }

  private FocusActionInfo updateFocusActionInfoIfNecessary(
      @NonNull FocusActionInfo focusActionInfo, @Nullable AccessibilityNodeInfoCompat node) {
    if (shouldMuteFeedbackForMicroGranularityNavigation(focusActionInfo, node)) {
      LogUtils.d(TAG, "Mute node feedback for micro granularity navigation.");
      focusActionInfo =
          new FocusActionInfo.Builder(focusActionInfo).setForceMuteFeedback(true).build();
    }
    if (muteNextFocus) {
      // Reset mute option regardless of sourceAction. Sometimes it doesn't mute because the
      // source action does not come from SCREEN_STATE_CHANGE, so mute focus from next screen
      // state change.
      muteNextFocus = false;

      LogUtils.d(TAG, "FocusActionInfo modified.");
      focusActionInfo =
          new FocusActionInfo.Builder(focusActionInfo).setForceMuteFeedback(true).build();
    }

    return focusActionInfo;
  }

  /**
   * Checks whether we should mute node feedback for micro granularity navigation.
   *
   * <p>When navigating with micro granularity(character, word, line, etc) across nodes, we don't
   * announce the entire node description from accessibility focus event. There is an exception: If
   * the next node doesn't support target granularity.
   */
  private boolean shouldMuteFeedbackForMicroGranularityNavigation(
      @NonNull FocusActionInfo info, @Nullable AccessibilityNodeInfoCompat node) {
    if (info.navigationAction == null) {
      return false;
    }
    CursorGranularity originalNavigationGranularity =
        info.navigationAction.originalNavigationGranularity;

    if ((originalNavigationGranularity == null)
        || !originalNavigationGranularity.isMicroGranularity()) {
      return false;
    }

    return CursorGranularityManager.getSupportedGranularities(node)
        .contains(originalNavigationGranularity);
  }

  /**
   * Clears accessibility focus on the given node.
   *
   * @return {@code true} if successfully perform {@link
   *     AccessibilityNodeInfo#ACTION_CLEAR_ACCESSIBILITY_FOCUS} on the given node.
   */
  boolean clearAccessibilityFocus(AccessibilityNodeInfoCompat currentNode, EventId eventId) {
    return pipeline.returnFeedback(
        eventId,
        Feedback.nodeAction(currentNode, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS));
  }

  void clearAccessibilityFocus(EventId eventId) {
    AccessibilityNodeInfoCompat currentFocus =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (currentFocus != null) {
      clearAccessibilityFocus(currentFocus, eventId);
    }
  }

  void clearFocus(EventId eventId, boolean includeEditable) {
    AccessibilityNodeInfoCompat currentFocus = accessibilityFocusMonitor.getInputFocus();
    if (currentFocus != null && (includeEditable || !currentFocus.isEditable())) {
      pipeline.returnFeedback(
          eventId, Feedback.nodeAction(currentFocus, AccessibilityNodeInfo.ACTION_CLEAR_FOCUS));
    }
  }

  void setFocus(@NonNull EventId eventId, @NonNull AccessibilityNodeInfoCompat node) {
    long currentTime = SystemClock.uptimeMillis();
    boolean result =
        pipeline.returnFeedback(
            eventId, Feedback.nodeAction(node, AccessibilityNodeInfo.ACTION_FOCUS));
    if (result) {
      actorState.setInputFocus(node, currentTime);
    }
    LogUtils.d(
        TAG,
        "Perform input focus action:result=%s\n" + " eventId=%s," + " Node=%s",
        result,
        eventId,
        node);
  }
}
