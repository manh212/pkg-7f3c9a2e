package com.google.android.accessibility.talkback.floatingkeys

import android.content.Context
import android.os.Bundle
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.commands.ExtendedCommandActions
import com.google.android.accessibility.talkback.quicksettings.QuickControl
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FloatingKeySettingsTest {

  private val prefs =
    RuntimeEnvironment.getApplication()
      .getSharedPreferences("floating_key_settings_test", Context.MODE_PRIVATE)

  @Test
  fun activeSlots_emptyWhenMasterSwitchDisabled() {
    prefs.edit().clear().commit()
    assertTrue(FloatingKeySettings.activeSlots(prefs).isEmpty())
  }

  @Test
  fun activeSlots_returnsOnlyEnabledGroupsAndOptionalA11yKey() {
    prefs.edit()
      .clear()
      .putBoolean(FloatingKeySettings.KEY_ENABLED, true)
      .putBoolean(FloatingKeySettings.KEY_SIDE_ENABLED, true)
      .putBoolean(FloatingKeySettings.KEY_NAV_ENABLED, false)
      .commit()
    assertEquals(
      listOf(
        FloatingKeySettings.Slot.VOL_UP,
        FloatingKeySettings.Slot.VOL_UP_HOLD,
        FloatingKeySettings.Slot.VOL_DOWN,
        FloatingKeySettings.Slot.VOL_DOWN_HOLD,
        FloatingKeySettings.Slot.POWER,
        FloatingKeySettings.Slot.POWER_HOLD,
      ),
      FloatingKeySettings.activeSlots(prefs),
    )

    prefs.edit()
      .putBoolean(FloatingKeySettings.KEY_SIDE_ENABLED, false)
      .putBoolean(FloatingKeySettings.KEY_NAV_ENABLED, true)
      .putBoolean(FloatingKeySettings.KEY_NAV_A11Y_KEY, false)
      .commit()
    assertEquals(
      listOf(
        FloatingKeySettings.Slot.BACK,
        FloatingKeySettings.Slot.BACK_HOLD,
        FloatingKeySettings.Slot.HOME,
        FloatingKeySettings.Slot.HOME_HOLD,
        FloatingKeySettings.Slot.RECENTS,
        FloatingKeySettings.Slot.RECENTS_HOLD,
      ),
      FloatingKeySettings.activeSlots(prefs),
    )

    prefs.edit().putBoolean(FloatingKeySettings.KEY_NAV_A11Y_KEY, true).commit()
    assertEquals(
      listOf(
        FloatingKeySettings.Slot.BACK,
        FloatingKeySettings.Slot.BACK_HOLD,
        FloatingKeySettings.Slot.HOME,
        FloatingKeySettings.Slot.HOME_HOLD,
        FloatingKeySettings.Slot.RECENTS,
        FloatingKeySettings.Slot.RECENTS_HOLD,
        FloatingKeySettings.Slot.A11Y,
        FloatingKeySettings.Slot.A11Y_HOLD,
      ),
      FloatingKeySettings.activeSlots(prefs),
    )
  }

  @Test
  fun assignedCommand_returnsBuiltInDefaultsWhenUnset() {
    val ctx = RuntimeEnvironment.getApplication()
    prefs.edit().clear().commit()
    assertEquals(
      ctx.getString(com.google.android.accessibility.talkback.R.string.shortcut_value_increase_volume),
      FloatingKeySettings.assignedCommand(ctx, prefs, FloatingKeySettings.Slot.VOL_UP),
    )
    assertEquals(
      ctx.getString(com.google.android.accessibility.talkback.R.string.shortcut_value_decrease_volume),
      FloatingKeySettings.assignedCommand(ctx, prefs, FloatingKeySettings.Slot.VOL_DOWN),
    )
    assertEquals(
      ctx.getString(com.google.android.accessibility.talkback.R.string.shortcut_value_back),
      FloatingKeySettings.assignedCommand(ctx, prefs, FloatingKeySettings.Slot.BACK),
    )
    assertFalse(FloatingKeySettings.hasCustomCommand(ctx, prefs, FloatingKeySettings.Slot.VOL_UP))
  }

  @Test
  fun isPreferenceKey_matchesFloatingKeysNamespaceOnly() {
    assertTrue(FloatingKeySettings.isPreferenceKey(FloatingKeySettings.KEY_ENABLED))
    assertTrue(FloatingKeySettings.isPreferenceKey(FloatingKeySettings.Slot.BACK.prefKey))
    assertFalse(FloatingKeySettings.isPreferenceKey("pref_navigation_movement"))
    assertFalse(FloatingKeySettings.isPreferenceKey(null))
  }

  @Test
  fun oldBindingsMigrateToCanonicalCommandsWithoutOverwritingNativeChoices() {
    val context = RuntimeEnvironment.getApplication()
    val shared = SharedPreferencesUtils.getSharedPreferences(context)
    val back = FloatingKeySettings.Slot.BACK_HOLD.prefKey
    val home = FloatingKeySettings.Slot.HOME_HOLD.prefKey
    val existing = context.getString(R.string.shortcut_value_take_screenshot)
    shared.edit().clear().putString(back, existing).commit()
    val settings = Bundle().apply {
      putBoolean("keys_runtime_enabled", true)
      putBoolean("nav_enabled", true)
      putString("fn_back", "quick_settings")
      putString("fn_home", "torch")
    }

    LegacyFloatingKeyMigration.migrate(context, settings)

    assertTrue(FloatingKeySettings.isEnabled(shared))
    assertTrue(FloatingKeySettings.isNavEnabled(shared))
    assertEquals(existing, shared.getString(back, null))
    assertEquals(ExtendedCommandActions.quickControlAction(QuickControl.FLASHLIGHT), shared.getString(home, null))
    settings.putString("fn_home", "screenshot")
    LegacyFloatingKeyMigration.migrate(context, settings)
    assertEquals(ExtendedCommandActions.quickControlAction(QuickControl.FLASHLIGHT), shared.getString(home, null))
  }
}
