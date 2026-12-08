package com.google.android.accessibility.talkback.appstore

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.google.android.accessibility.talkback.R

internal object KeyboardStoreMeta {
  data class Info(
    @DrawableRes val iconRes: Int,
    @StringRes val taglineRes: Int,
    @StringRes val descriptionRes: Int,
    @StringRes val highlightsRes: Int,
  )

  enum class StatusTone(@ColorRes val bgRes: Int, @ColorRes val fgRes: Int) {
    INSTALLED(R.color.store_status_installed_bg, R.color.store_status_installed_fg),
    UPDATE(R.color.store_status_update_bg, R.color.store_status_update_fg),
    NEUTRAL(R.color.store_status_neutral_bg, R.color.store_status_neutral_fg),
  }

  fun infoFor(module: KeyboardModule): Info =
    when (module) {
      KeyboardModule.VIETNAMESE ->
        Info(
          iconRes = R.drawable.ic_store_vietnamese_keyboard,
          taglineRes = R.string.keyboard_store_vi_tagline,
          descriptionRes = R.string.keyboard_store_vi_description,
          highlightsRes = R.string.keyboard_store_vi_highlights,
        )
      KeyboardModule.BRAILLE ->
        Info(
          iconRes = R.drawable.ic_store_braille_keyboard,
          taglineRes = R.string.keyboard_store_braille_tagline,
          descriptionRes = R.string.keyboard_store_braille_description,
          highlightsRes = R.string.keyboard_store_braille_highlights,
        )
    }

  fun statusFor(
    context: Context,
    module: KeyboardModule,
    state: KeyboardStore.State,
  ): Pair<String, StatusTone> {
    val installed = module.isInstalled(context)
    val release = state.releases[module]
    return when {
      !module.isSupported ->
        context.getString(R.string.keyboard_store_requires_android_11) to StatusTone.NEUTRAL
      state.workingPluginId == module.splitName -> progressLabel(context, state) to StatusTone.UPDATE
      release != null && !release.isCompatible ->
        context.getString(R.string.plugin_update_requires_host) to StatusTone.UPDATE
      installed && release != null && release.revision > module.revision(context) ->
        context.getString(R.string.keyboard_store_status_update_available) to StatusTone.UPDATE
      installed && module.isSelected(context) ->
        context.getString(R.string.keyboard_store_status_active) to StatusTone.INSTALLED
      installed && module.isEnabled(context) ->
        context.getString(R.string.keyboard_store_status_enabled) to StatusTone.INSTALLED
      installed ->
        context.getString(R.string.keyboard_store_status_installed_disabled) to StatusTone.UPDATE
      state.fetching -> context.getString(R.string.keyboard_store_fetching) to StatusTone.NEUTRAL
      state.unavailable || release == null ->
        context.getString(R.string.keyboard_store_unavailable) to StatusTone.NEUTRAL
      else -> context.getString(R.string.keyboard_store_not_installed) to StatusTone.NEUTRAL
    }
  }

  fun statusForPlugin(
    context: Context,
    pluginId: String,
    module: KeyboardModule?,
    state: KeyboardStore.State,
  ): Pair<String, StatusTone> {
    if (module != null) return statusFor(context, module, state)
    val installed = PluginManager.isInstalled(context, pluginId)
    val release = state.pluginReleases[pluginId]
    return when {
      state.workingPluginId == pluginId -> progressLabel(context, state) to StatusTone.UPDATE
      release != null && !release.isCompatible ->
        context.getString(R.string.plugin_update_requires_host) to StatusTone.UPDATE
      installed && release != null && release.revision > PluginManager.installedVersion(context, pluginId) ->
        context.getString(R.string.keyboard_store_status_update_available) to StatusTone.UPDATE
      installed ->
        context.getString(R.string.keyboard_store_status_installed) to StatusTone.INSTALLED
      state.fetching -> context.getString(R.string.keyboard_store_fetching) to StatusTone.NEUTRAL
      state.unavailable || release == null ->
        context.getString(R.string.keyboard_store_unavailable) to StatusTone.NEUTRAL
      else -> context.getString(R.string.keyboard_store_not_installed) to StatusTone.NEUTRAL
    }
  }

  fun progressLabel(context: Context, state: KeyboardStore.State): String =
    when (state.stage) {
      KeyboardStore.Stage.DOWNLOADING ->
        state.progress?.let { context.getString(R.string.keyboard_store_stage_downloading, it) }
          ?: context.getString(R.string.keyboard_store_waiting)
      KeyboardStore.Stage.INSTALLING -> context.getString(R.string.keyboard_store_stage_installing)
      KeyboardStore.Stage.REMOVING -> context.getString(R.string.keyboard_store_stage_removing)
      KeyboardStore.Stage.IDLE -> context.getString(R.string.keyboard_store_waiting)
    }

  fun applyStatusPill(view: TextView, text: String, tone: StatusTone) {
    val context = view.context
    view.text = text
    view.setTextColor(ContextCompat.getColor(context, tone.fgRes))
    ViewCompat.setBackgroundTintList(
      view,
      ColorStateList.valueOf(ContextCompat.getColor(context, tone.bgRes)),
    )
  }

  fun confirmRemove(context: Context, module: KeyboardModule) {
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
      .setMessage(
        context.getString(R.string.keyboard_store_remove_prompt, context.getString(module.titleRes))
      )
      .setPositiveButton(R.string.keyboard_store_remove_confirm) { _, _ ->
        KeyboardStore.remove(context, module)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  fun confirmRemovePlugin(
    context: Context,
    pluginId: String,
    displayName: String,
    module: KeyboardModule?,
  ) {
    if (module != null) {
      confirmRemove(context, module)
      return
    }
    AlertDialog.Builder(context)
      .setMessage(context.getString(R.string.keyboard_store_remove_prompt, displayName))
      .setPositiveButton(R.string.keyboard_store_remove_confirm) { _, _ ->
        KeyboardStore.removePlugin(context, pluginId, displayName, null)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
