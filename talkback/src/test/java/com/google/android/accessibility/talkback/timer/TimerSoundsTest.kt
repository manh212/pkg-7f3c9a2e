/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.timer

import android.content.Context
import org.robolectric.RuntimeEnvironment
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

/** The per-timer sound choices: storage, labelling, and falling back to the own sound. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TimerSoundsTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)

  @Before
  fun setUp() {
    prefs.edit().clear().commit()
    val directory = File(context.createDeviceProtectedStorageContext().dataDir, "timer_sounds")
    directory.listFiles()?.forEach { it.delete() }
    // The shadow player refuses every data source it has no media info for, so register
    // the staging file each slot's copy is probed from before it is renamed into place.
    for (slot in TimerSounds.Slot.entries) {
      ShadowMediaPlayer.addMediaInfo(
        DataSource.toDataSource(File(directory, slot.fileName + ".part").path),
        ShadowMediaPlayer.MediaInfo(),
      )
    }
  }

  @Test
  fun stopwatchStartStopAndMilestoneKeepIndependentCustomFiles() {
    val slots = listOf(TimerSounds.Slot.STOPWATCH_START, TimerSounds.Slot.STOPWATCH_STOP, TimerSounds.Slot.STOPWATCH)
    slots.forEachIndexed { index, slot ->
      assertEquals(TimerSounds.Result.OK, TimerSounds.setSound(context, prefs, slot,
        ByteArrayInputStream(byteArrayOf(index.toByte(), 7)), "ogg", "choice-$index"))
    }
    TimerSounds.useDefault(context, prefs, TimerSounds.Slot.STOPWATCH_START)
    assertNull(TimerSounds.soundFile(context, TimerSounds.Slot.STOPWATCH_START))
    assertEquals("choice-1", TimerSounds.label(context, prefs, TimerSounds.Slot.STOPWATCH_STOP))
    assertEquals("choice-2", TimerSounds.label(context, prefs, TimerSounds.Slot.STOPWATCH))
    assertTrue(TimerSounds.soundFile(context, TimerSounds.Slot.STOPWATCH_STOP)!!.readBytes().contentEquals(byteArrayOf(1, 7)))
    assertTrue(TimerSounds.soundFile(context, TimerSounds.Slot.STOPWATCH)!!.readBytes().contentEquals(byteArrayOf(2, 7)))
  }

  @Test
  fun noChoice_usesTheTimersOwnSound() {
    for (slot in TimerSounds.Slot.entries) {
      assertNull(TimerSounds.soundFile(context, slot))
      assertNull(TimerSounds.label(context, prefs, slot))
      assertFalse(TimerSounds.play(context, slot))
    }
  }

  @Test
  fun chosenSound_isStoredUnderItsLabel_andPlays() {
    val stored = byteArrayOf(1, 2, 3, 4)
    val result =
      TimerSounds.setSound(
        context,
        prefs,
        TimerSounds.Slot.STOPWATCH,
        ByteArrayInputStream(stored),
        "ogg",
        "my_sound",
      )

    assertEquals(TimerSounds.Result.OK, result)
    assertEquals("my_sound", TimerSounds.label(context, prefs, TimerSounds.Slot.STOPWATCH))
    assertTrue(TimerSounds.soundFile(context, TimerSounds.Slot.STOPWATCH)!!.readBytes()
      .contentEquals(stored))
    assertTrue(TimerSounds.play(context, TimerSounds.Slot.STOPWATCH))
    // The other timers are untouched.
    assertNull(TimerSounds.label(context, prefs, TimerSounds.Slot.CLOCK))
    assertFalse(TimerSounds.play(context, TimerSounds.Slot.CLOCK))
  }

  @Test
  fun useDefault_removesTheChoiceAndItsFile() {
    TimerSounds.setSound(
      context,
      prefs,
      TimerSounds.Slot.CLOCK,
      ByteArrayInputStream(byteArrayOf(9, 9)),
      "ogg",
      "tick",
    )

    TimerSounds.useDefault(context, prefs, TimerSounds.Slot.CLOCK)

    assertNull(TimerSounds.label(context, prefs, TimerSounds.Slot.CLOCK))
    assertNull(TimerSounds.soundFile(context, TimerSounds.Slot.CLOCK))
    assertFalse(prefs.contains(TimerSounds.Slot.CLOCK.key))
    assertFalse(TimerSounds.play(context, TimerSounds.Slot.CLOCK))
  }

  @Test
  fun missingCopiedFile_fallsBackToTheOwnSound() {
    TimerSounds.setSound(
      context,
      prefs,
      TimerSounds.Slot.COUNTDOWN,
      ByteArrayInputStream(byteArrayOf(7)),
      "ogg",
      "bell",
    )
    TimerSounds.soundFile(context, TimerSounds.Slot.COUNTDOWN)!!.delete()

    assertNull(TimerSounds.label(context, prefs, TimerSounds.Slot.COUNTDOWN))
    assertFalse(TimerSounds.play(context, TimerSounds.Slot.COUNTDOWN))
  }

  @Test
  fun oversizedSound_isRefused() {
    val result =
      TimerSounds.setSound(
        context,
        prefs,
        TimerSounds.Slot.CLOCK,
        ByteArrayInputStream(ByteArray(5 * 1024 * 1024 + 1)),
        "ogg",
        "huge",
      )

    assertEquals(TimerSounds.Result.TOO_LARGE, result)
    assertNull(TimerSounds.soundFile(context, TimerSounds.Slot.CLOCK))
    assertNull(TimerSounds.label(context, prefs, TimerSounds.Slot.CLOCK))
  }
}
