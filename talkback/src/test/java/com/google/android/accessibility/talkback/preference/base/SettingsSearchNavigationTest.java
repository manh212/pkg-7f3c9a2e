package com.google.android.accessibility.talkback.preference.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.res.XmlResourceParser;
import android.os.Looper;
import android.widget.LinearLayout;
import android.view.View;
import androidx.fragment.app.Fragment;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.commands.CommandsFragment;
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.xmlpull.v1.XmlPullParser;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "vi")
@LooperMode(LooperMode.Mode.PAUSED)
public class SettingsSearchNavigationTest {
  public static class TestActivity extends TalkBackPreferencesActivity {
    @Override protected boolean supportHatsSurvey() { return false; }
  }

  @Test
  public void openingSettingsDoesNotIndexUntilAQueryIsEntered() {
    ActivityController<TestActivity> controller = Robolectric.buildActivity(TestActivity.class);
    TestActivity activity = controller.get();
    activity.setTheme(R.style.TalkBackSettings);
    FormFactorUtils.initialize(activity);
    SharedPreferencesUtils.getSharedPreferences(activity).edit().clear().commit();
    controller.setup();
    try {
      shadowOf(Looper.getMainLooper()).idle();
      TalkBackPreferenceFragment main = (TalkBackPreferenceFragment) current(activity);
      SettingsSearchController searchController = org.robolectric.util.ReflectionHelpers.getField(main, "settingsSearch");
      SettingsSearchIndex.Builder builder = org.robolectric.util.ReflectionHelpers.getField(searchController, "builder");
      assertTrue(builder.entries().isEmpty());
      AccessibleSearchBar search = (AccessibleSearchBar) ((LinearLayout) main.requireView()).getChildAt(0);
      search.setQuery("âm lượng");
      search.setQuery("");
      shadowOf(Looper.getMainLooper()).idle();
      assertTrue(builder.entries().isEmpty());
      search.setQuery("âm lượng");
      shadowOf(Looper.getMainLooper()).idle();
      assertFalse(builder.entries().isEmpty());
      assertTrue(main.getPreferenceScreen().getPreferenceCount() > 0);
    } finally {
      controller.pause().stop().destroy();
    }
  }

  @Test
  public void searchIsFirstAndReturningKeepsQueryWhileClearingRestoresSettings() {
    ActivityController<TestActivity> controller = Robolectric.buildActivity(TestActivity.class);
    TestActivity activity = controller.get();
    activity.setTheme(R.style.TalkBackSettings);
    FormFactorUtils.initialize(activity);
    SharedPreferencesUtils.getSharedPreferences(activity).edit().clear().commit();
    controller.setup();
    try {
      shadowOf(Looper.getMainLooper()).idle();
      TalkBackPreferenceFragment main = (TalkBackPreferenceFragment) current(activity);
      LinearLayout layout = (LinearLayout) main.requireView();
      assertTrue(layout.getChildAt(0) instanceof AccessibleSearchBar);
      AccessibleSearchBar search = (AccessibleSearchBar) layout.getChildAt(0);
      assertEquals(View.GONE, search.getClearButton().getVisibility());
      int originalCount = main.getPreferenceScreen().getPreferenceCount();
      search.setQuery("dao nguoc");
      assertEquals(View.VISIBLE, search.getClearButton().getVisibility());
      shadowOf(Looper.getMainLooper()).idle();
      assertTrue(main.getPreferenceScreen().getPreferenceCount() > 0);
      main.getPreferenceScreen().getPreference(0).performClick();
      activity.getSupportFragmentManager().executePendingTransactions();
      shadowOf(Looper.getMainLooper()).idle();
      assertTrue(current(activity) instanceof NavigationPrefFragment);
      assertNotNull(((NavigationPrefFragment) current(activity)).findPreference("pref_reverse_swipe_gestures"));
      activity.getSupportFragmentManager().popBackStackImmediate();
      shadowOf(Looper.getMainLooper()).idle();
      main = (TalkBackPreferenceFragment) current(activity);
      search = (AccessibleSearchBar) ((LinearLayout) main.requireView()).getChildAt(0);
      assertEquals("dao nguoc", search.getQuery());
      search.getClearButton().performClick();
      assertEquals("", search.getQuery());
      assertEquals(View.GONE, search.getClearButton().getVisibility());
      assertEquals(originalCount, main.getPreferenceScreen().getPreferenceCount());
    } finally {
      controller.pause().stop().destroy();
    }
  }


  @Test
  public void commandSearchKeepsTheLatestQueryAfterIndexingAndOpensTheCommand() {
    ActivityController<TestActivity> controller = Robolectric.buildActivity(TestActivity.class);
    TestActivity activity = controller.get();
    activity.setTheme(R.style.TalkBackSettings);
    FormFactorUtils.initialize(activity);
    SharedPreferencesUtils.getSharedPreferences(activity).edit().clear().commit();
    controller.setup();
    try {
      TalkBackPreferenceFragment main = (TalkBackPreferenceFragment) current(activity);
      AccessibleSearchBar search = (AccessibleSearchBar) ((LinearLayout) main.requireView()).getChildAt(0);
      search.setQuery("khongco-ketqua-123456");
      String label = activity.getString(R.string.shortcut_take_screenshot);
      String query = "lenh " + SearchMatcher.normalize(label);
      search.setQuery(query);
      shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3));
      assertEquals(query, search.getQuery());
      androidx.preference.Preference row = null;
      for (int i = 0; i < main.getPreferenceScreen().getPreferenceCount(); i++) {
        androidx.preference.Preference candidate = main.getPreferenceScreen().getPreference(i);
        if (label.contentEquals(candidate.getTitle())
            && candidate.getSummary() != null
            && candidate.getSummary().toString().startsWith(activity.getString(R.string.title_pref_commands))) {
          row = candidate;
          break;
        }
      }
      assertNotNull(row);
      row.performClick();
      activity.getSupportFragmentManager().executePendingTransactions();
      shadowOf(Looper.getMainLooper()).idle();
      assertTrue(current(activity) instanceof CommandsFragment);
      CommandsFragment commands = (CommandsFragment) current(activity);
      assertNotNull(commands.findPreference("pref_cmd_row_"
          + activity.getString(R.string.shortcut_value_take_screenshot)));
      activity.getSupportFragmentManager().popBackStackImmediate();
      shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3));
      main = (TalkBackPreferenceFragment) current(activity);
      search = (AccessibleSearchBar) ((LinearLayout) main.requireView()).getChildAt(0);
      assertEquals(query, search.getQuery());
      assertFalse(main.getPreferenceScreen().getPreference(0).getTitle()
          .equals(activity.getString(R.string.settings_search_empty)));
    } finally {
      controller.pause().stop().destroy();
    }
  }

  @Test
  public void navigationShowsGestureShortcutAndVolumeLinksTogetherWithoutOldScreen()
      throws Exception {
    android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
    List<String> fragments = new ArrayList<>();
    try (XmlResourceParser parser = context.getResources().getXml(R.xml.settings_group_navigation)) {
      while (parser.next() != XmlPullParser.END_DOCUMENT) {
        if (parser.getEventType() == XmlPullParser.START_TAG) {
          String destination =
              parser.getAttributeValue("http://schemas.android.com/apk/res/android", "fragment");
          if (destination != null) {
            fragments.add(destination.substring(destination.lastIndexOf('.') + 1));
          }
        }
      }
    }
    assertEquals(
        Arrays.asList(
            "NavigationPrefFragment",
            "TouchActivationFragment",
            "SelectorMenuFragment",
            "SmartContextGestureSettingsFragment",
            "DirectTouchFragment"),
        fragments);

    try (XmlResourceParser parser = context.getResources().getXml(R.xml.preferences)) {
      while (parser.next() != XmlPullParser.END_DOCUMENT) {
        if (parser.getEventType() == XmlPullParser.START_TAG) {
          String destination =
              parser.getAttributeValue("http://schemas.android.com/apk/res/android", "fragment");
          assertFalse(
              destination != null && destination.endsWith("GesturesShortcutsGroupFragment"));
        }
      }
    }
  }

  private static Fragment current(TestActivity activity) {
    return activity.getSupportFragmentManager().getFragments().stream()
        .filter(fragment -> fragment.isAdded() && fragment.getView() != null).findFirst().orElseThrow();
  }
}
