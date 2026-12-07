package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.*
import org.junit.Test

class AssistantLanguageTest {
  @Test fun recognitionArtifactsAreNotExecutableRequests() {
    assertFalse(AssistantLanguage.usable("<<unk>>"))
    assertFalse(AssistantLanguage.usable("xin <<unk>> chào"))
    assertFalse(AssistantLanguage.usable("..."))
    assertTrue(AssistantLanguage.usable("Mở Google"))
  }

  @Test fun confirmationVariantsAreAcceptedButAnExplanationIsNotARejection() {
    listOf("có", "đúng", "ok", "chính xác", "Đúng rồi!").forEach {
      assertTrue(AssistantLanguage.affirmative(it))
    }
    assertFalse(AssistantLanguage.affirmative("không đúng"))
    assertFalse(AssistantLanguage.negative("Nhấn cái đấy để làm gì"))
    assertTrue(AssistantLanguage.negative("Không phải"))
  }

  @Test fun locationVariantsPreserveTheMeaningAndAccentedPlaceNames() {
    assertEquals("Tôi đang ở đâu", AssistantLanguage.pluginCommand("Thế vị trí của tôi hiện tại ở đâu?"))
    assertEquals("Tôi đang ở đâu", AssistantLanguage.pluginCommand("Vậy tôi đang ở đâu?"))
    assertEquals("Thời tiết Thái Bình", AssistantLanguage.pluginCommand("Thời tiết Thái Bình"))
    assertEquals("thái bình", AssistantLanguage.key("Thái Bình"))
  }

  @Test fun dateFollowUpsDoNotNeedAnAiPlanner() {
    assertEquals(2L, AssistantBasicQueries.parse("Thế ngày kia là thứ mấy?")!!.day)
    assertEquals(2L, AssistantBasicQueries.parse("Thế ngày kia là thế mấy")!!.day)
    assertEquals(1L, AssistantBasicQueries.parse("Còn ngày mai là ngày gì?")!!.day)
  }

  @Test fun predictableGoogleTypingUsesOneOfflineSequenceWithoutSubmitting() {
    val plan = OfflineTaskCommand.parse("Vào Google, nhấn tìm kiếm rồi gõ thời tiết Hà Nội")
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Open("Google"),
      OfflineTaskCommand.Click("Tìm kiếm"), OfflineTaskCommand.Input("thời tiết Hà Nội"))), plan)
  }
  @Test fun queryNormalizationPreservesArithmeticAndPunctuationInsideUserContent() {
    assertEquals("ngày mai là thứ mấy", AssistantLanguage.query("Vậy thì, ngày mai là thứ mấy?"))
    assertEquals("tính 0,1 + 0,2", AssistantLanguage.query("Tính 0,1 + 0,2"))
    assertEquals("2 * (3 - 1)", AssistantLanguage.query("2 * (3 - 1)?"))
  }
}
