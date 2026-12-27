package com.google.android.accessibility.talkback.aitts

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DongLaoTeacherPackTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val dir = File(context.filesDir, "donglao-teacher-int8-v1")
  private val oldSha = "a".repeat(64)
  private val newSha = "b".repeat(64)
  private val common = listOf(
    "config.json", "vocab.json", "voices.json", "verification.json",
    "LICENSE", "NOTICE", "SEA_G2P_LICENSE", "sea_g2p.bin",
  )
  private val onnx = listOf(
    "prefix.onnx", "backbone_int8.onnx", "guided_head.onnx",
    "decoder_stream.onnx", "bos_latent.f32", "null_prefix.f32",
  )

  @Before fun setup() {
    dir.deleteRecursively()
    dir.mkdirs()
  }

  @After fun cleanup() {
    dir.deleteRecursively()
  }

  private fun localPack(gguf: Boolean, sha: String = oldSha) {
    val models = if (gguf) listOf("teacher-q8_0.gguf") else onnx
    (common + models).forEach { File(dir, it).writeText("fixture") }
    File(dir, ".ready").writeText(sha)
  }

  private fun payload(version: Long, sha: String): JSONObject =
    JSONObject().put("channel", "beta").put("model", "donglao-teacher-int8-v1")
      .put("version", version)
      .put("files", JSONArray().put(JSONObject().put("name", "donglao-teacher-int8-beta.zip")
        .put("size", 138705083L).put("sha256", sha)))

  private fun release(version: Long, sha: String) =
    DongLaoTeacherPack.releaseFromPayload(payload(version, sha))

  @Test fun installedGgufStillNeedsNewReleaseWhenShaChanges() {
    localPack(gguf = true)
    assertTrue(DongLaoTeacherPack.hasGgufModel(context))
    assertTrue(DongLaoTeacherPack.matchesInstalledRelease(context, release(7, oldSha)))
    assertEquals(7L, DongLaoTeacherPack.installedVersion(context))
    assertFalse(DongLaoTeacherPack.matchesInstalledRelease(context, release(8, newSha)))
    assertEquals(7L, DongLaoTeacherPack.installedVersion(context))
    assertEquals(oldSha, DongLaoTeacherPack.installedSha256(context))
    assertEquals("GGUF Q8_0, phiên bản 7", DongLaoTeacherPack.installedDescription(context))
  }

  @Test fun legacyOnnxRemainsInstalledUntilNewPackIsConfirmed() {
    localPack(gguf = false)
    assertTrue(DongLaoTeacherPack.isInstalled(context))
    assertTrue(DongLaoTeacherPack.installedDescription(context).startsWith("ONNX INT8"))
    assertFalse(DongLaoTeacherPack.matchesInstalledRelease(context, release(7, newSha)))
    assertTrue(DongLaoTeacherPack.isInstalled(context))
    assertNull(DongLaoTeacherPack.installedVersion(context))
    assertEquals(oldSha, DongLaoTeacherPack.installedSha256(context))
    assertTrue(File(dir, "backbone_int8.onnx").isFile)
  }

  @Test fun matchingVerifiedShaRecordsVersionWithoutRedownloading() {
    localPack(gguf = true)
    assertNull(DongLaoTeacherPack.installedVersion(context))
    assertTrue(DongLaoTeacherPack.matchesInstalledRelease(context, release(7, oldSha)))
    assertEquals(7L, DongLaoTeacherPack.installedVersion(context))
    assertTrue(DongLaoTeacherPack.matchesInstalledRelease(context, release(8, oldSha)))
    assertEquals(8L, DongLaoTeacherPack.installedVersion(context))
    assertEquals("fixture", File(dir, "teacher-q8_0.gguf").readText())
  }

  @Test fun oldVersionMarkerNeverLabelsDifferentModelAndPartialPackNeedsDownload() {
    localPack(gguf = true, sha = newSha)
    File(dir, ".version").writeText("$oldSha:7")
    assertNull(DongLaoTeacherPack.installedVersion(context))
    File(dir, "teacher-q8_0.gguf").delete()
    assertFalse(DongLaoTeacherPack.isInstalled(context))
    assertFalse(DongLaoTeacherPack.matchesInstalledRelease(context, release(8, newSha)))
    assertEquals("Chưa tải", DongLaoTeacherPack.installedDescription(context))
  }

  @Test fun rejectsWrongChannelIdentityAndInvalidVersion() {
    assertThrows(IllegalArgumentException::class.java) {
      DongLaoTeacherPack.releaseFromPayload(payload(7, newSha).put("channel", "main"))
    }
    assertThrows(IllegalArgumentException::class.java) {
      DongLaoTeacherPack.releaseFromPayload(payload(7, newSha).put("model", "other"))
    }
    assertThrows(IllegalArgumentException::class.java) {
      DongLaoTeacherPack.releaseFromPayload(payload(0, newSha))
    }
  }
}
