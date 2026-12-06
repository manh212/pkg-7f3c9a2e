package com.google.android.accessibility.talkback.taskassistant

import android.app.assist.AssistContent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.text.InputType
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantSystemIntegrationTest {
  @After fun release() { MeridianAssistContext.clear() }

  @Test fun assistantCannotStartWithoutTheScreenReaderAndWakeIsOffByDefault() {
    val app = org.robolectric.RuntimeEnvironment.getApplication()
    assertFalse(AssistantAvailability.available(app))
    assertFalse(AssistantWakeSettings.enabled(app))
    val controller = org.robolectric.Robolectric.buildActivity(AssistantConversationActivity::class.java).create()
    assertTrue(controller.get().isFinishing)
    controller.destroy()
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
