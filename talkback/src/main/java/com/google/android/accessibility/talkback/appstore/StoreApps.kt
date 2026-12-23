package com.google.android.accessibility.talkback.appstore

import android.content.Context

object StoreApps {
  const val TOOL_PREFIX = "pref_store_app_"

  @JvmField
  val APP_IDS: Set<String> = setOf(
    "meridian_music",
    "meridian_file_manager",
    "meridian_radio",
    "meridian_instrumental",
    "meridian_recorder",
    "meridian_docbao",
    "meridian_phone",
    "meridian_sms",
    "meridian_launcher",
    "casio_calculator",
    "meridian_lyrics",
  )

  @JvmStatic
  fun isStoreApp(id: String): Boolean = id in APP_IDS

  @JvmField
  val toolKeys = linkedMapOf(
    PhoneIntegration.PLUGIN_ID to "pref_phone_tool",
    RecorderIntegration.PLUGIN_ID to "pref_recorder_tool",
    "casio_calculator" to "pref_calculator_tool",
    "meridian_file_manager" to "pref_file_manager_tool",
    MeridianSmsIntegration.PLUGIN_ID to "pref_sms_tool",
    "meridian_radio" to "pref_radio_tool",
  )

  @JvmStatic
  fun installed(context: Context, home: Boolean): Map<String, String> =
    PluginManager.listInstalledPlugins(context)
      .filter { isStoreApp(it.id) }
      .filter { if (home) it.showOnHome else it.showInTools }
      .filter { PluginManager.isInstalled(context, it.id) }
      .sortedBy { it.name ?: it.id }
      .associate { it.id to (it.name ?: it.id) }

  @JvmStatic
  fun isTool(context: Context, id: String): Boolean =
    isStoreApp(id) &&
      PluginManager.readManifest(context, id)?.showInTools == true &&
      PluginManager.isInstalled(context, id)

  @JvmStatic
  fun toolId(key: String?): String? =
    if (key != null && key.startsWith(TOOL_PREFIX)) key.removePrefix(TOOL_PREFIX)
    else toolKeys.entries.firstOrNull { it.value == key }?.key
}
