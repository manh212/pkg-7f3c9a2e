package com.google.android.accessibility.talkback.preference.base;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import androidx.core.content.ContextCompat;
import androidx.preference.Preference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.licensing.AccountSession;
import com.google.android.accessibility.talkback.licensing.HelpCenterUnreadStore;
import com.google.android.accessibility.talkback.licensing.SupportActivity;
import com.google.android.accessibility.talkback.licensing.SupportNotifications;

public final class LogAndReportsFragment extends TalkbackBaseFragment {
  private boolean unreadReceiverRegistered;
  private final BroadcastReceiver unreadReceiver =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
          updateUnreadBadge();
        }
      };

  public LogAndReportsFragment() { super(R.xml.log_and_reports_preferences); }
  @Override public CharSequence getTitle() { return getText(R.string.support_title); }
  @Override public void onCreatePreferences(Bundle state, String key) {
    super.onCreatePreferences(state, key);
    DiagnosticsPreferenceActions.bind(this);
    bind("support_compose", true, false);
    bind("support_latest_log", true, true);
    bind("support_inbox", false, false);
    applyDeveloperVisibility(AccountSession.isCachedDeveloper(requireContext()));
  }

  @Override public void onResume() {
    super.onResume();
    Context ctx = requireContext();
    if (!unreadReceiverRegistered) {
      try {
        ContextCompat.registerReceiver(
            ctx,
            unreadReceiver,
            new IntentFilter(HelpCenterUnreadStore.ACTION_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED);
        unreadReceiverRegistered = true;
      } catch (RuntimeException ignored) {
        // Before Android 13 ContextCompat requires the dynamic-receiver permission to be
        // visible to PackageManager; if it is not, badges still refresh on resume.
      }
    }
    applyDeveloperVisibility(AccountSession.isCachedDeveloper(ctx));
    updateUnreadBadge();
    SupportNotifications.checkNowAsync(ctx);
    AccountSession.checkDeveloperAsync(
        ctx,
        isDeveloper -> {
          if (getActivity() != null && isAdded()) {
            getActivity().runOnUiThread(() -> {
              if (isAdded()) {
                applyDeveloperVisibility(isDeveloper);
                updateUnreadBadge();
              }
            });
          }
        });
  }

  @Override public void onPause() {
    Context ctx = getContext();
    if (ctx != null && unreadReceiverRegistered) {
      try {
        ctx.unregisterReceiver(unreadReceiver);
      } catch (IllegalArgumentException ignored) {
      }
      unreadReceiverRegistered = false;
    }
    super.onPause();
  }

  private void updateUnreadBadge() {
    Context ctx = getContext();
    if (ctx == null || !isAdded()) {
      return;
    }
    Preference inbox = findPreference("support_inbox");
    if (inbox != null) {
      inbox.setSummary(
          HelpCenterUnreadStore.formatSummary(
              HelpCenterUnreadStore.count(ctx, HelpCenterUnreadStore.BUCKET_SUPPORT)));
    }
  }

  private void applyDeveloperVisibility(boolean isDeveloper) {
    Preference compose = findPreference("support_compose");
    if (compose != null) compose.setVisible(!isDeveloper);
    Preference latestLog = findPreference("support_latest_log");
    if (latestLog != null) latestLog.setVisible(!isDeveloper);
    Preference inbox = findPreference("support_inbox");
    if (inbox != null) {
      inbox.setTitle(
          isDeveloper ? "Thư báo lỗi và nhật ký người dùng" : getString(R.string.support_inbox));
    }
    Preference export = findPreference(getString(R.string.pref_export_diagnostics_to_downloads_key));
    if (export != null) export.setVisible(isDeveloper);
    Preference copy = findPreference(getString(R.string.pref_copy_diagnostics_key));
    if (copy != null) copy.setVisible(isDeveloper);
    Preference delete = findPreference(getString(R.string.pref_delete_debug_log_key));
    if (delete != null) delete.setVisible(isDeveloper);
  }

  private void bind(String key, boolean compose, boolean log) {
    Preference preference = findPreference(key);
    if (preference != null) preference.setIntent(new Intent(requireContext(), SupportActivity.class)
        .putExtra("compose", compose).putExtra("latestLog", log));
  }
}
