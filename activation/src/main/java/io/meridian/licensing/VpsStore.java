package io.meridian.licensing;

import android.content.Context;
import android.os.SystemClock;
import org.json.JSONObject;

public class VpsStore {
  private final VpsConnection client;
  private final String device;
  private String identity;
  private String token;
  private long server, start, until;

  public VpsStore(Context context, String device) throws Exception {
    this.device = device;
    client = new VpsConnection(context);
  }

  protected VpsStore() {
    device = "";
    client = null;
  }

  public static final class AuthenticationExpired extends IllegalStateException {
    public AuthenticationExpired() { super("Phiên xác thực không hợp lệ."); }
  }
  public static final class PermissionDenied extends IllegalStateException {
    public PermissionDenied() { super("Tài khoản hoặc thiết bị không có quyền thực hiện thao tác này."); }
  }

  public synchronized String uid() throws Exception {
    long now = SystemClock.elapsedRealtime();
    if (token == null || now >= until) {
      JSONObject data = new JSONObject().put("public_key", client.publicKey()).put("device_id", device);
      JSONObject challenge = client.post("community/challenge", data, null);
      JSONObject result = client.post("community/session", client.proof(data, challenge, "community"), null);
      String uid = result.getString("uid");
      if (identity != null && !identity.equals(uid)) throw new PermissionDenied();
      identity = uid;
      token = result.getString("token");
      start = SystemClock.elapsedRealtime();
      server = result.getLong("time");
      until = now + 110000L;
    }
    return identity;
  }

  public long serverTimeMillis() { return server + SystemClock.elapsedRealtime() - start; }
  public void cancelRequests() { client.cancel(); }
  public synchronized void invalidateAuthentication() { token = null; }

  protected synchronized Object request(String action, String path, Object value, JSONObject query) throws Exception {
    uid();
    JSONObject data = new JSONObject().put("action", action).put("path", path).put("value", value).put("query", query);
    JSONObject result;
    try {
      result = client.post("community/operation", data, token);
    } catch (AuthenticationExpired e) {
      token = null;
      uid();
      result = client.post("community/operation", data, token);
    }
    server = result.getLong("time");
    start = SystemClock.elapsedRealtime();
    return result.opt("result");
  }

  private JSONObject list(String path, JSONObject query) throws Exception {
    Object result = request("get", path, null, query);
    return result instanceof JSONObject ? (JSONObject) result : new JSONObject();
  }
  public JSONObject get(String path) throws Exception { return list(path, null); }
  public boolean flag(String path) throws Exception { return Boolean.TRUE.equals(request("get", path, null, null)); }
  public String string(String path) throws Exception {
    Object result = request("get", path, null, null);
    return result instanceof String ? (String) result : "";
  }
  public void putString(String path, String value) throws Exception { request("put", path, value, null); }
  private JSONObject ordered(String path, String order, int limit, Object before) throws Exception {
    return list(path, new JSONObject().put("order", order).put("limit", limit).put("before", before));
  }
  public JSONObject recent(String path, String order, int limit, String before) throws Exception {
    return ordered(path, order, limit, before);
  }
  public JSONObject activity(String path, int limit, Long before) throws Exception {
    return ordered(path, "lastAt", limit, before);
  }
  public JSONObject ranked(String path, int limit, Long before) throws Exception {
    return ordered(path, "rankAt", limit, before);
  }
  public JSONObject activityAt(String path, long time) throws Exception {
    return list(path, new JSONObject().put("order", "lastAt").put("equal", time).put("limit", 1000));
  }
  public JSONObject keyRange(String path, String first, String last, int limit) throws Exception {
    return list(path, new JSONObject().put("first", first).put("last", last).put("limit", limit));
  }
  public void update(JSONObject changes) throws Exception { request("update", "", changes, null); }
  public void patch(String path, JSONObject value) throws Exception { request("patch", path, value, null); }
  public JSONObject matching(String path, String field, String value) throws Exception {
    return list(path, new JSONObject().put("order", field).put("match", value));
  }
  public void put(String path, JSONObject value) throws Exception { request("put", path, value, null); }
  public void putBoolean(String path, boolean value) throws Exception { request("put", path, value, null); }
  public void deleteForumReaction(String path) throws Exception { request("delete", path, null, null); }
  public void deleteForumContent(String path) throws Exception { request("delete", path, null, null); }
  public void deleteAnnouncement(String id) throws Exception { request("delete", "appAnnouncements/" + id, null, null); }
  public JSONObject shallowKeys(String path) throws Exception { return list(path, new JSONObject().put("shallow", true)); }
  public void deleteCleanupData(String path) throws Exception { request("delete", path, null, null); }
  public static JSONObject timestamp() throws Exception { return new JSONObject().put(".sv", "timestamp"); }
}
