package com.google.android.accessibility.talkback.appstore

import android.os.Handler
import android.os.Looper
import androidx.annotation.Keep
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.soundthemes.OriginalFeatureSounds
import com.google.android.accessibility.talkback.individualfeedback.IndividualFeedbackSettings
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED

@Keep
object FeatureSoundBridge {
  private val defaults = mapOf(
    "dictation_start" to R.raw.dictation_start,
    "dictation_end" to R.raw.dictation_end,
    "notification_before" to R.raw.notification_before,
    "countdown_finished" to R.raw.countdown_finished,
    "stopwatch_started" to R.raw.stopwatch_started,
    "stopwatch_stopped" to R.raw.stopwatch_stopped,
    "stopwatch_milestone" to R.raw.stopwatch_milestone,
    "reader_paused" to R.raw.reader_paused,
    "reader_resumed" to R.raw.reader_resumed,
    "touch_passthrough_on" to R.raw.touch_passthrough_on,
    "touch_passthrough_off" to R.raw.touch_passthrough_off,
    "keyboard_passthrough_on" to R.raw.keyboard_passthrough_on,
    "keyboard_passthrough_off" to R.raw.keyboard_passthrough_off,
    "navigation_boundary" to R.raw.navigation_boundary,
    "photo_ready" to R.raw.photo_ready,
    "photo_found" to R.raw.photo_found,
    "photo_alignment_outer" to R.raw.photo_alignment_outer,
    "photo_alignment_near" to R.raw.photo_alignment_near,
    "photo_alignment_locked" to R.raw.photo_alignment_locked,
    "photo_countdown" to R.raw.photo_countdown,
    "photo_shutter" to R.raw.photo_shutter,
    "photo_saved" to R.raw.photo_saved,
    "photo_deleted" to R.raw.photo_deleted,
    "photo_cancelled" to R.raw.photo_cancelled,
    "photo_error" to R.raw.photo_error,
    "call_limit_warning" to R.raw.call_limit_warning,
    "launcher_macro_wait" to R.raw.launcher_macro_wait,
    "recorder_started" to R.raw.recorder_started,
    "recorder_paused" to R.raw.recorder_paused,
    "recorder_resumed" to R.raw.recorder_resumed,
    "recorder_stopped" to R.raw.recorder_stopped,
    "recorder_countdown" to R.raw.recorder_countdown,
    "vietnamese_key" to R.raw.vietnamese_key,
    "vietnamese_space" to R.raw.vietnamese_space,
    "vietnamese_delete" to R.raw.vietnamese_delete,
    "vietnamese_enter" to R.raw.vietnamese_enter,
    "braille_key" to R.raw.braille_key,
    "braille_capital" to R.raw.braille_capital,
    "braille_space" to R.raw.braille_space,
    "device_unlocked" to R.raw.device_unlocked,
    "action_failed" to R.raw.action_failed,
    "clock_announcement" to R.raw.clock_announcement,
  )

  @JvmStatic
  fun play(key: String): Boolean {
    val service = TalkBackService.getInstance() ?: return false
    if (!TalkBackService.isServiceActive()) return false
    if (IndividualFeedbackSettings.SOUNDS.none { it.key == key }) return false
    val id = defaults[key] ?: service.resources.getIdentifier(key, "raw", service.packageName)
    if (id == 0) return false
    val controller = service.feedbackController ?: return false
    val playback = Runnable {
      if (TalkBackService.isServiceActive() && TalkBackService.getInstance() === service) {
        val original = OriginalFeatureSounds.originalResource(key)
        if (original != null) {
          controller.playAuditoryWithOriginalDefault(id, original, 1.0f, 1.0f, true, EVENT_ID_UNTRACKED)
        } else if (key.startsWith("recorder_") || key.startsWith("vietnamese_") || key.startsWith("braille_")) {
          controller.playAuditoryWithoutHaptic(id, EVENT_ID_UNTRACKED)
        } else {
          controller.playAuditory(id, EVENT_ID_UNTRACKED)
        }
      }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) playback.run()
    else Handler(Looper.getMainLooper()).post(playback)
    return true
  }
}
