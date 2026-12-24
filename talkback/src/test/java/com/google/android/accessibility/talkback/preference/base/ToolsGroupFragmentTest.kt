package com.google.android.accessibility.talkback.preference.base

import android.content.Intent
import androidx.fragment.app.FragmentActivity
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.CasioAppActivity
import com.google.android.accessibility.talkback.appstore.MeridianSmsActivity
import com.google.android.accessibility.talkback.appstore.PluginAppActivity
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.appstore.PluginProxyActivity
import com.google.android.accessibility.talkback.appstore.PluginTaskActivities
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
  private data class Tool(val id: String, val key: String, val title: String)
  private val tools = listOf(
    Tool("meridian_phone", "pref_phone_tool", "Điện thoại Meridian"),
    Tool("meridian_recorder", "pref_recorder_tool", "Ghi âm và quay video"),
    Tool("casio_calculator", "pref_calculator_tool", "Máy tính"),
    Tool("meridian_file_manager", "pref_file_manager_tool", "Quản lý tệp"),
    Tool("meridian_sms", "pref_sms_tool", "Tin nhắn Meridian"),
    Tool("meridian_radio", "pref_radio_tool", "Radio Meridian"),
  )

  @Before fun setUp() {
    controller = Robolectric.buildActivity(FragmentActivity::class.java)
    activity = controller.get()
    activity.setTheme(R.style.TalkBackSettings)
    FormFactorUtils.initialize(activity)
    tools.forEach { root(it).deleteRecursively() }
    controller.setup()
  }

  @After fun tearDown() {
    controller.pause().stop().destroy()
    tools.forEach { root(it).deleteRecursively() }
  }

  private fun root(tool: Tool): File = File(
    if (tool.id in setOf("meridian_phone", "meridian_recorder")) activity.noBackupFilesDir else activity.filesDir,
    "meridian-plugins/${tool.id}",
  )

  private fun install(tool: Tool) {
    val root = root(tool)
    val version = File(root, "v14").apply { mkdirs() }
    File(version, "classes.dex").writeBytes(byteArrayOf(0))
    File(version, "manifest.json").writeText(JSONObject()
      .put("schema", 1).put("id", tool.id).put("type", "app")
      .put("versionCode", 14).put("minHostApi", if (tool.id == "meridian_sms") 20 else 15)
      .put("dex", "classes.dex").put("dexSha256", "0".repeat(64))
      .put("entryClass", when (tool.id) {
        "meridian_phone" -> "com.khiemthi.dienthoai.MainActivity"
        "meridian_recorder" -> "vn.ghiam.cuocgoi.MainActivity"
        "meridian_radio" -> "com.apk.radio.RadioPlugin"
        "meridian_file_manager" -> "com.lephuong.filemanager.FileManagerPlugin"
        "meridian_sms" -> "com.ngocnhi.tinnhan.MeridianSmsPlugin"
        else -> "test.Calculator"
      })
      .toString())
    File(root, "state.json").writeText(JSONObject().put("active", 14).toString())
    assertTrue(PluginManager.isInstalled(activity, tool.id))
  }

  private fun open(): ToolsGroupFragment {
    val fragment = ToolsGroupFragment()
    activity.supportFragmentManager.beginTransaction()
      .replace(android.R.id.content, fragment).commitNow()
    return fragment
  }

  @Test fun declaredToolsRefreshIndependentlyAndKnownAppsRemainVisible() {
    val extra = Tool("sample_app", "pref_store_app_sample_app", "Ví dụ")
    val legacy = tools.first { it.id == "meridian_sms" }
    val fragment = open()
    fun configure(tool: Tool, type: String, home: Boolean, inTools: Boolean) {
      val file = File(root(tool), "v14/manifest.json")
      file.writeText(JSONObject(file.readText()).put("type", type).put("name", tool.title)
        .put("showOnHome", home).put("showInTools", inTools).toString())
    }
    try {
      controller.pause()
      install(extra)
      install(legacy)
      assertTrue(PluginManager.launcherApps(activity).containsKey(legacy.id))
      assertFalse(PluginManager.launcherApps(activity).containsKey(extra.id))
      configure(extra, "app", false, true)
      configure(legacy, "app", true, false)
      controller.resume()
      val row = requireNotNull(fragment.findPreference<Preference>(extra.key))
      assertEquals(extra.title, row.title)
      assertTrue(TalkBackPreferenceFilter(activity).isSearchable(extra.key))
      assertTrue(requireNotNull(fragment.findPreference<Preference>(legacy.key)).isVisible)
      assertTrue(TalkBackPreferenceFilter(activity).isSearchable(legacy.key))
      assertFalse(PluginManager.launcherApps(activity).containsKey(extra.id))
      row.performClick()
      assertEquals(extra.id, requireNotNull(shadowOf(activity).nextStartedActivity).getStringExtra(PluginAppActivity.EXTRA_PLUGIN_ID))
      controller.pause()
      configure(extra, "app", true, false)
      controller.resume()
      assertNull(fragment.findPreference<Preference>(extra.key))
      assertEquals(extra.title, PluginManager.launcherApps(activity)[extra.id])
      controller.pause()
      configure(extra, "feature", true, true)
      controller.resume()
      assertNull(fragment.findPreference<Preference>(extra.key))
      assertFalse(PluginManager.launcherApps(activity).containsKey(extra.id))
    } finally {
      root(extra).deleteRecursively()
    }
  }

  @Test fun missingToolsAreHiddenFromToolsAndSettingsSearch() {
    val fragment = open()
    tools.forEach { tool ->
      assertFalse(requireNotNull(fragment.findPreference<Preference>(tool.key)).isVisible)
      assertFalse(TalkBackPreferenceFilter(activity).isSearchable(tool.key))
    }
  }

  @Test fun installedToolsOpenTheirOwnWorkspace() {
    tools.forEach(::install)
    val fragment = open()
    tools.forEach { tool ->
      val row = requireNotNull(fragment.findPreference<Preference>(tool.key))
      assertTrue(row.isVisible)
      assertEquals(tool.title, row.title.toString())
      assertTrue(TalkBackPreferenceFilter(activity).isSearchable(tool.key))
      row.performClick()
      val intent = requireNotNull(shadowOf(activity).nextStartedActivity)
      assertEquals(
        when (tool.id) {
          "meridian_phone" -> "com.khiemthi.dienthoai.MainActivity"
          "meridian_recorder" -> "vn.ghiam.cuocgoi.MainActivity"
          "meridian_sms" -> MeridianSmsActivity::class.java.name
          "meridian_radio" -> PluginTaskActivities.Radio::class.java.name
          "casio_calculator" -> CasioAppActivity::class.java.name
          else -> PluginAppActivity::class.java.name
        },
        intent.component?.className,
      )
      if (tool.id == "meridian_radio") {
        assertEquals(tool.id, intent.getStringExtra(PluginProxyActivity.EXTRA_PLUGIN_ID))
        assertEquals(Intent.ACTION_MAIN, intent.action)
      } else {
        if (tool.id !in setOf("meridian_phone", "meridian_recorder")) {
          assertEquals(tool.id, intent.getStringExtra(PluginAppActivity.EXTRA_PLUGIN_ID))
        }
        assertNull(intent.action)
      }
    }
  }

  @Test fun installationAndRemovalRefreshEachToolIndependently() {
    val fragment = open()
    tools.forEach { tool ->
      val row = requireNotNull(fragment.findPreference<Preference>(tool.key))
      assertFalse(row.isVisible)
      controller.pause()
      install(tool)
      controller.resume()
      assertTrue(row.isVisible)
      tools.filter { it != tool }.forEach { other ->
        assertFalse(requireNotNull(fragment.findPreference<Preference>(other.key)).isVisible)
      }
      controller.pause()
      root(tool).deleteRecursively()
      controller.resume()
      assertFalse(row.isVisible)
      assertFalse(TalkBackPreferenceFilter(activity).isSearchable(tool.key))
    }
  }

  @Test fun removingToolsBeforeActivationDoesNotOpenStaleComponents() {
    tools.forEach(::install)
    val fragment = open()
    tools.forEach { tool ->
      val row = requireNotNull(fragment.findPreference<Preference>(tool.key))
      root(tool).deleteRecursively()
      row.performClick()
      assertFalse(row.isVisible)
      assertNull(shadowOf(activity).nextStartedActivity)
    }
  }
}
