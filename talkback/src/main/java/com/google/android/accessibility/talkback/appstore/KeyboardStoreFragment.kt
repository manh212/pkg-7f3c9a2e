package com.google.android.accessibility.talkback.appstore

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.update.Updater
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.text.Normalizer
import java.util.Locale

class KeyboardStoreFragment : Fragment() {
  private enum class Tab {
    APPS,
    UTILITIES,
    INSTALLED,
    MY_APPS,
  }

  internal enum class SortMode(val labelRes: Int) {
    DEFAULT(R.string.keyboard_store_sort_default),
    NAME_ASC(R.string.keyboard_store_sort_name_asc),
    NAME_DESC(R.string.keyboard_store_sort_name_desc),
    UPDATED_NEWEST(R.string.keyboard_store_sort_updated_newest),
    RELEASED_NEWEST(R.string.keyboard_store_sort_released_newest),
    SIZE_ASC(R.string.keyboard_store_sort_size_asc),
    POPULAR(R.string.keyboard_store_sort_popular),
  }

  private data class StoreEntry(
    val id: String,
    val module: KeyboardModule?,
    val release: KeyboardCatalog.PluginRelease?,
    val installedManifest: PluginManager.Manifest?,
  )

  private lateinit var searchBar: LinearLayout
  private lateinit var searchInput: EditText
  private lateinit var searchClose: ImageButton
  private lateinit var fetchingProgress: ProgressBar
  private lateinit var errorCard: MaterialCardView
  private lateinit var errorText: TextView
  private lateinit var retryButton: MaterialButton
  private lateinit var browseControls: LinearLayout
  private lateinit var sortButton: MaterialButton
  private lateinit var categoryButton: MaterialButton
  private lateinit var searchButton: MaterialButton
  private lateinit var updatesToolbar: LinearLayout
  private lateinit var updatesCountText: TextView
  private lateinit var updatesCheckButton: MaterialButton
  private lateinit var listContainer: LinearLayout
  private lateinit var emptyBox: LinearLayout
  private lateinit var emptyText: TextView
  private lateinit var emptyCheckButton: MaterialButton
  private lateinit var bottomNav: BottomNavigationView

  private var developerFilter: String? = null
  private var activeTab = Tab.APPS
  private var sortMode = SortMode.DEFAULT
  private var selectedCategory: String? = null
  private var searchVisible = false
  private var lastRenderedListSignature: String? = null
  private var searchQuery = ""

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    developerFilter = arguments?.getString(ARG_DEVELOPER)?.trim()?.takeIf { it.isNotEmpty() }
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View = inflater.inflate(R.layout.fragment_keyboard_store, container, false)

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    val devName = developerFilter
    val paneTitle =
      if (devName != null) getString(R.string.keyboard_store_developer_title, devName)
      else getString(R.string.keyboard_store_title)
    ViewCompat.setAccessibilityPaneTitle(view, paneTitle)

    searchBar = view.findViewById(R.id.store_search_bar)
    searchInput = view.findViewById(R.id.store_search_input)
    searchClose = view.findViewById(R.id.store_search_close)
    fetchingProgress = view.findViewById(R.id.store_fetching_progress)
    errorCard = view.findViewById(R.id.store_error_card)
    errorText = view.findViewById(R.id.store_error_text)
    retryButton = view.findViewById(R.id.store_retry_button)
    browseControls = view.findViewById(R.id.store_browse_controls)
    sortButton = view.findViewById(R.id.store_sort_button)
    categoryButton = view.findViewById(R.id.store_category_button)
    searchButton = view.findViewById(R.id.store_search_button)
    updatesToolbar = view.findViewById(R.id.store_updates_toolbar)
    updatesCountText = view.findViewById(R.id.store_updates_count)
    updatesCheckButton = view.findViewById(R.id.store_updates_check_button)
    listContainer = view.findViewById(R.id.store_list_container)
    emptyBox = view.findViewById(R.id.store_empty_box)
    emptyText = view.findViewById(R.id.store_empty_text)
    emptyCheckButton = view.findViewById(R.id.store_empty_check_button)
    bottomNav = view.findViewById(R.id.store_bottom_nav)

    retryButton.setOnClickListener { KeyboardStore.refresh(requireContext()) }
    updatesCheckButton.setOnClickListener { KeyboardStore.refresh(requireContext()) }
    emptyCheckButton.setOnClickListener { KeyboardStore.refresh(requireContext()) }

    sortButton.setOnClickListener { showSortDialog() }
    categoryButton.setOnClickListener { showCategoryDialog() }
    categoryButton.visibility = View.VISIBLE
    searchButton.visibility = View.GONE

    searchClose.setOnClickListener { hideSearch() }
    searchInput.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
          searchQuery = s?.toString()?.trim().orEmpty()
          render(KeyboardStore.state.value ?: KeyboardStore.State())
        }

        override fun afterTextChanged(s: Editable?) {}
      }
    )

    if (devName != null) {
      bottomNav.visibility = View.GONE
    } else {
      bottomNav.visibility = View.VISIBLE
      bottomNav.selectedItemId = R.id.store_tab_available
      bottomNav.setOnItemSelectedListener { item ->
        selectedCategory = null
        activeTab =
          when (item.itemId) {
            R.id.store_tab_utilities -> Tab.UTILITIES
            R.id.store_tab_installed -> Tab.INSTALLED
            R.id.store_tab_my_apps -> Tab.MY_APPS
            else -> Tab.APPS
          }
        render(KeyboardStore.state.value ?: KeyboardStore.State())
        true
      }
    }

    requireActivity()
      .addMenuProvider(
        object : MenuProvider {
          override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            menuInflater.inflate(R.menu.menu_keyboard_store_top, menu)
          }

          override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
            if (menuItem.itemId == R.id.action_store_search) {
              if (searchVisible) hideSearch() else showSearch()
              return true
            }
            return false
          }
        },
        viewLifecycleOwner,
        Lifecycle.State.RESUMED,
      )

    lastRenderedListSignature = null
    KeyboardStore.clearFeedback()
    KeyboardStore.state.observe(viewLifecycleOwner) { render(it) }
  }

  override fun onResume() {
    super.onResume()
    val devName = developerFilter
    if (devName != null) {
      activity?.title = getString(R.string.keyboard_store_developer_title, devName)
    } else {
      activity?.setTitle(R.string.keyboard_store_title)
    }
    KeyboardStore.refresh(requireContext())
    render(KeyboardStore.state.value ?: KeyboardStore.State())
  }

  private fun showSearch() {
    searchVisible = true
    searchBar.visibility = View.VISIBLE
    searchInput.requestFocus()
    context
      ?.getSystemService(InputMethodManager::class.java)
      ?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
  }

  private fun hideSearch() {
    searchVisible = false
    searchQuery = ""
    searchInput.setText("")
    searchBar.visibility = View.GONE
    context
      ?.getSystemService(InputMethodManager::class.java)
      ?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    render(KeyboardStore.state.value ?: KeyboardStore.State())
  }

  private fun showSortDialog() {
    val modes = SortMode.values()
    val labels = modes.map { getString(it.labelRes) }.toTypedArray()
    val checked = modes.indexOf(sortMode).coerceAtLeast(0)
    AlertDialog.Builder(requireContext())
      .setTitle(R.string.keyboard_store_sort_dialog_title)
      .setSingleChoiceItems(labels, checked) { dialog, which ->
        sortMode = modes[which]
        dialog.dismiss()
        render(KeyboardStore.state.value ?: KeyboardStore.State())
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showCategoryDialog() {
    val context = requireContext()
    val state = KeyboardStore.state.value ?: KeyboardStore.State()
    val entries = collectEntries(context, state).filter { entry ->
      !isInstalled(context, entry) && when (activeTab) {
        Tab.APPS -> StoreApps.isAppTabEntry(entry.id, entry.release?.type ?: entry.installedManifest?.type)
        Tab.UTILITIES -> StoreApps.isUtilityTabEntry(entry.id, entry.release?.type ?: entry.installedManifest?.type)
        else -> true
      }
    }
    val values = listOf<String?>(null) + entries.map { categoryLabel(context, it) }.distinct().sorted()
    val labels = values.map { it ?: getString(R.string.keyboard_store_category_all) }.toTypedArray()
    AlertDialog.Builder(context)
      .setTitle(R.string.keyboard_store_category_dialog_title)
      .setSingleChoiceItems(labels, values.indexOf(selectedCategory).coerceAtLeast(0)) { dialog, which ->
        selectedCategory = values[which]
        dialog.dismiss()
        render(KeyboardStore.state.value ?: KeyboardStore.State())
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun collectEntries(context: Context, state: KeyboardStore.State): List<StoreEntry> {
    val map = LinkedHashMap<String, StoreEntry>()
    val installedById = PluginManager.listInstalledPlugins(context).associateBy { it.id }
    for (module in KeyboardModule.values()) {
      val id = module.splitName
      map[id] = StoreEntry(id, module, state.pluginReleases[id], installedById[id])
    }
    for ((id, release) in state.pluginReleases) {
      if (!map.containsKey(id)) {
        map[id] = StoreEntry(id, null, release, installedById[id])
      }
    }
    for ((id, manifest) in installedById) {
      if (!map.containsKey(id)) {
        map[id] = StoreEntry(id, null, null, manifest)
      }
    }
    return map.values.toList()
  }

  private fun categoryLabel(context: Context, entry: StoreEntry): String {
    entry.release?.category?.takeIf { it.isNotBlank() }?.let { return it }
    val type = entry.release?.type ?: entry.installedManifest?.type
    val specific = when (entry.id) {
      "meridian_music", "meridian_radio", "meridian_lyrics", "meridian_instrumental", "meridian_recorder" -> R.string.keyboard_store_category_audio
      "meridian_docbao" -> R.string.keyboard_store_category_news
      "meridian_phone", "meridian_sms" -> R.string.keyboard_store_category_communication
      "meridian_launcher", "meridian_file_manager", "casio_calculator" -> R.string.keyboard_store_category_productivity
      else -> null
    }
    if (specific != null) return context.getString(specific)
    return when {
      entry.module != null || type == PluginManager.TYPE_KEYBOARD ->
        context.getString(R.string.keyboard_store_category_keyboard)
      type == PluginManager.TYPE_WEBAPP ->
        context.getString(R.string.keyboard_store_category_webapp)
      type == PluginManager.TYPE_FEATURE ->
        context.getString(R.string.keyboard_store_category_feature)
      type == PluginManager.TYPE_SCRIPT ->
        context.getString(R.string.keyboard_store_category_script)
      else -> context.getString(R.string.keyboard_store_category_app)
    }
  }

  private fun developerLabel(context: Context, entry: StoreEntry): String =
    entry.release?.author?.takeIf { it.isNotBlank() }
      ?: context.getString(R.string.keyboard_store_developer_default)

  private fun render(state: KeyboardStore.State) {
    val context = context ?: return
    val allEntries = collectEntries(context, state)

    val availableAppEntries = mutableListOf<StoreEntry>()
    val availableUtilityEntries = mutableListOf<StoreEntry>()
    val installedEntries = mutableListOf<StoreEntry>()
    var pendingUpdatesCount = 0

    for (entry in allEntries) {
      val entryType = entry.release?.type ?: entry.installedManifest?.type
      if (isInstalled(context, entry)) {
        installedEntries += entry
        val release = entry.release
        if (release != null && release.revision > installedRevision(context, entry)) {
          pendingUpdatesCount++
        }
      } else if (StoreApps.isAppTabEntry(entry.id, entryType)) {
        availableAppEntries += entry
      } else if (StoreApps.isUtilityTabEntry(entry.id, entryType)) {
        availableUtilityEntries += entry
      }
    }

    val busy = state.fetching || state.workingPluginId != null
    fetchingProgress.visibility = if (state.fetching) View.VISIBLE else View.GONE
    val showError = state.unavailable || state.failure
    errorCard.visibility = if (showError) View.VISIBLE else View.GONE
    errorText.setText(
      if (state.failure) R.string.keyboard_store_failed else R.string.keyboard_store_unavailable
    )
    retryButton.isEnabled = !busy

    val devName = developerFilter
    val showBrowseControls = devName == null && (activeTab == Tab.APPS || activeTab == Tab.UTILITIES)
    browseControls.visibility = if (showBrowseControls) View.VISIBLE else View.GONE
    if (showBrowseControls) {
      sortButton.text =
        getString(R.string.keyboard_store_sort_button, getString(sortMode.labelRes))
      categoryButton.setText(R.string.keyboard_store_category_dialog_title)
      ViewCompat.setStateDescription(categoryButton, selectedCategory ?: getString(R.string.keyboard_store_category_all))
    }

    val showUpdatesToolbar = devName == null && activeTab == Tab.INSTALLED && installedEntries.isNotEmpty()
    updatesToolbar.visibility = if (showUpdatesToolbar) View.VISIBLE else View.GONE
    if (showUpdatesToolbar) {
      updatesCountText.text =
        if (pendingUpdatesCount > 0) {
          getString(R.string.keyboard_store_updates_count, pendingUpdatesCount)
        } else {
          getString(R.string.keyboard_store_updates_up_to_date)
        }
      updatesCheckButton.isEnabled = !busy
    }

    val sourceEntries: List<StoreEntry> =
      when {
        devName != null -> {
          val target = normalizeSearchText(devName)
          allEntries.filter { normalizeSearchText(developerLabel(context, it)) == target }
        }
        activeTab == Tab.MY_APPS && searchQuery.isEmpty() -> emptyList()
        searchQuery.isNotEmpty() -> allEntries
        activeTab == Tab.INSTALLED -> installedEntries
        activeTab == Tab.UTILITIES -> availableUtilityEntries
        else -> availableAppEntries
      }

    val categoryFiltered = if (showBrowseControls && selectedCategory != null && searchQuery.isEmpty())
      sourceEntries.filter { categoryLabel(context, it) == selectedCategory } else sourceEntries
    val searchFiltered = filterEntries(context, categoryFiltered)
    val finalEntries =
      if (showBrowseControls && searchQuery.isEmpty()) {
        sortEntries(context, searchFiltered, state)
      } else {
        searchFiltered
      }

    val emptyMessageRes =
      when {
        devName != null -> R.string.keyboard_store_empty_developer
        searchQuery.isNotEmpty() -> R.string.keyboard_store_search_empty
        activeTab == Tab.MY_APPS -> R.string.keyboard_store_empty_my_apps
        activeTab == Tab.INSTALLED -> R.string.keyboard_store_empty_installed
        activeTab == Tab.UTILITIES -> R.string.keyboard_store_empty_utilities
        else -> R.string.keyboard_store_empty_available
      }
    val renderSignature =
      if (finalEntries.isEmpty()) {
        "empty:$emptyMessageRes"
      } else {
        buildString {
          append(state.workingPluginId.orEmpty())
          append('|')
          append(state.workingMessage.orEmpty())
          for (entry in finalEntries) {
            append('|')
            append(entry.id)
            append(':')
            append(isInstalled(context, entry))
            append(':')
            append(entry.release?.revision ?: -1)
            append(':')
            append(installedRevision(context, entry))
            append(':')
            append(state.feedback[entry.id]?.popularity ?: 0L)
          }
        }
      }
    if (renderSignature == lastRenderedListSignature) {
      return
    }
    lastRenderedListSignature = renderSignature

    listContainer.removeAllViews()
    if (finalEntries.isEmpty()) {
      listContainer.visibility = View.GONE
      emptyBox.visibility = View.VISIBLE
      emptyText.setText(emptyMessageRes)
      emptyCheckButton.visibility = View.GONE
      return
    }

    emptyBox.visibility = View.GONE
    listContainer.visibility = View.VISIBLE
    val inflater = LayoutInflater.from(context)
    for (entry in finalEntries) {
      val card = inflater.inflate(R.layout.item_store_app_card, listContainer, false)
      bindAppCard(card, entry, state)
      listContainer.addView(card)
    }
  }

  private fun sortEntries(context: Context, entries: List<StoreEntry>, state: KeyboardStore.State): List<StoreEntry> =
    when (sortMode) {
      SortMode.DEFAULT -> entries
      SortMode.NAME_ASC ->
        entries.sortedBy { normalizeSearchText(displayName(context, it)) }
      SortMode.NAME_DESC ->
        entries.sortedByDescending { normalizeSearchText(displayName(context, it)) }
      SortMode.UPDATED_NEWEST ->
        entries.sortedByDescending {
          it.release?.updatedAt ?: it.release?.revision?.toLong() ?: 0L
        }
      SortMode.RELEASED_NEWEST ->
        entries.sortedByDescending {
          it.release?.releasedAt ?: 0L
        }
      SortMode.POPULAR -> entries.sortedByDescending { state.feedback[it.id]?.popularity ?: 0L }
      SortMode.SIZE_ASC ->
        entries.sortedBy { it.release?.bytes ?: Long.MAX_VALUE }
    }

  private fun isInstalled(context: Context, entry: StoreEntry): Boolean =
    entry.module?.isInstalled(context) ?: PluginManager.isInstalled(context, entry.id)

  private fun installedRevision(context: Context, entry: StoreEntry): Int =
    entry.module?.revision(context) ?: PluginManager.installedVersion(context, entry.id)

  private fun displayName(context: Context, entry: StoreEntry): String =
    entry.release?.name
      ?: entry.installedManifest?.name
      ?: entry.module?.let { context.getString(it.titleRes) }
      ?: entry.id

  private fun displayTagline(context: Context, entry: StoreEntry): String =
    entry.release?.summary
      ?: entry.module?.let { context.getString(KeyboardStoreMeta.infoFor(it).taglineRes) }
      ?: context.getString(R.string.keyboard_store_plugin_default_tagline)

  private fun filterEntries(context: Context, entries: List<StoreEntry>): List<StoreEntry> {
    if (searchQuery.isEmpty()) return entries
    val needle = normalizeSearchText(searchQuery)
    if (needle.isEmpty()) return entries
    return entries
      .mapNotNull { entry ->
        val score =
          searchMatchRank(
            needle = needle,
            title = displayName(context, entry),
            id = entry.id,
            author = entry.release?.author.orEmpty(),
            tagline = displayTagline(context, entry),
            description = entry.release?.description.orEmpty(),
          )
        if (score >= 0) entry to score else null
      }
      .sortedBy { it.second }
      .map { it.first }
  }

  companion object {
    private const val ARG_DEVELOPER = "developer_name"
    private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")

    fun newDeveloperInstance(developerName: String): KeyboardStoreFragment =
      KeyboardStoreFragment().apply {
        arguments = Bundle().apply { putString(ARG_DEVELOPER, developerName) }
      }

    internal fun normalizeSearchText(input: String): String {
      val trimmed = input.trim()
      if (trimmed.isEmpty()) return ""
      val decomposed = Normalizer.normalize(trimmed, Normalizer.Form.NFD)
      return COMBINING_MARKS.replace(decomposed, "")
        .replace('đ', 'd')
        .replace('Đ', 'd')
        .lowercase(Locale.ROOT)
    }

    internal fun searchMatchRank(
      needle: String,
      title: String,
      id: String,
      author: String,
      tagline: String,
      description: String,
    ): Int {
      val normTitle = normalizeSearchText(title)
      if (normTitle.startsWith(needle)) return 0
      if (normTitle.contains(needle)) return 1
      if (normalizeSearchText(id).contains(needle)) return 2
      if (normalizeSearchText(tagline).contains(needle)) return 3
      if (normalizeSearchText(author).contains(needle)) return 4
      if (normalizeSearchText(description).contains(needle)) return 5
      return -1
    }
  }

  private fun bindAppCard(card: View, entry: StoreEntry, state: KeyboardStore.State) {
    val context = requireContext()
    val module = entry.module
    val installed = isInstalled(context, entry)
    val enabled = module != null && installed && module.isEnabled(context)
    val selected = module != null && installed && module.isSelected(context)
    val release = entry.release
    val installedRev = installedRevision(context, entry)
    val isWorking = state.workingPluginId == entry.id
    val busy = state.workingPluginId != null || state.fetching
    val supported = module?.isSupported ?: true
    val appName = displayName(context, entry)
    val tagline = displayTagline(context, entry)

    val iconRes =
      module?.let { KeyboardStoreMeta.infoFor(it).iconRes } ?: R.drawable.ic_store_tab_available
    card.findViewById<ImageView>(R.id.app_card_icon).setImageResource(iconRes)
    card.findViewById<TextView>(R.id.app_card_title).text = appName

    val metaParts = mutableListOf<String>()
    release?.author?.let { metaParts += it }
    metaParts += categoryLabel(context, entry)
    if (installed) {
      val installedName = entry.installedManifest?.versionName ?: release?.takeIf { it.revision == installedRev }?.versionName
      if (!installedName.isNullOrBlank()) metaParts += "v$installedName"
    } else if (release != null) {
      metaParts += "v${release.versionName}"
      metaParts += Formatter.formatShortFileSize(context, release.bytes)
    }
    state.feedback[entry.id]?.let { feedback ->
      feedback.ratingText(context)?.let { metaParts += it }
      feedback.downloadLabel?.let { metaParts += getString(R.string.keyboard_store_download_count, it) }
    }
    val metaLine = metaParts.joinToString(" • ")
    card.findViewById<TextView>(R.id.app_card_meta).text = metaLine

    val (statusText, statusTone) = KeyboardStoreMeta.statusForPlugin(context, entry.id, module, state)
    KeyboardStoreMeta.applyStatusPill(
      card.findViewById(R.id.app_card_status_pill),
      statusText,
      statusTone,
    )
    card.findViewById<TextView>(R.id.app_card_tagline).text = tagline

    val progressBox = card.findViewById<LinearLayout>(R.id.app_card_progress_box)
    val progressText = card.findViewById<TextView>(R.id.app_card_progress_text)
    val progressBar = card.findViewById<ProgressBar>(R.id.app_card_progress_bar)
    if (isWorking) {
      progressBox.visibility = View.VISIBLE
      progressText.text = KeyboardStoreMeta.progressLabel(context, state)
      val pct = state.progress
      if (state.stage == KeyboardStore.Stage.DOWNLOADING && pct != null) {
        progressBar.isIndeterminate = false
        progressBar.progress = pct
      } else {
        progressBar.isIndeterminate = true
      }
    } else {
      progressBox.visibility = View.GONE
    }

    val summaryParts = mutableListOf(appName)
    if (metaLine.isNotEmpty()) summaryParts += metaLine
    summaryParts += statusText
    card.contentDescription = "${summaryParts.joinToString(", ")}. $tagline"
    ViewCompat.setStateDescription(card, if (isWorking) statusText else null)

    card.setOnClickListener { openDetail(entry.id) }
    ViewCompat.replaceAccessibilityAction(
      card,
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
      getString(R.string.keyboard_store_action_open_details),
      null,
    )

    if (!isWorking && supported && !busy) {
      if (release != null && !release.isCompatible) {
        ViewCompat.addAccessibilityAction(card, getString(R.string.plugin_update_requires_host)) { _, _ ->
          activity?.let { Updater.checkManually(it) }
          true
        }
      } else if (installed && release != null && release.revision > installedRev) {
        ViewCompat.addAccessibilityAction(card, getString(R.string.keyboard_store_btn_update_short)) { _, _ ->
          KeyboardStore.installPlugin(requireContext(), release)
          true
        }
      } else if (!installed && release != null) {
        ViewCompat.addAccessibilityAction(card, getString(R.string.keyboard_store_btn_install_short)) { _, _ ->
          KeyboardStore.installPlugin(requireContext(), release)
          true
        }
      }
      if (module != null) {
        if (installed && !enabled) {
          ViewCompat.addAccessibilityAction(card, getString(R.string.keyboard_store_btn_enable_short)) { _, _ ->
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            true
          }
        } else if (installed && !selected) {
          ViewCompat.addAccessibilityAction(card, getString(R.string.keyboard_store_btn_choose_short)) { _, _ ->
            context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
            true
          }
        }
      } else if (installed && isOpenableApp(entry)) {
        ViewCompat.addAccessibilityAction(card, getString(R.string.keyboard_store_btn_open_short)) { _, _ ->
          startActivity(PluginAppActivity.createIntent(requireContext(), entry.id))
          true
        }
      }
      if (installed) {
        ViewCompat.addAccessibilityAction(card, getString(R.string.keyboard_store_btn_remove_short)) { _, _ ->
          KeyboardStoreMeta.confirmRemovePlugin(requireContext(), entry.id, appName, module)
          true
        }
      }
    }
  }

  private fun isOpenableApp(entry: StoreEntry): Boolean {
    val type = entry.installedManifest?.type ?: entry.release?.type
    return type == PluginManager.TYPE_APP || type == PluginManager.TYPE_WEBAPP
  }

  private fun openDetail(pluginId: String) {
    val containerId = (view?.parent as? ViewGroup)?.id ?: return
    parentFragmentManager
      .beginTransaction()
      .replace(containerId, KeyboardStoreDetailFragment.newInstance(pluginId))
      .addToBackStack(null)
      .commit()
  }
}
