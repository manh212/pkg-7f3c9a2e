/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.actor.gemini;

import android.content.Context;
import androidx.annotation.Nullable;
import com.google.android.accessibility.talkback.licensing.AccountSession;
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsTlsPinning;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;
import org.json.JSONObject;

/** Routes online AI provider requests through the license-gated VPS proxy (/api/v1/ai/proxy). */
public final class VpsAiProxy {
  private static final Set<String> ALLOWED_HOSTS =
      new HashSet<>(
          Arrays.asList(
              "generativelanguage.googleapis.com",
              "api.openai.com",
              "api.anthropic.com",
              "api.mistral.ai",
              "api.groq.com",
              "openrouter.ai",
              "ollama.com"));

  private static final ExecutorService AUTH_EXECUTOR = Executors.newCachedThreadPool();
  private static volatile @Nullable String cachedOrigin;
  private static volatile @Nullable Context cachedContext;

  public static void init(@Nullable Context context) {
    if (context != null) {
      cachedContext = context.getApplicationContext();
    }
  }

  public static @Nullable Context appContext() {
    return cachedContext;
  }

  private VpsAiProxy() {}

  public static boolean shouldProxy(@Nullable String url) {
    if (url == null || url.isEmpty()) {
      return false;
    }
    try {
      URI uri = new URI(url);
      if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
        return false;
      }
      return ALLOWED_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT));
    } catch (Exception e) {
      return false;
    }
  }

  public static String proxyUrl(Context context) throws IOException {
    init(context);
    String origin = cachedOrigin;
    if (origin == null) {
      try {
        origin = VpsConnection.resolveOrigin(context.getApplicationContext());
        cachedOrigin = origin;
      } catch (Exception e) {
        throw new IOException("Máy chủ HTTPS chưa được cấu hình.", e);
      }
    }
    return origin + "/api/v1/ai/proxy";
  }

  public static String bearer(Context context) throws IOException {
    return AccountSession.distributionBearer(context.getApplicationContext());
  }

  public static void runAsync(Runnable task) {
    AUTH_EXECUTOR.execute(task);
  }

  public static JSONObject wrapPostBody(
      String targetUrl, Map<String, String> providerHeaders, @Nullable JSONObject body)
      throws JSONException {
    JSONObject envelope = new JSONObject();
    envelope.put("url", targetUrl);
    envelope.put("method", "POST");
    JSONObject headersObj = new JSONObject();
    if (providerHeaders != null) {
      for (Map.Entry<String, String> entry : providerHeaders.entrySet()) {
        if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
          headersObj.put(entry.getKey(), entry.getValue());
        }
      }
    }
    envelope.put("headers", headersObj);
    envelope.put("body", body == null ? new JSONObject() : body);
    return envelope;
  }

  public static String getViaProxy(
      Context context,
      String targetUrl,
      Map<String, String> providerHeaders,
      int timeoutMs,
      int maxBytes)
      throws IOException {
    String endpoint = proxyUrl(context);
    String token = bearer(context);
    JSONObject envelope = new JSONObject();
    try {
      envelope.put("url", targetUrl);
      envelope.put("method", "GET");
      JSONObject headersObj = new JSONObject();
      if (providerHeaders != null) {
        for (Map.Entry<String, String> entry : providerHeaders.entrySet()) {
          if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
            headersObj.put(entry.getKey(), entry.getValue());
          }
        }
      }
      envelope.put("headers", headersObj);
    } catch (JSONException e) {
      throw new IOException("Could not prepare AI proxy request", e);
    }
    byte[] payload = envelope.toString().getBytes(StandardCharsets.UTF_8);
    HttpsURLConnection connection = (HttpsURLConnection) new URL(endpoint).openConnection();
    VpsTlsPinning.apply(connection);
    try {
      connection.setConnectTimeout(timeoutMs);
      connection.setReadTimeout(timeoutMs);
      connection.setRequestMethod("POST");
      connection.setDoOutput(true);
      connection.setInstanceFollowRedirects(false);
      connection.setRequestProperty("Content-Type", "application/json");
      connection.setRequestProperty("Accept", "application/json");
      connection.setRequestProperty("X-Meridian-Action",
          VpsConnection.actionProof("POST", endpoint, token, payload, null));
      connection.setRequestProperty("Authorization", "Bearer " + token);
      try (OutputStream out = connection.getOutputStream()) {
        out.write(payload);
      }
      int code = connection.getResponseCode();
      AccountSession.protectedResponse(context, token, code,
          connection.getHeaderField("X-Meridian-License-Recheck"), false);
      if (code != HttpsURLConnection.HTTP_OK) {
        throw new IOException("HTTP " + code);
      }
      try (InputStream input = connection.getInputStream()) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (out.size() <= maxBytes) {
          int read = input.read(buffer);
          if (read < 0) break;
          out.write(buffer, 0, read);
        }
        if (out.size() > maxBytes) throw new IOException("The list is too long");
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
      }
    } finally {
      connection.disconnect();
    }
  }

  public static String postJson(
      Context context,
      String targetUrl,
      @Nullable Map<String, String> providerHeaders,
      String bodyText,
      int connectTimeoutMs,
      int readTimeoutMs)
      throws IOException {
    String endpoint = proxyUrl(context);
    String token = bearer(context);
    JSONObject envelope = new JSONObject();
    try {
      envelope.put("url", targetUrl);
      envelope.put("method", "POST");
      JSONObject headersObj = new JSONObject();
      if (providerHeaders != null) {
        for (Map.Entry<String, String> entry : providerHeaders.entrySet()) {
          if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
            headersObj.put(entry.getKey(), entry.getValue());
          }
        }
      }
      envelope.put("headers", headersObj);
      envelope.put("body", bodyText != null ? new JSONObject(bodyText) : new JSONObject());
    } catch (JSONException e) {
      try {
        envelope.put("body", bodyText != null ? bodyText : "{}");
      } catch (JSONException e2) {
        throw new IOException("Could not prepare AI proxy request", e2);
      }
    }
    byte[] payload = envelope.toString().getBytes(StandardCharsets.UTF_8);
    HttpsURLConnection connection = (HttpsURLConnection) new URL(endpoint).openConnection();
    VpsTlsPinning.apply(connection);
    try {
      connection.setConnectTimeout(connectTimeoutMs);
      connection.setReadTimeout(readTimeoutMs);
      connection.setRequestMethod("POST");
      connection.setDoOutput(true);
      connection.setInstanceFollowRedirects(false);
      connection.setRequestProperty("Content-Type", "application/json");
      connection.setRequestProperty("Accept", "application/json");
      connection.setRequestProperty("X-Meridian-Action",
          VpsConnection.actionProof("POST", endpoint, token, payload, null));
      connection.setRequestProperty("Authorization", "Bearer " + token);
      try (OutputStream out = connection.getOutputStream()) {
        out.write(payload);
      }
      int code = connection.getResponseCode();
      AccountSession.protectedResponse(context, token, code,
          connection.getHeaderField("X-Meridian-License-Recheck"), false);
      if (code != HttpsURLConnection.HTTP_OK) {
        throw new IOException("HTTP " + code);
      }
      try (InputStream input = connection.getInputStream()) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) > 0) {
          out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
      }
    } finally {
      connection.disconnect();
    }
  }
}
