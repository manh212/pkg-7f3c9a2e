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
package com.google.android.accessibility.talkback.compositor;

import android.content.Context;
import android.content.res.Resources;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import androidx.annotation.VisibleForTesting;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.utils.VerbosityPreferences;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes Samsung launcher coordinates that are embedded in app-provided content descriptions.
 *
 * <p>Collection feedback has its own verbosity checks, but One UI Home also places "Row 1,
 * Column 2" and grid dimensions directly in an icon's contentDescription. Those phrases otherwise
 * bypass collection feedback and get spoken as the icon's name. Do not change descriptions from
 * other apps: they may contain meaningful text that looks like coordinates.
 */
public final class LauncherPositionDescriptionFilter {
  private static final String SAMSUNG_LAUNCHER_PACKAGE = "com.sec.android.app.launcher";

  private static final Pattern GRID_SEGMENT =
      Pattern.compile(
          "(?iu),\\s*(?:(?:trong lưới|in (?:a )?grid)"
              + "(?:,\\s*\\d+\\s*(?:hàng|rows?),\\s*\\d+\\s*(?:cột|columns?))?"
              + "|\\d+\\s*(?:hàng|rows?),\\s*\\d+\\s*(?:cột|columns?))"
              + "(?=\\s*(?:,|$))");

  private static final Pattern POSITION_SEGMENT =
      Pattern.compile(
          "(?iu),\\s*(?:(?:hàng|row)\\s*\\d+"
              + "(?:,\\s*(?:cột|column)\\s*\\d+)?"
              + "|(?:cột|column)\\s*\\d+)(?=\\s*(?:,|$))");

  // A description consisting entirely of coordinates is content, not a suffix of an icon name.
  private static final Pattern COORDINATE_ONLY =
      Pattern.compile(
          "(?iu)^\\s*(?:hàng|row)\\s*\\d+(?:,\\s*(?:cột|column)\\s*\\d+)?\\s*$");

  private LauncherPositionDescriptionFilter() {}

  /**
   * Applies both relevant verbosity settings to Samsung's launcher-provided icon descriptions.
   * Returns the original CharSequence, including spans, when no removal is needed.
   */
  public static CharSequence filter(
      CharSequence description, CharSequence sourcePackage, Context context) {
    if (TextUtils.isEmpty(description)
        || !TextUtils.equals(SAMSUNG_LAUNCHER_PACKAGE, sourcePackage)
        || COORDINATE_ONLY.matcher(description).matches()) {
      return description;
    }

    boolean speakCoordinates = CollectionStateFeedbackUtils.shouldSpeakRowColumnNumbers(context);
    Resources resources = context.getResources();
    boolean speakContainerInfo =
        VerbosityPreferences.getPreferenceValueBool(
            SharedPreferencesUtils.getSharedPreferences(context),
            resources,
            context.getString(R.string.pref_speak_container_element_positions_key),
            resources.getBoolean(R.bool.pref_speak_container_element_positions_default));
    if (speakCoordinates && speakContainerInfo) {
      return description;
    }

    // Samsung can insert coordinates before notification counts, not just at the end.
    // Delete only complete, comma-delimited metadata segments, preserving other text/spans.
    List<int[]> ranges = new ArrayList<>();
    if (!speakContainerInfo || !speakCoordinates) {
      Matcher grid = GRID_SEGMENT.matcher(description);
      while (grid.find()) {
        ranges.add(new int[] {grid.start(), grid.end()});
      }
    }
    if (!speakCoordinates) {
      Matcher position = POSITION_SEGMENT.matcher(description);
      while (position.find()) {
        ranges.add(new int[] {position.start(), position.end()});
      }
    }
    if (ranges.isEmpty()) {
      return description;
    }
    ranges.sort(Comparator.comparingInt((int[] range) -> range[0]).reversed());
    SpannableStringBuilder filtered = new SpannableStringBuilder(description);
    for (int[] range : ranges) {
      filtered.delete(range[0], range[1]);
    }
    return filtered;
  }

  private static final long CONTENT_CHANGE_DEDUP_WINDOW_MS = 5000L;
  private static int lastFocusedNodeHash = 0;
  private static String lastFocusedText = null;
  private static long lastFocusedTimeMs = 0L;

  /**
   * Records the filtered description just announced for a focused node so a follow-up Samsung
   * launcher content-description update that only appends grid coordinates does not repeat the
   * app name a second time.
   */
  public static void recordFocusedDescription(
      int nodeHashCode, CharSequence sourcePackage, CharSequence filteredDescription) {
    if (!TextUtils.equals(SAMSUNG_LAUNCHER_PACKAGE, sourcePackage)
        || TextUtils.isEmpty(filteredDescription)) {
      lastFocusedNodeHash = 0;
      lastFocusedText = null;
      lastFocusedTimeMs = 0L;
      return;
    }
    lastFocusedNodeHash = nodeHashCode;
    lastFocusedText = filteredDescription.toString().trim();
    lastFocusedTimeMs = SystemClock.uptimeMillis();
  }

  /**
   * Deduplicates follow-up {@code CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION} updates from Samsung
   * One UI Home. Inside folders, One UI Home first exposes just the app name on focus and then
   * asynchronously appends {@code ", Cột 2"} / {@code ", Hàng 3, Cột 1"} to the same focused
   * icon's contentDescription.
   *
   * <ul>
   *   <li>If the filtered text is identical to what was just spoken on focus, returns {@code ""}.
   *   <li>If the filtered text equals the just-spoken text plus only launcher coordinate/grid
   *       segments, returns only the newly added coordinate suffix so the app name is not repeated.
   * </ul>
   */
  public static CharSequence deduplicateContentChange(
      int nodeHashCode, CharSequence sourcePackage, CharSequence filteredDescription) {
    if (TextUtils.isEmpty(filteredDescription)
        || !TextUtils.equals(SAMSUNG_LAUNCHER_PACKAGE, sourcePackage)
        || lastFocusedText == null
        || nodeHashCode != lastFocusedNodeHash) {
      return filteredDescription;
    }
    long elapsedMs = SystemClock.uptimeMillis() - lastFocusedTimeMs;
    if (elapsedMs < 0 || elapsedMs > CONTENT_CHANGE_DEDUP_WINDOW_MS) {
      return filteredDescription;
    }

    String current = filteredDescription.toString().trim();
    if (current.equalsIgnoreCase(lastFocusedText)) {
      return "";
    }
    if (current.length() > lastFocusedText.length()
        && current.regionMatches(true, 0, lastFocusedText, 0, lastFocusedText.length())) {
      String suffix = current.substring(lastFocusedText.length());
      if (isCoordinateOnlySuffix(suffix)) {
        lastFocusedText = current;
        String trimmedSuffix = suffix.replaceFirst("^\s*,\s*", "").trim();
        return trimmedSuffix;
      }
    }
    lastFocusedText = current;
    return filteredDescription;
  }

  private static boolean isCoordinateOnlySuffix(String suffix) {
    if (TextUtils.isEmpty(suffix)) {
      return false;
    }
    String remaining = GRID_SEGMENT.matcher(suffix).replaceAll("");
    remaining = POSITION_SEGMENT.matcher(remaining).replaceAll("");
    return remaining.trim().isEmpty();
  }

  @VisibleForTesting
  static void resetFocusState() {
    lastFocusedNodeHash = 0;
    lastFocusedText = null;
    lastFocusedTimeMs = 0L;
  }
}
