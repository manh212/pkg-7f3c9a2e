package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsTlsPinning;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONObject;

final class LicenseWatchClient {
  private static final Object LOCK = new Object();
  private static final long[] BACKOFF = {15_000L, 30_000L, 60_000L, 120_000L, 900_000L};
  private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor();
  private static Context app;
  private static boolean running;
  private static AccountSession.SessionIdentity identity;
  private static long cycle;
  private static boolean unsupported;
  private static boolean connecting;
  private static boolean ready;
  private static boolean preacceptRechecked;
  private static boolean handshakeRechecked;
  private static int attempt;
  private static ScheduledFuture<?> retry;
  private static WebSocket socket;
  private static OkHttpClient client;

  private LicenseWatchClient() {}

  static String signal(String text) {
    try {
      JSONObject msg = new JSONObject(text);
      String type = msg.optString("t");
      if ("err".equals(type) && "invalid_code".equals(msg.optString("c"))) return "unsupported";
      if (msg.optInt("v", -1) != 1) return "";
      if ("license_ready".equals(type) || "license_changed".equals(type)) return type;
      if ("err".equals(type) && "license_recheck".equals(msg.optString("c"))) return "recheck";
    } catch (Exception ignored) {}
    return "";
  }

  static long retryDelay(int failures) {
    return BACKOFF[Math.max(0, Math.min(BACKOFF.length - 1, failures))];
  }

  static void start(Context context) {
    synchronized (LOCK) {
      if (running) return;
      app = context.getApplicationContext();
      running = true;
    }
    accountStateChanged(context);
  }

  static void stop() {
    synchronized (LOCK) {
      running = false;
      resetLocked(null);
    }
  }

  static void accountStateChanged(Context context) {
    AccountSession.SessionIdentity next = AccountSession.identity(context);
    boolean suppressed = AccountSession.backgroundSuppressed(context);
    synchronized (LOCK) {
      if (!running) return;
      if (identity == null || !identity.same(next)) resetLocked(next);
      if (suppressed) {
        cancelLocked();
      } else if (!unsupported && !connecting && socket == null && retry == null) {
        scheduleLocked(1000L);
      }
    }
  }

  private static void resetLocked(AccountSession.SessionIdentity next) {
    cancelLocked();
    identity = next;
    unsupported = false;
    preacceptRechecked = false;
    handshakeRechecked = false;
    attempt = 0;
  }

  private static void cancelLocked() {
    cycle++;
    connecting = false;
    ready = false;
    if (retry != null) retry.cancel(false);
    retry = null;
    WebSocket old = socket;
    socket = null;
    if (old != null) old.cancel();
  }

  private static void scheduleLocked(long delay) {
    if (!running || unsupported || identity == null || identity.device.isEmpty()) return;
    if (retry != null) retry.cancel(false);
    long expectedCycle = cycle;
    AccountSession.SessionIdentity expected = identity;
    retry = WORKER.schedule(() -> connect(expectedCycle, expected), delay, TimeUnit.MILLISECONDS);
  }

  private static boolean currentLocked(long expectedCycle, AccountSession.SessionIdentity expected) {
    return running && !unsupported && cycle == expectedCycle && identity != null && identity.same(expected);
  }

  private static void reconnectLocked() {
    long delay = retryDelay(attempt);
    attempt = Math.min(attempt + 1, BACKOFF.length - 1);
    scheduleLocked(delay);
  }

  private static OkHttpClient clientLocked() {
    if (client == null) {
      client = new OkHttpClient.Builder()
          .sslSocketFactory(VpsTlsPinning.socketFactory(), VpsTlsPinning.trustManager())
          .pingInterval(25, TimeUnit.SECONDS).connectTimeout(15, TimeUnit.SECONDS)
          .readTimeout(0, TimeUnit.MILLISECONDS).build();
    }
    return client;
  }

  private static void connect(long expectedCycle, AccountSession.SessionIdentity target) {
    Context context;
    synchronized (LOCK) {
      if (!currentLocked(expectedCycle, target)) return;
      retry = null;
      connecting = true;
      context = app;
    }
    try {
      if (!AccountSession.isCurrent(context, target) || AccountSession.backgroundSuppressed(context)
          || !ApkSignatureVerifier.isOfficial(context)) return;
      String token = AccountSession.distributionBearer(context);
      if (!AccountSession.isCurrent(context, target) || AccountSession.backgroundSuppressed(context)) return;
      String url = InboxPushClient.wsUrlFromOrigin(VpsConnection.resolveOrigin(context));
      if (!url.startsWith("wss://")) return;
      Request request = new Request.Builder().url(url)
          .header("X-Meridian-Action", VpsConnection.actionProof("WS", url, token, null, null))
          .header("Authorization", "Bearer " + token).build();
      synchronized (LOCK) {
        if (!currentLocked(expectedCycle, target)) return;
        ready = false;
        socket = clientLocked().newWebSocket(request, new WebSocketListener() {
          @Override public void onOpen(WebSocket ws, Response response) {
            synchronized (LOCK) {
              if (socket != ws || !currentLocked(expectedCycle, target)) { ws.cancel(); return; }
            }
            ws.send("{\"t\":\"license_watch\",\"v\":1}");
          }

          @Override public void onMessage(WebSocket ws, String text) {
            if (!AccountSession.isCurrent(context, target)) return;
            String event = signal(text);
            boolean verify = false;
            synchronized (LOCK) {
              if (socket != ws || !currentLocked(expectedCycle, target)) return;
              if ("unsupported".equals(event)) {
                unsupported = true;
                cancelLocked();
              } else if ("license_ready".equals(event)) {
                attempt = 0;
                ready = true;
                handshakeRechecked = false;
              } else if (ready && "license_changed".equals(event)) {
                verify = true;
              } else if ("recheck".equals(event) && !handshakeRechecked) {
                handshakeRechecked = true;
                verify = true;
              }
            }
            if (verify) AccountSession.forceRecheck(context, target);
          }

          @Override public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(1000, "");
          }

          @Override public void onClosed(WebSocket ws, int code, String reason) {
            disconnected(ws, expectedCycle, target, context, false);
          }

          @Override public void onFailure(WebSocket ws, Throwable error, Response response) {
            disconnected(ws, expectedCycle, target, context, response != null && response.code() == 403);
          }
        });
      }
    } catch (AccountSession.DownloadPermissionDenied ignored) {
      return;
    } catch (Exception ignored) {
      synchronized (LOCK) {
        if (currentLocked(expectedCycle, target)) reconnectLocked();
      }
    } finally {
      synchronized (LOCK) {
        if (currentLocked(expectedCycle, target)) connecting = false;
      }
    }
  }

  private static void disconnected(WebSocket ws, long expectedCycle,
      AccountSession.SessionIdentity target, Context context, boolean preacceptDenied) {
    if (!AccountSession.isCurrent(context, target)) return;
    boolean verify = false;
    synchronized (LOCK) {
      if (socket != ws || !currentLocked(expectedCycle, target)) return;
      socket = null;
      ready = false;
      if (preacceptDenied && preacceptRechecked) { unsupported = true; return; }
      if (preacceptDenied) {
        preacceptRechecked = true;
        verify = true;
      }
      reconnectLocked();
    }
    if (verify) AccountSession.forceRecheck(context, target);
  }
}
