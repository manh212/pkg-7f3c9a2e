package com.google.android.accessibility.talkback.translation

import androidx.fragment.app.FragmentActivity
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class TranslationFragmentTest {
  private val app = RuntimeEnvironment.getApplication()
  private val prefs = SharedPreferencesUtils.getSharedPreferences(app)

  @Before
  fun setUp() {
    FormFactorUtils.initialize(app)
    prefs.edit().clear().commit()
  }

  @Test
  fun serviceLabelsAreConciseWithoutParentheticalNotes() {
    assertEquals("Google Dịch", app.getString(R.string.translation_service_google_translate))
    assertEquals("Google Cloud Translation", app.getString(R.string.translation_service_google_cloud))
  }

  @Test
  fun googleTranslateHidesUnrelatedSettingsAndEmptyCategory() {
    TranslationSettings.setService(prefs, TranslationService.GOOGLE_TRANSLATE)
    val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    val fragment = TranslationFragment()
    activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()

    assertNull(fragment.findPreference<Preference>("pref_translation_google_translate_settings"))
    assertNull(fragment.findPreference<Preference>("pref_translation_on_device_settings"))
    assertNull(fragment.findPreference<Preference>("pref_offline_translation_pack_status"))
    assertNull(fragment.findPreference<Preference>("pref_offline_translation_download_pack"))
    assertFalse(fragment.findPreference<Preference>("pref_translation_auto_service_choice")!!.isVisible)
    assertFalse(fragment.findPreference<Preference>("pref_translation_untranslated_choice")!!.isVisible)
  }

  @Test
  fun deeplAndAutoTranslationShowOnlyRelevantSettings() {
    TranslationSettings.setService(prefs, TranslationService.DEEPL)
    TranslationSettings.setAuto(prefs, true)
    TranslationSettings.setAutoService(prefs, TranslationService.DEEPL)
    val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    val fragment = TranslationFragment()
    activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()

    val deeplCategory = fragment.findPreference<PreferenceCategory>("pref_translation_deepl_settings")
    assertNotNull(deeplCategory)
    assertEquals(1, deeplCategory!!.preferenceCount)
    assertNull(fragment.findPreference<Preference>("pref_translation_on_device_settings"))
    assertNull(fragment.findPreference<Preference>("pref_offline_translation_pack_status"))
    assertTrue(fragment.findPreference<Preference>("pref_translation_auto_service_choice")!!.isVisible)
    assertTrue(fragment.findPreference<Preference>("pref_translation_untranslated_choice")!!.isVisible)
  }

  @Test
  fun bilingualFragmentHidesOptionsUntilEnabled() {
    val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    val disabledFragment = BilingualTranslationFragment()
    activity.supportFragmentManager.beginTransaction().add(android.R.id.content, disabledFragment).commitNow()

    assertFalse(disabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_ORIGINAL_PROFILE)!!.isVisible)
    assertFalse(disabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_TRANSLATED_PROFILE)!!.isVisible)
    assertFalse(disabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_ORDER)!!.isVisible)
    assertFalse(disabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_STREAM)!!.isVisible)
    assertFalse(disabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_SWAP_PROFILES)!!.isVisible)

    prefs.edit().putBoolean(TranslationSettings.PREF_BILINGUAL, true).commit()
    val enabledActivity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    val enabledFragment = BilingualTranslationFragment()
    enabledActivity.supportFragmentManager.beginTransaction().add(android.R.id.content, enabledFragment).commitNow()

    assertTrue(enabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_ORIGINAL_PROFILE)!!.isVisible)
    assertTrue(enabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_TRANSLATED_PROFILE)!!.isVisible)
    assertTrue(enabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_ORDER)!!.isVisible)
    assertTrue(enabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_STREAM)!!.isVisible)
    assertTrue(enabledFragment.findPreference<Preference>(TranslationSettings.PREF_BILINGUAL_SWAP_PROFILES)!!.isVisible)
  }
}
