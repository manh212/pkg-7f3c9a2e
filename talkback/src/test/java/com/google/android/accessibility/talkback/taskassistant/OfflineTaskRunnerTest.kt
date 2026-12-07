package com.google.android.accessibility.talkback.taskassistant

import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.TalkBackService
import java.time.Duration
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["com.google.android.accessibility.talkback.taskassistant"],
  shadows = [OfflineTaskRunnerTest.ReaderShadow::class])
class OfflineTaskRunnerTest {
  @Implements(value = TaskScreenReader::class, isInAndroidSdk = false)
  class ReaderShadow {
    @Implementation fun read(includeStructure: Boolean): CapturedTaskScreen = CapturedTaskScreen(current, 7, emptyMap())
    @Implementation fun perform(capture: CapturedTaskScreen, step: TaskStep): Boolean {
      performed.add(step)
      return true
    }
    companion object {
      lateinit var current: TaskScreen
      val performed = mutableListOf<TaskStep>()
    }
  }

  @Test fun acceptingAnAmbiguousTargetExecutesThatTargetAndKeepsTheRemainingSteps() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    val node = TaskNode("one", "Google", "one", "Button", setOf("click"), text = "Google", top = 10)
    ReaderShadow.current = TaskScreen(1, "launcher", "Trang chủ", "before",
      listOf(node, node.copy(id = "two", viewId = "two", top = 50)), windowId = 7)
    ReaderShadow.performed.clear()
    var question = ""
    var approve: (() -> Unit)? = null
    val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
      TaskScreenReader(service), { true }, {}, askConfirm = { text, yes -> question = text; approve = yes; true })
    try {
      assertTrue(runner.start("Nhấn Google rồi chờ một giây"))
      shadowOf(Looper.getMainLooper()).idle()
      assertTrue(question.contains("Google"))
      assertTrue(runner.active)
      assertTrue(ReaderShadow.performed.isEmpty())
      approve!!()
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
      assertEquals(1, ReaderShadow.performed.size)
      assertEquals("one", ReaderShadow.performed.single().node)
      assertFalse(runner.active)
    } finally {
      runner.cancel()
    }
  }

  @Test fun disabledConfirmationChoosesTheBestTargetAndCompletesTheRemainingSteps() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(service)
      .edit().putBoolean("pref_assistant_confirm_before_send", false).commit()
    val node = TaskNode("one", "Google", "one", "Button", setOf("click"), text = "Google", top = 10)
    ReaderShadow.current = TaskScreen(1, "launcher", "Trang chủ", "before",
      listOf(node, node.copy(id = "two", viewId = "two", top = 50)), windowId = 7)
    ReaderShadow.performed.clear()
    var confirmations = 0
    val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
      TaskScreenReader(service), { true }, {}, askConfirm = { _, _ -> confirmations++; true })
    try {
      assertTrue(runner.start("Nhấn Google rồi chờ một giây"))
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
      assertEquals(0, confirmations)
      assertEquals("one", ReaderShadow.performed.single().node)
      assertFalse(runner.active)
    } finally { runner.cancel() }
  }

  @Test fun disabledConfirmationPerformsImportantClickWithoutAsking() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(service)
      .edit().putBoolean("pref_assistant_confirm_before_send", false).commit()
    ReaderShadow.current = TaskScreen(1, "messages", "Tin nhắn", "before",
      listOf(TaskNode("send", "Gửi", "send", "Button", setOf("click"), text = "Gửi")), windowId = 7)
    ReaderShadow.performed.clear()
    var confirmations = 0
    val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
      TaskScreenReader(service), { true }, {}, askConfirm = { _, _ -> confirmations++; true })
    try {
      assertTrue(runner.start("Nhấn Gửi"))
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
      assertEquals(0, confirmations)
      assertEquals("send", ReaderShadow.performed.single().node)
      assertFalse(runner.active)
    } finally { runner.cancel() }
  }

  @Test fun cancellingWhileWaitingMakesALateApprovalHarmless() {
    val service = Robolectric.buildService(TalkBackService::class.java).get()
    val node = TaskNode("one", "Google", "one", "Button", setOf("click"), text = "Google")
    ReaderShadow.current = TaskScreen(1, "launcher", "Trang chủ", "before",
      listOf(node, node.copy(id = "two", viewId = "two")), windowId = 7)
    ReaderShadow.performed.clear()
    var approve: (() -> Unit)? = null
    val runner = OfflineTaskRunner(service, Handler(Looper.getMainLooper()), Executor { it.run() },
      TaskScreenReader(service), { true }, {}, askConfirm = { _, yes -> approve = yes; true })
    assertTrue(runner.start("Nhấn Google"))
    shadowOf(Looper.getMainLooper()).idle()
    runner.cancel()
    approve!!()
    shadowOf(Looper.getMainLooper()).idle()
    assertTrue(ReaderShadow.performed.isEmpty())
    assertFalse(runner.active)
  }
}
