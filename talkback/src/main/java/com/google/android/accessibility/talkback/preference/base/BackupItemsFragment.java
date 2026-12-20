package com.google.android.accessibility.talkback.preference.base;

import android.os.Bundle;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.backup.BackupItems;

public class BackupItemsFragment extends TalkBackPreferenceFragment {
  public BackupItemsFragment() {
    super(R.xml.backup_items_preferences);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.backup_item_category);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    BackupItems.setUpPreferences(this);
  }
}
