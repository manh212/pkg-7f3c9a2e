package com.google.android.accessibility.talkback.gesture;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.media.AudioManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.appstore.PluginHostBridge;
import com.google.android.accessibility.talkback.appstore.PluginManager;
import com.google.android.accessibility.talkback.selector.NavigationMode;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public final class SmartContextGestures {
  public static final String MODE_INHERIT = "inherit";
  public static final String MODE_OWN = "own";
  public static final String MODE_OFF = "off";
  public static final String[] BUILTINS = {
      "call_incoming", "call_speaker", "call_active", "dialog",
      "popup_dismiss", "short_video", "media_seek", "media"
  };
  public static final String PREF_TEXT_RULES_ENABLED = "smart_context_text_rules_enabled";
  public static final String PREF_AUTO_SWITCH = "smart_context_auto_switch";
  public static final String PREF_MAX_SCROLL = "smart_context_max_scroll";
  public static final String PREF_NEAREST_SLIDER = "smart_context_nearest_visible_slider";
  public static final String PREF_SLIDER_STEP = "smart_context_slider_step";
  public static final String PREF_SPEAK_ACTION = "smart_context_speak_action";
  public static final String PREF_PRIORITIES = "smart_context_priorities";
  public static final String ITEM_NEAREST_SLIDER = "nearest_slider";
  public static final String ITEM_TEXT_RULES = "text_rules";
  public static final String ITEM_ELEMENT_CONTROLS = "element_controls";
  public static final String[] ALL_PRIORITY_ITEMS = {
      "call_incoming", "call_speaker", "call_active", "dialog",
      ITEM_ELEMENT_CONTROLS, "popup_dismiss", "short_video", ITEM_TEXT_RULES,
      "media_seek", "media", ITEM_NEAREST_SLIDER
  };
  private static final String RULE_PREFIX = "smart_context_rules_";
  private static final String MODE_PREFIX = "smart_context_mode_";
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private static final String LOG_TAG = "SmartContextGestures";
  private static final String[] CALL_ANSWER = {"Trả lời", "Nhận cuộc gọi", "Nghe máy", "Chấp nhận", "Answer", "Accept"};
  private static final String[] CALL_DECLINE = {"Từ chối", "Reject", "Decline"};
  private static final String[] CALL_END = {"Kết thúc", "Ngắt cuộc gọi", "Gác máy", "End call", "Hang up"};
  private static final String[] CALL_MUTE = {"Tắt tiếng", "Bật tiếng", "Tắt mic", "Bật mic", "Mute", "Unmute"};
  private static final String[] CALL_SPEAKER = {"Loa ngoài", "Bật loa", "Tắt loa", "Speakerphone", "Speaker"};
  private static final String[] MEDIA_LABELS = {"Tạm dừng", "Phát", "Pause", "Play"};
  private static final String[] POPUP_DISMISS = {
      "Bỏ qua quảng cáo", "Bỏ qua", "Skip ad", "Skip", "Đóng", "Close",
      "Để sau", "Không, cảm ơn", "No thanks", "Maybe later"
  };
  private static Search activeSearch;
  private static Runnable sliderAnnounceRunnable;

  private SmartContextGestures() {}

  public static final class Rule {
    public static final String ACTION_CLICK = "click";
    public static final String ACTION_LONG_CLICK = "long_click";
    public static final String ACTION_FOCUS = "focus";
    public static final String SCROLL_DEFAULT = "default";
    public static final String SCROLL_ALWAYS = "always";
    public static final String SCROLL_NEVER = "never";

    public final String text;
    public final String match;
    public final String other;
    public final boolean caseSensitive;
    public final boolean enabled;
    public final String action;
    public final boolean clickableOnly;
    public final String scrollMode;

    public Rule(String text, String match, String other, boolean caseSensitive, boolean enabled) {
      this(text, match, other, caseSensitive, enabled, ACTION_CLICK, false, SCROLL_DEFAULT);
    }

    public Rule(
        String text,
        String match,
        String other,
        boolean caseSensitive,
        boolean enabled,
        String action,
        boolean clickableOnly,
        String scrollMode) {
      this.text = text.trim();
      this.match = match;
      this.other = other.trim();
      this.caseSensitive = caseSensitive;
      this.enabled = enabled;
      this.action = TextUtils.isEmpty(action) ? ACTION_CLICK : action;
      this.clickableOnly = clickableOnly;
      this.scrollMode =
          SCROLL_ALWAYS.equals(scrollMode) || SCROLL_NEVER.equals(scrollMode)
              ? scrollMode : SCROLL_DEFAULT;
    }

    boolean allowsScroll(boolean globalScrollEnabled) {
      if (SCROLL_ALWAYS.equals(scrollMode)) return true;
      if (SCROLL_NEVER.equals(scrollMode)) return false;
      return globalScrollEnabled;
    }

    public JSONObject toJson() {
      JSONObject value = new JSONObject();
      try {
        value.put("text", text);
        value.put("match", match);
        value.put("other", other);
        value.put("case", caseSensitive);
        value.put("enabled", enabled);
        if (!ACTION_CLICK.equals(action)) value.put("action", action);
        if (clickableOnly) value.put("clickableOnly", true);
        if (!SCROLL_DEFAULT.equals(scrollMode)) value.put("scrollMode", scrollMode);
      } catch (org.json.JSONException ignored) {
      }
      return value;
    }

    static Rule fromJson(JSONObject value) {
      String scrollMode = value.optString("scrollMode", "");
      if (scrollMode.isEmpty()) {
        scrollMode = value.optBoolean("noScroll", false) ? SCROLL_NEVER : SCROLL_DEFAULT;
      }
      return new Rule(
          value.optString("text"),
          value.optString("match", "exact"),
          value.optString("other"),
          value.optBoolean("case", false),
          value.optBoolean("enabled", true),
          value.optString("action", ACTION_CLICK),
          value.optBoolean("clickableOnly", false),
          scrollMode);
    }

    boolean matches(String candidate) {
      if (!enabled || text.isEmpty() || candidate == null) return false;
      String value = candidate.trim();
      String comparison = other;
      if (!caseSensitive) {
        value = value.toLowerCase(Locale.ROOT);
        comparison = comparison.toLowerCase(Locale.ROOT);
      }
      String[] parts = text.split("\\|");
      for (String raw : parts) {
        String target = raw.trim();
        if (target.isEmpty()) continue;
        if (!caseSensitive) target = target.toLowerCase(Locale.ROOT);
        if (matchesSingle(value, target, comparison)) return true;
      }
      return false;
    }

    private boolean matchesSingle(String value, String target, String comparison) {
      int position = value.indexOf(target);
      return switch (match) {
        case "contains", "id" -> position >= 0;
        case "starts" -> value.startsWith(target);
        case "ends" -> value.endsWith(target);
        case "before" -> !comparison.isEmpty() && position >= 0
            && value.indexOf(comparison, position + target.length()) >= 0;
        case "after" -> {
          int compPos = comparison.isEmpty() ? -1 : value.indexOf(comparison);
          yield compPos >= 0 && value.indexOf(target, compPos + comparison.length()) >= 0;
        }
        case "prefix" -> value.lastIndexOf(target) > 0;
        case "suffix" -> position >= 0 && position + target.length() < value.length();
        default -> value.equals(target);
      };
    }
  }

  private static SharedPreferences prefs(Context context) {
    return SharedPreferencesUtils.getSharedPreferences(context);
  }

  private static String direction(boolean down) {
    return down ? "down" : "up";
  }

  private static String ruleKey(String packageName, boolean down) {
    return RULE_PREFIX + (packageName.isEmpty() ? "global" : "app_" + packageName)
        + "_" + direction(down);
  }

  private static String modeKey(String packageName, boolean down) {
    return MODE_PREFIX + packageName + "_" + direction(down);
  }

  public static String getMode(Context context, String packageName, boolean down) {
    return prefs(context).getString(modeKey(packageName, down), MODE_INHERIT);
  }

  public static void setMode(Context context, String packageName, boolean down, String mode) {
    if (!packageName.isEmpty()) prefs(context).edit().putString(modeKey(packageName, down), mode).apply();
  }

  public static List<Rule> getRules(Context context, String packageName, boolean down) {
    String saved = prefs(context).getString(ruleKey(packageName, down), "[]");
    List<Rule> rules = new ArrayList<>();
    try {
      JSONArray array = new JSONArray(saved);
      for (int i = 0; i < array.length(); i++) {
        JSONObject value = array.optJSONObject(i);
        if (value != null) {
          Rule rule = Rule.fromJson(value);
          if (!rule.text.isEmpty()) rules.add(rule);
        }
      }
    } catch (org.json.JSONException ignored) {
    }
    return rules;
  }

  public static List<Rule> getEffectiveRules(Context context, String packageName, boolean down) {
    if (!prefs(context).getBoolean(PREF_TEXT_RULES_ENABLED, true)) return Collections.emptyList();
    String mode = getMode(context, packageName, down);
    if (MODE_OFF.equals(mode)) return Collections.emptyList();
    List<Rule> enabled = new ArrayList<>();
    for (Rule rule : getRules(context, MODE_OWN.equals(mode) ? packageName : "", down)) {
      if (rule.enabled) enabled.add(rule);
    }
    return enabled;
  }

  public static void saveRules(Context context, String packageName, boolean down, List<Rule> rules) {
    JSONArray array = new JSONArray();
    for (Rule rule : rules) array.put(rule.toJson());
    prefs(context).edit().putString(ruleKey(packageName, down), array.toString()).apply();
  }

  public static void addRule(Context context, String packageName, boolean down, Rule rule) {
    if (rule.text.isEmpty()) return;
    List<Rule> rules = getRules(context, packageName, down);
    rules.add(rule);
    saveRules(context, packageName, down, rules);
    if (!packageName.isEmpty()) setMode(context, packageName, down, MODE_OWN);
  }

  public static void clearAppRules(Context context, String packageName) {
    if (packageName.isEmpty()) return;
    prefs(context).edit()
        .remove(ruleKey(packageName, false))
        .remove(ruleKey(packageName, true))
        .remove(modeKey(packageName, false))
        .remove(modeKey(packageName, true))
        .apply();
  }

  /** The default for a built-in Smart Context integration, before the user changes it. */
  public static boolean builtinDefault(String name) {
    return switch (name) {
      case "dialog", "call_incoming", "call_active", "short_video", "media" -> true;
      default -> false;
    };
  }

  public static boolean isBuiltinEnabled(Context context, String name) {
    return prefs(context).getBoolean("smart_context_builtin_" + name, builtinDefault(name));
  }

  public static void setBuiltinEnabled(Context context, String name, boolean enabled) {
    prefs(context).edit().putBoolean("smart_context_builtin_" + name, enabled).apply();
  }

  public static boolean isNearestSliderEnabled(Context context) {
    return prefs(context).getBoolean(PREF_NEAREST_SLIDER, false);
  }

  public static List<String> priorities(Context context) {
    List<String> result = new ArrayList<>();
    String saved = prefs(context).getString(PREF_PRIORITIES, "");
    for (String item : saved.split(",")) {
      if (Arrays.asList(BUILTINS).contains(item) && !result.contains(item)) result.add(item);
    }
    for (String item : BUILTINS) if (!result.contains(item)) result.add(item);
    return result;
  }

  public static void setPriorities(Context context, List<String> values) {
    prefs(context).edit().putString(PREF_PRIORITIES, TextUtils.join(",", values)).apply();
  }

  public static List<String> allPriorities(Context context) {
    List<String> result = new ArrayList<>();
    String saved = prefs(context).getString(PREF_PRIORITIES, "");
    List<String> all = Arrays.asList(ALL_PRIORITY_ITEMS);
    for (String item : saved.split(",")) {
      if (all.contains(item) && !result.contains(item)) result.add(item);
    }
    for (String item : ALL_PRIORITY_ITEMS) if (!result.contains(item)) result.add(item);
    return result;
  }

  public static List<String> enabledPriorities(Context context) {
    List<String> enabled = new ArrayList<>();
    for (String item : allPriorities(context)) {
      if (isPriorityItemEnabled(context, item)) enabled.add(item);
    }
    return enabled;
  }

  public static boolean isPriorityItemEnabled(Context context, String item) {
    return switch (item) {
      case ITEM_NEAREST_SLIDER -> isNearestSliderEnabled(context);
      case ITEM_TEXT_RULES -> prefs(context).getBoolean(PREF_TEXT_RULES_ENABLED, true);
      case ITEM_ELEMENT_CONTROLS -> prefs(context).getBoolean(
              context.getString(R.string.pref_selector_auto_switch_key),
              context.getResources().getBoolean(R.bool.pref_selector_auto_switch_default))
          || prefs(context).getBoolean(PREF_AUTO_SWITCH, false);
      default -> Arrays.asList(BUILTINS).contains(item) && isBuiltinEnabled(context, item);
    };
  }

  public static int priorityTitle(String item) {
    return switch (item) {
      case ITEM_NEAREST_SLIDER -> R.string.smart_context_nearest_slider;
      case ITEM_TEXT_RULES -> R.string.smart_context_text_rules_enabled;
      case ITEM_ELEMENT_CONTROLS -> R.string.smart_context_priority_element_controls;
      default -> builtinTitle(item);
    };
  }

  public static int builtinTitle(String name) {
    return switch (name) {
      case "dialog" -> R.string.smart_context_builtin_dialog;
      case "call_incoming" -> R.string.smart_context_builtin_call_incoming;
      case "call_active" -> R.string.smart_context_builtin_call_active;
      case "call_speaker" -> R.string.smart_context_builtin_call_speaker;
      case "short_video" -> R.string.smart_context_builtin_short_video;
      case "popup_dismiss" -> R.string.smart_context_builtin_popup_dismiss;
      case "media_seek" -> R.string.smart_context_builtin_media_seek;
      default -> R.string.smart_context_builtin_media;
    };
  }

  public static String currentPackage(TalkBackService service) {
    AccessibilityNodeInfo root = service.getRootInActiveWindow();
    return root == null || root.getPackageName() == null ? "" : root.getPackageName().toString();
  }

  public static String focusedText(TalkBackService service) {
    AccessibilityNodeInfo root = service.getRootInActiveWindow();
    if (root == null) return "";
    AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
    if (focus == null || focus.isPassword()) return "";
    CharSequence text = !TextUtils.isEmpty(focus.getContentDescription())
        ? focus.getContentDescription() : focus.getText();
    return text == null ? "" : text.toString().trim();
  }

  public static void cancel() {
    if (sliderAnnounceRunnable != null) {
      MAIN.removeCallbacks(sliderAnnounceRunnable);
      sliderAnnounceRunnable = null;
    }
    Search current = activeSearch;
    if (current != null) {
      current.cancelled = true;
      activeSearch = null;
    }
  }

  /** Returns whether a specific Smart Context priority item matches the current screen. */
  public static boolean matchesPriorityItem(TalkBackService service, String item) {
    if (service == null || !isPriorityItemEnabled(service, item)) return false;
    AccessibilityNodeInfo root = service.getRootInActiveWindow();
    if (root == null || root.getPackageName() == null) return false;
    String packageName = root.getPackageName().toString();
    boolean callUi = isCallScreen(packageName, root);
    return switch (item) {
      case ITEM_NEAREST_SLIDER -> findNearestSlider(root) != null;
      case ITEM_TEXT_RULES ->
          findMatch(root, getEffectiveRules(service, packageName, false)) != null
              || findMatch(root, getEffectiveRules(service, packageName, true)) != null;
      case "call_incoming" -> callUi
          && (findBuiltinMatch(root, CALL_ANSWER) != null
              || findBuiltinMatch(root, CALL_DECLINE) != null);
      case "call_active" -> callUi
          && (findBuiltinMatch(root, CALL_END) != null
              || findBuiltinMatch(root, CALL_MUTE) != null);
      case "call_speaker" -> callUi && findBuiltinMatch(root, CALL_SPEAKER) != null;
      case "short_video" -> isShortVideoContext(packageName, root);
      case "dialog" -> isDialogContext(root);
      case "popup_dismiss" -> findClickableBuiltinMatch(root, POPUP_DISMISS) != null;
      case "media_seek" -> isMediaSeekContext(service, root);
      case "media" -> findBuiltinMatch(root, MEDIA_LABELS) != null || isMeridianRadioActive(service);
      default -> false;
    };
  }

  /**
   * Returns whether the currently displayed window has an enabled contextual action.
   * This only detects availability; it never clicks or scrolls the screen.
   */
  public static boolean hasMatchingContext(TalkBackService service) {
    if (service == null) return false;
    AccessibilityNodeInfo root = service.getRootInActiveWindow();
    if (root == null || root.getPackageName() == null) return false;
    String packageName = root.getPackageName().toString();
    if (isNearestSliderEnabled(service) && findNearestSlider(root) != null) return true;
    if (findMatch(root, getEffectiveRules(service, packageName, false)) != null
        || findMatch(root, getEffectiveRules(service, packageName, true)) != null) return true;

    boolean callUi = isCallScreen(packageName, root);
    if (isBuiltinEnabled(service, "call_incoming") && callUi
        && (findBuiltinMatch(root, CALL_ANSWER) != null
            || findBuiltinMatch(root, CALL_DECLINE) != null)) return true;
    if (isBuiltinEnabled(service, "call_active") && callUi
        && (findBuiltinMatch(root, CALL_END) != null
            || findBuiltinMatch(root, CALL_MUTE) != null)) return true;
    if (isBuiltinEnabled(service, "call_speaker") && callUi
        && findBuiltinMatch(root, CALL_SPEAKER) != null) return true;
    if (isBuiltinEnabled(service, "short_video") && isShortVideoContext(packageName, root)) return true;
    if (isBuiltinEnabled(service, "dialog") && isDialogContext(root)) return true;
    if (isBuiltinEnabled(service, "popup_dismiss")
        && findClickableBuiltinMatch(root, POPUP_DISMISS) != null) return true;
    if (isBuiltinEnabled(service, "media_seek") && isMediaSeekContext(service, root)) return true;
    return isBuiltinEnabled(service, "media")
        && (findBuiltinMatch(root, MEDIA_LABELS) != null || isMeridianRadioActive(service));
  }

  private static boolean isShortVideoContext(String packageName, AccessibilityNodeInfo root) {
    String lower = packageName.toLowerCase(Locale.ROOT);
    if (lower.contains("musically") || lower.contains("ugc.trill") || lower.contains("tiktok")) {
      return true;
    }
    boolean hasLabel = false;
    boolean hasLargePager = false;
    Rect rootBounds = new Rect();
    root.getBoundsInScreen(rootBounds);
    for (AccessibilityNodeInfo node : visibleNodes(root)) {
      String label = asText(node.getContentDescription()).toLowerCase(Locale.ROOT);
      if (label.equals("shorts") || label.equals("reels") || label.equals("video ngắn")) {
        hasLabel = true;
      }
      CharSequence className = node.getClassName();
      if (className != null && className.toString().contains("ViewPager")) {
        Rect pager = new Rect();
        node.getBoundsInScreen(pager);
        if (rootBounds.isEmpty()
            || (pager.width() >= rootBounds.width() / 2 && pager.height() >= rootBounds.height() / 2)) {
          hasLargePager = true;
        }
      }
      if (hasLabel && hasLargePager) return true;
    }
    return false;
  }

  private static AccessibilityNodeInfo findClickableByIdSuffix(
      AccessibilityNodeInfo root, String idSuffix) {
    for (AccessibilityNodeInfo node : visibleNodes(root)) {
      String viewId = node.getViewIdResourceName();
      if (viewId != null && viewId.endsWith(idSuffix) && isClickableOrAncestor(node)) {
        return node;
      }
    }
    return null;
  }

  private static boolean isClickableOrAncestor(AccessibilityNodeInfo node) {
    AccessibilityNodeInfo cur = node;
    for (int depth = 0; cur != null && depth < 4; depth++) {
      if (cur.isClickable() && cur.isEnabled()) return true;
      cur = cur.getParent();
    }
    return false;
  }

  private static boolean isDialogContext(AccessibilityNodeInfo root) {
    if (findClickableByIdSuffix(root, ":id/button1") != null
        && findClickableByIdSuffix(root, ":id/button2") != null) {
      return true;
    }
    return findMatch(root, Arrays.asList(
        new Rule("OK", "exact", "", false, true),
        new Rule("Đồng ý", "exact", "", false, true),
        new Rule("Có", "exact", "", false, true),
        new Rule("Yes", "exact", "", false, true),
        new Rule("Xác nhận", "exact", "", false, true),
        new Rule("Cho phép", "exact", "", false, true),
        new Rule("Allow", "exact", "", false, true),
        new Rule("Trong khi dùng ứng dụng", "exact", "", false, true),
        new Rule("Chỉ lần này", "exact", "", false, true),
        new Rule("While using the app", "exact", "", false, true),
        new Rule("Only this time", "exact", "", false, true))) != null
        && findMatch(root, Arrays.asList(
            new Rule("Hủy", "exact", "", false, true),
            new Rule("Huỷ", "exact", "", false, true),
            new Rule("Cancel", "exact", "", false, true),
            new Rule("Không", "exact", "", false, true),
            new Rule("No", "exact", "", false, true),
            new Rule("Không cho phép", "exact", "", false, true),
            new Rule("Từ chối", "exact", "", false, true),
            new Rule("Don't allow", "exact", "", false, true),
            new Rule("Deny", "exact", "", false, true))) != null;
  }

  public static void perform(TalkBackService service, boolean down) {
    cancel();
    String packageName = currentPackage(service);
    if (packageName.isEmpty()) {
      say(service, service.getString(R.string.smart_context_no_match));
      return;
    }
    boolean nearestSliderEnabled = isNearestSliderEnabled(service);
    boolean builtin = false;
    for (String name : BUILTINS) builtin |= isBuiltinEnabled(service, name);
    List<Rule> rules = getEffectiveRules(service, packageName, down);
    if (!builtin && !nearestSliderEnabled && rules.isEmpty()) {
      say(service, service.getString(R.string.smart_context_not_configured));
      return;
    }
    Search search = new Search(service, packageName, down, rules);
    activeSearch = search;
    search.step();
  }

  public static void readCurrentApplication(TalkBackService service) {
    String packageName = currentPackage(service);
    List<Rule> up = enabledAppRules(service, packageName, false);
    List<Rule> down = enabledAppRules(service, packageName, true);
    if (packageName.isEmpty() || (up.isEmpty() && down.isEmpty())) {
      say(service, service.getString(R.string.smart_context_no_app_rules));
      return;
    }
    StringBuilder message = new StringBuilder(service.getString(R.string.smart_context_app_rules_title));
    appendDirection(service, message, up, false);
    appendDirection(service, message, down, true);
    say(service, message.toString());
  }

  private static List<Rule> enabledAppRules(Context context, String packageName, boolean down) {
    if (packageName.isEmpty() || !MODE_OWN.equals(getMode(context, packageName, down))) {
      return Collections.emptyList();
    }
    List<Rule> enabled = new ArrayList<>();
    for (Rule rule : getRules(context, packageName, down)) {
      if (rule.enabled) enabled.add(rule);
    }
    return enabled;
  }

  private static void appendDirection(TalkBackService service, StringBuilder result, List<Rule> rules, boolean down) {
    if (rules.isEmpty()) return;
    result.append(". ").append(service.getString(down ? R.string.smart_context_down : R.string.smart_context_up)).append(": ");
    for (int i = 0; i < rules.size(); i++) {
      if (i > 0) result.append(", ");
      result.append(rules.get(i).text);
    }
  }

  private static void say(TalkBackService service, String message) {
    if (service.getSpeechController() != null) {
      service.getSpeechController().speak(message, Performance.EVENT_ID_UNTRACKED,
          SpeechController.SpeakOptions.create()
              .setQueueMode(SpeechController.QUEUE_MODE_QUEUE)
              .setFlags(FeedbackItem.FLAG_NO_HISTORY | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL));
    }
  }

  private static final class Candidate {
    final AccessibilityNodeInfo node;
    final long distance;
    final int order;
    final String action;
    final boolean clickable;
    Candidate(AccessibilityNodeInfo node, long distance, int order) {
      this(node, distance, order, Rule.ACTION_CLICK, true);
    }
    Candidate(AccessibilityNodeInfo node, long distance, int order, String action, boolean clickable) {
      this.node = node;
      this.distance = distance;
      this.order = order;
      this.action = action;
      this.clickable = clickable;
    }
  }

  private static List<AccessibilityNodeInfo> visibleNodes(AccessibilityNodeInfo root) {
    List<AccessibilityNodeInfo> nodes = new ArrayList<>();
    ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
    stack.addFirst(root);
    int count = 0;
    while (!stack.isEmpty() && count++ < 2500) {
      AccessibilityNodeInfo node = stack.removeFirst();
      if (!node.isVisibleToUser()) continue;
      nodes.add(node);
      for (int i = node.getChildCount() - 1; i >= 0; i--) {
        AccessibilityNodeInfo child = node.getChild(i);
        if (child != null) stack.addFirst(child);
      }
    }
    return nodes;
  }


  /** Finds the adjustable slider closest to accessibility focus on the current visible screen. */
  static AccessibilityNodeInfo findNearestSlider(AccessibilityNodeInfo root) {
    if (root == null) return null;
    AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
    Rect focusBounds = new Rect();
    if (focus != null) focus.getBoundsInScreen(focusBounds);
    Candidate best = null;
    int order = 0;
    for (AccessibilityNodeInfo node : visibleNodes(root)) {
      if (!isAdjustableSlider(node)) {
        order++;
        continue;
      }
      Rect bounds = new Rect();
      node.getBoundsInScreen(bounds);
      if (bounds.isEmpty()) {
        order++;
        continue;
      }
      long proximity = focusBounds.isEmpty() ? 0 : distance(bounds, focusBounds);
      if (best == null || proximity < best.distance) {
        best = new Candidate(node, proximity, order);
      }
      order++;
    }
    return best == null ? null : best.node;
  }

  /** A progress indicator is not a slider unless accessibility reports adjustment actions. */
  static boolean isAdjustableSlider(AccessibilityNodeInfo node) {
    if (node == null || !node.isVisibleToUser() || !node.isEnabled()) return false;
    CharSequence className = node.getClassName();
    String type = className == null ? "" : className.toString();
    boolean sliderType = type.contains("SeekBar") || type.contains("Slider")
        || type.contains("RatingBar");
    if (!sliderType && node.getRangeInfo() == null) return false;
    return hasAction(node, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        || hasAction(node, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        || hasAction(node,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId());
  }

  private static boolean hasAction(AccessibilityNodeInfo node, int id) {
    for (AccessibilityNodeInfo.AccessibilityAction action : node.getActionList()) {
      if (action.getId() == id) return true;
    }
    return false;
  }

  /**
   * Uses the same reading-control up/down gestures to change the nearest visible slider.
   * Focusing it first makes subsequent adjustments continue to target that very slider.
   */
  private static boolean adjustNearestSlider(
      TalkBackService service, AccessibilityNodeInfo root, boolean increase) {
    AccessibilityNodeInfo target = findNearestSlider(root);
    if (target == null) return false;
    if (!target.isAccessibilityFocused()) {
      target.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS);
    }
    int scroll = increase
        ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
    int stepPercent = sliderStepPercent(service);
    boolean adjusted = stepPercent != 5
        ? setSliderProgress(target, increase, stepPercent)
        : (hasAction(target, scroll) && target.performAction(scroll));
    if (!adjusted) adjusted = setSliderProgress(target, increase, stepPercent);
    if (!adjusted) adjusted = hasAction(target, scroll) && target.performAction(scroll);
    // Even at an end stop, report its current value instead of invoking another action.
    if (sliderAnnounceRunnable != null) {
      MAIN.removeCallbacks(sliderAnnounceRunnable);
    }
    long adjustedAt = android.os.SystemClock.uptimeMillis();
    sliderAnnounceRunnable = () -> {
      sliderAnnounceRunnable = null;
      if (!service.getFeedSpeech().superseded(target, adjustedAt)) {
        announceSliderValue(service, target);
      }
    };
    MAIN.postDelayed(sliderAnnounceRunnable, adjusted ? 130 : 30);
    return true;
  }

  private static int sliderStepPercent(Context context) {
    try {
      int value = Integer.parseInt(prefs(context).getString(PREF_SLIDER_STEP, "5"));
      return value > 0 && value <= 50 ? value : 5;
    } catch (NumberFormatException ignored) {
      return 5;
    }
  }

  /** Some Material sliders expose SET_PROGRESS rather than forward/backward actions. */
  private static boolean setSliderProgress(
      AccessibilityNodeInfo target, boolean increase, int stepPercent) {
    if (!hasAction(target,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId())) return false;
    AccessibilityNodeInfo.RangeInfo range = target.getRangeInfo();
    if (range == null) return false;
    float minimum = range.getMin();
    float maximum = range.getMax();
    if (!(maximum > minimum)) return false;
    float span = maximum - minimum;
    float divisor = 100f / stepPercent;
    float step = range.getType() == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT
        ? Math.max(1f, Math.round(span / divisor)) : span / divisor;
    float desired = Math.max(minimum,
        Math.min(maximum, range.getCurrent() + (increase ? step : -step)));
    if (desired == range.getCurrent()) return false;
    Bundle arguments = new Bundle();
    arguments.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, desired);
    return target.performAction(
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), arguments);
  }

  /** Reads the refreshed value, not the value cached before the adjustment gesture. */
  private static void announceSliderValue(TalkBackService service, AccessibilityNodeInfo target) {
    AccessibilityNodeInfo activeRoot = service.getRootInActiveWindow();
    AccessibilityNodeInfo node = target.refresh() ? target
        : activeRoot == null ? null
            : activeRoot.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
    String value = sliderValue(node);
    String message = value.isEmpty()
        ? service.getString(R.string.smart_context_slider_value_unknown)
        : service.getString(R.string.smart_context_slider_value, value);
    if (service.getSpeechController() != null) {
      service.getSpeechController().speak(message, Performance.EVENT_ID_UNTRACKED,
          SpeechController.SpeakOptions.create()
              .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
              .setFlags(FeedbackItem.FLAG_NO_HISTORY | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL));
    }
  }

  static String sliderValue(AccessibilityNodeInfo node) {
    if (node == null) return "";
    if (android.os.Build.VERSION.SDK_INT >= 30
        && !TextUtils.isEmpty(node.getStateDescription())) {
      return node.getStateDescription().toString();
    }
    AccessibilityNodeInfo.RangeInfo range = node.getRangeInfo();
    if (range != null) {
      String number = BigDecimal.valueOf(range.getCurrent())
          .setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
      return range.getType() == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT
          ? number + "%" : number;
    }
    if (!TextUtils.isEmpty(node.getText())) return node.getText().toString();
    return asText(node.getContentDescription());
  }

  private static Candidate findMatch(AccessibilityNodeInfo root, List<Rule> rules) {
    AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
    Rect focusBounds = new Rect();
    if (focus != null) focus.getBoundsInScreen(focusBounds);
    List<Candidate> choices = new ArrayList<>();
    int order = 0;
    for (AccessibilityNodeInfo node : visibleNodes(root)) {
      if (!node.isEnabled() || node.isEditable() || node.isPassword()) {
        order++;
        continue;
      }
      Rule matchedRule = null;
      for (Rule rule : rules) {
        if (rule.clickableOnly && !isNodeOrAncestorClickable(node)) continue;
        boolean hits;
        if ("id".equals(rule.match)) {
          hits = rule.matches(node.getViewIdResourceName());
        } else {
          hits = rule.matches(asText(node.getText()))
              || rule.matches(asText(node.getContentDescription()))
              || (android.os.Build.VERSION.SDK_INT >= 28
                  && rule.matches(asText(node.getTooltipText())));
        }
        if (hits) {
          matchedRule = rule;
          break;
        }
      }
      if (matchedRule != null) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (!bounds.isEmpty()) {
          long distance = focusBounds.isEmpty() ? 0 : distance(bounds, focusBounds);
          choices.add(
              new Candidate(
                  node, distance, order, matchedRule.action, isNodeOrAncestorClickable(node)));
        }
      }
      order++;
    }
    if (choices.isEmpty()) return null;
    choices.sort(
        Comparator.comparingInt((Candidate c) ->
                Rule.ACTION_FOCUS.equals(c.action) || c.clickable ? 0 : 1)
            .thenComparingLong(c -> c.distance)
            .thenComparingInt(c -> c.order));
    return choices.get(0);
  }

  static boolean isCallUiPackage(String packageName) {
    if (packageName == null) return false;
    String normalized = packageName.toLowerCase(Locale.ROOT);
    return normalized.contains("incallui")
        || normalized.contains("dialer")
        || normalized.equals("com.android.phone");
  }

  static boolean isVoipCallPackage(String packageName) {
    if (packageName == null) return false;
    String normalized = packageName.toLowerCase(Locale.ROOT);
    return normalized.equals("com.zing.zalo")
        || normalized.equals("com.facebook.orca")
        || normalized.equals("org.telegram.messenger")
        || normalized.equals("com.whatsapp");
  }

  private static boolean isCallScreen(String packageName, AccessibilityNodeInfo root) {
    if (isCallUiPackage(packageName)) return true;
    if (!isVoipCallPackage(packageName) || root == null) return false;
    boolean hasIncomingPair = findBuiltinMatch(root, CALL_ANSWER) != null
        && findBuiltinMatch(root, CALL_DECLINE) != null;
    boolean hasActiveControls = findBuiltinMatch(root, CALL_END) != null
        && (findBuiltinMatch(root, CALL_MUTE) != null
            || findBuiltinMatch(root, CALL_SPEAKER) != null);
    return hasIncomingPair || hasActiveControls;
  }

  private static boolean isMeridianRadioActive(Context context) {
    if (context == null) return false;
    try {
      if (!PluginManager.isInstalled(context, "meridian_radio")) return false;
      return context.getSharedPreferences("RadioAppPrefs", Context.MODE_PRIVATE)
          .getBoolean("radio_session_active", false);
    } catch (Throwable ignored) {
      return false;
    }
  }

  private static boolean toggleMeridianRadio(TalkBackService service) {
    if (!isMeridianRadioActive(service)) return false;
    try {
      return PluginHostBridge.executePluginCommand(service, "meridian_radio", "play_pause");
    } catch (Throwable ignored) {
      return false;
    }
  }

  private static boolean isMediaSeekContext(TalkBackService service, AccessibilityNodeInfo root) {
    if (findBuiltinMatch(root, MEDIA_LABELS) != null) return true;
    AudioManager audioManager = service.getSystemService(AudioManager.class);
    return audioManager != null && audioManager.isMusicActive();
  }

  private static boolean isNodeOrAncestorClickable(AccessibilityNodeInfo node) {
    AccessibilityNodeInfo current = node;
    for (int depth = 0; current != null && depth < 12; depth++) {
      if (current.isEnabled()
          && (current.isClickable() || hasAction(current, AccessibilityNodeInfo.ACTION_CLICK))) {
        return true;
      }
      current = current.getParent();
    }
    return false;
  }

  private static Candidate findClickableBuiltinMatch(AccessibilityNodeInfo root, String[] names) {
    AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
    Rect focusBounds = new Rect();
    if (focus != null) focus.getBoundsInScreen(focusBounds);
    List<Candidate> choices = new ArrayList<>();
    int order = 0;
    for (AccessibilityNodeInfo node : visibleNodes(root)) {
      if (!node.isEnabled() || node.isEditable() || node.isPassword()
          || !isNodeOrAncestorClickable(node)) {
        order++;
        continue;
      }
      for (String name : names) {
        if (!matchesBuiltinLabel(asText(node.getText()), name)
            && !matchesBuiltinLabel(asText(node.getContentDescription()), name)
            && (android.os.Build.VERSION.SDK_INT < 28
                || !matchesBuiltinLabel(asText(node.getTooltipText()), name))) continue;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (!bounds.isEmpty()) {
          long distance = focusBounds.isEmpty() ? 0 : distance(bounds, focusBounds);
          choices.add(new Candidate(node, distance, order));
        }
        break;
      }
      order++;
    }
    if (choices.isEmpty()) return null;
    choices.sort(Comparator.comparingLong((Candidate c) -> c.distance).thenComparingInt(c -> c.order));
    return choices.get(0);
  }

  static boolean matchesBuiltinLabel(String candidate, String target) {
    if (candidate == null || target == null || target.isEmpty()) return false;
    String text = candidate.toLowerCase(Locale.ROOT);
    String match = target.toLowerCase(Locale.ROOT);
    int index = text.indexOf(match);
    while (index >= 0) {
      int end = index + match.length();
      boolean startsAtBoundary = index == 0 || !Character.isLetterOrDigit(text.charAt(index - 1));
      boolean endsAtBoundary = end == text.length() || !Character.isLetterOrDigit(text.charAt(end));
      if (startsAtBoundary && endsAtBoundary) return true;
      index = text.indexOf(match, index + 1);
    }
    return false;
  }

  private static Candidate findBuiltinMatch(AccessibilityNodeInfo root, String[] names) {
    AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
    Rect focusBounds = new Rect();
    if (focus != null) focus.getBoundsInScreen(focusBounds);
    List<Candidate> choices = new ArrayList<>();
    int order = 0;
    for (AccessibilityNodeInfo node : visibleNodes(root)) {
      if (!node.isEnabled() || node.isEditable() || node.isPassword()) {
        order++;
        continue;
      }
      for (String name : names) {
        if (!matchesBuiltinLabel(asText(node.getText()), name)
            && !matchesBuiltinLabel(asText(node.getContentDescription()), name)
            && (android.os.Build.VERSION.SDK_INT < 28
                || !matchesBuiltinLabel(asText(node.getTooltipText()), name))) continue;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (!bounds.isEmpty()) {
          long distance = focusBounds.isEmpty() ? 0 : distance(bounds, focusBounds);
          choices.add(new Candidate(node, distance, order));
        }
        break;
      }
      order++;
    }
    if (choices.isEmpty()) return null;
    choices.sort(Comparator.comparingLong((Candidate c) -> c.distance).thenComparingInt(c -> c.order));
    return choices.get(0);
  }

  private static String asText(CharSequence text) {
    return text == null ? "" : text.toString();
  }

  private static long distance(Rect a, Rect b) {
    long dx = (long) a.centerX() - b.centerX();
    long dy = (long) a.centerY() - b.centerY();
    return dx * dx + dy * dy;
  }

  private static boolean activate(TalkBackService service, AccessibilityNodeInfo target) {
    AccessibilityNodeInfo current = target;
    for (int depth = 0; current != null && depth < 12; depth++) {
      if (current.isEnabled()
          && (current.isClickable() || hasAction(current, AccessibilityNodeInfo.ACTION_CLICK))
          && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
      current = current.getParent();
    }
    Rect rect = new Rect();
    target.getBoundsInScreen(rect);
    if (rect.isEmpty()) return false;
    Path path = new Path();
    path.moveTo(rect.centerX(), rect.centerY());
    GestureDescription description = new GestureDescription.Builder()
        .addStroke(new GestureDescription.StrokeDescription(path, 0, 75)).build();
    return service.dispatchGesture(description, null, MAIN);
  }

  private static AccessibilityNodeInfo scroller(AccessibilityNodeInfo root) {
    AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
    for (AccessibilityNodeInfo node = focus; node != null; node = node.getParent()) {
      if (node.isScrollable()) return node;
    }
    AccessibilityNodeInfo best = null;
    long area = -1;
    for (AccessibilityNodeInfo node : visibleNodes(root)) {
      if (!node.isScrollable()) continue;
      Rect rect = new Rect();
      node.getBoundsInScreen(rect);
      long candidate = (long) rect.width() * rect.height();
      if (candidate > area) {
        area = candidate;
        best = node;
      }
    }
    return best;
  }

  private static boolean scroll(AccessibilityNodeInfo root, boolean forward) {
    AccessibilityNodeInfo node = scroller(root);
    return node != null && node.performAction(
        forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
  }

  private static String visibleSignature(AccessibilityNodeInfo root) {
    StringBuilder signature = new StringBuilder();
    int count = 0;
    for (AccessibilityNodeInfo node : visibleNodes(root)) {
      CharSequence text = !TextUtils.isEmpty(node.getText())
          ? node.getText() : node.getContentDescription();
      if (!TextUtils.isEmpty(text)) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        signature.append(text).append(bounds.top).append(';');
        if (++count >= 35) break;
      }
    }
    return signature.toString();
  }

  private static final class Search {
    final TalkBackService service;
    final String packageName;
    final boolean down;
    final List<Rule> rules;
    final List<Rule> scrollableRules;
    final int limit;
    boolean cancelled;
    boolean backwards;
    boolean restoring;
    int scrollCount;
    int displacement;
    int restoreSteps;
    int unchanged;
    String lastSignature = "";

    Search(TalkBackService service, String packageName, boolean down, List<Rule> rules) {
      this.service = service;
      this.packageName = packageName;
      this.down = down;
      this.rules = rules;
      int requested = 20;
      try { requested = Integer.parseInt(prefs(service).getString(PREF_MAX_SCROLL, "20")); }
      catch (NumberFormatException ignored) {}
      boolean globalScrollEnabled = requested != 0;
      List<Rule> scrollable = new ArrayList<>();
      for (Rule rule : rules) {
        if (rule.allowsScroll(globalScrollEnabled)) scrollable.add(rule);
      }
      this.scrollableRules = scrollable;
      if (requested == 0 && !scrollable.isEmpty()) {
        limit = 20;
      } else {
        limit = requested < 0 ? Integer.MAX_VALUE : requested;
      }
    }

    void step() {
      if (cancelled || activeSearch != this) return;
      AccessibilityNodeInfo root = service.getRootInActiveWindow();
      if (root == null || root.getPackageName() == null
          || !packageName.contentEquals(root.getPackageName())) {
        cancel();
        return;
      }
      if (restoring) {
        if (displacement == 0 || restoreSteps++ >= Math.max(50, scrollCount + 5)) {
          finishFailure();
          return;
        }
        boolean forward = displacement < 0;
        if (!scroll(root, forward)) {
          finishFailure();
          return;
        }
        displacement += forward ? 1 : -1;
        MAIN.postDelayed(this::step, 180);
        return;
      }
      if (scrollCount == 0 && performByPriority(root)) {
        activeSearch = null;
        return;
      }
      if (scrollCount > 0) {
        Candidate match = findMatch(root, scrollableRules);
        if (match != null && executeRuleCandidate(service, match)) {
          activeSearch = null;
          return;
        }
      }
      if (scrollableRules.isEmpty() || scrollCount >= limit) {
        beginRestore();
        return;
      }
      if (!backwards && limit > 1 && scrollCount >= (limit + 1) / 2) {
        backwards = true;
        unchanged = 0;
        lastSignature = "";
      }
      String signature = visibleSignature(root);
      unchanged = signature.equals(lastSignature) ? unchanged + 1 : 0;
      lastSignature = signature;
      if (unchanged >= 2) {
        if (!backwards) {
          backwards = true;
          unchanged = 0;
          lastSignature = "";
        } else {
          beginRestore();
          return;
        }
      }
      boolean forward = !backwards;
      if (!scroll(root, forward)) {
        if (!backwards) {
          backwards = true;
          unchanged = 0;
          lastSignature = "";
          MAIN.post(this::step);
        } else {
          beginRestore();
        }
        return;
      }
      scrollCount++;
      displacement += forward ? 1 : -1;
      MAIN.postDelayed(this::step, 180);
    }

    boolean performByPriority(AccessibilityNodeInfo root) {
      List<String> items = enabledPriorities(service);
      int textIndex = items.indexOf(ITEM_TEXT_RULES);
      for (int i = 0; i < items.size(); i++) {
        String name = items.get(i);
        if (ITEM_ELEMENT_CONTROLS.equals(name)) continue;
        if (ITEM_NEAREST_SLIDER.equals(name)) {
          boolean increase = NavigationMode.isModeTwo(service) ? down : !down;
          if (adjustNearestSlider(service, root, increase)) return true;
          continue;
        }
        if (ITEM_TEXT_RULES.equals(name)) {
          Candidate match = findMatch(root, rules);
          if (match != null && executeRuleCandidate(service, match)) return true;
          continue;
        }
        // Do not fall back to unrelated media actions from an unmatched text rule placed above media.
        if (("media".equals(name) || "media_seek".equals(name))
            && !rules.isEmpty() && textIndex >= 0 && textIndex < i) {
          continue;
        }
        if (performSingleBuiltin(root, name)) return true;
      }
      return false;
    }

    boolean performSingleBuiltin(AccessibilityNodeInfo root, String name) {
      if ("dialog".equals(name) && isDialog(root)) {
        AccessibilityNodeInfo techButton =
            findClickableByIdSuffix(root, down ? ":id/button2" : ":id/button1");
        if (techButton != null && activate(service, techButton)) return true;
        if (activateByNames(root, down
            ? new String[]{"Hủy", "Huỷ", "Cancel", "Không", "No", "Không cho phép", "Từ chối", "Don't allow", "Deny"}
            : new String[]{"Đồng ý", "OK", "Có", "Yes", "Xác nhận", "Cho phép", "Allow", "Trong khi dùng ứng dụng", "Chỉ lần này", "While using the app", "Only this time"})) return true;
      }
      if ("call_incoming".equals(name)) {
        boolean incomingUi = isCallScreen(packageName, root)
            && (findBuiltinMatch(root, CALL_ANSWER) != null
                || findBuiltinMatch(root, CALL_DECLINE) != null);
        if ((phoneState() == TelephonyManager.CALL_STATE_RINGING || incomingUi)
            && activateByNames(root, down ? CALL_DECLINE : CALL_ANSWER)) {
          return true;
        }
      }
      if ("call_speaker".equals(name) && !down) {
        boolean activeUi = isCallScreen(packageName, root)
            && findBuiltinMatch(root, CALL_SPEAKER) != null;
        if ((phoneState() == TelephonyManager.CALL_STATE_OFFHOOK || activeUi)
            && activateByNames(root, CALL_SPEAKER)) return true;
      }
      if ("call_active".equals(name)) {
        boolean activeUi = isCallScreen(packageName, root)
            && (findBuiltinMatch(root, CALL_END) != null
                || findBuiltinMatch(root, CALL_MUTE) != null);
        if ((phoneState() == TelephonyManager.CALL_STATE_OFFHOOK || activeUi)
            && activateByNames(root, down ? CALL_END : CALL_MUTE)) {
          return true;
        }
      }
      if ("short_video".equals(name) && isShortVideo(root)
          && (swipeOrPageVideo(service, root, !down) || scroll(root, !down))) return true;
      if ("popup_dismiss".equals(name)) {
        Candidate popup = findClickableBuiltinMatch(root, POPUP_DISMISS);
        if (popup != null && activate(service, popup.node)) return true;
      }
      if ("media_seek".equals(name) && isMediaSeekContext(service, root)
          && MediaSeek.seek(service, !down)) return true;
      if ("media".equals(name) && (activateByNames(root, MEDIA_LABELS) || toggleMeridianRadio(service))) return true;
      return false;
    }

    boolean performBuiltins(AccessibilityNodeInfo root, boolean essentialOnly) {
      for (String name : priorities(service)) {
        if (!isBuiltinEnabled(service, name)) continue;
        if (essentialOnly && !("dialog".equals(name) || "call_incoming".equals(name)
            || "call_speaker".equals(name) || "call_active".equals(name)
            || "short_video".equals(name))) continue;
        if ("dialog".equals(name) && isDialog(root)) {
          AccessibilityNodeInfo techButton =
              findClickableByIdSuffix(root, down ? ":id/button2" : ":id/button1");
          if (techButton != null && activate(service, techButton)) return true;
          if (activateByNames(root, down
              ? new String[]{"Hủy", "Huỷ", "Cancel", "Không", "No"}
              : new String[]{"Đồng ý", "OK", "Có", "Yes", "Xác nhận"})) return true;
        }
        if ("call_incoming".equals(name)) {
          boolean incomingUi = isCallUiPackage(packageName)
              && (findBuiltinMatch(root, CALL_ANSWER) != null
                  || findBuiltinMatch(root, CALL_DECLINE) != null);
          if ((phoneState() == TelephonyManager.CALL_STATE_RINGING || incomingUi)
              && activateByNames(root, down ? CALL_DECLINE : CALL_ANSWER)) {
            return true;
          }
        }
        if ("call_speaker".equals(name) && !down) {
          boolean activeUi = isCallUiPackage(packageName)
              && findBuiltinMatch(root, CALL_SPEAKER) != null;
          if ((phoneState() == TelephonyManager.CALL_STATE_OFFHOOK || activeUi)
              && activateByNames(root, CALL_SPEAKER)) return true;
        }
        if ("call_active".equals(name)) {
          boolean activeUi = isCallUiPackage(packageName)
              && (findBuiltinMatch(root, CALL_END) != null
                  || findBuiltinMatch(root, CALL_MUTE) != null);
          if ((phoneState() == TelephonyManager.CALL_STATE_OFFHOOK || activeUi)
              && activateByNames(root, down ? CALL_END : CALL_MUTE)) {
            return true;
          }
        }
        if ("short_video".equals(name) && isShortVideo(root)
            && (swipeOrPageVideo(service, root, !down) || scroll(root, !down))) return true;
        if ("media".equals(name) && (activateByNames(root, MEDIA_LABELS) || toggleMeridianRadio(service))) return true;
      }
      return false;
    }

    static boolean swipeOrPageVideo(TalkBackService service, AccessibilityNodeInfo root, boolean next) {
      List<AccessibilityNodeInfo> nodes = visibleNodes(root);
      return pageVideo(root, next, nodes) || swipeVideo(service, root, next, nodes);
    }

    static boolean pageVideo(AccessibilityNodeInfo root, boolean next) {
      return pageVideo(root, next, visibleNodes(root));
    }

    static boolean pageVideo(AccessibilityNodeInfo root, boolean next, List<AccessibilityNodeInfo> nodes) {
      int pageAction = 0;
      if (android.os.Build.VERSION.SDK_INT >= 29) {
        pageAction = next
            ? AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN.getId()
            : AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP.getId();
      }
      int scrollAction = next
          ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
          : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
      Rect rootBounds = new Rect();
      root.getBoundsInScreen(rootBounds);
      for (AccessibilityNodeInfo node : nodes) {
        CharSequence className = node.getClassName();
        if (className == null || !className.toString().contains("ViewPager")) continue;
        Rect pager = new Rect();
        node.getBoundsInScreen(pager);
        if (!rootBounds.isEmpty()
            && (pager.width() < rootBounds.width() / 2 || pager.height() < rootBounds.height() / 2)) {
          continue;
        }
        if (pageAction != 0 && runIfSupported(node, pageAction)) return true;
        if (runIfSupported(node, scrollAction)) return true;
      }
      return false;
    }

    static boolean runIfSupported(AccessibilityNodeInfo node, int action) {
      for (AccessibilityNodeInfo.AccessibilityAction available : node.getActionList()) {
        if (available.getId() == action && node.performAction(action)) return true;
      }
      return false;
    }

    static boolean swipeVideo(TalkBackService service, AccessibilityNodeInfo root, boolean next) {
      return swipeVideo(service, root, next, visibleNodes(root));
    }

    static boolean swipeVideo(
        TalkBackService service,
        AccessibilityNodeInfo root,
        boolean next,
        List<AccessibilityNodeInfo> nodes) {
      Rect bounds = new Rect();
      root.getBoundsInScreen(bounds);
      for (AccessibilityNodeInfo node : nodes) {
        CharSequence className = node.getClassName();
        if (className == null || !className.toString().contains("ViewPager")) continue;
        Rect pager = new Rect();
        node.getBoundsInScreen(pager);
        if (pager.width() >= bounds.width() / 2 && pager.height() >= bounds.height() / 2) {
          bounds.set(pager);
          break;
        }
      }
      if (bounds.height() < 240 || bounds.width() < 160) {
        bounds.set(0, 0, service.getResources().getDisplayMetrics().widthPixels,
            service.getResources().getDisplayMetrics().heightPixels);
      }
      float start = bounds.top + bounds.height() * (next ? 0.78f : 0.22f);
      float end = bounds.top + bounds.height() * (next ? 0.22f : 0.78f);
      GestureDescription.Builder builder = new GestureDescription.Builder();
      for (float fraction : new float[]{0.42f, 0.58f}) {
        float x = bounds.left + bounds.width() * fraction;
        Path path = new Path();
        path.moveTo(x, start);
        path.lineTo(x, end);
        builder.addStroke(new GestureDescription.StrokeDescription(path, 0, 150));
      }
      boolean dispatched = service.dispatchGesture(builder.build(), new AccessibilityService.GestureResultCallback() {
        @Override
        public void onCompleted(GestureDescription description) {
          Log.d(LOG_TAG, "Video swipe gesture completed");
        }

        @Override
        public void onCancelled(GestureDescription description) {
          Log.w(LOG_TAG, "Video swipe gesture cancelled");
        }
      }, MAIN);
      Log.d(LOG_TAG, "Video swipe submitted=" + dispatched + " next=" + next);
      return dispatched;
    }

    int phoneState() {
      try {
        TelephonyManager manager = service.getSystemService(TelephonyManager.class);
        return manager == null ? TelephonyManager.CALL_STATE_IDLE : manager.getCallState();
      } catch (SecurityException ignored) {
        return TelephonyManager.CALL_STATE_IDLE;
      }
    }

    boolean isDialog(AccessibilityNodeInfo root) {
      return isDialogContext(root);
    }

    boolean isShortVideo(AccessibilityNodeInfo root) {
      return isShortVideoContext(packageName, root);
    }

    boolean activateByNames(AccessibilityNodeInfo root, String[] names) {
      Candidate match = findBuiltinMatch(root, names);
      boolean clicked = match != null && activate(service, match.node);
      Log.d(LOG_TAG, "Built-in target found=" + (match != null) + " activated=" + clicked);
      return clicked;
    }

    void beginRestore() {
      restoring = true;
      MAIN.post(this::step);
    }

    private static boolean executeRuleCandidate(TalkBackService service, Candidate candidate) {
      AccessibilityNodeInfo target = candidate.node;
      boolean executed = switch (candidate.action) {
        case Rule.ACTION_FOCUS -> target.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS);
        case Rule.ACTION_LONG_CLICK -> longActivate(target);
        default -> activate(service, target);
      };
      if (executed && prefs(service).getBoolean(PREF_SPEAK_ACTION, false)) {
        String label = !TextUtils.isEmpty(target.getText())
            ? target.getText().toString() : asText(target.getContentDescription());
        if (!label.isEmpty()) say(service, label);
      }
      return executed;
    }

    private static boolean longActivate(AccessibilityNodeInfo target) {
      AccessibilityNodeInfo current = target;
      for (int depth = 0; current != null && depth < 12; depth++) {
        if (current.isEnabled() && current.isLongClickable()
            && current.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true;
        current = current.getParent();
      }
      return target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK);
    }

    void finishFailure() {
      if (activeSearch != this || cancelled) return;
      activeSearch = null;
      say(service, service.getString(R.string.smart_context_no_match));
    }
  }
}
