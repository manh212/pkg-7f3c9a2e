package com.google.android.accessibility.talkback.preference.base;

import android.annotation.SuppressLint;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.preference.Preference;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.accessibility.material.preference.AccessibilitySuitePreferenceCategory;
import com.google.android.accessibility.talkback.TalkBackService;

public final class SettingsSearchNavigation {
  public static final String TARGET_KEY = "settings_search_target_key";
  private static final long PENDING_FOCUS_WINDOW_MS = 500L;
  private static final long POST_FOCUS_GUARD_MS = 160L;
  private static volatile long pendingFocusUntilUptimeMs = 0L;

  public static boolean hasPendingFocusTransfer() {
    return SystemClock.uptimeMillis() < pendingFocusUntilUptimeMs;
  }

  static void markPendingFocusTransfer() {
    markPendingFocusTransfer(PENDING_FOCUS_WINDOW_MS);
  }

  private static void markPendingFocusTransfer(long durationMs) {
    pendingFocusUntilUptimeMs = SystemClock.uptimeMillis() + durationMs;
  }

  static void clearPendingFocusTransfer() {
    pendingFocusUntilUptimeMs = 0L;
  }

  static boolean hasTarget(TalkbackBaseFragment fragment) {
    Bundle arguments = fragment.getArguments();
    if (arguments == null) {
      return false;
    }
    String key = arguments.getString(TARGET_KEY, "");
    return !key.isEmpty();
  }

  public static boolean focusTarget(TalkbackBaseFragment fragment) {
    Bundle arguments = fragment.getArguments();
    if (arguments == null) {
      return false;
    }
    String key = arguments.getString(TARGET_KEY, "");
    if (key.isEmpty()) {
      return false;
    }
    arguments.remove(TARGET_KEY);
    return focusPreference(fragment, key);
  }

  static @androidx.annotation.Nullable Preference scrollToKey(
      TalkbackBaseFragment fragment, String key) {
    Preference preference = fragment.findPreference(key);
    if (preference == null || !preference.isVisible()) {
      return null;
    }
    if (preference instanceof AccessibilitySuitePreferenceCategory category) {
      category.setCollapsed(false);
    }
    for (PreferenceGroup parent = preference.getParent(); parent != null; parent = parent.getParent()) {
      if (parent instanceof AccessibilitySuitePreferenceCategory category) {
        category.setCollapsed(false);
      }
    }
    fragment.scrollToPreference(preference);
    return preference;
  }

  static boolean focusPreference(TalkbackBaseFragment fragment, String key) {
    Preference preference = scrollToKey(fragment, key);
    if (preference == null) {
      return false;
    }
    RecyclerView list = fragment.getListView();
    if (list != null) {
      list.post(() -> focusRow(fragment, list, preference, 0, true));
    }
    return list != null;
  }

  @SuppressLint("RestrictedApi")
  static void focusFirstPreference(TalkbackBaseFragment fragment) {
    RecyclerView list = fragment.getListView();
    if (list == null || !(list.getAdapter() instanceof PreferenceGroupAdapter adapter)) {
      return;
    }
    for (int i = 0; i < adapter.getItemCount(); i++) {
      Preference preference = adapter.getItem(i);
      if (preference != null && preference.isSelectable() && preference.isEnabled()) {
        if (i > 0 && list.findViewHolderForAdapterPosition(i) == null) {
          list.scrollToPosition(i);
        }
        list.post(() -> focusRow(fragment, list, preference, 0, false));
        return;
      }
    }
  }

  @SuppressLint("RestrictedApi")
  private static void focusRow(
      TalkbackBaseFragment fragment,
      RecyclerView list,
      Preference preference,
      int attempt,
      boolean restoreInputFocus) {
    if (!fragment.isResumed() || !list.isAttachedToWindow() || fragment.getListView() != list) {
      clearPendingFocusTransfer();
      return;
    }
    if (list.getAdapter() instanceof PreferenceGroupAdapter adapter) {
      int position = adapter.getPreferenceAdapterPosition(preference);
      RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(position);
      if (holder != null) {
        View row = holder.itemView;
        if (restoreInputFocus) {
          row.requestFocus();
        }
        if (row.isAccessibilityFocused()) {
          markPendingFocusTransfer(POST_FOCUS_GUARD_MS);
          return;
        }
        TalkBackService service = TalkBackService.getInstance();
        if (service != null && service.isInstanceActive()) {
          int[] loc = new int[2];
          row.getLocationOnScreen(loc);
          Rect bounds = new Rect(loc[0], loc[1], loc[0] + row.getWidth(), loc[1] + row.getHeight());
          if (service.focusOwnWindowTarget(preference.getTitle(), bounds)) {
            markPendingFocusTransfer(POST_FOCUS_GUARD_MS);
            return;
          }
          if (attempt < 3) {
            list.postDelayed(
                () -> focusRow(fragment, list, preference, attempt + 1, restoreInputFocus), 60);
            return;
          }
        }
        row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
        markPendingFocusTransfer(POST_FOCUS_GUARD_MS);
        return;
      }
    }
    if (attempt < 3) {
      list.postDelayed(
          () -> focusRow(fragment, list, preference, attempt + 1, restoreInputFocus), 60);
    } else {
      clearPendingFocusTransfer();
    }
  }

  private SettingsSearchNavigation() {}
}
