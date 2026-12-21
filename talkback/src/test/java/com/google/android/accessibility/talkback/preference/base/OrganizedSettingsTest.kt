package com.google.android.accessibility.talkback.preference.base

import android.accessibilityservice.AccessibilityService
import android.content.SharedPreferences
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SeekBarPreference
import androidx.preference.TwoStatePreference
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.directtouch.DirectTouchFragment
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.gesture.ReverseSwipeSettings
import com.google.android.accessibility.talkback.gesture.extended.EdgeGesture
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.DOUBLE_TAP
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.DIRECT_SILENT_TYPING
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.LIFT_TO_TYPE
import com.google.android.accessibility.talkback.notifications.NotificationReadingFragment
import com.google.android.accessibility.talkback.notifications.NotificationWhenFragment
import com.google.android.accessibility.talkback.notifications.NotificationSkipFilterFragment
import com.google.android.accessibility.talkback.notifications.NotificationStopFragment
import com.google.android.accessibility.talkback.utils.VerbosityPreferences
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.FeatureSupport
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.After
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrganizedSettingsTest {
  private lateinit var controller: ActivityController<FragmentActivity>
  private lateinit var activity: FragmentActivity
  private lateinit var prefs: SharedPreferences

  @Before
  fun setUp() {
    controller = Robolectric.buildActivity(FragmentActivity::class.java)
    activity = controller.get()
    activity.setTheme(R.style.TalkBackSettings)
    FormFactorUtils.initialize(activity)
    prefs = SharedPreferencesUtils.getSharedPreferences(activity)
    prefs.edit().clear().putString(
      activity.getString(R.string.pref_verbosity_preset_key),
      activity.getString(R.string.pref_verbosity_preset_value_custom),
    ).commit()
    controller.setup()
  }

  @After
  fun tearDown() {
    controller.pause().stop().destroy()
  }

  private fun open(fragment: TalkbackBaseFragment) {
    activity.supportFragmentManager.beginTransaction()
      .replace(android.R.id.content, fragment).commitNow()
  }

  private fun presetKey(preset: Int, key: Int): String =
    VerbosityPreferences.toVerbosityPrefKey(
      activity.getString(preset), activity.getString(key),
    )

  @Test
  fun reverseSwipeSwitchStaysInsideNavigationAndGestureRowsUseCurrentDirections() {
    val navigation = NavigationGroupFragment()
    open(navigation)
    assertTrue(navigation.findPreference<Preference>(ReverseSwipeSettings.KEY) == null)
    val movement = NavigationPrefFragment()
    open(movement)
    val toggle = requireNotNull(movement.findPreference<TwoStatePreference>(ReverseSwipeSettings.KEY))
    assertFalse(toggle.isChecked)
    toggle.isChecked = true

    val gestures = TalkBackGestureShortcutPreferenceFragment()
    open(gestures)
    val key = activity.getString(R.string.pref_shortcut_left_key)
    val row = requireNotNull(gestures.findPreference<GestureListPreference>(key))
    assertEquals(activity.getString(R.string.title_pref_shortcut_up), row.title)
    val multi = requireNotNull(gestures.findPreference<GestureListPreference>(
      activity.getString(R.string.pref_shortcut_3finger_swipe_right_key)))
    assertEquals(activity.getString(R.string.title_pref_shortcut_3finger_swipe_right), multi.title)
    val action = activity.getString(R.string.shortcut_value_copy_focused)
    row.setValue(action)
    val mapping = GestureShortcutMapping(activity)
    try {
      assertEquals(action, mapping.getActionKeyFromGestureId(AccessibilityService.GESTURE_SWIPE_UP))
      prefs.edit().putBoolean(ReverseSwipeSettings.KEY, false).commit()
      assertEquals(activity.getString(R.string.title_pref_shortcut_left), row.title)
      assertEquals(action, mapping.getActionKeyFromGestureId(AccessibilityService.GESTURE_SWIPE_LEFT))
      assertEquals(action, prefs.getString(key, null))
    } finally {
      mapping.onUnbind()
    }
  }

  @Test
  fun navigationControlsKeepExistingCustomValuesAndWriteToTheSameKeys() {
    val key = activity.getString(R.string.pref_speak_container_element_positions_key)
    val customKey = presetKey(
      R.string.pref_verbosity_preset_value_custom,
      R.string.pref_speak_container_element_positions_key,
    )
    prefs.edit().putBoolean(customKey, false).commit()
    val fragment = NavigationFeedbackFragment()
    open(fragment)
    val row = requireNotNull(fragment.findPreference<TwoStatePreference>(customKey))
    assertFalse(row.isChecked)
    row.isChecked = true
    assertTrue(VerbosityPreferences.getPreferenceValueBool(prefs, activity.resources, key, false))
  }

  @Test
  fun speechControlsFollowPresetChangesAndRestoreCustomValues() {
    val customKey = presetKey(R.string.pref_verbosity_preset_value_custom, R.string.pref_a11y_hints_key)
    prefs.edit()
      .putString(customKey, activity.getString(R.string.value_a11y_hints_off))
      .commit()
    val fragment = ReadingItemInfoFragment()
    open(fragment)
    for ((preset, expected) in listOf(
      R.string.pref_verbosity_preset_value_high to R.string.value_a11y_hints_all,
      R.string.pref_verbosity_preset_value_low to R.string.value_a11y_hints_off,
    )) {
      prefs.edit().putString(
        activity.getString(R.string.pref_verbosity_preset_key), activity.getString(preset),
      ).commit()
      val row = requireNotNull(fragment.findPreference<ListPreference>(presetKey(preset, R.string.pref_a11y_hints_key)))
      assertEquals(activity.getString(expected), row.value)
      assertFalse(row.isEnabled)
    }
    prefs.edit().putString(
      activity.getString(R.string.pref_verbosity_preset_key),
      activity.getString(R.string.pref_verbosity_preset_value_custom),
    ).commit()
    val restored = requireNotNull(fragment.findPreference<ListPreference>(customKey))
    assertEquals(activity.getString(R.string.value_a11y_hints_off), restored.value)
    assertTrue(restored.isEnabled)
  }

  @Test
  fun retiredPhoneticLetterModeIsNotExposed() {
    val key = activity.getString(R.string.pref_phonetic_letters_mode_key)
    val reading = ReadingTextFragment()
    open(reading)
    // Reading preferences are scoped to the active verbosity preset.
    val customKey = presetKey(
      R.string.pref_verbosity_preset_value_custom,
      R.string.pref_phonetic_letters_mode_key,
    )
    assertNull(reading.findPreference<Preference>(customKey))
    assertNull(reading.findPreference<Preference>(key))

    val voice = TextToSpeechSettingsFragment()
    open(voice)
    assertTrue(voice.findPreference<Preference>(key) == null)
  }

  @Test
  fun typingSwitchesAndExternalKeyboardEchoChangesStayUsable() {
    val interrupt = TypingInterruptFragment()
    open(interrupt)
    val enterKey = activity.getString(R.string.pref_interrupt_enter_key)
    val enter = requireNotNull(interrupt.findPreference<TwoStatePreference>(enterKey))
    enter.isChecked = !enter.isChecked
    assertEquals(enter.isChecked, prefs.getBoolean(enterKey, !enter.isChecked))
    val echo = TypingEchoFragment()
    open(echo)
    val echoKey = activity.getString(R.string.pref_echo_physical_keyboard_key)
    val echoRow = requireNotNull(echo.findPreference<ListPreference>(echoKey))
    val value = activity.resources.getStringArray(R.array.pref_keyboard_echo_values).last()
    prefs.edit().putString(echoKey, value).commit()
    assertEquals(value, echoRow.value)
  }

  @Test
  fun silentDirectTypingIsAnExplicitChoiceInsideTheExistingTypingMethods() {
    val fragment = TypingMethodPrefFragment()
    open(fragment)
    val key = activity.getString(R.string.pref_typing_confirmation_key)
    val category = requireNotNull(fragment.findPreference<PreferenceCategory>(key))
    val row = (0 until category.preferenceCount).map { category.getPreference(it) }
      .single { it.title == activity.getString(R.string.value_type_confirmation_direct_silent) }
    assertTrue(row.isEnabled)
    prefs.edit().putString(key, DOUBLE_TAP.toString()).commit()
    assertFalse(prefs.getString(key, null) == DIRECT_SILENT_TYPING.toString())
    fragment.onPreferenceTreeClick(row)
    assertEquals(DIRECT_SILENT_TYPING.toString(), prefs.getString(key, null))
    assertNotNull(fragment.findPreference<Preference>(
      activity.getString(R.string.pref_direct_input_tap_delay_key)))
  }

  @Test
  @Config(sdk = [29])
  fun silentDirectTypingIsUnavailableBeforeAndroid11() {
    val fragment = TypingMethodPrefFragment()
    open(fragment)
    val category = requireNotNull(fragment.findPreference<PreferenceCategory>(
      activity.getString(R.string.pref_typing_confirmation_key)))
    val row = (0 until category.preferenceCount).map { category.getPreference(it) }
      .single { it.title == activity.getString(R.string.value_type_confirmation_direct_silent) }
    assertFalse(row.isEnabled)
  }

  @Test
  fun longPressDurationFollowsTheTypingMethodWithoutLosingItsValue() {
    val methodKey = activity.getString(R.string.pref_typing_confirmation_key)
    val durationKey = activity.getString(R.string.pref_typing_long_press_duration_key)
    val duration = activity.resources.getStringArray(R.array.pref_typing_long_press_values).last()
    prefs.edit().putString(methodKey, DOUBLE_TAP.toString()).putString(durationKey, duration).commit()
    val fragment = TypingMethodPrefFragment()
    open(fragment)
    val row = requireNotNull(fragment.findPreference<ListPreference>(durationKey))
    assertFalse(row.isEnabled)
    prefs.edit().putString(methodKey, LIFT_TO_TYPE.toString()).commit()
    assertTrue(row.isEnabled)
    assertEquals(duration, row.value)
  }

  @Test
  fun notificationTimingChoicesRetainSavedValuesOnTheirRelatedPages() {
    val cases = listOf(
      Triple(NotificationWhenFragment(), "pref_notification_delay", "5"),
      Triple(NotificationSkipFilterFragment(), "pref_notification_repeat_minutes", "2"),
      Triple(NotificationStopFragment(), "pref_notification_max_seconds", "30"),
    )
    for ((fragment, key, value) in cases) {
      prefs.edit().putString(key, value).commit()
      open(fragment)
      val row = requireNotNull(fragment.findPreference<ListPreference>(key))
      assertTrue(row.entries.isNotEmpty())
      assertEquals(value, row.value)
    }
    val reading = NotificationReadingFragment()
    open(reading)
    for ((_, key, _) in cases) {
      assertTrue(reading.findPreference<androidx.preference.Preference>(key) == null)
    }
  }

  @Test
  fun responseResetPreservesUnrelatedSettingsAndCustomReadingValues() {
    val customKey = presetKey(R.string.pref_verbosity_preset_value_custom, R.string.pref_a11y_hints_key)
    val typingKey = activity.getString(R.string.pref_typing_confirmation_key)
    prefs.edit()
      .putString(typingKey, LIFT_TO_TYPE.toString())
      .putBoolean("pref_low_latency_audio", false)
      .putBoolean("pref_always_interrupt_speech", true)
      .putBoolean(customKey, false)
      .putString("pref_notification_format", "saved format")
      .commit()
    ResponseSettingsReset.reset(activity)
    assertFalse(prefs.contains(typingKey))
    assertFalse(prefs.contains("pref_low_latency_audio"))
    assertFalse(prefs.contains("pref_always_interrupt_speech"))
    assertFalse(prefs.getBoolean(customKey, true))
    assertEquals("saved format", prefs.getString("pref_notification_format", null))
  }
  @Test
  fun edgeGestureSettingsStartDisabledWithEveryGestureUnassigned() {
    val fragment = EdgeGestureSettingsFragment()
    open(fragment)
    assertFalse(requireNotNull(fragment.findPreference<TwoStatePreference>(EdgeGesture.ENABLED)).isChecked)
    assertEquals(
      EdgeGesture.DEFAULT_WIDTH_DP,
      requireNotNull(fragment.findPreference<SeekBarPreference>(EdgeGesture.WIDTH)).value,
    )
    assertEquals(
      EdgeGesture.DEFAULT_DISTANCE_DP,
      requireNotNull(fragment.findPreference<SeekBarPreference>(EdgeGesture.DISTANCE)).value,
    )
    assertEquals(23, EdgeGesture.values().count { it.isSwipe() })
    assertEquals(54, EdgeGesture.values().count { it.isTap() })
    assertEquals(9, EdgeGesture.values().count { it.fingers == 4 })
    for (gesture in EdgeGesture.values()) {
      val row = requireNotNull(fragment.findPreference<GestureListPreference>(gesture.key))
      assertEquals(activity.getString(R.string.shortcut_value_unassigned), row.currentValue)
      assertEquals(activity.getString(R.string.edge_gesture_unassigned), row.summary.toString())
    }
  }

  @Test
  fun navigationContainsOnlyTopicLinksWithConstructibleDestinations() {
    val fragment = NavigationGroupFragment()
    open(fragment)
    val screen = fragment.preferenceScreen
    assertEquals(4, screen.preferenceCount)
    for (index in 0 until screen.preferenceCount) {
      val row = screen.getPreference(index)
      val destination = row.fragment ?: continue
      assertTrue(
        activity.supportFragmentManager.fragmentFactory.instantiate(
          activity.classLoader, destination,
        ) is TalkbackBaseFragment
      )
    }
    val row = requireNotNull(fragment.findPreference<Preference>(activity.getString(R.string.pref_direct_touch_key)))
    val directTouch = activity.supportFragmentManager.fragmentFactory.instantiate(
      activity.classLoader, requireNotNull(row.fragment),
    ) as DirectTouchFragment
    assertEquals("com.google.android.accessibility.talkback.directtouch.DirectTouchFragment", directTouch.javaClass.name)
    open(directTouch)
    assertTrue(directTouch.preferenceScreen.preferenceCount > 0)
    val directTouchTitles = (0 until directTouch.preferenceScreen.preferenceCount)
      .map { directTouch.preferenceScreen.getPreference(it).title.toString() }
    assertFalse(directTouchTitles.contains(activity.getString(R.string.pref_direct_touch_backup)))
    assertFalse(directTouchTitles.contains(activity.getString(R.string.pref_direct_touch_restore)))

    val touch = TouchActivationFragment()
    open(touch)
    val touchStopsKey = activity.getString(R.string.pref_touch_stops_speech_key)
    val touchStops = requireNotNull(touch.findPreference<TwoStatePreference>(touchStopsKey))
    touchStops.isChecked = !touchStops.isChecked
    assertEquals(touchStops.isChecked, prefs.getBoolean(touchStopsKey, !touchStops.isChecked))
  }

  @Test
  fun backupAndResetActionsAreGroupedAndResetRequiresConfirmation() {
    val main = TalkBackPreferenceFragment()
    open(main)
    assertNull(main.findPreference<Preference>("pref_backup_reset_screen"))
    val advanced = AdvancedGroupFragment()
    open(advanced)
    val link = requireNotNull(advanced.findPreference<Preference>("pref_backup_reset_screen"))
    assertTrue(link.isVisible)
    assertEquals(BackupResetFragment::class.java.name, link.fragment)
    assertTrue(advanced.findPreference<Preference>(activity.getString(R.string.pref_export_settings_key)) == null)
    assertTrue(advanced.findPreference<Preference>(activity.getString(R.string.pref_import_settings_key)) == null)
    assertTrue(advanced.findPreference<Preference>(activity.getString(R.string.pref_reset_latency_settings_key)) == null)
    val fragment = BackupResetFragment()
    open(fragment)
    assertEquals(3, fragment.preferenceScreen.preferenceCount)
    val allRow = requireNotNull(fragment.findPreference<Preference>(activity.getString(R.string.pref_backup_restore_all_key)))
    assertTrue(allRow.onPreferenceClickListener != null)
    val itemsRow = requireNotNull(fragment.findPreference<Preference>(activity.getString(R.string.pref_backup_items_screen_key)))
    assertEquals(BackupItemsFragment::class.java.name, itemsRow.fragment)
    val resetSectionRow = requireNotNull(fragment.findPreference<Preference>(activity.getString(R.string.pref_reset_app_screen_key)))
    assertEquals(ResetAppFragment::class.java.name, resetSectionRow.fragment)

    val itemsFragment = BackupItemsFragment()
    open(itemsFragment)
    val settingsItemRow = requireNotNull(itemsFragment.findPreference<Preference>(activity.getString(R.string.pref_backup_item_settings_key)))
    assertTrue(settingsItemRow.onPreferenceClickListener != null)

    val resetFragment = ResetAppFragment()
    open(resetFragment)
    for (key in listOf(
      activity.getString(R.string.pref_reset_gesture_settings_key),
      "pref_reset_navigation_settings",
      "pref_reset_commands_shortcuts",
      "pref_reset_speech_audio_settings",
      "pref_menu_controls_reset",
      activity.getString(R.string.pref_reset_latency_settings_key),
      "pref_reset_application",
    )) {
      val row = requireNotNull(resetFragment.findPreference<Preference>(key))
      assertTrue(row.onPreferenceClickListener != null)
    }
    prefs.edit().putString("saved_setting", "kept").commit()
    val reset = requireNotNull(resetFragment.findPreference<Preference>("pref_reset_application"))
    assertTrue(requireNotNull(reset.onPreferenceClickListener).onPreferenceClick(reset))
    val dialog = requireNotNull(ShadowDialog.getLatestDialog())
    assertTrue(dialog.isShowing)
    assertEquals("kept", prefs.getString("saved_setting", null))
    requireNotNull(dialog.findViewById<android.view.View>(android.R.id.button2)).performClick()
    assertEquals("kept", prefs.getString("saved_setting", null))
  }

  @Test
  fun unlabelledButtonReadingLivesInSpeechAndKeepsItsSavedValue() {
    val key = activity.getString(R.string.pref_speak_element_ids_key)
    prefs.edit().putBoolean(key, true).commit()
    val fragment = ReadingItemInfoFragment()
    open(fragment)
    val row = requireNotNull(fragment.findPreference<TwoStatePreference>(key))
    assertTrue(row.isChecked)
    row.isChecked = false
    assertFalse(prefs.getBoolean(key, true))
    val developer = DeveloperPrefFragment()
    open(developer)
    assertTrue(developer.findPreference<Preference>(key) == null)
  }

  @Test
  fun callSettingsBelongToMainScreenAndStartWithIndependentDefaults() {
    val main = TalkBackPreferenceFragment()
    open(main)
    val link = main.findPreference<Preference>("pref_call_settings")
    assertEquals(
      "com.google.android.accessibility.talkback.calls.CallSettingsFragment", link?.fragment)
    val calls = com.google.android.accessibility.talkback.calls.CallSettingsFragment()
    open(calls)
    assertTrue(calls.findPreference<TwoStatePreference>("pref_call_announce")!!.isChecked)
    assertTrue(calls.findPreference<TwoStatePreference>("pref_call_duration")!!.isChecked)
    assertFalse(calls.findPreference<TwoStatePreference>("pref_call_quiet_hours")!!.isChecked)
    assertEquals("3", calls.findPreference<ListPreference>("pref_call_repeats")!!.value)
    assertEquals("0", calls.findPreference<ListPreference>("pref_call_duration_interval")!!.value)
    assertEquals(
      "com.google.android.accessibility.talkback.notifications.InitialSetupFragment",
      calls.findPreference<Preference>("pref_call_permissions")!!.fragment)
  }

  @Test
  fun soundLandingLinksSevenSubScreensAndFeedbackToggleWritesItsKey() {
    val landing = SoundAndVibrationFragment()
    open(landing)
    val links = listOf(
      "pref_sound_feedback_screen" to
        "com.google.android.accessibility.talkback.preference.base.SoundFeedbackFragment",
      "pref_sound_ducking_screen" to
        "com.google.android.accessibility.talkback.preference.base.SoundDuckingFragment",
      "pref_sound_output_screen" to
        "com.google.android.accessibility.talkback.preference.base.SoundOutputFragment",
      "pref_sound_themes" to
        "com.google.android.accessibility.talkback.soundthemes.SoundThemesFragment",
      "pref_individual_feedback" to
        "com.google.android.accessibility.talkback.individualfeedback.IndividualFeedbackFragment",
      "pref_sound_feature_sounds_screen" to
        "com.google.android.accessibility.talkback.preference.base.SoundFeatureSoundsFragment",
    )
    for ((key, fragment) in links) {
      assertEquals(fragment, landing.findPreference<Preference>(key)?.fragment)
    }
    if (FeatureSupport.isVibratorSupported(activity)) {
      assertEquals(
        "com.google.android.accessibility.talkback.preference.base.SoundVibrationFragment",
        landing.findPreference<Preference>("pref_sound_vibration_screen")?.fragment)
    }
    val ducking = SoundDuckingFragment()
    open(ducking)
    assertTrue(ducking.findPreference<Preference>(activity.getString(R.string.pref_use_audio_focus_key)) is TwoStatePreference)
    assertTrue(ducking.findPreference<Preference>("pref_audio_ducking_percent") is androidx.preference.SeekBarPreference)
    val proximity = ducking.findPreference<Preference>(activity.getString(R.string.pref_proximity_key))
    if (FeatureSupport.supportProximitySensor(activity)) {
      assertTrue(proximity is TwoStatePreference)
    } else {
      assertNull(proximity)
    }
    val feedback = SoundFeedbackFragment()
    open(feedback)
    val soundbackKey = activity.getString(R.string.pref_soundback_key)
    val toggle = requireNotNull(feedback.findPreference<TwoStatePreference>(soundbackKey))
    assertTrue(toggle.isChecked)
    toggle.isChecked = false
    assertFalse(prefs.getBoolean(soundbackKey, true))
    val calls = com.google.android.accessibility.talkback.calls.CallSettingsFragment()
    open(calls)
    assertTrue(
      calls.findPreference<CommandSwitchPreference>("pref_speakerphone_away_from_ear") != null)
  }

  @Test
  fun volumeKeyScreensLinkToPerKeySubScreensAndEachNewAssignmentStartsEmpty() {
    val volume = com.google.android.accessibility.talkback.volume.VolumeKeySettingsFragment()
    open(volume)
    assertEquals(
      "com.google.android.accessibility.talkback.volume.VolumeKeyUpSettingsFragment",
      volume.findPreference<Preference>("pref_volume_up_screen")?.fragment)
    assertEquals(
      "com.google.android.accessibility.talkback.volume.VolumeKeyDownSettingsFragment",
      volume.findPreference<Preference>("pref_volume_down_screen")?.fragment)
    assertEquals(
      "com.google.android.accessibility.talkback.volume.VolumeKeyBothSettingsFragment",
      volume.findPreference<Preference>("pref_volume_both_screen")?.fragment)
    assertEquals(null, volume.findPreference<Preference>("pref_volume_keys_multi_enabled"))
    prefs.edit().putBoolean("pref_volume_keys_managed", true).commit()
    val both = com.google.android.accessibility.talkback.volume.VolumeKeyBothSettingsFragment()
    open(both)
    assertEquals("TOGGLE_TOUCH_EXPLORATION",
      both.findPreference<GestureListPreference>("pref_volume_both_action")!!.currentValue)
    for ((fragment, direction) in listOf(
      com.google.android.accessibility.talkback.volume.VolumeKeyUpSettingsFragment() to "up",
      com.google.android.accessibility.talkback.volume.VolumeKeyDownSettingsFragment() to "down")) {
      open(fragment)
      for (suffix in listOf("", "_locked", "_screen_off")) {
        for (count in 2..4) {
          val row = fragment.findPreference<GestureListPreference>(
            "pref_volume_${direction}_${count}_press${suffix}_action")!!
          assertEquals("UNASSIGNED", row.currentValue)
          assertTrue(row.isEnabled)
        }
      }
    }
  }
  @Test
  fun backtalkDefaultProfilePageEditsTheTextToSpeechSettings() {
    val fragment = VoiceProfileFragment().apply {
      arguments = Bundle().apply { putString(VoiceProfileFragment.ARG_PROFILE_ID, "") }
    }
    open(fragment)
    val volumeKey = activity.getString(R.string.pref_speech_volume_key)
    val volume = requireNotNull(
      fragment.findPreference<SeekBarPreference>("pref_voice_profile__volume_seekbar"))
    assertTrue(volume.callChangeListener(150))
    assertEquals("150", prefs.getString(volumeKey, null))
    val rateKey = activity.getString(R.string.pref_speech_rate_key)
    val rate = requireNotNull(
      fragment.findPreference<SeekBarPreference>("pref_voice_profile__rate_seekbar"))
    assertTrue(rate.callChangeListener(125))
    assertEquals("1.25", prefs.getString(rateKey, null))
    // Meridian's default follows the language of what is read, so it has no fixed language
    // or voice, and it can't be deleted.
    assertTrue(
      fragment.findPreference<Preference>(VoiceProfiles.key("", VoiceProfiles.LANGUAGE)) == null)
    val titles = (0 until fragment.preferenceScreen.preferenceCount)
      .map { fragment.preferenceScreen.getPreference(it).title.toString() }
    assertFalse(titles.contains(activity.getString(R.string.title_pref_delete_voice_profile)))
  }

  @Test fun callLimitOffersCallScopeWithoutAPermissionMethodSelector() {
    val calls = com.google.android.accessibility.talkback.calls.CallSettingsFragment()
    open(calls)
    assertFalse(calls.findPreference<TwoStatePreference>("pref_call_limit_enabled")!!.isChecked)
    assertEquals("10", calls.findPreference<androidx.preference.EditTextPreference>("pref_call_limit_minutes")!!.text)
    val scope = calls.findPreference<ListPreference>("pref_call_limit_scope")!!
    assertEquals(listOf("OUTGOING", "BOTH"), scope.entryValues.map { it.toString() })
    assertEquals("OUTGOING", scope.value)
    assertTrue(calls.findPreference<Preference>("pref_call_limit_method") == null)
    val minutes = calls.findPreference<androidx.preference.EditTextPreference>("pref_call_limit_minutes")!!
    assertFalse(minutes.callChangeListener("0"))
    assertFalse(minutes.callChangeListener("1441"))
    assertTrue(minutes.callChangeListener("15"))
  }
}
