package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.*
import org.junit.Test

class AssistantTargetsTest {
  private fun screen(vararg nodes: TaskNode) = TaskScreen(1, "app", "Trang", "screen", nodes.toList())
  private fun button(id: String, name: String, top: Int = 0) = TaskNode(id, name, id, "Button",
    setOf("click"), text = name, top = top)

  @Test fun translatedLabelsResolveToTheActualButton() {
    val match = AssistantTargets.find(screen(button("search", "Search")),
      TaskStep(1, TaskOperation.CLICK, label = "Tìm kiếm"))!!
    assertEquals("search", match.node.id)
    assertFalse(match.uncertain)
  }

  @Test fun tiedCandidatesProduceOneConcreteProposalRequiringConfirmation() {
    val match = AssistantTargets.find(screen(button("second", "Google", 50), button("first", "Google", 10)),
      TaskStep(1, TaskOperation.CLICK, label = "Google"))!!
    assertEquals("first", match.node.id)
    assertTrue(match.uncertain)
  }

  @Test fun similarlySpelledNamesNeverBeatTheExactAccentedName() {
    val match = AssistantTargets.find(screen(button("a", "Lan"), button("b", "Lân")),
      TaskStep(1, TaskOperation.CLICK, label = "Lân"))!!
    assertEquals("b", match.node.id)
    assertFalse(match.uncertain)
  }

  @Test fun aMissingTargetDoesNotFallBackToAnUnrelatedButton() {
    assertNull(AssistantTargets.find(screen(button("delete", "Xóa")),
      TaskStep(1, TaskOperation.CLICK, label = "Tìm kiếm")))
  }
}
