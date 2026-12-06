package com.google.android.accessibility.talkback.actor.voicecommands

import android.app.KeyguardManager
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.talkback.taskassistant.TaskOperation
import com.google.android.accessibility.talkback.taskassistant.TaskProtocol
import com.google.android.accessibility.talkback.taskassistant.TaskScreen
import com.google.android.accessibility.talkback.taskassistant.TaskScreenReader
import com.google.android.accessibility.talkback.taskassistant.TaskStep
import java.util.concurrent.Executors
import java.util.function.BooleanSupplier
import java.util.function.Consumer

object VoiceCommandMessageSender {
  private val worker = Executors.newSingleThreadExecutor()
  private val main by lazy { Handler(Looper.getMainLooper()) }

  internal fun recipientVisible(screen: TaskScreen, name: String, number: String): Boolean {
    val wantedName = TaskProtocol.normalize(name)
    val wantedNumber = normalizedNumber(number)
    val headers = screen.nodes.filter { node ->
      "set_text" !in node.actions && Regex("(?:^|[_/])(title|toolbar|recipient|contact|conversation_name|address)(?:$|[_/])")
        .containsMatchIn(node.viewId.lowercase())
    }.flatMap { it.label.split(';') } + screen.title
    return headers.any { label ->
        wantedNumber.isBlank() && wantedName.isNotBlank() && TaskProtocol.normalize(label) == wantedName ||
          wantedNumber.length >= 7 && normalizedNumber(label) == wantedNumber
    }
  }

  internal fun sendStep(screen: TaskScreen, name: String, number: String, text: String, packageName: String): TaskStep? {
    if (packageName.isBlank() || screen.packageName != packageName || screen.truncated ||
        !recipientVisible(screen, name, number)) return null
    val editor = screen.nodes.filter { "set_text" in it.actions }.singleOrNull() ?: return null
    if (editor.text != text) return null
    val button = screen.nodes.filter { "click" in it.actions &&
      TaskProtocol.normalize(it.label) in setOf("gui", "send", "gui sms", "send sms", "gui tin nhan", "send message")
    }.singleOrNull() ?: return null
    return TaskStep(screen.id, TaskOperation.CLICK, node = button.id)
  }

  internal fun sentVisible(screen: TaskScreen, name: String, number: String, text: String, packageName: String,
    previousCount: Int = 0): Boolean =
    screen.packageName == packageName && !screen.truncated && recipientVisible(screen, name, number) &&
      screen.nodes.filter { "set_text" in it.actions }.singleOrNull()?.text == "" &&
      screen.nodes.count { "set_text" !in it.actions && it.text == text } > previousCount

  @JvmStatic
  fun send(service: TalkBackService, name: String, number: String, text: String, packageName: String,
    allowed: BooleanSupplier, done: Consumer<String>) {
    fun active(): Boolean = allowed.getAsBoolean() && TalkBackService.isServiceActive() && !PauseController.isPaused() &&
      service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true
    val reader = TaskScreenReader(service)
    worker.execute {
      if (!active()) return@execute
      var previousCount = 0
      val performed = runCatching {
        val capture = reader.read()
        val step = sendStep(capture.screen, name, number, text, packageName) ?: return@runCatching false
        previousCount = capture.screen.nodes.count { "set_text" !in it.actions && it.text == text }
        active() && reader.perform(capture, step)
      }.getOrDefault(false)
      if (!performed) {
        main.post { if (active()) done.accept("Chưa xác minh được người nhận hoặc nội dung. Hãy kiểm tra và gửi trong ứng dụng") }
        return@execute
      }
      fun verify(attempt: Int) {
        main.postDelayed({
          if (!active()) return@postDelayed
          worker.execute {
            val verified = runCatching { sentVisible(reader.read().screen, name, number, text, packageName, previousCount) }.getOrDefault(false)
            main.post {
              if (!active()) return@post
              if (verified) done.accept("Đã thấy tin nhắn trong cuộc trò chuyện với $name")
              else if (attempt < 2) verify(attempt + 1)
              else done.accept("Đã nhấn gửi, chưa xác minh được trạng thái gửi. Hãy kiểm tra trong ứng dụng")
            }
          }
        }, 700L)
      }
      verify(0)
    }
  }

  private fun normalizedNumber(value: String): String {
    val digits = value.filter(Char::isDigit)
    return if (digits.startsWith("84") && digits.length in 11..12) "0" + digits.drop(2) else digits
  }
}
