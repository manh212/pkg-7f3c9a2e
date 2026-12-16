package com.google.android.accessibility.talkback;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public final class MainProcessBootstrapProvider extends ContentProvider {
  private static boolean installed;

  static boolean isMainProcess(
      int sdk, @NonNull String packageName, @Nullable String processName, boolean markerInstalled) {
    return sdk >= Build.VERSION_CODES.P && processName != null
        ? packageName.equals(processName)
        : markerInstalled;
  }

  static boolean isInstalled() {
    return installed;
  }

  @Override
  public boolean onCreate() {
    installed = true;
    return true;
  }

  @Nullable @Override
  public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection,
      @Nullable String[] args, @Nullable String sortOrder) {
    return null;
  }

  @Nullable @Override public String getType(@NonNull Uri uri) { return null; }

  @Nullable @Override public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) { return null; }

  @Override
  public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] args) {
    return 0;
  }

  @Override
  public int update(@NonNull Uri uri, @Nullable ContentValues values, @Nullable String selection,
      @Nullable String[] args) {
    return 0;
  }
}
