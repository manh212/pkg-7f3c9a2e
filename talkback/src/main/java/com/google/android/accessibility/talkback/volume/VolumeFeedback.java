package com.google.android.accessibility.talkback.volume;

import android.content.Context;
import android.view.accessibility.AccessibilityEvent;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;

public final class VolumeFeedback {
  public static final String SLIDER_EXTRA = "meridian.volumeSlider";

  private VolumeFeedback() {}

  public static boolean shouldAnnounce(Context context, boolean reading) {
    return !reading
        && SharedPreferencesUtils.getBooleanPref(
            SharedPreferencesUtils.getSharedPreferences(context),
            context.getResources(),
            R.string.pref_speak_volume_changes_key,
            R.bool.pref_speak_volume_changes_default);
  }

  public static SpeakOptions speakOptions() {
    return SpeakOptions.create()
        .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
        .setFlags(
            FeedbackItem.FLAG_NO_HISTORY
                | FeedbackItem.FLAG_SKIP_DUPLICATE
                | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL
                | FeedbackItem.FLAG_SOURCE_IS_VOLUME_CONTROL);
  }

  public static boolean isVolumeValueEvent(Context context, AccessibilityEvent event) {
    switch (event.getEventType()) {
      case AccessibilityEvent.TYPE_VIEW_SELECTED, AccessibilityEvent.TYPE_VIEW_SCROLLED,
          AccessibilityEvent.TYPE_ANNOUNCEMENT -> {}
      case AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
        if ((event.getContentChangeTypes()
                & AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION) == 0) {
          return false;
        }
      }
      default -> {
        return false;
      }
    }
    if (AccessibilityEventUtils.isFromVolumeControlPanel(event)) {
      return true;
    }
    CharSequence packageName = event.getPackageName();
    if (packageName == null || (!context.getPackageName().contentEquals(packageName)
        && !"com.android.systemui".contentEquals(packageName)
        && !"miui.systemui.plugin".contentEquals(packageName))) {
      return false;
    }
    AccessibilityNodeInfoCompat node = AccessibilityEventUtils.sourceCompat(event);
    try {
      return isVolumeSlider(node);
    } finally {
      if (node != null) {
        node.recycle();
      }
    }
  }

  public static boolean isVolumeSlider(AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    if (node.getExtras().getBoolean(SLIDER_EXTRA)) {
      return true;
    }
    String id = node.getViewIdResourceName();
    return id != null
        && (id.startsWith("com.android.systemui:id/") || id.startsWith("miui.systemui.plugin:id/"))
        && (id.endsWith("/volume_row_slider") || id.endsWith("/volume_slider"));
  }
}
