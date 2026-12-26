package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import io.meridian.licensing.VpsConnection;
import java.io.IOException;

public final class ProtectedHttpResponse {
  private ProtectedHttpResponse() {}

  private static final java.util.Map<java.net.HttpURLConnection, ProtectedRequest> PROTECTED_CONNECTIONS =
      java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

  private static final class ProtectedRequest {
    final Context app;
    final String token;
    ProtectedRequest(Context app, String token) { this.app = app; this.token = token; }
  }

  public static void trackProtectedConnection(Context context, java.net.HttpURLConnection connection, String token) {
    if (context == null || connection == null || token == null) return;
    try {
      java.net.URL origin = new java.net.URL(VpsConnection.resolveOrigin(context));
      java.net.URL target = connection.getURL();
      if (!"https".equals(target.getProtocol()) || !origin.getHost().equalsIgnoreCase(target.getHost())
          || effectivePort(origin) != effectivePort(target)) return;
      PROTECTED_CONNECTIONS.put(connection, new ProtectedRequest(context.getApplicationContext(), token));
    } catch (Exception ignored) {}
  }

  private static int effectivePort(java.net.URL url) {
    return url.getPort() < 0 ? url.getDefaultPort() : url.getPort();
  }

  public static int protectedResponseCode(java.net.HttpURLConnection connection) throws IOException {
    int status = connection.getResponseCode();
    ProtectedRequest tracked = PROTECTED_CONNECTIONS.remove(connection);
    if (tracked != null) AccountSession.protectedResponse(tracked.app, tracked.token, status,
        connection.getHeaderField("X-Meridian-License-Recheck"), true);
    return status;
  }

}
