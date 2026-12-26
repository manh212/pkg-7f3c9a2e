package com.google.android.accessibility.talkback.tutorial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeridianQuestCatalogTest {
  @Test
  fun catalog_hasQuickStartAndFourteenTopicsAcrossFiveRegions() {
    assertEquals(19, MeridianQuestCatalog.chapters.size)
    assertEquals(5, MeridianQuestCatalog.chapters.count { it.region == QuestRegion.QUICK_START })
    assertEquals(14, MeridianQuestCatalog.chapters.count { it.region != QuestRegion.QUICK_START })
    assertEquals(5, MeridianQuestCatalog.chapters.map { it.region }.toSet().size)
  }

  @Test
  fun catalog_hasUniqueIdsAndNonEmptySteps() {
    val ids = MeridianQuestCatalog.chapters.map { it.id }
    assertEquals(ids.size, ids.toSet().size)
    assertTrue(MeridianQuestCatalog.chapters.all { it.steps.isNotEmpty() })
  }

  @Test
  fun catalog_excludesRemovedLuaAndExternalKeyboardChapters() {
    assertTrue(MeridianQuestCatalog.chapters.none { it.id.contains("lua", ignoreCase = true) })
    assertTrue(MeridianQuestCatalog.chapters.none { it.id.contains("keyboard", ignoreCase = true) })
  }

  @Test
  fun realAppTargets_coverPopularFourAppsWithOptimizationPacks() {
    val ids = MeridianQuestCatalog.realAppTargets.map { it.id }
    assertEquals(listOf("zalo", "facebook", "messenger", "tiktok"), ids)
    assertTrue(MeridianQuestCatalog.realAppTargets.all { it.pluginId.startsWith("a11y_") })
    assertTrue(MeridianQuestCatalog.realAppTargets.all { it.packageNames.isNotEmpty() })
  }

  @Test
  fun storeCatalogs_coverVisionModulesAndCompanionApps() {
    assertEquals(13, MeridianQuestCatalog.visionFeatureModules.size)
    assertEquals(11, MeridianQuestCatalog.storeCompanionApps.size)
  }

  @Test
  fun settingsTour_coversAllFifteenTopLevelSections() {
    val keys = MeridianQuestCatalog.settingsTourTopics.map { it.keyFragment }.toSet()
    assertEquals(15, keys.size)
    assertTrue("tts" in keys)
    assertTrue("speech" in keys)
    assertTrue("sound_and_vibration" in keys)
    assertTrue("navigation" in keys)
    assertTrue("input_settings" in keys)
    assertTrue("typing" in keys)
    assertTrue("notifications" in keys)
    assertTrue("call" in keys)
    assertTrue("screen_info" in keys)
    assertTrue("tools" in keys)
    assertTrue("keyboard_store" in keys)
    assertTrue("advanced" in keys)
    assertTrue("updates" in keys)
    assertTrue("help_center" in keys)
    assertTrue("account_center" in keys)
  }
}
