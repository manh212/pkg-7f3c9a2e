package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.*
import org.junit.Test

class AssistantScreenIndexTest {
  private fun button(id: String, label: String, top: Int, left: Int = 0) =
    TaskNode(id, label, "", "Button", setOf("click"), top = top, left = left, right = left + 50, bottom = top + 30)
  private fun screen(vararg nodes: TaskNode) = TaskScreen(1, "example.app", "Trang hiện tại", "v1", nodes.toList())

  @Test fun screenReadAndOrdinalClicksUseTheSameVisibleOrderOutsideLists() {
    val state = screen(button("three", "Thứ ba", 300), button("one", "Thứ nhất", 100), button("two", "Thứ hai", 200))
    assertEquals(listOf("one", "two", "three"), AssistantScreenIndex.items(state).map { it.id })
    val text = AssistantScreenIndex.describe(state)
    assertTrue(text.indexOf("Mục 1. Thứ nhất") < text.indexOf("Mục 2. Thứ hai"))
    for ((index, id) in listOf("one", "two", "three").withIndex()) {
      val result = OfflineTaskScreen(state).decide(OfflineScreenStep.ScreenItem(index + 1)) as OfflineTaskScreen.Decision.Act
      assertEquals(id, result.step.node)
    }
  }

  @Test fun duplicateWrappersDoNotShiftNumbersAndOutOfRangeCannotClickAnotherItem() {
    val parent = button("parent", "Đồng ý", 10)
    val duplicate = parent.copy(id = "child", parent = parent.id)
    val state = screen(parent, duplicate, button("other", "Đóng", 50))
    assertEquals(listOf("parent", "other"), AssistantScreenIndex.items(state).map { it.id })
    assertTrue(OfflineTaskScreen(state).decide(OfflineScreenStep.ScreenItem(3)) is OfflineTaskScreen.Decision.Speak)
  }

  @Test fun readingIncludesStaticContentAndReportsMissingOrTruncatedContent() {
    val text = TaskNode("text", "Nội dung đầy đủ", "", "TextView", emptySet(), top = 20)
    assertTrue(AssistantScreenIndex.describe(screen(text)).contains(text.label))
    assertTrue(AssistantScreenIndex.describe(screen(text).copy(truncated = true)).contains("chưa lấy được hết"))
    assertTrue(AssistantScreenIndex.describe(screen()).contains("chưa cung cấp"))
  }

  @Test fun naturalScreenCommandsDoNotTurnClicksIntoTypingOrConsumeMessageBodies() {
    for (command in listOf("Màn hình có gì?", "Đọc trên màn hình có gì", "Đọc toàn bộ nội dung màn hình", "Trợ lý ơi đọc màn hình")) {
      assertEquals(command, OfflineTaskCommand.ReadScreen, OfflineTaskCommand.parse(command))
    }
    for (command in listOf("Nhấp vào mục thứ nhất", "Nhấn mục thứ nhất trên màn hình", "Bấm mục thứ nhất", "Chạm vào mục đầu tiên")) {
      assertEquals(command, OfflineTaskCommand.ScreenItem(1), OfflineTaskCommand.parse(command))
    }
    assertEquals(OfflineTaskCommand.ScreenItem(2), OfflineTaskCommand.parse("Nhấp mục thứ hai"))
    assertEquals(OfflineTaskCommand.ScreenItem(3), OfflineTaskCommand.parse("Nhấp mục thứ ba"))
    assertEquals(OfflineTaskCommand.Input("mục thứ nhất"), OfflineTaskCommand.parse("Nhập mục thứ nhất"))
    for (command in listOf("Nhấp nút Gửi", "Nhấp vào Gửi", "Hãy nhấp vào nút Gửi")) {
      assertEquals(command, OfflineTaskCommand.Click("Gửi"), OfflineTaskCommand.parse(command))
    }
    assertEquals(OfflineTaskCommand.Input("Gửi"), OfflineTaskCommand.parse("Nhập Gửi"))
    assertNull(OfflineTaskCommand.parse("Nhấp nút"))
    val message = OfflineTaskCommand.parse("Nhắn An màn hình có gì")
    assertFalse(message is OfflineTaskCommand.ReadScreen)
    assertFalse(message is OfflineTaskCommand.ScreenItem)
    assertNull(OfflineTaskCommand.parse("Nhắn mục thứ hai"))
  }
}

