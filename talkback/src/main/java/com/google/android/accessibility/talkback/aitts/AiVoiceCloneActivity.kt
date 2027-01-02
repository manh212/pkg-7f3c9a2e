package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.accessibility.talkback.R
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal class CloneForm(context: Context) : LinearLayout(context) {
  private fun button(label: String) = Button(context).apply {
    text = label
    isAllCaps = false
  }

  val pick = button("Thêm mẫu âm thanh")
  val listen = button("Nghe mẫu âm thanh hiện tại")
  val remove = button("Xóa mẫu âm thanh")
  val options = RadioGroup(context).apply {
    orientation = RadioGroup.VERTICAL
    visibility = GONE
  }
  val selectedIndex: Int
    get() = (0 until options.childCount).firstOrNull { options.getChildAt(it).id == options.checkedRadioButtonId } ?: -1

  fun setOptions(scores: List<Double>, labels: List<String> = emptyList()) {
    require(scores.size <= 5)
    options.clearCheck()
    options.removeAllViews()
    for ((index, score) in scores.withIndex()) {
      val percent = String.format(java.util.Locale.forLanguageTag("vi-VN"), "%.1f", score.coerceIn(0.0, 1.0) * 100)
      val name = labels.getOrNull(index).orEmpty().ifBlank { "Cấu hình ${index + 1}" }
      options.addView(RadioButton(context).apply {
        id = View.generateViewId()
        text = "$name, độ giống ước tính $percent%"
        minimumHeight = (48 * resources.displayMetrics.density).toInt()
        isSaveEnabled = false
      }, -1, -2)
    }
    val state = if (scores.isEmpty()) GONE else VISIBLE
    for (view in listOf(options, input, preview, save)) view.visibility = state
    if (scores.isNotEmpty()) options.check(options.getChildAt(0).id)
  }

  val input = EditText(context).apply {
    hint = "Văn bản nghe thử"
    maxLines = 3
  }
  val preview = button("Nghe thử")
  val save = button("Áp dụng")
  val saved = button("Giọng đã lưu")
  val exportAll = button(context.getString(R.string.ai_tts_clone_export_all))
  val deleteAll = button("Xóa tất cả giọng đã nhân bản")
  val importVoices = button(context.getString(R.string.ai_tts_clone_import))
  private val sampleControls = listOf<View>(listen, remove, input, options, preview, save)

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
    for (control in listOf(listen, remove)) control.visibility = if (present) VISIBLE else GONE
    setOptions(emptyList())
  }

  fun enableControls(enabled: Boolean) {
    for (i in 0 until childCount) getChildAt(i).isEnabled = enabled
    for (i in 0 until options.childCount) options.getChildAt(i).isEnabled = enabled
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

    internal fun buildExportFileName(label: String): String {
      val clean = label.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "-")
        .trim('-', '.')
        .take(48)
      return (if (clean.isEmpty()) "giong-nhan-ban" else clean) + ".json"
    }
  }

  private var previewVersion = 0
  private val destroyed = AtomicBoolean(false)
  @Volatile private var processing = false
  @Volatile private var previewing = false
  private var pendingPickAfterDownload = false
  private var pendingExportId: String? = null
  private var pendingExportLabel: String? = null
  private var selectedUri: Uri? = null
  private val stopSearch = AtomicBoolean(false)
  private var modal: CloneProcessingDialog? = null
  private var winners = emptyList<CloneOptimizer.Winner>()
  private fun selected() = winners.getOrNull(form.selectedIndex)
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

  private val cloneJobListener: (VoiceCloneService.State) -> Unit = { state ->
    if (!destroyed.get() && !isFinishing) {
      syncCloneJobState(state)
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
    if (VoiceCloneService.state is VoiceCloneService.State.Idle) {
      AiVoiceCloner.cleanStaleDrafts(this)
    }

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
    form.options.setOnCheckedChangeListener { _, _ -> stopPlayback() }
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

  private fun discardOptions(savedId: String? = null) {
    val old = winners
    winners = emptyList()
    for (item in old) {
      if (item.draftId != savedId) discard(this, item.draftId)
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

  private fun clearSample(savedId: String? = null) {
    stopPlayback()
    discardOptions(savedId)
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
    active.release()
    form.listen.text = "Nghe mẫu âm thanh hiện tại"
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
      val chosen = selected()?.preview
      val active = MediaPlayer()
      player = active
      form.listen.text = "Dừng nghe mẫu âm thanh"
      active.setOnErrorListener { mp, _, _ ->
        if (player === mp) failed()
        true
      }
      active.setOnCompletionListener { if (player === it) stopSample() }
      active.setOnPreparedListener { mp ->
        if (player === mp) {
          try { mp.start() } catch (_: IllegalStateException) { failed() }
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
        discardOptions()
        AiVoiceCloner.deleteSample(selectedUri)
        selectedUri = sample
        form.showSample(true)
        search(sample, duration)
      }
    }, "ai-voice-probe").start()
  }

  private fun onPreviewClicked() {
    if (processing) return
    val wasPlaying = previewing
    stopPlayback()
    if (wasPlaying) return
    val choice = selected() ?: return
    val version = previewVersion
    previewWhenReady {
      if (version == previewVersion && selected() === choice) playPreview(choice.draftId)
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
    val choice = selected() ?: return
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
      if (selected() !== choice) return@setOnClickListener
      try {
        AiVoiceRegistry.saveClonedDraft(this, choice.draftId, name)
        dialog.dismiss()
        clearSample(choice.draftId)
        form.input.setText("")
        refreshVoiceList()
        message(getString(R.string.ai_tts_clone_saved, name))
      } catch (_: Exception) {
        message("Không lưu được giọng nói. Hãy kiểm tra dung lượng trống và thử lại.")
      }
    }
  }

  private fun beginSearch() {
    if (modal != null) return
    processing = true
    form.enableControls(false)
    stopSearch.set(false)
    modal = CloneProcessingDialog(this) {
      stopSearch.set(true)
      VoiceCloneService.cancel(this)
    }.also { it.show() }
  }

  private fun endSearch() {
    val current = modal ?: return
    modal = null
    current.finish()
    processing = false
    form.enableControls(true)
  }

  private fun search(uri: Uri, duration: Double) {
    VoiceCloneService.start(this, uri, duration)
  }

  private fun syncCloneJobState(state: VoiceCloneService.State) {
    when (state) {
      is VoiceCloneService.State.Running -> {
        if (selectedUri != state.sampleUri) {
          selectedUri = state.sampleUri
          form.showSample(true)
        }
        beginSearch()
        modal?.bar?.progress = state.progress
      }
      is VoiceCloneService.State.Completed -> {
        selectedUri = state.sampleUri
        form.showSample(true)
        winners = state.winners
        form.setOptions(state.winners.map { it.similarity }, state.winners.map { it.label })
        endSearch()
        VoiceCloneService.consumeResult(this)
        if (state.winners.isNotEmpty()) {
          val first = form.options.getChildAt(0)
          first.requestFocus()
          first.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
      }
      is VoiceCloneService.State.Failed -> {
        selectedUri = state.sampleUri
        form.showSample(true)
        endSearch()
        VoiceCloneService.consumeResult(this)
        form.pick.requestFocus()
        message(state.message)
      }
      is VoiceCloneService.State.Cancelled -> {
        endSearch()
        VoiceCloneService.consumeResult(this)
        if (winners.isEmpty()) {
          selectedUri = null
          form.showSample(false)
        }
        form.pick.requestFocus()
      }
      is VoiceCloneService.State.Idle -> Unit
    }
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
    val uploadedServerId = CommunityVoiceClient.getUploadedServerId(this, entry.id)
    val serverActionLabel = if (uploadedServerId == null) {
      getString(R.string.ai_tts_community_upload_action)
    } else {
      getString(R.string.ai_tts_community_delete_server_action)
    }
    val actions = arrayOf(
      getString(R.string.ai_tts_clone_preview_play),
      getString(R.string.ai_tts_clone_rename),
      getString(R.string.ai_tts_clone_export_one),
      serverActionLabel,
      getString(R.string.ai_tts_clone_delete),
    )
    AlertDialog.Builder(this)
      .setTitle(entry.label)
      .setItems(actions) { _, which ->
        when (which) {
          0 -> previewWhenReady { playPreview(entry.id) }
          1 -> showRenameDialog(entry)
          2 -> onExportSingleClicked(entry)
          3 -> if (uploadedServerId == null) {
            showUploadToServerDialog(entry)
          } else {
            showDeleteFromServerDialog(entry, uploadedServerId)
          }
          4 -> showDeleteDialog(entry)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showUploadToServerDialog(entry: AiVoiceRegistry.VoiceEntry) {
    val dp = resources.displayMetrics.density
    val pad = (16 * dp).toInt()
    val container = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(pad, (8 * dp).toInt(), pad, pad)
    }
    val nameView = TextView(this).apply {
      text = getString(R.string.ai_tts_community_upload_voice_name, entry.label)
      textSize = 15f
      setPadding(0, 0, 0, (10 * dp).toInt())
    }
    container.addView(nameView)

    val genderLabel = TextView(this).apply {
      text = getString(R.string.ai_tts_community_gender_label)
      textSize = 14f
    }
    container.addView(genderLabel)

    val genderGroup = RadioGroup(this).apply {
      orientation = RadioGroup.HORIZONTAL
      setPadding(0, (4 * dp).toInt(), 0, (10 * dp).toInt())
    }
    val maleRadio = RadioButton(this).apply {
      id = View.generateViewId()
      text = getString(R.string.ai_tts_community_gender_male)
    }
    val femaleRadio = RadioButton(this).apply {
      id = View.generateViewId()
      text = getString(R.string.ai_tts_community_gender_female)
    }
    genderGroup.addView(maleRadio)
    genderGroup.addView(femaleRadio)
    container.addView(genderGroup)

    val regionLabel = TextView(this).apply {
      text = getString(R.string.ai_tts_community_region_label)
      textSize = 14f
    }
    container.addView(regionLabel)

    val regionGroup = RadioGroup(this).apply {
      orientation = RadioGroup.VERTICAL
      setPadding(0, (4 * dp).toInt(), 0, (10 * dp).toInt())
    }
    val northRadio = RadioButton(this).apply {
      id = View.generateViewId()
      text = getString(R.string.ai_tts_community_region_north)
    }
    val centralRadio = RadioButton(this).apply {
      id = View.generateViewId()
      text = getString(R.string.ai_tts_community_region_central)
    }
    val southRadio = RadioButton(this).apply {
      id = View.generateViewId()
      text = getString(R.string.ai_tts_community_region_south)
    }
    regionGroup.addView(northRadio)
    regionGroup.addView(centralRadio)
    regionGroup.addView(southRadio)
    container.addView(regionGroup)

    val descriptionHeading = TextView(this).apply {
      text = getString(R.string.ai_tts_community_description_label)
      textSize = 14f
    }
    container.addView(descriptionHeading)

    val counterView = TextView(this).apply {
      text = getString(
        R.string.ai_tts_community_description_counter,
        0,
        CommunityVoiceClient.MIN_DESCRIPTION_LENGTH,
        CommunityVoiceClient.MAX_DESCRIPTION_LENGTH,
      )
      textSize = 13f
      setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
    }
    container.addView(counterView)

    val input = EditText(this).apply {
      hint = getString(
        R.string.ai_tts_community_description_hint,
        CommunityVoiceClient.MIN_DESCRIPTION_LENGTH,
      )
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
      minLines = 3
      maxLines = 6
      filters = arrayOf(InputFilter.LengthFilter(CommunityVoiceClient.MAX_DESCRIPTION_LENGTH))
    }
    input.addTextChangedListener(object : TextWatcher {
      override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
      override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
      override fun afterTextChanged(s: Editable?) {
        val len = s?.toString()?.trim()?.length ?: 0
        if (input.error != null && len >= CommunityVoiceClient.MIN_DESCRIPTION_LENGTH) {
          input.error = null
        }
        counterView.text = getString(
          R.string.ai_tts_community_description_counter,
          len,
          CommunityVoiceClient.MIN_DESCRIPTION_LENGTH,
          CommunityVoiceClient.MAX_DESCRIPTION_LENGTH,
        )
      }
    })
    container.addView(input, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    val errorView = TextView(this).apply {
      textSize = 13f
      accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
      setPadding(0, (6 * dp).toInt(), 0, 0)
    }
    container.addView(errorView)

    val scroll = ScrollView(this).apply {
      addView(container, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    val dialog = AlertDialog.Builder(this)
      .setTitle(R.string.ai_tts_community_upload_action)
      .setView(scroll)
      .setPositiveButton(R.string.ai_tts_community_upload_save, null)
      .setNegativeButton(android.R.string.cancel, null)
      .show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
      val selectedGender = when (genderGroup.checkedRadioButtonId) {
        maleRadio.id -> CommunityVoiceClient.GENDER_MALE
        femaleRadio.id -> CommunityVoiceClient.GENDER_FEMALE
        else -> ""
      }
      val selectedRegion = when (regionGroup.checkedRadioButtonId) {
        northRadio.id -> CommunityVoiceClient.REGION_NORTH
        centralRadio.id -> CommunityVoiceClient.REGION_CENTRAL
        southRadio.id -> CommunityVoiceClient.REGION_SOUTH
        else -> ""
      }
      val gender = try {
        CommunityVoiceClient.validateGender(selectedGender)
      } catch (e: IOException) {
        errorView.text = e.message
        maleRadio.requestFocus()
        return@setOnClickListener
      }
      val region = try {
        CommunityVoiceClient.validateRegion(selectedRegion)
      } catch (e: IOException) {
        errorView.text = e.message
        northRadio.requestFocus()
        return@setOnClickListener
      }
      val description = try {
        CommunityVoiceClient.validateDescription(input.text.toString())
      } catch (e: IOException) {
        errorView.text = e.message
        input.error = e.message
        input.requestFocus()
        return@setOnClickListener
      }
      input.error = null
      errorView.text = ""
      dialog.dismiss()
      message(getString(R.string.ai_tts_community_uploading, entry.label))
      val app = applicationContext
      Thread({
        val result = runCatching {
          val json = AiVoiceRegistry.exportClonedVoiceJson(app, entry.id)
          CommunityVoiceClient.uploadVoice(
            app,
            entry.id,
            entry.label,
            gender,
            region,
            description,
            json,
          )
        }
        runOnUiThread {
          if (destroyed.get() || isFinishing) return@runOnUiThread
          result.onSuccess {
            message(getString(R.string.ai_tts_community_uploaded, entry.label))
          }.onFailure { err ->
            message(err.message?.takeIf { it.isNotBlank() }
              ?: getString(R.string.ai_tts_community_upload_failed))
          }
        }
      }, "ai-community-voice-upload").start()
    }
  }

  private fun showDeleteFromServerDialog(entry: AiVoiceRegistry.VoiceEntry, serverId: String) {
    AlertDialog.Builder(this)
      .setTitle(R.string.ai_tts_community_delete_server_action)
      .setMessage(getString(R.string.ai_tts_community_delete_server_confirm, entry.label))
      .setPositiveButton(android.R.string.ok) { _, _ ->
        message(getString(R.string.ai_tts_community_deleting_server, entry.label))
        val app = applicationContext
        Thread({
          val result = runCatching {
            CommunityVoiceClient.deleteUploadedVoice(app, entry.id, serverId)
          }
          runOnUiThread {
            if (destroyed.get() || isFinishing) return@runOnUiThread
            result.onSuccess {
              message(getString(R.string.ai_tts_community_deleted_server, entry.label))
            }.onFailure { err ->
              message(err.message?.takeIf { it.isNotBlank() }
                ?: getString(R.string.ai_tts_community_delete_server_failed))
            }
          }
        }, "ai-community-voice-delete").start()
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

  override fun onStart() {
    super.onStart()
    VoiceCloneService.addListener(cloneJobListener)
    syncCloneJobState(VoiceCloneService.state)
  }

  override fun onStop() {
    VoiceCloneService.removeListener(cloneJobListener)
    previewVersion++
    stopPlayback()
    super.onStop()
  }

  override fun onDestroy() {
    destroyed.set(true)
    VoiceCloneService.removeListener(cloneJobListener)
    modal?.finish()
    modal = null
    stopPlayback()
    AiVoiceModels.removeTtsListener(ttsListener)
    if (isFinishing && !VoiceCloneService.isRunning()) {
      AiVoiceCloner.deleteSample(selectedUri)
      discardOptions()
    }
    AiVoiceModels.removeCloneListener(cloneStateListener)
    super.onDestroy()
  }
}
