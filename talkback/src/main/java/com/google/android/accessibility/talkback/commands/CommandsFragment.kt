/*
 * Copyright 2026 SandFly contributors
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

package com.google.android.accessibility.talkback.commands

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SearchView
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import com.google.android.accessibility.material.preference.AccessibilitySuitePreference
import com.google.android.accessibility.material.preference.AccessibilitySuitePreferenceCategory
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.PluginAppActivity
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.appstore.PluginStateCleaner
import com.google.android.accessibility.talkback.commands.UnifiedCommandBindings.BindingEntry
import com.google.android.accessibility.talkback.commands.UnifiedCommandBindings.ResetScope
import com.google.android.accessibility.talkback.commands.UnifiedCommandBindings.TargetKind
import com.google.android.accessibility.talkback.floatingkeys.FloatingKeySettings
import com.google.android.accessibility.talkback.gesture.AppGestures
import com.google.android.accessibility.talkback.gesture.CustomMenus
import com.google.android.accessibility.talkback.gesture.GestureProfiles
import com.google.android.accessibility.talkback.gesture.TapTextActions
import com.google.android.accessibility.talkback.gesture.TapTextEditor
import com.google.android.accessibility.talkback.gesture.extended.EdgeGesture
import com.google.android.accessibility.talkback.keyboard.KeyComboManager
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils
import com.google.android.accessibility.talkback.preference.base.KeyboardShortcutDialogPreference
import com.google.android.accessibility.talkback.preference.base.SearchMatcher
import com.google.android.accessibility.talkback.preference.base.TalkBackGestureShortcutPreferenceFragment
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.text.Collator
import java.util.Locale

/**
 * Unified Commands List: single-window interface with top Search, More Options menu, A-Z group
 * filter dropdown ("Tất cả" default), and flat command list. Tapping any command opens add-binding
 * directly; editing and removing existing bindings live in Accessibility Custom Actions and
 * long-press.
 */
class CommandsFragment : TalkbackBaseFragment() {

  private data class GroupFilterOption(
    val id: String,
    val title: String,
    val totalCount: Int,
    val displayLabel: String,
  )

  private var allGestureSlots: List<CommandBindings.GestureSlot> = emptyList()
  internal var showAssignedOnly: Boolean = false
    private set
  private var searchQuery: String = ""
  private var selectedCommandValue: String? = null
  private data class TargetFilterOption(
    val id: String,
    val label: String,
  )

  private var selectedFilterId: String = FILTER_ALL_KEY
  private var selectedTargetFilterId: String = TARGET_FILTER_ALL
  private var search: SearchView? = null
  private var moreOptionsButton: Button? = null
  private var groupFilterSpinner: Spinner? = null
  private var targetFilterSpinner: Spinner? = null
  private var filterOptions: List<GroupFilterOption> = emptyList()
  private var targetFilterOptions: List<TargetFilterOption> = emptyList()
  private var updatingSpinner: Boolean = false
  private var updatingTargetSpinner: Boolean = false
  private data class MergedGroup(
    val id: String,
    val title: String,
    val commands: List<Commands.Command>,
    val sourceCategoryIds: Set<String>,
  )

  private var categories: List<Commands.Category> = emptyList()
  private var mergedGroups: List<MergedGroup> = emptyList()
  private var bindingIndex: Map<String, List<BindingEntry>> = emptyMap()
  private var tapTextCommands: List<Commands.Command> = emptyList()
  private var searchableCommands: Map<String, String> = emptyMap()
  private var resultsCategory: AccessibilitySuitePreferenceCategory? = null
  private var noResultsPref: AccessibilitySuitePreference? = null
  private val commandRows = LinkedHashMap<String, CommandRowPreference>()
  private var keyComboManager: KeyComboManager? = null

  override fun getTitle(): CharSequence = getString(R.string.title_pref_commands)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    preferenceManager.setStorageDeviceProtected()
    allGestureSlots = readGestures(this) + CommandBindings.arrowKeys(requireContext())
    searchQuery =
      savedInstanceState?.getString(ARG_SEARCH_QUERY)
        ?: arguments?.getString(ARG_SEARCH_QUERY)
        ?: arguments?.getString(TalkBackGestureShortcutPreferenceFragment.ACTION_SEARCH_QUERY)
        ?: ""
    showAssignedOnly = savedInstanceState?.getBoolean(STATE_ASSIGNED_ONLY) ?: false
    selectedFilterId = savedInstanceState?.getString(STATE_SELECTED_FILTER) ?: FILTER_ALL_KEY
    selectedTargetFilterId =
      savedInstanceState?.getString(STATE_SELECTED_TARGET_FILTER) ?: TARGET_FILTER_ALL
    selectedCommandValue =
      if (savedInstanceState != null) savedInstanceState.getString(ARG_COMMAND_VALUE)
      else arguments?.getString(ARG_COMMAND_VALUE)
    preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View {
    val preferences = super.onCreateView(inflater, container, savedInstanceState)
    val context = requireContext()
    val horizontalPad = (16 * context.resources.displayMetrics.density).toInt()
    val verticalPad = (6 * context.resources.displayMetrics.density).toInt()

    // 1. Search (first)
    val searchView =
      SearchView(context).apply {
        setIconifiedByDefault(true)
        setQueryHint(getString(R.string.commands_search_title))
        isSaveFromParentEnabled = false
        setQuery(searchQuery, false)
        clearFocus()
        setOnQueryTextListener(
          object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
              if (searchQuery != query) {
                searchQuery = query
                selectedCommandValue = null
              }
              renderCommands()
              dismissKeyboard()
              return true
            }

            override fun onQueryTextChange(query: String): Boolean {
              if (searchQuery != query) {
                searchQuery = query
                selectedCommandValue = null
                renderCommands()
              }
              return true
            }
          }
        )
      }
    search = searchView

    // 2. More Options button (second)
    val moreBtn =
      Button(context).apply {
        text = getString(R.string.commands_more_options)
        contentDescription = getString(R.string.commands_more_options)
        isAllCaps = false
        setOnClickListener { showMoreOptionsMenu(this) }
      }
    moreOptionsButton = moreBtn

    // 3. Group Filter Dropdown (third)
    val spinner =
      Spinner(context, Spinner.MODE_DROPDOWN).apply {
        contentDescription = getString(R.string.commands_category_filter_label)
        setPadding(horizontalPad, verticalPad, horizontalPad, verticalPad)
        onItemSelectedListener =
          object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
              if (updatingSpinner) return
              val chosen = filterOptions.getOrNull(position) ?: return
              if (selectedFilterId != chosen.id) {
                selectedFilterId = chosen.id
                selectedCommandValue = null
                renderCommands()
              }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
          }
      }
    groupFilterSpinner = spinner

    // 4. Target / Gesture Filter Dropdown (fourth)
    val targetSpinner =
      Spinner(context, Spinner.MODE_DROPDOWN).apply {
        contentDescription = "Chọn nhóm cử chỉ hoặc đích gán nhanh"
        setPadding(horizontalPad, verticalPad, horizontalPad, verticalPad)
        onItemSelectedListener =
          object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
              if (updatingTargetSpinner) return
              val chosen = targetFilterOptions.getOrNull(position) ?: return
              selectedTargetFilterId = chosen.id
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
          }
      }
    targetFilterSpinner = targetSpinner

    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      addView(
        searchView,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
      )
      addView(
        moreBtn,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
          setMargins(horizontalPad, verticalPad / 2, horizontalPad, verticalPad / 2)
        },
      )
      addView(
        spinner,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
          setMargins(horizontalPad, 0, horizontalPad, verticalPad / 2)
        },
      )
      addView(
        targetSpinner,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
          setMargins(horizontalPad, 0, horizontalPad, verticalPad)
        },
      )
      addView(
        preferences,
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
      )
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(ARG_SEARCH_QUERY, searchQuery)
    outState.putBoolean(STATE_ASSIGNED_ONLY, showAssignedOnly)
    outState.putString(STATE_SELECTED_FILTER, selectedFilterId)
    outState.putString(STATE_SELECTED_TARGET_FILTER, selectedTargetFilterId)
    outState.putString(ARG_COMMAND_VALUE, selectedCommandValue)
  }

  override fun onDestroyView() {
    search?.setOnQueryTextListener(null)
    search = null
    moreOptionsButton?.setOnClickListener(null)
    moreOptionsButton = null
    groupFilterSpinner?.onItemSelectedListener = null
    groupFilterSpinner = null
    targetFilterSpinner?.onItemSelectedListener = null
    targetFilterSpinner = null
    super.onDestroyView()
  }

  override fun onResume() {
    super.onResume()
    rebuild()
  }

  internal fun setShowAssignedOnlyForTest(enabled: Boolean) {
    showAssignedOnly = enabled
    renderCommands()
  }

  internal fun selectGroupFilterForTest(filterId: Int) {
    selectedFilterId =
      when (filterId) {
        FILTER_ALL -> FILTER_ALL_KEY
        FILTER_TAP_TEXT -> FILTER_TAP_TEXT_KEY
        else -> "res:$filterId"
      }
    selectedCommandValue = null
    updateFilterSpinner()
    renderCommands()
  }

  private fun showMoreOptionsMenu(anchor: View) {
    val context = requireContext()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val manager = keyComboManager ?: CommandBindings.keyComboManager(context)
    val popup = PopupMenu(context, anchor)
    val menu = popup.menu

    menu.add(0, MENU_FILTER_ASSIGNED, 0, getString(R.string.commands_filter_assigned_only)).apply {
      isCheckable = true
      isChecked = showAssignedOnly
    }
    menu.add(0, MENU_ADD_TAP_TEXT, 1, getString(R.string.tap_text_add))
    menu.add(0, MENU_RESET_DEFAULTS, 2, getString(R.string.commands_reset_defaults))

    popup.setOnMenuItemClickListener { item ->
      when (item.itemId) {
        MENU_FILTER_ASSIGNED -> {
          showAssignedOnly = !showAssignedOnly
          updateFilterSpinner()
          renderCommands()
          true
        }
        MENU_ADD_TAP_TEXT -> {
          TapTextEditor.show(context, null) { composedValue ->
            val label = TapTextActions.label(context, composedValue) ?: composedValue
            val cmd = Commands.Command(composedValue, label, keyboardAction = null)
            UnifiedCommandDialogs.showChooseTargetDialog(
              fragment = this@CommandsFragment,
              context = context,
              prefs = prefs,
              allGestureSlots = allGestureSlots,
              keyComboManager = manager,
              command = cmd,
              onChanged = { rebuild() },
            )
          }
          true
        }
        MENU_RESET_DEFAULTS -> {
          UnifiedCommandDialogs.showResetDialog(
            context = context,
            prefs = prefs,
            allGestureSlots = allGestureSlots,
            keyComboManager = manager,
            onChanged = { rebuild() },
          )
          true
        }
        else -> false
      }
    }
    popup.show()
  }

  private fun rebuild() {
    val context = requireContext()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val manager = CommandBindings.keyComboManager(context)
    keyComboManager = manager
    categories = UnifiedCommandBindings.filterVisibleCategories(context, prefs, Commands.categories(context))
    mergedGroups = buildMergedGroups(context, categories)
    val staticCommands = categories.flatMap { it.commands }
    bindingIndex =
      UnifiedCommandBindings.buildBindingIndex(
        context,
        prefs,
        allGestureSlots,
        manager,
        staticCommands,
      )
    tapTextCommands = UnifiedCommandBindings.collectTapTextCommands(context, bindingIndex)
    searchableCommands = buildMap {
      for (category in categories) {
        for (command in category.commands) {
          put(command.value, SearchMatcher.normalize(
            command.label + " " + category.resolveTitle(context) + " " +
              bindingIndex[command.value].orEmpty().joinToString(" ") { it.displayLabel }
          ))
        }
      }
      for (command in tapTextCommands) {
        put(command.value, SearchMatcher.normalize(
          command.label + " " + getString(R.string.tap_text_title) + " " +
            bindingIndex[command.value].orEmpty().joinToString(" ") { it.displayLabel }
        ))
      }
    }
    val screen = preferenceScreen
    screen.removeAll()
    commandRows.clear()
    val resultsCat =
      AccessibilitySuitePreferenceCategory(context).apply {
        key = "pref_commands_results"
        title = getString(R.string.commands_results_header, 0)
        isIconSpaceReserved = false
      }
    screen.addPreference(resultsCat)
    resultsCategory = resultsCat
    noResultsPref =
      AccessibilitySuitePreference(context).apply {
        key = "pref_commands_no_results"
        isPersistent = false
        isIconSpaceReserved = false
        isSelectable = false
        title = getString(R.string.commands_no_results)
      }
    val nonAppCommands =
      categories.filter { it.titleRes != R.string.shortcut_title_open_app }.flatMap { it.commands } +
        tapTextCommands
    val openAppCommands =
      categories.filter { it.titleRes == R.string.shortcut_title_open_app }.flatMap { it.commands }
    val orderedCommands = nonAppCommands + openAppCommands
    for ((idx, cmd) in orderedCommands.withIndex()) {
      val row = createCommandRow(cmd, bindingIndex[cmd.value].orEmpty(), prefs, manager)
      row.order = idx
      resultsCat.addPreference(row)
      commandRows[cmd.value] = row
    }
    updateFilterSpinner()
    updateTargetFilterSpinner()
    renderCommands()
  }

  /** Updates only the changed command row in place so accessibility focus is not reset. */
  private fun refreshCommand(commandValue: String) {
    val context = context ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val manager = keyComboManager ?: CommandBindings.keyComboManager(context)
    val staticCommands = categories.flatMap { it.commands }
    val newIndex =
      UnifiedCommandBindings.buildBindingIndex(
        context,
        prefs,
        allGestureSlots,
        manager,
        staticCommands,
      )
    bindingIndex = newIndex
    val newTapText = UnifiedCommandBindings.collectTapTextCommands(context, newIndex)
    if (newTapText.size != tapTextCommands.size ||
      newTapText.any { !commandRows.containsKey(it.value) }
    ) {
      rebuild()
      return
    }
    tapTextCommands = newTapText
    val command = (staticCommands + tapTextCommands).firstOrNull { it.value == commandValue }
    val row = commandRows[commandValue]
    if (command == null || row == null) {
      rebuild()
      return
    }
    val bindings = newIndex[commandValue].orEmpty()
    val categoryTitle =
      categories.firstOrNull { cat -> cat.commands.any { it.value == commandValue } }?.resolveTitle(context)
        ?: getString(R.string.tap_text_title)
    searchableCommands =
      searchableCommands.toMutableMap().apply {
        put(
          commandValue,
          SearchMatcher.normalize(
            command.label + " " + categoryTitle + " " +
              bindings.joinToString(" ") { it.displayLabel }
          ),
        )
      }
    row.updateState(
      bindings = bindings,
      hasBindings = bindings.isNotEmpty(),
      canEdit = bindings.any { it.kind != TargetKind.MERIDIAN_MENU && it.kind != TargetKind.CUSTOM_MENU },
      summaryText =
        bindings.joinToString(", ") { it.displayLabel }.ifEmpty {
          getString(R.string.commands_unassigned_summary)
        },
    )
    if (showAssignedOnly) {
      updateFilterSpinner()
    }
    renderCommands()
  }

  private fun buildMergedGroups(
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
    val buckets = LinkedHashMap<String, Triple<String, MutableList<Commands.Command>, MutableSet<String>>>()
    fun addToBucket(id: String, title: String, cat: Commands.Category) {
      val entry = buckets.getOrPut(id) { Triple(title, mutableListOf(), mutableSetOf()) }
      entry.second.addAll(cat.commands)
      entry.third.add(cat.id)
    }
    for (cat in rawCategories) {
      when (cat.titleRes) {
        in screenNavRes -> addToBucket("merged:screen_nav", "Điều hướng màn hình", cat)
        in textElemRes -> addToBucket("merged:text_elem", "Di chuyển theo văn bản và thành phần", cat)
        in tableWebRes -> addToBucket("merged:table_web", "Bảng và trang web", cat)
        in readingRes -> addToBucket("merged:reading", "Đọc và bộ điều khiển đọc", cat)
        in speechFeedbackRes -> addToBucket("merged:speech_feedback", "Giọng nói, âm thanh và phản hồi", cat)
        in aiDescRes -> addToBucket("merged:ai_desc", "AI, mô tả, nhận dạng và dịch", cat)
        in meridianTimeRes -> addToBucket("merged:meridian_time", "Tiện ích Meridian và thời gian", cat)
        else -> addToBucket(cat.id, cat.resolveTitle(context), cat)
      }
    }
    return buckets.map { (id, triple) ->
      MergedGroup(id = id, title = triple.first, commands = triple.second, sourceCategoryIds = triple.third)
    }
  }

  private fun updateFilterSpinner() {
    val context = context ?: return
    val spinner = groupFilterSpinner ?: return
    fun isCounted(cmd: Commands.Command): Boolean =
      !showAssignedOnly || bindingIndex[cmd.value].orEmpty().isNotEmpty()
    val viCollator = Collator.getInstance(Locale("vi", "VN")).apply {
      strength = Collator.PRIMARY
    }

    val groupEntries = mutableListOf<GroupFilterOption>()
    var staticCount = 0
    for (group in mergedGroups) {
      val count = group.commands.count(::isCounted)
      if (count == 0) continue
      staticCount += count
      groupEntries += GroupFilterOption(
        id = group.id,
        title = group.title,
        totalCount = count,
        displayLabel = getString(R.string.commands_filter_group_count, group.title, count),
      )
    }
    val tapTextCount = tapTextCommands.count(::isCounted)
    if (tapTextCount > 0) {
      val title = getString(R.string.tap_text_title)
      groupEntries += GroupFilterOption(
        id = FILTER_TAP_TEXT_KEY,
        title = title,
        totalCount = tapTextCount,
        displayLabel = getString(R.string.commands_filter_group_count, title, tapTextCount),
      )
    }
    val totalCount = staticCount + tapTextCount
    groupEntries.sortWith { a, b -> viCollator.compare(a.title, b.title) }

    val options = buildList {
      add(
        GroupFilterOption(
          id = FILTER_ALL_KEY,
          title = getString(R.string.commands_filter_all, totalCount),
          totalCount = totalCount,
          displayLabel = getString(R.string.commands_filter_all, totalCount),
        )
      )
      addAll(groupEntries)
    }
    filterOptions = options

    val selectedIndex = options.indexOfFirst { it.id == selectedFilterId }.let {
      if (it >= 0) it else {
        selectedFilterId = FILTER_ALL_KEY
        0
      }
    }

    updatingSpinner = true
    try {
      val adapter = ArrayAdapter(
        context,
        android.R.layout.simple_spinner_item,
        options.map { it.displayLabel },
      ).apply {
        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
      }
      spinner.adapter = adapter
      spinner.setSelection(selectedIndex, false)
    } finally {
      updatingSpinner = false
    }
  }

  private fun updateTargetFilterSpinner() {
    val context = context ?: return
    val spinner = targetFilterSpinner ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val touchSlots = UnifiedCommandBindings.filterAvailableTouchSlots(context, prefs, allGestureSlots)
    val options = buildList {
      add(TargetFilterOption(TARGET_FILTER_ALL, "Tất cả đích gán"))
      if (touchSlots.any { it.fingerCount == 1 }) add(TargetFilterOption("touch:1", "Chạm — 1 ngón tay"))
      if (touchSlots.any { it.fingerCount == 2 }) add(TargetFilterOption("touch:2", "Chạm — 2 ngón tay"))
      if (touchSlots.any { it.fingerCount == 3 }) add(TargetFilterOption("touch:3", "Chạm — 3 ngón tay"))
      if (touchSlots.any { it.fingerCount == 4 }) add(TargetFilterOption("touch:4", "Chạm — 4 ngón tay"))
      add(TargetFilterOption("edge:1:swipe", "Cạnh — 1 ngón tay (Vuốt)"))
      add(TargetFilterOption("edge:1:tap", "Cạnh — 1 ngón tay (Chạm)"))
      add(TargetFilterOption("edge:2", "Cạnh — 2 ngón tay"))
      add(TargetFilterOption("edge:3", "Cạnh — 3 ngón tay"))
      add(TargetFilterOption("edge:4", "Cạnh — 4 ngón tay"))
      if (UnifiedCommandBindings.supportsFingerprintGestures(context)) {
        add(TargetFilterOption("fingerprint", context.getString(R.string.commands_target_fingerprint_gesture)))
      }
      add(TargetFilterOption("back_tap", context.getString(R.string.commands_target_back_tap)))
      add(TargetFilterOption("volume", context.getString(R.string.commands_target_volume_key)))
      if (UnifiedCommandBindings.activeFloatingKeySlots(context, prefs).isNotEmpty()) {
        add(TargetFilterOption("floating", context.getString(R.string.commands_target_floating_key)))
      }
      if (UnifiedCommandBindings.isExternalKeyboardEnabled(context, prefs)) {
        add(TargetFilterOption("keyboard", context.getString(R.string.commands_target_keyboard_shortcut)))
      }
      add(TargetFilterOption("meridian_menu", context.getString(R.string.commands_target_meridian_menu)))
      if (CustomMenus.menus(context).isNotEmpty()) {
        add(TargetFilterOption("custom_menu", context.getString(R.string.commands_target_custom_menu)))
      }
      if (GestureProfiles.read(prefs).isNotEmpty()) {
        add(TargetFilterOption("gesture_profile", context.getString(R.string.commands_target_gesture_profile)))
      }
      if (AppGestures.read(prefs).isNotEmpty()) {
        add(TargetFilterOption("app_gesture", context.getString(R.string.commands_target_app_gesture)))
      }
    }
    targetFilterOptions = options
    val selectedIndex = options.indexOfFirst { it.id == selectedTargetFilterId }.let {
      if (it >= 0) it else {
        selectedTargetFilterId = TARGET_FILTER_ALL
        0
      }
    }
    updatingTargetSpinner = true
    try {
      val adapter = ArrayAdapter(
        context,
        android.R.layout.simple_spinner_item,
        options.map { it.label },
      ).apply {
        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
      }
      spinner.adapter = adapter
      spinner.setSelection(selectedIndex, false)
    } finally {
      updatingTargetSpinner = false
    }
  }

  private fun renderCommands() {
    if (keyComboManager == null) return
    val resultsCat = resultsCategory ?: return
    val emptyRow = noResultsPref ?: return

    val scopedCommands: List<Commands.Command> =
      when {
        selectedCommandValue != null -> categories.flatMap { it.commands } + tapTextCommands
        selectedFilterId == FILTER_ALL_KEY -> categories.flatMap { it.commands } + tapTextCommands
        selectedFilterId == FILTER_TAP_TEXT_KEY -> tapTextCommands
        else ->
          mergedGroups.firstOrNull {
            it.id == selectedFilterId || selectedFilterId in it.sourceCategoryIds
          }?.commands.orEmpty()
      }

    val context = context ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val externalKeyboardEnabled = UnifiedCommandBindings.isExternalKeyboardEnabled(context, prefs)
    val q = SearchMatcher.normalize(searchQuery)
    val matchedValues = HashSet<String>(scopedCommands.size)
    for (cmd in scopedCommands) {
      if (!externalKeyboardEnabled && cmd.value.startsWith(Commands.KEYBOARD_PREFIX)) continue
      val bindings = bindingIndex[cmd.value].orEmpty()
      val matchesFilter = !showAssignedOnly || bindings.isNotEmpty()
      if (!matchesFilter) continue
      val matchesQuery =
        selectedCommandValue?.let { cmd.value == it }
          ?: (q.isEmpty() ||
            SearchMatcher.matchesNormalized(
              q,
              searchableCommands[cmd.value].orEmpty(),
            ))
      if (matchesQuery) {
        matchedValues.add(cmd.value)
      }
    }

    val newTitle = getString(R.string.commands_results_header, matchedValues.size)
    if (resultsCat.title != newTitle) {
      resultsCat.title = newTitle
    }
    if (matchedValues.isEmpty()) {
      if (emptyRow.parent == null) {
        resultsCat.addPreference(emptyRow)
      }
    } else if (emptyRow.parent != null) {
      resultsCat.removePreference(emptyRow)
    }
    for ((cmdValue, row) in commandRows) {
      val visible = cmdValue in matchedValues
      if (row.isVisible != visible) {
        row.isVisible = visible
      }
    }
  }

  private fun createCommandRow(
    command: Commands.Command,
    bindings: List<BindingEntry>,
    prefs: SharedPreferences,
    keyComboManager: KeyComboManager,
  ): CommandRowPreference {
    val context = requireContext()
    lateinit var row: CommandRowPreference
    row =
      CommandRowPreference(
        context = context,
        hasBindings = bindings.isNotEmpty(),
        canEdit = bindings.any { it.kind != TargetKind.MERIDIAN_MENU && it.kind != TargetKind.CUSTOM_MENU },
        onEditAction = {
          UnifiedCommandDialogs.onCommandEditClicked(
            fragment = this@CommandsFragment,
            context = context,
            prefs = prefs,
            allGestureSlots = allGestureSlots,
            keyComboManager = keyComboManager,
            command = command,
            bindings = row.currentBindings,
            onChanged = { refreshCommand(command.value) },
          )
        },
        onRemoveAction = {
          UnifiedCommandDialogs.onCommandRemoveClicked(
            context = context,
            prefs = prefs,
            keyComboManager = keyComboManager,
            command = command,
            bindings = row.currentBindings,
            onChanged = { refreshCommand(command.value) },
          )
        },
        onPinToHomeAction = {
          CommandShortcuts.pinCommand(context, command.value, command.label)
        },
      ).apply {
        currentBindings = bindings
        key = "pref_cmd_row_${command.value}"
        isPersistent = false
        isIconSpaceReserved = false
        title = command.label
        summary =
          bindings.joinToString(", ") { it.displayLabel }.ifEmpty {
            getString(R.string.commands_unassigned_summary)
          }
        setOnPreferenceClickListener {
          if (selectedTargetFilterId == TARGET_FILTER_ALL) {
            UnifiedCommandDialogs.onCommandAddClicked(
              fragment = this@CommandsFragment,
              context = context,
              prefs = prefs,
              allGestureSlots = allGestureSlots,
              keyComboManager = keyComboManager,
              command = command,
              onChanged = { refreshCommand(command.value) },
            )
          } else {
            UnifiedCommandDialogs.onCommandQuickAssignClicked(
              fragment = this@CommandsFragment,
              context = context,
              prefs = prefs,
              allGestureSlots = allGestureSlots,
              keyComboManager = keyComboManager,
              command = command,
              targetFilterId = selectedTargetFilterId,
              onChanged = { refreshCommand(command.value) },
            )
          }
          true
        }
      }
    return row
  }

  private fun dismissKeyboard() {
    val searchView = search ?: return
    searchView.clearFocus()
    val keyboard = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    keyboard?.hideSoftInputFromWindow(searchView.windowToken, 0)
  }

  companion object {
    const val ARG_SEARCH_QUERY = "commands_search_query"
    const val ARG_COMMAND_VALUE = "commands_command_value"
    private const val STATE_ASSIGNED_ONLY = "commands_assigned_only"
    private const val STATE_SELECTED_FILTER = "commands_selected_filter"
    private const val STATE_SELECTED_TARGET_FILTER = "selected_target_filter"
    private const val TARGET_FILTER_ALL = "all"
    internal const val FILTER_ALL = 0
    internal const val FILTER_TAP_TEXT = -101
    private const val FILTER_ALL_KEY = "all"
    private const val FILTER_TAP_TEXT_KEY = "tap_text"
    private const val MENU_FILTER_ASSIGNED = 1
    private const val MENU_ADD_TAP_TEXT = 2
    private const val MENU_RESET_DEFAULTS = 3
  }
}

/**
 * Preference row for a single command: tapping adds a new binding; for assigned commands, Edit and
 * Remove are exposed as TalkBack custom accessibility actions (swipe up/down) and on long-press.
 */
private class CommandRowPreference(
  context: Context,
  private var hasBindings: Boolean,
  private var canEdit: Boolean,
  private val onEditAction: () -> Unit,
  private val onRemoveAction: () -> Unit,
  private val onPinToHomeAction: () -> Unit,
) : AccessibilitySuitePreference(context) {
  var currentBindings: List<BindingEntry> = emptyList()

  fun updateState(
    bindings: List<BindingEntry>,
    hasBindings: Boolean,
    canEdit: Boolean,
    summaryText: CharSequence,
  ) {
    this.currentBindings = bindings
    this.hasBindings = hasBindings
    this.canEdit = canEdit
    this.summary = summaryText
    notifyChanged()
  }

  override fun onBindViewHolder(holder: PreferenceViewHolder) {
    super.onBindViewHolder(holder)
    val itemView = holder.itemView

    @Suppress("UNCHECKED_CAST")
    val previousActionIds = itemView.getTag(TAG_CUSTOM_ACTION_IDS) as? List<Int>
    if (previousActionIds != null) {
      for (actionId in previousActionIds) {
        ViewCompat.removeAccessibilityAction(itemView, actionId)
      }
      itemView.setTag(TAG_CUSTOM_ACTION_IDS, null)
    }

    val registeredIds = mutableListOf<Int>()
    if (hasBindings && canEdit) {
      registeredIds +=
        ViewCompat.addAccessibilityAction(
          itemView,
          context.getString(R.string.commands_action_edit_binding),
        ) { _, _ ->
          onEditAction()
          true
        }
    }
    if (hasBindings) {
      registeredIds +=
        ViewCompat.addAccessibilityAction(
          itemView,
          context.getString(R.string.commands_action_remove_binding),
        ) { _, _ ->
          onRemoveAction()
          true
        }
    }
    registeredIds +=
      ViewCompat.addAccessibilityAction(
        itemView,
        context.getString(R.string.commands_action_pin_home),
      ) { _, _ ->
        onPinToHomeAction()
        true
      }
    itemView.setTag(TAG_CUSTOM_ACTION_IDS, registeredIds)

    itemView.isLongClickable = true
    itemView.setOnLongClickListener {
      val options = mutableListOf<Pair<String, () -> Unit>>()
      if (hasBindings && canEdit) {
        options += context.getString(R.string.commands_action_edit_binding) to onEditAction
      }
      if (hasBindings) {
        options += context.getString(R.string.commands_action_remove_binding) to onRemoveAction
      }
      options += context.getString(R.string.commands_action_pin_home) to onPinToHomeAction
      AlertDialog.Builder(context)
        .setTitle(title)
        .setItems(options.map { it.first }.toTypedArray()) { _, which ->
          options[which].second()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
      true
    }
  }

  companion object {
    private const val TAG_CUSTOM_ACTION_IDS = 0x7f0b7123
  }
}

/**
 * Legacy category fragment kept for binary/deep-link compatibility; [CommandsFragment] now filters
 * categories inline via its top dropdown without launching a separate window.
 */
class CommandCategoryFragment : TalkbackBaseFragment() {

  private val categoryTitle: Int
    get() = arguments?.getInt(ARG_CATEGORY) ?: 0

  override fun getTitle(): CharSequence =
    when (categoryTitle) {
      CATEGORY_TAP_TEXT -> getString(R.string.tap_text_title)
      0 -> getString(R.string.title_pref_commands)
      else -> getString(categoryTitle)
    }

  private var allGestureSlots: List<CommandBindings.GestureSlot> = emptyList()

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    preferenceManager.setStorageDeviceProtected()
    allGestureSlots = readGestures(this) + CommandBindings.arrowKeys(requireContext())
    preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
  }

  override fun onResume() {
    super.onResume()
    fill()
  }

  private fun fill() {
    val context = requireContext()
    val screen = preferenceScreen
    screen.removeAll()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val manager = CommandBindings.keyComboManager(context)
    val categories =
      UnifiedCommandBindings.filterVisibleCategories(context, prefs, Commands.categories(context))
    val staticCommands = categories.flatMap { it.commands }
    val bindingIndex =
      UnifiedCommandBindings.buildBindingIndex(context, prefs, allGestureSlots, manager, staticCommands)

    val commandsToShow: List<Commands.Command> =
      if (categoryTitle == CATEGORY_TAP_TEXT) {
        UnifiedCommandBindings.collectTapTextCommands(context, bindingIndex)
      } else {
        categories.firstOrNull { it.titleRes == categoryTitle }?.commands.orEmpty()
      }

    for (command in commandsToShow) {
      val bindings = bindingIndex[command.value].orEmpty()
      val summaryText =
        bindings.joinToString(", ") { it.displayLabel }.ifEmpty {
          getString(R.string.commands_unassigned_summary)
        }
      screen.addPreference(
        CommandRowPreference(
          context = context,
          hasBindings = bindings.isNotEmpty(),
          canEdit = bindings.any { it.kind != TargetKind.MERIDIAN_MENU && it.kind != TargetKind.CUSTOM_MENU },
          onEditAction = {
            UnifiedCommandDialogs.onCommandEditClicked(
              fragment = this@CommandCategoryFragment,
              context = context,
              prefs = prefs,
              allGestureSlots = allGestureSlots,
              keyComboManager = manager,
              command = command,
              bindings = bindings,
              onChanged = { fill() },
            )
          },
          onRemoveAction = {
            UnifiedCommandDialogs.onCommandRemoveClicked(
              context = context,
              prefs = prefs,
              keyComboManager = manager,
              command = command,
              bindings = bindings,
              onChanged = { fill() },
            )
          },
          onPinToHomeAction = {
            CommandShortcuts.pinCommand(context, command.value, command.label)
          },
        ).apply {
          key = "pref_command_${command.value}"
          isPersistent = false
          isIconSpaceReserved = false
          title = command.label
          summary = summaryText
          setOnPreferenceClickListener {
            UnifiedCommandDialogs.onCommandAddClicked(
              fragment = this@CommandCategoryFragment,
              context = context,
              prefs = prefs,
              allGestureSlots = allGestureSlots,
              keyComboManager = manager,
              command = command,
              onChanged = { fill() },
            )
            true
          }
        }
      )
    }
  }

  companion object {
    const val ARG_CATEGORY = "category"
    const val CATEGORY_TAP_TEXT = -101
  }
}

/** Shared assignment, edit, remove, and reset dialogs for [CommandsFragment] and [CommandCategoryFragment]. */
internal object UnifiedCommandDialogs {

  fun onCommandQuickAssignClicked(
    fragment: TalkbackBaseFragment,
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    keyComboManager: KeyComboManager,
    command: Commands.Command,
    targetFilterId: String,
    onChanged: () -> Unit,
  ) {
    if (TapTextActions.isSentinel(command.value)) {
      TapTextEditor.show(context, null) { value ->
        val created = Commands.Command(value, TapTextActions.label(context, value) ?: value, null)
        onCommandQuickAssignClicked(
          fragment, context, prefs, allGestureSlots, keyComboManager, created, targetFilterId, onChanged,
        )
      }
      return
    }
    when (targetFilterId) {
      "touch:1", "touch:2", "touch:3", "touch:4" -> {
        val fingers = targetFilterId.substringAfter(':').toInt()
        val slots =
          UnifiedCommandBindings.filterAvailableTouchSlots(context, prefs, allGestureSlots)
            .filter { it.fingerCount == fingers }
        val titleRes =
          when (fingers) {
            1 -> R.string.commands_touch_group_one_finger
            2 -> R.string.commands_touch_group_two_finger
            3 -> R.string.commands_touch_group_three_finger
            else -> R.string.commands_touch_group_four_finger
          }
        pickGestureSlot(context, prefs, slots, command, titleRes) { slot ->
          prefs.edit().putString(slot.key, command.value).apply()
          onChanged()
          announceAssigned(context, slot.name.toString(), command.label)
        }
      }
      "edge:1:swipe" -> pickEdgeGroups(context, prefs, "Cạnh — 1 ngón tay (Vuốt)", UnifiedCommandBindings.groupEdgeGesturesForFilter(context, 1, swipesOnly = true), command, onChanged)
      "edge:1:tap" -> pickEdgeGroups(context, prefs, "Cạnh — 1 ngón tay (Chạm)", UnifiedCommandBindings.groupEdgeGesturesForFilter(context, 1, swipesOnly = false), command, onChanged)
      "edge:2" -> pickEdgeGroups(context, prefs, "Cạnh — 2 ngón tay", UnifiedCommandBindings.groupEdgeGesturesForFilter(context, 2), command, onChanged)
      "edge:3" -> pickEdgeGroups(context, prefs, "Cạnh — 3 ngón tay", UnifiedCommandBindings.groupEdgeGesturesForFilter(context, 3), command, onChanged)
      "edge:4" -> pickEdgeGroups(context, prefs, "Cạnh — 4 ngón tay", UnifiedCommandBindings.groupEdgeGesturesForFilter(context, 4), command, onChanged)
      "fingerprint" -> dispatchTargetAssignment(fragment, context, prefs, allGestureSlots, keyComboManager, command, TargetKind.FINGERPRINT_GESTURE, onChanged)
      "back_tap" -> dispatchTargetAssignment(fragment, context, prefs, allGestureSlots, keyComboManager, command, TargetKind.BACK_TAP, onChanged)
      "volume" -> dispatchTargetAssignment(fragment, context, prefs, allGestureSlots, keyComboManager, command, TargetKind.VOLUME_KEY, onChanged)
      "floating" -> dispatchTargetAssignment(fragment, context, prefs, allGestureSlots, keyComboManager, command, TargetKind.FLOATING_KEY, onChanged)
      "keyboard" -> dispatchTargetAssignment(fragment, context, prefs, allGestureSlots, keyComboManager, command, TargetKind.KEYBOARD_SHORTCUT, onChanged)
      "meridian_menu" -> dispatchTargetAssignment(fragment, context, prefs, allGestureSlots, keyComboManager, command, TargetKind.MERIDIAN_MENU, onChanged)
      "custom_menu" -> dispatchTargetAssignment(fragment, context, prefs, allGestureSlots, keyComboManager, command, TargetKind.CUSTOM_MENU, onChanged)
      "gesture_profile" -> dispatchTargetAssignment(fragment, context, prefs, allGestureSlots, keyComboManager, command, TargetKind.GESTURE_PROFILE, onChanged)
      "app_gesture" -> dispatchTargetAssignment(fragment, context, prefs, allGestureSlots, keyComboManager, command, TargetKind.APP_GESTURE, onChanged)
      else -> showChooseTargetDialog(fragment, context, prefs, allGestureSlots, keyComboManager, command, onChanged)
    }
  }

  private fun pickEdgeGroups(
    context: Context,
    prefs: SharedPreferences,
    title: String,
    groups: List<UnifiedCommandBindings.SlotGroup<com.google.android.accessibility.talkback.gesture.extended.EdgeGesture>>,
    command: Commands.Command,
    onChanged: () -> Unit,
  ) {
    val unassigned = context.getString(R.string.shortcut_value_unassigned)
    showGroupedPickerDialog(
      context = context,
      title = title,
      groups = groups,
      itemLabel = { edge ->
        val current = edge.action(prefs, unassigned)
        val name = UnifiedCommandBindings.edgeSlotLabel(context, edge)
        if (current.isNullOrEmpty() || current == unassigned) name
        else "$name: ${Commands.label(context, current) ?: current}"
      },
      onPicked = { edge ->
        val current = edge.action(prefs, unassigned)
        val slotLabel = UnifiedCommandBindings.edgeSlotLabel(context, edge)
        confirmReplaceIfOccupied(context, slotLabel, current, unassigned, command) {
          UnifiedCommandBindings.assignEdgeGesture(prefs, edge, command.value)
          onChanged()
          announceAssigned(context, slotLabel, command.label)
        }
      },
    )
  }

  fun onCommandAddClicked(
    fragment: TalkbackBaseFragment,
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    keyComboManager: KeyComboManager,
    command: Commands.Command,
    onChanged: () -> Unit,
  ) {
    if (TapTextActions.isSentinel(command.value)) {
      TapTextEditor.show(context, null) { value ->
        val created = Commands.Command(value, TapTextActions.label(context, value) ?: value, null)
        showChooseTargetDialog(
          fragment, context, prefs, allGestureSlots, keyComboManager, created, onChanged,
        )
      }
      return
    }
    showChooseTargetDialog(
      fragment,
      context,
      prefs,
      allGestureSlots,
      keyComboManager,
      command,
      onChanged,
    )
  }

  fun onCommandEditClicked(
    fragment: TalkbackBaseFragment,
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    keyComboManager: KeyComboManager,
    command: Commands.Command,
    bindings: List<BindingEntry>,
    onChanged: () -> Unit,
  ) {
    val editable =
      bindings.filter { it.kind != TargetKind.MERIDIAN_MENU && it.kind != TargetKind.CUSTOM_MENU }
    if (editable.isEmpty()) return
    if (editable.size == 1) {
      editSingleBinding(
        fragment, context, prefs, allGestureSlots, keyComboManager, command, editable[0], onChanged,
      )
      return
    }
    AlertDialog.Builder(context)
      .setTitle(context.getString(R.string.commands_edit_choose_title))
      .setItems(editable.map { it.displayLabel }.toTypedArray()) { _, which ->
        editSingleBinding(
          fragment, context, prefs, allGestureSlots, keyComboManager, command, editable[which], onChanged,
        )
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun editSingleBinding(
    fragment: TalkbackBaseFragment,
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    keyComboManager: KeyComboManager,
    command: Commands.Command,
    entry: BindingEntry,
    onChanged: () -> Unit,
  ) {
    if (entry.kind == TargetKind.KEYBOARD_SHORTCUT) {
      openKeyboardShortcutDialog(context, keyComboManager, command, onChanged)
    } else {
      dispatchTargetAssignment(
        fragment = fragment,
        context = context,
        prefs = prefs,
        allGestureSlots = allGestureSlots,
        keyComboManager = keyComboManager,
        command = command,
        kind = entry.kind,
        onChanged = onChanged,
        onBeforeAssign = {
          UnifiedCommandBindings.removeBinding(context, prefs, keyComboManager, command.value, entry)
        },
      )
    }
  }

  fun onCommandRemoveClicked(
    context: Context,
    prefs: SharedPreferences,
    keyComboManager: KeyComboManager,
    command: Commands.Command,
    bindings: List<BindingEntry>,
    onChanged: () -> Unit,
  ) {
    if (bindings.isEmpty()) return
    if (bindings.size == 1) {
      val entry = bindings[0]
      UnifiedCommandBindings.removeBinding(context, prefs, keyComboManager, command.value, entry)
      onChanged()
      PreferencesActivityUtils.announceText(
        context.getString(R.string.commands_binding_removed, entry.displayLabel),
        context,
      )
      return
    }
    val labels =
      bindings.map { it.displayLabel } + context.getString(R.string.commands_remove_all_bindings)
    AlertDialog.Builder(context)
      .setTitle(context.getString(R.string.commands_remove_choose_title))
      .setItems(labels.toTypedArray()) { _, which ->
        if (which == bindings.size) {
          for (entry in bindings) {
            UnifiedCommandBindings.removeBinding(context, prefs, keyComboManager, command.value, entry)
          }
          onChanged()
          PreferencesActivityUtils.announceText(
            context.getString(R.string.commands_all_bindings_removed, command.label),
            context,
          )
        } else {
          val entry = bindings[which]
          UnifiedCommandBindings.removeBinding(context, prefs, keyComboManager, command.value, entry)
          onChanged()
          PreferencesActivityUtils.announceText(
            context.getString(R.string.commands_binding_removed, entry.displayLabel),
            context,
          )
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  fun showChooseTargetDialog(
    fragment: TalkbackBaseFragment,
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    keyComboManager: KeyComboManager,
    command: Commands.Command,
    onChanged: () -> Unit,
  ) {
    val options = mutableListOf<Pair<TargetKind, String>>()
    options.add(TargetKind.TOUCH_GESTURE to context.getString(R.string.commands_target_touch_gesture))
    if (UnifiedCommandBindings.supportsFingerprintGestures(context)) {
      options.add(
        TargetKind.FINGERPRINT_GESTURE to
          context.getString(R.string.commands_target_fingerprint_gesture)
      )
    }
    options.add(TargetKind.EDGE_GESTURE to context.getString(R.string.commands_target_edge_gesture))
    options.add(TargetKind.BACK_TAP to context.getString(R.string.commands_target_back_tap))
    val keyModel = keyComboManager.keyComboModel
    val canAssignKeyboard =
      UnifiedCommandBindings.isExternalKeyboardEnabled(context, prefs) &&
        keyModel != null &&
        CommandBindings.isCustomizable(context, CommandBindings.keyboardKey(context, keyModel, command))
    if (canAssignKeyboard) {
      options.add(
        TargetKind.KEYBOARD_SHORTCUT to context.getString(R.string.commands_target_keyboard_shortcut)
      )
    }
    options.add(TargetKind.VOLUME_KEY to context.getString(R.string.commands_target_volume_key))
    if (UnifiedCommandBindings.activeFloatingKeySlots(context, prefs).isNotEmpty()) {
      options.add(TargetKind.FLOATING_KEY to context.getString(R.string.commands_target_floating_key))
    }
    options.add(TargetKind.MERIDIAN_MENU to context.getString(R.string.commands_target_meridian_menu))
    if (CustomMenus.menus(context).isNotEmpty()) {
      options.add(TargetKind.CUSTOM_MENU to context.getString(R.string.commands_target_custom_menu))
    }
    if (GestureProfiles.read(prefs).isNotEmpty()) {
      options.add(
        TargetKind.GESTURE_PROFILE to context.getString(R.string.commands_target_gesture_profile)
      )
    }
    if (AppGestures.read(prefs).isNotEmpty()) {
      options.add(TargetKind.APP_GESTURE to context.getString(R.string.commands_target_app_gesture))
    }

    AlertDialog.Builder(context)
      .setTitle(context.getString(R.string.commands_choose_target_title, command.label))
      .setItems(options.map { it.second }.toTypedArray()) { _, which ->
        dispatchTargetAssignment(
          fragment,
          context,
          prefs,
          allGestureSlots,
          keyComboManager,
          command,
          options[which].first,
          onChanged,
        )
      }
      .setPositiveButton(R.string.commands_action_run_now) { _, _ ->
        runCommandNow(context, command)
      }
      .setNeutralButton(R.string.commands_action_pin_home) { _, _ ->
        CommandShortcuts.pinCommand(context, command.value, command.label)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun runCommandNow(context: Context, command: Commands.Command) {
    if (PluginStateCleaner.isUninstalledPluginCommand(context, command.value)) {
      return
    }
    PluginCommands.parseOpen(command.value)?.let { pluginId ->
      if (PluginManager.isInstalled(context, pluginId)) {
        context.startActivity(PluginAppActivity.createIntent(context, pluginId))
      }
      return
    }
    val service = TalkBackService.getInstance()
    if (service == null) {
      Toast.makeText(context, R.string.commands_pin_shortcut_service_inactive, Toast.LENGTH_SHORT).show()
      return
    }
    service.performUnifiedCommand(command.value)
  }

  private fun dispatchTargetAssignment(
    fragment: TalkbackBaseFragment,
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    keyComboManager: KeyComboManager,
    command: Commands.Command,
    kind: TargetKind,
    onChanged: () -> Unit,
    onBeforeAssign: (() -> Unit)? = null,
  ) {
    when (kind) {
      TargetKind.TOUCH_GESTURE -> {
        val slots = UnifiedCommandBindings.filterAvailableTouchSlots(context, prefs, allGestureSlots)
        pickGestureSlot(context, prefs, slots, command, R.string.command_choose_gesture) { slot ->
          onBeforeAssign?.invoke()
          prefs.edit().putString(slot.key, command.value).apply()
          onChanged()
          announceAssigned(context, slot.name.toString(), command.label)
        }
      }
      TargetKind.FINGERPRINT_GESTURE -> {
        val slots =
          allGestureSlots.filter { UnifiedCommandBindings.isFingerprintKey(context, it.key) }
        pickGestureSlot(
          context,
          prefs,
          slots,
          command,
          R.string.commands_target_fingerprint_gesture,
        ) { slot ->
          onBeforeAssign?.invoke()
          prefs.edit().putString(slot.key, command.value).apply()
          onChanged()
          announceAssigned(context, slot.name.toString(), command.label)
        }
      }
      TargetKind.BACK_TAP -> {
        val slots = allGestureSlots.filter { UnifiedCommandBindings.isBackTapKey(context, it.key) }
        pickGestureSlot(context, prefs, slots, command, R.string.commands_target_back_tap) { slot ->
          onBeforeAssign?.invoke()
          prefs.edit().putString(slot.key, command.value).apply()
          onChanged()
          announceAssigned(context, slot.name.toString(), command.label)
        }
      }
      TargetKind.EDGE_GESTURE -> {
        val unassigned = context.getString(R.string.shortcut_value_unassigned)
        val groups = UnifiedCommandBindings.groupEdgeGestures(context)
        showGroupedPickerDialog(
          context = context,
          title = context.getString(R.string.commands_target_edge_gesture),
          groups = groups,
          itemLabel = { edge ->
            val current = edge.action(prefs, unassigned)
            val name = UnifiedCommandBindings.edgeSlotLabel(context, edge)
            if (current.isNullOrEmpty() || current == unassigned) name
            else "$name: ${Commands.label(context, current) ?: current}"
          },
          onPicked = { edge ->
            val current = edge.action(prefs, unassigned)
            val slotLabel = UnifiedCommandBindings.edgeSlotLabel(context, edge)
            confirmReplaceIfOccupied(context, slotLabel, current, unassigned, command) {
              onBeforeAssign?.invoke()
              UnifiedCommandBindings.assignEdgeGesture(prefs, edge, command.value)
              onChanged()
              announceAssigned(context, slotLabel, command.label)
            }
          },
        )
      }
      TargetKind.VOLUME_KEY -> {
        val unassigned = context.getString(R.string.shortcut_value_unassigned)
        val groups = UnifiedCommandBindings.groupVolumeSlots(context)
        showGroupedPickerDialog(
          context = context,
          title = context.getString(R.string.commands_target_volume_key),
          groups = groups,
          itemLabel = { slot ->
            val current = prefs.getString(slot.key, unassigned) ?: unassigned
            if (current.isEmpty() || current == unassigned) slot.label
            else "${slot.label}: ${Commands.label(context, current) ?: current}"
          },
          onPicked = { slot ->
            val current = prefs.getString(slot.key, unassigned) ?: unassigned
            confirmReplaceIfOccupied(context, slot.label, current, unassigned, command) {
              onBeforeAssign?.invoke()
              UnifiedCommandBindings.assignVolumeSlot(prefs, slot.key, command.value)
              onChanged()
              announceAssigned(context, slot.label, command.label)
            }
          },
        )
      }
      TargetKind.FLOATING_KEY -> {
        val activeSlots = UnifiedCommandBindings.activeFloatingKeySlots(context, prefs)
        if (activeSlots.isEmpty()) {
          AlertDialog.Builder(context)
            .setTitle(R.string.commands_target_floating_key)
            .setMessage(R.string.commands_floating_keys_disabled_hint)
            .setPositiveButton(android.R.string.ok, null)
            .show()
          return
        }
        val unassigned = context.getString(R.string.shortcut_value_unassigned)
        val slotLabels = activeSlots.map { entry ->
          val current = FloatingKeySettings.assignedCommand(context, prefs, entry.slot)
          if (current.isEmpty() || current == unassigned) entry.label
          else "${entry.label}: ${Commands.label(context, current) ?: current}"
        }
        AlertDialog.Builder(context)
          .setTitle(R.string.commands_target_floating_key)
          .setItems(slotLabels.toTypedArray()) { _, which ->
            val chosen = activeSlots[which]
            val current = FloatingKeySettings.assignedCommand(context, prefs, chosen.slot)
            confirmReplaceIfOccupied(context, chosen.label, current, unassigned, command) {
              onBeforeAssign?.invoke()
              UnifiedCommandBindings.assignFloatingKeySlot(prefs, chosen.slot, command.value)
              onChanged()
              announceAssigned(context, chosen.label, command.label)
            }
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      }
      TargetKind.KEYBOARD_SHORTCUT -> openKeyboardShortcutDialog(context, keyComboManager, command, onChanged)
      TargetKind.MERIDIAN_MENU -> {
        val currentlyIn = UnifiedCommandBindings.isInMeridianMenu(context, prefs, command.value)
        UnifiedCommandBindings.setInMeridianMenu(context, prefs, command.value, !currentlyIn)
        onChanged()
        PreferencesActivityUtils.announceText(
          context.getString(
            if (!currentlyIn) R.string.commands_added_to_meridian_menu
            else R.string.commands_removed_from_meridian_menu,
            command.label,
          ),
          context,
        )
      }
      TargetKind.CUSTOM_MENU -> {
        val menus = CustomMenus.menus(context)
        if (menus.isEmpty()) {
          AlertDialog.Builder(context)
            .setTitle(R.string.commands_target_custom_menu)
            .setMessage(R.string.commands_no_custom_menus_hint)
            .setPositiveButton(android.R.string.ok, null)
            .show()
          return
        }
        AlertDialog.Builder(context)
          .setTitle(R.string.commands_target_custom_menu)
          .setItems(menus.map { it.name }.toTypedArray()) { _, which ->
            val menu = menus[which]
            CustomMenus.addItem(context, menu.id, command.label, command.value)
            onChanged()
            announceAssigned(context, menu.name, command.label)
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      }
      TargetKind.GESTURE_PROFILE -> {
        val profiles = GestureProfiles.read(prefs)
        if (profiles.isEmpty()) {
          AlertDialog.Builder(context)
            .setTitle(R.string.commands_target_gesture_profile)
            .setMessage(R.string.commands_no_gesture_profiles_hint)
            .setPositiveButton(android.R.string.ok, null)
            .show()
          return
        }
        val touchSlots = UnifiedCommandBindings.filterAvailableTouchSlots(context, prefs, allGestureSlots)
        AlertDialog.Builder(context)
          .setTitle(R.string.commands_target_gesture_profile)
          .setItems(profiles.map { it.name }.toTypedArray()) { _, which ->
            val profile = profiles[which]
            val slotLabels =
              touchSlots.map { slot ->
                val baseKey = UnifiedCommandBindings.stripGestureSetSuffix(slot.key)
                val existing = profile.gestures[baseKey]
                if (existing.isNullOrEmpty()) slot.name.toString()
                else "${slot.name}: ${Commands.label(context, existing) ?: existing}"
              }
            AlertDialog.Builder(context)
              .setTitle(profile.name)
              .setItems(slotLabels.toTypedArray()) { _, slotIdx ->
                val slot = touchSlots[slotIdx]
                val baseKey = UnifiedCommandBindings.stripGestureSetSuffix(slot.key)
                val existing = profile.gestures[baseKey]
                val slotLabel = "${profile.name}: ${slot.name}"
                confirmReplaceIfOccupied(context, slotLabel, existing, "", command) {
                  onBeforeAssign?.invoke()
                  UnifiedCommandBindings.assignToProfile(prefs, profile.id, baseKey, command.value)
                  onChanged()
                  announceAssigned(context, slotLabel, command.label)
                }
              }
              .setNegativeButton(android.R.string.cancel, null)
              .show()
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      }
      TargetKind.APP_GESTURE -> {
        val appsMap = AppGestures.read(prefs)
        if (appsMap.isEmpty()) {
          AlertDialog.Builder(context)
            .setTitle(R.string.commands_target_app_gesture)
            .setMessage(R.string.commands_no_app_gestures_hint)
            .setPositiveButton(android.R.string.ok, null)
            .show()
          return
        }
        val entries = appsMap.entries.toList()
        val touchSlots = UnifiedCommandBindings.filterAvailableTouchSlots(context, prefs, allGestureSlots)
        AlertDialog.Builder(context)
          .setTitle(R.string.commands_target_app_gesture)
          .setItems(entries.map { it.value.name }.toTypedArray()) { _, which ->
            val (pkg, app) = entries[which]
            val slotLabels =
              touchSlots.map { slot ->
                val baseKey = UnifiedCommandBindings.stripGestureSetSuffix(slot.key)
                val existing = app.gestures[baseKey]
                if (existing.isNullOrEmpty()) slot.name.toString()
                else "${slot.name}: ${Commands.label(context, existing) ?: existing}"
              }
            AlertDialog.Builder(context)
              .setTitle(app.name)
              .setItems(slotLabels.toTypedArray()) { _, slotIdx ->
                val slot = touchSlots[slotIdx]
                val baseKey = UnifiedCommandBindings.stripGestureSetSuffix(slot.key)
                val existing = app.gestures[baseKey]
                val slotLabel = "${app.name}: ${slot.name}"
                confirmReplaceIfOccupied(context, slotLabel, existing, "", command) {
                  onBeforeAssign?.invoke()
                  UnifiedCommandBindings.assignToApp(prefs, pkg, app.name, baseKey, command.value)
                  onChanged()
                  announceAssigned(context, slotLabel, command.label)
                }
              }
              .setNegativeButton(android.R.string.cancel, null)
              .show()
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      }
    }
  }

  private fun <T> showGroupedPickerDialog(
    context: Context,
    title: String,
    groups: List<UnifiedCommandBindings.SlotGroup<T>>,
    itemLabel: (T) -> String,
    onPicked: (T) -> Unit,
    onBack: (() -> Unit)? = null,
  ) {
    if (groups.size <= 1 && groups.firstOrNull()?.groups.isNullOrEmpty()) {
      val items = groups.firstOrNull()?.items.orEmpty()
      AlertDialog.Builder(context)
        .setTitle(title)
        .setItems(items.map(itemLabel).toTypedArray()) { _, which -> onPicked(items[which]) }
        .apply {
          if (onBack != null) {
            setNeutralButton(R.string.commands_picker_back_to_groups) { _, _ -> onBack() }
          }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
      return
    }
    val groupLabels =
      groups.map { group ->
        context.getString(R.string.commands_picker_group_count_fmt, group.title, group.items.size)
      }
    AlertDialog.Builder(context)
      .setTitle(title)
      .setItems(groupLabels.toTypedArray()) { _, groupIndex ->
        val chosenGroup = groups[groupIndex]
        if (chosenGroup.groups.isNotEmpty()) {
          showGroupedPickerDialog(
            context,
            chosenGroup.title,
            chosenGroup.groups,
            itemLabel,
            onPicked,
            onBack = {
              showGroupedPickerDialog(context, title, groups, itemLabel, onPicked, onBack)
            },
          )
          return@setItems
        }
        AlertDialog.Builder(context)
          .setTitle(chosenGroup.title)
          .setItems(chosenGroup.items.map(itemLabel).toTypedArray()) { _, itemIndex ->
            onPicked(chosenGroup.items[itemIndex])
          }
          .setNeutralButton(R.string.commands_picker_back_to_groups) { _, _ ->
            showGroupedPickerDialog(context, title, groups, itemLabel, onPicked, onBack)
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      }
      .apply {
        if (onBack != null) {
          setNeutralButton(R.string.commands_picker_back_to_groups) { _, _ -> onBack() }
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun pickGestureSlot(
    context: Context,
    prefs: SharedPreferences,
    slots: List<CommandBindings.GestureSlot>,
    command: Commands.Command,
    titleRes: Int,
    onPicked: (CommandBindings.GestureSlot) -> Unit,
  ) {
    val unassigned = context.getString(R.string.shortcut_value_unassigned)
    val labelForSlot: (CommandBindings.GestureSlot) -> String = { slot ->
      val current = slot.value(context, prefs)
      if (current == unassigned) slot.name.toString()
      else "${slot.name}: ${Commands.label(context, current) ?: current}"
    }
    val confirmAndPick: (CommandBindings.GestureSlot) -> Unit = { slot ->
      val current = slot.value(context, prefs)
      if (current == unassigned || current == command.value) {
        onPicked(slot)
      } else {
        AlertDialog.Builder(context)
          .setMessage(
            context.getString(
              R.string.command_replace_gesture,
              slot.name,
              Commands.label(context, current) ?: current,
              command.label,
            )
          )
          .setPositiveButton(R.string.command_replace) { _, _ -> onPicked(slot) }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      }
    }
    val groups = UnifiedCommandBindings.groupTouchGestureSlots(context, slots)
    if (groups.size > 1) {
      showGroupedPickerDialog(
        context = context,
        title = context.getString(titleRes),
        groups = groups,
        itemLabel = labelForSlot,
        onPicked = confirmAndPick,
      )
      return
    }
    AlertDialog.Builder(context)
      .setTitle(titleRes)
      .setItems(slots.map(labelForSlot).toTypedArray()) { _, which -> confirmAndPick(slots[which]) }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun confirmReplaceIfOccupied(
    context: Context,
    slotName: String,
    current: String?,
    unassigned: String,
    command: Commands.Command,
    onConfirmed: () -> Unit,
  ) {
    if (current.isNullOrEmpty() || current == unassigned || current == command.value) {
      onConfirmed()
      return
    }
    AlertDialog.Builder(context)
      .setMessage(
        context.getString(
          R.string.command_replace_gesture,
          slotName,
          Commands.label(context, current) ?: current,
          command.label,
        )
      )
      .setPositiveButton(R.string.command_replace) { _, _ -> onConfirmed() }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun openKeyboardShortcutDialog(
    context: Context,
    keyComboManager: KeyComboManager,
    command: Commands.Command,
    onChanged: () -> Unit,
  ) {
    val model = keyComboManager.keyComboModel ?: return
    val key = CommandBindings.keyboardKey(context, model, command)
    if (!TalkBackService.isServiceActive()) {
      Toast.makeText(context, R.string.commands_pin_shortcut_service_inactive, Toast.LENGTH_SHORT).show()
      return
    }
    if (!CommandBindings.isCustomizable(context, key)) {
      return
    }
    KeyboardShortcutDialogPreference(context, key, command.label).showInlineDialog { onChanged() }
  }

  fun showResetDialog(
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    keyComboManager: KeyComboManager,
    onChanged: () -> Unit,
  ) {
    val items =
      listOf(
        ResetScope.TOUCH_AND_FINGERPRINT to context.getString(R.string.commands_reset_gestures),
        ResetScope.EDGE_GESTURES to context.getString(R.string.commands_reset_edge),
        ResetScope.BACK_TAP to context.getString(R.string.commands_reset_back_tap),
        ResetScope.KEYBOARD_SHORTCUTS to context.getString(R.string.commands_reset_keyboard),
        ResetScope.VOLUME_KEYS to context.getString(R.string.commands_reset_volume),
        ResetScope.FLOATING_KEYS to context.getString(R.string.commands_reset_floating_keys),
        ResetScope.MERIDIAN_MENU to context.getString(R.string.commands_reset_meridian_menu),
        ResetScope.ALL to context.getString(R.string.commands_reset_all),
      )
    AlertDialog.Builder(context)
      .setTitle(R.string.commands_reset_defaults)
      .setItems(items.map { it.second }.toTypedArray()) { _, which ->
        val (scope, label) = items[which]
        AlertDialog.Builder(context)
          .setTitle(R.string.commands_reset_defaults)
          .setMessage(context.getString(R.string.commands_reset_confirm, label))
          .setPositiveButton(android.R.string.ok) { _, _ ->
            UnifiedCommandBindings.resetBindings(context, prefs, allGestureSlots, keyComboManager, scope)
            onChanged()
            PreferencesActivityUtils.announceText(
              context.getString(R.string.commands_reset_done, label),
              context,
            )
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun announceAssigned(context: Context, slotLabel: String, commandLabel: String) {
    PreferencesActivityUtils.announceText(
      context.getString(R.string.command_gesture_assigned, slotLabel, commandLabel),
      context,
    )
  }
}

/**
 * Returns the gestures that can be assigned, read from the Gestures screen, which [fragment] shows
 * only until it sets its own screen.
 */
internal fun readGestures(fragment: TalkbackBaseFragment): List<CommandBindings.GestureSlot> {
  fragment.addPreferencesFromResource(R.xml.gesture_preferences)
  return CommandBindings.gestures(fragment.requireContext(), fragment.preferenceScreen)
}

internal fun readGestureCategories(fragment: TalkbackBaseFragment): List<CommandBindings.GestureCategory> {
  fragment.addPreferencesFromResource(R.xml.gesture_preferences)
  return CommandBindings.gestureCategories(fragment.requireContext(), fragment.preferenceScreen)
}

