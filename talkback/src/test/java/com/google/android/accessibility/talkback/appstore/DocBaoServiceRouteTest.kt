package com.google.android.accessibility.talkback.appstore

import android.app.ActivityManager
import android.app.Application
import android.app.Service
import android.content.ComponentName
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
class DocBaoServiceRouteTest {
  private lateinit var app: Application

  @Before
  fun setup() {
    app = RuntimeEnvironment.getApplication()
    TestDocBaoDelegate.received.clear()
    TestDocBaoDelegate.closed = 0
    Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
      ComponentName(app.packageName, "com.google.android.marvin.talkback.TalkBackService").flattenToString())
  }

  @Test
  fun privateNewsComponentRetainsSharedPidAndExactForegroundTypes() {
    val manager = app.packageManager
    val news = manager.getServiceInfo(ComponentName(app, DocBaoPlaybackService::class.java), 0)
    val radio = manager.getServiceInfo(ComponentName(app, PluginProxyService::class.java), 0)
    assertFalse(news.exported)
    assertEquals(radio.processName, news.processName)
    assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
      ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, news.foregroundServiceType)
  }

  @Test
  fun newsControlsDailyAndFootballUseTheSameNewComponentWithTheirOwnPayload() {
    for (action in listOf("PLAY", "TOGGLE", "BACK", "FORWARD", "PREV", "NEXT", "STOP", "EXIT")) {
      val command = requireNotNull(DocBaoServiceRoute.copy(app, legacy("news", "vn.docbao.$action")
        .setData(Uri.parse("content://sample/unneeded"))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .putExtra("other_data", "not required")))
      assertEquals(ComponentName(app, DocBaoPlaybackService::class.java), command.component)
      assertEquals("vn.docbao.$action", command.action)
      assertEquals(action == "PLAY", DocBaoServiceRoute.needsForeground(command))
      assertNull(command.data)
      assertFalse(command.hasExtra("other_data"))
      assertEquals(0, command.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val daily = requireNotNull(DocBaoServiceRoute.copy(app,
      legacy("daily", null).putExtra("vn.docbao.HOT_ONLY", true).putExtra("vn.docbao.AUDIO_ONLY", true)))
    assertTrue(DocBaoServiceRoute.needsForeground(daily))
    assertTrue(daily.getBooleanExtra("vn.docbao.HOT_ONLY", false))
    assertTrue(daily.getBooleanExtra("vn.docbao.AUDIO_ONLY", false))
    assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, DocBaoServiceRoute.foregroundType(daily))

    val football = requireNotNull(DocBaoServiceRoute.copy(app, legacy("football", null)
      .putExtra("id", "fixture").putExtra("selection", "selection-token").putExtra("date", "2026-12-16")))
    assertEquals("fixture", football.getStringExtra("id"))
    assertEquals("selection-token", football.getStringExtra("selection"))
    assertEquals("2026-12-16", football.getStringExtra("date"))
    assertTrue(DocBaoServiceRoute.needsForeground(football))
    assertFalse(DocBaoServiceRoute.needsForeground(requireNotNull(
      DocBaoServiceRoute.copy(app, legacy("football", "stop")))))
  }

  @Test
  fun wrongIdentityModuleActionOrComponentIsNotDelivered() {
    assertNull(DocBaoServiceRoute.copy(app, legacy("news", "vn.docbao.PLAY")
      .putExtra(PluginProxyService.EXTRA_PLUGIN_ID, RADIO)))
    assertNull(DocBaoServiceRoute.copy(app, legacy("news", "vn.docbao.PLAY")
      .putExtra(PluginProxyService.EXTRA_TARGET_CLASS, RADIO_CLASS)))
    assertNull(DocBaoServiceRoute.copy(app, legacy("news", "other.action")))
    assertNull(DocBaoServiceRoute.copy(app, legacy("other.module", "vn.docbao.PLAY")))
    assertNull(DocBaoServiceRoute.copy(app, legacy("news", "vn.docbao.PLAY")
      .setClassName("other.package", PluginProxyService::class.java.name)))
  }

  @Test
  fun legacyNewsStartDoesNotReplaceLiveRadioOrItsForegroundCard() {
    val radio = RadioDelegate()
    val control = Robolectric.buildService(PluginProxyService::class.java).create()
    val proxy = control.get()
    ReflectionHelpers.setField(proxy, "delegate", radio)
    ReflectionHelpers.setField(proxy, "activeId", RADIO)
    ReflectionHelpers.setField(proxy, "activeClass", RADIO_CLASS)
    val running = ActivityManager.RunningServiceInfo().apply {
      service = ComponentName(app, PluginProxyService::class.java)
      foreground = true
    }
    shadowOf(requireNotNull(proxy.getSystemService(ActivityManager::class.java))).setServices(listOf(running))
    try {
      proxy.onStartCommand(legacy("daily", null).putExtra("vn.docbao.HOT_ONLY", true), 0, 9)
      val state = shadowOf(proxy)
      val rerouted = requireNotNull(state.nextStartedService)
      assertEquals(ComponentName(app, DocBaoPlaybackService::class.java), rerouted.component)
      assertTrue(rerouted.getBooleanExtra("vn.docbao.HOT_ONLY", false))
      assertFalse(state.isForegroundStopped)
      assertFalse(state.isStoppedBySelf)
      assertSame(radio, ReflectionHelpers.getField<PluginServiceHost>(proxy, "delegate"))
      assertEquals(0, radio.closed)
      assertEquals(0, radio.commands)
    } finally {
      control.destroy()
    }
  }

  @Test
  fun scheduledBulletinAndArticleCommandsReachSingleNewsDelegateAndCloseAlone() {
    val control = Robolectric.buildService(FixtureService::class.java).create()
    val service = control.get()
    fun send(i: Intent, start: Int) {
      service.onStartCommand(requireNotNull(DocBaoServiceRoute.copy(app, i)), 0, start)
    }
    try {
      send(legacy("news", "vn.docbao.TOGGLE"), 1)
      assertTrue(TestDocBaoDelegate.received.isEmpty())
      send(legacy("daily", null), 2)
      send(legacy("news", "vn.docbao.PLAY"), 3)
      send(legacy("news", "vn.docbao.TOGGLE"), 4)
      send(legacy("football", "stop"), 5)
      assertEquals(listOf(null, "vn.docbao.PLAY", "vn.docbao.TOGGLE", "stop"),
        TestDocBaoDelegate.received)
      assertEquals(0, TestDocBaoDelegate.closed)
    } finally {
      control.destroy()
    }
    assertEquals(1, TestDocBaoDelegate.closed)
  }

  private fun legacy(module: String, action: String?): Intent = Intent(app, PluginProxyService::class.java)
    .setAction(action)
    .putExtra(PluginProxyService.EXTRA_PLUGIN_ID, DocBaoServiceRoute.ID)
    .putExtra(PluginProxyService.EXTRA_TARGET_CLASS, DocBaoServiceRoute.DELEGATE)
    .putExtra("docbao.service", module)

  class FixtureService : DocBaoPlaybackService() {
    override fun loadDelegate(): Class<*> = TestDocBaoDelegate::class.java
  }

  class TestDocBaoDelegate : PluginServiceHost {
    override fun onCreate(service: Service) {}
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
      received.add(intent?.action)
      return Service.START_NOT_STICKY
    }
    override fun onDestroy() { closed++ }
    companion object {
      val received = mutableListOf<String?>()
      var closed = 0
    }
  }

  class RadioDelegate : PluginServiceHost {
    var closed = 0
    var commands = 0
    override fun onCreate(service: Service) {}
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
      commands++
      return Service.START_NOT_STICKY
    }
    override fun onDestroy() { closed++ }
  }

  companion object {
    private const val RADIO = "meridian_radio"
    private const val RADIO_CLASS = "com.apk.radio.RadioService"
  }
}
