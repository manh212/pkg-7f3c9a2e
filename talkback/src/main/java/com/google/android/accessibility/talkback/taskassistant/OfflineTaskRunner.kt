package com.google.android.accessibility.talkback.taskassistant

import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.assistantvoice.AssistantSoundEffects
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker
import java.util.concurrent.Executor

internal class OfflineTaskRunner(
  private val service: TalkBackService,
  private val main: Handler,
  private val worker: Executor,
  private val reader: TaskScreenReader,
  private val canOperate: () -> Boolean,
  private val announce: (String) -> Unit,
  private val apps: () -> List<TaskApp> = { emptyList() },
  private val askConfirm: ((String, () -> Unit) -> Boolean)? = null,
  private val onTailHandoff: ((String) -> Unit)? = null,
  private val quickVoice: (String, (Boolean) -> Unit) -> Boolean = { command, completion ->
    service.processVoiceCommandFromAssistant(command) { completion(it) }
  },
  private val cancelQuickVoice: () -> Unit = { service.cancelVoiceCommandFromAssistant() },
) {
  private class Run(
    val steps: ArrayDeque<OfflineScreenStep>,
    val apps: List<TaskApp>,
    val tailHandoff: String? = null,
  ) {
    var deadline = 0L
    var reading = false
    var awaitingScreen = false
    var autoScrollsForStep = 0
    var waitingChecksForStep = 0
    var lastScreen: TaskScreen? = null
    var awaitingConfirmation = false
    var approval: String? = null
    var approvedTarget: Pair<TaskScreen, OfflineTaskScreen.Decision.Act>? = null
    var mediaPackage: String? = null
    var unchangedSearch: Boolean? = null
    var previousSearchResults: Set<String> = emptySet()
    var awaitingQuickVoice = false
    var quickVoiceToken = 0L
  }

  @Volatile private var run: Run? = null
  private var generation = 0L
  private val recent = ArrayDeque<String>()

  @Synchronized private fun trace(message: String) {
    val line = "run=$generation $message"
    if (recent.size >= 16) recent.removeFirst()
    recent.addLast(line)
    com.google.android.libraries.accessibility.utils.log.LogUtils.i("OfflineTask", "%s", line)
  }

  @Synchronized fun diagnostics(): String = recent.joinToString("\n", postfix = "\n")
  private val next = Runnable { run?.let(::advance) }

  val active: Boolean get() = run != null

  fun start(goal: String): Boolean {
    val command = OfflineTaskCommand.parse(goal)
    if (command != null) {
      cancel()
      val current = Run(ArrayDeque(screenSteps(command)), apps())
      trace("start steps=${current.steps.size}")
      AssistantRequestTrace.note("route=offline steps=${current.steps.size}")
      run = current
      advance(current)
      return true
    }
    val partial = OfflineTaskCommand.parsePartial(goal) ?: return false
    val steps = partial.commands.flatMap(::screenSteps)
    if (steps.isEmpty()) return false
    cancel()
    val current = Run(ArrayDeque(steps), apps(), tailHandoff = partial.remainderText)
    trace("start steps=${steps.size} tail=true")
    run = current
    advance(current)
    return true
  }

  private fun resumeSteps(
    steps: ArrayDeque<OfflineScreenStep>,
    cachedApps: List<TaskApp>,
    tailHandoff: String?,
  ) {
    if (!canOperate()) return
    cancel()
    val resumed = Run(steps, cachedApps, tailHandoff)
    run = resumed
    advance(resumed)
  }

  private fun screenSteps(command: OfflineTaskCommand): List<OfflineScreenStep> = when (command) {
    is OfflineTaskCommand.Click -> listOf(OfflineScreenStep.ClickLabel(command.label))
    is OfflineTaskCommand.Open -> listOf(OfflineScreenStep.OpenLabel(command.label))
    is OfflineTaskCommand.LongClick -> listOf(OfflineScreenStep.LongClickLabel(command.label))
    is OfflineTaskCommand.Focus -> listOf(OfflineScreenStep.FocusLabel(command.label))
    is OfflineTaskCommand.Input -> listOf(OfflineScreenStep.Input(command.text, command.label, command.append))
    is OfflineTaskCommand.ClearInput -> listOf(OfflineScreenStep.Input("", command.label, append = false))
    is OfflineTaskCommand.Toggle -> listOf(OfflineScreenStep.Toggle(command.label, command.checked),
      OfflineScreenStep.VerifyToggle(command.label, command.checked))
    is OfflineTaskCommand.Item -> listOf(OfflineScreenStep.Item(command.index, command.video))
    is OfflineTaskCommand.ScreenItem -> listOf(OfflineScreenStep.ScreenItem(command.index))
    OfflineTaskCommand.ReadScreen -> listOf(OfflineScreenStep.ReadScreen)
    is OfflineTaskCommand.Media -> listOf(OfflineScreenStep.Media(command.playing), OfflineScreenStep.VerifyMediaState(command.playing))
    is OfflineTaskCommand.Search -> listOf(OfflineScreenStep.SearchCurrent,
      OfflineScreenStep.EnterCurrentQuery(command.query), OfflineScreenStep.SubmitSearch(command.query))
    is OfflineTaskCommand.Scroll -> List(command.count) { OfflineScreenStep.Scroll(command.forward) }
    is OfflineTaskCommand.Drag -> listOf(OfflineScreenStep.Drag(command.label, command.direction))
    OfflineTaskCommand.Back -> listOf(OfflineScreenStep.SystemNav(TaskOperation.BACK))
    OfflineTaskCommand.Home -> listOf(OfflineScreenStep.SystemNav(TaskOperation.HOME))
    OfflineTaskCommand.Recents -> listOf(OfflineScreenStep.Recents)
    is OfflineTaskCommand.Wait -> listOf(OfflineScreenStep.WaitStep(command.millis))
    is OfflineTaskCommand.QuickVoice -> listOf(OfflineScreenStep.QuickVoice(command.command))
    is OfflineTaskCommand.ReadLabel -> listOf(OfflineScreenStep.ReadLabel(command.label))
    is OfflineTaskCommand.HomeWidget -> listOf(
      OfflineScreenStep.SystemNav(TaskOperation.HOME),
      OfflineScreenStep.WaitStep(450L),
      if (command.readOnly) OfflineScreenStep.ReadLabel(command.label) else OfflineScreenStep.ClickLabel(command.label),
    )
    is OfflineTaskCommand.Sequence -> command.commands.flatMap(::screenSteps)
  }

  fun event(event: AccessibilityEvent) {
    val current = run ?: return
    if (!current.awaitingScreen || current.reading) return
    when (event.eventType) {
      AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
      AccessibilityEvent.TYPE_WINDOWS_CHANGED,
      AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
      AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
      AccessibilityEvent.TYPE_VIEW_SCROLLED -> schedule(120L)
    }
  }

  fun cancel() {
    generation++
    main.removeCallbacks(next)
    val previous = run
    run = null
    if (previous?.awaitingQuickVoice == true) {
      previous.awaitingQuickVoice = false
      cancelQuickVoice()
    }
  }

  fun revise(text: String): Boolean {
    val current = run ?: return false
    val command = OfflineTaskCommand.parse(text) ?: return false
    if (current.steps.isNotEmpty()) current.steps.removeFirst()
    screenSteps(command).asReversed().forEach(current.steps::addFirst)
    current.awaitingConfirmation = false
    current.approvedTarget = null
    resetStepCounters(current)
    schedule(0L)
    return true
  }

  private fun schedule(delay: Long) {
    main.removeCallbacks(next)
    main.postDelayed(next, delay)
  }

  private fun advance(current: Run) {
    if (current.reading || current.awaitingConfirmation || current.awaitingQuickVoice || run !== current) return
    if (!canOperate()) {
      finishText(service.getString(R.string.task_offline_interrupted))
      return
    }
    val step = current.steps.firstOrNull()
    if (step == null) {
      val tail = current.tailHandoff?.trim().orEmpty()
      if (tail.isNotEmpty() && onTailHandoff != null) {
        cancel()
        val token = generation
        main.postDelayed({ if (generation == token && canOperate()) onTailHandoff.invoke(tail) }, STEP_TRANSITION_DELAY_MS)
        return
      }
      AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.SUCCESS)
      finishText(null)
      return
    }
    if (step is OfflineScreenStep.WaitStep) {
      current.steps.removeFirst()
      resetStepCounters(current)
      schedule(step.millis)
      return
    }
    if (step is OfflineScreenStep.Recents) {
      announce("Đang mở ứng dụng gần đây")
      if (!service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)) {
        finishText("Chưa mở được ứng dụng gần đây")
        return
      }
      current.steps.removeFirst()
      resetStepCounters(current)
      schedule(STEP_TRANSITION_DELAY_MS)
      return
    }
    if (step is OfflineScreenStep.Media) {
      val target = reader.setMediaPlaying(step.playing)
      if (target != null) {
        current.mediaPackage = target
        current.steps.removeFirst()
        resetStepCounters(current)
        schedule(STEP_TRANSITION_DELAY_MS)
        return
      }
    }
    if (step is OfflineScreenStep.QuickVoice) {
      current.awaitingQuickVoice = true
      val token = ++current.quickVoiceToken
      val accepted = runCatching {
        quickVoice(step.command) { succeeded ->
          main.post {
            if (run !== current || !current.awaitingQuickVoice || current.quickVoiceToken != token) return@post
            current.awaitingQuickVoice = false
            if (!succeeded || !canOperate()) {
              finishText("Chưa xác nhận được kết quả lệnh. Đã dừng các bước tiếp theo.")
              return@post
            }
            current.steps.removeFirst()
            resetStepCounters(current)
            schedule(STEP_TRANSITION_DELAY_MS)
          }
        }
      }.getOrDefault(false)
      if (!accepted) {
        finishText("Chưa thực hiện được lệnh trong chuỗi")
        return
      }
      main.postDelayed({
        if (run === current && current.awaitingQuickVoice && current.quickVoiceToken == token) {
          finishText("Lệnh chưa hoàn tất trong thời gian chờ. Đã dừng các bước tiếp theo.")
        }
      }, QUICK_VOICE_TIMEOUT_MS)
      return
    }

    if (current.deadline == 0L) current.deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MS
    if (SystemClock.uptimeMillis() >= current.deadline) {
      handleStepNotFound(current, step)
      return
    }
    current.reading = true
    current.awaitingScreen = false
    worker.execute {
      val outcome = if (run !== current || !canOperate()) {
        StepOutcome(OfflineTaskScreen.Decision.Wait)
      } else {
        runCatching { execute(current, step) }.getOrDefault(StepOutcome(OfflineTaskScreen.Decision.Unavailable))
      }
      main.post {
        if (run !== current) return@post
        current.reading = false
        outcome.statusText?.let(announce)
        if (outcome.decision != OfflineTaskScreen.Decision.Wait) trace("step=${step.javaClass.simpleName} result=${outcome.decision.javaClass.simpleName}")
        when (val decision = outcome.decision) {
          OfflineTaskScreen.Decision.Ready -> {
            if (step == OfflineScreenStep.SearchCurrent) current.unchangedSearch = null
            current.steps.removeFirst()
            resetStepCounters(current)
            val delay = if (current.steps.isNotEmpty() && needsTransitionSettle(step)) {
              STEP_TRANSITION_DELAY_MS
            } else {
              0L
            }
            schedule(delay)
          }
          is OfflineTaskScreen.Decision.Speak -> {
            announce(decision.text)
            current.steps.removeFirst()
            resetStepCounters(current)
            schedule(0L)
          }
          OfflineTaskScreen.Decision.Wait -> {
            current.waitingChecksForStep++
            current.awaitingScreen = true
            schedule(SCREEN_RECHECK_MS)
          }
          OfflineTaskScreen.Decision.Ambiguous -> handleStepNotFound(current, step)
          OfflineTaskScreen.Decision.Unavailable -> handleStepNotFound(current, step)
          is OfflineTaskScreen.Decision.Confirm -> {
            current.awaitingConfirmation = true
            current.deadline = 0L
            val accepted = askConfirm?.invoke(decision.question) {
              if (run === current && canOperate()) {
                current.approval = decision.key
                current.awaitingConfirmation = false
                schedule(0L)
              }
            } == true
            if (!accepted) finishText("Cần xác nhận thao tác trước khi tiếp tục")
          }
          is OfflineTaskScreen.Decision.Act -> error("Unresolved offline action")
        }
      }
    }
  }

  private fun handleStepNotFound(current: Run, step: OfflineScreenStep) {
    val snapshot = current.lastScreen
    val operation = when (step) {
      is OfflineScreenStep.ClickLabel, is OfflineScreenStep.OpenLabel -> TaskOperation.CLICK
      is OfflineScreenStep.LongClickLabel -> TaskOperation.LONG_CLICK
      is OfflineScreenStep.FocusLabel -> TaskOperation.FOCUS
      else -> null
    }
    val wanted = stepTargetLabel(step)
    val match = if (snapshot != null && operation != null) {
      AssistantTargets.find(snapshot, TaskStep(snapshot.id, operation, label = wanted))
        ?: OfflineTaskScreen(snapshot, current.apps).findNearMatch(step)?.let { near ->
          AssistantTargets.find(snapshot, TaskStep(snapshot.id, operation, label = near.displayLabel))
        }
    } else null
    if (match != null && snapshot != null && operation != null) {
      current.awaitingConfirmation = true
      current.deadline = 0L
      val verb = if (operation == TaskOperation.LONG_CLICK) "nhấn giữ" else if (operation == TaskOperation.FOCUS) "chuyển đến" else "nhấn"
      val question = "Mục phù hợp nhất là ${match.node.label.take(160)}. Bạn có muốn $verb mục này không?"
      val accepted = askConfirm?.invoke(question) {
        if (run === current && canOperate()) {
          current.approvedTarget = snapshot to OfflineTaskScreen.Decision.Act(
            TaskStep(snapshot.id, operation, match.node.id, snapshot.packageName,
              label = match.node.label, confirmed = true), spokenLabel = match.node.label)
          current.awaitingConfirmation = false
          resetStepCounters(current)
          schedule(0L)
        }
      } == true
      if (accepted) return
      current.awaitingConfirmation = false
    }
    finishText(notFoundMessage(step))
  }

  private fun resetStepCounters(current: Run) {
    current.deadline = 0L
    current.autoScrollsForStep = 0
    current.waitingChecksForStep = 0
  }

  private fun needsTransitionSettle(step: OfflineScreenStep): Boolean =
    step is OfflineScreenStep.ClickLabel ||
      step is OfflineScreenStep.OpenLabel ||
      step is OfflineScreenStep.LongClickLabel ||
      step is OfflineScreenStep.SystemNav ||
      step is OfflineScreenStep.Item ||
      step is OfflineScreenStep.ScreenItem ||
      step is OfflineScreenStep.SubmitSearch

  private data class StepOutcome(
    val decision: OfflineTaskScreen.Decision,
    val statusText: String? = null,
  )

  private fun execute(current: Run, step: OfflineScreenStep): StepOutcome {
    val capture = runCatching { reader.read(includeStructure = true) }.getOrNull()
      ?: return StepOutcome(OfflineTaskScreen.Decision.Wait)
    if (run !== current || !canOperate() || SystemClock.uptimeMillis() >= current.deadline) {
      return StepOutcome(OfflineTaskScreen.Decision.Wait)
    }
    current.lastScreen = capture.screen
    if (step is OfflineScreenStep.VerifyMediaState) {
      reader.mediaPlaying(current.mediaPackage ?: capture.screen.packageName, step.title)?.let { state ->
        return StepOutcome(if (state == step.playing) OfflineTaskScreen.Decision.Ready else OfflineTaskScreen.Decision.Wait)
      }
      if (current.mediaPackage != null && current.mediaPackage != capture.screen.packageName) return StepOutcome(OfflineTaskScreen.Decision.Wait)
    }
    val screen = OfflineTaskScreen(capture.screen, current.apps)
    if (step == OfflineScreenStep.SearchCurrent) {
      current.previousSearchResults = current.previousSearchResults + screen.videoResultLabels()
    }
    if (step is OfflineScreenStep.EnterCurrentQuery && current.unchangedSearch == null) {
      current.unchangedSearch = screen.queryMatches(step.query)
    }
    val approved = current.approvedTarget
    val decision = if (approved != null) {
      current.approvedTarget = null
      val previous = approved.first.nodes.firstOrNull { it.id == approved.second.step.node }
      val matches = capture.screen.nodes.filter {
        previous != null && it.label == previous.label && it.viewId == previous.viewId &&
          it.role == previous.role && it.top == previous.top && it.left == previous.left &&
          approved.second.step.operation.wire in it.actions
      }
      if (approved.first.hasSameSource(capture.screen) && matches.size == 1) {
        approved.second.copy(step = approved.second.step.copy(snapshot = capture.screen.id, node = matches.single().id))
      } else OfflineTaskScreen.Decision.Unavailable
    } else screen.decide(step)
    if (decision == OfflineTaskScreen.Decision.Wait &&
        canAutoScrollFind(step) &&
        current.waitingChecksForStep >= AUTO_SCROLL_AFTER_CHECKS &&
        current.autoScrollsForStep < MAX_AUTO_SCROLLS) {
      val scrollDecision = screen.decide(OfflineScreenStep.Scroll(forward = true))
      if (scrollDecision is OfflineTaskScreen.Decision.Act &&
          run === current && canOperate() && SystemClock.uptimeMillis() < current.deadline &&
          reader.perform(capture, scrollDecision.step)) {
        val status = if (current.autoScrollsForStep == 0) {
          val targetLabel = stepTargetLabel(step)
          if (targetLabel.isNotBlank()) "Đang cuộn tìm $targetLabel" else "Đang cuộn tìm trên màn hình"
        } else null
        current.autoScrollsForStep++
        current.waitingChecksForStep = 0
        current.deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MS
        return StepOutcome(OfflineTaskScreen.Decision.Wait, status)
      }
    }
    if (decision !is OfflineTaskScreen.Decision.Act) {
      return StepOutcome(decision)
    }
    if (run !== current || SystemClock.uptimeMillis() >= current.deadline || !canOperate()) {
      return StepOutcome(OfflineTaskScreen.Decision.Wait)
    }
    if (decision.guard != null && !reader.matches(capture, decision.guard)) {
      return StepOutcome(OfflineTaskScreen.Decision.Wait)
    }
    val question = TaskProtocol.confirmationMessage(capture.screen, decision.step, explicitUserTarget = true)
    val target = capture.screen.nodes.firstOrNull { it.id == decision.step.node }
    val contextLabels = capture.screen.nodes.filter { it.actions.isEmpty() }.take(20).map { it.label }
    val approval = listOf(capture.screen.packageName, capture.screen.title, contextLabels,
      decision.step.operation.wire, target?.label, target?.viewId, target?.role,
      target?.checked, decision.step.text).joinToString("\u0000")
    if (question != null && !decision.step.confirmed && current.approval != approval) {
      return StepOutcome(OfflineTaskScreen.Decision.Confirm(question, approval))
    }
    val quietMicClick =
      decision.step.operation == TaskOperation.CLICK && isVoiceOrMicLabel(decision.spokenLabel)
    if (quietMicClick) {
      AssistantVoiceSpeaker.get(service).stop(AssistantVoiceSpeaker.OWNER_ASSISTANT)
    }
    val performed = reader.perform(capture, decision.step) ||
      (step is OfflineScreenStep.SubmitSearch &&
        decision.step.operation == TaskOperation.PRESS_ENTER &&
        run === current && canOperate() && reader.clickSearchKey(capture, decision.step.node))
    if (!performed) return StepOutcome(OfflineTaskScreen.Decision.Wait)
    current.approval = null
    if (!quietMicClick) {
      AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.ACTION_EXEC)
    }
    decision.expectedPackage?.let { current.steps.add(1, OfflineScreenStep.VerifyApp(it)) }
    if (step is OfflineScreenStep.SubmitSearch && capture.screen.packageName == "com.google.android.youtube") {
      current.steps.add(1, OfflineScreenStep.VerifySearch(step.query,
        current.previousSearchResults + screen.videoResultLabels(), current.unchangedSearch == true))
      current.previousSearchResults = emptySet()
    }
    if (step is OfflineScreenStep.Input) {
      current.steps.add(1, OfflineScreenStep.VerifyInput(decision.step.text, step.label))
    }
    if (step is OfflineScreenStep.Item && step.video) {
      current.steps.add(1, OfflineScreenStep.VerifyMediaState(true, decision.spokenLabel))
    }
    val announcement = if (quietMicClick) null else actionAnnouncement(decision)
    return StepOutcome(OfflineTaskScreen.Decision.Ready, announcement)
  }

  private fun isVoiceOrMicLabel(label: String): Boolean {
    val folded = TaskProtocol.normalize(label)
    if (folded.isEmpty()) return false
    return folded.contains("giong noi") ||
      folded.contains("voice search") ||
      folded.contains("ghi am") ||
      folded.contains("micro") ||
      folded.contains("noi de tim") ||
      folded == "mic" ||
      folded.startsWith("mic ") ||
      folded.endsWith(" mic")
  }

  private fun actionAnnouncement(decision: OfflineTaskScreen.Decision.Act): String? {
    val label = decision.spokenLabel.trim()
    return when (decision.step.operation) {
      TaskOperation.OPEN_APP -> if (label.isNotEmpty()) "Đang mở $label" else "Đang mở ứng dụng"
      TaskOperation.CLICK -> if (label.isNotEmpty()) "Đang nhấn $label" else null
      TaskOperation.LONG_CLICK -> if (label.isNotEmpty()) "Đang nhấn giữ $label" else null
      TaskOperation.FOCUS -> if (label.isNotEmpty()) "Đã chuyển tiêu điểm đến $label" else null
      TaskOperation.SET_TEXT -> "Đang nhập nội dung"
      TaskOperation.HOME -> "Về màn hình chính"
      TaskOperation.BACK -> "Quay lại"
      else -> null
    }
  }

  private fun stepTargetLabel(step: OfflineScreenStep): String = when (step) {
    is OfflineScreenStep.ClickLabel -> step.label
    is OfflineScreenStep.OpenLabel -> step.label
    is OfflineScreenStep.LongClickLabel -> step.label
    is OfflineScreenStep.FocusLabel -> step.label
    is OfflineScreenStep.Toggle -> step.label
    is OfflineScreenStep.ReadLabel -> step.label
    else -> ""
  }

  private fun notFoundMessage(step: OfflineScreenStep): String {
    val label = stepTargetLabel(step).trim()
    return if (label.isNotEmpty()) {
      "Không tìm thấy $label trên màn hình."
    } else if (step is OfflineScreenStep.VerifyApp) {
      "Chưa xác nhận được ứng dụng đã mở. Đã dừng các bước tiếp theo."
    } else if (step is OfflineScreenStep.VerifySearch) {
      "Chưa xác nhận được kết quả tìm kiếm mới. Đã dừng các bước tiếp theo."
    } else if (step is OfflineScreenStep.VerifyMediaState) {
      "Chưa xác nhận được trạng thái phát video hoặc nhạc. Đã dừng các bước tiếp theo."
    } else if (step is OfflineScreenStep.Input) {
      "Không tìm thấy ô nhập liệu trên màn hình."
    } else {
      service.getString(R.string.task_offline_target_unavailable)
    }
  }

  private fun canAutoScrollFind(step: OfflineScreenStep): Boolean =
    step is OfflineScreenStep.ClickLabel ||
      step is OfflineScreenStep.OpenLabel ||
      step is OfflineScreenStep.LongClickLabel ||
      step is OfflineScreenStep.FocusLabel ||
      step is OfflineScreenStep.Toggle ||
      step is OfflineScreenStep.ReadLabel || step is OfflineScreenStep.ReadScreen

  private fun finishText(message: String?) {
    val current = run
    if (!message.isNullOrBlank() && current != null && !current.awaitingConfirmation) {
      current.awaitingConfirmation = true
      current.awaitingQuickVoice = false
      current.quickVoiceToken++
      val accepted = askConfirm?.invoke("$message. Bạn có muốn thử tiếp không?") {
        if (run === current && canOperate()) {
          current.awaitingConfirmation = false
          current.approvedTarget = null
          resetStepCounters(current)
          schedule(0L)
        }
      } == true
      if (accepted) return
      current.awaitingConfirmation = false
    }
    AssistantRequestTrace.note(if (message == null) "offline_finished" else "offline_failed")
    trace(if (message == null) "finished" else "failed")
    cancel()
    if (!message.isNullOrBlank()) {
      AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.ERROR)
      announce(message)
    }
  }

  companion object {
    private const val STEP_TIMEOUT_MS = 8_000L
    private const val SCREEN_RECHECK_MS = 250L
    private const val STEP_TRANSITION_DELAY_MS = 350L
    private const val QUICK_VOICE_TIMEOUT_MS = 60_000L
    private const val AUTO_SCROLL_AFTER_CHECKS = 2
    private const val MAX_AUTO_SCROLLS = 4
  }
}

