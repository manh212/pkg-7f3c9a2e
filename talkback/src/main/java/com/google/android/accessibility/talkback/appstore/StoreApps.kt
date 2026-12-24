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

  private val UTILITY_IDS: Set<String> = setOf(
    "vision_runtime",
    "currency_reader",
    "guided_photo",
    "object_finder",
    "live_color",
    "live_light",
    "live_doors",
    "live_people",
    "live_lottery",
    "live_document_label",
    "live_qr_barcode",
    "offline_ocr",
    "offline_dictation",
    "offline_translation",
    "local_llm",
    "meridian_assistant",
    "vnspeak_tts",
    "vietnamese_keyboard",
    "braille_keyboard",
  )

  private val STORE_SYSTEM_APP_IDS: Set<String> = setOf(
    "vietnamese_keyboard",
    "braille_keyboard",
    "vnspeak_tts",
  )

  private val ON_DEMAND_FEATURE_IDS: Set<String> = setOf(
    "vision_runtime",
    "currency_reader",
    "guided_photo",
    "object_finder",
    "live_color",
    "live_light",
    "live_doors",
    "live_people",
    "live_lottery",
    "live_document_label",
    "live_qr_barcode",
    "offline_ocr",
    "offline_dictation",
    "offline_translation",
    "local_llm",
    "meridian_assistant",
  )

  @JvmStatic
  fun isUtility(id: String): Boolean = id.startsWith("a11y_") || id in UTILITY_IDS

  @JvmStatic
  fun isStoreApp(id: String): Boolean = id in APP_IDS

  @JvmStatic
  fun isAppTabEntry(id: String, type: String?): Boolean =
    id in APP_IDS || id in STORE_SYSTEM_APP_IDS ||
      (id !in ON_DEMAND_FEATURE_IDS && !id.startsWith("a11y_") &&
        (type == PluginManager.TYPE_APP || type == PluginManager.TYPE_WEBAPP || type == PluginManager.TYPE_KEYBOARD))

  @JvmStatic
  fun isUtilityTabEntry(id: String, type: String?): Boolean =
    id.startsWith("a11y_") ||
      (!isAppTabEntry(id, type) && id !in ON_DEMAND_FEATURE_IDS)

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
      .filter { !isUtility(it.id) }
      .filter { if (home) it.showOnHome else it.showInTools }
      .filter { PluginManager.isInstalled(context, it.id) }
      .sortedBy { it.name ?: it.id }
      .associate { it.id to (it.name ?: it.id) }

  @JvmStatic
  fun isTool(context: Context, id: String): Boolean =
    !isUtility(id) &&
      PluginManager.readManifest(context, id)?.showInTools == true &&
      PluginManager.isInstalled(context, id)

  @JvmStatic
  fun toolId(key: String?): String? =
    if (key != null && key.startsWith(TOOL_PREFIX)) key.removePrefix(TOOL_PREFIX)
    else toolKeys.entries.firstOrNull { it.value == key }?.key
}
