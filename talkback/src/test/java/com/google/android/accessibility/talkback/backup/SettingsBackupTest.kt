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

package com.google.android.accessibility.talkback.backup

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.clipboard.ClipboardHistory
import com.google.android.accessibility.talkback.clipboard.FavoriteTexts
import com.google.android.accessibility.talkback.gesture.GestureProfiles
import com.google.android.accessibility.talkback.labeling.LabelProvider
import com.google.android.accessibility.talkback.migration.MigrationFiles
import com.google.android.accessibility.talkback.soundthemes.SoundThemeManifest
import com.google.android.accessibility.talkback.soundthemes.SoundThemes
import com.google.android.accessibility.talkback.texteditor.EditorDocuments
import com.google.android.accessibility.talkback.timer.SoundFileStore
import com.google.android.accessibility.talkback.timer.TimerSounds
import com.google.android.accessibility.talkback.appstore.KeyboardSoundFiles
import com.google.android.accessibility.utils.labeling.LabelsTable
import com.google.android.accessibility.talkback.preference.ItemOrder
import com.google.android.accessibility.talkback.update.Updater
import com.google.android.accessibility.talkback.utils.VerbosityPreferences
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.LowLatencyAudio
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsBackupTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  private val extra = SharedPreferencesUtils.getSharedPreferences(context, "extra_settings")
  private val braille = SharedPreferencesUtils.getSharedPreferences(context, "braille_keyboard")

  // The labels provider is declared in the manifest with the ${applicationId}
  // authority. In this library's own unit-test build that placeholder resolves
  // to the library namespace, not to BuildConfig.APPLICATION_ID, so the
  // ContentResolver never finds the provider from the manifest: Robolectric's
  // insert then fakes success and query returns null. Register the real
  // provider under the authority the code uses, once per test, so the labels
  // round-trips exercise the real database.
  @Before
  fun setUp() {
    Robolectric.setupContentProvider(LabelProvider::class.java, LabelProvider.AUTHORITY)
  }

  @Test
  fun supportIdentityAndQueuedLogsStayPrivateDuringSettingsExportAndImport() {
    for (name in listOf("meridian_enrollment", "meridian_support_private")) {
      val privatePrefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
      privatePrefs.edit().clear().putString("data", "private-support-content").commit()
      assertFalse(SettingsBackup.export(context).contains("private-support-content"))
      val foreign = JSONObject().put("format", "sandfly-settings").put("version", 1)
        .put("files", JSONObject().put("credential", JSONObject().put(name,
          JSONObject().put("data", JSONObject().put("type", "string").put("value", "foreign-content")))))
      assertTrue(SettingsBackup.import(context, foreign.toString()))
      assertEquals("private-support-content", privatePrefs.getString("data", null))
    }
  }

  @Test
  fun gestureProfilesRoundTripIncludingTheActiveSelection() {
    prefs.edit().clear().commit()
    val profiles = listOf(GestureProfiles.Profile("a", "Đọc sách", mapOf("pref_shortcut_up" to "NEXT")))
    GestureProfiles.write(prefs, profiles)
    GestureProfiles.select(context, prefs, "a")
    val backup = SettingsBackup.export(context)
    assertTrue(backup.contains(GestureProfiles.KEY))
    assertTrue(backup.contains("\"" + GestureProfiles.ACTIVE_KEY + "\""))
    prefs.edit().clear().commit()
    assertTrue(SettingsBackup.import(context, backup))
    assertEquals(profiles, GestureProfiles.read(prefs))
    assertEquals("a", GestureProfiles.activeId(prefs))
    prefs.edit().clear().commit()
    GestureProfiles.load(prefs)
  }

  @Test
  fun smallAudioBufferIsTurnedOffOnceAndAChoiceAfterUpgradeSurvives() {
    val state = SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    val key = LowLatencyAudio.PREF_SMALL_AUDIO_BUFFER
    for (previous in listOf(null, false, true)) {
      state.edit().clear().commit()
      prefs.edit().clear().putString("unrelated_test_setting", "kept").apply {
        if (previous != null) putBoolean(key, previous)
      }.commit()

      SettingsBackup.applySmallAudioBufferResetIfNeeded(context)
      assertFalse(prefs.getBoolean(key, true))
      assertEquals("kept", prefs.getString("unrelated_test_setting", null))

      prefs.edit().putBoolean(key, true).commit()
      SettingsBackup.applySmallAudioBufferResetIfNeeded(context)
      assertTrue(prefs.getBoolean(key, false))
      assertFalse(SettingsBackup.export(context).contains("small_audio_buffer_default_off_applied"))
    }
  }

  @Test
  fun factoryDefaultsApplyToFreshInstallAndPreserveLaterChanges() {
    val state = SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    state.edit().clear().commit()
    prefs.edit().clear().commit()
    extra.edit().clear().commit()
    braille.edit().clear().commit()

    SettingsBackup.applyInitialDefaultsIfNeeded(context)

    assertBundledDefaults()
    assertFalse(prefs.contains("pref_problem_report_email"))
    assertFalse(prefs.contains("pref_stopwatch_history"))
    assertTrue(state.getBoolean("bundled_defaults_applied", false))
    assertFalse(state.contains("initial_settings_applied"))
    assertFalse(state.contains("initial_settings_snapshot"))

    prefs.edit().putBoolean("pref_speak_items_before_scroll_key", false).commit()
    SettingsBackup.applyInitialDefaultsIfNeeded(context)

    assertFalse(prefs.getBoolean("pref_speak_items_before_scroll_key", true))
  }

  @Test
  fun bundledDefaultsFillOnlyMissingKeysAndLeaveStoredValuesAlone() {
    val state = SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    state
      .edit()
      .clear()
      .putBoolean("initial_settings_applied", true)
      .putString("initial_settings_snapshot", bundledSettings())
      .commit()
    prefs
      .edit()
      .clear()
      .putBoolean("pref_speak_items_before_scroll_key", false)
      .putString("pref_current_selector_setting_key", "GRANULARITY_CHARACTERS")
      .putString(ItemOrder.READING_CONTROLS_KEY, "old-order")
      .putString("pref_problem_report_email", "local@example.invalid")
      .putString("pref_stopwatch_history", "local-history")
      .putString("pref_gemini_api_key", "local-key")
      .putLong(Updater.PREF_LAST_CHECK_TIME, 42L)
      .putBoolean("first_time_user", false)
      .commit()
    extra.edit().clear().putString("custom_user_setting", "keep").commit()
    braille.edit().clear().putString("pref_brailleime_translator_code", "VIETNAMESE").commit()
    val before = bundledFilesBefore()

    SettingsBackup.applyInitialDefaultsIfNeeded(context)

    assertBundledDefaultsFillOnlyMissing(before)
    assertEquals("old-order", prefs.getString(ItemOrder.READING_CONTROLS_KEY, null))
    assertEquals("GRANULARITY_CHARACTERS", prefs.getString("pref_current_selector_setting_key", null))
    assertEquals("local@example.invalid", prefs.getString("pref_problem_report_email", null))
    assertEquals("local-history", prefs.getString("pref_stopwatch_history", null))
    assertEquals("local-key", prefs.getString("pref_gemini_api_key", null))
    assertEquals(42L, prefs.getLong(Updater.PREF_LAST_CHECK_TIME, 0L))
    assertFalse(prefs.getBoolean("first_time_user", true))
    assertEquals("keep", extra.getString("custom_user_setting", null))
    assertTrue(state.getBoolean("bundled_defaults_applied", false))
    assertFalse(state.contains("initial_settings_applied"))
    assertFalse(state.contains("initial_settings_snapshot"))

    prefs
      .edit()
      .putBoolean("pref_speak_items_before_scroll_key", false)
      .putString(ItemOrder.READING_CONTROLS_KEY, "user-order")
      .remove("pref_current_selector_setting_key")
      .commit()
    braille.edit().putString("pref_brailleime_translator_code", "VIETNAMESE").commit()
    val expected = prefs.all.toMap()
    val expectedBraille = braille.all.toMap()

    repeat(3) { SettingsBackup.applyInitialDefaultsIfNeeded(context) }

    assertEquals(expected, prefs.all)
    assertEquals(expectedBraille, braille.all)
  }

  @Test
  fun existingSettingsWithoutLegacyMarkersKeepStoredValuesAndReceiveMissingDefaults() {
    SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
      .edit().clear().commit()
    prefs.edit().clear().putBoolean("pref_speak_items_before_scroll_key", false).commit()
    val before = bundledFilesBefore()

    SettingsBackup.applyInitialDefaultsIfNeeded(context)

    assertBundledDefaultsFillOnlyMissing(before)
    assertFalse(prefs.getBoolean("pref_speak_items_before_scroll_key", true))
  }

  @Test
  fun aManualImportAfterTheReplacementSurvivesStartup() {
    SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
      .edit().clear().commit()
    SettingsBackup.applyInitialDefaultsIfNeeded(context)
    val customSettings =
      """{"format":"sandfly-settings","version":1,"files":{"device":{"default":{"pref_speak_items_before_scroll_key":{"type":"boolean","value":false},"pref_current_selector_setting_key":{"type":"string","value":"GRANULARITY_CHARACTERS"}}}}}"""

    assertTrue(SettingsBackup.import(context, customSettings))
    val expected = prefs.all.toMap()

    SettingsBackup.applyInitialDefaultsIfNeeded(context)

    assertEquals(expected, prefs.all)
  }

  @Test
  fun staleCredentialSettingsCannotOverwriteExistingDeviceSettingsOnStartup() {
    SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
      .edit().clear().commit()
    SettingsBackup.applyInitialDefaultsIfNeeded(context)
    prefs.edit().putBoolean("pref_speak_items_before_scroll_key", false).commit()
    context.getSharedPreferences(context.packageName + "_preferences", Context.MODE_PRIVATE)
      .edit().clear().putBoolean("pref_speak_items_before_scroll_key", true).commit()
    val expected = prefs.all.toMap()

    SettingsBackup.applyInitialDefaultsIfNeeded(context)

    assertEquals(expected, prefs.all)
  }

  @Test
  fun failedSettingsCommitDoesNotMarkTheReplacementAsAppliedAndCanRetry() {
    val state = SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    state.edit().clear().putBoolean("initial_settings_applied", true).commit()
    val failingDeviceContext =
      object : ContextWrapper(context.createDeviceProtectedStorageContext()) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
          val stored = super.getSharedPreferences(name, mode)
          if (name != context.packageName + "_preferences") return stored
          return object : SharedPreferences by stored {
            override fun edit(): SharedPreferences.Editor {
              val editor = stored.edit()
              return object : SharedPreferences.Editor by editor {
                override fun commit(): Boolean = false
              }
            }
          }
        }
      }
    val failingContext =
      object : ContextWrapper(context) {
        override fun createDeviceProtectedStorageContext(): Context = failingDeviceContext
      }

    SettingsBackup.applyInitialDefaultsIfNeeded(failingContext)

    assertFalse(state.getBoolean("bundled_defaults_applied", false))
    assertTrue(state.getBoolean("initial_settings_applied", false))

    SettingsBackup.applyInitialDefaultsIfNeeded(context)

    assertBundledDefaults()
    assertTrue(state.getBoolean("bundled_defaults_applied", false))
  }

  @Test
  fun settingsComeBackAsTheyWere() {
    prefs
      .edit()
      .putBoolean("a_switch", true)
      .putInt("an_int", 3)
      .putLong("a_long", 1L shl 40)
      .putFloat("a_float", 1.5f)
      .putString("a_string", "x")
      .putStringSet("a_set", setOf("1", "2"))
      .commit()
    extra.edit().putString("code", "some_value").commit()
    val json = SettingsBackup.export(context)

    prefs.edit().clear().putBoolean("added_later", true).commit()
    extra.edit().clear().commit()
    assertTrue(SettingsBackup.import(context, json))

    assertEquals(true, prefs.getBoolean("a_switch", false))
    assertEquals(3, prefs.getInt("an_int", 0))
    assertEquals(1L shl 40, prefs.getLong("a_long", 0))
    assertEquals(1.5f, prefs.getFloat("a_float", 0f))
    assertEquals("x", prefs.getString("a_string", null))
    assertEquals(setOf("1", "2"), prefs.getStringSet("a_set", null))
    assertFalse(prefs.contains("added_later"))
    assertEquals("some_value", extra.getString("code", null))
  }

  @Test
  fun exportWritesMeridianFormatAndOlderSandflyFilesStillImport() {
    prefs.edit().clear().putBoolean("a_switch", true).commit()
    val exported = SettingsBackup.export(context)
    assertTrue(exported.contains("meridian-settings"))

    prefs.edit().clear().commit()
    assertTrue(SettingsBackup.import(context, exported))
    assertEquals(true, prefs.getBoolean("a_switch", false))

    val older =
      """{"format":"sandfly-settings","version":1,"files":{"device":{"default":{"a_switch":{"type":"boolean","value":true}}}}}"""
    prefs.edit().clear().commit()
    assertTrue(SettingsBackup.import(context, older))
    assertEquals(true, prefs.getBoolean("a_switch", false))
  }

  @Test
  fun brailleKeyboardSettingsRoundTripWhilePhoneSettingsStayOnThePhone() {
    val braillePrefs =
      context.getSharedPreferences("BraillePhoneBreakthroughV2Prefs", Context.MODE_PRIVATE)
    braillePrefs
      .edit()
      .clear()
      .putBoolean("auto_capitalize", false)
      .putString("char_dots_a", "1")
      .putString("emoji_dots_x", "12")
      .putInt("letter_delay_ms", 80)
      .putBoolean("use_custom_sound", true)
      .putString("custom_sound_uri", "file:///source-phone/sound")
      .putBoolean("use_calibrated_points", true)
      .putFloat("cal_x_1", 12.5f)
      .putBoolean("eight_cal_valid", true)
      .putFloat("eight_cal_x_8", 44.5f)
      .commit()
    val json = SettingsBackup.export(context)

    assertTrue(json.contains("char_dots_a"))
    assertFalse(json.contains("custom_sound_uri"))
    assertFalse(json.contains("source-phone"))
    assertFalse(json.contains("use_custom_sound"))
    assertFalse(json.contains("use_calibrated_points"))
    assertFalse(json.contains("cal_x_1"))
    assertFalse(json.contains("eight_cal_valid"))
    assertFalse(json.contains("eight_cal_x_8"))

    braillePrefs
      .edit()
      .clear()
      .putString("stale_braille_setting", "x")
      .putBoolean("use_custom_sound", true)
      .putString("custom_sound_uri", "file:///this-phone/sound")
      .putBoolean("use_calibrated_points", true)
      .putFloat("cal_x_1", 99f)
      .putBoolean("eight_cal_valid", true)
      .putFloat("eight_cal_x_8", 88f)
      .commit()
    assertTrue(SettingsBackup.import(context, json))

    assertEquals(false, braillePrefs.getBoolean("auto_capitalize", true))
    assertEquals("1", braillePrefs.getString("char_dots_a", null))
    assertEquals("12", braillePrefs.getString("emoji_dots_x", null))
    assertEquals(80, braillePrefs.getInt("letter_delay_ms", 0))
    assertFalse(braillePrefs.contains("stale_braille_setting"))
    assertTrue(braillePrefs.getBoolean("use_custom_sound", false))
    assertEquals("file:///this-phone/sound", braillePrefs.getString("custom_sound_uri", null))
    assertTrue(braillePrefs.getBoolean("use_calibrated_points", false))
    assertEquals(99f, braillePrefs.getFloat("cal_x_1", 0f))
    assertTrue(braillePrefs.getBoolean("eight_cal_valid", false))
    assertEquals(88f, braillePrefs.getFloat("eight_cal_x_8", 0f))
  }

  @Test
  fun aBackupWithoutBrailleKeyboardSettingsLeavesThemAlone() {
    val braillePrefs =
      context.getSharedPreferences("BraillePhoneBreakthroughV2Prefs", Context.MODE_PRIVATE)
    braillePrefs.edit().clear().putString("char_dots_a", "1").commit()
    val withoutBraille =
      """{"format":"sandfly-settings","version":1,"files":{"device":{"default":{"a_switch":{"type":"boolean","value":true}}}}}"""

    assertTrue(SettingsBackup.import(context, withoutBraille))

    assertEquals("1", braillePrefs.getString("char_dots_a", null))
  }

  @Test
  fun apiKeysAndTheUpdaterStateStayOnThePhone() {
    prefs
      .edit()
      .putString("pref_gemini_api_key", "secret")
      .putString("pref_ai_claude_api_key", "secret")
      .putLong(Updater.PREF_LAST_CHECK_TIME, 5)
      .commit()
    val json = SettingsBackup.export(context)
    assertFalse(json.contains("secret"))
    assertFalse(json.contains(Updater.PREF_LAST_CHECK_TIME))

    prefs.edit().putString("pref_gemini_api_key", "mine").putString("pref_ai_claude_api_key", "mine").commit()
    assertTrue(SettingsBackup.import(context, json))
    assertEquals("mine", prefs.getString("pref_gemini_api_key", null))
    assertEquals("mine", prefs.getString("pref_ai_claude_api_key", null))
    assertEquals(5, prefs.getLong(Updater.PREF_LAST_CHECK_TIME, 0))
  }

  @Test
  fun everyProviderKeyStaysLocalWhenExportingAndImportingOlderOrUntrustedFiles() {
    val keys =
      listOf(
        "pref_gemini_api_key",
        "pref_ai_service_api_key",
        "pref_ai_openai_api_key",
        "pref_ai_claude_api_key",
        "pref_ai_groq_api_key",
        "pref_ai_other_api_key",
      )
    val editor = prefs.edit()
    keys.forEachIndexed { index, key -> editor.putString(key, "local-$index") }
    editor.commit()

    val olderBackup = SettingsBackup.export(context)
    keys.forEachIndexed { index, key ->
      assertFalse(olderBackup.contains(key))
      assertFalse(olderBackup.contains("local-$index"))
    }
    assertTrue(SettingsBackup.import(context, olderBackup))
    keys.forEachIndexed { index, key -> assertEquals("local-$index", prefs.getString(key, null)) }

    val incomingKeys =
      keys.joinToString(",") { "\"$it\":{\"type\":\"string\",\"value\":\"incoming\"}" }
    val untrustedBackup =
      """{"format":"sandfly-settings","version":1,"files":{"device":{"default":{$incomingKeys}},"credential":{"default":{$incomingKeys}}}}"""
    assertTrue(SettingsBackup.import(context, untrustedBackup))
    keys.forEachIndexed { index, key -> assertEquals("local-$index", prefs.getString(key, null)) }
  }

  @Test
  fun otherFilesAreRefusedAndChangeNothing() {
    prefs.edit().putBoolean("kept", true).commit()
    assertFalse(SettingsBackup.import(context, "{}"))
    assertFalse(SettingsBackup.import(context, "not json"))
    assertFalse(
      SettingsBackup.import(
        context,
        """{"format":"sandfly-settings","version":1,"files":{"device":{"default":{"k":{"type":"x"}}}}}""",
      )
    )
    assertTrue(prefs.getBoolean("kept", false))
  }

  @Test
  fun aFileNameCannotLeaveTheSettingsFolder() {
    assertTrue(
      SettingsBackup.import(
        context,
        """{"format":"sandfly-settings","version":1,"files":{"device":{"../x":{}}}}""",
      )
    )
  }

  @Test
  fun aBacktalkFileIsImported() {
    prefs
      .edit()
      .clear()
      .putBoolean("sandfly_only", true)
      .putString("pref_gemini_api_key", "k")
      .commit()
    braille.edit().clear().commit()
    val backtalk =
      """{"format":1,"stores":{""" +
        """"main":{"a_switch":{"t":"bool","v":true},"a_float":{"t":"float","v":1.5},""" +
        """"a_set":{"t":"set","v":["1","2"]},"pref_gemini_api_key":{"t":"string","v":"x"},""" +
        """"tutorial_shown":{"t":"bool","v":true}},""" +
        """"braille_keyboard":{"code":{"t":"string","v":"EN_UEB"}}}}"""

    assertTrue(SettingsBackup.import(context, backtalk))

    assertEquals(true, prefs.getBoolean("a_switch", false))
    assertEquals(1.5f, prefs.getFloat("a_float", 0f))
    assertEquals(setOf("1", "2"), prefs.getStringSet("a_set", null))
    assertEquals("EN_UEB", braille.getString("code", null))
    // Meridian's own settings and the key stay; Meridian's state isn't brought over.
    assertTrue(prefs.getBoolean("sandfly_only", false))
    assertEquals("k", prefs.getString("pref_gemini_api_key", null))
    assertFalse(prefs.contains("tutorial_shown"))
  }

  @Test
  fun aDamagedBacktalkFileChangesNothing() {
    prefs.edit().clear().putBoolean("a_switch", false).commit()
    val damaged =
      """{"format":1,"stores":{"main":{"a_switch":{"t":"bool","v":true},"b":{"t":"what"}}}}"""

    assertFalse(SettingsBackup.import(context, damaged))
    assertFalse(prefs.getBoolean("a_switch", true))
  }

  @Test
  fun editorDocumentsRideTheSettingsBackup() {
    EditorDocuments.init(context.filesDir)
    EditorDocuments.clear()
    val first = EditorDocuments.create("First note", "alpha")!!
    Thread.sleep(10)
    EditorDocuments.create("Second note", "beta")

    val exported = SettingsBackup.export(context)
    assertTrue(exported.contains("First note"))

    EditorDocuments.clear()
    assertTrue(EditorDocuments.documents().isEmpty())
    assertTrue(SettingsBackup.import(context, exported))
    assertEquals(listOf("Second note", "First note"), EditorDocuments.documents().map { it.name })
    assertEquals("alpha", EditorDocuments.get(first.id)?.content)
    EditorDocuments.clear()
  }

  @Test
  fun aBackupWithoutEditorDocumentsLeavesThemAlone() {
    EditorDocuments.init(context.filesDir)
    EditorDocuments.clear()
    EditorDocuments.create("Kept", "still here")

    val foreign =
      JSONObject()
        .put("format", "sandfly-settings")
        .put("version", 1)
        .put("files", JSONObject())
    assertTrue(SettingsBackup.import(context, foreign.toString()))

    assertEquals(listOf("Kept"), EditorDocuments.documents().map { it.name })
    EditorDocuments.clear()
  }

  @Test
  fun customLabelsRideTheSettingsBackup() {
    val uri =
      Uri.Builder().scheme("content").authority(LabelProvider.AUTHORITY).path("labels").build()
    val resolver = context.contentResolver
    resolver.delete(uri, null, null)
    val label =
      ContentValues().apply {
        put(LabelsTable.KEY_PACKAGE_NAME, "com.example.app")
        put(LabelsTable.KEY_PACKAGE_SIGNATURE, "sig")
        put(LabelsTable.KEY_VIEW_NAME, "OK")
        put(LabelsTable.KEY_TEXT, "Đồng ý")
        put(LabelsTable.KEY_LOCALE, "vi")
        put(LabelsTable.KEY_PACKAGE_VERSION, 3L)
        put(LabelsTable.KEY_TIMESTAMP, 123L)
        put(LabelsTable.KEY_SOURCE_TYPE, 0)
        put(LabelsTable.KEY_SCREENSHOT_PATH, "")
      }
    assertNotNull(resolver.insert(uri, label))
    val exported = SettingsBackup.export(context)
    assertTrue(exported.contains("Đồng ý"))

    resolver.delete(uri, null, null)
    assertTrue(SettingsBackup.import(context, exported))
    val cursor = resolver.query(uri, null, null, null, null)!!
    cursor.use {
      assertEquals(1, it.count)
      assertTrue(it.moveToFirst())
      assertEquals("Đồng ý", it.getString(it.getColumnIndexOrThrow(LabelsTable.KEY_TEXT)))
      assertEquals("com.example.app", it.getString(it.getColumnIndexOrThrow(LabelsTable.KEY_PACKAGE_NAME)))
      assertEquals(3L, it.getLong(it.getColumnIndexOrThrow(LabelsTable.KEY_PACKAGE_VERSION)))
      assertEquals(123L, it.getLong(it.getColumnIndexOrThrow(LabelsTable.KEY_TIMESTAMP)))
    }
    resolver.delete(uri, null, null)
  }

  @Test
  fun clipboardHistoryAndFavoritesRideTheSettingsBackup() {
    ClipboardHistory.init(context.filesDir)
    FavoriteTexts.init(context.filesDir)
    ClipboardHistory.clear()
    FavoriteTexts.clear()
    ClipboardHistory.record("first clip")
    ClipboardHistory.record("second clip")
    assertTrue(FavoriteTexts.add("a favorite"))

    val exported = SettingsBackup.export(context)
    assertTrue(exported.contains("second clip"))
    assertTrue(exported.contains("a favorite"))

    ClipboardHistory.clear()
    FavoriteTexts.clear()
    assertTrue(SettingsBackup.import(context, exported))
    assertEquals(listOf("second clip", "first clip"), ClipboardHistory.getEntries())
    assertEquals(listOf("a favorite"), FavoriteTexts.getEntries())
    ClipboardHistory.clear()
    FavoriteTexts.clear()
  }

  @Test
  fun timerAndKeySoundsRideTheSettingsBackup() {
    val timerDir = SoundFileStore.directory(context, "timer_sounds")
    val keyDir = SoundFileStore.directory(context, "key_sounds")
    timerDir.mkdirs()
    keyDir.mkdirs()
    File(timerDir, "clock.mp3").writeBytes(byteArrayOf(1, 2, 3))
    File(keyDir, "space.mp3").writeBytes(byteArrayOf(4, 5))
    prefs
      .edit()
      .putString(TimerSounds.Slot.CLOCK.key, "My clock")
      .putString(KeyboardSoundFiles.SPACE_KEY, "My space")
      .commit()

    val exported = SettingsBackup.export(context)
    assertTrue(exported.contains("My clock"))
    assertTrue(exported.contains("My space"))

    File(timerDir, "clock.mp3").delete()
    File(keyDir, "space.mp3").delete()
    prefs.edit().remove(TimerSounds.Slot.CLOCK.key).remove(KeyboardSoundFiles.SPACE_KEY).commit()
    assertTrue(SettingsBackup.import(context, exported))

    assertArrayEquals(byteArrayOf(1, 2, 3), File(timerDir, "clock.mp3").readBytes())
    assertArrayEquals(byteArrayOf(4, 5), File(keyDir, "space.mp3").readBytes())
    assertEquals("My clock", prefs.getString(TimerSounds.Slot.CLOCK.key, null))
    assertEquals("My space", prefs.getString(KeyboardSoundFiles.SPACE_KEY, null))
    File(timerDir, "clock.mp3").delete()
    File(keyDir, "space.mp3").delete()
    prefs.edit().remove(TimerSounds.Slot.CLOCK.key).remove(KeyboardSoundFiles.SPACE_KEY).commit()
  }

  @Test
  fun soundThemesRideTheSettingsBackup() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest(name = "Test theme"))
    val installed = SoundThemes.saveDraft(context, draft.id)
    assertEquals("test-theme", installed.id)

    val exported = SettingsBackup.export(context)
    assertTrue(exported.contains("test-theme"))

    SoundThemes.delete(context, prefs, installed.id)
    assertTrue(SoundThemes.installed(context).none { it.id == "test-theme" })
    assertTrue(SettingsBackup.import(context, exported))
    val restored = SoundThemes.installed(context).firstOrNull { it.id == "test-theme" }
    assertNotNull(restored)
    assertEquals("Test theme", restored!!.manifest.name)
    SoundThemes.delete(context, prefs, "test-theme")
  }

  @Test
  fun fullBackupIgnoresLegacyScriptFilesAndRestoresOrdinarySettings() {
    val scripts = File(context.filesDir, MigrationFiles.SCRIPTS_DIR)
    val local = File(scripts, "local-script/main.lua")
    val incoming = File(scripts, "old-script/main.lua")
    local.parentFile!!.mkdirs()
    local.writeText("return 1")
    try {
      prefs.edit().putString("a_string", "from-backup").commit()
      val full = JSONObject(SettingsBackup.export(context))
      assertFalse(full.has("scripts"))
      assertFalse(full.toString().contains("local-script"))
      val legacy = JSONArray(
        """[{"id":"old-script","files":[{"path":"main.lua","data":"cmV0dXJuIDI="}]}]"""
      )
      full.put("scripts", legacy)
      for (merge in listOf(false, true)) {
        prefs.edit().putString("a_string", "before").commit()
        assertTrue(SettingsBackup.import(context, full.toString(), mergeListItems = merge))
        assertEquals("from-backup", prefs.getString("a_string", null))
        assertEquals("return 1", local.readText())
        assertFalse(incoming.exists())
      }
    } finally {
      local.parentFile!!.deleteRecursively()
      incoming.parentFile!!.deleteRecursively()
    }
  }

  @Test
  fun aBackupWithoutTheNewSectionsLeavesThemAlone() {
    val labelsUri =
      Uri.Builder().scheme("content").authority(LabelProvider.AUTHORITY).path("labels").build()
    val resolver = context.contentResolver
    resolver.delete(labelsUri, null, null)
    resolver.insert(
      labelsUri,
      ContentValues().apply {
        put(LabelsTable.KEY_PACKAGE_NAME, "com.example.app")
        put(LabelsTable.KEY_VIEW_NAME, "OK")
        put(LabelsTable.KEY_TEXT, "Kept label")
        put(LabelsTable.KEY_LOCALE, "vi")
        put(LabelsTable.KEY_PACKAGE_VERSION, 1L)
        put(LabelsTable.KEY_TIMESTAMP, 1L)
        put(LabelsTable.KEY_SOURCE_TYPE, 0)
        put(LabelsTable.KEY_SCREENSHOT_PATH, "")
      },
    )
    ClipboardHistory.init(context.filesDir)
    FavoriteTexts.init(context.filesDir)
    ClipboardHistory.clear()
    FavoriteTexts.clear()
    ClipboardHistory.record("kept clip")
    assertTrue(FavoriteTexts.add("kept favorite"))
    val timerDir = SoundFileStore.directory(context, "timer_sounds")
    timerDir.mkdirs()
    File(timerDir, "clock.mp3").writeBytes(byteArrayOf(1, 2, 3))
    prefs.edit().putString(TimerSounds.Slot.CLOCK.key, "Kept clock").commit()
    val draft = SoundThemes.createDraft(context, SoundThemeManifest(name = "Kept theme"))
    val theme = SoundThemes.saveDraft(context, draft.id)
    val scriptDir = File(File(context.filesDir, MigrationFiles.SCRIPTS_DIR), "kept-script")
    scriptDir.mkdirs()
    File(scriptDir, "main.lua").writeText("local manifest = { id = \"kept-script\" }")

    val foreign =
      JSONObject().put("format", "sandfly-settings").put("version", 1).put("files", JSONObject())
    assertTrue(SettingsBackup.import(context, foreign.toString()))

    val cursor = resolver.query(labelsUri, null, null, null, null)!!
    cursor.use {
      assertEquals(1, it.count)
      assertTrue(it.moveToFirst())
      assertEquals("Kept label", it.getString(it.getColumnIndexOrThrow(LabelsTable.KEY_TEXT)))
    }
    assertEquals(listOf("kept clip"), ClipboardHistory.getEntries())
    assertEquals(listOf("kept favorite"), FavoriteTexts.getEntries())
    assertTrue(File(timerDir, "clock.mp3").isFile)
    assertEquals("Kept clock", prefs.getString(TimerSounds.Slot.CLOCK.key, null))
    assertTrue(SoundThemes.installed(context).any { it.id == theme.id })
    assertTrue(File(scriptDir, "main.lua").isFile)
    resolver.delete(labelsUri, null, null)
    ClipboardHistory.clear()
    FavoriteTexts.clear()
    File(timerDir, "clock.mp3").delete()
    prefs.edit().remove(TimerSounds.Slot.CLOCK.key).commit()
    SoundThemes.delete(context, prefs, theme.id)
    scriptDir.deleteRecursively()
  }

  @Test
  fun eventProcessingLevelResetRaisesEveryInstallToLowOnce() {
    val state = SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    state.edit().clear().commit()
    prefs.edit().clear().putString("pref_event_processing_level", "very_low").commit()

    SettingsBackup.applyEventProcessingLevelResetIfNeeded(context)

    assertEquals("low", prefs.getString("pref_event_processing_level", null))
    assertTrue(state.getBoolean("event_processing_level_reset", false))

    prefs.edit().putString("pref_event_processing_level", "low").commit()
    SettingsBackup.applyEventProcessingLevelResetIfNeeded(context)

    assertEquals("low", prefs.getString("pref_event_processing_level", null))
  }

  @Test
  fun usageHintsResetSetsEveryInstallToActionsOnlyOnce() {
    val state = SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    state.edit().clear().commit()
    val customKey =
      VerbosityPreferences.toVerbosityPrefKey(
        context.getString(R.string.pref_verbosity_preset_value_custom), "pref_a11y_hints")
    prefs.edit().clear().putBoolean("pref_a11y_hints", true).putBoolean(customKey, false).commit()

    SettingsBackup.applyUsageHintsResetIfNeeded(context)

    assertEquals("actions", prefs.getString("pref_a11y_hints", null))
    assertEquals("off", prefs.getString(customKey, null))
    assertTrue(state.getBoolean("usage_hints_reset_2", false))

    prefs.edit().putString("pref_a11y_hints", "off").commit()
    SettingsBackup.applyUsageHintsResetIfNeeded(context)

    assertEquals("off", prefs.getString("pref_a11y_hints", null))
    assertEquals("off", prefs.getString(customKey, null))
  }

  @Test
  fun usageHintsResetMigratesOldValuesBeforeForcingActionsOnly() {
    val state = SharedPreferencesUtils.getSharedPreferences(context, MigrationFiles.STATE_PREFS)
    state.edit().clear().commit()
    val customKey =
      VerbosityPreferences.toVerbosityPrefKey(
        context.getString(R.string.pref_verbosity_preset_value_custom), "pref_a11y_hints")
    prefs.edit().clear().putBoolean("pref_a11y_hints", false).putBoolean(customKey, true).commit()

    SettingsBackup.applyUsageHintsResetIfNeeded(context)

    assertEquals("actions", prefs.getString("pref_a11y_hints", null))
    assertEquals("off", prefs.getString(customKey, null))
    assertTrue(state.getBoolean("usage_hints_reset_2", false))
  }

  @Test
  fun fullBackupAndRestoreIncludesSettingsProfiles() {
    SettingsProfiles.reset()
    val store = SettingsProfiles.store(context)
    for (existing in store.profiles()) store.delete(existing.id)
    val added = store.add("Ban đêm", mapOf(SettingsBackup.profileKey("default", "night_flag") to true))!!
    store.setTriggers(added.id, SettingsProfileStore.Triggers(reading = true))

    val exported = SettingsBackup.export(context)
    assertTrue(exported.contains("\"settingsProfiles\""))
    assertTrue(exported.contains("Ban đêm"))

    store.delete(added.id)
    assertTrue(store.profiles().isEmpty())

    assertTrue(SettingsBackup.import(context, exported))
    val restored = store.profiles()
    assertEquals(1, restored.size)
    assertEquals("Ban đêm", restored[0].name)
    assertTrue(restored[0].triggers.reading)
    assertEquals(true, store.settings(added.id)?.get(SettingsBackup.profileKey("default", "night_flag")))

    // Malformed settingsProfiles section is rejected without altering existing profiles.
    val malformed =
      """{"format":"meridian-settings","version":1,"files":{},"settingsProfiles":[{"id":"bad/id","name":"","settings":{}}]}"""
    assertFalse(SettingsBackup.import(context, malformed))
    assertEquals(1, store.profiles().size)

    store.delete(added.id)
    SettingsProfiles.reset()
  }

  private fun bundledSettings(): String =
    context.assets.open("initial-settings.json").bufferedReader().use { it.readText() }

  private fun bundledFilesBefore(): Map<String, Map<String, *>> {
    val files = JSONObject(bundledSettings()).getJSONObject("files").getJSONObject("device")
    val deviceContext = context.createDeviceProtectedStorageContext()
    val before = mutableMapOf<String, Map<String, *>>()
    for (file in files.keys()) {
      val name = if (file == "default") context.packageName + "_preferences" else file
      before[file] = deviceContext.getSharedPreferences(name, Context.MODE_PRIVATE).all.toMap()
    }
    return before
  }

  private fun assertBundledDefaultsFillOnlyMissing(before: Map<String, Map<String, *>>) {
    val files = JSONObject(bundledSettings()).getJSONObject("files").getJSONObject("device")
    val deviceContext = context.createDeviceProtectedStorageContext()
    for (file in files.keys()) {
      val name = if (file == "default") context.packageName + "_preferences" else file
      val stored = deviceContext.getSharedPreferences(name, Context.MODE_PRIVATE)
      val entries = files.getJSONObject(file)
      for (key in entries.keys()) {
        val expected = before[file]?.get(key) ?: SettingsBackup.decode(entries.getJSONObject(key))
        assertEquals(key, expected, stored.all[key])
      }
    }
  }

  private fun assertBundledDefaults() {
    val files = JSONObject(bundledSettings()).getJSONObject("files").getJSONObject("device")
    val deviceContext = context.createDeviceProtectedStorageContext()
    for (file in files.keys()) {
      val name = if (file == "default") context.packageName + "_preferences" else file
      val stored = deviceContext.getSharedPreferences(name, Context.MODE_PRIVATE)
      val entries = files.getJSONObject(file)
      for (key in entries.keys()) {
        assertEquals(key, SettingsBackup.decode(entries.getJSONObject(key)), stored.all[key])
      }
    }
  }
}

