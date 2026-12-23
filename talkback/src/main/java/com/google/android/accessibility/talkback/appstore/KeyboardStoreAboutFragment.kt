package com.google.android.accessibility.talkback.appstore

import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import com.google.android.accessibility.talkback.R

/** Dedicated Play Store-style "About this app" screen: description, what's new, version, permissions. */
class KeyboardStoreAboutFragment : Fragment() {
  private lateinit var pluginId: String
  private var module: KeyboardModule? = null

  private lateinit var appTitleView: TextView
  private lateinit var descriptionHeading: TextView
  private lateinit var descriptionBody: TextView
  private lateinit var highlightsHeading: TextView
  private lateinit var highlightsBody: TextView
  private lateinit var changelogSection: LinearLayout
  private lateinit var changelogHeading: TextView
  private lateinit var changelogBody: TextView
  private lateinit var versionHeading: TextView
  private lateinit var versionBody: TextView
  private lateinit var permissionsHeading: TextView
  private lateinit var permissionsBody: TextView

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    pluginId = arguments?.getString(ARG_PLUGIN_ID)?.trim().orEmpty().ifEmpty {
      KeyboardModule.VIETNAMESE.splitName
    }
    module = KeyboardModule.values().firstOrNull { it.splitName == pluginId }
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View = inflater.inflate(R.layout.fragment_keyboard_store_about, container, false)

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)

    appTitleView = view.findViewById(R.id.about_app_title)
    descriptionHeading = view.findViewById(R.id.about_description_heading)
    descriptionBody = view.findViewById(R.id.about_description_body)
    highlightsHeading = view.findViewById(R.id.about_highlights_heading)
    highlightsBody = view.findViewById(R.id.about_highlights_body)
    changelogSection = view.findViewById(R.id.about_changelog_section)
    changelogHeading = view.findViewById(R.id.about_changelog_heading)
    changelogBody = view.findViewById(R.id.about_changelog_body)
    versionHeading = view.findViewById(R.id.about_version_heading)
    versionBody = view.findViewById(R.id.about_version_body)
    permissionsHeading = view.findViewById(R.id.about_permissions_heading)
    permissionsBody = view.findViewById(R.id.about_permissions_body)

    ViewCompat.setAccessibilityHeading(descriptionHeading, true)
    ViewCompat.setAccessibilityHeading(highlightsHeading, true)
    ViewCompat.setAccessibilityHeading(changelogHeading, true)
    ViewCompat.setAccessibilityHeading(versionHeading, true)
    ViewCompat.setAccessibilityHeading(permissionsHeading, true)

    KeyboardStore.state.observe(viewLifecycleOwner) { render(it) }
  }

  override fun onResume() {
    super.onResume()
    activity?.setTitle(R.string.keyboard_store_about_screen_title)
    render(KeyboardStore.state.value ?: KeyboardStore.State())
  }

  private fun render(state: KeyboardStore.State) {
    val context = context ?: return
    val mod = module
    val release = state.pluginReleases[pluginId]
    val manifest = PluginManager.readManifest(context, pluginId)
    val info = mod?.let { KeyboardStoreMeta.infoFor(it) }

    val appName =
      release?.name
        ?: manifest?.name
        ?: mod?.let { getString(it.titleRes) }
        ?: pluginId
    appTitleView.text = appName
    view?.let { ViewCompat.setAccessibilityPaneTitle(it, getString(R.string.keyboard_store_about_screen_title)) }

    val description =
      release?.description
        ?: info?.let { getString(it.descriptionRes) }
        ?: release?.summary
        ?: getString(R.string.keyboard_store_plugin_default_tagline)
    descriptionBody.text = description

    val highlights =
      release?.highlights?.trim().orEmpty().ifEmpty {
        info?.let { getString(it.highlightsRes).trim() }.orEmpty()
      }
    if (highlights.isNotEmpty()) {
      highlightsHeading.visibility = View.VISIBLE
      highlightsBody.visibility = View.VISIBLE
      highlightsBody.text = highlights
    } else {
      highlightsHeading.visibility = View.GONE
      highlightsBody.visibility = View.GONE
    }

    val changelog = release?.changelog?.trim().orEmpty()
    if (changelog.isNotEmpty()) {
      changelogSection.visibility = View.VISIBLE
      changelogBody.text = changelog
    } else {
      changelogSection.visibility = View.GONE
    }

    val versionLines = mutableListOf<String>()
    val versionName = release?.versionName ?: manifest?.versionCode?.toString()
    if (versionName != null) {
      versionLines += getString(R.string.keyboard_store_version_label, versionName)
    }
    val revision = release?.revision ?: mod?.revision(context) ?: PluginManager.installedVersion(context, pluginId)
    if (revision > 0) {
      versionLines += getString(R.string.keyboard_store_revision_label, revision)
    }
    if (release != null && release.bytes > 0L) {
      versionLines += getString(
        R.string.keyboard_store_size_label,
        Formatter.formatShortFileSize(context, release.bytes),
      )
    }
    val developer = release?.author?.takeIf { it.isNotBlank() }
      ?: getString(R.string.keyboard_store_developer_default)
    versionLines += getString(R.string.keyboard_store_developer_label, developer)
    if (release != null) {
      versionLines += getString(R.string.keyboard_store_min_host_label, release.minHostApi)
    }
    versionBody.text = versionLines.joinToString("\n")

    val permissions = release?.permissions.orEmpty()
    permissionsBody.text =
      if (permissions.isNotEmpty()) {
        permissions.joinToString("\n") { "• $it" }
      } else {
        getString(R.string.keyboard_store_permissions_none)
      }
  }

  companion object {
    private const val ARG_PLUGIN_ID = "plugin_id"

    fun newInstance(pluginId: String): KeyboardStoreAboutFragment =
      KeyboardStoreAboutFragment().apply {
        arguments = Bundle().apply { putString(ARG_PLUGIN_ID, pluginId) }
      }
  }
}
