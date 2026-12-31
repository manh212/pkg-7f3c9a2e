package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import android.content.SharedPreferences;
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsTlsPinning;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

public final class AccountCenterApi {
  private static final String CACHE_PREFS = "meridian.account.center.cache";
  private static final String KEY_INBOX = "inbox_items_json";

  private AccountCenterApi() {}

  static JSONObject get(Context context, String path) throws Exception {
    return request(context.getApplicationContext(), "GET", path, null);
  }

  static JSONObject postOp(Context context, String op, JSONObject extra) throws Exception {
    JSONObject payload = extra != null ? new JSONObject(extra.toString()) : new JSONObject();
    payload.put("op", op);
    return request(context.getApplicationContext(), "POST", "/api/v1/reseller/activate", payload);
  }

  public static JSONObject storeOperation(Context context, String op, JSONObject extra) throws Exception {
    if (!op.matches("store_(summary|reviews|review_save|review_delete|review_report)")) {
      throw new IllegalArgumentException("Invalid Store operation");
    }
    return postOp(context, op, extra);
  }

  static JSONObject post(Context context, String path, JSONObject payload) throws Exception {
    return request(context.getApplicationContext(), "POST", path, payload);
  }

  private static JSONObject request(
      Context context, String method, String path, JSONObject payload) throws Exception {
    String origin = VpsConnection.resolveOrigin(context);
    String bearer = AccountSession.distributionBearer(context);
    HttpsURLConnection conn = (HttpsURLConnection) new URL(origin + path).openConnection();
    VpsTlsPinning.apply(conn);
    try {
      conn.setConnectTimeout(12000);
      conn.setReadTimeout(20000);
      conn.setUseCaches(false);
      conn.setInstanceFollowRedirects(false);
      conn.setRequestMethod(method);
      conn.setRequestProperty("Authorization", "Bearer " + bearer);
      if (payload != null) {
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setDoOutput(true);
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        if (path.equals("/api/v1/reseller/activate")) {
          conn.setRequestProperty("X-Meridian-Action", VpsConnection.actionProof(method, origin + path, bearer, bytes, null));
        }
        conn.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream out = conn.getOutputStream()) {
          out.write(bytes);
        }
      }
      int code = conn.getResponseCode();
      if (AccountSession.protectedResponse(
          context, bearer, code, conn.getHeaderField("X-Meridian-License-Recheck"), true)) {
        AccountSession.awaitLicenseRecheck();
      }
      InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
      String raw = stream != null ? readBounded(stream, 262144) : "";
      if (code < 200 || code >= 300) {
        throw new IOException(extractErrorDetail(raw, code));
      }
      return new JSONObject(raw);
    } finally {
      conn.disconnect();
    }
  }

  private static String readBounded(InputStream input, int limit) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[4096];
    for (int n; (n = input.read(buf)) != -1; ) {
      if (out.size() + n > limit) throw new IOException("Phản hồi quá lớn.");
      out.write(buf, 0, n);
    }
    return out.toString("UTF-8");
  }

  private static String extractErrorDetail(String raw, int code) {
    try {
      JSONObject obj = new JSONObject(raw);
      String detail = obj.optString("detail", "").trim();
      if (!detail.isEmpty()) return detail;
    } catch (Exception ignored) {
    }
    if (code == 401) return "Phiên đăng nhập đã hết hạn. Hãy kiểm tra lại kích hoạt.";
    if (code == 403) return "Tài khoản không có quyền thực hiện thao tác này.";
    if (code == 429) return "Quá nhiều yêu cầu. Hãy thử lại sau.";
    return "Máy chủ chưa xử lý được yêu cầu (mã " + code + ").";
  }

  static void cacheInbox(Context context, JSONArray items) {
    try {
      SharedPreferences p =
          context.getApplicationContext().getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
      p.edit().putString(KEY_INBOX, items != null ? items.toString() : "[]").apply();
    } catch (Exception ignored) {
    }
  }

  static JSONArray cachedInbox(Context context) {
    try {
      SharedPreferences p =
          context.getApplicationContext().getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
      return new JSONArray(p.getString(KEY_INBOX, "[]"));
    } catch (Exception ignored) {
      return new JSONArray();
    }
  }

  static String formatTime(long ts) {
    if (ts <= 0L) return "Chưa đặt";
    long millis = ts > 10_000_000_000L ? ts : ts * 1000L;
    return new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(new Date(millis));
  }

  static String formatMoney(long v) {
    return NumberFormat.getInstance(Locale.US).format(v).replace(',', '.') + " đ";
  }
}
