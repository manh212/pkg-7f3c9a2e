package com.google.android.accessibility.talkback.backup

import android.content.Context
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModel
import com.google.android.accessibility.talkback.commands.UnifiedCommandBindings
import com.google.android.accessibility.talkback.gesture.CustomMenus
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.json.JSONArray
import org.json.JSONObject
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
class CloudBackupClientTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  @Test
  fun slotNamesMatchServerAllowlistFormat() {
    assertEquals("all", CloudBackupClient.slotNameFor(null))
    assertTrue(CloudBackupClient.isValidSlot("all"))
    val seen = HashSet<String>()
    for (item in BackupItem.entries) {
      val slot = CloudBackupClient.slotNameFor(item)
      assertTrue("Invalid slot $slot", CloudBackupClient.isValidSlot(slot))
      assertTrue("Duplicate slot $slot", seen.add(slot))
    }
    assertEquals(34, seen.size)
    assertFalse(CloudBackupClient.isValidSlot("../etc"))
    assertFalse(CloudBackupClient.isValidSlot("UPPER"))
    assertFalse(CloudBackupClient.isValidSlot("a"))
  }

  @Test
  fun gzipRoundTripAndSha256Verification() {
    val payload = """{"format":"meridian-settings","version":1,"text":"Xin chào Meridian"}"""
    val raw = payload.toByteArray(Charsets.UTF_8)
    val compressed = CloudBackupClient.compressGzip(raw)
    assertTrue(compressed.size >= 2)
    assertEquals(0x1f.toByte(), compressed[0])
    assertEquals(0x8b.toByte(), compressed[1])
    val restored = CloudBackupClient.decompressGzip(compressed)
    assertEquals(payload, restored.toString(Charsets.UTF_8))
    val sha = CloudBackupClient.sha256Hex(compressed)
    assertEquals(64, sha.length)
    assertEquals(sha, CloudBackupClient.sha256Hex(compressed))
  }

  @Test
  fun findMissingServerItemsDetectsPluginsAiVoicesAndVaultPacks() {
    val backup =
      JSONObject()
        .put("format", "meridian-settings")
        .put("version", 1)
        .put("files", JSONObject())
        .put(
          "installedPlugins",
          JSONArray().put(JSONObject().put("id", "meridian_music").put("name", "Nhạc Meridian")),
        )
        .put(
          "serverAssets",
          JSONObject()
            .put("aiVoiceTiers", JSONArray().put(0).put(2))
            .put("aiCloneAux", true)
            .put(
              "vaultPacks",
              JSONArray()
                .put(JSONObject().put("category", "sound_themes").put("file", "suong-mai-anh-sang.zip"))
                .put(JSONObject().put("category", "brir").put("file", "wdr.bin"))
                .put(JSONObject().put("category", "unknown_cat").put("file", "bad.bin")),
            ),
        )
        .toString()

    val missing = SettingsBackup.findMissingServerItemsInBackup(context, backup, includePlugins = true)
    assertTrue(missing.any { it is SettingsBackup.RestorableServerItem.Plugin && it.id == "meridian_music" })
    assertTrue(missing.any { it is SettingsBackup.RestorableServerItem.AiVoiceTier && it.quality == 0 })
    assertTrue(missing.any { it is SettingsBackup.RestorableServerItem.AiVoiceTier && it.quality == 2 })
    assertTrue(missing.any { it is SettingsBackup.RestorableServerItem.AiCloneAux })
    assertTrue(
      missing.any {
        it is SettingsBackup.RestorableServerItem.VaultPack &&
          it.category == "sound_themes" &&
          it.fileName == "suong-mai-anh-sang.zip" &&
          it.feature == "sound_themes"
      }
    )
    assertTrue(
      missing.any {
        it is SettingsBackup.RestorableServerItem.VaultPack &&
          it.category == "brir" &&
          it.fileName == "wdr.bin" &&
          it.feature == "spatial_brir"
      }
    )
    assertFalse(
      missing.any {
        it is SettingsBackup.RestorableServerItem.VaultPack && it.category == "unknown_cat"
      }
    )
  }

  @Test
  fun findMissingLocalModelsDetectsKnownModelsOnly() {
    val firstModel = LocalModel.entries.first()
    val backup =
      JSONObject()
        .put("format", "meridian-settings")
        .put("version", 1)
        .put("files", JSONObject())
        .put(
          "localModels",
          JSONArray()
            .put(JSONObject().put("id", firstModel.id).put("name", firstModel.name))
            .put(JSONObject().put("id", "nonexistent-model").put("name", "Unknown")),
        )
        .toString()

    val missing = SettingsBackup.findMissingLocalModelsInBackup(context, backup)
    assertEquals(listOf(firstModel), missing)
  }

  @Test
  fun reapplyPluginStateRestoresPinnedAndCustomMenusFromBackup() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit().clear().commit()
    val customMenus = """[{"id":"m1","name":"Custom","items":[{"value":"HOME"}]}]"""
    val backup =
      JSONObject()
        .put("format", "meridian-settings")
        .put("version", 1)
        .put(
          "files",
          JSONObject()
            .put(
              "device",
              JSONObject()
                .put(
                  "default",
                  JSONObject()
                    .put(
                      UnifiedCommandBindings.PREF_PINNED_MERIDIAN_MENU_COMMANDS,
                      SettingsBackup.encode(setOf("HOME")),
                    )
                    .put(CustomMenus.PREF_KEY, SettingsBackup.encode(customMenus)),
                ),
            ),
        )
        .toString()

    SettingsBackup.reapplyPluginStateAfterReinstall(context, backup)
    assertEquals(
      setOf("HOME"),
      prefs.getStringSet(UnifiedCommandBindings.PREF_PINNED_MERIDIAN_MENU_COMMANDS, null),
    )
    assertEquals(customMenus, prefs.getString(CustomMenus.PREF_KEY, null))
  }
}
