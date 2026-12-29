package com.google.android.accessibility.talkback.taskassistant

import android.app.KeyguardManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceModels
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoicePrefs
import com.google.android.accessibility.talkback.assistantvoice.AssistantSoundEffects
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.utils.material.MaterialComponentUtils
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.widget.DialogUtils
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class TaskAssistant private constructor(private val service: TalkBackService) : TaskHost {
  private class AmbiguousTarget : IllegalStateException()
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private val epoch = AtomicLong()
  private val reader = TaskScreenReader(service)
  private val tools = AssistantTools(service)
  private val plannerHandle = lazy { TaskPlanner(service) }
  private val planner by plannerHandle
  private val prefs = SharedPreferencesUtils.getSharedPreferences(service)
  private val offline = OfflineTaskRunner(
    service,
    main,
    worker,
    reader,
    ::canOperate,
    ::announce,
    ::apps,
    askConfirm = ::askOfflineConfirmation,
    onTailHandoff = null,
  )
  private var engine: TaskEngine? = null
  private var ai: TaskAiChoice? = null
  private var dialog: AlertDialog? = null
  private var draft = ""
  private var closed = false
  private var voicePending = false
  private var voiceGeneration = 0L
  private val consumedKeys = mutableSetOf<Int>()
  private var lastState = TaskState.IDLE
  private val conversation = ArrayDeque<String>()
  private var conversationAt = 0L
  private var pendingAnswer: ((String?) -> Unit)? = null
  private var pendingQuestion = ""
  private var requestId = 0L
  private var replacingRequest = false
  private var voiceTask = false
  private var observedPackage = ""

  fun show() {
    if (closed || dialog?.isShowing == true) return
    com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.cancelPending(service)
    AssistantVoiceSpeaker.get(service).warmUp()
    cancelVoice()
    offline.cancel()
    pendingAnswer?.let { showAnswerForm(pendingQuestion, "", it); return }
    if (engine?.busy == true) engine?.cancel()
    if (engine?.state == TaskState.PAUSED) { showPaused(); return }
    val voiceModels = AssistantVoiceModels.get(service)
    if (DeviceLicenseManager.isLicensed(service) &&
        !AssistantVoicePrefs.isPrompted(service) &&
        voiceModels.isDeviceSupported() &&
        !voiceModels.isInstalled() &&
        voiceModels.state !is AssistantVoiceModels.State.Downloading) {
      val failedBefore = voiceModels.state is AssistantVoiceModels.State.Failed
      val message =
        if (failedBefore) {
          service.getString(R.string.assistant_voice_prompt_message) +
            "\n\nLần tải trước bị gián đoạn. Nhấn Tải xuống để tiếp tục tải từ đoạn đã lưu."
        } else {
          service.getString(R.string.assistant_voice_prompt_message)
        }
      display(
        MaterialComponentUtils.alertDialogBuilder(service)
          .setTitle(R.string.assistant_voice_prompt_title)
          .setMessage(message)
          .setPositiveButton(R.string.assistant_voice_download_confirm) { _, _ ->
            AssistantVoicePrefs.setEnabled(service, true)
            voiceModels.startDownload()
            showEntry()
          }
          .setNegativeButton(R.string.task_close) { _, _ ->
            AssistantVoicePrefs.markPrompted(service)
            AssistantVoicePrefs.setEnabled(service, false)
            showEntry()
          }
      )
      return
    }
    showEntry()
  }

  private fun column(): LinearLayout = LinearLayout(service).apply {
    orientation = LinearLayout.VERTICAL
    val pad = (16 * resources.displayMetrics.density).toInt()
    setPadding(pad, pad, pad, pad)
  }

  private fun showEntry() {
    val content = column()
    val field = KeyboardSafeEditText(service).apply {
      hint = service.getString(R.string.task_goal)
      minLines = 2
      maxLines = 6
      setText(draft)
    }
    content.addView(field)
    content.addView(Button(service).apply {
      setText(R.string.task_speak)
      setOnClickListener {
        draft = field.text.toString()
        speakGoal()
      }
    })
    val builder = MaterialComponentUtils.alertDialogBuilder(service).setTitle(R.string.task_title).setView(ScrollView(service).apply { addView(content) })
      .setPositiveButton(R.string.task_start, null).setNegativeButton(R.string.task_close, null)
    val shown = display(builder) { draft = field.text.toString() }
    shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
      val goal = field.text.toString().trim()
      if (goal.isEmpty()) { field.error = service.getString(R.string.task_goal); return@setOnClickListener }
      if (goal.length > 4000) { field.error = service.getString(R.string.task_goal_too_long); return@setOnClickListener }
      startGoal(goal, TaskAiCatalog.isLocal(prefs))?.let {
        if (dialog === shown) field.error = it
        if (dialog == null) showEntry()
        announce(it)
      }
    }
  }

  private fun speakGoal() {
    com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.cancelPending(service)
    AssistantVoiceSpeaker.get(service).stop(AssistantVoiceSpeaker.OWNER_ASSISTANT)
    if (!AssistantRecognition.ready(service)) {
      announce("Hãy cài hoặc cập nhật Trợ lý Meridian trong Kho ứng dụng")
      return
    }
    dismissDialog()
    voicePending = true
    val token = ++voiceGeneration
    runCatching {
      service.startActivity(Intent(service, TaskVoiceInputActivity::class.java)
        .putExtra(TaskVoiceInputActivity.REQUEST_TOKEN, token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { voiceResult(token, null) }
  }

  private fun cancelVoice() {
    val token = voiceGeneration
    voicePending = false
    voiceGeneration++
    TaskVoiceInputActivity.cancel(token)
  }

  private fun voiceResult(token: Long, text: String?) {
    if (!voicePending || voiceGeneration != token || closed || (engine?.active == true && pendingAnswer == null)) return
    voicePending = false
    val spoken = text?.trim().orEmpty()
    if (spoken.isNotEmpty() && pendingAnswer == null) draft = spoken
    val confirmationsOn = AssistantActionSettings.confirmationsEnabled(service)
    val review = Runnable {
      if (closed || voiceGeneration != token || (engine?.active == true && pendingAnswer == null)) return@Runnable
      val answer = pendingAnswer
      if (answer != null) {
        if (shouldAutoExecuteSpokenGoal(confirmationsOn, spoken)) {
          pendingAnswer = null
          dismissDialog()
          answer(spoken)
          return@Runnable
        }
        showAnswerForm(pendingQuestion, spoken, answer)
        return@Runnable
      }
      if (shouldAutoExecuteSpokenGoal(confirmationsOn, spoken)) {
        startGoal(spoken, TaskAiCatalog.isLocal(prefs))?.let { err ->
          showEntry()
          announce(err)
        }
        return@Runnable
      }
      showEntry()
      when {
        draft.length > 4000 -> announce(service.getString(R.string.task_goal_too_long))
        spoken.isEmpty() -> announce("Chưa nghe rõ, hãy nói lại.")
      }
    }
    main.postDelayed(review, if (confirmationsOn) 350 else 120)
  }

  private fun startGoal(goal: String, local: Boolean): String? {
    voiceTask = false
    AssistantRequestTrace.begin("reviewed")
    if (!canOperate()) return service.getString(R.string.task_offline_interrupted)
    if (local != TaskAiCatalog.isLocal(prefs)) return service.getString(R.string.task_voice_unavailable)
    draft = goal
    requestId++
    LogUtils.i("TaskAssistant", "request=%d entry=reviewed length=%d", requestId, goal.length)
    // Fast built-in Meridian Assistant commands (call, message, volume, timer, screen actions)
    // run directly without invoking AI or screen-automation steps.
    offline.cancel()
    val previousEngine = engine
    if (service.processVoiceCommandFromAssistant(goal)) {
      dismissDialog()
      cancelVoice()
      if (engine === previousEngine && previousEngine?.active == true) previousEngine.cancel()
      return null
    }
    dismissDialog()
    offline.cancel()
    if (engine?.active == true) engine?.cancel()
    // Dedicated Tool Calling Tier (runs BEFORE offline UI automation).
    when (val toolRoute = AssistantToolRouter.route(service, goal)) {
      is AssistantToolRouter.Route.DirectCall -> {
        executeToolRoute(toolRoute)
        return null
      }
      AssistantToolRouter.Route.AiToolOnly -> {
        return service.getString(R.string.task_offline_unknown)
      }
      AssistantToolRouter.Route.None -> {
        AssistantBasicQueries.answer(service, goal, false)?.let {
          announce(it.message)
          return null
        }
        if (AssistantRuntimeBridge.available(service) == null) {
          com.google.android.accessibility.talkback.appstore.OnDemandPluginPrompt.autoInstall(
            service,
            com.google.android.accessibility.talkback.appstore.FeaturePlugins.ASSISTANT,
            "Trợ lý Meridian",
            forceReplace = com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.isInstalled(service),
          )
          return "Gói Trợ lý Meridian đã cũ hoặc chưa tải xong. Hãy cập nhật để tiếp tục."
        }
        if (runCatching { offline.start(goal) }.getOrDefault(false)) return null
      }
    }
    return service.getString(R.string.task_offline_unknown)
  }

  private fun showPaused() {
    display(MaterialComponentUtils.alertDialogBuilder(service).setTitle(R.string.task_paused).setMessage(engine?.goal)
      .setPositiveButton(R.string.task_resume) { _, _ -> dismissDialog(); engine?.resume() }
      .setNeutralButton(R.string.task_new) { _, _ -> engine?.cancel(); dismissDialog(); showEntry() }
      .setNegativeButton(R.string.task_cancel) { _, _ -> engine?.cancel() })
  }

  override fun ask(question: String, done: (String?) -> Unit) {
    if (!AssistantActionSettings.confirmationsEnabled(service) && question.endsWith("Bạn có muốn thử tiếp không?")) {
      announce(question.substringBefore("Bạn có muốn thử tiếp không?").trim())
      done(null)
      return
    }
    if (voiceTask && service.requestVoiceAnswer(question) { done(it) }) return
    showAnswerForm(question, "", done)
  }

  private fun askOfflineConfirmation(question: String, onYes: () -> Unit): Boolean {
    if (!AssistantActionSettings.confirmationsEnabled(service)) {
      if (question.endsWith("Bạn có muốn thử tiếp không?")) return false
      if (canOperate()) onYes()
      return true
    }
    val rejected = {
      val followUp = "Bạn muốn thực hiện tiếp như thế nào?"
      val answer: (String?) -> Unit = { text ->
        if (text == null) offline.cancel()
        else if (!offline.revise(text)) {
          askOfflineConfirmation("Chưa hiểu cách thực hiện mới. Bạn có muốn thử lại bước đang chờ không?", onYes)
        }
      }
      if (!service.requestVoiceAnswer(followUp, answer)) showAnswerForm(followUp, "", answer)
      Unit
    }
    if (service.requestVoiceConfirmation(question, onYes, rejected)) return true
    confirm(question) { approved ->
      if (approved && canOperate()) onYes() else rejected()
    }
    return true
  }

  private fun showAnswerForm(question: String, initial: String, done: (String?) -> Unit) {
    pendingQuestion = question
    pendingAnswer = done
    val content = column()
    val field = KeyboardSafeEditText(service).apply {
      hint = "Câu trả lời"
      setText(initial)
      minLines = 2
      maxLines = 6
    }
    content.addView(field)
    content.addView(Button(service).apply {
      text = "Nói trả lời"
      setOnClickListener { speakGoal() }
    })
    val shown = display(MaterialComponentUtils.alertDialogBuilder(service)
      .setTitle(question)
      .setView(ScrollView(service).apply { addView(content) })
      .setPositiveButton("Tiếp tục", null)
      .setNegativeButton(R.string.task_cancel, null)) {
        val callback = pendingAnswer
        pendingAnswer = null
        callback?.invoke(null)
      }
    shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
      val text = field.text.toString().trim()
      if (text.isEmpty() || text.length > 4000) {
        field.error = "Hãy nhập câu trả lời tối đa 4.000 ký tự"
        return@setOnClickListener
      }
      val callback = pendingAnswer
      pendingAnswer = null
      dismissDialog()
      callback?.invoke(text)
    }
  }

  override fun confirm(question: String, done: (Boolean) -> Unit) {
    if (!AssistantActionSettings.confirmationsEnabled(service)) {
      done(canOperate())
      return
    }
    if (voiceTask && service.requestVoiceConfirmation(question, { done(true) }, { done(false) })) return
    var resolved = false
    val finish: (Boolean) -> Unit = { accepted ->
      if (!resolved) {
        resolved = true
        dismissDialog()
        done(accepted)
      }
    }
    display(MaterialComponentUtils.alertDialogBuilder(service)
      .setTitle("Xác nhận thao tác")
      .setMessage(question)
      .setPositiveButton("Tiếp tục") { _, _ -> finish(true) }
      .setNegativeButton(R.string.task_cancel) { _, _ -> finish(false) }) { finish(false) }
  }

  override fun monotonicMillis(): Long = SystemClock.uptimeMillis()

  private fun beginEngine(goal: String, choice: TaskAiChoice) {
    if (AssistantRuntimeBridge.available() == null) {
      announce("Hãy cập nhật tiện ích Trợ lý Meridian trong Kho để tiếp tục")
      return
    }
    val now = SystemClock.uptimeMillis()
    if (now - conversationAt > 5 * 60_000L) conversation.clear()
    lastState = TaskState.IDLE
    ai = choice
    tools.reset()
    engine = TaskEngine(this, apps(), conversation.toList())
    remember("User requested: ${goal.take(1200)}")
    engine?.start(goal)
  }

  private fun remember(text: String) {
    conversationAt = SystemClock.uptimeMillis()
    conversation.addLast(text.take(1500))
    while (conversation.size > 6) conversation.removeFirst()
  }

  private fun display(builder: AlertDialog.Builder, onDismiss: () -> Unit = {}): AlertDialog {
    dismissDialog()
    val created = builder.create()
    created.window?.let(DialogUtils::setWindowTypeToDialog)
    dialog = created
    created.setOnDismissListener {
      if (dialog === created) {
        dialog = null
        AssistantVoiceSpeaker.get(service).stop(AssistantVoiceSpeaker.OWNER_ASSISTANT)
        onDismiss()
      }
    }
    created.show()
    return created
  }

  private fun dismissDialog() {
    val previous = dialog
    dialog = null
    previous?.dismiss()
  }

  private fun userInput(): Boolean {
    if (dialog != null || tools.interactive) return false
    if (com.google.android.accessibility.talkback.gesture.SyntheticTouches.isDispatching()) return false
    if (offline.active) {
      offline.cancel()
      announce(service.getString(R.string.task_offline_interrupted), interrupt = true)
      return true
    }
    if (engine?.active != true) return false
    engine?.cancel()
    return true
  }

  private fun keyEvent(event: KeyEvent): Boolean {
    if (event.action == KeyEvent.ACTION_UP) return consumedKeys.remove(event.keyCode)
    if (event.action != KeyEvent.ACTION_DOWN) return false
    if (event.keyCode in consumedKeys) return true
    return userInput().also { if (it) consumedKeys += event.keyCode }
  }

  private fun event(event: AccessibilityEvent) {
    if (engine?.busy == true && !canOperate()) { engine?.pause(); return }
    if (event.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) userInput()
    offline.event(event)
  }

  private fun canOperate(): Boolean = AssistantAvailability.available(service) &&
    service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true

  override fun observe(done: (Result<TaskScreen>) -> Unit) {
    val token = epoch.get()
    main.postDelayed({
      if (closed || epoch.get() != token) return@postDelayed
      if (!canOperate()) {
        done(Result.failure(IllegalStateException("Điện thoại đang khóa hoặc Meridian đang tạm dừng")))
        return@postDelayed
      }
      worker.execute {
        val result = runCatching { tools.augment(reader.read().screen) }
        main.post { if (!closed && epoch.get() == token) done(result) }
      }
    }, 180)
  }

  override fun createPrompt(goal: String, screen: TaskScreen, apps: List<TaskApp>, history: List<String>): String {
    observedPackage = screen.packageName
    val instructions = if (AssistantActionSettings.confirmationsEnabled(service)) history else
      history + "User disabled action confirmations. Execute ALL requested actions immediately (including clicking Send, calling, deleting, submitting, or confirming dialogs) without asking for confirmation. Ask only if required information (such as recipient or message content) is completely missing. Never invent missing recipients or content."
    return if (ai?.provider == null) TaskPrompt.local(goal, screen, apps, instructions)
      else TaskProtocol.prompt(goal, screen, apps, instructions)
  }

  override fun toolResult(): String? = tools.result()

  override fun plan(prompt: String, done: (Result<String>) -> Unit) {
    val selected = ai ?: return done(Result.failure(IllegalStateException("Chưa chọn AI")))
    val wantsScreen = Regex("\\b(man hinh|anh nay|trang nay|noi dung nay)\\b")
      .containsMatchIn(TaskProtocol.normalize(engine?.goal.orEmpty()))
    val picture = if (wantsScreen && canOperate() && (selected.provider != null ||
      com.google.android.accessibility.talkback.actor.gemini.local.LocalModel.entries.any { it.id == selected.model && it.supportsVision }))
      MeridianAssistContext.freshScreenshot(observedPackage) else null
    planner.request(prompt, selected, { result ->
      if (canOperate()) done(result) else engine?.cancel()
    }, conversationOnly = false, image = picture)
  }

  override fun resolve(screen: TaskScreen, step: TaskStep): TaskStep? {
    if (step.operation in setOf(TaskOperation.OPEN_APP, TaskOperation.BACK, TaskOperation.HOME,
        TaskOperation.WAIT, TaskOperation.DIRECT_ACTION, TaskOperation.TOOL)) return step
    if (step.node.isNotBlank() && step.snapshot == screen.id) {
      val node = screen.nodes.firstOrNull { it.id == step.node } ?: return null
      return step.copy(label = node.label, viewId = node.viewId, role = node.role)
    }
    if (step.label.isBlank()) return null
    val match = AssistantTargets.find(screen, step) ?: return null
    return step.copy(snapshot = screen.id, node = match.node.id, label = match.node.label,
      viewId = match.node.viewId, role = match.node.role, sensitive = step.sensitive || match.uncertain)
  }

  override fun execute(screen: TaskScreen, step: TaskStep, done: (TaskExecution) -> Unit) {
    val token = epoch.get()
    if (step.operation == TaskOperation.TOOL) {
      if (!canOperate() || tools.catalog().none { it.id == step.node }) { done(TaskExecution.FAILED); return }
      tools.execute(step.node, step.text) {
        if (!closed && epoch.get() == token && canOperate()) done(TaskExecution.PERFORMED)
      }
      return
    }
    if (step.operation == TaskOperation.DIRECT_ACTION) {
      if (!step.confirmed || !canOperate()) { done(TaskExecution.FAILED); return }
      observe { result ->
        if (closed || epoch.get() != token) return@observe
        val fresh = result.getOrNull()
        if (fresh == null || !screen.hasSameSource(fresh) || fresh.fingerprint != screen.fingerprint || !canOperate()) done(TaskExecution.STALE)
        else MeridianDirectActions.perform(screen.packageName, step.node) { performed ->
          if (!closed && epoch.get() == token) done(if (performed && canOperate()) TaskExecution.PERFORMED else TaskExecution.FAILED)
        }
      }
      return
    }
    worker.execute {
      val outcome = runCatching {
        val captured = reader.read(includeStructure = step.operation == TaskOperation.DRAG)
        val fresh = captured.copy(screen = tools.augment(captured.screen))
        if (closed || epoch.get() != token || !canOperate()) TaskExecution.STALE
        else if (!screen.hasSameSource(fresh.screen)) TaskExecution.STALE
        else if (step.confirmed && fresh.screen.fingerprint != screen.fingerprint) TaskExecution.STALE
        else {
          val effective: TaskStep? = when {
            step.operation in setOf(TaskOperation.OPEN_APP, TaskOperation.BACK, TaskOperation.HOME,
              TaskOperation.WAIT) -> step
            step.node.isBlank() && step.label.isNotBlank() -> resolveLabeled(fresh, step)?.let { step.copy(node = it) }
            fresh.screen.fingerprint == screen.fingerprint && step.operation != TaskOperation.DRAG -> step
            else -> resolveTarget(screen, step, fresh)?.let { step.copy(node = it) }
          }
          if (effective == null) TaskExecution.STALE
          else if (effective.operation !in TaskProtocol.screenOperations) TaskExecution.FAILED
          else {
            if (effective.operation == TaskOperation.OPEN_APP) {
              val appName = apps().firstOrNull { it.packageName == effective.packageName }?.name ?: effective.packageName
              main.post { announce("Đang mở $appName") }
            }
            val performed = if (epoch.get() != token || !canOperate()) false
            else if (effective.operation == TaskOperation.WAIT) true else reader.perform(fresh, effective)
            if (performed) TaskExecution.PERFORMED else TaskExecution.FAILED
          }
        }
      }.getOrElse { if (it is AmbiguousTarget) TaskExecution.AMBIGUOUS else TaskExecution.FAILED }
      main.post { if (!closed && epoch.get() == token) done(outcome) }
    }
  }

  private fun resolveLabeled(fresh: CapturedTaskScreen, step: TaskStep): String? {
    val matches = fresh.screen.nodes.filter {
      matchesName(it.label, step.label) && (step.viewId.isEmpty() || it.viewId == step.viewId || it.viewId.isEmpty()) &&
        (step.role.isEmpty() || it.role == step.role) &&
        (!needsNodeAction(step.operation) || step.operation.wire in it.actions) &&
        (step.checked == null || it.checked == step.checked)
    }
    val top = TaskProtocol.topScored(matches) { TaskProtocol.labelScore(step.label, it.label) }
    if (top.size > 1) throw AmbiguousTarget()
    return top.singleOrNull()?.id
  }

  private fun resolveTarget(planned: TaskScreen, step: TaskStep, fresh: CapturedTaskScreen): String? {
    val target = planned.nodes.firstOrNull { it.id == step.node } ?: return null
    val matches = fresh.screen.nodes.filter {
      matchesName(it.label, target.label) && (it.viewId == target.viewId || it.viewId.isEmpty() || target.viewId.isEmpty()) &&
        it.role == target.role && (!needsNodeAction(step.operation) || step.operation.wire in it.actions) &&
        (target.checked == null || it.checked == target.checked)
    }
    val top = TaskProtocol.topScored(matches) { TaskProtocol.labelScore(target.label, it.label) }
    if (top.size > 1) throw AmbiguousTarget()
    return top.singleOrNull()?.id
  }

  private fun needsNodeAction(operation: TaskOperation): Boolean = operation in setOf(TaskOperation.CLICK,
    TaskOperation.LONG_CLICK, TaskOperation.SET_TEXT, TaskOperation.PRESS_ENTER,
    TaskOperation.SCROLL_FORWARD, TaskOperation.SCROLL_BACKWARD, TaskOperation.CUSTOM_ACTION)

  private fun apps(): List<TaskApp> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return service.packageManager.queryIntentActivities(intent, 0)
      .map { TaskApp(it.activityInfo.packageName, it.loadLabel(service.packageManager).toString()) }
      .distinctBy { it.packageName }.sortedBy { it.name }
  }

  private fun matchesName(fresh: String, planned: String): Boolean {
    if (fresh.isBlank() || planned.isBlank()) return fresh.isBlank() && planned.isBlank()
    return TaskProtocol.labelScore(planned, fresh) >= 400
  }

  override fun changed(state: TaskState, message: String) {
    AssistantInteraction.setBusy("task", state in setOf(TaskState.OBSERVING, TaskState.PLANNING,
      TaskState.EXECUTING, TaskState.ASKING, TaskState.CONFIRMING))
    if (closed || state == lastState) return
    lastState = state
    AssistantRequestTrace.note("task_state=$state")
    if (replacingRequest) return
    val displayMessage = formatUserMessage(message)
    LogUtils.i("TaskAssistant", "request=%d state=%s message=%s", requestId, state, displayMessage)
    when (state) {
      TaskState.PLANNING -> {
        AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.AI_WAKE)
        AssistantSoundEffects.startAiThinkingPulse(service)
        announce(if (ai?.provider == null) "AI ngoại tuyến đang suy nghĩ" else "AI đang suy nghĩ")
      }
      TaskState.EXECUTING -> {
        AssistantSoundEffects.stopAiThinkingPulse()
        AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.AI_STEP)
        if (displayMessage.isNotBlank()) announce(displayMessage)
      }
      TaskState.CANCELLED -> {
        AssistantSoundEffects.stopAiThinkingPulse()
        AssistantSoundEffects.reportEvent(service, "cancel")
        announce(displayMessage)
      }
      TaskState.PAUSED -> {
        AssistantSoundEffects.stopAiThinkingPulse()
        announce(displayMessage)
      }
      TaskState.ASKING, TaskState.CONFIRMING -> AssistantSoundEffects.stopAiThinkingPulse()
      TaskState.FINISHED -> {
        remember("Assistant result: $displayMessage")
        AssistantSoundEffects.stopAiThinkingPulse()
        AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.AI_DONE)
        display(MaterialComponentUtils.alertDialogBuilder(service).setTitle(R.string.task_result).setMessage(displayMessage)
          .setPositiveButton(R.string.task_close, null).setNeutralButton(R.string.task_new) { _, _ -> conversation.clear(); showEntry() })
        announce(displayMessage)
      }
      TaskState.FAILED -> {
        remember("Task stopped: $displayMessage")
        AssistantSoundEffects.stopAiThinkingPulse()
        AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.AI_ERROR)
        display(MaterialComponentUtils.alertDialogBuilder(service).setTitle(R.string.task_result).setMessage(displayMessage)
          .setPositiveButton(R.string.task_close, null).setNeutralButton(R.string.task_new) { _, _ -> conversation.clear(); showEntry() })
        announce(displayMessage)
      }
      else -> Unit
    }
  }

  private fun formatUserMessage(message: String): String =
    if (message.contains("tf_lite_vision_encoder", ignoreCase = true)) {
      "Mô hình AI cục bộ hiện tại không hỗ trợ xử lý hình ảnh. Hãy cập nhật gói AI cục bộ hoặc chọn mô hình hỗ trợ ảnh."
    } else {
      message
    }

  private fun announce(text: String, interrupt: Boolean = false) {
    AssistantVoiceSpeaker.get(service).speak(
      ownerToken = AssistantVoiceSpeaker.OWNER_ASSISTANT,
      text = text,
      interrupt = interrupt,
      fallback = {
        val mode =
          if (interrupt) SpeechController.QUEUE_MODE_INTERRUPT
          else SpeechController.QUEUE_MODE_QUEUE
        runCatching {
          service.speechController?.speak(
            text,
            Performance.EVENT_ID_UNTRACKED,
            AssistantVoicePrefs.speechOptions(service, SpeechController.SpeakOptions.create().setQueueMode(mode)),
          )
        }
      },
    )
  }

  override fun cancelOperations() {
    tools.cancel()
    MeridianDirectActions.cancelPending()
    AssistantSoundEffects.stopAiThinkingPulse()
    epoch.incrementAndGet()
    service.cancelAssistantVoiceQuestion()
    pendingAnswer = null
    pendingQuestion = ""
    if (plannerHandle.isInitialized()) planner.cancel()
    dismissDialog()
  }

  /**
   * Handles a spoken sentence that did not match a built-in quick voice command by routing it to
   * Meridian Assistant's offline screen controller or configured AI task engine. Returns false if
   * neither offline commands nor an AI provider can handle it, so the caller can report it as
   * unrecognized without prompting for AI setup.
   */
  /**
   * Dedicated Tool Calling Tier ("Tầng gọi công cụ"): directly invokes installed Meridian tools
   * (File Manager, Calculator, Launcher, Keyboards, Documents) BEFORE offline UI automation can run.
   */
  fun runToolFromVoice(goal: String): Boolean {
    if (engine?.active != true && !offline.active) AssistantRuntimeBridge.refresh()
    val trimmed = goal.trim()
    if (trimmed.isEmpty() || trimmed.length > 4000 || !canOperate()) return false
    val route = AssistantToolRouter.route(service, trimmed)
    if (route !is AssistantToolRouter.Route.DirectCall) return false
    draft = trimmed
    executeToolRoute(route)
    return true
  }

  private fun executeToolRoute(route: AssistantToolRouter.Route.DirectCall) {
    dismissDialog()
    cancelVoice()
    offline.cancel()
    if (engine?.active == true) engine?.cancel()
    requestId++
    AssistantRequestTrace.note("route=tool_call tool=${route.toolId}")
    LogUtils.i("TaskAssistant", "request=%d route=tool_call tool=%s", requestId, route.toolId)
    tools.execute(route.toolId, route.arguments.toString()) { raw ->
      formatToolSpeech(raw).takeIf(String::isNotBlank)?.let { announce(it) }
    }
  }

  private fun formatToolSpeech(raw: String): String {
    val obj = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return raw
    if (AssistantRadioPlayback.isSilent(obj.optString("tool"), obj)) return ""
    val message = obj.optString("message").trim()
    val data = obj.opt("data")
    if (data is org.json.JSONObject) {
      val text = data.optString("text").trim()
      if (text.isNotEmpty()) {
        if (message.equals("Đã tính biểu thức số học", ignoreCase = true)) {
          return "Kết quả là $text."
        }
        if (!message.contains(text)) {
          return if (message.isNotEmpty()) "$message: $text" else text
        }
      }
      val items = data.optJSONArray("items")
      if (items != null && items.length() > 0 && message.length < 90) {
        val names = mutableListOf<String>()
        val cap = minOf(items.length(), 5)
        for (i in 0 until cap) {
          val item = items.optJSONObject(i) ?: continue
          val name = item.optString("name").ifBlank { item.optString("title") }.trim()
          if (name.isNotEmpty() && !message.contains(name)) names += name
        }
        if (names.isNotEmpty()) {
          val suffix = if (items.length() > cap) ", và ${items.length() - cap} mục khác." else "."
          return "${message.trimEnd('.')}: ${names.joinToString(", ")}$suffix"
        }
      }
    } else if (data is org.json.JSONArray) {
      if (data.length() > 0 && message.length < 90) {
        val names = mutableListOf<String>()
        val cap = minOf(data.length(), 8)
        for (i in 0 until cap) {
          val item = data.optJSONObject(i) ?: continue
          val name = item.optString("title").ifBlank { item.optString("name") }.trim()
          if (name.isNotEmpty() && !message.contains(name)) names += name
        }
        if (names.isNotEmpty()) {
          val suffix = if (data.length() > cap) ", và ${data.length() - cap} mục khác." else "."
          return "${message.trimEnd('.')}: ${names.joinToString(", ")}$suffix"
        }
      }
    }
    return message.ifBlank { "Đã hoàn thành." }
  }

  /** Tier 3: runs Meridian Assistant's offline screen/multi-step UI engine without invoking AI. */
  fun runOfflineFromVoice(goal: String): Boolean {
    if (engine?.active != true && !offline.active) AssistantRuntimeBridge.refresh()
    val trimmed = goal.trim()
    if (trimmed.isEmpty() || trimmed.length > 4000 || !canOperate()) return false
    when (val toolRoute = AssistantToolRouter.route(service, trimmed)) {
      is AssistantToolRouter.Route.DirectCall -> {
        draft = trimmed
        executeToolRoute(toolRoute)
        return true
      }
      AssistantToolRouter.Route.AiToolOnly -> return false
      AssistantToolRouter.Route.None -> Unit
    }
    draft = trimmed
    dismissDialog()
    cancelVoice()
    offline.cancel()
    if (engine?.active == true) engine?.cancel()
    AssistantBasicQueries.answer(service, trimmed, false)?.let { announce(it.message); return true }
    return offline.start(trimmed)
  }

  /** Handles basic offline queries only; multi-step AI phone control is disabled in favor of Live Screen Control. */
  fun runAiFromVoice(goal: String): Boolean {
    val trimmed = goal.trim()
    if (trimmed.isEmpty() || trimmed.length > 4000 || !canOperate()) return false
    AssistantBasicQueries.answer(service, trimmed, false)?.let {
      dismissDialog()
      cancelVoice()
      offline.cancel()
      if (engine?.active == true) engine?.cancel()
      announce(it.message)
      return true
    }
    return false
  }

  fun runFromVoice(goal: String): Boolean = runToolFromVoice(goal) || runOfflineFromVoice(goal) || runAiFromVoice(goal)

  private fun close() {
    tools.close()
    AssistantInteraction.setBusy("task", false)
    closed = true
    AssistantVoiceSpeaker.get(service).stop(AssistantVoiceSpeaker.OWNER_ASSISTANT)
    cancelVoice()
    offline.cancel()
    engine?.cancel()
    if (plannerHandle.isInitialized()) planner.close()
    worker.shutdownNow()
    dismissDialog()
  }

  private fun cancelRequest(reportCancellation: Boolean = false) {
    val wasOffline = offline.active
    val hadVoiceRequest = voicePending
    val hadActiveEngine = engine?.active == true
    replacingRequest = !reportCancellation
    try {
      cancelVoice()
      offline.cancel()
      engine?.takeIf { it.active }?.cancel()
      pendingAnswer = null
      dismissDialog()
      if (reportCancellation && (wasOffline || hadVoiceRequest) && !hadActiveEngine) {
        AssistantSoundEffects.reportEvent(service, "cancel")
      }
    } finally {
      replacingRequest = false
    }
  }

  companion object {
    private var instance: TaskAssistant? = null

    @JvmStatic fun cancelForNewRequest() { instance?.cancelRequest() }
    @JvmStatic fun cancelFromUser() { instance?.cancelRequest(reportCancellation = true) }

    @JvmStatic fun shouldAutoExecuteSpokenGoal(confirmationsEnabled: Boolean, spoken: String): Boolean {
      val trimmed = spoken.trim()
      return !confirmationsEnabled && trimmed.isNotEmpty() && trimmed.length <= 4000
    }

    @JvmStatic fun show(service: TalkBackService) {
      if (!com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.isRuntimeReady(service)) {
        val installed = com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.isInstalled(service)
        com.google.android.accessibility.talkback.appstore.OnDemandPluginPrompt.autoInstall(
          service,
          com.google.android.accessibility.talkback.appstore.FeaturePlugins.ASSISTANT,
          "Trợ lý Meridian",
          onInstalled = { show(service) },
          forceReplace = installed,
        )
        return
      }
      if (!AssistantAvailability.available(service)) return
      val controller = instance ?: TaskAssistant(service).also { instance = it }
      controller.show()
    }

    @JvmStatic fun runScreenFromVoice(service: TalkBackService, goal: String): Boolean {
      if (!AssistantAvailability.available(service)) return false
      val command = OfflineTaskCommand.parse(goal)
      if (command !is OfflineTaskCommand.ReadScreen && command !is OfflineTaskCommand.ScreenItem) return false
      return runOfflineFromVoice(service, goal)
    }

    @JvmStatic fun runStructuredFromVoice(service: TalkBackService, goal: String): Boolean {
      if (!AssistantAvailability.available(service)) return false
      val command = OfflineTaskCommand.parse(goal)
      if (command !is OfflineTaskCommand.Sequence && command !is OfflineTaskCommand.Media) return false
      if (command is OfflineTaskCommand.Media && !command.playing && service.getSystemService(android.media.AudioManager::class.java)?.isMusicActive != true &&
          service.rootInActiveWindow?.packageName?.toString() != "com.google.android.youtube") return false
      return runOfflineFromVoice(service, goal)
    }

    @JvmStatic fun runToolFromVoice(service: TalkBackService, goal: String): Boolean {
      if (!AssistantAvailability.available(service)) return false
      val controller = instance ?: TaskAssistant(service).also { instance = it }
      return controller.runToolFromVoice(goal)
    }

    @JvmStatic fun isToolCommand(service: TalkBackService, goal: String): Boolean =
      AssistantToolRouter.isToolCommand(service, goal)

    @JvmStatic fun runOfflineFromVoice(service: TalkBackService, goal: String): Boolean {
      if (!AssistantAvailability.available(service)) return false
      val controller = instance ?: TaskAssistant(service).also { instance = it }
      return controller.runOfflineFromVoice(goal)
    }

    @JvmStatic fun suggestOfflineFromVoice(goal: String): Array<String>? {
      val s = OfflineTaskCommand.suggest(goal) ?: return null
      return arrayOf(s.displayAction, s.resolvedCommand)
    }

    @JvmStatic fun runAiFromVoice(service: TalkBackService, goal: String): Boolean {
      if (!AssistantAvailability.available(service)) return false
      val controller = instance ?: TaskAssistant(service).also { instance = it }
      return controller.runAiFromVoice(goal)
    }

    @JvmStatic fun runFromVoice(service: TalkBackService, goal: String): Boolean {
      if (!AssistantAvailability.available(service)) return false
      val controller = instance ?: TaskAssistant(service).also { instance = it }
      return controller.runFromVoice(goal)
    }

    @JvmStatic fun onAccessibilityEvent(event: AccessibilityEvent) { instance?.event(event) }

    @JvmStatic fun onGesture(): Boolean = instance?.userInput() == true

    @JvmStatic fun onKeyEvent(event: KeyEvent): Boolean = instance?.keyEvent(event) == true

    @JvmStatic fun closeService() {
      instance?.close()
      instance = null
      com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandCallDialog.dismissAll()
      com.google.android.accessibility.talkback.appstore.LauncherVoiceLayout.cancel()
    }

    @JvmStatic fun isVoiceRequestPending(token: Long): Boolean = instance?.let {
      it.voicePending && it.voiceGeneration == token && !it.closed
    } == true

    @JvmStatic fun onVoiceResult(token: Long, text: String?) {
      instance?.voiceResult(token, text)
    }

    @JvmStatic fun hasPendingWork(): Boolean = instance?.let {
      it.offline.active || it.engine?.active == true || it.voicePending
    } == true

    @JvmStatic fun diagnostics(): String {
      val controller = instance ?: return "Screen task controller: idle (not started yet)\n" + AssistantRequestTrace.diagnostics()
      return "Request: ${controller.requestId}\nState: ${controller.engine?.state ?: TaskState.IDLE}\n" +
        "AI: ${controller.ai?.id} model=${controller.ai?.model}\n" +
        "Default assistant: ${MeridianVoiceInteractionService.isDefaultAssistant(controller.service)}\n" +
        "Assistant setting: ${android.provider.Settings.Secure.getString(controller.service.contentResolver, "assistant")}\n" +
        "Voice interaction setting: ${android.provider.Settings.Secure.getString(controller.service.contentResolver, "voice_interaction_service")}\n" +
        "Voice input pending: ${controller.voicePending}\nOffline sequence active: ${controller.offline.active}\n" + controller.offline.diagnostics() + AssistantRequestTrace.diagnostics()
    }
  }
}

