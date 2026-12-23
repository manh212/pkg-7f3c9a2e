package com.google.android.accessibility.talkback.recognition

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlActivity
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlSettings
import com.google.android.accessibility.utils.SharedPreferencesUtils
import kotlin.math.abs

internal class SceneChanges {
  private var previous: IntArray? = null

  fun accept(image: Bitmap): Boolean {
    val sample = Bitmap.createScaledBitmap(image, 32, 24, true)
    val pixels = IntArray(32 * 24)
    try {
      sample.getPixels(pixels, 0, 32, 0, 0, 32, 24)
    } finally {
      if (sample !== image) sample.recycle()
    }
    return accept(pixels)
  }

  fun accept(pixels: IntArray): Boolean {
    val last = previous
    if (last != null && last.size == pixels.size) {
      var changed = 0
      for (i in pixels.indices) {
        val a = pixels[i]
        val b = last[i]
        val delta = abs((a shr 16 and 255) - (b shr 16 and 255)) +
          abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))
        if (delta > 48) changed++
      }
      if (changed * 100 < pixels.size * 3) return false
    }
    previous = pixels.copyOf()
    return true
  }
}

internal object ScreenAssistant {
  @JvmStatic fun stop() = LiveScreenControlService.stopCurrent()
  fun stopForSettings(context: Context) = LiveScreenControlService.stop(context)

  fun startCamera(context: Context, microphone: Boolean = false) {
    if (!MeridianReaderGate.check(context)) return
    if (!LiveRecognitionActivity.isRecognitionLicensed(context)) {
      LiveRecognition.speak("Tính năng này yêu cầu bản quyền Meridian đang hoạt động.", true)
      return
    }
    stop()
    val intent = Intent(context, LiveRecognitionActivity::class.java)
      .putExtra(LiveRecognitionActivity.EXTRA_MODE, RecognitionMode.CAMERA_ASSISTANT.name)
      .putExtra(LiveRecognitionActivity.EXTRA_CAMERA_ASSISTANT_ONLY, true)
      .putExtra("assistant_mic", microphone)
    if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
      context.startActivity(intent)
    } catch (_: RuntimeException) {
      LiveRecognition.speak("Không mở được camera.", true)
    }
  }

  fun toggleOnline(context: Context) {
    val camera = LiveRecognition.assistantCamera()
    when {
      camera != null -> camera.stopAndFinish()
      LiveScreenControlService.isRunning() || LiveScreenControlService.hasPendingStart() ->
        LiveScreenControlService.stop(context)
      else -> {
        val prefs = SharedPreferencesUtils.getSharedPreferences(context)
        val microphone = LiveScreenControlSettings.isMicrophoneEnabled(prefs)
        if (LiveScreenControlSettings.isCameraEnabled(prefs)) {
          startCamera(context, microphone)
        } else {
          LiveScreenControlActivity.startSession(
            context,
            control = LiveScreenControlSettings.isControlEnabled(prefs),
            microphone = microphone,
          )
        }
      }
    }
  }
}
