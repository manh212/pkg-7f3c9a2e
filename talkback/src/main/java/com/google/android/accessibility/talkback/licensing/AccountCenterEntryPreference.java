package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import android.content.Intent;
import android.util.AttributeSet;
import com.google.android.accessibility.material.preference.AccessibilitySuitePreference;

/** Settings entry at the bottom of Meridian Settings opening Trung tâm tài khoản. */
public final class AccountCenterEntryPreference extends AccessibilitySuitePreference {
  public AccountCenterEntryPreference(Context context, AttributeSet attrs) {
    super(context, attrs);
  }

  @Override
  protected void onClick() {
    super.onClick();
    getContext().startActivity(new Intent(getContext(), AccountCenterActivity.class));
  }
}
