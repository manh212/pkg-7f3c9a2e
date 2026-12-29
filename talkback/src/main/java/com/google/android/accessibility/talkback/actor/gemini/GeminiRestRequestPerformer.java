/*
 * Copyright (C) 2024 The Android Open Source Project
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
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import com.android.volley.AuthFailureError;
import com.android.volley.DefaultRetryPolicy;
import com.android.volley.Request;
import com.android.volley.RequestQueue;
import com.android.volley.toolbox.JsonObjectRequest;
import com.android.volley.toolbox.Volley;
import com.google.android.accessibility.talkback.actor.gemini.DataFieldUtils.GeminiResponse;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.json.JSONException;
import org.json.JSONObject;

/** Performs Gemini REST requests. */
public class GeminiRestRequestPerformer {
  private static final String TAG = "GeminiRequest";
  private static final String API_KEY_HEADER = "x-goog-api-key";
  private static final int TIMEOUT_MS = 30_000;

  /**
   * How long a model that has another after it is given before the next is asked instead. Models
   * slow down when they are in high demand, and the lighter model behind usually answers in seconds.
   */
  private static final int TIMEOUT_BEFORE_NEXT_MODEL_MS = 15_000;

  /** The last model gets what is left of this, so the answer comes before the user gives up. */
  private static final int TOTAL_TIMEOUT_MS = 32_000;

  /** The least a model that is asked is given, in milliseconds. */
  private static final int MIN_TIMEOUT_MS = 8_000;

  /** Models that rejected the thinking setting, and are asked without one from then on. */
  private static final Set<String> modelsWithoutThinkingSetting = ConcurrentHashMap.newKeySet();
  // Retrying a request that timed out sends and pays for the same slow request again.
  private static final int MAX_RETRIES = 0;

  /**
   * How long to wait before asking every model again when each answered that it is busy (HTTP 500
   * and above, such as 503 when a model is overloaded), which often passes within seconds.
   */
  private static final long[] BUSY_RETRY_DELAYS_MS = {1_000, 2_000};

  /** No retry starts later than this after the first request, so the answer comes in time. */
  private static final long RETRY_WINDOW_MS = 20_000;

  interface GeminiRestResponseCallback {
    void onResponse(GeminiResponse response);

    void onFailure(GeminiFailure failure);

    void onCancelled();
  }

  private final RequestQueue requestQueue;
  private final @Nullable Context appContext;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Object sessionsLock = new Object();
  private @Nullable RequestSession currentSession;

  private static final class RequestSession {
    final GeminiRestResponseCallback callback;
    final Set<Request<?>> requests =
        Collections.newSetFromMap(new IdentityHashMap<Request<?>, Boolean>());
    boolean cancelled;
    boolean finished;

    RequestSession(GeminiRestResponseCallback callback) {
      this.callback = callback;
    }
  }

  private static @Nullable RequestQueue sharedQueue;

  static synchronized RequestQueue sharedQueue(Context context) {
    if (sharedQueue == null) {
      final Context app = context.getApplicationContext();
      com.android.volley.toolbox.HurlStack stack =
          new com.android.volley.toolbox.HurlStack() {
            @Override
            protected java.net.HttpURLConnection createConnection(java.net.URL url)
                throws java.io.IOException {
              java.net.HttpURLConnection conn = super.createConnection(url);
              if (conn instanceof javax.net.ssl.HttpsURLConnection) {
                try {
                  String origin = io.meridian.licensing.VpsConnection.resolveOrigin(app);
                  String originHost = new java.net.URL(origin).getHost();
                  if (originHost != null && originHost.equalsIgnoreCase(url.getHost())) {
                    io.meridian.licensing.VpsTlsPinning.apply((javax.net.ssl.HttpsURLConnection) conn);
                  }
                } catch (Exception ignored) {
                }
              }
              return conn;
            }
          };
      sharedQueue = Volley.newRequestQueue(app, stack);
    }
    return sharedQueue;
  }

  public GeminiRestRequestPerformer(Context context) {
    this.requestQueue = sharedQueue(context);
    this.appContext = context.getApplicationContext();
  }

  GeminiRestRequestPerformer(RequestQueue requestQueue) {
    this.requestQueue = requestQueue;
    this.appContext = null;
  }

  public boolean isKeylessInitialized() {
    return false;
  }

  /**
   * Performs an HTTP POST request to the given URL with the specified message body. The API key, if
   * not empty, goes in a header rather than the URL, because Volley and the system log URLs.
   */
  public void performRequest(
      String url,
      String apiKey,
      JSONObject postData,
      GeminiRestResponseCallback unloggedCallback) {
    performRequest(ImmutableList.of(url), apiKey, postData, unloggedCallback);
  }

  /**
   * Asks the first of [urls], one per model. When a model is busy or its usage limit is reached,
   * the next is asked at once; when every model is busy, all are asked again after a pause.
   */
  public void performRequest(
      List<String> urls,
      String apiKey,
      JSONObject postData,
      GeminiRestResponseCallback unloggedCallback) {
    performRequestWithKeys(
        urls,
        Collections.singletonList(apiKey == null ? "" : apiKey),
        postData,
        /* keyListener= */ null,
        unloggedCallback);
  }

  public void performRequestWithKeys(
      List<String> urls,
      List<String> apiKeys,
      JSONObject postData,
      AiApiKeyPool.@Nullable KeyRotationListener keyListener,
      GeminiRestResponseCallback unloggedCallback) {
    RequestSession session = startSession(loggingFailures(unloggedCallback));
    if (urls.isEmpty()) {
      finishFailure(session, GeminiFailure.other("No AI service is set up"));
      return;
    }
    List<String> keys =
        (apiKeys == null || apiKeys.isEmpty())
            ? Collections.singletonList("")
            : new ArrayList<>(apiKeys);
    send(
        session, urls, keys, keyListener, postData, 0, 0, 0, SystemClock.uptimeMillis());
  }

  private void send(
      RequestSession session,
      List<String> urls,
      List<String> apiKeys,
      AiApiKeyPool.@Nullable KeyRotationListener keyListener,
      JSONObject postData,
      int model,
      int keyIndex,
      int round,
      long firstAt) {
    if (!isActive(session)) {
      return;
    }
    String url = urls.get(model);
    String apiKey = apiKeys.get(keyIndex);
    String modelName = modelOf(url);
    boolean thinkingSetting = !modelsWithoutThinkingSetting.contains(modelName);
    JSONObject body = postData;
    if (thinkingSetting) {
      try {
        body = withLeastThinking(postData, modelName);
      } catch (JSONException e) {
        thinkingSetting = false;
      }
    }
    boolean sentThinkingSetting = thinkingSetting && body != postData;
    if (appContext != null && VpsAiProxy.shouldProxy(url)) {
      final JSONObject requestBody = body;
      VpsAiProxy.runAsync(
          () -> {
            if (!isActive(session)) return;
            try {
              String proxyUrl = VpsAiProxy.proxyUrl(appContext);
              String vpsToken = VpsAiProxy.bearer(appContext);
              Map<String, String> providerHeaders = new HashMap<>();
              if (!TextUtils.isEmpty(apiKey)) {
                providerHeaders.put(API_KEY_HEADER, apiKey);
              }
              JSONObject envelope = VpsAiProxy.wrapPostBody(url, providerHeaders, requestBody);
              handler.post(
                  () ->
                      enqueueJsonRequest(
                          session,
                          urls,
                          apiKeys,
                          keyListener,
                          postData,
                          model,
                          keyIndex,
                          round,
                          firstAt,
                          modelName,
                          sentThinkingSetting,
                          apiKey,
                          proxyUrl,
                          envelope,
                          vpsToken));
            } catch (Exception e) {
              handler.post(
                  () ->
                      finishFailure(
                          session,
                          GeminiFailure.other(
                              e.getMessage() != null ? e.getMessage() : "Cần đăng nhập Meridian để dùng AI.")));
            }
          });
      return;
    }
    enqueueJsonRequest(
        session,
        urls,
        apiKeys,
        keyListener,
        postData,
        model,
        keyIndex,
        round,
        firstAt,
        modelName,
        sentThinkingSetting,
        apiKey,
        url,
        body,
        null);
  }

  private void enqueueJsonRequest(
      RequestSession session,
      List<String> urls,
      List<String> apiKeys,
      AiApiKeyPool.@Nullable KeyRotationListener keyListener,
      JSONObject postData,
      int model,
      int keyIndex,
      int round,
      long firstAt,
      String modelName,
      boolean sentThinkingSetting,
      String apiKey,
      String targetUrl,
      JSONObject targetBody,
      @Nullable String vpsBearer) {
    if (!isActive(session)) {
      return;
    }
    AtomicReference<Request<?>> requestReference = new AtomicReference<>();
    JsonObjectRequest stringRequest =
        new JsonObjectRequest(
            Request.Method.POST,
            targetUrl,
            targetBody,
            response -> {
              removeRequest(session, requestReference.get());
              if (!isActive(session)) {
                return;
              }
              try {
                GeminiResponse result = DataFieldUtils.parseGeminiResponse(response);
                if (keyListener != null && !TextUtils.isEmpty(apiKey)) {
                  keyListener.onKeySuccess(apiKey);
                }
                if (finishSession(session)) {
                  session.callback.onResponse(result);
                }
              } catch (JSONException e) {
                finishFailure(session, GeminiFailure.other("Could not read the answer: " + e));
              }
            },
            error -> {
              removeRequest(session, requestReference.get());
              if (!isActive(session)) {
                return;
              }
              com.android.volley.NetworkResponse denied = error.networkResponse;
              if (vpsBearer != null && appContext != null && denied != null
                  && com.google.android.accessibility.talkback.licensing.AccountSession.protectedResponse(appContext, vpsBearer, denied.statusCode,
                      denied.headers == null ? null : denied.headers.get("X-Meridian-License-Recheck"), false)) {
                finishFailure(session, GeminiFailure.other("Cần xác minh lại tài khoản Meridian."));
                return;
              }
              GeminiFailure failure = GeminiFailure.fromVolleyError(error);
              long now = SystemClock.uptimeMillis();
              GeminiFailure.Kind kind = failure.getKind();
              if (sentThinkingSetting && rejectedThinkingSetting(failure)) {
                LogUtils.w(
                    TAG,
                    "%s, asking again without the thinking setting: %s",
                    modelName,
                    failure.getLogMessage());
                modelsWithoutThinkingSetting.add(modelName);
                send(session, urls, apiKeys, keyListener, postData, model, keyIndex, round, firstAt);
                return;
              }
              boolean keyError =
                  kind == GeminiFailure.Kind.QUOTA || kind == GeminiFailure.Kind.API_KEY;
              if (keyError && keyListener != null && !TextUtils.isEmpty(apiKey)) {
                keyListener.onKeyFailure(apiKey, failure);
              }
              if (keyError && keyIndex + 1 < apiKeys.size() && now - firstAt < RETRY_WINDOW_MS) {
                LogUtils.w(
                    TAG, "%s, rotating to next API key: %s", modelName, failure.getLogMessage());
                send(
                    session,
                    urls,
                    apiKeys,
                    keyListener,
                    postData,
                    model,
                    keyIndex + 1,
                    round,
                    firstAt);
                return;
              }
              boolean busy = kind == GeminiFailure.Kind.BUSY;
              boolean another =
                  busy
                      || kind == GeminiFailure.Kind.QUOTA
                      || kind == GeminiFailure.Kind.TIMEOUT;
              if (another && model + 1 < urls.size() && now - firstAt < RETRY_WINDOW_MS) {
                LogUtils.w(
                    TAG, "%s, asking the next model: %s", modelName, failure.getLogMessage());
                send(session, urls, apiKeys, keyListener, postData, model + 1, 0, round, firstAt);
                return;
              }
              if (busy && round < BUSY_RETRY_DELAYS_MS.length && now - firstAt < RETRY_WINDOW_MS) {
                LogUtils.w(TAG, "Gemini is busy, asking again: %s", failure.getLogMessage());
                handler.postAtTime(
                    () ->
                        send(
                            session,
                            urls,
                            apiKeys,
                            keyListener,
                            postData,
                            0,
                            keyIndex,
                            round + 1,
                            firstAt),
                    session,
                    now + BUSY_RETRY_DELAYS_MS[round]);
                return;
              }
              finishFailure(session, failure);
            }) {
          @Override
          public Map<String, String> getHeaders() throws AuthFailureError {
            if (vpsBearer != null) {
              Map<String, String> headers = new HashMap<>(super.getHeaders());
              try {
                headers.put("X-Meridian-Action", io.meridian.licensing.VpsConnection.actionProof(
                    "POST", getUrl(), vpsBearer, getBody(), null));
              } catch (java.io.IOException e) {
                throw new AuthFailureError(e.getMessage(), e);
              }
              headers.put("Authorization", "Bearer " + vpsBearer);
              return headers;
            }
            if (TextUtils.isEmpty(apiKey)) {
              return super.getHeaders();
            }
            Map<String, String> headers = new HashMap<>(super.getHeaders());
            headers.put(API_KEY_HEADER, apiKey);
            return headers;
          }
        };

    stringRequest.setRetryPolicy(
        new DefaultRetryPolicy(
            timeoutMs(model + 1 < urls.size(), SystemClock.uptimeMillis() - firstAt),
            MAX_RETRIES,
            DefaultRetryPolicy.DEFAULT_BACKOFF_MULT));
    requestReference.set(stringRequest);
    if (!trackRequest(session, stringRequest)) {
      stringRequest.cancel();
      return;
    }
    try {
      requestQueue.add(stringRequest);
    } catch (RuntimeException e) {
      removeRequest(session, stringRequest);
      finishFailure(session, GeminiFailure.other("Could not start the request: " + e));
    }
  }

  /**
   * How long to wait for a model, [elapsedMs] after the first request: a model with another after
   * it gets [TIMEOUT_BEFORE_NEXT_MODEL_MS], and the last gets what is left of [TOTAL_TIMEOUT_MS].
   */
  static int timeoutMs(boolean anotherModelAfter, long elapsedMs) {
    if (anotherModelAfter) {
      return TIMEOUT_BEFORE_NEXT_MODEL_MS;
    }
    if (elapsedMs <= 0) {
      return TIMEOUT_MS;
    }
    return (int) Math.max(MIN_TIMEOUT_MS, Math.min(TIMEOUT_MS, TOTAL_TIMEOUT_MS - elapsedMs));
  }

  /**
   * Returns a copy of [postData] asking [model] to think as little as it can, which is most of the
   * time a thinking model takes, or [postData] itself for a model that doesn't think. Gemini 2.5
   * takes a thinking budget, which 0 turns off; Gemini 3 and later, and the -latest names, take a
   * thinking level, whose least is minimal.
   */
  static JSONObject withLeastThinking(JSONObject postData, String model) throws JSONException {
    JSONObject thinkingConfig;
    if (model.startsWith("gemini-2.5")) {
      thinkingConfig = new JSONObject().put("thinkingBudget", 0);
    } else if (model.startsWith("gemini-1") || model.startsWith("gemini-2.0")) {
      return postData;
    } else {
      thinkingConfig = new JSONObject().put("thinkingLevel", "minimal");
    }
    JSONObject copy = new JSONObject(postData.toString());
    JSONObject generationConfig = copy.optJSONObject("generationConfig");
    if (generationConfig == null) {
      generationConfig = new JSONObject();
      copy.put("generationConfig", generationConfig);
    }
    generationConfig.put("thinkingConfig", thinkingConfig);
    return copy;
  }

  /** Whether the model refused the request because of its thinking setting. */
  static boolean rejectedThinkingSetting(GeminiFailure failure) {
    return failure.getStatusCode() == 400
        && failure.getMessage().toLowerCase(Locale.ROOT).contains("thinking");
  }

  /**
   * Wraps the callback so that each failure is logged at error level, which is logged at every log
   * output level.
   */
  static GeminiRestResponseCallback loggingFailures(GeminiRestResponseCallback callback) {
    return new GeminiRestResponseCallback() {
      @Override
      public void onResponse(GeminiResponse response) {
        callback.onResponse(response);
      }

      @Override
      public void onFailure(GeminiFailure failure) {
        LogUtils.e(TAG, "Gemini request failed: %s", failure.getLogMessage());
        callback.onFailure(failure);
      }

      @Override
      public void onCancelled() {
        callback.onCancelled();
      }
    };
  }

  /** The model in a request [url], for the log. */
  private static String modelOf(String url) {
    int start = url.lastIndexOf('/') + 1;
    int end = url.indexOf(':', start);
    return end > start ? url.substring(start, end) : url;
  }

  private RequestSession startSession(GeminiRestResponseCallback callback) {
    RequestSession previous;
    RequestSession next = new RequestSession(callback);
    synchronized (sessionsLock) {
      previous = currentSession;
      if (previous != null) {
        previous.cancelled = true;
      }
      currentSession = next;
    }
    cancelSession(previous);
    return next;
  }

  private boolean isActive(RequestSession session) {
    synchronized (sessionsLock) {
      return currentSession == session && !session.cancelled && !session.finished;
    }
  }

  private boolean trackRequest(RequestSession session, Request<?> request) {
    synchronized (sessionsLock) {
      if (currentSession != session || session.cancelled || session.finished) {
        return false;
      }
      session.requests.add(request);
      return true;
    }
  }

  private void removeRequest(RequestSession session, @Nullable Request<?> request) {
    if (request == null) {
      return;
    }
    synchronized (sessionsLock) {
      session.requests.remove(request);
    }
  }

  private boolean finishSession(RequestSession session) {
    synchronized (sessionsLock) {
      if (currentSession != session || session.cancelled || session.finished) {
        return false;
      }
      session.finished = true;
      currentSession = null;
      return true;
    }
  }

  private void finishFailure(RequestSession session, GeminiFailure failure) {
    if (finishSession(session)) {
      session.callback.onFailure(failure);
    }
  }

  private void cancelSession(@Nullable RequestSession session) {
    if (session == null) {
      return;
    }
    handler.removeCallbacksAndMessages(session);
    List<Request<?>> requests;
    boolean notify;
    synchronized (sessionsLock) {
      notify = !session.finished;
      session.cancelled = true;
      session.finished = true;
      requests = new ArrayList<>(session.requests);
      session.requests.clear();
    }
    for (Request<?> request : requests) {
      request.cancel();
    }
    if (notify) {
      session.callback.onCancelled();
    }
  }

  /** Drops the retries waiting to be sent, when the request is given up. */
  public void cancelExistingRequestIfNeeded() {
    RequestSession previous;
    synchronized (sessionsLock) {
      previous = currentSession;
      currentSession = null;
      if (previous != null) {
        previous.cancelled = true;
      }
    }
    cancelSession(previous);
  }

  public boolean hasPendingTransaction() {
    synchronized (sessionsLock) {
      return currentSession != null && !currentSession.cancelled && !currentSession.finished;
    }
  }
}
