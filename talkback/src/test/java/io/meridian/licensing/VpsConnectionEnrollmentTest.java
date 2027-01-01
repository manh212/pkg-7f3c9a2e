package io.meridian.licensing;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class VpsConnectionEnrollmentTest {
  private static byte[] message(byte[] leaf) throws Exception {
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(leaf);
    StringBuilder hex = new StringBuilder();
    for (byte value : digest) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
    return ("meridian-enroll-confirm-v1:" + hex).getBytes(StandardCharsets.UTF_8);
  }

  private static boolean verifies(KeyPair pair, byte[] leaf, byte[] signature) throws Exception {
    Signature verifier = Signature.getInstance("SHA256withECDSA");
    verifier.initVerify(pair.getPublic());
    verifier.update(message(leaf));
    return verifier.verify(signature);
  }

  @Test public void enrollmentRetryRequiresExplicitPermissionAndUnlinkedDevice() {
    VpsConnection.PackageUnverified allowed = new VpsConnection.PackageUnverified(true);
    VpsConnection.PackageUnverified denied = new VpsConnection.PackageUnverified(false);
    assertTrue(VpsConnection.canRetryRegistration(allowed, false, 0));
    assertTrue(VpsConnection.canRetryRegistration(allowed, false, 1));
    assertFalse(VpsConnection.canRetryRegistration(allowed, false, 2));
    assertFalse(VpsConnection.canRetryRegistration(allowed, true, 0));
    assertFalse(VpsConnection.canRetryRegistration(denied, false, 0));
  }

  @Test public void claimBindsExactLeafAndOriginalDeviceKey() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    KeyPair pair = generator.generateKeyPair();
    KeyPair other = generator.generateKeyPair();
    byte[] leaf = {1, 2, 3, 4};
    JSONArray chain = new JSONArray().put(Base64.getEncoder().encodeToString(leaf)).put("ZmFrZS1pc3N1ZXI=");
    JSONObject request = VpsConnection.enrollmentClaim(pair, chain);
    assertEquals("claim_enrollment", request.getString("action"));
    assertEquals(4, request.length());
    assertEquals(chain.toString(), request.getJSONArray("attestation_chain").toString());
    assertArrayEquals(pair.getPublic().getEncoded(), Base64.getDecoder().decode(request.getString("public_key")));
    byte[] signature = Base64.getDecoder().decode(request.getString("signature"));
    assertTrue(verifies(pair, leaf, signature));
    assertFalse(verifies(pair, new byte[] {1, 2, 3, 5}, signature));
    assertFalse(verifies(other, leaf, signature));
  }
}
