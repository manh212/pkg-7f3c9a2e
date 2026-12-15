package com.google.android.accessibility.talkback.appstore;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.pm.ServiceInfo;
import android.os.Build;
import androidx.annotation.RequiresApi;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

final class MusicForegroundStart {
  static final int LEGACY_RELAY_ID = 17107;
  static final int MUSIC_NOTIFICATION_ID = 17101;
  private static final String CHANNEL = "meridian_music_resume";

  private MusicForegroundStart() {}

  @SuppressWarnings("deprecation")
  @RequiresApi(Build.VERSION_CODES.O)
  static boolean promoteIfIdle(Service service, int id) {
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
      boolean relay = id == LEGACY_RELAY_ID;
      String channelId = relay ? CHANNEL : "meridian_music_playback";
      if (nm.getNotificationChannel(channelId) == null) {
        NotificationChannel channel = new NotificationChannel(channelId,
            relay ? "Điều khiển Nghe nhạc" : "Đang phát nhạc", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
      }
      Notification notice = new Notification.Builder(service, channelId)
          .setSmallIcon(android.R.drawable.ic_media_play)
          .setContentTitle("Nghe nhạc")
          .setOnlyAlertOnce(true)
          .setShowWhen(false)
          .setVisibility(Notification.VISIBILITY_PRIVATE)
          .build();
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        service.startForeground(id, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
      } else {
        service.startForeground(id, notice);
      }
      return true;
    } catch (RuntimeException denied) {
      LogUtils.w("MusicForegroundStart", "Music transition not allowed: %s",
          denied.getClass().getSimpleName());
      return false;
    }
  }
}
