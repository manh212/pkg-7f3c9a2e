package com.google.android.accessibility.talkback.aitts

import vn.nghetruyen.app.audio.localtts.VoiceTransfer
import vn.nghetruyen.app.audio.localtts.DefaultVoicePack
import android.content.Context
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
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
import vn.nghetruyen.app.audio.localtts.VoiceVault
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class ClonedVoiceTransferTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  class TestVoiceStore : KeyStoreSpi() {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
    override fun engineGetKey(alias: String, password: CharArray?): Key? = key.takeIf { engineContainsAlias(alias) }
    override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
    override fun engineGetCertificate(alias: String): Certificate? = null
    override fun engineGetCreationDate(alias: String) = Date(0L)
    override fun engineGetCertificateAlias(cert: Certificate): String? = null
    override fun engineSize() = 1
    override fun engineAliases() = Collections.enumeration(listOf("meridian.ai.voices.v1"))
    override fun engineContainsAlias(alias: String) = alias == "meridian.ai.voices.v1"
    override fun engineIsKeyEntry(alias: String) = engineContainsAlias(alias)
    override fun engineIsCertificateEntry(alias: String) = false
    override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<Certificate>?): Unit =
      throw UnsupportedOperationException()
    override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<Certificate>?): Unit =
      throw UnsupportedOperationException()
    override fun engineSetCertificateEntry(alias: String, cert: Certificate): Unit = throw UnsupportedOperationException()
    override fun engineDeleteEntry(alias: String): Unit = throw UnsupportedOperationException()
    override fun engineStore(stream: OutputStream, password: CharArray?): Unit = throw UnsupportedOperationException()
  }

  private val provider = object : Provider("MeridianVoiceTest", 1.0, "Voice transfer test") {
    init {
      put("KeyStore.AndroidKeyStore", TestVoiceStore::class.java.name)
    }
  }

  @Before
  fun installStore() {
    check(Security.insertProviderAt(provider, 1) > 0)
  }

  @After
  fun cleanup() {
    if (Security.getProvider(provider.name) === provider) Security.removeProvider(provider.name)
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
  fun referenceWindowsKeepEveryFrameOnceWithoutSplittingTheSelectedPrompt() {
    for (frames in 38..375) {
      val ranges = if (frames <= 100) listOf<IntRange?>(null)
        else listOf(0 until 100, frames - 38 until frames, (frames - 80) / 2 until (frames - 80) / 2 + 80)
      for (range in ranges) {
        val blocks = vn.nghetruyen.app.audio.localtts.referenceBlocks(frames, range)
        assertEquals(range ?: (0 until frames), blocks.first().start until blocks.first().end)
        val seen = IntArray(frames)
        for (block in blocks) {
          assertTrue(block.start >= 0 && block.end <= frames && block.end - block.start in 38..100)
          assertTrue(block.keepStart >= block.start && block.keepEnd <= block.end)
          for (i in block.keepStart until block.keepEnd) seen[i]++
        }
        assertTrue(seen.all { it == 1 })
      }
    }
  }

  @Test
  fun tunedDefaultsKeepEveryFrameAndSettingsOnLocalTransfer() {
    val settings = JSONObject().put("style_token_id", 17).put("top_k", 8).put("temperature", 0.45)
      .put("top_p", 0.95).put("use_ref_codes", true).put("repetition_penalty", 1.2)
    val quick = JSONObject(settings.toString()).put("style_token_id", 18).put("top_k", 32)
      .put("max_words", 2).put("use_ref_codes", false)
    settings.put("short_text", quick).put("brightness_db", 1.2)
    val rows = JSONArray()
    for (name in listOf("Ngọc Huyền", "Đức Trí")) {
      val voice = voiceJson(name, name, frames = 375, bestRange = 91 to 190)
      voice.remove("format")
      voice.remove("revision")
      rows.put(voice.put("tuning", JSONObject(settings.toString())))
    }
    val pack = JSONObject().put("kind", "meridian-default-voices").put("version", 27)
      .put("revision", ClonedVoiceStore.UPSTREAM_REVISION).put("voices", rows).put("tuning_version", 1)
    fun zip(hash: String): ByteArray {
      val buffer = java.io.ByteArrayOutputStream()
      java.util.zip.ZipOutputStream(buffer).use {
        it.putNextEntry(java.util.zip.ZipEntry("aitts/presets/voices-beta-27-$hash.json"))
        it.write(pack.toString().toByteArray())
        it.closeEntry()
      }
      return buffer.toByteArray()
    }
    val hash = vn.nghetruyen.app.audio.localtts.RemoteModelPackage.hash(pack.toString().toByteArray())
    val bytes = zip(hash)
    val text = VoiceTransfer.decode(bytes)
    assertTrue(runCatching { VoiceTransfer.decode(bytes.copyOf(bytes.size - 1)) }.isFailure)
    assertTrue(runCatching { VoiceTransfer.decode(zip("a".repeat(64))) }.isFailure)
    val official = DefaultVoicePack.validate(pack, 27L).first()
    val reserved = setOf("Ngọc Huyền", "Đức Trí")
    val first = ClonedVoiceStore.importVoicesJson(context, text, reserved)
    assertEquals(2, first.importedCount)
    val again = ClonedVoiceStore.importVoicesJson(context, text, reserved)
    assertEquals(first.affectedIds, again.affectedIds)
    assertEquals(2, again.overwrittenCount)
    val id = first.affectedIds.first()
    assertTrue(ClonedVoiceStore.isCustom(id))
    val originalKey = ClonedVoiceStore.cacheKey(context, id)
    val exported = ClonedVoiceStore.exportVoiceJson(context, id)
    val copy = ClonedVoiceStore.parseExportedVoices(exported).single()
    val profile = TurboVoiceConditioning.resolve(copy, true)
    assertEquals(375, profile.codes.size)
    assertEquals(91, profile.bestStart)
    assertEquals(190, profile.bestEnd)
    assertEquals(official.getJSONArray("codes").toString(), copy.getJSONArray("codes").toString())
    assertEquals(official.getJSONArray("speaker_emb").toString(), copy.getJSONArray("speaker_emb").toString())
    val tune = requireNotNull(profile.tuning)
    assertEquals(1.2, tune.brightness, 0.001)
    assertEquals(8, tune.sampling("Bạn có muốn đi không?").topK)
    assertEquals(32, requireNotNull(tune.short).topK)
    assertEquals(8, tune.sampling("Cảm ơn.").topK)
    assertTrue(tune.sampling("Vâng.").useReference)
    assertTrue(tune.sampling("Hẹn gặp lại.").useReference)
    val serverProfile = TurboVoiceConditioning.resolve(official, false)
    assertEquals(serverProfile.identity, profile.identity)
    assertEquals(serverProfile.isCustom, profile.isCustom)
    assertEquals(serverProfile.tuning, profile.tuning)
    assertEquals(TurboVoiceConditioning.resolve(JSONObject(official.toString()).apply {
      remove("tuning")
    }, false).identity, serverProfile.identity)
    rows.getJSONObject(0).getJSONObject("tuning").put("top_k", 0)
    assertTrue(runCatching { ClonedVoiceStore.importVoicesJson(context, pack.toString(), reserved) }.isFailure)
    assertEquals(originalKey, ClonedVoiceStore.cacheKey(context, id))
    rows.getJSONObject(0).getJSONObject("tuning").put("top_k", 10)
    ClonedVoiceStore.importVoicesJson(context, pack.toString(), reserved)
    assertFalse(originalKey == ClonedVoiceStore.cacheKey(context, id))
    ClonedVoiceStore.importVoicesJson(context, exported, reserved)
    assertEquals(8, requireNotNull(TurboVoiceConditioning.resolve(
      requireNotNull(ClonedVoiceStore.profile(context, id)), true).tuning).normal.topK)
  }

  @Test
  fun processedPcmPreservesSampleCountAndStreamingBoundaries() {
    val signal = FloatArray(2401) { if (it % 12 < 6) 0.22f else -0.21f }
    val reference = VieNeuClarity(1.2).toPcm16(signal)
    val streaming = VieNeuClarity(1.2)
    val split = streaming.toPcm16(signal.copyOfRange(0, 317)) +
      streaming.toPcm16(signal.copyOfRange(317, signal.size))
    assertEquals(signal.size, split.size)
    assertTrue(reference.contentEquals(split))
    assertTrue(reference.contentEquals(VieNeuClarity(1.2).toPcm16(signal)))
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

    val stored = ClonedVoiceStore.directory(context).resolve("$idA.json").readBytes()
    assertTrue(VoiceVault.isSealed(stored))
    assertTrue(runCatching { VoiceVault.decrypt("clone/$idB", stored) }.isFailure)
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

    for (name in listOf("Đức Trí", "Ngọc Huyền")) {
      val conflict = voiceJson("custom_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", name).toString()
      try {
        AiVoiceRegistry.importClonedVoicesJson(context, conflict)
        fail("Expected IOException for built-in voice name collision")
      } catch (_: IOException) {
      }
    }
    assertEquals(listOf("Giọng riêng"), AiVoiceRegistry.clonedVoices(context).map { it.label })
  }

  @Test
  fun cloneFormExposesAccessibleOrderAndLabelsForTransferControls() {
    val form = CloneForm(context)
    val children = (0 until form.childCount).map { form.getChildAt(it) }
    val savedIndex = children.indexOf(form.saved)
    val exportIndex = children.indexOf(form.exportAll)
    val deleteIndex = children.indexOf(form.deleteAll)
    val importIndex = children.indexOf(form.importVoices)

    assertTrue(savedIndex >= 0)
    assertEquals(savedIndex + 1, exportIndex)
    assertEquals(exportIndex + 1, deleteIndex)
    assertEquals(deleteIndex + 1, importIndex)

    assertEquals(View.GONE, form.saved.visibility)
    assertEquals(View.GONE, form.exportAll.visibility)
    assertEquals(View.GONE, form.deleteAll.visibility)
    form.showSaved(true)
    assertEquals(View.VISIBLE, form.deleteAll.visibility)
    assertEquals(View.VISIBLE, form.importVoices.visibility)

    assertEquals("Xuất tất cả giọng", form.exportAll.text.toString())
    assertEquals("Xóa tất cả giọng đã nhân bản", form.deleteAll.text.toString())
    assertEquals("Nhập giọng", form.importVoices.text.toString())
    assertNull(form.exportAll.contentDescription)
    assertNull(form.deleteAll.contentDescription)
    assertNull(form.importVoices.contentDescription)
    assertFalse(form.exportAll.isAllCaps)
    assertFalse(form.deleteAll.isAllCaps)
    assertFalse(form.importVoices.isAllCaps)
  }
}
