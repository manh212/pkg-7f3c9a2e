package com.google.android.accessibility.talkback.monitor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateFormat
import androidx.preference.PreferenceGroup
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.NotificationCodeFragment
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils
import java.util.Date

class FullScreenMonitorAppFragment :
  NotificationCodeFragment(R.string.full_screen_monitor_apps) {

  private val packageName: String by lazy {
    requireArguments().getString(ARG_PACKAGE).orEmpty()
  }

  override fun getTitle(): CharSequence =
    NotificationReader.appName(requireContext(), packageName)

  override fun build(screen: PreferenceGroup) {
    val context = requireContext()
    val selected = prefs.getStringSet(FullScreenMonitor.KEY_APPS, emptySet()).orEmpty()
    val isMonitored = packageName in selected

    screen.switch(
      getString(R.string.full_screen_monitor_app_always_title),
      isMonitored,
    ) { checked ->
      val updated = prefs.getStringSet(FullScreenMonitor.KEY_APPS, emptySet()).orEmpty().toMutableSet()
      if (checked) updated.add(packageName) else updated.remove(packageName)
      prefs.edit().putStringSet(FullScreenMonitor.KEY_APPS, updated).apply()
      rebuild()
    }

    val config = MonitorConfig.appConfig(prefs, packageName)
    val modes = MonitorMode.entries
    screen.action(
      getString(R.string.full_screen_monitor_app_mode_title),
      MonitorConfig.modeLabel(context, config.mode),
    ) {
      choose(
        getString(R.string.full_screen_monitor_app_mode_title),
        modes.map { MonitorConfig.modeLabel(context, it) },
        modes.indexOf(config.mode),
      ) { index ->
        MonitorConfig.updateAppConfig(prefs, packageName) { it.copy(mode = modes[index]) }
        rebuild()
      }
    }

    val regions = listOf<MonitorRegion?>(null) + MonitorRegion.entries
    val regionLabels = regions.map { region ->
      region?.let { MonitorConfig.regionLabel(context, it) }
        ?: getString(R.string.full_screen_monitor_tri_default)
    }
    screen.action(
      getString(R.string.full_screen_monitor_app_region_title),
      config.region?.let { MonitorConfig.regionLabel(context, it) }
        ?: getString(R.string.full_screen_monitor_tri_default),
    ) {
      choose(
        getString(R.string.full_screen_monitor_app_region_title),
        regionLabels,
        regions.indexOf(config.region),
      ) { index ->
        MonitorConfig.updateAppConfig(prefs, packageName) { it.copy(region = regions[index]) }
        rebuild()
      }
    }

    val triStates = TriState.entries
    screen.action(
      getString(R.string.full_screen_monitor_app_interrupt_title),
      MonitorConfig.triStateLabel(context, config.interruptOld),
    ) {
      choose(
        getString(R.string.full_screen_monitor_app_interrupt_title),
        triStates.map { MonitorConfig.triStateLabel(context, it) },
        triStates.indexOf(config.interruptOld),
      ) { index ->
        MonitorConfig.updateAppConfig(prefs, packageName) {
          it.copy(interruptOld = triStates[index])
        }
        rebuild()
      }
    }

    screen.action(
      getString(R.string.full_screen_monitor_app_translate_title),
      MonitorConfig.triStateLabel(context, config.autoTranslate),
    ) {
      choose(
        getString(R.string.full_screen_monitor_app_translate_title),
        triStates.map { MonitorConfig.triStateLabel(context, it) },
        triStates.indexOf(config.autoTranslate),
      ) { index ->
        MonitorConfig.updateAppConfig(prefs, packageName) {
          it.copy(autoTranslate = triStates[index])
        }
        rebuild()
      }
    }
  }

  companion object {
    const val ARG_PACKAGE = "package_name"
  }
}

class MonitorVipKeywordsFragment :
  NotificationCodeFragment(R.string.full_screen_monitor_vip_keywords_title) {

  override fun build(screen: PreferenceGroup) {
    screen.action(getString(R.string.full_screen_monitor_vip_add)) {
      askText(
        title = getString(R.string.full_screen_monitor_vip_add),
        hint = getString(R.string.full_screen_monitor_vip_hint),
      ) { text, _, _ ->
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
          getString(R.string.full_screen_monitor_vip_empty_error)
        } else {
          val current = MonitorConfig.vipKeywords(prefs)
          MonitorConfig.saveVipKeywords(prefs, current + trimmed)
          rebuild()
          null
        }
      }
    }

    val keywords = MonitorConfig.vipKeywords(prefs)
    if (keywords.isEmpty()) {
      screen.information(getString(R.string.full_screen_monitor_vip_empty))
      return
    }
    for (keyword in keywords) {
      screen.action(keyword) {
        choose(
          keyword,
          listOf(getString(R.string.full_screen_monitor_vip_remove)),
        ) {
          MonitorConfig.removeVipKeyword(prefs, keyword)
          rebuild()
        }
      }
    }
  }
}

class MonitorHistoryFragment :
  NotificationCodeFragment(R.string.full_screen_monitor_history_title) {

  override fun build(screen: PreferenceGroup) {
    val context = requireContext()
    val entries = MonitorHistory.entries()
    if (entries.isEmpty()) {
      screen.information(getString(R.string.full_screen_monitor_history_empty))
      return
    }

    screen.action(getString(R.string.full_screen_monitor_history_clear)) {
      MonitorHistory.clear()
      rebuild()
    }

    val timeFormat = DateFormat.getTimeFormat(context)
    for (entry in entries) {
      val appName = NotificationReader.appName(context, entry.packageName)
      val time = timeFormat.format(Date(entry.timestampMillis))
      val summary = if (entry.vip) {
        getString(R.string.full_screen_monitor_history_summary_vip, appName, time)
      } else {
        getString(R.string.full_screen_monitor_history_summary, appName, time)
      }
      screen.action(entry.text, summary) {
        val numbers = MonitorHistory.extractNumbers(entry.text)
        val actions = mutableListOf(
          getString(R.string.full_screen_monitor_history_action_read),
          getString(R.string.full_screen_monitor_history_action_copy),
          getString(R.string.full_screen_monitor_history_action_spell),
        )
        for (number in numbers) {
          actions.add(getString(R.string.full_screen_monitor_history_action_copy_number, number))
        }
        choose(entry.text, actions) { index ->
          when (index) {
            0 -> PreferencesActivityUtils.announceText(entry.text, context)
            1 -> copyText(context, entry.text)
            2 -> PreferencesActivityUtils.announceText(MonitorHistory.spellByCharacters(entry.text), context)
            else -> {
              val number = numbers.getOrNull(index - 3)
              if (number != null) copyText(context, number)
            }
          }
        }
      }
    }
  }

  private fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.full_screen_monitor_title), text))
    PreferencesActivityUtils.announceText(
      getString(R.string.full_screen_monitor_history_copied),
      context,
    )
  }
}
