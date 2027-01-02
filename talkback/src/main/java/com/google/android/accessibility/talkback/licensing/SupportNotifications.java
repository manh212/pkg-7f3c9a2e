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
import android.os.Handler;
import android.os.Looper;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import androidx.core.os.UserManagerCompat;
import io.meridian.licensing.VpsStore;
import io.meridian.licensing.SupportChanges;
import io.meridian.licensing.SupportProtocol;
import org.json.JSONObject;

public final class SupportNotifications {
  public static final String UPDATED = "io.github.aaron_gh.meridian.SUPPORT_UPDATED";
  public static final String TICKET = "supportTicket";
  private static final String CHANNEL = "meridian_support_updates";
  private static final String DEV_SEEN_PREFS = "meridian.support.dev_seen";
  private static final long MANUAL_CHECK_COOLDOWN_MS = 30_000L;
  private static final ExecutorService ON_DEMAND_WORKER = Executors.newSingleThreadExecutor();
  private static volatile long lastOnDemandCheckMs;
  private static Monitor current;

  private SupportNotifications() {}

  public static void checkNowAsync(Context context) {
    if (context == null) return;
    long now = System.currentTimeMillis();
    if (now - lastOnDemandCheckMs < MANUAL_CHECK_COOLDOWN_MS) return;
    lastOnDemandCheckMs = now;
    Context app = context.getApplicationContext();
    ON_DEMAND_WORKER.execute(() -> {
      try {
        pollOnce(app, true);
      } catch (Exception ignored) {
      }
    });
  }

  public static synchronized void start(Context context) {
    LicenseNotifications.start(context);
    ForumNotifications.start(context);
    InboxPushClient.start(context);
    if (current != null) return;
    current = new Monitor(context.getApplicationContext());
    current.thread.start();
  }

  public static synchronized void stop() {
    LicenseNotifications.stop();
    ForumNotifications.stop();
    InboxPushClient.stop();
    if (current == null) return;
    current.running = false;
    current.thread.interrupt();
    current = null;
  }

  private static final class Monitor implements Runnable {
    private static final long POLL_MS = 15 * 60 * 1000L;
    final Context context;
    final Thread thread;
    volatile boolean running = true;

    Monitor(Context context) {
      this.context = context;
      thread = new Thread(this, "meridian-support-poll");
      thread.setDaemon(true);
    }

    @Override public void run() {
      while (running) {
        try {
          if (!ApkSignatureVerifier.isOfficial(context)) return;
          if (!UserManagerCompat.isUserUnlocked(context)) {
            Thread.sleep(POLL_MS);
            continue;
          }
          pollOnce(context, running);
        } catch (InterruptedException stopped) {
          return;
        } catch (Exception ignored) {
        }
        if (!running) return;
        try { Thread.sleep(POLL_MS); }
        catch (InterruptedException stopped) { return; }
      }
    }
  }

  private static synchronized void pollOnce(Context context, boolean active) throws Exception {
    if (!active || !ApkSignatureVerifier.isOfficial(context) || !UserManagerCompat.isUserUnlocked(context)) {
      return;
    }
    VpsStore service = Enrollment.support(context);
    boolean delivered = pollUserSupport(context, service);
    if (AccountSession.isCachedDeveloper(context)) {
      delivered |= pollDeveloperSupport(context, service);
    }
    if (delivered) {
      context.sendBroadcast(new Intent(UPDATED).setPackage(context.getPackageName()));
    }
  }

  private static boolean pollUserSupport(Context context, VpsStore service) throws Exception {
    SupportStore store = new SupportStore(context);
    String uid = service.uid();
    SupportChanges changes = new SupportChanges(store.notificationState(uid));
    JSONObject latest = service.recent("supportUsers/" + uid, "lastAt", 100, null);
    boolean[] delivered = {false};
    changes.accept("put", new JSONObject().put("path", "/").put("data", latest), (ticket, item, reply) -> {
      String message;
      String identity;
      if (reply) {
        String id = item.getString("lastReplyId");
        JSONObject content = service.get("supportMessages/" + ticket + "/" + id);
        if (!"staff".equals(content.optString("kind"))) return;
        message = content.optString("text");
        identity = id;
      } else {
        message = "Trạng thái mới: " + SupportProtocol.stateName(item.optString("status"));
        identity = "status-" + item.optLong("statusAt");
      }
      delivered[0] = true;
      HelpCenterUnreadStore.record(context, HelpCenterUnreadStore.BUCKET_SUPPORT, ticket + ":" + identity);
      String text = message;
      String marker = identity;
      new Handler(Looper.getMainLooper()).post(() ->
          notifyUpdate(context, ticket, item.optString("subject"), text, marker));
    });
    store.notificationState(uid, changes.saved());
    return delivered[0];
  }

  private static boolean pollDeveloperSupport(Context context, VpsStore service) {
    try {
      JSONObject idx = service.get("supportIndex");
      if (idx == null) return false;
      JSONObject states = new JSONObject();
      try {
        JSONObject fetchedStates = service.get("supportStates");
        if (fetchedStates != null) states = fetchedStates;
      } catch (Exception ignored) {
      }
      String uid = service.uid();
      SharedPreferences prefs = context.getSharedPreferences(DEV_SEEN_PREFS, Context.MODE_PRIVATE);
      String rawSeen = prefs.getString("seen_" + uid, null);
      boolean initialized = rawSeen != null;
      JSONObject seen = initialized ? new JSONObject(rawSeen) : new JSONObject();
      JSONObject nextSeen = new JSONObject();
      boolean delivered = false;
      for (Iterator<String> it = idx.keys(); it.hasNext(); ) {
        String ticket = it.next();
        JSONObject row = idx.optJSONObject(ticket);
        if (row == null) continue;
        JSONObject st = states.optJSONObject(ticket);
        String status = st != null && st.has("state")
            ? st.optString("state", "new")
            : row.optString("status", "new");
        long lastAt = Math.max(row.optLong("lastAt", 0L), row.optLong("createdAt", 0L));
        String lastReplyId = row.optString("lastReplyId", "");
        String marker = lastAt + ":" + lastReplyId;
        nextSeen.put(ticket, marker);
        if (!initialized || "resolved".equals(status)) continue;
        String prevMarker = seen.optString(ticket, "");
        if (!marker.equals(prevMarker)) {
          String owner = row.optString("owner", "");
          if (uid.equals(owner) && prevMarker.isEmpty()) continue;
          delivered = true;
          HelpCenterUnreadStore.record(
              context, HelpCenterUnreadStore.BUCKET_SUPPORT, "dev:" + ticket + ":" + marker);
          String subject = row.optString("subject", "").trim();
          String title = subject.isEmpty() ? "Nhật ký & báo lỗi mới" : subject;
          String body = prevMarker.isEmpty()
              ? "Có nhật ký hoặc yêu cầu hỗ trợ mới từ người dùng."
              : "Có cập nhật mới trong thư báo lỗi & nhật ký người dùng.";
          String notifMarker = "dev-" + marker;
          new Handler(Looper.getMainLooper()).post(() ->
              notifyUpdate(context, ticket, title, body, notifMarker));
        }
      }
      prefs.edit().putString("seen_" + uid, nextSeen.toString()).apply();
      return delivered;
    } catch (Exception ignored) {
      return false;
    }
  }

  static boolean enabled(Context context) {
    NotificationManager manager = context.getSystemService(NotificationManager.class);
    if (manager == null || !manager.areNotificationsEnabled()) return false;
    NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
    return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
  }

  static void notifyUpdate(Context context, String ticket, String subject, String text, String identity) {
    NotificationManager manager = context.getSystemService(NotificationManager.class);
    if (manager == null) return;
    NotificationChannel channel = new NotificationChannel(CHANNEL,
        "Cập nhật yêu cầu hỗ trợ", NotificationManager.IMPORTANCE_HIGH);
    AudioAttributes audio =
        new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build();
    channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), audio);
    channel.enableVibration(true);
    channel.setShowBadge(true);
    manager.createNotificationChannel(channel);
    Intent open = new Intent(context, SupportActivity.class).putExtra(TICKET, ticket)
        .setData(Uri.parse("meridian://support/" + ticket))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    PendingIntent action = PendingIntent.getActivity(context, 0, open,
        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    Notification notification = new Notification.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_dialog_email)
        .setContentTitle(subject.isEmpty() ? "Cập nhật yêu cầu hỗ trợ" : subject)
        .setContentText(text)
        .setStyle(new Notification.BigTextStyle().bigText(text))
        .setCategory(Notification.CATEGORY_MESSAGE)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentIntent(action).setAutoCancel(true).setOnlyAlertOnce(true).build();
    try { manager.notify("support:" + ticket, identity.hashCode(), notification); }
    catch (SecurityException ignored) {}
  }
}
