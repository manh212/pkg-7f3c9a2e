package com.google.android.accessibility.talkback.commands

import android.app.Application
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.gesture.EdgeGestureActions
import com.google.android.accessibility.talkback.gesture.MenuGestureActions
import com.google.android.accessibility.talkback.gesture.NavigationGestureActions
import com.google.android.accessibility.talkback.preference.base.GestureListPreference
import com.google.android.accessibility.talkback.recognition.RecognitionMode
import com.google.android.accessibility.utils.FormFactorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class CommandCatalogCoverageTest {
  private val context: Application = RuntimeEnvironment.getApplication()

  @Before
  fun setUp() {
    FormFactorUtils.initialize(context)
  }

  @Test
  fun systemShadeAndRegularNotificationsHaveSeparateCommands() {
    val system = ExtendedCommandActions.ACTION_OPEN_NOTIFICATION_LIST
    val normal = context.getString(R.string.shortcut_value_notifications)
    assertEquals("EXTENDED_OPEN_NOTIFICATION_LIST", system)
    assertEquals("Mở bảng thông báo của hệ thống", ExtendedCommandActions.labelFor(context, system))
    assertFalse(system == normal)
    val values = Commands.categories(context).flatMap { it.commands }.map { it.value }.toSet()
    assertTrue(values.containsAll(setOf(system, normal)))
    assertFalse(ExtendedCommandActions.perform(context, normal) {})
    assertFalse(ExtendedCommandActions.perform(context, system) {})
    val aliases = com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandAliases
      .entriesFor(context, setOf(system, normal)).associate { it.phrase to it.value }
    assertEquals(normal, aliases["mở thông báo"])
    assertEquals(system, aliases["mở bảng thông báo của hệ thống"])
  }

  @Test
  fun commonCatalogContainsEveryAssignableProviderCommand() {
    val values = Commands.categories(context).flatMap { it.commands }.map { it.value }.toSet()
    val expected = buildSet {
      addAll(GestureListPreference.getAssignableGestureActions(context).keys)
      addAll(EdgeGestureActions.Action.entries.map { context.getString(it.value) })
      addAll(NavigationGestureActions.CATEGORIES.flatMap { it.actions }.map { it.value })
      addAll(MenuGestureActions.ENTRIES.map { it.value(context) })
      addAll(RecognitionMode.availableEntries(context)
        .filterNot { it == RecognitionMode.CAMERA_ASSISTANT }
        .map(ExtendedCommandActions::liveRecognitionModeAction))
      addAll(ExtendedCommandActions.QUICK_DEVICE_CONTROLS.map(ExtendedCommandActions::quickControlAction))
      add(ExtendedCommandActions.ACTION_OPEN_ASSISTANTS)
      add(ExtendedCommandActions.ACTION_SCREEN_ASSISTANT)
      add(ExtendedCommandActions.ACTION_LIVE_RECOGNITION_OPEN)
      add(ExtendedCommandActions.ACTION_TOGGLE_DIRECT_TOUCH)
      add(ExtendedCommandActions.ACTION_OPEN_NOTIFICATION_LIST)
      add(ExtendedCommandActions.ACTION_OPEN_NOTIFICATION_HISTORY)
      add(ExtendedCommandActions.ACTION_TOGGLE_BACK_TAP)
      add(ExtendedCommandActions.ACTION_MANUAL_TRANSLATION)
      add(ExtendedCommandActions.ACTION_COMMAND_SEARCH)
      remove(context.getString(R.string.shortcut_value_unassigned))
    }
    assertTrue("Missing commands: ${expected - values}", values.containsAll(expected))
  }

  @Test
  fun bothCatalogsExposeExactlyTheSameFourAssistantCommandsOnce() {
    val categories = Commands.categoriesWithoutApps(context)
    val commands = categories.single { it.titleRes == R.string.title_pref_group_assistants }.commands
    val labels = listOf(
      "Mở cài đặt trợ lý",
      "Bắt đầu trợ lý trực tuyến",
      "Bắt đầu trợ lý ngoại tuyến",
      "Nhập lệnh trợ lý ngoại tuyến",
    )
    assertEquals(labels, commands.map { it.label })
    val gestures = GestureListPreference.getAssignableGestureActions(context)
    val all = categories.flatMap { it.commands }
    commands.forEach { command ->
      assertEquals(1, all.count { it.value == command.value })
      assertEquals(command.label, gestures[command.value])
      assertEquals(command.label, Commands.find(context, command.value)?.label)
    }
    val legacyCameraAction = ExtendedCommandActions.liveRecognitionModeAction(RecognitionMode.CAMERA_ASSISTANT)
    assertFalse(gestures.containsKey(legacyCameraAction))
    assertFalse(all.any { it.value == legacyCameraAction })
    val taskAssistant = context.getString(R.string.shortcut_value_task_assistant)
    assertTrue(gestures.containsKey(taskAssistant))
    assertTrue(all.any { it.value == taskAssistant })
  }

  @Test
  fun guidedPhotoHasOneSearchableCommandWithItsOwnName() {
    val action = ExtendedCommandActions.liveRecognitionModeAction(RecognitionMode.GUIDED_PHOTO)
    assertTrue(Commands.categoriesWithoutApps(context).flatMap { it.commands }.none { it.value == action })
    assertEquals(context.getString(R.string.guided_photo_title), ExtendedCommandActions.labelFor(context, action))
    FeaturePlugins.setInstalledForTest(FeaturePlugins.GUIDED_PHOTO, true)
    try {
      val matches = Commands.categoriesWithoutApps(context).flatMap { it.commands }.filter { it.value == action }
      assertEquals(1, matches.size)
      assertEquals(context.getString(R.string.guided_photo_title), ExtendedCommandActions.labelFor(context, action))
      assertNotNull(Commands.find(context, action))
    } finally {
      FeaturePlugins.clearTestOverrides()
    }
  }

  @Test
  fun brailleCommandsHiddenUntilBrailleKeyboardInstalled() {
    val values = Commands.categories(context).flatMap { it.commands }.map { it.value }
    for (action in ExtendedCommandActions.BRAILLE_ACTIONS) {
      assertFalse(values.contains(action))
      assertNull(ExtendedCommandActions.labelFor(context, action))
    }
  }

  @Test
  fun restoredCommandsHaveOneEntryInTheirFunctionalCategory() {
    val categories = Commands.categoriesWithoutApps(context)
    for ((value, category) in listOf(
      R.string.edge_gesture_value_previous_sentence to R.string.shortcut_title_navigate_by_text,
      R.string.edge_gesture_value_next_sentence to R.string.shortcut_title_navigate_by_text,
      R.string.shortcut_value_add_to_clipboard to R.string.commands_category_clipboard_copy,
      R.string.shortcut_value_read_current_time to R.string.commands_category_clock_timer,
    )) {
      val commandValue = context.getString(value)
      assertEquals(1, categories.flatMap { it.commands }.count { it.value == commandValue })
      assertTrue(categories.single { it.titleRes == category }.commands.any { it.value == commandValue })
      assertNotNull(Commands.find(context, commandValue))
    }
  }
}
