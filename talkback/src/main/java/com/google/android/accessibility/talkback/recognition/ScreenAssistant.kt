package com.google.android.accessibility.talkback.recognition

import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.widget.CheckBox
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.screencapture.ScreenshotCapture
import com.google.android.libraries.accessibility.utils.screencapture.ScreenCaptureController.CaptureListener
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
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
  private var active: Session? = null
  private var consent: AlertDialog? = null

  private var nextToken = 0
  private var micToken = 0
  private var connectingMic = false
  private val micHandler = Handler(Looper.getMainLooper())
  var onMicChanged: ((Boolean) -> Unit)? = null
  val running: Boolean get() = active != null
  val micEnabled: Boolean get() = micToken != 0

  fun accepts(token: Int): Boolean = token != 0 && micToken == token && active != null

  fun changeMic(enabled: Boolean) {
    val session = active ?: return
    if (enabled == micEnabled) return
    session.suspendCapture()
    if (enabled) {
      connectingMic = true
      micToken = ++nextToken
      val pendingToken = micToken
      micHandler.postDelayed({ if (connectingMic) micUnavailable(pendingToken) }, 60000)
      onMicChanged?.invoke(true)
      try {
        session.service.startActivity(Intent(session.service, ScreenMicrophoneActivity::class.java)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("token", micToken))
      } catch (_: RuntimeException) { micUnavailable(micToken) }
    } else {
      releaseMic(session.service)
      session.connect(false)
    }
  }

  fun micReady(token: Int) {
    if (!accepts(token) || !connectingMic) return
    connectingMic = false
    micHandler.removeCallbacksAndMessages(null)
    active?.connect(true)
  }

  fun micUnavailable(token: Int) {
    if (!accepts(token)) return
    changeMic(false)
    LiveRecognition.speak("Micro đã tắt. Trợ lý vẫn mô tả màn hình.", false)
  }

  private fun releaseMic(context: Context) {
    val started = micEnabled
    micToken = 0
    micHandler.removeCallbacksAndMessages(null)
    connectingMic = false
    onMicChanged?.invoke(false)
    if (started) context.stopService(Intent(context, ScreenMicrophoneService::class.java))
  }

  @JvmStatic fun stop() {
    consent?.dismiss()
    consent = null
    val current = active ?: return
    active = null
    current.close()
    releaseMic(current.service)
  }

  fun stopForSettings(context: Context) {
    val running = active != null
    stop()
    if (running) Toast.makeText(context, "Đã dừng mô tả màn hình. Dùng lại lệnh để bắt đầu sau khi cài đặt.", Toast.LENGTH_LONG).show()
  }

  @JvmOverloads fun toggle(context: Context, withMicrophone: Boolean = false) {
    if (active != null || consent != null) {
      stop()
      LiveRecognition.speak("Đã dừng trợ lý mô tả màn hình", false)
      return
    }
    if (!MeridianReaderGate.check(context)) return
    val service = TalkBackService.getInstance()
    if (service == null || !TalkBackService.isServiceActive() || PauseController.isPaused()) {
      Toast.makeText(context, "Hãy bật trình đọc màn hình", Toast.LENGTH_SHORT).show()
      return
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
      LiveRecognition.speak("Mô tả màn hình trực tiếp cần Android 11 trở lên", false)
      return
    }
    val key = GeminiApiKey.effectiveKey(SharedPreferencesUtils.getSharedPreferences(service), BuildConfig.GEMINI_API_KEY)
    if (key.isBlank()) {
      LiveRecognition.speak("Chưa thiết lập khóa dịch vụ AI", false)
      return
    }
    val mic = CheckBox(android.view.ContextThemeWrapper(service, android.R.style.Theme_DeviceDefault_Dialog_Alert)).apply {
      text = "Bật micro cho trợ lý màn hình"
      isChecked = withMicrophone
      isSaveEnabled = false
    }
    val dialog = AlertDialog.Builder(service, android.R.style.Theme_DeviceDefault_Dialog_Alert)
      .setTitle("Trợ lý mô tả màn hình")
      .setMessage("Meridian gửi hình ảnh màn hình đến Google, kể cả khi chuyển ứng dụng. Chỉ gửi âm thanh khi bạn bật micro. Dùng lại lệnh này để dừng trước khi mở nội dung riêng tư.")
      .setView(mic)
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton("Bắt đầu") { _, _ ->
        if (TalkBackService.getInstance() === service && active == null && MeridianReaderGate.isEnabled(service)) {
          LiveRecognition.stopCameraAssistant()
          val session = Session(service, key)
          active = session
          session.start(mic.isChecked)
        }
      }.create()
    dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    dialog.setOnDismissListener { if (consent === dialog) consent = null }
    consent = dialog
    try {
      dialog.show()
    } catch (_: RuntimeException) {
      consent = null
      LiveRecognition.speak("Không mở được xác nhận mô tả màn hình", false)
    }
  }

  private class Session(val service: TalkBackService, val key: String) {
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var changes = SceneChanges()
    private var output: DescriptionOutput? = null
    private val announcements = RecognitionAnnouncements()
    private var client: FrameDescriber? = null
    private var epoch = 0
    private var lastAllowed = -500L
    private var capturing = false
    private var failures = 0
    private var started = 0L
    private var pending: Pair<String, Long>? = null
    private val tick = Runnable { poll() }

    fun start(withMicrophone: Boolean) {
      if (withMicrophone) changeMic(true) else connect(false)
      handler.postDelayed(tick, 800)
    }

    fun suspendCapture() {
      epoch++
      pending = null
      client?.close()
      client = null
      output = null
      capturing = false
      service.speechController?.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION)
    }

    fun connect(microphone: Boolean) {
      if (active !== this || !allowed()) { stop(); return }
      changes = SceneChanges()
      announcements.clear()
      val voice = DescriptionOutput(service, DescriptionTarget.SCREEN.load(SharedPreferencesUtils.getSharedPreferences(service)))
      output = voice
      val current = epoch
      val ready: () -> Unit = {
        if (active === this && current == epoch) {
          LiveRecognition.speak(if (microphone) "Đã bật micro cho trợ lý màn hình" else "Đã bật trợ lý mô tả màn hình", false)
        }
      }
      val result: (String) -> Unit = { text ->
        if (active === this && current == epoch && allowed() && text.isNotBlank() &&
            !text.trim().trimEnd('.', '!', '?').equals("NONE", true)) pending = text to SystemClock.elapsedRealtime()
      }
      client = if (microphone) {
        val token = micToken
        VisualConversation(service, key, screen = true, output = voice, microphone = true,
          allowed = {
            val now = SystemClock.elapsedRealtime()
            active === this && current == epoch && accepts(token) &&
              (now - lastAllowed < 150L || allowed().also { if (it) lastAllowed = now })
          },
          onReady = ready, onText = { if (!voice.settings.gemini) result(it) },
          onMicrophoneError = { micUnavailable(token) },
          onError = { message -> if (accepts(token)) fail(message) })
      } else {
        GeminiLiveSession(key, "vi-VN", onReady = ready, onResult = result,
          onFailure = { if (active === this && current == epoch) fail("Không thể tiếp tục mô tả màn hình") },
          screen = true, output = voice)
      }
    }

    private fun passwordFocused(type: Int): Boolean {
      val node = try { service.findFocus(type) } catch (_: RuntimeException) { return true }
      if (node == null) return false
      return try { node.isPassword } finally { node.recycle() }
    }

    private fun allowed(): Boolean =
      TalkBackService.getInstance() === service && TalkBackService.isServiceActive() &&
        !PauseController.isPaused() && MeridianReaderGate.isEnabled(service) &&
        service.getSystemService(PowerManager::class.java)?.isInteractive == true &&
        service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
        !passwordFocused(AccessibilityNodeInfo.FOCUS_INPUT) &&
        !passwordFocused(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)

    private fun poll() {
      if (active !== this) return
      if (!allowed()) { stop(); return }
      val now = SystemClock.elapsedRealtime()
      if (capturing && now - started > 8000L) {
        fail("Đã dừng vì không chụp được màn hình")
        return
      }
      handler.postDelayed(tick, 500)
      pending?.let { (text, time) ->
        if (now - time > 5000) pending = null
        else if (output?.playing != true && service.speechController?.isSpeaking != true) {
          pending = null
          if (micEnabled || announcements.shouldSpeak("screen", text, now)) output?.speak(text)
        }
      }
      if (capturing || now - started < 1000 || client?.canRequest() != true) return
      started = now
      capturing = true
      val captureEpoch = epoch
      try {
        ScreenshotCapture.takeScreenshot(service, object : CaptureListener {
          override fun onScreenCaptureFinished(bitmap: Bitmap?, isFormatSupported: Boolean) {
            handler.post {
              if (captureEpoch != epoch) { bitmap?.recycle(); return@post }
              if (active !== this@Session || !isFormatSupported || bitmap == null) {
                bitmap?.recycle()
                if (active === this@Session) captureFailed()
              } else if (!allowed()) {
                bitmap.recycle()
                stop()
              } else encode(bitmap)
            }
          }
        })
      } catch (_: RuntimeException) { captureFailed() }
    }

    private fun encode(bitmap: Bitmap) {
      val captureEpoch = epoch
      val filter = changes
      val continuous = micEnabled
      worker.execute {
        try {
          val size = maxOf(bitmap.width, bitmap.height)
          val image = if (size > 960) Bitmap.createScaledBitmap(bitmap,
            (bitmap.width * 960 / size).coerceAtLeast(1), (bitmap.height * 960 / size).coerceAtLeast(1), true) else bitmap
          val jpeg = try {
            if (!continuous && !filter.accept(image)) null else ByteArrayOutputStream().use {
              check(image.compress(Bitmap.CompressFormat.JPEG, 76, it))
              Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP)
            }
          } finally { if (image !== bitmap) image.recycle() }
          handler.post {
            if (active !== this || captureEpoch != epoch) return@post
            capturing = false
            failures = 0
            if (!allowed()) { stop(); return@post }
            if (jpeg != null) client?.describe(jpeg, setOf(RecognitionMode.SCENES), false)
          }
        } catch (_: RuntimeException) {
          handler.post { if (active === this && captureEpoch == epoch) captureFailed() }
        } finally { bitmap.recycle() }
      }
    }

    private fun captureFailed() {
      capturing = false
      if (++failures >= 3) fail("Đã dừng vì không đọc được màn hình")
    }

    private fun fail(message: String) {
      stop()
      LiveRecognition.speak(message, false)
    }

    fun close() {
      handler.removeCallbacks(tick)
      client?.close()
      worker.shutdown()
      service.speechController?.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION)
    }
  }
}
