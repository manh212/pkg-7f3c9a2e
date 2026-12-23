package com.google.android.accessibility.talkback.appstore

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.os.Looper
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MeridianReaderGateTest {
  private val app = RuntimeEnvironment.getApplication()
  private val reader = "com.google.android.marvin.talkback.TalkBackService"
  private val own = ComponentName(app.packageName, reader).flattenToString()
  private val optional = listOf(
    "meridian_instrumental", "casio_calculator", "meridian_lyrics", "meridian_docbao",
    "meridian_radio", "meridian_music", "vnspeak_tts", "any_future_app",
  )
  private val systemApps = listOf(
    "meridian_sms", "meridian_phone", "meridian_launcher", "meridian_file_manager",
    "meridian_recorder", "vietnamese_keyboard", "braille_keyboard",
  )

  private fun setReaders(value: String?) {
    Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, value)
    app.contentResolver.notifyChange(
      Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), null)
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test fun onlyTheOwnManifestComponentCounts() {
    assertFalse(MeridianReaderGate.isEnabled(null))
    assertTrue(MeridianReaderGate.closeOnDisable("meridian_instrumental"))
    setReaders(null)
    assertFalse(MeridianReaderGate.isEnabled(app))
    val others = "other.pkg/$reader:${app.packageName}/.Other:$own" + "Extra"
    setReaders(others)
    assertFalse(MeridianReaderGate.isEnabled(app))
    setReaders("$others:$own")
    assertTrue(MeridianReaderGate.isEnabled(ContextWrapper(app)))
    for (id in optional) assertTrue(MeridianReaderGate.canStart(app, id))
    setReaders("")
    assertFalse(MeridianReaderGate.isEnabled(app))
  }

  @Test fun optionalStoreAppsRequireReaderButSystemAppsStayAvailableWhenDisabled() {
    setReaders("other.pkg/.Reader")
    for (id in optional) {
      assertFalse(id, MeridianReaderGate.canStart(app, id))
      assertTrue(id, MeridianReaderGate.closeOnDisable(id))
    }
    for (id in systemApps) {
      assertTrue(id, MeridianReaderGate.canStart(app, id))
      assertTrue(id, MeridianReaderGate.checkStart(app, id))
      assertTrue(id, MeridianReaderGate.allowService(app, id, null))
      assertFalse(id, MeridianReaderGate.closeOnDisable(id))
    }
    assertEquals("Vui lòng bật trình đọc màn hình để sử dụng ứng dụng này.", MeridianReaderGate.DISABLED_MESSAGE)
  }

  @Test fun stopCanNeverToggleANewRecording() {
    setReaders("")
    val radio = "meridian_radio"
    for (action in listOf("STOP_ALL", "STOP_BG_REC", "CLEANUP")) {
      assertTrue(MeridianReaderGate.allowService(app, radio, "com.apk.radio.$action"))
    }
    for (action in listOf("TOGGLE_REC", "PAUSE", "START_PLAN", "SHOW", "TUNE_CHANNEL")) {
      assertFalse(MeridianReaderGate.allowService(app, radio, "com.apk.radio.$action"))
    }
    assertFalse(MeridianReaderGate.allowService(app, "meridian_docbao", "com.apk.radio.CLEANUP"))
  }

  @Test fun watchesOnlyOwnOffAndReleasesAtMostOnce() {
    setReaders(own)
    var calls = 0
    val release = MeridianReaderGate.watch(app) { calls++ }
    setReaders("other.pkg/.Reader:$own")
    assertEquals(0, calls)
    setReaders("other.pkg/.Reader")
    setReaders(own)
    setReaders("")
    release.run()
    assertEquals(1, calls)
    val detach = MeridianReaderGate.watch(app) { calls++ }
    detach.run()
    setReaders("")
    assertEquals(1, calls)
  }

  @Test fun initialOffWithoutAChangeEventClosesTransientStart() {
    setReaders(null)
    var calls = 0
    val release = MeridianReaderGate.watch(app) { calls++ }
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, calls)
    release.run()
  }
}
