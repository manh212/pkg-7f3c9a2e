package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.selectMeridianReader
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
@Config(sdk = [34], instrumentedPackages = ["com.google.android.accessibility.talkback.licensing", "com.google.android.accessibility.talkback.appstore"],
  shadows = [TaskAssistantEntryTest.LicenseShadow::class, AssistantSystemIntegrationTest.SpeechShadow::class])
class AssistantSystemIntegrationTest {
  @org.robolectric.annotation.Implements(value = com.google.android.accessibility.talkback.appstore.RecorderHostBridge::class, isInAndroidSdk = false)
  class SpeechShadow {
    companion object {
      val spoken = mutableListOf<String>()
      @org.robolectric.annotation.Implementation @JvmStatic fun speak(text: String?, interrupt: Boolean): Boolean {
        if (text != null) spoken.add(text)
        return true
      }
    }
  }
  private var previousService: Any? = null
  private fun serviceField() = com.google.android.accessibility.talkback.TalkBackService::class.java
    .getDeclaredField("instance").apply { isAccessible = true }

  @Before fun isolateService() {
    selectMeridianReader(true)
    SpeechShadow.spoken.clear()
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

  @Test fun systemConversationAnswersClockWithoutAiEvenWhileLocked() {
    val service = org.robolectric.Robolectric.buildService(com.google.android.accessibility.talkback.TalkBackService::class.java).get()
    serviceField().set(null, service)
    com.google.android.accessibility.talkback.TalkBackService::class.java.getDeclaredField("serviceState").apply { isAccessible = true }
      .setInt(service, com.google.android.accessibility.utils.ServiceStateListener.SERVICE_STATE_ACTIVE)
    TaskAssistant.closeService()
    shadowOf(service.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(false)
    assertTrue(TaskAssistant.runAiFromVoice(service, "Bây giờ là mấy giờ?"))
    assertFalse(TaskAssistant.hasPendingWork())
    val controller = org.robolectric.Robolectric.buildActivity(AssistantConversationActivity::class.java).create().start().resume()
    val activity = controller.get()
    try {
      shadowOf(activity.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(true)
      val input = AssistantConversationActivity::class.java.getDeclaredField("input").apply { isAccessible = true }.get(activity) as android.widget.EditText
      input.setText("Bây giờ là mấy giờ?")
      AssistantConversationActivity::class.java.getDeclaredMethod("submit").apply { isAccessible = true }.invoke(activity)
      val output = AssistantConversationActivity::class.java.getDeclaredField("output").apply { isAccessible = true }.get(activity) as android.widget.TextView
      assertTrue(output.text.toString().startsWith("Bây giờ là "))
      assertTrue(SpeechShadow.spoken.any { it.startsWith("Bây giờ là ") })
      val waiting = AssistantConversationActivity::class.java.getDeclaredField("waiting").apply { isAccessible = true }
      assertFalse(waiting.getBoolean(activity))
    } finally {
      controller.pause().stop().destroy()
      TaskAssistant.closeService()
    }
  }

  @Test fun defaultAssistantSelectionOpensSystemSettingsInsteadOfARoleDialog() {
    val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
    try {
      AssistantSystemSettings.open(activity)
      assertEquals(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS, shadowOf(activity).nextStartedActivity.action)
    } finally {
      activity.finish()
    }
  }

  @Test fun lockedConversationKeepsFollowUpsUntilThePrivacyBoundaryChanges() {
    val service = org.robolectric.Robolectric.buildService(com.google.android.accessibility.talkback.TalkBackService::class.java).get()
    serviceField().set(null, service)
    com.google.android.accessibility.talkback.TalkBackService::class.java.getDeclaredField("serviceState").apply { isAccessible = true }
      .setInt(service, com.google.android.accessibility.utils.ServiceStateListener.SERVICE_STATE_ACTIVE)
    val controller = org.robolectric.Robolectric.buildActivity(AssistantConversationActivity::class.java).create().start().resume()
    val activity = controller.get()
    try {
      val keyguard = shadowOf(activity.getSystemService(android.app.KeyguardManager::class.java))
      val refresh = AssistantConversationActivity::class.java.getDeclaredMethod("refreshPrivacyState").apply { isAccessible = true }
      @Suppress("UNCHECKED_CAST")
      val history = AssistantConversationActivity::class.java.getDeclaredField("history").apply { isAccessible = true }.get(activity) as ArrayDeque<String>
      history.addLast("Private unlocked topic")
      keyguard.setKeyguardLocked(true)
      refresh.invoke(activity)
      assertTrue(history.isEmpty())
      history.addLast("User: Sao Hỏa là gì?")
      history.addLast("Assistant: Sao Hỏa là một hành tinh.")
      refresh.invoke(activity)
      assertEquals(2, history.size)
      keyguard.setKeyguardLocked(false)
      refresh.invoke(activity)
      assertTrue(history.isEmpty())
    } finally {
      controller.pause().stop().destroy()
    }
  }

  @Test fun aClarificationKeepsTheOriginalRequestForTheReviewedUnlockHandoff() {
    val original = "Gửi tin nhắn chào buổi sáng"
    val clarified = AssistantConversationProtocol.followUpGoal(original, "Cho Lan")!!
    assertTrue(clarified.startsWith(original))
    assertTrue(clarified.endsWith("Cho Lan"))
    assertEquals("Mở Zalo", AssistantConversationProtocol.followUpGoal("", "Mở Zalo"))
    assertNull(AssistantConversationProtocol.followUpGoal("a".repeat(4000), "Cho Lan"))
  }

  @Test fun unavailableAssistantSettingsFallBackToTheGeneralSystemSettings() {
    val attempts = mutableListOf<String>()
    val context = object : android.content.ContextWrapper(org.robolectric.RuntimeEnvironment.getApplication()) {
      override fun startActivity(intent: android.content.Intent) {
        attempts.add(intent.action.orEmpty())
        if (intent.action != android.provider.Settings.ACTION_SETTINGS) throw android.content.ActivityNotFoundException()
      }
    }
    AssistantSystemSettings.open(context)
    assertEquals(listOf(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS,
      android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, android.provider.Settings.ACTION_SETTINGS), attempts)
  }

  @Test fun staleTaskRecordingDoesNotOpenExternalRecognitionOrStartAMicrophone() {
    val intent = android.content.Intent(org.robolectric.RuntimeEnvironment.getApplication(), TaskVoiceInputActivity::class.java)
      .putExtra(TaskVoiceInputActivity.REQUEST_TOKEN, Long.MAX_VALUE)
    val controller = org.robolectric.Robolectric.buildActivity(TaskVoiceInputActivity::class.java, intent).create()
    try {
      assertTrue(controller.get().isFinishing)
      assertNull(shadowOf(controller.get()).nextStartedActivity)
    } finally {
      controller.destroy()
    }
  }

  @Test fun legacyVoiceHelpPagesAreRemovedAndOldLinksOpenAssistantSettings() {
    val context = org.robolectric.RuntimeEnvironment.getApplication()
    val intent = com.google.android.accessibility.talkback.training.VoiceCommandHelpInitiator.createVoiceCommandHelpIntent(context)
    assertEquals(AssistantSystemSettingsActivity::class.java.name, intent.component?.className)
    val training = com.google.android.accessibility.talkback.training.TrainingConfigMapperImpl()
    assertNull(training.getTraining(com.google.android.accessibility.talkback.trainingcommon.TrainingConfig.TrainingId.TRAINING_ID_VOICE_COMMAND_HELP, context))
    val pages = com.google.android.accessibility.talkback.training.PageConfigMapperImpl()
    assertNull(pages.getPage(com.google.android.accessibility.talkback.trainingcommon.PageConfig.PageId.PAGE_ID_VOICE_COMMAND_OVERVIEW, context, 0))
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
  @Test fun aSelectedAssistActivityIsRecognizedAsTheDefaultAssistant() {
    val app = org.robolectric.RuntimeEnvironment.getApplication()
    val key = "assistant"
    val previous = android.provider.Settings.Secure.getString(app.contentResolver, key)
    try {
      android.provider.Settings.Secure.putString(app.contentResolver, key,
        android.content.ComponentName(app, MeridianAssistActivity::class.java).flattenToShortString())
      assertTrue(MeridianVoiceInteractionService.isDefaultAssistant(app))
      android.provider.Settings.Secure.putString(app.contentResolver, key, "other.app/.Assistant")
      assertFalse(MeridianVoiceInteractionService.isDefaultAssistant(app))
    } finally {
      android.provider.Settings.Secure.putString(app.contentResolver, key, previous)
    }
  }

}

