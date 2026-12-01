package com.google.android.accessibility.talkback.appstore

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment

class KeyboardStoreFragment : TalkbackBaseFragment() {
  override fun getTitle(): CharSequence = getText(R.string.keyboard_store_title)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
    KeyboardStore.state.observe(this) { render(it) }
    KeyboardStore.confirmation.observe(this) { intent ->
      if (intent != null && isResumed) launchConfirmation(intent)
    }
  }

  override fun onResume() {
    super.onResume()
    render(KeyboardStore.state.value ?: KeyboardStore.State())
    KeyboardStore.confirmation.value?.let(::launchConfirmation)
    if (KeyboardModule.values().any { it.isSupported }) KeyboardStore.refresh(requireContext())
  }

  private fun launchConfirmation(intent: Intent) {
    KeyboardStore.confirmation.value = null
    if (runCatching { startActivity(intent) }.isFailure) KeyboardStore.complete(requireContext(), false)
  }

  private fun render(state: KeyboardStore.State) {
    val context = context ?: return
    val screen = preferenceScreen ?: return
    for (module in KeyboardModule.values()) {
      val key = module.splitName
      val group = screen.findPreference<PreferenceCategory>(key) ?: PreferenceCategory(context).apply {
        this.key = key
        setTitle(module.titleRes)
        screen.addPreference(this)
      }
      val installed = module.isInstalled(context)
      val release = state.releases[module]
      val update = installed && release != null && release.revision > module.revision(context)
      val summary = when {
        !module.isSupported -> getText(R.string.keyboard_store_requires_android_11)
        state.working == module && state.progress != null ->
          getString(R.string.keyboard_store_downloading, state.progress)
        state.working == module -> getText(R.string.keyboard_store_waiting)
        state.failure -> getText(R.string.keyboard_store_failed)
        installed -> getText(R.string.keyboard_store_installed)
        state.fetching -> getText(R.string.keyboard_store_fetching)
        state.unavailable || release == null -> getText(R.string.keyboard_store_unavailable)
        else -> getText(R.string.keyboard_store_not_installed)
      }
      group.title = getString(R.string.keyboard_store_heading, getString(module.titleRes), summary)
      val free = state.working == null && !state.fetching
      val installTitle = if (update) R.string.keyboard_store_update else R.string.keyboard_store_install
      action(group, "$key-install", getString(installTitle, getString(module.titleRes)),
        module.isSupported && release != null && (!installed || update), free) {
        release?.let { install(it) }
      }
      action(group, "$key-enable", getText(R.string.keyboard_store_enable), installed && !module.isEnabled(context), free) {
        startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
      }
      action(group, "$key-choose", getText(R.string.keyboard_store_choose), installed && module.isEnabled(context), free) {
        context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
      }
      action(group, "$key-remove", getString(R.string.keyboard_store_remove, getString(module.titleRes)), installed, free) { remove(module) }
    }
    action(screen, "keyboard-store-refresh", getText(R.string.keyboard_store_retry),
      state.unavailable || state.failure, !state.fetching && state.working == null) {
      KeyboardStore.refresh(context)
    }
  }

  private fun action(
    group: androidx.preference.PreferenceGroup,
    key: String,
    title: CharSequence,
    visible: Boolean,
    enabled: Boolean,
    click: () -> Unit,
  ) {
    val row = group.findPreference<Preference>(key) ?: Preference(group.context).apply {
      this.key = key
      isPersistent = false
      group.addPreference(this)
    }
    row.setTitle(title)
    row.isVisible = visible
    row.isEnabled = enabled
    row.setOnPreferenceClickListener { click(); true }
  }

  private fun install(release: KeyboardCatalog.Release) {
    val context = requireContext()
    if (!context.packageManager.canRequestPackageInstalls()) {
      startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.fromParts("package", context.packageName, null)))
      return
    }
    KeyboardStore.install(context, release)
  }

  private fun remove(module: KeyboardModule) {
    val context = requireContext()
    if (module.isSelected(context)) {
      AlertDialog.Builder(context)
        .setMessage(R.string.keyboard_store_switch_first)
        .setPositiveButton(R.string.keyboard_store_choose) { _, _ ->
          context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
      return
    }
    AlertDialog.Builder(context)
      .setMessage(getString(R.string.keyboard_store_remove_prompt, getString(module.titleRes)))
      .setPositiveButton(R.string.keyboard_store_remove_confirm) { _, _ -> KeyboardStore.remove(context, module) }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
