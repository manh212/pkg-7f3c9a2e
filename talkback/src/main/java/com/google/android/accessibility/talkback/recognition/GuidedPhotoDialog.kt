package com.google.android.accessibility.talkback.recognition

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Rational
import android.util.Size
import android.view.KeyEvent
import android.view.Surface
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.TransformExperimental
import androidx.camera.view.transform.OutputTransform
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.soundthemes.OriginalFeatureSounds
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.imagecaption.OfflineModels
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.libraries.accessibility.utils.log.LogUtils
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2

@OptIn(markerClass = [TransformExperimental::class])
internal class GuidedPhotoDialog(
  private val activity: ComponentActivity,
  private val serviceReady: () -> Boolean = {
    MeridianReaderGate.isEnabled(activity) && TalkBackService.isServiceActive() && !PauseController.isPaused()
  },
  private val requestProvider: () -> ListenableFuture<ProcessCameraProvider> = {
    ProcessCameraProvider.getInstance(activity)
  },
  private val requestObjects: () -> Unit = { OfflineModels.request(activity, OfflineModels.Group.GUIDED_PHOTO) },
  private val onClosed: () -> Unit,
) {
  private val handler = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private val mainExecutor = ContextCompat.getMainExecutor(activity)
  private val processing = AtomicBoolean(false)
  private val controller = GuidedPhotoController()
  private val prefs = SharedPreferencesUtils.getSharedPreferences(activity)
  private var front = prefs.getBoolean(FRONT_CAMERA, false)
  private var flash = false
  @Volatile private var dismissed = false
  @Volatile private var finished = false
  @Volatile private var capturing = false
  @Volatile private var rollDegrees = 0f
  private var guidanceEnabled = false
  private var guidanceEpoch = 0
  private var focusReady = false
  private var focusKey: String? = null
  private var focusBox: PhotoBox? = null
  private var focusAttemptAt = Long.MIN_VALUE
  private var focusRequest = 0
  private var focusedSubject: PhotoSubject? = null
  @Volatile private var generation = 0
  private var dialog: AlertDialog? = null
  private var provider: ProcessCameraProvider? = null
  private var camera: Camera? = null
  private var binding = false
  private var cameraState: LiveData<CameraState>? = null
  private val cameraObserver = Observer<CameraState> { state ->
    if (!dismissed && !finished && state.error != null) fail(R.string.live_recognition_camera_error)
  }
  private var preview: Preview? = null
  private var analysis: ImageAnalysis? = null
  private var capture: ImageCapture? = null
  private var detector: GuidedPhotoDetector? = null
  private var output: GuidedPhotoOutput? = null
  private var lastSavedOutput: GuidedPhotoOutput? = null
  private var sensorManager: SensorManager? = null
  private val tiltListener = object : SensorEventListener {
    override fun onSensorChanged(event: SensorEvent) {
      val gx = event.values.getOrNull(0) ?: return
      val gy = event.values.getOrNull(1) ?: return
      val gz = event.values.getOrNull(2) ?: return
      // Ignore tilt when the phone is held nearly flat (e.g. shooting documents on a table).
      if (abs(gz) >= 7.5f) {
        rollDegrees = 0f
        return
      }
      val rotation = previewView.display?.rotation ?: Surface.ROTATION_0
      val (rx, ry) = when (rotation) {
        Surface.ROTATION_90 -> -gy to gx
        Surface.ROTATION_180 -> -gx to -gy
        Surface.ROTATION_270 -> gy to -gx
        else -> gx to gy
      }
      rollDegrees = Math.toDegrees(atan2(rx.toDouble(), ry.toDouble())).toFloat()
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
  }
  private lateinit var previewView: PreviewView
  private lateinit var status: TextView
  private lateinit var flashButton: CheckBox
  private lateinit var cameraButton: Button
  private lateinit var againButton: Button
  private lateinit var deleteButton: Button
  private lateinit var captureButton: Button
  private lateinit var modelButton: Button
  private lateinit var modelStatus: TextView

  private val modelObserver = Observer<Map<OfflineModels.Group, OfflineModels.Status>> {
    if (!dismissed) updateModelStatus()
  }

  private fun updateModelStatus() {
    val ready = OfflineModels.isReady(activity, OfflineModels.Group.GUIDED_PHOTO)
    val state = OfflineModels.state(OfflineModels.Group.GUIDED_PHOTO)
    when {
      ready -> modelStatus.setText(R.string.guided_photo_objects_ready)
      state.failed -> modelStatus.setText(R.string.guided_photo_objects_failed)
      state.progress != null -> modelStatus.setText(R.string.guided_photo_objects_downloading)
      else -> modelStatus.text = "Đang chuẩn bị dữ liệu nhận dạng."
    }
    modelButton.visibility = if (!ready && state.failed) View.VISIBLE else View.GONE
  }

  private val activeCheck = object : Runnable {
    override fun run() {
      if (dismissed) return
      if (!allowed()) {
        status.setText(R.string.guided_photo_paused)
        dismiss()
        return
      }
      if (!finished && camera == null && !binding) bindCamera()
      handler.postDelayed(this, 250L)
    }
  }

  fun show() {
    val density = activity.resources.displayMetrics.density
    val column = LinearLayout(activity).apply {
      orientation = LinearLayout.VERTICAL
      val pad = (16 * density).toInt()
      setPadding(pad, pad, pad, pad)
    }
    column.addView(TextView(activity).apply { setText(R.string.guided_photo_instructions); textSize = 18f })
    previewView = PreviewView(activity).apply {
      implementationMode = PreviewView.ImplementationMode.COMPATIBLE
      scaleType = PreviewView.ScaleType.FIT_CENTER
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    column.addView(previewView, LinearLayout.LayoutParams(-1, (220 * density).toInt()))
    status = TextView(activity).apply {
      setText(R.string.guided_photo_search)
      textSize = 20f
      accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
    }
    column.addView(status)
    fun button(label: Int, action: () -> Unit): Button = Button(activity).apply {
      setText(label)
      minHeight = (48 * density).toInt()
      setOnClickListener { action() }
      column.addView(this)
    }
    button(R.string.guided_photo_listen) { beginSpeech(R.string.guided_photo_instructions) }
    cameraButton = button(if (front) R.string.guided_photo_back else R.string.guided_photo_front) { switchCamera() }
    flashButton = CheckBox(activity).apply {
      setText(R.string.live_recognition_flash)
      minHeight = (48 * density).toInt()
      setOnCheckedChangeListener { _, checked ->
        flash = checked
        resetGuidance()
        applyFlash()
      }
    }
    column.addView(flashButton)
    captureButton = button(R.string.guided_photo_now) { takePhoto() }.apply { isEnabled = false }
    modelStatus = TextView(activity).apply { textSize = 16f }
    column.addView(modelStatus)
    modelButton = button(R.string.guided_photo_objects_retry) {
      requestObjects()
      updateModelStatus()
    }
    againButton = button(R.string.guided_photo_again) { restart() }.apply { isEnabled = false }
    deleteButton = button(R.string.guided_photo_delete_last) { deleteLastPhoto() }.apply {
      isEnabled = false
      visibility = View.GONE
    }
    dialog = AlertDialog.Builder(activity)
      .setTitle(R.string.guided_photo_title)
      .setView(ScrollView(activity).apply { addView(column) })
      .setNegativeButton(R.string.live_recognition_close, null)
      .setOnDismissListener { cleanup() }
      .create().also { dlg ->
        dlg.setOnKeyListener { _, keyCode, event ->
          if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            !finished && !capturing && capture != null) {
            takePhoto()
            true
          } else {
            false
          }
        }
        dlg.show()
      }
    registerTiltSensor()
    handler.post(activeCheck)
    if (!prefs.getBoolean(PREF_INTRO_SPOKEN, false)) {
      prefs.edit().putBoolean(PREF_INTRO_SPOKEN, true).apply()
      beginSpeech(R.string.guided_photo_instructions)
    } else {
      beginSpeech(if (front) R.string.guided_photo_front_active else R.string.guided_photo_back_active)
    }
    OfflineModels.status.observe(activity, modelObserver)
    updateModelStatus()
    requestObjects()
    bindCamera()
  }

  fun dismiss() {
    if (dialog?.isShowing == true) dialog?.dismiss() else cleanup()
  }

  private fun registerTiltSensor() {
    val manager = activity.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
    val sensor = manager.getDefaultSensor(Sensor.TYPE_GRAVITY)
      ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
      ?: return
    sensorManager = manager
    manager.registerListener(tiltListener, sensor, SensorManager.SENSOR_DELAY_UI)
  }

  private fun unregisterTiltSensor() {
    sensorManager?.unregisterListener(tiltListener)
    sensorManager = null
    rollDegrees = 0f
  }

  private fun allowed(): Boolean = !dismissed && !activity.isFinishing &&
    activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
    serviceReady() &&
    activity.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true

  private fun beginSpeech(resource: Int) {
    resetGuidance()
    guidanceEnabled = false
    val token = guidanceEpoch
    message(activity.getString(resource)) {
      if (!dismissed && guidanceEpoch == token) guidanceEnabled = true
    }
  }

  private fun resetGuidance() {
    guidanceEpoch++
    guidanceEnabled = true
    controller.reset()
    focusReady = false
    focusKey = null
    focusBox = null
    focusedSubject = null
    focusRequest++
    TalkBackService.getInstance()?.speechController
      ?.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION)
  }

  private fun restart() {
    if (!allowed() || capturing) return
    finished = false
    lastSavedOutput = null
    againButton.isEnabled = false
    deleteButton.isEnabled = false
    deleteButton.visibility = View.GONE
    resetGuidance()
    guidanceEnabled = true
    captureButton.isEnabled = capture != null
    flashButton.isEnabled = camera?.cameraInfo?.hasFlashUnit() == true
    bindCamera()
    requestObjects()
  }

  private fun deleteLastPhoto() {
    val target = lastSavedOutput ?: return
    val deleted = target.deleteSaved()
    if (deleted) {
      lastSavedOutput = null
      deleteButton.isEnabled = false
      deleteButton.visibility = View.GONE
      sound(OriginalFeatureSounds.PhotoCue.DELETED)
      haptic(R.array.guided_photo_saved_pattern)
      message(activity.getString(R.string.guided_photo_deleted))
    } else {
      sound(OriginalFeatureSounds.PhotoCue.ERROR)
      haptic(R.array.guided_photo_error_pattern)
      message(activity.getString(R.string.guided_photo_delete_failed))
    }
  }

  private fun switchCamera() {
    if (!allowed() || capturing) return
    val next = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
    try {
      if (provider?.hasCamera(next) == false) {
        message(activity.getString(R.string.guided_photo_camera_missing))
        return
      }
    } catch (_: Exception) {
      message(activity.getString(R.string.guided_photo_camera_missing))
      return
    }
    front = !front
    prefs.edit().putBoolean(FRONT_CAMERA, front).apply()
    cameraButton.setText(if (front) R.string.guided_photo_back else R.string.guided_photo_front)
    flash = false
    flashButton.isChecked = false
    finished = false
    lastSavedOutput = null
    againButton.isEnabled = false
    deleteButton.isEnabled = false
    deleteButton.visibility = View.GONE
    unbindCamera()
    resetGuidance()
    guidanceEnabled = false
    val token = guidanceEpoch
    message(activity.getString(if (front) R.string.guided_photo_front_active else R.string.guided_photo_back_active)) {
      if (!dismissed && guidanceEpoch == token) guidanceEnabled = true
    }
    bindCamera()
  }

  private fun bindCamera() {
    if (!allowed() || finished || camera != null || binding) return
    binding = true
    val token = ++generation
    val future = try {
      requestProvider()
    } catch (error: RuntimeException) {
      LogUtils.w(TAG, "Camera provider failed (%s)", error.javaClass.simpleName)
      fail(R.string.live_recognition_camera_error)
      return
    } catch (error: LinkageError) {
      LogUtils.w(TAG, "Camera provider library unavailable (%s)", error.javaClass.simpleName)
      fail(R.string.live_recognition_camera_error)
      return
    }
    future.addListener({
      if (!allowed() || token != generation || finished) {
        if (token == generation) binding = false
        return@addListener
      }
      binding = false
      try {
        val p = future.get()
        provider = p
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (!p.hasCamera(selector)) {
          fail(R.string.guided_photo_camera_missing)
          return@addListener
        }
        val rotation = previewView.display?.rotation ?: 0
        val pv = Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3)
          .setTargetRotation(rotation).build()
        pv.setSurfaceProvider(previewView.surfaceProvider)
        val photo = ImageCapture.Builder()
          .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
          .setTargetAspectRatio(AspectRatio.RATIO_4_3)
          .setTargetRotation(rotation)
          .build()
        val frames = ImageAnalysis.Builder()
          .setResolutionSelector(ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy(Size(1280, 960),
              ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
          .setTargetRotation(rotation)
          .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
          .build()
        var lastFrame = Long.MIN_VALUE
        frames.setAnalyzer(worker) { image ->
          val now = SystemClock.elapsedRealtime()
          if (dismissed || token != generation || finished || capturing ||
              (lastFrame != Long.MIN_VALUE && now - lastFrame < 200L) ||
              !processing.compareAndSet(false, true)) {
            image.close()
            return@setAnalyzer
          }
          lastFrame = now
          val input = try { GuidedPhotoImage.read(image) }
            catch (_: RuntimeException) { null }
            finally { image.close() }
          if (input == null) {
            processing.set(false)
            return@setAnalyzer
          }
          try {
            val engine = detector ?: GuidedPhotoDetector(activity.applicationContext).also { detector = it }
            val result = engine.analyze(input.bitmap)
            handler.post {
              if (allowed() && token == generation && !finished && !capturing && guidanceEnabled) {
                try {
                  val received = SystemClock.elapsedRealtime()
                  process(result.copy(ageMs = received - now, rollDegrees = rollDegrees), received, input.transform)
                } catch (error: RuntimeException) {
                  LogUtils.w(TAG, "Camera guidance failed (%s)", error.javaClass.simpleName)
                  fail(R.string.live_recognition_camera_error)
                }
              }
            }
          } catch (error: Exception) {
            LogUtils.w(TAG, "Subject detection failed (%s)", error.javaClass.simpleName)
            handler.post {
              if (!dismissed && !finished && !capturing && token == generation) {
                fail(R.string.guided_photo_detector_error)
              }
            }
          } catch (error: LinkageError) {
            LogUtils.w(TAG, "Subject detection library unavailable (%s)", error.javaClass.simpleName)
            handler.post {
              if (!dismissed && !finished && !capturing && token == generation) {
                fail(R.string.guided_photo_detector_error)
              }
            }
          } finally {
            input.bitmap.recycle()
            processing.set(false)
          }
        }
        preview = pv
        analysis = frames
        capture = photo
        val portrait = activity.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        val ratio = if (portrait) Rational(3, 4) else Rational(4, 3)
        val group = UseCaseGroup.Builder().setViewPort(ViewPort.Builder(ratio, rotation)
          .setScaleType(ViewPort.FIT).build())
          .addUseCase(pv).addUseCase(frames).addUseCase(photo).build()
        camera = p.bindToLifecycle(activity, selector, group)
        cameraState = camera?.cameraInfo?.cameraState
        cameraState?.observe(activity, cameraObserver)
        if (finished || camera == null) return@addListener
        captureButton.isEnabled = true
        flashButton.isEnabled = camera?.cameraInfo?.hasFlashUnit() == true
        applyFlash()
        sound(OriginalFeatureSounds.PhotoCue.READY)
      } catch (error: Exception) {
        LogUtils.w(TAG, "Guided camera failed (%s)", error.javaClass.simpleName)
        fail(R.string.live_recognition_camera_error)
      } catch (error: LinkageError) {
        LogUtils.w(TAG, "Guided camera library unavailable (%s)", error.javaClass.simpleName)
        fail(R.string.live_recognition_camera_error)
      }
    }, mainExecutor)
  }

  private fun process(frame: PhotoObservation, now: Long, transform: OutputTransform) {
    val subject = GuidedPhotoController.select(frame.subjects, focusedSubject)
    focusedSubject = subject
    updateFocus(subject, frame, transform, now)
    var cancelled = false
    var cancellationSpoken = false
    for (signal in controller.observe(frame.copy(focusReady = focusReady), now, front)) {
      when (signal) {
        is GuidedPhotoController.Signal.Say -> {
          when (signal.message) {
            R.string.guided_photo_found, R.string.guided_photo_found_faces -> {
              sound(OriginalFeatureSounds.PhotoCue.FOUND)
              haptic(R.array.guided_photo_found_pattern)
            }
            R.string.guided_photo_three -> {
              sound(OriginalFeatureSounds.PhotoCue.COUNT_THREE)
              haptic(R.array.guided_photo_count_pattern)
            }
            R.string.guided_photo_two -> {
              sound(OriginalFeatureSounds.PhotoCue.COUNT_TWO)
              haptic(R.array.guided_photo_count_pattern)
            }
            R.string.guided_photo_one -> {
              sound(OriginalFeatureSounds.PhotoCue.COUNT_ONE)
              haptic(R.array.guided_photo_count_pattern)
            }
          }
          var text = when {
            signal.number != null -> activity.getString(signal.message, signal.number)
            signal.argument != null -> activity.getString(signal.message, signal.argument)
            else -> activity.getString(signal.message)
          }
          if (cancelled) {
            text = activity.getString(R.string.guided_photo_cancelled) + " " + text
            cancellationSpoken = true
          }
          val token = generation
          message(text, started = {
            if (!dismissed && generation == token) controller.started(signal.ticket, SystemClock.elapsedRealtime())
          }) { completed ->
            if (!dismissed && generation == token) controller.spoken(signal.ticket, completed)
          }
        }
        is GuidedPhotoController.Signal.Zone -> {
          when (signal.zone) {
            AlignmentZone.OUTER -> {
              sound(OriginalFeatureSounds.PhotoCue.OUTER)
              haptic(R.array.guided_photo_zone_outer_pattern)
            }
            AlignmentZone.NEAR -> {
              sound(OriginalFeatureSounds.PhotoCue.NEAR)
              haptic(R.array.guided_photo_zone_near_pattern)
            }
            AlignmentZone.LOCKED -> {
              sound(OriginalFeatureSounds.PhotoCue.LOCKED)
              haptic(R.array.guided_photo_zone_locked_pattern)
            }
            AlignmentZone.NONE -> Unit
          }
        }
        is GuidedPhotoController.Signal.Guide -> {
          val prefix = if (cancelled) activity.getString(R.string.guided_photo_cancelled) + " " else ""
          message(prefix + activity.getString(signal.guidance.message))
          cancellationSpoken = cancelled
        }
        GuidedPhotoController.Signal.CancelSpeech -> stopSpeech()
        GuidedPhotoController.Signal.CancelCountdown -> {
          stopSpeech()
          cancelled = true
          sound(OriginalFeatureSounds.PhotoCue.CANCELLED)
          haptic(R.array.guided_photo_cancel_pattern)
          status.setText(R.string.guided_photo_cancelled)
        }
        GuidedPhotoController.Signal.Capture -> takePhoto()
      }
    }
    if (cancelled && !cancellationSpoken) message(activity.getString(R.string.guided_photo_cancelled))
  }

  private fun updateFocus(subject: PhotoSubject?, frame: PhotoObservation, source: OutputTransform, now: Long) {
    if (subject == null) {
      focusReady = false
      focusKey = null
      return
    }
    val box = subject.focusBox
    val changed = focusKey != subject.key || focusBox?.let { !it.stableAgainst(box) } != false
    if (!changed && (focusReady || now - focusAttemptAt < 2_500L)) return
    val bound = camera ?: return
    val target = previewView.outputTransform ?: return
    focusReady = false
    focusKey = subject.key
    focusBox = box
    focusAttemptAt = now
    val request = ++focusRequest
    val coordinates = GuidedPhotoImage.focusPoint(box, frame.imageWidth, frame.imageHeight, source, target)
    val point = previewView.meteringPointFactory.createPoint(coordinates[0], coordinates[1])
    val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
      .setAutoCancelDuration(5, TimeUnit.SECONDS).build()
    val autofocus = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF).build()
    if (!bound.cameraInfo.isFocusMeteringSupported(autofocus)) {
      focusReady = true
      return
    }
    val token = generation
    val focus = try { bound.cameraControl.startFocusAndMetering(action) }
      catch (_: RuntimeException) { return }
    focus.addListener({
      if (!dismissed && token == generation && request == focusRequest) {
        focusReady = runCatching { focus.get().isFocusSuccessful }.getOrDefault(false)
      }
    }, mainExecutor)
  }

  private fun takePhoto() {
    val shutter = capture ?: return
    if (!allowed() || finished || capturing) return
    capturing = true
    stopSpeech()
    status.setText(R.string.guided_photo_capturing)
    captureButton.isEnabled = false
    cameraButton.isEnabled = false
    flashButton.isEnabled = false
    val token = generation
    val destination = try { GuidedPhotoOutput.prepare(activity) }
      catch (_: Exception) { captureFailed(); return }
    output = destination
    sound(OriginalFeatureSounds.PhotoCue.SHUTTER)
    haptic(R.array.guided_photo_capture_pattern)
    try {
      shutter.takePicture(destination.options(front), mainExecutor, object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(results: ImageCapture.OutputFileResults) {
          if (!allowed() || generation != token) {
            destination.discard()
            return
          }
          try {
            destination.complete()
            RecognitionTaskBridge.publish(activity, RecognitionMode.GUIDED_PHOTO, activity.getString(R.string.guided_photo_saved), destination.uri?.toString() ?: destination.file?.absolutePath)
            lastSavedOutput = destination
            output = null
            capturing = false
            finished = true
            cameraButton.isEnabled = true
            againButton.isEnabled = true
            deleteButton.visibility = View.VISIBLE
            deleteButton.isEnabled = true
            sound(OriginalFeatureSounds.PhotoCue.SAVED)
            haptic(R.array.guided_photo_saved_pattern)
            message(activity.getString(R.string.guided_photo_saved))
          } catch (_: Exception) {
            destination.discard()
            captureFailed()
          }
        }
        override fun onError(error: ImageCaptureException) {
          destination.discard()
          if (!dismissed && token == generation) captureFailed()
        }
      })
    } catch (_: RuntimeException) {
      destination.discard()
      captureFailed()
    }
  }

  private fun captureFailed() {
    output?.discard()
    output = null
    capturing = false
    finished = true
    cameraButton.isEnabled = true
    againButton.isEnabled = true
    sound(OriginalFeatureSounds.PhotoCue.ERROR)
    haptic(R.array.guided_photo_error_pattern)
    message(activity.getString(R.string.guided_photo_save_failed))
  }

  private fun applyFlash() {
    camera?.cameraControl?.enableTorch(flash && camera?.cameraInfo?.hasFlashUnit() == true)
  }

  /** Plays auditory cue strictly through Meridian's global FeedbackController settings. */
  private fun sound(cue: OriginalFeatureSounds.PhotoCue) {
    TalkBackService.getInstance()?.feedbackController?.playAuditoryWithOriginalDefault(
      cue.eventResId, cue.originalResId, cue.rate, 1.0f, false, Performance.EVENT_ID_UNTRACKED)
  }

  /** Plays haptic cue strictly through Meridian's global FeedbackController settings. */
  private fun haptic(pattern: Int) {
    TalkBackService.getInstance()?.feedbackController?.playHaptic(pattern, Performance.EVENT_ID_UNTRACKED)
  }

  private fun message(text: String, started: (() -> Unit)? = null, completed: ((Boolean) -> Unit)? = null) {
    if (dismissed) return
    status.text = text
    val speech = TalkBackService.getInstance()?.speechController ?: return
    speech.speak(text, Performance.EVENT_ID_UNTRACKED, SpeechController.SpeakOptions.create()
      .setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)
      .setUtteranceGroup(SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION)
      .setQueueMode(SpeechController.QUEUE_MODE_QUEUE)
      .setStartingAction(SpeechController.UtteranceStartRunnable {
        handler.post { if (!dismissed) started?.invoke() }
      })
      .setCompletedAction(SpeechController.UtteranceCompleteRunnable { result ->
        handler.post { if (!dismissed) completed?.invoke(result == SpeechController.STATUS_SPOKEN) }
      }))
  }

  private fun stopSpeech() {
    TalkBackService.getInstance()?.speechController
      ?.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION)
  }

  private fun fail(resource: Int) {
    finished = true
    capturing = false
    unbindCamera()
    stopSpeech()
    captureButton.isEnabled = false
    cameraButton.isEnabled = true
    againButton.isEnabled = true
    output?.discard()
    output = null
    sound(OriginalFeatureSounds.PhotoCue.ERROR)
    haptic(R.array.guided_photo_error_pattern)
    message(activity.getString(resource))
  }

  private fun unbindCamera() {
    generation++
    binding = false
    focusRequest++
    cameraState?.removeObserver(cameraObserver)
    cameraState = null
    analysis?.clearAnalyzer()
    camera?.cameraControl?.enableTorch(false)
    val cases = listOfNotNull(preview, analysis, capture).toTypedArray()
    if (cases.isNotEmpty()) provider?.unbind(*cases)
    preview = null
    analysis = null
    capture = null
    camera = null
  }

  private fun cleanup() {
    if (dismissed) return
    dismissed = true
    unregisterTiltSensor()
    OfflineModels.status.removeObserver(modelObserver)
    handler.removeCallbacks(activeCheck)
    controller.reset()
    stopSpeech()
    unbindCamera()
    output?.discard()
    output = null
    lastSavedOutput = null
    worker.execute {
      try {
        detector?.close()
      } catch (error: Exception) {
        LogUtils.w(TAG, "Detector cleanup failed (%s)", error.javaClass.simpleName)
      } catch (error: LinkageError) {
        LogUtils.w(TAG, "Detector cleanup library unavailable (%s)", error.javaClass.simpleName)
      } finally {
        detector = null
      }
    }
    worker.shutdown()
    onClosed()
  }

  companion object {
    private const val TAG = "GuidedPhoto"
    private const val FRONT_CAMERA = "pref_guided_photo_front_camera"
    private const val PREF_INTRO_SPOKEN = "pref_guided_photo_intro_spoken"
  }
}
