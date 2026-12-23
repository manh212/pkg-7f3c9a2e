package com.google.android.accessibility.talkback.soundthemes

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BuiltInSoundThemesTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()
  private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

  @Test fun fiveBundledThemesCoverEveryEventWithDistinctFilesAndTitanIsDefault() {
    val themes = SoundThemes.installed(context).filter { it.isBuiltIn }
    assertEquals(BuiltInSoundThemes.ids, themes.map { it.id })
    assertEquals(listOf("Titan Tinh Xảo", "Sương Mai & Ánh Sáng", "Ánh Mai Mộc", "Ngọc Bích & Pha Lê", "Meridian"),
      themes.map { it.manifest.name })
    assertEquals(BuiltInSoundThemes.DEFAULT, SoundThemes.active(context, prefs("fresh")).id)
    val defaultTheme = themes.single { it.id == BuiltInSoundThemes.DEFAULT }
    val sounds = SoundThemes.soundFiles(defaultTheme)
    assertEquals(defaultTheme.id, SoundThemes.SOUND_KEYS, sounds.keys)
    assertEquals(95, sounds.values.map { it.path }.distinct().size)
    assertTrue(sounds.values.all { it.length() > 44 })
    assertTrue(defaultTheme.manifest.warnings.isEmpty())
    assertTrue(defaultTheme.manifest.vibrations.keys.containsAll(SoundThemes.SOUND_KEYS))
    assertEquals(98, defaultTheme.manifest.vibrationPatterns().size)
    assertTrue(defaultTheme.manifest.vibrationPatterns().values.all { it.isNotEmpty() })
    val separate = listOf("clock_announcement", "notification_before", "dictation_start", "dictation_end")
    assertEquals(4, separate.map { sounds.getValue(it).readBytes().contentHashCode() }.distinct().size)
    for (remote in themes.filter { it.id != BuiltInSoundThemes.DEFAULT }) {
      assertNull(remote.defaults)
    }
  }

  @Test fun bundledThemesKeepOriginalPhotoAndAssistantSoundsUnlessManuallyCustomized() {
    val settings = prefs("original-feature-sounds")
    val preserved = listOf("photo_shutter", "photo_countdown", "photo_alignment_locked",
      "asst_wake_warm", "asst_success", "asst_ai_thinking")
    for (id in listOf(BuiltInSoundThemes.DEFAULT)) {
      SoundThemes.activate(context, settings, id)
      val theme = SoundThemes.active(context, settings)
      val sounds = SoundThemes.soundFiles(theme)
      val feedback = SoundThemes.feedback(context, settings)
      for (key in preserved) {
        assertTrue(key, sounds.containsKey(key))
        assertFalse(key, feedback.soundPaths.containsKey(key))
        val item = SoundThemes.SOUNDS.single { it.key == key }
        assertNull(SoundThemes.soundFile(context, settings, item))
        assertNull(SoundThemes.defaultSoundFile(theme, item))
      }
      assertTrue(feedback.soundPaths.containsKey("focus"))
    }
    SoundThemes.activate(context, settings, BuiltInSoundThemes.DEFAULT)
    val theme = SoundThemes.active(context, settings)
    val file = File(theme.directory, SoundThemes.fileName("photo_shutter", "wav", 73451L))
    file.parentFile!!.mkdirs()
    try {
      file.writeBytes(byteArrayOf(1, 2, 3))
      val playback = SoundThemes.feedback(context, settings).soundPaths
      assertEquals(file.path, playback["photo_shutter"])
      assertNull(playback["asst_success"])
    } finally {
      file.delete()
    }
  }

  @Test fun editsSurviveOriginalReinstallationAndResetRestoresOnlyThatTheme() {
    val prefs = prefs("edits")
    SoundThemes.activate(context, prefs, BuiltInSoundThemes.DEFAULT)
    val theme = SoundThemes.active(context, prefs)
    val focus = SoundThemes.SOUNDS.first { it.key == "focus" }
    val original = SoundThemes.defaultSoundFile(theme, focus)!!.readBytes()
    theme.directory.mkdirs()
    val custom = File(theme.directory, SoundThemes.fileName(focus.key, "wav", 123))
    custom.writeBytes(byteArrayOf(1, 2, 3))
    File(theme.defaults, ".ready").delete()
    val reloaded = SoundThemes.theme(context, theme.id)!!
    assertArrayEquals(custom.readBytes(), SoundThemes.soundFiles(reloaded).getValue(focus.key).readBytes())
    assertTrue(SoundThemes.overrides(reloaded).containsKey(focus.key))
    SoundThemes.removeSound(context, prefs, focus)
    assertArrayEquals(original, SoundThemes.soundFiles(SoundThemes.active(context, prefs)).getValue(focus.key).readBytes())
    assertTrue(SoundThemes.overrides(SoundThemes.active(context, prefs)).isEmpty())
    assertTrue(SoundThemes.overrides(SoundThemes.theme(context, "suong-mai-anh-sang")!!).isEmpty())
  }

  @Test fun noneAndResetDoNotDeleteBundledFilesAndExportCarriesAllEventsAndCredits() {
    val prefs = prefs("none")
    SoundThemes.activate(context, prefs, BuiltInSoundThemes.DEFAULT)
    val item = SoundThemes.SOUNDS.first { it.key == "dictation_start" }
    val original = SoundThemes.defaultSoundFile(SoundThemes.active(context, prefs), item)!!
    SoundThemes.setNone(context, prefs, item)
    assertTrue(original.isFile)
    assertTrue(SoundThemes.isNone(context, prefs, item))
    SoundThemes.removeAllSounds(context, prefs)
    assertFalse(SoundThemes.isNone(context, prefs, item))
    val output = ByteArrayOutputStream()
    assertEquals(95, SoundThemes.export(context, prefs, BuiltInSoundThemes.DEFAULT, output))
    val names = mutableSetOf<String>()
    ZipInputStream(output.toByteArray().inputStream()).use { zip ->
      while (true) names += (zip.nextEntry ?: break).name
    }
    assertTrue(names.containsAll(SoundThemes.SOUND_KEYS.map { "$it.wav" }))
    assertTrue("CREDITS.md" in names)
    assertTrue("LICENSE.txt" in names)
  }

  @Test fun migrationPreservesImportedThemeAndEditedLegacyTheme() {
    val custom = SoundThemes.saveDraft(context, SoundThemes.createDraft(context, SoundThemeManifest("User theme")).id)
    val prefs = prefs("imported")
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, custom.id).commit()
    assertEquals(custom.id, SoundThemes.active(context, prefs).id)
    val legacy = SoundThemes.theme(context, SoundThemes.BACKTALK)!!
    legacy.directory.mkdirs()
    val override = File(legacy.directory, SoundThemes.fileName("focus", "wav", 2))
    override.writeBytes(byteArrayOf(1, 2))
    val oldPrefs = prefs("legacy-edited")
    oldPrefs.edit().putString(SoundThemes.PREF_ACTIVE, legacy.id).commit()
    assertEquals(legacy.id, SoundThemes.active(context, oldPrefs).id)
    assertTrue(override.isFile)
  }

  @Test fun untouchedPreviousDefaultMigratesOnceAndExplicitMeridianChoiceStays() {
    val prefs = prefs("legacy")
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, SoundThemes.BACKTALK).commit()
    assertEquals(BuiltInSoundThemes.DEFAULT, SoundThemes.active(context, prefs).id)
    SoundThemes.activate(context, prefs, SoundThemes.BACKTALK)
    assertEquals(SoundThemes.BACKTALK, SoundThemes.active(context, prefs).id)
    SoundThemes.delete(context, prefs, SoundThemes.BACKTALK)
    assertEquals(SoundThemes.BACKTALK, SoundThemes.active(context, prefs).id)
    assertEquals(95, SoundThemes.soundFiles(SoundThemes.theme(context, BuiltInSoundThemes.DEFAULT)!!).size)
  }

  @Test fun matchedHapticsDifferByThemeAndMutingDoesNotReplaceListHaptics() {
    assertTrue(SoundThemes.theme(context, BuiltInSoundThemes.DEFAULT)!!.manifest.vibrationPatterns().getValue("focus").isNotEmpty())
    val prefs = prefs("haptics")
    SoundThemes.activate(context, prefs, BuiltInSoundThemes.DEFAULT)
    val theme = SoundThemes.active(context, prefs)
    val feedback = SoundThemes.feedback(context, prefs)
    val original = theme.manifest.vibrationPatterns()
    assertArrayEquals(original.getValue("chime_up"), feedback.vibrations.getValue("list_entered_pattern"))
    assertArrayEquals(original.getValue("clock_announcement"), feedback.vibrations.getValue("lib_new_clock"))
    val muted = feedback.vibrationsPlaying(setOf("clock_announcement_pattern"))
    assertTrue(muted.getValue("clock_announcement").isEmpty())
    assertTrue(muted.getValue("lib_new_clock").isEmpty())
    assertTrue(muted.getValue("dictation_start").isNotEmpty())
  }

  @Test fun fileImportAcceptsContentStreamsAndRejectsLinksAndPrivateFilePaths() {
    val activity = SoundThemeInstallActivity()
    val uri = Uri.parse("content://documents/theme.zip")
    assertNotNull(activity.sourceOf(SoundThemeInstallActivity.fileIntent(context, uri)))
    assertNotNull(activity.sourceOf(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri)))
    assertNull(activity.sourceOf(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "https://example.com/theme.zip")))
    assertNull(activity.sourceOf(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/theme.zip"))))
    assertNull(activity.sourceOf(Intent(Intent.ACTION_VIEW, Uri.parse("file:///data/private/theme.zip"))))
  }
}
