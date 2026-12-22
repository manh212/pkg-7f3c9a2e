package com.google.android.accessibility.talkback.preference.base;

import com.google.android.accessibility.talkback.R;

public class RedundantElementFilterFragment extends TalkbackBaseFragment {

  public RedundantElementFilterFragment() {
    super(R.xml.redundant_element_filter_preferences);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_redundant_element_filter);
  }
}
