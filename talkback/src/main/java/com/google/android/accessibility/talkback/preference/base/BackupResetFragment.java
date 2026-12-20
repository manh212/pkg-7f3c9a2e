package com.google.android.accessibility.talkback.preference.base;

import com.google.android.accessibility.talkback.R;

public class BackupResetFragment extends TalkBackPreferenceFragment {
  public BackupResetFragment() {
    super(R.xml.backup_reset_preferences);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_backup_reset);
  }
}
