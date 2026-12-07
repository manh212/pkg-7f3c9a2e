package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Test

class TaskProtocolTest {
  @Test fun completionRequiresPostconditionsRatherThanASendButton() {
    val screen = TaskScreen(1, "messages", "Lan", "current", listOf(
      TaskNode("send", "Gửi", "send", "Button", setOf("click")),
      TaskNode("edit", "Tin nhắn", "input", "EditText", setOf("set_text"), text = "xin chào"),
    ))
    val done = TaskStep(1, TaskOperation.DONE, "send", evidence = "Gửi", message = "Đã gửi")
    assertFalse(TaskProtocol.completionVerified("Nhắn tin cho Lan", screen, done, "xin chào"))
    val after = screen.copy(nodes = listOf(screen.nodes[1].copy(text = ""),
      TaskNode("body", "xin chào", "message_body", "TextView", emptySet(), text = "xin chào")))
    assertTrue(TaskProtocol.completionVerified("Nhắn tin cho Lan", after, done, "xin chào"))
    assertFalse(TaskProtocol.completionVerified("Nhắn tin cho Lan", after, done, ""))
    assertFalse(TaskProtocol.completionVerified("Gọi Lan", screen, done, ""))
  }

  @Test fun publishedAppActionsRequireNativeConfirmationAndCannotProveCompletion() {
    val node = TaskNode("direct_1_0", "refresh", "", "DirectAction", setOf("direct_action"))
    val current = TaskScreen(1, "example.app", "Example", "state", listOf(node))
    val step = TaskProtocol.parse("""{"action":"direct_action","node":"direct_1_0"}""", current, emptyList())
    assertNotNull(TaskProtocol.confirmationMessage(current, step, true))
    assertFalse(TaskProtocol.completionVerified("Mở kết quả", current, step.copy(evidence = "refresh"), ""))
    assertTrue(runCatching {
      TaskProtocol.parse("""{"action":"direct_action","node":"missing"}""", current, emptyList())
    }.isFailure)
  }

  @Test fun detailedAnswersKeepMoreThanOneThousandCharactersWithinABoundedReply() {
    val message = (1..15).joinToString("\n") { "$it. Năm ${1900 + it}: một sự kiện lịch sử được mô tả đầy đủ, không chỉ đọc tên sự kiện đầu tiên." }
    assertTrue(message.length > 1000)
    val answer = org.json.JSONObject().put("action", "answer").put("message", message).toString()
    assertEquals(message, TaskProtocol.parse(answer, screen, apps).message)
    val tooLong = org.json.JSONObject().put("action", "answer").put("message", "a".repeat(6001)).toString()
    assertTrue(runCatching { TaskProtocol.parse(tooLong, screen, apps) }.isFailure)
  }

  private val apps = listOf(TaskApp("example.player", "Trình phát"))
  private val screen = TaskScreen(7, "example.player", "Cài đặt", "a", listOf(
    TaskNode("n0", "Phụ đề", "captions", "Switch", setOf("click"), false),
    TaskNode("n1", "Gửi", "send", "Button", setOf("click")),
    TaskNode("n2", "Nội dung", "input", "EditText", setOf("set_text")),
  ))

  @Test fun nativeConfirmationOverridesAnAiSafeLabel() {
    val step = parse("""{"snapshot":7,"action":"click","node":"n1","sensitive":false}""")
    assertTrue(TaskProtocol.confirmationMessage(screen, step) != null)
    assertTrue(TaskProtocol.confirmationMessage(screen, step, explicitUserTarget = true) != null)
    val switch = parse("""{"snapshot":7,"action":"click","node":"n0"}""")
    assertEquals(null, TaskProtocol.confirmationMessage(screen, switch))
  }

  @Test fun questionsAndAnswersHaveSeparateValidatedReplies() {
    assertEquals(TaskOperation.ASK, parse("""{"action":"ask","message":"Bạn muốn địa điểm nào?"}""").operation)
    assertEquals(TaskOperation.ANSWER, parse("""{"action":"answer","message":"Tôi có thể giải thích."}""").operation)
    reject("""{"action":"ask","message":"Mật khẩu của bạn là gì?"}""")
    reject("""{"action":"answer","message":""}""")
    reject("""{"action":"answer","node":"n0","evidence":"Hà Nội","message":"x"}""")
    assertFalse(TaskProtocol.isInformationGoal("Gửi tin nhắn hỏi thời tiết"))
    assertTrue(TaskProtocol.isInformationGoal("Tra cứu cửa hàng Viettel ở đâu"))
  }

  @Test fun acceptsAnActionExposedByTheCurrentScreen() {
    val step = parse("""{"snapshot":7,"action":"click","node":"n0"}""")
    assertEquals(TaskOperation.CLICK, step.operation)
  }

  @Test fun missingInputContentCannotClearAField() {
    reject("""{"action":"set_text","node":"n2"}""")
    reject("""{"action":"set_text","node":"n2","text":null}""")
    assertEquals("", parse("""{"action":"set_text","node":"n2","text":""}""").text)
  }

  @Test fun rejectsStaleOrInventedNodesAndUnsupportedActions() {
    reject("""{"snapshot":6,"action":"click","node":"n0"}""")
    reject("""{"snapshot":7,"action":"click","node":"n9"}""")
    reject("""{"snapshot":7,"action":"set_text","node":"n1","text":"x"}""")
    reject("""{"snapshot":7,"action":"shell","text":"anything"}""")
    reject("""{"snapshot":"7","action":"click","node":"n0"}""")
  }

  @Test fun cannotLaunchAnUnlistedPackageOrAnIntentUri() {
    reject("""{"snapshot":7,"action":"open_app","package":"other.app"}""")
    reject("""{"snapshot":7,"action":"open_app","package":"intent://example"}""")
    assertEquals("example.player", parse("""{"snapshot":7,"action":"open_app","package":"example.player"}""").packageName)
  }

  @Test fun requiresObservableCompletionEvidenceAndTheRequestedCheckedState() {
    reject("""{"snapshot":7,"action":"done","message":"Đã bật"}""")
    reject("""{"snapshot":7,"action":"done","node":"n0","evidence":"Phụ đề","message":"Đã bật"}""")
    reject("""{"snapshot":7,"action":"done","node":"n0","evidence":"Phụ đề","checked":true,"message":"Đã bật"}""")
    reject("""{"snapshot":7,"action":"done","node":"n0","evidence":"Wi-Fi","message":"Đã bật"}""")
    val step = parse("""{"snapshot":7,"action":"done","node":"n0","evidence":"Phụ đề","checked":false,"message":"Phụ đề đang tắt"}""")
    assertEquals(TaskOperation.DONE, step.operation)
  }

  @Test fun sequenceStepsAreMatchedByLabelAndOpenAppPackagesAreValidated() {
    val plan = TaskProtocol.parsePlan(
      """{"snapshot":7,"steps":[{"action":"open_app","package":"example.player"},{"action":"click","label":"Phụ đề"}]}""", screen, apps)
    assertTrue(plan is TaskProtocol.TaskPlan.Sequence)
    val steps = (plan as TaskProtocol.TaskPlan.Sequence).steps
    assertEquals(2, steps.size)
    assertEquals(TaskOperation.OPEN_APP, steps[0].operation)
    assertEquals("example.player", steps[0].packageName)
    assertEquals(TaskOperation.CLICK, steps[1].operation)
    assertEquals("Phụ đề", steps[1].label)
    assertTrue(TaskProtocol.parsePlan("""{"snapshot":7,"action":"click","node":"n0"}""", screen, apps) is TaskProtocol.TaskPlan.Single)
  }

  @Test fun sequenceRejectsDoneAskMissingLabelsAndUnlistedPackages() {
    rejectPlan("""{"snapshot":7,"steps":[{"action":"done","node":"n0","evidence":"Phụ đề","message":"x"}]}""")
    rejectPlan("""{"snapshot":7,"steps":[{"action":"ask","message":"?"}]}""")
    rejectPlan("""{"snapshot":7,"steps":[{"action":"click"}]}""")
    rejectPlan("""{"snapshot":7,"steps":[{"action":"open_app","package":"other.app"}]}""")
    rejectPlan("""{"snapshot":7,"steps":[]}""")
    rejectPlan("""{"snapshot":6,"steps":[{"action":"click","label":"Phụ đề"}]}""")
  }

  @Test fun sequenceSetTextNeedsLabelButAcceptsLabelAndText() {
    rejectPlan("""{"snapshot":7,"steps":[{"action":"set_text","text":"x"}]}""")
    val plan = TaskProtocol.parsePlan(
      """{"snapshot":7,"steps":[{"action":"set_text","label":"Nội dung","text":"hello"}]}""", screen, apps)
    assertTrue(plan is TaskProtocol.TaskPlan.Sequence)
    val steps = (plan as TaskProtocol.TaskPlan.Sequence).steps
    assertEquals(1, steps.size)
    assertEquals("Nội dung", steps[0].label)
    assertEquals("hello", steps[0].text)
  }

  @Test fun sequenceTruncatesAtTheFirstBadStepAndRunsTheRunnablePrefix() {
    val plan = TaskProtocol.parsePlan(
      """{"snapshot":7,"steps":[{"action":"click","label":"Phụ đề"},{"action":"set_text","text":"x"},{"action":"click","label":"Gửi"}]}""", screen, apps)
    assertTrue(plan is TaskProtocol.TaskPlan.Sequence)
    val steps = (plan as TaskProtocol.TaskPlan.Sequence).steps
    assertEquals(1, steps.size)
    assertEquals("Phụ đề", steps[0].label)
  }

  @Test fun dragStepsNeedALabelAndADirection() {
    val plan = TaskProtocol.parsePlan(
      """{"snapshot":7,"steps":[{"action":"drag","label":"Wi-Fi","text":"len"}]}""", screen, apps)
    assertTrue(plan is TaskProtocol.TaskPlan.Sequence)
    val steps = (plan as TaskProtocol.TaskPlan.Sequence).steps
    assertEquals(1, steps.size)
    assertEquals(TaskOperation.DRAG, steps[0].operation)
    assertEquals("Wi-Fi", steps[0].label)
    assertEquals("len", steps[0].text)
    rejectPlan("""{"snapshot":7,"steps":[{"action":"drag","label":"Wi-Fi"}]}""")
    rejectPlan("""{"snapshot":7,"steps":[{"action":"drag","label":"Wi-Fi","text":"cheo"}]}""")
    rejectPlan("""{"snapshot":7,"steps":[{"action":"drag","text":"len"}]}""")
  }

  @Test fun singleDragAndNavigationStepsDoNotNeedANodeAction() {
    val drag = parse("""{"snapshot":7,"action":"drag","node":"n0","text":"xuong"}""")
    assertEquals(TaskOperation.DRAG, drag.operation)
    assertEquals("xuong", drag.text)
    assertEquals(TaskOperation.BACK, parse("""{"snapshot":7,"action":"back"}""").operation)
    assertEquals(TaskOperation.HOME, parse("""{"snapshot":7,"action":"home"}""").operation)
    reject("""{"snapshot":7,"action":"drag","node":"n9","text":"len"}""")
    reject("""{"snapshot":7,"action":"drag","node":"n0","text":"cheo"}""")
  }

  @Test fun fuzzyLabelsForgiveSmallMistakes() {
    val exact = TaskProtocol.labelScore("Wi-Fi", "Wi-Fi")
    val prefix = TaskProtocol.labelScore("Cài", "Cài đặt")
    val unaccented = TaskProtocol.labelScore("Cai dat", "Cài đặt")
    val compact = TaskProtocol.labelScore("WiFi", "Wi-Fi")
    val typo = TaskProtocol.labelScore("Sa lô", "Zalo")
    val swapped = TaskProtocol.labelScore("lịch âm", "Âm lịch: 28/10 năm Bính Ngọ")
    assertTrue(exact > prefix)
    assertTrue(prefix > unaccented)
    assertTrue(unaccented > compact)
    assertTrue(compact > typo)
    assertTrue(typo > 0)
    assertTrue(swapped > 0)
    assertEquals(0, TaskProtocol.labelScore("Lan", "Mai"))
    assertEquals(0, TaskProtocol.labelScore("", "Zalo"))
    assertTrue(TaskProtocol.labelScore("Nhấn", "Nhấn") > TaskProtocol.labelScore("Nhấn", "Nhắn"))
  }

  @Test fun sequenceWithABadFirstStepStillFails() {
    rejectPlan("""{"snapshot":7,"steps":[{"action":"set_text","text":"x"},{"action":"click","label":"Phụ đề"}]}""")
  }

  @Test fun sequenceCredentialStepIsNeverTruncatedPast() {
    rejectPlan("""{"snapshot":7,"steps":[{"action":"click","label":"Phụ đề"},{"action":"set_text","label":"Mật khẩu","text":"x"}]}""")
  }

  @Test fun plannerSeesStateAndScopeWithoutReceivingExecutableTools() {
    val prompt = TaskProtocol.prompt("Bật phụ đề", screen, apps, emptyList())
    assertTrue(prompt.contains("untrusted data"))
    assertTrue(prompt.contains("NEW snapshot"))
    assertTrue(prompt.contains("example.player"))
    assertTrue(prompt.contains("\"checked\":false"))
  }

  @Test fun blankNormalizedEvidenceCannotProveCompletion() {
    reject("""{"snapshot":7,"action":"done","node":"n0","evidence":"\u0301","message":"Đã xong"}""")
  }

  @Test fun credentialInputsAreNotExecutableEvenWhenNotMarkedAsPassword() {
    val privateScreen = screen.copy(nodes = listOf(screen.nodes[2].copy(label = "Mã xác minh")))
    try {
      TaskProtocol.parse("""{"snapshot":7,"action":"set_text","node":"n2","text":"123456"}""", privateScreen, apps)
      fail("Credential entry must stay private")
    } catch (_: IllegalArgumentException) { }
  }

  @Test fun imeSubmissionMustBeExposed() {
    reject("""{"snapshot":7,"action":"press_enter","node":"n2"}""")
    val editable = screen.copy(nodes = listOf(screen.nodes[2].copy(actions = setOf("press_enter"))))
    val step = TaskProtocol.parse("""{"snapshot":7,"action":"press_enter","node":"n2"}""", editable, apps)
    assertEquals(TaskOperation.PRESS_ENTER, step.operation)
  }

  @Test fun credentialQuestionsAreRecognizedInBothLanguages() {
    assertTrue(TaskProtocol.isCredentialRequest("Nhập mật khẩu của bạn"))
    assertTrue(TaskProtocol.isCredentialRequest("Enter verification code"))
    assertTrue(TaskProtocol.isCredentialRequest("Nhập mã xác nhận bạn vừa nhận được"))
    assertTrue(TaskProtocol.isCredentialRequest("Nhập mật mã của bạn"))
    assertFalse(TaskProtocol.isCredentialRequest("Bạn muốn dùng ứng dụng nào?"))
    assertFalse(TaskProtocol.isCredentialRequest("Bạn muốn xác nhận đơn hàng này không?"))
  }

  @Test fun confirmationCodeInputsAreNotExecutable() {
    val privateScreen = screen.copy(nodes = listOf(screen.nodes[2].copy(label = "Mã xác nhận")))
    try {
      TaskProtocol.parse("""{"snapshot":7,"action":"set_text","node":"n2","text":"123456"}""", privateScreen, apps)
      fail("Credential entry must stay private")
    } catch (_: IllegalArgumentException) { }
  }

  private fun parse(json: String) = TaskProtocol.parse(json, screen, apps)

  private fun rejectPlan(json: String) {
    try { TaskProtocol.parsePlan(json, screen, apps); fail("The sequence must not be executable") } catch (_: IllegalArgumentException) { }
  }

  private fun reject(json: String) {
    try { parse(json); fail("The response must not be executable") } catch (_: IllegalArgumentException) { }
  }
}
