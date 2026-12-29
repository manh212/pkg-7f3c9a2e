package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import java.util.HashSet;
import java.util.Set;

public final class HelpCenterUnreadStore {
  public static final String ACTION_CHANGED =
      "io.github.aaron_gh.meridian.HELP_CENTER_UNREAD_CHANGED";
  public static final String BUCKET_SUPPORT = "support";
  public static final String BUCKET_CHAT = "chat";
  public static final String BUCKET_FORUM = "forum";
  public static final String BUCKET_ACCOUNT = "account";

  private static final String PREFS = "meridian.help_center.unread";
  private static final int MAX_ITEMS_PER_BUCKET = 50;
  private static final Object LOCK = new Object();

  private HelpCenterUnreadStore() {}

  public static void record(Context context, String bucket, String itemKey) {
    if (context == null || bucket == null || bucket.isEmpty()) {
      return;
    }
    String normalizedKey =
        itemKey == null || itemKey.trim().isEmpty()
            ? String.valueOf(System.currentTimeMillis())
            : itemKey.trim();
    Context app = context.getApplicationContext();
    boolean changed;
    synchronized (LOCK) {
      SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
      Set<String> stored = prefs.getStringSet(bucket, null);
      Set<String> updated = stored == null ? new HashSet<>() : new HashSet<>(stored);
      changed = updated.add(normalizedKey);
      if (changed) {
        if (updated.size() > MAX_ITEMS_PER_BUCKET) {
          java.util.Iterator<String> iterator = updated.iterator();
          while (updated.size() > MAX_ITEMS_PER_BUCKET && iterator.hasNext()) {
            iterator.next();
            iterator.remove();
          }
        }
        prefs.edit().putStringSet(bucket, updated).apply();
      }
    }
    if (changed) {
      notifyChanged(app);
    }
  }

  public static void clear(Context context, String bucket) {
    if (context == null || bucket == null || bucket.isEmpty()) {
      return;
    }
    Context app = context.getApplicationContext();
    boolean changed;
    synchronized (LOCK) {
      SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
      Set<String> stored = prefs.getStringSet(bucket, null);
      changed = stored != null && !stored.isEmpty();
      if (changed) {
        prefs.edit().remove(bucket).apply();
      }
    }
    if (changed) {
      notifyChanged(app);
    }
  }

  public static int count(Context context, String bucket) {
    if (context == null || bucket == null || bucket.isEmpty()) {
      return 0;
    }
    Context app = context.getApplicationContext();
    synchronized (LOCK) {
      SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
      Set<String> stored = prefs.getStringSet(bucket, null);
      return stored == null ? 0 : stored.size();
    }
  }

  public static int totalHelpCenterCount(Context context) {
    return count(context, BUCKET_SUPPORT)
        + count(context, BUCKET_CHAT)
        + count(context, BUCKET_FORUM);
  }

  public static String formatSummary(int count) {
    if (count <= 0) {
      return null;
    }
    return count + " thông báo mới";
  }

  private static void notifyChanged(Context app) {
    try {
      app.sendBroadcast(new Intent(ACTION_CHANGED).setPackage(app.getPackageName()));
    } catch (Exception ignored) {
    }
  }
}
