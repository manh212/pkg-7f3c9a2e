package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.provider.Settings
import android.view.View
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CasioPackageTest {
  private val app: Application get() = RuntimeEnvironment.getApplication()
  private val root: File get() = File(app.filesDir, "meridian-plugins/${CasioPackage.ID}")

  @Before fun setup() {
    root.deleteRecursively()
    Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
      ComponentName(app.packageName, "com.google.android.marvin.talkback.TalkBackService").flattenToString())
  }

  @After fun cleanup() {
    root.deleteRecursively()
  }

  @Test fun storeAndLauncherUsePrivateIndependentRecentTaskAndProcess() {
    val rootIntent = PluginAppActivity.createIntent(app, CasioPackage.ID)
    val casio = app.packageManager.getActivityInfo(requireNotNull(rootIntent.component), 0)
    val generic = app.packageManager.getActivityInfo(ComponentName(app, PluginAppActivity::class.java), 0)
    val provider = app.packageManager.resolveContentProvider("${app.packageName}.main_process_bootstrap", 0)!!
    assertEquals(rootIntent.component, PluginManager.launcherIntent(app, CasioPackage.ID).component)
    assertEquals(CasioAppActivity::class.java.name, casio.name)
    assertEquals("${app.packageName}:meridian_casio", casio.processName)
    assertEquals(app.packageName, provider.processName)
    assertTrue(provider.directBootAware)
    assertFalse(provider.exported)
    assertNotEquals(generic.taskAffinity, casio.taskAffinity)
    assertFalse(casio.exported)
    assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, casio.launchMode)
    assertEquals(0, casio.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS)
    assertTrue(rootIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
  }

  @Test fun dedicatedRootRejectsWrongIdentityAndReaderOff() {
    installFixture(1, byteArrayOf(1, 2, 3))
    val wrong = PluginAppActivity.createIntent(app, CasioPackage.ID)
      .putExtra(PluginAppActivity.EXTRA_PLUGIN_ID, "meridian_file_manager")
    val rejected = Robolectric.buildActivity(CasioAppActivity::class.java, wrong).setup().get()
    assertTrue(rejected.isFinishing)
    assertFalse(rejected.acceptsPlugin("meridian_file_manager"))
    assertTrue(rejected.acceptsPlugin(CasioPackage.ID))

    Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
    val disabled = Robolectric.buildActivity(CasioAppActivity::class.java,
      PluginAppActivity.createIntent(app, CasioPackage.ID)).setup().get()
    assertTrue(disabled.isFinishing)
  }

  @Test fun dedicatedRootKeepsBackDelegationToTheOpenScreen() {
    val controller = Robolectric.buildActivity(CasioAppActivity::class.java,
      PluginAppActivity.createIntent(app, CasioPackage.ID))
    val activity = controller.get()
    var calls = 0
    ReflectionHelpers.setField(activity, "appHost", object : PluginAppHost {
      override fun onCreateView(host: Activity, state: Bundle?): View = View(host)
      override fun onBackPressed(): Boolean {
        calls++
        return true
      }
    })
    activity.onBackPressed()
    assertEquals(1, calls)
    assertFalse(activity.isFinishing)
  }

  @Test fun aChangedOrDamagedDexDoesNotRewriteTheActiveSlotOrRollbackFromSecondaryProcess() {
    val bytes = byteArrayOf(1, 2, 3)
    val first = installFixture(1, bytes)
    assertArrayEquals(bytes, CasioPackage.verifiedBytes(first, PluginManager.sha256(first)))
    val oldRevision = requireNotNull(CasioPackage.revision(app))
    val second = installFixture(2, byteArrayOf(4, 5, 6))
    val current = requireNotNull(CasioPackage.revision(app))
    assertNotEquals(oldRevision, current)
    assertNull(CasioPackage.load(app, oldRevision))

    val state = File(root, "state.json")
    val before = state.readBytes()
    second.writeBytes(byteArrayOf(4, 5, 7))
    assertNull(CasioPackage.load(app, current))
    assertNull(CasioPackage.verifiedBytes(second, current.sha256))
    assertArrayEquals(before, state.readBytes())
    assertEquals(current, CasioPackage.revision(app))
    assertTrue(first.exists())

    val reinstalled = installFixture(2, byteArrayOf(8, 9, 10))
    assertNotEquals(current, CasioPackage.revision(app))
    assertNull(CasioPackage.load(app, current))
    assertEquals(2, CasioPackage.revision(app)?.code)
    File(reinstalled.parentFile, "classes2.dex").writeBytes(byteArrayOf(1))
    assertNull(CasioPackage.revision(app))

    state.delete()
    assertNull(CasioPackage.revision(app))
    assertFalse(state.exists())
  }

  private fun installFixture(version: Int, bytes: ByteArray): File {
    val dir = File(root, "v$version").apply { mkdirs() }
    val dex = File(dir, "classes.dex").apply { writeBytes(bytes) }
    File(dir, "manifest.json").writeText(JSONObject()
      .put("schema", 1).put("id", CasioPackage.ID).put("type", PluginManager.TYPE_APP)
      .put("name", "Máy tính Casio").put("versionCode", version).put("versionName", "1.0.$version")
      .put("minHostApi", 17).put("entryClass", "vn.sosang.calculator.CasioPluginApp")
      .put("dex", "classes.dex").put("dexSha256", PluginManager.sha256(dex)).toString())
    File(root, "state.json").writeText(JSONObject()
      .put("active", version).put("previous", version - 1).put("bootFailures", 0).toString())
    return dex
  }
}
