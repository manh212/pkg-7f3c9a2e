/* Copyright 2026 Meridian contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.talkback.focusmanagement;

import android.text.TextUtils;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.actor.NodeActionPerformer.NodeActionRecord;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.interpreters.StateChangeEventInterpreter;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.TikTokAccessibilityHelper;
import com.google.android.accessibility.utils.output.ScrollActionRecord;
import java.util.function.Supplier;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Service-local speech attribution. No time-based mute of an app, window or speech queue. */
public final class TikTokFeedSpeech {
  private final Supplier<NodeActionRecord> lastAction;
  private @Nullable AccessibilityNodeInfoCompat pager;
  private long turnTime = -1;

  public TikTokFeedSpeech(Supplier<NodeActionRecord> lastAction) {
    this.lastAction = lastAction;
  }

  public void clear() {
    if (pager != null) pager.recycle();
    pager = null;
    turnTime = -1;
  }

  /** A page flip, not a next-item auto-scroll. Observe even with list counts disabled. */
  public boolean onScroll(AccessibilityEvent event, int userAction) {
    if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && pager != null
        && matches(event, pager) && userAction != ScrollActionRecord.ACTION_AUTO_SCROLL) {
      // Indexed subtree changes also go to the scroll-position interpreter.
      return pager.equals(AccessibilityEventUtils.sourceCompat(event));
    }
    if (event.getEventType() != AccessibilityEvent.TYPE_VIEW_SCROLLED
        || userAction == ScrollActionRecord.ACTION_AUTO_SCROLL
        || !TikTokAccessibilityHelper.isOfficialPackage(event.getPackageName())) return false;
    AccessibilityNodeInfoCompat source = AccessibilityEventUtils.sourceCompat(event);
    if (source == null || !matches(event, source) || !TikTokFeed.isVerticalVideoPager(source, event)
        || separateSurface(source)) return false;
    if (event.getEventTime() >= turnTime) {
      clear();
      pager = AccessibilityNodeInfoCompat.obtain(source);
      turnTime = event.getEventTime();
    }
    return true;
  }

  public boolean muteFocus(AccessibilityEvent event, @Nullable AccessibilityNodeInfoCompat node,
      @Nullable FocusActionInfo info) {
    if (info != null && (info.sourceAction == FocusActionInfo.LOGICAL_NAVIGATION
        || info.sourceAction == FocusActionInfo.TOUCH_EXPLORATION
        || info.sourceAction == FocusActionInfo.KEYBOARD_SHORTCUT_REFOCUS)) return false;
    return muteUpdate(event, node);
  }

  /** Only unsolicited updates. Click, hover, editing and notification events never enter here. */
  public boolean muteUpdate(@Nullable AccessibilityEvent event,
      @Nullable AccessibilityNodeInfoCompat node) {
    if (event == null || node == null || !matches(event, node)) return false;
    if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        && (event.getContentChangeTypes() & (AccessibilityEvent.CONTENT_CHANGE_TYPE_ERROR
            | AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED
            | AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED
            | AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE)) != 0) return false;
    if (!inFeed(node)) return false;
    NodeActionRecord action = lastAction.get();
    if (action != null && action.actionTime > turnTime
        && event.getEventTime() >= action.actionTime
        && event.getEventTime() - action.actionTime <= StateChangeEventInterpreter.ACTION_TIMEOUT_MS
        && action.actionedNodeMatches(node.unwrap())) {
      int id = action.actionId;
      if (id == AccessibilityNodeInfo.ACTION_CLICK || id == AccessibilityNodeInfo.ACTION_LONG_CLICK
          || (Role.getAppRole(node) == Role.ROLE_SEEK_CONTROL
              && (id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                  || id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                  || id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId()))) {
        return false;
      }
    }
    return true;
  }

  /** Late control responses from the previous clip cannot interrupt the new one. */
  public boolean superseded(AccessibilityNodeInfo node, long actionTime) {
    return pager != null && actionTime <= turnTime && pager.getWindowId() == node.getWindowId()
        && TextUtils.equals(pager.getPackageName(), node.getPackageName())
        && inFeed(AccessibilityNodeInfoCompat.wrap(node));
  }

  public boolean inFeed(AccessibilityNodeInfoCompat node) {
    if (node.getWindowId() < 0
        || !TikTokAccessibilityHelper.isOfficialPackage(node.getPackageName())) return false;
    boolean sameWindow = pager != null && pager.getWindowId() == node.getWindowId()
        && TextUtils.equals(pager.getPackageName(), node.getPackageName());
    // A percentage can be queued by a progress scan before the first swipe. Only a range
    // beneath a full-window pager with explicit vertical actions is attributable that early.
    int sourceRole = Role.getAppRole(node);
    boolean range = sourceRole == Role.ROLE_SEEK_CONTROL || sourceRole == Role.ROLE_PROGRESS_BAR;
    if (!sameWindow && !range) return false;
    // A sheet or comment list can appear in the very same window. Require fresh ancestry.
    AccessibilityNodeInfoCompat current = node;
    for (int depth = 0; current != null && depth < 20; depth++, current = current.getParent()) {
      if (node.getWindowId() != current.getWindowId()
          || !TextUtils.equals(node.getPackageName(), current.getPackageName())
          || separateSurface(current)) return false;
      int role = depth == 0 ? sourceRole : Role.getAppRole(current);
      if (role == Role.ROLE_PAGER) {
        return sameWindow && current.equals(pager)
            ? TikTokFeed.coversWindow(current)
            : range && TikTokFeed.isVerticalVideoPager(current, null);
      }
      if (role == Role.ROLE_DIALOG || role == Role.ROLE_ALERT_DIALOG || role == Role.ROLE_EDIT_TEXT
          || role == Role.ROLE_SEARCH || role == Role.ROLE_NON_MODAL_ALERT || role == Role.ROLE_SNACKBAR
          || role == Role.ROLE_STAGGERED_GRID || role == Role.ROLE_NAVIGATION
          || role == Role.ROLE_LIST || role == Role.ROLE_GRID || role == Role.ROLE_SCROLL_VIEW
          || role == Role.ROLE_HORIZONTAL_SCROLL_VIEW) return false;
    }
    return false;
  }

  private static boolean matches(AccessibilityEvent event, AccessibilityNodeInfoCompat node) {
    return event.getWindowId() >= 0 && event.getWindowId() == node.getWindowId()
        && TextUtils.equals(event.getPackageName(), node.getPackageName());
  }

  private static boolean separateSurface(AccessibilityNodeInfoCompat node) {
    if (node.isEditable() || node.isPassword() || node.isContentInvalid()
        || !TextUtils.isEmpty(node.getError()) || !TextUtils.isEmpty(node.getPaneTitle())
        || node.getLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE) return true;
    String id = node.getViewIdResourceName();
    if (id == null) return false;
    String name = id.substring(id.lastIndexOf('/') + 1);
    return name.startsWith("ttlive_") || name.startsWith("live_") || name.startsWith("comment_")
        || name.startsWith("search_") || name.startsWith("shop_") || name.startsWith("dialog_");
  }
}
