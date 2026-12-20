/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.commands

import com.google.android.accessibility.talkback.quicksettings.QuickControl
import com.google.android.accessibility.talkback.recognition.RecognitionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtendedCommandActionsTest {

  @Test
  fun liveRecognitionModeActionsRoundTripAllModes() {
    assertEquals(14, RecognitionMode.entries.size)
    for (mode in RecognitionMode.entries) {
      val action = ExtendedCommandActions.liveRecognitionModeAction(mode)
      assertEquals(mode, ExtendedCommandActions.parseLiveRecognitionMode(action))
    }
    assertNull(ExtendedCommandActions.parseLiveRecognitionMode("UNKNOWN"))
  }

  @Test
  fun quickDeviceControlActionsRoundTripAllCuratedControls() {
    val controls = ExtendedCommandActions.QUICK_DEVICE_CONTROLS
    assertEquals(controls.size, controls.toSet().size)
    assertTrue(controls.containsAll(listOf(
      QuickControl.MOBILE_DATA, QuickControl.LOCATION, QuickControl.HOTSPOT,
      QuickControl.NFC, QuickControl.DARK_THEME, QuickControl.NIGHT_LIGHT,
    )))
    for (control in ExtendedCommandActions.QUICK_DEVICE_CONTROLS) {
      val action = ExtendedCommandActions.quickControlAction(control)
      assertEquals(control, ExtendedCommandActions.parseQuickControl(action))
    }
    assertNull(ExtendedCommandActions.parseQuickControl("EXTENDED_QUICK_CONTROL:UNKNOWN"))
    assertNull(ExtendedCommandActions.parseQuickControl(ExtendedCommandActions.ACTION_TOGGLE_DIRECT_TOUCH))
  }

  @Test
  fun brailleActionsAreFourDistinctExtendedValues() {
    assertEquals(4, ExtendedCommandActions.BRAILLE_ACTIONS.size)
    assertEquals(4, ExtendedCommandActions.BRAILLE_ACTIONS.toSet().size)
    assertTrue(ExtendedCommandActions.BRAILLE_ACTIONS.all { it.startsWith("EXTENDED_BRAILLE_") })
    assertEquals(
      listOf(
        ExtendedCommandActions.ACTION_BRAILLE_CYCLE_TABLE,
        ExtendedCommandActions.ACTION_BRAILLE_TOGGLE_EIGHT_DOT,
        ExtendedCommandActions.ACTION_BRAILLE_TOGGLE_CONTRACTIONS,
        ExtendedCommandActions.ACTION_BRAILLE_ORDERED_CALIBRATION,
      ),
      ExtendedCommandActions.BRAILLE_ACTIONS,
    )
  }
}
