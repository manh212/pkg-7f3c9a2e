/*
 * Copyright (C) 2019 Google Inc.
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

package com.google.android.accessibility.talkback.gesture;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.FingerprintGestureController;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.content.res.Configuration;
import android.text.TextUtils;
import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.commands.ExtendedCommandActions;
import com.google.android.accessibility.talkback.commands.PluginCommands;
import com.google.android.accessibility.talkback.gesture.extended.EdgeGesture;
import com.google.android.accessibility.talkback.compositor.GestureShortcutProvider;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.Logger;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.WindowUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The class provides gesture and action mappings in TalkBack for quick access. It updates cache
 * mappings whenever preference or screen layout changed.
 */
public class GestureShortcutMapping implements GestureShortcutProvider {
  private static final String TAG = GestureShortcutMapping.class.getSimpleName();

  /**
   * Type of gestures. The value is also used to prioritize gestures if multi-gestures are assigned
   * to one action. Smaller value has higher priority. For example, when creating the usage hint, we
   * prefer to use multi-finger gestures(value 0), then use single finger gestures(value 1) if no
   * multi-finger gestures are found.
   */
  @IntDef({MULTI_FINGER, SINGLE_FINGER, FINGERPRINT})
  @Retention(RetentionPolicy.SOURCE)
  private @interface GestureType {}

  private static final int MULTI_FINGER = 0;
  private static final int SINGLE_FINGER = 1;
  private static final int FINGERPRINT = 2;

  /** Defines how the gesture works with right-to-left screen. */
  @IntDef({RTL_UNRELATED, LTR_GESTURE, RTL_GESTURE})
  @Retention(RetentionPolicy.SOURCE)
  private @interface RTLType {}

  private static final int RTL_UNRELATED = 0;
  private static final int LTR_GESTURE = 1;
  private static final int RTL_GESTURE = 2;

  // The number of gesture sets to be provided.
  private static final int NUMBER_OF_GESTURE_SET = 2;
  public static final int ROTATE_CLOCKWISE = 11001;
  public static final int ROTATE_COUNTERCLOCKWISE = 11002;
  public static final int PINCH_IN = 11003;
  public static final int PINCH_OUT = 11004;

  /** List all of supported gestures. */
  private enum TalkBackGesture {
    SWIPE_UP(
        AccessibilityService.GESTURE_SWIPE_UP,
        SINGLE_FINGER,
        R.string.pref_shortcut_up_key,
        R.string.pref_shortcut_up_default),
    SWIPE_DOWN(
        AccessibilityService.GESTURE_SWIPE_DOWN,
        SINGLE_FINGER,
        R.string.pref_shortcut_down_key,
        R.string.pref_shortcut_down_default),
    SWIPE_LEFT(
        AccessibilityService.GESTURE_SWIPE_LEFT,
        SINGLE_FINGER,
        LTR_GESTURE,
        R.string.pref_shortcut_left_key,
        R.string.pref_shortcut_left_default),
    SWIPE_LEFT_RTL(
        AccessibilityService.GESTURE_SWIPE_LEFT,
        SINGLE_FINGER,
        RTL_GESTURE,
        R.string.pref_shortcut_right_key,
        R.string.pref_shortcut_right_default),
    SWIPE_RIGHT(
        AccessibilityService.GESTURE_SWIPE_RIGHT,
        SINGLE_FINGER,
        LTR_GESTURE,
        R.string.pref_shortcut_right_key,
        R.string.pref_shortcut_right_default),
    SWIPE_RIGHT_RTL(
        AccessibilityService.GESTURE_SWIPE_RIGHT,
        SINGLE_FINGER,
        RTL_GESTURE,
        R.string.pref_shortcut_left_key,
        R.string.pref_shortcut_left_default),
    SWIPE_UP_AND_DOWN(
        AccessibilityService.GESTURE_SWIPE_UP_AND_DOWN,
        SINGLE_FINGER,
        R.string.pref_shortcut_up_and_down_key,
        R.string.pref_shortcut_up_and_down_default),
    SWIPE_DOWN_AND_UP(
        AccessibilityService.GESTURE_SWIPE_DOWN_AND_UP,
        SINGLE_FINGER,
        R.string.pref_shortcut_down_and_up_key,
        R.string.pref_shortcut_down_and_up_default),
    SWIPE_LEFT_AND_RIGHT(
        AccessibilityService.GESTURE_SWIPE_LEFT_AND_RIGHT,
        SINGLE_FINGER,
        LTR_GESTURE,
        R.string.pref_shortcut_left_and_right_key,
        R.string.pref_shortcut_left_and_right_default),
    SWIPE_LEFT_AND_RIGHT_RTL(
        AccessibilityService.GESTURE_SWIPE_LEFT_AND_RIGHT,
        SINGLE_FINGER,
        RTL_GESTURE,
        R.string.pref_shortcut_right_and_left_key,
        R.string.pref_shortcut_right_and_left_default),
    SWIPE_RIGHT_AND_LEFT(
        AccessibilityService.GESTURE_SWIPE_RIGHT_AND_LEFT,
        SINGLE_FINGER,
        LTR_GESTURE,
        R.string.pref_shortcut_right_and_left_key,
        R.string.pref_shortcut_right_and_left_default),
    SWIPE_RIGHT_AND_LEFT_RTL(
        AccessibilityService.GESTURE_SWIPE_RIGHT_AND_LEFT,
        SINGLE_FINGER,
        RTL_GESTURE,
        R.string.pref_shortcut_left_and_right_key,
        R.string.pref_shortcut_left_and_right_default),
    SWIPE_UP_AND_LEFT(
        AccessibilityService.GESTURE_SWIPE_UP_AND_LEFT,
        SINGLE_FINGER,
        R.string.pref_shortcut_up_and_left_key,
        R.string.pref_shortcut_up_and_left_default),
    SWIPE_UP_AND_RIGHT(
        AccessibilityService.GESTURE_SWIPE_UP_AND_RIGHT,
        SINGLE_FINGER,
        R.string.pref_shortcut_up_and_right_key,
        R.string.pref_shortcut_up_and_right_default),
    SWIPE_DOWN_AND_LEFT(
        AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT,
        SINGLE_FINGER,
        R.string.pref_shortcut_down_and_left_key,
        R.string.pref_shortcut_down_and_left_default),
    SWIPE_DOWN_AND_RIGHT(
        AccessibilityService.GESTURE_SWIPE_DOWN_AND_RIGHT,
        SINGLE_FINGER,
        R.string.pref_shortcut_down_and_right_key,
        R.string.pref_shortcut_down_and_right_default),
    SWIPE_RIGHT_AND_DOWN(
        AccessibilityService.GESTURE_SWIPE_RIGHT_AND_DOWN,
        SINGLE_FINGER,
        R.string.pref_shortcut_right_and_down_key,
        R.string.pref_shortcut_right_and_down_default),
    SWIPE_RIGHT_AND_UP(
        AccessibilityService.GESTURE_SWIPE_RIGHT_AND_UP,
        SINGLE_FINGER,
        R.string.pref_shortcut_right_and_up_key,
        R.string.pref_shortcut_right_and_up_default),
    SWIPE_LEFT_AND_DOWN(
        AccessibilityService.GESTURE_SWIPE_LEFT_AND_DOWN,
        SINGLE_FINGER,
        R.string.pref_shortcut_left_and_down_key,
        R.string.pref_shortcut_left_and_down_default),
    SWIPE_LEFT_AND_UP(
        AccessibilityService.GESTURE_SWIPE_LEFT_AND_UP,
        SINGLE_FINGER,
        R.string.pref_shortcut_left_and_up_key,
        R.string.pref_shortcut_left_and_up_default),
    // One-finger Tap
    ONE_FINGER_DOUBLE_TAP(
        AccessibilityService.GESTURE_DOUBLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_1finger_2tap_key,
        R.string.pref_shortcut_1finger_2tap_default),
    ONE_FINGER_DOUBLE_TAP_AND_HOLD(
        AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD,
        MULTI_FINGER,
        R.string.pref_shortcut_1finger_2tap_hold_key,
        R.string.pref_shortcut_1finger_2tap_hold_default),
    EXTENDED_3F_UP_DOWN(10101, MULTI_FINGER, R.string.pref_extended_3finger_up_down_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_DOWN_UP(10102, MULTI_FINGER, R.string.pref_extended_3finger_down_up_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_LEFT_RIGHT(10103, MULTI_FINGER, R.string.pref_extended_3finger_left_right_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_RIGHT_LEFT(10104, MULTI_FINGER, R.string.pref_extended_3finger_right_left_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_UP_LEFT(10105, MULTI_FINGER, R.string.pref_extended_3finger_up_left_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_UP_RIGHT(10106, MULTI_FINGER, R.string.pref_extended_3finger_up_right_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_DOWN_LEFT(10107, MULTI_FINGER, R.string.pref_extended_3finger_down_left_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_DOWN_RIGHT(10108, MULTI_FINGER, R.string.pref_extended_3finger_down_right_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_LEFT_UP(10109, MULTI_FINGER, R.string.pref_extended_3finger_left_up_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_LEFT_DOWN(10110, MULTI_FINGER, R.string.pref_extended_3finger_left_down_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_RIGHT_UP(10111, MULTI_FINGER, R.string.pref_extended_3finger_right_up_key, R.string.shortcut_value_unassigned),
    EXTENDED_3F_RIGHT_DOWN(10112, MULTI_FINGER, R.string.pref_extended_3finger_right_down_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_UP_DOWN(10201, MULTI_FINGER, R.string.pref_extended_4finger_up_down_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_DOWN_UP(10202, MULTI_FINGER, R.string.pref_extended_4finger_down_up_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_LEFT_RIGHT(10203, MULTI_FINGER, R.string.pref_extended_4finger_left_right_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_RIGHT_LEFT(10204, MULTI_FINGER, R.string.pref_extended_4finger_right_left_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_UP_LEFT(10205, MULTI_FINGER, R.string.pref_extended_4finger_up_left_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_UP_RIGHT(10206, MULTI_FINGER, R.string.pref_extended_4finger_up_right_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_DOWN_LEFT(10207, MULTI_FINGER, R.string.pref_extended_4finger_down_left_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_DOWN_RIGHT(10208, MULTI_FINGER, R.string.pref_extended_4finger_down_right_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_LEFT_UP(10209, MULTI_FINGER, R.string.pref_extended_4finger_left_up_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_LEFT_DOWN(10210, MULTI_FINGER, R.string.pref_extended_4finger_left_down_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_RIGHT_UP(10211, MULTI_FINGER, R.string.pref_extended_4finger_right_up_key, R.string.shortcut_value_unassigned),
    EXTENDED_4F_RIGHT_DOWN(10212, MULTI_FINGER, R.string.pref_extended_4finger_right_down_key, R.string.shortcut_value_unassigned),
    ROTATION_CLOCKWISE(ROTATE_CLOCKWISE, MULTI_FINGER, R.string.pref_shortcut_2finger_rotate_clockwise_key, R.string.shortcut_value_select_next_setting),
    ROTATION_COUNTERCLOCKWISE(ROTATE_COUNTERCLOCKWISE, MULTI_FINGER, R.string.pref_shortcut_2finger_rotate_counterclockwise_key, R.string.shortcut_value_select_previous_setting),
    TWO_FINGER_PINCH_IN(PINCH_IN, MULTI_FINGER, R.string.pref_shortcut_2finger_pinch_key, R.string.shortcut_value_unassigned),
    TWO_FINGER_PINCH_OUT(PINCH_OUT, MULTI_FINGER, R.string.pref_shortcut_2finger_spread_key, R.string.shortcut_value_unassigned),
    // Multi-finger Gestures
    TWO_FINGER_SINGLE_TAP(
        AccessibilityService.GESTURE_2_FINGER_SINGLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_2finger_1tap_key,
        R.string.pref_shortcut_2finger_1tap_default),
    TWO_FINGER_DOUBLE_TAP(
        AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_2finger_2tap_key,
        R.string.pref_shortcut_2finger_2tap_default),
    TWO_FINGER_TRIPLE_TAP(
        AccessibilityService.GESTURE_2_FINGER_TRIPLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_2finger_3tap_key,
        R.string.pref_shortcut_2finger_3tap_default),
    THREE_FINGER_SINGLE_TAP(
        AccessibilityService.GESTURE_3_FINGER_SINGLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_1tap_key,
        R.string.pref_shortcut_3finger_1tap_default),
    THREE_FINGER_DOUBLE_TAP(
        AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_2tap_key,
        R.string.pref_shortcut_3finger_2tap_default),
    THREE_FINGER_TRIPLE_TAP(
        AccessibilityService.GESTURE_3_FINGER_TRIPLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_3tap_key,
        R.string.pref_shortcut_3finger_3tap_default),
    THREE_FINGER_TRIPLE_TAP_AND_HOLD(
        AccessibilityService.GESTURE_3_FINGER_TRIPLE_TAP_AND_HOLD,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_3tap_hold_key,
        R.string.pref_shortcut_3finger_3tap_hold_default),
    FOUR_FINGER_SINGLE_TAP(
        AccessibilityService.GESTURE_4_FINGER_SINGLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_4finger_1tap_key,
        R.string.pref_shortcut_4finger_1tap_default),
    FOUR_FINGER_DOUBLE_TAP(
        AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_4finger_2tap_key,
        R.string.pref_shortcut_4finger_2tap_default),
    FOUR_FINGER_TRIPLE_TAP(
        AccessibilityService.GESTURE_4_FINGER_TRIPLE_TAP,
        MULTI_FINGER,
        R.string.pref_shortcut_4finger_3tap_key,
        R.string.pref_shortcut_4finger_3tap_default),
    TWO_FINGER_SWIPE_UP(
        AccessibilityService.GESTURE_2_FINGER_SWIPE_UP,
        MULTI_FINGER,
        R.string.pref_shortcut_2finger_swipe_up_key,
        R.string.pref_shortcut_2finger_swipe_up_default),
    TWO_FINGER_SWIPE_DOWN(
        AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN,
        MULTI_FINGER,
        R.string.pref_shortcut_2finger_swipe_down_key,
        R.string.pref_shortcut_2finger_swipe_down_default),
    TWO_FINGER_SWIPE_LEFT(
        AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT,
        MULTI_FINGER,
        R.string.pref_shortcut_2finger_swipe_left_key,
        R.string.pref_shortcut_2finger_swipe_left_default),
    TWO_FINGER_SWIPE_RIGHT(
        AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT,
        MULTI_FINGER,
        R.string.pref_shortcut_2finger_swipe_right_key,
        R.string.pref_shortcut_2finger_swipe_right_default),
    THREE_FINGER_SWIPE_UP(
        AccessibilityService.GESTURE_3_FINGER_SWIPE_UP,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_swipe_up_key,
        R.string.pref_shortcut_3finger_swipe_up_default),
    THREE_FINGER_SWIPE_DOWN(
        AccessibilityService.GESTURE_3_FINGER_SWIPE_DOWN,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_swipe_down_key,
        R.string.pref_shortcut_3finger_swipe_down_default),
    THREE_FINGER_SWIPE_LEFT(
        AccessibilityService.GESTURE_3_FINGER_SWIPE_LEFT,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_swipe_left_key,
        R.string.pref_shortcut_3finger_swipe_left_default),
    THREE_FINGER_SWIPE_RIGHT(
        AccessibilityService.GESTURE_3_FINGER_SWIPE_RIGHT,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_swipe_right_key,
        R.string.pref_shortcut_3finger_swipe_right_default),
    FOUR_FINGER_SWIPE_UP(
        AccessibilityService.GESTURE_4_FINGER_SWIPE_UP,
        MULTI_FINGER,
        R.string.pref_shortcut_4finger_swipe_up_key,
        R.string.pref_shortcut_4finger_swipe_up_default),
    FOUR_FINGER_SWIPE_DOWN(
        AccessibilityService.GESTURE_4_FINGER_SWIPE_DOWN,
        MULTI_FINGER,
        R.string.pref_shortcut_4finger_swipe_down_key,
        R.string.pref_shortcut_4finger_swipe_down_default),
    FOUR_FINGER_SWIPE_LEFT(
        AccessibilityService.GESTURE_4_FINGER_SWIPE_LEFT,
        MULTI_FINGER,
        R.string.pref_shortcut_4finger_swipe_left_key,
        R.string.pref_shortcut_4finger_swipe_left_default),
    FOUR_FINGER_SWIPE_RIGHT(
        AccessibilityService.GESTURE_4_FINGER_SWIPE_RIGHT,
        MULTI_FINGER,
        R.string.pref_shortcut_4finger_swipe_right_key,
        R.string.pref_shortcut_4finger_swipe_right_default),
    TWO_FINGER_DOUBLE_TAP_AND_HOLD(
        AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP_AND_HOLD,
        MULTI_FINGER,
        R.string.pref_shortcut_2finger_2tap_hold_key,
        R.string.pref_shortcut_2finger_2tap_hold_default),
    THREE_FINGER_TAP_AND_HOLD(
        AccessibilityService.GESTURE_3_FINGER_SINGLE_TAP_AND_HOLD,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_1tap_hold_key,
        R.string.pref_shortcut_3finger_1tap_hold_default),
    THREE_FINGER_DOUBLE_TAP_AND_HOLD(
        AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP_AND_HOLD,
        MULTI_FINGER,
        R.string.pref_shortcut_3finger_2tap_hold_key,
        R.string.pref_shortcut_3finger_2tap_hold_default),
    FOUR_FINGER_DOUBLE_TAP_AND_HOLD(
        AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP_AND_HOLD,
        MULTI_FINGER,
        R.string.pref_shortcut_4finger_2tap_hold_key,
        R.string.pref_shortcut_4finger_2tap_hold_default),
    TWO_FINGER_TRIPLE_TAP_AND_HOLD(
        AccessibilityService.GESTURE_2_FINGER_TRIPLE_TAP_AND_HOLD,
        MULTI_FINGER,
        R.string.pref_shortcut_2finger_3tap_hold_key,
        R.string.pref_shortcut_2finger_3tap_hold_default),

    // Fingerprint.
    FINGERPRINT_SWIPE_UP(
        FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_UP,
        FINGERPRINT,
        R.string.pref_shortcut_fingerprint_up_key,
        R.string.pref_shortcut_fingerprint_up_default),
    FINGERPRINT_SWIPE_DOWN(
        FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_DOWN,
        FINGERPRINT,
        R.string.pref_shortcut_fingerprint_down_key,
        R.string.pref_shortcut_fingerprint_down_default),
    FINGERPRINT_SWIPE_LEFT(
        FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_LEFT,
        FINGERPRINT,
        R.string.pref_shortcut_fingerprint_left_key,
        R.string.pref_shortcut_fingerprint_left_default),
    FINGERPRINT_SWIPE_RIGHT(
        FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_RIGHT,
        FINGERPRINT,
        R.string.pref_shortcut_fingerprint_right_key,
        R.string.pref_shortcut_fingerprint_right_default);

    TalkBackGesture(int gestureId, @GestureType int gestureType, int keyId, int defaultActionId) {
      this(gestureId, gestureType, RTL_UNRELATED, keyId, defaultActionId);
    }

    TalkBackGesture(
        int gestureId,
        @GestureType int gestureType,
        @RTLType int rtlType,
        int keyId,
        int defaultActionId) {
      this.gestureId = gestureId;
      this.gestureType = gestureType;
      this.rtlType = rtlType;
      this.keyId = keyId;
      this.defaultActionId = defaultActionId;
    }

    final int gestureId;
    @GestureType final int gestureType;
    @RTLType final int rtlType;

    /**
     * For mapping the gesture id to action, we need to consider the variance when gesture set is
     * introduced. When gesture set 0 (default set) is activated, the mapping key is the same as
     * this keyId; otherwise, it needs to append with a '-' and gesture set to resolve the authentic
     * mapped action.
     */
    final int keyId;

    final int defaultActionId;
  }

  /** All supported actions. */
  public enum TalkbackAction {
    UNASSIGNED_ACTION(-1, -1),
    // Basic navigation.
    PERFORM_CLICK(
        R.string.shortcut_value_perform_click_action, R.string.shortcut_perform_click_action),
    PERFORM_DOUBLE_CLICK(
        R.string.shortcut_value_perform_double_click_action,
        R.string.shortcut_perform_double_click_action),
    PERFORM_LONG_CLICK(
        R.string.shortcut_value_perform_long_click_action,
        R.string.shortcut_perform_long_click_action),
    PREVIOUS(R.string.shortcut_value_previous, R.string.shortcut_previous),
    NEXT(R.string.shortcut_value_next, R.string.shortcut_next),
    MOVE_TO_ITEM_BELOW(
        R.string.shortcut_value_move_to_item_below, R.string.shortcut_move_to_item_below),
    MOVE_TO_ITEM_ABOVE(
        R.string.shortcut_value_move_to_item_above, R.string.shortcut_move_to_item_above),
    FIRST_IN_SCREEN(R.string.shortcut_value_first_in_screen, R.string.shortcut_first_in_screen),
    LAST_IN_SCREEN(R.string.shortcut_value_last_in_screen, R.string.shortcut_last_in_screen),
    SCROLL_TO_TOP(R.string.shortcut_value_scroll_to_top, R.string.shortcut_scroll_to_top),
    SCROLL_TO_BOTTOM(R.string.shortcut_value_scroll_to_bottom, R.string.shortcut_scroll_to_bottom),
    AUTO_SCROLL(R.string.shortcut_value_auto_scroll, R.string.shortcut_auto_scroll),
    REFRESH(R.string.shortcut_value_refresh, R.string.shortcut_refresh),
    TOGGLE_BROWSE_MODE(
        R.string.shortcut_value_toggle_browse_mode, R.string.keycombo_menu_other_toggle_browse_mode),
    TOGGLE_FOCUS_TEXT_INSIDE_ITEMS(
        R.string.shortcut_value_toggle_focus_text_inside_items,
        R.string.shortcut_toggle_focus_text_inside_items),
    PREV_CONTAINER(R.string.shortcut_value_prev_container, R.string.shortcut_prev_container),
    NEXT_CONTAINER(R.string.shortcut_value_next_container, R.string.shortcut_next_container),
    PREVIOUS_WINDOW(R.string.shortcut_value_previous_window, R.string.shortcut_previous_window),
    NEXT_WINDOW(R.string.shortcut_value_next_window, R.string.shortcut_next_window),
    SCROLL_BACK(R.string.shortcut_value_scroll_back, R.string.shortcut_scroll_back),
    SCROLL_FORWARD(R.string.shortcut_value_scroll_forward, R.string.shortcut_scroll_forward),
    SCROLL_UP(R.string.shortcut_value_scroll_up, R.string.shortcut_scroll_up),
    SCROLL_DOWN(R.string.shortcut_value_scroll_down, R.string.shortcut_scroll_down),
    SCROLL_LEFT(R.string.shortcut_value_scroll_left, R.string.shortcut_scroll_left),
    SCROLL_RIGHT(R.string.shortcut_value_scroll_right, R.string.shortcut_scroll_right),

    // System action.
    HOME(R.string.shortcut_value_home, R.string.shortcut_home),
    BACK(R.string.shortcut_value_back, R.string.shortcut_back),
    OVERVIEW(R.string.shortcut_value_overview, R.string.shortcut_overview),
    NOTIFICATIONS(R.string.shortcut_value_notifications, R.string.shortcut_notifications),
    SYSTEM_NOTIFICATIONS(
        R.string.shortcut_value_system_notifications, R.string.shortcut_system_notifications),
    QUICK_SETTINGS(R.string.shortcut_value_quick_settings, R.string.shortcut_quick_settings),
    SYSTEM_QUICK_SETTINGS(
        R.string.shortcut_value_system_quick_settings, R.string.shortcut_system_quick_settings),
    LOCK_SCREEN(R.string.shortcut_value_lock_screen, R.string.shortcut_lock_screen),
    POWER_MENU(R.string.shortcut_value_power_menu, R.string.shortcut_power_menu),
    ALL_APPS(R.string.shortcut_value_all_apps, R.string.shortcut_all_apps),
    A11Y_BUTTON(R.string.shortcut_value_a11y_button, R.string.shortcut_a11y_button),
    A11Y_BUTTON_LONG_PRESS(
        R.string.shortcut_value_a11y_button_long_press, R.string.shortcut_a11y_button_long_press),

    // Reading control.
    READ_FROM_TOP(R.string.shortcut_value_read_from_top, R.string.shortcut_read_from_top),
    READ_FROM_CURRENT(
        R.string.shortcut_value_read_from_current, R.string.shortcut_read_from_current),
    REPEAT_LAST_PHRASE(
        R.string.shortcut_value_repeat_last_spoken_phrase,
        R.string.title_repeat_last_spoken_phrase),
    SPELL_LAST_PHRASE(
        R.string.shortcut_value_spell_last_spoken_phrase, R.string.title_spell_last_spoken_phrase),
    TRANSLATE_LAST_PHRASE(
        R.string.shortcut_value_translate_last_spoken_phrase,
        R.string.title_translate_last_spoken_phrase),
    SPEECH_HISTORY(R.string.shortcut_value_speech_history, R.string.title_speech_history),
    FAVORITES(R.string.shortcut_value_favorites, R.string.title_favorites),
    CLIPBOARD_HISTORY(
        R.string.shortcut_value_clipboard_history, R.string.title_clipboard_history),
    PAUSE_OR_RESUME_FEEDBACK(
        R.string.shortcut_value_pause_or_resume_feedback,
        R.string.shortcut_pause_or_resume_feedback),
    TOGGLE_VOICE_FEEDBACK(
        R.string.shortcut_value_toggle_voice_feedback, R.string.shortcut_toggle_voice_feedback),
    SHOW_LANGUAGE_OPTIONS(
        R.string.shortcut_value_show_language_options, R.string.shortcut_show_language_options),
    VOICE_PROFILES(R.string.shortcut_value_voice_profiles, R.string.shortcut_voice_profiles),
    GESTURE_PROFILES(R.string.shortcut_value_gesture_profiles, R.string.shortcut_gesture_profiles),
    TURN_OFF_SANDFLY(R.string.shortcut_value_turn_off_sandfly, R.string.turn_off_talkback),
    PREVIOUS_GESTURE_PROFILE(R.string.shortcut_value_previous_gesture_profile, R.string.shortcut_previous_gesture_profile),
    NEXT_GESTURE_PROFILE(R.string.shortcut_value_next_gesture_profile, R.string.shortcut_next_gesture_profile),
    SETTINGS_PROFILES(
        R.string.shortcut_value_settings_profiles, R.string.shortcut_settings_profiles),
    PREVIOUS_SETTINGS_PROFILE(
        R.string.shortcut_value_previous_settings_profile,
        R.string.shortcut_previous_settings_profile),
    NEXT_SETTINGS_PROFILE(
        R.string.shortcut_value_next_settings_profile, R.string.shortcut_next_settings_profile),
    PREVIOUS_VOICE_PROFILE(
        R.string.shortcut_value_previous_voice_profile, R.string.shortcut_previous_voice_profile),
    NEXT_VOICE_PROFILE(
        R.string.shortcut_value_next_voice_profile, R.string.shortcut_next_voice_profile),

    // Menu control.
    TALKBACK_BREAKOUT(
        R.string.shortcut_value_talkback_breakout, R.string.shortcut_talkback_breakout),
    SELECT_PREVIOUS_SETTING(
        R.string.shortcut_value_select_previous_setting, R.string.shortcut_select_previous_setting),
    SELECT_NEXT_SETTING(
        R.string.shortcut_value_select_next_setting, R.string.shortcut_select_next_setting),
    SELECT_PREVIOUS_GROUP(
        R.string.shortcut_value_select_previous_group, R.string.shortcut_select_previous_group),
    SELECT_NEXT_GROUP(
        R.string.shortcut_value_select_next_group, R.string.shortcut_select_next_group),
    SELECTED_SETTING_PREVIOUS_ACTION(
        R.string.shortcut_value_selected_setting_previous_action,
        R.string.shortcut_selected_setting_previous_action),
    SELECTED_SETTING_NEXT_ACTION(
        R.string.shortcut_value_selected_setting_next_action,
        R.string.shortcut_selected_setting_next_action),

    // Text editing.
    START_SELECTION_MODE(
        R.string.shortcut_value_start_selection_mode,
        R.string.title_edittext_breakout_start_selection_mode),
    MOVE_CURSOR_TO_BEGINNING(
        R.string.shortcut_value_move_cursor_to_beginning,
        R.string.title_edittext_breakout_move_to_beginning),
    MOVE_CURSOR_TO_END(
        R.string.shortcut_value_move_cursor_to_end, R.string.title_edittext_breakout_move_to_end),
    SELECT_ALL(R.string.shortcut_value_select_all, android.R.string.selectAll),
    CLEAR_SELECTION(
        R.string.shortcut_value_clear_selection, R.string.title_clear_selection),
    COPY(R.string.shortcut_value_copy, android.R.string.copy),
    ADD_TO_CLIPBOARD(R.string.shortcut_value_add_to_clipboard, R.string.shortcut_add_to_clipboard),
    CUT(R.string.shortcut_value_cut, android.R.string.cut),
    GRANULAR_EDITING(R.string.shortcut_value_granular_editing, R.string.granular_editing_title),
    TEXT_EDITOR(R.string.shortcut_value_text_editor, R.string.text_editor_title),
    CHOOSE_KEYBOARD(R.string.shortcut_value_choose_keyboard, R.string.shortcut_choose_keyboard),
    SWITCH_SPEECH_STREAM(R.string.shortcut_value_switch_speech_stream, R.string.shortcut_switch_speech_stream),
    DICTATE(R.string.shortcut_value_dictate, R.string.shortcut_dictate),
    PASTE(R.string.shortcut_value_paste, android.R.string.paste),
    COPY_LAST_SPOKEN_UTTERANCE(
        R.string.shortcut_value_copy_last_spoken_phrase, R.string.title_copy_last_spoken_phrase),

    // Special features.
    MEDIA_CONTROL(R.string.shortcut_value_media_control, R.string.shortcut_media_control),
    MEDIA_PREVIOUS(R.string.shortcut_value_media_previous, R.string.shortcut_media_previous),
    MEDIA_NEXT(R.string.shortcut_value_media_next, R.string.shortcut_media_next),
    COPY_FOCUSED(R.string.shortcut_value_copy_focused, R.string.shortcut_copy_focused),
    EDIT_SPOKEN_TEXT(
        R.string.shortcut_value_edit_spoken_text, R.string.shortcut_edit_spoken_text),
    TEXT_STATISTICS(R.string.shortcut_value_text_statistics, R.string.shortcut_text_statistics),
    CLEAR_ALL_TEXT(R.string.shortcut_value_clear_all_text, R.string.shortcut_clear_all_text),
    DIRECT_TAP(R.string.shortcut_value_direct_tap, R.string.shortcut_direct_tap),
    DIRECT_LONG_PRESS(
        R.string.shortcut_value_direct_long_press, R.string.shortcut_direct_long_press),
    SUBMIT_TEXT(R.string.shortcut_value_submit_text, R.string.shortcut_submit_text),
    TOGGLE_ARROW_KEY_NAV(R.string.shortcut_value_toggle_arrow_key_nav, R.string.arrow_key_nav_toggle),
    TAKE_SCREENSHOT(R.string.shortcut_value_take_screenshot, R.string.shortcut_take_screenshot),
    ANSWER_CALL(R.string.shortcut_value_answer_call, R.string.shortcut_answer_call),
    TOGGLE_TOUCH_EXPLORATION(
        R.string.shortcut_value_toggle_touch_exploration,
        R.string.shortcut_toggle_touch_exploration),
    MONITOR_FOCUS(R.string.shortcut_value_monitor_focus, R.string.shortcut_monitor_focus),
    AUTO_TRANSLATE(R.string.shortcut_value_auto_translate, R.string.shortcut_auto_translate),
    COPY_MORE(R.string.shortcut_value_copy_more, R.string.shortcut_copy_more),
    COPY_FULL_SCREEN(
        R.string.shortcut_value_copy_full_screen, R.string.shortcut_copy_full_screen),
    TAKE_FOCUS_SCREENSHOT(
        R.string.shortcut_value_take_focus_screenshot, R.string.shortcut_take_focus_screenshot),
    TASK_ASSISTANT(R.string.shortcut_value_task_assistant, R.string.task_title),
    SMART_CONTEXT_ADD(R.string.shortcut_value_smart_context_add, R.string.smart_context_add),
    TAP_TEXT_ADD(R.string.shortcut_value_tap_text_add, R.string.tap_text_add),
    SMART_CONTEXT_READ(R.string.shortcut_value_smart_context_read, R.string.smart_context_read_app),
    SUBTITLES(R.string.shortcut_value_subtitles, R.string.subtitle_toggle),
    SUBTITLE_FIND_AGAIN(R.string.shortcut_value_subtitle_find_again, R.string.subtitle_find_again),
    SCREEN_RECOGNITION(
        R.string.shortcut_value_screen_recognition, R.string.shortcut_screen_recognition),
    READ_CAPTCHA(R.string.shortcut_value_read_captcha, R.string.shortcut_read_captcha),
    VOICE_INPUT(R.string.shortcut_value_voice_input, R.string.shortcut_voice_input),
    MEDIA_CONTROL_OR_VOICE_INPUT(
        R.string.shortcut_value_media_control_or_voice_input,
        R.string.shortcut_media_control_or_voice_input),
    TOGGLE_SILENT_MODE(
        R.string.shortcut_value_toggle_silent_mode, R.string.shortcut_toggle_silent_mode),
    TRANSLATE_DICTATION(
        R.string.shortcut_value_translate_dictation, R.string.shortcut_translate_dictation),
    FULL_SCREEN_MONITOR(
        R.string.shortcut_value_full_screen_monitor,
        R.string.full_screen_monitor_toggle_command),
    FULL_SCREEN_MONITOR_HISTORY(
        R.string.shortcut_value_full_screen_monitor_history,
        R.string.full_screen_monitor_history_command),
    FULL_SCREEN_MONITOR_MODE(
        R.string.shortcut_value_full_screen_monitor_mode,
        R.string.full_screen_monitor_mode_command),
    FULL_SCREEN_MONITOR_REGION(
        R.string.shortcut_value_full_screen_monitor_region,
        R.string.full_screen_monitor_region_command),
    INCREASE_VOLUME(R.string.shortcut_value_increase_volume, R.string.shortcut_increase_volume),
    DECREASE_VOLUME(R.string.shortcut_value_decrease_volume, R.string.shortcut_decrease_volume),
    READ_NOTIFICATIONS(
        R.string.shortcut_value_read_notifications, R.string.shortcut_read_notifications),
    TOGGLE_NOTIFICATION_SPEECH(
        R.string.shortcut_value_toggle_notification_speech,
        R.string.shortcut_toggle_notification_speech),
    READ_LAST_NOTIFICATION(
        R.string.shortcut_value_read_last_notification, R.string.shortcut_read_last_notification),
    STOP_NOTIFICATION(
        R.string.shortcut_value_stop_notification, R.string.shortcut_stop_notification),
    INCREASE_MEDIA_VOLUME(
        R.string.shortcut_value_increase_media_volume, R.string.shortcut_increase_media_volume),
    DECREASE_MEDIA_VOLUME(
        R.string.shortcut_value_decrease_media_volume, R.string.shortcut_decrease_media_volume),
    INCREASE_CONTEXTUAL_VOLUME(
        R.string.shortcut_value_increase_contextual_volume,
        R.string.shortcut_increase_contextual_volume),
    DECREASE_CONTEXTUAL_VOLUME(
        R.string.shortcut_value_decrease_contextual_volume,
        R.string.shortcut_decrease_contextual_volume),
    TOGGLE_STOPWATCH(
        R.string.shortcut_value_toggle_stopwatch, R.string.shortcut_toggle_stopwatch),
    PAUSE_RESUME_STOPWATCH(
        R.string.shortcut_value_pause_resume_stopwatch, R.string.shortcut_pause_resume_stopwatch),
    SPEAK_STOPWATCH_ELAPSED(
        R.string.shortcut_value_speak_stopwatch_elapsed,
        R.string.shortcut_speak_stopwatch_elapsed),
    ADD_COUNTDOWN_ALARM(
        R.string.shortcut_value_add_countdown_alarm, R.string.shortcut_add_countdown_alarm),
    SHOW_COUNTDOWN_ALARMS(
        R.string.shortcut_value_show_countdown_alarms, R.string.shortcut_show_countdown_alarms),
    REWIND(R.string.shortcut_value_rewind, R.string.shortcut_rewind),
    FAST_FORWARD(R.string.shortcut_value_fast_forward, R.string.shortcut_fast_forward),
    VOICE_COMMANDS(R.string.shortcut_value_voice_commands, R.string.shortcut_voice_commands),
    SCREEN_SEARCH(R.string.shortcut_value_screen_search, R.string.title_show_screen_search),
    SHOW_HIDE_SCREEN(R.string.shortcut_value_show_hide_screen, R.string.title_show_hide_screen),
    PAUSE_BACKTALK(R.string.shortcut_value_pause_backtalk, R.string.title_pause_backtalk),
    PASS_THROUGH_NEXT_GESTURE(
        R.string.shortcut_value_pass_through_next_gesture, R.string.shortcut_pass_through_next),
    PRINT_NODE_TREE(R.string.shortcut_value_print_node_tree, R.string.shortcut_print_node_tree),
    SHOW_CUSTOM_ACTIONS(
        R.string.shortcut_value_show_custom_actions, R.string.shortcut_show_custom_actions),
    TUTORIAL(R.string.shortcut_value_tutorial, R.string.shortcut_tutorial),
    CONTROL_TELLING_TIME(
        R.string.shortcut_value_control_telling_time, R.string.shortcut_control_speak_time),
    PRACTICE_GESTURE(
        R.string.shortcut_value_practice_gestures, R.string.shortcut_practice_gestures),
    REPORT_GESTURE(R.string.shortcut_value_report_gesture, R.string.shortcut_report_gesture),
    SCREEN_OVERVIEW(R.string.shortcut_value_screen_overview, R.string.title_summarize_view),
    DESCRIBE_IMAGE(R.string.shortcut_value_describe_image, R.string.title_image_caption),
    ANNOUNCE_CURRENT_TIME_AND_DATE(
        R.string.shortcut_value_announce_current_time_and_date,
        R.string.shortcut_announce_current_time_and_date),
    ANNOUNCE_CURRENT_TITLE(
        R.string.shortcut_value_announce_current_title, R.string.shortcut_announce_current_title),
    ANNOUNCE_BATTERY_STATE(
        R.string.shortcut_value_announce_battery_state, R.string.shortcut_announce_battery_state),
    ANNOUNCE_STATUS(R.string.shortcut_value_announce_status, R.string.shortcut_announce_status),
    INSPECT_ITEM(R.string.shortcut_value_inspect_item, R.string.shortcut_inspect_item),
    COPY_ITEM_DETAILS(R.string.shortcut_value_copy_item_details, R.string.shortcut_copy_item_details),
    COPY_SCREEN_TREE(R.string.shortcut_value_copy_screen_tree, R.string.shortcut_copy_screen_tree),
    TOGGLE_SCRIPTS(R.string.shortcut_value_toggle_scripts, R.string.shortcut_toggle_scripts),
    ANNOUNCE_PHONETIC_PRONUNCIATION(
        R.string.shortcut_value_announce_phonetic_pronunciation,
        R.string.shortcut_announce_phonetic_pronunciation),
    SPEECH_PITCH_INCREASE(
        R.string.shortcut_value_speech_pitch_increase, R.string.shortcut_speech_pitch_increase),
    SPEECH_PITCH_DECREASE(
        R.string.shortcut_value_speech_pitch_decrease, R.string.shortcut_speech_pitch_decrease),
    SPEECH_RATE_INCREASE(
        R.string.shortcut_value_speech_rate_increase, R.string.shortcut_speech_rate_increase),
    SPEECH_RATE_DECREASE(
        R.string.shortcut_value_speech_rate_decrease, R.string.shortcut_speech_rate_decrease),
    PREVIOUS_ROW(R.string.shortcut_value_row_up, R.string.shortcut_row_up),
    PREVIOUS_COLUMN(R.string.shortcut_value_column_left, R.string.shortcut_column_left),
    NEXT_ROW(R.string.shortcut_value_row_down, R.string.shortcut_row_down),
    NEXT_COLUMN(R.string.shortcut_value_column_right, R.string.shortcut_column_right),
    CONTROL_TEXT_FORMATTING(
        R.string.shortcut_value_control_text_formatting, R.string.title_switch_text_formatting),
    DESCRIBE_TEXT_FORMATTING(
        R.string.shortcut_value_describe_text_formatting, R.string.title_text_formatting_menu),
    OPEN_LINK(R.string.shortcut_value_open_link, R.string.shortcut_open_link),
    DIRECT_SWIPE_UP(R.string.shortcut_value_direct_swipe_up, R.string.shortcut_direct_swipe_up),
    DIRECT_SWIPE_DOWN(
        R.string.shortcut_value_direct_swipe_down, R.string.shortcut_direct_swipe_down),
    DIRECT_SWIPE_LEFT(
        R.string.shortcut_value_direct_swipe_left, R.string.shortcut_direct_swipe_left),
    DIRECT_SWIPE_RIGHT(
        R.string.shortcut_value_direct_swipe_right, R.string.shortcut_direct_swipe_right),
    INCREASE_SLIDER(R.string.shortcut_value_increase_slider, R.string.shortcut_increase_slider),
    DECREASE_SLIDER(R.string.shortcut_value_decrease_slider, R.string.shortcut_decrease_slider),
    ADJUST_SLIDER_VALUE(R.string.shortcut_value_adjust_slider_value, R.string.shortcut_adjust_slider_value),
    SPLIT_SCREEN(R.string.shortcut_value_split_screen, R.string.shortcut_split_screen),
    END_CALL(R.string.shortcut_value_end_call, R.string.shortcut_end_call),
    SPEAK_NETWORK_INFO(
        R.string.shortcut_value_speak_network_info, R.string.shortcut_speak_network_info),
    SPEAK_LIGHTING(R.string.shortcut_value_speak_lighting, R.string.shortcut_speak_lighting),
    LIST_BROWSING(R.string.shortcut_value_list_browsing, R.string.shortcut_list_browsing),
    FULL_TEXT_SELECTION(
        R.string.shortcut_value_full_text_selection, R.string.shortcut_full_text_selection),
    READING_MODE(R.string.shortcut_value_reading_mode, R.string.shortcut_reading_mode),
    EDIT_NODE_ALIAS(R.string.shortcut_value_edit_node_alias, R.string.shortcut_edit_node_alias),
    ADD_CONTENT_BLACKLIST(
        R.string.shortcut_value_add_content_blacklist, R.string.shortcut_add_content_blacklist),
    EDIT_DICTIONARY(R.string.shortcut_value_edit_dictionary, R.string.shortcut_edit_dictionary);

    @StringRes final int actionKeyResId;
    @StringRes final int actionNameResId;

    TalkbackAction(@StringRes int actionKeyResId, @StringRes int actionNameResId) {
      this.actionKeyResId = actionKeyResId;
      this.actionNameResId = actionNameResId;
    }
  }

  ///////////////////////////////////////////////////////////////////////////
  // Constants

  // Copies hidden constants from framework.
  /**
   * The user has performed a touch-exploration gesture on the touch screen without ever triggering
   * gesture detection. This gesture is only dispatched when {@link
   * FeatureSupport#FLAG_SEND_MOTION_EVENTS} is set.
   */
  public static final int GESTURE_TOUCH_EXPLORATION = -2;

  /**
   * The user has performed a passthrough gesture on the touch screen without ever triggering
   * gesture detection. This gesture is only dispatched when {@link
   * FeatureSupport#FLAG_SEND_MOTION_EVENTS} is set.
   */
  public static final int GESTURE_PASSTHROUGH = -1;

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Member variables

  protected String actionUnassigned;
  protected String actionTalkbackContextMenu;
  protected String actionNextReadingMenuSetting;
  protected String actionReadingMenuUp;
  protected String actionReadingMenuDown;
  protected String actionShortcut;
  protected String nextWindowShortcut;
  protected String mediaControlShortcut;
  protected String legacyMediaControlShortcut;

  private final String actionGestureUnsupported;

  private Context context;
  private boolean gestureSetEnabled;
  private boolean reverseSwipes;
  // Specify which gesture set (0/1) is activated. Default value is 0.
  private int currentGestureSet;
  private final SharedPreferences prefs;
  private int previousScreenLayout = 0;
  private final List<HashMap<String, GestureCollector>> actionToGesture = new ArrayList<>();
  private final List<HashMap<Integer, String>> gestureIdToActionKey = new ArrayList<>();
  private HashMap<Integer, String> fingerprintGestureIdToActionKey = new HashMap<>();

  // The preference key of each gesture, which names it in the gestures of each app.
  private volatile Map<Integer, String> gestureIdToKey = new HashMap<>();

  /** Reloads preferences whenever their values change. */
  private final OnSharedPreferenceChangeListener sharedPreferenceChangeListener =
      (prefs, key) -> {
        loadGestureIdToActionKeyMap();
        if (context.getResources().getString(R.string.pref_gesture_set_key).equals(key)) {
          currentGestureSet =
              SharedPreferencesUtils.getIntFromStringPref(
                  prefs,
                  context.getResources(),
                  R.string.pref_gesture_set_key,
                  R.string.pref_gesture_set_value_default);
        } else if (context
            .getResources()
            .getString(R.string.pref_multiple_gesture_set_key)
            .equals(key)) {
          gestureSetEnabled =
              isGestureSetEnabled(
                  context,
                  prefs,
                  R.string.pref_multiple_gesture_set_key,
                  R.bool.pref_multiple_gesture_set_default);
        }
      };

  public GestureShortcutMapping(Context context) {
    this.context = context;
    actionGestureUnsupported = context.getString(R.string.shortcut_value_unsupported);
    actionUnassigned = context.getString(R.string.shortcut_value_unassigned);
    actionTalkbackContextMenu = context.getString(R.string.shortcut_value_talkback_breakout);
    actionNextReadingMenuSetting = context.getString(R.string.shortcut_value_select_next_setting);
    actionReadingMenuUp =
        context.getString(R.string.shortcut_value_selected_setting_previous_action);
    actionReadingMenuDown = context.getString(R.string.shortcut_value_selected_setting_next_action);
    actionShortcut = context.getString(R.string.shortcut_value_show_custom_actions);
    nextWindowShortcut = context.getString(R.string.shortcut_value_next_window);
    mediaControlShortcut = context.getString(R.string.shortcut_value_media_control_or_voice_input);
    legacyMediaControlShortcut = context.getString(R.string.shortcut_value_media_control);
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.registerOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
    loadGestureIdToActionKeyMap();
    loadGestureKeys();
    gestureSetEnabled =
        isGestureSetEnabled(
            context,
            prefs,
            R.string.pref_multiple_gesture_set_key,
            R.bool.pref_multiple_gesture_set_default);
    currentGestureSet =
        gestureSetEnabled
            ? SharedPreferencesUtils.getIntFromStringPref(
                prefs,
                context.getResources(),
                R.string.pref_gesture_set_key,
                R.string.pref_gesture_set_value_default)
            : 0;
  }

  public void onConfigurationChanged(Configuration newConfig) {
    if (newConfig != null && newConfig.screenLayout != previousScreenLayout) {
      loadGestureIdToActionKeyMap();
      loadGestureKeys();
      previousScreenLayout = newConfig.screenLayout;
    }
  }

  public void onUnbind() {
    prefs.unregisterOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
  }

  public int switchGestureSet(boolean isNext) {
    gestureSetEnabled =
        isGestureSetEnabled(
            context,
            prefs,
            R.string.pref_multiple_gesture_set_key,
            R.bool.pref_multiple_gesture_set_default);

    if (!gestureSetEnabled) {
      currentGestureSet = 0;
      return 0;
    }
    int gestureSet =
        SharedPreferencesUtils.getIntFromStringPref(
            prefs,
            context.getResources(),
            R.string.pref_gesture_set_key,
            R.string.pref_gesture_set_value_default);
    gestureSet =
        isNext
            ? (gestureSet + 1) % NUMBER_OF_GESTURE_SET
            : (gestureSet == 0) ? (NUMBER_OF_GESTURE_SET - 1) : (gestureSet - 1);
    SharedPreferencesUtils.putStringPref(
        prefs, context.getResources(), R.string.pref_gesture_set_key, String.valueOf(gestureSet));
    return gestureSet;
  }

  /** Returns gesture shortcut name for talkback context menu. */
  @Override
  @Nullable
  public CharSequence nodeMenuShortcut() {
    return getGestureFromActionKey(actionTalkbackContextMenu);
  }

  @Override
  @Nullable
  public CharSequence readingMenuNextSettingShortcut() {
    return getGestureFromActionKey(actionNextReadingMenuSetting);
  }

  @Override
  @Nullable
  public CharSequence readingMenuDownShortcut() {
    return getGestureFromActionKey(actionReadingMenuDown);
  }

  @Override
  @Nullable
  public CharSequence readingMenuUpShortcut() {
    return getGestureFromActionKey(actionReadingMenuUp);
  }

  @Override
  @Nullable
  public CharSequence actionsShortcut() {
    return getGestureFromActionKey(actionShortcut);
  }

  @Override
  @Nullable
  public CharSequence nextWindowShortcut() {
    return getGestureFromActionKey(nextWindowShortcut);
  }

  @Override
  @Nullable
  public CharSequence mediaControlShortcut() {
    CharSequence shortcut = getGestureFromActionKey(mediaControlShortcut);
    return TextUtils.isEmpty(shortcut)
        ? getGestureFromActionKey(legacyMediaControlShortcut)
        : shortcut;
  }

  @Override
  public CharSequence screenSearchNoKeywordHint() {
    return GestureHints.screenSearchNoKeywordHint(context, this);
  }

  public int getActionGestureId(int gestureId) {
    return ReverseSwipeSettings.mapTouchGesture(gestureId, reverseSwipes);
  }

  @Nullable
  public static String getSwipePreferenceTitle(Context context, String key, boolean reverse) {
    String baseKey = getPrefKeyWithGestureSet(key, 0);
    boolean rtl = reverse && WindowUtils.isScreenLayoutRTL(context);
    for (TalkBackGesture gesture : TalkBackGesture.values()) {
      if (gesture.gestureType != SINGLE_FINGER
          || !ReverseSwipeSettings.isOneFingerSwipe(gesture.gestureId)
          || !context.getString(gesture.keyId).equals(baseKey)) {
        continue;
      }
      if ((gesture.rtlType == LTR_GESTURE && rtl)
          || (gesture.rtlType == RTL_GESTURE && !rtl)) {
        continue;
      }
      return getGestureString(
          context, ReverseSwipeSettings.mapTouchGesture(gesture.gestureId, reverse));
    }
    return null;
  }

  /**
   * Gets corresponding action from gesture-action mappings.
   *
   * @param gestureId The gesture id corresponds to the action
   * @return action key string
   */
  public String getActionKeyFromGestureId(int gestureId) {
    EdgeGesture edge = EdgeGesture.fromId(gestureId);
    if (edge != null) {
      return EdgeGesture.isEnabled(prefs) ? edge.action(prefs, actionUnassigned) : actionUnassigned;
    }
    @Nullable String appAction = AppGestures.action(gestureIdToKey.get(getActionGestureId(gestureId)));
    if (appAction != null) {
      return appAction;
    }
    String profile = GestureProfiles.action(gestureIdToKey.get(getActionGestureId(gestureId)));
    return profile != null ? profile : getActionKeyFromGestureId(currentGestureSet, gestureId);
  }

  public boolean hasGestureOverride(int gestureId) {
    String key = gestureIdToKey.get(getActionGestureId(gestureId));
    return AppGestures.action(key) != null || GestureProfiles.action(key) != null;
  }

  public String getActionKeyFromPrefKey(String key, String defaultValue) {
    @Nullable String appAction = AppGestures.action(key);
    if (appAction != null) {
      return appAction;
    }
    @Nullable String profileAction = GestureProfiles.action(key);
    if (profileAction != null) {
      return profileAction;
    }
    int gestureSet = gestureSetEnabled ? currentGestureSet : 0;
    return prefs.getString(getPrefKeyWithGestureSet(key, gestureSet), defaultValue);
  }

  private void loadGestureKeys() {
    Map<Integer, String> keys = new HashMap<>();
    for (TalkBackGesture gesture : TalkBackGesture.values()) {
      // Fingerprint gesture IDs are numbered apart from the others.
      if (gesture.gestureType == FINGERPRINT || skipGestureForRTL(gesture)) {
        continue;
      }
      keys.put(gesture.gestureId, context.getString(gesture.keyId));
    }
    gestureIdToKey = keys;
  }

  private String getActionKeyFromGestureId(int index, int gestureId) {
    if (index < 0 || index >= NUMBER_OF_GESTURE_SET) {
      // Uses index 0 as a fallback.
      LogUtils.w(TAG, "Gesture set is not allowed; fallback to 0.");
      index = 0;
    }
    String action = gestureIdToActionKey.get(index).get(gestureId);
    return action == null ? actionUnassigned : action;
  }

  /** Returns {@code true} if this gesture is supported. */
  public boolean isSupportedGesture(int gestureId) {
    String action = gestureIdToActionKey.get(0).get(gestureId);
    return action != null && !TextUtils.equals(action, actionGestureUnsupported);
  }

  /**
   * Gets corresponding action from fingerprint gesture-action mappings.
   *
   * @param fingerprintGestureId The fingerprint gesture id corresponds to the action
   * @return action key string
   */
  public String getActionKeyFromFingerprintGestureId(int fingerprintGestureId) {
    String action = fingerprintGestureIdToActionKey.get(fingerprintGestureId);
    return action == null ? actionUnassigned : action;
  }

  /**
   * Gets the highest priority gesture text for given action, including fingerprint gestures.
   *
   * <p><b>Priority:</b> 1. Default multi-finger gesture. 2. Default single-finger gesture. 3. User
   * customized multi-finger gesture. 4. User customized single-finger gesture. 5. Fingerprint
   * gesture.
   *
   * @param action The corresponding action assigned to the gesture
   * @return gesture text, or null if no gesture assigned to the action
   */
  @Nullable
  public String getGestureFromActionKey(String action) {
    if (GestureProfiles.isActive() || AppGestures.hasGestures()) {
      GestureCollector matches = new GestureCollector();
      for (TalkBackGesture gesture : TalkBackGesture.values()) {
        if (skipGestureForRTL(gesture)) continue;
        int id = getActionGestureId(gesture.gestureId);
        String assigned;
        if (gesture.gestureType == FINGERPRINT) {
          assigned = fingerprintGestureIdToActionKey.get(gesture.gestureId);
        } else {
          if (!gestureIdToActionKey.get(currentGestureSet).containsKey(id)) continue;
          assigned = getActionKeyFromGestureId(id);
        }
        if (TextUtils.equals(action, assigned)) matches.addCustomizedGesture(gesture);
      }
      TalkBackGesture gesture = matches.getPrioritizedGesture();
      if (gesture == null) return null;
      return gesture.gestureType == FINGERPRINT
          ? getFingerprintGestureString(context, gesture.gestureId)
          : getGestureString(context, getActionGestureId(gesture.gestureId));
    }
    if (TextUtils.isEmpty(action) || !actionToGesture.get(currentGestureSet).containsKey(action)) {
      return null;
    }

    GestureCollector gestureCollector = actionToGesture.get(currentGestureSet).get(action);
    TalkBackGesture gesture = gestureCollector.getPrioritizedGesture();
    if (gesture == null) {
      LogUtils.w(
          TAG, "The Action is loaded in the mapping table, but no suitable gesture be found.");
      return null;
    }

    if (gesture.gestureType == FINGERPRINT) {
      return getFingerprintGestureString(context, gesture.gestureId);
    }

    return getGestureString(context, getActionGestureId(gesture.gestureId));
  }

  /**
   * Gets the gesture text from {@link #getGestureFromActionKey(String)} for each action.
   *
   * @param actions The corresponding actions assigned to the gesture
   * @return a list of gesture texts
   */
  @NonNull
  public List<String> getGestureTextsFromActionKeys(String... actions) {
    List<String> matchedGestures = new ArrayList<>();

    for (String action : actions) {
      String gestureString = getGestureFromActionKey(action);
      if (!TextUtils.isEmpty(gestureString)) {
        matchedGestures.add(gestureString);
      }
    }
    return matchedGestures;
  }

  /** Returns the action of each gesture in the current gesture set, by gesture ID. */
  public Map<Integer, String> getGestureActions() {
    return new HashMap<>(gestureIdToActionKey.get(currentGestureSet));
  }

  /**
   * Returns an action-gesture mapping including all actions. The map key is an action key. The map
   * value is the text of the gesture which is assigned to the action.
   */
  public HashMap<String, String> getAllGestureTexts() {
    final HashMap<String, String> actionKeyToGestureText = new HashMap<>();
    actionToGesture
        .get(currentGestureSet)
        .forEach(
            (action, gestureCollector) -> {
              TalkBackGesture gesture = gestureCollector.getPrioritizedGesture();
              if (gesture == null) {
                return;
              }

              if (gesture.gestureType == FINGERPRINT) {
                actionKeyToGestureText.put(
                    action, getFingerprintGestureString(context, gesture.gestureId));
              } else {
                actionKeyToGestureText.put(
                    action, getGestureString(context, getActionGestureId(gesture.gestureId)));
              }
            });
    return actionKeyToGestureText;
  }

  /** Loads gesture-action mappings from shared preference. */
  private void loadGestureIdToActionKeyMap() {
    loadGestureIdToActionKeyMap(
        FeatureSupport.isMultiFingerGestureSupported(),
        FeatureSupport.isFingerprintGestureSupported(context));
  }

  /** Loads gesture-action mappings with multi-finger gesture on. It's only for testing purpose. */
  @VisibleForTesting
  protected void loadGestureIdToActionKeyMapWithMultiFingerGesture() {
    loadGestureIdToActionKeyMap(
        /* isMultiFingerOn= */ true, FeatureSupport.isFingerprintGestureSupported(context));
  }

  private void loadGestureIdToActionKeyMap(boolean isMultiFingerOn, boolean isFingerprintOn) {
    reverseSwipes = ReverseSwipeSettings.isEnabled(prefs);
    LogUtils.d(
        TAG,
        "loadActionToGestureIdMap - isMultiFingerOn : "
            + isMultiFingerOn
            + " isFingerprintOn : "
            + isFingerprintOn);

    // We initialize the list in the first run and later only update its elements.
    boolean isFirstRun = actionToGesture.isEmpty();

    HashMap<Integer, String> newFingerPrintGestureIdToActionKey = new HashMap<>();
    for (int index = 0; index < NUMBER_OF_GESTURE_SET; index++) {
      HashMap<Integer, String> gestureIdToActionKeyMap = new HashMap<>();
      HashMap<String, GestureCollector> actionToGestureMap = new HashMap<>();
      // Load TalkBack gestures.
      for (TalkBackGesture gesture : TalkBackGesture.values()) {
        if ((gesture.gestureId == ROTATE_CLOCKWISE || gesture.gestureId == ROTATE_COUNTERCLOCKWISE)
            && !prefs.getBoolean(context.getString(R.string.pref_two_finger_rotation_key), true)) continue;
        if (com.google.android.accessibility.talkback.gesture.extended.ExtendedGestures.contains(gesture.gestureId)
            && !com.google.android.accessibility.talkback.gesture.extended.ExtendedGestures.isEnabledForId(prefs, gesture.gestureId)) {
          continue;
        }
        // For some gestures, we have different behavior if the device is RTL. Skip the value of
        // non-RTL if it's RTL, and vice versa.
        if (skipGestureForRTL(gesture)) {
          continue;
        }

        // Skip multi-finger gestures when isMultiFingerOn = false.
        if (!isMultiFingerOn && gesture.gestureType == MULTI_FINGER) {
          // Android 11 still sends the one-finger double tap gestures while the Actions reading
          // control asks for them, so they need an action, but no gesture name or setting.
          if (FeatureSupport.doesServiceHandleDoubleTap()
              && (gesture == TalkBackGesture.ONE_FINGER_DOUBLE_TAP
                  || gesture == TalkBackGesture.ONE_FINGER_DOUBLE_TAP_AND_HOLD)) {
            String keyId = getPrefKeyWithGestureSet(context.getString(gesture.keyId), index);
            gestureIdToActionKeyMap.put(
                gesture.gestureId,
                prefs.getString(keyId, context.getString(gesture.defaultActionId)));
          }
          continue;
        }

        // Skip fingerprint gestures when isFingerprintOn = false.
        if (!isFingerprintOn && gesture.gestureType == FINGERPRINT) {
          continue;
        }

        String keyId = getPrefKeyWithGestureSet(context.getString(gesture.keyId), index);
        String action = prefs.getString(keyId, context.getString(gesture.defaultActionId));

        GestureCollector gestureCollector;
        if (actionToGestureMap.containsKey(action)) {
          gestureCollector = actionToGestureMap.get(action);
        } else {
          gestureCollector = new GestureCollector();
        }

        // Check the action is default or customized action.
        if (TextUtils.equals(action, context.getString(gesture.defaultActionId))) {
          gestureCollector.addDefaultGesture(gesture);
        } else {
          gestureCollector.addCustomizedGesture(gesture);
        }

        actionToGestureMap.put(action, gestureCollector);

        // Load the mapping table of the gesture id to the action.
        if (gesture.gestureType == FINGERPRINT) {
          // Fingerprint gestures use another gesture id system.
          newFingerPrintGestureIdToActionKey.put(
              gesture.gestureId,
              prefs.getString(
                  context.getString(gesture.keyId), context.getString(gesture.defaultActionId)));
        } else {
          gestureIdToActionKeyMap.put(getActionGestureId(gesture.gestureId), action);
        }
      }

      // Don't need to keep unassigned action in the map.
      actionToGestureMap.remove(actionUnassigned);

      if (isFirstRun) {
        gestureIdToActionKey.add(gestureIdToActionKeyMap);
        actionToGesture.add(actionToGestureMap);
      } else {
        gestureIdToActionKey.set(index, gestureIdToActionKeyMap);
        actionToGesture.set(index, actionToGestureMap);
      }
    }
    fingerprintGestureIdToActionKey = newFingerPrintGestureIdToActionKey;
  }

  private boolean skipGestureForRTL(TalkBackGesture gesture) {
    if (gesture.rtlType == RTL_UNRELATED) {
      return false;
    }

    if (WindowUtils.isScreenLayoutRTL(context)) {
      // Skip LTR gestures.
      if (gesture.rtlType == LTR_GESTURE) {
        return true;
      }
    } else {
      // Skip RTL gestures.
      if (gesture.rtlType == RTL_GESTURE) {
        return true;
      }
    }

    return false;
  }

  public void dump(Logger dumpLogger) {
    dumpLogger.log("Gesture mapping");
    for (Map.Entry<Integer, String> entry : gestureIdToActionKey.get(0).entrySet()) {
      dumpLogger.log(
          "Gesture = %s, action = %s", getGestureString(context, entry.getKey()), entry.getValue());
    }
    dumpLogger.log("");
  }

  /** Returns the corresponding action resource Id of action key. */
  public static String getActionString(Context context, String actionKeyString) {
    String profileLabel = GestureProfiles.label(context, SharedPreferencesUtils.getSharedPreferences(context), actionKeyString);
    if (profileLabel != null) return profileLabel;
    String customMenu = CustomMenus.label(context, actionKeyString);
    if (customMenu != null) return customMenu;
    String menuLabel = MenuGestureActions.label(context, actionKeyString);
    if (menuLabel != null) return menuLabel;
    for (TalkbackAction action : TalkbackAction.values()) {
      if (action.actionKeyResId != -1
          && TextUtils.equals(context.getString(action.actionKeyResId), actionKeyString)) {
        return context.getString(action.actionNameResId);
      }
    }
    @Nullable String navigationLabel = NavigationGestureActions.label(context, actionKeyString);
    if (navigationLabel != null) {
      return navigationLabel;
    }
    @Nullable String openAppLabel = OpenAppActions.label(context, actionKeyString);
    if (openAppLabel != null) {
      return openAppLabel;
    }
    @Nullable String tapTextLabel = TapTextActions.label(context, actionKeyString);
    if (tapTextLabel != null) {
      return tapTextLabel;
    }
    @Nullable String extendedLabel = ExtendedCommandActions.labelFor(context, actionKeyString);
    if (extendedLabel != null) {
      return extendedLabel;
    }
    @Nullable String pluginLabel = PluginCommands.label(context, actionKeyString);
    if (pluginLabel != null) {
      return pluginLabel;
    }
    return context.getString(R.string.shortcut_unassigned);
  }

  public static Map<String, String> voiceAssignmentKeys(Context context) {
    SharedPreferences preferences = SharedPreferencesUtils.getSharedPreferences(context);
    int set = isGestureSetEnabled(context, preferences, R.string.pref_multiple_gesture_set_key,
        R.bool.pref_multiple_gesture_set_default)
        ? SharedPreferencesUtils.getIntFromStringPref(preferences, context.getResources(),
            R.string.pref_gesture_set_key, R.string.pref_gesture_set_value_default) : 0;
    Map<String, String> result = new java.util.LinkedHashMap<>();
    boolean rtl = WindowUtils.isScreenLayoutRTL(context);
    for (TalkBackGesture gesture : TalkBackGesture.values()) {
      if (gesture.gestureType != SINGLE_FINGER
          || gesture.rtlType == LTR_GESTURE && rtl || gesture.rtlType == RTL_GESTURE && !rtl) continue;
      String label = getGestureString(context, gesture.gestureId);
      if (label != null) result.put(label, getPrefKeyWithGestureSet(context.getString(gesture.keyId), set));
    }
    return result;
  }

  /** Returns if the device supports multiple gesture set. */
  public static boolean isGestureSetEnabled(
      Context context, SharedPreferences prefs, int resKeyId, int defaultValue) {
    return FeatureSupport.supportMultipleGestureSet()
        && FeatureFlagReader.useMultipleGestureSet(context)
        && SharedPreferencesUtils.getBooleanPref(
            prefs, context.getResources(), resKeyId, defaultValue);
  }

  /** Returns derived preference key which is affixed with gesture set. */
  public static String getPrefKeyWithGestureSet(String key, int gestureSet) {
    if (gestureSet < 0 || gestureSet >= NUMBER_OF_GESTURE_SET) {
      gestureSet = 0;
    }
    String derivedKey = key;
    int splitIndex = key.indexOf("-");
    if (gestureSet == 0) {
      if (splitIndex != -1) {
        derivedKey = key.substring(0, splitIndex);
      }
    } else {
      if (splitIndex == -1) {
        derivedKey = key + "-" + gestureSet;
      } else {
        derivedKey = key.substring(0, splitIndex + 1) + gestureSet;
      }
    }
    return derivedKey;
  }

  /** Returns the corresponding TalkBack action null when undefined. */
  @Nullable
  public TalkbackAction getActionEvent(String actionKeyString) {
    for (TalkbackAction action : TalkbackAction.values()) {
      if (action.actionKeyResId != -1
          && TextUtils.equals(context.getString(action.actionKeyResId), actionKeyString)) {
        return action;
      }
    }
    return null;
  }

  /** Returns the corresponding gesture string of gesture id. */
  @Nullable
  @SuppressLint("NullTernary") // existing logic
  public static String getGestureString(Context context, int gestureId) {
    EdgeGesture edge = EdgeGesture.fromId(gestureId);
    if (edge != null) {
      return context.getString(edge.edge.title) + ", " + edge.title(context);
    }
    if (gestureId == ROTATE_CLOCKWISE) return context.getString(R.string.title_pref_shortcut_2finger_rotate_clockwise);
    if (gestureId == ROTATE_COUNTERCLOCKWISE) return context.getString(R.string.title_pref_shortcut_2finger_rotate_counterclockwise);
    if (gestureId == PINCH_IN) return context.getString(R.string.title_pref_shortcut_2finger_pinch);
    if (gestureId == PINCH_OUT) return context.getString(R.string.title_pref_shortcut_2finger_spread);
    if (com.google.android.accessibility.talkback.gesture.extended.ExtendedGestures.contains(gestureId)) {
      return com.google.android.accessibility.talkback.gesture.extended.ExtendedGestures.name(context, gestureId);
    }

    if (FormFactorUtils.isAndroidXr()) {
      return getGestureStringForXR(context, gestureId);
    }

    return switch (gestureId) {
      case AccessibilityService.GESTURE_SWIPE_UP ->
          context.getString(R.string.title_pref_shortcut_up);
      case AccessibilityService.GESTURE_SWIPE_DOWN ->
          context.getString(R.string.title_pref_shortcut_down);
      case AccessibilityService.GESTURE_SWIPE_LEFT ->
          context.getString(R.string.title_pref_shortcut_left);
      case AccessibilityService.GESTURE_SWIPE_RIGHT ->
          context.getString(R.string.title_pref_shortcut_right);
      case AccessibilityService.GESTURE_SWIPE_UP_AND_DOWN ->
          context.getString(R.string.title_pref_shortcut_up_and_down);
      case AccessibilityService.GESTURE_SWIPE_DOWN_AND_UP ->
          context.getString(R.string.title_pref_shortcut_down_and_up);
      case AccessibilityService.GESTURE_SWIPE_LEFT_AND_RIGHT ->
          context.getString(R.string.title_pref_shortcut_left_and_right);
      case AccessibilityService.GESTURE_SWIPE_RIGHT_AND_LEFT ->
          context.getString(R.string.title_pref_shortcut_right_and_left);
      case AccessibilityService.GESTURE_SWIPE_UP_AND_RIGHT ->
          context.getString(R.string.title_pref_shortcut_up_and_right);
      case AccessibilityService.GESTURE_SWIPE_UP_AND_LEFT ->
          context.getString(R.string.title_pref_shortcut_up_and_left);
      case AccessibilityService.GESTURE_SWIPE_DOWN_AND_RIGHT ->
          context.getString(R.string.title_pref_shortcut_down_and_right);
      case AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT ->
          context.getString(R.string.title_pref_shortcut_down_and_left);
      case AccessibilityService.GESTURE_SWIPE_RIGHT_AND_DOWN ->
          context.getString(R.string.title_pref_shortcut_right_and_down);
      case AccessibilityService.GESTURE_SWIPE_RIGHT_AND_UP ->
          context.getString(R.string.title_pref_shortcut_right_and_up);
      case AccessibilityService.GESTURE_SWIPE_LEFT_AND_DOWN ->
          context.getString(R.string.title_pref_shortcut_left_and_down);
      case AccessibilityService.GESTURE_SWIPE_LEFT_AND_UP ->
          context.getString(R.string.title_pref_shortcut_left_and_up);
      case AccessibilityService.GESTURE_2_FINGER_SWIPE_UP ->
          context.getString(R.string.title_pref_shortcut_2finger_swipe_up);
      case AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN ->
          context.getString(R.string.title_pref_shortcut_2finger_swipe_down);
      case AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT ->
          context.getString(R.string.title_pref_shortcut_2finger_swipe_left);
      case AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT ->
          context.getString(R.string.title_pref_shortcut_2finger_swipe_right);
      case AccessibilityService.GESTURE_2_FINGER_SINGLE_TAP ->
          context.getString(R.string.title_pref_shortcut_2finger_1tap);
      case AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP ->
          context.getString(R.string.title_pref_shortcut_2finger_2tap);
      case AccessibilityService.GESTURE_2_FINGER_TRIPLE_TAP ->
          context.getString(R.string.title_pref_shortcut_2finger_3tap);
      case AccessibilityService.GESTURE_3_FINGER_SWIPE_UP ->
          context.getString(R.string.title_pref_shortcut_3finger_swipe_up);
      case AccessibilityService.GESTURE_3_FINGER_SWIPE_DOWN ->
          context.getString(R.string.title_pref_shortcut_3finger_swipe_down);
      case AccessibilityService.GESTURE_3_FINGER_SWIPE_LEFT ->
          context.getString(R.string.title_pref_shortcut_3finger_swipe_left);
      case AccessibilityService.GESTURE_3_FINGER_SWIPE_RIGHT ->
          context.getString(R.string.title_pref_shortcut_3finger_swipe_right);
      case AccessibilityService.GESTURE_3_FINGER_SINGLE_TAP ->
          context.getString(R.string.title_pref_shortcut_3finger_1tap);
      case AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP ->
          context.getString(R.string.title_pref_shortcut_3finger_2tap);
      case AccessibilityService.GESTURE_3_FINGER_TRIPLE_TAP ->
          context.getString(R.string.title_pref_shortcut_3finger_3tap);
      case AccessibilityService.GESTURE_4_FINGER_SWIPE_UP ->
          context.getString(R.string.title_pref_shortcut_4finger_swipe_up);
      case AccessibilityService.GESTURE_4_FINGER_SWIPE_DOWN ->
          context.getString(R.string.title_pref_shortcut_4finger_swipe_down);
      case AccessibilityService.GESTURE_4_FINGER_SWIPE_LEFT ->
          context.getString(R.string.title_pref_shortcut_4finger_swipe_left);
      case AccessibilityService.GESTURE_4_FINGER_SWIPE_RIGHT ->
          context.getString(R.string.title_pref_shortcut_4finger_swipe_right);
      case AccessibilityService.GESTURE_4_FINGER_SINGLE_TAP ->
          context.getString(R.string.title_pref_shortcut_4finger_1tap);
      case AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP ->
          context.getString(R.string.title_pref_shortcut_4finger_2tap);
      case AccessibilityService.GESTURE_4_FINGER_TRIPLE_TAP ->
          context.getString(R.string.title_pref_shortcut_4finger_3tap);
      case AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP_AND_HOLD ->
          context.getString(R.string.title_pref_shortcut_2finger_2tap_hold);
      case AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP_AND_HOLD ->
          context.getString(R.string.title_pref_shortcut_3finger_2tap_hold);
      case AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP_AND_HOLD ->
          context.getString(R.string.title_pref_shortcut_4finger_2tap_hold);
      case GESTURE_TOUCH_EXPLORATION ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_touch_explore)
              : null;
      case GESTURE_PASSTHROUGH ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_pass_through)
              : null;
      case AccessibilityService.GESTURE_UNKNOWN ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_unknown)
              : null;
      case AccessibilityService.GESTURE_DOUBLE_TAP ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_double_tap)
              : null;
      case AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_double_tap_and_hold)
              : null;
      case AccessibilityService.GESTURE_2_FINGER_TRIPLE_TAP_AND_HOLD ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_2finger_3tap_hold)
              : null;
      case AccessibilityService.GESTURE_3_FINGER_SINGLE_TAP_AND_HOLD ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_3finger_tap_hold)
              : null;
      case AccessibilityService.GESTURE_3_FINGER_TRIPLE_TAP_AND_HOLD ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_3finger_3tap_hold)
              : null;
      default -> null;
    };
  }

  @Nullable
  public static String getFingerprintGestureString(Context context, int fingerprintGestureId) {
    return switch (fingerprintGestureId) {
      case FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_UP ->
          context.getString(R.string.title_pref_shortcut_fingerprint_up);
      case FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_DOWN ->
          context.getString(R.string.title_pref_shortcut_fingerprint_down);
      case FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_RIGHT ->
          context.getString(R.string.title_pref_shortcut_fingerprint_right);
      case FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_LEFT ->
          context.getString(R.string.title_pref_shortcut_fingerprint_left);
      default -> null;
    };
  }

  @Nullable
  @SuppressLint("NullTernary") // existing logic
  private static String getGestureStringForXR(Context context, int gestureId) {
    return switch (gestureId) {
      case AccessibilityService.GESTURE_SWIPE_UP ->
          context.getString(R.string.title_pref_shortcut_up_xr);
      case AccessibilityService.GESTURE_SWIPE_DOWN ->
          context.getString(R.string.title_pref_shortcut_down_xr);
      case AccessibilityService.GESTURE_SWIPE_LEFT ->
          context.getString(R.string.title_pref_shortcut_left_xr);
      case AccessibilityService.GESTURE_SWIPE_RIGHT ->
          context.getString(R.string.title_pref_shortcut_right_xr);
      case AccessibilityService.GESTURE_2_FINGER_SINGLE_TAP ->
          context.getString(R.string.title_pref_shortcut_2finger_1tap_xr);
      case AccessibilityService.GESTURE_3_FINGER_SWIPE_LEFT ->
          context.getString(R.string.title_pref_shortcut_3finger_swipe_left_xr);
      case AccessibilityService.GESTURE_3_FINGER_SWIPE_RIGHT ->
          context.getString(R.string.title_pref_shortcut_3finger_swipe_right_xr);
      case AccessibilityService.GESTURE_3_FINGER_SINGLE_TAP ->
          context.getString(R.string.title_pref_shortcut_3finger_1tap_xr);
      case AccessibilityService.GESTURE_DOUBLE_TAP ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_double_tap_xr)
              : null;
      case AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD ->
          FeatureSupport.supportGestureMotionEvents()
              ? context.getString(R.string.gesture_name_double_tap_and_hold_xr)
              : null;
      default -> null;
    };
  }

  /** Keeps different kind of gestures for a TalkBack action, and prioritizes gestures. */
  private static class GestureCollector {
    List<TalkBackGesture> defaultGestures = new ArrayList<>();
    List<TalkBackGesture> customizedGestures = new ArrayList<>();

    void addDefaultGesture(TalkBackGesture gesture) {
      defaultGestures.add(gesture);
    }

    void addCustomizedGesture(TalkBackGesture gesture) {
      customizedGestures.add(gesture);
    }

    /**
     * Returns the gesture id with the highest priority, it will return null if no suitable gesture
     * in the collector.
     */
    @Nullable
    TalkBackGesture getPrioritizedGesture() {
      // Priority : default multi-finger gesture -> default single-finger gesture -> customized
      // multi-finger gesture -> customized single-finger gesture -> fingerprint.
      if (!defaultGestures.isEmpty()) {
        Collections.sort(defaultGestures, new GestureComparator());
        return defaultGestures.get(0);
      }

      if (!customizedGestures.isEmpty()) {
        Collections.sort(customizedGestures, new GestureComparator());
        return customizedGestures.get(0);
      }

      return null;
    }
  }

  /**
   * Comparator for {@link TalkBackGesture}. Will sort gestures by following order: Multi-finger
   * gesture > Single-finger gesture > Fingerprint.
   */
  private static class GestureComparator implements Comparator<TalkBackGesture> {
    @Override
    public int compare(TalkBackGesture g1, TalkBackGesture g2) {
      return Integer.compare(g1.gestureType, g2.gestureType);
    }
  }
}

