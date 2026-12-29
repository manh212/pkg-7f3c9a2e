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
  private val sampleControls = listOf<View>(listen, remove, start, end, denoise, input, preview, save)

  init {
    orientation = VERTICAL
    val pad = (16 * resources.displayMetrics.density).toInt()
    setPadding(pad, pad, pad, pad)
    addView(pick, -1, -2)
    for (control in sampleControls) addView(control, -1, -2)
    addView(saved, -1, -2)
    saved.visibility = GONE
    showSample(false)
  }

  fun showSample(present: Boolean) {
    for (control in sampleControls) control.visibility = if (present) VISIBLE else GONE
  }

  fun enableControls(enabled: Boolean) {
    for (i in 0 until childCount) getChildAt(i).isEnabled = enabled
  }

  fun display(range: CloneRange, duration: Int) {
    start.max = duration - AiVoiceCloner.MIN_REFERENCE_SECONDS
    end.max = duration
    if (Build.VERSION.SDK_INT >= 26) end.min = AiVoiceCloner.MIN_REFERENCE_SECONDS
    fun update(slider: SeekBar, label: String, seconds: Int) {
      slider.keyProgressIncrement = 1
      slider.progress = seconds
      if (Build.VERSION.SDK_INT >= 30) {
        slider.contentDescription = label
        slider.stateDescription = "$seconds giây"
      } else {
        slider.contentDescription = "$label, $seconds giây"
      }
    }
    update(start, "Điểm bắt đầu", range.start)
    update(end, "Điểm kết thúc", range.end)
  }
}

class AiVoiceCloneActivity : Activity() {
  companion object {
    const val EXTRA_DONGLAO = "donglao_clone"
    const val EXTRA_QUALITY = "ai_voice_clone_quality"
    private const val PICK_AUDIO = 101
    private const val DEFAULT_MAX_SECONDS = AiVoiceCloner.MAX_REFERENCE_SECONDS // 30
  }

  private val dongLao by lazy { intent.getBooleanExtra(EXTRA_DONGLAO, false) }
  private val dongPreview = DongLaoPreview()
  private val selectedQuality by lazy {
    InternalAiTts.clampQuality(intent.getIntExtra(EXTRA_QUALITY, InternalAiTts.getGlobalQuality(this)))
  }
  private var previewVersion = 0
  private val destroyed = AtomicBoolean(false)
  @Volatile private var processing = false
  @Volatile private var previewing = false
  private var pendingPickAfterDownload = false
  private var selectedUri: Uri? = null
  private var audioDurationSeconds = DEFAULT_MAX_SECONDS
  private var range = CloneRange(0, DEFAULT_MAX_SECONDS)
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
    if (dongLao && !DongLaoEncoder.allowed(this)) {
      finish()
      return
    }
    if (!dongLao) AiVoiceCloner.cleanStaleDrafts(this)

    form = CloneForm(this)
    setContentView(ScrollView(this).apply { addView(form) })
    form.pick.setOnClickListener { onPickAudioClicked() }
    form.listen.setOnClickListener { listenToSample() }
    form.remove.setOnClickListener { clearSample() }
    form.preview.setOnClickListener { onPreviewClicked() }
    form.save.setOnClickListener { onSaveClicked() }
    form.saved.setOnClickListener { showSavedVoices() }
    fun move(seconds: Int, start: Boolean) {
      val next = range.move(seconds, start, audioDurationSeconds)
      if (next != range) {
        stopPlayback()
        invalidateDraft()
        range = next
      }
      form.display(range, audioDurationSeconds)
    }
    form.start.onMove = { move(it, true) }
    form.end.onMove = { move(it, false) }
    form.denoise.setOnCheckedChangeListener { _, _ ->
      stopPlayback()
      invalidateDraft()
    }
    if (dongLao) {
      refreshVoiceList()
      if (!DongLaoEncoder.ready(this)) confirmDongLaoDownload(false)
      return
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

  private fun confirmDongLaoDownload(pick: Boolean) {
    com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.confirmAction(
      this, "Nhân bản giọng DongLao-TTS", 312.0,
    ) {
      if (processing || !DongLaoEncoder.allowed(this)) return@confirmAction
      processing = true
      form.enableControls(false)
      message("Đang tải bộ mã hóa DongLao-TTS…")
      val app = applicationContext
      Thread({
        val ok = runCatching { DongLaoEncoder.download(app) { !destroyed.get() } }.isSuccess
        runOnUiThread {
          if (destroyed.get() || isFinishing) return@runOnUiThread
          processing = false
          form.enableControls(true)
          if (!ok) message("Không tải được bộ mã hóa. Hãy kiểm tra kết nối và dung lượng trống.")
          else if (pick && DongLaoEncoder.allowed(this)) pickAudio()
          else message("Đã tải bộ mã hóa DongLao-TTS.")
        }
      }, "donglao-encoder-download").start()
    }
  }

  private fun discard(context: Context, id: String) {
    if (dongLao) DongLaoVoices.discard(id) else AiVoiceCloner.discardDraft(context, id)
  }

  private fun savedVoices() =
    if (dongLao) DongLaoVoices.list(this) else AiVoiceRegistry.clonedVoices(this)

  private fun message(text: CharSequence?) {
    if (!text.isNullOrBlank()) Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
  }

  private fun currentConfigKey() = "${selectedUri}|${range.start}|${range.end}|${form.denoise.isChecked}"

  private fun invalidateDraft() {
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
    if (dongLao) {
      if (!DongLaoEncoder.allowed(this)) finish()
      else if (DongLaoEncoder.ready(this)) pickAudio()
      else confirmDongLaoDownload(true)
      return
    }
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
      val left = runCatching { range.end * 1000L - active.currentPosition }.getOrDefault(0L)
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
            if (Build.VERSION.SDK_INT >= 26) mp.seekTo(range.start * 1000L, MediaPlayer.SEEK_CLOSEST)
            else mp.seekTo(range.start * 1000)
          } catch (_: IllegalStateException) { failed() }
        }
      }
      active.setDataSource(this, uri)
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

  @Deprecated("Deprecated in Java")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (requestCode != PICK_AUDIO || resultCode != RESULT_OK) return
    val uri = data?.data ?: return
    stopPlayback()
    processing = true
    form.enableControls(false)
    val app = applicationContext
    Thread({
      val sample = try {
        AiVoiceCloner.copySample(app, uri) { !destroyed.get() }
      } catch (_: Exception) {
        null
      }
      val duration = sample?.let { AiVoiceCloner.probeDurationSeconds(app, it) }
      runOnUiThread {
        if (destroyed.get() || isFinishing) {
          AiVoiceCloner.deleteSample(sample)
          return@runOnUiThread
        }
        processing = false
        form.enableControls(true)
        if (sample == null || duration == null || duration < AiVoiceCloner.MIN_REFERENCE_SECONDS) {
          AiVoiceCloner.deleteSample(sample)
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
        audioDurationSeconds = floor(duration).toInt()
        range = CloneRange(0, minOf(DEFAULT_MAX_SECONDS, audioDurationSeconds))
        form.display(range, audioDurationSeconds)
        form.showSample(true)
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
    if (dongLao || AiVoiceModels.isQualityInstalled(this, AiVoiceModels.CLONE_QUALITY)) {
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
    if (dongLao) dongPreview.play(this, text, voiceId, completed)
    else AiTtsEngine.speakWithVoiceId(this, text, voiceId, AiVoiceModels.CLONE_QUALITY, stream = AudioManager.STREAM_MUSIC) { completed(it) }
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
        if (dongLao) DongLaoVoices.validate(this, name) else AiVoiceRegistry.validateName(this, name)
      } catch (e: IOException) {
        input.error = e.message
        input.requestFocus()
        return@setOnClickListener
      }
      dialog.dismiss()
      ensureEncodedDraftThen { draftId ->
        try {
          if (dongLao) DongLaoVoices.save(this, draftId, name) else AiVoiceRegistry.saveClonedDraft(this, draftId, name)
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

  private fun ensureEncodedDraftThen(onReady: (String) -> Unit) {
    val uri = selectedUri
    if (uri == null) {
      message(getString(R.string.ai_tts_clone_need_file))
      return
    }
    if (dongLao && !DongLaoEncoder.ready(this)) {
      confirmDongLaoDownload(false)
      return
    }
    if (!dongLao && !AiVoiceModels.isCloneReady(this)) {
      requestCloneData()
      return
    }
    val key = currentConfigKey()
    val cached = encodedDraftId
    if (cached != null && encodedConfigKey == key) {
      onReady(cached)
      return
    }
    invalidateDraft()
    processing = true
    form.enableControls(false)

    val app = applicationContext
    val sStart = range.start.toFloat()
    val sEnd = range.end.toFloat()
    val denoise = form.denoise.isChecked
    Thread({
      var result: AiVoiceCloner.ClonedDraft? = null
      var failure: String? = null
      var stage = "Đang chuẩn bị dữ liệu giọng nói…"
      try {
        result = if (dongLao) DongLaoEncoder.encode(
          app, uri, sStart.toInt(), sEnd.toInt(), denoise, { !destroyed.get() }, { stage = it },
        ) else AiVoiceCloner.encodeFromUri(
          context = app,
          uri = uri,
          startSeconds = sStart,
          endSeconds = sEnd,
          denoise = denoise,
          isActive = { !destroyed.get() },
          onStage = { stage = it },
        )
      } catch (_: OutOfMemoryError) {
        failure = "Không đủ bộ nhớ. Hãy chọn đoạn ngắn hơn."
      } catch (e: Exception) {
        failure = when {
          (if (dongLao) !DongLaoEncoder.ready(app) else !AiVoiceModels.isCloneReady(app)) -> "Dữ liệu nhân bản bị lỗi. Hãy chọn lại tệp để tải lại dữ liệu."
          e is IllegalArgumentException -> "Mẫu không hợp lệ. Hãy chọn đoạn có tiếng nói rõ từ 3 đến 30 giây."
          else -> "Không hoàn tất được bước «${stage.trimEnd('…')}». Hãy thử lại với mẫu khác."
        }
      }
      runOnUiThread {
        if (destroyed.get() || isFinishing) {
          result?.let { discard(app, it.draftId) }
          return@runOnUiThread
        }
        processing = false
        form.enableControls(true)
        if (result != null) {
          encodedDraftId = result.draftId
          encodedConfigKey = key
          onReady(result.draftId)
        } else {
          message(failure ?: "Không tạo được giọng nói.")
        }
      }
    }, "ai-voice-clone-encode").start()
  }

  private fun stopPreview() {
    if (previewing) {
      previewing = false
      previewVersion++
      if (dongLao) dongPreview.stop() else AiTtsEngine.stop()
      form.preview.text = "Nghe thử"
    }
  }

  private fun refreshVoiceList() {
    form.saved.visibility = if (savedVoices().isEmpty()) View.GONE else View.VISIBLE
  }

  private fun showSavedVoices() {
    stopPlayback()
    val voices = savedVoices()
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
      getString(R.string.ai_tts_clone_delete),
    )
    AlertDialog.Builder(this)
      .setTitle(entry.label)
      .setItems(actions) { _, which ->
        when (which) {
          0 -> previewWhenReady { playPreview(entry.id) }
          1 -> showRenameDialog(entry)
          2 -> showDeleteDialog(entry)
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
          if (dongLao) DongLaoVoices.save(this, entry.id, nextName, true)
          else AiVoiceRegistry.renameClonedVoice(this, entry.id, nextName)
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
          if (dongLao) DongLaoVoices.delete(this, entry.id) else AiVoiceRegistry.deleteClonedVoice(this, entry.id)
          message(getString(R.string.ai_tts_clone_deleted, entry.label))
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

  override fun onStop() {
    previewVersion++
    stopPlayback()
    super.onStop()
  }

  override fun onDestroy() {
    destroyed.set(true)
    stopPlayback()
    dongPreview.close()
    if (!dongLao) AiVoiceModels.removeTtsListener(ttsListener)
    AiVoiceCloner.deleteSample(selectedUri)
    invalidateDraft()
    if (!dongLao) AiVoiceModels.removeCloneListener(cloneStateListener)
    super.onDestroy()
  }
}
