/*
 * Copyright (C) 2020 Google Inc.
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

package com.google.android.accessibility.talkback.preference.base;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.os.Parcel;
import android.os.Parcelable;
import android.text.TextUtils;
import android.util.AttributeSet;
import androidx.annotation.IntDef;
import androidx.annotation.Nullable;
import com.google.android.accessibility.material.preference.AccessibilitySuiteDialogPreference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.actor.GestureReporter;
import com.google.android.accessibility.talkback.actor.ImageCaptioner;
import com.google.android.accessibility.talkback.actor.gemini.GeminiConfiguration;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.gesture.CustomMenus;
import com.google.android.accessibility.talkback.gesture.GestureProfiles;
import com.google.android.accessibility.talkback.commands.Commands;
import com.google.android.accessibility.talkback.commands.ExtendedCommandActions;
import android.content.Intent;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceDialogFragmentCompat;
import androidx.preference.PreferenceFragmentCompat;
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.TalkBackSubSettings;
import static com.google.android.accessibility.utils.preference.PreferencesActivity.FRAGMENT_ARGS;
import static com.google.android.accessibility.utils.preference.PreferencesActivity.FRAGMENT_NAME;
import com.google.android.accessibility.talkback.gesture.EdgeGestureActions;
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping;
import com.google.android.accessibility.talkback.gesture.extended.EdgeGesture;
import com.google.android.accessibility.talkback.gesture.NavigationGestureActions;
import com.google.android.accessibility.talkback.gesture.OpenAppActions;
import com.google.android.accessibility.talkback.gesture.TapTextActions;
import com.google.android.accessibility.talkback.selector.SelectorGroupManager;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.SettingsUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.StringBuilderUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.common.collect.ImmutableList;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.HashSet;

/**
 * A {@link DialogPreference} which contains a list for all TalkBack supported actions. It works
 * with {@link GesturePreferenceFragmentCompat} to provide a customized dialog for gesture setting.
 *
 * <p><b>Use {@link #createDialogFragment()} to create the dialog fragment.<b/>
 */
public final class GestureListPreference extends AccessibilitySuiteDialogPreference {
  private static final String TAG = "GestureListPreference";

  /** Type of view style for the action list. */
  @IntDef({TYPE_TITLE, TYPE_ACTION_ITEM})
  @Retention(RetentionPolicy.SOURCE)
  private @interface ActionViewType {}

  /** A category of actions. */
  static final int TYPE_TITLE = 0;

  /** A supported action. */
  static final int TYPE_ACTION_ITEM = 1;

  // Shared cache of built-in static action items (excluding per-profile/custom/app rows) so
  // inflating all ~65 GestureListPreference entries on the Gestures screen does not rebuild the
  // entire action catalog 65 times on the UI thread.
  private static final class BaseActionsCache {
    final String cacheKey;
    final ImmutableList<ActionItem> items;
    final Map<String, String> labelsByValue;

    BaseActionsCache(
        String cacheKey, ImmutableList<ActionItem> items, Map<String, String> labelsByValue) {
      this.cacheKey = cacheKey;
      this.items = items;
      this.labelsByValue = labelsByValue;
    }
  }

  private static volatile @Nullable BaseActionsCache baseActionsCache;

  // Every item in the page, contains titles and actions. Lazily populated when needed.
  private @Nullable ImmutableList<ActionItem> items;
  private final boolean includeKeyboardOnlyActions;
  private String initialValue;
  // Whether the action list is restricted to the actions that make sense on the lock screen.
  private boolean lockScreenActionsOnly = false;
  // A customized summary which is used when the preference is in disable state
  @Nullable private String summaryWhenDisabled;
  // In a gesture profile: the command that the gesture runs without the profile.
  @Nullable private String commandWithoutProfile;

  public GestureListPreference(Context context, AttributeSet attributeSet) {
    this(context, attributeSet, true);
  }

  private GestureListPreference(
      Context context, AttributeSet attributeSet, boolean includeKeyboardOnlyActions) {
    super(context, attributeSet);
    this.includeKeyboardOnlyActions = includeKeyboardOnlyActions;
    setSingleLineTitle(false);
  }

  public static Map<String, String> getAssignableGestureActions(Context context) {
    GestureListPreference preference = new GestureListPreference(context, null, false);
    Map<String, String> actions = new LinkedHashMap<>();
    for (ActionItem item : preference.getActionItems()) {
      if (item.viewType == TYPE_ACTION_ITEM && !TextUtils.isEmpty(item.value)) {
        actions.putIfAbsent(item.value, item.text);
      }
    }
    return actions;
  }

  public GestureListPreference(Context context, String key, CharSequence title, String defaultValue) {
    this(context, (AttributeSet) null);
    setKey(key);
    setTitle(title);
    initialValue = defaultValue;
  }

  public static void showCommandList(PreferenceFragmentCompat fragment, GestureListPreference preference) {
    Fragment target = preference.createDialogFragment();
    if (target instanceof PreferenceDialogFragmentCompat dialog) {
      dialog.setTargetFragment(fragment, 0);
      dialog.show(fragment.getParentFragmentManager(), preference.getKey());
      return;
    }
    Intent intent = new Intent(fragment.getContext(), TalkBackSubSettings.class);
    intent.putExtra(FRAGMENT_NAME, GesturePreferenceFragmentCompat.class.getCanonicalName());
    intent.putExtra(FRAGMENT_ARGS, GesturePreferenceFragmentCompat.createBundleForFragmentArguments(preference));
    fragment.startActivity(intent);
  }

  @Override
  public CharSequence getSummary() {
    return getCurrentActionText();
  }

  @Override
  protected Object onGetDefaultValue(TypedArray a, int index) {
    initialValue = a.getString(index);
    return initialValue;
  }

  /** Updates the summary of preference to default value. */
  void updateSummaryToDefaultValue() {
    String actionString = GestureShortcutMapping.getActionString(getContext(), initialValue);
    setSummary(actionString);
  }

  /**
   * Creates a fragment to show the available action items for this gesture preference. The style of
   * this fragment is subject to the form factor.
   *
   * <p>The base classes for the {@link GesturePreferenceFragmentCompat} are as follows:
   *
   * <ul>
   *   <li>Handset: {@link androidx.preference.PreferenceDialogFragmentCompat}
   *   <li>Auto: {@link androidx.preference.PreferenceDialogFragmentCompat}
   *   <li>Wear: {@link androidx.preference.PreferenceFragmentCompat}
   * </ul>
   */
  public GesturePreferenceFragmentCompat createDialogFragment() {
    return GesturePreferenceFragmentCompat.create(this);
  }

  /**
   * Returns all supported actions, ending with one to open each app on the home screen. The apps
   * are looked up each time, since only one gesture's list is shown at a time.
   */
  public ActionItem[] getActionItems() {
    if (!lockScreenActionsOnly) {
      populateActionItems();
    }
    ImmutableList.Builder<ActionItem> builder = ImmutableList.builder();
    builder.addAll(items);
    if (!lockScreenActionsOnly) {
      addActionItemsToList(builder, createOpenApp());
    }
    ImmutableList<ActionItem> allItems = builder.build();
    return allItems.toArray(new ActionItem[allItems.size()]);
  }

  /**
   * Restricts the list to the few actions that make sense while the phone is locked. Called by
   * the volume key settings for the two "press and hold on the lock screen" rows.
   */
  public void setLockScreenActionsOnly() {
    lockScreenActionsOnly = true;
    items = createLockScreenActions();
  }

  private ImmutableList<ActionItem> createLockScreenActions() {
    ImmutableList.Builder<ActionItem> builder = ImmutableList.builder();
    Resources resources = getContext().getResources();
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_unassigned),
            resources.getString(R.string.shortcut_value_unassigned),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_increase_contextual_volume),
            resources.getString(R.string.shortcut_value_increase_contextual_volume),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_decrease_contextual_volume),
            resources.getString(R.string.shortcut_value_decrease_contextual_volume),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_toggle_stopwatch),
            resources.getString(R.string.shortcut_value_toggle_stopwatch),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_pause_resume_stopwatch),
            resources.getString(R.string.shortcut_value_pause_resume_stopwatch),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_speak_stopwatch_elapsed),
            resources.getString(R.string.shortcut_value_speak_stopwatch_elapsed),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_add_countdown_alarm),
            resources.getString(R.string.shortcut_value_add_countdown_alarm),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_show_countdown_alarms),
            resources.getString(R.string.shortcut_value_show_countdown_alarms),
            TYPE_ACTION_ITEM));
    if (FeatureSupport.supportMediaControls()) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_media_control),
              resources.getString(R.string.shortcut_value_media_control),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_media_previous),
              resources.getString(R.string.shortcut_value_media_previous),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_media_next),
              resources.getString(R.string.shortcut_value_media_next),
              TYPE_ACTION_ITEM));
    }
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_read_notifications),
            resources.getString(R.string.shortcut_value_read_notifications),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_stop_notification),
            resources.getString(R.string.shortcut_value_stop_notification),
            TYPE_ACTION_ITEM));
    if (FeatureFlagReader.enableAnnounceCurrentTimeAndDate(getContext())) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_announce_current_time_and_date),
              resources.getString(R.string.shortcut_value_announce_current_time_and_date),
              TYPE_ACTION_ITEM));
    }
    builder.add(new ActionItem(resources.getString(R.string.shortcut_read_current_location),
        resources.getString(R.string.shortcut_value_read_current_location), TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_announce_status),
            resources.getString(R.string.shortcut_value_announce_status),
            TYPE_ACTION_ITEM));
    return builder.build();
  }

  /** The setter of the preference value. */
  public void setValue(String value) {
    save(getContext(), getKey(), value);
  }

  public static void save(Context context, String key, String value) {
    SharedPreferences sharedPreferences = SharedPreferencesUtils.getSharedPreferences(context);
    if (!GestureProfiles.setRowValue(sharedPreferences, key, value)) {
      sharedPreferences.edit().putString(key, value).apply();
    }
  }

  /** The setter of the summary for disabled case. */
  public void setSummaryWhenDisabled(String summary) {
    summaryWhenDisabled = summary;
  }

  /** In a gesture profile: sets the command that the gesture runs without the profile. */
  public void setCommandWithoutProfile(String command) {
    commandWithoutProfile = command;
    notifyChanged();
  }

  /** Returns Default, with the command that the gesture runs without the profile. */
  private String defaultText() {
    Context context = getContext();
    if (commandWithoutProfile == null) {
      return context.getString(R.string.gesture_profile_default);
    }
    @Nullable String label = Commands.label(context, commandWithoutProfile);
    return context.getString(
        R.string.gesture_profile_default_command,
        (label != null) ? label : context.getString(R.string.shortcut_unassigned));
  }

  /**
   * Returns the current value of the preference. For example, "READ_FROM_TOP" if the preference is
   * pointed to the action "Read from top".
   */
  public String getCurrentValue() {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(getContext());
    @Nullable String profileValue = GestureProfiles.rowValue(prefs, getKey());
    if (profileValue != null) {
      return profileValue;
    }
    String targetValue = prefs.getString(getKey(), initialValue);

    // returns "TALKBACK_BREAKOUT" if targetText is "LOCAL_BREAKOUT"
    if (TextUtils.equals(
        targetValue, getContext().getString(R.string.shortcut_value_local_breakout))) {
      return getContext().getString(R.string.shortcut_value_talkback_breakout);
    }
    // returns "SHOW_CUSTOM_ACTIONS" if targetText is "EDITING"
    if (TextUtils.equals(targetValue, getContext().getString(R.string.shortcut_value_editing))) {
      return getContext().getString(R.string.shortcut_value_show_custom_actions);
    }

    return targetValue;
  }

  public String getDefaultValue() {
    return initialValue;
  }

  /** Returns the text of the action for the current preference value. */
  private String getCurrentActionText() {
    if (!isEnabled() && summaryWhenDisabled != null) {
      return summaryWhenDisabled;
    }
    String value = getCurrentValue();
    if (TextUtils.equals(value, GestureProfiles.DEFAULT_VALUE)) return defaultText();
    String profileLabel = GestureProfiles.label(getContext(), SharedPreferencesUtils.getSharedPreferences(getContext()), value);
    if (profileLabel != null) return profileLabel;
    @Nullable String customMenuLabel = CustomMenus.label(getContext(), value);
    if (customMenuLabel != null) {
      return customMenuLabel;
    }
    @Nullable String openAppLabel = OpenAppActions.label(getContext(), value);
    if (openAppLabel != null) {
      return openAppLabel;
    }
    @Nullable String tapTextLabel = TapTextActions.label(getContext(), value);
    if (tapTextLabel != null) {
      return tapTextLabel;
    }
    if (EdgeGesture.fromKey(getKey()) != null) {
      if (getContext().getString(R.string.shortcut_value_unassigned).equals(value)) {
        return getContext().getString(R.string.edge_gesture_unassigned);
      }
      EdgeGestureActions.Action action = EdgeGestureActions.find(getContext(), value);
      if (action != null) {
        return getContext().getString(action.getTitle());
      }
    }
    if (lockScreenActionsOnly && items != null) {
      Optional<ActionItem> item =
          items.stream().filter((s) -> TextUtils.equals(s.value, value)).findFirst();
      if (item.isPresent()) {
        return item.get().text;
      }
    } else {
      @Nullable String cachedLabel =
          getOrBuildBaseActions(EdgeGesture.fromKey(getKey()) != null).labelsByValue.get(value);
      if (cachedLabel != null) {
        return cachedLabel;
      }
    }
    LogUtils.w(TAG, "%s - Can't find the value from supported action list.", getTitle());
    return getContext().getResources().getString(R.string.shortcut_unassigned);
  }

  private BaseActionsCache getOrBuildBaseActions(boolean edgeGesture) {
    String localeKey = getContext().getResources().getConfiguration().getLocales().toLanguageTags();
    String key = localeKey + "|" + includeKeyboardOnlyActions + "|" + edgeGesture;
    BaseActionsCache cached = baseActionsCache;
    if (cached != null && key.equals(cached.cacheKey)) {
      return cached;
    }
    ImmutableList.Builder<ActionItem> builder = ImmutableList.builder();
    builder.add(
        new ActionItem(
            getContext().getString(edgeGesture ? R.string.edge_gesture_unassigned : R.string.shortcut_unassigned),
            getContext().getResources().getString(R.string.shortcut_value_unassigned),
            TYPE_ACTION_ITEM));
    addActionItemsToList(builder, createBasicNavigation());
    for (EdgeGestureActions.Action action : EdgeGestureActions.Action.values()) {
      if (edgeGesture
          || action == EdgeGestureActions.Action.PREVIOUS_RECENT
          || action == EdgeGestureActions.Action.NEXT_RECENT) {
        builder.add(
            new ActionItem(
                getContext().getString(action.getTitle()),
                getContext().getString(action.getValue()),
                TYPE_ACTION_ITEM));
      }
    }
    if (includeKeyboardOnlyActions) {
      // Use categoriesWithoutApps() to avoid enumerating every installed app via PackageManager
      // when only the static object-navigation and screen-review categories are needed.
      for (com.google.android.accessibility.talkback.commands.Commands.Category category :
          Commands.categoriesWithoutApps(getContext())) {
        if (category.getTitleRes() == R.string.commands_category_object_navigation
            || category.getTitleRes() == R.string.commands_category_screen_review) {
          builder.add(new ActionItem(getContext().getString(category.getTitleRes()), TYPE_TITLE));
          for (com.google.android.accessibility.talkback.commands.Commands.Command command : category.getCommands()) {
            builder.add(new ActionItem(command.getLabel(), command.getValue(), TYPE_ACTION_ITEM));
          }
        }
      }
    }
    for (NavigationGestureActions.Category category : NavigationGestureActions.CATEGORIES) {
      addActionItemsToList(builder, createNavigationCategory(category));
    }
    addActionItemsToList(builder, createSystemActions());
    addActionItemsToList(builder, createReadingControl());
    addActionItemsToList(builder, createSmartContextGestures());
    addActionItemsToList(builder, createMenuControl());
    addActionItemsToList(builder, createTextEditing());
    builder.add(new ActionItem(getContext().getString(R.string.title_pref_group_assistants), TYPE_TITLE));
    for (Map.Entry<String, Integer> entry :
        ExtendedCommandActions.assistantActions(getContext()).entrySet()) {
      builder.add(new ActionItem(getContext().getString(entry.getValue()), entry.getKey(), TYPE_ACTION_ITEM));
    }
    addActionItemsToList(builder, organizeSpecialFeatures());
    Set<String> known = new HashSet<>();
    for (ActionItem item : builder.build()) {
      if (item.viewType == TYPE_ACTION_ITEM) {
        known.add(item.value);
      }
    }
    addActionItemsToList(builder, organizeMenuActions(known));
    ImmutableList<ActionItem> built = builder.build();
    Map<String, String> labels = new LinkedHashMap<>();
    for (ActionItem item : built) {
      if (item.viewType == TYPE_ACTION_ITEM && item.value != null) {
        labels.putIfAbsent(item.value, item.text);
      }
    }
    labels.putIfAbsent(
        getContext().getString(R.string.shortcut_value_gesture_profiles),
        getContext().getString(R.string.shortcut_gesture_profiles));
    labels.putIfAbsent(
        getContext().getString(R.string.shortcut_value_next_gesture_profile),
        getContext().getString(R.string.shortcut_next_gesture_profile));
    labels.putIfAbsent(
        getContext().getString(R.string.shortcut_value_previous_gesture_profile),
        getContext().getString(R.string.shortcut_previous_gesture_profile));
    BaseActionsCache fresh = new BaseActionsCache(key, built, labels);
    baseActionsCache = fresh;
    return fresh;
  }

  private void populateActionItems() {
    ImmutableList.Builder<ActionItem> builder = ImmutableList.builder();
    boolean edgeGesture = EdgeGesture.fromKey(getKey()) != null;
    if (GestureProfiles.isRowKey(getKey())) {
      builder.add(
          new ActionItem(
              defaultText(),
              GestureProfiles.DEFAULT_VALUE,
              TYPE_ACTION_ITEM));
    }
    builder.addAll(getOrBuildBaseActions(edgeGesture).items);
    ImmutableList.Builder<ActionItem> customMenuActions =
        createActionListBuilder(R.string.custom_menus_title, 0, 0);
    for (CustomMenus.Menu menu : CustomMenus.menus(getContext())) {
      customMenuActions.add(
          new ActionItem(menu.name, CustomMenus.actionFor(menu.id), TYPE_ACTION_ITEM));
    }
    addActionItemsToList(builder, customMenuActions.build());
    ImmutableList.Builder<ActionItem> profiles = createActionListBuilder(R.string.title_pref_gesture_profiles, 0, 0);
    int[][] profileActions = {
      {R.string.shortcut_gesture_profiles, R.string.shortcut_value_gesture_profiles},
      {R.string.shortcut_next_gesture_profile, R.string.shortcut_value_next_gesture_profile},
      {R.string.shortcut_previous_gesture_profile, R.string.shortcut_value_previous_gesture_profile}
    };
    for (int[] action : profileActions) profiles.add(new ActionItem(getContext().getString(action[0]), getContext().getString(action[1]), TYPE_ACTION_ITEM));
    if (!GestureProfiles.read(SharedPreferencesUtils.getSharedPreferences(getContext())).isEmpty()) {
      for (kotlin.Pair<String, String> profile : GestureProfiles.choices(getContext(), SharedPreferencesUtils.getSharedPreferences(getContext()))) {
        profiles.add(new ActionItem(getContext().getString(R.string.shortcut_use_gesture_profile, profile.getSecond()), GestureProfiles.valueOf(profile.getFirst()), TYPE_ACTION_ITEM));
      }
    }
    addActionItemsToList(builder, profiles.build());
    items = builder.build();
  }

  private ImmutableList<ActionItem> organizeSpecialFeatures() {
    int[] titles = {
      R.string.gesture_group_clipboard,
      R.string.gesture_group_screen_recognition,
      R.string.gesture_group_voice_input,
      R.string.gesture_group_audio_media,
      R.string.gesture_group_notifications_status,
      R.string.gesture_group_touch_accessibility,
      R.string.gesture_group_utilities,
      R.string.shortcut_title_special_features
    };
    Map<Integer, ImmutableList.Builder<ActionItem>> groups = new LinkedHashMap<>();
    for (int title : titles) {
      groups.put(title, createActionListBuilder(title, 0, 0));
    }
    for (ActionItem item : createSpecialFeatures()) {
      if (item.viewType == TYPE_ACTION_ITEM) {
        groups.get(specialCategory(item.value)).add(item);
      }
    }
    ImmutableList.Builder<ActionItem> result = ImmutableList.builder();
    for (ImmutableList.Builder<ActionItem> group : groups.values()) {
      addActionItemsToList(result, group.build());
    }
    return result.build();
  }

  private int specialCategory(String value) {
    if (matchesAction(value,
        R.string.shortcut_value_copy_focused,
        R.string.shortcut_value_copy_more,
        R.string.shortcut_value_copy_full_screen,
        R.string.shortcut_value_full_text_selection)) {
      return R.string.gesture_group_clipboard;
    }
    if (matchesAction(value,
        R.string.shortcut_value_take_focus_screenshot,
        R.string.shortcut_value_screen_recognition,
        R.string.shortcut_value_full_screen_monitor,
        R.string.shortcut_value_full_screen_monitor_history,
        R.string.shortcut_value_full_screen_monitor_mode,
        R.string.shortcut_value_full_screen_monitor_region,
        R.string.shortcut_value_read_captcha,
        R.string.shortcut_value_subtitles,
        R.string.shortcut_value_subtitle_find_again,
        R.string.shortcut_value_auto_translate,
        R.string.shortcut_value_screen_search,
        R.string.shortcut_value_show_hide_screen,
        R.string.shortcut_value_describe_image,
        R.string.shortcut_value_screen_overview)) {
      return R.string.gesture_group_screen_recognition;
    }
    if (matchesAction(value,
        R.string.shortcut_value_voice_commands)) {
      return R.string.gesture_group_voice_input;
    }
    if (matchesAction(value,
        R.string.shortcut_value_media_control,
        R.string.shortcut_value_increase_volume,
        R.string.shortcut_value_decrease_volume,
        R.string.shortcut_value_toggle_silent_mode,
        R.string.shortcut_value_translate_dictation,
        R.string.shortcut_value_increase_media_volume,
        R.string.shortcut_value_decrease_media_volume,
        R.string.shortcut_value_increase_contextual_volume,
        R.string.shortcut_value_decrease_contextual_volume,
        R.string.shortcut_value_media_previous,
        R.string.shortcut_value_media_next,
        R.string.shortcut_value_speech_pitch_decrease,
        R.string.shortcut_value_speech_pitch_increase,
        R.string.shortcut_value_speech_rate_decrease,
        R.string.shortcut_value_speech_rate_increase)) {
      return R.string.gesture_group_audio_media;
    }
    if (matchesAction(value,
        R.string.shortcut_value_read_notifications,
        R.string.shortcut_value_read_last_notification,
        R.string.shortcut_value_stop_notification,
        R.string.shortcut_value_toggle_notification_speech,
        R.string.shortcut_value_toggle_stopwatch,
        R.string.shortcut_value_pause_resume_stopwatch,
        R.string.shortcut_value_speak_stopwatch_elapsed,
        R.string.shortcut_value_add_countdown_alarm,
        R.string.shortcut_value_show_countdown_alarms,
        R.string.shortcut_value_control_telling_time,
        R.string.shortcut_value_announce_battery_state,
        R.string.shortcut_value_read_current_location,
        R.string.shortcut_value_announce_status,
        R.string.shortcut_value_announce_current_time_and_date,
        R.string.shortcut_value_announce_current_title,
        R.string.shortcut_value_speak_network_info,
        R.string.shortcut_value_speak_lighting)) {
      return R.string.gesture_group_notifications_status;
    }
    if (matchesAction(value,
        R.string.shortcut_value_toggle_focus_text_inside_items,
        R.string.shortcut_value_toggle_arrow_key_nav,
        R.string.shortcut_value_direct_tap,
        R.string.shortcut_value_direct_long_press,
        R.string.shortcut_value_direct_swipe_up,
        R.string.shortcut_value_direct_swipe_down,
        R.string.shortcut_value_direct_swipe_left,
        R.string.shortcut_value_direct_swipe_right,
        R.string.shortcut_value_increase_slider,
        R.string.shortcut_value_decrease_slider,
        R.string.shortcut_value_adjust_slider_value,
        R.string.shortcut_value_toggle_touch_exploration,
        R.string.shortcut_value_monitor_focus,
        R.string.shortcut_value_pass_through_next_gesture,
        R.string.shortcut_value_pause_backtalk)) {
      return R.string.gesture_group_touch_accessibility;
    }
    if (matchesAction(value,
        R.string.shortcut_value_smart_context_add,
        R.string.shortcut_value_tap_text_add,
        R.string.shortcut_value_smart_context_read,
        R.string.shortcut_value_print_node_tree,
        R.string.shortcut_value_inspect_item,
        R.string.shortcut_value_copy_item_details,
        R.string.shortcut_value_copy_screen_tree,
        R.string.shortcut_value_toggle_scripts,
        R.string.shortcut_value_tutorial,
        R.string.shortcut_value_practice_gestures,
        R.string.shortcut_value_report_gesture,
        R.string.shortcut_value_open_link,
        R.string.shortcut_value_split_screen,
        R.string.shortcut_value_end_call,
        R.string.shortcut_value_list_browsing,
        R.string.shortcut_value_reading_mode,
        R.string.shortcut_value_edit_node_alias,
        R.string.shortcut_value_add_content_blacklist,
        R.string.shortcut_value_edit_dictionary)) {
      return R.string.gesture_group_utilities;
    }
    return R.string.shortcut_title_special_features;
  }

  private boolean matchesAction(String value, int... actionIds) {
    for (int id : actionIds) {
      if (TextUtils.equals(value, getContext().getString(id))) {
        return true;
      }
    }
    return false;
  }

  private ImmutableList<ActionItem> organizeMenuActions(Set<String> known) {
    int[] titles = {
      R.string.gesture_group_menu_navigation,
      R.string.gesture_group_menu_speech,
      R.string.gesture_group_menu_text,
      R.string.gesture_group_menu_tools
    };
    Map<Integer, ImmutableList.Builder<ActionItem>> groups = new LinkedHashMap<>();
    for (int title : titles) {
      groups.put(title, createActionListBuilder(title, 0, 0));
    }
    for (com.google.android.accessibility.talkback.gesture.MenuGestureActions.Entry entry :
        com.google.android.accessibility.talkback.gesture.MenuGestureActions.ENTRIES) {
      String value = entry.value(getContext());
      if (known.add(value)) {
        groups.get(menuCategory(entry.menuId))
            .add(new ActionItem(getContext().getString(entry.label), value, TYPE_ACTION_ITEM));
      }
    }
    ImmutableList.Builder<ActionItem> result = ImmutableList.builder();
    for (ImmutableList.Builder<ActionItem> group : groups.values()) {
      addActionItemsToList(result, group.build());
    }
    return result.build();
  }

  private static int menuCategory(int menuId) {
    if (menuId == R.id.typo_suggestions_menu
        || menuId == R.id.viewpager_menu
        || menuId == R.id.granularity_menu
        || menuId == R.id.window_menu) {
      return R.string.gesture_group_menu_navigation;
    }
    if (menuId == R.id.keyboard_echo_on_screen_menu
        || menuId == R.id.keyboard_echo_physical_menu
        || menuId == R.id.verbosity
        || menuId == R.id.language_menu
        || menuId == R.id.emoji_menu
        || menuId == R.id.voice_profile_menu
        || menuId == R.id.audio_ducking
        || menuId == R.id.sound_feedback
        || menuId == R.id.vibration_feedback
        || menuId == R.id.tts_settings) {
      return R.string.gesture_group_menu_speech;
    }
    if (menuId == R.id.labeling_breakout_add_label
        || menuId == R.id.text_formatting
        || menuId == R.id.clipboard_history
        || menuId == R.id.speech_history
        || menuId == R.id.favorites) {
      return R.string.gesture_group_menu_text;
    }
    return R.string.gesture_group_menu_tools;
  }

  private static void addActionItemsToList(
      ImmutableList.Builder<ActionItem> builder, ImmutableList<ActionItem> items) {
    // Skips if only has title without any items.
    if ((items.size() == 1) && (items.get(0).viewType == TYPE_TITLE)) {
      return;
    }
    builder.addAll(items);
  }

  private ImmutableList<ActionItem> createBasicNavigation() {
    ImmutableList.Builder<ActionItem> builder =
        createActionListBuilder(
            R.string.shortcut_title_basic_navigation,
            R.array.shortcut_basic_navigation,
            R.array.shortcut_value_basic_navigation);
    Resources resources = getContext().getResources();

    // TODO: Remove scroll left/right/up/down once 2-finger pass through is ready.
    if (FeatureSupport.isMultiFingerGestureSupported() && !FormFactorUtils.isAndroidWear()) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_scroll_up),
              resources.getString(R.string.shortcut_value_scroll_up),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_scroll_down),
              resources.getString(R.string.shortcut_value_scroll_down),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_scroll_left),
              resources.getString(R.string.shortcut_value_scroll_left),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_scroll_right),
              resources.getString(R.string.shortcut_value_scroll_right),
              TYPE_ACTION_ITEM));
    }

    if (FeatureFlagReader.enableTableNavigation(getContext())) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_row_up),
              resources.getString(R.string.shortcut_value_row_up),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_row_down),
              resources.getString(R.string.shortcut_value_row_down),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_column_left),
              resources.getString(R.string.shortcut_value_column_left),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_column_right),
              resources.getString(R.string.shortcut_value_column_right),
              TYPE_ACTION_ITEM));
    }

    if (FeatureFlagReader.enableDoubleClickKeyboard(getContext())) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_perform_double_click_action),
              resources.getString(R.string.shortcut_value_perform_double_click_action),
              TYPE_ACTION_ITEM));
    }

    return builder.build();
  }

  private ImmutableList<ActionItem> createNavigationCategory(
      NavigationGestureActions.Category category) {
    ImmutableList.Builder<ActionItem> builder =
        createActionListBuilder(category.getTitleRes(), 0, 0);
    Resources resources = getContext().getResources();
    for (NavigationGestureActions.Action action : category.getActions()) {
      builder.add(
          new ActionItem(
              resources.getString(action.getLabelRes()), action.getValue(), TYPE_ACTION_ITEM));
    }
    return builder.build();
  }

  private ImmutableList<ActionItem> createSystemActions() {
    ImmutableList.Builder<ActionItem> builder =
        createActionListBuilder(
            R.string.shortcut_title_system_actions,
            R.array.shortcut_system_actions,
            R.array.shortcut_value_system_actions);
    Resources resources = getContext().getResources();
    if (FeatureSupport.supportGetSystemActions(getContext())) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_all_apps),
              resources.getString(R.string.shortcut_value_all_apps),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_a11y_button),
              resources.getString(R.string.shortcut_value_a11y_button),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_a11y_button_long_press),
              resources.getString(R.string.shortcut_value_a11y_button_long_press),
              TYPE_ACTION_ITEM));
    }
    return builder.build();
  }

  private ImmutableList<ActionItem> createReadingControl() {
    ImmutableList.Builder<ActionItem> builder =
        createActionListBuilder(
            R.string.shortcut_title_reading_control,
            R.array.shortcut_reading_control,
            R.array.shortcut_value_reading_control);
    return builder.build();
  }

  private ImmutableList<ActionItem> createSmartContextGestures() {
    ImmutableList.Builder<ActionItem> builder =
        createActionListBuilder(R.string.smart_context_title, 0, 0);
    Resources resources = getContext().getResources();
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_smart_context_gesture_1),
            resources.getString(R.string.shortcut_value_smart_context_gesture_1),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_smart_context_gesture_2),
            resources.getString(R.string.shortcut_value_smart_context_gesture_2),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.tap_text_title),
            TapTextActions.SENTINEL,
            TYPE_ACTION_ITEM));
    return builder.build();
  }

  private ImmutableList<ActionItem> createMenuControl() {
    ImmutableList.Builder<ActionItem> builder =
        createActionListBuilder(
            R.string.shortcut_title_menu_control,
            R.array.shortcut_menu_control,
            R.array.shortcut_value_menu_control);
    builder.add(
        new ActionItem(
            getContext().getString(R.string.shortcut_show_custom_actions),
            getContext().getString(R.string.shortcut_value_show_custom_actions),
            TYPE_ACTION_ITEM));
    if (SelectorGroupManager.isSupported()) {
      builder.add(
          new ActionItem(
              getContext().getString(R.string.shortcut_select_previous_group),
              getContext().getString(R.string.shortcut_value_select_previous_group),
              TYPE_ACTION_ITEM));
      builder.add(
          new ActionItem(
              getContext().getString(R.string.shortcut_select_next_group),
              getContext().getString(R.string.shortcut_value_select_next_group),
              TYPE_ACTION_ITEM));
    }
    return builder.build();
  }

  private ImmutableList<ActionItem> createTextEditing() {
    ImmutableList.Builder<ActionItem> builder =
        createActionListBuilder(
            R.string.shortcut_title_text_editing,
            R.array.shortcut_text_editing,
            R.array.shortcut_value_text_editing);
    Resources resources = getContext().getResources();
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_text_statistics),
            resources.getString(R.string.shortcut_value_text_statistics),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_clear_all_text),
            resources.getString(R.string.shortcut_value_clear_all_text),
            TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.correction_title), resources.getString(R.string.shortcut_value_correct_text), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.editor_action_check_spelling_all), resources.getString(R.string.shortcut_value_check_spelling_all), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_submit_text), resources.getString(R.string.shortcut_value_submit_text), TYPE_ACTION_ITEM));
    return builder.build();
  }

  private ImmutableList<ActionItem> createSpecialFeatures() {
    ImmutableList.Builder<ActionItem> builder =
        createActionListBuilder(R.string.shortcut_title_special_features, 0, 0);
    builder.add(new ActionItem(
        getContext().getString(R.string.arrow_key_nav_toggle),
        getContext().getString(R.string.shortcut_value_toggle_arrow_key_nav), TYPE_ACTION_ITEM));

    builder.add(new ActionItem(
        getContext().getString(R.string.shortcut_toggle_focus_text_inside_items),
        getContext().getString(R.string.shortcut_value_toggle_focus_text_inside_items),
        TYPE_ACTION_ITEM));

    Resources resources = getContext().getResources();

    if (FeatureSupport.supportMediaControls()) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_media_control),
              resources.getString(R.string.shortcut_value_media_control),
              TYPE_ACTION_ITEM));
    }

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_translate_dictation),
            resources.getString(R.string.shortcut_value_translate_dictation),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.full_screen_monitor_toggle_command),
            resources.getString(R.string.shortcut_value_full_screen_monitor),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.full_screen_monitor_history_command),
            resources.getString(R.string.shortcut_value_full_screen_monitor_history),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.full_screen_monitor_mode_command),
            resources.getString(R.string.shortcut_value_full_screen_monitor_mode),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.full_screen_monitor_region_command),
            resources.getString(R.string.shortcut_value_full_screen_monitor_region),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_toggle_silent_mode),
            resources.getString(R.string.shortcut_value_toggle_silent_mode),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_increase_volume),
            resources.getString(R.string.shortcut_value_increase_volume),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_decrease_volume),
            resources.getString(R.string.shortcut_value_decrease_volume),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_read_notifications),
            resources.getString(R.string.shortcut_value_read_notifications),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_read_last_notification),
            resources.getString(R.string.shortcut_value_read_last_notification),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_stop_notification),
            resources.getString(R.string.shortcut_value_stop_notification),
            TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_toggle_notification_speech),
            resources.getString(R.string.shortcut_value_toggle_notification_speech),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_increase_media_volume),
            resources.getString(R.string.shortcut_value_increase_media_volume),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_decrease_media_volume),
            resources.getString(R.string.shortcut_value_decrease_media_volume),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_increase_contextual_volume),
            resources.getString(R.string.shortcut_value_increase_contextual_volume),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_decrease_contextual_volume),
            resources.getString(R.string.shortcut_value_decrease_contextual_volume),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_toggle_stopwatch),
            resources.getString(R.string.shortcut_value_toggle_stopwatch),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_pause_resume_stopwatch),
            resources.getString(R.string.shortcut_value_pause_resume_stopwatch),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_speak_stopwatch_elapsed),
            resources.getString(R.string.shortcut_value_speak_stopwatch_elapsed),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_add_countdown_alarm),
            resources.getString(R.string.shortcut_value_add_countdown_alarm),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_show_countdown_alarms),
            resources.getString(R.string.shortcut_value_show_countdown_alarms),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_media_previous),
            resources.getString(R.string.shortcut_value_media_previous),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_media_next),
            resources.getString(R.string.shortcut_value_media_next),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_copy_focused),
            resources.getString(R.string.shortcut_value_copy_focused),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_direct_tap),
            resources.getString(R.string.shortcut_value_direct_tap),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_direct_long_press),
            resources.getString(R.string.shortcut_value_direct_long_press),
            TYPE_ACTION_ITEM));

    builder.add(new ActionItem(resources.getString(R.string.shortcut_open_link),
        resources.getString(R.string.shortcut_value_open_link), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_direct_swipe_up),
        resources.getString(R.string.shortcut_value_direct_swipe_up), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_direct_swipe_down),
        resources.getString(R.string.shortcut_value_direct_swipe_down), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_direct_swipe_left),
        resources.getString(R.string.shortcut_value_direct_swipe_left), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_direct_swipe_right),
        resources.getString(R.string.shortcut_value_direct_swipe_right), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_increase_slider),
        resources.getString(R.string.shortcut_value_increase_slider), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_decrease_slider),
        resources.getString(R.string.shortcut_value_decrease_slider), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_adjust_slider_value),
        resources.getString(R.string.shortcut_value_adjust_slider_value), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_split_screen),
        resources.getString(R.string.shortcut_value_split_screen), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_end_call),
        resources.getString(R.string.shortcut_value_end_call), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_speak_network_info),
        resources.getString(R.string.shortcut_value_speak_network_info), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_speak_lighting),
        resources.getString(R.string.shortcut_value_speak_lighting), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_list_browsing),
        resources.getString(R.string.shortcut_value_list_browsing), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_full_text_selection),
        resources.getString(R.string.shortcut_value_full_text_selection), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_reading_mode),
        resources.getString(R.string.shortcut_value_reading_mode), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_edit_node_alias),
        resources.getString(R.string.shortcut_value_edit_node_alias), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_add_content_blacklist),
        resources.getString(R.string.shortcut_value_add_content_blacklist), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.shortcut_edit_dictionary),
        resources.getString(R.string.shortcut_value_edit_dictionary), TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_toggle_touch_exploration),
            resources.getString(R.string.shortcut_value_toggle_touch_exploration),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_monitor_focus),
            resources.getString(R.string.shortcut_value_monitor_focus),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_auto_translate),
            resources.getString(R.string.shortcut_value_auto_translate),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_copy_more),
            resources.getString(R.string.shortcut_value_copy_more),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_copy_full_screen),
            resources.getString(R.string.shortcut_value_copy_full_screen),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_take_focus_screenshot),
            resources.getString(R.string.shortcut_value_take_focus_screenshot),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_screen_recognition),
            resources.getString(R.string.shortcut_value_screen_recognition),
            TYPE_ACTION_ITEM));

    builder.add(new ActionItem(resources.getString(R.string.shortcut_read_captcha),
        resources.getString(R.string.shortcut_value_read_captcha), TYPE_ACTION_ITEM));

    builder.add(new ActionItem(resources.getString(R.string.subtitle_toggle),
        resources.getString(R.string.shortcut_value_subtitles), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.subtitle_find_again),
        resources.getString(R.string.shortcut_value_subtitle_find_again), TYPE_ACTION_ITEM));

    builder.add(new ActionItem(resources.getString(R.string.smart_context_add),
        resources.getString(R.string.shortcut_value_smart_context_add), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.smart_context_read_app),
        resources.getString(R.string.shortcut_value_smart_context_read), TYPE_ACTION_ITEM));
    builder.add(new ActionItem(resources.getString(R.string.tap_text_add),
        resources.getString(R.string.shortcut_value_tap_text_add), TYPE_ACTION_ITEM));

    if (!FormFactorUtils.isAndroidWear()) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.title_show_screen_search),
              resources.getString(R.string.shortcut_value_screen_search),
              TYPE_ACTION_ITEM));
    }

    builder.add(
        new ActionItem(
            resources.getString(R.string.title_show_hide_screen),
            resources.getString(R.string.shortcut_value_show_hide_screen),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.title_pause_backtalk),
            resources.getString(R.string.shortcut_value_pause_backtalk),
            TYPE_ACTION_ITEM));

    if (FeatureSupport.supportPassthrough()) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_pass_through_next),
              resources.getString(R.string.shortcut_value_pass_through_next_gesture),
              TYPE_ACTION_ITEM));
    }

    SharedPreferences preferences = SharedPreferencesUtils.getSharedPreferences(getContext());
    if (LogUtils.isEnabled()) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_print_node_tree),
              resources.getString(R.string.shortcut_value_print_node_tree),
              TYPE_ACTION_ITEM));
    }

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_tutorial),
            resources.getString(R.string.shortcut_value_tutorial),
            TYPE_ACTION_ITEM));

    // TODO: We hide it for phone because the announcement is too verbose upon wakeup.
    //  making it not as helpful as wear devices. After we have overall review of speaking time on
    //  phone and fix all technical issues, we would reopen it for phones.
    if (FormFactorUtils.isAndroidWear()) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_control_speak_time),
              resources.getString(R.string.shortcut_value_control_telling_time),
              TYPE_ACTION_ITEM));
    }

    if (FeatureFlagReader.enableAnnounceBatteryState(getContext())) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_announce_battery_state),
              resources.getString(R.string.shortcut_value_announce_battery_state),
              TYPE_ACTION_ITEM));
    }

    builder.add(new ActionItem(resources.getString(R.string.shortcut_read_current_location),
        resources.getString(R.string.shortcut_value_read_current_location), TYPE_ACTION_ITEM));
    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_announce_status),
            resources.getString(R.string.shortcut_value_announce_status),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_inspect_item),
            resources.getString(R.string.shortcut_value_inspect_item),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_copy_item_details),
            resources.getString(R.string.shortcut_value_copy_item_details),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_copy_screen_tree),
            resources.getString(R.string.shortcut_value_copy_screen_tree),
            TYPE_ACTION_ITEM));

    builder.add(
        new ActionItem(
            resources.getString(R.string.shortcut_toggle_scripts),
            resources.getString(R.string.shortcut_value_toggle_scripts),
            TYPE_ACTION_ITEM));

    if (FeatureFlagReader.enableAnnounceCurrentTimeAndDate(getContext())) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_announce_current_time_and_date),
              resources.getString(R.string.shortcut_value_announce_current_time_and_date),
              TYPE_ACTION_ITEM));
    }

    if (FeatureFlagReader.enableAnnounceCurrentTitle(getContext())) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_announce_current_title),
              resources.getString(R.string.shortcut_value_announce_current_title),
              TYPE_ACTION_ITEM));
    }

    if (FeatureFlagReader.enableSpeechPitchKeyboard(getContext())) {
      builder
          .add(
              new ActionItem(
                  resources.getString(R.string.shortcut_speech_pitch_decrease),
                  resources.getString(R.string.shortcut_value_speech_pitch_decrease),
                  TYPE_ACTION_ITEM))
          .add(
              new ActionItem(
                  resources.getString(R.string.shortcut_speech_pitch_increase),
                  resources.getString(R.string.shortcut_value_speech_pitch_increase),
                  TYPE_ACTION_ITEM));
    }

    if (FeatureFlagReader.enableSpeechRateKeyboard(getContext())) {
      builder
          .add(
              new ActionItem(
                  resources.getString(R.string.shortcut_speech_rate_decrease),
                  resources.getString(R.string.shortcut_value_speech_rate_decrease),
                  TYPE_ACTION_ITEM))
          .add(
              new ActionItem(
                  resources.getString(R.string.shortcut_speech_rate_increase),
                  resources.getString(R.string.shortcut_value_speech_rate_increase),
                  TYPE_ACTION_ITEM));
    }

    if (GestureReporter.ENABLED && SettingsUtils.allowLinksOutOfSettings(getContext())) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.shortcut_report_gesture),
              resources.getString(R.string.shortcut_value_report_gesture),
              TYPE_ACTION_ITEM));
    }

    if (ImageCaptioner.supportsImageCaption(getContext())) {
      builder.add(
          new ActionItem(
              resources.getString(R.string.title_image_caption),
              resources.getString(R.string.shortcut_value_describe_image),
              TYPE_ACTION_ITEM));
      if (GeminiConfiguration.screenOverviewEnabled(getContext())) {
        builder.add(
            new ActionItem(
                resources.getString(R.string.title_summarize_view),
                resources.getString(R.string.shortcut_value_screen_overview),
                TYPE_ACTION_ITEM));
      }
    }

    return builder.build();
  }

  private ImmutableList<ActionItem> createOpenApp() {
    ImmutableList.Builder<ActionItem> builder =
        createActionListBuilder(R.string.shortcut_title_open_app, 0, 0);
    for (OpenAppActions.App app : OpenAppActions.apps(getContext())) {
      builder.add(new ActionItem(app.getLabel(), app.getValue(), TYPE_ACTION_ITEM));
    }
    return builder.build();
  }

  private ImmutableList.Builder<ActionItem> createActionListBuilder(
      int titleId, int shortcutId, int valueId) {
    ImmutableList.Builder<ActionItem> builder = ImmutableList.builder();
    Resources resources = getContext().getResources();
    builder.add(new ActionItem(resources.getString(titleId), TYPE_TITLE));
    if (shortcutId != 0) {
      builder.addAll(
          ActionItem.createItemsFromArray(
              resources.getStringArray(shortcutId), resources.getStringArray(valueId)));
    }
    return builder;
  }

  /**
   * Represents a TalkBack action item. It implements {@link Parcelable} to pass the value by
   * arguments of a fragment.
   */
  public static final class ActionItem implements Parcelable {
    public static final Parcelable.Creator<ActionItem> CREATOR =
        new Parcelable.Creator<ActionItem>() {
          @Override
          public ActionItem createFromParcel(Parcel in) {
            String text = in.readString();
            String value = in.readString();
            int viewType = in.readInt();
            return new ActionItem(text, value, viewType);
          }

          @Override
          public ActionItem[] newArray(int size) {
            return new ActionItem[size];
          }
        };

    private static final String ACTION_NO_VALUE = "";
    final String text;
    final String value;
    @ActionViewType final int viewType;

    ActionItem(String text, @ActionViewType int viewType) {
      this(text, ACTION_NO_VALUE, viewType);
    }

    ActionItem(String text, String value, @ActionViewType int viewType) {
      this.text = text;
      this.value = value;
      this.viewType = viewType;
    }

    @Override
    public int describeContents() {
      return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
      dest.writeString(text);
      dest.writeString(value);
      dest.writeInt(viewType);
    }

    private static ImmutableList<ActionItem> createItemsFromArray(String[] texts, String[] values) {
      if (texts.length != values.length) {
        LogUtils.e(TAG, "createItemsFromArray : Length doesn't match.");
        return ImmutableList.of();
      }

      if (texts.length == 0) {
        LogUtils.e(TAG, "createItemsFromArray : Empty array");
        return ImmutableList.of();
      }

      ImmutableList.Builder<ActionItem> listBuilder = ImmutableList.builder();
      for (int i = 0; i < texts.length; ++i) {
        listBuilder.add(new ActionItem(texts[i], values[i], TYPE_ACTION_ITEM));
      }
      return listBuilder.build();
    }

    @Override
    public String toString() {
      return "ActionItem={ "
          + StringBuilderUtils.joinFields(
              StringBuilderUtils.optionalText("title", text),
              StringBuilderUtils.optionalText("value", value),
              StringBuilderUtils.optionalInt("viewType", viewType, /* defaultValue= */ -1))
          + "}";
    }
  }
}
