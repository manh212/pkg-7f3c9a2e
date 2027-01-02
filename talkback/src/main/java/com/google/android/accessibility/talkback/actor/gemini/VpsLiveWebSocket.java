package com.google.android.accessibility.talkback.actor.gemini;

import android.content.Context;
import com.google.android.accessibility.talkback.licensing.AccountSession;
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager;
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsTlsPinning;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

public final class VpsLiveWebSocket {
  private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
  private static volatile Context appContext;

  private VpsLiveWebSocket() {}

  public static final class SessionException extends IOException {
    public SessionException() {
      super("Không xác thực được phiên Meridian. Hãy kiểm tra tài khoản và thử lại.");
    }
  }

  public static void init(Context context) {
    if (context != null) {
      appContext = context.getApplicationContext();
    }
  }

  public static OkHttpClient newClient(int connectTimeoutSec, int pingIntervalSec, boolean retryOnFailure) {
    OkHttpClient.Builder builder =
        new OkHttpClient.Builder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .pingInterval(pingIntervalSec, TimeUnit.SECONDS)
            .retryOnConnectionFailure(retryOnFailure);
    SSLSocketFactory factory = VpsTlsPinning.socketFactory();
    X509TrustManager tm = VpsTlsPinning.trustManager();
    if (factory != null && tm != null) {
      builder.sslSocketFactory(factory, tm);
    }
    return builder.build();
  }

  public static WebSocket open(Context context, OkHttpClient client, String apiKey, WebSocketListener listener) {
    Context resolved = context != null ? context.getApplicationContext() : appContext;
    if (resolved == null) {
      resolved = com.google.android.accessibility.talkback.appstore.PluginManager.applicationContext();
    }
    if (resolved == null) {
      Context svc = com.google.android.accessibility.talkback.TalkBackService.getInstance();
      if (svc != null) resolved = svc.getApplicationContext();
    }
    final Context ctx = resolved;
    if (ctx != null) {
      appContext = ctx;
    }
    DeferredWebSocket deferred = new DeferredWebSocket(apiKey);
    EXECUTOR.execute(() -> {
      try {
        if (deferred.isCancelledOrClosed()) return;
        if (ctx == null) {
          throw new SessionException();
        }
        if (!DeviceLicenseManager.allows(ctx, "ai")) {
          throw new SessionException();
        }
        String origin = VpsConnection.resolveOrigin(ctx);
        String wsUrl = origin.replaceFirst("^https://", "wss://") + "/api/v1/ai/live";
        String bearer;
        try {
          bearer = AccountSession.distributionBearer(ctx);
        } catch (AccountSession.DownloadPermissionDenied e) {
          throw new SessionException();
        }
        if (deferred.isCancelledOrClosed()) return;
        Request request =
            new Request.Builder()
                .url(wsUrl)
                .header("X-Meridian-Action", VpsConnection.actionProof("WS", wsUrl, bearer, null, null))
          .header("Authorization", "Bearer " + bearer)
                .header("x-goog-api-key", apiKey)
                .build();
        WebSocket real = client.newBuilder().followRedirects(false).followSslRedirects(false)
            .build().newWebSocket(request, new WebSocketListener() {
          @Override public void onOpen(WebSocket ws, okhttp3.Response response) {
            listener.onOpen(ws, response);
          }
          @Override public void onMessage(WebSocket ws, String text) { listener.onMessage(ws, text); }
          @Override public void onMessage(WebSocket ws, okio.ByteString bytes) { listener.onMessage(ws, bytes); }
          @Override public void onClosing(WebSocket ws, int code, String reason) { listener.onClosing(ws, code, reason); }
          @Override public void onClosed(WebSocket ws, int code, String reason) { listener.onClosed(ws, code, reason); }
          @Override public void onFailure(WebSocket ws, Throwable error, okhttp3.Response response) {
            if (response != null) com.google.android.accessibility.talkback.licensing.AccountSession.protectedResponse(ctx, bearer,
                response.code(), response.header("X-Meridian-License-Recheck"), false);
            listener.onFailure(ws, error, response);
          }
        });
        deferred.attach(real);
      } catch (Exception e) {
        if (!deferred.isCancelledOrClosed()) {
          listener.onFailure(deferred, e, null);
        }
      }
    });
    return deferred;
  }

  private static final class DeferredWebSocket implements WebSocket {
    private final Request placeholder;
    private volatile WebSocket delegate;
    private boolean cancelled;
    private boolean closed;
    private int closeCode = 1000;
    private String closeReason;

    DeferredWebSocket(String apiKey) {
      this.placeholder =
          new Request.Builder()
              .url("https://localhost/api/v1/ai/live")
              .header("x-goog-api-key", apiKey != null ? apiKey : "")
              .build();
    }

    synchronized boolean isCancelledOrClosed() {
      return cancelled || closed;
    }

    synchronized void attach(WebSocket real) {
      this.delegate = real;
      if (cancelled) {
        real.cancel();
      } else if (closed) {
        real.close(closeCode, closeReason);
      }
    }

    @Override
    public Request request() {
      WebSocket d = delegate;
      return d != null ? d.request() : placeholder;
    }

    @Override
    public long queueSize() {
      WebSocket d = delegate;
      return d != null ? d.queueSize() : 0L;
    }

    @Override
    public boolean send(String text) {
      WebSocket d = delegate;
      return d != null && d.send(text);
    }

    @Override
    public boolean send(ByteString bytes) {
      WebSocket d = delegate;
      return d != null && d.send(bytes);
    }

    @Override
    public synchronized boolean close(int code, String reason) {
      closed = true;
      closeCode = code;
      closeReason = reason;
      WebSocket d = delegate;
      return d == null || d.close(code, reason);
    }

    @Override
    public synchronized void cancel() {
      cancelled = true;
      WebSocket d = delegate;
      if (d != null) d.cancel();
    }
  }
}
