package com.google.android.accessibility.talkback.contextmenu

import android.content.Context
import android.content.SharedPreferences
import android.view.MenuInflater
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.commands.UnifiedCommandBindings
import com.google.android.accessibility.talkback.preference.ItemOrder
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class OfflineAssistantMenuTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val prefs: SharedPreferences = SharedPreferencesUtils.getSharedPreferences(context)
  private val retiredKey = context.getString(R.string.pref_show_context_menu_task_assistant_key)
  private val offlineKey = context.getString(R.string.pref_show_context_menu_voice_commands_setting_key)
  private val offlineCommand = context.getString(R.string.shortcut_value_voice_commands)

  @Test
  fun menuShowsOneOfflineAssistantAndInvokesTheOfflineCommand() {
    val service = Robolectric.buildService(RecordingService::class.java).get()
    val menu = ContextMenu(service)
    MenuInflater(service).inflate(R.menu.context_menu, menu)

    val item = requireNotNull(menu.findItem(R.id.voice_commands))
    assertEquals("Trợ lý ngoại tuyến", item.title.toString())
    assertEquals(1, menu.items.count { it.title.toString() == "Trợ lý ngoại tuyến" })
    assertFalse(menu.items.any { it.title == context.getString(R.string.task_title) })
    assertNull(menu.findItem(R.id.task_assistant_menu))
    assertFalse(TalkbackMenuProcessor.menuItemIds().contains(R.id.task_assistant_menu))

    val clicks = ContextMenuItemClickProcessor(service, null, null)
    assertTrue(clicks.onMenuItemClicked(item))
    assertEquals(listOf(offlineCommand), service.actions)
  }

  @Test
  fun visibilityKeepsEitherLegacyEntryAndNeverReenablesAfterRemoval() {
    for (oldAssistant in listOf(false, true)) {
      for (oldVoice in listOf(false, true)) {
        prefs.edit().clear().putBoolean(retiredKey, oldAssistant)
          .putBoolean(offlineKey, oldVoice).commit()

        assertEquals(
          oldAssistant || oldVoice,
          UnifiedCommandBindings.isInMeridianMenu(context, prefs, offlineCommand),
        )
        UnifiedCommandBindings.setInMeridianMenu(context, prefs, offlineCommand, false)
        TalkbackMenuProcessor.migrateOfflineAssistantMenuPreference(context, prefs)
        assertFalse(UnifiedCommandBindings.isInMeridianMenu(context, prefs, offlineCommand))
      }
    }
  }

  @Test
  fun migrationKeepsTheOldAssistantPositionWithoutRepeatingTheAction() {
    prefs.edit().clear().putBoolean(retiredKey, true).putBoolean(offlineKey, true).commit()
    ItemOrder.save(prefs, ItemOrder.SANDFLY_MENU_KEY, listOf("first", offlineKey, "second", retiredKey, "last"))

    TalkbackMenuProcessor.migrateOfflineAssistantMenuPreference(context, prefs)

    assertEquals(
      listOf("first", "second", offlineKey, "last"),
      ItemOrder.stored(prefs, ItemOrder.SANDFLY_MENU_KEY),
    )
  }

  class RecordingService : TalkBackService() {
    val actions = mutableListOf<String>()

    override fun performCatalogAction(action: String) {
      actions.add(action)
    }
  }
}
