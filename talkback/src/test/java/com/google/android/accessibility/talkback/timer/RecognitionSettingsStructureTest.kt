/*
 * Copyright 2026 SandFly contributors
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

package com.google.android.accessibility.talkback.timer

import android.content.Context
import android.content.res.XmlResourceParser
import androidx.annotation.XmlRes
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.screenrecognition.ScreenRecognitionSettingsFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/** The recognition and AI section is organized into three clean groups with real dropdown controls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecognitionSettingsStructureTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  @Test
  fun recognitionScreen_isGroupedCleanlyWithoutRedundantOcrRow() {
    val rows = rowsOf(R.xml.settings_group_screen_info)
    assertEquals(
      listOf(
        "pref_category_visual_assistants",
        "pref_live_recognition_screen",
        "pref_auto_image_captioning_key",
        "pref_category_screen_and_subtitles",
        "pref_screen_recognition_settings",
        "pref_subtitle_settings_screen",
        "pref_category_ai_source",
        "pref_ai_services_screen",
      ),
      rows.map { it.key },
    )
    assertEquals(
      listOf(
        null,
        null,
        "AutomaticDescriptionsFragment",
        null,
        "ScreenRecognitionSettingsFragment",
        "SubtitleSettingsFragment",
        null,
        "AiServicesFragment",
      ),
      rows.map { it.fragment?.substringAfterLast('.') },
    )
  }

  @Test
  fun assistantsScreen_listsAllFourAssistantsFlatWithoutCategories() {
    val rows = rowsOf(R.xml.settings_group_assistants)
    assertEquals(
      listOf(
        "task_assistant",
        "pref_screen_assistant_screen",
        "pref_live_screen_control_screen",
        "pref_camera_assistant_screen",
      ),
      rows.map { it.key },
    )
    assertEquals(
      listOf(
        "TaskAssistantFragment",
        "ScreenAssistantSettingsFragment",
        "LiveScreenControlFragment",
        "CameraAssistantSettingsFragment",
      ),
      rows.map { it.fragment?.substringAfterLast('.') },
    )
    assertFalse(rows.any { it.tag.endsWith("PreferenceCategory") })
    val cameraRows = rowsOf(R.xml.camera_assistant_preferences)
    assertEquals(
      listOf("pref_camera_assistant_open", "pref_camera_assistant_settings"),
      cameraRows.map { it.key },
    )
    val controlRows = rowsOf(R.xml.live_screen_control_preferences)
    assertEquals(
      listOf("pref_live_screen_control_toggle", "pref_live_screen_control_voice_settings"),
      controlRows.map { it.key },
    )
    assertFalse(controlRows.any { it.tag.endsWith("PreferenceCategory") })
  }

  @Test
  fun aiServicesScreen_usesRealDropDownPreferencesForModeProviderModelAndTimeout() {
    val rows = rowsOf(R.xml.ai_services_preferences)
    assertEquals(
      listOf(
        "pref_ai_mode_choice",
        "pref_ai_online_group",
        "pref_ai_provider_choice",
        "pref_ai_provider_settings",
        "pref_ai_offline_models",
        "pref_ai_offline_model",
        "pref_ai_offline_perf",
        "pref_ai_offline_timeout",
      ),
      rows.map { it.key },
    )
    val dropdownKeys = rows.filter { it.tag == "androidx.preference.DropDownPreference" }.map { it.key }
    assertEquals(
      listOf(
        "pref_ai_mode_choice",
        "pref_ai_provider_choice",
        "pref_ai_offline_model",
        "pref_ai_offline_timeout",
      ),
      dropdownKeys,
    )
  }

  @Test
  fun recognitionSettings_keepAllControlsAndDetailedDescriptionsOffByDefault() {
    val rows = rowsOf(R.xml.automatic_descriptions_preferences).map { it.key }
    assertEquals(
      listOf(
        "pref_ai_label_suggestion_key",
        "pref_image_description_key",
        "pref_icon_detection_key",
        "pref_text_recognition_key",
        "pref_screen_recognition_method",
      ),
      rows,
    )
    assertFalse(rows.any { it == "pref_category_automatic_description_summary_key" })
    assertFalse(rows.any { it == "pref_detailed_image_description_key" })
    assertFalse(rows.any { it == "pref_ai_services" })
    assertFalse(rows.any { it == "pref_ai_provider_choice" })
    assertFalse(context.resources.getBoolean(R.bool.pref_detailed_image_description_default))
  }

  @Test
  fun screenAssistantStaysSeparateAndRecognitionUsesTheSharedDropdown() {
    assertEquals(
      listOf(
        "pref_screen_assistant",
        "pref_screen_assistant_mic",
        "pref_screen_assistant_settings",
      ),
      rowsOf(R.xml.screen_assistant_preferences).map { it.key },
    )
    val recognition = rowsOf(R.xml.automatic_descriptions_preferences)
      .single { it.key == "pref_screen_recognition_method" }
    assertEquals("androidx.preference.DropDownPreference", recognition.tag)
    assertEquals(R.xml.automatic_descriptions_preferences, ScreenRecognitionSettingsFragment().xmlResId)
  }

  @Test
  fun subtitleScreen_isGroupedKeepsOcrDownloadAndUsesDropdowns() {
    val rows = rowsOf(R.xml.subtitle_preferences)
    assertEquals(
      listOf(
        "pref_subtitle_category_scan",
        "pref_subtitle_engine",
        "pref_ocr_data_download_key",
        "pref_subtitle_region",
        "pref_subtitle_left",
        "pref_subtitle_top",
        "pref_subtitle_right",
        "pref_subtitle_bottom",
        "pref_subtitle_interval",
        "pref_subtitle_speech",
        "pref_subtitle_category_voice",
        "pref_subtitle_gemini_voice",
        "pref_subtitle_gemini_channel",
        "pref_subtitle_gemini_preset",
        "pref_subtitle_gemini_preview",
        "pref_subtitle_duck",
        "pref_subtitle_category_translate",
        "pref_subtitle_glossary",
      ),
      rows.map { it.key },
    )
    assertEquals(
      listOf(
        "pref_subtitle_engine",
        "pref_subtitle_region",
        "pref_subtitle_interval",
        "pref_subtitle_speech",
        "pref_subtitle_gemini_voice",
        "pref_subtitle_gemini_channel",
        "pref_subtitle_gemini_preset",
      ),
      rows.filter { it.tag == "androidx.preference.DropDownPreference" }.map { it.key },
    )
    assertFalse(rows.any { it.key == "pref_gemini_api_key" })
  }

  @Test
  fun geminiSettingsScreen_keepsApiKeyRow() {
    assertEquals(
      listOf(
        "pref_gemini_api_key",
        "pref_gemini_model",
      ),
      rowsOf(R.xml.gemini_settings_preferences).map { it.key },
    )
    assertTrue(
      rowsOf(R.xml.automatic_descriptions_preferences).none { it.key == "pref_gemini_api_key" })
  }

  private data class Row(val key: String, val tag: String, val fragment: String?)

  private fun rowsOf(@XmlRes resId: Int): List<Row> {
    val parser = context.resources.getXml(resId)
    val rows = mutableListOf<Row>()
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
      if (parser.eventType == XmlPullParser.START_TAG && parser.name != "PreferenceScreen") {
        val key = keyOf(parser)
        if (key != null) {
          rows.add(Row(key, parser.name, parser.getAttributeValue(NAMESPACE, "fragment")))
        }
      }
    }
    return rows
  }

  private fun keyOf(parser: XmlResourceParser): String? {
    val resId = parser.getAttributeResourceValue(NAMESPACE, "key", 0)
    return if (resId != 0) context.getString(resId) else parser.getAttributeValue(NAMESPACE, "key")
  }

  companion object {
    private const val NAMESPACE = "http://schemas.android.com/apk/res/android"
  }
}
