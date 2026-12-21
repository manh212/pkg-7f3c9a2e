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

package com.google.android.accessibility.talkback.preference;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityEvent;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentOnAttachListener;
import androidx.fragment.app.FragmentTransaction;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeProviderCompat;
import androidx.core.view.ViewCompat;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.accessibility.talkback.HatsSurveyRequester;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.appstore.KeyboardStoreFragment;
import com.google.android.accessibility.talkback.appstore.PluginFragmentFactory;
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlFragment;
import com.google.android.accessibility.talkback.migration.MigrationFiles;
import com.google.android.accessibility.talkback.preference.base.DeveloperPrefFragment;
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment;
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment;
import com.google.android.accessibility.talkback.preference.base.SettingsSearchIndex;
import com.google.android.accessibility.talkback.preference.base.SettingsSearchNavigation;
import com.google.android.accessibility.talkback.preference.base.TalkBackGestureShortcutPreferenceFragment;
import com.google.android.accessibility.talkback.preference.search.TalkBackSearchIndexablesProvider;
import com.google.android.accessibility.talkback.tutorial.SettingsTourController;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.PackageManagerUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper;
import com.google.android.accessibility.utils.preference.PreferencesActivity;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.Locale;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Activity used to set TalkBack's service preferences.
 *
 * <p>Never change preference types. This is because of AndroidManifest.xml setting
 * android:restoreAnyVersion="true", which supports restoring preferences from a new play-store
 * installed talkback onto a clean device with older bundled talkback.
 * REFERTO
 */
public class TalkBackPreferencesActivity extends PreferencesActivity
    implements PreferenceFragmentCompat.OnPreferenceStartFragmentCallback,
        FragmentOnAttachListener {

  private static final String TAG = "PreferencesActivity";
  private static final String KEY_DEVELOPER_NOTICE_ACCEPTED = "developer_notice_accepted";

  private HatsSurveyRequester hatsSurveyRequester;
  private boolean createShortcutDown;

  private static volatile int infoOpens;
  private static volatile int launcherOpens;

  private static void recordSettingsOpen(@Nullable Intent intent) {
    if (intent == null || !Intent.ACTION_MAIN.equals(intent.getAction())) return;
    if (intent.hasCategory(Intent.CATEGORY_INFO)) infoOpens++;
    else if (intent.hasCategory(Intent.CATEGORY_LAUNCHER)) launcherOpens++;
  }

  public static String launchSummary() {
    return "Settings MAIN info=" + infoOpens + " launcher=" + launcherOpens;
  }

  private void assignSearchFragment(Intent intent) {
    if (TalkBackSearchIndexablesProvider.isFromSearchIndexablesContract(intent)) {
      TalkBackSearchIndexablesProvider.assignToFragmentFromSearch(intent);
    }
  }

  @Override
  protected void onCreate(@Nullable Bundle savedInstanceState) {
    // Must be called before super.onCreate
    assignSearchFragment(getIntent());
    fillDefaultFragmentNameIfNecessary();
    getSupportFragmentManager().setFragmentFactory(
        new PluginFragmentFactory(getSupportFragmentManager().getFragmentFactory()));
    getSupportFragmentManager().addFragmentOnAttachListener(this);
    getSupportFragmentManager()
        .registerFragmentLifecycleCallbacks(
            new FragmentManager.FragmentLifecycleCallbacks() {
              @Override
              public void onFragmentViewCreated(
                  FragmentManager fm, Fragment fragment, View view, Bundle savedInstanceState) {
                if (fragment instanceof PreferenceFragmentCompat) {
                  PreferenceFragmentCompat preferences = (PreferenceFragmentCompat) fragment;
                  view.post(() -> hookSettingsTourList(preferences));
                }
              }
            },
            /* recursive= */ false);
    super.onCreate(savedInstanceState);
    if (savedInstanceState == null) recordSettingsOpen(getIntent());
    getWindow()
        .setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

    // Check RTL.
    boolean isLocaleRTL =
        TextUtils.getLayoutDirectionFromLocale(Locale.getDefault()) == View.LAYOUT_DIRECTION_RTL;
    boolean isRTL =
        getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;

    if (isLocaleRTL && !isRTL) {
      getWindow().getDecorView().setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
    }

    // Request the HaTS.
    if (supportHatsSurvey()) {
      hatsSurveyRequester = new HatsSurveyRequester(this);
      hatsSurveyRequester.requestSurvey();

      HatsRequesterViewModel viewModel =
          new ViewModelProvider(this).get(HatsRequesterViewModel.class);
      viewModel.setHatsSurveyRequester(hatsSurveyRequester);
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    com.google.android.accessibility.talkback.licensing.ActivationReminder.resumeSettings(this);
    com.google.android.accessibility.talkback.licensing.AdminAnnouncement.resumeSettings(this);
  }

  @Override
  protected void onPause() {
    com.google.android.accessibility.talkback.licensing.ActivationReminder.pauseSettings(this);
    com.google.android.accessibility.talkback.licensing.AdminAnnouncement.pauseSettings(this);
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    SettingsTourController.stopTour(this);
    super.onDestroy();
    getSupportFragmentManager().removeFragmentOnAttachListener(this);
  }

  private void hookSettingsTourList(PreferenceFragmentCompat fragment) {
    RecyclerView list = fragment.getListView();
    if (list == null
        || ViewCompat.getAccessibilityDelegate(list) instanceof SettingsTourDelegate) {
      return;
    }
    ViewCompat.setAccessibilityDelegate(
        list, new SettingsTourDelegate(ViewCompat.getAccessibilityDelegate(list)));
  }

  /**
   * Reports accessibility focus moving between preference rows to the settings tour, so the
   * tour can narrate the section being explored. All other events pass through unchanged.
   */
  private static class SettingsTourDelegate extends AccessibilityDelegateCompat {
    private final AccessibilityDelegateCompat wrapped;

    SettingsTourDelegate(@Nullable AccessibilityDelegateCompat wrapped) {
      this.wrapped = wrapped;
    }

    @Override
    public void sendAccessibilityEvent(View host, int eventType) {
      if (wrapped != null) {
        wrapped.sendAccessibilityEvent(host, eventType);
      } else {
        super.sendAccessibilityEvent(host, eventType);
      }
    }

    @Override
    public boolean performAccessibilityAction(View host, int action, Bundle args) {
      if (wrapped != null) {
        return wrapped.performAccessibilityAction(host, action, args);
      }
      return super.performAccessibilityAction(host, action, args);
    }

    @Override
    public boolean dispatchPopulateAccessibilityEvent(View host, AccessibilityEvent event) {
      if (wrapped != null) {
        return wrapped.dispatchPopulateAccessibilityEvent(host, event);
      }
      return super.dispatchPopulateAccessibilityEvent(host, event);
    }

    @Override
    public void onPopulateAccessibilityEvent(View host, AccessibilityEvent event) {
      if (wrapped != null) {
        wrapped.onPopulateAccessibilityEvent(host, event);
      } else {
        super.onPopulateAccessibilityEvent(host, event);
      }
    }

    @Override
    public void onInitializeAccessibilityEvent(View host, AccessibilityEvent event) {
      if (wrapped != null) {
        wrapped.onInitializeAccessibilityEvent(host, event);
      } else {
        super.onInitializeAccessibilityEvent(host, event);
      }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(
        View host, AccessibilityNodeInfoCompat info) {
      if (wrapped != null) {
        wrapped.onInitializeAccessibilityNodeInfo(host, info);
      } else {
        super.onInitializeAccessibilityNodeInfo(host, info);
      }
    }

    @Override
    public AccessibilityNodeProviderCompat getAccessibilityNodeProvider(View host) {
      if (wrapped != null) {
        return wrapped.getAccessibilityNodeProvider(host);
      }
      return super.getAccessibilityNodeProvider(host);
    }

    @Override
    public boolean onRequestSendAccessibilityEvent(
        ViewGroup host, View child, AccessibilityEvent event) {
      if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
          && host instanceof RecyclerView) {
        RecyclerView list = (RecyclerView) host;
        View row = child;
        while (row.getParent() != null && row.getParent() != list
            && row.getParent() instanceof View) {
          row = (View) row.getParent();
        }
        int position = list.getChildAdapterPosition(row);
        if (position >= 0 && list.getAdapter() instanceof PreferenceGroupAdapter) {
          Preference preference = ((PreferenceGroupAdapter) list.getAdapter()).getItem(position);
          if (preference != null) {
            SettingsTourController.onPreferenceFocused(host.getContext(), preference.getKey());
          }
        }
      }
      if (wrapped != null) {
        return wrapped.onRequestSendAccessibilityEvent(host, child, event);
      }
      return super.onRequestSendAccessibilityEvent(host, child, event);
    }
  }

  @Override
  public boolean onPreferenceStartFragment(PreferenceFragmentCompat caller, Preference pref) {
    if (pref.getFragment() != null && caller instanceof TalkbackBaseFragment) {
      ((TalkbackBaseFragment) caller).rememberReturnFocus(pref.getKey());
    }
    if (DeveloperPrefFragment.class.getName().equals(pref.getFragment())) {
      openDeveloperSettings(pref);
      return true;
    }

    // Fall back to the default implementation in PreferenceFragmentCompat for other form factors.
    if (!FormFactorUtils.isAndroidWear()) {
      return false;
    }

    if (pref.getFragment() == null) {
      return false;
    }
    final Fragment fragment =
        getSupportFragmentManager()
            .getFragmentFactory()
            .instantiate(getClassLoader(), pref.getFragment());

    // WearPreferenceFragment couldn't be restored correctly, so we start a new Activity to
    // prevent the failure of UI restoration.
    if (fragment instanceof TalkbackBaseFragment) {
      Intent intent = new Intent(this, TalkBackSubSettings.class);
      intent.putExtra(FRAGMENT_NAME, pref.getFragment());
      intent.putExtra(FRAGMENT_ARGS, pref.getExtras());
      startActivity(intent);
      return true;
    }
    return false;
  }

  private void openDeveloperSettings(Preference preference) {
    ensureDeveloperAccess(() -> navigateToDeveloperSettings(preference));
  }

  private void ensureDeveloperAccess(Runnable navigate) {
    SharedPreferences appState =
        SharedPreferencesUtils.getSharedPreferences(this, MigrationFiles.STATE_PREFS);
    if (appState.getBoolean(KEY_DEVELOPER_NOTICE_ACCEPTED, false)) {
      navigate.run();
      return;
    }
    A11yAlertDialogWrapper.materialDialogBuilder(this, getSupportFragmentManager())
        .setTitle(R.string.title_developer_settings_notice)
        .setMessage(R.string.message_developer_settings_notice)
        .setNegativeButton(R.string.action_developer_settings_not_now, null)
        .setPositiveButton(
            R.string.action_developer_settings_continue,
            (dialog, which) -> {
              appState.edit().putBoolean(KEY_DEVELOPER_NOTICE_ACCEPTED, true).apply();
              navigate.run();
            })
        .create()
        .show();
  }

  public void openSearchResult(SettingsSearchIndex.Entry entry) {
    Runnable navigate =
        () -> {
          Bundle arguments = new Bundle(entry.arguments);
          if (!entry.key.isEmpty()) {
            arguments.putString(SettingsSearchNavigation.TARGET_KEY, entry.key);
          }
          if (!entry.actionQuery.isEmpty()) {
            arguments.putString(TalkBackGestureShortcutPreferenceFragment.ACTION_SEARCH_QUERY, entry.actionQuery);
          }
          Fragment destination =
              KeyboardStoreFragment.class.getName().equals(entry.fragment)
                  ? new KeyboardStoreFragment()
                  : getFragmentByName(entry.fragment);
          destination.setArguments(arguments);
          getSupportFragmentManager()
              .beginTransaction()
              .replace(getContainerId(), destination, getFragmentTag())
              .addToBackStack(null)
              .commit();
        };
    if (entry.developer) {
      ensureDeveloperAccess(navigate);
    } else {
      navigate.run();
    }
  }

  private void navigateToDeveloperSettings(Preference preference) {
    if (FormFactorUtils.isAndroidWear()) {
      Intent intent = new Intent(this, TalkBackSubSettings.class);
      intent.putExtra(FRAGMENT_NAME, preference.getFragment());
      intent.putExtra(FRAGMENT_ARGS, preference.getExtras());
      startActivity(intent);
      return;
    }
    PreferenceFragmentCompat fragment = getFragmentByName(preference.getFragment());
    fragment.setArguments(preference.getExtras());
    FragmentTransaction transaction = getSupportFragmentManager().beginTransaction();
    transaction
        .replace(getContainerId(), fragment, getFragmentTag())
        .addToBackStack(null)
        .commit();
  }

  @Override
  public boolean dispatchKeyEvent(KeyEvent keyEvent) {
    if (keyEvent.getKeyCode() == KeyEvent.KEYCODE_N) {
      if (keyEvent.getAction() == KeyEvent.ACTION_UP && createShortcutDown) {
        createShortcutDown = false;
        return true;
      }
      if (keyEvent.getAction() == KeyEvent.ACTION_DOWN && keyEvent.isCtrlPressed()
          && !keyEvent.isAltPressed() && !keyEvent.isShiftPressed() && !keyEvent.isMetaPressed()) {
        if (createShortcutDown) return true;
        Fragment current = getSupportFragmentManager().findFragmentById(getContainerId());
        if (current instanceof TalkbackBaseFragment
            && ((TalkbackBaseFragment) current).createNewItem()) {
          createShortcutDown = true;
          return true;
        }
      }
    }
    if ((keyEvent.getKeyCode() == KeyEvent.KEYCODE_BACK)
        && (keyEvent.getAction() == KeyEvent.ACTION_UP)
        && (hatsSurveyRequester != null)
        && (hatsSurveyRequester.handleBackKeyPress())) {
      return false;
    }
    return super.dispatchKeyEvent(keyEvent);
  }

  @Override
  public void onWindowFocusChanged(boolean hasFocus) {
    super.onWindowFocusChanged(hasFocus);
    if (hasFocus) createShortcutDown = false;
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    recordSettingsOpen(intent);
    assignSearchFragment(intent);
    fillDefaultFragmentNameIfNecessary();

    String fragmentName = intent.getStringExtra(FRAGMENT_NAME);
    PreferenceFragmentCompat fragment = getIntentFragment(fragmentName);
    fragment.setArguments(argumentsOf(intent));
    LogUtils.d(TAG, "onNewIntent/getContainerId()= %s", getContainerId());
    FragmentManager manager = getSupportFragmentManager();
    if (fragment instanceof TalkBackPreferenceFragment) {
      // The app icon, or another intent for the main screen, while settings are open: Back from the
      // main screen leaves settings, so nothing stays behind it, and a main screen already shown
      // stays as it is.
      if (manager.getBackStackEntryCount() > 0) {
        manager.popBackStackImmediate(
            manager.getBackStackEntryAt(0).getId(), FragmentManager.POP_BACK_STACK_INCLUSIVE);
      }
      if (!(manager.findFragmentById(getContainerId()) instanceof TalkBackPreferenceFragment)) {
        manager.beginTransaction().replace(getContainerId(), fragment, getFragmentTag()).commit();
      }
      return;
    }
    manager
        .beginTransaction()
        .replace(getContainerId(), fragment, getFragmentTag())
        // Add root page to back-history
        .addToBackStack(/* name= */ null)
        .commit();
  }

  @Override
  protected PreferenceFragmentCompat createPreferenceFragment() {
    Intent intent = getIntent();
    String fragmentName = null;
    if (intent != null) {
      fragmentName = intent.getStringExtra(FRAGMENT_NAME);
    }
    PreferenceFragmentCompat fragment = getIntentFragment(fragmentName);
    fragment.setArguments(argumentsOf(intent));
    return fragment;
  }

  /**
   * The fragment's arguments, empty when the intent has none. The activity is exported, and screens
   * that call requireArguments() would otherwise stop the screen reader, which shares the process.
   */
  private static Bundle argumentsOf(@Nullable Intent intent) {
    Bundle bundle = intent == null ? null : intent.getBundleExtra(FRAGMENT_ARGS);
    return bundle == null ? new Bundle() : bundle;
  }

  @Override
  public void onAttachFragment(FragmentManager fragmentManager, Fragment fragment) {
    if ((fragment instanceof TalkbackBaseFragment)
        && (!(fragment instanceof TalkBackPreferenceFragment))) {
      dismissHatsSurvey();
    }
  }

  private PreferenceFragmentCompat getIntentFragment(@Nullable String fragmentName) {
    if (!(this instanceof TalkBackSubSettings)
        && LiveScreenControlFragment.class.getName().equals(fragmentName)) {
      return new TalkBackPreferenceFragment();
    }
    return getFragmentByName(fragmentName);
  }

  private static PreferenceFragmentCompat getFragmentByName(@Nullable String fragmentName) {
    if (TextUtils.isEmpty(fragmentName)) {
      return new TalkBackPreferenceFragment();
    }

    try {
      Class<?> fragmentClass =
          Class.forName(
              fragmentName,
              false,
              TalkBackPreferencesActivity.class.getClassLoader());
      if (PreferenceFragmentCompat.class.isAssignableFrom(fragmentClass)) {
        return (PreferenceFragmentCompat) fragmentClass.getDeclaredConstructor().newInstance();
      }
      LogUtils.w(TAG, "Not a settings screen: %s", fragmentName);
    } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
      LogUtils.w(TAG, "Failed to load class: %s", fragmentName);
    }
    return new TalkBackPreferenceFragment();
  }

  // We try to fill the default fragment name for WearPreferenceActivity to initiate it for Wear.
  private void fillDefaultFragmentNameIfNecessary() {
    if (!FormFactorUtils.isAndroidWear()) {
      return;
    }
    Intent intent = getIntent();
    if (intent == null) {
      return;
    }
    String fragmentName = intent.getStringExtra(FRAGMENT_NAME);
    if (TextUtils.isEmpty(fragmentName)) {
      intent.putExtra(FRAGMENT_NAME, TalkBackPreferenceFragment.class.getCanonicalName());
    }
  }

  @Override
  protected boolean supportHatsSurvey() {
    // Platform should support Hats if GMS core is available.
    return PackageManagerUtils.hasGmsCorePackage(this);
  }

  /** Dismisses Hats survey. */
  private void dismissHatsSurvey() {
    if (hatsSurveyRequester != null) {
      hatsSurveyRequester.dismissSurvey();
      hatsSurveyRequester = null;
    }
  }

  /**
   * A {@link ViewModel} which encapsulates {@link HatsSurveyRequester} for use in TalkBack setting
   * fragments.
   */
  public static class HatsRequesterViewModel extends ViewModel {
    private HatsSurveyRequester hatsSurveyRequester;

    public HatsSurveyRequester getHatsSurveyRequester() {
      return hatsSurveyRequester;
    }

    public void setHatsSurveyRequester(HatsSurveyRequester hatsSurveyRequester) {
      this.hatsSurveyRequester = hatsSurveyRequester;
    }
  }

  /** Activity to launch TalkBack settings fragment. It is used only for wear. */
  public static class TalkBackSubSettings extends TalkBackPreferencesActivity {}
}
