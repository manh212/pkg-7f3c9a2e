package com.google.android.accessibility.talkback.appstore

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PendingPluginUpdatesTest {
  private lateinit var context: Context

  @Before
  fun prepare() {
    context = RuntimeEnvironment.getApplication()
    File(context.noBackupFilesDir, "meridian-plugins/meridian_launcher").deleteRecursively()
    context.createDeviceProtectedStorageContext()
      .getSharedPreferences("pending_host_plugin_updates", Context.MODE_PRIVATE).edit().clear().commit()
  }

  @Test
  fun retainsExactSelectedPackageAcrossHostChanges() {
    val release = release(api = PluginManager.HOST_API_VERSION + 1)
    PendingPluginUpdates.remember(context, listOf(release))

    assertTrue(PendingPluginUpdates.ready(context).isEmpty())
    assertFalse(PendingPluginUpdates.isAwaiting(context, release.id))
    assertEquals(listOf(release), PendingPluginUpdates.ready(context, release.minHostApi))
    val stored = context.createDeviceProtectedStorageContext()
      .getSharedPreferences("pending_host_plugin_updates", Context.MODE_PRIVATE).getString("packages", "")!!
    val recovered = PendingPluginUpdates.decode(stored).getValue(release.id)
    assertEquals(release, recovered)
    assertEquals(release, PendingPluginUpdates.decode(PendingPluginUpdates.encode(listOf(recovered)))[release.id])
  }

  @Test
  fun blocksTheOldPackageOnlyWhenTheSelectedUpdateCanBeInstalled() {
    val release = release()
    PendingPluginUpdates.remember(context, listOf(release))

    assertEquals(listOf(release), PendingPluginUpdates.ready(context))
    assertTrue(PendingPluginUpdates.isAwaiting(context, release.id))
    assertFalse(PendingPluginUpdates.isAwaiting(context, "unrelated_plugin"))
    PendingPluginUpdates.completed(context, release.id, release.revision)
    assertFalse(PendingPluginUpdates.isAwaiting(context, release.id))
    assertTrue(PendingPluginUpdates.ready(context).isEmpty())
  }

  @Test
  fun anOlderCompletionCannotDiscardANewerSelectedUpdate() {
    val latest = release().copy(revision = 6, fileName = "meridian_launcher-6.mpk")
    PendingPluginUpdates.remember(context, listOf(latest))
    PendingPluginUpdates.remember(context, listOf(release()))
    PendingPluginUpdates.completed(context, latest.id, 5)

    assertEquals(listOf(latest), PendingPluginUpdates.ready(context))
    PendingPluginUpdates.cancel(context, latest.id)
    assertTrue(PendingPluginUpdates.ready(context).isEmpty())
  }

  @Test
  fun selectedReplacementPreservesTheOldSlotButPreventsLoadingIt() {
    val root = File(context.noBackupFilesDir, "meridian-plugins/meridian_launcher")
    val slot = File(root, "v4").apply { mkdirs() }
    File(slot, "manifest.json").writeText(JSONObject()
      .put("schema", 1).put("id", "meridian_launcher").put("versionCode", 4)
      .put("type", "app").put("minHostApi", 17).put("dexSha256", "b".repeat(64))
      .put("entryClass", MeridianLauncherIntegration.ENTRY_CLASS).toString())
    File(slot, "classes.dex").writeBytes(byteArrayOf(1))
    File(root, "state.json").writeText("{\"active\":4}")
    PendingPluginUpdates.remember(context, listOf(release()))

    assertEquals(4, PluginManager.installedVersion(context, "meridian_launcher"))
    assertTrue(PluginManager.isInstalled(context, "meridian_launcher"))
    assertNull(PluginManager.classLoaderFor(context, "meridian_launcher"))
    assertTrue(File(slot, "classes.dex").isFile)
  }

  private fun release(api: Int = PluginManager.HOST_API_VERSION) = KeyboardCatalog.PluginRelease(
    id = "meridian_launcher", type = PluginManager.TYPE_APP, module = null,
    revision = 5, versionName = "1.0.5", minHostApi = api,
    fileName = "meridian_launcher-5.mpk", bytes = 200000, sha256 = "a".repeat(64),
    name = "Meridian Launcher",
  )
}
