package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.Toast
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.output.InternalAiTts
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor

internal data class CloneRange(val start: Int, val end: Int) {
  fun move(seconds: Int, movingStart: Boolean, duration: Int): CloneRange {
    val min = AiVoiceCloner.MIN_REFERENCE_SECONDS
    val max = AiVoiceCloner.MAX_REFERENCE_SECONDS
    require(duration >= min)
    return if (movingStart) {
      val first = seconds.coerceIn(0, duration - min)
      CloneRange(first, end.coerceIn(first + min, minOf(duration, first + max)))
    } else {
      val last = seconds.coerceIn(min, duration)
      CloneRange(start.coerceIn(maxOf(0, last - max), last - min), last)
    }
  }
}

internal class CloneSlider(context: Context) : SeekBar(context) {
  var onMove: (Int) -> Unit = {}

  init {
    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
      override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
        if (fromUser) onMove(progress)
      }
      override fun onStartTrackingTouch(bar: SeekBar) {}
      override fun onStopTrackingTouch(bar: SeekBar) {}
    })
  }

  override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
    val step = when (action) {
      AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
      AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
      else -> return super.performAccessibilityAction(action, arguments)
    }
    if (!isEnabled) return false
    val before = progress
    onMove(before + step)
    return before != progress
  }
}

internal class CloneForm(context: Context) : LinearLayout(context) {
  private fun button(label: String) = Button(context).apply {
    text = label
    isAllCaps = false
  }

  val pick = button("Thêm mẫu âm thanh")
  val listen = button("Nghe mẫu âm thanh hiện tại")
  val remove = button("Xóa mẫu âm thanh")
  val start = CloneSlider(context)
  val end = CloneSlider(context)
  val denoise = Switch(context).apply {
    text = "Lọc ồn"
    isChecked = false
    minimumHeight = (48 * resources.displayMetrics.density).toInt()
  }
  val input = EditText(context).apply {
    hint = "Văn bản nghe thử"
    maxLines = 3
  }
  val preview = button("Nghe thử")
  val save = button("Lưu")
  val saved = button("Giọng đã lưu")
  val exportAll = button(context.getString(R.string.ai_tts_clone_export_all))
  val deleteAll = button("Xóa tất cả giọng đã nhân bản")
  val importVoices = button(context.getString(R.string.ai_tts_clone_import))
  private val sampleControls = listOf<View>(listen, remove, start, end, denoise, input, preview, save)

  init {
    orientation = VERTICAL
    val pad = (16 * resources.displayMetrics.density).toInt()
    setPadding(pad, pad, pad, pad)
    addView(pick, -1, -2)
    for (control in sampleControls) addView(control, -1, -2)
    addView(saved, -1, -2)
    addView(exportAll, -1, -2)
    addView(deleteAll, -1, -2)
    addView(importVoices, -1, -2)
    showSaved(false)
    showSample(false)
  }

  fun showSaved(present: Boolean) {
    val state = if (present) VISIBLE else GONE
    saved.visibility = state
    exportAll.visibility = state
    deleteAll.visibility = state
  }

  fun confirmDeleteAll(count: Int, onDelete: () -> Unit) {
    require(count > 0)
    AlertDialog.Builder(context)
      .setTitle("Xóa tất cả giọng đã nhân bản?")
      .setMessage("Sẽ xóa $count giọng đã lưu trên máy. Các giọng mặc định vẫn được giữ. Thao tác này không thể hoàn tác.")
      .setNegativeButton("Hủy", null)
      .setPositiveButton("Xóa tất cả") { _, _ -> onDelete() }
      .setOnDismissListener { if (deleteAll.isEnabled && deleteAll.isShown) deleteAll.requestFocus() }
      .show()
  }

  fun showSample(present: Boolean) {
    for (control in sampleControls) control.visibility = if (present) VISIBLE else GONE
  }

  fun enableControls(enabled: Boolean) {
    for (i in 0 until childCount) getChildAt(i).isEnabled = enabled
  }

  fun display(range: CloneRange, duration: Int, exact: Double = duration.toDouble()) {
    start.max = floor(exact).toInt() - AiVoiceCloner.MIN_REFERENCE_SECONDS
    end.max = duration
    if (Build.VERSION.SDK_INT >= 26) end.min = AiVoiceCloner.MIN_REFERENCE_SECONDS
    fun update(slider: SeekBar, label: String, seconds: Int) {
      val spoken = if (slider === end && exact < seconds) {
        java.math.BigDecimal.valueOf(exact).stripTrailingZeros().toPlainString().replace('.', ',')
      } else seconds.toString()
      slider.keyProgressIncrement = 1
      slider.progress = seconds
      if (Build.VERSION.SDK_INT >= 30) {
        slider.contentDescription = label
        slider.stateDescription = "$spoken giây"
      } else {
        slider.contentDescription = "$label, $spoken giây"
      }
    }
    update(start, "Điểm bắt đầu", range.start)
    update(end, "Điểm kết thúc", range.end)
  }
}

class AiVoiceCloneActivity : Activity() {
  companion object {
    const val EXTRA_QUALITY = "ai_voice_clone_quality"
    private const val PICK_AUDIO = 101
    private const val EXPORT_VOICES = 102
    private const val IMPORT_VOICES = 103
    private const val MAX_IMPORT_BYTES = 50 * 1024 * 1024
    private const val STATE_EXPORT_ID = "pending_export_id"
    private const val STATE_EXPORT_LABEL = "pending_export_label"
    private const val DEFAULT_MAX_SECONDS = AiVoiceCloner.MAX_REFERENCE_SECONDS

    internal fun buildExportFileName(label: String): String {
      val clean = label.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "-")
        .trim('-', '.')
        .take(48)
      return (if (clean.isEmpty()) "giong-nhan-ban" else clean) + ".json"
    }
  }

  private val selectedQuality by lazy {
    InternalAiTts.clampQuality(intent.getIntExtra(EXTRA_QUALITY, InternalAiTts.getGlobalQuality(this)))
  }
  private var previewVersion = 0
  private val destroyed = AtomicBoolean(false)
  @Volatile private var processing = false
  @Volatile private var previewing = false
  private var pendingPickAfterDownload = false
  private var pendingExportId: String? = null
  private var pendingExportLabel: String? = null
  private var selectedUri: Uri? = null
  private var exactDuration = DEFAULT_MAX_SECONDS.toDouble()
  private var audioDurationSeconds = DEFAULT_MAX_SECONDS
  private fun sampleEnd() = minOf(range.end.toDouble(), exactDuration)
  private var range = CloneRange(0, DEFAULT_MAX_SECONDS)
  private var automaticWindow = false
  private val stopSearch = AtomicBoolean(false)
  private var modal: CloneProcessingDialog? = null
  private var chosenAudio: FloatArray? = null
  private var encodedDraftId: String? = null
  private var encodedConfigKey: String? = null
  private lateinit var form: CloneForm
  private var player: MediaPlayer? = null
  private var pendingPreview: (() -> Unit)? = null
  private val ttsListener: (AiVoiceModels.DownloadState) -> Unit = listener@{ state ->
    val action = pendingPreview ?: return@listener
    if (destroyed.get() || isFinishing) return@listener
    if (state is AiVoiceModels.DownloadState.Ready && AiVoiceModels.isQualityInstalled(this, AiVoiceModels.CLONE_QUALITY)) {
      pendingPreview = null
      action()
    } else if (state is AiVoiceModels.DownloadState.Failed && !AiVoiceModels.downloading()) {
      pendingPreview = null
      message(getString(R.string.ai_tts_download_failed, state.message))
    }
  }

  private val cloneStateListener: (AiVoiceModels.DownloadState) -> Unit = { state ->
    if (!destroyed.get() && !isFinishing) {
      handleCloneModelState(state)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(this)) {
      Toast.makeText(this, "Nhân bản giọng nói yêu cầu bản quyền Meridian đang hoạt động.", Toast.LENGTH_SHORT).show()
      finish()
      return
    }
    title = getString(R.string.ai_tts_clone_title)
    pendingExportId = savedInstanceState?.getString(STATE_EXPORT_ID)
    pendingExportLabel = savedInstanceState?.getString(STATE_EXPORT_LABEL)
    AiVoiceCloner.cleanStaleDrafts(this)

    form = CloneForm(this)
    setContentView(ScrollView(this).apply { addView(form) })
    form.pick.setOnClickListener { onPickAudioClicked() }
    form.listen.setOnClickListener { listenToSample() }
    form.remove.setOnClickListener { clearSample() }
    form.preview.setOnClickListener { onPreviewClicked() }
    form.save.setOnClickListener { onSaveClicked() }
    form.saved.setOnClickListener { showSavedVoices() }
    form.exportAll.setOnClickListener { onExportAllClicked() }
    form.deleteAll.setOnClickListener { onDeleteAllClicked() }
    form.importVoices.setOnClickListener { onImportClicked() }
    fun move(seconds: Int, start: Boolean) {
      val next = range.move(seconds, start, audioDurationSeconds)
      if (next != range) {
        stopPlayback()
        invalidateDraft()
        automaticWindow = false
        range = next
      }
      form.display(range, audioDurationSeconds, exactDuration)
    }
    form.start.onMove = { move(it, true) }
    form.end.onMove = { move(it, false) }
    form.denoise.setOnCheckedChangeListener { _, _ ->
      stopPlayback()
      invalidateDraft()
    }
    AiVoiceModels.addTtsListener(ttsListener)
    AiVoiceModels.addCloneListener(cloneStateListener)
    if (!AiVoiceModels.isCloneReady(this) && !AiVoiceModels.downloading()) {
      val needHigh = !AiVoiceModels.isQualityInstalled(this, AiVoiceModels.CLONE_QUALITY)
      val sizeMb = 111.0 + if (needHigh) 220.0 else 0.0
      com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.confirmAction(
        this,
        "Nhân bản giọng nói AI",
        sizeMb,
      ) {
        requestCloneData()
      }
    }
    refreshVoiceList()
  }

  private fun discard(context: Context, id: String) {
    AiVoiceCloner.discardDraft(context, id)
  }

  private fun savedVoices() = AiVoiceRegistry.clonedVoices(this)

  private fun message(text: CharSequence?) {
    if (!text.isNullOrBlank()) Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
  }

  private fun currentConfigKey() = "${selectedUri}|${range.start}|${range.end}|${form.denoise.isChecked}"

  private fun invalidateDraft() {
    chosenAudio = null
    val old = encodedDraftId
    encodedDraftId = null
    encodedConfigKey = null
    if (old != null) {
      discard(this, old)
    }
  }

  private fun onPickAudioClicked() {
    if (processing) return
    stopPlayback()
    if (AiVoiceModels.isCloneReady(this)) pickAudio()
    else {
      val needHigh = !AiVoiceModels.isQualityInstalled(this, AiVoiceModels.CLONE_QUALITY)
      val sizeMb = 111.0 + if (needHigh) 220.0 else 0.0
      com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.confirmAction(
        this,
        "Nhân bản giọng nói AI",
        sizeMb,
      ) {
        pendingPickAfterDownload = true
        requestCloneData()
      }
    }
  }

  private fun requestCloneData() {
    AiVoiceModels.ensureCloneDownloading(this)
    handleCloneModelState(AiVoiceModels.cloneState)
  }

  private fun handleCloneModelState(state: AiVoiceModels.DownloadState) {
    if (state != AiVoiceModels.cloneState) return
    form.enableControls(!processing && state !is AiVoiceModels.DownloadState.Downloading)
    if (state is AiVoiceModels.DownloadState.Failed) {
      pendingPickAfterDownload = false
      message(getString(R.string.ai_tts_download_failed, state.message))
    } else if (state is AiVoiceModels.DownloadState.Ready && pendingPickAfterDownload && !processing) {
      pendingPickAfterDownload = false
      pickAudio()
    }
  }

  private fun clearSample() {
    stopPlayback()
    invalidateDraft()
    AiVoiceCloner.deleteSample(selectedUri)
    selectedUri = null
    form.showSample(false)
    form.pick.requestFocus()
  }

  private fun stopPlayback() {
    pendingPreview = null
    stopSample()
    stopPreview()
  }

  private fun stopSample() {
    val active = player ?: return
    player = null
    form.listen.removeCallbacks(checkSampleEnd)
    active.release()
    form.listen.text = "Nghe mẫu âm thanh hiện tại"
  }

  private val checkSampleEnd = object : Runnable {
    override fun run() {
      val active = player ?: return
      val left = runCatching { (sampleEnd() * 1000).toLong() - active.currentPosition }.getOrDefault(0L)
      if (left <= 0L) stopSample() else form.listen.postDelayed(this, minOf(left, 100L))
    }
  }

  private fun listenToSample() {
    val uri = selectedUri ?: return
    val wasPlaying = player != null
    stopPlayback()
    if (wasPlaying) return
    fun failed() {
      stopSample()
      message("Không phát được mẫu âm thanh.")
    }
    try {
      val chosen = chosenAudio
      val active = MediaPlayer()
      player = active
      form.listen.text = "Dừng nghe mẫu âm thanh"
      active.setOnErrorListener { mp, _, _ ->
        if (player === mp) failed()
        true
      }
      active.setOnCompletionListener { if (player === it) stopSample() }
      active.setOnSeekCompleteListener { mp ->
        if (player === mp) {
          try {
            mp.start()
            checkSampleEnd.run()
          } catch (_: IllegalStateException) { failed() }
        }
      }
      active.setOnPreparedListener { mp ->
        if (player === mp) {
          try {
            if (chosen != null) mp.start()
            else if (Build.VERSION.SDK_INT >= 26) mp.seekTo(range.start * 1000L, MediaPlayer.SEEK_CLOSEST)
            else mp.seekTo(range.start * 1000)
          } catch (_: IllegalStateException) { failed() }
        }
      }
      if (chosen == null) active.setDataSource(this, uri)
      else active.setDataSource(ChosenSample(chosen))
      active.prepareAsync()
    } catch (_: Exception) { failed() }
  }

  private fun pickAudio() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      type = "audio/*"
    }
    try {
      startActivityForResult(intent, PICK_AUDIO)
    } catch (_: Exception) {
      message("Không mở được trình chọn tệp âm thanh.")
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    pendingExportId?.let { outState.putString(STATE_EXPORT_ID, it) }
    pendingExportLabel?.let { outState.putString(STATE_EXPORT_LABEL, it) }
  }

  private fun onExportSingleClicked(entry: AiVoiceRegistry.VoiceEntry) {
    if (processing) return
    stopPlayback()
    pendingExportId = entry.id
    pendingExportLabel = entry.label
    launchExportDocument(buildExportFileName(entry.label))
  }

  private fun onExportAllClicked() {
    if (processing) return
    stopPlayback()
    if (savedVoices().isEmpty()) {
      message(getString(R.string.ai_tts_clone_empty))
      return
    }
    pendingExportId = null
    pendingExportLabel = null
    launchExportDocument("giong-nhan-ban.json")
  }

  private fun launchExportDocument(fileName: String) {
    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      type = "application/json"
      putExtra(Intent.EXTRA_TITLE, fileName)
    }
    try {
      startActivityForResult(intent, EXPORT_VOICES)
    } catch (_: Exception) {
      pendingExportId = null
      pendingExportLabel = null
      message(getString(R.string.ai_tts_clone_export_failed))
    }
  }

  private fun onImportClicked() {
    if (processing) return
    stopPlayback()
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      type = "*/*"
      putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "application/zip", "application/x-zip-compressed", "text/plain", "application/octet-stream"))
    }
    try {
      startActivityForResult(intent, IMPORT_VOICES)
    } catch (_: Exception) {
      message(getString(R.string.ai_tts_clone_import_failed))
    }
  }

  private fun performExport(uri: Uri, singleVoiceId: String?, singleVoiceLabel: String?) {
    stopPlayback()
    processing = true
    form.enableControls(false)
    val app = applicationContext
    Thread({
      var successText: String? = null
      var failureText: String? = null
      try {
        val json = if (singleVoiceId != null) {
          AiVoiceRegistry.exportClonedVoiceJson(app, singleVoiceId)
        } else {
          AiVoiceRegistry.exportAllClonedVoicesJson(app)
        }
        val count = if (singleVoiceId != null) 1 else org.json.JSONObject(json).getJSONArray("voices").length()
        val out = app.contentResolver.openOutputStream(uri, "wt")
          ?: app.contentResolver.openOutputStream(uri)
          ?: throw IOException(getString(R.string.ai_tts_clone_export_failed))
        out.use { stream ->
          stream.write(json.toByteArray(Charsets.UTF_8))
          stream.flush()
        }
        successText = if (singleVoiceId != null && !singleVoiceLabel.isNullOrBlank()) {
          getString(R.string.ai_tts_clone_exported_one, singleVoiceLabel)
        } else {
          getString(R.string.ai_tts_clone_exported_all, count)
        }
      } catch (e: IOException) {
        failureText = e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.ai_tts_clone_export_failed)
      } catch (_: Exception) {
        failureText = getString(R.string.ai_tts_clone_export_failed)
      }
      runOnUiThread {
        if (destroyed.get() || isFinishing) return@runOnUiThread
        processing = false
        form.enableControls(true)
        message(successText ?: failureText)
      }
    }, "ai-voice-export").start()
  }

  private fun performImport(uri: Uri) {
    stopPlayback()
    processing = true
    form.enableControls(false)
    val app = applicationContext
    Thread({
      var successText: String? = null
      var failureText: String? = null
      try {
        val json = readUtf8WithLimit(app, uri, MAX_IMPORT_BYTES)
        val result = AiVoiceRegistry.importClonedVoicesJson(app, json)
        successText = if (result.overwrittenCount > 0) {
          getString(R.string.ai_tts_clone_imported_overwritten, result.importedCount, result.overwrittenCount)
        } else {
          getString(R.string.ai_tts_clone_imported, result.importedCount)
        }
      } catch (e: IOException) {
        failureText = e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.ai_tts_clone_import_failed)
      } catch (_: Exception) {
        failureText = getString(R.string.ai_tts_clone_import_failed)
      }
      runOnUiThread {
        if (destroyed.get() || isFinishing) return@runOnUiThread
        processing = false
        form.enableControls(true)
        refreshVoiceList()
        message(successText ?: failureText)
      }
    }, "ai-voice-import").start()
  }

  private fun readUtf8WithLimit(context: Context, uri: Uri, maxBytes: Int): String {
    val input = context.contentResolver.openInputStream(uri)
      ?: throw IOException(getString(R.string.ai_tts_clone_import_failed))
    return input.use { stream ->
      val out = java.io.ByteArrayOutputStream()
      val buf = ByteArray(16 * 1024)
      var total = 0
      while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes) {
          throw IOException(getString(R.string.ai_tts_clone_file_too_large))
        }
        out.write(buf, 0, n)
      }
      vn.nghetruyen.app.audio.localtts.VoiceTransfer.decode(out.toByteArray())
    }
  }

  @Deprecated("Deprecated in Java")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (requestCode == EXPORT_VOICES) {
      val singleId = pendingExportId
      val singleLabel = pendingExportLabel
      pendingExportId = null
      pendingExportLabel = null
      if (resultCode != RESULT_OK) return
      val uri = data?.data ?: return
      performExport(uri, singleId, singleLabel)
      return
    }
    if (requestCode == IMPORT_VOICES) {
      if (resultCode != RESULT_OK) return
      val uri = data?.data ?: return
      performImport(uri)
      return
    }
    if (requestCode != PICK_AUDIO || resultCode != RESULT_OK) return
    val uri = data?.data ?: return
    stopPlayback()
    beginSearch()
    val app = applicationContext
    Thread({
      val sample = try {
        AiVoiceCloner.copySample(app, uri) { !destroyed.get() && !stopSearch.get() }
      } catch (_: Exception) {
        null
      }
      val duration = try {
        sample?.takeUnless { stopSearch.get() }?.let { AiVoiceCloner.probeDurationSeconds(app, it) }
      } catch (_: Exception) {
        null
      }
      runOnUiThread {
        if (destroyed.get() || isFinishing) {
          AiVoiceCloner.deleteSample(sample)
          return@runOnUiThread
        }
        if (stopSearch.get() || sample == null || duration == null || !duration.isFinite() ||
          duration < AiVoiceCloner.MIN_REFERENCE_SECONDS) {
          AiVoiceCloner.deleteSample(sample)
          endSearch()
          form.pick.requestFocus()
          if (stopSearch.get()) return@runOnUiThread
          message(when {
            sample == null -> "Không sao chép được tệp mẫu. Hãy kiểm tra quyền đọc và dung lượng trống."
            duration == null -> "Không đọc được thời lượng tệp mẫu."
            else -> "Hãy chọn tệp âm thanh dài ít nhất 3 giây."
          })
          return@runOnUiThread
        }
        invalidateDraft()
        AiVoiceCloner.deleteSample(selectedUri)
        selectedUri = sample
        exactDuration = duration
        audioDurationSeconds = kotlin.math.ceil(duration).toInt()
        range = CloneRange(0, minOf(DEFAULT_MAX_SECONDS, audioDurationSeconds))
        form.display(range, audioDurationSeconds, exactDuration)
        form.showSample(true)
        automaticWindow = true
        ensureEncodedDraftThen { form.preview.requestFocus() }
      }
    }, "ai-voice-probe").start()
  }

  private fun onPreviewClicked() {
    if (processing) return
    val wasPlaying = previewing
    stopPlayback()
    if (wasPlaying) return
    val version = previewVersion
    previewWhenReady {
      ensureEncodedDraftThen { draftId -> if (version == previewVersion) playPreview(draftId) }
    }
  }

  private fun previewWhenReady(action: () -> Unit) {
    if (AiVoiceModels.isQualityInstalled(this, AiVoiceModels.CLONE_QUALITY)) {
      action()
    } else {
      pendingPreview = action
      AiVoiceModels.ensureQualityDownloading(this, AiVoiceModels.CLONE_QUALITY)
      ttsListener(AiVoiceModels.ttsState)
    }
  }

  private fun playPreview(voiceId: String) {
    val text = form.input.text.toString().trim().ifEmpty {
      getString(R.string.ai_tts_clone_preview_default)
    }
    val version = ++previewVersion
    previewing = true
    form.preview.text = "Dừng nghe thử"
    val completed: (Boolean) -> Unit = { success ->
      runOnUiThread {
        if (!destroyed.get() && !isFinishing && version == previewVersion) {
          previewing = false
          form.preview.text = "Nghe thử"
          if (!success) message("Không phát được giọng đã chọn. Hãy thử lại.")
        }
      }
    }
    AiTtsEngine.speakWithVoiceId(this, text, voiceId, AiVoiceModels.CLONE_QUALITY, stream = AudioManager.STREAM_MUSIC) { completed(it) }
  }

  private fun onSaveClicked() {
    if (processing || selectedUri == null) return
    stopPlayback()
    val input = EditText(this).apply {
      hint = "Nhập tên giọng"
      isSingleLine = true
      filters = arrayOf(InputFilter.LengthFilter(60))
    }
    val dialog = AlertDialog.Builder(this)
      .setView(input)
      .setPositiveButton(android.R.string.ok, null)
      .setNegativeButton(android.R.string.cancel, null)
      .show()
    input.requestFocus()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
      val name = input.text.toString().trim()
      try {
        AiVoiceRegistry.validateName(this, name)
      } catch (e: IOException) {
        input.error = e.message
        input.requestFocus()
        return@setOnClickListener
      }
      dialog.dismiss()
      ensureEncodedDraftThen { draftId ->
        try {
          AiVoiceRegistry.saveClonedDraft(this, draftId, name)
          encodedDraftId = null
          encodedConfigKey = null
          clearSample()
          form.input.setText("")
          refreshVoiceList()
          message(getString(R.string.ai_tts_clone_saved, name))
        } catch (_: Exception) {
          message("Không lưu được giọng nói. Hãy kiểm tra dung lượng trống và thử lại.")
        }
      }
    }
  }

  private fun beginSearch() {
    if (modal != null) return
    processing = true
    form.enableControls(false)
    stopSearch.set(false)
    modal = CloneProcessingDialog(this) { stopSearch.set(true) }.also { it.show() }
  }

  private fun endSearch() {
    val current = modal ?: return
    modal = null
    current.finish()
    processing = false
    form.enableControls(true)
  }

  private fun ensureEncodedDraftThen(onReady: (String) -> Unit) {
    val uri = selectedUri
    if (uri == null) {
      endSearch()
      message(getString(R.string.ai_tts_clone_need_file))
      return
    }
    if (!AiVoiceModels.isCloneReady(this)) {
      endSearch()
      requestCloneData()
      return
    }
    val key = currentConfigKey()
    val cached = encodedDraftId
    if (cached != null && encodedConfigKey == key) {
      endSearch()
      onReady(cached)
      return
    }
    invalidateDraft()
    beginSearch()

    val app = applicationContext
    val sStart = range.start.toDouble()
    val sEnd = if (automaticWindow) exactDuration else sampleEnd()
    val denoise = form.denoise.isChecked
    Thread({
      var result: CloneOptimizer.Winner? = null
      var failure: String? = null
      try {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        var last = -1
        result = CloneOptimizer.run(
          app, uri, sStart, sEnd, denoise,
          active = { !destroyed.get() && !stopSearch.get() },
          progress = { percent ->
            if (percent > last) {
              last = percent
              runOnUiThread {
                if (!destroyed.get() && !stopSearch.get()) modal?.bar?.progress = percent
              }
            }
          },
        )
      } catch (_: OutOfMemoryError) {
        failure = "Không đủ bộ nhớ. Hãy chọn đoạn ngắn hơn."
      } catch (e: Exception) {
        failure = when {
          !AiVoiceModels.isCloneReady(app) -> "Dữ liệu nhân bản bị lỗi. Hãy chọn lại tệp để tải lại dữ liệu."
          e is IllegalArgumentException -> "Cần ít nhất 3 giây tiếng nói rõ. Hãy chọn mẫu khác."
          e is CloneOptimizer.NoMatch -> "Không có bản đọc nào đạt yêu cầu. Hãy chọn mẫu khác."
          else -> "Không thể kiểm tra giọng. Hãy kiểm tra dữ liệu tải xuống và thử lại."
        }
      }
      runOnUiThread {
        if (destroyed.get() || isFinishing) {
          result?.let { discard(app, it.draftId) }
          return@runOnUiThread
        }
        endSearch()
        if (stopSearch.get() || currentConfigKey() != key) {
          result?.let { discard(app, it.draftId) }
          form.pick.requestFocus()
          return@runOnUiThread
        }
        if (result != null) {
          chosenAudio = result.preview
          encodedDraftId = result.draftId
          encodedConfigKey = key
          onReady(result.draftId)
        } else {
          form.pick.requestFocus()
          message(failure ?: "Không tạo được giọng nói.")
        }
      }
    }, "ai-voice-clone-encode").start()
  }

  private fun stopPreview() {
    if (previewing) {
      previewing = false
      previewVersion++
      AiTtsEngine.stopPreview()
      form.preview.text = "Nghe thử"
    }
  }

  private fun refreshVoiceList() {
    form.showSaved(savedVoices().isNotEmpty())
  }

  private fun onDeleteAllClicked() {
    if (processing) return
    val ids = savedVoices().map { it.id }.toSet()
    if (ids.isEmpty()) {
      form.showSaved(false)
      return
    }
    form.confirmDeleteAll(ids.size) {
      stopPlayback()
      processing = true
      form.enableControls(false)
      val app = applicationContext
      Thread({
        val result = runCatching { AiVoiceRegistry.deleteSavedClones(app, ids) }
        runOnUiThread {
          if (destroyed.get() || isFinishing) return@runOnUiThread
          processing = false
          form.enableControls(true)
          refreshVoiceList()
          val target = if (form.deleteAll.isShown) form.deleteAll else form.importVoices
          target.requestFocus()
          target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
          message(if (result.isSuccess) "Đã xóa ${ids.size} giọng đã nhân bản." else
            "Chưa xóa được tất cả giọng. Hãy kiểm tra lại danh sách.")
        }
      }, "ai-voice-delete").start()
    }
  }

  private fun showSavedVoices() {
    stopPlayback()
    val voices = savedVoices()
    if (voices.isEmpty()) {
      refreshVoiceList()
      message(getString(R.string.ai_tts_clone_empty))
      return
    }
    AlertDialog.Builder(this)
      .setTitle("Giọng đã lưu")
      .setItems(voices.map { it.label }.toTypedArray()) { _, index -> showVoiceActionsDialog(voices[index]) }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showVoiceActionsDialog(entry: AiVoiceRegistry.VoiceEntry) {
    val actions = arrayOf(
      getString(R.string.ai_tts_clone_preview_play),
      getString(R.string.ai_tts_clone_rename),
      getString(R.string.ai_tts_clone_export_one),
      getString(R.string.ai_tts_clone_delete),
    )
    AlertDialog.Builder(this)
      .setTitle(entry.label)
      .setItems(actions) { _, which ->
        when (which) {
          0 -> previewWhenReady { playPreview(entry.id) }
          1 -> showRenameDialog(entry)
          2 -> onExportSingleClicked(entry)
          3 -> showDeleteDialog(entry)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showRenameDialog(entry: AiVoiceRegistry.VoiceEntry) {
    val input = EditText(this).apply {
      isSingleLine = true
      setText(entry.label)
      setSelection(entry.label.length)
      filters = arrayOf(InputFilter.LengthFilter(60))
    }
    AlertDialog.Builder(this)
      .setTitle(R.string.ai_tts_clone_rename)
      .setView(input)
      .setPositiveButton(android.R.string.ok) { _, _ ->
        val nextName = input.text.toString().trim()
        try {
          AiVoiceRegistry.renameClonedVoice(this, entry.id, nextName)
          message(getString(R.string.ai_tts_clone_renamed, nextName))
          refreshVoiceList()
        } catch (e: Exception) {
          message(if (e is IOException && e.message?.startsWith("Tên giọng") == true) {
            e.message
          } else {
            "Không cập nhật được giọng nói. Hãy thử lại."
          })
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showDeleteDialog(entry: AiVoiceRegistry.VoiceEntry) {
    AlertDialog.Builder(this)
      .setTitle(R.string.ai_tts_clone_delete)
      .setMessage(getString(R.string.ai_tts_clone_delete_confirm, entry.label))
      .setPositiveButton(android.R.string.ok) { _, _ ->
        try {
          AiVoiceRegistry.deleteClonedVoice(this, entry.id)
          message(getString(R.string.ai_tts_clone_deleted, entry.label))
          refreshVoiceList()
          if (savedVoices().isEmpty()) {
            form.pick.requestFocus()
          }
        } catch (e: Exception) {
          message(if (e is IOException && e.message?.startsWith("Tên giọng") == true) {
            e.message
          } else {
            "Không cập nhật được giọng nói. Hãy thử lại."
          })
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  @Suppress("DEPRECATION")
  override fun onBackPressed() {
    if (modal != null) {
      stopSearch.set(true)
      return
    }
    super.onBackPressed()
  }

  override fun onStop() {
    previewVersion++
    stopPlayback()
    super.onStop()
  }

  override fun onDestroy() {
    destroyed.set(true)
    modal?.finish()
    modal = null
    stopPlayback()
    AiVoiceModels.removeTtsListener(ttsListener)
    AiVoiceCloner.deleteSample(selectedUri)
    invalidateDraft()
    AiVoiceModels.removeCloneListener(cloneStateListener)
    super.onDestroy()
  }
}
