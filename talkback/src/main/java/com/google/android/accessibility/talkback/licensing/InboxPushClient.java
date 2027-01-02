package com.google.android.accessibility.talkback.licensing;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import androidx.core.os.UserManagerCompat;
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.TalkBackSubSettings;
import com.google.android.accessibility.talkback.preference.base.DataSyncFragment;
import com.google.android.accessibility.utils.preference.PreferencesActivity;
import io.meridian.licensing.ForumProtocol;
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsTlsPinning;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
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

public final class InboxPushClient {
  public static final String CHANNEL_ID = "meridian_inbox_alerts";
  private static final String LEGACY_QUIET_CHANNEL_ID = "meridian_inbox_quiet";
  private static final String PREFS = "meridian.inbox.push";
  private static final Set<String> ALLOWED_KINDS =
      new HashSet<>(
          Arrays.asList(
              "owner_chat",
              "support_new",
              "support_ticket",
              "support_reply",
              "support_status",
              "forum_notice",
              "role_updated",
              "account_updated",
              "sync_relay"));
  private static final long[] BACKOFF_MS = {15_000L, 30_000L, 60_000L, 120_000L, 300_000L};

  private static final Object LOCK = new Object();
  private static ScheduledExecutorService scheduler;
  private static ScheduledFuture<?> reconnectTask;
  private static OkHttpClient client;
  private static WebSocket activeSocket;
  private static Context appContext;
  private static volatile boolean running;
  private static int attempt;
  private static boolean inboxUnsupported;
  private static boolean pausedForLicense;
  private static AccountSession.SessionIdentity connectedIdentity;

  private InboxPushClient() {}

  public static void start(Context context) {
    synchronized (LOCK) {
      appContext = context.getApplicationContext();
      if (running) {
        return;
      }
      running = true;
      attempt = 0;
      inboxUnsupported = false;
      pausedForLicense = false;
      connectedIdentity = null;
      if (scheduler == null || scheduler.isShutdown()) {
        scheduler = Executors.newSingleThreadScheduledExecutor();
      }
      scheduleConnectLocked(1_000L);
    }
  }

  public static void stop() {
    WebSocket toClose;
    synchronized (LOCK) {
      running = false;
      if (reconnectTask != null) {
        reconnectTask.cancel(false);
        reconnectTask = null;
      }
      toClose = activeSocket;
      activeSocket = null;
    }
    if (toClose != null) {
      try {
        toClose.close(1000, "stop");
      } catch (Exception ignored) {
      }
    }
  }

  static boolean shouldNotify(long eventId, long lastSeenId, String kind) {
    if (eventId <= 0 || eventId <= lastSeenId || kind == null) {
      return false;
    }
    return ALLOWED_KINDS.contains(kind);
  }

  static String wsUrlFromOrigin(String origin) {
    if (origin == null) {
      return "";
    }
    String clean = origin.trim();
    while (clean.endsWith("/")) {
      clean = clean.substring(0, clean.length() - 1);
    }
    if (clean.isEmpty()) {
      return "";
    }
    if (clean.startsWith("https://")) {
      clean = "wss://" + clean.substring("https://".length());
    } else if (clean.startsWith("http://")) {
      clean = "ws://" + clean.substring("http://".length());
    }
    return clean + "/api/v1/remote/ws";
  }

  static long nextBackoffMs(int failureCount) {
    int idx = Math.max(0, Math.min(failureCount, BACKOFF_MS.length - 1));
    return BACKOFF_MS[idx];
  }

  static long reconnectDelayMs(int failureCount, boolean unsupported) {
    return unsupported ? 15L * 60L * 1000L : nextBackoffMs(failureCount);
  }

  static boolean isUnsupportedHandshake(String type, String code) {
    return "err".equals(type) && "invalid_code".equals(code);
  }

  private static OkHttpClient httpClient() {
    synchronized (LOCK) {
      if (client == null) {
        client =
            new OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .sslSocketFactory(VpsTlsPinning.socketFactory(), VpsTlsPinning.trustManager())
                .pingInterval(25, TimeUnit.SECONDS)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build();
      }
      return client;
    }
  }

  private static void scheduleConnectLocked(long delayMs) {
    if (!running || scheduler == null || scheduler.isShutdown()) {
      return;
    }
    if (reconnectTask != null) {
      reconnectTask.cancel(false);
    }
    reconnectTask = scheduler.schedule(InboxPushClient::connect, delayMs, TimeUnit.MILLISECONDS);
  }

  private static void scheduleReconnect() {
    synchronized (LOCK) {
      if (!running || pausedForLicense) {
        return;
      }
      long delay = reconnectDelayMs(attempt, inboxUnsupported);
      attempt = Math.min(attempt + 1, BACKOFF_MS.length - 1);
      scheduleConnectLocked(delay);
    }
  }

  private static void connect() {
    Context app;
    synchronized (LOCK) {
      if (!running || pausedForLicense || appContext == null) {
        return;
      }
      app = appContext;
    }
    AccountSession.SessionIdentity target = AccountSession.identity(app);
    try {
      if (!UserManagerCompat.isUserUnlocked(app) || !ApkSignatureVerifier.isOfficial(app)) {
        scheduleReconnect();
        return;
      }
      String deviceKey = AccountSession.device(app);
      if (AccountSession.backgroundSuppressed(app)) {
        pauseForLicense();
        return;
      }
      String origin = VpsConnection.resolveOrigin(app);
      String bearer = AccountSession.distributionBearer(app);
      if (!AccountSession.isCurrent(app, target)) return;
      String wsUrl = wsUrlFromOrigin(origin);
      if (wsUrl.isEmpty() || bearer == null || bearer.isEmpty()) {
        scheduleReconnect();
        return;
      }

      Request req =
          new Request.Builder()
              .url(wsUrl)
              .header("X-Meridian-Action", VpsConnection.actionProof("WS", wsUrl, bearer, null, null))
          .header("Authorization", "Bearer " + bearer)
              .build();
      WebSocket ws =
          httpClient()
              .newWebSocket(
                  req,
                  new WebSocketListener() {
                    @Override
                    public void onOpen(WebSocket socket, Response response) {
                      synchronized (LOCK) {
                        if (!running || activeSocket != socket) {
                          socket.close(1000, "superseded");
                          return;
                        }
                      }
                      long lastId = loadCursor(app, deviceKey);
                      try {
                        JSONObject hello = new JSONObject();
                        hello.put("t", "inbox");
                        hello.put("since", lastId);
                        hello.put("stable_updates", 1);
                        socket.send(hello.toString());
                      } catch (Exception ignored) {
                      }
                    }

                    @Override
                    public void onMessage(WebSocket socket, String text) {
                      synchronized (LOCK) {
                        if (!running || activeSocket != socket) {
                          return;
                        }
                      }
                      if (AccountSession.isCurrent(app, target)) handleMessage(app, deviceKey, target, socket, text);
                    }

                    @Override
                    public void onClosed(WebSocket socket, int code, String reason) {
                      if (clearIfActive(socket)) scheduleReconnect();
                    }

                    @Override
                    public void onFailure(WebSocket socket, Throwable t, Response response) {
                      if (clearIfActive(socket)) scheduleReconnect();
                    }
                  });
      synchronized (LOCK) {
        if (!running || pausedForLicense || !AccountSession.isCurrent(app, target)) {
          ws.close(1000, "stop");
          return;
        }
        WebSocket old = activeSocket;
        activeSocket = ws;
        connectedIdentity = target;
        if (old != null && old != ws) {
          old.close(1000, "replaced");
        }
      }
    } catch (AccountSession.DownloadPermissionDenied denied) {
      if (AccountSession.isCurrent(app, target)) pauseForLicense();
    } catch (Exception ignored) {
      if (AccountSession.isCurrent(app, target)) scheduleReconnect();
    }
  }

  private static boolean clearIfActive(WebSocket socket) {
    synchronized (LOCK) {
      if (activeSocket != socket) return false;
      activeSocket = null;
      return true;
    }
  }

  private static void pauseForLicense() {
    WebSocket old;
    synchronized (LOCK) {
      pausedForLicense = true;
      if (reconnectTask != null) reconnectTask.cancel(false);
      reconnectTask = null;
      old = activeSocket;
      activeSocket = null;
      connectedIdentity = null;
    }
    if (old != null) old.close(1000, "license");
  }

  static void accountStateChanged(Context app) {
    if (AccountSession.backgroundSuppressed(app)) {
      pauseForLicense();
      return;
    }
    AccountSession.SessionIdentity current = AccountSession.identity(app);
    WebSocket old = null;
    synchronized (LOCK) {
      if (!running) return;
      if (pausedForLicense || (activeSocket != null && (connectedIdentity == null || !connectedIdentity.same(current)))) {
        old = activeSocket;
        activeSocket = null;
        pausedForLicense = false;
        inboxUnsupported = false;
        attempt = 0;
        scheduleConnectLocked(1000L);
      }
    }
    if (old != null) old.close(1000, "account changed");
  }

  private static void handleMessage(Context app, String deviceKey, AccountSession.SessionIdentity target, WebSocket socket, String raw) {
    try {
      JSONObject msg = new JSONObject(raw);
      String type = msg.optString("t", "");
      synchronized (LOCK) {
        if (!running || activeSocket != socket) return;
        if ("inbox_ready".equals(type)) {
          attempt = 0;
          inboxUnsupported = false;
        } else if (isUnsupportedHandshake(type, msg.optString("c", ""))) {
          inboxUnsupported = true;
        }
      }
      if ("inbox_ready".equals(type)) {
        long cursor = msg.optLong("cursor", 0L);
        if (cursor > loadCursor(app, deviceKey)) {
          saveCursor(app, deviceKey, cursor);
        }
        return;
      }
      if ("stable_update".equals(type)) {
        int version = msg.optInt("version", 0);
        if (msg.optInt("v", 0) == 1 && version > 100000200) {
          com.google.android.accessibility.talkback.update.Updater.onStableReleaseSignal(app, version);
        }
        return;
      }
      if (!"inbox".equals(type)) {
        return;
      }
      long eventId = msg.optLong("id", 0L);
      String kind = msg.optString("k", "");
      String ref = msg.optString("ref", "");
      String title = msg.optString("title", "Thông báo Meridian");
      String body = msg.optString("body", "");
      long lastSeen = loadCursor(app, deviceKey);
      if (eventId > lastSeen) {
        saveCursor(app, deviceKey, eventId);
      }
      if (!shouldNotify(eventId, lastSeen, kind)) {
        return;
      }
      if ("account_updated".equals(kind)) {
        AccountSession.forceRecheck(app, target);
      }
      recordUnread(app, eventId, kind, ref);
      postNotification(app, eventId, kind, ref, title, body);
    } catch (Exception ignored) {
    }
  }

  private static long loadCursor(Context app, String deviceKey) {
    SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    return prefs.getLong("cursor_" + deviceKey, 0L);
  }

  private static void saveCursor(Context app, String deviceKey, long cursor) {
    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .edit()
        .putLong("cursor_" + deviceKey, cursor)
        .apply();
  }

  private static Intent targetIntent(Context app, String kind, String ref) {
    Intent intent;
    switch (kind) {
      case "owner_chat":
        intent = new Intent(app, OwnerChatActivity.class);
        break;
      case "support_new":
      case "support_ticket":
      case "support_reply":
      case "support_status":
        intent = new Intent(app, SupportActivity.class);
        if (ref != null && !ref.isEmpty()) {
          intent.putExtra(SupportNotifications.TICKET, ref);
        }
        break;
      case "forum_notice":
        intent = new Intent(app, ForumActivity.class);
        if (ref != null && ForumProtocol.validId(ref)) {
          intent.putExtra("forumTopic", ref);
        }
        break;
      case "sync_relay":
        intent = new Intent(app, TalkBackSubSettings.class);
        intent.putExtra(PreferencesActivity.FRAGMENT_NAME, DataSyncFragment.class.getName());
        break;
      default:
        intent = new Intent(app, AccountCenterActivity.class);
        break;
    }
    intent.setData(Uri.parse("meridian://inbox/" + kind + "/" + (ref == null ? "" : ref)));
    intent.addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_CLEAR_TOP
            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    return intent;
  }

  private static void recordUnread(Context app, long eventId, String kind, String ref) {
    String key = (ref != null && !ref.isEmpty()) ? kind + ":" + ref : kind + ":" + eventId;
    switch (kind) {
      case "support_new":
      case "support_ticket":
      case "support_reply":
      case "support_status":
        HelpCenterUnreadStore.record(app, HelpCenterUnreadStore.BUCKET_SUPPORT, key);
        break;
      case "owner_chat":
        HelpCenterUnreadStore.record(app, HelpCenterUnreadStore.BUCKET_CHAT, key);
        break;
      case "forum_notice":
        HelpCenterUnreadStore.record(app, HelpCenterUnreadStore.BUCKET_FORUM, key);
        break;
      case "role_updated":
      case "account_updated":
        HelpCenterUnreadStore.record(app, HelpCenterUnreadStore.BUCKET_ACCOUNT, key);
        break;
      default:
        break;
    }
  }

  private static void postNotification(
      Context app, long eventId, String kind, String ref, String title, String body) {
    NotificationManager nm = app.getSystemService(NotificationManager.class);
    if (nm == null || !nm.areNotificationsEnabled()) {
      return;
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      nm.deleteNotificationChannel(LEGACY_QUIET_CHANNEL_ID);
      NotificationChannel channel =
          new NotificationChannel(
              CHANNEL_ID, "Thông báo hộp thư Meridian", NotificationManager.IMPORTANCE_HIGH);
      AudioAttributes audio =
          new AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_NOTIFICATION)
              .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
              .build();
      channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), audio);
      channel.enableVibration(true);
      channel.setShowBadge(true);
      nm.createNotificationChannel(channel);
    }
    int notifId = (int) (eventId & 0x7FFFFFFF);
    PendingIntent pending =
        PendingIntent.getActivity(
            app,
            notifId,
            targetIntent(app, kind, ref),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    Notification.Builder builder =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(app, CHANNEL_ID)
            : new Notification.Builder(app);
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      builder.setDefaults(Notification.DEFAULT_ALL);
    }
    builder
        .setSmallIcon(android.R.drawable.ic_dialog_email)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(new Notification.BigTextStyle().bigText(body))
        .setCategory(Notification.CATEGORY_MESSAGE)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setOnlyAlertOnce(true)
        .setAutoCancel(true)
        .setContentIntent(pending);
    try {
      nm.notify("inbox:" + kind + ":" + ref, notifId, builder.build());
    } catch (SecurityException ignored) {
    }
  }
}
