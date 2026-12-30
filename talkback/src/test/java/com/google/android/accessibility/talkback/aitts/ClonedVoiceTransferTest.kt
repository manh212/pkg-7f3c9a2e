package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import vn.nghetruyen.app.audio.localtts.ClonedVoiceStore
import vn.nghetruyen.app.audio.localtts.TurboVoiceConditioning
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class ClonedVoiceTransferTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  @After
  fun cleanup() {
    ClonedVoiceStore.directory(context).listFiles().orEmpty().forEach { it.delete() }
  }

  private fun voiceJson(
    id: String,
    name: String,
    speakerVal: Double = 0.25,
    frames: Int = 140,
    bestRange: Pair<Int, Int>? = null,
  ): JSONObject {
    val speaker = JSONArray((0 until 192).map { speakerVal })
    val codes = JSONArray((0 until frames).map { JSONArray(List(16) { ch -> (it + ch) % 1024 }) })
    return JSONObject().apply {
      put("format", ClonedVoiceStore.PROFILE_FORMAT)
      put("revision", ClonedVoiceStore.UPSTREAM_REVISION)
      put("id", id)
      put("name", name)
      put("saved", true)
      put("createdAt", 1700000000000L)
      put("speaker_emb", speaker)
      put("codes", codes)
      if (bestRange != null) {
        put("best_range", JSONArray().put(bestRange.first).put(bestRange.second))
        put("best_range_v", TurboVoiceConditioning.BEST_RANGE_VERSION)
      }
    }
  }

  @Test
  fun exportSingleAndAllThenImportMergesAndOverwritesDuplicates() {
    val idA = "custom_11111111111111111111111111111111"
    val idB = "custom_22222222222222222222222222222222"
    val idC = "custom_33333333333333333333333333333333"
    val idBNew = "custom_44444444444444444444444444444444"

    val initial = JSONArray()
      .put(voiceJson(idA, "Giọng A", speakerVal = 0.1, frames = 150))
      .put(voiceJson(idB, "Giọng B", speakerVal = 0.2, frames = 160))
      .toString()
    val seedResult = AiVoiceRegistry.importClonedVoicesJson(context, initial)
    assertEquals(2, seedResult.importedCount)
    assertEquals(0, seedResult.overwrittenCount)

    ClonedVoiceStore.updateBestRange(context, idA, 20, 120)
    val profileA = TurboVoiceConditioning.resolve(ClonedVoiceStore.profile(context, idA)!!, custom = true)
    assertTrue(profileA.hasBestRange)
    assertEquals(20, profileA.bestStart)
    assertEquals(120, profileA.bestEnd)

    val exportedSingle = AiVoiceRegistry.exportClonedVoiceJson(context, idA)
    val singleObj = JSONObject(exportedSingle)
    assertEquals(1, singleObj.getJSONArray("voices").length())
    val exportedVoiceA = singleObj.getJSONArray("voices").getJSONObject(0)
    assertEquals(192, exportedVoiceA.getJSONArray("speaker_emb").length())
    assertEquals(150, exportedVoiceA.getJSONArray("codes").length())
    assertEquals(16, exportedVoiceA.getJSONArray("codes").getJSONArray(0).length())
    assertEquals(20, exportedVoiceA.getJSONArray("best_range").getInt(0))
    assertEquals(120, exportedVoiceA.getJSONArray("best_range").getInt(1))
    assertEquals(TurboVoiceConditioning.BEST_RANGE_VERSION, exportedVoiceA.getInt("best_range_v"))

    val exportedAll = AiVoiceRegistry.exportAllClonedVoicesJson(context)
    assertEquals(2, JSONObject(exportedAll).getJSONArray("voices").length())

    AiVoiceRegistry.setSelectedVoiceId(context, idB)

    val incoming = JSONObject().apply {
      put("kind", "meridian_cloned_voices")
      put("version", 1)
      put(
        "voices",
        JSONArray()
          .put(voiceJson(idBNew, "giọng b", speakerVal = 0.9, frames = 120, bestRange = 10 to 90))
          .put(voiceJson(idC, "Giọng C", speakerVal = 0.5, frames = 80)),
      )
    }.toString()

    val mergeResult = AiVoiceRegistry.importClonedVoicesJson(context, incoming)
    assertEquals(2, mergeResult.importedCount)
    assertEquals(1, mergeResult.overwrittenCount)
    assertEquals(idBNew, AiVoiceRegistry.selectedVoiceId(context))
    assertNull(ClonedVoiceStore.profile(context, idB))

    val saved = AiVoiceRegistry.clonedVoices(context)
    assertEquals(listOf("Giọng A", "giọng b", "Giọng C"), saved.map { it.label })

    val updatedB = TurboVoiceConditioning.resolve(ClonedVoiceStore.profile(context, idBNew)!!, custom = true)
    assertTrue(updatedB.hasBestRange)
    assertEquals(10, updatedB.bestStart)
    assertEquals(90, updatedB.bestEnd)
    assertEquals(0.9f, updatedB.speaker[0], 1e-4f)
  }

  @Test
  fun importRejectsReservedBuiltInNameWithoutModifyingExistingVoices() {
    val idA = "custom_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    AiVoiceRegistry.importClonedVoicesJson(context, voiceJson(idA, "Giọng riêng").toString())

    val conflict = voiceJson("custom_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "Giọng nam").toString()
    try {
      AiVoiceRegistry.importClonedVoicesJson(context, conflict)
      fail("Expected IOException for built-in voice name collision")
    } catch (_: IOException) {
    }
    assertEquals(listOf("Giọng riêng"), AiVoiceRegistry.clonedVoices(context).map { it.label })
  }

  @Test
  fun cloneFormExposesAccessibleOrderAndLabelsForTransferControls() {
    val form = CloneForm(context)
    val children = (0 until form.childCount).map { form.getChildAt(it) }
    val savedIndex = children.indexOf(form.saved)
    val exportIndex = children.indexOf(form.exportAll)
    val importIndex = children.indexOf(form.importVoices)

    assertTrue(savedIndex >= 0)
    assertEquals(savedIndex + 1, exportIndex)
    assertEquals(exportIndex + 1, importIndex)

    assertEquals(View.GONE, form.saved.visibility)
    assertEquals(View.GONE, form.exportAll.visibility)
    assertEquals(View.VISIBLE, form.importVoices.visibility)

    assertEquals("Xuất tất cả giọng", form.exportAll.text.toString())
    assertEquals("Nhập giọng", form.importVoices.text.toString())
    assertNull(form.exportAll.contentDescription)
    assertNull(form.importVoices.contentDescription)
    assertFalse(form.exportAll.isAllCaps)
    assertFalse(form.importVoices.isAllCaps)
  }
}
