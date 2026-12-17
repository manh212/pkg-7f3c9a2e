package com.google.android.accessibility.talkback.aitts

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputFilter
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.accessibility.talkback.R
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cloned voice manager ("Quản lý nhân bản giọng nói"):
 * 1. Top action row: "Chọn tệp âm thanh" | "Ghi âm trực tiếp" (auto-downloads voice data if needed).
 * 2. Compact preview & save panel (revealed only after processing an audio sample):
 *    - Preview text field (pre-filled with a natural sample sentence)
 *    - "Nghe thử" / "Dừng nghe thử" button using the newly cloned draft voice
 *    - Voice name field + "Lưu giọng" button
 * 3. List of saved cloned voices below: tapping a voice lets the user Preview, Rename, or Delete.
 */
class AiVoiceCloneActivity : Activity() {
  companion object {
    private const val PICK_AUDIO = 101
    private const val REQ_RECORD_AUDIO = 102
    private const val RECORD_SAMPLE_RATE = 16_000
    private const val MAX_RECORD_SECONDS = 25
  }

  private enum class PendingAction { NONE, PICK_FILE, RECORD_MIC }

  private val destroyed = AtomicBoolean(false)
  private val recording = AtomicBoolean(false)
  @Volatile private var processing = false
  @Volatile private var previewing = false
  private var pendingAfterDownload = PendingAction.NONE
  private var lastAnnouncedMilestone = -1
  private var draftEmbedding: FloatArray? = null
  private var recordThread: Thread? = null

  private lateinit var pickButton: Button
  private lateinit var recordButton: Button
  private lateinit var statusView: TextView
  private lateinit var draftSection: LinearLayout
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

    val pad = (16 * resources.displayMetrics.density).toInt()
    val halfPad = pad / 2
    val scroll = ScrollView(this)
    val body = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(pad, pad, pad, pad)
    }
    scroll.addView(body)
    setContentView(scroll)

    // 1. Primary top action row: Choose audio file | Record directly
    val topRow = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
    }
    pickButton = Button(this).apply {
      text = getString(R.string.ai_tts_clone_pick_audio)
      isAllCaps = false
      setOnClickListener { onPickAudioClicked() }
    }
    recordButton = Button(this).apply {
      text = getString(R.string.ai_tts_clone_record_start)
      isAllCaps = false
      setOnClickListener { onRecordClicked() }
    }
    topRow.addView(
      pickButton,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = halfPad / 2
      },
    )
    topRow.addView(
      recordButton,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = halfPad / 2
      },
    )
    body.addView(topRow, LinearLayout.LayoutParams(-1, -2))

    // Live status line
    statusView = TextView(this).apply {
      textSize = 15f
      accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
      setPadding(0, halfPad, 0, halfPad)
    }
    body.addView(statusView, LinearLayout.LayoutParams(-1, -2))

    // 2. Compact Draft Preview & Save section (shown only after an audio sample is processed)
    draftSection = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      visibility = View.GONE
      setPadding(0, 0, 0, halfPad)
    }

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
    draftSection.addView(previewLabel)
    draftSection.addView(previewInput, LinearLayout.LayoutParams(-1, -2))

    previewButton = Button(this).apply {
      text = getString(R.string.ai_tts_clone_preview_play)
      isAllCaps = false
      setOnClickListener { toggleDraftPreview() }
    }
    draftSection.addView(previewButton, LinearLayout.LayoutParams(-1, -2))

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
    draftSection.addView(nameLabel)
    draftSection.addView(nameInput, LinearLayout.LayoutParams(-1, -2))

    saveButton = Button(this).apply {
      text = getString(R.string.ai_tts_clone_save)
      isAllCaps = false
      setOnClickListener { onSaveDraftClicked() }
    }
    draftSection.addView(saveButton, LinearLayout.LayoutParams(-1, -2))
    body.addView(draftSection, LinearLayout.LayoutParams(-1, -2))

    // 3. Saved cloned voices list
    body.addView(TextView(this).apply {
      text = getString(R.string.ai_tts_clone_list_heading)
      textSize = 17f
      setPadding(0, halfPad, 0, pad / 3)
    })

    listContainer = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
    }
    body.addView(listContainer, LinearLayout.LayoutParams(-1, -2))

    AiVoiceModels.addCloneListener(cloneStateListener)
    if (AiVoiceModels.cloneState is AiVoiceModels.DownloadState.Downloading) {
      handleCloneModelState(AiVoiceModels.cloneState)
    }
    refreshVoiceList()
  }

  private fun onPickAudioClicked() {
    if (processing || recording.get()) return
    stopPreview()
    if (AiVoiceModels.isCloneReady(this)) {
      pickAudio()
      return
    }
    pendingAfterDownload = PendingAction.PICK_FILE
    startVoiceDataDownload()
  }

  private fun onRecordClicked() {
    if (processing) return
    if (recording.get()) {
      recording.set(false)
      return
    }
    stopPreview()
    if (AiVoiceModels.isCloneReady(this)) {
      ensureMicPermissionAndRecord()
      return
    }
    pendingAfterDownload = PendingAction.RECORD_MIC
    startVoiceDataDownload()
  }

  private fun startVoiceDataDownload() {
    lastAnnouncedMilestone = -1
    pickButton.isEnabled = false
    recordButton.isEnabled = false
    statusView.text = getString(R.string.ai_tts_clone_downloading, 0)
    AiVoiceModels.ensureCloneDownloading(this)
  }

  private fun handleCloneModelState(state: AiVoiceModels.DownloadState) {
    when (state) {
      is AiVoiceModels.DownloadState.Downloading -> {
        pickButton.isEnabled = false
        recordButton.isEnabled = false
        val milestone = (state.percent / 25) * 25
        if (milestone != lastAnnouncedMilestone || statusView.text.isEmpty()) {
          lastAnnouncedMilestone = milestone
          statusView.text = getString(R.string.ai_tts_clone_downloading, state.percent)
        }
      }
      is AiVoiceModels.DownloadState.Ready -> {
        val enabled = !processing && !recording.get()
        pickButton.isEnabled = enabled
        recordButton.isEnabled = !processing
        statusView.text = getString(R.string.ai_tts_clone_ready)
        val next = pendingAfterDownload
        pendingAfterDownload = PendingAction.NONE
        if (!processing && !recording.get()) {
          when (next) {
            PendingAction.PICK_FILE -> pickAudio()
            PendingAction.RECORD_MIC -> ensureMicPermissionAndRecord()
            PendingAction.NONE -> Unit
          }
        }
      }
      is AiVoiceModels.DownloadState.Failed -> {
        pendingAfterDownload = PendingAction.NONE
        pickButton.isEnabled = !processing && !recording.get()
        recordButton.isEnabled = !processing
        statusView.text = getString(R.string.ai_tts_download_failed, state.message)
      }
      is AiVoiceModels.DownloadState.Idle -> {
        pickButton.isEnabled = !processing && !recording.get()
        recordButton.isEnabled = !processing
      }
    }
  }

  private fun ensureMicPermissionAndRecord() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
      checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
    ) {
      requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_RECORD_AUDIO)
      return
    }
    startMicRecording()
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != REQ_RECORD_AUDIO) return
    if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
      startMicRecording()
    } else {
      statusView.text = getString(R.string.ai_tts_clone_record_permission_denied)
    }
  }

  private fun startMicRecording() {
    if (processing || recording.get()) return
    val minBuf = AudioRecord.getMinBufferSize(
      RECORD_SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
    )
    if (minBuf <= 0) {
      statusView.text = getString(R.string.ai_tts_clone_record_failed)
      return
    }

    AiTtsEngine.stop()
    val bufBytes = maxOf(minBuf * 2, 8192)
    val sources = intArrayOf(
      MediaRecorder.AudioSource.VOICE_RECOGNITION,
      MediaRecorder.AudioSource.MIC,
    )
    var foundRecorder: AudioRecord? = null
    for (src in sources) {
      val candidate = try {
        AudioRecord(
          src,
          RECORD_SAMPLE_RATE,
          AudioFormat.CHANNEL_IN_MONO,
          AudioFormat.ENCODING_PCM_16BIT,
          bufBytes,
        )
      } catch (_: SecurityException) {
        statusView.text = getString(R.string.ai_tts_clone_record_permission_denied)
        return
      } catch (_: Exception) {
        null
      }
      if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
        foundRecorder = candidate
        break
      }
      runCatching { candidate?.release() }
    }
    val recorder = foundRecorder ?: run {
      statusView.text = getString(R.string.ai_tts_clone_record_failed)
      return
    }

    draftEmbedding = null
    draftSection.visibility = View.GONE
    recording.set(true)
    pickButton.isEnabled = false
    recordButton.text = getString(R.string.ai_tts_clone_record_stop, 0)
    statusView.text = getString(R.string.ai_tts_clone_recording)

    val maxSamples = RECORD_SAMPLE_RATE * MAX_RECORD_SECONDS
    val app = applicationContext
    val worker = Thread({
      val samples = FloatArray(maxSamples)
      var count = 0
      val chunk = ShortArray(1600) // 100 ms chunks
      val startMs = SystemClock.elapsedRealtime()
      var lastShownSec = 0
      try {
        recorder.startRecording()
        while (recording.get() && !destroyed.get() && count < maxSamples) {
          val n = recorder.read(chunk, 0, minOf(chunk.size, maxSamples - count))
          if (n > 0) {
            for (i in 0 until n) {
              samples[count++] = chunk[i] / 32768f
            }
          } else if (n < 0) {
            break
          }
          val sec = ((SystemClock.elapsedRealtime() - startMs) / 1000L).toInt()
          if (sec != lastShownSec) {
            lastShownSec = sec
            runOnUiThread {
              if (recording.get() && !destroyed.get() && !isFinishing) {
                recordButton.text = getString(R.string.ai_tts_clone_record_stop, sec)
              }
            }
          }
        }
      } finally {
        recording.set(false)
        runCatching { recorder.stop() }
        runCatching { recorder.release() }
      }

      if (destroyed.get() || isFinishing) return@Thread
      val captured = samples.copyOf(count)
      runOnUiThread {
        if (destroyed.get() || isFinishing) return@runOnUiThread
        recordButton.text = getString(R.string.ai_tts_clone_record_start)
        processRecordedPcm(app, captured)
      }
    }, "ai-voice-record-worker")
    recordThread = worker
    worker.start()
  }

  private fun processRecordedPcm(app: android.content.Context, pcm16k: FloatArray) {
    processing = true
    pickButton.isEnabled = false
    recordButton.isEnabled = false
    statusView.text = getString(R.string.ai_tts_clone_processing)

    Thread({
      var resultEmbedding: FloatArray? = null
      var failure: String? = null
      try {
        resultEmbedding = AiVoiceCloner.extractEmbeddingFromPcm16k(app, pcm16k) { !destroyed.get() }
      } catch (e: IOException) {
        failure = e.message ?: "Không xử lý được bản ghi âm."
      } catch (e: Exception) {
        failure = e.message ?: "Không tạo được giọng nói."
      }
      runOnUiThread {
        finishProcessing(resultEmbedding, failure)
      }
    }, "ai-voice-clone-worker").start()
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
    draftEmbedding = null
    draftSection.visibility = View.GONE
    processing = true
    pickButton.isEnabled = false
    recordButton.isEnabled = false
    statusView.text = getString(R.string.ai_tts_clone_processing)

    val app = applicationContext
    Thread({
      var resultEmbedding: FloatArray? = null
      var failure: String? = null
      try {
        resultEmbedding = AiVoiceCloner.extractEmbedding(app, uri) { !destroyed.get() }
      } catch (e: IOException) {
        failure = e.message ?: "Không xử lý được tệp âm thanh."
      } catch (e: Exception) {
        failure = e.message ?: "Không tạo được giọng nói."
      }
      runOnUiThread {
        finishProcessing(resultEmbedding, failure)
      }
    }, "ai-voice-clone-worker").start()
  }

  private fun finishProcessing(resultEmbedding: FloatArray?, failure: String?) {
    if (destroyed.get() || isFinishing) return
    processing = false
    pickButton.isEnabled = true
    recordButton.isEnabled = true
    if (resultEmbedding != null) {
      draftEmbedding = resultEmbedding
      draftSection.visibility = View.VISIBLE
      statusView.text = getString(R.string.ai_tts_clone_processed)
    } else {
      statusView.text = failure
    }
  }

  private fun toggleDraftPreview() {
    if (previewing) {
      stopPreview()
      return
    }
    val emb = draftEmbedding ?: return
    val sampleText = previewInput.text.toString().trim()
      .ifEmpty { getString(R.string.ai_tts_clone_preview_default) }
    if (!AiVoiceModels.isTtsReady(this)) {
      AiVoiceModels.ensureTtsDownloading(this)
      statusView.text = getString(R.string.ai_tts_downloading_model, 0)
      return
    }
    previewing = true
    previewButton.text = getString(R.string.ai_tts_clone_preview_stop)
    AiTtsEngine.speakWithEmbedding(
      context = this,
      text = sampleText,
      embedding = emb,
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

  private fun previewSavedVoice(voiceName: String) {
    stopPreview()
    val sampleText = previewInput.text.toString().trim()
      .ifEmpty { getString(R.string.ai_tts_clone_preview_default) }
    val emb = AiVoiceRegistry.resolveEmbedding(this, voiceName)
    if (!AiVoiceModels.isTtsReady(this)) {
      AiVoiceModels.ensureTtsDownloading(this)
      statusView.text = getString(R.string.ai_tts_downloading_model, 0)
      return
    }
    AiTtsEngine.speakWithEmbedding(
      context = this,
      text = sampleText,
      embedding = emb,
      stream = AudioManager.STREAM_MUSIC,
    )
  }

  private fun stopPreview() {
    if (previewing) {
      previewing = false
      previewButton.text = getString(R.string.ai_tts_clone_preview_play)
    }
    AiTtsEngine.stop()
  }

  private fun onSaveDraftClicked() {
    val emb = draftEmbedding ?: return
    val chosenName = nameInput.text.toString().trim()
    try {
      stopPreview()
      AiVoiceRegistry.addClonedVoice(this, chosenName, emb)
      draftEmbedding = null
      nameInput.setText("")
      draftSection.visibility = View.GONE
      refreshVoiceList()
      statusView.text = getString(R.string.ai_tts_clone_saved, chosenName)
    } catch (e: IOException) {
      nameInput.error = e.message
      statusView.text = e.message
      nameInput.requestFocus()
    }
  }

  private fun refreshVoiceList() {
    listContainer.removeAllViews()
    val cloned = AiVoiceRegistry.clonedVoices(this)
    if (cloned.isEmpty()) {
      listContainer.addView(TextView(this).apply {
        text = getString(R.string.ai_tts_clone_empty)
        textSize = 15f
      })
      return
    }
    for (entry in cloned) {
      val row = Button(this).apply {
        text = entry.label
        isAllCaps = false
        setOnClickListener { showVoiceActionsDialog(entry.id) }
      }
      listContainer.addView(row, LinearLayout.LayoutParams(-1, -2))
    }
  }

  private fun showVoiceActionsDialog(voiceName: String) {
    val actions = arrayOf(
      getString(R.string.ai_tts_clone_preview_play),
      getString(R.string.ai_tts_clone_rename),
      getString(R.string.ai_tts_clone_delete),
    )
    AlertDialog.Builder(this)
      .setTitle(voiceName)
      .setItems(actions) { _, which ->
        when (which) {
          0 -> previewSavedVoice(voiceName)
          1 -> showRenameDialog(voiceName)
          2 -> showDeleteDialog(voiceName)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showRenameDialog(oldName: String) {
    val input = EditText(this).apply {
      isSingleLine = true
      setText(oldName)
      setSelection(oldName.length)
      filters = arrayOf(InputFilter.LengthFilter(60))
    }
    val dialog = AlertDialog.Builder(this)
      .setTitle(R.string.ai_tts_clone_rename)
      .setView(input)
      .setPositiveButton(R.string.ai_tts_clone_save, null)
      .setNegativeButton(android.R.string.cancel, null)
      .create()
    dialog.setOnShowListener {
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val nextName = input.text.toString().trim()
        try {
          AiVoiceRegistry.renameClonedVoice(this, oldName, nextName)
          dialog.dismiss()
          refreshVoiceList()
          statusView.text = getString(R.string.ai_tts_clone_renamed, nextName)
        } catch (e: IOException) {
          input.error = e.message
          statusView.text = e.message
        }
      }
    }
    dialog.show()
  }

  private fun showDeleteDialog(voiceName: String) {
    AlertDialog.Builder(this)
      .setTitle(R.string.ai_tts_clone_delete)
      .setMessage(getString(R.string.ai_tts_clone_delete_confirm, voiceName))
      .setPositiveButton(R.string.ai_tts_clone_delete) { _, _ ->
        try {
          stopPreview()
          AiVoiceRegistry.deleteClonedVoice(this, voiceName)
          refreshVoiceList()
          statusView.text = getString(R.string.ai_tts_clone_deleted, voiceName)
        } catch (e: IOException) {
          statusView.text = e.message
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  override fun onDestroy() {
    destroyed.set(true)
    recording.set(false)
    stopPreview()
    AiVoiceModels.removeCloneListener(cloneStateListener)
    super.onDestroy()
  }
}
