package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import java.util.function.Consumer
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PluginTaskRouterTest {
  private lateinit var app: Application

  @Before
  fun enableReader() {
    TestDelegate.instances.clear()
    app = RuntimeEnvironment.getApplication()
    Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
      ComponentName(app.packageName, "com.google.android.marvin.talkback.TalkBackService").flattenToString())
  }

  @Test
  fun storeAndLauncherOpenFourDifferentPrivateRecentTasks() {
    val apps = mapOf(
      "meridian_music" to PluginTaskActivities.Music::class.java,
      "meridian_docbao" to PluginTaskActivities.News::class.java,
      "meridian_radio" to PluginTaskActivities.Radio::class.java,
      "meridian_lyrics" to PluginTaskActivities.Lyrics::class.java,
    )
    val affinities = mutableSetOf<String>()
    for ((pluginId, expected) in apps) {
      val store = PluginAppActivity.createIntent(app, pluginId)
      val launcher = PluginManager.launcherIntent(app, pluginId)
      val component = ComponentName(app, expected)
      assertEquals(component, store.component)
      assertEquals(component, launcher.component)
      assertTrue(PluginTaskRouter.isPlainReopen(store))
      assertTrue(store.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
      assertTrue(store.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
      val activity = app.packageManager.getActivityInfo(component, 0)
      assertFalse(activity.exported)
      assertEquals(0, activity.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS)
      assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, activity.launchMode)
      assertTrue(affinities.add(requireNotNull(activity.taskAffinity)))
    }
    assertEquals(PluginAppActivity::class.java.name,
      PluginAppActivity.createIntent(app, "meridian_file_manager").component?.className)
  }

  @Test
  fun legacyRoutesPreserveAudioGrantsAndArticleDestinations() {
    val song = Uri.parse("content://music.test/audio")
    val legacyMusic = legacy(MUSIC, MUSIC_CLASS)
      .setDataAndType(song, "audio/mp3")
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_CLEAR_TASK
        or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
      .putExtra("music.open_path", song.toString())
    legacyMusic.clipData = ClipData.newUri(app.contentResolver, "Audio", song)
    val music = requireNotNull(PluginTaskRouter.routeProxy(app, legacyMusic))
    assertEquals(PluginTaskActivities.Music::class.java.name, music.component?.className)
    assertEquals(song, music.data)
    assertEquals(song, music.clipData?.getItemAt(0)?.uri)
    assertEquals("audio/mp3", music.type)
    assertEquals(song.toString(), music.getStringExtra("music.open_path"))
    assertTrue(music.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    assertEquals(0, music.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK
        or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
    assertEquals(PluginProxyActivity::class.java.name, legacyMusic.component?.className)

    val url = "https://example.com/news"
    val article = legacy(NEWS, NEWS_CLASS)
      .putExtra("docbao.screen", "com.audiobook.blind.DocBaoActivity")
      .putExtra("docbao.shared_url", url)
    val news = requireNotNull(PluginTaskRouter.routeProxy(app, article))
    assertEquals(PluginTaskActivities.News::class.java.name, news.component?.className)
    assertEquals(url, news.getStringExtra("docbao.shared_url"))
    assertFalse(PluginTaskRouter.isPlainReopen(news))
    assertEquals(PluginTaskActivities.Radio::class.java.name,
      PluginTaskRouter.routeProxy(app, legacy("meridian_radio", "com.apk.radio.RadioActivityDelegate"))
        ?.component?.className)
    assertEquals(PluginTaskActivities.Lyrics::class.java.name,
      PluginTaskRouter.routeProxy(app, legacy("meridian_lyrics", "com.loibaihat.LyricsPlugin\$Screen"))
        ?.component?.className)
  }

  @Test
  fun rejectsMismatchedIdsAndDoesNotRetaskOtherPlugins() {
    assertNull(PluginTaskRouter.routeProxy(app, legacy(MUSIC, NEWS_CLASS)))
    assertNull(PluginTaskRouter.routeProxy(app, legacy("meridian_file_manager", NEWS_CLASS)))
    assertFalse(PluginTaskRouter.owns(MUSIC, legacy(NEWS, NEWS_CLASS)))
    assertNull(PluginTaskRouter.routeProxy(app, legacy(MUSIC, MUSIC_CLASS)
      .setClassName("other.package", PluginProxyActivity::class.java.name)))
  }

  @Test
  fun oldProxyDoesNotSendASecondAppIntentToTheAlreadyMountedDelegate() {
    val first = legacy("fixture", TestDelegate::class.java.name)
    val host = Robolectric.buildActivity(LegacyFixture::class.java, first).setup().get()
    val original = TestDelegate.instances.getValue("fixture")
    host.deliver(legacy(NEWS, NEWS_CLASS).putExtra("docbao.shared_url", "https://example.com/a"))

    assertEquals(first.getStringExtra(PluginProxyActivity.EXTRA_PLUGIN_ID),
      host.intent.getStringExtra(PluginProxyActivity.EXTRA_PLUGIN_ID))
    assertEquals(0, original.intents.size)
    val forwarded = requireNotNull(shadowOf(host).nextStartedActivity)
    assertEquals(PluginTaskActivities.News::class.java.name, forwarded.component?.className)
    assertEquals("https://example.com/a", forwarded.getStringExtra("docbao.shared_url"))
    assertFalse(host.isFinishing)
  }

  @Test
  fun reopeningMusicAfterNewsKeepsMusicSessionAndOnlyNewsHandlesNewsBack() {
    val startMusic = requireNotNull(PluginTaskRouter.appIntent(app, MUSIC, null))
    val startNews = requireNotNull(PluginTaskRouter.appIntent(app, NEWS, null))
    val music = Robolectric.buildActivity(MusicFixture::class.java, startMusic).setup()
    val musicUi = TestDelegate.instances.getValue(MUSIC)
    music.pause().stop()
    val news = Robolectric.buildActivity(NewsFixture::class.java, startNews).setup()
    val newsUi = TestDelegate.instances.getValue(NEWS)
    try {
      news.get().onBackPressed()
      assertEquals(1, newsUi.backs)
      assertEquals(0, musicUi.backs)
      news.pause().stop().destroy()
      assertTrue(newsUi.destroyed)
      assertFalse(musicUi.destroyed)

      music.restart().resume()
      music.get().deliver(startMusic)
      assertSame(musicUi, TestDelegate.instances.getValue(MUSIC))
      assertTrue(musicUi.intents.isEmpty())
      music.get().deliver(startNews)
      assertTrue(musicUi.intents.isEmpty())

      val audio = Intent(startMusic).setAction(Intent.ACTION_VIEW).putExtra("music.open_path", "/demo.mp3")
      music.get().deliver(audio)
      assertEquals("/demo.mp3", musicUi.intents.single().getStringExtra("music.open_path"))
    } finally {
      music.destroy()
    }
  }

  @Test
  fun loadingMusicRoutesOnlyThePendingAudioIntentAfterAttachment() {
    val start = requireNotNull(PluginTaskRouter.appIntent(app, MUSIC, null))
    val host = Robolectric.buildActivity(LoadingMusicFixture::class.java, start).setup()
    try {
      val audio = Intent(start).setAction(Intent.ACTION_VIEW).putExtra("music.open_path", "/demo.mp3")
      host.get().deliver(audio)
      host.get().deliver(requireNotNull(PluginTaskRouter.appIntent(app, NEWS, null)))
      assertFalse(TestDelegate.instances.containsKey(MUSIC))
      host.get().completeLoad()
      val ui = TestDelegate.instances.getValue(MUSIC)
      assertEquals("/demo.mp3", ui.intents.single().getStringExtra("music.open_path"))
      assertFalse(TestDelegate.instances.containsKey(NEWS))
    } finally {
      host.pause().stop().destroy()
    }
  }

  @Test
  fun destroyedMusicHostIgnoresLateLoadingResult() {
    val start = requireNotNull(PluginTaskRouter.appIntent(app, MUSIC, null))
    val host = Robolectric.buildActivity(LoadingMusicFixture::class.java, start).setup()
    val screen = host.get()
    host.pause().stop().destroy()
    screen.completeLoad()
    assertFalse(TestDelegate.instances.containsKey(MUSIC))
  }

  private fun legacy(pluginId: String, target: String): Intent = Intent(app, PluginProxyActivity::class.java)
    .putExtra(PluginProxyActivity.EXTRA_PLUGIN_ID, pluginId)
    .putExtra(PluginProxyActivity.EXTRA_TARGET_CLASS, target)

  open class LegacyFixture : PluginProxyActivity() {
    override fun loadDelegateClass(pluginId: String, targetClass: String): Class<*> = TestDelegate::class.java
    override fun loadDelegateClassAsync(pluginId: String, targetClass: String, onLoaded: Consumer<Class<*>?>) {
      onLoaded.accept(loadDelegateClass(pluginId, targetClass))
    }
    fun deliver(intent: Intent) = onNewIntent(intent)
  }

  class LoadingMusicFixture : LegacyFixture() {
    private lateinit var pending: Consumer<Class<*>?>
    override fun taskPluginId(): String = MUSIC
    override fun loadDelegateClassAsync(pluginId: String, targetClass: String, onLoaded: Consumer<Class<*>?>) {
      pending = onLoaded
    }
    fun completeLoad() = pending.accept(TestDelegate::class.java)
  }

  class MusicFixture : LegacyFixture() { override fun taskPluginId(): String = MUSIC }
  class NewsFixture : LegacyFixture() { override fun taskPluginId(): String = NEWS }

  class TestDelegate : PluginActivityDelegate {
    val intents = mutableListOf<Intent>()
    var backs = 0
    var destroyed = false

    override fun onCreate(host: Activity, state: Bundle?) {
      instances[requireNotNull(host.intent.getStringExtra(PluginProxyActivity.EXTRA_PLUGIN_ID))] = this
    }

    override fun onNewIntent(intent: Intent) { intents.add(intent) }
    override fun onBackPressed(): Boolean { backs++; return true }
    override fun onDestroy() { destroyed = true }

    companion object {
      val instances = mutableMapOf<String, TestDelegate>()
    }
  }

  companion object {
    private const val MUSIC = "meridian_music"
    private const val NEWS = "meridian_docbao"
    private const val MUSIC_CLASS = "com.ngocnhi.meridianmusic.MusicActivity"
    private const val NEWS_CLASS = "com.audiobook.blind.DocBaoRouterActivity"
  }
}
