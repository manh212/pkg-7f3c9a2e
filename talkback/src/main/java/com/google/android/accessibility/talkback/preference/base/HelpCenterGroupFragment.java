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
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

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
import com.google.android.accessibility.talkback.licensing.SupportNotifications;
import com.google.android.accessibility.talkback.training.TutorialInitiator;
import com.google.android.accessibility.utils.FormFactorUtils;

/** Main settings group holding the tutorial, the about page, logs and community entries. */
public class HelpCenterGroupFragment extends AdvancedSettingFragment {

  private boolean unreadReceiverRegistered;
  private final BroadcastReceiver unreadReceiver =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
          updateUnreadBadges();
        }
      };

  public HelpCenterGroupFragment() {
    super(R.xml.settings_group_help_center);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_group_help_center);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    assignTutorialIntent();
    Preference history = findPreference("pref_release_notes_history");
    if (history != null) {
      history.setOnPreferenceClickListener(pref -> {
        com.google.android.accessibility.talkback.update.ReleaseNotesHistory.open(requireActivity());
        return true;
      });
    }
    applyDeveloperEntries(AccountSession.isCachedDeveloper(requireContext()));
  }

  @Override
  public void onResume() {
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
    applyDeveloperEntries(AccountSession.isCachedDeveloper(ctx));
    updateUnreadBadges();
    SupportNotifications.checkNowAsync(ctx);
    AccountSession.checkDeveloperAsync(
        ctx,
        isDeveloper -> {
          if (getActivity() != null && isAdded()) {
            getActivity().runOnUiThread(() -> {
              if (isAdded()) {
                applyDeveloperEntries(isDeveloper);
                updateUnreadBadges();
              }
            });
          }
        });
  }

  @Override
  public void onPause() {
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

  private void updateUnreadBadges() {
    Context ctx = getContext();
    if (ctx == null || !isAdded()) {
      return;
    }
    Preference supportPref = findPreference("support_screen");
    if (supportPref != null) {
      supportPref.setSummary(
          HelpCenterUnreadStore.formatSummary(
              HelpCenterUnreadStore.count(ctx, HelpCenterUnreadStore.BUCKET_SUPPORT)));
    }
    Preference forumPref = findPreference("forum_open");
    if (forumPref != null) {
      forumPref.setSummary(
          HelpCenterUnreadStore.formatSummary(
              HelpCenterUnreadStore.count(ctx, HelpCenterUnreadStore.BUCKET_FORUM)));
    }
    Preference chatPref = findPreference("meridian_owner_private_chat");
    if (chatPref != null) {
      chatPref.setSummary(
          HelpCenterUnreadStore.formatSummary(
              HelpCenterUnreadStore.count(ctx, HelpCenterUnreadStore.BUCKET_CHAT)));
    }
  }

  private void applyDeveloperEntries(boolean isDeveloper) {
    Preference supportPref = findPreference("support_screen");
    if (supportPref != null) {
      supportPref.setIntent(null);
      supportPref.setFragment(LogAndReportsFragment.class.getName());
    }
    Preference chatPref = findPreference("meridian_owner_private_chat");
    if (chatPref != null) {
      chatPref.setTitle(
          isDeveloper
              ? "Tin nhắn người dùng"
              : getString(R.string.title_pref_owner_private_chat));
    }
  }

  /**
   * The Tutorial row opens the tutorial itself instead of an intermediate screen, so it carries
   * the tutorial intent and no fragment. {@link TalkBackPreferenceFragment} attaches {@link
   * TutorialAndHelpFragment} to this row while loading the screen, which would win over the
   * intent when tapped, so the fragment is detached again here. On TV the row keeps the
   * fragment behaviour it has today.
   */
  private void assignTutorialIntent() {
    if (FormFactorUtils.isAndroidTv()) {
      return;
    }
    final Preference prefTutorial = findPreferenceByResId(R.string.pref_tutorial_and_help_key);
    if (prefTutorial == null) {
      return;
    }
    prefTutorial.setFragment(null);
    prefTutorial.setIntent(TutorialInitiator.createTutorialIntent(getActivity()));
  }
}
