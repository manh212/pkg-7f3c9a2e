package com.google.android.accessibility.talkback.gesture;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.android.accessibility.talkback.gesture.SmartContextGestures.Rule;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.Collections;
import org.robolectric.Robolectric;
import org.robolectric.Shadows;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class SmartContextGesturesTest {
  @Test
  public void exactMatchingIgnoresCaseButPreservesVietnameseAccents() {
    Rule rule = new Rule("Chương tiếp theo", "exact", "", false, true);
    assertTrue(rule.matches("CHƯƠNG TIẾP THEO"));
    assertFalse(rule.matches("Chuong tiep theo"));
    assertFalse(rule.matches("Đọc chương tiếp theo"));
  }

  @Test
  public void caseSensitiveMatchingRequiresSameCase() {
    Rule rule = new Rule("Next", "exact", "", true, true);
    assertTrue(rule.matches("Next"));
    assertFalse(rule.matches("NEXT"));
  }

  @Test
  public void flexibleMatchingSupportsContainsStartsAndEnds() {
    assertTrue(new Rule("tiếp theo", "contains", "", false, true)
        .matches("Đọc chương tiếp theo"));
    assertTrue(new Rule("Chương", "starts", "", false, true)
        .matches("Chương tiếp theo"));
    assertTrue(new Rule("tiếp theo", "ends", "", false, true)
        .matches("Chương tiếp theo"));
  }

  @Test
  public void relativeMatchingUsesSecondPhrase() {
    assertTrue(new Rule("Chương", "before", "tiếp theo", false, true)
        .matches("Đọc chương tiếp theo"));
    assertTrue(new Rule("tiếp theo", "after", "Chương", false, true)
        .matches("Đọc chương tiếp theo"));
    assertFalse(new Rule("Chương", "before", "tiếp theo", false, true)
        .matches("Đọc tiếp theo chương"));
  }

  @Test
  public void prefixSuffixModesRequireOtherText() {
    assertTrue(new Rule("tiếp theo", "prefix", "", false, true)
        .matches("Chương tiếp theo"));
    assertTrue(new Rule("Chương", "suffix", "", false, true)
        .matches("Chương tiếp theo"));
    assertFalse(new Rule("Chương", "prefix", "", false, true).matches("Chương"));
    assertFalse(new Rule("Chương", "suffix", "", false, true).matches("Chương"));
  }

  @Test
  public void disabledRulesNeverMatch() {
    assertFalse(new Rule("Next", "exact", "", false, false).matches("Next"));
  }
  @Test
  public void inCallButtonsMatchLabelsWithStateDescriptions() {
    assertTrue(SmartContextGestures.matchesBuiltinLabel(
        "tắt, Tắt tiếng, Nút chuyển", "Tắt tiếng"));
    assertTrue(SmartContextGestures.matchesBuiltinLabel(
        "tắt, Kết thúc, Nút chuyển", "Kết thúc"));
    assertTrue(SmartContextGestures.matchesBuiltinLabel(
        "End call, button", "End call"));
  }

  @Test
  public void builtinLabelsRequireWordBoundaries() {
    assertTrue(SmartContextGestures.matchesBuiltinLabel("OK, Nút", "OK"));
    assertFalse(SmartContextGestures.matchesBuiltinLabel("notification", "No"));
    assertFalse(SmartContextGestures.matchesBuiltinLabel("Muted", "Mute"));
    assertFalse(SmartContextGestures.matchesBuiltinLabel("Unmute", "Mute"));
  }

  @Test
  public void callScreenIdentificationAcceptsInCallUiButNotOrdinaryApplications() {
    assertTrue(SmartContextGestures.isCallUiPackage("com.android.incallui"));
    assertTrue(SmartContextGestures.isCallUiPackage("com.google.android.dialer"));
    assertFalse(SmartContextGestures.isCallUiPackage("com.ss.android.ugc.trill"));
    assertFalse(SmartContextGestures.isCallUiPackage("com.android.contacts"));
  }
  public static class TargetService extends TalkBackService {
    AccessibilityNodeInfo root;
    @Override public AccessibilityNodeInfo getRootInActiveWindow() { return root; }
    @Override public void onCreate() {}
  }

  @Test
  public void configuredRecordingRuleNeverFallsBackToPlaybackButton() {
    TargetService service = Robolectric.buildService(TargetService.class).get();
    android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    prefs.edit().clear().putBoolean("smart_context_builtin_media", true)
        .putString(SmartContextGestures.PREF_MAX_SCROLL, "0").commit();
    service.root = AccessibilityNodeInfo.obtain();
    service.root.setPackageName("com.facebook.orca");
    service.root.setVisibleToUser(true);
    AccessibilityNodeInfo play = AccessibilityNodeInfo.obtain();
    play.setPackageName("com.facebook.orca");
    play.setText("Phát tin nhắn thoại");
    play.setEnabled(true);
    play.setVisibleToUser(true);
    play.setClickable(true);
    play.setBoundsInScreen(new Rect(0, 100, 100, 150));
    Shadows.shadowOf(service.root).addChild(play);
    int[] clicks = {0};
    Shadows.shadowOf(play).setOnPerformActionListener((action, args) -> {
      if (action == AccessibilityNodeInfo.ACTION_CLICK) clicks[0]++;
      return true;
    });
    ReflectionHelpers.callInstanceMethod(service.root, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(play, "setSealed", ClassParameter.from(boolean.class, true));
    SmartContextGestures.addRule(service, "com.facebook.orca", true,
        new Rule("Ghi âm tin nhắn thoại", "exact", "", false, true));
    try {
      SmartContextGestures.perform(service, true);
      assertEquals(0, clicks[0]);
    } finally {
      SmartContextGestures.cancel();
      prefs.edit().clear().commit();
    }
  }

  @Test
  public void recordingRuleRequiresEveryWordAndNoAdditionalWords() {
    Rule rule = new Rule("Ghi âm tin nhắn thoại", "exact", "", false, true);
    assertTrue(rule.matches("Ghi âm tin nhắn thoại"));
    assertFalse(rule.matches("Tin nhắn thoại"));
    assertFalse(rule.matches("Phát tin nhắn thoại"));
    assertFalse(rule.matches("Ghi âm tin nhắn thoại mới"));
    assertFalse(rule.matches("Ghi âm thoại"));
  }

  @Test
  public void textRuleSwitchKeepsSavedRulesButDisablesTheirActions() {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    String packageName = "com.example.smartcontext";
    SmartContextGestures.addRule(context, packageName, true,
        new Rule("Tiếp theo", "exact", "", false, true));
    try {
      prefs.edit().putBoolean(SmartContextGestures.PREF_TEXT_RULES_ENABLED, false).commit();
      assertTrue(SmartContextGestures.getEffectiveRules(context, packageName, true).isEmpty());
      assertEquals(1, SmartContextGestures.getRules(context, packageName, true).size());
      prefs.edit().putBoolean(SmartContextGestures.PREF_TEXT_RULES_ENABLED, true).commit();
      assertEquals(1, SmartContextGestures.getEffectiveRules(context, packageName, true).size());
    } finally {
      prefs.edit().remove(SmartContextGestures.PREF_TEXT_RULES_ENABLED)
          .remove("smart_context_rules_app_" + packageName + "_down")
          .remove("smart_context_mode_" + packageName + "_down").commit();
    }
  }

  @Test
  public void shortVideoIsRecognizedOnlyWhenItsIntegrationIsEnabled() {
    TargetService service = Robolectric.buildService(TargetService.class).get();
    android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    service.root = AccessibilityNodeInfo.obtain();
    service.root.setPackageName("com.zhiliaoapp.musically");
    service.root.setVisibleToUser(true);
    // Robolectric accessibility nodes must be sealed before tree-search getters are used.
    ReflectionHelpers.callInstanceMethod(
        service.root, "setSealed", ClassParameter.from(boolean.class, true));
    try {
      prefs.edit().putBoolean("smart_context_builtin_short_video", false).commit();
      assertFalse(SmartContextGestures.hasMatchingContext(service));
      prefs.edit().putBoolean("smart_context_builtin_short_video", true).commit();
      assertTrue(SmartContextGestures.hasMatchingContext(service));
    } finally {
      prefs.edit().remove("smart_context_builtin_short_video").commit();
    }
  }

  @Test
  public void speakerLabelsIncludeVietnameseAndEnglishAccessibilityDescriptions() {
    assertTrue(SmartContextGestures.matchesBuiltinLabel("Bật, Loa ngoài, Nút", "Loa ngoài"));
    assertTrue(SmartContextGestures.matchesBuiltinLabel("Speakerphone off", "Speakerphone"));
    assertFalse(SmartContextGestures.matchesBuiltinLabel("Speak now", "Speaker"));
  }


  @Test
  public void nearestVisibleSliderIgnoresNonAdjustableProgress() {
    AccessibilityNodeInfo root = AccessibilityNodeInfo.obtain();
    root.setVisibleToUser(true);
    AccessibilityNodeInfo progress = AccessibilityNodeInfo.obtain();
    progress.setVisibleToUser(true);
    progress.setEnabled(true);
    progress.setClassName("android.widget.ProgressBar");
    progress.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
        AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, 100, 20));
    progress.setBoundsInScreen(new Rect(0, 0, 150, 30));
    AccessibilityNodeInfo slider = AccessibilityNodeInfo.obtain();
    slider.setVisibleToUser(true);
    slider.setEnabled(true);
    slider.setClassName("android.widget.SeekBar");
    slider.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
        AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, 100, 40));
    slider.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
    slider.setBoundsInScreen(new Rect(0, 100, 150, 150));
    Shadows.shadowOf(root).addChild(progress);
    Shadows.shadowOf(root).addChild(slider);
    ReflectionHelpers.callInstanceMethod(
        root, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(
        progress, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(
        slider, "setSealed", ClassParameter.from(boolean.class, true));
    assertFalse(SmartContextGestures.isAdjustableSlider(progress));
    assertTrue(SmartContextGestures.isAdjustableSlider(slider));
    assertEquals(slider, SmartContextGestures.findNearestSlider(root));
  }

  @Test
  public void sliderValueReadsExactRangeValue() {
    AccessibilityNodeInfo slider = AccessibilityNodeInfo.obtain();
    slider.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
        AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, 100, 41));
    assertEquals("41", SmartContextGestures.sliderValue(slider));
    slider.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
        AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0, 100, 55));
    assertEquals("55%", SmartContextGestures.sliderValue(slider));
  }

  @Test
  public void nearestSliderOptionDefaultsOff() {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().remove(SmartContextGestures.PREF_NEAREST_SLIDER).commit();
    try {
      assertFalse(SmartContextGestures.isNearestSliderEnabled(context));
      prefs.edit().putBoolean(SmartContextGestures.PREF_NEAREST_SLIDER, true).commit();
      assertTrue(SmartContextGestures.isNearestSliderEnabled(context));
    } finally {
      prefs.edit().remove(SmartContextGestures.PREF_NEAREST_SLIDER).commit();
    }
  }

  @Test
  public void afterModeDoesNotMatchOverlappingComparisonAndPrefixChecksLastMatch() {
    assertFalse(new Rule("tiếp", "after", "tiếp theo", false, true)
        .matches("chương tiếp theo"));
    assertTrue(new Rule("chương", "after", "tiếp theo", false, true)
        .matches("chương 1 tiếp theo chương 2"));
    assertTrue(new Rule("chương", "prefix", "", false, true)
        .matches("chương 1 chương 2"));
  }

  @Test
  public void englishYesNoDialogIsRecognizedAndNotBlockedByTextRules() {
    TargetService service = Robolectric.buildService(TargetService.class).get();
    android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    prefs.edit().clear().putBoolean("smart_context_builtin_dialog", true)
        .putString(SmartContextGestures.PREF_MAX_SCROLL, "0").commit();
    service.root = AccessibilityNodeInfo.obtain();
    service.root.setPackageName("com.example.dialog");
    service.root.setVisibleToUser(true);

    AccessibilityNodeInfo yes = AccessibilityNodeInfo.obtain();
    yes.setPackageName("com.example.dialog");
    yes.setText("Yes");
    yes.setEnabled(true);
    yes.setVisibleToUser(true);
    yes.setClickable(true);
    yes.setBoundsInScreen(new Rect(10, 100, 100, 150));

    AccessibilityNodeInfo no = AccessibilityNodeInfo.obtain();
    no.setPackageName("com.example.dialog");
    no.setText("No");
    no.setEnabled(true);
    no.setVisibleToUser(true);
    no.setClickable(true);
    no.setBoundsInScreen(new Rect(110, 100, 200, 150));

    Shadows.shadowOf(service.root).addChild(yes);
    Shadows.shadowOf(service.root).addChild(no);
    int[] yesClicks = {0};
    Shadows.shadowOf(yes).setOnPerformActionListener((action, args) -> {
      if (action == AccessibilityNodeInfo.ACTION_CLICK) yesClicks[0]++;
      return true;
    });
    ReflectionHelpers.callInstanceMethod(service.root, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(yes, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(no, "setSealed", ClassParameter.from(boolean.class, true));

    SmartContextGestures.addRule(service, "", false, new Rule("Tiếp theo", "exact", "", false, true));
    try {
      assertTrue(SmartContextGestures.hasMatchingContext(service));
      SmartContextGestures.perform(service, false);
      assertEquals(1, yesClicks[0]);
    } finally {
      SmartContextGestures.cancel();
      prefs.edit().clear().commit();
    }
  }

  @Test
  public void shortVideoTabWithoutLargePagerIsIgnored() {
    TargetService service = Robolectric.buildService(TargetService.class).get();
    android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    prefs.edit().clear().putBoolean("smart_context_builtin_short_video", true).commit();
    service.root = AccessibilityNodeInfo.obtain();
    service.root.setPackageName("com.google.android.youtube");
    service.root.setVisibleToUser(true);
    service.root.setBoundsInScreen(new Rect(0, 0, 1080, 2400));

    AccessibilityNodeInfo tab = AccessibilityNodeInfo.obtain();
    tab.setPackageName("com.google.android.youtube");
    tab.setContentDescription("Shorts");
    tab.setVisibleToUser(true);
    tab.setBoundsInScreen(new Rect(200, 2250, 400, 2400));
    Shadows.shadowOf(service.root).addChild(tab);
    ReflectionHelpers.callInstanceMethod(service.root, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(tab, "setSealed", ClassParameter.from(boolean.class, true));
    try {
      assertFalse(SmartContextGestures.hasMatchingContext(service));
    } finally {
      prefs.edit().clear().commit();
    }
  }

  @Test
  public void multiKeywordPipeAndPermissionDialogAndPopupDismissWork() {
    Rule multi = new Rule("Chương tiếp | Chương sau | Tiếp theo", "exact", "", false, true);
    assertTrue(multi.matches("Chương sau"));
    assertTrue(multi.matches("Tiếp theo"));
    assertFalse(multi.matches("Quay lại"));

    Rule idRule = new Rule("btn_send", "id", "", false, true);
    assertTrue(idRule.matches("com.zing.zalo:id/btn_send"));
    assertFalse(idRule.matches("com.zing.zalo:id/btn_back"));

    assertTrue(SmartContextGestures.isVoipCallPackage("com.zing.zalo"));
    assertTrue(SmartContextGestures.isVoipCallPackage("com.facebook.orca"));
    assertFalse(SmartContextGestures.isVoipCallPackage("com.android.settings"));

    TargetService service = Robolectric.buildService(TargetService.class).get();
    android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    prefs.edit().clear().putBoolean("smart_context_builtin_dialog", true).commit();
    service.root = AccessibilityNodeInfo.obtain();
    service.root.setPackageName("com.google.android.permissioncontroller");
    service.root.setVisibleToUser(true);

    AccessibilityNodeInfo allow = AccessibilityNodeInfo.obtain();
    allow.setText("Trong khi dùng ứng dụng");
    allow.setEnabled(true);
    allow.setVisibleToUser(true);
    allow.setClickable(true);
    allow.setBoundsInScreen(new Rect(0, 100, 300, 150));

    AccessibilityNodeInfo deny = AccessibilityNodeInfo.obtain();
    deny.setText("Không cho phép");
    deny.setEnabled(true);
    deny.setVisibleToUser(true);
    deny.setClickable(true);
    deny.setBoundsInScreen(new Rect(0, 200, 300, 250));

    Shadows.shadowOf(service.root).addChild(allow);
    Shadows.shadowOf(service.root).addChild(deny);
    ReflectionHelpers.callInstanceMethod(service.root, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(allow, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(deny, "setSealed", ClassParameter.from(boolean.class, true));
    try {
      assertTrue(SmartContextGestures.hasMatchingContext(service));
    } finally {
      prefs.edit().clear().commit();
    }
  }

  @Test
  public void textRulePrefersClickableSendButtonOverNonClickableMessageText() {
    TargetService service = Robolectric.buildService(TargetService.class).get();
    android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    prefs.edit().clear().putString(SmartContextGestures.PREF_MAX_SCROLL, "0").commit();
    service.root = AccessibilityNodeInfo.obtain();
    service.root.setPackageName("com.zing.zalo");
    service.root.setVisibleToUser(true);

    AccessibilityNodeInfo message = AccessibilityNodeInfo.obtain();
    message.setPackageName("com.zing.zalo");
    message.setText("Gửi");
    message.setEnabled(true);
    message.setVisibleToUser(true);
    message.setClickable(false);
    message.setBoundsInScreen(new Rect(0, 100, 300, 150));

    AccessibilityNodeInfo sendButton = AccessibilityNodeInfo.obtain();
    sendButton.setPackageName("com.zing.zalo");
    sendButton.setContentDescription("Gửi");
    sendButton.setEnabled(true);
    sendButton.setVisibleToUser(true);
    sendButton.setClickable(false);
    sendButton.addAction(AccessibilityNodeInfo.ACTION_CLICK);
    sendButton.setBoundsInScreen(new Rect(900, 1900, 1050, 2000));

    Shadows.shadowOf(service.root).addChild(message);
    Shadows.shadowOf(service.root).addChild(sendButton);
    int[] msgClicks = {0};
    int[] sendClicks = {0};
    Shadows.shadowOf(message).setOnPerformActionListener((action, args) -> {
      if (action == AccessibilityNodeInfo.ACTION_CLICK) msgClicks[0]++;
      return true;
    });
    Shadows.shadowOf(sendButton).setOnPerformActionListener((action, args) -> {
      if (action == AccessibilityNodeInfo.ACTION_CLICK) sendClicks[0]++;
      return true;
    });
    ReflectionHelpers.callInstanceMethod(service.root, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(message, "setSealed", ClassParameter.from(boolean.class, true));
    ReflectionHelpers.callInstanceMethod(sendButton, "setSealed", ClassParameter.from(boolean.class, true));

    SmartContextGestures.addRule(service, "com.zing.zalo", true,
        new Rule("Gửi", "exact", "", false, true));
    try {
      SmartContextGestures.perform(service, true);
      assertEquals(0, msgClicks[0]);
      assertEquals(1, sendClicks[0]);
    } finally {
      SmartContextGestures.cancel();
      prefs.edit().clear().commit();
    }
  }

  @Test
  public void alwaysScrollRuleStillScrollsWhenGlobalMaxScrollIsZero() {
    TargetService service = Robolectric.buildService(TargetService.class).get();
    android.content.SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    prefs.edit().clear().putString(SmartContextGestures.PREF_MAX_SCROLL, "0").commit();
    service.root = AccessibilityNodeInfo.obtain();
    service.root.setPackageName("com.example.reader");
    service.root.setVisibleToUser(true);
    service.root.setScrollable(true);
    service.root.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
    service.root.setBoundsInScreen(new Rect(0, 0, 1080, 2000));
    int[] scrolls = {0};
    Shadows.shadowOf(service.root).setOnPerformActionListener((action, args) -> {
      if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) scrolls[0]++;
      return true;
    });
    ReflectionHelpers.callInstanceMethod(service.root, "setSealed", ClassParameter.from(boolean.class, true));

    SmartContextGestures.addRule(
        service,
        "com.example.reader",
        true,
        new Rule("Chương tiếp", "exact", "", false, true, Rule.ACTION_CLICK, false, Rule.SCROLL_ALWAYS));
    try {
      SmartContextGestures.perform(service, true);
      assertTrue(scrolls[0] >= 1);
    } finally {
      SmartContextGestures.cancel();
      prefs.edit().clear().commit();
    }
  }

}
