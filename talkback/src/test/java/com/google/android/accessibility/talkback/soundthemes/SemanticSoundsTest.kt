package com.google.android.accessibility.talkback.soundthemes

import android.content.Context
import com.google.android.accessibility.talkback.individualfeedback.IndividualFeedbackSettings
import com.google.android.accessibility.talkback.individualfeedback.SemanticSoundEvents
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SemanticSoundsTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()
  private val prefs get() = context.getSharedPreferences("semantic-sounds-test", Context.MODE_PRIVATE)

  @Before fun reset() {
    prefs.edit().clear().commit()
  }

  @Test fun unrelatedEventsHaveIndependentResourceIdentities() {
    val keys = listOf("clock_announcement", "notification_before", "dictation_start", "dictation_end",
      "chime_up", "chime_down", "stopwatch_started", "stopwatch_stopped", "stopwatch_milestone",
      "countdown_finished", "reader_paused", "reader_resumed", "action_failed", "navigation_boundary", "complete")
    val ids = keys.map { context.resources.getIdentifier(it, "raw", context.packageName) }
    assertFalse(ids.contains(0))
    assertEquals(keys.size, ids.toSet().size)
    keys.zip(ids).forEach { (key, id) -> assertEquals(key, context.resources.getResourceEntryName(id)) }
    assertTrue(SoundThemes.SOUND_KEYS.containsAll(keys))
  }

  @Test fun changingDictationDoesNotReplaceNotificationsClockOrListNavigation() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Independent events"))
    val selected = listOf("dictation_start", "notification_before", "clock_announcement", "chime_up")
    selected.forEachIndexed { i, key ->
      File(draft.directory, SoundThemes.fileName(key, "wav", 1)).writeBytes(byteArrayOf(i.toByte()))
    }
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, draft.id).commit()
    val before = SoundThemes.feedback(context, prefs).soundPaths
    assertEquals(selected.size, selected.map { before.getValue(it) }.toSet().size)
    SoundThemes.removeSound(context, prefs, SoundThemes.SOUNDS.first { it.key == "dictation_start" })
    val after = SoundThemes.feedback(context, prefs).soundPaths
    assertNull(after["dictation_start"])
    selected.drop(1).forEach { assertEquals(before[it], after[it]) }
    assertEquals(after["clock_announcement"], after["lib_new_clock"])
  }

  @Test fun newEventFilesSurviveThemeExportWithoutMerging() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Semantic export"))
    val files = listOf("notification_before", "dictation_start", "dictation_end", "recorder_started", "vietnamese_key")
    files.forEachIndexed { i, key ->
      File(draft.directory, SoundThemes.fileName(key, "wav", 1)).writeBytes(byteArrayOf(i.toByte(), 17))
    }
    val output = ByteArrayOutputStream()
    assertEquals(files.size, SoundThemes.export(context, prefs, draft.id, output))
    val entries = mutableMapOf<String, ByteArray>()
    ZipInputStream(output.toByteArray().inputStream()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        entries[entry.name] = zip.readBytes()
      }
    }
    files.forEachIndexed { i, key -> assertArrayEquals(byteArrayOf(i.toByte(), 17), entries["$key.wav"]) }
  }

  @Test fun mutingNotificationDoesNotMuteDictationOrLists() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Mute one", sounds = mapOf("notification_before" to "none")))
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, draft.id).commit()
    val paths = SoundThemes.feedback(context, prefs).soundPaths
    assertEquals("none", paths["notification_before"])
    assertNull(paths["dictation_end"])
    assertNull(paths["chime_down"])
  }

  @Test fun priorMutedEventsMigrateOnceAndCanThenBeChangedIndependently() {
    prefs.edit().putStringSet(IndividualFeedbackSettings.PREF_MUTED_SOUNDS, setOf("chime_up")).commit()
    SemanticSoundEvents.migrateMuted(prefs)
    val migrated = prefs.getStringSet(IndividualFeedbackSettings.PREF_MUTED_SOUNDS, emptySet())!!.toMutableSet()
    assertTrue(migrated.containsAll(listOf("chime_up", "dictation_start", "reader_resumed")))
    assertFalse(migrated.contains("notification_before"))
    migrated.remove("dictation_start")
    prefs.edit().putStringSet(IndividualFeedbackSettings.PREF_MUTED_SOUNDS, migrated).commit()
    SemanticSoundEvents.migrateMuted(prefs)
    assertFalse(prefs.getStringSet(IndividualFeedbackSettings.PREF_MUTED_SOUNDS, emptySet())!!.contains("dictation_start"))
  }

  @Test fun untouchedSoundPreferencesRetainTheDefaultScreenMutes() {
    SemanticSoundEvents.migrateMuted(prefs)
    assertFalse(prefs.contains(IndividualFeedbackSettings.PREF_MUTED_SOUNDS))
    assertTrue(IndividualFeedbackSettings.mutedSoundResources(prefs)
      .containsAll(listOf("screen_on", "screen_off")))
  }

  @Test fun aMutedClickDoesNotSilencePreviouslyIndependentModuleSounds() {
    prefs.edit().putStringSet(IndividualFeedbackSettings.PREF_MUTED_SOUNDS, setOf("tick")).commit()
    IndividualFeedbackSettings.migrate(prefs)
    assertEquals(setOf("tick"), IndividualFeedbackSettings.mutedSoundResources(prefs))
  }

  @Test fun everyNewEventHasItsOwnFileAndClockKeepsItsLegacyAlias() {
    SemanticSoundEvents.parents.keys.forEach { key ->
      assertTrue(key, SoundThemes.SOUND_KEYS.contains(key))
      assertTrue(key, SoundThemes.hasOwnSound(context, key))
      assertEquals(listOf(key), SoundThemes.SOUNDS.first { it.key == key }.resourceNames)
    }
    assertTrue(SoundThemes.SOUNDS.first { it.key == "clock_announcement" }.resourceNames.contains("lib_new_clock"))
  }
}
