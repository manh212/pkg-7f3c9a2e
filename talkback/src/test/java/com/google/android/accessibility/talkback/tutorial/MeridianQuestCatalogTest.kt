package com.google.android.accessibility.talkback.tutorial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeridianQuestCatalogTest {
  @Test fun sixLessonsAndFourteenIndependentTasks() {
    val core = MeridianQuestCatalog.lessons
    val topics = Topic.values()
    assertEquals(6, core.size)
    assertEquals(14, topics.size)
    assertEquals(20, (core.map { it.id } + topics.map { it.id }).toSet().size)
    assertTrue(core.all { it.steps.isNotEmpty() })
    assertTrue(core.none { it.id.contains("keyboard") })
    assertEquals(listOf(Skill.LETTER, Skill.SLIDER, Skill.PIN, Skill.ANSWER, Skill.WORD),
      core[3].steps.map { it.skill })
    assertEquals(Skill.values().toList(), core.flatMap { it.steps }.map { it.skill })
    val keys = MeridianQuestCatalog.settingsTourTopics.map { it.keyFragment }
    assertTrue(keys.containsAll(listOf("tts", "navigation", "input_settings", "profiles", "advanced", "keyboard_store")))
  }

  @Test fun everyStepResumesAndOnlyTheLastStepResets() {
    val progress = LessonProgress()
    assertFalse(progress.changeLesson(-1))
    for ((index, lesson) in MeridianQuestCatalog.lessons.withIndex()) {
      for (step in lesson.steps) {
        val reopened = LessonProgress(progress.checkpoint)
        assertEquals(index, reopened.index)
        assertEquals(step, reopened.step)
        assertFalse(progress.changeLesson(1))
        assertTrue(progress.complete(step.skill))
        assertFalse(progress.complete(step.skill))
      }
      assertTrue(progress.done)
      if (!progress.last) {
        assertTrue(LessonProgress(progress.checkpoint).done)
        assertTrue(progress.changeLesson(1))
      }
    }
    assertFalse(progress.changeLesson(1))
    assertNull(progress.checkpoint)
    assertEquals(Skill.FIND, LessonProgress(progress.checkpoint).step?.skill)
  }

  @Test fun hintsAreOnlyGivenOncePerStep() {
    val progress = LessonProgress()
    repeat(2) {
      assertNull(progress.mistake())
      assertNotNull(progress.mistake())
      repeat(5) { assertNull(progress.mistake()) }
      assertTrue(progress.complete(progress.step!!.skill))
    }
    assertNull(progress.mistake())
  }

  @Test fun obsoleteProgressCannotSkipALesson() {
    for (invalid in listOf("missing/3", "core_touch_safety/90", "core_touch_safety/-1")) {
      assertEquals(Skill.FIND, LessonProgress(invalid).step!!.skill)
    }
    val lesson = LessonProgress("core_up_down_unified/4")
    assertTrue(lesson.changeLesson(-1))
    assertEquals(Skill.BACK, lesson.step!!.skill)
  }

  @Test fun writingRequiresSelectionAndCopyBeforeClearingAndOnlyCutsTheLastPhrase() {
    val lesson = WritingLesson()
    val sample = "Hẹn lúc bốn giờ"
    assertFalse(lesson.accept(""))
    assertTrue(lesson.accept("Hẹn lúc 3 giờ."))
    assertTrue(lesson.accept(sample))
    assertFalse(lesson.accept(sample, copied = true))
    assertTrue(lesson.accept(sample, selected = true))
    assertFalse(lesson.accept(""))
    assertTrue(lesson.accept(sample, copied = true))
    assertTrue(lesson.accept(""))
    assertTrue(lesson.accept(sample))
    assertFalse(lesson.accept(""))
    assertTrue(lesson.accept("Hẹn lúc"))
    assertFalse(lesson.accept("Hẹn lúcbốn giờ"))
    assertTrue(lesson.accept(sample))
    assertEquals(EditStep.DONE, lesson.step)
  }
}
