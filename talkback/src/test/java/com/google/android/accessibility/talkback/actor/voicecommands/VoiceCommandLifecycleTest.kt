package com.google.android.accessibility.talkback.actor.voicecommands

import android.os.Looper
import android.content.Context
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration
import com.google.android.accessibility.talkback.assistantvoice.AssistantSoundEffects
import com.google.android.accessibility.talkback.utils.SpeechRecognizerPerformer
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["com.google.android.accessibility.talkback.appstore"],
  shadows = [VoiceCommandLifecycleTest.ActiveServiceShadow::class, VoiceCommandLifecycleTest.PluginShadow::class])
class VoiceCommandLifecycleTest {
  @Implements(value = MeridianAssistantIntegration::class, isInAndroidSdk = false)
  class PluginShadow {
    companion object {
      var pending = false
      @Implementation @JvmStatic fun hasPendingWork(): Boolean = pending
      @Implementation @JvmStatic fun cancelPending(context: Context) {
        if (pending) {
          pending = false
          AssistantSoundEffects.reportEvent(context, "cancel")
        }
      }
      @Implementation @JvmStatic fun clearConversation(context: Context) {}
    }
  }

  @Implements(value = TalkBackService::class, isInAndroidSdk = false)
  class ActiveServiceShadow {
    @Implementation fun playEarcon(resourceId: Int): Boolean {
      sounds.add(resourceId)
      return true
    }
    @Implementation fun playOriginalEarcon(resourceId: Int, volume: Float): Boolean {
      sounds.add(resourceId)
      return true
    }
    companion object {
      var service: TalkBackService? = null
      val sounds = mutableListOf<Int>()
      @Implementation @JvmStatic fun isServiceActive(): Boolean = true
      @Implementation @JvmStatic fun getInstance(): TalkBackService? = service
    }
  }

  @Test fun realCallPhrasesDistinguishAContactFromThePhoneChannel() {
    val (service, _) = processor()
    val calls = VoiceCommandPhoneNumbers.Keywords.from(service)
    val messages = VoiceCommandMessages.Keywords.from(service)
    fun parse(text: String) = VoiceCommandPhoneNumbers.parseCommand(text, calls, messages)
    for (phrase in listOf("gọi điện thoại", "GOI DIEN THOAI!", "gọi qua SIM")) {
      val request = parse(phrase) as VoiceCommandPhoneNumbers.Request.AskVia
      assertTrue(request.route.phone)
      assertNull(request.route.app)
    }
    val person = parse("gọi Thoại") as VoiceCommandPhoneNumbers.Request.Contact
    assertEquals("Thoại", person.name)
    assertFalse(person.route.phone)
    val sim = parse("gọi điện thoại cho An") as VoiceCommandPhoneNumbers.Request.Contact
    assertEquals("An", sim.name)
    assertTrue(sim.route.phone)
    val via = parse("gọi qua Messenger") as VoiceCommandPhoneNumbers.Request.AskVia
    val answer = VoiceCommandPhoneNumbers.parseTarget("An", messages, via.route, false)
    assertEquals(VoiceCommandMessages.App.MESSENGER, answer.route.app)
    val change = VoiceCommandPhoneNumbers.parseTarget("An qua SIM", messages, via.route, false)
    assertTrue(change.route.phone)
    assertNull(change.route.app)
    assertNull(parse("gọi nhóm"))
    assertNull(parse("gọi lại cuộc gọi nhỡ"))
  }

  @Test fun phonePromptCarriesSystemRouteIntoTheAnswerAndUsesDialWithoutPermission() {
    val (service, processor) = processor()
    val app = shadowOf(service.application)
    app.denyPermissions(android.Manifest.permission.CALL_PHONE)
    com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(service)
      .edit().putString("pref_assistant_default_call_platform", "messenger")
      .putBoolean("pref_assistant_confirm_before_send", false).commit()
    try {
      assertTrue(processor.handleSpeechCommand("gọi điện thoại", false))
      assertTrue(processor.hasPendingWork())
      assertNull(app.nextStartedActivity)
      assertTrue(processor.handleSpeechCommand("2025550101", false))
      val intent = requireNotNull(app.nextStartedActivity)
      assertEquals(android.content.Intent.ACTION_DIAL, intent.action)
      assertEquals("tel:2025550101", intent.dataString)
      assertNull(app.nextStartedActivity)
      assertFalse(processor.hasPendingWork())
    } finally {
      processor.cancelAllWork()
    }
  }

  @Test fun cancelledPhonePromptCannotLeakItsRoute() {
    val (service, processor) = processor()
    assertTrue(processor.handleSpeechCommand("gọi điện thoại", false))
    assertTrue(processor.hasPendingWork())
    assertTrue(processor.handleSpeechCommand("hủy", false))
    assertFalse(processor.hasPendingWork())
    assertNull(shadowOf(service.application).nextStartedActivity)
  }

  @Test fun anAiSubmitStillRequiresConfirmationAndCannotRepeatSending() {
    val (service, processor) = processor()
    val interpretation = VoiceCommandAi.Interpretation.Action(
      VoiceCommandMatcher.Entry("Gửi văn bản", service.getString(R.string.shortcut_value_submit_text)), 20)
    val method = VoiceCommandProcessor::class.java.getDeclaredMethod("onAiInterpretation", Int::class.javaPrimitiveType,
      VoiceCommandAi.Interpretation::class.java, com.google.android.accessibility.utils.Performance.EventId::class.java)
    method.isAccessible = true
    method.invoke(processor, 0, interpretation, null)
    val pending = VoiceCommandProcessor::class.java.getDeclaredField("pendingConfirmationAction").apply { isAccessible = true }
    assertNotNull(pending.get(processor))
    processor.cancelAllWork()
    assertNull(pending.get(processor))
    assertFalse(processor.hasPendingWork())
  }

  @Test fun disabledConfirmationsExecuteOnceWithoutOpeningVoiceConfirmation() {
    val (service, processor) = processor()
    val prefs = com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(service)
    prefs.edit().putBoolean("pref_assistant_confirm_before_send", false).commit()
    var accepted = 0
    var rejected = 0
    processor.setConfirmationSession(null)
    assertTrue(processor.requestConfirmationFromAssistant("Gửi?", { accepted++ }, { rejected++ }))
    assertEquals(1, accepted)
    assertEquals(0, rejected)
    assertFalse(processor.hasPendingWork())
    val method = VoiceCommandProcessor::class.java.getDeclaredMethod("requestConfirmationText",
      String::class.java, Runnable::class.java, Runnable::class.java).apply { isAccessible = true }
    method.invoke(processor, "Xóa?", Runnable { accepted++ }, Runnable { rejected++ })
    assertEquals(2, accepted)
    processor.cancelAllWork()
    assertEquals(0, rejected)
    assertEquals(2, accepted)
  }

  @Test fun disablingActionConfirmationStillAllowsAskingForMissingInformation() {
    val (service, processor) = processor()
    com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(service)
      .edit().putBoolean("pref_assistant_confirm_before_send", false).commit()
    var answer: String? = null
    assertTrue(processor.requestAnswerFromAssistant("Gửi cho ai?") { answer = it })
    assertNull(answer)
    assertTrue(processor.handleSpeechCommand("Lê Văn Giang", false))
    assertEquals("Lê Văn Giang", answer)
    processor.cancelAllWork()
  }

  @Test fun basicQuestionsRunDirectlyWithoutAnAssistantPluginOrAiConfiguration() {
    val (_, processor) = processor()
    try {
      assertTrue(processor.handleDirectFromAssistant("Bây giờ là mấy giờ?"))
      assertTrue(processor.handleDirectFromAssistant("Ngày mai là thứ mấy?"))
      assertTrue(processor.handleDirectFromAssistant("hai cộng ba bằng bao nhiêu"))
      assertFalse(processor.hasPendingWork())
      val ai = VoiceCommandProcessor::class.java.getDeclaredField("aiCommand").apply { isAccessible = true }
      assertNull(ai.get(processor))
    } finally {
      processor.cancelAllWork()
    }
  }

  private fun processor(): Pair<TalkBackService, VoiceCommandProcessor> {
    PluginShadow.pending = false
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    ActiveServiceShadow.service = service
    ActiveServiceShadow.sounds.clear()
    service.setTheme(R.style.TalkBackSettings)
    val processor = VoiceCommandProcessor(service, null, null, null, null)
    processor.setPipeline(Pipeline.FeedbackReturner { true })
    processor.setConfirmationSession(object : VoiceCommandProcessor.ConfirmationSession {
      override fun requestListenAgain() {}
      override fun enableContinuousListening() {}
      override fun noteCommandRan() {}
    })
    return service to processor
  }

  @Test fun rejectionCompletesOnceWhileSilenceKeepsTheConfirmationPending() {
    val (_, processor) = processor()
    var accepted = 0
    var rejected = 0
    assertTrue(processor.requestConfirmationFromAssistant("Gửi?", { accepted++ }, { rejected++ }))
    assertTrue(processor.handleSpeechCommand("không", false))
    processor.onAnswerListening()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(80))
    assertEquals(0, accepted)
    assertEquals(1, rejected)
    assertTrue(processor.requestConfirmationFromAssistant("Gửi?", { accepted++ }, { rejected++ }))
    processor.onAnswerListening()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
    assertEquals(1, rejected)
    assertTrue(processor.handleSpeechCommand("chính xác", false))
    assertEquals(1, accepted)
    processor.cancelAllWork()
    assertEquals(1, rejected)
  }

  @Test fun partialCannotConsumeAConfirmationOrPerformALegacyCommand() {
    val (_, processor) = processor()
    var accepted = false
    processor.requestConfirmationFromAssistant("Gửi?", { accepted = true }, {})
    assertFalse(processor.handleSpeechCommand("có", true))
    assertFalse(accepted)
    assertFalse(processor.handleSpeechCommand("xóa", true))
    assertTrue(processor.handleSpeechCommand("có", false))
    assertTrue(accepted)
    processor.cancelAllWork()
  }

  @Test fun stopRemovesPendingAnswerMicrophoneStart() {
    val (service, processor) = processor()
    var listens = 0
    val performer = object : SpeechRecognizerPerformer(service, 10000, true) {
      override fun doListening() { listens++ }
    }
    val actor = VoiceCommandActor(service, processor, null, performer)
    actor.setPipeline(Pipeline.FeedbackReturner { true })
    processor.requestConfirmationFromAssistant("Gửi?", {}, {})
    actor.stopListening()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
    assertEquals(0, listens)
  }

  @Test fun manualInputStopsContinuousListeningAndRemovesEveryQueuedRestart() {
    val (service, processor) = processor()
    var starts = 0
    var cancels = 0
    val performer = object : SpeechRecognizerPerformer(service, 10000, true) {
      override fun doListening() { starts++ }
      override fun cancelListening() { cancels++ }
    }
    val actor = VoiceCommandActor(service, processor, null, performer)
    actor.setPipeline(Pipeline.FeedbackReturner { true })
    fun field(name: String) = VoiceCommandActor::class.java.getDeclaredField(name).apply { isAccessible = true }
    field("continuousActive").setBoolean(actor, true)
    field("awaitingAnswer").setBoolean(actor, true)
    field("relistenRequested").setBoolean(actor, true)
    val main = field("mainHandler").get(actor) as android.os.Handler
    main.postDelayed(field("continuousRelisten").get(actor) as Runnable, 200)
    main.postDelayed(field("answerRelisten").get(actor) as Runnable, 200)
    val answers = mutableListOf<String?>()
    assertTrue(processor.requestAnswerFromAssistant("Trả lời?", { answers.add(it) }))
    actor.onUserInteraction()
    assertEquals(listOf<String?>(null), answers)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    assertFalse(field("continuousActive").getBoolean(actor))
    assertFalse(field("awaitingAnswer").getBoolean(actor))
    assertFalse(field("relistenRequested").getBoolean(actor))
    assertEquals(1, cancels)
    assertEquals(0, starts)
  }

  @Test fun syntheticGesturesDoNotStopContinuousListeningButTheNextManualTouchDoes() {
    val (service, processor) = processor()
    var cancels = 0
    val performer = object : SpeechRecognizerPerformer(service, 10000, true) {
      override fun cancelListening() { cancels++ }
    }
    val actor = VoiceCommandActor(service, processor, null, performer)
    actor.setPipeline(Pipeline.FeedbackReturner { true })
    val continuous = VoiceCommandActor::class.java.getDeclaredField("continuousActive").apply { isAccessible = true }
    continuous.setBoolean(actor, true)
    val token = com.google.android.accessibility.talkback.gesture.SyntheticTouches.beginDispatch(400)
    try {
      actor.onUserInteraction()
      assertTrue(continuous.getBoolean(actor))
      assertEquals(0, cancels)
    } finally {
      com.google.android.accessibility.talkback.gesture.SyntheticTouches.endDispatch(token)
    }
    actor.onUserInteraction()
    assertFalse(continuous.getBoolean(actor))
    assertEquals(1, cancels)
    actor.onUserInteraction()
    assertEquals(1, cancels)
  }

  @Test fun manualCancellationInvalidatesPluginRecoveryBeforeItsRejectionCallback() {
    val (_, processor) = processor()
    PluginShadow.pending = true
    var resumed = false
    assertTrue(processor.requestConfirmationFromAssistant("Thử lại?", {}, {
      if (PluginShadow.pending) {
        resumed = true
        processor.requestAnswerFromAssistant("Bạn muốn đổi thế nào?") {}
      }
    }))
    processor.cancelAllWork()
    assertFalse(resumed)
    assertFalse(processor.hasPendingWork())
  }

  @Test fun cancellingAFreeAnswerReportsNullOnce() {
    val (_, processor) = processor()
    val answers = mutableListOf<String?>()
    assertTrue(processor.requestAnswerFromAssistant("Ở đâu?") { answers += it })
    processor.cancelAllWork()
    processor.cancelAllWork()
    assertEquals(listOf<String?>(null), answers)
  }

  @Test fun cancellationCannotBecomeTheBodyOfAnAwaitedMessage() {
    val (_, processor) = processor()
    val stage = VoiceCommandProcessor::class.java.getDeclaredField("messageStage").apply { isAccessible = true }
    stage.setInt(processor, 1)
    assertTrue(processor.handleSpeechCommand("không làm nữa", false))
    assertEquals(0, stage.getInt(processor))
    assertFalse(processor.hasPendingWork())
  }

  @Test fun cancellingBeforeMicrophoneReadyRestoresSpeechAndRemovesGreetingStart() {
    val (service, processor) = processor()
    var starts = 0
    val performer = object : SpeechRecognizerPerformer(service, 10000, true) {
      override fun doListening() { starts++ }
    }
    val actions = mutableListOf<Feedback.Speech.Action>()
    val actor = VoiceCommandActor(service, processor, null, performer)
    actor.setPipeline(Pipeline.FeedbackReturner { feedback ->
      feedback.failovers().mapNotNull { it.speech()?.action() }.forEach(actions::add)
      true
    })
    actor.getSpeechPermissionAndListen(false)
    actor.stopListening()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    assertEquals(listOf(Feedback.Speech.Action.SILENCE, Feedback.Speech.Action.UNSILENCE), actions)
    assertEquals(0, starts)
  }

  @Test fun aFailedLegacyNavigationReportsErrorInsteadOfSuccess() {
    val (service, processor) = processor()
    com.google.android.accessibility.utils.FormFactorUtils.initialize(service)
    var attempts = 0
    processor.setPipelineInterpretationReceiver(Pipeline.InterpretationReceiver { _, _, _, _ ->
      attempts++
      false
    })
    val legacy = VoiceCommandProcessor::class.java.getDeclaredMethod("handleLegacyCommands",
      String::class.java, com.google.android.accessibility.utils.Performance.EventId::class.java)
      .apply { isAccessible = true }
    val command = VoiceCommandPoliteness.clean(
      VoiceCommandActor.commandText(service.getString(R.string.voice_commands_notifications)))
    assertEquals(true, legacy.invoke(processor, command, null))
    assertEquals(1, attempts)
    assertEquals(listOf(R.raw.asst_error), ActiveServiceShadow.sounds)
  }

  @Test fun anAnsweredBasicQueryReportsOneSuccessfulTurn() {
    val (_, processor) = processor()
    assertTrue(processor.handleDirectFromAssistant("mấy giờ rồi"))
    assertEquals(listOf(R.raw.asst_success), ActiveServiceShadow.sounds)
  }

  @Test fun typedCancelLeavesTheTerminalCueWithThePendingPlugin() {
    val (_, processor) = processor()
    PluginShadow.pending = true
    assertTrue(processor.handleSpeechCommand("hủy", false))
    assertFalse(PluginShadow.pending)
    assertEquals(listOf(R.raw.asst_cancel), ActiveServiceShadow.sounds)
  }

  @Test fun permissionPromptAndDenialCannotLeaveSpeechMuted() {
    val (service, processor) = processor()
    val actions = mutableListOf<Feedback.Speech.Action>()
    val actor = VoiceCommandActor(service, processor, null, SpeechRecognizerPerformer(service, 10000, true))
    actor.setPipeline(Pipeline.FeedbackReturner { feedback ->
      feedback.failovers().mapNotNull { it.speech()?.action() }.forEach(actions::add)
      true
    })
    actor.getSpeechPermissionAndListen(false)
    actor.onFeedbackEvent(SpeechRecognizerPerformer.SpeechRecognizerRequester.EVENT_MIC_PERMISSION_REQUESTED)
    actor.onFeedbackEvent(SpeechRecognizerPerformer.SpeechRecognizerRequester.EVENT_MIC_PERMISSION_NOT_GRANTED)
    actor.stopListening()
    assertEquals(listOf(Feedback.Speech.Action.SILENCE, Feedback.Speech.Action.UNSILENCE), actions)
  }
  @Test fun explainingOrMisrecognizingAConfirmationDoesNotRejectThePendingAction() {
    val (_, processor) = processor()
    var accepted = 0
    var rejected = 0
    processor.requestConfirmationFromAssistant("Nhấn Tìm kiếm?", { accepted++ }, { rejected++ })
    assertTrue(processor.handleSpeechCommand("Nhấn cái đấy để làm gì", false))
    assertTrue(processor.handleSpeechCommand("<<unk>>", false))
    assertEquals(0, accepted)
    assertEquals(0, rejected)
    assertTrue(processor.handleSpeechCommand("ok", false))
    assertEquals(1, accepted)
    assertEquals(0, rejected)
    processor.cancelAllWork()
  }

  @Test fun dialogueTimeoutDoesNotInterruptALongSpokenAnswer() {
    val (_, processor) = processor()
    var accepted = 0
    var rejected = 0
    processor.setConfirmationSession(object : VoiceCommandProcessor.ConfirmationSession {
      override fun requestListenAgain() {}
      override fun enableContinuousListening() {}
      override fun noteCommandRan() {}
      override fun isListening(): Boolean = true
    })
    processor.requestConfirmationFromAssistant("Nhấn Tìm kiếm?", { accepted++ }, { rejected++ })
    processor.onAnswerListening()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(40))
    assertEquals(0, accepted)
    assertEquals(0, rejected)
    assertTrue(processor.handleSpeechCommand("chính xác", false))
    assertEquals(1, accepted)
    processor.cancelAllWork()
  }

}

