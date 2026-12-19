package com.google.android.accessibility.talkback.gesture.extended;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import androidx.annotation.Nullable;
import com.google.android.accessibility.talkback.R;

public final class ExtendedGestures {
  public static final String ENABLED_THREE_FINGER = "pref_extended_three_finger_gestures";
  public static final String ENABLED_FOUR_FINGER = "pref_extended_four_finger_gestures";

  public static final int FIRST_THREE_FINGER_ID = 10101;
  public static final int LAST_THREE_FINGER_ID = 10112;
  public static final int FIRST_FOUR_FINGER_ID = 10201;
  public static final int LAST_FOUR_FINGER_ID = 10212;

  private static final int[][] THREE_FINGER_ITEMS = {
    {10101, 0, 1, R.string.pref_extended_3finger_up_down_key, R.string.extended_3finger_up_down},
    {10102, 1, 0, R.string.pref_extended_3finger_down_up_key, R.string.extended_3finger_down_up},
    {10103, 2, 3, R.string.pref_extended_3finger_left_right_key, R.string.extended_3finger_left_right},
    {10104, 3, 2, R.string.pref_extended_3finger_right_left_key, R.string.extended_3finger_right_left},
    {10105, 0, 2, R.string.pref_extended_3finger_up_left_key, R.string.extended_3finger_up_left},
    {10106, 0, 3, R.string.pref_extended_3finger_up_right_key, R.string.extended_3finger_up_right},
    {10107, 1, 2, R.string.pref_extended_3finger_down_left_key, R.string.extended_3finger_down_left},
    {10108, 1, 3, R.string.pref_extended_3finger_down_right_key, R.string.extended_3finger_down_right},
    {10109, 2, 0, R.string.pref_extended_3finger_left_up_key, R.string.extended_3finger_left_up},
    {10110, 2, 1, R.string.pref_extended_3finger_left_down_key, R.string.extended_3finger_left_down},
    {10111, 3, 0, R.string.pref_extended_3finger_right_up_key, R.string.extended_3finger_right_up},
    {10112, 3, 1, R.string.pref_extended_3finger_right_down_key, R.string.extended_3finger_right_down},
  };

  private static final int[][] FOUR_FINGER_ITEMS = {
    {10201, 0, 1, R.string.pref_extended_4finger_up_down_key, R.string.extended_4finger_up_down},
    {10202, 1, 0, R.string.pref_extended_4finger_down_up_key, R.string.extended_4finger_down_up},
    {10203, 2, 3, R.string.pref_extended_4finger_left_right_key, R.string.extended_4finger_left_right},
    {10204, 3, 2, R.string.pref_extended_4finger_right_left_key, R.string.extended_4finger_right_left},
    {10205, 0, 2, R.string.pref_extended_4finger_up_left_key, R.string.extended_4finger_up_left},
    {10206, 0, 3, R.string.pref_extended_4finger_up_right_key, R.string.extended_4finger_up_right},
    {10207, 1, 2, R.string.pref_extended_4finger_down_left_key, R.string.extended_4finger_down_left},
    {10208, 1, 3, R.string.pref_extended_4finger_down_right_key, R.string.extended_4finger_down_right},
    {10209, 2, 0, R.string.pref_extended_4finger_left_up_key, R.string.extended_4finger_left_up},
    {10210, 2, 1, R.string.pref_extended_4finger_left_down_key, R.string.extended_4finger_left_down},
    {10211, 3, 0, R.string.pref_extended_4finger_right_up_key, R.string.extended_4finger_right_up},
    {10212, 3, 1, R.string.pref_extended_4finger_right_down_key, R.string.extended_4finger_right_down},
  };

  private ExtendedGestures() {}

  public static boolean isThreeFingerEnabled(SharedPreferences prefs) {
    return Build.VERSION.SDK_INT >= 33 && prefs.getBoolean(ENABLED_THREE_FINGER, false);
  }

  public static boolean isFourFingerEnabled(SharedPreferences prefs) {
    return Build.VERSION.SDK_INT >= 33 && prefs.getBoolean(ENABLED_FOUR_FINGER, false);
  }

  public static boolean isAnyEnabled(SharedPreferences prefs) {
    return isThreeFingerEnabled(prefs) || isFourFingerEnabled(prefs);
  }

  public static boolean isPreferenceKey(@Nullable String key) {
    return ENABLED_THREE_FINGER.equals(key) || ENABLED_FOUR_FINGER.equals(key);
  }

  public static boolean isThreeFingerId(int id) {
    return id >= FIRST_THREE_FINGER_ID && id <= LAST_THREE_FINGER_ID;
  }

  public static boolean isFourFingerId(int id) {
    return id >= FIRST_FOUR_FINGER_ID && id <= LAST_FOUR_FINGER_ID;
  }

  public static boolean contains(int id) {
    return isThreeFingerId(id) || isFourFingerId(id);
  }

  public static boolean isEnabledForId(SharedPreferences prefs, int id) {
    if (isThreeFingerId(id)) {
      return isThreeFingerEnabled(prefs);
    }
    if (isFourFingerId(id)) {
      return isFourFingerEnabled(prefs);
    }
    return false;
  }

  public static int fingerCount(int id) {
    if (isThreeFingerId(id)) return 3;
    if (isFourFingerId(id)) return 4;
    throw new IllegalArgumentException("Unknown extended gesture id: " + id);
  }

  private static int[] item(int id) {
    if (isThreeFingerId(id)) return THREE_FINGER_ITEMS[id - FIRST_THREE_FINGER_ID];
    if (isFourFingerId(id)) return FOUR_FINGER_ITEMS[id - FIRST_FOUR_FINGER_ID];
    throw new IllegalArgumentException("Unknown extended gesture id: " + id);
  }

  public static int first(int id) {
    return item(id)[1];
  }

  public static int second(int id) {
    return item(id)[2];
  }

  public static int key(int id) {
    return item(id)[3];
  }

  public static String name(Context context, int id) {
    return context.getString(item(id)[4]);
  }
}
