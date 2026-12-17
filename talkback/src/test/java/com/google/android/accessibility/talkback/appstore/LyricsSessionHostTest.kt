package com.google.android.accessibility.talkback.appstore

import com.google.android.accessibility.talkback.TalkBackService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class LyricsSessionHostTest {
  class InactiveService : TalkBackService() {
    override fun onCreate() {}
  }

  @After fun tearDown() = LyricsSessionHost.clear()

  @Test fun staleSessionCannotReleaseTheNewOwnersKeys() {
    val service = Robolectric.buildService(InactiveService::class.java).create().get()
    val closed = mutableListOf<Int>()
    val first = LyricsSessionHost.bind(service, Any(), { true }, {}, {}, { closed.add(1) })
    assertNotNull(first)
    val second = LyricsSessionHost.bind(service, Any(), { true }, {}, {}, { closed.add(2) })
    assertNotNull(second)
    assertEquals(listOf(1), closed)
    first?.run()
    assertEquals(listOf(1), closed)
    assertNull(LyricsSessionHost.tap(true))
    LyricsSessionHost.clear()
    second?.run()
    assertEquals(listOf(1, 2), closed)
  }

  @Test fun missingReaderCannotBindOrCaptureAVolumeKey() {
    assertNull(PluginHostBridge.bindLyricsSession(Any(), { true }, {}, {}, {}))
    assertNull(LyricsSessionHost.tap(false))
  }
}
