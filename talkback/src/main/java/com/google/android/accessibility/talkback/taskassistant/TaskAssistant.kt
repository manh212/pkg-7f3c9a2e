package com.google.android.accessibility.talkback.taskassistant

import android.app.KeyguardManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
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
import com.google.android.accessibility.talkback.dictation.SandflyDictation
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.utils.material.MaterialComponentUtils
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.widget.DialogUtils
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class TaskAssistant private constructor(private val service: TalkBackService) : TaskHost {
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private val epoch = AtomicLong()
  private val reader = TaskScreenReader(service)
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
    askConfirm = { question, onYes -> service.requestVoiceConfirmation(question, onYes) },
    onTailHandoff = { tail -> runAiFromVoice(tail) },
  )
  private var engine: TaskEngine? = null
  private var ai: TaskAiChoice? = null
  private var dialog: AlertDialog? = null
  private var draft = ""
  private var closed = false
  private var voicePending = false
  private var voiceOffline = false
  private var voiceGeneration = 0L
  private val consumedKeys = mutableSetOf<Int>()
  private var lastState = TaskState.IDLE

  fun show() {
    if (closed || dialog?.isShowing == true) return
    AssistantVoiceSpeaker.get(service).warmUp()
    cancelVoice()
    offline.cancel()
    if (engine?.busy == true) engine?.cancel()
    if (engine?.state == TaskState.PAUSED) { showPaused(); return }
    if (!AssistantVoicePrefs.isPrompted(service) &&
        AssistantVoiceModels.get(service).isDeviceSupported() &&
        !AssistantVoiceModels.get(service).isInstalled()) {
      AssistantVoicePrefs.markPrompted(service)
      display(
        MaterialComponentUtils.alertDialogBuilder(service)
          .setTitle(R.string.assistant_voice_prompt_title)
          .setMessage(R.string.assistant_voice_prompt_message)
          .setPositiveButton(R.string.assistant_voice_download_confirm) { _, _ ->
            AssistantVoicePrefs.setEnabled(service, true)
            AssistantVoiceModels.get(service).startDownload()
            showEntry()
          }
          .setNegativeButton(R.string.task_close) { _, _ ->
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
    AssistantVoiceSpeaker.get(service).stop(AssistantVoiceSpeaker.OWNER_ASSISTANT)
    val local = TaskAiCatalog.isLocal(prefs)
    if (local) {
      val models = ZipformerModels.get(service)
      if (!models.isInstalled()) {
        announce(service.getString(if (models.state is ZipformerModels.State.Downloading)
          R.string.task_offline_voice_downloading else R.string.task_offline_voice_settings))
        return
      }
    }
    dismissDialog()
    voicePending = true
    voiceOffline = local
    val token = ++voiceGeneration
    if (local) {
      SandflyDictation.listenOfflineTask { text -> main.post { voiceResult(token, text) } }
    } else {
      runCatching {
        service.startActivity(Intent(service, TaskVoiceInputActivity::class.java)
          .putExtra(TaskVoiceInputActivity.REQUEST_TOKEN, token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      }.onFailure { voiceResult(token, null) }
    }
  }

  private fun cancelVoice() {
    val cancelRecording = voicePending && voiceOffline
    voicePending = false
    voiceGeneration++
    if (cancelRecording) SandflyDictation.cancelOfflineTask()
  }

  private fun voiceResult(token: Long, text: String?) {
    if (!voicePending || voiceGeneration != token || closed || engine?.active == true) return
    voicePending = false
    val spoken = text?.trim().orEmpty()
    if (spoken.isNotEmpty()) draft = spoken
    val review = Runnable {
      if (closed || voiceGeneration != token || engine?.active == true) return@Runnable
      if (spoken.isNotEmpty() && spoken.length <= 4000) {
        val error = startGoal(spoken, TaskAiCatalog.isLocal(prefs))
        if (error == null) return@Runnable
        showEntry()
        announce(error)
        return@Runnable
      }
      showEntry()
      when {
        draft.length > 4000 -> announce(service.getString(R.string.task_goal_too_long))
        spoken.isEmpty() -> announce(service.getString(R.string.task_voice_unavailable))
      }
    }
    if (voiceOffline) main.post(review) else main.postDelayed(review, 350)
  }

  private fun startGoal(goal: String, local: Boolean): String? {
    if (!canOperate()) return service.getString(R.string.task_offline_interrupted)
    if (local != TaskAiCatalog.isLocal(prefs)) return service.getString(R.string.task_voice_unavailable)
    draft = goal
    // Fast built-in Meridian Assistant commands (call, message, volume, timer, screen actions)
    // run directly without invoking AI or screen-automation steps.
    if (service.processVoiceCommandFromAssistant(goal)) {
      dismissDialog()
      cancelVoice()
      offline.cancel()
      if (engine?.active == true) engine?.cancel()
      return null
    }
    if (local) {
      dismissDialog()
      offline.cancel()
      if (engine?.active == true) engine?.cancel()
      if (offline.start(goal)) return null
    }
    val choice = TaskAiCatalog.selected(service)
    val problem = TaskAiCatalog.problem(service)
    if (choice == null || problem != null) {
      return if (local) service.getString(R.string.task_offline_unknown)
      else problem ?: service.getString(R.string.task_ai_missing)
    }
    TaskAiCatalog.select(service, choice)
    ai = choice
    dismissDialog()
    cancelVoice()
    offline.cancel()
    if (engine?.active == true) engine?.cancel()
    engine = TaskEngine(this, apps())
    engine?.start(goal)
    return null
  }

  private fun showPaused() {
    display(MaterialComponentUtils.alertDialogBuilder(service).setTitle(R.string.task_paused).setMessage(engine?.goal)
      .setPositiveButton(R.string.task_resume) { _, _ -> dismissDialog(); engine?.resume() }
      .setNeutralButton(R.string.task_new) { _, _ -> engine?.cancel(); dismissDialog(); showEntry() }
      .setNegativeButton(R.string.task_cancel) { _, _ -> engine?.cancel() })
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
    if (dialog != null) return false
    if (offline.active) {
      offline.cancel()
      announce(service.getString(R.string.task_offline_interrupted), interrupt = true)
      return true
    }
    if (engine?.busy != true) return false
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

  private fun canOperate(): Boolean = TalkBackService.isServiceActive() && !PauseController.isPaused() &&
    !DeviceLicenseManager.restricted(service) &&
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
        val result = runCatching { reader.read().screen }
        main.post { if (!closed && epoch.get() == token) done(result) }
      }
    }, 700)
  }

  override fun createPrompt(goal: String, screen: TaskScreen, apps: List<TaskApp>, history: List<String>): String =
    if (ai?.provider == null) TaskPrompt.local(goal, screen, apps, history) else TaskProtocol.prompt(goal, screen, apps, history)

  override fun plan(prompt: String, done: (Result<String>) -> Unit) {
    val selected = ai ?: return done(Result.failure(IllegalStateException("Chưa chọn AI")))
    planner.request(prompt, selected, done)
  }

  override fun execute(screen: TaskScreen, step: TaskStep, done: (TaskExecution) -> Unit) {
    val token = epoch.get()
    worker.execute {
      val outcome = runCatching {
        val fresh = reader.read(includeStructure = step.operation == TaskOperation.DRAG)
        if (closed || epoch.get() != token || !canOperate()) TaskExecution.STALE
        else {
          val effective: TaskStep? = when {
            step.operation in setOf(TaskOperation.OPEN_APP, TaskOperation.BACK, TaskOperation.HOME,
              TaskOperation.WAIT) -> step
            step.node.isBlank() && step.label.isNotBlank() -> resolveLabeled(fresh, step)?.let { step.copy(node = it) }
            fresh.screen.fingerprint == screen.fingerprint -> step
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
      }.getOrDefault(TaskExecution.FAILED)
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
    return matches
      .sortedWith(
        compareByDescending<TaskNode> { TaskProtocol.labelScore(step.label, it.label) }
          .thenBy { it.label.length }
          .thenBy { it.top }
          .thenBy { it.left }
      )
      .firstOrNull()
      ?.id
  }

  private fun resolveTarget(planned: TaskScreen, step: TaskStep, fresh: CapturedTaskScreen): String? {
    val target = planned.nodes.firstOrNull { it.id == step.node } ?: return null
    val matches = fresh.screen.nodes.filter {
      matchesName(it.label, target.label) && (it.viewId == target.viewId || it.viewId.isEmpty() || target.viewId.isEmpty()) &&
        it.role == target.role && (!needsNodeAction(step.operation) || step.operation.wire in it.actions) &&
        (target.checked == null || it.checked == target.checked)
    }
    return matches
      .sortedWith(
        compareByDescending<TaskNode> { TaskProtocol.labelScore(target.label, it.label) }
          .thenBy { it.label.length }
          .thenBy { it.top }
          .thenBy { it.left }
      )
      .firstOrNull()
      ?.id
  }

  private fun needsNodeAction(operation: TaskOperation): Boolean = operation in setOf(TaskOperation.CLICK,
    TaskOperation.LONG_CLICK, TaskOperation.SET_TEXT, TaskOperation.PRESS_ENTER,
    TaskOperation.SCROLL_FORWARD, TaskOperation.SCROLL_BACKWARD)

  private fun apps(): List<TaskApp> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return service.packageManager.queryIntentActivities(intent, 0)
      .map { TaskApp(it.activityInfo.packageName, it.loadLabel(service.packageManager).toString()) }
      .distinctBy { it.packageName }.sortedBy { it.name }
  }

  private fun matchesName(fresh: String, planned: String): Boolean {
    if (fresh.isBlank() || planned.isBlank()) return fresh.isBlank() && planned.isBlank()
    return TaskProtocol.labelScore(planned, fresh) > 0
  }

  override fun changed(state: TaskState, message: String) {
    if (closed || state == lastState) return
    lastState = state
    val displayMessage = formatUserMessage(message)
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
        AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.CANCEL)
        announce(displayMessage)
      }
      TaskState.PAUSED -> {
        AssistantSoundEffects.stopAiThinkingPulse()
        announce(displayMessage)
      }
      TaskState.FINISHED -> {
        AssistantSoundEffects.stopAiThinkingPulse()
        AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.AI_DONE)
        display(MaterialComponentUtils.alertDialogBuilder(service).setTitle(R.string.task_result).setMessage(displayMessage)
          .setPositiveButton(R.string.task_close, null).setNeutralButton(R.string.task_new) { _, _ -> showEntry() })
        announce(displayMessage)
      }
      TaskState.FAILED -> {
        AssistantSoundEffects.stopAiThinkingPulse()
        AssistantSoundEffects.play(service, AssistantSoundEffects.Sound.AI_ERROR)
        display(MaterialComponentUtils.alertDialogBuilder(service).setTitle(R.string.task_result).setMessage(displayMessage)
          .setPositiveButton(R.string.task_close, null).setNeutralButton(R.string.task_new) { _, _ -> showEntry() })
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
            SpeechController.SpeakOptions.create().setQueueMode(mode),
          )
        }
      },
    )
  }

  override fun cancelOperations() {
    AssistantSoundEffects.stopAiThinkingPulse()
    epoch.incrementAndGet()
    if (plannerHandle.isInitialized()) planner.cancel()
    dismissDialog()
  }

  /**
   * Handles a spoken sentence that did not match a built-in quick voice command by routing it to
   * Meridian Assistant's offline screen controller or configured AI task engine. Returns false if
   * neither offline commands nor an AI provider can handle it, so the caller can report it as
   * unrecognized without prompting for AI setup.
   */
  /** Tier 2: runs Meridian Assistant's offline screen/multi-step engine without invoking AI. */
  fun runOfflineFromVoice(goal: String): Boolean {
    val trimmed = goal.trim()
    if (trimmed.isEmpty() || trimmed.length > 4000 || !canOperate()) return false
    draft = trimmed
    dismissDialog()
    cancelVoice()
    offline.cancel()
    if (engine?.active == true) engine?.cancel()
    return offline.start(trimmed)
  }

  /** Tier 3: runs the configured local or cloud AI task engine after offline tiers did not match. */
  fun runAiFromVoice(goal: String): Boolean {
    val trimmed = goal.trim()
    if (trimmed.isEmpty() || trimmed.length > 4000 || !canOperate()) return false
    val choice = TaskAiCatalog.selected(service)
    val problem = TaskAiCatalog.problem(service)
    if (choice == null || problem != null) {
      if (!problem.isNullOrBlank()) announce(problem)
      return !problem.isNullOrBlank()
    }
    draft = trimmed
    dismissDialog()
    cancelVoice()
    offline.cancel()
    if (engine?.active == true) engine?.cancel()
    lastState = TaskState.IDLE
    TaskAiCatalog.select(service, choice)
    ai = choice
    engine = TaskEngine(this, apps())
    engine?.start(trimmed)
    return true
  }

  fun runFromVoice(goal: String): Boolean = runOfflineFromVoice(goal) || runAiFromVoice(goal)

  private fun close() {
    closed = true
    AssistantVoiceSpeaker.get(service).stop(AssistantVoiceSpeaker.OWNER_ASSISTANT)
    cancelVoice()
    offline.cancel()
    engine?.cancel()
    if (plannerHandle.isInitialized()) planner.close()
    worker.shutdownNow()
    dismissDialog()
  }

  companion object {
    private var instance: TaskAssistant? = null

    @JvmStatic fun show(service: TalkBackService) {
      val controller = instance ?: TaskAssistant(service).also { instance = it }
      controller.show()
    }

    @JvmStatic fun runOfflineFromVoice(service: TalkBackService, goal: String): Boolean {
      val controller = instance ?: TaskAssistant(service).also { instance = it }
      return controller.runOfflineFromVoice(goal)
    }

    @JvmStatic fun suggestOfflineFromVoice(goal: String): Array<String>? {
      val s = OfflineTaskCommand.suggest(goal) ?: return null
      return arrayOf(s.displayAction, s.resolvedCommand)
    }

    @JvmStatic fun runAiFromVoice(service: TalkBackService, goal: String): Boolean {
      val controller = instance ?: TaskAssistant(service).also { instance = it }
      return controller.runAiFromVoice(goal)
    }

    @JvmStatic fun runFromVoice(service: TalkBackService, goal: String): Boolean {
      val controller = instance ?: TaskAssistant(service).also { instance = it }
      return controller.runFromVoice(goal)
    }

    @JvmStatic fun onAccessibilityEvent(event: AccessibilityEvent) { instance?.event(event) }

    @JvmStatic fun onGesture(): Boolean = instance?.userInput() == true

    @JvmStatic fun onKeyEvent(event: KeyEvent): Boolean = instance?.keyEvent(event) == true

    @JvmStatic fun closeService() { instance?.close(); instance = null }

    @JvmStatic fun onVoiceResult(token: Long, text: String?) {
      instance?.voiceResult(token, text)
    }
  }
}
