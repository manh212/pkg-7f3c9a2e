package com.google.android.accessibility.talkback.appstore

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MusicPlaybackTaskTest {
  @Test
  fun onlyTheExactAppTaskCanClosePausedMusic() {
    val app: Application = RuntimeEnvironment.getApplication()
    val music = Intent(app, PluginTaskActivities.Music::class.java)
    assertTrue(MusicPlaybackService.isMusicTask(app, music))
    assertFalse(MusicPlaybackService.isMusicTask(app, null))
    assertFalse(MusicPlaybackService.isMusicTask(app, Intent(app, PluginTaskActivities.News::class.java)))
    assertFalse(MusicPlaybackService.isMusicTask(app, Intent(app, PluginTaskActivities.Radio::class.java)))
    assertFalse(MusicPlaybackService.isMusicTask(app, Intent(app, PluginProxyActivity::class.java)
      .putExtra(PluginProxyService.EXTRA_PLUGIN_ID, "meridian_music")))
    assertFalse(MusicPlaybackService.isMusicTask(app, Intent(music).setComponent(
      ComponentName("other.package", PluginTaskActivities.Music::class.java.name))))
  }

  @Test
  fun legacyForwardingCarriesOnlyTheMusicControlEpochOrExplicitRouteMarker() {
    val app: Application = RuntimeEnvironment.getApplication()
    val action = "com.ngocnhi.meridianmusic.TOGGLE"
    val notification = MusicServiceRoute.serviceIntent(app, action).apply {
      setClass(app, PluginProxyService::class.java)
      putExtra(MusicServiceRoute.EXTRA_EXPLICIT, true)
      putExtra(MusicServiceRoute.EXTRA_NOTIFICATION_EPOCH, 932L)
      putExtra("arbitrary", "not forwarded")
    }
    val copy = checkNotNull(MusicServiceRoute.copyToMusic(app, notification))
    assertTrue(copy.getLongExtra(MusicServiceRoute.EXTRA_NOTIFICATION_EPOCH, 0L) == 932L)
    assertFalse(copy.hasExtra(MusicServiceRoute.EXTRA_EXPLICIT))
    assertFalse(copy.hasExtra("arbitrary"))
    notification.removeExtra(MusicServiceRoute.EXTRA_NOTIFICATION_EPOCH)
    val explicit = checkNotNull(MusicServiceRoute.copyToMusic(app, notification))
    assertTrue(explicit.getBooleanExtra(MusicServiceRoute.EXTRA_EXPLICIT, false))
    assertFalse(explicit.hasExtra(MusicServiceRoute.EXTRA_NOTIFICATION_EPOCH))
  }

}
