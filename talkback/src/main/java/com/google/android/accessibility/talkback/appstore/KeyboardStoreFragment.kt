package com.google.android.accessibility.talkback.appstore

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
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.util.Locale

class KeyboardStoreFragment : Fragment() {
  private enum class Tab {
    AVAILABLE,
    INSTALLED,
    UPDATES,
  }

  private lateinit var searchBar: LinearLayout
  private lateinit var searchInput: EditText
  private lateinit var searchClose: ImageButton
  private lateinit var fetchingProgress: ProgressBar
  private lateinit var errorCard: MaterialCardView
  private lateinit var errorText: TextView
  private lateinit var retryButton: MaterialButton
  private lateinit var updatesToolbar: LinearLayout
  private lateinit var updatesCountText: TextView
  private lateinit var updatesCheckButton: MaterialButton
  private lateinit var listContainer: LinearLayout
  private lateinit var emptyBox: LinearLayout
  private lateinit var emptyText: TextView
  private lateinit var emptyCheckButton: MaterialButton
  private lateinit var bottomNav: BottomNavigationView

  private var activeTab = Tab.AVAILABLE
  private var searchVisible = false
  private var searchQuery = ""

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View = inflater.inflate(R.layout.fragment_keyboard_store, container, false)

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    ViewCompat.setAccessibilityPaneTitle(view, getText(R.string.keyboard_store_title))

    searchBar = view.findViewById(R.id.store_search_bar)
    searchInput = view.findViewById(R.id.store_search_input)
    searchClose = view.findViewById(R.id.store_search_close)
    fetchingProgress = view.findViewById(R.id.store_fetching_progress)
    errorCard = view.findViewById(R.id.store_error_card)
    errorText = view.findViewById(R.id.store_error_text)
    retryButton = view.findViewById(R.id.store_retry_button)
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

    bottomNav.setOnItemSelectedListener { item ->
      activeTab =
        when (item.itemId) {
          R.id.store_tab_installed -> Tab.INSTALLED
          R.id.store_tab_updates -> Tab.UPDATES
          else -> Tab.AVAILABLE
        }
      render(KeyboardStore.state.value ?: KeyboardStore.State())
      true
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

    KeyboardStore.state.observe(viewLifecycleOwner) { render(it) }
  }

  override fun onResume() {
    super.onResume()
    activity?.setTitle(R.string.keyboard_store_title)
    render(KeyboardStore.state.value ?: KeyboardStore.State())
    if (KeyboardModule.values().any { it.isSupported }) {
      KeyboardStore.refresh(requireContext())
    }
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

  private fun render(state: KeyboardStore.State) {
    val context = context ?: return
    val allModules = KeyboardModule.values().toList()

    val availableModules = mutableListOf<KeyboardModule>()
    val installedModules = mutableListOf<KeyboardModule>()
    val updateModules = mutableListOf<KeyboardModule>()

    for (module in allModules) {
      val installed = module.isInstalled(context)
      val release = state.releases[module]
      val hasUpdate = installed && release != null && release.revision > module.revision(context)
      if (installed) {
        installedModules += module
        if (hasUpdate) updateModules += module
      } else {
        availableModules += module
      }
    }

    if (updateModules.isNotEmpty()) {
      val badge = bottomNav.getOrCreateBadge(R.id.store_tab_updates)
      badge.isVisible = true
      badge.number = updateModules.size
    } else {
      bottomNav.removeBadge(R.id.store_tab_updates)
    }

    val busy = state.fetching || state.working != null
    fetchingProgress.visibility = if (state.fetching) View.VISIBLE else View.GONE
    val showError = state.unavailable || state.failure
    errorCard.visibility = if (showError) View.VISIBLE else View.GONE
    errorText.setText(
      if (state.failure) R.string.keyboard_store_failed else R.string.keyboard_store_unavailable
    )
    retryButton.isEnabled = !busy

    val tabModules =
      when (activeTab) {
        Tab.AVAILABLE -> availableModules
        Tab.INSTALLED -> installedModules
        Tab.UPDATES -> updateModules
      }
    val filtered = filterModules(tabModules, state)

    val showUpdatesToolbar = activeTab == Tab.UPDATES && filtered.isNotEmpty()
    updatesToolbar.visibility = if (showUpdatesToolbar) View.VISIBLE else View.GONE
    if (showUpdatesToolbar) {
      updatesCountText.text = getString(R.string.keyboard_store_updates_count, updateModules.size)
      updatesCheckButton.isEnabled = !busy
    }

    listContainer.removeAllViews()
    if (filtered.isEmpty()) {
      listContainer.visibility = View.GONE
      emptyBox.visibility = View.VISIBLE
      emptyText.setText(
        when {
          searchQuery.isNotEmpty() -> R.string.keyboard_store_search_empty
          activeTab == Tab.UPDATES -> R.string.keyboard_store_empty_updates
          activeTab == Tab.INSTALLED -> R.string.keyboard_store_empty_installed
          else -> R.string.keyboard_store_empty_available
        }
      )
      val showEmptyCheck = activeTab == Tab.UPDATES && searchQuery.isEmpty()
      emptyCheckButton.visibility = if (showEmptyCheck) View.VISIBLE else View.GONE
      emptyCheckButton.isEnabled = !busy
      return
    }

    emptyBox.visibility = View.GONE
    listContainer.visibility = View.VISIBLE
    val inflater = LayoutInflater.from(context)
    for (module in filtered) {
      val card = inflater.inflate(R.layout.item_store_app_card, listContainer, false)
      bindAppCard(card, module, state)
      listContainer.addView(card)
    }
  }

  private fun filterModules(
    modules: List<KeyboardModule>,
    state: KeyboardStore.State,
  ): List<KeyboardModule> {
    if (searchQuery.isEmpty()) return modules
    val needle = searchQuery.lowercase(Locale.getDefault())
    return modules.filter { module ->
      val release = state.releases[module]
      val title = (release?.name ?: getString(module.titleRes)).lowercase(Locale.getDefault())
      val author = release?.author.orEmpty().lowercase(Locale.getDefault())
      val tagline =
        (release?.summary ?: getString(KeyboardStoreMeta.infoFor(module).taglineRes))
          .lowercase(Locale.getDefault())
      title.contains(needle) || author.contains(needle) || tagline.contains(needle)
    }
  }

  private fun bindAppCard(card: View, module: KeyboardModule, state: KeyboardStore.State) {
    val context = requireContext()
    val info = KeyboardStoreMeta.infoFor(module)
    val installed = module.isInstalled(context)
    val enabled = installed && module.isEnabled(context)
    val selected = installed && module.isSelected(context)
    val release = state.releases[module]
    val installedRev = module.revision(context)
    val hasUpdate = installed && release != null && release.revision > installedRev
    val isWorking = state.working == module
    val busy = state.working != null || state.fetching
    val appName = release?.name ?: getString(module.titleRes)
    val tagline = release?.summary ?: getString(info.taglineRes)

    card.findViewById<ImageView>(R.id.app_card_icon).setImageResource(info.iconRes)
    card.findViewById<TextView>(R.id.app_card_title).text = appName

    val metaParts = mutableListOf<String>()
    release?.author?.let { metaParts += it }
    if (hasUpdate && release != null) {
      metaParts += getString(R.string.keyboard_store_meta_version_update, installedRev, release.versionName)
      metaParts += Formatter.formatShortFileSize(context, release.bytes)
    } else if (release != null) {
      metaParts += "v${release.versionName}"
      metaParts += Formatter.formatShortFileSize(context, release.bytes)
    } else if (installed) {
      metaParts += "v$installedRev"
    }
    val metaLine = metaParts.joinToString(" • ")
    card.findViewById<TextView>(R.id.app_card_meta).text = metaLine

    val (statusText, statusTone) = KeyboardStoreMeta.statusFor(context, module, state)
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

    card.setOnClickListener { openDetail(module) }
    ViewCompat.replaceAccessibilityAction(
      card,
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
      getString(R.string.keyboard_store_action_open_details),
      null,
    )

    if (!isWorking && module.isSupported && !busy) {
      if (hasUpdate && release != null) {
        ViewCompat.addAccessibilityAction(card, getString(R.string.keyboard_store_btn_update_short)) { _, _ ->
          KeyboardStore.install(requireContext(), release)
          true
        }
      } else if (!installed && release != null) {
        ViewCompat.addAccessibilityAction(card, getString(R.string.keyboard_store_btn_install_short)) { _, _ ->
          KeyboardStore.install(requireContext(), release)
          true
        }
      }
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
      if (installed) {
        ViewCompat.addAccessibilityAction(card, getString(R.string.keyboard_store_btn_remove_short)) { _, _ ->
          KeyboardStoreMeta.confirmRemove(requireContext(), module)
          true
        }
      }
    }
  }

  private fun openDetail(module: KeyboardModule) {
    val containerId = (view?.parent as? ViewGroup)?.id ?: return
    parentFragmentManager
      .beginTransaction()
      .replace(containerId, KeyboardStoreDetailFragment.newInstance(module))
      .addToBackStack(null)
      .commit()
  }
}
