/*
 * Copyright 2026 SandFly contributors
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

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;
import androidx.preference.Preference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.appstore.KeyboardStoreFragment;
import com.google.android.accessibility.talkback.appstore.MeridianLauncherActivity;
import com.google.android.accessibility.talkback.appstore.PluginManager;
import com.google.android.accessibility.talkback.appstore.PluginAppActivity;

/** Main settings group holding tools including clock, translation, text editor, and launcher settings. */
public class ToolsGroupFragment extends TalkBackPreferenceFragment {

  private static final String KEY_LAUNCHER_SETTINGS = "pref_meridian_launcher_settings";
  private static final String ACTION_OPEN_LAUNCHER_SETTINGS =
      "com.ngocnhi.meridian.ACTION_OPEN_SETTINGS";
  private static final String LAUNCHER_PLUGIN_ID = "meridian_launcher";
  private static final String KEY_PHONE = "pref_phone_tool";
  private static final String PHONE_PLUGIN_ID = "meridian_phone";
  private static final String KEY_RECORDER = "pref_recorder_tool";
  private static final String RECORDER_PLUGIN_ID = "meridian_recorder";
  private static final String KEY_CALCULATOR = "pref_calculator_tool";
  private static final String CALCULATOR_PLUGIN_ID = "casio_calculator";
  private static final String KEY_FILE_MANAGER = "pref_file_manager_tool";
  private static final String FILE_MANAGER_PLUGIN_ID = "meridian_file_manager";
  private static final String KEY_SMS = "pref_sms_tool";
  private static final String SMS_PLUGIN_ID = "meridian_sms";
  private static final String KEY_RADIO = "pref_radio_tool";
  private static final String RADIO_PLUGIN_ID = "meridian_radio";

  public ToolsGroupFragment() {
    super(R.xml.settings_group_tools);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_group_tools);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    bindTool(KEY_PHONE, PHONE_PLUGIN_ID);
    bindTool(KEY_RECORDER, RECORDER_PLUGIN_ID);
    bindTool(KEY_CALCULATOR, CALCULATOR_PLUGIN_ID);
    bindTool(KEY_FILE_MANAGER, FILE_MANAGER_PLUGIN_ID);
    bindTool(KEY_SMS, SMS_PLUGIN_ID);
    bindTool(KEY_RADIO, RADIO_PLUGIN_ID);
    refreshTools();
    Preference launcherPref = findPreference(KEY_LAUNCHER_SETTINGS);
    if (launcherPref != null) {
      Context context = getContext();
      boolean installed = context != null && PluginManager.isInstalled(context, LAUNCHER_PLUGIN_ID);
      launcherPref.setVisible(installed);
      if (installed) {
        launcherPref.setOnPreferenceClickListener(
            preference -> {
              openLauncherSettings();
              return true;
            });
      }
    }
  }

  @Override
  public void onResume() {
    super.onResume();
    refreshTools();
  }

  private void bindTool(String key, String pluginId) {
    Preference preference = findPreference(key);
    if (preference != null) {
      preference.setOnPreferenceClickListener(row -> openTool(pluginId));
    }
  }

  private void refreshTools() {
    refreshTool(KEY_PHONE, PHONE_PLUGIN_ID);
    refreshTool(KEY_RECORDER, RECORDER_PLUGIN_ID);
    refreshTool(KEY_CALCULATOR, CALCULATOR_PLUGIN_ID);
    refreshTool(KEY_FILE_MANAGER, FILE_MANAGER_PLUGIN_ID);
    refreshTool(KEY_SMS, SMS_PLUGIN_ID);
    refreshTool(KEY_RADIO, RADIO_PLUGIN_ID);
  }

  private void refreshTool(String key, String pluginId) {
    Preference preference = findPreference(key);
    Context context = getContext();
    if (preference != null) {
      preference.setVisible(
          context != null && PluginManager.isInstalled(context, pluginId));
    }
  }

  private boolean openTool(String pluginId) {
    Context context = getContext();
    if (context == null) return true;
    if (!PluginManager.isInstalled(context, pluginId)) {
      refreshTools();
      return true;
    }
    try {
      startActivity(PluginAppActivity.createIntent(context, pluginId));
    } catch (RuntimeException error) {
      Toast.makeText(context, R.string.store_tool_open_failed, Toast.LENGTH_SHORT).show();
    }
    return true;
  }

  private void openLauncherSettings() {
    Context context = getContext();
    if (context == null) return;
    if (PluginManager.isInstalled(context, LAUNCHER_PLUGIN_ID)) {
      try {
        Intent intent = new Intent(context, MeridianLauncherActivity.class);
        intent.setAction(ACTION_OPEN_LAUNCHER_SETTINGS);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
        return;
      } catch (RuntimeException ignored) {
        // Fall through to Home settings below if launcher component is unavailable.
      }
    }
    if (isAdded()) {
      getParentFragmentManager()
          .beginTransaction()
          .replace(getId(), new KeyboardStoreFragment())
          .addToBackStack(null)
          .commit();
      return;
    }
    try {
      startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
    } catch (RuntimeException ignored) {
      startActivity(new Intent(Settings.ACTION_SETTINGS));
    }
  }
}
