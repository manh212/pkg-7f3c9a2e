package com.google.android.accessibility.talkback.appstore

import android.app.Application
import android.content.Context
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.accessibility.talkback.R
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class LauncherPendingUpdateActivityTest {
  @Test
  fun coldHomeWaitsForItsSelectedUpdateWithoutLoadingTheOldDex() {
    val context: Context = RuntimeEnvironment.getApplication()
    val root = File(context.noBackupFilesDir, "meridian-plugins/meridian_launcher")
    root.deleteRecursively()
    val slot = File(root, "v4").apply { mkdirs() }
    File(slot, "manifest.json").writeText(JSONObject()
      .put("schema", 1).put("id", "meridian_launcher").put("versionCode", 4)
      .put("type", "app").put("minHostApi", 17).put("dexSha256", "b".repeat(64))
      .put("entryClass", MeridianLauncherIntegration.ENTRY_CLASS).toString())
    File(slot, "classes.dex").writeBytes(byteArrayOf(1))
    File(root, "state.json").writeText("{\"active\":4}")
    PendingPluginUpdates.remember(context, listOf(KeyboardCatalog.PluginRelease(
      "meridian_launcher", "app", null, 5, "1.0.5", PluginManager.HOST_API_VERSION,
      "meridian_launcher-5.mpk", 200000, "a".repeat(64))))

    Settings.Secure.putString(
      context.contentResolver,
      Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
      "${context.packageName}/com.google.android.marvin.talkback.TalkBackService",
    )
    val controller = Robolectric.buildActivity(MeridianLauncherActivity::class.java).create().start().resume()
    try {
      val activity = controller.get()
      assertFalse(activity.isFinishing)
      val content = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
      val layout = content.getChildAt(0) as LinearLayout
      assertEquals(activity.getString(R.string.plugin_update_launcher_pending), (layout.getChildAt(0) as TextView).text)
      assertEquals(activity.getString(R.string.title_pref_updates), (layout.getChildAt(1) as Button).text)
    } finally {
      controller.pause().stop().destroy()
      Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
      PendingPluginUpdates.cancel(context, "meridian_launcher")
      root.deleteRecursively()
    }
  }
}
