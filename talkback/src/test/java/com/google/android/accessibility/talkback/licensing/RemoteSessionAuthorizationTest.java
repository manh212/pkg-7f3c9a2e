package com.google.android.accessibility.talkback.licensing;

import static org.junit.Assert.*;
import com.google.android.accessibility.talkback.update.VpsDistribution;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import org.json.JSONObject;
import org.junit.Test;

public final class RemoteSessionAuthorizationTest {
  private static final String DEVICE = "00000000-0000-0000-0000-000000000001";
  private static final String ACCOUNT = "00000000-0000-0000-0000-000000000002";
  private static final String CID = "00000000-0000-0000-0000-000000000003";
  private static final String TOKEN = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

  private static final class Transport {
    final KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    final byte[] key = Arrays.copyOfRange(pair.getPublic().getEncoded(),
        pair.getPublic().getEncoded().length - 32, pair.getPublic().getEncoded().length);
    int calls;
    int signatures;
    boolean current = true;
    boolean staleAfterChallenge;
    boolean oldServer;
    JSONObject reply = signedReply("remote", DEVICE, true, TOKEN, 120);

    Transport() throws Exception {}

    JSONObject signedReply(String state, String device, boolean bound, String token, int ttl) throws Exception {
      String raw = "{\"access_token\":" + JSONObject.quote(token)
          + ",\"account_id\":" + JSONObject.quote(ACCOUNT)
          + ",\"bound\":" + bound + ",\"challenge_id\":" + JSONObject.quote(CID)
          + ",\"device_id\":" + JSONObject.quote(device)
          + ",\"device_limit\":1,\"expires_at\":null,\"expires_in\":" + ttl
          + ",\"format\":1,\"state\":" + JSONObject.quote(state) + "}";
      Signature signer = Signature.getInstance("Ed25519");
      signer.initSign(pair.getPrivate());
      signer.update(("MERIDIAN-ACCOUNT-SESSION-V1\n" + raw).getBytes(StandardCharsets.UTF_8));
      return new JSONObject(raw).put("session_signature", Base64.getEncoder().encodeToString(signer.sign()));
    }

    JSONObject post(String route, JSONObject data, String bearer) throws Exception {
      calls++;
      assertNull(bearer);
      assertEquals(DEVICE, data.getString("device_id"));
      assertEquals("remote", data.getString("purpose"));
      HashSet<String> keys = new HashSet<>();
      data.keys().forEachRemaining(keys::add);
      if (calls == 1) {
        assertEquals("accounts/session/challenge", route);
        assertEquals(new HashSet<>(Arrays.asList("device_id", "purpose")), keys);
        if (staleAfterChallenge) current = false;
        return new JSONObject().put("challenge_id", CID).put("message",
            "meridian:v1:" + (oldServer ? "account-session" : "account-remote-session") + ":" + CID + ":nonce");
      }
      assertEquals("accounts/session", route);
      assertEquals(new HashSet<>(Arrays.asList("device_id", "purpose", "challenge_id", "signature")), keys);
      return reply;
    }

    JSONObject proof(JSONObject data, JSONObject challenge, String purpose) throws Exception {
      signatures++;
      assertEquals("account-remote-session", purpose);
      return data.put("challenge_id", CID).put("signature", "device-proof");
    }

    String issue() throws Exception {
      return RemoteSessionAuthorization.request(DEVICE, this::post, this::proof,
          (response, id) -> VpsDistribution.verifySessionProof(response, id, key), () -> current);
    }
  }

  @Test public void signedRemotePayloadHasNoAttestation() throws Exception {
    Transport t = new Transport();
    assertEquals(TOKEN, t.issue());
    assertEquals(2, t.calls);
    assertEquals(1, t.signatures);
  }

  @Test public void oldServerIsNeverSignedOrRetriedAsLicenseSession() throws Exception {
    Transport t = new Transport();
    t.oldServer = true;
    assertThrows(AccountSession.RemoteServerUnsupported.class, t::issue);
    assertEquals(1, t.calls);
    assertEquals(0, t.signatures);
  }

  @Test public void tamperingAndWrongScopeAndDeviceAreDenied() throws Exception {
    Transport t = new Transport();
    t.reply.put("state", "active");
    assertThrows(IOException.class, t::issue);
    Transport active = new Transport();
    active.reply = active.signedReply("active", DEVICE, true, TOKEN, 120);
    assertThrows(AccountSession.RemotePermissionDenied.class, active::issue);
    Transport wrong = new Transport();
    wrong.reply = wrong.signedReply("remote", ACCOUNT, true, TOKEN, 120);
    assertThrows(AccountSession.RemotePermissionDenied.class, wrong::issue);
    Transport unbound = new Transport();
    unbound.reply = unbound.signedReply("remote", DEVICE, false, TOKEN, 120);
    assertThrows(AccountSession.RemotePermissionDenied.class, unbound::issue);
    Transport ttl = new Transport();
    ttl.reply = ttl.signedReply("remote", DEVICE, true, TOKEN, 121);
    assertThrows(IOException.class, ttl::issue);
  }

  @Test public void identityChangeStopsBeforeSigning() throws Exception {
    Transport t = new Transport();
    t.staleAfterChallenge = true;
    assertThrows(AccountSession.RemotePermissionDenied.class, t::issue);
    assertEquals(1, t.calls);
    assertEquals(0, t.signatures);
  }
}
