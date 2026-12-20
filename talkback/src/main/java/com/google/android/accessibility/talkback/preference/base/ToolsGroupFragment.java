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

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;
import androidx.preference.Preference;
import androidx.preference.PreferenceGroup;
import com.google.android.accessibility.material.preference.AccessibilitySuitePreference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.appstore.KeyboardStoreFragment;
import com.google.android.accessibility.talkback.appstore.MeridianLauncherActivity;
import com.google.android.accessibility.talkback.appstore.PluginManager;
import com.google.android.accessibility.talkback.appstore.PluginAppActivity;
import com.google.android.accessibility.talkback.appstore.StoreApps;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** Main settings group holding tools including clock, translation, text editor, and launcher settings. */
public class ToolsGroupFragment extends TalkBackPreferenceFragment {

  private static final String KEY_LAUNCHER_SETTINGS = "pref_meridian_launcher_settings";
  private static final String ACTION_OPEN_LAUNCHER_SETTINGS =
      "com.ngocnhi.meridian.ACTION_OPEN_SETTINGS";
  private static final String LAUNCHER_PLUGIN_ID = "meridian_launcher";
  private final Map<String, Preference> extraTools = new HashMap<>();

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
    extraTools.clear();
    for (Map.Entry<String, String> tool : StoreApps.toolKeys.entrySet()) {
      bindTool(tool.getValue(), tool.getKey());
    }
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
    Context context = getContext();
    if (context == null) return;
    PreferenceGroup group = findPreference(getString(R.string.pref_category_group_tools_key));
    if (group == null) return;
    Map<String, String> installed = StoreApps.installed(context, false);
    for (Map.Entry<String, String> tool : StoreApps.toolKeys.entrySet()) {
      Preference row = findPreference(tool.getValue());
      if (row != null) row.setVisible(installed.containsKey(tool.getKey()));
    }
    for (String id : new ArrayList<>(extraTools.keySet())) {
      if (!installed.containsKey(id)) group.removePreference(extraTools.remove(id));
    }
    for (Map.Entry<String, String> tool : installed.entrySet()) {
      String id = tool.getKey();
      if (StoreApps.toolKeys.containsKey(id)) continue;
      Preference row = extraTools.get(id);
      if (row == null) {
        row = new AccessibilitySuitePreference(group.getContext());
        row.setKey(StoreApps.TOOL_PREFIX + id);
        row.setPersistent(false);
        row.setOnPreferenceClickListener(preference -> openTool(id));
        row.setTitle(tool.getValue());
        group.addPreference(row);
        extraTools.put(id, row);
      } else {
        row.setTitle(tool.getValue());
      }
    }
  }

  private boolean openTool(String pluginId) {
    Context context = getContext();
    if (context == null) return true;
    if (!StoreApps.isTool(context, pluginId)) {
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
