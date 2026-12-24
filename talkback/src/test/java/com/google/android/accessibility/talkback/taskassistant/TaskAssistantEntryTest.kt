package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.selectMeridianReader
import android.app.Activity
import android.app.KeyguardManager
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Looper
import android.os.Handler
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.utils.ServiceStateListener
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAccessibilityService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["com.google.android.accessibility.talkback.licensing"],
  shadows = [TaskAssistantEntryTest.LicenseShadow::class, TaskAssistantEntryTest.ControlShadow::class])
class TaskAssistantEntryTest {
  @org.junit.Before fun selectReader() { selectMeridianReader(true) }

  @Implements(value = DeviceLicenseManager::class, isInAndroidSdk = false)
  class LicenseShadow {
    companion object {
      @Implementation @JvmStatic fun restricted(context: Context): Boolean = false
    }
  }

  @Implements(AccessibilityService::class)
  class ControlShadow : ShadowAccessibilityService() {
    var shown: List<AccessibilityWindowInfo> = emptyList()
    var onRead: (() -> Unit)? = null
    @Implementation override fun getWindows(): List<AccessibilityWindowInfo> {
      onRead?.invoke()
      return shown
    }
  }

  @Test fun openingAnAppWaitsForItsForegroundBeforeClickingTheNextTarget() {
    checkAppLaunch(appear = true)
  }

  @Test fun aFailedAppLaunchStopsBeforeTouchingATargetInThePreviousApp() {
    checkAppLaunch(appear = false)
  }

  private fun checkAppLaunch(appear: Boolean) {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    val control = shadowOf(service) as ControlShadow
    val clicks = mutableListOf<String>()
    val launcher = liveNode("launcher", "")
    val icon = liveNode("launcher", "Zalo", clickable = true)
    val wrongTarget = liveNode("launcher", "Tiếp tục", clickable = true)
    val correctTarget = liveNode("com.zalo", "Tiếp tục", clickable = true)
    shadowOf(launcher).addChild(icon)
    shadowOf(launcher).addChild(wrongTarget)
    for ((node, label) in listOf(icon to "icon", wrongTarget to "wrong", correctTarget to "correct")) {
      shadowOf(node).setOnPerformActionListener { action, _ ->
        if (action == AccessibilityNodeInfo.ACTION_CLICK) clicks += label
        true
      }
    }
    control.shown = listOf(liveWindow(launcher))
    val messages = mutableListOf<String>()
    val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
      TaskScreenReader(service), { true }, messages::add, apps = { listOf(TaskApp("com.zalo", "Zalo")) })
    try {
      assertTrue(runner.start("Mở Zalo rồi nhấn Tiếp tục"))
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
      assertEquals(listOf("icon"), clicks)
      assertTrue(runner.active)
      if (appear) {
        control.shown = listOf(liveWindow(correctTarget))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("icon", "correct"), clicks)
      } else {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
        assertEquals(listOf("icon"), clicks)
        assertTrue(messages.any { it.contains("Chưa xác nhận được ứng dụng đã mở") })
      }
      assertFalse(runner.active)
    } finally {
      runner.cancel()
    }
  }

  @Test fun cancellationDuringASnapshotPreventsTheAutomaticScroll() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    val control = shadowOf(service) as ControlShadow
    val root = liveNode("example.app", "Danh sách").apply {
      isScrollable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
      setBoundsInScreen(android.graphics.Rect(0, 0, 500, 800))
    }
    var scrolls = 0
    shadowOf(root).setOnPerformActionListener { action, _ ->
      if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) scrolls++
      true
    }
    control.shown = listOf(liveWindow(root))
    val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
      TaskScreenReader(service), { true }, {})
    var reads = 0
    control.onRead = { if (++reads == 3) runner.cancel() }
    try {
      assertTrue(runner.start("Nhấn mục Không có"))
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
      assertTrue(reads >= 3)
      assertEquals(0, scrolls)
      assertFalse(runner.active)
    } finally {
      control.onRead = null
      runner.cancel()
    }
  }

  @Test fun quickVoiceStepsWaitForTerminalResultsAndStopOnFailure() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    val commands = mutableListOf<String>()
    val completions = mutableListOf<(Boolean) -> Unit>()
    val messages = mutableListOf<String>()
    val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
      TaskScreenReader(service), { true }, messages::add,
      quickVoice = { command, done -> commands += command; completions += done; true }, cancelQuickVoice = {})
    try {
      assertTrue(runner.start("Hẹn giờ rồi tăng độ sáng 10 phần trăm"))
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
      assertEquals(1, commands.size)
      completions[0](true)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
      assertEquals(2, commands.size)
      completions[0](true)
      shadowOf(Looper.getMainLooper()).idle()
      assertTrue(runner.active)
      completions[1](false)
      shadowOf(Looper.getMainLooper()).idle()
      assertFalse(runner.active)
      assertTrue(messages.any { it.contains("Đã dừng các bước tiếp theo") })
    } finally {
      runner.cancel()
    }
  }

  @Test fun lateQuickVoiceResultsCannotResumeACancelledOrTimedOutChain() {
    for (timeout in listOf(false, true)) {
      val service = Robolectric.buildService(TalkBackService::class.java).get()
      val completions = mutableListOf<(Boolean) -> Unit>()
      var cancellations = 0
      val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
        TaskScreenReader(service), { true }, {},
        quickVoice = { _, done -> completions += done; true }, cancelQuickVoice = { cancellations++ })
      try {
        assertTrue(runner.start("Hẹn giờ rồi tăng độ sáng 10 phần trăm"))
        if (timeout) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61)) else runner.cancel()
        assertFalse(runner.active)
        assertEquals(1, cancellations)
        completions.single()(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(1, completions.size)
        assertFalse(runner.active)
      } finally {
        runner.cancel()
      }
    }
  }

  @Test fun rejectedQuickVoiceDoesNotAdvanceToTheNextCommand() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    var attempts = 0
    val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
      TaskScreenReader(service), { true }, {},
      quickVoice = { _, done -> attempts++; done(false); false }, cancelQuickVoice = {})
    try {
      assertTrue(runner.start("Hẹn giờ rồi tăng độ sáng 10 phần trăm"))
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
      assertEquals(1, attempts)
      assertFalse(runner.active)
    } finally {
      runner.cancel()
    }
  }

  @Test fun aiCannotRetargetAnOldNodeIntoAnotherApplicationWithTheSameLabel() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    val serviceInstance = TalkBackService::class.java.getDeclaredField("instance").apply { isAccessible = true }
    val previousService = serviceInstance.get(null)
    val assistant = TaskAssistant::class.java.getDeclaredConstructor(TalkBackService::class.java)
      .apply { isAccessible = true }.newInstance(service)
    val worker = TaskAssistant::class.java.getDeclaredField("worker").apply { isAccessible = true }
      .get(assistant) as java.util.concurrent.ExecutorService
    try {
      serviceInstance.set(null, service)
      TalkBackService::class.java.getDeclaredField("serviceState").apply { isAccessible = true }
        .setInt(service, ServiceStateListener.SERVICE_STATE_ACTIVE)
      shadowOf(service.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
      val target = liveNode("other.app", "Tiếp tục", clickable = true)
      var clicks = 0
      shadowOf(target).setOnPerformActionListener { _, _ -> clicks++; true }
      (shadowOf(service) as ControlShadow).shown = listOf(liveWindow(target))
      val current = TaskScreenReader(service).read().screen
      val planned = current.copy(packageName = "original.app", fingerprint = "previous")
      var outcome: TaskExecution? = null
      assistant.execute(planned, TaskStep(planned.id, TaskOperation.CLICK,
        current.nodes.first { "click" in it.actions }.id)) { outcome = it }
      worker.submit {}.get(5, TimeUnit.SECONDS)
      shadowOf(Looper.getMainLooper()).idle()
      assertEquals(TaskExecution.STALE, outcome)
      assertEquals(0, clicks)
    } finally {
      TaskAssistant::class.java.getDeclaredMethod("close").apply { isAccessible = true }.invoke(assistant)
      serviceInstance.set(null, previousService)
    }
  }

  private fun liveNode(packageName: String, label: String, clickable: Boolean = false): AccessibilityNodeInfo =
    AccessibilityNodeInfo.obtain().apply {
      this.packageName = packageName
      text = label
      isVisibleToUser = true
      isEnabled = true
      isClickable = clickable
      if (clickable) addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
      shadowOf(this).setRefreshReturnValue(true)
    }

  private fun liveWindow(root: AccessibilityNodeInfo): AccessibilityWindowInfo = AccessibilityWindowInfo.obtain().apply {
    shadowOf(this).apply {
      setId(root.windowId)
      setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      setRoot(root)
      setFocused(true)
    }
  }

  @Test fun screenCommandsUseLiveNodesWithoutAListAndRejectAChangedForegroundWindow() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    val clicked = mutableListOf<String>()
    val root = AccessibilityNodeInfo.obtain().apply {
      packageName = "example.app"
      isVisibleToUser = true
      isEnabled = true
    }
    for ((index, label) in listOf("Một", "Hai", "Ba").withIndex()) {
      val target = AccessibilityNodeInfo.obtain().apply {
        packageName = "example.app"
        text = label
        isVisibleToUser = true
        isEnabled = true
        isClickable = true
        setBoundsInScreen(android.graphics.Rect(0, index * 50, 100, index * 50 + 40))
        addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
      }
      shadowOf(target).setRefreshReturnValue(true)
      shadowOf(target).setOnPerformActionListener { action, _ ->
        if (action == AccessibilityNodeInfo.ACTION_CLICK) clicked.add(label)
        true
      }
      shadowOf(root).addChild(target)
    }
    val password = AccessibilityNodeInfo.obtain().apply {
      packageName = "example.app"
      text = "SECRET"
      isVisibleToUser = true
      isPassword = true
    }
    shadowOf(root).addChild(password)
    val window = AccessibilityWindowInfo.obtain()
    shadowOf(window).apply { setId(root.windowId); setType(AccessibilityWindowInfo.TYPE_APPLICATION); setRoot(root); setFocused(true) }
    val control = shadowOf(service) as ControlShadow
    control.shown = listOf(window)
    val reader = TaskScreenReader(service)
    val capture = reader.read(includeStructure = true)
    assertFalse(AssistantScreenIndex.describe(capture.screen).contains("SECRET"))
    for (index in 1..3) {
      val action = OfflineTaskScreen(capture.screen).decide(OfflineScreenStep.ScreenItem(index)) as OfflineTaskScreen.Decision.Act
      assertTrue(reader.perform(capture, action.step))
    }
    assertEquals(listOf("Một", "Hai", "Ba"), clicked)
    val otherRoot = AccessibilityNodeInfo.obtain().apply { packageName = "other.app"; isVisibleToUser = true }
    val other = AccessibilityWindowInfo.obtain()
    shadowOf(other).apply { setId(otherRoot.windowId); setType(AccessibilityWindowInfo.TYPE_APPLICATION); setRoot(otherRoot); setFocused(true) }
    control.shown = listOf(other)
    val action = OfflineTaskScreen(capture.screen).decide(OfflineScreenStep.ScreenItem(1)) as OfflineTaskScreen.Decision.Act
    assertFalse(reader.perform(capture, action.step))
    assertEquals(3, clicked.size)
    control.shown = emptyList()
    shadowOf(service).setRootInActiveWindow(root)
    assertEquals("example.app", reader.read().screen.packageName)
  }

  @Test fun stoppingContinuousListeningByTouchPreservesTheOpenTaskForm() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    service.setTheme(R.style.TalkBackSettings)
    com.google.android.accessibility.talkback.assistantvoice.AssistantVoicePrefs.markPrompted(service)
    TaskAssistant.closeService()
    val serviceInstance = TalkBackService::class.java.getDeclaredField("instance").apply { isAccessible = true }
    val previous = serviceInstance.get(null)
    val pluginId = "meridian_assistant"
    val root = java.io.File(service.noBackupFilesDir, "meridian-plugins/$pluginId")
    try {
      val version = java.io.File(root, "v1").apply { mkdirs() }
      java.io.File(version, "classes.dex").writeBytes(byteArrayOf(0))
      java.io.File(version, "manifest.json").writeText(org.json.JSONObject()
        .put("schema", 1).put("id", pluginId).put("type", "feature")
        .put("versionCode", 1).put("minHostApi", 3)
        .put("dex", "classes.dex").put("dexSha256", "0".repeat(64))
        .put("entryClass", "test.AssistantPlugin").toString())
      java.io.File(root, "state.json").writeText(org.json.JSONObject().put("active", 1).toString())
      assertTrue(com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.isInstalled(service))
      serviceInstance.set(null, service)
      TalkBackService::class.java.getDeclaredField("serviceState").apply { isAccessible = true }
        .setInt(service, ServiceStateListener.SERVICE_STATE_ACTIVE)
      TaskAssistant.show(service)
      val assistant = TaskAssistant::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null)
      val dialog = TaskAssistant::class.java.getDeclaredField("dialog").apply { isAccessible = true }.get(assistant) as AlertDialog
      val processor = com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandProcessor(service, null, null, null, null)
      processor.setPipeline(com.google.android.accessibility.talkback.Pipeline.FeedbackReturner { true })
      val actor = com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandActor(service, processor, null,
        com.google.android.accessibility.talkback.utils.SpeechRecognizerPerformer(service, 10000, true))
      actor.setPipeline(com.google.android.accessibility.talkback.Pipeline.FeedbackReturner { true })
      com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandActor::class.java.getDeclaredField("continuousActive")
        .apply { isAccessible = true }.setBoolean(actor, true)
      actor.onUserInteraction()
      assertTrue(dialog.isShowing)
    } finally {
      TaskAssistant.closeService()
      serviceInstance.set(null, previous)
      root.deleteRecursively()
    }
  }

  @Test fun typedTextRunsThroughTheExecuteButton() {
    checkVoiceReview(offline = null)
  }

  @Test fun structuralCaptureKeepsTheSameScreenFingerprintForConfirmedDragging() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    val root = AccessibilityNodeInfo.obtain().apply {
      packageName = "example.app"
      isVisibleToUser = true
      isEnabled = true
    }
    val child = AccessibilityNodeInfo.obtain().apply {
      packageName = "example.app"
      text = "Mục kéo"
      isVisibleToUser = true
      isEnabled = true
      isClickable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
    }
    shadowOf(root).addChild(child)
    val window = AccessibilityWindowInfo.obtain()
    shadowOf(window).apply {
      setId(root.windowId)
      setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      setRoot(root)
      setFocused(true)
    }
    (shadowOf(service) as ControlShadow).shown = listOf(window)
    val reader = TaskScreenReader(service)
    val planned = reader.read().screen
    val structural = reader.read(includeStructure = true).screen
    assertTrue(planned.fingerprint.isNotBlank())
    assertEquals(planned.fingerprint, structural.fingerprint)
  }
  @Test fun offlineSpeechRequiresReviewBeforeExecution() {
    checkVoiceReview(offline = true)
  }

  @Test fun onlineSpeechRequiresReviewBeforeExecution() {
    checkVoiceReview(offline = false)
  }

  @Test fun typingThenSendThenHomeClicksEachVisibleTargetInOrder() {
    checkScreenSequence(typingSucceeds = true)
  }

  @Test fun failedTypingCannotProceedToSend() {
    checkScreenSequence(typingSucceeds = false)
  }

  private fun checkScreenSequence(typingSucceeds: Boolean) {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    fun node(label: String) = AccessibilityNodeInfo.obtain().apply {
      packageName = "example.app"
      text = label
      isVisibleToUser = true
      isEnabled = true
      isClickable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
      shadowOf(this).setRefreshReturnValue(true)
    }
    val root = node("")
    val editor = node("").apply {
      hintText = "Tin nhắn"
      isEditable = true
      isFocused = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
    }
    val send = node("Gửi")
    val home = node("Trang chủ")
    for (child in listOf(editor, send, home)) shadowOf(root).addChild(child)
    val executed = mutableListOf<String>()
    shadowOf(editor).setOnPerformActionListener { action, args ->
      if (action == AccessibilityNodeInfo.ACTION_SET_TEXT && typingSucceeds) {
        editor.text = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
        executed += "Nhập"
      }
      typingSucceeds
    }
    for (target in listOf(send, home)) {
      shadowOf(target).setOnPerformActionListener { action, _ ->
        if (action == AccessibilityNodeInfo.ACTION_CLICK) executed += target.text.toString()
        true
      }
    }
    val window = AccessibilityWindowInfo.obtain()
    shadowOf(window).apply {
      setId(root.windowId)
      setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      setRoot(root)
      setFocused(true)
    }
    (shadowOf(service) as ControlShadow).shown = listOf(window)
    val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
      TaskScreenReader(service), { true }, {}, askConfirm = { _, yes -> yes(); true })
    try {
      assertTrue(runner.start("Nhập Mình tới rồi nhấn Gửi rồi nhấn Trang chủ"))
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
      assertEquals(if (typingSucceeds) listOf("Nhập", "Gửi", "Trang chủ") else emptyList<String>(), executed)
      assertEquals(!typingSucceeds, runner.active)
    } finally {
      runner.cancel()
    }
  }

  private fun checkVoiceReview(offline: Boolean?) {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    service.setTheme(R.style.TalkBackSettings)
    TaskAiCatalog.setLocal(SharedPreferencesUtils.getSharedPreferences(service), true)
    val assistant = TaskAssistant::class.java.getDeclaredConstructor(TalkBackService::class.java)
      .apply { isAccessible = true }.newInstance(service)
    fun set(name: String, value: Any) {
      TaskAssistant::class.java.getDeclaredField(name).apply { isAccessible = true }.set(assistant, value)
    }
    fun field(name: String): Any? = TaskAssistant::class.java.getDeclaredField(name)
      .apply { isAccessible = true }.get(assistant)
    val serviceInstance = TalkBackService::class.java.getDeclaredField("instance").apply { isAccessible = true }
    val previousService = serviceInstance.get(null)
    try {
      if (offline == null) {
        assistant.show()
        val dialog = field("dialog") as AlertDialog
        assertTrue(dialog.isShowing)
        val editor = views(dialog.window!!.decorView).filterIsInstance<KeyboardSafeEditText>().single()
        assertTrue(views(dialog.window!!.decorView).none { it is TaskAiPicker })
        editor.setText("Nhấn Tin nhắn")
        assertEquals("Nhấn Tin nhắn", editor.text.toString())
        assertEquals(service.getString(R.string.task_start), dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        assertNull(field("engine"))
        assertFalse((field("offline") as OfflineTaskRunner).active)
        serviceInstance.set(null, service)
        TalkBackService::class.java.getDeclaredField("serviceState").apply { isAccessible = true }
          .setInt(service, ServiceStateListener.SERVICE_STATE_ACTIVE)
        shadowOf(service.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        val executed = CountDownLatch(1)
        val target = AccessibilityNodeInfo.obtain().apply {
          packageName = "example.app"
          text = "Tin nhắn"
          isVisibleToUser = true
          isEnabled = true
          isClickable = true
          addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        }
        shadowOf(target).setRefreshReturnValue(true)
        shadowOf(target).setOnPerformActionListener { action, _ ->
          if (action == AccessibilityNodeInfo.ACTION_CLICK) executed.countDown()
          true
        }
        val window = AccessibilityWindowInfo.obtain()
        shadowOf(window).apply {
          setId(target.windowId)
          setType(AccessibilityWindowInfo.TYPE_APPLICATION)
          setRoot(target)
          setFocused(true)
        }
        (shadowOf(service) as ControlShadow).shown = listOf(window)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(executed.await(5, TimeUnit.SECONDS))
      } else {
        serviceInstance.set(null, service)
        TalkBackService::class.java.getDeclaredField("serviceState").apply { isAccessible = true }
          .setInt(service, ServiceStateListener.SERVICE_STATE_ACTIVE)
        shadowOf(service.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        val executed = CountDownLatch(1)
        val target = AccessibilityNodeInfo.obtain().apply {
          packageName = "example.app"
          text = "Tin nhắn"
          isVisibleToUser = true
          isEnabled = true
          isClickable = true
          addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        }
        shadowOf(target).setRefreshReturnValue(true)
        shadowOf(target).setOnPerformActionListener { action, _ ->
          if (action == AccessibilityNodeInfo.ACTION_CLICK) executed.countDown()
          true
        }
        val window = AccessibilityWindowInfo.obtain()
        shadowOf(window).apply {
          setId(target.windowId)
          setType(AccessibilityWindowInfo.TYPE_APPLICATION)
          setRoot(target)
          setFocused(true)
        }
        (shadowOf(service) as ControlShadow).shown = listOf(window)
        set("voicePending", true)
        set("voiceGeneration", 7L)
        TaskAssistant::class.java.getDeclaredMethod("voiceResult", java.lang.Long.TYPE, String::class.java)
          .apply { isAccessible = true }.invoke(assistant, 7L, "Nhấn Tin nhắn")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(1L, executed.count)
        val reviewed = field("dialog") as AlertDialog
        val editor = views(reviewed.window!!.decorView).filterIsInstance<KeyboardSafeEditText>().single()
        assertEquals("Nhấn Tin nhắn", editor.text.toString())
        reviewed.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(executed.await(5, TimeUnit.SECONDS))
        // The runner finishes on the main looper after the worker thread posts the
        // click result: wait for it to settle instead of asserting at once.
        var settled = false
        for (attempt in 0 until 20) {
          shadowOf(Looper.getMainLooper()).idle()
          if (!(field("offline") as OfflineTaskRunner).active) {
            settled = true
            break
          }
          Thread.sleep(100)
        }
        assertTrue(settled)
        assertNull(field("dialog"))
        assertNull(field("engine"))
      }
    } finally {
      TaskAssistant::class.java.getDeclaredMethod("close").apply { isAccessible = true }.invoke(assistant)
      serviceInstance.set(null, previousService)
    }
  }

  @Test fun aiPickerContainsOnlyAiControlsWithoutDuplicateSpeechOrHelpRows() {
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    activity.setTheme(R.style.TalkBackSettings)
    try {
      TaskAiCatalog.setLocal(SharedPreferencesUtils.getSharedPreferences(activity), true)
      val picker = TaskAiPicker(activity)
      activity.setContentView(picker)
      val labels = views(picker).filterIsInstance<TextView>().map { it.text.toString() }
      assertFalse(labels.contains(activity.getString(R.string.task_control_commands)))
      assertFalse(labels.contains(activity.getString(R.string.task_offline_voice_download)))
      assertFalse(labels.contains(activity.getString(R.string.task_offline_voice_model)))
      assertTrue(labels.any { it.contains(TaskAiCatalog.localModel(SharedPreferencesUtils.getSharedPreferences(activity)).name) })
    } finally {
      activity.setContentView(View(activity))
      activity.finish()
    }
  }

  private fun views(view: View): List<View> = buildList {
    add(view)
    if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
  }
}

