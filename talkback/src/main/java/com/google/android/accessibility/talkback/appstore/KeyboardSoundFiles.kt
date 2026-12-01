package com.google.android.accessibility.talkback.appstore

import android.content.Context
import com.google.android.accessibility.talkback.timer.SoundFileStore
import com.google.android.accessibility.talkback.timer.SoundSlot

object KeyboardSoundFiles {
  const val SPACE_KEY = "pref_vietnamese_keyboard_key_sound_space"
  const val DIRECTORY = "key_sounds"

  enum class Slot(override val key: String, override val fileName: String) : SoundSlot {
    SPACE(SPACE_KEY, "space"),
    NORMAL("pref_vietnamese_keyboard_key_sound_normal", "normal"),
    DELETE("pref_vietnamese_keyboard_key_sound_delete", "delete"),
    ENTER("pref_vietnamese_keyboard_key_sound_enter", "enter");

    override val defaultResId = 0
  }

  val fileNames = Slot.entries.map { it.fileName }.toSet()

  fun backupJson(context: Context): String =
    SoundFileStore.backupSoundsJson(context, DIRECTORY, Slot.entries.toTypedArray())

  fun restoreBackup(context: Context, json: String): Boolean =
    SoundFileStore.restoreSounds(context, DIRECTORY, Slot.entries.toTypedArray(), json)
}
