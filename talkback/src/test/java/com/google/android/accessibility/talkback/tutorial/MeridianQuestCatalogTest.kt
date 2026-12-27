package com.google.android.accessibility.talkback.tutorial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeridianQuestCatalogTest {
  @Test
  fun catalog_hasFifteenChaptersAcrossFiveRegions() {
    assertEquals(15, MeridianQuestCatalog.chapters.size)
    assertEquals(5, MeridianQuestCatalog.chapters.map { it.region }.toSet().size)
  }

  @Test
  fun catalog_hasUniqueIdsAndNonEmptySteps() {
    val ids = MeridianQuestCatalog.chapters.map { it.id }
    assertEquals(ids.size, ids.toSet().size)
    assertTrue(MeridianQuestCatalog.chapters.all { it.steps.isNotEmpty() })
  }

  @Test
  fun catalog_excludesExternalKeyboardChapters() {
    assertTrue(MeridianQuestCatalog.chapters.none { it.id.contains("keyboard", ignoreCase = true) })
  }

  @Test
  fun settingsTour_coversCoreAndBackupSections() {
    val keys = MeridianQuestCatalog.settingsTourTopics.map { it.keyFragment }.toSet()
    assertTrue("tts" in keys)
    assertTrue("navigation" in keys)
    assertTrue("input_settings" in keys)
    assertTrue("profiles" in keys)
    assertTrue("advanced" in keys)
    assertTrue("keyboard_store" in keys)
  }
}
