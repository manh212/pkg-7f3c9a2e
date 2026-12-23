/*
 * Copyright 2026 Meridian contributors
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

package com.google.android.accessibility.talkback.preference.base

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SearchView
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.preference.TwoStatePreference
import com.google.android.accessibility.material.preference.AccessibilitySuitePreferenceCategory
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.ItemOrder
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils

abstract class ItemListFragment(xmlResId: Int) : TalkbackBaseFragment(xmlResId) {

  protected abstract val orderKey: String

  @get:StringRes protected abstract val notInListTitle: Int

  protected abstract fun defaultOrder(context: Context): List<String>

  protected open fun hideUnavailable(screen: PreferenceScreen) {}

  protected open fun onMembershipChanged(key: String, inList: Boolean) {}

  private class Item(
    val key: String,
    val title: CharSequence,
    val summary: CharSequence?,
    val group: Int,
    val groupOrder: Int,
  )

  private lateinit var prefs: SharedPreferences
  private val items = LinkedHashMap<String, Item>()
  private val current = ArrayList<String>()
  private var fullOrder: List<String> = emptyList()
  private lateinit var selectAllToggle: Preference
  private lateinit var currentCategory: AccessibilitySuitePreferenceCategory
  private val groups = ArrayList<AccessibilitySuitePreferenceCategory>()
  private var searchQuery = ""
  private var searchView: SearchView? = null

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val context = requireContext()
    val xmlScreen = preferenceScreen
    hideUnavailable(xmlScreen)
    if (FormFactorUtils.isAndroidWear()) {

      collapseCategories()
      return
    }
    prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val defaults = defaultOrder(context)
    val known = defaults.toSet()

    val options = ArrayList<Preference>()
    val enabled = HashSet<String>()
    val groupTitles = ArrayList<CharSequence?>()
    fun read(group: PreferenceGroup, groupIndex: Int) {
      for (i in 0 until group.preferenceCount) {
        val preference = group.getPreference(i)
        when {
          preference is PreferenceGroup -> {
            groupTitles += preference.title
            read(preference, groupTitles.size - 1)
          }
          !preference.isVisible -> {}
          preference is TwoStatePreference && preference.key in known -> {
            items[preference.key] =
              Item(preference.key, preference.title ?: preference.key, preference.summary, groupIndex, i)
            if (preference.isChecked) {
              enabled += preference.key
            }
          }
          else -> options += preference
        }
      }
    }
    read(xmlScreen, -1)
    options.forEach { it.parent?.removePreference(it) }

    fullOrder = ItemOrder.ordered(prefs, orderKey, defaults)
    current.clear()
    current.addAll(fullOrder.filter { it in items && it in enabled })

    val screen = preferenceManager.createPreferenceScreen(context)
    preferenceScreen = screen
    selectAllToggle =
      Preference(context).apply {
        key = "${orderKey}_select_all_toggle"
        isPersistent = false
        isIconSpaceReserved = false
        setOnPreferenceClickListener {
          toggleSelectAll()
          true
        }
      }
    screen.addPreference(selectAllToggle)
    updateSelectAllToggle()
    currentCategory =
      AccessibilitySuitePreferenceCategory(context).apply {
        key = "${orderKey}_current"
        setTitle(R.string.item_list_current)
        isIconSpaceReserved = false
      }
    screen.addPreference(currentCategory)
    current.forEachIndexed { index, key -> currentCategory.addPreference(CurrentRow(context, key, index)) }

    if (options.isNotEmpty()) {
      val optionsCategory =
        PreferenceCategory(context).apply {
          key = "${orderKey}_options"
          setTitle(R.string.item_list_options)
          isIconSpaceReserved = false
        }
      screen.addPreference(optionsCategory)
      options.forEach { optionsCategory.addPreference(it) }
    }

    screen.addPreference(
      PreferenceCategory(context).apply {
        key = "${orderKey}_not_in_list"
        setTitle(notInListTitle)
        isIconSpaceReserved = false
      }
    )
    groupTitles.forEachIndexed { index, title ->
      val group =
        AccessibilitySuitePreferenceCategory(context).apply {
          key = "${orderKey}_group_$index"
          this.title = title
          isIconSpaceReserved = false
        }
      groups += group
      screen.addPreference(group)
    }
    for (item in items.values) {
      if (item.key !in current && item.group >= 0) {
        groups[item.group].addPreference(AvailableRow(context, item))
      }
    }
    for (group in groups) {

      group.setCollapsible(getString(R.string.category_collapsed), getString(R.string.category_expanded))
    }
    currentCategory.setCollapsible(
      getString(R.string.category_collapsed),
      getString(R.string.category_expanded),
    )
    screen.addPreference(
      Preference(context).apply {
        key = "${orderKey}_empty_search"
        title = getString(R.string.menu_item_search_empty)
        isSelectable = false
        isVisible = false
      }
    )
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View {
    val preferences = super.onCreateView(inflater, container, savedInstanceState)
    if (FormFactorUtils.isAndroidWear()) return preferences
    searchQuery = savedInstanceState?.getString("menu_item_search_query") ?: searchQuery
    val wrapper = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
    val search =
      SearchView(requireContext()).apply {
        isIconifiedByDefault = false
        queryHint = getString(R.string.menu_item_search_hint)
        setQuery(searchQuery, false)
        clearFocus()
        setOnQueryTextListener(
          object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
              clearFocus()
              return true
            }

            override fun onQueryTextChange(query: String): Boolean {
              searchQuery = query
              filterItems()
              return true
            }
          }
        )
      }
    searchView = search
    wrapper.addView(
      search,
      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
    )
    wrapper.addView(
      preferences,
      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
    )
    filterItems()
    return wrapper
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString("menu_item_search_query", searchQuery)
  }

  override fun onDestroyView() {
    searchView = null
    super.onDestroyView()
  }

  private fun filterItems() {
    if (!::currentCategory.isInitialized) return
    val searching = SearchMatcher.normalize(searchQuery).isNotEmpty()
    for (index in 0 until preferenceScreen.preferenceCount) {
      val category = preferenceScreen.getPreference(index)
      if (category !is PreferenceGroup) continue
      var matches = 0
      for (rowIndex in 0 until category.preferenceCount) {
        val row = category.getPreference(rowIndex)
        val visible =
          !searching || SearchMatcher.matches(searchQuery, "${row.title} ${row.summary ?: ""}")
        row.isVisible = visible
        if (visible) matches++
      }
      category.isVisible = !searching || matches > 0
      if (searching && category is AccessibilitySuitePreferenceCategory) {
        category.setCollapsed(false)
      }
    }
    preferenceScreen.findPreference<Preference>("${orderKey}_empty_search")?.isVisible =
      searching && (0 until preferenceScreen.preferenceCount).none {
        val category = preferenceScreen.getPreference(it)
        category is PreferenceGroup && category.isVisible
      }
  }

  private fun title(key: String): CharSequence = items[key]?.title ?: key

  private fun updateSelectAllToggle() {
    if (!::selectAllToggle.isInitialized) return
    selectAllToggle.setTitle(
      if (current.isNotEmpty()) R.string.item_list_deselect_all else R.string.item_list_select_all
    )
  }

  private fun toggleSelectAll() {
    val context = requireContext()
    if (current.isNotEmpty()) {
      val removed = ArrayList(current)
      current.clear()
      save()
      prefs.edit { removed.forEach { putBoolean(it, false) } }
      currentCategory.removeAll()
      for (key in removed) {
        onMembershipChanged(key, false)
        items[key]?.let { item ->
          if (item.group >= 0) {
            addRow(groups[item.group], AvailableRow(context, item))
          }
        }
      }
      updateSelectAllToggle()
      filterItems()
      focusAfterChange(selectAllToggle, getString(R.string.item_list_deselected_all))
    } else {
      val toAdd = fullOrder.filter { it in items } + items.keys.filter { it !in fullOrder }
      current.clear()
      current.addAll(toAdd)
      save()
      prefs.edit { toAdd.forEach { putBoolean(it, true) } }
      for (group in groups) {
        group.removeAll()
      }
      currentCategory.removeAll()
      toAdd.forEachIndexed { index, key ->
        onMembershipChanged(key, true)
        addRow(currentCategory, CurrentRow(context, key, index))
      }
      updateSelectAllToggle()
      filterItems()
      focusAfterChange(selectAllToggle, getString(R.string.item_list_selected_all))
    }
  }

  private fun save() {
    fullOrder = current + fullOrder.filter { it !in current }
    ItemOrder.save(prefs, orderKey, fullOrder)
  }

  private fun add(item: Item, row: Preference) {
    val group = row.parent
    val index = group?.let { (0 until it.preferenceCount).indexOfFirst { i -> it.getPreference(i) == row } } ?: -1
    group?.removePreference(row)
    current += item.key
    save()
    prefs.edit { putBoolean(item.key, true) }
    onMembershipChanged(item.key, true)
    addRow(currentCategory, CurrentRow(requireContext(), item.key, current.size - 1))
    updateSelectAllToggle()
    val announcement = getString(R.string.quick_settings_added, item.title)
    filterItems()

    val next = group?.takeIf { it.preferenceCount > 0 }?.getPreference(minOf(index, group.preferenceCount - 1))
    focusAfterChange(
      if (searchQuery.isNotBlank()) currentCategory.findPreference(rowKey(item.key)) else next ?: group,
      announcement,
    )
  }

  private fun remove(key: String) {
    val index = current.indexOf(key)
    if (index < 0) {
      return
    }
    current.removeAt(index)
    save()
    prefs.edit { putBoolean(key, false) }
    onMembershipChanged(key, false)
    currentCategory.findPreference<Preference>(rowKey(key))?.let { currentCategory.removePreference(it) }
    renumber()
    items[key]?.let { item ->
      if (item.group >= 0) {
        addRow(groups[item.group], AvailableRow(requireContext(), item))
      }
    }
    updateSelectAllToggle()
    val announcement = getString(R.string.quick_settings_removed, title(key))
    filterItems()
    val next =
      current.getOrNull(minOf(index, current.size - 1))?.let {
        currentCategory.findPreference<Preference>(rowKey(it))
      }
    focusAfterChange(
      if (searchQuery.isNotBlank()) {
        items[key]?.takeIf { it.group >= 0 }?.let {
          groups[it.group].findPreference("${orderKey}_available_${it.key}")
        }
      } else {
        next ?: currentCategory
      },
      announcement,
    )
  }

  private fun move(key: String, offset: Int): Boolean {
    val from = current.indexOf(key)
    val to = from + offset
    if (from < 0 || to !in current.indices) {
      return false
    }
    current.add(to, current.removeAt(from))
    save()
    renumber()
    focusAfterChange(
      currentCategory.findPreference(rowKey(key)),
      positionText(listView ?: return true, to, current.size),
    )
    return true
  }

  private fun addRow(category: AccessibilitySuitePreferenceCategory, row: Preference) {
    val collapsed = category.isCollapsed
    if (collapsed) {
      category.setCollapsed(false)
    }
    category.addPreference(row)
    if (collapsed) {
      category.setCollapsed(true)
    }
  }

  private fun renumber() {
    current.forEachIndexed { index, key ->
      currentCategory.findPreference<Preference>(rowKey(key))?.order = index
    }
  }

  private fun chooseReplacement(key: String) {
    val available = items.values.filter { it.group >= 0 && it.key !in current }
    CustomMenuEditorFragment.showPicker(
      requireContext(), R.string.menu_replace_item, available.map { it.title.toString() },
    ) { selected ->
      val replacement = available[selected]
      val index = current.indexOf(key)
      if (index < 0 || replacement.key in current || view == null) return@showPicker
      val old = items[key] ?: return@showPicker
      val oldRow = currentCategory.findPreference<Preference>(rowKey(key)) ?: return@showPicker
      val group = groups[replacement.group]
      val candidate = group.findPreference<Preference>("${orderKey}_available_${replacement.key}")
        ?: return@showPicker
      current[index] = replacement.key
      fullOrder = current + fullOrder.filter { it !in current }
      prefs.edit {
        putBoolean(key, false)
        putBoolean(replacement.key, true)
        putString(orderKey, fullOrder.joinToString(","))
      }
      onMembershipChanged(key, false)
      onMembershipChanged(replacement.key, true)
      group.removePreference(candidate)
      currentCategory.removePreference(oldRow)
      if (old.group >= 0) addRow(groups[old.group], AvailableRow(requireContext(), old))
      val row = CurrentRow(requireContext(), replacement.key, index)
      currentCategory.setCollapsed(false)
      currentCategory.addPreference(row)
      if (searchQuery.isNotBlank()) {
        searchQuery = ""
        searchView?.setQuery("", false)
      }
      filterItems()
      focusAfterChange(row, getString(R.string.menu_item_replaced, replacement.title))
    }
  }

  private fun showActions(key: String) {
    val index = current.indexOf(key)
    val actions = ArrayList<Pair<Int, () -> Unit>>()
    if (index > 0) actions += R.string.action_move_up to { move(key, -1) }
    if (index in 0 until current.size - 1) actions += R.string.action_move_down to { move(key, 1) }
    if (orderKey == ItemOrder.SANDFLY_MENU_KEY) {
      actions += R.string.menu_replace_item to { chooseReplacement(key) }
    }
    actions += R.string.quick_settings_remove to { remove(key) }
    AlertDialog.Builder(requireContext())
      .setTitle(title(key))
      .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, which ->
        actions[which].second()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun focusAfterChange(preference: Preference?, announcement: String?) {
    val list = listView ?: return
    list.post {
      list.addOnLayoutChangeListener(
        object : View.OnLayoutChangeListener {
          override fun onLayoutChange(
            v: View,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            oldLeft: Int,
            oldTop: Int,
            oldRight: Int,
            oldBottom: Int,
          ) {
            list.removeOnLayoutChangeListener(this)
            val adapter = list.adapter as? PreferenceGroup.PreferencePositionCallback
            val position = preference?.let { adapter?.getPreferenceAdapterPosition(it) } ?: -1
            if (position >= 0) {
              if (list.findViewHolderForAdapterPosition(position) == null) {
                list.scrollToPosition(position)
                focusRowWithRetry(list, position, announcement, 3)
                return
              }
              list
                .findViewHolderForAdapterPosition(position)
                ?.itemView
                ?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
            announcement?.let { announce(list, it) }
          }
        }
      )
      list.requestLayout()
    }
  }

  private fun focusRowWithRetry(
    list: androidx.recyclerview.widget.RecyclerView,
    position: Int,
    announcement: String?,
    remainingAttempts: Int,
  ) {
    list.post {
      val holder = list.findViewHolderForAdapterPosition(position)
      if (holder == null && remainingAttempts > 0) {
        focusRowWithRetry(list, position, announcement, remainingAttempts - 1)
        return@post
      }
      holder?.itemView?.performAccessibilityAction(
        AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
        null,
      )
      announcement?.let { announce(list, it) }
    }
  }

  private fun rowKey(key: String) = "${orderKey}_row_$key"

  private inner class CurrentRow(context: Context, private val itemKey: String, index: Int) :
    CheckBoxPreference(context) {
    init {
      key = rowKey(itemKey)
      isPersistent = false
      isIconSpaceReserved = false
      isChecked = true
      order = index
      title = title(itemKey)
      summary = items[itemKey]?.summary
      setOnPreferenceChangeListener { _, _ ->
        remove(itemKey)
        false
      }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
      super.onBindViewHolder(holder)

      val row = holder.itemView
      setMoveActions(row, current.indexOf(itemKey), current.size) { move(itemKey, it) }
      if (orderKey == ItemOrder.SANDFLY_MENU_KEY) {
        val label = getString(R.string.menu_replace_item)
        ViewCompat.replaceAccessibilityAction(
          row, AccessibilityActionCompat(R.id.accessibility_custom_action_3, label), label,
        ) { _, _ ->
          chooseReplacement(itemKey)
          true
        }
      }
      val removeText = getString(R.string.quick_settings_remove)
      ViewCompat.replaceAccessibilityAction(
        row,
        AccessibilityActionCompat(R.id.accessibility_custom_action_2, removeText),
        removeText,
      ) { _, _ ->
        remove(itemKey)
        true
      }
    }
  }

  private inner class AvailableRow(context: Context, private val item: Item) :
    CheckBoxPreference(context) {
    init {
      key = "${orderKey}_available_${item.key}"
      isPersistent = false
      isIconSpaceReserved = false
      isChecked = false
      order = item.groupOrder
      title = item.title
      summary = item.summary
      setOnPreferenceChangeListener { _, _ ->
        add(item, this)
        false
      }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
      super.onBindViewHolder(holder)

      ITEM_ACTIONS.forEach { ViewCompat.removeAccessibilityAction(holder.itemView, it) }
    }
  }

  private companion object {
    val ITEM_ACTIONS =
      listOf(
        R.id.accessibility_custom_action_0,
        R.id.accessibility_custom_action_1,
        R.id.accessibility_custom_action_2,
        R.id.accessibility_custom_action_3,
      )
  }
}
