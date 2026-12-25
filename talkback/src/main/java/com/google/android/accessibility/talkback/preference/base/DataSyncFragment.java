package com.google.android.accessibility.talkback.preference.base;

import android.content.Context;
import android.os.Bundle;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.backup.BackupItem;
import com.google.android.accessibility.talkback.backup.DataSyncManager;
import java.util.ArrayList;
import java.util.List;

public class DataSyncFragment extends TalkBackPreferenceFragment {
  public DataSyncFragment() {
    super(R.xml.data_sync_preferences);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_data_sync);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    Context context = requireContext();
    PreferenceScreen screen = getPreferenceScreen();
    screen.removeAll();

    boolean masterEnabled = DataSyncManager.isMasterEnabled(context);
    List<SwitchPreferenceCompat> itemSwitches = new ArrayList<>();

    SwitchPreferenceCompat master = new SwitchPreferenceCompat(context);
    master.setKey(DataSyncManager.KEY_MASTER_ENABLED);
    master.setPersistent(false);
    master.setIconSpaceReserved(false);
    master.setTitle(R.string.title_pref_data_sync);
    master.setSummary(R.string.summary_pref_data_sync);
    master.setChecked(masterEnabled);
    master.setOnPreferenceChangeListener(
        (pref, newValue) -> {
          boolean on = Boolean.TRUE.equals(newValue);
          DataSyncManager.setMasterEnabled(context, on);
          for (SwitchPreferenceCompat sw : itemSwitches) {
            sw.setEnabled(on);
          }
          return true;
        });
    screen.addPreference(master);

    PreferenceCategory itemsCategory = new PreferenceCategory(context);
    itemsCategory.setIconSpaceReserved(false);
    itemsCategory.setTitle(R.string.data_sync_items_category);
    screen.addPreference(itemsCategory);

    for (BackupItem item : DataSyncManager.syncableItems(context)) {
      SwitchPreferenceCompat toggle = new SwitchPreferenceCompat(context);
      toggle.setKey(DataSyncManager.prefKeyFor(item));
      toggle.setPersistent(false);
      toggle.setIconSpaceReserved(false);
      toggle.setTitle(item.getTitleRes());
      toggle.setChecked(DataSyncManager.isItemEnabled(context, item));
      toggle.setEnabled(masterEnabled);
      toggle.setOnPreferenceChangeListener(
          (pref, newValue) -> {
            DataSyncManager.setItemEnabled(context, item, Boolean.TRUE.equals(newValue));
            return true;
          });
      itemsCategory.addPreference(toggle);
      itemSwitches.add(toggle);
    }
  }
}
