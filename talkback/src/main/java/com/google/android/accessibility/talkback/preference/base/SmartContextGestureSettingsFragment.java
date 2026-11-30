package com.google.android.accessibility.talkback.preference.base;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.gesture.SmartContextGestures;
import com.google.android.accessibility.talkback.gesture.SmartContextGestures.Rule;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.material.MaterialComponentUtils;
import com.google.android.accessibility.utils.widget.DialogUtils;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SmartContextGestureSettingsFragment extends TalkbackBaseFragment {
  private static final String[] MATCH_TYPES =
      {"exact", "contains", "starts", "ends", "before", "after", "prefix", "suffix", "id"};
  private static final String[] ACTION_TYPES =
      {Rule.ACTION_CLICK, Rule.ACTION_LONG_CLICK, Rule.ACTION_FOCUS};
  private static final String[] SCROLL_MODES =
      {Rule.SCROLL_DEFAULT, Rule.SCROLL_ALWAYS, Rule.SCROLL_NEVER};

  @Override
  public CharSequence getTitle() {
    return getString(R.string.smart_context_title);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    migrateLegacySettings(requireContext());
    getPreferenceManager().setStorageDeviceProtected();
    refresh();
  }

  static void migrateLegacySettings(Context context) {
    SharedPreferences target = SharedPreferencesUtils.getSharedPreferences(context);
    String marker = "smart_context_device_storage_migrated";
    if (target.getBoolean(marker, false)) return;
    SharedPreferences original = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context);
    SharedPreferences.Editor editor = target.edit();
    for (String builtin : SmartContextGestures.BUILTINS) {
      String key = "smart_context_builtin_" + builtin;
      if (original.contains(key) && !target.contains(key)) {
        editor.putBoolean(key, original.getBoolean(key, SmartContextGestures.builtinDefault(builtin)));
      }
    }
    String selector = context.getString(R.string.pref_selector_smart_context_key);
    if (original.contains(selector) && !target.contains(selector)) {
      editor.putBoolean(selector, original.getBoolean(selector, false));
    }
    String maxScroll = SmartContextGestures.PREF_MAX_SCROLL;
    if (original.contains(maxScroll) && !target.contains(maxScroll)) {
      editor.putString(maxScroll, original.getString(maxScroll, "20"));
    }
    editor.putBoolean(marker, true).apply();
  }

  private void refresh() {
    Context context = requireContext();
    PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
    setPreferenceScreen(screen);

    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    boolean textRulesEnabled = prefs.getBoolean(SmartContextGestures.PREF_TEXT_RULES_ENABLED, true);

    SwitchPreferenceCompat autoSwitch = new SwitchPreferenceCompat(context);
    autoSwitch.setKey(SmartContextGestures.PREF_AUTO_SWITCH);
    autoSwitch.setTitle(R.string.smart_context_auto_switch);
    autoSwitch.setSummary(R.string.smart_context_auto_switch_summary);
    autoSwitch.setDefaultValue(false);
    autoSwitch.setOnPreferenceChangeListener((preference, newValue) -> {
      if (Boolean.TRUE.equals(newValue)) {
        String selectorKey = context.getString(R.string.pref_selector_smart_context_key);
        if (!prefs.getBoolean(
            selectorKey,
            context.getResources().getBoolean(R.bool.pref_selector_smart_context_default))) {
          prefs.edit().putBoolean(selectorKey, true).apply();
        }
      }
      return true;
    });
    screen.addPreference(autoSwitch);

    SwitchPreferenceCompat nearestSlider = new SwitchPreferenceCompat(context);
    nearestSlider.setKey(SmartContextGestures.PREF_NEAREST_SLIDER);
    nearestSlider.setTitle(R.string.smart_context_nearest_slider);
    nearestSlider.setSummary(R.string.smart_context_nearest_slider_summary);
    nearestSlider.setDefaultValue(false);
    screen.addPreference(nearestSlider);

    ListPreference sliderStep = new ListPreference(context);
    sliderStep.setKey(SmartContextGestures.PREF_SLIDER_STEP);
    sliderStep.setTitle(R.string.smart_context_slider_step);
    sliderStep.setEntries(new String[] {"1%", "5%", "10%"});
    sliderStep.setEntryValues(new String[] {"1", "5", "10"});
    sliderStep.setDefaultValue("5");
    sliderStep.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
    sliderStep.setEnabled(prefs.getBoolean(SmartContextGestures.PREF_NEAREST_SLIDER, false));
    screen.addPreference(sliderStep);

    Preference priorityPref = actionItem(
        screen,
        context.getString(R.string.smart_context_priority),
        prioritySummary(context),
        () -> showPriorities(context));

    nearestSlider.setOnPreferenceChangeListener((preference, newValue) -> {
      boolean enabled = Boolean.TRUE.equals(newValue);
      prefs.edit().putBoolean(SmartContextGestures.PREF_NEAREST_SLIDER, enabled).apply();
      sliderStep.setEnabled(enabled);
      priorityPref.setSummary(prioritySummary(context));
      return true;
    });

    // Group 1: Text-based rules (clean compact controls + dialogs)
    PreferenceCategory textRulesCategory = category(screen, R.string.smart_context_text_rules_enabled);
    SwitchPreferenceCompat textRules = new SwitchPreferenceCompat(context);
    textRules.setKey(SmartContextGestures.PREF_TEXT_RULES_ENABLED);
    textRules.setTitle(R.string.smart_context_text_rules_enabled);
    textRules.setSummary(R.string.smart_context_text_rules_summary);
    textRules.setDefaultValue(true);
    textRulesCategory.addPreference(textRules);

    Preference commonRulesPref = actionItem(
        textRulesCategory,
        context.getString(R.string.smart_context_common),
        commonRulesSummary(context),
        () -> showCommonRulesDialog(context, this::refresh));

    Preference appRulesPref = actionItem(
        textRulesCategory,
        context.getString(R.string.smart_context_manage_apps),
        appsSummary(context),
        () -> showAppsDialog(context, this::refresh));

    ListPreference limit = new ListPreference(context);
    limit.setKey(SmartContextGestures.PREF_MAX_SCROLL);
    limit.setTitle(R.string.smart_context_scroll_limit);
    limit.setEntries(new String[] {
        getString(R.string.smart_context_scroll_never),
        "5", "10", "20", "50",
        getString(R.string.smart_context_unlimited)
    });
    limit.setEntryValues(new String[] {"0", "5", "10", "20", "50", "-1"});
    limit.setDefaultValue("20");
    limit.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
    textRulesCategory.addPreference(limit);

    SwitchPreferenceCompat speakAction = new SwitchPreferenceCompat(context);
    speakAction.setKey(SmartContextGestures.PREF_SPEAK_ACTION);
    speakAction.setTitle(R.string.smart_context_speak_action);
    speakAction.setDefaultValue(false);
    textRulesCategory.addPreference(speakAction);

    commonRulesPref.setEnabled(textRulesEnabled);
    appRulesPref.setEnabled(textRulesEnabled);
    limit.setEnabled(textRulesEnabled);
    speakAction.setEnabled(textRulesEnabled);
    textRules.setOnPreferenceChangeListener((preference, newValue) -> {
      boolean enabled = Boolean.TRUE.equals(newValue);
      prefs.edit().putBoolean(SmartContextGestures.PREF_TEXT_RULES_ENABLED, enabled).apply();
      commonRulesPref.setEnabled(enabled);
      appRulesPref.setEnabled(enabled);
      limit.setEnabled(enabled);
      speakAction.setEnabled(enabled);
      priorityPref.setSummary(prioritySummary(context));
      return true;
    });

    // Group 2: Built-in integrations in a single multi-choice dialog
    PreferenceCategory builtins = category(screen, R.string.smart_context_integrations);
    Preference builtinsPref = actionItem(
        builtins,
        context.getString(R.string.smart_context_manage_builtins),
        builtinsSummary(context),
        null);
    builtinsPref.setOnPreferenceClickListener(preference -> {
      showBuiltinsDialog(context, () -> {
        builtinsPref.setSummary(builtinsSummary(context));
        priorityPref.setSummary(prioritySummary(context));
      });
      return true;
    });
  }

  private static String commonRulesSummary(Context context) {
    return context.getString(R.string.smart_context_up) + ": " + ruleSummary(context, "", false)
        + "\n" + context.getString(R.string.smart_context_down) + ": " + ruleSummary(context, "", true);
  }

  private static void showCommonRulesDialog(Context context, Runnable refresh) {
    String[] labels = {
        context.getString(R.string.smart_context_up) + ": " + ruleSummary(context, "", false),
        context.getString(R.string.smart_context_down) + ": " + ruleSummary(context, "", true)
    };
    display(context, MaterialComponentUtils.alertDialogBuilder(context)
        .setTitle(R.string.smart_context_common)
        .setItems(labels, (dialog, index) ->
            showRules(context, "", index == 1, refresh)));
  }

  private static String appsSummary(Context context) {
    Set<String> names = applicationNames(context);
    if (names.isEmpty()) return context.getString(R.string.smart_context_no_app_rules);
    StringBuilder result = new StringBuilder();
    for (String name : names) {
      if (result.length() > 0) result.append(", ");
      result.append(appLabel(context, name));
    }
    return result.toString();
  }

  private static void showAppsDialog(Context context, Runnable refresh) {
    List<String> labels = new ArrayList<>();
    List<String> packages = new ArrayList<>();
    labels.add("+ " + context.getString(R.string.smart_context_add_app));
    packages.add(null);

    TalkBackService service = TalkBackService.getInstance();
    String current = service == null ? "" : SmartContextGestures.currentPackage(service);
    if (!current.isEmpty() && !current.equals(context.getPackageName())) {
      labels.add(context.getString(R.string.smart_context_current_app)
          + ": " + appLabel(context, current));
      packages.add(current);
    }
    for (String name : applicationNames(context)) {
      if (name.equals(current)) continue;
      labels.add(appLabel(context, name) + " ("
          + context.getString(R.string.smart_context_up) + ": "
          + modeLabel(context, SmartContextGestures.getMode(context, name, false))
          + " • " + context.getString(R.string.smart_context_down) + ": "
          + modeLabel(context, SmartContextGestures.getMode(context, name, true)) + ")");
      packages.add(name);
    }
    display(context, MaterialComponentUtils.alertDialogBuilder(context)
        .setTitle(R.string.smart_context_applications)
        .setItems(labels.toArray(new String[0]), (dialog, index) -> {
          String pkg = packages.get(index);
          if (pkg == null) {
            showAppPicker(context, () -> {
              refresh.run();
              showAppsDialog(context, refresh);
            });
          } else {
            showApplication(context, pkg, () -> {
              refresh.run();
              showAppsDialog(context, refresh);
            });
          }
        }));
  }

  private static String builtinsSummary(Context context) {
    StringBuilder result = new StringBuilder();
    for (String name : SmartContextGestures.priorities(context)) {
      if (!SmartContextGestures.isBuiltinEnabled(context, name)) continue;
      if (result.length() > 0) result.append(", ");
      result.append(context.getString(SmartContextGestures.builtinTitle(name)));
    }
    return result.length() == 0
        ? context.getString(R.string.smart_context_not_configured) : result.toString();
  }

  private static void showBuiltinsDialog(Context context, Runnable onUpdated) {
    List<String> keys = SmartContextGestures.priorities(context);
    String[] labels = new String[keys.size()];
    boolean[] checked = new boolean[keys.size()];
    for (int i = 0; i < keys.size(); i++) {
      String key = keys.get(i);
      labels[i] = context.getString(SmartContextGestures.builtinTitle(key));
      checked[i] = SmartContextGestures.isBuiltinEnabled(context, key);
    }
    display(context, MaterialComponentUtils.alertDialogBuilder(context)
        .setTitle(R.string.smart_context_integrations)
        .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> {
          SmartContextGestures.setBuiltinEnabled(context, keys.get(which), isChecked);
          onUpdated.run();
        })
        .setPositiveButton(android.R.string.ok, null));
  }

  private static Preference actionItem(
      androidx.preference.PreferenceGroup parent, CharSequence title, CharSequence summary, Runnable handler) {
    Preference item = new Preference(parent.getContext());
    item.setTitle(title);
    if (summary != null) item.setSummary(summary);
    item.setOnPreferenceClickListener(preference -> {
      handler.run();
      return true;
    });
    parent.addPreference(item);
    return item;
  }

  private static String appLabel(Context context, String packageName) {
    try {
      PackageManager pm = context.getPackageManager();
      ApplicationInfo info = pm.getApplicationInfo(packageName, 0);
      CharSequence label = pm.getApplicationLabel(info);
      return TextUtils.isEmpty(label) ? packageName : label.toString();
    } catch (PackageManager.NameNotFoundException ignored) {
      return packageName;
    }
  }

  private static void showAppPicker(Context context, Runnable refresh) {
    PackageManager pm = context.getPackageManager();
    Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
    List<ResolveInfo> resolved = pm.queryIntentActivities(launcher, 0);
    Map<String, String> apps = new LinkedHashMap<>();
    String selfPackage = context.getPackageName();
    for (ResolveInfo info : resolved) {
      if (info.activityInfo == null || info.activityInfo.packageName == null) continue;
      String pkg = info.activityInfo.packageName;
      if (pkg.equals(selfPackage) || apps.containsKey(pkg)) continue;
      CharSequence label = info.loadLabel(pm);
      apps.put(pkg, TextUtils.isEmpty(label) ? pkg : label.toString());
    }
    List<Map.Entry<String, String>> entries = new ArrayList<>(apps.entrySet());
    Collator collator = Collator.getInstance();
    entries.sort((a, b) -> collator.compare(a.getValue(), b.getValue()));
    if (entries.isEmpty()) return;
    String[] labels = new String[entries.size()];
    for (int i = 0; i < entries.size(); i++) {
      labels[i] = entries.get(i).getValue() + "\n" + entries.get(i).getKey();
    }
    display(context, MaterialComponentUtils.alertDialogBuilder(context)
        .setTitle(R.string.smart_context_add_app)
        .setItems(labels, (dialog, index) ->
            showApplication(context, entries.get(index).getKey(), refresh)));
  }

  private static Set<String> applicationNames(Context context) {
    Set<String> names = new LinkedHashSet<>();
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    for (String key : prefs.getAll().keySet()) {
      if (key.startsWith("smart_context_mode_")) {
        String name = key.substring("smart_context_mode_".length());
        if (name.endsWith("_up")) name = name.substring(0, name.length() - 3);
        else if (name.endsWith("_down")) name = name.substring(0, name.length() - 5);
        if (!name.isEmpty()) names.add(name);
      } else if (key.startsWith("smart_context_rules_app_")) {
        String name = key.substring("smart_context_rules_app_".length());
        if (name.endsWith("_up")) name = name.substring(0, name.length() - 3);
        else if (name.endsWith("_down")) name = name.substring(0, name.length() - 5);
        if (!name.isEmpty()) names.add(name);
      }
    }
    return names;
  }

  private static String ruleSummary(Context context, String packageName, boolean down) {
    List<Rule> rules = SmartContextGestures.getRules(context, packageName, down);
    if (rules.isEmpty()) return context.getString(R.string.smart_context_empty);
    StringBuilder result = new StringBuilder();
    for (Rule rule : rules) {
      if (result.length() > 0) result.append(", ");
      result.append(rule.text);
    }
    return result.toString();
  }

  private static PreferenceCategory category(PreferenceScreen screen, int title) {
    PreferenceCategory category = new PreferenceCategory(screen.getContext());
    category.setTitle(title);
    screen.addPreference(category);
    return category;
  }

  private static void action(PreferenceCategory parent, int title, String summary, Runnable handler) {
    Preference item = new Preference(parent.getContext());
    item.setTitle(title);
    if (summary != null) item.setSummary(summary);
    item.setOnPreferenceClickListener(preference -> {
      handler.run();
      return true;
    });
    parent.addPreference(item);
  }

  private static String prioritySummary(Context context) {
    List<String> items = SmartContextGestures.enabledPriorities(context);
    if (items.isEmpty()) return context.getString(R.string.smart_context_not_configured);
    StringBuilder result = new StringBuilder();
    for (int i = 0; i < items.size(); i++) {
      if (i > 0) result.append(" → ");
      result.append(i + 1).append(". ").append(context.getString(SmartContextGestures.priorityTitle(items.get(i))));
    }
    return result.toString();
  }

  private void showPriorities(Context context) {
    List<String> enabledItems = SmartContextGestures.enabledPriorities(context);
    if (enabledItems.isEmpty()) {
      display(context, MaterialComponentUtils.alertDialogBuilder(context)
          .setTitle(R.string.smart_context_priority)
          .setMessage(R.string.smart_context_not_configured)
          .setPositiveButton(android.R.string.ok, null));
      return;
    }
    String[] labels = new String[enabledItems.size()];
    for (int i = 0; i < enabledItems.size(); i++) {
      labels[i] = (i + 1) + ". " + context.getString(SmartContextGestures.priorityTitle(enabledItems.get(i)));
    }
    display(context, MaterialComponentUtils.alertDialogBuilder(context)
        .setTitle(R.string.smart_context_priority)
        .setItems(labels, (dialog, choice) ->
            display(context, MaterialComponentUtils.alertDialogBuilder(context)
                .setTitle(labels[choice])
                .setItems(new String[] {
                    context.getString(R.string.smart_context_move_up),
                    context.getString(R.string.smart_context_move_down)},
                    (d, direction) -> {
                      int target = choice + (direction == 0 ? -1 : 1);
                      if (target >= 0 && target < enabledItems.size()) {
                        List<String> all = SmartContextGestures.allPriorities(context);
                        int fromIndex = all.indexOf(enabledItems.get(choice));
                        int toIndex = all.indexOf(enabledItems.get(target));
                        if (fromIndex >= 0 && toIndex >= 0) {
                          Collections.swap(all, fromIndex, toIndex);
                          SmartContextGestures.setPriorities(context, all);
                          refresh();
                        }
                      }
                      showPriorities(context);
                    }))));
  }

  private static void showApplication(Context context, String packageName, Runnable refresh) {
    boolean hasRules = !SmartContextGestures.getRules(context, packageName, false).isEmpty()
        || !SmartContextGestures.getRules(context, packageName, true).isEmpty();
    List<String> items = new ArrayList<>();
    items.add(context.getString(R.string.smart_context_up) + ": "
        + modeLabel(context, SmartContextGestures.getMode(context, packageName, false)));
    items.add(context.getString(R.string.smart_context_down) + ": "
        + modeLabel(context, SmartContextGestures.getMode(context, packageName, true)));
    if (hasRules) {
      items.add(context.getString(R.string.smart_context_clear_app_rules));
    }
    display(context, MaterialComponentUtils.alertDialogBuilder(context)
        .setTitle(appLabel(context, packageName))
        .setItems(items.toArray(new String[0]), (dialog, index) -> {
          if (index < 2) {
            showApplicationDirection(context, packageName, index == 1, refresh);
          } else {
            SmartContextGestures.clearAppRules(context, packageName);
            refresh.run();
          }
        }));
  }

  private static String modeLabel(Context context, String mode) {
    return context.getString(
        SmartContextGestures.MODE_OWN.equals(mode) ? R.string.smart_context_mode_own :
            SmartContextGestures.MODE_OFF.equals(mode) ? R.string.smart_context_mode_off :
                R.string.smart_context_mode_inherit);
  }

  private static void showApplicationDirection(
      Context context, String packageName, boolean down, Runnable refresh) {
    String mode = SmartContextGestures.getMode(context, packageName, down);
    String[] modes = {
        context.getString(R.string.smart_context_mode_inherit),
        context.getString(R.string.smart_context_mode_own),
        context.getString(R.string.smart_context_mode_off)
    };
    int selected = SmartContextGestures.MODE_OWN.equals(mode) ? 1 :
        SmartContextGestures.MODE_OFF.equals(mode) ? 2 : 0;
    display(context, MaterialComponentUtils.alertDialogBuilder(context)
        .setTitle(down ? R.string.smart_context_down : R.string.smart_context_up)
        .setSingleChoiceItems(modes, selected, (dialog, selection) -> {
          SmartContextGestures.setMode(context, packageName, down,
              selection == 0 ? SmartContextGestures.MODE_INHERIT :
                  selection == 1 ? SmartContextGestures.MODE_OWN : SmartContextGestures.MODE_OFF);
          dialog.dismiss();
          refresh.run();
          if (selection == 1) showRules(context, packageName, down, refresh);
        })
        .setNeutralButton(R.string.smart_context_edit_rules,
            (dialog, selection) -> showRules(context, packageName, down, refresh)));
  }

  private static void showRules(Context context, String packageName, boolean down, Runnable refresh) {
    List<Rule> rules = SmartContextGestures.getRules(context, packageName, down);
    String[] items = new String[rules.size() + 1];
    for (int i = 0; i < rules.size(); i++) {
      Rule rule = rules.get(i);
      items[i] = rule.text + (rule.enabled ? "" : " (" + context.getString(R.string.smart_context_disabled) + ")");
    }
    items[rules.size()] = context.getString(R.string.smart_context_add);
    display(context, MaterialComponentUtils.alertDialogBuilder(context)
        .setTitle(down ? R.string.smart_context_down : R.string.smart_context_up)
        .setItems(items, (dialog, index) ->
            editRule(context, packageName, down,
                index < rules.size() ? rules.get(index) : null,
                () -> { refresh.run(); showRules(context, packageName, down, refresh); },
                "")));
  }

  public static void quickAdd(TalkBackService service) {
    String originalApp = SmartContextGestures.currentPackage(service);
    String text = SmartContextGestures.focusedText(service);
    if (originalApp.isEmpty()) {
      editRule(service, "", true, null, () -> {}, text);
      return;
    }
    String[] choices = {
        service.getString(R.string.smart_context_common),
        service.getString(R.string.smart_context_current_app)
    };
    display(service, MaterialComponentUtils.alertDialogBuilder(service)
        .setTitle(R.string.smart_context_add)
        .setItems(choices, (dialog, choice) ->
            editRule(service, choice == 0 ? "" : originalApp, true, null, () -> {}, text)));
  }

  public static void editRule(
      Context context, String packageName, boolean defaultDown, Rule previous,
      Runnable saved, String initialText) {
    LinearLayout layout = new LinearLayout(context);
    layout.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (context.getResources().getDisplayMetrics().density * 16);
    layout.setPadding(pad, pad, pad, pad);

    EditText name = new EditText(context);
    name.setSingleLine(false);
    name.setHint(R.string.smart_context_text_hint);
    name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    name.setText(previous == null ? initialText : previous.text);
    layout.addView(name);

    label(layout, R.string.smart_context_direction);
    Spinner direction = spinner(context, new String[] {
        context.getString(R.string.smart_context_up),
        context.getString(R.string.smart_context_down)
    });
    direction.setSelection(defaultDown ? 1 : 0);
    layout.addView(direction);

    label(layout, R.string.smart_context_match);
    Spinner match = spinner(context, new String[] {
        context.getString(R.string.smart_context_match_exact),
        context.getString(R.string.smart_context_match_contains),
        context.getString(R.string.smart_context_match_starts),
        context.getString(R.string.smart_context_match_ends),
        context.getString(R.string.smart_context_match_before),
        context.getString(R.string.smart_context_match_after),
        context.getString(R.string.smart_context_match_prefix),
        context.getString(R.string.smart_context_match_suffix),
        context.getString(R.string.smart_context_match_id)
    });
    String initialMatch = previous == null ? "exact" : previous.match;
    int matchIndex = Arrays.asList(MATCH_TYPES).indexOf(initialMatch);
    match.setSelection(Math.max(0, matchIndex));
    layout.addView(match);

    EditText other = new EditText(context);
    other.setHint(R.string.smart_context_other_text);
    other.setText(previous == null ? "" : previous.other);
    layout.addView(other);

    label(layout, R.string.smart_context_action);
    Spinner actionSpinner = spinner(context, new String[] {
        context.getString(R.string.smart_context_action_click),
        context.getString(R.string.smart_context_action_long_click),
        context.getString(R.string.smart_context_action_focus)
    });
    String initialAction = previous == null ? Rule.ACTION_CLICK : previous.action;
    int actionIndex = Arrays.asList(ACTION_TYPES).indexOf(initialAction);
    actionSpinner.setSelection(Math.max(0, actionIndex));
    layout.addView(actionSpinner);

    CheckBox clickableOnly = new CheckBox(context);
    clickableOnly.setText(R.string.smart_context_clickable_only);
    clickableOnly.setChecked(previous != null && previous.clickableOnly);
    layout.addView(clickableOnly);

    label(layout, R.string.smart_context_scroll_mode);
    Spinner scrollModeSpinner = spinner(context, new String[] {
        context.getString(R.string.smart_context_scroll_default),
        context.getString(R.string.smart_context_scroll_always),
        context.getString(R.string.smart_context_scroll_never)
    });
    String initialScroll = previous == null ? Rule.SCROLL_DEFAULT : previous.scrollMode;
    int scrollIndex = Arrays.asList(SCROLL_MODES).indexOf(initialScroll);
    scrollModeSpinner.setSelection(Math.max(0, scrollIndex));
    layout.addView(scrollModeSpinner);

    CheckBox caseSensitive = new CheckBox(context);
    caseSensitive.setText(R.string.smart_context_case_sensitive);
    caseSensitive.setChecked(previous != null && previous.caseSensitive);
    layout.addView(caseSensitive);

    CheckBox enabled = new CheckBox(context);
    enabled.setText(R.string.smart_context_rule_enabled);
    enabled.setChecked(previous == null || previous.enabled);
    layout.addView(enabled);

    ScrollView scroll = new ScrollView(context);
    scroll.addView(layout);

    AlertDialog.Builder builder = MaterialComponentUtils.alertDialogBuilder(context)
        .setTitle(previous == null ? R.string.smart_context_add : R.string.smart_context_edit_rules)
        .setView(scroll)
        .setPositiveButton(R.string.smart_context_save, null)
        .setNegativeButton(android.R.string.cancel, null);
    if (previous != null) {
      builder.setNeutralButton(R.string.smart_context_delete, (dialog, which) -> {
        List<Rule> rules = SmartContextGestures.getRules(context, packageName, defaultDown);
        removeFirstMatchingRule(rules, previous);
        SmartContextGestures.saveRules(context, packageName, defaultDown, rules);
        saved.run();
      });
    }
    AlertDialog dialog = display(context, builder);
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
      String value = name.getText().toString().trim();
      if (value.isEmpty()) {
        name.setError(context.getString(R.string.smart_context_text_required));
        return;
      }
      int selected = match.getSelectedItemPosition();
      String comparison = other.getText().toString().trim();
      if ((selected == 4 || selected == 5) && comparison.isEmpty()) {
        other.setError(context.getString(R.string.smart_context_text_required));
        return;
      }
      boolean down = direction.getSelectedItemPosition() == 1;
      int actionSelected = Math.max(0, actionSpinner.getSelectedItemPosition());
      int scrollSelected = Math.max(0, scrollModeSpinner.getSelectedItemPosition());
      Rule updated = new Rule(
          value,
          MATCH_TYPES[Math.max(0, selected)],
          comparison,
          caseSensitive.isChecked(),
          enabled.isChecked(),
          ACTION_TYPES[actionSelected],
          clickableOnly.isChecked(),
          SCROLL_MODES[scrollSelected]);
      if (previous != null && down == defaultDown) {
        List<Rule> rules = SmartContextGestures.getRules(context, packageName, defaultDown);
        int index = findFirstMatchingRuleIndex(rules, previous);
        if (index >= 0) {
          rules.set(index, updated);
        } else {
          rules.add(updated);
        }
        SmartContextGestures.saveRules(context, packageName, defaultDown, rules);
        if (!packageName.isEmpty()) {
          SmartContextGestures.setMode(context, packageName, defaultDown, SmartContextGestures.MODE_OWN);
        }
      } else {
        if (previous != null) {
          List<Rule> rules = SmartContextGestures.getRules(context, packageName, defaultDown);
          removeFirstMatchingRule(rules, previous);
          SmartContextGestures.saveRules(context, packageName, defaultDown, rules);
        }
        SmartContextGestures.addRule(context, packageName, down, updated);
      }
      dialog.dismiss();
      saved.run();
    });
  }

  private static int findFirstMatchingRuleIndex(List<Rule> rules, Rule target) {
    String targetJson = target.toJson().toString();
    for (int i = 0; i < rules.size(); i++) {
      Rule rule = rules.get(i);
      if (rule == target || rule.toJson().toString().equals(targetJson)) {
        return i;
      }
    }
    return -1;
  }

  private static void removeFirstMatchingRule(List<Rule> rules, Rule target) {
    int index = findFirstMatchingRuleIndex(rules, target);
    if (index >= 0) {
      rules.remove(index);
    }
  }

  private static Spinner spinner(Context context, String[] values) {
    Spinner result = new Spinner(context);
    ArrayAdapter<String> adapter = new ArrayAdapter<>(
        context, android.R.layout.simple_spinner_item, values);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    result.setAdapter(adapter);
    return result;
  }

  private static void label(LinearLayout parent, int title) {
    TextView text = new TextView(parent.getContext());
    text.setText(title);
    parent.addView(text);
  }

  private static AlertDialog display(Context context, AlertDialog.Builder builder) {
    AlertDialog dialog = builder.create();
    if (context instanceof AccessibilityService) {
      DialogUtils.setWindowTypeToDialog(dialog.getWindow());
    }
    dialog.show();
    return dialog;
  }
}
