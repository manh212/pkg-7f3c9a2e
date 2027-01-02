package com.google.android.accessibility.talkback.commands

import android.content.Context
import android.content.SharedPreferences
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.SearchMatcher

enum class CommandSearchSortMode(val prefValue: String) {
  RECENT("recent"),
  DEFAULT("default");

  companion object {
    fun fromPref(value: String?): CommandSearchSortMode =
      entries.firstOrNull { it.prefValue == value } ?: RECENT
  }
}

enum class CommandSearchClickAction(val prefValue: String) {
  ASK("ask"),
  RUN("run"),
  ASSIGN("assign");

  companion object {
    fun fromPref(value: String?): CommandSearchClickAction =
      entries.firstOrNull { it.prefValue == value } ?: ASK
  }
}

object CommandSearchState {

  const val PREF_RECENT_COMMANDS = "command_search_recent_commands"
  const val PREF_SORT_MODE = "command_search_sort_mode"
  const val PREF_REMEMBERED_ACTION = "command_search_remembered_action"
  const val FILTER_ALL_KEY = "all"
  const val FILTER_TAP_TEXT_KEY = "tap_text"
  const val TARGET_FILTER_ALL = "all"
  private const val MAX_RECENT_COMMANDS = 50
  private const val RECENT_DELIMITER = "\n"

  data class MergedGroup(
    val id: String,
    val title: String,
    val commands: List<Commands.Command>,
    val sourceCategoryIds: Set<String>,
  )

  data class SearchableCommandItem(
    val command: Commands.Command,
    val groupId: String,
    val groupTitle: String,
    val sourceCategoryIds: Set<String>,
    val searchableText: String,
    val bindings: List<UnifiedCommandBindings.BindingEntry>,
    val bindingsSummary: String,
    val defaultOrder: Int,
  )

  @JvmStatic
  fun getSortMode(prefs: SharedPreferences): CommandSearchSortMode =
    CommandSearchSortMode.fromPref(prefs.getString(PREF_SORT_MODE, null))

  @JvmStatic
  fun setSortMode(prefs: SharedPreferences, mode: CommandSearchSortMode) {
    prefs.edit().putString(PREF_SORT_MODE, mode.prefValue).apply()
  }

  @JvmStatic
  fun getRememberedAction(prefs: SharedPreferences): CommandSearchClickAction =
    CommandSearchClickAction.fromPref(prefs.getString(PREF_REMEMBERED_ACTION, null))

  @JvmStatic
  fun setRememberedAction(prefs: SharedPreferences, action: CommandSearchClickAction) {
    prefs.edit().putString(PREF_REMEMBERED_ACTION, action.prefValue).apply()
  }

  @JvmStatic
  fun clearRememberedAction(prefs: SharedPreferences) {
    prefs.edit().remove(PREF_REMEMBERED_ACTION).apply()
  }

  @JvmStatic
  fun getRecentCommands(prefs: SharedPreferences): List<String> {
    val raw = prefs.getString(PREF_RECENT_COMMANDS, null).orEmpty()
    if (raw.isEmpty()) return emptyList()
    return raw.split(RECENT_DELIMITER).filter { it.isNotBlank() }
  }

  @JvmStatic
  fun recordRecentCommand(prefs: SharedPreferences, commandValue: String) {
    val trimmed = commandValue.trim()
    if (trimmed.isEmpty() || trimmed == ExtendedCommandActions.ACTION_COMMAND_SEARCH) return
    val updated = buildList {
      add(trimmed)
      for (existing in getRecentCommands(prefs)) {
        if (existing != trimmed && size < MAX_RECENT_COMMANDS) {
          add(existing)
        }
      }
    }
    prefs.edit().putString(PREF_RECENT_COMMANDS, updated.joinToString(RECENT_DELIMITER)).apply()
  }

  @JvmStatic
  fun buildMergedGroups(
    context: Context,
    rawCategories: List<Commands.Category>,
  ): List<MergedGroup> {
    val screenNavRes =
      setOf(
        R.string.title_pref_navigation,
        R.string.commands_category_object_navigation,
        R.string.commands_category_screen_review,
      )
    val textElemRes =
      setOf(
        R.string.shortcut_title_navigate_by_text,
        R.string.shortcut_title_navigate_by_element,
      )
    val tableWebRes =
      setOf(
        R.string.commands_category_tables,
        R.string.commands_category_web,
      )
    val readingRes =
      setOf(
        R.string.shortcut_title_reading_control,
        R.string.title_pref_category_selector_menu,
        R.string.commands_category_setting_values_vi,
      )
    val speechFeedbackRes =
      setOf(
        R.string.commands_category_speech,
        R.string.commands_category_feedback_verbosity,
      )
    val aiDescRes =
      setOf(
        R.string.commands_category_descriptions_extended,
        R.string.commands_category_live_recognition,
        R.string.commands_category_translation,
      )
    val meridianTimeRes =
      setOf(
        R.string.commands_category_sandfly,
        R.string.commands_category_clock_timer,
      )
    val buckets =
      LinkedHashMap<String, Triple<String, MutableList<Commands.Command>, MutableSet<String>>>()
    fun addToBucket(id: String, title: String, cat: Commands.Category) {
      val entry = buckets.getOrPut(id) { Triple(title, mutableListOf(), mutableSetOf()) }
      entry.second.addAll(cat.commands)
      entry.third.add(cat.id)
    }
    for (cat in rawCategories) {
      when (cat.titleRes) {
        in screenNavRes -> addToBucket("merged:screen_nav", "Điều hướng màn hình", cat)
        in textElemRes ->
          addToBucket("merged:text_elem", "Di chuyển theo văn bản và thành phần", cat)
        in tableWebRes -> addToBucket("merged:table_web", "Bảng và trang web", cat)
        in readingRes -> addToBucket("merged:reading", "Đọc và bộ điều khiển đọc", cat)
        in speechFeedbackRes ->
          addToBucket("merged:speech_feedback", "Giọng nói, âm thanh và phản hồi", cat)
        in aiDescRes -> addToBucket("merged:ai_desc", "AI, mô tả, nhận dạng và dịch", cat)
        in meridianTimeRes ->
          addToBucket("merged:meridian_time", "Tiện ích Meridian và thời gian", cat)
        else -> addToBucket(cat.id, cat.resolveTitle(context), cat)
      }
    }
    return buckets.map { (id, triple) ->
      MergedGroup(
        id = id,
        title = triple.first,
        commands = triple.second,
        sourceCategoryIds = triple.third,
      )
    }
  }

  @JvmStatic
  fun filterAndSort(
    items: List<SearchableCommandItem>,
    query: String,
    selectedGroupId: String,
    selectedTargetFilterId: String,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    sortMode: CommandSearchSortMode,
    recentOrder: List<String>,
    externalKeyboardEnabled: Boolean,
  ): List<SearchableCommandItem> {
    val normalizedQuery = SearchMatcher.normalize(query)
    val filtered =
      items.filter { item ->
        if (item.command.value == ExtendedCommandActions.ACTION_COMMAND_SEARCH) {
          return@filter false
        }
        if (!externalKeyboardEnabled && item.command.value.startsWith(Commands.KEYBOARD_PREFIX)) {
          return@filter false
        }
        val matchesGroup =
          selectedGroupId == FILTER_ALL_KEY ||
            item.groupId == selectedGroupId ||
            selectedGroupId in item.sourceCategoryIds
        if (!matchesGroup) return@filter false

        val matchesTarget =
          selectedTargetFilterId == TARGET_FILTER_ALL ||
            item.bindings.any {
              UnifiedCommandBindings.matchesTargetFilter(
                it,
                selectedTargetFilterId,
                allGestureSlots,
              )
            }
        if (!matchesTarget) return@filter false

        normalizedQuery.isEmpty() ||
          SearchMatcher.matchesNormalized(normalizedQuery, item.searchableText)
      }

    if (sortMode == CommandSearchSortMode.DEFAULT || recentOrder.isEmpty()) {
      return filtered.sortedBy { it.defaultOrder }
    }

    val recentIndex = HashMap<String, Int>(recentOrder.size)
    recentOrder.forEachIndexed { index, value ->
      if (!recentIndex.containsKey(value)) {
        recentIndex[value] = index
      }
    }
    return filtered.sortedWith(
      compareBy<SearchableCommandItem>(
        { recentIndex[it.command.value] ?: Int.MAX_VALUE },
        { it.defaultOrder },
      )
    )
  }
}
