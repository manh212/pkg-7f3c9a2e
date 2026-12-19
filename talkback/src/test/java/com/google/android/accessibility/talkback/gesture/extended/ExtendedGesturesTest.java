package com.google.android.accessibility.talkback.gesture.extended;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.XmlResourceParser;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.gesture.TwoFingerRotationSettings;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import java.util.HashSet;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.xmlpull.v1.XmlPullParser;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ExtendedGesturesTest {
  private Context context;
  private SharedPreferences prefs;
  private static final String ANDROID = "http://schemas.android.com/apk/res/android";

  @Before public void setUp() {
    context = RuntimeEnvironment.getApplication();
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().clear().commit();
  }

  @Test public void threeAndFourFingerExtendedGesturesAreOffByDefaultAndIndependent() {
    assertTrue(TwoFingerRotationSettings.isEnabled(prefs));
    assertFalse(ExtendedGestures.isThreeFingerEnabled(prefs));
    assertFalse(ExtendedGestures.isFourFingerEnabled(prefs));
    assertFalse(ExtendedGestures.isAnyEnabled(prefs));

    prefs.edit().putBoolean(ExtendedGestures.ENABLED_THREE_FINGER, true).commit();
    assertTrue(ExtendedGestures.isThreeFingerEnabled(prefs));
    assertFalse(ExtendedGestures.isFourFingerEnabled(prefs));
    assertTrue(ExtendedGestures.isAnyEnabled(prefs));

    prefs.edit().putBoolean(ExtendedGestures.ENABLED_FOUR_FINGER, true).commit();
    assertTrue(ExtendedGestures.isThreeFingerEnabled(prefs));
    assertTrue(ExtendedGestures.isFourFingerEnabled(prefs));

    prefs.edit().putBoolean(ExtendedGestures.ENABLED_THREE_FINGER, false).commit();
    assertFalse(ExtendedGestures.isThreeFingerEnabled(prefs));
    assertTrue(ExtendedGestures.isFourFingerEnabled(prefs));
  }

  @Test @Config(sdk = 32) public void ignoresEnabledBackupsOnUnsupportedAndroid() {
    prefs.edit()
        .putBoolean(ExtendedGestures.ENABLED_THREE_FINGER, true)
        .putBoolean(ExtendedGestures.ENABLED_FOUR_FINGER, true)
        .commit();
    assertFalse(ExtendedGestures.isThreeFingerEnabled(prefs));
    assertFalse(ExtendedGestures.isFourFingerEnabled(prefs));
    assertFalse(ExtendedGestures.isAnyEnabled(prefs));
  }

  @Test public void switchesExistInInputAndGestureSettingsAndAssignmentsAreInThreeAndFourFingerGroups() throws Exception {
    Set<String> gestureKeys = keys(R.xml.gesture_preferences);
    Set<String> inputKeys = keys(R.xml.input_gestures_preferences);
    assertTrue(gestureKeys.contains(ExtendedGestures.ENABLED_THREE_FINGER));
    assertTrue(gestureKeys.contains(ExtendedGestures.ENABLED_FOUR_FINGER));
    assertTrue(inputKeys.contains(ExtendedGestures.ENABLED_THREE_FINGER));
    assertTrue(inputKeys.contains(ExtendedGestures.ENABLED_FOUR_FINGER));
    assertFalse(gestureKeys.contains("pref_extended_two_finger_gestures"));
    assertFalse(inputKeys.contains("pref_extended_two_finger_gestures"));

    Set<String> threeNames = new HashSet<>();
    Set<String> fourNames = new HashSet<>();
    String category = null;
    try (XmlResourceParser parser = context.getResources().getXml(R.xml.gesture_preferences)) {
      for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
        if (event != XmlPullParser.START_TAG) continue;
        String key = resourceText(parser, "key");
        if (parser.getName().endsWith("PreferenceCategory")) category = key;
        if (key.startsWith("pref_extended_3finger_")) {
          assertEquals(context.getString(R.string.pref_category_3finger_extended_shortcuts_key), category);
          assertEquals(context.getString(R.string.shortcut_value_unassigned), resourceText(parser, "defaultValue"));
          assertTrue(threeNames.add(key));
        } else if (key.startsWith("pref_extended_4finger_")) {
          assertEquals(context.getString(R.string.pref_category_4finger_extended_shortcuts_key), category);
          assertEquals(context.getString(R.string.shortcut_value_unassigned), resourceText(parser, "defaultValue"));
          assertTrue(fourNames.add(key));
        }
      }
    }
    assertEquals(12, threeNames.size());
    assertEquals(12, fourNames.size());
    Set<String> resettable = new HashSet<>(java.util.Arrays.asList(context.getResources().getStringArray(R.array.pref_shortcut_keys)));
    assertTrue(resettable.containsAll(threeNames));
    assertTrue(resettable.containsAll(fourNames));
  }

  private Set<String> keys(int xml) throws Exception {
    Set<String> result = new HashSet<>();
    try (XmlResourceParser parser = context.getResources().getXml(xml)) {
      for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
        if (event == XmlPullParser.START_TAG) result.add(resourceText(parser, "key"));
      }
    }
    return result;
  }

  private String resourceText(XmlResourceParser parser, String name) {
    int resource = parser.getAttributeResourceValue(ANDROID, name, 0);
    if (resource != 0) return context.getString(resource);
    String value = parser.getAttributeValue(ANDROID, name);
    return value == null ? "" : value;
  }
}
