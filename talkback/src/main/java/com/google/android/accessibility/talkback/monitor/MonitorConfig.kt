package com.google.android.accessibility.talkback.monitor

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.json.JSONArray
import org.json.JSONObject

enum class MonitorMode {
  AUTO,
  GENERAL,
  LIVE,
  SUBTITLE,
  STREAMING;

  companion object {
    fun of(name: String?): MonitorMode =
      entries.firstOrNull { it.name == name } ?: AUTO
  }
}

enum class MonitorRegion {
  FULL,
  TOP_HALF,
  BOTTOM_HALF,
  BOTTOM_THIRD;

  companion object {
    fun of(name: String?): MonitorRegion =
      entries.firstOrNull { it.name == name } ?: FULL
  }
}

enum class TriState {
  DEFAULT,
  ON,
  OFF;

  companion object {
    fun of(name: String?): TriState =
      entries.firstOrNull { it.name == name } ?: DEFAULT
  }
}

data class AppMonitorConfig(
  val mode: MonitorMode = MonitorMode.AUTO,
  val region: MonitorRegion? = null,
  val interruptOld: TriState = TriState.DEFAULT,
  val autoTranslate: TriState = TriState.DEFAULT,
) {
  val isDefault: Boolean
    get() =
      mode == MonitorMode.AUTO &&
        region == null &&
        interruptOld == TriState.DEFAULT &&
        autoTranslate == TriState.DEFAULT
}

object MonitorConfig {
  const val KEY_DEFAULT_MODE = "pref_full_screen_monitor_default_mode"
  const val KEY_DEFAULT_REGION = "pref_full_screen_monitor_default_region"
  const val KEY_INTERRUPT_SUBTITLE = "pref_full_screen_monitor_interrupt_subtitle"
  const val KEY_AUTO_TRANSLATE = "pref_full_screen_monitor_auto_translate"
  const val KEY_DEFER_NOTIFICATIONS = "pref_full_screen_monitor_defer_notifications"
  const val KEY_VIP_KEYWORDS = "pref_full_screen_monitor_vip_keywords"
  const val KEY_APP_CONFIGS = "pref_full_screen_monitor_app_configs"

  private val STREAMING_PACKAGES = setOf(
    "com.openai.chatgpt",
    "com.google.android.apps.bard",
    "com.anthropic.claude",
    "ai.perplexity.app.android",
    "com.google.audio.hearing.visualization.accessibility.scribe",
    "im.manus.app",
  )

  private val SUBTITLE_PACKAGES = setOf(
    "org.videolan.vlc",
    "com.mxtech.videoplayer.ad",
    "com.mxtech.videoplayer.pro",
    "com.netflix.mediaclient",
    "tv.danmaku.bili",
    "com.bstar.intl",
    "com.spotify.music",
    "com.zing.mp3",
    "ht.nct",
    "com.disney.disneyplus",
    "com.amazon.avod.thirdpartyclient",
  )

  private val CYCLE_MODES = listOf(
    MonitorMode.AUTO,
    MonitorMode.SUBTITLE,
    MonitorMode.STREAMING,
    MonitorMode.GENERAL,
  )

  private val CYCLE_REGIONS = listOf(
    MonitorRegion.FULL,
    MonitorRegion.BOTTOM_HALF,
    MonitorRegion.BOTTOM_THIRD,
    MonitorRegion.TOP_HALF,
  )

  fun isStreamingPackage(packageName: String): Boolean = packageName in STREAMING_PACKAGES

  fun isSubtitlePackage(packageName: String): Boolean = packageName in SUBTITLE_PACKAGES

  fun defaultMode(prefs: SharedPreferences): MonitorMode =
    MonitorMode.of(prefs.getString(KEY_DEFAULT_MODE, MonitorMode.AUTO.name))

  fun setDefaultMode(prefs: SharedPreferences, mode: MonitorMode) {
    prefs.edit().putString(KEY_DEFAULT_MODE, mode.name).apply()
  }

  fun defaultRegion(prefs: SharedPreferences): MonitorRegion =
    MonitorRegion.of(prefs.getString(KEY_DEFAULT_REGION, MonitorRegion.FULL.name))

  fun setDefaultRegion(prefs: SharedPreferences, region: MonitorRegion) {
    prefs.edit().putString(KEY_DEFAULT_REGION, region.name).apply()
  }

  fun interruptSubtitle(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_INTERRUPT_SUBTITLE, true)

  fun autoTranslate(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_AUTO_TRANSLATE, false)

  fun deferNotifications(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_DEFER_NOTIFICATIONS, true)

  fun vipKeywords(prefs: SharedPreferences): List<String> {
    val raw = prefs.getString(KEY_VIP_KEYWORDS, "").orEmpty()
    if (raw.isBlank()) return emptyList()
    return try {
      val array = JSONArray(raw)
      buildList {
        for (i in 0 until array.length()) {
          val item = array.optString(i).trim()
          if (item.isNotEmpty()) add(item)
        }
      }
    } catch (_: Throwable) {
      emptyList()
    }
  }

  fun saveVipKeywords(prefs: SharedPreferences, keywords: List<String>) {
    val cleaned = keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
    val array = JSONArray()
    cleaned.forEach(array::put)
    prefs.edit().putString(KEY_VIP_KEYWORDS, array.toString()).apply()
  }

  @JvmStatic
  fun addVipKeyword(context: Context, keyword: String): Boolean {
    val trimmed = keyword.trim()
    if (trimmed.isEmpty()) return false
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val current = vipKeywords(prefs)
    if (current.any { it.equals(trimmed, ignoreCase = true) }) return false
    saveVipKeywords(prefs, current + trimmed)
    return true
  }

  fun removeVipKeyword(prefs: SharedPreferences, keyword: String) {
    val updated = vipKeywords(prefs).filterNot { it.equals(keyword, ignoreCase = true) }
    saveVipKeywords(prefs, updated)
  }

  fun appConfigs(prefs: SharedPreferences): Map<String, AppMonitorConfig> {
    val raw = prefs.getString(KEY_APP_CONFIGS, "").orEmpty()
    if (raw.isBlank()) return emptyMap()
    return try {
      val root = JSONObject(raw)
      val result = LinkedHashMap<String, AppMonitorConfig>()
      val keys = root.keys()
      while (keys.hasNext()) {
        val pkg = keys.next()
        val obj = root.optJSONObject(pkg) ?: continue
        val mode = MonitorMode.of(obj.optString("mode"))
        val regionName = obj.optString("region", "")
        val region = if (regionName.isEmpty()) null else MonitorRegion.of(regionName)
        val interruptOld = TriState.of(obj.optString("interruptOld"))
        val autoTranslate = TriState.of(obj.optString("autoTranslate"))
        val cfg = AppMonitorConfig(mode, region, interruptOld, autoTranslate)
        if (!cfg.isDefault) result[pkg] = cfg
      }
      result
    } catch (_: Throwable) {
      emptyMap()
    }
  }

  fun appConfig(prefs: SharedPreferences, packageName: String): AppMonitorConfig =
    appConfigs(prefs)[packageName] ?: AppMonitorConfig()

  fun updateAppConfig(
    prefs: SharedPreferences,
    packageName: String,
    transform: (AppMonitorConfig) -> AppMonitorConfig,
  ) {
    val all = appConfigs(prefs).toMutableMap()
    val updated = transform(all[packageName] ?: AppMonitorConfig())
    if (updated.isDefault) {
      all.remove(packageName)
    } else {
      all[packageName] = updated
    }
    val root = JSONObject()
    for ((pkg, cfg) in all) {
      val obj = JSONObject()
      obj.put("mode", cfg.mode.name)
      if (cfg.region != null) obj.put("region", cfg.region.name)
      obj.put("interruptOld", cfg.interruptOld.name)
      obj.put("autoTranslate", cfg.autoTranslate.name)
      root.put(pkg, obj)
    }
    prefs.edit().putString(KEY_APP_CONFIGS, root.toString()).apply()
  }

  fun configuredMode(prefs: SharedPreferences, packageName: String): MonitorMode {
    val appMode = appConfig(prefs, packageName).mode
    return if (appMode != MonitorMode.AUTO) appMode else defaultMode(prefs)
  }

  fun effectiveRegion(prefs: SharedPreferences, packageName: String): MonitorRegion =
    appConfig(prefs, packageName).region ?: defaultRegion(prefs)

  fun effectiveInterruptOld(
    prefs: SharedPreferences,
    packageName: String,
    resolvedMode: MonitorMode,
  ): Boolean {
    return when (appConfig(prefs, packageName).interruptOld) {
      TriState.ON -> true
      TriState.OFF -> false
      TriState.DEFAULT -> resolvedMode == MonitorMode.SUBTITLE && interruptSubtitle(prefs)
    }
  }

  fun effectiveAutoTranslate(prefs: SharedPreferences, packageName: String): Boolean {
    return when (appConfig(prefs, packageName).autoTranslate) {
      TriState.ON -> true
      TriState.OFF -> false
      TriState.DEFAULT -> autoTranslate(prefs)
    }
  }

  fun matchesRegion(rect: Rect, screenHeight: Int, region: MonitorRegion): Boolean {
    if (region == MonitorRegion.FULL || screenHeight <= 0 || rect.isEmpty) return true
    val centerY = (rect.top + rect.bottom) / 2
    return when (region) {
      MonitorRegion.FULL -> true
      MonitorRegion.TOP_HALF -> centerY <= screenHeight / 2
      MonitorRegion.BOTTOM_HALF -> centerY >= screenHeight / 2
      MonitorRegion.BOTTOM_THIRD -> centerY >= (screenHeight * 2) / 3
    }
  }

  @JvmStatic
  fun cycleDefaultMode(context: Context): String {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val current = defaultMode(prefs)
    val nextIndex = (CYCLE_MODES.indexOf(current) + 1) % CYCLE_MODES.size
    val next = CYCLE_MODES[nextIndex]
    setDefaultMode(prefs, next)
    return modeLabel(context, next)
  }

  @JvmStatic
  fun cycleDefaultRegion(context: Context): String {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val current = defaultRegion(prefs)
    val nextIndex = (CYCLE_REGIONS.indexOf(current) + 1) % CYCLE_REGIONS.size
    val next = CYCLE_REGIONS[nextIndex]
    setDefaultRegion(prefs, next)
    return regionLabel(context, next)
  }

  @JvmStatic
  fun modeLabel(context: Context, mode: MonitorMode): String =
    context.getString(
      when (mode) {
        MonitorMode.AUTO -> R.string.full_screen_monitor_mode_auto
        MonitorMode.GENERAL -> R.string.full_screen_monitor_mode_general
        MonitorMode.LIVE -> R.string.full_screen_monitor_mode_live
        MonitorMode.SUBTITLE -> R.string.full_screen_monitor_mode_subtitle
        MonitorMode.STREAMING -> R.string.full_screen_monitor_mode_streaming
      },
    )

  @JvmStatic
  fun regionLabel(context: Context, region: MonitorRegion): String =
    context.getString(
      when (region) {
        MonitorRegion.FULL -> R.string.full_screen_monitor_region_full
        MonitorRegion.TOP_HALF -> R.string.full_screen_monitor_region_top_half
        MonitorRegion.BOTTOM_HALF -> R.string.full_screen_monitor_region_bottom_half
        MonitorRegion.BOTTOM_THIRD -> R.string.full_screen_monitor_region_bottom_third
      },
    )

  fun triStateLabel(context: Context, value: TriState): String =
    context.getString(
      when (value) {
        TriState.DEFAULT -> R.string.full_screen_monitor_tri_default
        TriState.ON -> R.string.full_screen_monitor_tri_on
        TriState.OFF -> R.string.full_screen_monitor_tri_off
      },
    )
}
