package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.os.Looper
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.individualfeedback.IndividualFeedbackSettings
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.lang.reflect.Modifier
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [AssistantSoundEffectsTest.FeedbackServiceShadow::class])
class AssistantSoundEffectsTest {
  @Implements(value = TalkBackService::class, isInAndroidSdk = false)
  class FeedbackServiceShadow {
    @Implementation fun playOriginalEarcon(resourceId: Int, volume: Float): Boolean {
      played.add(resourceId)
      volumes.add(volume)
      return true
    }

    companion object {
      var service: TalkBackService? = null
      val played = mutableListOf<Int>()
      val volumes = mutableListOf<Float>()
      @Implementation @JvmStatic fun getInstance(): TalkBackService? = service
    }
  }

  private val context: Context get() = RuntimeEnvironment.getApplication()

  @Before fun setUp() {
    FeedbackServiceShadow.service = Robolectric.buildService(TalkBackService::class.java).get()
    FeedbackServiceShadow.played.clear()
    FeedbackServiceShadow.volumes.clear()
  }

  @After fun tearDown() {
    AssistantSoundEffects.stopAiThinkingPulse()
    FeedbackServiceShadow.service = null
  }

  @Test fun captureClosesOnceBeforeItsDeferredCancellation() {
    val token = AssistantSoundEffects.captureStarted(context)
    AssistantSoundEffects.reportEvent(context, "cancel")
    assertEquals(listOf(R.raw.asst_listen_start), FeedbackServiceShadow.played)
    AssistantSoundEffects.captureEnded(context, token)
    AssistantSoundEffects.captureEnded(context, token)
    assertEquals(listOf(R.raw.asst_listen_start, R.raw.asst_listen_end), FeedbackServiceShadow.played)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
    assertEquals(listOf(R.raw.asst_listen_start, R.raw.asst_listen_end, R.raw.asst_cancel), FeedbackServiceShadow.played)
  }

  @Test fun anotherCaptureCancelsOldTerminalAndThinkingCallbacks() {
    AssistantSoundEffects.reportEvent(context, "processing")
    val first = AssistantSoundEffects.captureStarted(context)
    AssistantSoundEffects.reportEvent(context, "error")
    AssistantSoundEffects.captureEnded(context, first)
    val second = AssistantSoundEffects.captureStarted(context)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
    assertFalse(FeedbackServiceShadow.played.contains(R.raw.asst_error))
    assertFalse(FeedbackServiceShadow.played.contains(R.raw.asst_ai_thinking))
    AssistantSoundEffects.captureEnded(context, second)
  }

  @Test fun legacyPluginReflectionStillRoutesThroughServiceFeedback() {
    val soundClass = Class.forName("com.google.android.accessibility.talkback.assistantvoice.AssistantSoundEffects\$Sound")
    val success = soundClass.enumConstants.first { (it as Enum<*>).name == "SUCCESS" }
    val method = AssistantSoundEffects::class.java.getMethod("play", Context::class.java, soundClass)
    assertTrue(Modifier.isStatic(method.modifiers))
    method.invoke(null, context, success)
    assertEquals(listOf(R.raw.asst_success), FeedbackServiceShadow.played)
  }

  @Test fun originalAssistantVolumesAreUsedInsteadOfThemeVolume() {
    AssistantSoundEffects.play(context, AssistantSoundEffects.Sound.WAKE_WARM)
    AssistantSoundEffects.play(context, AssistantSoundEffects.Sound.AI_THINKING_PULSE)
    assertEquals(listOf(R.raw.asst_wake_warm, R.raw.asst_ai_thinking), FeedbackServiceShadow.played)
    assertEquals(listOf(0.88f, 0.65f), FeedbackServiceShadow.volumes)
  }

  @Test fun aSupersededCaptureCannotCloseTheNewMicrophoneSound() {
    val first = AssistantSoundEffects.captureStarted(context)
    val second = AssistantSoundEffects.captureStarted(context)
    AssistantSoundEffects.captureEnded(context, first)
    assertEquals(listOf(R.raw.asst_listen_start, R.raw.asst_listen_start), FeedbackServiceShadow.played)
    AssistantSoundEffects.captureEnded(context, second)
    assertEquals(listOf(R.raw.asst_listen_start, R.raw.asst_listen_start, R.raw.asst_listen_end), FeedbackServiceShadow.played)
  }

  @Test fun everyAssistantSoundHasAnIndependentSettingsAndThemeKey() {
    val names = AssistantSoundEffects.Sound.entries.map { context.resources.getResourceEntryName(it.rawResId) }
    assertEquals(names.size, names.toSet().size)
    val settings = IndividualFeedbackSettings.SOUNDS.filter { it.key in names }
    assertEquals(names.toSet(), settings.map { it.key }.toSet())
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val closing = settings.single { it.key == "asst_listen_end" }
    IndividualFeedbackSettings.setSoundOn(prefs, closing, false)
    val muted = IndividualFeedbackSettings.mutedSoundResources(prefs)
    assertTrue("asst_listen_end" in muted)
    assertFalse("asst_listen_start" in muted)
    assertFalse("chime_down" in muted)
  }
}
