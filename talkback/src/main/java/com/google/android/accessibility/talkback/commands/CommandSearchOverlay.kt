package com.google.android.accessibility.talkback.commands

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.preference.PreferenceManager
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.PluginAppActivity
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.appstore.PluginStateCleaner
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.preference.base.AccessibleSearchBar
import com.google.android.accessibility.talkback.preference.base.SearchMatcher
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.material.MaterialComponentUtils
import com.google.android.accessibility.utils.preference.PreferencesActivity
import java.text.Collator
import java.util.Locale

object CommandSearchOverlay {

  private data class FilterOption(
    val id: String,
    val title: String,
    val displayLabel: String,
  )

  private var activeSearchDialog: AlertDialog? = null
  private var activeSecondaryDialog: AlertDialog? = null

  @JvmStatic
  fun dismissAll() {
    runCatching { activeSecondaryDialog?.dismiss() }
    activeSecondaryDialog = null
    runCatching { activeSearchDialog?.dismiss() }
    activeSearchDialog = null
  }

  @JvmStatic
  fun show(context: Context) {
    val mainHandler = Handler(Looper.getMainLooper())
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { show(context) }
      return
    }
    dismissAll()

    val themed = themedContext(context)
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val allGestureSlots = loadGestureSlots(themed)
    val keyComboManager = CommandBindings.keyComboManager(context)
    val categories =
      UnifiedCommandBindings.filterVisibleCategories(context, prefs, Commands.categories(context))
    val mergedGroups = CommandSearchState.buildMergedGroups(context, categories)
    val staticCommands = categories.flatMap { it.commands }
    val bindingIndex =
      UnifiedCommandBindings.buildBindingIndex(
        context,
        prefs,
        allGestureSlots,
        keyComboManager,
        staticCommands,
      )
    val tapTextCommands = UnifiedCommandBindings.collectTapTextCommands(context, bindingIndex)
    val externalKeyboardEnabled = UnifiedCommandBindings.isExternalKeyboardEnabled(context, prefs)
    val items =
      buildSearchableItems(
        context = context,
        categories = categories,
        mergedGroups = mergedGroups,
        tapTextCommands = tapTextCommands,
        bindingIndex = bindingIndex,
      )

    var searchQuery = ""
    var selectedGroupId = CommandSearchState.FILTER_ALL_KEY
    var selectedTargetFilterId = CommandSearchState.TARGET_FILTER_ALL
    var sortMode = CommandSearchState.getSortMode(prefs)
    var displayedItems: List<CommandSearchState.SearchableCommandItem> = emptyList()

    val groupOptions = buildGroupFilterOptions(context, items, externalKeyboardEnabled)
    val targetOptions = buildTargetFilterOptions(context, prefs, allGestureSlots)

    val density = themed.resources.displayMetrics.density
    val horizontalPad = (16 * density).toInt()
    val verticalPad = (8 * density).toInt()

    val searchInput =
      AccessibleSearchBar(themed).apply {
        setHint(themed.getString(R.string.command_search_hint))
      }

    val groupFilterButton =
      createDropdownButton(
        context = themed,
        label = themed.getString(R.string.command_search_group_filter_label),
      )

    val targetFilterButton =
      createDropdownButton(
        context = themed,
        label = themed.getString(R.string.command_search_target_filter_label),
      )

    val sortButton =
      Button(themed).apply {
        isAllCaps = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
      }

    val emptyView =
      TextView(themed).apply {
        text = themed.getString(R.string.commands_no_results)
        setPadding(horizontalPad, verticalPad * 2, horizontalPad, verticalPad * 2)
        visibility = View.GONE
      }

    val listView =
      ListView(themed).apply {
        isFocusable = true
        dividerHeight = (1 * density).toInt().coerceAtLeast(1)
      }

    lateinit var refreshList: () -> Unit

    val adapter =
      object :
        ArrayAdapter<CommandSearchState.SearchableCommandItem>(
          themed,
          android.R.layout.simple_list_item_2,
          android.R.id.text1,
          mutableListOf(),
        ) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
          val row = super.getView(position, convertView, parent)
          val item = getItem(position) ?: return row
          val titleView = row.findViewById<TextView>(android.R.id.text1)
          val summaryView = row.findViewById<TextView>(android.R.id.text2)
          titleView.text = item.command.label
          if (item.bindingsSummary.isNotEmpty()) {
            summaryView.text = item.bindingsSummary
            summaryView.visibility = View.VISIBLE
          } else {
            summaryView.text = ""
            summaryView.visibility = View.GONE
          }
          attachRowCustomActions(
            row = row,
            context = context,
            themed = themed,
            prefs = prefs,
            command = item.command,
            onStateChanged = { refreshList() },
          )
          return row
        }
      }
    listView.adapter = adapter

    fun updateFilterButtons() {
      val groupText =
        groupOptions.firstOrNull { it.id == selectedGroupId }?.displayLabel
          ?: groupOptions.firstOrNull()?.displayLabel.orEmpty()
      updateDropdownButton(
        button = groupFilterButton,
        label = themed.getString(R.string.command_search_group_filter_label),
        selectedText = groupText,
      )
      val targetText =
        targetOptions.firstOrNull { it.id == selectedTargetFilterId }?.displayLabel
          ?: targetOptions.firstOrNull()?.displayLabel.orEmpty()
      updateDropdownButton(
        button = targetFilterButton,
        label = themed.getString(R.string.command_search_target_filter_label),
        selectedText = targetText,
      )
      val sortLabel = themed.getString(R.string.command_search_sort_label)
      val sortChoiceLabel =
        if (sortMode == CommandSearchSortMode.RECENT) {
          themed.getString(R.string.command_search_sort_recent)
        } else {
          themed.getString(R.string.command_search_sort_default)
        }
      sortButton.text = "$sortLabel: $sortChoiceLabel"
    }

    var lastDisplayedKeys: List<String>? = null
    refreshList = {
      val recent = CommandSearchState.getRecentCommands(prefs)
      val nextItems =
        CommandSearchState.filterAndSort(
          items = items,
          query = searchQuery,
          selectedGroupId = selectedGroupId,
          selectedTargetFilterId = selectedTargetFilterId,
          allGestureSlots = allGestureSlots,
          sortMode = sortMode,
          recentOrder = recent,
          externalKeyboardEnabled = externalKeyboardEnabled,
        )
      val nextKeys = nextItems.map { it.command.value + "|" + it.bindingsSummary }
      displayedItems = nextItems
      if (nextKeys != lastDisplayedKeys) {
        lastDisplayedKeys = nextKeys
        adapter.clear()
        adapter.addAll(displayedItems)
        adapter.notifyDataSetChanged()
      }
      emptyView.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE
      listView.visibility = if (displayedItems.isEmpty()) View.GONE else View.VISIBLE
      updateFilterButtons()
    }

    searchInput.setListener(
      object : AccessibleSearchBar.Listener {
        override fun onQuerySubmitted(query: String) {
          searchInput.dismissKeyboard()
        }

        override fun onQueryChanged(query: String) {
          if (searchQuery != query) {
            searchQuery = query
            refreshList()
          }
        }
      }
    )

    groupFilterButton.setOnClickListener {
      val labels = groupOptions.map { it.displayLabel }.toTypedArray()
      val checkedIndex = groupOptions.indexOfFirst { it.id == selectedGroupId }.coerceAtLeast(0)
      val picker =
        MaterialComponentUtils.alertDialogBuilder(themed)
          .setTitle(R.string.command_search_group_filter_label)
          .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
            val chosen = groupOptions.getOrNull(which)
            if (chosen != null) {
              selectedGroupId = chosen.id
              refreshList()
            }
            dialog.dismiss()
          }
          .setNegativeButton(android.R.string.cancel, null)
          .create()
      showSecondaryOverlay(picker)
    }

    targetFilterButton.setOnClickListener {
      val labels = targetOptions.map { it.displayLabel }.toTypedArray()
      val checkedIndex =
        targetOptions.indexOfFirst { it.id == selectedTargetFilterId }.coerceAtLeast(0)
      val picker =
        MaterialComponentUtils.alertDialogBuilder(themed)
          .setTitle(R.string.command_search_target_filter_label)
          .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
            val chosen = targetOptions.getOrNull(which)
            if (chosen != null) {
              selectedTargetFilterId = chosen.id
              refreshList()
            }
            dialog.dismiss()
          }
          .setNegativeButton(android.R.string.cancel, null)
          .create()
      showSecondaryOverlay(picker)
    }

    sortButton.setOnClickListener {
      val sortChoices =
        arrayOf(
          themed.getString(R.string.command_search_sort_recent),
          themed.getString(R.string.command_search_sort_default),
        )
      val checkedIndex = if (sortMode == CommandSearchSortMode.RECENT) 0 else 1
      val picker =
        MaterialComponentUtils.alertDialogBuilder(themed)
          .setTitle(R.string.command_search_sort_label)
          .setSingleChoiceItems(sortChoices, checkedIndex) { dialog, which ->
            sortMode =
              if (which == 0) CommandSearchSortMode.RECENT else CommandSearchSortMode.DEFAULT
            CommandSearchState.setSortMode(prefs, sortMode)
            refreshList()
            dialog.dismiss()
          }
          .setNegativeButton(android.R.string.cancel, null)
          .create()
      showSecondaryOverlay(picker)
    }

    listView.setOnItemClickListener { _, _, position, _ ->
      val item = displayedItems.getOrNull(position) ?: return@setOnItemClickListener
      when (CommandSearchState.getRememberedAction(prefs)) {
        CommandSearchClickAction.RUN -> executeCommand(context, prefs, item.command)
        CommandSearchClickAction.ASSIGN -> openAssignCommand(context, item.command)
        CommandSearchClickAction.ASK ->
          showActionChoiceDialog(themed, context, prefs, item.command)
      }
    }

    listView.setOnItemLongClickListener { _, _, position, _ ->
      val item = displayedItems.getOrNull(position) ?: return@setOnItemLongClickListener true
      showActionChoiceDialog(themed, context, prefs, item.command)
      true
    }

    val listHeight = (themed.resources.displayMetrics.heightPixels * 0.42f).toInt()
    val container =
      LinearLayout(themed).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(horizontalPad, verticalPad, horizontalPad, 0)
        addView(
          searchInput,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ),
        )
        addView(
          groupFilterButton,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ).apply { topMargin = verticalPad / 2 },
        )
        addView(
          targetFilterButton,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ).apply { topMargin = verticalPad / 2 },
        )
        addView(
          sortButton,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ).apply { topMargin = verticalPad / 2 },
        )
        addView(
          emptyView,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ),
        )
        addView(
          listView,
          LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight, 1f).apply {
            topMargin = verticalPad / 2
          },
        )
      }

    refreshList()

    val dialog =
      MaterialComponentUtils.alertDialogBuilder(themed)
        .setTitle(R.string.command_search_title)
        .setView(container)
        .setNegativeButton(R.string.command_search_close, null)
        .create()

    val talkBack = (context as? TalkBackService) ?: TalkBackService.getInstance()
    dialog.setOnDismissListener {
      talkBack?.unregisterDialog(dialog)
      if (activeSearchDialog === dialog) {
        activeSearchDialog = null
      }
      runCatching { activeSecondaryDialog?.dismiss() }
      activeSecondaryDialog = null
    }

    activeSearchDialog = dialog
    talkBack?.registerDialog(dialog, true)
    dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    val shown = runCatching { dialog.show() }.isSuccess
    if (!shown) {
      talkBack?.unregisterDialog(dialog)
      activeSearchDialog = null
      return
    }
    dialog.window?.clearFlags(
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
    )
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
  }

  private fun showActionChoiceDialog(
    themed: Context,
    context: Context,
    prefs: SharedPreferences,
    command: Commands.Command,
  ) {
    val density = themed.resources.displayMetrics.density
    val horizontalPad = (20 * density).toInt()
    val verticalPad = (8 * density).toInt()

    val rememberCheckBox =
      CheckBox(themed).apply {
        text = themed.getString(R.string.command_search_remember_choice)
        isChecked = CommandSearchState.getRememberedAction(prefs) != CommandSearchClickAction.ASK
      }

    val runButton =
      Button(themed).apply {
        text = themed.getString(R.string.command_search_action_run)
        isAllCaps = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
      }

    val assignButton =
      Button(themed).apply {
        text = themed.getString(R.string.command_search_action_assign)
        isAllCaps = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
      }

    val content =
      LinearLayout(themed).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(horizontalPad, verticalPad, horizontalPad, verticalPad)
        addView(
          runButton,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ),
        )
        addView(
          assignButton,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ).apply { topMargin = verticalPad },
        )
        addView(
          rememberCheckBox,
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          ).apply { topMargin = verticalPad * 2 },
        )
      }

    val choiceDialog =
      MaterialComponentUtils.alertDialogBuilder(themed)
        .setTitle(command.label)
        .setView(content)
        .setNegativeButton(android.R.string.cancel, null)
        .create()

    runButton.setOnClickListener {
      if (rememberCheckBox.isChecked) {
        CommandSearchState.setRememberedAction(prefs, CommandSearchClickAction.RUN)
      } else {
        CommandSearchState.clearRememberedAction(prefs)
      }
      choiceDialog.dismiss()
      executeCommand(context, prefs, command)
    }

    assignButton.setOnClickListener {
      if (rememberCheckBox.isChecked) {
        CommandSearchState.setRememberedAction(prefs, CommandSearchClickAction.ASSIGN)
      } else {
        CommandSearchState.clearRememberedAction(prefs)
      }
      choiceDialog.dismiss()
      openAssignCommand(context, command)
    }

    showSecondaryOverlay(choiceDialog)
  }

  private fun executeCommand(
    context: Context,
    prefs: SharedPreferences,
    command: Commands.Command,
  ) {
    val commandValue = command.value
    if (commandValue.isEmpty() || commandValue == ExtendedCommandActions.ACTION_COMMAND_SEARCH) {
      return
    }
    dismissAll()
    if (PluginStateCleaner.isUninstalledPluginCommand(context, commandValue)) {
      return
    }
    CommandSearchState.recordRecentCommand(prefs, commandValue)

    PluginCommands.parseOpen(commandValue)?.let { pluginId ->
      if (PluginManager.isInstalled(context, pluginId)) {
        val intent =
          PluginAppActivity.createIntent(context, pluginId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
      }
      return
    }

    val service = TalkBackService.getInstance()
    if (service == null) {
      Toast.makeText(context, R.string.command_search_service_inactive, Toast.LENGTH_SHORT).show()
      return
    }

    Handler(Looper.getMainLooper()).postDelayed(
      {
        TalkBackService.getInstance()?.performUnifiedCommand(commandValue)
      },
      120L,
    )
  }

  private fun openAssignCommand(context: Context, command: Commands.Command) {
    dismissAll()
    val args =
      Bundle().apply {
        putString(CommandsFragment.ARG_COMMAND_VALUE, command.value)
        putString(CommandsFragment.ARG_SEARCH_QUERY, command.label)
      }
    val intent =
      Intent(context, TalkBackPreferencesActivity.TalkBackSubSettings::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        putExtra(PreferencesActivity.FRAGMENT_NAME, CommandsFragment::class.java.name)
        putExtra(PreferencesActivity.FRAGMENT_ARGS, args)
      }
    runCatching { context.startActivity(intent) }
  }

  private fun attachRowCustomActions(
    row: View,
    context: Context,
    themed: Context,
    prefs: SharedPreferences,
    command: Commands.Command,
    onStateChanged: () -> Unit,
  ) {
    val existingIds = (row.getTag(R.id.command_search_custom_actions_tag) as? IntArray)
    if (existingIds != null) {
      for (id in existingIds) {
        ViewCompat.removeAccessibilityAction(row, id)
      }
    }
    val addedIds = mutableListOf<Int>()
    addedIds +=
      ViewCompat.addAccessibilityAction(
        row,
        themed.getString(R.string.command_search_action_run),
      ) { _, _ ->
        executeCommand(context, prefs, command)
        true
      }
    addedIds +=
      ViewCompat.addAccessibilityAction(
        row,
        themed.getString(R.string.command_search_action_assign),
      ) { _, _ ->
        openAssignCommand(context, command)
        true
      }
    if (CommandSearchState.getRememberedAction(prefs) != CommandSearchClickAction.ASK) {
      addedIds +=
        ViewCompat.addAccessibilityAction(
          row,
          themed.getString(R.string.command_search_reset_remembered),
        ) { _, _ ->
          CommandSearchState.clearRememberedAction(prefs)
          onStateChanged()
          true
        }
    }
    row.setTag(R.id.command_search_custom_actions_tag, addedIds.toIntArray())
  }

  private fun showSecondaryOverlay(dialog: AlertDialog) {
    runCatching { activeSecondaryDialog?.dismiss() }
    activeSecondaryDialog = dialog
    dialog.setOnDismissListener {
      if (activeSecondaryDialog === dialog) {
        activeSecondaryDialog = null
      }
    }
    dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    runCatching { dialog.show() }.onFailure { activeSecondaryDialog = null }
  }

  private fun createDropdownButton(context: Context, label: String): Button =
    Button(context).apply {
      isAllCaps = false
      gravity = Gravity.START or Gravity.CENTER_VERTICAL
      accessibilityDelegate =
        object : View.AccessibilityDelegate() {
          override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Spinner::class.java.name
          }
        }
      contentDescription = label
    }

  private fun updateDropdownButton(button: Button, label: String, selectedText: String) {
    button.text = "$label: $selectedText"
    button.contentDescription = "$label, $selectedText"
  }

  @SuppressLint("RestrictedApi")
  private fun loadGestureSlots(context: Context): List<CommandBindings.GestureSlot> =
    runCatching {
      val manager = PreferenceManager(context)
      val screen = manager.inflateFromResource(context, R.xml.gesture_preferences, null)
      CommandBindings.gestures(context, screen) + CommandBindings.arrowKeys(context)
    }.getOrElse { emptyList() }

  private fun buildSearchableItems(
    context: Context,
    categories: List<Commands.Category>,
    mergedGroups: List<CommandSearchState.MergedGroup>,
    tapTextCommands: List<Commands.Command>,
    bindingIndex: Map<String, List<UnifiedCommandBindings.BindingEntry>>,
  ): List<CommandSearchState.SearchableCommandItem> {
    val groupByCommandValue = HashMap<String, CommandSearchState.MergedGroup>()
    for (group in mergedGroups) {
      for (cmd in group.commands) {
        groupByCommandValue.putIfAbsent(cmd.value, group)
      }
    }
    val nonAppCommands =
      categories
        .filter { it.titleRes != R.string.shortcut_title_open_app }
        .flatMap { it.commands } + tapTextCommands
    val openAppCommands =
      categories
        .filter { it.titleRes == R.string.shortcut_title_open_app }
        .flatMap { it.commands }
    val ordered = nonAppCommands + openAppCommands
    val tapTextTitle = context.getString(R.string.tap_text_title)
    val seen = HashSet<String>(ordered.size)
    val result = ArrayList<CommandSearchState.SearchableCommandItem>(ordered.size)
    for (cmd in ordered) {
      if (cmd.value == ExtendedCommandActions.ACTION_COMMAND_SEARCH) continue
      if (!seen.add(cmd.value)) continue
      val group = groupByCommandValue[cmd.value]
      val groupId = group?.id ?: CommandSearchState.FILTER_TAP_TEXT_KEY
      val groupTitle = group?.title ?: tapTextTitle
      val sourceIds = group?.sourceCategoryIds ?: setOf(CommandSearchState.FILTER_TAP_TEXT_KEY)
      val bindings = bindingIndex[cmd.value].orEmpty()
      val bindingsSummary = bindings.joinToString(", ") { it.displayLabel }
      val searchableText =
        SearchMatcher.normalize(
          cmd.label + " " + groupTitle + " " + bindings.joinToString(" ") { it.displayLabel }
        )
      result +=
        CommandSearchState.SearchableCommandItem(
          command = cmd,
          groupId = groupId,
          groupTitle = groupTitle,
          sourceCategoryIds = sourceIds,
          searchableText = searchableText,
          bindings = bindings,
          bindingsSummary = bindingsSummary,
          defaultOrder = result.size,
        )
    }
    return result
  }

  private fun buildGroupFilterOptions(
    context: Context,
    items: List<CommandSearchState.SearchableCommandItem>,
    externalKeyboardEnabled: Boolean,
  ): List<FilterOption> {
    val visibleItems =
      items.filter { externalKeyboardEnabled || !it.command.value.startsWith(Commands.KEYBOARD_PREFIX) }
    val countsByGroup = LinkedHashMap<String, Pair<String, Int>>()
    for (item in visibleItems) {
      val existing = countsByGroup[item.groupId]
      countsByGroup[item.groupId] = item.groupTitle to ((existing?.second ?: 0) + 1)
    }
    val viCollator = Collator.getInstance(Locale("vi", "VN")).apply { strength = Collator.PRIMARY }
    val entries =
      countsByGroup.entries
        .map { (id, pair) ->
          FilterOption(
            id = id,
            title = pair.first,
            displayLabel = context.getString(R.string.commands_filter_group_count, pair.first, pair.second),
          )
        }
        .sortedWith { a, b -> viCollator.compare(a.title, b.title) }
    val allLabel = context.getString(R.string.commands_filter_all, visibleItems.size)
    return buildList {
      add(FilterOption(CommandSearchState.FILTER_ALL_KEY, allLabel, allLabel))
      addAll(entries)
    }
  }

  private fun buildTargetFilterOptions(
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
  ): List<FilterOption> {
    val allLabel = context.getString(R.string.command_search_target_filter_all)
    return buildList {
      add(FilterOption(CommandSearchState.TARGET_FILTER_ALL, allLabel, allLabel))
      for (opt in UnifiedCommandBindings.availableTargetOptions(context, prefs, allGestureSlots)) {
        add(FilterOption(opt.id, opt.label, opt.label))
      }
    }
  }

  private fun themedContext(context: Context): Context =
    if (context is android.app.Activity) context
    else ContextThemeWrapper(context, R.style.TalkbackBaseTheme)
}
