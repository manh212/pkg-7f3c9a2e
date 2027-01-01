package com.google.android.accessibility.talkback.licensing;

import java.io.IOException;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

final class RemoteSessionAuthorization {
  private static final String DOMAIN = "account-remote-session";

  interface Post {
    JSONObject post(String route, JSONObject data, String bearer) throws Exception;
  }

  interface Proof {
    JSONObject sign(JSONObject request, JSONObject challenge, String purpose) throws Exception;
  }

  interface Verify {
    void verify(JSONObject reply, String challengeId) throws Exception;
  }

  private RemoteSessionAuthorization() {}

  static String request(String deviceId, Post post, Proof proof, Verify verify,
      BooleanSupplier current) throws Exception {
    if (!isUuid(deviceId) || !current.getAsBoolean()) throw new AccountSession.RemotePermissionDenied();
    JSONObject payload = new JSONObject().put("device_id", deviceId).put("purpose", "remote");
    JSONObject challenge = post.post("accounts/session/challenge", payload, null);
    if (!current.getAsBoolean()) throw new AccountSession.RemotePermissionDenied();
    String message = challenge.getString("message");
    if (message.startsWith("meridian:v1:account-session:")) throw new AccountSession.RemoteServerUnsupported();
    if (!message.startsWith("meridian:v1:" + DOMAIN + ":")) throw new IOException("Yêu cầu xác minh không hợp lệ.");
    JSONObject signed = proof.sign(payload, challenge, DOMAIN);
    if (!current.getAsBoolean()) throw new AccountSession.RemotePermissionDenied();
    JSONObject reply = post.post("accounts/session", signed, null);
    verify.verify(reply, challenge.getString("challenge_id"));
    if (!current.getAsBoolean()) throw new AccountSession.RemotePermissionDenied();
    if (!"remote".equals(reply.optString("state")) || !reply.optBoolean("bound")
        || !deviceId.equals(reply.optString("device_id")) || !isUuid(reply.optString("account_id"))) {
      throw new AccountSession.RemotePermissionDenied();
    }
    String token = reply.optString("access_token");
    int expiresIn = reply.optInt("expires_in");
    if (!token.matches("[A-Za-z0-9_-]{43}") || expiresIn < 1 || expiresIn > 120) {
      throw new IOException("Phiên điều khiển từ xa không hợp lệ.");
    }
    return token;
  }

  private static boolean isUuid(String value) {
    try {
      return UUID.fromString(value).toString().equals(value);
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
