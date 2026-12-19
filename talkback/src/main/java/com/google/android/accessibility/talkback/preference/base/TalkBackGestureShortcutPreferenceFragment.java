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

import static com.google.android.accessibility.utils.preference.PreferencesActivity.FRAGMENT_ARGS;
import static com.google.android.accessibility.utils.preference.PreferencesActivity.FRAGMENT_NAME;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.os.Build;
import android.os.Bundle;
import androidx.fragment.app.Fragment;
import android.text.TextUtils;
import androidx.annotation.Nullable;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceDialogFragmentCompat;
import androidx.preference.PreferenceGroup;
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.TalkBackSubSettings;
import com.google.android.accessibility.material.preference.AccessibilitySuitePreferenceCategory;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping;
import com.google.android.accessibility.talkback.gesture.ReverseSwipeSettings;
import com.google.android.accessibility.talkback.gesture.extended.ExtendedGestures;
import com.google.android.accessibility.talkback.training.TutorialInitiator;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayList;
import java.util.List;

/** Panel holding a set of shortcut preferences. Recreated when preset value changes. */
public class TalkBackGestureShortcutPreferenceFragment extends TalkbackBaseFragment {
  private static final String TAG = "TalkBackGestureShortcutPreferenceFragment";
  public static final String ACTION_SEARCH_QUERY = "settings_action_search_query";

  /** Preferences managed by this activity. */
  private SharedPreferences prefs;

  private boolean shouldUpdatePreferenceOnResume = false;
  private final List<GestureListPreference> searchableGestures = new ArrayList<>();

  public TalkBackGestureShortcutPreferenceFragment() {
    super(R.xml.gesture_preferences);
  }

  @Override
  public void onDisplayPreferenceDialog(Preference preference) {
    if (preference instanceof GestureListPreference) {
      // In createDialogFragment, we create PreferenceDialogFragmentCompat for Handset & Auto and
      // null for Wear.
      Fragment fragment = ((GestureListPreference) preference).createDialogFragment();
      if (fragment instanceof PreferenceDialogFragmentCompat) {
        PreferenceDialogFragmentCompat dialogFragment = (PreferenceDialogFragmentCompat) fragment;
        dialogFragment.setTargetFragment(this, 0);
        dialogFragment.show(getParentFragmentManager(), preference.getKey());
      } else {
        shouldUpdatePreferenceOnResume = true;
        // For wear and phone devices, instead of dialog, we use a new fragment to show the
        // available action items.
        Intent intent = new Intent(getContext(), TalkBackSubSettings.class);
        intent.putExtra(FRAGMENT_NAME, GesturePreferenceFragmentCompat.class.getCanonicalName());
        Bundle bundle =
            GesturePreferenceFragmentCompat.createBundleForFragmentArguments(
                (GestureListPreference) preference);
        intent.putExtra(FRAGMENT_ARGS, bundle);
        startActivity(intent);
      }
    } else {
      super.onDisplayPreferenceDialog(preference);
    }
  }

  private void openActionSearch() {
    openActionSearch("");
  }

  private void openActionSearch(String query) {
    List<GestureListPreference> gestures = new ArrayList<>();
    for (GestureListPreference gesture : searchableGestures) {
      if (gesture.isEnabled()) {
        gestures.add(gesture);
      }
    }
    if (gestures.isEmpty()) {
      return;
    }
    shouldUpdatePreferenceOnResume = true;
    Intent intent = new Intent(requireContext(), TalkBackSubSettings.class);
    intent.putExtra(FRAGMENT_NAME, GesturePreferenceFragmentCompat.class.getCanonicalName());
    intent.putExtra(
        FRAGMENT_ARGS, GesturePreferenceFragmentCompat.createBundleForGestureSearch(gestures, query));
    startActivity(intent);
  }

  private static void collectAssignableGestures(
      PreferenceGroup group, List<GestureListPreference> gestures) {
    for (int i = 0; i < group.getPreferenceCount(); i++) {
      Preference preference = group.getPreference(i);
      if (!preference.isVisible()) {
        continue;
      }
      if (preference instanceof GestureListPreference gesture) {
        if (gesture.isEnabled()) {
          gestures.add(gesture);
        }
      } else if (preference instanceof PreferenceGroup child) {
        collectAssignableGestures(child, gestures);
      }
    }
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_category_manage_gestures);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    Context context = getContext();

    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    Preference search = new Preference(context);
    search.setTitle(R.string.gesture_search_actions);
    search.setOrder(-1);
    search.setOnPreferenceClickListener(
        preference -> {
          openActionSearch();
          return true;
        });
    getPreferenceScreen().addPreference(search);

    boolean gestureSetEnabled =
        GestureShortcutMapping.isGestureSetEnabled(
            context,
            prefs,
            R.string.pref_multiple_gesture_set_key,
            R.bool.pref_multiple_gesture_set_default);

    @Nullable
    Preference gestureSetPreference = findPreference(getString(R.string.pref_gesture_set_key));
    if (gestureSetEnabled) {
      if (gestureSetPreference != null) {
        int gestureSet =
            SharedPreferencesUtils.getIntFromStringPref(
                prefs,
                getResources(),
                R.string.pref_gesture_set_key,
                R.string.pref_gesture_set_value_default);
        updatePreferenceKey(gestureSet);
      }
    } else if (gestureSetPreference != null) {
      getPreferenceScreen().removePreference(gestureSetPreference);
    }

    // Disable 2-finger swipe gestures which are reserved as 2-finger pass-through.
    if (FeatureSupport.isMultiFingerGestureSupported()) {
      String[] twoFingerPassThroughGestureSet =
          context.getResources().getStringArray(R.array.pref_2finger_pass_through_shortcut_keys);
      String[] summaries =
          context.getResources().getStringArray(R.array.pref_2finger_pass_through_shortcut_summary);
      if (twoFingerPassThroughGestureSet.length == summaries.length) {
        for (int i = 0; i < twoFingerPassThroughGestureSet.length; i++) {
          GestureListPreference twoFingerGesturePreference =
              findPreference(twoFingerPassThroughGestureSet[i]);
          if (twoFingerGesturePreference != null) {
            twoFingerGesturePreference.setEnabled(false);
            twoFingerGesturePreference.setSummaryWhenDisabled(
                context.getResources().getString(R.string.shortcut_not_customizable, summaries[i]));
          }
        }
      }
    }
    updateExtendedGestureVisibility();
    updateTwoFingerSwitches();
    updateSwipeTitles(getPreferenceScreen());
    searchableGestures.clear();
    collectAssignableGestures(getPreferenceScreen(), searchableGestures);
    collapseCategories();
  }

  private void updateSwipeTitles(PreferenceGroup group) {
    boolean reverse = ReverseSwipeSettings.isEnabled(prefs);
    for (int i = 0; i < group.getPreferenceCount(); i++) {
      Preference preference = group.getPreference(i);
      if (preference instanceof GestureListPreference) {
        String title = GestureShortcutMapping.getSwipePreferenceTitle(
            requireContext(), preference.getKey(), reverse);
        if (title != null) preference.setTitle(title);
      } else if (preference instanceof PreferenceGroup child) {
        updateSwipeTitles(child);
      }
    }
  }

  private void updateExtendedGestureVisibility() {
    boolean gestureSetEnabled = GestureShortcutMapping.isGestureSetEnabled(requireContext(), prefs,
        R.string.pref_multiple_gesture_set_key, R.bool.pref_multiple_gesture_set_default);
    int gestureSet = gestureSetEnabled
        ? SharedPreferencesUtils.getIntFromStringPref(prefs, getResources(),
            R.string.pref_gesture_set_key, R.string.pref_gesture_set_value_default)
        : 0;
    boolean threeEnabled = ExtendedGestures.isThreeFingerEnabled(prefs);
    boolean fourEnabled = ExtendedGestures.isFourFingerEnabled(prefs);

    Preference threeCat = findPreference(getString(R.string.pref_category_3finger_extended_shortcuts_key));
    if (threeCat != null) {
      threeCat.setVisible(threeEnabled);
    }
    for (int id = ExtendedGestures.FIRST_THREE_FINGER_ID;
        id <= ExtendedGestures.LAST_THREE_FINGER_ID; id++) {
      String key = GestureShortcutMapping.getPrefKeyWithGestureSet(
          getString(ExtendedGestures.key(id)), gestureSet);
      Preference extended = findPreference(key);
      if (extended != null) {
        extended.setVisible(threeEnabled);
      }
    }

    Preference fourCat = findPreference(getString(R.string.pref_category_4finger_extended_shortcuts_key));
    if (fourCat != null) {
      fourCat.setVisible(fourEnabled);
    }
    for (int id = ExtendedGestures.FIRST_FOUR_FINGER_ID;
        id <= ExtendedGestures.LAST_FOUR_FINGER_ID; id++) {
      String key = GestureShortcutMapping.getPrefKeyWithGestureSet(
          getString(ExtendedGestures.key(id)), gestureSet);
      Preference extended = findPreference(key);
      if (extended != null) {
        extended.setVisible(fourEnabled);
      }
    }
  }

  private void updateTwoFingerSwitches() {
    boolean supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
    if (!supported) {
      Preference rotation =
          findPreference(getString(R.string.pref_two_finger_rotation_key));
      if (rotation != null) {
        rotation.setEnabled(false);
        rotation.setSummary(R.string.extended_gestures_unsupported);
      }
    }
    for (String prefKey : new String[] {
        ExtendedGestures.ENABLED_THREE_FINGER, ExtendedGestures.ENABLED_FOUR_FINGER}) {
      Preference extended = findPreference(prefKey);
      if (extended != null) {
        extended.setEnabled(supported);
        if (!supported) {
          extended.setSummary(R.string.extended_gestures_unsupported);
        }
      }
    }
  }

  @Override
  public void onResume() {
    super.onResume();
    prefs.registerOnSharedPreferenceChangeListener(onSharedPreferenceChangeListener);
    updatePreferencesOnResume();
    updateExtendedGestureVisibility();
    updateTwoFingerSwitches();
    updateSwipeTitles(getPreferenceScreen());
    searchableGestures.clear();
    collectAssignableGestures(getPreferenceScreen(), searchableGestures);
    Bundle arguments = getArguments();
    if (arguments != null && arguments.containsKey(ACTION_SEARCH_QUERY)) {
      String query = arguments.getString(ACTION_SEARCH_QUERY, "");
      arguments.remove(ACTION_SEARCH_QUERY);
      if (getView() != null) {
        getView().post(() -> {
          if (isAdded()) {
            openActionSearch(query);
          }
        });
      }
    }
  }

  private void updatePreferencesOnResume() {
    if (!shouldUpdatePreferenceOnResume) {
      return;
    }
    int gestureSet =
        SharedPreferencesUtils.getIntFromStringPref(
            prefs,
            getResources(),
            R.string.pref_gesture_set_key,
            R.string.pref_gesture_set_value_default);
    updatePreferenceKey(gestureSet);
    shouldUpdatePreferenceOnResume = false;
  }

  @Override
  public void onPause() {
    super.onPause();
    prefs.unregisterOnSharedPreferenceChangeListener(onSharedPreferenceChangeListener);
  }

  /** Listener for preference changes. */
  private final OnSharedPreferenceChangeListener onSharedPreferenceChangeListener =
      (prefs, key) -> {
        if (getActivity() == null) {
          LogUtils.w(
              TAG, "Fragment is not attached to activity, do not update verbosity setting page.");
          return;
        }
        if (TextUtils.equals(key, getString(R.string.pref_gesture_set_key))) {
          ListPreference preference =
              (ListPreference) findPreference(getString(R.string.pref_gesture_set_key));

          String newValueString =
              prefs.getString(
                  getString(R.string.pref_gesture_set_key),
                  getString(R.string.pref_gesture_set_value_default));
          if (preference != null) {
            preference.setValue(newValueString);
          }

          updatePreferenceKey(Integer.parseInt(newValueString));
        } else if (key == null || TextUtils.equals(key, ReverseSwipeSettings.KEY)) {
          updateSwipeTitles(getPreferenceScreen());
        } else if (ExtendedGestures.isPreferenceKey(key)) {
          updateExtendedGestureVisibility();
        }
      };

  private void updatePreferenceKeyForGesture(
      AccessibilitySuitePreferenceCategory category, int gestureSet) {
    int count = category.getPreferenceCount();

    for (int i = 0; i < count; i++) {
      Preference preference = category.getPreference(i);
      if (preference instanceof GestureListPreference) {
        GestureListPreference gesture = (GestureListPreference) preference;
        String key =
            GestureShortcutMapping.getPrefKeyWithGestureSet(preference.getKey(), gestureSet);
        gesture.setKey(key);
        gesture.setSummary(
            GestureShortcutMapping.getActionString(
                getContext(), prefs.getString(key, gesture.getDefaultValue())));
      }
    }
  }

  private void updatePreferenceKey(int gestureSet) {
    PreferenceGroup root = getPreferenceScreen();
    int count = root.getPreferenceCount();
    for (int i = 0; i < count; i++) {
      Preference preference = root.getPreference(i);
      if (preference instanceof AccessibilitySuitePreferenceCategory) {
        updatePreferenceKeyForGesture(
            (AccessibilitySuitePreferenceCategory) preference, gestureSet);
      }
    }
  }


}
