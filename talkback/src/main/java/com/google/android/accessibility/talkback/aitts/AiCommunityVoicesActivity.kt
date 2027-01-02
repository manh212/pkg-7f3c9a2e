package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.app.AlertDialog
import android.media.AudioManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.accessibility.talkback.R
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge

class AiCommunityVoicesActivity : Activity() {
  private val destroyed = AtomicBoolean(false)
  private val cachedVoiceJson = ConcurrentHashMap<String, String>()
  private var currentPreviewDraftId: String? = null
  private var previewVersion = 0
  @Volatile private var previewing = false
  private var pendingPreview: (() -> Unit)? = null
  private var voices: List<CommunityVoiceClient.CommunityVoiceItem> = emptyList()

  private lateinit var statusView: TextView
  private lateinit var refreshButton: Button
  private lateinit var listContainer: LinearLayout

  private val ttsListener: (AiVoiceModels.DownloadState) -> Unit = { state ->
    runOnUiThread {
      if (destroyed.get() || isFinishing) return@runOnUiThread
      when (state) {
        is AiVoiceModels.DownloadState.Downloading -> {
          if (pendingPreview != null) {
            setStatus(getString(R.string.ai_tts_downloading_model, state.percent))
          }
        }
        is AiVoiceModels.DownloadState.Ready -> {
          val next = pendingPreview
          pendingPreview = null
          next?.invoke()
        }
        is AiVoiceModels.DownloadState.Failed -> {
          if (pendingPreview != null) {
            pendingPreview = null
            setStatus(getString(R.string.ai_tts_download_failed, state.message))
          }
        }
        else -> Unit
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = getString(R.string.ai_tts_community_download_title)
    val dp = resources.displayMetrics.density
    val pad = (16 * dp).toInt()

    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(pad, pad, pad, pad)
    }

    statusView = TextView(this).apply {
      textSize = 15f
      accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
      setPadding(0, 0, 0, (12 * dp).toInt())
    }
    root.addView(statusView, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    refreshButton = Button(this).apply {
      text = getString(R.string.ai_tts_community_refresh)
      isAllCaps = false
      setOnClickListener { loadVoices() }
    }
    root.addView(refreshButton, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    listContainer = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(0, (12 * dp).toInt(), 0, 0)
    }
    root.addView(listContainer, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    val scroll = ScrollView(this).apply {
      isFillViewport = true
      addView(root, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }
    setContentView(scroll)

    AiVoiceModels.addTtsListener(ttsListener)
    loadVoices()
  }

  override fun onStop() {
    super.onStop()
    stopPreview()
  }

  override fun onDestroy() {
    destroyed.set(true)
    pendingPreview = null
    stopPreview()
    AiVoiceModels.removeTtsListener(ttsListener)
    super.onDestroy()
  }

  private fun setStatus(text: String) {
    statusView.text = text
  }

  private fun loadVoices() {
    stopPreview()
    refreshButton.isEnabled = false
    setStatus(getString(R.string.ai_tts_community_loading))
    val app = applicationContext
    Thread({
      val result = runCatching { CommunityVoiceClient.listVoices(app) }
      runOnUiThread {
        if (destroyed.get() || isFinishing) return@runOnUiThread
        refreshButton.isEnabled = true
        result.onSuccess { list ->
          voices = list
          renderVoices(list)
          if (list.isEmpty()) {
            setStatus(getString(R.string.ai_tts_community_empty))
          } else {
            setStatus(getString(R.string.ai_tts_community_loaded_count, list.size))
          }
        }.onFailure { err ->
          setStatus(err.message?.takeIf { it.isNotBlank() } ?: getString(R.string.ai_tts_community_load_failed))
        }
      }
    }, "ai-community-voices-list").start()
  }

  private fun formatGender(gender: String): String = when (gender) {
    CommunityVoiceClient.GENDER_MALE -> getString(R.string.ai_tts_community_gender_male)
    CommunityVoiceClient.GENDER_FEMALE -> getString(R.string.ai_tts_community_gender_female)
    else -> ""
  }

  private fun formatRegion(region: String): String = when (region) {
    CommunityVoiceClient.REGION_NORTH -> getString(R.string.ai_tts_community_region_north)
    CommunityVoiceClient.REGION_CENTRAL -> getString(R.string.ai_tts_community_region_central)
    CommunityVoiceClient.REGION_SOUTH -> getString(R.string.ai_tts_community_region_south)
    else -> ""
  }

  private fun formatTraits(item: CommunityVoiceClient.CommunityVoiceItem): String {
    val parts = ArrayList<String>(2)
    formatGender(item.gender).takeIf { it.isNotBlank() }?.let { parts.add(it) }
    formatRegion(item.region).takeIf { it.isNotBlank() }?.let { parts.add(it) }
    return parts.joinToString(" • ")
  }

  private fun renderVoices(list: List<CommunityVoiceClient.CommunityVoiceItem>) {
    listContainer.removeAllViews()
    val dp = resources.displayMetrics.density
    for (item in list) {
      val lines = ArrayList<String>(4)
      lines.add(item.name)
      val desc = item.description.ifBlank { getString(R.string.ai_tts_community_no_description) }
      lines.add(desc)
      val traits = formatTraits(item)
      if (traits.isNotBlank()) {
        lines.add(traits)
      }
      val footerParts = ArrayList<String>(2)
      if (item.authorName.isNotBlank()) {
        footerParts.add(getString(R.string.ai_tts_community_author, item.authorName))
      }
      footerParts.add(getString(R.string.ai_tts_community_downloads_count, item.downloads))
      lines.add(footerParts.joinToString(" • "))
      val button = Button(this).apply {
        isAllCaps = false
        text = lines.joinToString("\n")
        setOnClickListener { showVoiceDetailDialog(item) }
      }
      val lp = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
      ).apply {
        bottomMargin = (8 * dp).toInt()
      }
      listContainer.addView(button, lp)
    }
  }

  private fun showVoiceDetailDialog(item: CommunityVoiceClient.CommunityVoiceItem) {
    stopPreview()
    val dp = resources.displayMetrics.density
    val pad = (16 * dp).toInt()

    val container = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(pad, (8 * dp).toInt(), pad, pad)
    }

    val descriptionHeading = TextView(this).apply {
      text = getString(R.string.ai_tts_community_description_label)
      textSize = 14f
    }
    container.addView(descriptionHeading)

    val descriptionText = TextView(this).apply {
      text = item.description.ifBlank { getString(R.string.ai_tts_community_no_description) }
      textSize = 16f
      setPadding(0, (4 * dp).toInt(), 0, (12 * dp).toInt())
    }
    container.addView(descriptionText)

    val traits = formatTraits(item)
    if (traits.isNotBlank()) {
      val traitsView = TextView(this).apply {
        text = traits
        textSize = 14f
        setPadding(0, 0, 0, (6 * dp).toInt())
      }
      container.addView(traitsView)
    }

    val metaParts = ArrayList<String>(2)
    if (item.authorName.isNotBlank()) {
      metaParts.add(getString(R.string.ai_tts_community_author, item.authorName))
    }
    metaParts.add(getString(R.string.ai_tts_community_downloads_count, item.downloads))
    val metaView = TextView(this).apply {
      text = metaParts.joinToString(" • ")
      textSize = 14f
      setPadding(0, 0, 0, (12 * dp).toInt())
    }
    container.addView(metaView)

    val dialogStatus = TextView(this).apply {
      textSize = 14f
      accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
      setPadding(0, 0, 0, (8 * dp).toInt())
    }
    container.addView(dialogStatus)

    val previewButton = Button(this).apply {
      text = getString(R.string.ai_tts_clone_preview_play)
      isAllCaps = false
    }
    container.addView(previewButton, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    val downloadButton = Button(this).apply {
      text = getString(R.string.ai_tts_community_download_action)
      isAllCaps = false
    }
    container.addView(downloadButton, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    val scroll = ScrollView(this).apply {
      addView(container, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    val dialog = AlertDialog.Builder(this)
      .setTitle(item.name)
      .setView(scroll)
      .setNegativeButton(android.R.string.cancel, null)
      .create()

    dialog.setOnDismissListener { stopPreview() }

    previewButton.setOnClickListener {
      if (previewing) {
        stopPreview()
        previewButton.text = getString(R.string.ai_tts_clone_preview_play)
        return@setOnClickListener
      }
      previewButton.isEnabled = false
      dialogStatus.text = getString(R.string.ai_tts_community_preparing_preview)
      fetchVoiceJsonAsync(item.id) { result ->
        if (destroyed.get() || isFinishing || !dialog.isShowing) return@fetchVoiceJsonAsync
        previewButton.isEnabled = true
        result.onSuccess { json ->
          previewWhenReady(dialogStatus) {
            if (destroyed.get() || isFinishing || !dialog.isShowing) return@previewWhenReady
            playCommunityPreview(json, previewButton, dialogStatus)
          }
        }.onFailure { err ->
          dialogStatus.text = err.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.ai_tts_community_preview_failed)
        }
      }
    }

    downloadButton.setOnClickListener {
      stopPreview()
      downloadButton.isEnabled = false
      previewButton.isEnabled = false
      dialogStatus.text = getString(R.string.ai_tts_community_downloading_voice)
      fetchVoiceJsonAsync(item.id) { result ->
        if (destroyed.get() || isFinishing) return@fetchVoiceJsonAsync
        result.onSuccess { json ->
          val app = applicationContext
          Thread({
            val importResult = runCatching { AiVoiceRegistry.importClonedVoicesJson(app, json) }
            runOnUiThread {
              if (destroyed.get() || isFinishing) return@runOnUiThread
              downloadButton.isEnabled = true
              previewButton.isEnabled = true
              importResult.onSuccess {
                val msg = getString(R.string.ai_tts_community_downloaded_voice, item.name)
                setStatus(msg)
                dialogStatus.text = msg
                dialog.dismiss()
              }.onFailure { err ->
                dialogStatus.text = err.message?.takeIf { it.isNotBlank() }
                  ?: getString(R.string.ai_tts_community_download_failed)
              }
            }
          }, "ai-community-voice-import").start()
        }.onFailure { err ->
          downloadButton.isEnabled = true
          previewButton.isEnabled = true
          dialogStatus.text = err.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.ai_tts_community_download_failed)
        }
      }
    }

    dialog.show()
  }

  private fun fetchVoiceJsonAsync(serverId: String, onDone: (Result<String>) -> Unit) {
    cachedVoiceJson[serverId]?.let { cached ->
      onDone(Result.success(cached))
      return
    }
    val app = applicationContext
    Thread({
      val result = runCatching { CommunityVoiceClient.downloadVoiceJson(app, serverId) }
      result.onSuccess { cachedVoiceJson[serverId] = it }
      runOnUiThread { onDone(result) }
    }, "ai-community-voice-fetch").start()
  }

  private fun previewWhenReady(dialogStatus: TextView, action: () -> Unit) {
    if (AiVoiceModels.isQualityInstalled(this, AiVoiceModels.CLONE_QUALITY)) {
      action()
    } else {
      pendingPreview = action
      AiVoiceModels.ensureQualityDownloading(this, AiVoiceModels.CLONE_QUALITY)
      dialogStatus.text = getString(R.string.ai_tts_clone_waiting_tts)
    }
  }

  private fun playCommunityPreview(json: String, previewButton: Button, dialogStatus: TextView) {
    stopPreview()
    val draftId = try {
      AiVoiceRegistry.createPreviewDraftFromExportJson(this, json)
    } catch (e: Exception) {
      dialogStatus.text = e.message?.takeIf { it.isNotBlank() }
        ?: getString(R.string.ai_tts_community_preview_failed)
      return
    }
    currentPreviewDraftId = draftId
    val version = ++previewVersion
    previewing = true
    previewButton.text = getString(R.string.ai_tts_clone_preview_stop)
    dialogStatus.text = ""
    AiTtsEngine.speakWithVoiceId(
      this,
      getString(R.string.ai_tts_community_preview_sample),
      draftId,
      AiVoiceModels.CLONE_QUALITY,
      stream = AudioManager.STREAM_MUSIC,
    ) { success ->
      runOnUiThread {
        if (!destroyed.get() && !isFinishing && version == previewVersion) {
          previewing = false
          previewButton.text = getString(R.string.ai_tts_clone_preview_play)
          discardPreviewDraft()
          if (!success) {
            dialogStatus.text = getString(R.string.ai_tts_community_preview_failed)
          }
        }
      }
    }
  }

  private fun stopPreview() {
    if (previewing) {
      previewing = false
      previewVersion++
      AiTtsEngine.stopPreview()
    }
    discardPreviewDraft()
  }

  private fun discardPreviewDraft() {
    val id = currentPreviewDraftId ?: return
    currentPreviewDraftId = null
    runCatching {
      AiTtsEngine.forgetVoice(id)
      TurboLocalTtsBridge.discardClonedDraft(applicationContext, id)
    }
  }
}
