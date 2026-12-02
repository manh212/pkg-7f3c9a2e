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

class KeyboardStoreDetailFragment : Fragment() {
  private lateinit var pluginId: String
  private var module: KeyboardModule? = null

  private lateinit var iconView: ImageView
  private lateinit var titleView: TextView
  private lateinit var metaLineView: TextView

  private lateinit var progressBox: LinearLayout
  private lateinit var progressText: TextView
  private lateinit var progressBar: ProgressBar
  private lateinit var primaryButton: MaterialButton
  private lateinit var secondaryRow: LinearLayout
  private lateinit var secondaryButton: MaterialButton
  private lateinit var removeButton: MaterialButton

  private lateinit var changelogHeading: TextView
  private lateinit var changelogView: TextView
  private lateinit var descriptionView: TextView
  private lateinit var highlightsHeading: TextView
  private lateinit var highlightsView: TextView
  private lateinit var infoFooterView: TextView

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
    metaLineView = view.findViewById(R.id.detail_meta_line)

    progressBox = view.findViewById(R.id.detail_progress_box)
    progressText = view.findViewById(R.id.detail_progress_text)
    progressBar = view.findViewById(R.id.detail_progress_bar)
    primaryButton = view.findViewById(R.id.detail_primary_button)
    secondaryRow = view.findViewById(R.id.detail_secondary_row)
    secondaryButton = view.findViewById(R.id.detail_secondary_button)
    removeButton = view.findViewById(R.id.detail_remove_button)

    changelogHeading = view.findViewById(R.id.detail_changelog_heading)
    changelogView = view.findViewById(R.id.detail_changelog)
    descriptionView = view.findViewById(R.id.detail_description)
    highlightsHeading = view.findViewById(R.id.detail_highlights_heading)
    highlightsView = view.findViewById(R.id.detail_highlights)
    infoFooterView = view.findViewById(R.id.detail_info_footer)

    ViewCompat.setAccessibilityHeading(titleView, true)
    ViewCompat.setAccessibilityHeading(changelogHeading, true)
    ViewCompat.setAccessibilityHeading(view.findViewById(R.id.detail_about_heading), true)
    ViewCompat.setAccessibilityHeading(highlightsHeading, true)

    val mod = module
    val iconRes =
      mod?.let { KeyboardStoreMeta.infoFor(it).iconRes } ?: R.drawable.ic_store_tab_available
    iconView.setImageResource(iconRes)
    infoFooterView.text = getString(R.string.keyboard_store_info_footer, pluginId)

    KeyboardStore.state.observe(viewLifecycleOwner) { render(it) }
  }

  override fun onResume() {
    super.onResume()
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
    val hasUpdate = installed && release != null && release.revision > installedRev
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

    descriptionView.text =
      release?.description
        ?: info?.let { getString(it.descriptionRes) }
        ?: release?.summary
        ?: getString(R.string.keyboard_store_plugin_default_tagline)

    val highlightsText = release?.highlights ?: info?.let { getString(it.highlightsRes) }.orEmpty()
    highlightsView.text = highlightsText
    val showHighlights = highlightsText.isNotBlank()
    highlightsHeading.visibility = if (showHighlights) View.VISIBLE else View.GONE
    highlightsView.visibility = if (showHighlights) View.VISIBLE else View.GONE

    val changelogText = release?.changelog
    val showChangelog = !changelogText.isNullOrBlank()
    changelogHeading.visibility = if (showChangelog) View.VISIBLE else View.GONE
    changelogView.visibility = if (showChangelog) View.VISIBLE else View.GONE
    if (showChangelog) changelogView.text = changelogText

    val (statusText, _) = KeyboardStoreMeta.statusForPlugin(context, pluginId, mod, state)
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
    metaParts += statusText
    metaLineView.text = metaParts.joinToString(" • ")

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
      hasUpdate && release != null -> {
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

      if (hasUpdate && (mod != null || openableApp)) {
        secondaryButton.visibility = View.VISIBLE
        secondaryButton.isEnabled = !busy
        val lp = removeButton.layoutParams as LinearLayout.LayoutParams
        lp.marginStart = (10 * resources.displayMetrics.density).toInt()
        removeButton.layoutParams = lp
        when {
          mod == null -> {
            secondaryButton.setText(R.string.keyboard_store_btn_open_short)
            secondaryButton.setOnClickListener {
              startActivity(PluginAppActivity.createIntent(requireContext(), pluginId))
            }
          }
          !enabled -> {
            secondaryButton.setText(R.string.keyboard_store_btn_enable_short)
            secondaryButton.setOnClickListener {
              startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
          }
          else -> {
            secondaryButton.setText(R.string.keyboard_store_btn_choose_short)
            secondaryButton.setOnClickListener {
              context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
            }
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
