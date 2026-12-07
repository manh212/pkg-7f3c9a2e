package com.google.android.accessibility.talkback.soundthemes

import android.content.Intent
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.preference.BasePreferencesActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SoundThemePickerTest {
  @Test fun installedThemesAppearOnlyInPickerAndChoosingAppliesImmediately() {
    val context = RuntimeEnvironment.getApplication()
    com.google.android.accessibility.utils.FormFactorUtils.initialize(context)
    val intent = Intent(context, ThemeDraftActivity::class.java)
      .putExtra(BasePreferencesActivity.FRAGMENT_NAME, SoundThemesFragment::class.java.name)
    val controller = Robolectric.buildActivity(ThemeDraftActivity::class.java, intent).setup()
    val activity = controller.get()
    val fragment = activity.supportFragmentManager.findFragmentById(android.R.id.content) as SoundThemesFragment
    val screen = fragment.preferenceScreen
    val picker = screen.findPreference<Preference>("pref_sound_theme_choose")!!
    assertEquals("Chọn bộ âm thanh", picker.title)
    val names = BuiltInSoundThemes.ids.map { SoundThemes.theme(context, it)!!.manifest.name }
    for (index in 0 until screen.preferenceCount) assertFalse(screen.getPreference(index).title.toString() in names)
    picker.performClick()
    val dialog = ShadowDialog.getLatestDialog() as AlertDialog
    assertEquals(5, dialog.listView.count)
    dialog.listView.performItemClick(dialog.listView.getChildAt(1), 1, 1)
    shadowOf(Looper.getMainLooper()).idle()
    assertFalse(dialog.isShowing)
    assertEquals("suong-mai-anh-sang", SoundThemes.activeId(SharedPreferencesUtils.getSharedPreferences(context)))
    assertEquals("Sương Mai & Ánh Sáng", screen.findPreference<Preference>("pref_sound_theme_choose")!!.summary)
    controller.pause().stop().destroy()
  }
}
