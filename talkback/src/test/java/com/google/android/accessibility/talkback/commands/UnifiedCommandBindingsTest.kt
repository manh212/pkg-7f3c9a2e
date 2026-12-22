package com.google.android.accessibility.talkback.commands

import org.junit.Assert.assertEquals
import com.google.android.accessibility.talkback.selector.SelectorController.Setting
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedCommandBindingsTest {

  @Test
  fun stripsGestureSetNumericSuffixOnly() {
    assertEquals(
      "pref_shortcut_right_and_down",
      UnifiedCommandBindings.stripGestureSetSuffix("pref_shortcut_right_and_down-1"),
    )
    assertEquals(
      "pref_shortcut_right_and_down",
      UnifiedCommandBindings.stripGestureSetSuffix("pref_shortcut_right_and_down"),
    )
    assertEquals(
      "pref_shortcut_custom-name",
      UnifiedCommandBindings.stripGestureSetSuffix("pref_shortcut_custom-name"),
    )
  }

  @Test
  fun exposesAllElevenTargetKindsAndEightResetScopes() {
    assertEquals(11, UnifiedCommandBindings.TargetKind.values().size)
    assertEquals(8, UnifiedCommandBindings.ResetScope.values().size)
    assertTrue(
      UnifiedCommandBindings.TargetKind.values().toSet().containsAll(
        listOf(
          UnifiedCommandBindings.TargetKind.TOUCH_GESTURE,
          UnifiedCommandBindings.TargetKind.FINGERPRINT_GESTURE,
          UnifiedCommandBindings.TargetKind.EDGE_GESTURE,
          UnifiedCommandBindings.TargetKind.BACK_TAP,
          UnifiedCommandBindings.TargetKind.KEYBOARD_SHORTCUT,
          UnifiedCommandBindings.TargetKind.VOLUME_KEY,
          UnifiedCommandBindings.TargetKind.FLOATING_KEY,
          UnifiedCommandBindings.TargetKind.MERIDIAN_MENU,
          UnifiedCommandBindings.TargetKind.CUSTOM_MENU,
          UnifiedCommandBindings.TargetKind.GESTURE_PROFILE,
          UnifiedCommandBindings.TargetKind.APP_GESTURE,
        )
      )
    )
    assertTrue(
      UnifiedCommandBindings.ResetScope.values().toSet().contains(
        UnifiedCommandBindings.ResetScope.FLOATING_KEYS
      )
    )
  }

  @Test
  fun prunesRedundantCommandsWhileKeepingUsefulOnes() {
    assertTrue(
      UnifiedCommandBindings.isPrunedCommand(
        Commands.readingControlValue(Setting.CLIPBOARD_HISTORY, next = true)
      )
    )
    assertTrue(
      UnifiedCommandBindings.isPrunedCommand(
        Commands.readingControlValue(Setting.WRAP_AROUND, next = false)
      )
    )
    assertTrue(UnifiedCommandBindings.isPrunedCommand("SPLIT_SCREEN"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("COPY_MORE"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("TOGGLE_SCRIPTS"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("PREVIOUS_HEADING_1"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("NEXT_CHECKBOX"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand(LauncherCommandActions.Action.CAMERA.value))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("ACTION_SETTING_ACTIVATE_CURRENT_ACTION"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("READ_CURRENT_TIME"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("NEXT_GRANULARITY"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("PREVIOUS_GRANULARITY"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("EDGE_GESTURE_PREVIOUS_SENTENCE"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("EDGE_GESTURE_NEXT_SENTENCE"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("COPY_FOCUSED"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("PAUSE_FEEDBACK"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("SELECT_NEXT_SELECTOR_GROUP"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("SELECT_PREVIOUS_SELECTOR_GROUP"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("CHECK_SPELLING_ALL"))

    assertFalse(
      UnifiedCommandBindings.isPrunedCommand(
        Commands.readingControlValue(Setting.SWITCH_TTS_ENGINE, next = true)
      )
    )
    assertFalse(
      UnifiedCommandBindings.isPrunedCommand(
        Commands.readingControlValue(Setting.CHANGE_BRIGHTNESS, next = true)
      )
    )
    assertFalse(UnifiedCommandBindings.isPrunedCommand("ADD_TO_CLIPBOARD"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand(LauncherCommandActions.Action.SYSTEM_SETTINGS.value))
  }
}
