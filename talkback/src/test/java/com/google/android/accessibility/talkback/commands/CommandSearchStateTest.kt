package com.google.android.accessibility.talkback.commands

import android.app.Application
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.SearchMatcher
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class CommandSearchStateTest {
  private val context: Application = RuntimeEnvironment.getApplication()

  @Before
  fun setUp() {
    FormFactorUtils.initialize(context)
    SharedPreferencesUtils.getSharedPreferences(context).edit().clear().commit()
  }

  @Test
  fun sortModeDefaultsToRecentAndPersistsSelection() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    assertEquals(CommandSearchSortMode.RECENT, CommandSearchState.getSortMode(prefs))

    CommandSearchState.setSortMode(prefs, CommandSearchSortMode.DEFAULT)
    assertEquals(CommandSearchSortMode.DEFAULT, CommandSearchState.getSortMode(prefs))

    CommandSearchState.setSortMode(prefs, CommandSearchSortMode.RECENT)
    assertEquals(CommandSearchSortMode.RECENT, CommandSearchState.getSortMode(prefs))
  }

  @Test
  fun rememberedActionDefaultsToAskAndCanBeSetOrCleared() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    assertEquals(CommandSearchClickAction.ASK, CommandSearchState.getRememberedAction(prefs))

    CommandSearchState.setRememberedAction(prefs, CommandSearchClickAction.RUN)
    assertEquals(CommandSearchClickAction.RUN, CommandSearchState.getRememberedAction(prefs))

    CommandSearchState.setRememberedAction(prefs, CommandSearchClickAction.ASSIGN)
    assertEquals(CommandSearchClickAction.ASSIGN, CommandSearchState.getRememberedAction(prefs))

    CommandSearchState.clearRememberedAction(prefs)
    assertEquals(CommandSearchClickAction.ASK, CommandSearchState.getRememberedAction(prefs))
  }

  @Test
  fun recentCommandsDeduplicateOrderNewestFirstAndExcludeSelf() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    CommandSearchState.recordRecentCommand(prefs, "CMD_A")
    CommandSearchState.recordRecentCommand(prefs, "CMD_B")
    CommandSearchState.recordRecentCommand(prefs, ExtendedCommandActions.ACTION_COMMAND_SEARCH)
    CommandSearchState.recordRecentCommand(prefs, "   ")
    CommandSearchState.recordRecentCommand(prefs, "CMD_A")

    assertEquals(listOf("CMD_A", "CMD_B"), CommandSearchState.getRecentCommands(prefs))
  }

  @Test
  fun filterAndSortExcludesSelfAndAppliesKeywordGroupTargetAndSortModes() {
    val touchBinding =
      UnifiedCommandBindings.BindingEntry(
        kind = UnifiedCommandBindings.TargetKind.TOUCH_GESTURE,
        displayLabel = "Vuốt lên rồi sang phải",
        slotKey = "pref_shortcut_up_and_right_key",
      )
    val keyBinding =
      UnifiedCommandBindings.BindingEntry(
        kind = UnifiedCommandBindings.TargetKind.KEYBOARD_SHORTCUT,
        displayLabel = "Alt + C",
        slotKey = "key_combo_copy",
      )
    val slots =
      listOf(
        CommandBindings.GestureSlot(
          key = "pref_shortcut_up_and_right_key",
          name = "Vuốt lên rồi sang phải",
          defaultValue = "",
          fingerCount = 1,
        )
      )
    val items =
      listOf(
        item(
          value = ExtendedCommandActions.ACTION_COMMAND_SEARCH,
          label = "Tìm lệnh",
          groupId = "merged:meridian_time",
          groupTitle = "Tiện ích Meridian và thời gian",
          bindings = emptyList(),
          order = 0,
        ),
        item(
          value = "CMD_ALPHA",
          label = "Đọc từ đầu",
          groupId = "merged:reading",
          groupTitle = "Đọc và bộ điều khiển đọc",
          bindings = listOf(touchBinding),
          order = 1,
        ),
        item(
          value = "CMD_BETA",
          label = "Sao chép cụm từ vừa nói",
          groupId = "res:clipboard",
          groupTitle = "Bảng nhớ tạm",
          bindings = listOf(keyBinding),
          order = 2,
        ),
        item(
          value = "${Commands.KEYBOARD_PREFIX}ONLY_KB",
          label = "Lệnh bàn phím",
          groupId = "merged:reading",
          groupTitle = "Đọc và bộ điều khiển đọc",
          bindings = emptyList(),
          order = 3,
        ),
      )

    val recentSorted =
      CommandSearchState.filterAndSort(
        items = items,
        query = "",
        selectedGroupId = CommandSearchState.FILTER_ALL_KEY,
        selectedTargetFilterId = CommandSearchState.TARGET_FILTER_ALL,
        allGestureSlots = slots,
        sortMode = CommandSearchSortMode.RECENT,
        recentOrder = listOf("CMD_BETA"),
        externalKeyboardEnabled = false,
      )
    assertEquals(listOf("CMD_BETA", "CMD_ALPHA"), recentSorted.map { it.command.value })

    val defaultSorted =
      CommandSearchState.filterAndSort(
        items = items,
        query = "",
        selectedGroupId = CommandSearchState.FILTER_ALL_KEY,
        selectedTargetFilterId = CommandSearchState.TARGET_FILTER_ALL,
        allGestureSlots = slots,
        sortMode = CommandSearchSortMode.DEFAULT,
        recentOrder = listOf("CMD_BETA"),
        externalKeyboardEnabled = false,
      )
    assertEquals(listOf("CMD_ALPHA", "CMD_BETA"), defaultSorted.map { it.command.value })

    val keywordFiltered =
      CommandSearchState.filterAndSort(
        items = items,
        query = "doc tu dau",
        selectedGroupId = CommandSearchState.FILTER_ALL_KEY,
        selectedTargetFilterId = CommandSearchState.TARGET_FILTER_ALL,
        allGestureSlots = slots,
        sortMode = CommandSearchSortMode.RECENT,
        recentOrder = emptyList(),
        externalKeyboardEnabled = true,
      )
    assertEquals(listOf("CMD_ALPHA"), keywordFiltered.map { it.command.value })

    val groupFiltered =
      CommandSearchState.filterAndSort(
        items = items,
        query = "",
        selectedGroupId = "res:clipboard",
        selectedTargetFilterId = CommandSearchState.TARGET_FILTER_ALL,
        allGestureSlots = slots,
        sortMode = CommandSearchSortMode.RECENT,
        recentOrder = emptyList(),
        externalKeyboardEnabled = true,
      )
    assertEquals(listOf("CMD_BETA"), groupFiltered.map { it.command.value })

    val targetFiltered =
      CommandSearchState.filterAndSort(
        items = items,
        query = "",
        selectedGroupId = CommandSearchState.FILTER_ALL_KEY,
        selectedTargetFilterId = "keyboard",
        allGestureSlots = slots,
        sortMode = CommandSearchSortMode.RECENT,
        recentOrder = emptyList(),
        externalKeyboardEnabled = true,
      )
    assertEquals(listOf("CMD_BETA"), targetFiltered.map { it.command.value })
  }

  @Test
  fun commandSearchIsRegisteredInCatalogWithVietnameseLabel() {
    val action = ExtendedCommandActions.ACTION_COMMAND_SEARCH
    assertEquals(context.getString(R.string.command_search_title), ExtendedCommandActions.labelFor(context, action))
    val found = Commands.find(context, action)
    assertNotNull(found)
    assertEquals("Tìm lệnh", found?.label)
    assertFalse(UnifiedCommandBindings.filterVisibleCategories(context, SharedPreferencesUtils.getSharedPreferences(context), Commands.categories(context)).isEmpty())
    assertTrue(
      Commands.categoriesWithoutApps(context)
        .flatMap { it.commands }
        .any { it.value == action }
    )
  }

  private fun item(
    value: String,
    label: String,
    groupId: String,
    groupTitle: String,
    bindings: List<UnifiedCommandBindings.BindingEntry>,
    order: Int,
  ): CommandSearchState.SearchableCommandItem {
    val summary = bindings.joinToString(", ") { it.displayLabel }
    return CommandSearchState.SearchableCommandItem(
      command = Commands.Command(value, label, null),
      groupId = groupId,
      groupTitle = groupTitle,
      sourceCategoryIds = setOf(groupId),
      searchableText = SearchMatcher.normalize("$label $groupTitle $summary"),
      bindings = bindings,
      bindingsSummary = summary,
      defaultOrder = order,
    )
  }
}
