package com.google.android.accessibility.talkback.appstore;

import android.content.Context;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;

@Keep
public interface PluginCommandHost {
  @Nullable
  String execute(Context context, @Nullable String focusedText, @Nullable String clipboardText);
}
