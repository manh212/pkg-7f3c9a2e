package com.google.android.accessibility.talkback.tutorial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class MeridianQuestCatalogTest {
  @Test
  fun catalogHasFiveCoreLessonsAndFourteenFocusedTopics() {
    val core = MeridianQuestCatalog.chapters.filter { it.tier == TutorialTier.CORE }
    val deep = MeridianQuestCatalog.chapters.filter { it.tier == TutorialTier.DEEP_DIVE }
    assertEquals(5, core.size)
    assertEquals(14, deep.size)
    assertEquals(19, MeridianQuestCatalog.chapters.size)
    assertEquals(19, MeridianQuestCatalog.chapters.map { it.id }.toSet().size)
    assertFalse(MeridianQuestCatalog.chapters.any { it.id.contains("lua") || it.id.contains("keyboard") })
  }

  @Test
  fun upDownUnifiedLessonContainsAllFiveContextsOnOneScreen() {
    val unified = MeridianQuestCatalog.chapters.first { it.id == "core_up_down_unified" }
    assertEquals(
      listOf("ctx_text", "ctx_slider", "ctx_card_action", "ctx_smart_call", "ctx_quick_tool"),
      unified.steps.map { it.id },
    )
  }

  @Test
  fun gestureFormatterAdaptsToModeAndReverseSwipe() {
    val viMode1 = TutorialGestureFormatter.resolveDirectionLabels(reverseSwipes = false, modeTwo = false, english = false)
    assertEquals("vuốt một ngón sang phải", viMode1.moveNext)
    assertEquals("vuốt một ngón xuống", viMode1.actNext)
    assertEquals("vuốt một ngón xuống rồi lên", viMode1.switchControlNext)
    assertEquals("vuốt ba ngón sang phải", viMode1.switchGroupNext)

    val viMode2 = TutorialGestureFormatter.resolveDirectionLabels(reverseSwipes = false, modeTwo = true, english = false)
    assertEquals("vuốt một ngón sang phải", viMode2.actNext)
    assertEquals("vuốt một ngón xuống", viMode2.switchControlNext)

    val viRev = TutorialGestureFormatter.resolveDirectionLabels(reverseSwipes = true, modeTwo = false, english = false)
    assertEquals("vuốt một ngón xuống", viRev.moveNext)
    assertEquals("vuốt một ngón sang phải", viRev.actNext)

    val enMode1 = TutorialGestureFormatter.resolveDirectionLabels(reverseSwipes = false, modeTwo = false, english = true)
    assertEquals("swipe right with one finger", enMode1.moveNext)
    assertEquals("swipe down with one finger", enMode1.actNext)
  }

  @Test
  fun liveAppCoachTracksListThenDetailThenDone() {
    val zalo = MeridianQuestCatalog.realAppCoachScripts.first { it.id == "zalo" }
    val listHit = LiveAppCoach.classifyScreen("Danh sách Tin nhắn maintab_message", zalo.listMarkers, zalo.detailMarkers)
    assertEquals(AppCoachStage.LIST_SCREEN, listHit)

    val afterList = LiveAppCoach.nextStageAfterVisit(AppCoachStage.ENTER_APP, listHit, visitedList = true, visitedDetail = false, hasDistinctDetail = true)
    assertEquals(AppCoachStage.LIST_SCREEN, afterList)

    val detailHit = LiveAppCoach.classifyScreen("chatlinelist Trả lời tin nhắn", zalo.listMarkers, zalo.detailMarkers)
    assertEquals(AppCoachStage.DETAIL_SCREEN, detailHit)

    val afterBoth = LiveAppCoach.nextStageAfterVisit(afterList, detailHit, visitedList = true, visitedDetail = true, hasDistinctDetail = true)
    assertEquals(AppCoachStage.DONE, afterBoth)
  }

  @Test
  fun settingsTourMatchesFocusedProfileBeforeTopLevel() {
    val smartHit = SettingsTourController.matchNarrationRes(
      profile = MeridianQuestCatalog.smartContextCoach,
      topLevelTopics = MeridianQuestCatalog.settingsTourTopics,
      preferenceKey = "smart_context_auto_switch",
    )
    assertNotNull(smartHit)
    assertTrue(smartHit!!.first.startsWith("smart_context:"))

    val unrelated = SettingsTourController.matchNarrationRes(
      profile = MeridianQuestCatalog.smartContextCoach,
      topLevelTopics = MeridianQuestCatalog.settingsTourTopics,
      preferenceKey = "pref_updates_screen",
    )
    assertNull(unrelated)

    val topLevelHit = SettingsTourController.matchNarrationRes(
      profile = null,
      topLevelTopics = MeridianQuestCatalog.settingsTourTopics,
      preferenceKey = "pref_account_center",
    )
    assertNotNull(topLevelHit)
    assertEquals("account_center", topLevelHit!!.first)
  }

  @Test
  fun allRealAppCoachScriptsCoverFourPrimaryApps() {
    assertEquals(
      listOf("zalo", "facebook", "messenger", "tiktok"),
      MeridianQuestCatalog.realAppCoachScripts.map { it.id },
    )
  }
}
