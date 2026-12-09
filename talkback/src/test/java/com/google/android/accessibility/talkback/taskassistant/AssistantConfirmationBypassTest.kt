package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandCallDialog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantConfirmationBypassTest {

  @Test
  fun spokenGoalAutoExecutesWhenConfirmationsDisabled() {
    assertTrue(TaskAssistant.shouldAutoExecuteSpokenGoal(confirmationsEnabled = false, spoken = "Nhấn nút gửi"))
    assertTrue(TaskAssistant.shouldAutoExecuteSpokenGoal(confirmationsEnabled = false, spoken = "Gọi anh Đạt"))
    assertFalse(TaskAssistant.shouldAutoExecuteSpokenGoal(confirmationsEnabled = false, spoken = "   "))
    assertFalse(TaskAssistant.shouldAutoExecuteSpokenGoal(confirmationsEnabled = false, spoken = "a".repeat(4001)))
    assertFalse(TaskAssistant.shouldAutoExecuteSpokenGoal(confirmationsEnabled = true, spoken = "Nhấn nút gửi"))
  }

  @Test
  fun callAppGoalOmitsConfirmationRequirementWhenDisabled() {
    val withConfirm = VoiceCommandCallDialog.buildCallAppGoal(
      appDisplayName = "Zalo",
      displayName = "Anh Đạt",
      number = "0901234567",
      confirmBeforeCall = true,
    )
    assertTrue(withConfirm.contains("Xác nhận trước khi gọi"))

    val withoutConfirm = VoiceCommandCallDialog.buildCallAppGoal(
      appDisplayName = "Zalo",
      displayName = "Anh Đạt",
      number = "0901234567",
      confirmBeforeCall = false,
    )
    assertFalse(withoutConfirm.contains("Xác nhận trước khi gọi"))
    assertTrue(withoutConfirm.contains("Thực hiện gọi ngay"))
  }
}
