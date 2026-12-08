package com.google.android.accessibility.talkback.taskassistant

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistantToolsTest {
  @Test fun naturalMathDoesNotRequireTheNameOfACalculator() {
    assertEquals("1 + 1 - 2", AssistantCalculator.expression("1 + 1 - 2"))
    assertEquals("1 + 1 - 2", AssistantCalculator.expression("một cộng một trừ hai"))
    assertEquals("sqrt(5)", AssistantCalculator.expression("căn bậc hai của năm"))
    assertEquals("sin(30)", AssistantCalculator.expression("sin của ba mươi độ"))
    assertNull(AssistantCalculator.expression("Mở Shopee của Năm"))
    assertNull(AssistantCalculator.expression("Gửi 1 + 1 cho Nam"))
    assertNull(AssistantCalculator.expression("0901234567"))
  }

  @Test fun laterStepsReuseTypedResultsWithoutChangingVietnameseContent() {
    val result = JSONObject().put("status", "success").put("data", JSONObject().put("text", "Nguyễn Văn Năm: 1 + 1 − 2").put("value", 0))
    val args = JSONObject().put("text", "$" + "result.text").put("value", "$" + "result.value").put("title", "Bản dịch")
    val resolved = AssistantTools.resolveArguments(args, result)
    assertEquals("Nguyễn Văn Năm: 1 + 1 − 2", resolved.getString("text"))
    assertEquals(0, resolved.getInt("value"))
    assertEquals("Bản dịch", resolved.getString("title"))
  }

  @Test(expected = IllegalArgumentException::class)
  fun aFailedStepCannotBecomeInputToADestructiveLaterStep() {
    AssistantTools.resolveArguments(JSONObject().put("text", "$" + "result.text"), JSONObject().put("status", "error").put("data", JSONObject().put("text", "không được lưu")))
  }

  @Test fun nativeToolsCanBeBatchedAndOnlyInstalledIdsAreAccepted() {
    val tool = TaskNode("tool:casio_calculator/calculate", "Tính biểu thức", "", "MeridianTool", setOf("tool"))
    val screen = TaskScreen(1, "app", "", "a", listOf(tool))
    val plan = TaskProtocol.parsePlan("""{"steps":[{"action":"tool","tool":"tool:casio_calculator/calculate","arguments":{"expression":"1+1-2"}}]}""", screen, emptyList()) as TaskProtocol.TaskPlan.Sequence
    assertEquals(TaskOperation.TOOL, plan.steps.single().operation)
    assertEquals("1+1-2", JSONObject(plan.steps.single().text).getString("expression"))
    assertThrows(IllegalArgumentException::class.java) { TaskProtocol.parse("""{"action":"tool","tool":"tool:missing/run","arguments":{}}""", screen, emptyList()) }
  }

  @Test fun failedOrUnverifiedToolOutputsCannotProveCompletion() {
    val failed = TaskNode("result:1", """{"status":"error","message":"Không lưu được"}""", "", "ToolResult", emptySet())
    val screen = TaskScreen(1, "app", "", "a", listOf(failed))
    val step = TaskStep(1, TaskOperation.DONE, "result:1", evidence = "Không lưu được")
    assertFalse(TaskProtocol.completionVerified("Dịch rồi lưu", screen, step, ""))
    val success = failed.copy(label = """{"status":"success","message":"Đã lưu tài liệu mới","data":{"id":"doc-1"}}""")
    assertTrue(TaskProtocol.completionVerified("Dịch rồi lưu", screen.copy(nodes = listOf(success)), step.copy(evidence = "doc-1"), ""))
  }

  @Test fun customFileActionsAreValidatedAgainstTheCurrentNode() {
    val node = TaskNode("n0", "Bản ghi", "", "TextView", setOf("custom_action", "action:2131230010:Đổi tên"))
    val screen = TaskScreen(1, "app", "", "a", listOf(node))
    assertEquals(TaskOperation.CUSTOM_ACTION, TaskProtocol.parse("""{"action":"custom_action","node":"n0","text":"2131230010"}""", screen, emptyList()).operation)
    assertThrows(IllegalArgumentException::class.java) { TaskProtocol.parse("""{"action":"custom_action","node":"n0","text":"2131230011"}""", screen, emptyList()) }
  }
}
