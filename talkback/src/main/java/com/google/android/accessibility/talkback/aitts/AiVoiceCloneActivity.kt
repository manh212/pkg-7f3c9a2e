package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.database.Cursor
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputFilter
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.output.InternalAiTts
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Clean Voice Cloning screen:
 * 1. "Thêm tệp âm thanh" button (default 30s selection window).
 * 2. Two trim sliders (Start second -> End second, default 0 to 30s) placed BEFORE noise reduction.
 * 3. Noise reduction toggle switch ("Lọc ồn").
 * 4. Preview text input + "Nghe thử" button.
 * 5. Voice name input + "Lưu giọng" button.
 * 6. Saved cloned voices list (Preview, Rename, Delete).
 */
class AiVoiceCloneActivity : Activity() {
  companion object {
    private const val PICK_AUDIO = 101
    private const val DEFAULT_MAX_SECONDS = AiVoiceCloner.MAX_REFERENCE_SECONDS // 30
    private const val MIN_WINDOW_SECONDS = AiVoiceCloner.MIN_REFERENCE_SECONDS // 3
  }

  private val destroyed = AtomicBoolean(false)
  @Volatile private var processing = false
  @Volatile private var previewing = false
  private var pendingPickAfterDownload = false
  private var lastAnnouncedMilestone = -1

  private var selectedUri: Uri? = null
  private var selectedFileName: String? = null
  private var audioDurationSeconds: Int = DEFAULT_MAX_SECONDS
  private var startSec: Int = 0
  private var endSec: Int = DEFAULT_MAX_SECONDS
  private var denoiseEnabled: Boolean = true
  private var updatingSliders = false

  // Cached encoded draft matching (selectedUri, startSec, endSec, denoiseEnabled)
  private var encodedDraftId: String? = null
  private var encodedConfigKey: String? = null

  private lateinit var pickButton: Button
  private lateinit var statusView: TextView
  private lateinit var startLabel: TextView
  private lateinit var startSeek: SeekBar
  private lateinit var endLabel: TextView
  private lateinit var endSeek: SeekBar
  private lateinit var denoiseSwitch: Switch
  private lateinit var previewInput: EditText
  private lateinit var previewButton: Button
  private lateinit var nameInput: EditText
  private lateinit var saveButton: Button
  private lateinit var listContainer: LinearLayout

  private val cloneStateListener: (AiVoiceModels.DownloadState) -> Unit = { state ->
    if (!destroyed.get() && !isFinishing) {
      handleCloneModelState(state)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = getString(R.string.ai_tts_clone_title)
    AiVoiceCloner.cleanStaleDrafts(this)

    val pad = (16 * resources.displayMetrics.density).toInt()
    val halfPad = pad / 2
    val scroll = ScrollView(this)
    val body = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(pad, pad, pad, pad)
    }
    scroll.addView(body)
    setContentView(scroll)

    // 1. Add audio file button
    pickButton = Button(this).apply {
      text = getString(R.string.ai_tts_clone_add_file)
      isAllCaps = false
      setOnClickListener { onPickAudioClicked() }
    }
    body.addView(pickButton, LinearLayout.LayoutParams(-1, -2))

    // Live status view
    statusView = TextView(this).apply {
      textSize = 15f
      accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
      setPadding(0, halfPad, 0, halfPad)
    }
    body.addView(statusView, LinearLayout.LayoutParams(-1, -2))

    // 2. Two trim sliders (Start second -> End second, default 0..30s) BEFORE noise reduction
    startLabel = TextView(this).apply {
      textSize = 15f
      setPadding(0, halfPad / 2, 0, 0)
    }
    startSeek = SeekBar(this).apply {
      id = View.generateViewId()
      max = DEFAULT_MAX_SECONDS
      progress = startSec
      setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
          if (updatingSliders) return
          onStartSliderChanged(progress)
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
      })
    }
    startLabel.labelFor = startSeek.id
    body.addView(startLabel)
    body.addView(startSeek, LinearLayout.LayoutParams(-1, -2))

    endLabel = TextView(this).apply {
      textSize = 15f
      setPadding(0, halfPad / 2, 0, 0)
    }
    endSeek = SeekBar(this).apply {
      id = View.generateViewId()
      max = DEFAULT_MAX_SECONDS
      progress = endSec
      setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
          if (updatingSliders) return
          onEndSliderChanged(progress)
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
      })
    }
    endLabel.labelFor = endSeek.id
    body.addView(endLabel)
    body.addView(endSeek, LinearLayout.LayoutParams(-1, -2))
    refreshSliderLabels()

    // 3. Noise reduction toggle switch
    denoiseSwitch = Switch(this).apply {
      text = getString(R.string.ai_tts_clone_denoise)
      textSize = 15f
      isChecked = denoiseEnabled
      setPadding(0, halfPad, 0, halfPad)
      setOnCheckedChangeListener { _, isChecked ->
        denoiseEnabled = isChecked
        invalidateDraft()
      }
    }
    body.addView(denoiseSwitch, LinearLayout.LayoutParams(-1, -2))

    // 4. Preview text input + Preview button
    val previewLabel = TextView(this).apply {
      text = getString(R.string.ai_tts_clone_preview_label)
      textSize = 15f
    }
    previewInput = EditText(this).apply {
      id = View.generateViewId()
      setText(getString(R.string.ai_tts_clone_preview_default))
      maxLines = 3
    }
    previewLabel.labelFor = previewInput.id
    body.addView(previewLabel)
    body.addView(previewInput, LinearLayout.LayoutParams(-1, -2))

    previewButton = Button(this).apply {
      text = getString(R.string.ai_tts_clone_preview_play)
      isAllCaps = false
      setOnClickListener { onPreviewClicked() }
    }
    body.addView(previewButton, LinearLayout.LayoutParams(-1, -2))

    // 5. Voice name input + Save button
    val nameLabel = TextView(this).apply {
      text = getString(R.string.ai_tts_clone_name_label)
      textSize = 15f
      setPadding(0, halfPad, 0, 0)
    }
    nameInput = EditText(this).apply {
      id = View.generateViewId()
      isSingleLine = true
      hint = getString(R.string.ai_tts_clone_name_label)
      filters = arrayOf(InputFilter.LengthFilter(60))
    }
    nameLabel.labelFor = nameInput.id
    body.addView(nameLabel)
    body.addView(nameInput, LinearLayout.LayoutParams(-1, -2))

    saveButton = Button(this).apply {
      text = getString(R.string.ai_tts_clone_save)
      isAllCaps = false
      setOnClickListener { onSaveClicked() }
    }
    body.addView(saveButton, LinearLayout.LayoutParams(-1, -2))

    // 6. Saved cloned voices list
    body.addView(TextView(this).apply {
      text = getString(R.string.ai_tts_clone_list_heading)
      textSize = 17f
      setPadding(0, pad, 0, pad / 3)
    })

    listContainer = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
    }
    body.addView(listContainer, LinearLayout.LayoutParams(-1, -2))

    AiVoiceModels.addCloneListener(cloneStateListener)
    if (AiVoiceModels.cloneState is AiVoiceModels.DownloadState.Downloading) {
      handleCloneModelState(AiVoiceModels.cloneState)
    }
    val selectedQuality = InternalAiTts.getGlobalQuality(this)
    if (!AiVoiceModels.isQualityInstalled(this, selectedQuality)) {
      AiVoiceModels.ensureQualityDownloading(this, selectedQuality)
    }
    refreshVoiceList()
  }

  private fun currentConfigKey(): String =
    "${selectedUri?.toString().orEmpty()}|$startSec|$endSec|$denoiseEnabled"

  private fun invalidateDraft() {
    val old = encodedDraftId
    encodedDraftId = null
    encodedConfigKey = null
    if (old != null) {
      AiVoiceCloner.discardDraft(this, old)
    }
  }

  private fun onStartSliderChanged(rawStart: Int) {
    val maxDur = audioDurationSeconds.coerceAtLeast(MIN_WINDOW_SECONDS)
    var nextStart = rawStart.coerceIn(0, (maxDur - MIN_WINDOW_SECONDS).coerceAtLeast(0))
    var nextEnd = endSec
    if (nextEnd - nextStart < MIN_WINDOW_SECONDS) {
      nextEnd = (nextStart + MIN_WINDOW_SECONDS).coerceAtMost(maxDur)
      nextStart = (nextEnd - MIN_WINDOW_SECONDS).coerceAtLeast(0)
    } else if (nextEnd - nextStart > DEFAULT_MAX_SECONDS) {
      nextEnd = (nextStart + DEFAULT_MAX_SECONDS).coerceAtMost(maxDur)
    }
    startSec = nextStart
    endSec = nextEnd
    updatingSliders = true
    startSeek.progress = startSec
    endSeek.progress = endSec
    updatingSliders = false
    refreshSliderLabels()
    invalidateDraft()
  }

  private fun onEndSliderChanged(rawEnd: Int) {
    val maxDur = audioDurationSeconds.coerceAtLeast(MIN_WINDOW_SECONDS)
    var nextEnd = rawEnd.coerceIn(MIN_WINDOW_SECONDS.coerceAtMost(maxDur), maxDur)
    var nextStart = startSec
    if (nextEnd - nextStart < MIN_WINDOW_SECONDS) {
      nextStart = (nextEnd - MIN_WINDOW_SECONDS).coerceAtLeast(0)
      nextEnd = (nextStart + MIN_WINDOW_SECONDS).coerceAtMost(maxDur)
    } else if (nextEnd - nextStart > DEFAULT_MAX_SECONDS) {
      nextStart = (nextEnd - DEFAULT_MAX_SECONDS).coerceAtLeast(0)
    }
    startSec = nextStart
    endSec = nextEnd
    updatingSliders = true
    startSeek.progress = startSec
    endSeek.progress = endSec
    updatingSliders = false
    refreshSliderLabels()
    invalidateDraft()
  }

  private fun refreshSliderLabels() {
    val dur = (endSec - startSec).coerceAtLeast(0)
    startLabel.text = getString(R.string.ai_tts_clone_trim_start, startSec)
    endLabel.text = getString(R.string.ai_tts_clone_trim_end, endSec, dur)
    startSeek.contentDescription = startLabel.text
    endSeek.contentDescription = endLabel.text
  }

  private fun onPickAudioClicked() {
    if (processing) return
    stopPreview()
    if (AiVoiceModels.isCloneReady(this)) {
      pickAudio()
      return
    }
    pendingPickAfterDownload = true
    lastAnnouncedMilestone = -1
    setControlsEnabled(false)
    statusView.text = getString(R.string.ai_tts_clone_downloading, 0)
    AiVoiceModels.ensureCloneDownloading(this)
  }

  private fun handleCloneModelState(state: AiVoiceModels.DownloadState) {
    when (state) {
      is AiVoiceModels.DownloadState.Downloading -> {
        setControlsEnabled(false)
        val milestone = (state.percent / 20) * 20
        if (milestone != lastAnnouncedMilestone || statusView.text.isEmpty()) {
          lastAnnouncedMilestone = milestone
          statusView.text = getString(R.string.ai_tts_clone_downloading, state.percent)
        }
      }
      is AiVoiceModels.DownloadState.Ready -> {
        setControlsEnabled(!processing)
        statusView.text = getString(R.string.ai_tts_clone_ready)
        if (pendingPickAfterDownload && !processing) {
          pendingPickAfterDownload = false
          pickAudio()
        }
      }
      is AiVoiceModels.DownloadState.Failed -> {
        pendingPickAfterDownload = false
        setControlsEnabled(!processing)
        statusView.text = getString(R.string.ai_tts_download_failed, state.message)
      }
      is AiVoiceModels.DownloadState.Idle -> {
        setControlsEnabled(!processing)
      }
    }
  }

  private fun setControlsEnabled(enabled: Boolean) {
    pickButton.isEnabled = enabled
    startSeek.isEnabled = enabled
    endSeek.isEnabled = enabled
    denoiseSwitch.isEnabled = enabled
    previewButton.isEnabled = enabled
    saveButton.isEnabled = enabled
  }

  private fun pickAudio() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      type = "audio/*"
    }
    try {
      startActivityForResult(intent, PICK_AUDIO)
    } catch (_: Exception) {
      statusView.text = "Không mở được trình chọn tệp âm thanh."
    }
  }

  @Deprecated("Deprecated in Java")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (requestCode != PICK_AUDIO || resultCode != RESULT_OK) return
    val uri: Uri = data?.data ?: return
    stopPreview()
    invalidateDraft()
    selectedUri = uri
    selectedFileName = resolveDisplayName(uri) ?: "Tệp âm thanh"

    val app = applicationContext
    setControlsEnabled(false)
    statusView.text = getString(R.string.ai_tts_clone_loading_file)
    Thread({
      val probed = runCatching { AiVoiceCloner.probeDurationSeconds(app, uri) }.getOrNull()
      val totalSec = probed?.let { floor(it).toInt().coerceAtLeast(MIN_WINDOW_SECONDS) } ?: DEFAULT_MAX_SECONDS
      runOnUiThread {
        if (destroyed.get() || isFinishing) return@runOnUiThread
        if (probed != null && probed < MIN_WINDOW_SECONDS) {
          selectedUri = null
          setControlsEnabled(true)
          statusView.text = "Hãy chọn tệp âm thanh dài ít nhất 3 giây."
          return@runOnUiThread
        }
        audioDurationSeconds = totalSec
        startSec = 0
        endSec = minOf(DEFAULT_MAX_SECONDS, totalSec)
        updatingSliders = true
        startSeek.max = totalSec
        endSeek.max = totalSec
        startSeek.progress = startSec
        endSeek.progress = endSec
        updatingSliders = false
        refreshSliderLabels()
        setControlsEnabled(true)
        statusView.text = getString(
          R.string.ai_tts_clone_file_selected,
          selectedFileName,
          startSec,
          endSec,
        )
      }
    }, "ai-voice-probe").start()
  }

  private fun resolveDisplayName(uri: Uri): String? {
    var cursor: Cursor? = null
    return try {
      cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
      if (cursor != null && cursor.moveToFirst()) {
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0) cursor.getString(idx) else null
      } else null
    } catch (_: Exception) {
      null
    } finally {
      runCatching { cursor?.close() }
    }
  }

  private fun onPreviewClicked() {
    if (previewing) {
      stopPreview()
      return
    }
    if (processing) return
    val text = previewInput.text.toString().trim().ifEmpty {
      getString(R.string.ai_tts_clone_preview_default)
    }
    val selectedQuality = InternalAiTts.getGlobalQuality(this)
    if (!AiVoiceModels.isQualityInstalled(this, selectedQuality)) {
      AiVoiceModels.ensureQualityDownloading(this, selectedQuality)
      statusView.text = getString(R.string.ai_tts_clone_waiting_tts)
      return
    }
    ensureEncodedDraftThen { draftId ->
      previewing = true
      previewButton.text = getString(R.string.ai_tts_clone_preview_stop)
      AiTtsEngine.speakWithVoiceId(
        context = this,
        text = text,
        voiceId = draftId,
        stream = AudioManager.STREAM_MUSIC,
      ) {
        runOnUiThread {
          if (!destroyed.get() && !isFinishing) {
            previewing = false
            previewButton.text = getString(R.string.ai_tts_clone_preview_play)
          }
        }
      }
    }
  }

  private fun onSaveClicked() {
    if (processing) return
    stopPreview()
    val name = nameInput.text.toString().trim()
    try {
      AiVoiceRegistry.validateName(this, name)
    } catch (e: IOException) {
      statusView.text = e.message
      return
    }
    ensureEncodedDraftThen { draftId ->
      try {
        AiVoiceRegistry.saveClonedDraft(this, draftId, name)
        encodedDraftId = null
        encodedConfigKey = null
        nameInput.setText("")
        statusView.text = getString(R.string.ai_tts_clone_saved, name)
        refreshVoiceList()
      } catch (e: Exception) {
        statusView.text = "Không lưu được giọng nói. Hãy kiểm tra dung lượng trống và thử lại."
      }
    }
  }

  private fun ensureEncodedDraftThen(onReady: (String) -> Unit) {
    val uri = selectedUri
    if (uri == null) {
      statusView.text = getString(R.string.ai_tts_clone_need_file)
      return
    }
    if (!AiVoiceModels.isCloneReady(this)) {
      AiVoiceModels.ensureCloneDownloading(this)
      statusView.text = getString(R.string.ai_tts_clone_downloading, 0)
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
    setControlsEnabled(false)
    statusView.text = getString(R.string.ai_tts_clone_processing)

    val app = applicationContext
    val sStart = startSec.toFloat()
    val sEnd = endSec.toFloat()
    val doDenoise = denoiseEnabled
    Thread({
      var result: AiVoiceCloner.ClonedDraft? = null
      var failure: String? = null
      try {
        result = AiVoiceCloner.encodeFromUri(
          context = app,
          uri = uri,
          startSeconds = sStart,
          endSeconds = sEnd,
          denoise = doDenoise,
          isActive = { !destroyed.get() },
          onStage = { stageMsg ->
            runOnUiThread {
              if (!destroyed.get() && !isFinishing && processing) {
                statusView.text = stageMsg
              }
            }
          },
        )
      } catch (e: Exception) {
        failure = "Không xử lý được tệp âm thanh. Hãy thử một đoạn khác dài từ 3 đến 30 giây."
      }
      runOnUiThread {
        if (destroyed.get() || isFinishing) return@runOnUiThread
        processing = false
        setControlsEnabled(true)
        if (result != null) {
          encodedDraftId = result.draftId
          encodedConfigKey = key
          statusView.text = getString(R.string.ai_tts_clone_processed)
          onReady(result.draftId)
        } else {
          statusView.text = failure ?: "Không tạo được giọng nói."
        }
      }
    }, "ai-voice-clone-encode").start()
  }

  private fun stopPreview() {
    if (previewing) {
      previewing = false
      AiTtsEngine.stop()
      previewButton.text = getString(R.string.ai_tts_clone_preview_play)
    }
  }

  private fun refreshVoiceList() {
    listContainer.removeAllViews()
    val voices = AiVoiceRegistry.clonedVoices(this)
    if (voices.isEmpty()) {
      listContainer.addView(TextView(this).apply {
        text = getString(R.string.ai_tts_clone_empty)
        textSize = 15f
      })
      return
    }
    val pad = (10 * resources.displayMetrics.density).toInt()
    for (entry in voices) {
      val row = Button(this).apply {
        text = entry.label
        isAllCaps = false
        setPadding(pad, pad, pad, pad)
        setOnClickListener { showVoiceActionsDialog(entry) }
      }
      listContainer.addView(row, LinearLayout.LayoutParams(-1, -2))
    }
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
          0 -> {
            val selectedQuality = InternalAiTts.getGlobalQuality(this)
            if (!AiVoiceModels.isQualityInstalled(this, selectedQuality)) {
              AiVoiceModels.ensureQualityDownloading(this, selectedQuality)
              statusView.text = getString(R.string.ai_tts_clone_waiting_tts)
            } else {
              val sample = previewInput.text.toString().trim()
                .ifEmpty { getString(R.string.ai_tts_clone_preview_default) }
              AiTtsEngine.speakWithVoiceId(this, sample, entry.id, stream = AudioManager.STREAM_MUSIC)
            }
          }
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
          AiVoiceRegistry.renameClonedVoice(this, entry.id, nextName)
          statusView.text = getString(R.string.ai_tts_clone_renamed, nextName)
          refreshVoiceList()
        } catch (e: Exception) {
          statusView.text = if (e is IOException && e.message?.startsWith("Tên giọng") == true) {
            e.message
          } else {
            "Không cập nhật được giọng nói. Hãy thử lại."
          }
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
          statusView.text = getString(R.string.ai_tts_clone_deleted, entry.label)
          refreshVoiceList()
        } catch (e: Exception) {
          statusView.text = if (e is IOException && e.message?.startsWith("Tên giọng") == true) {
            e.message
          } else {
            "Không cập nhật được giọng nói. Hãy thử lại."
          }
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  override fun onDestroy() {
    destroyed.set(true)
    stopPreview()
    invalidateDraft()
    AiVoiceModels.removeCloneListener(cloneStateListener)
    super.onDestroy()
  }
}
