package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskEngineTest {
  private class Host : TaskHost {
    var observation: ((Result<TaskScreen>) -> Unit)? = null
    var answer: ((Result<String>) -> Unit)? = null
    var lastPrompt = ""
    var execution: ((TaskExecution) -> Unit)? = null
    var performed = 0
    var cancellations = 0
    var autoConfirm = true
    var confirmation: ((Boolean) -> Unit)? = null
    var question: ((String?) -> Unit)? = null
    var clock = 0L
    override fun confirm(question: String, done: (Boolean) -> Unit) {
      if (autoConfirm) done(true) else confirmation = done
    }
    override fun ask(question: String, done: (String?) -> Unit) { this.question = done }
    override fun monotonicMillis(): Long = clock
    override fun observe(done: (Result<TaskScreen>) -> Unit) { observation = done }
    override fun plan(prompt: String, done: (Result<String>) -> Unit) { lastPrompt = prompt; answer = done }
    override fun execute(screen: TaskScreen, step: TaskStep, done: (TaskExecution) -> Unit) { performed++; execution = done }
    override fun changed(state: TaskState, message: String) { }
    override fun cancelOperations() { cancellations++ }
    fun screen(value: TaskScreen) { val next = observation!!; observation = null; next(Result.success(value)) }
    fun reply(value: String) { val next = answer!!; answer = null; next(Result.success(value)) }
  }

  private val screen = TaskScreen(1, "player", "Cài đặt", "before", listOf(
    TaskNode("n0", "Phụ đề", "captions", "Switch", setOf("click"), false),
    TaskNode("n1", "Gửi", "send", "Button", setOf("click")),
  ))

  @Test fun aLateConfirmationCannotResumeACancelledTask() {
    val host = Host().apply { autoConfirm = false }
    val engine = TaskEngine(host, emptyList())
    engine.start("Gửi tin")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"click","node":"n1","sensitive":false}""")
    engine.cancel()
    host.confirmation!!(true)
    assertEquals(0, host.performed)
    assertEquals(TaskState.CANCELLED, engine.state)
  }

  @Test fun activeTimeIsBoundedAndConfirmationTimeIsExcluded() {
    val host = Host().apply { autoConfirm = false }
    val engine = TaskEngine(host, emptyList())
    engine.start("Gửi tin")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"click","node":"n1"}""")
    host.clock = 700_000
    host.confirmation!!(true)
    assertEquals(1, host.performed)
    host.clock += 600_001
    host.execution!!(TaskExecution.PERFORMED)
    assertEquals(TaskState.ASKING, engine.state)
  }

  @Test fun unverifiedInputCannotAdvanceToTheSendStep() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    val editor = TaskNode("edit", "Tin nhắn", "editor", "EditText", setOf("set_text"), text = "")
    val original = screen.copy(nodes = listOf(editor, screen.nodes[1]))
    engine.start("Nhập xin chào rồi nhấn Gửi")
    host.screen(original)
    host.reply("""{"snapshot":1,"steps":[{"action":"set_text","label":"Tin nhắn","text":"xin chào"},{"action":"click","label":"Gửi"}]}""")
    host.execution!!(TaskExecution.PERFORMED)
    repeat(3) { host.screen(original.copy(id = it + 2L)) }
    assertEquals(1, host.performed)
    assertEquals(TaskState.PLANNING, engine.state)
    assertTrue(host.lastPrompt.contains("not verified"))
  }

  @Test fun imeSendCanFinishAfterTheVerifiedDraftAppearsInTheConversation() {
    checkMessageSubmission(TaskOperation.PRESS_ENTER, "Tin nhắn")
  }

  @Test fun aSendButtonWithMultipleAccessibilityLabelsRecordsTheVerifiedDraft() {
    checkMessageSubmission(TaskOperation.CLICK, "Gửi; SMS")
  }

  private fun checkMessageSubmission(operation: TaskOperation, sendLabel: String) {
    val host = Host()
    val engine = TaskEngine(host, listOf(TaskApp("messages", "Tin nhắn")))
    val editor = TaskNode("edit", "Tin nhắn", "editor", "EditText", setOf("set_text", "press_enter"), text = "")
    val button = TaskNode("send", sendLabel, "send", "Button", setOf("click"))
    val original = TaskScreen(1, "messages", "Lan", "empty", listOf(editor, button), windowId = 9)
    engine.start("Vui lòng mở Tin nhắn rồi gửi xin chào cho Lan")
    host.screen(original)
    host.reply("""{"action":"set_text","node":"edit","text":"xin chào"}""")
    host.execution!!(TaskExecution.PERFORMED)
    val typed = original.copy(id = 2, fingerprint = "typed", nodes = listOf(editor.copy(text = "xin chào"), button))
    host.screen(typed)
    val target = if (operation == TaskOperation.PRESS_ENTER) "edit" else "send"
    host.reply("""{"action":"${operation.wire}","node":"$target"}""")
    host.execution!!(TaskExecution.PERFORMED)
    val sent = original.copy(id = 3, fingerprint = "sent", nodes = original.nodes +
      TaskNode("body", "xin chào", "body", "TextView", emptySet(), text = "xin chào"))
    host.screen(sent)
    host.reply("""{"action":"done","node":"body","evidence":"xin chào","message":"Đã gửi tin nhắn cho Lan"}""")
    host.screen(sent.copy(id = 4))
    assertEquals(TaskState.FINISHED, engine.state)
    assertEquals(2, host.performed)
  }

  @Test fun anImeActionInAnotherAppCannotSubmitAnOldVerifiedDraft() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    val editor = TaskNode("edit", "Tin nhắn", "editor", "EditText", setOf("set_text", "press_enter"), text = "")
    val original = TaskScreen(1, "messages", "Lan", "empty", listOf(editor), windowId = 9)
    engine.start("Gửi tin nhắn xin chào cho Lan")
    host.screen(original)
    host.reply("""{"action":"set_text","node":"edit","text":"xin chào"}""")
    host.execution!!(TaskExecution.PERFORMED)
    val typed = original.copy(id = 2, fingerprint = "typed", nodes = listOf(editor.copy(text = "xin chào")))
    host.screen(typed)
    host.reply("""{"action":"wait"}""")
    host.execution!!(TaskExecution.PERFORMED)
    val unrelated = typed.copy(id = 3, packageName = "other.app", windowId = 10)
    host.screen(unrelated)
    host.reply("""{"action":"press_enter","node":"edit"}""")
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(unrelated.copy(id = 4, fingerprint = "results", nodes = listOf(editor,
      TaskNode("body", "xin chào", "body", "TextView", emptySet(), text = "xin chào"))))
    repeat(2) {
      host.reply("""{"action":"done","node":"body","evidence":"xin chào","message":"Đã gửi"}""")
    }
    assertEquals(TaskState.ASKING, engine.state)
  }

  @Test fun aCombinedSendGoalCannotAnswerSuccessfullyAfterOnlyOpeningTheApp() {
    val host = Host()
    val engine = TaskEngine(host, listOf(TaskApp("messages", "Tin nhắn")))
    val current = TaskScreen(1, "messages", "Lan", "empty", listOf(
      TaskNode("send", "Gửi", "send", "Button", setOf("click"))))
    engine.start("Vui lòng mở Tin nhắn rồi gửi xin chào cho Lan")
    host.screen(current)
    repeat(2) {
      host.reply("""{"action":"answer","node":"send","evidence":"Gửi","message":"Đã gửi"}""")
    }
    assertEquals(TaskState.ASKING, engine.state)
    assertEquals(0, host.performed)
  }

  @Test fun aQuestionOutsideTheOldPhraseListCanBeAnswered() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Âm thanh truyền trong nước nhanh hơn trong không khí không?")
    host.screen(screen)
    host.reply("""{"action":"answer","message":"Có, âm thanh truyền trong nước nhanh hơn."}""")
    assertEquals(TaskState.FINISHED, engine.state)
    assertEquals(0, host.performed)
  }

  @Test fun aMixedGoalCanAnswerAfterVerifiedActions() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Bật phụ đề rồi cho tôi biết trạng thái")
    host.screen(screen)
    host.reply("""{"action":"click","node":"n0"}""")
    host.execution!!(TaskExecution.PERFORMED)
    val after = screen.copy(id = 2, fingerprint = "enabled", nodes = listOf(screen.nodes[0].copy(checked = true)))
    host.screen(after)
    host.reply("""{"snapshot":2,"action":"answer","node":"n0","evidence":"Phụ đề","checked":true,"message":"Phụ đề đang bật."}""")
    assertEquals(TaskState.PLANNING, engine.state)
    host.screen(after.copy(id = 3))
    assertEquals(TaskState.FINISHED, engine.state)
    assertEquals("Phụ đề đang bật.", engine.message)
  }

  @Test fun answeringCannotBypassAnUnverifiedAction() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Bật phụ đề rồi giải thích phụ đề là gì")
    host.screen(screen)
    repeat(2) { host.reply("""{"action":"answer","message":"Đã bật phụ đề."}""") }
    assertEquals(TaskState.ASKING, engine.state)
    assertEquals(0, host.performed)
  }

  @Test fun aLateMixedAnswerVerificationCannotFinishACancelledTask() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Bật phụ đề rồi trả lời")
    val enabled = screen.copy(nodes = listOf(screen.nodes[0].copy(checked = true)))
    host.screen(enabled)
    host.reply("""{"action":"answer","node":"n0","evidence":"Phụ đề","checked":true,"message":"Phụ đề đang bật."}""")
    val verify = host.observation!!
    engine.cancel()
    verify(Result.success(enabled))
    assertEquals(TaskState.CANCELLED, engine.state)
  }

  @Test fun conversationalAnswersDoNotOpenAnUnrelatedApplication() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Bạn biết xem tử vi không")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"answer","message":"Tôi có thể giải thích các khái niệm tử vi."}""")
    assertEquals(TaskState.FINISHED, engine.state)
    assertEquals(0, host.performed)
  }

  @Test fun currentInformationCannotBeAnsweredWithoutASource() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Tỷ giá hôm nay bao nhiêu")
    host.screen(screen)
    repeat(2) {
      host.reply("""{"snapshot":1,"action":"answer","message":"Một đô la bằng 100 đồng."}""")
    }
    assertEquals(TaskState.ASKING, engine.state)
    assertEquals(0, host.performed)
  }

  @Test fun correctionsRetainThePreviousSourceRequirement() {
    val host = Host()
    val engine = TaskEngine(host, emptyList(), listOf("User requested: Địa chỉ Viettel ở Hà Nội"))
    engine.start("Không, tôi muốn biết ở Hồ Chí Minh")
    host.screen(screen)
    repeat(2) { host.reply("""{"action":"answer","message":"Địa chỉ tham khảo."}""") }
    assertEquals(TaskState.ASKING, engine.state)
  }

  @Test fun typingIsVerifiedEvenWhenTheOldTextWasTheFieldLabel() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    val editor = TaskNode("edit", "Cũ", "editor", "EditText", setOf("set_text"), text = "Cũ")
    engine.start("Nhập Mới")
    host.screen(screen.copy(nodes = listOf(editor)))
    host.reply("""{"snapshot":1,"action":"set_text","node":"edit","text":"Mới"}""")
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(screen.copy(id = 2, nodes = listOf(editor.copy(text = "Mới", label = "Mới"))))
    assertEquals(TaskState.PLANNING, engine.state)
    assertFalse(host.lastPrompt.contains("not verified"))
  }

  @Test fun completesOnlyAfterANewScreenAndFreshCompletionVerification() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Bật phụ đề")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"click","node":"n0"}""")
    host.execution!!(TaskExecution.PERFORMED)
    val after = screen.copy(id = 2, fingerprint = "after", nodes = listOf(screen.nodes[0].copy(checked = true)))
    host.screen(after)
    host.reply("""{"snapshot":2,"action":"done","node":"n0","evidence":"Phụ đề","checked":true,"message":"Đã bật phụ đề"}""")
    assertEquals(TaskState.PLANNING, engine.state)
    host.screen(after.copy(id = 3))
    assertEquals(TaskState.FINISHED, engine.state)
    assertEquals(1, host.performed)
  }

  @Test fun changedScreenInvalidatesAiCompletion() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Đến phần phụ đề")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"done","node":"n0","evidence":"Phụ đề","checked":false,"message":"Đã đến"}""")
    host.screen(screen.copy(id = 2, fingerprint = "different"))
    assertEquals(TaskState.OBSERVING, engine.state)
  }

  @Test fun userCancellationStopsTheLoopAndIgnoresTheLateAiReply() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Bật phụ đề")
    host.screen(screen)
    engine.cancel()
    host.reply("""{"snapshot":1,"action":"click","node":"n0"}""")
    assertEquals(0, host.performed)
    assertEquals(TaskState.CANCELLED, engine.state)
  }

  @Test fun aRiskySingleStepWaitsForExplicitConfirmation() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    host.autoConfirm = false
    engine.start("Gửi tin")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"click","node":"n1","sensitive":false}""")
    assertEquals(0, host.performed)
    assertEquals(TaskState.CONFIRMING, engine.state)
    host.confirmation!!(true)
    assertEquals(1, host.performed)
    assertEquals(TaskState.EXECUTING, engine.state)
  }

  @Test fun cancelledActionCallbacksCannotStartAnotherObservation() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Bật phụ đề")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"click","node":"n0"}""")
    engine.cancel()
    host.execution!!(TaskExecution.PERFORMED)
    assertEquals(TaskState.CANCELLED, engine.state)
    assertFalse(engine.busy)
  }

  @Test fun unchangedScreenIsReportedForReplanningInsteadOfFailing() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Bật phụ đề")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"click","node":"n0"}""")
    host.execution!!(TaskExecution.PERFORMED)
    repeat(3) { host.screen(screen.copy(id = it + 2L)) }
    assertEquals(1, host.performed)
    assertEquals(TaskState.PLANNING, engine.state)
    host.reply("""{"snapshot":4,"action":"wait"}""")
    host.execution!!(TaskExecution.PERFORMED)
    assertEquals(2, host.performed)
    assertEquals(TaskState.OBSERVING, engine.state)
  }

  @Test fun theLoopAsksBeforeContinuingAfterFortySteps() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Chờ kết quả")
    repeat(40) { index ->
      val id = index + 1L
      host.screen(screen.copy(id = id, fingerprint = "screen-$index"))
      host.reply("""{"snapshot":$id,"action":"wait"}""")
      host.execution!!(TaskExecution.PERFORMED)
    }
    assertEquals(40, host.performed)
    assertEquals(TaskState.ASKING, engine.state)
  }

  @Test fun aSequenceExecutesItsStepsInOrderThenReplanningContinues() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Mở phần phụ đề")
    host.screen(screen)
    host.reply("""{"snapshot":1,"steps":[{"action":"click","label":"Phụ đề"},{"action":"click","label":"Cài đặt"}]}""")
    assertEquals(1, host.performed)
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(screen.copy(id = 2, fingerprint = "after-1"))
    assertEquals(2, host.performed)
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(screen.copy(id = 3, fingerprint = "after-2"))
    assertEquals(TaskState.PLANNING, engine.state)
  }

  @Test fun aRiskySequenceStepWaitsForExplicitConfirmation() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    host.autoConfirm = false
    engine.start("Gửi tin")
    host.screen(screen)
    host.reply("""{"snapshot":1,"steps":[{"action":"click","label":"Gửi"}]}""")
    assertEquals(0, host.performed)
    host.confirmation!!(true)
    assertEquals(1, host.performed)
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(screen.copy(id = 2, fingerprint = "after"))
    assertEquals(TaskState.PLANNING, engine.state)
  }

  @Test fun anAskReplyWaitsAndReplansWithTheAnswer() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Làm gì đó")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"ask","message":"Bạn muốn gì?"}""")
    assertEquals(TaskState.ASKING, engine.state)
    host.question!!("Bật phụ đề")
    assertEquals(TaskState.OBSERVING, engine.state)
    host.screen(screen)
    assertTrue(host.lastPrompt.contains("Bật phụ đề"))
  }

  @Test fun invalidReplyIsRetriedOnceWithFormatFeedbackThenExecutes() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Mở YouTube tìm kiếm")
    host.screen(screen)
    host.reply("""{"snapshot":1,"steps":[{"action":"set_text","text":"x"}]}""")
    assertEquals(TaskState.PLANNING, engine.state)
    assertTrue(host.lastPrompt.contains("nhãn hiển thị"))
    host.reply("""{"snapshot":1,"action":"click","node":"n0"}""")
    assertEquals(1, host.performed)
  }

  @Test fun twoInvalidRepliesAskForRecoveryWithoutClaimingSuccess() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Mở YouTube tìm kiếm")
    host.screen(screen)
    host.reply("""{"snapshot":1,"steps":[{"action":"set_text","text":"x"}]}""")
    assertEquals(TaskState.PLANNING, engine.state)
    host.reply("""{"snapshot":1,"steps":[{"action":"set_text","text":"x"}]}""")
    assertEquals(TaskState.ASKING, engine.state)
    assertTrue(engine.message.startsWith("Không thực hiện được phản hồi AI."))
    assertTrue(engine.message.contains("nhãn"))
  }

  @Test fun truncatedSequenceExecutesItsPrefixThenReplans() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Mở YouTube tìm kiếm")
    host.screen(screen)
    host.reply("""{"snapshot":1,"steps":[{"action":"click","label":"Phụ đề"},{"action":"set_text","text":"x"}]}""")
    assertEquals(1, host.performed)
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(screen.copy(id = 2, fingerprint = "after"))
    assertEquals(TaskState.PLANNING, engine.state)
  }

  @Test fun staleTargetsAreObservedAgainWithoutRepeatingTheOldDecision() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Bật phụ đề")
    host.screen(screen)
    host.reply("""{"snapshot":1,"action":"click","node":"n0"}""")
    host.execution!!(TaskExecution.STALE)
    assertEquals(TaskState.OBSERVING, engine.state)
    host.screen(screen.copy(id = 2, fingerprint = "new"))
    assertEquals(TaskState.EXECUTING, engine.state)
    assertEquals(2, host.performed)
    assertEquals(null, host.answer)
  }
  @Test fun recoveryResumesTheOriginalRequestAndIgnoresLateAnswersAfterCancel() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Mở phần phụ đề")
    host.observation!!(Result.failure(IllegalStateException("Không đọc được")))
    assertEquals(TaskState.ASKING, engine.state)
    host.question!!("chính xác")
    assertEquals(TaskState.OBSERVING, engine.state)
    assertEquals("Mở phần phụ đề", engine.goal)
    host.observation!!(Result.failure(IllegalStateException("Không đọc được")))
    val late = host.question!!
    engine.cancel()
    late("có")
    assertEquals(TaskState.CANCELLED, engine.state)
  }

  @Test fun aDateQuestionCannotBecomeAnAppNavigationPlan() {
    val host = Host()
    val engine = TaskEngine(host, listOf(TaskApp("settings", "Cài đặt")))
    engine.start("Thế ngày kia là thế mấy")
    host.screen(screen)
    repeat(2) { host.reply("""{"action":"open_app","package":"settings"}""") }
    assertEquals(0, host.performed)
    assertEquals(TaskState.ASKING, engine.state)
  }

  @Test fun aCompleteTypingSequenceFinishesOnlyAfterTheFieldIsVerified() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    val editor = TaskNode("edit", "Nội dung", "editor", "EditText", setOf("set_text"), text = "")
    val original = screen.copy(nodes = listOf(editor))
    engine.start("Nhập xin chào")
    host.screen(original)
    host.reply("""{"snapshot":1,"complete":true,"steps":[{"action":"set_text","label":"Nội dung","text":"xin chào"}]}""")
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(original.copy(id = 2, fingerprint = "typed", nodes = listOf(editor.copy(text = "xin chào"))))
    assertEquals(TaskState.FINISHED, engine.state)
    assertEquals(null, host.answer)
    assertEquals(1, host.performed)
  }

  @Test fun anAiCompleteFlagCannotFinishWithoutTheRequestedInput() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Nhập xin chào")
    host.screen(screen)
    host.reply("""{"snapshot":1,"complete":true,"steps":[{"action":"wait"}]}""")
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(screen.copy(id = 2))
    assertEquals(TaskState.PLANNING, engine.state)
  }

}

