/*
 * Copyright 2010 Google Inc.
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

import static com.google.android.accessibility.talkback.trainingcommon.TrainingUtils.GUP_SUPPORT_PORTAL_URL;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import androidx.core.content.ContextCompat;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.provider.Settings;
import androidx.lifecycle.ViewModelProvider;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import com.google.android.accessibility.talkback.licensing.AccountSession;
import com.google.android.accessibility.talkback.licensing.HelpCenterUnreadStore;
import com.google.android.accessibility.talkback.licensing.SupportNotifications;
import androidx.preference.Preference.OnPreferenceChangeListener;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceGroupAdapter;
import androidx.preference.PreferenceScreen;
import androidx.preference.TwoStatePreference;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.RecyclerViewAccessibilityDelegate;
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils;
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.HatsRequesterViewModel;
import com.google.android.accessibility.talkback.HatsSurveyRequester;
import com.google.android.accessibility.talkback.HelpAndFeedbackUtils;
import com.google.android.accessibility.talkback.NotificationActivity;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.selector.SelectorGroupManager;
import com.google.android.accessibility.talkback.backup.SettingsBackup;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.actor.ImageCaptioner;
import com.google.android.accessibility.talkback.preference.base.PreferenceActionHelper.WebPage;
import com.google.android.accessibility.talkback.quickactions.QuickActionSections;
import com.google.android.accessibility.talkback.quickactions.SettingsQuickActions;
import com.google.android.accessibility.talkback.recognition.LiveRecognition;
import com.google.android.accessibility.talkback.training.OnboardingInitiator;
import com.google.android.accessibility.talkback.trainingcommon.tv.TvTutorialInitiator;
import com.google.android.accessibility.talkback.trainingcommon.tv.VendorConfigReader;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.NetworkUtils;
import com.google.android.accessibility.utils.PreferenceSettingsUtils;
import com.google.android.accessibility.utils.SettingsUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.monitor.InputDeviceMonitor;
import java.util.Optional;

/** Fragment that holds the preference of Talkback settings. */
public class TalkBackPreferenceFragment extends TalkbackBaseFragment {
  private Context context;
  private SharedPreferences prefs;
  private SettingsMetricStore settingsMetricStore;
  private SettingsSearchController settingsSearch;
  private String searchQuery = "";
  private PreferenceScreen rootSearchScreen;

  private Optional<HatsSurveyRequester> hatsSurveyRequester;
  private boolean unreadReceiverRegistered;
  private final BroadcastReceiver unreadReceiver =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
          updateCenterNotificationBadges();
        }
      };

  public TalkBackPreferenceFragment() {
    super(R.xml.preferences);
  }

  protected TalkBackPreferenceFragment(int preferenceResId) {
    super(preferenceResId);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.talkback_preferences_title);
  }

  @Override
  public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
    if (getXmlResId() == R.xml.preferences && rootSearchScreen != null) {
      setPreferenceScreen(rootSearchScreen);
    }
    View preferences = super.onCreateView(inflater, container, savedInstanceState);
    if (getXmlResId() != R.xml.preferences) {
      return preferences;
    }
    attachQuickActionFocusTracker();
    if (savedInstanceState != null) {
      searchQuery = savedInstanceState.getString("settings_search_query", searchQuery);
    }
    settingsSearch = new SettingsSearchController(this, searchQuery);
    return settingsSearch.wrap(preferences);
  }

  /**
   * Publishes the focused main-screen row's section as the quick-actions section, so the
   * Actions reading control offers that section's actions without entering it. Only the main
   * screen tracks focus: inside a sub-screen no quick actions are offered at all.
   */
  private void attachQuickActionFocusTracker() {
    RecyclerView listView = getListView();
    if (listView == null) {
      return;
    }
    RecyclerViewAccessibilityDelegate existingDelegate = listView.getCompatAccessibilityDelegate();
    listView.setAccessibilityDelegateCompat(
        new RecyclerViewAccessibilityDelegate(listView) {
          @Override
          public AccessibilityDelegateCompat getItemDelegate() {
            return existingDelegate != null
                ? existingDelegate.getItemDelegate()
                : super.getItemDelegate();
          }

          @Override
          public boolean onRequestSendAccessibilityEvent(
              ViewGroup host, View child, AccessibilityEvent event) {
            if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
              publishSectionForRow(child);
            } else if (event.getEventType()
                == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED) {
              SettingsQuickActions.setCurrentSection(null);
            }
            return super.onRequestSendAccessibilityEvent(host, child, event);
          }
        });
  }

  /** Publishes the section of the focused row, or clears it when the row opens no section. */
  private void publishSectionForRow(View rowView) {
    RecyclerView listView = getListView();
    if (listView == null) {
      SettingsQuickActions.setCurrentSection(null);
      return;
    }
    int position = listView.getChildAdapterPosition(rowView);
    if (position == RecyclerView.NO_POSITION) {
      SettingsQuickActions.setCurrentSection(null);
      return;
    }
    RecyclerView.Adapter<?> adapter = listView.getAdapter();
    if (!(adapter instanceof PreferenceGroupAdapter)) {
      SettingsQuickActions.setCurrentSection(null);
      return;
    }
    Preference preference = ((PreferenceGroupAdapter) adapter).getItem(position);
    SettingsQuickActions.setCurrentSection(
        QuickActionSections.forMainScreenRow(preference, rootSearchScreen));
  }

  @Override
  public void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    outState.putString("settings_search_query", settingsSearch == null ? searchQuery : settingsSearch.query());
  }

  /**
   * Loads the preferences from the XML preference definition and defines an
   * onPreferenceChangeListener
   */
  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    Preference selectorPref =
        findPreference(getString(R.string.pref_category_manage_selector_menu_key));
    if (selectorPref != null && SelectorGroupManager.isSupported()) {
      selectorPref.setTitle(R.string.selector_groups_title);
      selectorPref.setFragment(SelectorGroupsFragment.class.getName());
    }
    if (getXmlResId() == R.xml.preferences) {
      rootSearchScreen = getPreferenceScreen();
    }

    context = getContext();
    if (context == null) {
      return;
    }

    if (!LiveRecognition.isSupported(context)) {
      Preference liveRecognition = findPreference("pref_live_recognition_screen");
      if (liveRecognition != null) {
        liveRecognition.setVisible(false);
      }
    }
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    settingsMetricStore = new SettingsMetricStore(context);

    fixListSummaries(getPreferenceScreen());

    HatsRequesterViewModel viewModel =
        new ViewModelProvider(getActivity()).get(HatsRequesterViewModel.class);
    hatsSurveyRequester = Optional.ofNullable(viewModel.getHatsSurveyRequester());
    hatsSurveyRequester.ifPresent(
        listener -> listener.setOnSurveyAvailableListener(() -> updateSurveyOption()));

    assignNewFeaturesIntent();

    // Changes title from Sound and Vibration to Sound if this device doesn't support vibration.
    if (!FeatureSupport.isVibratorSupported(context)) {
      Preference preference = findPreferenceByResId(R.string.pref_sound_and_vibration_key);
      if (preference != null) {
        preference.setTitle(R.string.title_pref_sound);
      }
    }

    updatePhysicalKeyboardPreference();


    if (FormFactorUtils.isAndroidTv()) {
      Preference preference = findPreferenceByResId(R.string.pref_tutorial_and_help_key);
      if (preference != null) {
        preference.setTitle(
            TvTutorialInitiator.shouldShowTraining(VendorConfigReader.retrieveConfig(context))
                ? R.string.title_pref_category_tutorial
                : R.string.title_pref_category_help_no_tutorial);
        preference.setFragment(TutorialAndHelpFragment.class.getName());
      }
    } else {
      updateTutorialAndHelpPreferencesForPhoneOrTablet();
    }

    // During setup, do not allow user access below settings.
    if (!SettingsUtils.allowLinksOutOfSettings(context)) {
      removePreference(R.string.pref_category_group_apps_key, R.string.pref_manage_labels_key);
    }

    if (!ImageCaptioner.supportsImageCaption(context)) {
      removePreference(
          R.string.pref_category_group_screen_info_key, R.string.pref_auto_image_captioning_key);
      removePreference(
          R.string.pref_category_group_screen_info_key, R.string.pref_on_device_ai_key);
    }
    SettingsBackup.setUpPreferences(this);
  }

  private void updateTutorialAndHelpPreferencesForPhoneOrTablet() {
    Preference preference = findPreferenceByResId(R.string.pref_tutorial_and_help_key);
    if (preference != null) {
      preference.setFragment(TutorialAndHelpFragment.class.getName());
    }
    preference = findPreferenceByResId(R.string.pref_help_and_feedback_key);
    if (preference != null) {
      if (HelpAndFeedbackUtils.supportsHelpAndFeedback(context)) {
        preference.setOnPreferenceClickListener(
            preference1 -> {
              HelpAndFeedbackUtils.launchHelpAndFeedback(getActivity());
              return true;
            });
      } else {
        preference.setTitle(R.string.title_pref_help);
        PreferenceActionHelper.assignWebIntentToPreference(this, preference, WebPage.WEB_PAGE_HELP);
      }
    }
    preference = findPreferenceByResId(R.string.pref_gup_key);
    if (preference != null) {
      preference.setOnPreferenceClickListener(
          gUpPreference -> {
            if (NetworkUtils.isNetworkConnected(context)) {
              settingsMetricStore.onGupPreferenceClicked();
            }
            return false;
          });
      Intent intent = new Intent(Intent.ACTION_VIEW);
      intent.setData(Uri.parse(GUP_SUPPORT_PORTAL_URL));
      preference.setIntent(intent);
    }
  }

  private void updatePhysicalKeyboardPreference() {
    Preference preference = findPreferenceByResId(R.string.pref_physical_keyboard_key);
    if (preference == null) {
      return;
    }

    // Assign physical keyboard settings if it is available.
    InputDeviceMonitor inputDeviceMonitor = new InputDeviceMonitor(context);
    if (inputDeviceMonitor.hasPhysicalKeyboard()) {
      Intent intent = new Intent(Settings.ACTION_HARD_KEYBOARD_SETTINGS);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
      if (PreferenceSettingsUtils.canHandleIntent(context, intent)) {
        preference.setIntent(intent);
      }
    } else {
      removePreference(
          R.string.pref_category_group_typing_key, R.string.pref_physical_keyboard_key);
    }
  }

  @Override
  public void onResume() {
    super.onResume();
    Context ctx = getContext();
    Preference renewalShortcut = findPreference("pref_payment_renewal_shortcut");
    if (renewalShortcut != null && ctx != null) {
      renewalShortcut.setVisible(AccountSession.isExpiringOrExpired(ctx, 3));
    }
    if (ctx != null && !unreadReceiverRegistered) {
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
    updateCenterNotificationBadges();
    if (ctx != null) {
      SupportNotifications.checkNowAsync(ctx);
    }
    updateSurveyOption();
    updatePhysicalKeyboardPreference();
    updateTtsOverlay();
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

  private void updateCenterNotificationBadges() {
    Context ctx = getContext();
    if (ctx == null || !isAdded()) {
      return;
    }
    Preference helpCenter = findPreferenceByResId(R.string.pref_settings_group_help_center_key);
    if (helpCenter != null) {
      helpCenter.setSummary(
          HelpCenterUnreadStore.formatSummary(HelpCenterUnreadStore.totalHelpCenterCount(ctx)));
    }
    Preference accountCenter = findPreference("pref_account_center");
    if (accountCenter != null) {
      accountCenter.setSummary(
          HelpCenterUnreadStore.formatSummary(
              HelpCenterUnreadStore.count(ctx, HelpCenterUnreadStore.BUCKET_ACCOUNT)));
    }
  }

  @Override
  public void onDestroyView() {
    if (settingsSearch != null) {
      searchQuery = settingsSearch.query();
      settingsSearch.stop();
      settingsSearch = null;
    }
    super.onDestroyView();
    hatsSurveyRequester.ifPresent(requester -> requester.setOnSurveyAvailableListener(null));
  }

  private void removePreference(int categoryKeyId, int preferenceKeyId) {
    final PreferenceGroup category = (PreferenceGroup) findPreferenceByResId(categoryKeyId);
    if (category != null) {
      PreferenceSettingsUtils.hidePreference(context, category, preferenceKeyId);
    }
  }

  private void assignNewFeaturesIntent() {
    final Preference prefNewFeatures =
        findPreferenceByResId(R.string.pref_new_feature_in_talkback_entry_point_key);

    if (prefNewFeatures == null) {
      return;
    }

    if (FormFactorUtils.isAndroidTv() || FormFactorUtils.isAndroidXr()) {
      return;
    }

    Intent newFeatureIntent;
    if (FormFactorUtils.isAndroidWear()) {
      newFeatureIntent =
          NotificationActivity.createStartIntent(
              context,
              R.string.wear_new_feature_page_title,
              R.string.wear_new_feature_page_content,
              Integer.MIN_VALUE,
              R.string.wear_new_feature_page_button_content_description,
              /* url= */ null);
    } else {
      newFeatureIntent = OnboardingInitiator.createOnboardingIntentForSettings(context);
    }
    prefNewFeatures.setIntent(newFeatureIntent);
  }

  private void updateSurveyOption() {
    final Preference prefSurvey =
        findPreferenceByResId(R.string.pref_survey_setting_entry_point_key);

    if (prefSurvey == null) {
      return;
    }

    if (hatsSurveyRequester.isEmpty()) {
      prefSurvey.setVisible(false);
      return;
    }

    if (!hatsSurveyRequester.get().isSurveyAvailable()) {
      prefSurvey.setVisible(false);
      return;
    }

    prefSurvey.setVisible(true);
    prefSurvey.setOnPreferenceClickListener(
        preference -> {
          hatsSurveyRequester.ifPresent(
              requester -> {
                boolean unused = requester.presentCachedSurvey();
              });
          prefSurvey.setVisible(false);
          return true;
        });
  }

  private void updateTtsOverlay() {
    final TwoStatePreference preference =
        (TwoStatePreference) findPreferenceByResId(R.string.pref_tts_overlay_key);
    if (preference == null) {
      return;
    }
    boolean prefValue =
        SharedPreferencesUtils.getBooleanPref(
            prefs,
            context.getResources(),
            R.string.pref_tts_overlay_key,
            context.getResources().getBoolean(R.bool.pref_tts_overlay_default));
    if (prefValue == preference.isChecked()) {
      return;
    }
    preference.setChecked(prefValue);
  }

  /**
   * Since the "%s" summary is currently broken, this sets the preference change listener for all
   * {@link ListPreference} views to fill in the summary with the current entry value.
   */
  private void fixListSummaries(PreferenceGroup group) {
    if (group == null) {
      return;
    }

    final int count = group.getPreferenceCount();

    for (int i = 0; i < count; i++) {
      final Preference preference = group.getPreference(i);

      if (preference instanceof PreferenceGroup) {
        fixListSummaries((PreferenceGroup) preference);
      } else if (preference instanceof ListPreference) {
        // First make sure the current summary is correct, then set the
        // listener. This is necessary for summaries to show correctly
        // on SDKs < 14.
        preferenceChangeListener.onPreferenceChange(
            preference, ((ListPreference) preference).getValue());

        preference.setOnPreferenceChangeListener(preferenceChangeListener);
      }
    }
  }

  /**
   * Listens for preference changes and updates the summary to reflect the current setting. This
   * shouldn't be necessary, since preferences are supposed to automatically do this when the
   * summary is set to "%s".
   */
  private final OnPreferenceChangeListener preferenceChangeListener =
      new OnPreferenceChangeListener() {
        @Override
        public boolean onPreferenceChange(Preference preference, Object newValue) {
          if (preference instanceof ListPreference && newValue instanceof String) {
            final ListPreference listPreference = (ListPreference) preference;
            if (listPreference.getSummaryProvider() != null) {
              return true;
            }
            final int index = listPreference.findIndexOfValue((String) newValue);
            final CharSequence[] entries = listPreference.getEntries();

            // Ignore Setting speech rate summary.
            if (listPreference
                .getKey()
                .equals(getContext().getString(R.string.pref_speech_rate_key))) {
              return true;
            }

            if (index >= 0 && index < entries.length) {
              preference.setSummary(entries[index].toString().replaceAll("%", "%%"));
            } else {
              preference.setSummary("");
            }
          }

          return true;
        }
      };
}
