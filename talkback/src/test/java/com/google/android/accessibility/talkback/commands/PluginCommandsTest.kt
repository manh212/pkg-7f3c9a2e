package com.google.android.accessibility.talkback.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginCommandsTest {
  @Test
  fun lyricsCommandsDoNotReadClipboardOrFocus() {
    assertFalse(PluginCommands.needsInput("meridian_lyrics"))
    assertTrue(PluginCommands.needsInput("casio_calculator"))
    assertTrue(PluginCommands.needsInput("meridian_file_manager"))
  }

  @Test
  fun formatsAndParsesOpenAndHeadlessCommands() {
    val open = PluginCommands.openValue("casio_calculator")
    assertTrue(PluginCommands.isCommand(open))
    assertTrue(PluginCommands.isOpenCommand(open))
    assertEquals("casio_calculator", PluginCommands.parseOpen(open))
    assertNull(PluginCommands.parseCommand(open))

    val cmd = PluginCommands.commandValue("casio_calculator", "quick_calc")
    assertTrue(PluginCommands.isCommand(cmd))
    assertFalse(PluginCommands.isOpenCommand(cmd))
    assertNull(PluginCommands.parseOpen(cmd))
    assertEquals("casio_calculator" to "quick_calc", PluginCommands.parseCommand(cmd))

    assertFalse(PluginCommands.isCommand("SCRIPT:foo/bar"))
    assertNull(PluginCommands.parseCommand("PLUGIN_CMD:casio_calculator"))
    assertNull(PluginCommands.parseCommand("PLUGIN_CMD:/quick_calc"))
  }
}
