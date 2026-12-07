package com.google.android.accessibility.talkback.taskassistant

import android.app.assist.AssistContent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.text.InputType
import java.time.Duration
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["com.google.android.accessibility.talkback.licensing"],
  shadows = [TaskAssistantEntryTest.LicenseShadow::class])
class AssistantSystemIntegrationTest {
  private var previousService: Any? = null
  private fun serviceField() = com.google.android.accessibility.talkback.TalkBackService::class.java
    .getDeclaredField("instance").apply { isAccessible = true }

  @Before fun isolateService() {
    previousService = serviceField().get(null)
    serviceField().set(null, null)
  }

  @After fun release() {
    MeridianAssistContext.clear()
    serviceField().set(null, previousService)
  }

  @Test fun assistantCannotStartWithoutTheScreenReaderAndWakeIsOffByDefault() {
    val app = org.robolectric.RuntimeEnvironment.getApplication()
    assertFalse(AssistantAvailability.available(app))
    assertFalse(AssistantWakeSettings.enabled(app))
    val controller = org.robolectric.Robolectric.buildActivity(AssistantConversationActivity::class.java).create()
    assertTrue(controller.get().isFinishing)
    controller.destroy()
  }

  @Test fun stoppingAConversationRemovesThePendingUnlockAction() {
    val service = org.robolectric.Robolectric.buildService(com.google.android.accessibility.talkback.TalkBackService::class.java).get()
    val instance = com.google.android.accessibility.talkback.TalkBackService::class.java.getDeclaredField("instance").apply { isAccessible = true }
    val previous = instance.get(null)
    instance.set(null, service)
    com.google.android.accessibility.talkback.TalkBackService::class.java.getDeclaredField("serviceState").apply { isAccessible = true }
      .setInt(service, com.google.android.accessibility.utils.ServiceStateListener.SERVICE_STATE_ACTIVE)
    val controller = org.robolectric.Robolectric.buildActivity(AssistantConversationActivity::class.java).create().start().resume()
    val activity = controller.get()
    try {
      val pending = AssistantConversationActivity::class.java.getDeclaredField("pendingGoal").apply { isAccessible = true }
      pending.set(activity, "Mở tin nhắn")
      val unlock = AssistantConversationActivity::class.java.getDeclaredField("unlock").apply { isAccessible = true }.get(activity) as android.widget.Button
      unlock.visibility = android.view.View.VISIBLE
      AssistantConversationActivity::class.java.getDeclaredMethod("cancel").apply { isAccessible = true }.invoke(activity)
      assertEquals("", pending.get(activity))
      assertEquals(android.view.View.GONE, unlock.visibility)
    } finally {
      controller.pause().stop().destroy()
      instance.set(null, previous)
    }
  }

  @Test fun invokingAgainDropsOldLinksAndLateCallbacks() {
    val first = MeridianAssistContext.begin()
    val content = AssistContent().apply { webUri = Uri.parse("https://example.org/first") }
    MeridianAssistContext.updateAssist(null, content, first)
    assertEquals(content.webUri, MeridianAssistContext.freshWebUri())
    MeridianAssistContext.begin()
    assertNull(MeridianAssistContext.freshWebUri())
    MeridianAssistContext.updateAssist(null, content, first)
    assertNull(MeridianAssistContext.freshWebUri())
  }

  @Test fun contextExpiresAndOwnsABoundedCopyOfTheImage() {
    val token = MeridianAssistContext.begin()
    val original = Bitmap.createBitmap(2048, 1024, Bitmap.Config.ARGB_8888)
    MeridianAssistContext.updateScreenshot(original, token)
    val copy = MeridianAssistContext.freshScreenshot()!!
    assertEquals(1024, copy.width)
    assertEquals(512, copy.height)
    copy.recycle()
    assertNotNull(MeridianAssistContext.freshScreenshot())
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
    assertNull(MeridianAssistContext.freshScreenshot())
    assertFalse(original.isRecycled)
    original.recycle()
  }

  @Test fun nonWebSchemesAndPasswordFieldsAreExcluded() {
    val token = MeridianAssistContext.begin()
    MeridianAssistContext.updateAssist(null, AssistContent().apply { webUri = Uri.parse("file:///private") }, token)
    assertNull(MeridianAssistContext.freshWebUri())
    assertTrue(MeridianAssistContext.privateInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
    assertTrue(MeridianAssistContext.privateInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
    assertTrue(MeridianAssistContext.privateInput(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
    assertFalse(MeridianAssistContext.privateInput(InputType.TYPE_CLASS_TEXT))
  }

  @Test fun theNewDefaultWakePhraseReplacesOnlyThePreviousDefault() {
    val app = org.robolectric.RuntimeEnvironment.getApplication()
    assertEquals("Trợ lý ơi", AssistantWakeSettings.phrase(app))
    assertEquals("Trợ lý ơi", AssistantWakeSettings.resolvePhrase("Meridian ơi"))
    assertEquals("Trợ lý ơi", AssistantWakeSettings.resolvePhrase("meridian oi"))
    assertEquals("Bạn đồng hành ơi", AssistantWakeSettings.resolvePhrase("Bạn đồng hành ơi"))
    assertTrue(AssistantWakeSettings.matches("Trợ lý ơi, đọc thời tiết", AssistantWakeSettings.DEFAULT_PHRASE))
  }

  @Test fun wakePhraseUsesWordBoundariesAndNeverAcceptsAnEmptyPhrase() {
    assertTrue(AssistantWakeSettings.matches("Meridian ơi!", "Meridian ơi"))
    assertTrue(AssistantWakeSettings.matches("meridian oi, giúp tôi", "Meridian ơi"))
    assertTrue(AssistantWakeSettings.matches("Xin chào trợ lý", "xin chào"))
    assertFalse(AssistantWakeSettings.matches("Tôi vừa nói Meridian ơi", "Meridian ơi"))
    assertFalse(AssistantWakeSettings.matches("Meridian ơiii", "Meridian ơi"))
    assertFalse(AssistantWakeSettings.matches("bất kỳ", ""))
    assertFalse(AssistantWakeSettings.validPhrase("a"))
  }

  @Test fun silenceDoesNotCreateWakeUtterancesAndSpeechHasABoundedSegment() {
    val segmenter = WakeAudioSegmenter()
    repeat(200) { assertNull(segmenter.accept(ShortArray(1600), 1600)) }
    repeat(8) { assertNull(segmenter.accept(ShortArray(1600) { 1200 }, 1600)) }
    var result: FloatArray? = null
    repeat(6) { result = segmenter.accept(ShortArray(1600), 1600) ?: result }
    assertNotNull(result)
    assertTrue(result!!.size <= 96000)
    assertTrue(result!!.any { it > 0 })
  }

  @Test fun conversationParserCannotExecuteScreenOrCredentialActions() {
    assertEquals("answer", AssistantConversationProtocol.parse("""{"action":"answer","message":"Xin chào"}""").first)
    assertEquals("unlock", AssistantConversationProtocol.parse("""{"action":"unlock","message":"Hãy mở khóa"}""").first)
    for (raw in listOf("""{"action":"click","message":"x"}""", """{"action":"answer","message":""}""")) {
      assertTrue(runCatching { AssistantConversationProtocol.parse(raw) }.isFailure)
    }
  }
}
