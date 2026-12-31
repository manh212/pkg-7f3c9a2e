/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.android.accessibility.talkback.preference.base;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import com.google.android.accessibility.utils.BatteryUsageTracker;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.TwoStatePreference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.report.DiagnosticsExport;
import com.google.android.accessibility.talkback.report.LatencyMeasurementSession;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DiagnosticsPreferenceActions {
  private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
  private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

  private DiagnosticsPreferenceActions() {}

  static void bind(PreferenceFragmentCompat fragment) {
    Preference export =
        fragment.findPreference(
            fragment.getString(R.string.pref_export_diagnostics_to_downloads_key));
    if (export != null) {
      export.setOnPreferenceClickListener(
          preference -> {
            Context appCtx = fragment.requireContext().getApplicationContext();
            if (!com.google.android.accessibility.talkback.licensing.AccountSession.isCachedDeveloper(appCtx)) {
              return true;
            }
            exportToDownloads(appCtx);
            return true;
          });
    }
    Preference copy =
        fragment.findPreference(fragment.getString(R.string.pref_copy_diagnostics_key));
    if (copy != null) {
      copy.setOnPreferenceClickListener(
          preference -> {
            Context appCtx = fragment.requireContext().getApplicationContext();
            if (!com.google.android.accessibility.talkback.licensing.AccountSession.isCachedDeveloper(appCtx)) {
              return true;
            }
            copyToClipboard(appCtx);
            return true;
          });
    }
    Preference delete =
        fragment.findPreference(fragment.getString(R.string.pref_delete_debug_log_key));
    if (delete != null) {
      delete.setOnPreferenceClickListener(
          preference -> {
            Context appCtx = fragment.requireContext().getApplicationContext();
            if (!com.google.android.accessibility.talkback.licensing.AccountSession.isCachedDeveloper(appCtx)) {
              return true;
            }
            deleteDebugLog(appCtx);
            return true;
          });
    }
  }

  /** Binds the opt-in battery profiler toggle and detailed report inside Developer Settings. */
  static void bindBatteryPreferences(PreferenceFragmentCompat fragment) {
    Context appCtx = fragment.requireContext().getApplicationContext();
    BatteryUsageTracker.syncEnabledFromPreferences(appCtx);

    TwoStatePreference toggle =
        fragment.findPreference(fragment.getString(R.string.pref_battery_profiler_enabled_key));
    Preference reportPref =
        fragment.findPreference(fragment.getString(R.string.pref_battery_usage_report_key));

    if (reportPref != null) {
      reportPref.setSummary(BatteryUsageTracker.buildShortSubtitle(appCtx));
      reportPref.setOnPreferenceClickListener(
          preference -> {
            showBatteryUsageDialog(fragment, reportPref);
            return true;
          });
    }
    if (toggle != null) {
      toggle.setOnPreferenceChangeListener(
          (preference, newValue) -> {
            boolean enabled = Boolean.TRUE.equals(newValue);
            BatteryUsageTracker.setEnabled(appCtx, enabled);
            if (reportPref != null) {
              reportPref.setSummary(BatteryUsageTracker.buildShortSubtitle(appCtx));
            }
            return true;
          });
    }
  }

  private static void exportToDownloads(Context context) {
    EXECUTOR.execute(
        () -> {
          boolean saved = DiagnosticsExport.INSTANCE.saveToDownloads(context);
          PreferencesActivityUtils.announceText(
              saved
                  ? R.string.message_diagnostics_saved_to_downloads
                  : R.string.message_diagnostics_save_failed,
              context);
        });
  }

  // Giới hạn an toàn dưới trần 1 MB của Android Binder để tránh TransactionTooLargeException
  // khi sao chép nhật ký dung lượng lớn vào bảng nhớ tạm.
  private static final int MAX_CLIPBOARD_CHARS = 200_000;
  private static final int CLIPBOARD_HEADER_CHARS = 40_000;

  private static void copyToClipboard(Context context) {
    Context appContext = context.getApplicationContext();
    ClipboardManager clipboard = appContext.getSystemService(ClipboardManager.class);
    String label = appContext.getString(R.string.title_pref_export_diagnostics);
    EXECUTOR.execute(
        () -> {
          String rawText = DiagnosticsExport.INSTANCE.build(appContext);
          boolean copied = false;
          if (clipboard != null) {
            try {
              clipboard.setPrimaryClip(ClipData.newPlainText(label, truncateForClipboard(rawText)));
              copied = true;
            } catch (RuntimeException ignored) {
              try {
                String shorter = truncateForClipboard(rawText, 80_000, 20_000);
                clipboard.setPrimaryClip(ClipData.newPlainText(label, shorter));
                copied = true;
              } catch (RuntimeException retryFailed) {
                copied = false;
              }
            }
          }
          int message = copied
              ? R.string.message_diagnostics_copied
              : R.string.message_diagnostics_save_failed;
          PreferencesActivityUtils.announceText(message, appContext);
        });
  }

  static String truncateForClipboard(String text) {
    return truncateForClipboard(text, MAX_CLIPBOARD_CHARS, CLIPBOARD_HEADER_CHARS);
  }

  static String truncateForClipboard(String text, int maxChars, int headerChars) {
    if (text == null || text.length() <= maxChars) {
      return text;
    }
    int tailChars = Math.max(0, maxChars - headerChars);
    int omitted = text.length() - headerChars - tailChars;
    return text.substring(0, headerChars)
        + "\n\n... [Đã cắt bớt "
        + omitted
        + " ký tự ở giữa để tránh lỗi TransactionTooLargeException; hãy dùng 'Xuất nhật ký' để lưu trọn tệp] ...\n\n"
        + text.substring(text.length() - tailChars);
  }

  private static final long RECENT_LOG_CLEAR_WINDOW_MS = 30_000L;
  private static volatile long lastLogClearedUptimeMs = 0L;

  /** Returns true if debug logs were cleared within the last 30 seconds. */
  public static boolean wasLogClearedRecently() {
    long cleared = lastLogClearedUptimeMs;
    return cleared > 0L && (SystemClock.uptimeMillis() - cleared) < RECENT_LOG_CLEAR_WINDOW_MS;
  }

  /** Exposed for unit testing. */
  public static void setLastLogClearedUptimeMsForTesting(long uptimeMs) {
    lastLogClearedUptimeMs = uptimeMs;
  }

  private static void deleteDebugLog(Context context) {
    EXECUTOR.execute(
        () -> {
          com.google.android.accessibility.talkback.livescreencontrol.LiveControlTrace.clear();
          boolean hadCrash = com.google.android.accessibility.talkback.report.CrashLog.recent(context) != null;
          com.google.android.accessibility.talkback.report.CrashLog.clear(context);
          boolean deleted = LogUtils.clearLogFiles() || hadCrash;
          if (deleted) {
            lastLogClearedUptimeMs = SystemClock.uptimeMillis();
          }
          if (SharedPreferencesUtils.getSharedPreferences(context)
              .getBoolean(LatencyExperiments.Feature.RESET_SESSION.key, false)) {
            MAIN_HANDLER.post(LatencyMeasurementSession::reset);
          }
          PreferencesActivityUtils.announceText(
              deleted
                  ? R.string.message_debug_log_deleted
                  : R.string.message_debug_log_nothing_to_delete,
              context);
        });
  }

  private static void showBatteryUsageDialog(
      PreferenceFragmentCompat fragment, Preference batteryPref) {
    Context uiContext = fragment.getContext();
    if (uiContext == null) {
      return;
    }
    Context appContext = uiContext.getApplicationContext();
    EXECUTOR.execute(
        () -> {
          String report = DiagnosticsExport.INSTANCE.buildBatteryReport(appContext);
          String subtitle = BatteryUsageTracker.buildShortSubtitle(appContext);
          MAIN_HANDLER.post(
              () -> {
                if (!fragment.isAdded()) {
                  return;
                }
                batteryPref.setSummary(subtitle);
                float density = uiContext.getResources().getDisplayMetrics().density;
                int pad = (int) (20 * density);
                TextView textView = new TextView(uiContext);
                textView.setText(report);
                textView.setTextIsSelectable(true);
                textView.setFocusable(true);
                textView.setPadding(pad, pad, pad, pad);
                ScrollView scroll = new ScrollView(uiContext);
                scroll.addView(textView);
                new AlertDialog.Builder(uiContext)
                    .setTitle(R.string.title_pref_battery_usage_report)
                    .setView(scroll)
                    .setPositiveButton(R.string.location_close, null)
                    .setNeutralButton(
                        R.string.button_battery_export_report,
                        (dialog, which) -> exportBatteryReport(appContext, report))
                    .setNegativeButton(
                        R.string.button_battery_reset_session,
                        (dialog, which) -> {
                          BatteryUsageTracker.resetSession(appContext);
                          batteryPref.setSummary(BatteryUsageTracker.buildShortSubtitle(appContext));
                          PreferencesActivityUtils.announceText(
                              R.string.message_battery_session_reset, appContext);
                        })
                    .show();
              });
        });
  }

  private static void exportBatteryReport(Context context, String report) {
    EXECUTOR.execute(
        () -> {
          boolean saved = DiagnosticsExport.INSTANCE.saveBatteryReportToDownloads(context, report);
          PreferencesActivityUtils.announceText(
              saved
                  ? R.string.message_battery_report_saved
                  : R.string.message_diagnostics_save_failed,
              context);
        });
  }
}
