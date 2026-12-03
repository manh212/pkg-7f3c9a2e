package com.google.android.accessibility.talkback.appstore;

import android.content.Context;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Implemented by plugins that contribute diagnostic logs to Meridian's DiagnosticsExport.
 */
@Keep
public interface PluginDiagnosticsHost {
  @Nullable
  String exportDiagnostics(@NonNull Context context);
}
