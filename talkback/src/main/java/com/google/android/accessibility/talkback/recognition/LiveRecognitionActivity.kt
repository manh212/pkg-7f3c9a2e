/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.recognition

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.LiveData
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlSettings
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.accessibility.talkback.actor.gemini.AiService
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.imagecaption.OfflineModels
import com.google.android.accessibility.talkback.imagecaption.TesseractOcr
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.monitor.RecentUserInput
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.libraries.accessibility.utils.log.LogUtils
import org.opencv.core.Point
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** The Live recognition screen. The camera runs only while this screen is in the foreground. */
class LiveRecognitionActivity : ComponentActivity() {
  private val enabled = mutableSetOf<RecognitionMode>()
  private val switches = mutableMapOf<RecognitionMode, CheckBox>()
  private val handler = Handler(Looper.getMainLooper())
  private val loadingFeedback = LiveRecognitionLoadingFeedback(
    handler,
    onSound = {
      if (resumed && enabled.isNotEmpty() && TalkBackService.isServiceActive() && !PauseController.isPaused()) {
        TalkBackService.getInstance()?.feedbackController?.playAuditoryWithoutHaptic(
          R.raw.loading, Performance.EVENT_ID_UNTRACKED)
      }
    },
    onVibration = {
      if (resumed && enabled.isNotEmpty() && TalkBackService.isServiceActive() && !PauseController.isPaused()) {
        TalkBackService.getInstance()?.feedbackController?.playHaptic(
          R.array.loading_pattern, Performance.EVENT_ID_UNTRACKED)
      }
    },
  )
  private val worker = Executors.newSingleThreadExecutor()
  private val processing = AtomicBoolean(false)
  private val documentTextTracker = CameraTextTracker()
  private val waitingModels = mutableSetOf<OfflineModels.Group>()
  private var modelProgressBucket = 0
  private var lastDocumentErrorAt = -30_000L
  private var aiReconnectAttempts = 0
  private var qrOcrRequested = false
  private var qrOcrFailed = false
  private var cachedColorEngine: LiveColorPlugin? = null
  private val colorEngine: LiveColorPlugin?
    get() = cachedColorEngine ?: FeaturePlugins.newEngine(
      this, FeaturePlugins.COLOR, FeaturePlugins.COLOR_CLASS, LiveColorPlugin::class.java
    )?.also { cachedColorEngine = it }

  private var cachedDocumentLabelEngine: DocumentLabelPlugin? = null
  private val documentLabelEngine: DocumentLabelPlugin?
    get() = cachedDocumentLabelEngine ?: FeaturePlugins.newEngine(
      this, FeaturePlugins.DOCUMENT_LABEL, FeaturePlugins.DOCUMENT_LABEL_CLASS, DocumentLabelPlugin::class.java
    )?.also { cachedDocumentLabelEngine = it }
  private val qrRecognizer by lazy { QrBarcodeRecognizer(applicationContext) }
  private val qrTracker = QrBarcodeTracker()
  private val colorTracker = ColorTracker()
  private val documentTracker = DocumentAlignmentTracker()
  private val announcements = RecognitionAnnouncements()
  private var activeTextDialog: LiveTextRecognitionDialog? = null
  private var activeLotteryDialog: LiveLotteryDialog? = null
  private var activeCurrencyDialog: LiveCurrencyDialog? = null
  private var activePointDialog: LivePointAndSpeakDialog? = null
  private var activeLightDialog: LiveLightDialog? = null
  private var activeObjectDialog: LiveFindObjectDialog? = null
  private var activePhotoDialog: GuidedPhotoDialog? = null
  private var pendingPhotoStorage = false
  private val pendingResults = linkedMapOf<String, Pair<String, Long>>()
  private val prefs by lazy { SharedPreferencesUtils.getSharedPreferences(this) }
  // Read by the camera thread, to encode a frame only when it can be described.
  @Volatile private var describer: FrameDescriber? = null
  private var cameraProvider: ProcessCameraProvider? = null
  private var boundCamera: Camera? = null
  private var analysis: ImageAnalysis? = null
  private var preview: Preview? = null
  private var cameraState: LiveData<CameraState>? = null
  private lateinit var previewView: PreviewView
  private lateinit var status: TextView
  private lateinit var flashSwitch: CheckBox
  private var flashOn = false
  private var pendingFlashPermission = false
  private var flashAfterResume = false
  private var resumed = false
  private var dialogOpen = false
  private var descriptionDialog: AlertDialog? = null
  private var descriptionOutput: DescriptionOutput? = null
  private var cameraMic: CheckBox? = null
  private var micPermissionPending = false
  private var resumeCameraAfterPermission = false
  private var armOnResume = false
  private var micDialog: AlertDialog? = null
  private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (!micPermissionPending) return@registerForActivityResult
    micPermissionPending = false
    val restart = resumeCameraAfterPermission
    resumeCameraAfterPermission = false
    if (!granted) report("Chưa cấp quyền micro. Trợ lý vẫn có thể mô tả hình ảnh.")
    if (resumed) {
      changeCameraMic(granted)
      if (restart && RecognitionMode.CAMERA_ASSISTANT !in enabled) toggle(RecognitionMode.CAMERA_ASSISTANT)
    } else {
      armOnResume = granted
      if (restart) initialMode = RecognitionMode.CAMERA_ASSISTANT
    }
  }
  private var pendingPermission: RecognitionMode? = null
  private var initialMode: RecognitionMode? = null
  private var cameraAssistantOnly = false
  private var stopWatching: Runnable? = null
  private var savedTickets: Button? = null

  private fun beginRecognition(): Boolean {
    if (!MeridianReaderGate.check(this)) {
      RecognitionTaskBridge.failed(this, "Nhận dạng cần trình đọc màn hình Meridian.")
      updateSwitches()
      updateFlashSwitch()
      return false
    }
    if (!isRecognitionLicensed(this)) {
      val msg = "Nhận dạng trực tiếp yêu cầu bản quyền Meridian đang hoạt động."
      RecognitionTaskBridge.failed(this, msg)
      report(msg)
      updateSwitches()
      updateFlashSwitch()
      return false
    }
    if (stopWatching == null) {
      stopWatching = MeridianReaderGate.watch(this) {
        if (!isDestroyed && !isFinishing) {
          micPermissionPending = false
          resumeCameraAfterPermission = false
          armOnResume = false
          pendingPermission = null
          pendingPhotoStorage = false
          pendingFlashPermission = false
          initialMode = null
          flashAfterResume = false
          flashOn = false
          updateFlashSwitch()
          boundCamera?.cameraControl?.enableTorch(false)
          dismissAllDialogs()
          stopRecognition()
          status.text = "Nhận dạng đã dừng vì trình đọc màn hình Meridian đang tắt."
          refreshSavedTickets()
        }
        stopWatching?.run()
        stopWatching = null
      }
    }
    return true
  }

  private fun refreshSavedTickets() {
    val button = savedTickets ?: return
    val count = LotteryTicketStore.list(this).size
    button.visibility = if (count > 0) android.view.View.VISIBLE else android.view.View.GONE
    button.text = getString(R.string.live_recognition_lottery_saved_list, count)
  }

  @Volatile private var generation = 0
  private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    val mode = pendingPermission
    val flashRequested = pendingFlashPermission
    pendingPermission = null
    pendingFlashPermission = false
    if (!granted) armOnResume = false
    if (granted && mode != null) {
      if (resumed && armOnResume) {
        cameraMic?.isChecked = true
        armOnResume = false
      }
      if (flashRequested) {
        flashOn = true
        updateFlashSwitch()
      }
      if (resumed) toggle(mode) else initialMode = mode
    } else if (granted && flashRequested) {
      if (resumed) toggleFlash() else flashAfterResume = true
    } else if (!granted) {
      report(R.string.live_recognition_camera_permission)
    }
  }

  private val photoStoragePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (!pendingPhotoStorage) return@registerForActivityResult
    pendingPhotoStorage = false
    if (granted) {
      if (resumed) toggle(RecognitionMode.GUIDED_PHOTO) else initialMode = RecognitionMode.GUIDED_PHOTO
    } else report(R.string.guided_photo_storage_permission)
  }

  /** While a mode is on: speaks a result that waited for speech or navigation to end. */
  private val runningCheck = object : Runnable {
    override fun run() {
      if (!resumed || enabled.isEmpty()) return
      if (!MeridianReaderGate.isEnabled(this@LiveRecognitionActivity) || !TalkBackService.isServiceActive() || PauseController.isPaused()) {
        stopRecognition()
        return
      }
      speakPendingResult()
      handler.postDelayed(this, CHECK_INTERVAL_MS)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val requestedMode = parseMode(intent)
    cameraAssistantOnly =
      intent.getBooleanExtra(EXTRA_CAMERA_ASSISTANT_ONLY, false) ||
        requestedMode == RecognitionMode.CAMERA_ASSISTANT
    title = getString(
      if (cameraAssistantOnly) R.string.assistant_online else R.string.live_recognition_title
    )
    initialMode = if (savedInstanceState == null) requestedMode else null
    if (cameraAssistantOnly && savedInstanceState == null) {
      armOnResume = intent.getBooleanExtra("assistant_mic", false) &&
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val density = resources.displayMetrics.density
    val column = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      val pad = (16 * density).toInt()
      setPadding(pad, pad, pad, pad)
    }
    if (!cameraAssistantOnly) {
      column.addView(TextView(this).apply {
        text = getString(R.string.live_recognition_instructions)
        textSize = 18f
      })
    }
    previewView = PreviewView(this).apply {
      implementationMode = PreviewView.ImplementationMode.COMPATIBLE
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    column.addView(previewView, LinearLayout.LayoutParams(-1, (180 * density).toInt()))
    status = TextView(this).apply {
      text = getString(R.string.live_recognition_camera_off)
      textSize = 18f
    }
    val statusContainer = ScrollView(this).apply { addView(status) }
    column.addView(statusContainer, LinearLayout.LayoutParams(-1, (96 * density).toInt()))
    flashSwitch = CheckBox(this).apply {
      isSaveEnabled = false
      text = getString(R.string.live_recognition_flash)
      textSize = 20f
      minHeight = (48 * density).toInt()
      setOnClickListener { toggleFlash() }
    }
    if (!cameraAssistantOnly) column.addView(flashSwitch)
    updateFlashSwitch()
    val displayedModes =
      if (cameraAssistantOnly) listOf(RecognitionMode.CAMERA_ASSISTANT)
      else RecognitionMode.entries.filter { it != RecognitionMode.CAMERA_ASSISTANT }
    displayedModes.forEach { mode ->
      if (mode in DIALOG_MODES) {
        val actionButton = Button(this).apply {
          text = getString(mode.label)
          textSize = 20f
          minHeight = (48 * density).toInt()
          setOnClickListener { toggle(mode) }
        }
        column.addView(actionButton)
        return@forEach
      }
      val button = CheckBox(this).apply {
        if (cameraAssistantOnly) {
          isSaveEnabled = false
          minHeight = (48 * density).toInt()
        }
        text = getString(mode.label)
        textSize = 20f
        setOnClickListener { toggle(mode) }
      }
      switches[mode] = button
      if (mode != RecognitionMode.CAMERA_ASSISTANT) column.addView(button)
      if (mode == RecognitionMode.CAMERA_ASSISTANT) {
        column.addView(Button(this).apply {
          isAllCaps = false
          text = "Dừng trợ lý"
          minHeight = (48 * density).toInt()
          setOnClickListener { stopAndFinish() }
        })
        val microphone = CheckBox(this).apply {
          text = "Micro"
          textSize = 20f
          minHeight = (48 * density).toInt()
          isSaveEnabled = false
          setOnClickListener {
            if (isChecked) {
              isChecked = false
              askCameraMic()
            } else changeCameraMic(false)
          }
        }
        cameraMic = microphone
        column.addView(microphone)
        column.addView(button)
        column.addView(Button(this).apply {
          isAllCaps = false
          text = "Cài đặt trợ lý"
          textSize = 20f
          minHeight = (48 * density).toInt()
          setOnClickListener { openDescriptionSettings() }
        })
      }
    }
    if (!cameraAssistantOnly) {
      savedTickets = Button(this).apply {
        setOnClickListener { showSavedLotteryTickets(this@LiveRecognitionActivity, ::refreshSavedTickets) }
        column.addView(this)
      }
      refreshSavedTickets()
    }
    setContentView(ScrollView(this).apply { addView(column); fitsSystemWindows = true })
    OfflineModels.status.observe(this) { states ->
      if (resumed && waitingModels.isNotEmpty()) {
        val finished = waitingModels.filter { group ->
          states[group]?.progress == null &&
            (OfflineModels.isReady(this, group) || states[group]?.failed == true)
        }
        if (finished.isNotEmpty()) {
          val failed = finished.filter { states[it]?.failed == true }.toSet()
          if (OfflineModels.Group.QR_IDENTITY in failed && qrOcrRequested) qrOcrFailed = true
          enabled.removeAll { modelGroup(it) in failed }
          waitingModels.removeAll(finished.toSet())
          reconcile()
          if (failed.isNotEmpty()) report(R.string.live_recognition_model_download_failed)
          else if (waitingModels.isEmpty()) {
            speak(getString(R.string.live_recognition_model_download_ready), false)
          }
        } else showModelProgress()
      }
    }
  }

  private var switchingAssistantTask = false

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    val mode = parseMode(intent)
    val wantCameraOnly =
      intent.getBooleanExtra(EXTRA_CAMERA_ASSISTANT_ONLY, false) ||
        mode == RecognitionMode.CAMERA_ASSISTANT
    if (wantCameraOnly != cameraAssistantOnly) {
      stopAndFinish()
      startActivity(Intent(intent).setFlags(0))
      return
    }
    if (mode == null) return
    if (RecognitionTaskBridge.matches(this)) {
      switchingAssistantTask = true
      dismissAllDialogs()
      switchingAssistantTask = false
      enabled.clear()
      RecognitionTaskBridge.attach(this)
    }
    if (resumed) toggle(mode) else initialMode = mode
  }

  private fun parseMode(intent: Intent): RecognitionMode? =
    RecognitionMode.entries.find { it.name == intent.getStringExtra(EXTRA_MODE) }

  override fun onResume() {
    super.onResume()
    refreshSavedTickets()
    resumed = true
    RecognitionTaskBridge.attach(this)
    LiveRecognition.attach(this)
    if (!MeridianReaderGate.isEnabled(this)) {
      status.text = "Nhận dạng không khả dụng khi trình đọc màn hình Meridian đang tắt."
    } else if (enabled.isEmpty() && !flashOn) {
      status.setText(R.string.live_recognition_camera_off)
    }
    if (armOnResume && MeridianReaderGate.isEnabled(this)) {
      cameraMic?.isChecked = true
      armOnResume = false
    }
    initialMode?.let { initialMode = null; toggle(it) }
    if (flashAfterResume) {
      flashAfterResume = false
      toggleFlash()
    }
  }

  override fun onPause() {
    resumed = false
    dismissAllDialogs()
    flashOn = false
    updateFlashSwitch()
    boundCamera?.cameraControl?.enableTorch(false)
    stopRecognition()
    LiveRecognition.detach(this)
    super.onPause()
  }

  override fun onDestroy() {
    stopWatching?.run()
    stopWatching = null
    RecognitionTaskBridge.closed(this)
    loadingFeedback.stop()
    describer?.close()
    worker.shutdown()
    super.onDestroy()
  }

  internal fun canUseRotor(): Boolean = resumed && !dialogOpen && pendingPermission == null &&
    !pendingFlashPermission && !pendingPhotoStorage && !micPermissionPending

  internal fun isEnabled(mode: RecognitionMode): Boolean = when (mode) {
    RecognitionMode.TEXT -> activeTextDialog != null
    RecognitionMode.LOTTERY_TICKET -> activeLotteryDialog != null
    RecognitionMode.CURRENCY -> activeCurrencyDialog != null
    RecognitionMode.POINT_AND_SPEAK -> activePointDialog != null
    RecognitionMode.LIGHT -> activeLightDialog != null
    RecognitionMode.FIND_OBJECT -> activeObjectDialog != null
    RecognitionMode.GUIDED_PHOTO -> activePhotoDialog != null
    else -> mode in enabled
  }

  internal fun isFlashEnabled(): Boolean = flashOn

  private fun changeCameraMic(enabled: Boolean) {
    cameraMic?.isChecked = enabled
    LiveScreenControlSettings.setMicrophoneEnabled(prefs, enabled)
    (describer as? VisualConversation)?.setMicrophone(enabled)
  }

  private fun askCameraMic() {
    if (!canUseRotor() || !MeridianReaderGate.check(this)) return
    if (!resumed || !MeridianReaderGate.isEnabled(this)) return
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
      changeCameraMic(true)
    } else {
      micPermissionPending = true
      resumeCameraAfterPermission = RecognitionMode.CAMERA_ASSISTANT in enabled
      micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
  }

  private fun openDescriptionSettings() {
    if (!canUseRotor()) return
    ScreenAssistant.stopForSettings(this)
    if (enabled.remove(RecognitionMode.CAMERA_ASSISTANT)) {
      reconcile()
      speakMode(RecognitionMode.CAMERA_ASSISTANT)
    }
    dialogOpen = true
    descriptionDialog = showDescriptionSettings(this, DescriptionTarget.CAMERA) {
      descriptionDialog = null
      dialogOpen = false
    }
  }

  private fun dismissAllDialogs() {
    micDialog?.dismiss()
    micDialog = null
    descriptionDialog?.dismiss()
    descriptionDialog = null
    activeTextDialog?.dismiss()
    activeTextDialog = null
    activeLotteryDialog?.dismiss()
    activeLotteryDialog = null
    activeCurrencyDialog?.dismiss()
    activeCurrencyDialog = null
    activePointDialog?.dismiss()
    activePointDialog = null
    activeLightDialog?.dismiss()
    activeLightDialog = null
    activeObjectDialog?.dismiss()
    activeObjectDialog = null
    activePhotoDialog?.dismiss()
    activePhotoDialog = null
    dialogOpen = false
  }

  private fun prepareForDialog() {
    stopRecognition()
    flashOn = false
    updateFlashSwitch()
    dialogOpen = true
  }

  /** A flashlight toggle independent of recognition modes and their AI settings. */
  internal fun toggleFlash() {
    if (!canUseRotor()) { updateFlashSwitch(); return }
    if (flashOn) {
      flashOn = false
      updateFlashSwitch()
      boundCamera?.cameraControl?.enableTorch(false)
      if (enabled.none { it.usesCamera }) reconcile()
      return
    }
    if (!beginRecognition()) return
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
      pendingFlashPermission = true
      updateFlashSwitch()
      cameraPermission.launch(Manifest.permission.CAMERA)
      return
    }
    flashOn = true
    updateFlashSwitch()
    if (boundCamera == null && enabled.none { it.usesCamera }) reconcile() else applyTorch()
  }

  private fun updateFlashSwitch() { flashSwitch.isChecked = flashOn }

  /** Torch is owned by CameraX and remains on when users switch recognition modes. */
  private fun applyTorch() {
    val camera = boundCamera ?: return
    if (flashOn && !camera.cameraInfo.hasFlashUnit()) {
      flashOn = false
      updateFlashSwitch()
      report(R.string.live_recognition_flash_unavailable)
      if (enabled.none { it.usesCamera }) reconcile()
      return
    }
    val operation = camera.cameraControl.enableTorch(flashOn)
    if (flashOn) {
      operation.addListener({
        try {
          operation.get()
        } catch (error: Exception) {
          if (!resumed || boundCamera !== camera || !flashOn) return@addListener
          LogUtils.e(TAG, "Flash failed: %s", error.javaClass.simpleName)
          flashOn = false
          updateFlashSwitch()
          report(R.string.live_recognition_flash_unavailable)
          if (enabled.none { it.usesCamera }) reconcile()
        }
      }, ContextCompat.getMainExecutor(this))
    }
  }

  internal fun toggle(mode: RecognitionMode) {
    if (mode.usesAi) aiReconnectAttempts = 0
    if (!beginRecognition()) return
    if (!mode.isAvailable(this) && !isEnabled(mode)) {
      val pid = mode.pluginId
      if (pid != null) {
        com.google.android.accessibility.talkback.appstore.OnDemandPluginPrompt.autoInstall(
          this,
          pid,
          getString(mode.label),
        ) {
          if (!isFinishing && !isDestroyed) {
            updateSwitches()
            if (mode.isAvailable(this)) toggle(mode)
          }
        }
      } else {
        report(getString(R.string.optional_feature_install_from_store, getString(mode.label)))
      }
      updateSwitches()
      return
    }
    if (!canUseRotor()) { updateSwitches(); return }
    when (mode) {
      RecognitionMode.TEXT -> { openTextDialog(); return }
      RecognitionMode.LOTTERY_TICKET -> { openLotteryDialog(); return }
      RecognitionMode.CURRENCY -> { openCurrencyDialog(); return }
      RecognitionMode.POINT_AND_SPEAK -> { openPointDialog(); return }
      RecognitionMode.LIGHT -> { openLightDialog(); return }
      RecognitionMode.FIND_OBJECT -> { openObjectDialog(); return }
      RecognitionMode.GUIDED_PHOTO -> { openPhotoDialog(); return }
      else -> Unit
    }
    if (mode in enabled) {
      if (cameraAssistantOnly && mode == RecognitionMode.CAMERA_ASSISTANT) {
        stopAndFinish()
        return
      }
      enabled.remove(mode)
      if (mode == RecognitionMode.QR_BARCODE) {
        qrOcrRequested = false
        qrOcrFailed = false
      }
      reconcile()
      speakMode(mode)
      return
    }
    if (mode.usesCamera &&
        checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
      pendingPermission = mode
      armOnResume = mode == RecognitionMode.CAMERA_ASSISTANT && cameraMic?.isChecked == true
      updateSwitches()
      cameraPermission.launch(Manifest.permission.CAMERA)
      return
    }
    if (mode.usesAi && !canUseAi(mode)) {
      if (cameraAssistantOnly) {
        cameraMic?.isChecked = false
      }
      updateSwitches()
      return
    }
    if (!isRecognitionLicensed(this)) {
      updateSwitches()
      report("Nhận dạng trực tiếp yêu cầu bản quyền Meridian đang hoạt động.")
      return
    }
    if (mode in OCR_MODES && !DeviceLicenseManager.allows(this, "ocr")) {
      updateSwitches()
      report(R.string.live_recognition_ocr_unlicensed)
      return
    }
    if (mode == RecognitionMode.DOCUMENT_LABEL &&
      !com.google.android.accessibility.talkback.licensing.ServerAssetVault.isOpenCvLoaded()) {
      prepareOpenCvFor(mode) { if (mode !in enabled) toggle(mode) }
      updateSwitches()
      return
    }
    if (mode == RecognitionMode.CAMERA_ASSISTANT) {
      ScreenAssistant.stop()
      enabled.removeAll { it.usesAi }
    } else if (mode.usesAi) enabled.remove(RecognitionMode.CAMERA_ASSISTANT)
    enabled.add(mode)
    reconcile()
    if (mode in enabled && modelGroup(mode) !in waitingModels) speakMode(mode)
  }

  private fun requireCameraPermission(mode: RecognitionMode): Boolean {
    if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) return true
    pendingPermission = mode
    cameraPermission.launch(Manifest.permission.CAMERA)
    return false
  }

  private fun openTextDialog() {
    if (!requireCameraPermission(RecognitionMode.TEXT)) return
    if (!DeviceLicenseManager.allows(this, "ocr")) {
      report(R.string.live_recognition_ocr_unlicensed)
      return
    }
    prepareForDialog()
    activeTextDialog = LiveTextRecognitionDialog(this, prefs, ::speak) {
      if (!switchingAssistantTask) RecognitionTaskBridge.failed(this, "Nhận dạng đã đóng trước khi có kết quả")
      dialogOpen = false
      activeTextDialog = null
    }.also { it.show(); if (RecognitionTaskBridge.matches(this)) it.startForAssistant() }
  }

  private fun openLotteryDialog() {
    if (!isRecognitionLicensed(this)) {
      report("Tính năng dò vé số yêu cầu bản quyền Meridian đang hoạt động.")
      return
    }
    if (!requireCameraPermission(RecognitionMode.LOTTERY_TICKET)) return
    val provider = AiProvider.active(prefs)
    if (provider == AiProvider.NONE || !provider.isReady(prefs)) {
      report(R.string.live_recognition_lottery_online_required)
      return
    }
    prepareForDialog()
    activeLotteryDialog = LiveLotteryDialog(this, ::speak) {
      if (!switchingAssistantTask) RecognitionTaskBridge.failed(this, "Nhận dạng đã đóng trước khi có kết quả")
      dialogOpen = false
      activeLotteryDialog = null
      refreshSavedTickets()
    }.also { it.show() }
  }

  private fun openCurrencyDialog() {
    if (!isRecognitionLicensed(this)) {
      report("Tính năng nhận diện tiền yêu cầu bản quyền Meridian đang hoạt động.")
      return
    }
    if (!requireCameraPermission(RecognitionMode.CURRENCY)) return
    prepareForDialog()
    activeCurrencyDialog = LiveCurrencyDialog(this, ::speak) {
      if (!switchingAssistantTask) RecognitionTaskBridge.failed(this, "Nhận dạng đã đóng trước khi có kết quả")
      dialogOpen = false
      activeCurrencyDialog = null
    }.also { it.show() }
  }

  private fun openPointDialog() {
    if (!isRecognitionLicensed(this)) {
      report("Tính năng chỉ tay đọc yêu cầu bản quyền Meridian đang hoạt động.")
      return
    }
    if (!requireCameraPermission(RecognitionMode.POINT_AND_SPEAK)) return
    if (!canUseAi(RecognitionMode.POINT_AND_SPEAK)) return
    prepareForDialog()
    activePointDialog = LivePointAndSpeakDialog(this, prefs, ::speak) {
      if (!switchingAssistantTask) RecognitionTaskBridge.failed(this, "Nhận dạng đã đóng trước khi có kết quả")
      dialogOpen = false
      activePointDialog = null
    }.also { it.show() }
  }

  private fun openLightDialog() {
    if (!isRecognitionLicensed(this)) {
      report("Tính năng đo ánh sáng yêu cầu bản quyền Meridian đang hoạt động.")
      return
    }
    if (LiveRecognition.lightSensor(this) == null) {
      report(R.string.live_recognition_light_unavailable)
      return
    }
    prepareForDialog()
    activeLightDialog = LiveLightDialog(this, ::speak) {
      if (!switchingAssistantTask) RecognitionTaskBridge.failed(this, "Nhận dạng đã đóng trước khi có kết quả")
      dialogOpen = false
      activeLightDialog = null
    }.also { it.show() }
  }

  private fun openObjectDialog() {
    if (!isRecognitionLicensed(this)) {
      report("Tính năng tìm đồ vật yêu cầu bản quyền Meridian đang hoạt động.")
      return
    }
    if (!requireCameraPermission(RecognitionMode.FIND_OBJECT)) return
    prepareForDialog()
    activeObjectDialog = LiveFindObjectDialog(this, ::speak) {
      if (!switchingAssistantTask) RecognitionTaskBridge.failed(this, "Nhận dạng đã đóng trước khi có kết quả")
      dialogOpen = false
      activeObjectDialog = null
    }.also { it.show() }
  }

  private var preparingOpenCv = false

  private fun prepareOpenCvFor(mode: RecognitionMode, action: () -> Unit) {
    if (preparingOpenCv) return
    preparingOpenCv = true
    val requestedGeneration = generation
    com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.prepareOpenCv(this) { ready ->
      preparingOpenCv = false
      if (!resumed || isFinishing || isDestroyed || generation != requestedGeneration) return@prepareOpenCv
      if (ready || mode == RecognitionMode.GUIDED_PHOTO) action()
      else report("Không thể chuẩn bị dữ liệu căn lề tài liệu.")
    }
  }

  private fun openPhotoDialog(allowOpenCvPrompt: Boolean = true) {
    if (!isRecognitionLicensed(this)) {
      report("Tính năng chụp ảnh hướng dẫn yêu cầu bản quyền Meridian đang hoạt động.")
      return
    }
    if (!requireCameraPermission(RecognitionMode.GUIDED_PHOTO)) return
    if (allowOpenCvPrompt &&
      !com.google.android.accessibility.talkback.licensing.ServerAssetVault.isOpenCvLoaded()) {
      prepareOpenCvFor(RecognitionMode.GUIDED_PHOTO) { openPhotoDialog(false) }
      return
    }
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
      checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
      pendingPhotoStorage = true
      photoStoragePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
      return
    }
    prepareForDialog()
    val photo = GuidedPhotoDialog(this) {
      if (!switchingAssistantTask) RecognitionTaskBridge.failed(this, "Nhận dạng đã đóng trước khi có kết quả")
      dialogOpen = false
      activePhotoDialog = null
    }
    activePhotoDialog = photo
    try {
      photo.show()
    } catch (error: RuntimeException) {
      photo.dismiss()
      LogUtils.e(TAG, "Guided photo startup failed: %s", error.javaClass.simpleName)
      report(R.string.live_recognition_camera_error)
    } catch (error: LinkageError) {
      photo.dismiss()
      LogUtils.e(TAG, "Guided photo camera library unavailable: %s", error.javaClass.simpleName)
      report(R.string.live_recognition_camera_error)
    }
  }

  /**
   * Whether the modes that use AI can be turned on: an AI service is in use, and the user agreed to
   * images being sent to it, which this asks once. When it asks, [mode] is turned on after Send.
   */
  private fun canUseAi(mode: RecognitionMode): Boolean {
    if (!isRecognitionLicensed(this)
        || !com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.allows(this, "ai")) {
      report("Tính năng AI yêu cầu bản quyền Meridian đang hoạt động.")
      return false
    }
    val backend = if (mode == RecognitionMode.CAMERA_ASSISTANT) AiBackend.GEMINI else AiBackend.of(this, prefs)
    if (backend == AiBackend.NONE) {
      report(R.string.ai_service_not_set_up)
      return false
    }
    if (backend == AiBackend.GEMINI && GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY).isBlank()) {
      if (mode == RecognitionMode.CAMERA_ASSISTANT) report("Chưa thiết lập khóa dịch vụ AI")
      else report(R.string.gemini_model_needs_key)
      return false
    }
    return true
  }

  private fun updateSwitches() { switches.forEach { (mode, view) -> view.isChecked = mode in enabled } }
  private fun speakMode(mode: RecognitionMode) = speak(getString(R.string.live_recognition_mode_state,
    getString(mode.label), getString(if (mode in enabled) R.string.value_on else R.string.value_off)), true)

  internal fun stopAndFinish() {
    flashOn = false
    pendingFlashPermission = false
    flashAfterResume = false
    armOnResume = false
    resumeCameraAfterPermission = false
    micPermissionPending = false
    pendingPermission = null
    initialMode = null
    boundCamera?.cameraControl?.enableTorch(false)
    updateFlashSwitch()
    stopRecognition()
    finish()
  }

  internal fun skipResult() {
    descriptionOutput?.interrupt()
    TalkBackService.getInstance()?.speechController?.interrupt(false)
    speakPendingResult(ignoreRecentInput = true)
  }

  private fun stopRecognition() {
    enabled.clear()
    qrOcrRequested = false
    qrOcrFailed = false
    reconcile()
  }

  /** Invalidates old OCR/network callbacks before replacing the enabled modes or camera. */
  private fun reconcile() {
    val token = ++generation
    LogUtils.i(TAG, "Modes: %s", enabled)
    TalkBackService.getInstance()?.speechController?.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION)
    describer?.close()
    describer = null
    if (RecognitionMode.CAMERA_ASSISTANT !in enabled) cameraMic?.isChecked = false
    descriptionOutput = null
    cameraState?.removeObservers(this)
    cameraState = null
    boundCamera = null
    analysis?.clearAnalyzer()
    val bound = listOfNotNull(preview, analysis).toTypedArray()
    if (bound.isNotEmpty()) cameraProvider?.unbind(*bound)
    analysis = null
    preview = null
    announcements.clear()
    pendingResults.clear()
    worker.execute {
      qrTracker.reset()
      colorTracker.reset()
      documentTracker.reset()
      documentTextTracker.reset()
    }
    updateSwitches()
    handler.removeCallbacks(runningCheck)
    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    if (!resumed || (enabled.isEmpty() && !flashOn) || !MeridianReaderGate.isEnabled(this)) {
      waitingModels.clear()
      modelProgressBucket = 0
      loadingFeedback.stop()
      status.setText(R.string.live_recognition_camera_off)
      return
    }
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    if (enabled.isNotEmpty()) handler.post(runningCheck)
    val required = enabled.mapNotNull(::modelGroup).toMutableSet()
    if (RecognitionMode.QR_BARCODE in enabled && qrOcrRequested && !qrOcrFailed) {
      required += OfflineModels.Group.QR_IDENTITY
    }
    val missing = required.filterNot { OfflineModels.isReady(this, it) }.toSet()
    val added = missing - waitingModels
    waitingModels.retainAll(missing)
    waitingModels.addAll(missing)
    added.forEach { OfflineModels.request(this, it) }
    if (added.isNotEmpty()) {
      modelProgressBucket = 0
      status.setText(R.string.live_recognition_model_download_started)
      speak(getString(R.string.live_recognition_model_download_started), false)
    }
    val cameraRecognition = enabled.any { it.usesCamera && modeReady(it) }
    if (!cameraRecognition && waitingModels.isNotEmpty() && !flashOn) {
      loadingFeedback.start()
      showModelProgress()
      return
    }
    if (cameraRecognition) {
      loadingFeedback.start()
      status.setText(R.string.live_recognition_camera_on)
      if (enabled.any { it.usesAi }) describer = createDescriber(token)
    } else {
      loadingFeedback.stop()
      status.setText(R.string.live_recognition_flash_only)
    }
    startCamera(token, cameraRecognition)
    if (waitingModels.isNotEmpty()) showModelProgress()
  }

  private fun modelGroup(mode: RecognitionMode): OfflineModels.Group? = when (mode) {
    RecognitionMode.DOCUMENT_LABEL -> OfflineModels.Group.DOCUMENT_LABEL
    else -> null
  }

  private fun modeReady(mode: RecognitionMode): Boolean =
    modelGroup(mode)?.let { OfflineModels.isReady(this, it) } ?: true

  private fun showModelProgress() {
    if (waitingModels.isEmpty()) return
    val groups = enabled.mapNotNull(::modelGroup).toMutableSet()
    if (RecognitionMode.QR_BARCODE in enabled && qrOcrRequested && !qrOcrFailed) {
      groups += OfflineModels.Group.QR_IDENTITY
    }
    val total = groups.sumOf { OfflineModels.models(it).sumOf { model -> model.size } }
    val completed = groups.sumOf { group ->
      val size = OfflineModels.models(group).sumOf { it.size }
      if (OfflineModels.isReady(this, group)) size
      else size * (OfflineModels.state(group).progress ?: 0) / 100
    }
    val progress = if (total == 0L) 0 else (completed * 100 / total).toInt()
    status.text = getString(R.string.live_recognition_model_download_progress, progress)
    val bucket = progress / 25
    if (bucket > modelProgressBucket) {
      modelProgressBucket = bucket
      announceResult(SOURCE_MODELS, getString(R.string.live_recognition_model_download_progress, bucket * 25))
    }
  }

  /** Describes frames with what Describe image uses: see [AiBackend]. */
  private fun createDescriber(token: Int): FrameDescriber? {
    val language = Locale.getDefault().toLanguageTag()
    val onResult = { text: String -> if (generation == token) announceResult(SOURCE_AI, text) }
    fun stopAi(message: String?) {
      if (generation != token) return
      enabled.removeAll { it.usesAi }
      reconcile()
      if (message != null) report(message)
    }
    val assistant = RecognitionMode.CAMERA_ASSISTANT in enabled
    return when (val backend = if (assistant) AiBackend.GEMINI else AiBackend.of(this, prefs)) {
      AiBackend.GEMINI -> {
        if (assistant) {
          status.text = "Đang kết nối trợ lý trực tuyến"
          val output = DescriptionOutput(this, DescriptionTarget.CAMERA.load(prefs))
          descriptionOutput = output
          return VisualConversation(this, BuildConfig.GEMINI_API_KEY,
            screen = false, output = output, microphone = cameraMic?.isChecked == true,
            allowed = { generation == token && resumed && !isFinishing && TalkBackService.isServiceActive() &&
              !PauseController.isPaused() && MeridianReaderGate.isEnabled(this) &&
              getSystemService(android.os.PowerManager::class.java)?.isInteractive == true &&
              getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == false },
            onReady = { if (generation == token) status.setText(R.string.live_recognition_camera_on) },
            onText = { text ->
              if (generation == token) {
                if (output.settings.gemini) {
                  status.text = text
                  RecognitionTaskBridge.publish(this, RecognitionMode.CAMERA_ASSISTANT, text)
                } else onResult(text)
              }
            },
            onMicrophoneError = {
              if (generation == token) {
                changeCameraMic(false)
                report("Không mở được micro. Trợ lý vẫn mô tả hình ảnh.")
              }
            },
            onError = ::stopAi)
        }
        status.setText(R.string.live_recognition_connecting)
        com.google.android.accessibility.talkback.actor.gemini.VpsLiveWebSocket.init(this)
        GeminiLiveSession(
          GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY),
          language,
          onReady = { if (generation == token) status.setText(R.string.live_recognition_camera_on) },
          onResult = onResult,
          onFailure = { error ->
            if (generation == token && resumed &&
              error == R.string.live_recognition_connection_error && aiReconnectAttempts < 2) {
              aiReconnectAttempts++
              status.setText(R.string.live_recognition_connecting)
              handler.postDelayed({
                if (generation == token && resumed && enabled.any { it.usesAi }) reconcile()
              }, 2_000L * aiReconnectAttempts)
            } else stopAi(getString(error))
          },
        )
      }
      AiBackend.ON_DEVICE, AiBackend.SERVICE -> {
        val questions = LiveRecognition.imageQuestions(this)
        val plain = backend == AiBackend.ON_DEVICE && AiBackend.usesPlainPrompts(this)
        RequestDescriber(
          prompt = { modes, above ->
            if (plain) GeminiLiveProtocol.plainPrompt(modes, above, language)
            else GeminiLiveProtocol.imagePrompt(modes, above, language)
          },
          ask = questions::ask,
          cancel = questions::cancel,
          minIntervalMs = if (backend == AiBackend.ON_DEVICE) 0 else GeminiLiveSession.REQUEST_INTERVAL_MS,
          maxResultAgeMs = REQUEST_MAX_RESULT_AGE_MS,
          onResult = onResult,
          onFailure = { stopAi(it?.userMessage(this)) },
        )
      }
      AiBackend.NONE -> {
        enabled.removeAll { it.usesAi }
        updateSwitches()
        report(R.string.ai_service_not_set_up)
        null
      }
    }
  }

  private fun startCamera(token: Int, cameraRecognition: Boolean) {
    val future = ProcessCameraProvider.getInstance(this)
    future.addListener({
      if (generation != token || !resumed || !MeridianReaderGate.isEnabled(this)) return@addListener
      try {
        val provider = future.get()
        cameraProvider = provider
        val newPreview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val highDetail = enabled.any { it in OCR_MODES || it == RecognitionMode.QR_BARCODE }
        val frameSize = if (highDetail) Size(1920, 1080) else Size(1280, 720)
        val newAnalysis = ImageAnalysis.Builder()
          .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
            ResolutionStrategy(frameSize, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
          .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val qr = RecognitionMode.QR_BARCODE in enabled
        val color = RecognitionMode.COLOR in enabled
        val document = RecognitionMode.DOCUMENT_LABEL in enabled && modeReady(RecognitionMode.DOCUMENT_LABEL)
        val fastLocalOnly = (qr || color) && !(document || enabled.any { it.usesAi })
        val captureInterval = if (fastLocalOnly) FAST_FRAME_INTERVAL_MS else FRAME_INTERVAL_MS
        val continuousCamera = RecognitionMode.CAMERA_ASSISTANT in enabled
        var lastFrame = -FRAME_INTERVAL_MS
        newAnalysis.setAnalyzer(worker) { frame ->
          val now = SystemClock.elapsedRealtime()
          val ai = describer?.canRequest() == true
          val localNeed = qr || color || document
          if (generation != token || now - lastFrame < captureInterval ||
              !(localNeed || ai) || !processing.compareAndSet(false, true)) {
            frame.close()
            return@setAnalyzer
          }
          lastFrame = now
          try {
            val raw = frame.toBitmap()
            val rotation = frame.imageInfo.rotationDegrees
            val bitmap = if (rotation == 0) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height,
              Matrix().apply { postRotate(rotation.toFloat()) }, true).also { raw.recycle() }
            val jpeg = if (!ai) null else ByteArrayOutputStream().use {
              bitmap.compress(Bitmap.CompressFormat.JPEG, if (continuousCamera) 85 else JPEG_QUALITY, it)
              Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP)
            }
            handler.post { processFrame(bitmap, jpeg, token) }
          } catch (e: Throwable) {
            LogUtils.e(TAG, "Frame failed: %s", e.javaClass.simpleName)
            processing.set(false)
            handler.post { if (generation == token) cameraFailed() }
          } finally { frame.close() }
        }
        preview = newPreview
        analysis = if (cameraRecognition) newAnalysis else null
        val lens = CameraSelector.DEFAULT_BACK_CAMERA
        val camera = if (!cameraRecognition) {
          provider.bindToLifecycle(this, lens, newPreview)
        } else {
          provider.bindToLifecycle(this, lens, newPreview, newAnalysis)
        }
        boundCamera = camera
        if (flashOn) applyTorch()
        if (generation != token) return@addListener
        cameraState = camera.cameraInfo.cameraState
        cameraState?.observe(this) { state ->
          if (generation == token && state.error != null) {
            LogUtils.e(TAG, "Camera error %d", state.error!!.code)
            cameraFailed()
          }
        }
      } catch (e: Exception) {
        LogUtils.e(TAG, "Camera not started: %s", e.javaClass.simpleName)
        if (generation == token) cameraFailed()
      }
    }, ContextCompat.getMainExecutor(this))
  }

  private fun cameraFailed() {
    flashOn = false
    updateFlashSwitch()
    enabled.removeAll { it.usesCamera }
    reconcile()
    report(R.string.live_recognition_camera_error)
  }

  private fun reportDocumentRetry() {
    val now = SystemClock.elapsedRealtime()
    if (now - lastDocumentErrorAt >= 15_000L) {
      lastDocumentErrorAt = now
      status.text = "Nhận dạng văn bản chưa thành công. Đang thử lại."
      speak(status.text.toString(), false)
    }
  }

  private fun processFrame(bitmap: Bitmap, jpeg: String?, token: Int) {
    fun release() { bitmap.recycle(); processing.set(false) }
    if (generation != token || !resumed || !MeridianReaderGate.isEnabled(this)) { release(); return }
    if (jpeg != null) describer?.describe(jpeg, enabled.toSet(), true)
    val runQr = RecognitionMode.QR_BARCODE in enabled
    val runColor = RecognitionMode.COLOR in enabled
    val runDoc = RecognitionMode.DOCUMENT_LABEL in enabled && modeReady(RecognitionMode.DOCUMENT_LABEL)

    if (!(runQr || runColor || runDoc)) { release(); return }
    try {
      worker.execute {
        try {
          if (generation != token || !MeridianReaderGate.isEnabled(this)) return@execute
          val nowMs = SystemClock.elapsedRealtime()
          val documentReady = runDoc && OfflineModels.isReady(this, OfflineModels.Group.DOCUMENT_LABEL)
          if (runDoc && !documentReady) handler.post { if (generation == token && resumed) reconcile() }
          if (runColor) {
            val sample = colorEngine?.detect(this, bitmap)
            val spoken = colorTracker.observe(sample, nowMs)
            if (spoken != null) {
              handler.post {
                if (generation == token && resumed && RecognitionMode.COLOR in enabled) {
                  announceResult(SOURCE_COLOR, spoken)
                }
              }
            }
          }
          val alignment = if (documentReady) {
            try {
              DocumentAlignmentScanner.analyze(bitmap)
            } catch (error: RuntimeException) {
              LogUtils.e(TAG, "Document alignment failed: %s", error.javaClass.simpleName)
              DocumentAlignmentResult(DocumentAlignmentState.READY, "")
            }
          } else null
          fun readText(featureId: String, corners: Array<Point>? = null): String? {
            val source = corners?.let { DocumentAlignmentScanner.dewarp(bitmap, it) } ?: bitmap
            return try {
              val prepared = DocumentAlignmentScanner.prepareForCameraOcr(source, upscaleSmallText = false)
              try {
                TesseractOcr.recognizeCameraText(this, prepared, false, featureId)
              } finally {
                if (prepared !== source) prepared.recycle()
              }
            } finally {
              if (source !== bitmap) source.recycle()
            }
          }
          if (runQr) {
            val scanned = qrRecognizer.decode(bitmap)
            val qrOcrAvailable = FeaturePlugins.isOcrAvailable(this, FeaturePlugins.QR_BARCODE)
            val qrOcrReady = qrOcrAvailable && OfflineModels.isReady(this, OfflineModels.Group.QR_IDENTITY)
            if (scanned != null && QrContentFormatter.needsIdentityText(scanned) && qrOcrAvailable && !qrOcrReady &&
                !qrOcrRequested && !qrOcrFailed && scanned.rawValue.length in listOf(9, 12) &&
                DeviceLicenseManager.allows(this, "ocr")) {
              handler.post {
                if (generation == token && resumed && RecognitionMode.QR_BARCODE in enabled) {
                  qrOcrRequested = true
                  reconcile()
                }
              }
            }
            val decoded = if (scanned != null && QrContentFormatter.needsIdentityText(scanned) && qrOcrReady) {
              val cardText = readText(FeaturePlugins.QR_BARCODE)
              val identity = cardText?.let { QrContentFormatter.formatIdentityText(scanned, it) }
              if (identity != null) scanned.copy(spokenText = identity) else scanned
            } else scanned
            val spoken = qrTracker.observe(decoded, nowMs)
            if (spoken != null) {
              handler.post {
                if (generation == token && resumed && RecognitionMode.QR_BARCODE in enabled) {
                  RecognitionTaskBridge.publish(this, RecognitionMode.QR_BARCODE, decoded?.rawValue ?: spoken)
                  announceResult(SOURCE_QR, spoken)
                }
              }
            }
          }
          if (runDoc && alignment != null) {
            when (val decision = documentTracker.observe(alignment, nowMs)) {
              is DocumentAlignmentTracker.Decision.Guide -> {
                handler.post {
                  if (generation == token && resumed && RecognitionMode.DOCUMENT_LABEL in enabled) {
                    announceResult(SOURCE_DOCUMENT, decision.message)
                  }
                }
              }
              is DocumentAlignmentTracker.Decision.Capture -> {
                val rawDocText = readText(FeaturePlugins.DOCUMENT_LABEL, decision.corners)
                val confirmedDoc = rawDocText?.let {
                  documentTextTracker.observe(it.take(MAX_TEXT_LENGTH), SystemClock.elapsedRealtime())
                }
                val speech = confirmedDoc?.let {
                  documentLabelEngine?.formatDocumentSpeech(it, MAX_TEXT_LENGTH) ?: it.take(MAX_TEXT_LENGTH)
                }
                handler.post {
                  if (generation != token || !resumed || RecognitionMode.DOCUMENT_LABEL !in enabled) return@post
                  if (rawDocText == null) {
                    reportDocumentRetry()
                  } else if (confirmedDoc != null && speech != null) {
                    RecognitionTaskBridge.publish(this, RecognitionMode.DOCUMENT_LABEL, rawDocText)
                    announceResult(SOURCE_DOCUMENT, speech)
                  } else {
                    pendingResults.remove(SOURCE_DOCUMENT)
                    status.setText(R.string.live_recognition_text_confirming)
                  }
                }
              }
              DocumentAlignmentTracker.Decision.Wait -> Unit
            }
          }
        } catch (error: RuntimeException) {
          LogUtils.e(TAG, "Local recognition frame failed: %s", error.javaClass.simpleName)
          if (runDoc) handler.post {
            if (generation == token && resumed) {
              reportDocumentRetry()
            }
          }
        } catch (error: OutOfMemoryError) {
          LogUtils.e(TAG, "Local recognition ran out of memory")
          handler.post { if (generation == token && resumed) cameraFailed() }
        } finally {
          release()
        }
      }
    } catch (_: RejectedExecutionException) {
      release()
    }
  }

  private fun announceResult(source: String, text: String) {
    if (!MeridianReaderGate.isEnabled(this)) return
    if (!resumed || enabled.isEmpty() || PauseController.isPaused()) return
    val selected = when (source) {
      SOURCE_COLOR -> RecognitionMode.COLOR
      SOURCE_QR -> RecognitionMode.QR_BARCODE
      SOURCE_AI -> enabled.firstOrNull { it.usesAi }
      else -> null
    }
    selected?.let { RecognitionTaskBridge.publish(this, it, text) }
    pendingResults[source] = text to SystemClock.elapsedRealtime()
    speakPendingResult()
  }

  private fun speakPendingResult(ignoreRecentInput: Boolean = false) {
    if (!resumed || enabled.isEmpty() || PauseController.isPaused() || pendingResults.isEmpty()) return
    val speech = TalkBackService.getInstance()?.speechController ?: return
    if (descriptionOutput?.playing == true || speech.isSpeaking || (!ignoreRecentInput && RecentUserInput.isRecent())) {
      LogUtils.v(TAG, "Result waits: speaking=%s", speech.isSpeaking)
      return
    }
    val now = SystemClock.elapsedRealtime()
    val iterator = pendingResults.iterator()
    while (iterator.hasNext()) {
      val (source, result) = iterator.next()
      iterator.remove()
      val age = now - result.second
      if (age <= GeminiLiveSession.MAX_RESULT_AGE_MS &&
          ((source == SOURCE_AI && cameraMic?.isChecked == true && result.first.isNotBlank() &&
            !result.first.trim().trimEnd('.', '!', '?').equals("NONE", true)) ||
            announcements.shouldSpeak(source, result.first, now, RecognitionAnnouncements.REPEAT_INTERVAL_MS))) {
        LogUtils.d(TAG, "Speaking %s result, %d ms after it came", source, age)
        status.text = result.first
        val output = descriptionOutput
        if (source == SOURCE_AI && output != null) output.speak(result.first) else speak(result.first, false)
        return
      }
      LogUtils.d(TAG, "Dropped %s result, %d characters, %d ms old", source, result.first.length, age)
    }
  }

  private fun report(message: Int) = report(getString(message))
  private fun report(message: String) { RecognitionTaskBridge.failed(this, message); status.text = message; speak(message, true) }
  private fun speak(text: String, interrupt: Boolean) = LiveRecognition.speak(text, interrupt)

  companion object {
    @androidx.annotation.VisibleForTesting
    @Volatile
    internal var licenseCheckOverride: ((android.content.Context) -> Boolean)? = null

    internal fun isRecognitionLicensed(context: android.content.Context): Boolean =
      licenseCheckOverride?.invoke(context) ?: DeviceLicenseManager.isLicensed(context)

    const val EXTRA_MODE = "recognition_mode"
    const val EXTRA_CAMERA_ASSISTANT_ONLY = "camera_assistant_only"
    /** Whether the user agreed to camera images being sent to Gemini. */
    private const val CLOUD_CONSENT_PREF = "pref_live_recognition_cloud_consent"
    private const val SOURCE_MODELS = "models"
    private const val SOURCE_AI = "ai"
    private const val SOURCE_QR = "qr"
    private const val SOURCE_COLOR = "color"
    private const val SOURCE_DOCUMENT = "document"
    private val OCR_MODES = setOf(RecognitionMode.DOCUMENT_LABEL)
    private val DIALOG_MODES = setOf(
      RecognitionMode.TEXT,
      RecognitionMode.POINT_AND_SPEAK,
      RecognitionMode.CURRENCY,
      RecognitionMode.LOTTERY_TICKET,
      RecognitionMode.FIND_OBJECT,
      RecognitionMode.LIGHT,
      RecognitionMode.GUIDED_PHOTO,
    )
    /** The first part of the key that says the user agreed to images going to an AI service. */
    private const val SERVICE_CONSENT_PREF = "pref_live_recognition_consent_"
    /** How old an answer from the on-device model or an AI service can be when it comes. */
    private const val REQUEST_MAX_RESULT_AGE_MS = 30_000L
    private const val FRAME_INTERVAL_MS = 1_000L
    private const val FAST_FRAME_INTERVAL_MS = 450L
    private const val CHECK_INTERVAL_MS = 500L
    private const val JPEG_QUALITY = 70
    private const val MAX_TEXT_LENGTH = 1_200
    private const val TAG = "LiveRecognition"
  }
}

internal class LiveRecognitionLoadingFeedback(
  private val handler: Handler,
  private val onSound: () -> Unit,
  private val onVibration: () -> Unit,
) {
  private var active = false
  private val repeatSound = object : Runnable {
    override fun run() {
      if (!active) return
      onSound()
      if (active) handler.postDelayed(this, REPEAT_INTERVAL_MS)
    }
  }

  fun start() {
    if (active) return
    active = true
    onVibration()
    handler.post(repeatSound)
  }

  fun stop() {
    active = false
    handler.removeCallbacks(repeatSound)
  }

  companion object {
    const val REPEAT_INTERVAL_MS = 1_440L
  }
}
