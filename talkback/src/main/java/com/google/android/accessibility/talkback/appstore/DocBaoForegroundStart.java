package com.google.android.accessibility.talkback.appstore;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.os.Build;
import androidx.annotation.RequiresApi;

final class DocBaoForegroundStart {
  static final int LEGACY_RELAY_ID = 16109;
  private static final String CHANNEL = "meridian_docbao_transition";

  private DocBaoForegroundStart() {}

  @RequiresApi(Build.VERSION_CODES.O)
  @SuppressWarnings("deprecation")
  static boolean promoteIfIdle(Service service, int id, int type) {
    try {
      ActivityManager am = service.getSystemService(ActivityManager.class);
      ComponentName own = new ComponentName(service, service.getClass());
      if (am != null) {
        for (ActivityManager.RunningServiceInfo running : am.getRunningServices(Integer.MAX_VALUE)) {
          if (own.equals(running.service) && running.foreground) return false;
        }
      }
      NotificationManager nm = service.getSystemService(NotificationManager.class);
      if (nm == null) return false;
      String channelId = id == LEGACY_RELAY_ID ? CHANNEL : id == 16102 ? "doc_bao_tong_hop"
          : id == 16103 ? "doc_bao_football_follow" : "doc_bao_phat";
      String title = id == 16102 ? "Đang tổng hợp bản tin" : id == 16103 ? "Hoạt động nền"
          : id == 16101 ? "Đang đọc báo" : "Khởi động Đọc Báo";
      if (nm.getNotificationChannel(channelId) == null) {
        NotificationChannel channel = new NotificationChannel(
            channelId, title, NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null, null);
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
      }
      Notification note = new Notification.Builder(service, channelId)
          .setSmallIcon(android.R.drawable.ic_media_play)
          .setContentTitle("Đọc Báo")
          .setOnlyAlertOnce(true)
          .setShowWhen(false)
          .setVisibility(Notification.VISIBILITY_PRIVATE)
          .build();
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        service.startForeground(id, note, type);
      } else {
        service.startForeground(id, note);
      }
      return true;
    } catch (RuntimeException denied) {
      return false;
    }
  }
}
