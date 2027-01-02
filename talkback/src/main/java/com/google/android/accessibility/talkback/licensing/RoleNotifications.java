package com.google.android.accessibility.talkback.licensing;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Checks server-side role & reseller state and posts Android push-style notifications
 * whenever a user's role changes, gets suspended, settles orders, or nears the credit cap.
 */
final class RoleNotifications {
  private static final String CHANNEL_ID = "meridian_role_updates";
  private static final String PREFS = "meridian.role.notifications";
  private static final int NOTIF_ROLE = 8101;
  private static final int NOTIF_DEBT = 8102;
  private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
  private static volatile long lastCheckMs;

  private RoleNotifications() {}

  static void checkAsync(Context context, boolean force) {
    Context app = context.getApplicationContext();
    long now = System.currentTimeMillis();
    if (!force && now - lastCheckMs < 45_000L) return;
    if (AccountSession.device(app).isEmpty() || (!force && AccountSession.backgroundSuppressed(app))) return;
    lastCheckMs = now;
    WORKER.execute(() -> {
      try {
        checkSync(app);
      } catch (Exception ignored) {
      }
    });
  }

  static void checkSync(Context context) throws Exception {
    Context app = context.getApplicationContext();
    JSONObject me = ResellerPanelActivity.fetchMyRole(app);
    String role = me.optString("role", "member");
    String roleLabel = me.optString("role_label", "Thành viên");
    boolean suspended = me.optBoolean("suspended", false);
    String roleState = role + ":" + (suspended ? "1" : "0");

    SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    String prevRoleState = p.getString("role_state", "");
    if (!prevRoleState.isEmpty() && !prevRoleState.equals(roleState)) {
      String msg = suspended
          ? "Quyền " + roleLabel + " của bạn đang tạm khóa bởi quản trị."
          : "Tài khoản của bạn đã được cập nhật sang thẻ: " + roleLabel + ".";
      notify(app, NOTIF_ROLE, "Cập nhật thẻ vai trò Meridian", msg);
    }
    p.edit().putString("role_state", roleState)
        .putBoolean("verified_developer_v2", "developer".equals(role) && !suspended).apply();

    JSONObject caps = me.optJSONObject("capabilities");
    if (caps != null && caps.optBoolean("reseller_activate", false)) {
      JSONObject sum = ResellerPanelActivity.fetchResellerSummary(app);
      int unsettledCount = sum.optInt("unsettled_count", 0);
      long unsettledDue = sum.optLong("unsettled_due", 0L);
      String debtState = unsettledCount + ":" + unsettledDue;
      String prevDebtState = p.getString("debt_state", "");
      int prevCount = p.getInt("debt_count", -1);
      long prevDue = p.getLong("debt_due", -1L);
      if (!prevDebtState.isEmpty() && !prevDebtState.equals(debtState)) {
        if (unsettledCount > prevCount) {
          notify(app, NOTIF_DEBT, "Kích hoạt tài khoản mới",
              "Đã ghi nhận " + unsettledCount + " tài khoản kích hoạt.");
        }
      }
      p.edit()
          .putString("debt_state", debtState)
          .putInt("debt_count", unsettledCount)
          .putLong("debt_due", unsettledDue)
          .apply();
    }
  }

  private static void notify(Context context, int id, String title, String body) {
    HelpCenterUnreadStore.record(context, HelpCenterUnreadStore.BUCKET_ACCOUNT, "role:" + id + ":" + body.hashCode());
    NotificationManager nm = context.getSystemService(NotificationManager.class);
    if (nm == null) return;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      NotificationChannel ch = new NotificationChannel(
          CHANNEL_ID, "Thông báo vai trò & tài khoản", NotificationManager.IMPORTANCE_HIGH);
      AudioAttributes audio =
          new AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_NOTIFICATION)
              .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
              .build();
      ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), audio);
      ch.enableVibration(true);
      ch.setShowBadge(true);
      nm.createNotificationChannel(ch);
    }
    Intent open = new Intent(context, AccountCenterActivity.class);
    open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    PendingIntent pi = PendingIntent.getActivity(
        context, id, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    android.app.Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        ? new android.app.Notification.Builder(context, CHANNEL_ID)
        : new android.app.Notification.Builder(context);
    b.setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(new android.app.Notification.BigTextStyle().bigText(body))
        .setContentIntent(pi)
        .setAutoCancel(true);
    nm.notify(id, b.build());
  }

  private static String money(long v) {
    return NumberFormat.getInstance(Locale.US).format(v) + " đ";
  }
}
