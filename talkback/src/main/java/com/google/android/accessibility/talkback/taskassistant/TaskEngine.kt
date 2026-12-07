package com.google.android.accessibility.talkback.taskassistant

enum class TaskState { IDLE, OBSERVING, PLANNING, EXECUTING, ASKING, CONFIRMING, PAUSED, FINISHED, FAILED, CANCELLED }

enum class TaskExecution { PERFORMED, STALE, FAILED, AMBIGUOUS }

interface TaskHost {
  fun observe(done: (Result<TaskScreen>) -> Unit)
  fun createPrompt(goal: String, screen: TaskScreen, apps: List<TaskApp>, history: List<String>): String =
    TaskProtocol.prompt(goal, screen, apps, history)
  fun plan(prompt: String, done: (Result<String>) -> Unit)
  fun resolve(screen: TaskScreen, step: TaskStep): TaskStep? = step
  fun execute(screen: TaskScreen, step: TaskStep, done: (TaskExecution) -> Unit)
  fun ask(question: String, done: (String?) -> Unit) { done(null) }
  fun confirm(question: String, done: (Boolean) -> Unit) { done(false) }
  fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L
  fun changed(state: TaskState, message: String)
  fun cancelOperations()
}

class TaskEngine(
  private val host: TaskHost,
  private val apps: List<TaskApp>,
  private val conversation: List<String> = emptyList(),
) {
  var state = TaskState.IDLE
    private set
  var goal = ""
    private set
  var message = ""
    private set
  private var generation = 0L
  private var steps = 0
  private var failures = 0
  private var parseFailures = 0
  private var targetMisses = 0
  private var unchanged = 0
  private var pendingChange: String? = null
  private var pendingSteps: ArrayDeque<TaskStep>? = null
  private var sequenceComplete = false
  private var lastPerformed: TaskStep? = null
  private val history = ArrayDeque<String>()
  private val repeated = HashMap<String, Int>()
  private var verification: TaskStep? = null
  private var verificationSource: TaskScreen? = null
  private var verificationChecks = 0
  private var elapsedActive = 0L
  private var activeSince: Long? = null
  private var verifiedDraft = ""
  private var submittedDraft = ""
  private var verifiedDraftScreen: TaskScreen? = null
  private var verifiedDraftNode: TaskNode? = null
  private var submittedDraftScreen: TaskScreen? = null

  val busy: Boolean
    get() = state in setOf(TaskState.OBSERVING, TaskState.PLANNING, TaskState.EXECUTING)

  val active: Boolean
    get() = busy || state in setOf(TaskState.PAUSED, TaskState.ASKING, TaskState.CONFIRMING)

  fun start(request: String) {
    require(request.isNotBlank() && request.length <= 4000)
    invalidate()
    goal = request.trim()
    history.clear()
    conversation.takeLast(6).forEach(::addHistory)
    repeated.clear()
    steps = 0
    failures = 0
    parseFailures = 0
    targetMisses = 0
    unchanged = 0
    pendingChange = null
    pendingSteps = null
    sequenceComplete = false
    lastPerformed = null
    verification = null
    verificationSource = null
    verificationChecks = 0
    verifiedDraft = ""
    submittedDraft = ""
    verifiedDraftScreen = null
    verifiedDraftNode = null
    submittedDraftScreen = null
    elapsedActive = 0L
    activeSince = null
    observe()
  }

  fun pause() {
    if (!active) return
    invalidate()
    pendingSteps = null
    verification = null
    verificationSource = null
    setState(TaskState.PAUSED, "Đã tạm dừng")
  }

  fun resume() {
    if (state != TaskState.PAUSED) return
    addHistory("User resumed after manual interaction. Re-evaluate the current screen and goal.")
    pendingChange = null
    unchanged = 0
    pendingSteps = null
    observe()
  }

  fun cancel() {
    invalidate()
    pendingSteps = null
    setState(TaskState.CANCELLED, "Đã hủy tác vụ")
  }

  private fun invalidate() {
    generation++
    host.cancelOperations()
  }

  private fun setState(next: TaskState, text: String) {
    val now = host.monotonicMillis()
    activeSince?.let { elapsedActive += (now - it).coerceAtLeast(0) }
    activeSince = if (next in setOf(TaskState.OBSERVING, TaskState.PLANNING, TaskState.EXECUTING)) now else null
    state = next
    message = text
    host.changed(next, text)
  }

  private fun fail(text: String) {
    invalidate()
    val question = "${text.removePrefix("Đã dừng vì ").removePrefix("Đã dừng ")}. Bạn có muốn thử tiếp không?"
    setState(TaskState.ASKING, question)
    val token = generation
    host.ask(question) { response ->
      if (token != generation || state != TaskState.ASKING) return@ask
      if (response == null) { cancel(); return@ask }
      if (AssistantLanguage.negative(response)) {
        askForDetails("Bạn muốn đổi cách thực hiện như thế nào?")
        return@ask
      }
      if (!AssistantLanguage.affirmative(response)) {
        if (goal.length + response.length > 3800) { askForDetails("Bạn muốn tiếp tục như thế nào? Hãy nói ngắn gọn"); return@ask }
        goal += "\nThông tin bổ sung: $response"
      }
      failures = 0
      parseFailures = 0
      targetMisses = 0
      steps = 0
      elapsedActive = 0L
      repeated.clear()
      pendingChange = null
      verification = null
      verificationSource = null
      addHistory("User chose to continue the unfinished task. Preserve verified completed work and recheck the current screen.")
      observe()
    }
  }

  private fun observe() {
    if (!withinBudget()) return
    setState(TaskState.OBSERVING, "Đang đọc màn hình")
    val token = ++generation
    host.observe { result ->
      if (generation != token || state != TaskState.OBSERVING) return@observe
      if (!withinBudget()) return@observe
      val screen = result.getOrElse { fail("Không đọc được màn hình. ${it.message.orEmpty()}"); return@observe }
      val pendingVerification = verification
      if (pendingVerification != null) {
        val verifiedField = if (pendingVerification.operation == TaskOperation.SET_TEXT &&
            verificationSource?.hasSameSource(screen) == true) screen.nodes.filter {
          "set_text" in it.actions && it.text == pendingVerification.text &&
            (pendingVerification.viewId.isBlank() || it.viewId == pendingVerification.viewId) &&
            (pendingVerification.viewId.isNotBlank() || pendingVerification.label.isBlank() ||
              screen.nodes.count { node -> "set_text" in node.actions } == 1 ||
              TaskProtocol.labelScore(pendingVerification.label, it.label) > 0)
        }.singleOrNull() else null
        val verified = when (pendingVerification.operation) {
          TaskOperation.OPEN_APP -> screen.packageName == pendingVerification.packageName
          TaskOperation.SET_TEXT -> verifiedField != null
          else -> true
        }
        if (!verified) {
          verificationChecks++
          if (verificationChecks < 3) { observe(); return@observe }
          verification = null
          verificationSource = null
          pendingSteps = null
          pendingChange = null
          failures++
          if (failures >= 3) { fail("Đã dừng vì chưa xác minh được kết quả thao tác"); return@observe }
          addHistory("The last ${pendingVerification.operation.wire} was not verified. Do not send, call or continue the old sequence. Recheck the intended app and input.")
          plan(screen)
          return@observe
        }
        verification = null
        verificationSource = null
        if (pendingVerification.operation == TaskOperation.SET_TEXT) {
          verifiedDraft = pendingVerification.text
          verifiedDraftScreen = screen
          verifiedDraftNode = verifiedField
        }
        verificationChecks = 0
        pendingChange = null
      }
      if (pendingChange == screen.fingerprint) {
        unchanged++
        if (unchanged < 3) { observe(); return@observe }
        pendingChange = null
        unchanged = 0
        pendingSteps = null
        addHistory("The last action did not change the screen. Try another way: a different node, wait for loading, scroll, or try a different target.")
        plan(screen)
        return@observe
      }
      if (pendingChange != null) addHistory("Observed a changed screen after the last action.")
      pendingChange = null
      unchanged = 0
      if (pendingSteps != null) executeNextSequence(screen) else plan(screen)
    }
  }

  private fun plan(screen: TaskScreen) {
    if (!withinBudget()) return
    setState(TaskState.PLANNING, "Đang chọn bước tiếp theo")
    val token = generation
    val prompt = runCatching { host.createPrompt(goal, screen, apps, history.toList()) }.getOrElse {
      fail(it.message ?: "Không chuẩn bị được dữ liệu cho AI")
      return
    }
    host.plan(prompt) { result ->
      if (token != generation || state != TaskState.PLANNING) return@plan
      if (!withinBudget()) return@plan
      val answer = result.getOrElse { fail("AI không trả lời được. ${it.message.orEmpty()}"); return@plan }
      val plan = try {
        TaskProtocol.parsePlan(answer, screen, apps).also { parsed ->
          val step = (parsed as? TaskProtocol.TaskPlan.Single)?.step
          if (AssistantLanguage.informationQuestion(goal) && !TaskProtocol.needsCurrentEvidence(goal)) {
            require(step?.operation in setOf(TaskOperation.ANSWER, TaskOperation.ASK)) {
              "Đây là câu hỏi thông tin. Hãy trả lời hoặc hỏi lại, không thao tác ứng dụng"
            }
          }
          if (step?.operation == TaskOperation.ANSWER) {
            if (!TaskProtocol.isInformationGoal(goal) || steps > 0) {
              require(step.evidence.isNotBlank() &&
                completionVerified(screen, step)) {
                "Cần kiểm chứng thao tác trước khi trả lời kết quả. Hãy dùng node, evidence và checked của kết quả hiện tại"
              }
            }
            val correction = Regex("^(khong|con|y toi la|toi muon biet)\\b").containsMatchIn(TaskProtocol.normalize(goal))
            val needsEvidence = TaskProtocol.needsCurrentEvidence(goal) ||
              correction && conversation.takeLast(2).any(TaskProtocol::needsCurrentEvidence)
            require(!needsEvidence || step.evidence.isNotBlank()) {
              "Cần đọc nguồn dữ liệu hiện tại trước khi trả lời. Hãy hỏi lại nếu thiếu địa điểm hoặc thông tin cần thiết"
            }
          }
          if (step?.operation == TaskOperation.DONE) {
            require(completionVerified(screen, step)) {
              "Chưa có kết quả đúng với yêu cầu. Hãy kiểm tra trạng thái thực tế hoặc hỏi người dùng"
            }
          }
          parseFailures = 0
        }
      } catch (e: TaskProtocol.CredentialRejectedException) {
        fail(e.message ?: "Hãy tự nhập thông tin đăng nhập trong ứng dụng")
        return@plan
      } catch (e: Exception) {
        if (parseFailures < 1) {
          parseFailures++
          addHistory("Phản hồi bị từ chối: ${e.message.orEmpty().take(300)}. Sửa đúng nguyên nhân này. Mỗi bước thao tác cần nhãn hiển thị, set_text cần nhãn và nội dung. Có thể trả ask hoặc answer cho câu hỏi.")
          plan(screen)
        } else {
          fail("Không thực hiện được phản hồi AI. ${e.message?.take(300) ?: "Phản hồi sai định dạng"}")
        }
        return@plan
      }
      when (plan) {
        is TaskProtocol.TaskPlan.Single -> {
          val step = plan.step
          when (step.operation) {
            TaskOperation.DONE -> {
              host.observe verified@ { latest ->
                if (generation != token || state != TaskState.PLANNING) return@verified
                if (!withinBudget()) return@verified
                val current = latest.getOrElse { fail("Không kiểm chứng được kết quả tác vụ"); return@verified }
                if (!screen.hasSameSource(current) || current.fingerprint != screen.fingerprint ||
                    !completionVerified(current, step)) {
                  addHistory("Screen changed before completion was verified. Re-evaluate the goal.")
                  observe()
                } else {
                  invalidate()
                  setState(TaskState.FINISHED, "Đã đối chiếu kết quả: ${step.message}")
                }
              }
            }
            TaskOperation.ANSWER -> {
              if (steps > 0 || !TaskProtocol.isInformationGoal(goal)) {
                host.observe verified@ { latest ->
                  if (generation != token || state != TaskState.PLANNING) return@verified
                  if (!withinBudget()) return@verified
                  val current = latest.getOrElse { fail("Không kiểm chứng được kết quả"); return@verified }
                  if (!screen.hasSameSource(current) || current.fingerprint != screen.fingerprint ||
                      !completionVerified(current, step)) observe() else {
                    invalidate()
                    setState(TaskState.FINISHED, step.message)
                  }
                }
              } else {
                invalidate()
                setState(TaskState.FINISHED, step.message)
              }
            }
            TaskOperation.ASK -> askForDetails(step.message)
            else -> execute(screen, step)
          }
        }
        is TaskProtocol.TaskPlan.Sequence -> {
          pendingSteps = ArrayDeque(plan.steps)
          sequenceComplete = plan.complete
          addHistory("Chuỗi ${plan.steps.size} bước đã nhận. Thực hiện lần lượt, đối chiếu từng mục trên màn hình mới.")
          executeNextSequence(screen)
        }
      }
    }
  }

  private fun executeNextSequence(screen: TaskScreen) {
    val step = pendingSteps?.removeFirstOrNull()
    if (step == null) {
      pendingSteps = null
      addHistory("Đã thực hiện xong chuỗi.")
      val last = lastPerformed
      val target = last?.let { performed -> targetNode(screen, performed) }
      val evidence = target?.let { it.text.ifBlank { it.label } }.orEmpty()
      val completion = last?.copy(operation = TaskOperation.DONE, evidence = evidence, checked = target?.checked)
      val containsQuestion = Regex("\\b(cho toi biet|tra loi|giai thich|doc|xem ket qua)\\b").containsMatchIn(TaskProtocol.normalize(goal))
      if (sequenceComplete && !containsQuestion && completion != null && completionVerified(screen, completion)) {
        invalidate()
        setState(TaskState.FINISHED, "Đã hoàn tất yêu cầu")
      } else plan(screen)
      return
    }
    execute(screen, step)
  }

  private fun execute(screen: TaskScreen, step: TaskStep) {
    if (!withinBudget()) return
    val resolved = host.resolve(screen, step)
    if (resolved == null) {
      targetMisses++
      if (targetMisses < 3) {
        if (pendingSteps == null) pendingSteps = ArrayDeque()
        pendingSteps?.addFirst(step)
        observe()
      } else {
        targetMisses = 0
        addHistory("Cannot find target ${step.label}. Remaining steps: ${pendingSteps?.joinToString { it.label + ":" + it.operation.wire }.orEmpty()}. Repair only the unfinished part; do not repeat completed steps.")
        pendingSteps = null
        plan(screen)
      }
      return
    }
    if (resolved != step) { execute(screen, resolved); return }
    targetMisses = 0
    val question = TaskProtocol.confirmationMessage(screen, step,
      explicitUserTarget = !TaskProtocol.isInformationGoal(goal) && !step.sensitive &&
        screen.nodes.any { it.id == step.node })
    if (question != null && !step.confirmed) {
      setState(TaskState.CONFIRMING, question)
      val token = generation
      host.confirm(question) { approved ->
        if (generation != token || state != TaskState.CONFIRMING) return@confirm
        if (approved) execute(screen, step.copy(confirmed = true))
        else askForDetails("Bạn muốn thực hiện bước này như thế nào?")
      }
      return
    }
    val target = if (step.node.isNotBlank()) step.node else step.label
    val signature = "${screen.fingerprint}:${step.operation}:$target:${step.packageName}"
    val attempts = (repeated[signature] ?: 0) + 1
    repeated[signature] = attempts
    if (attempts > 3) { pendingSteps = null; fail("Đã dừng vì tác vụ đang lặp lại cùng một thao tác"); return }
    setState(TaskState.EXECUTING, "Đang thực hiện bước ${steps + 1}")
    val token = generation
    host.execute(screen, step) { outcome ->
      if (generation != token || state != TaskState.EXECUTING) return@execute
      steps++
      when (outcome) {
        TaskExecution.PERFORMED -> {
          failures = 0
          lastPerformed = step
          val targetNode = targetNode(screen, step)
          val draftNode = currentDraftNode(screen)
          if (TaskProtocol.isSendGoal(goal) && draftNode != null && targetNode != null &&
              (step.operation == TaskOperation.PRESS_ENTER && targetNode.id == draftNode.id ||
                step.operation == TaskOperation.CLICK && TaskProtocol.isSendControl(targetNode))) {
            submittedDraft = verifiedDraft
            submittedDraftScreen = screen
          }
          if (step.operation == TaskOperation.SET_TEXT) {
            verifiedDraft = ""
            verifiedDraftScreen = null
            verifiedDraftNode = null
            submittedDraft = ""
            submittedDraftScreen = null
          }
          pendingChange = if (step.operation in setOf(TaskOperation.WAIT, TaskOperation.FOCUS)) null else screen.fingerprint
          verification = if (step.operation in setOf(TaskOperation.OPEN_APP, TaskOperation.SET_TEXT)) {
            step.copy(viewId = step.viewId.ifBlank { targetNode?.viewId.orEmpty() },
              packageName = if (step.operation == TaskOperation.SET_TEXT) screen.packageName else step.packageName)
          } else null
          verificationSource = if (verification != null) screen else null
          verificationChecks = 0
          addHistory("Action ${step.operation.wire} on ${screen.packageName}: ${screen.nodes.firstOrNull { it.id == step.node }?.label.orEmpty().take(160)}${step.label.take(160)}. Await observable result.")
        }
        TaskExecution.STALE -> {
          failures++
          if (pendingSteps == null) pendingSteps = ArrayDeque()
          pendingSteps?.addFirst(step.copy(confirmed = false))
          addHistory("Screen changed before action. Recheck this target on a fresh screen before continuing the remaining steps.")
        }
        TaskExecution.FAILED -> {
          failures++
          addHistory("Action failed on ${step.label}. Remaining steps: ${pendingSteps?.joinToString { it.label + ":" + it.operation.wire }.orEmpty()}. Repair only the unfinished part.")
          pendingSteps = null
        }
        TaskExecution.AMBIGUOUS -> {
          pendingSteps = null
          askForDetails("Chưa xác định được mục phù hợp. Bạn muốn thực hiện bước này như thế nào?")
          return@execute
        }
      }
      if (failures >= 3) fail("Đã dừng vì không thể thực hiện đúng thao tác") else observe()
    }
  }

  private fun targetNode(screen: TaskScreen, step: TaskStep): TaskNode? {
    screen.nodes.firstOrNull { it.id == step.node }?.let { return it }
    if (step.label.isBlank()) return null
    val candidates = screen.nodes.filter {
      step.operation.wire in it.actions && (step.viewId.isBlank() || it.viewId == step.viewId) &&
        (step.role.isBlank() || it.role == step.role)
    }
    return TaskProtocol.topScored(candidates) { TaskProtocol.labelScore(step.label, it.label) }.singleOrNull()
  }

  private fun currentDraftNode(screen: TaskScreen): TaskNode? {
    val verifiedNode = verifiedDraftNode ?: return null
    if (verifiedDraft.isBlank() || verifiedDraftScreen?.hasSameSource(screen) != true) return null
    return screen.nodes.filter {
      "set_text" in it.actions && it.text == verifiedDraft &&
        (if (verifiedNode.viewId.isNotBlank()) it.viewId == verifiedNode.viewId
        else it.role == verifiedNode.role && (it.focused || it.label == verifiedNode.label))
    }.singleOrNull()
  }

  private fun completionVerified(screen: TaskScreen, step: TaskStep): Boolean =
    TaskProtocol.completionVerified(goal, screen, step,
      submittedDraft.takeIf { submittedDraftScreen?.hasSameSource(screen) == true }.orEmpty(),
      apps, verifiedDraft.takeIf { currentDraftNode(screen) != null }.orEmpty())

  private fun addHistory(text: String) {
    history.addLast(text)
    while (history.size > 12) history.removeFirst()
  }

  private fun askForDetails(question: String) {
    setState(TaskState.ASKING, question)
    val token = generation
    host.ask(question) { response ->
      if (generation != token || state != TaskState.ASKING) return@ask
      if (response == null) { cancel(); return@ask }
      val text = response.trim()
      if (text.isEmpty()) { askForDetails(question); return@ask }
      if (goal.length + text.length + "\nThông tin bổ sung: ".length > 4000) { fail("Thông tin bổ sung quá dài"); return@ask }
      addHistory("Assistant asked: $question")
      addHistory("User clarified: $text")
      goal += "\nThông tin bổ sung: $text"
      pendingSteps = null
      observe()
    }
  }

  private fun withinBudget(): Boolean {
    val elapsed = elapsedActive + (activeSince?.let { (host.monotonicMillis() - it).coerceAtLeast(0) } ?: 0)
    if (steps < 40 && elapsed < 10 * 60_000L) return true
    fail(if (steps >= 40) "Đã dừng sau 40 bước" else "Đã dừng sau 10 phút thực hiện")
    return false
  }
}

