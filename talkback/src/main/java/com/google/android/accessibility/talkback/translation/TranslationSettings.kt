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

package com.google.android.accessibility.talkback.translation

import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.actor.gemini.AiService
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.utils.output.BilingualSpeechText
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.VoiceProfiles
import java.util.Locale

enum class TranslationService(
  val id: String,
  @StringRes val label: Int,

  val keyUrl: String = "",
) {

  ON_DEVICE("on_device", R.string.translation_service_on_device),

  AI("ai", R.string.translation_service_ai),
  GOOGLE_TRANSLATE("google_translate", R.string.translation_service_google_translate),
  GOOGLE_CLOUD(
    "google_cloud",
    R.string.translation_service_google_cloud,
    "https://console.cloud.google.com/apis/credentials",
  ),
  DEEPL("deepl", R.string.translation_service_deepl, "https://www.deepl.com/your-account/keys"),
  MICROSOFT(
    "microsoft",
    R.string.translation_service_microsoft,
    "https://portal.azure.com/#create/Microsoft.CognitiveServicesTextTranslation",
  ),
  LIBRETRANSLATE("libretranslate", R.string.translation_service_libretranslate, "https://portal.libretranslate.com"),
  ;

  val needsKey: Boolean
    get() = this == GOOGLE_CLOUD || this == DEEPL || this == MICROSOFT

  val keyPref: String
    get() = "pref_translation_${id}_api_key"

  companion object {
    fun of(id: String?): TranslationService? = entries.firstOrNull { it.id == id }
  }
}

object TranslationSettings {
  const val PREF_SERVICE = "pref_translation_service"
  const val PREF_SOURCE = "pref_offline_translation_source_language"
  const val PREF_TARGET = "pref_offline_translation_target_language"
  const val PREF_SECOND_TARGET = "pref_translation_second_target"
  const val PREF_BILINGUAL = "pref_translation_bilingual"
  const val PREF_BILINGUAL_ORIGINAL_PROFILE = "pref_translation_bilingual_original_profile"
  const val PREF_BILINGUAL_TRANSLATED_PROFILE = "pref_translation_bilingual_translated_profile"
  const val PREF_BILINGUAL_ORDER = "pref_translation_bilingual_order"
  const val BILINGUAL_ORIGINAL_FIRST = "original"
  const val BILINGUAL_TRANSLATED_FIRST = "translated"
  const val BILINGUAL_PARALLEL = "parallel"
  const val PREF_BILINGUAL_STREAM = "pref_translation_bilingual_stream"
  const val PREF_BILINGUAL_SWAP_PROFILES = "pref_translation_bilingual_swap_profiles"
  const val PREF_TARGET_VOICE = "pref_translation_target_voice"
  const val PREF_SAY_SOURCE = "pref_translation_say_source"
  const val PREF_COPY = "pref_translation_copy"
  const val PREF_WIFI_ONLY = "pref_translation_wifi_only"
  const val PREF_MICROSOFT_REGION = "pref_translation_microsoft_region"
  const val PREF_LIBRETRANSLATE_ADDRESS = "pref_translation_libretranslate_address"
  const val PREF_AUTO = "pref_translation_auto"
  const val PREF_NOTIFICATIONS = "pref_translation_notifications"
  const val PREF_AUTO_SERVICE = "pref_translation_auto_service"
  const val PREF_UNTRANSLATED = "pref_translation_untranslated"
  const val PREF_MANUAL_SOURCE = "pref_translation_manual_source"
  const val PREF_MANUAL_TARGET = "pref_translation_manual_target"

  val AUTO_SERVICES = TranslationService.entries.filter { it != TranslationService.AI }

  const val DETECT = "auto"

  const val DEVICE = "device"

  const val NONE = "none"

  const val LIBRETRANSLATE_DEFAULT_ADDRESS = "https://libretranslate.com"

  fun service(prefs: SharedPreferences, onDeviceAvailable: Boolean): TranslationService {
    val chosen = TranslationService.of(prefs.getString(PREF_SERVICE, null))
    return when {
      chosen != null -> chosen
      onDeviceAvailable -> TranslationService.ON_DEVICE
      else -> TranslationService.AI
    }
  }

  fun setService(prefs: SharedPreferences, service: TranslationService) =
    prefs.edit { putString(PREF_SERVICE, service.id) }

  fun auto(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_AUTO, false)

  fun setAuto(prefs: SharedPreferences, on: Boolean) = prefs.edit { putBoolean(PREF_AUTO, on) }

  fun notifications(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_NOTIFICATIONS, false)

  fun autoService(prefs: SharedPreferences, onDeviceAvailable: Boolean): TranslationService {
    val chosen = TranslationService.of(prefs.getString(PREF_AUTO_SERVICE, null))
    val main = service(prefs, onDeviceAvailable)
    return when {
      // An explicitly offline choice must never fall through to the main online service.
      chosen != null && chosen in AUTO_SERVICES -> chosen
      main in AUTO_SERVICES -> main
      onDeviceAvailable -> TranslationService.ON_DEVICE
      else -> TranslationService.GOOGLE_CLOUD
    }
  }

  fun setAutoService(prefs: SharedPreferences, service: TranslationService) =
    prefs.edit { putString(PREF_AUTO_SERVICE, service.id) }

  fun untranslated(prefs: SharedPreferences): Set<String> =
    prefs.getStringSet(PREF_UNTRANSLATED, null).orEmpty().mapNotNull { TranslationLanguages.normalize(it) }.toSet()

  fun setUntranslated(prefs: SharedPreferences, languages: Set<String>) =
    prefs.edit { putStringSet(PREF_UNTRANSLATED, languages) }

  fun source(prefs: SharedPreferences): String? =
    TranslationLanguages.normalize(prefs.getString(PREF_SOURCE, "en"))

  fun target(prefs: SharedPreferences): String =
    TranslationLanguages.normalize(prefs.getString(PREF_TARGET, DEVICE))
      ?: TranslationLanguages.of(Locale.getDefault())

  fun followsDevice(prefs: SharedPreferences): Boolean =
    TranslationLanguages.normalize(prefs.getString(PREF_TARGET, DEVICE)) == null

  fun secondTarget(prefs: SharedPreferences): String? =
    TranslationLanguages.normalize(prefs.getString(PREF_SECOND_TARGET, NONE))

  fun setSource(prefs: SharedPreferences, code: String?) =
    prefs.edit { putString(PREF_SOURCE, code ?: DETECT) }

  fun setTarget(prefs: SharedPreferences, code: String?) =
    prefs.edit { putString(PREF_TARGET, code ?: DEVICE) }

  fun setSecondTarget(prefs: SharedPreferences, code: String?) =
    prefs.edit { putString(PREF_SECOND_TARGET, code ?: NONE) }

  fun swap(prefs: SharedPreferences) {
    val source = source(prefs) ?: return
    val target = target(prefs)
    val swapProfiles = swapProfilesOnSwap(prefs)
    val originalProfile = prefs.getString(PREF_BILINGUAL_ORIGINAL_PROFILE, "")
    val translatedProfile = prefs.getString(PREF_BILINGUAL_TRANSLATED_PROFILE, "")
    prefs.edit {
      putString(PREF_SOURCE, target)
      putString(PREF_TARGET, source)
      if (swapProfiles) {
        putString(PREF_BILINGUAL_ORIGINAL_PROFILE, translatedProfile)
        putString(PREF_BILINGUAL_TRANSLATED_PROFILE, originalProfile)
      }
    }
  }

  fun manualSource(prefs: SharedPreferences): String? =
    TranslationLanguages.normalize(prefs.getString(PREF_MANUAL_SOURCE, DETECT))

  fun manualTarget(prefs: SharedPreferences): String =
    TranslationLanguages.normalize(prefs.getString(PREF_MANUAL_TARGET, DEVICE))
      ?: TranslationLanguages.of(Locale.getDefault())

  fun manualTargetFollowsDevice(prefs: SharedPreferences): Boolean =
    TranslationLanguages.normalize(prefs.getString(PREF_MANUAL_TARGET, DEVICE)) == null

  fun setManualSource(prefs: SharedPreferences, code: String?) =
    prefs.edit { putString(PREF_MANUAL_SOURCE, code ?: DETECT) }

  fun setManualTarget(prefs: SharedPreferences, code: String?) =
    prefs.edit { putString(PREF_MANUAL_TARGET, code ?: DEVICE) }

  fun swapManual(prefs: SharedPreferences) {
    val source = manualSource(prefs) ?: return
    val target = manualTarget(prefs)
    prefs.edit {
      putString(PREF_MANUAL_SOURCE, target)
      putString(PREF_MANUAL_TARGET, source)
    }
  }

  fun bilingual(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_BILINGUAL, false)

  fun originalFirst(prefs: SharedPreferences): Boolean =
    prefs.getString(PREF_BILINGUAL_ORDER, BILINGUAL_ORIGINAL_FIRST) != BILINGUAL_TRANSLATED_FIRST

  /** Whether bilingual reading interleaves the original and the translation sentence by sentence. */
  fun parallel(prefs: SharedPreferences): Boolean =
    prefs.getString(PREF_BILINGUAL_ORDER, BILINGUAL_ORIGINAL_FIRST) == BILINGUAL_PARALLEL

  /** The stream value bilingual reading uses, or an empty string to follow the speech stream. */
  fun bilingualStream(prefs: SharedPreferences): String =
    prefs.getString(PREF_BILINGUAL_STREAM, "").orEmpty()
      .takeIf { it in FailoverTextToSpeech.STREAM_VALUES }
      .orEmpty()

  /** Whether swapping the translation languages also swaps the two bilingual voice profiles. */
  fun swapProfilesOnSwap(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(PREF_BILINGUAL_SWAP_PROFILES, false)

  /** The bilingual speech for [original] and its [translation], with the current settings. */
  fun bilingualSpeech(
    prefs: SharedPreferences,
    original: String,
    translation: String,
  ): BilingualSpeechText =
    BilingualSpeechText(
      original,
      translation,
      originalProfile(prefs),
      translatedProfile(prefs),
      originalFirst(prefs),
      parallel(prefs),
      bilingualStream(prefs),
    )

  fun originalProfile(prefs: SharedPreferences): String = profile(prefs, PREF_BILINGUAL_ORIGINAL_PROFILE)

  fun translatedProfile(prefs: SharedPreferences): String = profile(prefs, PREF_BILINGUAL_TRANSLATED_PROFILE)

  private fun profile(prefs: SharedPreferences, key: String): String {
    val id = prefs.getString(key, "").orEmpty()
    if (id.isNotEmpty() && id !in VoiceProfiles.ids(prefs)) {
      prefs.edit { putString(key, "") }
      return ""
    }
    return id
  }

  fun targetVoice(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_TARGET_VOICE, true)

  fun saySource(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_SAY_SOURCE, false)

  fun copy(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_COPY, false)

  fun wifiOnly(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_WIFI_ONLY, false)

  fun apiKey(prefs: SharedPreferences, service: TranslationService): String =
    GeminiApiKey.clean(prefs.getString(service.keyPref, null))

  fun setApiKey(prefs: SharedPreferences, service: TranslationService, key: String) =
    prefs.putOrRemove(service.keyPref, GeminiApiKey.clean(key))

  fun microsoftRegion(prefs: SharedPreferences): String =
    prefs.getString(PREF_MICROSOFT_REGION, null)?.trim().orEmpty()

  fun setMicrosoftRegion(prefs: SharedPreferences, region: String) =
    prefs.putOrRemove(PREF_MICROSOFT_REGION, region)

  fun libreTranslateAddress(prefs: SharedPreferences): String =
    prefs.getString(PREF_LIBRETRANSLATE_ADDRESS, null)?.trim().orEmpty().ifEmpty { LIBRETRANSLATE_DEFAULT_ADDRESS }

  fun setLibreTranslateAddress(prefs: SharedPreferences, address: String) =
    prefs.putOrRemove(PREF_LIBRETRANSLATE_ADDRESS, address)

  fun missing(prefs: SharedPreferences, service: TranslationService): Missing? =
    when {
      service.needsKey && apiKey(prefs, service).isEmpty() -> Missing.API_KEY
      service == TranslationService.LIBRETRANSLATE && !AiService.isValidAddress(libreTranslateAddress(prefs)) ->
        Missing.ADDRESS
      else -> null
    }

  enum class Missing {
    API_KEY,
    ADDRESS,
  }

  private fun SharedPreferences.putOrRemove(key: String, value: String) = edit {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) remove(key) else putString(key, trimmed)
  }
}
