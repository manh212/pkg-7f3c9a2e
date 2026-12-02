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

/** Dedicated App Detail screen for a Meridian `.mpk` plugin in the Store. */
class KeyboardStoreDetailFragment : Fragment() {
  private lateinit var module: KeyboardModule

  private lateinit var iconView: ImageView
  private lateinit var titleView: TextView
  private lateinit var statusPill: TextView
  private lateinit var versionValue: TextView
  private lateinit var sizeValue: TextView
  private lateinit var statusValue: TextView

  private lateinit var progressBox: LinearLayout
  private lateinit var progressText: TextView
  private lateinit var progressBar: ProgressBar
  private lateinit var primaryButton: MaterialButton
  private lateinit var secondaryRow: LinearLayout
  private lateinit var secondaryButton: MaterialButton
  private lateinit var removeButton: MaterialButton

  private lateinit var step1Row: LinearLayout
  private lateinit var step1Icon: ImageView
  private lateinit var step2Row: LinearLayout
  private lateinit var step2Icon: ImageView
  private lateinit var step3Row: LinearLayout
  private lateinit var step3Icon: ImageView

  private lateinit var descriptionView: TextView
  private lateinit var highlightsView: TextView
  private lateinit var packageInfoView: TextView

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val splitName = arguments?.getString(ARG_SPLIT_NAME)
    module =
      KeyboardModule.values().firstOrNull { it.splitName == splitName } ?: KeyboardModule.VIETNAMESE
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View = inflater.inflate(R.layout.fragment_keyboard_store_detail, container, false)

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    val appName = getString(module.titleRes)
    ViewCompat.setAccessibilityPaneTitle(view, appName)

    iconView = view.findViewById(R.id.detail_icon)
    titleView = view.findViewById(R.id.detail_title)
    statusPill = view.findViewById(R.id.detail_status_pill)
    versionValue = view.findViewById(R.id.detail_meta_version_value)
    sizeValue = view.findViewById(R.id.detail_meta_size_value)
    statusValue = view.findViewById(R.id.detail_meta_status_value)

    progressBox = view.findViewById(R.id.detail_progress_box)
    progressText = view.findViewById(R.id.detail_progress_text)
    progressBar = view.findViewById(R.id.detail_progress_bar)
    primaryButton = view.findViewById(R.id.detail_primary_button)
    secondaryRow = view.findViewById(R.id.detail_secondary_row)
    secondaryButton = view.findViewById(R.id.detail_secondary_button)
    removeButton = view.findViewById(R.id.detail_remove_button)

    step1Row = view.findViewById(R.id.detail_step1_row)
    step1Icon = view.findViewById(R.id.detail_step1_icon)
    step2Row = view.findViewById(R.id.detail_step2_row)
    step2Icon = view.findViewById(R.id.detail_step2_icon)
    step3Row = view.findViewById(R.id.detail_step3_row)
    step3Icon = view.findViewById(R.id.detail_step3_icon)

    descriptionView = view.findViewById(R.id.detail_description)
    highlightsView = view.findViewById(R.id.detail_highlights)
    packageInfoView = view.findViewById(R.id.detail_info_package)

    ViewCompat.setAccessibilityHeading(titleView, true)
    ViewCompat.setAccessibilityHeading(view.findViewById(R.id.detail_setup_heading), true)
    ViewCompat.setAccessibilityHeading(view.findViewById(R.id.detail_about_heading), true)
    ViewCompat.setAccessibilityHeading(view.findViewById(R.id.detail_info_heading), true)
    ViewCompat.setAccessibilityLiveRegion(progressText, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)

    val info = KeyboardStoreMeta.infoFor(module)
    iconView.setImageResource(info.iconRes)
    titleView.text = appName
    descriptionView.setText(info.descriptionRes)
    highlightsView.setText(info.highlightsRes)
    packageInfoView.text = getString(R.string.keyboard_store_info_package, module.splitName)

    KeyboardStore.state.observe(viewLifecycleOwner) { render(it) }
  }

  override fun onResume() {
    super.onResume()
    activity?.setTitle(module.titleRes)
    render(KeyboardStore.state.value ?: KeyboardStore.State())
  }

  private fun render(state: KeyboardStore.State) {
    val context = context ?: return
    val installed = module.isInstalled(context)
    val enabled = installed && module.isEnabled(context)
    val selected = installed && module.isSelected(context)
    val release = state.releases[module]
    val installedRev = module.revision(context)
    val hasUpdate = installed && release != null && release.revision > installedRev
    val isWorking = state.working == module
    val busy = state.working != null || state.fetching
    val appName = getString(module.titleRes)

    val (statusText, statusTone) = KeyboardStoreMeta.statusFor(context, module, state)
    KeyboardStoreMeta.applyStatusPill(statusPill, statusText, statusTone)

    versionValue.text =
      when {
        hasUpdate && release != null ->
          getString(R.string.keyboard_store_meta_version_update, installedRev, release.versionName)
        release != null -> release.versionName
        installed -> "v$installedRev"
        else -> getString(R.string.keyboard_store_meta_unknown)
      }
    sizeValue.text =
      release?.let { Formatter.formatShortFileSize(context, it.bytes) }
        ?: getString(R.string.keyboard_store_meta_unknown)
    statusValue.text =
      when {
        selected -> getString(R.string.keyboard_store_status_active)
        enabled -> getString(R.string.keyboard_store_status_enabled)
        installed -> getString(R.string.keyboard_store_installed)
        else -> getString(R.string.keyboard_store_not_installed)
      }

    // Live download / verify / install progress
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

    // Primary button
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
        primaryButton.text = getString(R.string.keyboard_store_btn_update_to, release.versionName)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { KeyboardStore.install(requireContext(), release) }
      }
      !installed && release != null -> {
        primaryButton.text =
          getString(
            R.string.keyboard_store_btn_install_with_size,
            Formatter.formatShortFileSize(context, release.bytes),
          )
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { KeyboardStore.install(requireContext(), release) }
      }
      !installed -> {
        primaryButton.setText(
          if (state.fetching) R.string.keyboard_store_fetching else R.string.keyboard_store_retry
        )
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { KeyboardStore.refresh(requireContext()) }
      }
      !enabled -> {
        primaryButton.setText(R.string.keyboard_store_enable)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener {
          startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
      }
      else -> {
        primaryButton.setText(R.string.keyboard_store_choose)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener {
          context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
        }
      }
    }

    // Secondary row (quick keyboard switch/enable + remove)
    if (installed && !isWorking) {
      secondaryRow.visibility = View.VISIBLE
      removeButton.visibility = View.VISIBLE
      removeButton.isEnabled = !busy
      removeButton.contentDescription = getString(R.string.keyboard_store_remove, appName)
      removeButton.setOnClickListener { KeyboardStoreMeta.confirmRemove(requireContext(), module) }

      if (hasUpdate) {
        secondaryButton.visibility = View.VISIBLE
        secondaryButton.isEnabled = !busy
        val lp = removeButton.layoutParams as LinearLayout.LayoutParams
        lp.marginStart = (10 * resources.displayMetrics.density).toInt()
        removeButton.layoutParams = lp
        if (!enabled) {
          secondaryButton.setText(R.string.keyboard_store_btn_enable_short)
          secondaryButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
          }
        } else {
          secondaryButton.setText(R.string.keyboard_store_btn_choose_short)
          secondaryButton.setOnClickListener {
            context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
          }
        }
      } else {
        secondaryButton.visibility = View.GONE
        val lp = removeButton.layoutParams as LinearLayout.LayoutParams
        lp.marginStart = 0
        removeButton.layoutParams = lp
      }
    } else {
      secondaryRow.visibility = View.GONE
    }

    // 3-Step Setup Checklist
    bindStep(step1Row, step1Icon, getString(R.string.keyboard_store_step_install), installed)
    bindStep(step2Row, step2Icon, getString(R.string.keyboard_store_step_enable), enabled)
    bindStep(step3Row, step3Icon, getString(R.string.keyboard_store_step_choose), selected)
  }

  private fun bindStep(row: LinearLayout, icon: ImageView, label: String, done: Boolean) {
    icon.setImageResource(
      if (done) R.drawable.ic_store_check_circle else R.drawable.ic_store_step_pending
    )
    val stateLabel =
      getString(if (done) R.string.keyboard_store_step_done else R.string.keyboard_store_step_pending)
    row.contentDescription = "$label, $stateLabel"
  }

  companion object {
    private const val ARG_SPLIT_NAME = "split_name"

    fun newInstance(module: KeyboardModule): KeyboardStoreDetailFragment =
      KeyboardStoreDetailFragment().apply {
        arguments = Bundle().apply { putString(ARG_SPLIT_NAME, module.splitName) }
      }
  }
}
