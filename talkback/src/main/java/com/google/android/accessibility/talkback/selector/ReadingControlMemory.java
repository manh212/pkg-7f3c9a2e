package com.google.android.accessibility.talkback.selector;

import android.content.SharedPreferences;
import com.google.android.accessibility.talkback.keyboard.BrowseModeApps;
import java.util.List;

final class ReadingControlMemory {
  private final SharedPreferences preferences;
  private String scope = "";
  private String currentApp = "";
  private String mode = "";
  private boolean waitingForPage;

  ReadingControlMemory(SharedPreferences preferences) {
    this.preferences = preferences;
  }

  boolean enter(String app, String nextMode) {
    if (app.isEmpty() || (currentApp.equals(app) && mode.equals(nextMode))) {
      return false;
    }
    waitingForPage = false;
    currentApp = app;
    mode = nextMode;
    if (BrowseModeApps.NONE.equals(mode)) {
      scope = "";
    } else if (BrowseModeApps.PER_APP.equals(mode)) {
      scope = "selector.app." + app + "/";
    } else {
      scope = "selector.shared/";
    }
    return true;
  }

  boolean isCurrent(String app) {
    return !mode.isEmpty() && currentApp.equals(app);
  }

  void deferUntilPage() {
    waitingForPage = true;
  }

  boolean waitingForPage() {
    return waitingForPage;
  }

  void invalidate() {
    waitingForPage = false;
    mode = "";
    scope = "";
  }

  void save(String group, String item) {
    waitingForPage = false;
    if (scope.isEmpty() || item.isEmpty()) {
      return;
    }
    preferences.edit()
        .putString(scope + "group", group)
        .putString(scope + "item/" + group, item)
        .apply();
  }

  String group(String fallback) {
    return scope.isEmpty() ? fallback : preferences.getString(scope + "group", fallback);
  }

  String item(String group, List<String> available) {
    String saved = preferred(group, "");
    return available.contains(saved) ? saved : available.get(0);
  }

  boolean hasSavedChoice() {
    return !scope.isEmpty() && !preferred(group(""), "").isEmpty();
  }

  String preferred(String group, String first) {
    return scope.isEmpty() ? first : preferences.getString(scope + "item/" + group, first);
  }

  static int nextIndex(int index, int size, boolean forward) {
    return index < 0 ? 0 : (index + (forward ? 1 : -1) + size) % size;
  }
}
