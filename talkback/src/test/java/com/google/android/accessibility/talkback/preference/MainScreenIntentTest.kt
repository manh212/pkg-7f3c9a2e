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

package com.google.android.accessibility.talkback.preference

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.preference.Preference
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.CheckBoxPreference
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlFragment
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService
import com.google.android.accessibility.talkback.preference.base.AssistantsGroupFragment
import com.google.android.accessibility.talkback.taskassistant.TaskAssistantFragment
import com.google.android.accessibility.talkback.preference.base.SelectorMenuFragment
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.R
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.preference.BasePreferencesActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Checks that opening the main settings screen again leaves nothing behind it for Back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainScreenIntentTest {
  private val context = RuntimeEnvironment.getApplication()
  private lateinit var controller: ActivityController<TalkBackPreferencesActivity.TalkBackSubSettings>

  @Before
  fun setUp() {
    FormFactorUtils.initialize(context)
    SharedPreferencesUtils.getSharedPreferences(context).edit().clear().commit()
  }

  @After
  fun tearDown() {
    if (::controller.isInitialized) controller.pause().stop().destroy()
    SharedPreferencesUtils.getSharedPreferences(context).edit().clear().commit()
  }

  private fun intent(fragmentName: String? = null): Intent =
    Intent(context, TalkBackPreferencesActivity.TalkBackSubSettings::class.java).apply {
      fragmentName?.let { putExtra(BasePreferencesActivity.FRAGMENT_NAME, it) }
    }

  // Meridian: the fragment container is R.id.preference_root only when the Hats survey layout
  // is used (Google Play services present); without it the fragment lands in android.R.id.content.
  // Under Robolectric Play services are absent, so fall back to the content container.
  private fun shown() =
    controller.get().supportFragmentManager.findFragmentById(R.id.preference_root)
      ?: controller.get().supportFragmentManager.findFragmentById(android.R.id.content)

  private fun backStack() = controller.get().supportFragmentManager.backStackEntryCount

  @Test
  @Config(sdk = [34])
  fun onlineSettingsPersistOptionsAndMutuallyExcludeCameraAndControl() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val direct = intent(LiveScreenControlFragment::class.java.name)
    controller =
      Robolectric.buildActivity(TalkBackPreferencesActivity.TalkBackSubSettings::class.java, direct)
        .setup()
    assertEquals(LiveScreenControlFragment::class.java, shown()?.javaClass)
    val online = shown() as LiveScreenControlFragment
    val camera = requireNotNull(online.findPreference<CheckBoxPreference>("pref_online_assistant_camera"))
    val control = requireNotNull(online.findPreference<CheckBoxPreference>("pref_online_assistant_control"))
    assertEquals("Camera", camera.title)
    assertFalse(camera.isChecked)
    assertFalse(control.isChecked)
    control.performClick()
    assertTrue(control.isChecked)
    assertFalse(camera.isChecked)
    camera.performClick()
    assertTrue(camera.isChecked)
    assertFalse(control.isChecked)
    assertNull(shadowOf(controller.get()).nextStartedActivity)
    control.performClick()
    assertTrue(control.isChecked)
    assertFalse(camera.isChecked)
    assertTrue(prefs.getBoolean("pref_online_assistant_control", false))
    assertFalse(prefs.getBoolean("pref_online_assistant_camera", false))
    assertFalse(LiveScreenControlService.isRunning())
    assertFalse(LiveScreenControlService.hasPendingStart())
    controller.newIntent(intent(LiveScreenControlFragment::class.java.name))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(LiveScreenControlFragment::class.java, shown()?.javaClass)
    assertEquals(0, backStack())
  }

  @Test
  fun voicePreferenceKeepsItsClickAndNoLongerOpensControlSettingsOnHold() {
    controller =
      Robolectric.buildActivity(
          TalkBackPreferencesActivity.TalkBackSubSettings::class.java,
          intent(TaskAssistantFragment::class.java.name),
        )
        .setup()
    val assistant = shown() as TaskAssistantFragment
    assertNull(assistant.findPreference<Preference>("pref_live_screen_control_entry"))
    assertNull(assistant.findPreference<Preference>("assistant_category_live_screen_control"))
    var taps = 0
    val screen = requireNotNull(assistant.preferenceScreen)
    screen.removeAll()
    screen.addPreference(Preference(controller.get()).apply { key = "other" })
    screen.addPreference(Preference(controller.get()).apply {
      key = "assistant_voice"
      title = "Giọng nói trợ lý"
      summary = "Giọng trình đọc màn hình"
      setOnPreferenceClickListener {
        taps++
        true
      }
    })
    shadowOf(Looper.getMainLooper()).idle()
    val list = assistant.listView
    list.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
    )
    list.layout(0, 0, 1080, 2400)
    val adapter = list.adapter as PreferenceGroupAdapter
    fun row(key: String): View {
      val position = (0 until adapter.itemCount).first { adapter.getItem(it)?.key == key }
      return requireNotNull(list.findViewHolderForAdapterPosition(position)).itemView
    }
    assertFalse(row("other").isLongClickable)
    val voice = row("assistant_voice")
    voice.performClick()
    assertEquals(1, taps)
    assertSame(assistant, shown())
    assertFalse(voice.isLongClickable)
    assertFalse(voice.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
    controller.get().supportFragmentManager.executePendingTransactions()
    assertSame(assistant, shown())
    assertEquals(1, taps)
    assertEquals(0, backStack())
    assertFalse(LiveScreenControlService.isRunning())
  }

  @Test
  @Config(sdk = [32, 33])
  fun unsupportedAndroidShowsControlSwitchAndRejectsActivation() {
    val group = openControlSettings()
    val control = shown() as LiveScreenControlFragment
    val toggle = requireNotNull(
      control.findPreference<CheckBoxPreference>("pref_online_assistant_control")
    )
    assertTrue(toggle.isVisible)
    assertTrue(toggle.isEnabled)
    assertEquals("Điều khiển màn hình", toggle.title.toString())
    assertTrue(requireNotNull(control.findPreference<Preference>("pref_live_screen_control_toggle")).isVisible)
    assertFalse(requireNotNull(control.findPreference<CheckBoxPreference>("pref_screen_assistant_mic")).isChecked)
    assertFalse(toggle.isChecked)
    toggle.performClick()
    assertEquals(
      "Phiên bản Android này không được hỗ trợ. Cần Android 14 trở lên.",
      ShadowToast.getTextOfLatestToast(),
    )
    assertFalse(toggle.isChecked)
    assertFalse(LiveScreenControlService.hasPendingStart())
    assertFalse(LiveScreenControlService.isRunning())
    assertNull(shadowOf(controller.get()).nextStartedActivity)
    controller.get().supportFragmentManager.popBackStackImmediate()
    assertSame(group, shown())
  }

  @Test
  @Config(sdk = [34, 35])
  fun assistantsGroupOpensControlSettingsWithoutStartingASessionAndBackReturnsToGroup() {
    val group = openControlSettings()
    val control = shown() as LiveScreenControlFragment
    assertTrue(requireNotNull(control.findPreference<Preference>("pref_live_screen_control_voice_settings")).isVisible)
    controller.get().supportFragmentManager.popBackStackImmediate()
    assertSame(group, shown())
  }

  private fun openControlSettings(): AssistantsGroupFragment {
    controller =
      Robolectric.buildActivity(
          TalkBackPreferencesActivity.TalkBackSubSettings::class.java,
          intent(AssistantsGroupFragment::class.java.name),
        )
        .setup()
    val group = shown() as AssistantsGroupFragment
    requireNotNull(group.findPreference<Preference>("pref_live_screen_control_screen")).performClick()
    controller.get().supportFragmentManager.executePendingTransactions()
    assertTrue(shown() is LiveScreenControlFragment)
    assertEquals(1, backStack())
    assertFalse(LiveScreenControlService.isRunning())
    return group
  }

  @Test
  fun appIconOnTheMainScreenKeepsIt() {
    controller =
      Robolectric.buildActivity(TalkBackPreferencesActivity.TalkBackSubSettings::class.java, intent())
        .setup()
    val main = shown()
    assertTrue(main is TalkBackPreferenceFragment)

    controller.newIntent(intent())
    shadowOf(Looper.getMainLooper()).idle()

    assertSame(main, shown())
    assertEquals(0, backStack())
  }

  @Test
  fun appIconOnAnotherScreenShowsTheMainScreenWithNothingBehindIt() {
    controller =
      Robolectric.buildActivity(
          TalkBackPreferencesActivity.TalkBackSubSettings::class.java,
          intent(SelectorMenuFragment::class.java.name),
        )
        .setup()

    controller.newIntent(intent())
    shadowOf(Looper.getMainLooper()).idle()

    assertTrue(shown() is TalkBackPreferenceFragment)
    assertEquals(0, backStack())
  }

  @Test
  fun anotherScreenOpensOverTheOneShown() {
    controller =
      Robolectric.buildActivity(TalkBackPreferencesActivity.TalkBackSubSettings::class.java, intent())
        .setup()

    controller.newIntent(intent(SelectorMenuFragment::class.java.name))
    shadowOf(Looper.getMainLooper()).idle()

    assertTrue(shown() is SelectorMenuFragment)
    assertEquals(1, backStack())
  }
}
