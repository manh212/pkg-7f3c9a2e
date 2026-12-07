package com.google.android.accessibility.talkback.preference.base

import androidx.fragment.app.FragmentActivity
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.preference.TalkBackPreferenceFilter
import com.google.android.accessibility.utils.FormFactorUtils
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class ToolsGroupFragmentTest {
  private lateinit var controller: ActivityController<FragmentActivity>
  private lateinit var activity: FragmentActivity
  private lateinit var root: File

  @Before fun setUp() {
    controller = Robolectric.buildActivity(FragmentActivity::class.java)
    activity = controller.get()
    activity.setTheme(R.style.TalkBackSettings)
    FormFactorUtils.initialize(activity)
    root = File(activity.noBackupFilesDir, "meridian-plugins/meridian_recorder")
    root.deleteRecursively()
    controller.setup()
  }

  @After fun tearDown() {
    controller.pause().stop().destroy()
    root.deleteRecursively()
  }

  private fun installRecorder() {
    val version = File(root, "v14").apply { mkdirs() }
    File(version, "classes.dex").writeBytes(byteArrayOf(0))
    File(version, "manifest.json").writeText(JSONObject()
      .put("schema", 1).put("id", "meridian_recorder").put("type", "app")
      .put("versionCode", 14).put("minHostApi", 15)
      .put("dex", "classes.dex").put("dexSha256", "0".repeat(64))
      .put("entryClass", "vn.ghiam.cuocgoi.MainActivity").toString())
    File(root, "state.json").writeText(JSONObject().put("active", 14).toString())
    assertTrue(PluginManager.isInstalled(activity, "meridian_recorder"))
  }

  private fun open(): ToolsGroupFragment {
    val fragment = ToolsGroupFragment()
    activity.supportFragmentManager.beginTransaction()
      .replace(android.R.id.content, fragment).commitNow()
    return fragment
  }

  @Test fun recorderIsHiddenFromToolsAndSearchUntilInstalled() {
    val fragment = open()
    assertFalse(requireNotNull(fragment.findPreference<Preference>("pref_recorder_tool")).isVisible)
    assertFalse(TalkBackPreferenceFilter(activity).isSearchable("pref_recorder_tool"))
  }

  @Test fun installedRecorderOpensItsWorkspaceDirectlyFromTools() {
    installRecorder()
    val fragment = open()
    val row = requireNotNull(fragment.findPreference<Preference>("pref_recorder_tool"))
    assertTrue(row.isVisible)
    assertEquals("Ghi âm và quay video", row.title.toString())
    assertTrue(TalkBackPreferenceFilter(activity).isSearchable("pref_recorder_tool"))
    row.performClick()
    val intent = requireNotNull(shadowOf(activity).nextStartedActivity)
    assertEquals("vn.ghiam.cuocgoi.MainActivity", intent.component?.className)
    assertNull(intent.action)
  }

  @Test fun toolsRefreshesAfterRecorderIsInstalledOrRemovedWhileAway() {
    val fragment = open()
    val row = requireNotNull(fragment.findPreference<Preference>("pref_recorder_tool"))
    assertFalse(row.isVisible)
    controller.pause()
    installRecorder()
    controller.resume()
    assertTrue(row.isVisible)
    controller.pause()
    root.deleteRecursively()
    controller.resume()
    assertFalse(row.isVisible)
    assertFalse(TalkBackPreferenceFilter(activity).isSearchable("pref_recorder_tool"))
  }

  @Test fun removingRecorderBeforeActivationDoesNotLaunchAStaleComponent() {
    installRecorder()
    val fragment = open()
    val row = requireNotNull(fragment.findPreference<Preference>("pref_recorder_tool"))
    root.deleteRecursively()
    row.performClick()
    assertFalse(row.isVisible)
    assertNull(shadowOf(activity).nextStartedActivity)
  }
}
