package com.google.android.accessibility.talkback.taskassistant

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistantToolsTest {
  @Test fun naturalMathDoesNotRequireTheNameOfACalculator() {
    assertEquals("1 + 1 - 2", AssistantCalculator.expression("1 + 1 - 2"))
    assertEquals("1 + 1 - 2", AssistantCalculator.expression("một cộng một trừ hai"))
    assertEquals("10 - 3 + 2", AssistantCalculator.expression("mười trừ ba rồi cộng hai"))
    assertEquals("10 + 3 - 2", AssistantCalculator.expression("mười cộng ba xong trừ hai"))
    assertEquals("2 + 3 * 4 / 2", AssistantCalculator.expression("hai cộng ba nhân bốn chia hai"))
    assertEquals("10 - 3 + 2", AssistantCalculator.expression("mười trừ ba, sau đó cộng hai"))
    assertEquals("1.5 + 2.2 - 0.7", AssistantCalculator.expression("một phẩy năm cộng hai phẩy hai trừ không phẩy bảy"))
    assertEquals("1.5+2.2", AssistantCalculator.expression("1,5+2,2"))
    assertEquals("10 + 3 - 2", AssistantCalculator.expression("lấy mười cộng với ba rồi trừ đi hai"))
    assertEquals("1+1-2", AssistantCalculator.expression("1+1−2"))
    assertEquals("sqrt(5)", AssistantCalculator.expression("căn bậc hai của năm"))
    assertEquals("sin(30)", AssistantCalculator.expression("sin của ba mươi độ"))
    assertNull(AssistantCalculator.expression("Mở Shopee của Năm"))
    assertNull(AssistantCalculator.expression("Gửi 1 + 1 cho Nam"))
    assertNull(AssistantCalculator.expression("0901234567"))
  }

  @Test fun mixedBasicArithmeticKeepsPrecedenceSignsDecimalsAndExactIntermediateResults() {
    val cases = mapOf("1+1-2" to "0", "10-3+2" to "9", "10+3-2" to "11", "2+3*4/2" to "8", "(2+3)*4" to "20", "2(3+4)" to "14", "2-(-3)+1" to "6", "1.5+2.2-0.7" to "3", "0.1+0.2" to "0.3", "1/3+1/3+1/3" to "1", "100000000000000000000+1-100000000000000000000" to "1")
    for ((input, expected) in cases) assertEquals(input, expected, AssistantArithmetic.evaluate(input).decimal().first)
    assertThrows(IllegalArgumentException::class.java) { AssistantArithmetic.evaluate("1/(2-2)") }
  }

  @Test fun longVietnameseResultsRemainValidBoundedPreviewsWithoutChangingTheOriginal() {
    val text = "Tiếng Việt đủ dấu và ký hiệu 🟢 ".repeat(500)
    val original = JSONObject().put("status", "success").put("tool", "tool:documents/read").put("message", text)
      .put("data", JSONObject().put("text", text))
    val preview = AssistantTools.previewResult(original)
    assertTrue(preview.toByteArray(Charsets.UTF_8).size <= 3000)
    assertTrue(JSONObject(preview).getBoolean("preview"))
    assertEquals(text, original.getJSONObject("data").getString("text"))
  }

  @Test fun pagedTextKeepsTheOriginalResultAndCursorUntilEveryCharacterHasBeenRead() {
    val text = "Một, hai, ba 🟢. ".repeat(300)
    val joined = StringBuilder()
    var cursor = 0
    do {
      val page = AssistantTools.resultPage("result:12", text, JSONObject().put("offset", cursor).put("limit", 101).put("path", "text"))
      assertEquals("result:12", page.getString("source_id"))
      assertEquals("text", page.getString("path"))
      joined.append(page.getString("text"))
      cursor = page.getInt("next")
    } while (cursor < text.length)
    assertEquals(text, joined.toString())
    val single = AssistantTools.resultPage("result:12", "🟢x", JSONObject().put("limit", 1))
    assertEquals("🟢", single.getString("text"))
    assertEquals(2, single.getInt("next"))
  }

  @Test fun arrayPagesDoNotDropSettingsBetweenRequests() {
    val source = org.json.JSONArray((0 until 35).map { JSONObject().put("key", "setting-$it") })
    val keys = mutableListOf<String>()
    var cursor = 0
    do {
      val page = AssistantTools.resultPage("result:2", source, JSONObject().put("offset", cursor).put("limit", 10))
      val items = page.getJSONArray("items")
      for (i in 0 until items.length()) keys += items.getJSONObject(i).getString("key")
      cursor = page.getInt("next")
    } while (cursor < source.length())
    assertEquals((0 until 35).map { "setting-$it" }, keys)
  }

  @Test fun laterStepsReuseTypedResultsWithoutChangingVietnameseContent() {
    val result = JSONObject().put("status", "success").put("data", JSONObject().put("text", "Nguyễn Văn Năm: 1 + 1 − 2").put("value", 0))
    val args = JSONObject().put("text", "$" + "result.text").put("value", "$" + "result.value").put("title", "Bản dịch")
    val resolved = AssistantTools.resolveArguments(args, result)
    assertEquals("Nguyễn Văn Năm: 1 + 1 − 2", resolved.getString("text"))
    assertEquals(0, resolved.getInt("value"))
    assertEquals("Bản dịch", resolved.getString("title"))
  }

  @Test fun namedReferencesKeepTheOriginalInputAvailableAfterAFailedTranslation() {
    val source = JSONObject().put("status", "success").put("data", JSONObject().put("text", "Văn bản gốc"))
    val failed = JSONObject().put("status", "error")
    val args = JSONObject().put("text", JSONObject().put("${'$'}result", "result:1").put("path", "text"))
    assertEquals("Văn bản gốc", AssistantTools.resolveArguments(args, failed, mapOf("result:1" to source)).getString("text"))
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
    val success = failed.copy(label = """{"status":"success","tool":"tool:documents/save","message":"Đã lưu tài liệu mới","data":{"id":"doc-1"}}""")
    assertTrue(TaskProtocol.completionVerified("Dịch rồi lưu", screen.copy(nodes = listOf(success)), step.copy(evidence = "doc-1"), ""))
    assertFalse(TaskProtocol.completionVerified("Dịch rồi lưu", screen.copy(nodes = listOf(success.copy(id = "n0"))), step.copy(node = "n0", evidence = "doc-1"), ""))
  }

  @Test fun customFileActionsAreValidatedAgainstTheCurrentNode() {
    val node = TaskNode("n0", "Bản ghi", "", "TextView", setOf("custom_action", "action:2131230010:Đổi tên"))
    val screen = TaskScreen(1, "app", "", "a", listOf(node))
    assertEquals(TaskOperation.CUSTOM_ACTION, TaskProtocol.parse("""{"action":"custom_action","node":"n0","text":"2131230010"}""", screen, emptyList()).operation)
    assertThrows(IllegalArgumentException::class.java) { TaskProtocol.parse("""{"action":"custom_action","node":"n0","text":"2131230011"}""", screen, emptyList()) }
  }
}
