package com.google.android.accessibility.talkback.commands

import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.view.View
import android.widget.Spinner
import androidx.fragment.app.FragmentActivity
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.gesture.extended.EdgeGesture
import com.google.android.accessibility.talkback.preference.base.GestureListPreference
import com.google.android.accessibility.talkback.preference.base.AccessibleSearchBar
import com.google.android.accessibility.talkback.preference.base.SearchMatcher
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.text.Normalizer
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
@LooperMode(LooperMode.Mode.PAUSED)
class CommandsSearchTest {
  private lateinit var controller: ActivityController<CommandsSearchActivity>
  private lateinit var value: String

  @Before
  fun setUp() {
    controller = Robolectric.buildActivity(CommandsSearchActivity::class.java)
    val activity = controller.get()
    activity.setTheme(R.style.TalkBackSettings)
    FormFactorUtils.initialize(activity)
    value = activity.getString(R.string.shortcut_value_take_screenshot)
    SharedPreferencesUtils.getSharedPreferences(activity).edit().clear()
      .putString(activity.getString(R.string.pref_shortcut_up_key), value).commit()
    controller.setup()
    activity.supportFragmentManager.beginTransaction()
      .replace(android.R.id.content, CommandsFragment(), "commands").commitNow()
    shadowOf(Looper.getMainLooper()).idle()
  }

  @After
  fun tearDown() {
    controller.pause().stop().destroy()
  }

  @Test
  fun topHeaderOrderIsSearchMoreOptionsAndGroupFilterSpinner() {
    val root = fragment().requireView() as LinearLayout
    assertTrue(root.getChildAt(0) is AccessibleSearchBar)
    assertTrue(root.getChildAt(1) is Button)
    val spinner = root.getChildAt(2) as Spinner
    assertTrue(spinner.count > 1)
    assertTrue(spinner.getItemAtPosition(0).toString().startsWith("Tất cả"))
  }

  @Test
  fun moreOptionsHasOneNameAndOneButtonInTheHeader() {
    val root = fragment().requireView() as LinearLayout
    val buttons = (0 until root.childCount).map { root.getChildAt(it) }.filterIsInstance<Button>()
    val button = buttons.single()
    assertEquals(5, root.childCount)
    assertTrue(root.getChildAt(0) is AccessibleSearchBar)
    assertEquals(root.getChildAt(1), button)
    assertTrue(root.getChildAt(2) is Spinner)
    assertTrue(root.getChildAt(3) is Spinner)
    val node = button.createAccessibilityNodeInfo()
    assertEquals("Tùy chọn khác", node.text.toString())
    assertTrue(node.isClickable)
    assertTrue(node.isFocusable)
    assertNull(node.contentDescription)
    assertNull(node.hintText)
    assertNull(node.tooltipText)
    assertNull(node.stateDescription)
    assertNull(button.hint)
    assertNull(button.tooltipText)
  }

  @Test
  fun launcherSearchUsesTheCommandShownInMeridian() {
    val context = controller.get()
    val command = LauncherCommandActions.Action.ACCESSIBILITY_SETTINGS
    val matches = Commands.searchForLauncher(context, "cai dat tro nang")
    assertEquals(1, matches.count { it.value == command.value })
    assertEquals(context.getString(command.label), matches.single { it.value == command.value }.label)
    search().setQuery("cai dat tro nang")
    assertTrue(isCommandVisible(command.value))
    assertTrue(Commands.searchForLauncher(context, " ").isEmpty())
  }

  @Test
  fun typingFiltersImmediatelyAndComposingVietnameseKeepsResults() {
    val fragment = fragment()
    val search = search()
    val label = controller.get().getString(R.string.shortcut_take_screenshot)
    assertEquals(View.GONE, search.clearButton.visibility)
    search.setQuery(SearchMatcher.normalize(label).split(" ").reversed().joinToString(" "))
    assertEquals(View.VISIBLE, search.clearButton.visibility)
    assertTrue(isCommandVisible(value))
    val composing = Normalizer.normalize(label, Normalizer.Form.NFD)
    search.setQuery(composing)
    assertTrue(isCommandVisible(value))
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
    assertTrue(isCommandVisible(value))
    assertEquals(composing, search.getQuery())
    search.setQuery("khongco-ketqua-123456")
    assertTrue(requireNotNull(fragment.findPreference<Preference>("pref_commands_no_results")).isVisible)
    assertFalse(isCommandVisible(value))
    search.setQuery(SearchMatcher.normalize(label))
    assertNull(fragment.findPreference<Preference>("pref_commands_no_results"))
    assertTrue(isCommandVisible(value))
    search.clearButton.performClick()
    assertEquals("", search.getQuery())
    assertEquals(View.GONE, search.clearButton.visibility)
    assertNotNull(fragment.findPreference<Preference>("pref_commands_results"))
    assertTrue(isCommandVisible(value))
  }

  @Test
  fun queryAndAssignedFilterSurviveActivityRecreation() {
    val query = SearchMatcher.normalize(controller.get().getString(R.string.shortcut_take_screenshot))
    search().setQuery(query)
    fragment().setShowAssignedOnlyForTest(true)
    assertTrue(isCommandVisible(value))
    controller.recreate()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
    assertEquals(query, search().getQuery())
    assertEquals(true, fragment().showAssignedOnly)
    assertTrue(isCommandVisible(value))
  }

  @Test
  fun commandsMissingFromSpecializedListsAreVisibleInCommonSearch() {
    for ((query, commands) in listOf(
      "noi them vao bo nho tam" to listOf(controller.get().getString(R.string.shortcut_value_add_to_clipboard)),
      "doc ngay va gio hien tai" to listOf(controller.get().getString(R.string.shortcut_value_announce_current_time_and_date)),
    )) {
      search().setQuery(query)
      for (command in commands) {
        assertTrue("Command is not visible for query $query: $command", isCommandVisible(command))
      }
    }
  }

  private fun isCommandVisible(command: String): Boolean =
    fragment().findPreference<Preference>("pref_cmd_row_$command")?.isVisible == true

  private fun fragment(): CommandsFragment =
    controller.get().supportFragmentManager.findFragmentByTag("commands") as CommandsFragment

  private fun search(): AccessibleSearchBar = (fragment().requireView() as LinearLayout).getChildAt(0) as AccessibleSearchBar
}

class CommandsSearchActivity : FragmentActivity() {
  override fun onCreate(savedInstanceState: android.os.Bundle?) {
    setTheme(R.style.TalkBackSettings)
    FormFactorUtils.initialize(this)
    super.onCreate(savedInstanceState)
  }
}
