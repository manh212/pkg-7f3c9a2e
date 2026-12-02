package com.google.android.accessibility.talkback.appstore

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import com.google.android.accessibility.talkback.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

/** Modern App Store home screen for browsing, installing, and updating Meridian `.mpk` plugins. */
class KeyboardStoreFragment : Fragment() {
  private lateinit var summaryBadge: TextView
  private lateinit var refreshButton: MaterialButton
  private lateinit var fetchingProgress: ProgressBar
  private lateinit var errorCard: MaterialCardView
  private lateinit var errorText: TextView
  private lateinit var retryButton: MaterialButton

  private lateinit var updatesTitle: TextView
  private lateinit var updatesContainer: LinearLayout
  private lateinit var installedTitle: TextView
  private lateinit var installedContainer: LinearLayout
  private lateinit var exploreTitle: TextView
  private lateinit var exploreContainer: LinearLayout

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View = inflater.inflate(R.layout.fragment_keyboard_store, container, false)

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    ViewCompat.setAccessibilityPaneTitle(view, getText(R.string.keyboard_store_title))

    summaryBadge = view.findViewById(R.id.store_summary_badge)
    refreshButton = view.findViewById(R.id.store_refresh_button)
    fetchingProgress = view.findViewById(R.id.store_fetching_progress)
    errorCard = view.findViewById(R.id.store_error_card)
    errorText = view.findViewById(R.id.store_error_text)
    retryButton = view.findViewById(R.id.store_retry_button)

    updatesTitle = view.findViewById(R.id.store_section_updates_title)
    updatesContainer = view.findViewById(R.id.store_section_updates_container)
    installedTitle = view.findViewById(R.id.store_section_installed_title)
    installedContainer = view.findViewById(R.id.store_section_installed_container)
    exploreTitle = view.findViewById(R.id.store_section_explore_title)
    exploreContainer = view.findViewById(R.id.store_section_explore_container)

    ViewCompat.setAccessibilityHeading(view.findViewById(R.id.store_hero_title), true)
    ViewCompat.setAccessibilityHeading(updatesTitle, true)
    ViewCompat.setAccessibilityHeading(installedTitle, true)
    ViewCompat.setAccessibilityHeading(exploreTitle, true)

    refreshButton.setOnClickListener { KeyboardStore.refresh(requireContext()) }
    retryButton.setOnClickListener { KeyboardStore.refresh(requireContext()) }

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

  private fun render(state: KeyboardStore.State) {
    val context = context ?: return
    val modules = KeyboardModule.values().toList()

    val updateModules = mutableListOf<KeyboardModule>()
    val installedModules = mutableListOf<KeyboardModule>()
    val exploreModules = mutableListOf<KeyboardModule>()

    for (module in modules) {
      val installed = module.isInstalled(context)
      val release = state.releases[module]
      val hasUpdate = installed && release != null && release.revision > module.revision(context)
      when {
        hasUpdate -> updateModules += module
        installed -> installedModules += module
        else -> exploreModules += module
      }
    }

    val installedCount = updateModules.size + installedModules.size
    summaryBadge.text =
      if (updateModules.isNotEmpty()) {
        getString(R.string.keyboard_store_summary_updates, updateModules.size)
      } else {
        getString(R.string.keyboard_store_summary_counts, modules.size, installedCount)
      }

    fetchingProgress.visibility = if (state.fetching) View.VISIBLE else View.GONE
    refreshButton.isEnabled = !state.fetching && state.working == null

    val showError = state.unavailable || state.failure
    errorCard.visibility = if (showError) View.VISIBLE else View.GONE
    errorText.setText(
      if (state.failure) R.string.keyboard_store_failed else R.string.keyboard_store_unavailable
    )
    retryButton.isEnabled = !state.fetching && state.working == null

    renderSection(updatesTitle, updatesContainer, updateModules, state)
    renderSection(installedTitle, installedContainer, installedModules, state)
    renderSection(exploreTitle, exploreContainer, exploreModules, state)
  }

  private fun renderSection(
    titleView: TextView,
    container: LinearLayout,
    modules: List<KeyboardModule>,
    state: KeyboardStore.State,
  ) {
    if (modules.isEmpty()) {
      titleView.visibility = View.GONE
      container.visibility = View.GONE
      container.removeAllViews()
      return
    }
    titleView.visibility = View.VISIBLE
    container.visibility = View.VISIBLE
    container.removeAllViews()
    val inflater = LayoutInflater.from(requireContext())
    for (module in modules) {
      val card = inflater.inflate(R.layout.item_store_app_card, container, false)
      bindAppCard(card, module, state)
      container.addView(card)
    }
  }

  private fun bindAppCard(card: View, module: KeyboardModule, state: KeyboardStore.State) {
    val context = requireContext()
    val info = KeyboardStoreMeta.infoFor(module)
    val installed = module.isInstalled(context)
    val enabled = installed && module.isEnabled(context)
    val selected = installed && module.isSelected(context)
    val release = state.releases[module]
    val hasUpdate = installed && release != null && release.revision > module.revision(context)
    val isWorking = state.working == module
    val busy = state.working != null || state.fetching
    val appName = getString(module.titleRes)

    card.findViewById<ImageView>(R.id.app_card_icon).setImageResource(info.iconRes)
    card.findViewById<TextView>(R.id.app_card_title).text = appName

    val category = getString(info.categoryRes)
    val metaParts = mutableListOf(category)
    if (release != null) {
      metaParts += "v${release.versionName}"
      metaParts += Formatter.formatShortFileSize(context, release.bytes)
    } else if (installed) {
      metaParts += "v${module.revision(context)}"
    }
    card.findViewById<TextView>(R.id.app_card_meta).text = metaParts.joinToString(" • ")

    val (statusText, statusTone) = KeyboardStoreMeta.statusFor(context, module, state)
    KeyboardStoreMeta.applyStatusPill(
      card.findViewById(R.id.app_card_status_pill),
      statusText,
      statusTone,
    )

    card.findViewById<TextView>(R.id.app_card_tagline).setText(info.taglineRes)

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

    val primaryButton = card.findViewById<MaterialButton>(R.id.app_card_primary_button)
    val detailsButton = card.findViewById<MaterialButton>(R.id.app_card_details_button)

    when {
      isWorking -> {
        primaryButton.text = KeyboardStoreMeta.progressLabel(context, state)
        primaryButton.isEnabled = false
      }
      !module.isSupported -> {
        primaryButton.setText(R.string.keyboard_store_requires_android_11)
        primaryButton.isEnabled = false
      }
      hasUpdate && release != null -> {
        primaryButton.setText(R.string.keyboard_store_btn_update_short)
        primaryButton.contentDescription = getString(R.string.keyboard_store_update, appName)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { KeyboardStore.install(requireContext(), release) }
      }
      !installed && release != null -> {
        primaryButton.setText(R.string.keyboard_store_btn_install_short)
        primaryButton.contentDescription = getString(R.string.keyboard_store_install, appName)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { KeyboardStore.install(requireContext(), release) }
      }
      !installed -> {
        primaryButton.setText(
          if (state.fetching) R.string.keyboard_store_fetching else R.string.keyboard_store_btn_install_short
        )
        primaryButton.isEnabled = false
      }
      !enabled -> {
        primaryButton.setText(R.string.keyboard_store_btn_enable_short)
        primaryButton.contentDescription = getString(R.string.keyboard_store_enable)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener {
          startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
      }
      !selected -> {
        primaryButton.setText(R.string.keyboard_store_btn_choose_short)
        primaryButton.contentDescription = getString(R.string.keyboard_store_choose)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener {
          context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
        }
      }
      else -> {
        primaryButton.setText(R.string.keyboard_store_status_active)
        primaryButton.contentDescription = "$appName, ${getString(R.string.keyboard_store_status_active)}"
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { openDetail(module) }
      }
    }

    detailsButton.contentDescription = getString(R.string.keyboard_store_card_open_details, appName)
    detailsButton.setOnClickListener { openDetail(module) }
    card.setOnClickListener { openDetail(module) }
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
