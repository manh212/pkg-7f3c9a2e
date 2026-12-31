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
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.fragment.app.Fragment
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.update.Updater
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class KeyboardStoreDetailFragment : Fragment() {
  private lateinit var pluginId: String
  private var module: KeyboardModule? = null

  private lateinit var iconView: ImageView
  private lateinit var titleView: TextView
  private lateinit var developerButton: TextView
  private lateinit var metaLineView: TextView

  private lateinit var progressBox: LinearLayout
  private lateinit var progressText: TextView
  private lateinit var progressBar: ProgressBar
  private lateinit var primaryButton: MaterialButton
  private lateinit var secondaryRow: LinearLayout
  private lateinit var secondaryButton: MaterialButton
  private lateinit var removeButton: MaterialButton

  private lateinit var aboutCard: MaterialCardView
  private lateinit var aboutPreviewView: TextView
  private lateinit var reviewsSection: LinearLayout
  private lateinit var reviewsHeading: TextView
  private lateinit var reviewsAverage: TextView
  private lateinit var reviewsAllButton: MaterialButton
  private lateinit var reviewsWriteButton: MaterialButton

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    pluginId = arguments?.getString(ARG_SPLIT_NAME)?.trim().orEmpty().ifEmpty {
      KeyboardModule.VIETNAMESE.splitName
    }
    module = KeyboardModule.values().firstOrNull { it.splitName == pluginId }
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View = inflater.inflate(R.layout.fragment_keyboard_store_detail, container, false)

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)

    iconView = view.findViewById(R.id.detail_icon)
    titleView = view.findViewById(R.id.detail_title)
    developerButton = view.findViewById(R.id.detail_developer_button)
    metaLineView = view.findViewById(R.id.detail_meta_line)

    progressBox = view.findViewById(R.id.detail_progress_box)
    progressText = view.findViewById(R.id.detail_progress_text)
    progressBar = view.findViewById(R.id.detail_progress_bar)
    primaryButton = view.findViewById(R.id.detail_primary_button)
    secondaryRow = view.findViewById(R.id.detail_secondary_row)
    secondaryButton = view.findViewById(R.id.detail_secondary_button)
    removeButton = view.findViewById(R.id.detail_remove_button)

    aboutCard = view.findViewById(R.id.detail_about_card)
    aboutPreviewView = view.findViewById(R.id.detail_about_preview)
    reviewsSection = view.findViewById(R.id.detail_reviews_section)
    reviewsHeading = view.findViewById(R.id.detail_reviews_heading)
    reviewsAverage = view.findViewById(R.id.detail_reviews_average)
    reviewsAllButton = view.findViewById(R.id.detail_reviews_all_button)
    reviewsWriteButton = view.findViewById(R.id.detail_reviews_write_button)

    ViewCompat.setAccessibilityHeading(titleView, true)
    ViewCompat.setAccessibilityHeading(reviewsHeading, true)

    ViewCompat.replaceAccessibilityAction(
      developerButton,
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
      getString(R.string.keyboard_store_developer_action),
      null,
    )
    ViewCompat.replaceAccessibilityAction(
      aboutCard,
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
      getString(R.string.keyboard_store_about_open_action),
      null,
    )

    aboutCard.setOnClickListener { openAbout() }
    reviewsWriteButton.setOnClickListener { openReviews(true) }
    reviewsAllButton.setOnClickListener { openReviews(false) }

    val mod = module
    val iconRes =
      mod?.let { KeyboardStoreMeta.infoFor(it).iconRes } ?: R.drawable.ic_store_tab_available
    iconView.setImageResource(iconRes)

    KeyboardStore.clearFeedback()
    KeyboardStore.state.observe(viewLifecycleOwner) { render(it) }
  }

  override fun onResume() {
    super.onResume()
    KeyboardStore.refresh(requireContext())
    render(KeyboardStore.state.value ?: KeyboardStore.State())
  }

  private fun render(state: KeyboardStore.State) {
    val context = context ?: return
    val mod = module
    val installed = mod?.isInstalled(context) ?: PluginManager.isInstalled(context, pluginId)
    val enabled = mod != null && installed && mod.isEnabled(context)
    val release = state.pluginReleases[pluginId]
    val manifest = PluginManager.readManifest(context, pluginId)
    val installedRev = mod?.revision(context) ?: PluginManager.installedVersion(context, pluginId)
    val isWorking = state.workingPluginId == pluginId
    val busy = state.workingPluginId != null || state.fetching
    val supported = mod?.isSupported ?: true
    val openableApp = manifest?.type == PluginManager.TYPE_APP || manifest?.type == PluginManager.TYPE_WEBAPP
    val info = mod?.let { KeyboardStoreMeta.infoFor(it) }

    val appName =
      release?.name
        ?: manifest?.name
        ?: mod?.let { getString(it.titleRes) }
        ?: pluginId
    titleView.text = appName
    activity?.title = appName
    view?.let { ViewCompat.setAccessibilityPaneTitle(it, appName) }

    val developerName =
      release?.author?.takeIf { it.isNotBlank() }
        ?: getString(R.string.keyboard_store_developer_default)
    developerButton.text = developerName
    developerButton.contentDescription =
      getString(R.string.keyboard_store_developer_label, developerName)
    developerButton.setOnClickListener { openDeveloperApps(developerName) }

    val shortAbout =
      release?.summary?.takeIf { it.isNotBlank() }
        ?: info?.let { getString(it.taglineRes) }
        ?: release?.description?.takeIf { it.isNotBlank() }
        ?: info?.let { getString(it.descriptionRes) }
        ?: getString(R.string.keyboard_store_plugin_default_tagline)
    aboutPreviewView.text = shortAbout
    aboutCard.contentDescription =
      "${getString(R.string.keyboard_store_about_card_heading)}. $shortAbout"

    val (statusText, _) = KeyboardStoreMeta.statusForPlugin(context, pluginId, mod, state)
    val metaParts = mutableListOf<String>()
    if (installed) {
      val installedName = manifest?.versionName ?: release?.takeIf { it.revision == installedRev }?.versionName
      if (!installedName.isNullOrBlank()) metaParts += "v$installedName"
    } else if (release != null) {
      metaParts += "v${release.versionName}"
      metaParts += Formatter.formatShortFileSize(context, release.bytes)
    }
    val feedback = state.feedback[pluginId]
    val rating = feedback?.ratingText(context)
    feedback?.downloadLabel?.let { metaParts += getString(R.string.keyboard_store_download_count, it) }
    metaParts += statusText
    metaLineView.text = metaParts.joinToString(" • ")
    reviewsSection.visibility = if (feedback != null) View.VISIBLE else View.GONE
    reviewsHeading.visibility = if (rating != null) View.VISIBLE else View.GONE
    reviewsAverage.visibility = if (rating != null) View.VISIBLE else View.GONE
    reviewsAverage.text = rating
    reviewsAllButton.visibility = if (rating != null) View.VISIBLE else View.GONE

    if (isWorking) {
      val label = KeyboardStoreMeta.progressLabel(context, state)
      progressBox.visibility = View.VISIBLE
      progressText.text = label
      ViewCompat.setStateDescription(primaryButton, label)
      val pct = state.progress
      if (state.stage == KeyboardStore.Stage.DOWNLOADING && pct != null) {
        progressBar.isIndeterminate = false
        progressBar.progress = pct
      } else {
        progressBar.isIndeterminate = true
      }
    } else {
      progressBox.visibility = View.GONE
      ViewCompat.setStateDescription(primaryButton, null)
    }

    when {
      isWorking -> {
        primaryButton.text = KeyboardStoreMeta.progressLabel(context, state)
        primaryButton.isEnabled = false
      }
      !supported -> {
        primaryButton.setText(R.string.keyboard_store_requires_android_11)
        primaryButton.isEnabled = false
      }
      release != null && !release.isCompatible -> {
        primaryButton.setText(R.string.plugin_update_requires_host)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { activity?.let { Updater.checkManually(it) } }
      }
      installed && release != null && release.revision > installedRev -> {
        primaryButton.text = getString(R.string.keyboard_store_btn_update_to, release.versionName)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { KeyboardStore.installPlugin(requireContext(), release) }
      }
      !installed && release != null -> {
        primaryButton.text =
          getString(
            R.string.keyboard_store_btn_install_with_size,
            Formatter.formatShortFileSize(context, release.bytes),
          )
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { KeyboardStore.installPlugin(requireContext(), release) }
      }
      !installed -> {
        primaryButton.setText(
          if (state.fetching) R.string.keyboard_store_fetching else R.string.keyboard_store_retry
        )
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener { KeyboardStore.refresh(requireContext()) }
      }
      mod == null && openableApp -> {
        primaryButton.setText(R.string.keyboard_store_btn_open_short)
        primaryButton.isEnabled = !busy
        primaryButton.setOnClickListener {
          startActivity(PluginAppActivity.createIntent(requireContext(), pluginId))
        }
      }
      mod == null -> {
        primaryButton.setText(R.string.keyboard_store_status_installed)
        primaryButton.isEnabled = false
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

    if (installed && !isWorking) {
      secondaryRow.visibility = View.VISIBLE
      removeButton.visibility = View.VISIBLE
      removeButton.isEnabled = !busy
      removeButton.contentDescription = getString(R.string.keyboard_store_remove, appName)
      removeButton.setOnClickListener {
        KeyboardStoreMeta.confirmRemovePlugin(requireContext(), pluginId, appName, mod)
      }

      secondaryButton.visibility = View.GONE
      val lp = removeButton.layoutParams as LinearLayout.LayoutParams
      lp.marginStart = 0
      removeButton.layoutParams = lp
    } else {
      secondaryRow.visibility = View.GONE
    }
  }

  private fun openReviews(compose: Boolean) {
    val containerId = (view?.parent as? ViewGroup)?.id ?: return
    parentFragmentManager.beginTransaction()
      .replace(containerId, KeyboardStoreReviewFragment.newInstance(pluginId, compose))
      .addToBackStack(null)
      .commit()
  }

  private fun openAbout() {
    val containerId = (view?.parent as? ViewGroup)?.id ?: return
    parentFragmentManager
      .beginTransaction()
      .replace(containerId, KeyboardStoreAboutFragment.newInstance(pluginId))
      .addToBackStack(null)
      .commit()
  }

  private fun openDeveloperApps(developerName: String) {
    val containerId = (view?.parent as? ViewGroup)?.id ?: return
    parentFragmentManager
      .beginTransaction()
      .replace(containerId, KeyboardStoreFragment.newDeveloperInstance(developerName))
      .addToBackStack(null)
      .commit()
  }

  companion object {
    private const val ARG_SPLIT_NAME = "split_name"

    fun newInstance(module: KeyboardModule): KeyboardStoreDetailFragment =
      newInstance(module.splitName)

    fun newInstance(pluginId: String): KeyboardStoreDetailFragment =
      KeyboardStoreDetailFragment().apply {
        arguments = Bundle().apply { putString(ARG_SPLIT_NAME, pluginId) }
      }
  }
}
