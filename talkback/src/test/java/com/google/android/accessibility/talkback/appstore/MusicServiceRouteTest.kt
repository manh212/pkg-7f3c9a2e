package com.google.android.accessibility.talkback.appstore

import android.app.ActivityManager
import android.app.Application
import android.app.Service
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.provider.Settings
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
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MusicServiceRouteTest {
  private lateinit var app: Application

  @Before
  fun enableReader() {
    app = RuntimeEnvironment.getApplication()
    Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
      ComponentName(app.packageName, READER).flattenToString())
  }

  @Test
  fun manifestKeepsMusicPrivateInSameProcessAndOnlyAllowsMediaForeground() {
    val manager = app.packageManager
    val music = manager.getServiceInfo(ComponentName(app, MusicPlaybackService::class.java), 0)
    val generic = manager.getServiceInfo(ComponentName(app, PluginProxyService::class.java), 0)
    val reader = manager.getServiceInfo(ComponentName(app.packageName, READER), 0)

    assertFalse(music.exported)
    assertEquals(generic.processName, music.processName)
    assertEquals(reader.processName, music.processName)
    assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, music.foregroundServiceType)
  }

  @Test
  fun oldMusicMpkCanEnsureTheDedicatedServiceOnNewHost() {
    val context = CapturingContext(app)
    assertTrue(PluginHostBridge.startProxyService(context, ID, CLASS, null, false))
    assertEquals(ComponentName(app, MusicPlaybackService::class.java), context.started?.component)
    assertNull(context.started?.action)
    assertNull(context.foreground)
  }

  @Test
  fun otherPluginsStillStartTheSharedComponent() {
    val context = CapturingContext(app)
    assertTrue(PluginHostBridge.startProxyService(context, FILE_ID, FILE_CLASS, null, false))
    assertEquals(ComponentName(app, PluginProxyService::class.java), context.started?.component)
    assertEquals(FILE_CLASS, context.started?.getStringExtra(PluginProxyService.EXTRA_TARGET_CLASS))
  }

  @Test
  fun legacyMusicCommandsPreserveOnlyKnownTransportFields() {
    for (command in listOf(null, "TOGGLE", "NEXT", "PREV", "STOP", "SEEK")) {
      val action = command?.let { PREFIX + it }
      val old = legacy(action)
        .setData(Uri.parse("content://example/other"))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .putExtra("other_payload", "not part of the transport contract")
      old.clipData = ClipData.newPlainText("Test", "Do not forward")
      if (command == "SEEK") old.putExtra("seek_ms", 12_345L)
      if (command == "TOGGLE") old.putExtra(FOREGROUND, true)

      assertTrue(MusicServiceRoute.claimsMusic(old))
      val destination = requireNotNull(MusicServiceRoute.copyToMusic(app, old))
      assertEquals(ComponentName(app, MusicPlaybackService::class.java), destination.component)
      assertEquals(action, destination.action)
      assertNull(destination.data)
      assertNull(destination.clipData)
      assertEquals(0, destination.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
      assertFalse(destination.hasExtra("other_payload"))
      if (command == "SEEK") assertEquals(12_345L, destination.getLongExtra("seek_ms", -1L))
      if (command == "TOGGLE") assertTrue(destination.getBooleanExtra(FOREGROUND, false))
    }
    assertNull(MusicServiceRoute.copyToMusic(app, legacy("${PREFIX}UNKNOWN")))
  }

  @Test
  fun mismatchedPluginAndClassCannotRouteIntoMusic() {
    val intent = legacy("${PREFIX}TOGGLE")
      .putExtra(PluginProxyService.EXTRA_TARGET_CLASS, FILE_CLASS)
    val wrongId = legacy("${PREFIX}TOGGLE").putExtra(PluginProxyService.EXTRA_PLUGIN_ID, FILE_ID)

    assertNull(MusicServiceRoute.copyToMusic(app, intent))
    assertNull(MusicServiceRoute.copyToMusic(app, wrongId))
    assertNull(MusicServiceRoute.copyToMusic(app, Intent()))
  }

  @Test
  fun oldLyricsSeekUsesMusicWithoutDestroyingTheRunningFileManagerDelegate() {
    val controller = Robolectric.buildService(PluginProxyService::class.java).create()
    val proxy = controller.get()
    val copy = FileCopyDelegate()
    ReflectionHelpers.setField(proxy, "delegate", copy)
    ReflectionHelpers.setField(proxy, "activeId", FILE_ID)
    ReflectionHelpers.setField(proxy, "activeClass", FILE_CLASS)
    try {
      proxy.onStartCommand(legacy("${PREFIX}SEEK").putExtra("seek_ms", 23_450L), 0, 1)

      val redirected = requireNotNull(shadowOf(proxy).nextStartedService)
      assertEquals(ComponentName(app, MusicPlaybackService::class.java), redirected.component)
      assertEquals("${PREFIX}SEEK", redirected.action)
      assertEquals(23_450L, redirected.getLongExtra("seek_ms", -1L))
      assertFalse(redirected.getBooleanExtra(FOREGROUND, false))
      assertEquals(0, copy.destroyed)
      assertEquals(0, copy.commands)
      assertSame(copy, ReflectionHelpers.getField<PluginServiceHost>(proxy, "delegate"))

      proxy.onStartCommand(
        Intent(app, PluginProxyService::class.java)
          .putExtra(PluginProxyService.EXTRA_PLUGIN_ID, FILE_ID)
          .putExtra(PluginProxyService.EXTRA_TARGET_CLASS, FILE_CLASS), 0, 2)
      assertEquals(1, copy.commands)
      assertEquals(0, copy.destroyed)
    } finally {
      controller.destroy()
    }
  }

  @Test
  fun oldForegroundCommandDoesNotReplaceAFileManagerForegroundNotification() {
    val controller = Robolectric.buildService(PluginProxyService::class.java).create()
    val proxy = controller.get()
    val copy = FileCopyDelegate()
    ReflectionHelpers.setField(proxy, "delegate", copy)
    ReflectionHelpers.setField(proxy, "activeId", FILE_ID)
    ReflectionHelpers.setField(proxy, "activeClass", FILE_CLASS)
    val running = ActivityManager.RunningServiceInfo().apply {
      service = ComponentName(app, PluginProxyService::class.java)
      foreground = true
    }
    shadowOf(requireNotNull(proxy.getSystemService(ActivityManager::class.java))).setServices(listOf(running))
    val serviceState = shadowOf(proxy)
    val originalNotification = serviceState.lastForegroundNotificationId
    try {
      proxy.onStartCommand(legacy("${PREFIX}NEXT").putExtra(FOREGROUND, true), 0, 45)

      val redirected = requireNotNull(serviceState.nextStartedService)
      assertEquals(ComponentName(app, MusicPlaybackService::class.java), redirected.component)
      assertTrue(redirected.getBooleanExtra(FOREGROUND, false))
      assertEquals(originalNotification, serviceState.lastForegroundNotificationId)
      assertFalse(serviceState.isForegroundStopped)
      assertFalse(serviceState.isStoppedBySelf)
      assertEquals(0, copy.destroyed)
    } finally {
      controller.destroy()
    }
  }

  @Test
  fun oldForegroundCommandWhenReaderOffSatisfiesRelayDeadlineThenStopsWithoutPlaying() {
    Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
    val controller = Robolectric.buildService(PluginProxyService::class.java).create()
    val proxy = controller.get()
    val serviceState = shadowOf(proxy)
    try {
      proxy.onStartCommand(legacy("${PREFIX}TOGGLE").putExtra(FOREGROUND, true), 0, 46)

      assertNull(serviceState.nextStartedService)
      assertEquals(MusicForegroundStart.LEGACY_RELAY_ID, serviceState.lastForegroundNotificationId)
      assertTrue(serviceState.isForegroundStopped)
      assertTrue(serviceState.isStoppedBySelf)
      assertEquals(46, serviceState.stopSelfId)
    } finally {
      controller.destroy()
    }
  }

  @Test
  fun separateServiceOwnsOnePlaybackDelegateWhileFileCopyStartsAndStops() {
    TestMusicDelegate.created = 0
    TestMusicDelegate.destroyed = 0
    TestMusicDelegate.commands.clear()
    val player = Robolectric.buildService(TestMusicService::class.java).create()
    val generic = Robolectric.buildService(PluginProxyService::class.java).create()
    val files = FileCopyDelegate()
    ReflectionHelpers.setField(generic.get(), "delegate", files)
    ReflectionHelpers.setField(generic.get(), "activeId", FILE_ID)
    ReflectionHelpers.setField(generic.get(), "activeClass", FILE_CLASS)
    try {
      player.get().onStartCommand(MusicServiceRoute.serviceIntent(app, null), 0, 1)
      player.get().onStartCommand(MusicServiceRoute.serviceIntent(app, "${PREFIX}TOGGLE"), 0, 2)
      val copyIntent = Intent(app, PluginProxyService::class.java)
        .putExtra(PluginProxyService.EXTRA_PLUGIN_ID, FILE_ID)
        .putExtra(PluginProxyService.EXTRA_TARGET_CLASS, FILE_CLASS)
      generic.get().onStartCommand(copyIntent, 0, 3)
      generic.destroy()
      player.get().onStartCommand(MusicServiceRoute.serviceIntent(app, "${PREFIX}NEXT"), 0, 4)

      assertEquals(1, files.commands)
      assertEquals(1, files.destroyed)
      assertEquals(1, TestMusicDelegate.created)
      assertEquals(0, TestMusicDelegate.destroyed)
      assertEquals(listOf(null, "${PREFIX}TOGGLE", "${PREFIX}NEXT"), TestMusicDelegate.commands)
    } finally {
      player.destroy()
    }
    assertEquals(1, TestMusicDelegate.destroyed)
  }

  @Test
  fun userResumeUsesTheDedicatedForegroundServiceAfterAnMpkReplacement() {
    TestMusicDelegate.created = 0
    TestMusicDelegate.destroyed = 0
    TestMusicDelegate.commands.clear()
    val controller = Robolectric.buildService(TestMusicService::class.java).create()
    val player = controller.get()
    try {
      player.onStartCommand(MusicServiceRoute.serviceIntent(app, null), 0, 1)
      player.selected = ReplacementMusicDelegate::class.java
      player.onStartCommand(
        MusicServiceRoute.serviceIntent(app, "${PREFIX}TOGGLE").putExtra(FOREGROUND, true), 0, 2)
      player.onStartCommand(MusicServiceRoute.serviceIntent(app, "${PREFIX}STOP"), 0, 3)

      assertEquals(MusicForegroundStart.MUSIC_NOTIFICATION_ID, shadowOf(player).lastForegroundNotificationId)
      assertEquals(2, TestMusicDelegate.created)
      assertEquals(1, TestMusicDelegate.destroyed)
      assertEquals(listOf(null, "${PREFIX}TOGGLE", "${PREFIX}STOP"), TestMusicDelegate.commands)
    } finally {
      controller.destroy()
    }
    assertEquals(2, TestMusicDelegate.destroyed)
  }

  class TestMusicService : MusicPlaybackService() {
    var selected: Class<*> = TestMusicDelegate::class.java

    override fun loadDelegateClass(): Class<*> = selected
  }

  class ReplacementMusicDelegate : TestMusicDelegate()

  open class TestMusicDelegate : PluginServiceHost {
    override fun onCreate(host: Service) { created++ }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
      commands.add(intent?.action)
      return Service.START_NOT_STICKY
    }
    override fun onDestroy() { destroyed++ }

    companion object {
      var created = 0
      var destroyed = 0
      val commands = mutableListOf<String?>()
    }
  }

  private fun legacy(action: String?): Intent =
    Intent(app, PluginProxyService::class.java).setAction(action)
      .putExtra(PluginProxyService.EXTRA_PLUGIN_ID, ID)
      .putExtra(PluginProxyService.EXTRA_TARGET_CLASS, CLASS)

  private class CapturingContext(base: Context) : ContextWrapper(base) {
    var started: Intent? = null
    var foreground: Intent? = null

    override fun startService(intent: Intent): ComponentName? {
      started = Intent(intent)
      return intent.component
    }

    override fun startForegroundService(intent: Intent): ComponentName? {
      foreground = Intent(intent)
      return intent.component
    }
  }

  private class FileCopyDelegate : PluginServiceHost {
    var commands = 0
    var destroyed = 0
    override fun onCreate(host: Service) = Unit
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
      commands++
      return Service.START_NOT_STICKY
    }
    override fun onDestroy() { destroyed++ }
  }

  companion object {
    private const val ID = "meridian_music"
    private const val CLASS = "com.ngocnhi.meridianmusic.MusicService"
    private const val PREFIX = "com.ngocnhi.meridianmusic."
    private const val FOREGROUND = "meridian.music.foreground"
    private const val FILE_ID = "meridian_file_manager"
    private const val FILE_CLASS = "com.lephuong.filemanager.FileManagerServiceHost"
    private const val READER = "com.google.android.marvin.talkback.TalkBackService"
  }
}
