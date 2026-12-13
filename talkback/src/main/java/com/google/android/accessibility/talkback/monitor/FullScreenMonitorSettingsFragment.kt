package com.google.android.accessibility.talkback.monitor

import android.content.Context
import android.content.Intent
import androidx.preference.PreferenceGroup
import com.google.android.accessibility.material.preference.AccessibilitySuiteListPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.NotificationCodeFragment
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.talkback.speech.VoiceProfileNames
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import java.util.concurrent.Executors

class FullScreenMonitorSettingsFragment :
  NotificationCodeFragment(R.string.full_screen_monitor_title) {

  private var installed: List<Pair<String, String>>? = null

  override fun build(screen: PreferenceGroup) {
    val context = requireContext()
    screen.switch(
      getString(R.string.full_screen_monitor_manual_title),
      prefs.getBoolean(FullScreenMonitor.KEY_MANUAL, false),
    ) { checked ->
      if (checked != prefs.getBoolean(FullScreenMonitor.KEY_MANUAL, false)) {
        FullScreenMonitor.setManualFromSettings(context, checked)
        rebuild()
      }
    }

    val modes = MonitorMode.entries
    val currentMode = MonitorConfig.defaultMode(prefs)
    screen.action(
      getString(R.string.full_screen_monitor_default_mode_title),
      MonitorConfig.modeLabel(context, currentMode),
    ) {
      choose(
        getString(R.string.full_screen_monitor_default_mode_title),
        modes.map { MonitorConfig.modeLabel(context, it) },
        modes.indexOf(currentMode),
      ) { index ->
        MonitorConfig.setDefaultMode(prefs, modes[index])
        rebuild()
      }
    }

    val regions = MonitorRegion.entries
    val currentRegion = MonitorConfig.defaultRegion(prefs)
    screen.action(
      getString(R.string.full_screen_monitor_default_region_title),
      MonitorConfig.regionLabel(context, currentRegion),
    ) {
      choose(
        getString(R.string.full_screen_monitor_default_region_title),
        regions.map { MonitorConfig.regionLabel(context, it) },
        regions.indexOf(currentRegion),
      ) { index ->
        MonitorConfig.setDefaultRegion(prefs, regions[index])
        rebuild()
      }
    }

    screen.switch(
      getString(R.string.full_screen_monitor_interrupt_subtitle_title),
      MonitorConfig.interruptSubtitle(prefs),
    ) { checked ->
      prefs.edit().putBoolean(MonitorConfig.KEY_INTERRUPT_SUBTITLE, checked).apply()
      rebuild()
    }

    screen.switch(
      getString(R.string.full_screen_monitor_auto_translate_title),
      MonitorConfig.autoTranslate(prefs),
    ) { checked ->
      prefs.edit().putBoolean(MonitorConfig.KEY_AUTO_TRANSLATE, checked).apply()
      rebuild()
    }

    screen.switch(
      getString(R.string.full_screen_monitor_defer_notifications_title),
      MonitorConfig.deferNotifications(prefs),
    ) { checked ->
      prefs.edit().putBoolean(MonitorConfig.KEY_DEFER_NOTIFICATIONS, checked).apply()
      rebuild()
    }

    val vipCount = MonitorConfig.vipKeywords(prefs).size
    screen.link(
      getString(R.string.full_screen_monitor_vip_keywords_title),
      if (vipCount == 0) {
        getString(R.string.full_screen_monitor_vip_empty)
      } else {
        getString(R.string.full_screen_monitor_vip_count, vipCount)
      },
      MonitorVipKeywordsFragment::class.java,
    ) {}

    val historyCount = MonitorHistory.entries().size
    screen.link(
      getString(R.string.full_screen_monitor_history_title),
      if (historyCount == 0) {
        getString(R.string.full_screen_monitor_history_empty)
      } else {
        getString(R.string.full_screen_monitor_history_count, historyCount)
      },
      MonitorHistoryFragment::class.java,
    ) {}

    val profiles = VoiceProfileNames.names(context, prefs)
    val voicePreference = AccessibilitySuiteListPreference(context).apply {
      key = FullScreenMonitor.KEY_VOICE_PROFILE
      setTitle(R.string.full_screen_monitor_voice_profile)
      entries = (listOf(getString(R.string.voice_profile_default)) + profiles.values).toTypedArray()
      entryValues = (listOf("") + profiles.keys).toTypedArray()
      summary = "%s"
      isIconSpaceReserved = false
    }
    screen.addPreference(voicePreference)
    voicePreference.value = FullScreenMonitor.voiceProfile(prefs)

    val eventVoicePreference = AccessibilitySuiteListPreference(context).apply {
      key = FullScreenMonitor.KEY_EVENT_VOICE_PROFILE
      setTitle(R.string.full_screen_monitor_event_voice_profile)
      entries = (
        listOf(getString(R.string.full_screen_monitor_event_voice_profile_default)) + profiles.values
        ).toTypedArray()
      entryValues = (listOf("") + profiles.keys).toTypedArray()
      summary = "%s"
      isIconSpaceReserved = false
    }
    screen.addPreference(eventVoicePreference)
    eventVoicePreference.value = FullScreenMonitor.eventVoiceProfile(prefs)

    val streamPreference = AccessibilitySuiteListPreference(context).apply {
      key = FullScreenMonitor.KEY_AUDIO_STREAM
      setTitle(R.string.full_screen_monitor_audio_stream)
      entries = arrayOf(
        getString(R.string.translation_bilingual_stream_default),
        *resources.getStringArray(R.array.timer_stream_entries),
      )
      entryValues = arrayOf(
        "",
        FailoverTextToSpeech.STREAM_VALUE_ACCESSIBILITY,
        FailoverTextToSpeech.STREAM_VALUE_MEDIA,
        FailoverTextToSpeech.STREAM_VALUE_RING,
      )
      summary = "%s"
      isIconSpaceReserved = false
    }
    screen.addPreference(streamPreference)
    streamPreference.value = FullScreenMonitor.audioStream(prefs)

    val filterCategory = screen.category(R.string.full_screen_monitor_filter_category)
    filterCategory.switch(
      getString(R.string.full_screen_monitor_filter_noise_title),
      FullScreenMonitor.filterNoise(prefs),
    ) { checked ->
      prefs.edit().putBoolean(FullScreenMonitor.KEY_FILTER_NOISE, checked).apply()
      rebuild()
    }
    filterCategory.switch(
      getString(R.string.full_screen_monitor_ignore_short_title),
      FullScreenMonitor.ignoreShort(prefs),
    ) { checked ->
      prefs.edit().putBoolean(FullScreenMonitor.KEY_IGNORE_SHORT, checked).apply()
      rebuild()
    }
    filterCategory.switch(
      getString(R.string.full_screen_monitor_clean_author_title),
      FullScreenMonitor.cleanAuthor(prefs),
    ) { checked ->
      prefs.edit().putBoolean(FullScreenMonitor.KEY_CLEAN_AUTHOR, checked).apply()
      rebuild()
    }

    val liveCategory = screen.category(R.string.full_screen_monitor_live_category)
    liveCategory.switch(
      getString(R.string.full_screen_monitor_read_joiner_title),
      FullScreenMonitor.readJoiner(prefs),
    ) { checked ->
      prefs.edit().putBoolean(FullScreenMonitor.KEY_READ_JOINER, checked).apply()
      rebuild()
    }
    liveCategory.switch(
      getString(R.string.full_screen_monitor_read_viewers_title),
      FullScreenMonitor.readViewers(prefs),
    ) { checked ->
      prefs.edit().putBoolean(FullScreenMonitor.KEY_READ_VIEWERS, checked).apply()
      rebuild()
    }

    screen.information(getString(R.string.full_screen_monitor_note))

    val category = screen.category(R.string.full_screen_monitor_apps)
    val apps = installed
    if (apps == null) {
      category.information(getString(R.string.notification_apps_loading))
      loadApps(context)
      return
    }
    val selected = prefs.getStringSet(FullScreenMonitor.KEY_APPS, emptySet()).orEmpty()
    val configs = MonitorConfig.appConfigs(prefs)
    val sortedApps = apps.sortedWith(
      compareByDescending<Pair<String, String>> { it.first in selected || it.first in configs }
        .thenBy { it.second.lowercase() },
    )
    for ((pkg, label) in sortedApps) {
      val summary = buildAppSummary(context, pkg in selected, configs[pkg])
      category.link(label, summary, FullScreenMonitorAppFragment::class.java) {
        putString(FullScreenMonitorAppFragment.ARG_PACKAGE, pkg)
      }
    }
  }

  private fun buildAppSummary(
    context: Context,
    monitored: Boolean,
    config: AppMonitorConfig?,
  ): String? {
    val parts = mutableListOf<String>()
    if (monitored) {
      parts.add(getString(R.string.full_screen_monitor_app_on))
    } else if (config != null && !config.isDefault) {
      parts.add(getString(R.string.full_screen_monitor_app_off))
    }
    if (config != null && !config.isDefault) {
      if (config.mode != MonitorMode.AUTO) {
        parts.add(MonitorConfig.modeLabel(context, config.mode))
      }
      if (config.region != null) {
        parts.add(MonitorConfig.regionLabel(context, config.region))
      }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" • ")
  }

  private fun loadApps(context: Context) {
    val app = context.applicationContext
    val saved = prefs.getStringSet(FullScreenMonitor.KEY_APPS, emptySet()).orEmpty().toList()
    EXECUTOR.execute {
      val launchable = app.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
      ).map { it.activityInfo.packageName }
      val list =
        (saved + launchable).distinct().filter { it != app.packageName }
          .map { it to NotificationReader.appName(app, it) }
          .sortedBy { it.second.lowercase() }
      activity?.runOnUiThread {
        if (isAdded) {
          installed = list
          rebuild()
        }
      }
    }
  }

  private companion object {
    val EXECUTOR = Executors.newSingleThreadExecutor()
  }
}
