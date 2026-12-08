package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.*
import org.junit.Test

class AssistantToolSequenceTest {
  private class Host : TaskHost {
    var observation: ((Result<TaskScreen>) -> Unit)? = null
    var reply: ((Result<String>) -> Unit)? = null
    var execution: ((TaskExecution) -> Unit)? = null
    var planned = 0
    var performed = 0
    var output = ""
    override fun observe(done: (Result<TaskScreen>) -> Unit) { observation = done }
    override fun plan(prompt: String, done: (Result<String>) -> Unit) { planned++; reply = done }
    override fun execute(screen: TaskScreen, step: TaskStep, done: (TaskExecution) -> Unit) { performed++; execution = done }
    override fun toolResult(): String = output
    override fun changed(state: TaskState, message: String) {}
    override fun cancelOperations() {}
    fun screen(screen: TaskScreen) { val callback = observation!!; observation = null; callback(Result.success(screen)) }
  }
  private val screen = TaskScreen(1, "app", "", "one", listOf(
    TaskNode("tool:documents/read", "Đọc tài liệu", "", "MeridianTool", setOf("tool")),
    TaskNode("tool:documents/save", "Lưu tài liệu", "", "MeridianTool", setOf("tool")),
  ))
  private val sequence = """{"steps":[{"action":"tool","tool":"tool:documents/read","arguments":{"id":"doc-1"}},{"action":"tool","tool":"tool:documents/save","arguments":{"text":"${'$'}result.text"}}]}""".replace("${'$'}result", "$" + "result")

  @Test fun knownToolStepsRunWithoutAnotherAiRequestBetweenThem() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Đọc rồi lưu tài liệu mới")
    host.screen(screen)
    host.reply!!(Result.success(sequence))
    host.output = """{"status":"success","data":{"text":"Nội dung có dấu"}}"""
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(screen.copy(id = 2, fingerprint = "two"))
    assertEquals(2, host.performed)
    assertEquals(1, host.planned)
  }

  @Test fun aFailedReadNeverContinuesToSavingAndLateCompletionCannotResumeCancellation() {
    val host = Host()
    val engine = TaskEngine(host, emptyList())
    engine.start("Đọc rồi lưu tài liệu mới")
    host.screen(screen)
    host.reply!!(Result.success(sequence))
    host.output = """{"status":"error","message":"Không tìm thấy tài liệu"}"""
    host.execution!!(TaskExecution.PERFORMED)
    host.screen(screen.copy(id = 2, fingerprint = "error"))
    assertEquals(1, host.performed)
    assertEquals(2, host.planned)
    engine.cancel()
    host.reply!!(Result.success(sequence))
    assertEquals(TaskState.CANCELLED, engine.state)
    assertEquals(1, host.performed)
  }
}
