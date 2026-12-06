package com.google.android.accessibility.talkback.actor.voicecommands

import com.google.android.accessibility.talkback.taskassistant.TaskNode
import com.google.android.accessibility.talkback.taskassistant.TaskScreen
import org.junit.Assert.*
import org.junit.Test

class VoiceCommandMessageSenderTest {
  private val screen = TaskScreen(1, "sms.app", "Tin nhắn", "before", listOf(
    TaskNode("name", "Lan; 0901111111", "title", "TextView", emptySet(), text = "Lan"),
    TaskNode("edit", "Tin nhắn", "input", "EditText", setOf("set_text"), text = "Xin chào"),
    TaskNode("send", "Gửi", "send", "Button", setOf("click")),
  ))

  @Test fun sendingRequiresTheSameAppRecipientAndExactDraft() {
    assertNotNull(VoiceCommandMessageSender.sendStep(screen, "Lan", "0901111111", "Xin chào", "sms.app"))
    assertNull(VoiceCommandMessageSender.sendStep(screen, "Mai", "0902222222", "Xin chào", "sms.app"))
    assertNull(VoiceCommandMessageSender.sendStep(screen, "Lan", "0901111111", "Nội dung khác", "sms.app"))
    assertNull(VoiceCommandMessageSender.sendStep(screen.copy(packageName = "other.app"), "Lan", "0901111111", "Xin chào", "sms.app"))
    assertNull(VoiceCommandMessageSender.sendStep(screen.copy(nodes = screen.nodes + screen.nodes.last().copy(id = "second")), "Lan", "0901111111", "Xin chào", "sms.app"))
    assertNull(VoiceCommandMessageSender.sendStep(screen.copy(nodes = screen.nodes.map { if (it.id == "name") it.copy(label = "Lan") else it }), "Lan", "0901111111", "Xin chào", "sms.app"))
  }

  @Test fun aButtonPressDoesNotProveThatTheDraftWasSent() {
    assertFalse(VoiceCommandMessageSender.sentVisible(screen, "Lan", "0901111111", "Xin chào", "sms.app"))
    val after = screen.copy(nodes = listOf(screen.nodes[0], screen.nodes[1].copy(text = ""),
      TaskNode("message", "Xin chào", "body", "TextView", emptySet(), text = "Xin chào")))
    assertTrue(VoiceCommandMessageSender.sentVisible(after, "Lan", "0901111111", "Xin chào", "sms.app"))
    assertFalse(VoiceCommandMessageSender.sentVisible(after, "Lan", "0901111111", "Xin chào", "sms.app", previousCount = 1))
    assertFalse(VoiceCommandMessageSender.sentVisible(after.copy(truncated = true), "Lan", "0901111111", "Xin chào", "sms.app"))
  }

  @Test fun aMessageBodyCannotStandInForTheRecipientHeader() {
    val wrongChat = screen.copy(nodes = screen.nodes.map {
      if (it.id == "name") it.copy(label = "Mai; 0902222222") else it
    } + TaskNode("body", "Lan; 0901111111", "message_body", "TextView", emptySet()))
    assertNull(VoiceCommandMessageSender.sendStep(wrongChat, "Lan", "0901111111", "Xin chào", "sms.app"))
  }
}
