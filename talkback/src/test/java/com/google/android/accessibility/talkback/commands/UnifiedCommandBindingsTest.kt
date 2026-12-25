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
    assertFalse(UnifiedCommandBindings.isPrunedCommand("SPLIT_SCREEN"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand("COPY_MORE"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand("TOGGLE_SCRIPTS"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand("EDIT_NODE_ALIAS"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("PREVIOUS_HEADING_1"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("NEXT_CHECKBOX"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand(LauncherCommandActions.Action.CAMERA.value))
    assertFalse(UnifiedCommandBindings.isPrunedCommand("ACTION_SETTING_ACTIVATE_CURRENT_ACTION"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand("READ_CURRENT_TIME"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("NEXT_GRANULARITY"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("PREVIOUS_GRANULARITY"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("EDGE_GESTURE_PREVIOUS_SENTENCE"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("EDGE_GESTURE_NEXT_SENTENCE"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand("COPY_FOCUSED"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand("PAUSE_FEEDBACK"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand("SELECT_NEXT_SELECTOR_GROUP"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand("SELECT_PREVIOUS_SELECTOR_GROUP"))
    assertTrue(UnifiedCommandBindings.isPrunedCommand("CHECK_SPELLING_ALL"))

    assertFalse(
      UnifiedCommandBindings.isPrunedCommand(
        Commands.readingControlValue(Setting.SWITCH_TTS_ENGINE, next = true)
      )
    )
    assertFalse(UnifiedCommandBindings.isPrunedCommand("ADD_TO_CLIPBOARD"))
    assertFalse(UnifiedCommandBindings.isPrunedCommand(LauncherCommandActions.Action.ACCESSIBILITY_SETTINGS.value))
  }
}
