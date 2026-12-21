package com.google.android.accessibility.talkback.update

import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VpsDistributionTest {
  private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
  private val publicKey = pair.public.encoded.takeLast(32).toByteArray()

  private fun envelope(raw: String): JSONObject {
    val signature = Signature.getInstance("Ed25519")
    signature.initSign(pair.private)
    signature.update(("MERIDIAN-PUBLICATION-V1\n" + raw).toByteArray(Charsets.UTF_8))
    return JSONObject().put("payload", JSONObject().put("version", 999))
      .put("signed_payload", Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8)))
      .put("signature", Base64.getEncoder().encodeToString(signature.sign()))
  }

  @Test fun verifiesExactBytesAndIgnoresUnsignedOuterPayload() {
    val raw = "{\"name\":\"Tiếng Việt\",\"version\":12}"
    val result = VpsDistribution.verifyEnvelope(envelope(raw).toString(), publicKey)
    assertEquals(12, result.getInt("version"))
    assertEquals("Tiếng Việt", result.getString("name"))
  }

  @Test fun wrongKeyAndTamperingAreRejected() {
    val doc = envelope("{\"version\":12}")
    assertThrows(IOException::class.java) { VpsDistribution.verifyEnvelope(doc.toString(), ByteArray(32) { 1 }) }
    doc.put("signed_payload", Base64.getEncoder().encodeToString("{\"version\":13}".toByteArray()))
    assertThrows(IOException::class.java) { VpsDistribution.verifyEnvelope(doc.toString(), publicKey) }
  }

  @Test fun exactFileNameHashAndSizeAreRequired() {
    val entry = JSONObject().put("name", "demo.mpk").put("size", 15).put("sha256", "a".repeat(64))
    val doc = JSONObject().put("files", JSONArray().put(entry))
    assertEquals(15L, VpsDistribution.artifact(doc, "demo.mpk").size)
    assertThrows(IOException::class.java) { VpsDistribution.artifact(doc, "other.mpk") }
    doc.getJSONArray("files").put(entry)
    assertThrows(IOException::class.java) { VpsDistribution.artifact(doc, "demo.mpk") }
  }
}
