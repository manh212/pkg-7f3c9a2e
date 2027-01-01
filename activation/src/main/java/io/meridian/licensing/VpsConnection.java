package io.meridian.licensing;

import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import javax.net.ssl.HttpsURLConnection;
import java.security.cert.Certificate;
import org.json.JSONArray;
import org.json.JSONObject;

public final class VpsConnection {
  private final String origin;
  private static final String DEVICE_ALIAS = "meridian.account.device.v1";
  private static final String RETRY_ALIAS = "meridian.account.device.retry.v1";
  private KeyPair keys;
  private boolean retryEnrollmentKey;
  private EnrollmentPreparation enrollmentPreparation;
  private volatile boolean cancelled;
  private volatile HttpsURLConnection current;

  public String origin() { return origin; }

  public static String resolveOrigin(Context context) throws Exception {
    try (InputStream input = context.getAssets().open("meridian-service.json")) {
      JSONObject data = new JSONObject(read(input, 4096));
      String url = new JSONObject(EndpointCodec.decode(data.getString("payload"), data.getInt("seed")))
          .optString("origin");
      return validate(url);
    }
  }

  public VpsConnection(Context context) throws Exception {
    this(context, false);
  }

  public static VpsConnection forExistingDevice(Context context) throws Exception {
    return new VpsConnection(context, true);
  }

  private VpsConnection(Context context, boolean existingDeviceOnly) throws Exception {
    try (InputStream input = context.getAssets().open("meridian-service.json")) {
      JSONObject data = new JSONObject(read(input, 4096));
      String url = new JSONObject(EndpointCodec.decode(data.getString("payload"), data.getInt("seed")))
          .optString("origin");
      origin = validate(url);
    }
    keys = pair(existingDeviceOnly ? null : this);
  }

  static String validate(String value) throws Exception {
    URI uri = new URI(value);
    if (!"https".equals(uri.getScheme()) || uri.getHost() == null ||
        !value.equals("https://" + uri.getHost()) || uri.getHost().endsWith(".invalid")) {
      throw new IOException("Máy chủ HTTPS chưa được cấu hình.");
    }
    return value;
  }

  private static String sha256(byte[] data) throws Exception {
    StringBuilder result = new StringBuilder(64);
    for (byte b : java.security.MessageDigest.getInstance("SHA-256").digest(data)) {
      result.append(Character.forDigit((b >>> 4) & 15, 16));
      result.append(Character.forDigit(b & 15, 16));
    }
    return result.toString();
  }

  public static String actionProof(String method, String url, String token, byte[] body,
      java.net.HttpURLConnection connection) throws IOException {
    try {
      URI target = new URI(url);
      String path = target.getPath();
      if (!("https".equals(target.getScheme()) || "wss".equals(target.getScheme()))
          || path == null || !path.startsWith("/api/v1/") || path.contains("\n")
          || target.getRawQuery() != null) throw new IOException("Đường dẫn không hợp lệ.");
      String stamp = Long.toString(System.currentTimeMillis() / 1000L);
      String nonce = java.util.UUID.randomUUID().toString().replace("-", "");
      StringBuilder payload = new StringBuilder("meridian-action-v1\n").append(method).append('\n')
          .append(path).append('\n').append(stamp).append('\n').append(nonce).append('\n')
          .append(sha256(token.getBytes(StandardCharsets.UTF_8))).append('\n')
          .append(sha256(body == null ? new byte[0] : body));
      for (String suffix : new String[] {"Kind", "Slot", "Target", "Up-To"}) {
        String value = connection == null ? null : connection.getRequestProperty("X-Meridian-Relay-" + suffix);
        payload.append('\n').append(value == null ? "" : value.trim());
      }
      Signature signer = Signature.getInstance("SHA256withECDSA");
      signer.initSign(pair(null).getPrivate());
      signer.update(payload.toString().getBytes(StandardCharsets.UTF_8));
      return "v1." + stamp + "." + nonce + "." + Base64.getEncoder().encodeToString(signer.sign());
    } catch (Exception e) {
      throw new IOException("Không ký được yêu cầu. Hãy kiểm tra khóa thiết bị.", e);
    }
  }

  public static String downloadProof(String url, String token, int version, String channel, String apkHash) throws IOException {
    try {
      URI target = new URI(url);
      String path = target.getPath();
      if (!"https".equals(target.getScheme()) || path == null || path.contains("\n")
          || !(path.startsWith("/api/v1/assets/") || path.startsWith("/api/v1/distribution/")
              || path.startsWith("/api/v1/store/"))) throw new IOException("Đường dẫn tải không hợp lệ.");
      String stamp = Long.toString(System.currentTimeMillis() / 1000L);
      String nonce = java.util.UUID.randomUUID().toString().replace("-", "");
      byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
          .digest(token.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder();
      for (byte b : digest) {
        hex.append(Character.forDigit((b >>> 4) & 15, 16));
        hex.append(Character.forDigit(b & 15, 16));
      }
      String message = "meridian-download-v2\nGET\n" + path + "\n" + stamp + "\n" + nonce
          + "\n" + version + "\n" + channel + "\n" + apkHash + "\n" + hex;
      Signature signer = Signature.getInstance("SHA256withECDSA");
      signer.initSign(pair(null).getPrivate());
      signer.update(message.getBytes(StandardCharsets.UTF_8));
      return "v2." + stamp + "." + nonce + "." + version + "." + channel + "." + apkHash + "."
          + Base64.getEncoder().encodeToString(signer.sign());
    } catch (Exception e) {
      throw new IOException("Không xác minh được thiết bị. Hãy đăng nhập lại.", e);
    }
  }

  private static synchronized KeyPair pair(VpsConnection client) throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    String alias = store.containsAlias(RETRY_ALIAS) ? RETRY_ALIAS : DEVICE_ALIAS;
    if (client != null) client.retryEnrollmentKey = RETRY_ALIAS.equals(alias);
    if (store.containsAlias(alias)) {
      return new KeyPair(store.getCertificate(alias).getPublicKey(), (PrivateKey) store.getKey(alias, null));
    }
    if (client == null) throw new IOException("Thiếu khóa thiết bị.");
    KeyPairGenerator gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      String challenge = client.post("accounts/challenge", new JSONObject().put("action", "enroll"), null)
          .getString("enrollment");
      if (!challenge.matches("meridian-v2-[a-f0-9]{32}|meridian-device-key-v1")) {
        throw new IOException("Yêu cầu tạo khóa không hợp lệ.");
      }
      KeyPair generated = null;
      try {
        gen.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge.getBytes(StandardCharsets.UTF_8))
            .build());
        generated = gen.generateKeyPair();
      } catch (Exception ignored) {
      }
      if (generated != null) {
        if (challenge.startsWith("meridian-v2-")) {
          try {
            client.prepareEnrollment(generated);
          } catch (Exception ignored) {
          }
        } else {
          client.enrollmentPreparation = EnrollmentPreparation.UNAVAILABLE;
        }
        return generated;
      }
    }
    gen.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
        .setDigests(KeyProperties.DIGEST_SHA256).build());
    return gen.generateKeyPair();
  }

  public String publicKey() {
    return Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
  }

  public JSONArray attestationChain() {
    return attestationChain(retryEnrollmentKey ? RETRY_ALIAS : DEVICE_ALIAS);
  }

  public boolean isRetryEnrollmentKey() {
    return retryEnrollmentKey;
  }

  public static final class PackageUnverified extends IOException {
    private final boolean retryAllowed;

    PackageUnverified(boolean retryAllowed) {
      super("Chưa xác minh được tên gói ứng dụng. Hãy liên hệ bộ phận hỗ trợ nếu lỗi tiếp diễn.");
      this.retryAllowed = retryAllowed;
    }
  }

  public static boolean canRetryRegistration(PackageUnverified failure, boolean linkedDevice, int attempts) {
    return failure.retryAllowed && !linkedDevice && attempts < 2;
  }

  public void retryUnlinkedEnrollment(PackageUnverified failure) throws Exception {
    if (!failure.retryAllowed || Build.VERSION.SDK_INT < Build.VERSION_CODES.N || cancelled) throw failure;
    synchronized (VpsConnection.class) {
      KeyStore store = KeyStore.getInstance("AndroidKeyStore");
      store.load(null);
      String currentAlias = store.containsAlias(RETRY_ALIAS) ? RETRY_ALIAS : DEVICE_ALIAS;
      if (!store.containsAlias(currentAlias)
          || !java.util.Arrays.equals(store.getCertificate(currentAlias).getPublicKey().getEncoded(),
              keys.getPublic().getEncoded())) throw failure;
      String challenge = post("accounts/challenge", new JSONObject().put("action", "enroll"), null)
          .getString("enrollment");
      if (!challenge.matches("meridian-v2-[a-f0-9]{32}")) throw failure;
      if (store.containsAlias(RETRY_ALIAS)) store.deleteEntry(RETRY_ALIAS);
      KeyPair fresh;
      try {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
        generator.initialize(new KeyGenParameterSpec.Builder(RETRY_ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge.getBytes(StandardCharsets.UTF_8))
            .build());
        fresh = generator.generateKeyPair();
      } catch (Exception unavailable) {
        try { store.deleteEntry(RETRY_ALIAS); } catch (Exception ignored) {}
        throw failure;
      }
      keys = fresh;
      retryEnrollmentKey = true;
      enrollmentPreparation = null;
      prepareEnrollment();
    }
  }

  private static JSONArray attestationChain(String alias) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null;
    try {
      KeyStore store = KeyStore.getInstance("AndroidKeyStore");
      store.load(null);
      Certificate[] chain = store.getCertificateChain(alias);
      if (chain == null || chain.length < 2 || chain.length > 6) return null;
      String[] encoded = new String[chain.length];
      int total = 0;
      for (int i = 0; i < chain.length; i++) {
        encoded[i] = Base64.getEncoder().encodeToString(chain[i].getEncoded());
        total += encoded[i].length();
      }
      int limit = encoded.length;
      if (total > 5500 && limit >= 3) {
        total -= encoded[limit - 1].length();
        limit -= 1;
      }
      if (total > 6200) return null;
      JSONArray out = new JSONArray();
      for (int i = 0; i < limit; i++) {
        out.put(encoded[i]);
      }
      return out;
    } catch (Exception ignored) {
      return null;
    }
  }

  static JSONObject enrollmentClaim(KeyPair pair, JSONArray chain) throws Exception {
    String leaf = sha256(Base64.getDecoder().decode(chain.getString(0)));
    byte[] message = ("meridian-enroll-confirm-v1:" + leaf).getBytes(StandardCharsets.UTF_8);
    return new JSONObject().put("action", "claim_enrollment")
        .put("public_key", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()))
        .put("attestation_chain", chain)
        .put("signature", signRenewal(pair, message));
  }

  public enum EnrollmentPreparation { UNAVAILABLE, CLAIMED, RENEWAL_READY }

  public EnrollmentPreparation prepareEnrollment() throws Exception {
    return prepareEnrollment(keys);
  }

  private synchronized EnrollmentPreparation prepareEnrollment(KeyPair pair) throws Exception {
    if (enrollmentPreparation != null) return enrollmentPreparation;
    JSONArray chain = attestationChain();
    JSONObject reply = chain == null ? null : post("accounts/challenge", enrollmentClaim(pair, chain), null);
    if (reply == null) {
      enrollmentPreparation = EnrollmentPreparation.UNAVAILABLE;
    } else if (reply.optBoolean("claimed")) {
      enrollmentPreparation = EnrollmentPreparation.CLAIMED;
    } else if (reply.optBoolean("renew_attestation")) {
      enrollmentPreparation = EnrollmentPreparation.RENEWAL_READY;
    } else {
      enrollmentPreparation = EnrollmentPreparation.UNAVAILABLE;
    }
    return enrollmentPreparation;
  }

  private static String signRenewal(KeyPair pair, byte[] message) throws Exception {
    Signature signer = Signature.getInstance("SHA256withECDSA");
    signer.initSign(pair.getPrivate());
    signer.update(message);
    return Base64.getEncoder().encodeToString(signer.sign());
  }

  private static final Object RENEWAL_LOCK = new Object();

  public JSONObject renewal(String challengeId) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null;
    String alias = "meridian.account.renew." + android.os.Process.myPid();
    synchronized (RENEWAL_LOCK) {
      try {
        if (!java.util.UUID.fromString(challengeId).toString().equals(challengeId)) return null;
        String challenge = "meridian-renew-v1:" + challengeId + ":" + sha256(keys.getPublic().getEncoded());
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
        generator.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge.getBytes(StandardCharsets.UTF_8)).build());
        KeyPair fresh = generator.generateKeyPair();
        JSONArray chain = attestationChain(alias);
        if (chain == null) return null;
        byte[] publicKey = fresh.getPublic().getEncoded();
        byte[] message = (challenge + ":" + sha256(publicKey)).getBytes(StandardCharsets.UTF_8);
        return new JSONObject().put("public_key", Base64.getEncoder().encodeToString(publicKey))
            .put("link", signRenewal(keys, message)).put("proof", signRenewal(fresh, message))
            .put("chain", chain);
      } catch (Exception unavailable) {
        return null;
      } finally {
        try {
          KeyStore store = KeyStore.getInstance("AndroidKeyStore");
          store.load(null);
          store.deleteEntry(alias);
        } catch (Exception ignored) {
        }
      }
    }
  }

  private static String read(InputStream input, int limit) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] bytes = new byte[8192];
    for (int count; (count = input.read(bytes)) != -1;) {
      if (out.size() + count > limit) throw new IOException("Phản hồi quá lớn.");
      out.write(bytes, 0, count);
    }
    return out.toString("UTF-8");
  }

  public void cancel() {
    cancelled = true;
    HttpsURLConnection pending = current;
    if (pending != null) pending.disconnect();
  }

  public JSONObject proof(JSONObject request, JSONObject challenge, String purpose) throws Exception {
    String message = challenge.getString("message");
    String id = challenge.getString("challenge_id");
    if (!message.startsWith("meridian:v1:" + purpose + ":") || !message.contains(":" + id + ":")
        || message.length() > 512) throw new IOException("Yêu cầu xác minh không hợp lệ.");
    Signature signer = Signature.getInstance("SHA256withECDSA");
    signer.initSign(keys.getPrivate());
    signer.update(message.getBytes(StandardCharsets.UTF_8));
    return request.put("challenge_id", id).put("signature", Base64.getEncoder().encodeToString(signer.sign()));
  }

  public JSONObject post(String route, JSONObject payload, String token) throws Exception {
    if (!route.matches("(accounts|community)/[a-z/]+")) throw new IllegalArgumentException();
    HttpsURLConnection c = (HttpsURLConnection) new java.net.URL(origin + "/api/v1/" + route).openConnection();
    VpsTlsPinning.apply(c);
    current = c;
    try {
      if (cancelled) throw new java.io.InterruptedIOException();
      c.setConnectTimeout(12000);
      c.setReadTimeout(20000);
      c.setUseCaches(false);
      c.setInstanceFollowRedirects(false);
      c.setRequestMethod("POST");
      c.setRequestProperty("Content-Type", "application/json");
      if (route.startsWith("accounts/")) {
        c.setRequestProperty("X-Meridian-Session-Cap", "300");
      }
      if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
      c.setDoOutput(true);
      byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
      c.setFixedLengthStreamingMode(body.length);
      try (java.io.OutputStream out = c.getOutputStream()) { out.write(body); }
      int code = c.getResponseCode();
      if (code == 422 && "accounts/challenge".equals(route) && "enroll".equals(payload.optString("action"))) {
        return new JSONObject().put("enrollment", "meridian-device-key-v1");
      }
      if (code == 422 && "accounts/challenge".equals(route) && "claim_enrollment".equals(payload.optString("action"))) {
        return new JSONObject().put("claimed", false).put("renew_attestation", false);
      }
      if (code == 401) throw new VpsStore.AuthenticationExpired();
      if (code == 403 && "attestation_package_unverified".equals(c.getHeaderField("X-Meridian-Reason"))) {
        throw new PackageUnverified("accounts/register".equals(route)
            && "1".equals(c.getHeaderField("X-Meridian-Retry-Enrollment")));
      }
      if (code == 403) throw new VpsStore.PermissionDenied();
      if (code == 409) throw new IOException("Tên đăng nhập hoặc thiết bị đã được sử dụng.");
      if (code == 429) throw new IOException("Quá nhiều yêu cầu. Hãy thử lại sau.");
      if (code != 200) throw new IOException("Máy chủ chưa xử lý được yêu cầu.");
      try (InputStream input = c.getInputStream()) { return new JSONObject(read(input, 12582912)); }
    } finally {
      current = null;
      c.disconnect();
    }
  }
}
