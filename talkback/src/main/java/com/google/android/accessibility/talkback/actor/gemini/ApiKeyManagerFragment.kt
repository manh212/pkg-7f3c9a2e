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

package com.google.android.accessibility.talkback.actor.gemini

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import com.google.android.accessibility.material.preference.AccessibilitySuitePreference
import com.google.android.accessibility.material.preference.AccessibilitySuitePreferenceCategory
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.talkback.report.DiagnosticCredentialPrefs
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText
import kotlin.math.ceil

/**
 * Unified API key management screen for any [AiProvider], including Gemini. Supports adding,
 * editing, enabling/disabling, deleting keys, selecting the active key, and choosing the rotation
 * strategy.
 */
class ApiKeyManagerFragment : TalkbackBaseFragment() {

  private val provider: AiProvider by lazy {
    AiProvider.of(arguments?.getString(ARG_PROVIDER)) ?: AiProvider.GEMINI
  }

  private val prefs by lazy {
    SharedPreferencesUtils.getSharedPreferences(requireContext().applicationContext)
  }

  override fun getTitle(): CharSequence =
    getString(R.string.title_pref_gemini_api_key_of, getString(provider.label))

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    preferenceManager.setStorageDeviceProtected()
    build()
  }

  override fun onResume() {
    super.onResume()
    build()
  }

  private fun build() {
    val context = requireContext()
    val screen: PreferenceScreen = preferenceManager.createPreferenceScreen(context)
    val entries = AiApiKeyPool.list(prefs, provider)
    val activeId = AiApiKeyPool.activeId(prefs, provider)

    screen.addPreference(
      row(
        key = "pref_api_key_add",
        title = getString(R.string.api_key_manager_add),
        summary = null,
      ) {
        showEditorDialog(existing = null)
      }
    )

    if (entries.size >= 2) {
      val mode = AiApiKeyPool.rotationMode(prefs, provider)
      screen.addPreference(
        row(
          key = "pref_api_key_rotation_mode",
          title = getString(R.string.api_key_manager_rotation_mode),
          summary = rotationModeLabel(mode),
        ) {
          showRotationModeDialog()
        }
      )
    }

    val category =
      AccessibilitySuitePreferenceCategory(context).apply {
        key = "pref_api_key_list_category"
        title = getString(R.string.api_key_manager_list_title)
      }
    screen.addPreference(category)

    if (entries.isEmpty()) {
      val emptySummary =
        if (provider == AiProvider.GEMINI && BuildConfig.GEMINI_API_KEY.isNotBlank()) {
          getString(R.string.summary_pref_gemini_api_key_built_in)
        } else {
          getString(R.string.api_key_manager_empty)
        }
      category.addPreference(
        AccessibilitySuitePreference(context).apply {
          key = "pref_api_key_empty"
          isPersistent = false
          isIconSpaceReserved = false
          isSelectable = false
          title = emptySummary
        }
      )
    } else {
      val defaultPrefix = getString(R.string.api_key_manager_default_label)
      entries.forEachIndexed { index, entry ->
        val isActive = entry.id == activeId && entry.enabled
        category.addPreference(
          row(
            key = "pref_api_key_item_${entry.id}",
            title = entry.displayName(index, defaultPrefix),
            summary = statusLabel(entry, isActive),
          ) {
            showItemActionsDialog(entry, index, isActive)
          }
        )
      }
    }

    preferenceScreen = screen
  }

  private fun row(
    key: String,
    title: CharSequence,
    summary: CharSequence?,
    onClick: () -> Unit,
  ): Preference =
    AccessibilitySuitePreference(requireContext()).apply {
      this.key = key
      isPersistent = false
      isIconSpaceReserved = false
      this.title = title
      this.summary = summary
      setOnPreferenceClickListener {
        onClick()
        true
      }
    }

  private fun rotationModeLabel(mode: AiApiKeyPool.RotationMode): String =
    when (mode) {
      AiApiKeyPool.RotationMode.ON_ERROR -> getString(R.string.api_key_rotation_on_error)
      AiApiKeyPool.RotationMode.ROUND_ROBIN -> getString(R.string.api_key_rotation_round_robin)
    }

  private fun statusLabel(entry: AiApiKeyPool.ApiKeyEntry, isActive: Boolean): String =
    when (val health = AiApiKeyPool.healthOf(provider, entry)) {
      AiApiKeyPool.KeyHealth.Disabled -> getString(R.string.api_key_status_disabled)
      AiApiKeyPool.KeyHealth.Invalid -> getString(R.string.api_key_status_invalid)
      is AiApiKeyPool.KeyHealth.Cooldown -> {
        val seconds = ceil(health.remainingMs / 1000.0).toInt().coerceAtLeast(1)
        getString(R.string.api_key_status_cooldown, seconds)
      }
      AiApiKeyPool.KeyHealth.Ready ->
        if (isActive) getString(R.string.api_key_status_active)
        else getString(R.string.api_key_status_ready)
    }

  private fun showRotationModeDialog() {
    val modes = AiApiKeyPool.RotationMode.entries
    val current = AiApiKeyPool.rotationMode(prefs, provider)
    AlertDialog.Builder(requireContext())
      .setTitle(R.string.api_key_manager_rotation_mode)
      .setSingleChoiceItems(
        modes.map(::rotationModeLabel).toTypedArray(),
        modes.indexOf(current),
      ) { dialog, which ->
        dialog.dismiss()
        AiApiKeyPool.setRotationMode(prefs, provider, modes[which])
        build()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showItemActionsDialog(
    entry: AiApiKeyPool.ApiKeyEntry,
    index: Int,
    isActive: Boolean,
  ) {
    val defaultPrefix = getString(R.string.api_key_manager_default_label)
    val actions = mutableListOf<Pair<String, () -> Unit>>()
    if (entry.enabled && !isActive) {
      actions.add(
        getString(R.string.api_key_action_use) to {
          AiApiKeyPool.setActiveId(prefs, provider, entry.id)
          AiProvider.afterSetUpChanged(prefs, provider)
          build()
        }
      )
    }
    actions.add(getString(R.string.api_key_action_edit) to { showEditorDialog(existing = entry) })
    actions.add(
      getString(
        if (entry.enabled) R.string.api_key_action_disable else R.string.api_key_action_enable
      ) to {
        AiApiKeyPool.update(prefs, provider, entry.id, entry.key, entry.label, !entry.enabled)
        AiProvider.afterSetUpChanged(prefs, provider)
        build()
      }
    )
    actions.add(
      getString(R.string.api_key_action_delete) to {
        confirmDelete(entry, index)
      }
    )
    AlertDialog.Builder(requireContext())
      .setTitle(entry.displayName(index, defaultPrefix))
      .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
        actions[which].second()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun confirmDelete(entry: AiApiKeyPool.ApiKeyEntry, index: Int) {
    val defaultPrefix = getString(R.string.api_key_manager_default_label)
    AlertDialog.Builder(requireContext())
      .setTitle(R.string.api_key_delete_confirm_title)
      .setMessage(getString(R.string.api_key_delete_confirm_message, entry.displayName(index, defaultPrefix)))
      .setPositiveButton(R.string.api_key_action_delete) { _, _ ->
        AiApiKeyPool.delete(prefs, provider, entry.id)
        AiProvider.afterSetUpChanged(prefs, provider)
        build()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showEditorDialog(existing: AiApiKeyPool.ApiKeyEntry?) {
    val context = requireContext()
    val padding = (24 * resources.displayMetrics.density).toInt()
    val topSpacing = (8 * resources.displayMetrics.density).toInt()

    val labelField =
      KeyboardSafeEditText(context).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        isSingleLine = true
        setHint(R.string.api_key_label_hint)
        setText(existing?.label.orEmpty())
      }

    val keyField =
      KeyboardSafeEditText(context).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        isSingleLine = true
        setHint(R.string.gemini_api_key_hint)
        setText(existing?.key.orEmpty())
        DiagnosticCredentialPrefs.watchKeyEntry(this)
        post { requestFocus() }
      }

    val container =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, topSpacing, padding, 0)
        addView(labelField)
        addView(keyField)
      }

    val title =
      if (existing == null) getString(R.string.api_key_manager_add)
      else getString(R.string.api_key_action_edit)

    val builder =
      AlertDialog.Builder(context)
        .setTitle(title)
        .setView(container)
        .setPositiveButton(R.string.gemini_api_key_save) { _, _ ->
          val rawKey = keyField.text.toString()
          val rawLabel = labelField.text.toString()
          val saved =
            if (existing == null) {
              AiApiKeyPool.add(prefs, provider, rawKey, rawLabel) != null
            } else {
              AiApiKeyPool.update(prefs, provider, existing.id, rawKey, rawLabel, existing.enabled)
            }
          if (!saved) {
            Toast.makeText(context, R.string.api_key_save_invalid_or_duplicate, Toast.LENGTH_LONG)
              .show()
          } else {
            AiProvider.afterSetUpChanged(prefs, provider)
            build()
          }
        }
        .setNegativeButton(android.R.string.cancel, null)

    if (existing == null && provider.keyUrl.isNotEmpty()) {
      builder.setNeutralButton(R.string.gemini_api_key_get) { _, _ ->
        try {
          startActivity(Intent(Intent.ACTION_VIEW, provider.keyUrl.toUri()))
        } catch (_: ActivityNotFoundException) {
          // No browser installed.
        }
      }
    }

    builder.show()
  }

  companion object {
    const val ARG_PROVIDER = "provider"

    @JvmStatic
    fun summaryFor(context: android.content.Context, prefs: android.content.SharedPreferences, provider: AiProvider): String {
      val entries = AiApiKeyPool.list(prefs, provider)
      val enabledCount = entries.count { it.enabled }
      return when {
        enabledCount > 1 -> context.getString(R.string.api_key_summary_count, enabledCount)
        enabledCount == 1 -> context.getString(R.string.ai_provider_set)
        entries.isNotEmpty() -> context.getString(R.string.api_key_status_disabled)
        provider == AiProvider.GEMINI && BuildConfig.GEMINI_API_KEY.isNotBlank() ->
          context.getString(R.string.summary_pref_gemini_api_key_built_in)
        else -> context.getString(R.string.ai_provider_not_set)
      }
    }
  }
}
