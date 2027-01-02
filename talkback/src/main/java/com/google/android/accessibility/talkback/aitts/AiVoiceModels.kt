package com.google.android.accessibility.talkback.aitts

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.output.InternalAiTts
import com.google.android.libraries.accessibility.utils.log.LogUtils
import kotlinx.coroutines.runBlocking
import vn.nghetruyen.app.audio.localtts.DefaultVoicePack
import vn.nghetruyen.app.audio.localtts.LocalTtsModel
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal class VoicePackNetworkState<T : Any> {
  private var online: T? = null

  fun changed(network: T, validated: Boolean): Boolean {
    if (!validated) {
      if (online == network) online = null
      return false
    }
    if (online == network) return false
    online = network
    return true
  }
}

/**
 * Manages on-demand downloads of the 3 quality tiers (Low / Medium / High) from their custom
 * manifests plus the voice-cloning auxiliary data, with audible progress feedback for screen-reader
 * users.
 */
object AiVoiceModels {
  private const val TAG = "AiVoiceModels"

  sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val percent: Int, val quality: Int = InternalAiTts.QUALITY_LOW) : DownloadState
    data object Ready : DownloadState
    data class Failed(val message: String) : DownloadState
  }

  private val main by lazy { Handler(Looper.getMainLooper()) }
  private val ttsExecutor =
    Executors.newSingleThreadExecutor { Thread(it, "ai-tts-model-dl").apply { isDaemon = true } }
  private val cloneExecutor =
    Executors.newSingleThreadExecutor { Thread(it, "ai-tts-clone-dl").apply { isDaemon = true } }
  private val cueExecutor =
    Executors.newSingleThreadScheduledExecutor { Thread(it, "ai-tts-dl-cue").apply { isDaemon = true } }

  private val ttsListeners = CopyOnWriteArraySet<(DownloadState) -> Unit>()
  private val cloneListeners = CopyOnWriteArraySet<(DownloadState) -> Unit>()

  @Volatile var ttsState: DownloadState = DownloadState.Idle
    private set

  @Volatile var cloneState: DownloadState = DownloadState.Idle
    private set

  private val pendingTtsDownloads = linkedSetOf<Int>()
  @Volatile private var legacyCleaned = false

  private val ttsLock = Any()
  private val cloneLock = Any()
  private val normalAcousticExecutor =
    Executors.newSingleThreadExecutor { Thread(it, "ai-tts-ac-dl").apply { isDaemon = true } }
  private val normalAcousticUpgrading = java.util.concurrent.atomic.AtomicBoolean(false)
  @Volatile private var waitingForHigh: Context? = null
  internal const val DOWNLOAD_LABEL = "Đang tải dữ liệu giọng nói"
  const val CLONE_QUALITY = InternalAiTts.QUALITY_HIGH

  fun modelIdForQuality(quality: Int): String =
    when (InternalAiTts.clampQuality(quality)) {
      InternalAiTts.QUALITY_HIGH -> TurboLocalTtsBridge.MODEL_HIGH_ID
      else -> TurboLocalTtsBridge.MODEL_LOW_ID
    }

  fun isQualityInstalled(context: Context, quality: Int): Boolean =
    TurboLocalTtsBridge.isModelInstalled(context, modelIdForQuality(quality))

  fun isAnyTierReady(context: Context): Boolean =
    isQualityInstalled(context, InternalAiTts.QUALITY_LOW) ||
      isQualityInstalled(context, InternalAiTts.QUALITY_HIGH)

  /** True when the requested quality (or any fallback tier) is ready to speak. */
  fun isTtsReady(context: Context): Boolean = isAnyTierReady(context)

  /**
   * Resolves the best installed model ID for [requestedQuality]. Prefers the exact tier if
   * installed; otherwise falls back to any already-installed tier so speech stays uninterrupted
   * while a new tier downloads.
   */
  fun resolveInstalledModelId(context: Context, requestedQuality: Int): String? =
    resolveModel(context, requestedQuality)?.id

  internal fun exactModel(context: Context, quality: Int): LocalTtsModel? =
    TurboLocalTtsBridge.activeModel(context, modelIdForQuality(quality))

  internal fun resolveModel(context: Context, quality: Int): LocalTtsModel? =
    selectInstalled(quality) { TurboLocalTtsBridge.activeModel(context, it) }

  internal fun <T : Any> selectInstalled(quality: Int, lookup: (String) -> T?): T? {
    val clamped = InternalAiTts.clampQuality(quality)
    lookup(modelIdForQuality(clamped))?.let { return it }
    val fallback = if (clamped == InternalAiTts.QUALITY_HIGH) InternalAiTts.QUALITY_LOW else InternalAiTts.QUALITY_HIGH
    return lookup(modelIdForQuality(fallback))
  }

  fun isCloneReady(context: Context): Boolean =
    isQualityInstalled(context, CLONE_QUALITY) && TurboLocalTtsBridge.isCloneAuxiliaryInstalled(context)

  fun addTtsListener(listener: (DownloadState) -> Unit) {
    ttsListeners.add(listener)
  }

  fun removeTtsListener(listener: (DownloadState) -> Unit) {
    ttsListeners.remove(listener)
  }

  fun addCloneListener(listener: (DownloadState) -> Unit) {
    cloneListeners.add(listener)
  }

  fun removeCloneListener(listener: (DownloadState) -> Unit) {
    cloneListeners.remove(listener)
  }

  internal fun downloading(): Boolean =
    cloneState is DownloadState.Downloading || ttsState is DownloadState.Downloading ||
      synchronized(ttsLock) { pendingTtsDownloads.isNotEmpty() }

  fun statusText(context: Context): String? {
    return when (val s = ttsState) {
      is DownloadState.Downloading -> DOWNLOAD_LABEL
      is DownloadState.Failed -> if (isAnyTierReady(context)) null else context.getString(R.string.ai_tts_download_failed, s.message)
      else -> null
    }
  }

  const val PREF_AI_VOICE_ACTIVATE_ON_READY = "pref_ai_voice_activate_on_ready"
  const val PREF_AI_VOICE_ACTIVATION_PROMPTED = "pref_ai_voice_activation_prompted"

  @Synchronized
  fun claimActivationPrompt(context: Context): Boolean {
    val app = context.applicationContext
    val prefs = com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(app)
    val marker = java.io.File(app.noBackupFilesDir, PREF_AI_VOICE_ACTIVATION_PROMPTED)
    val claimed = ActivationVoicePrompt.claim(
      marker,
      prefs.getBoolean(PREF_AI_VOICE_ACTIVATION_PROMPTED, false),
      isAnyTierReady(app),
      ttsState is DownloadState.Downloading || synchronized(ttsLock) { pendingTtsDownloads.isNotEmpty() },
    )
    if (marker.exists() && prefs.contains(PREF_AI_VOICE_ACTIVATION_PROMPTED)) {
      prefs.edit().remove(PREF_AI_VOICE_ACTIVATION_PROMPTED).apply()
    }
    return claimed
  }

  fun requestDefaultAiVoiceActivation(context: Context) {
    val app = context.applicationContext
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(app)) return
    val prefs = com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(app)
    InternalAiTts.setProfileQuality(prefs, null, InternalAiTts.QUALITY_LOW)
    AiVoiceRegistry.setSelectedVoiceId(app, AiVoiceRegistry.defaultVoiceId(app))
    if (isQualityInstalled(app, InternalAiTts.QUALITY_LOW)) {
      prefs.edit()
        .putBoolean(PREF_AI_VOICE_ACTIVATE_ON_READY, false)
        .putString(
          com.google.android.accessibility.utils.output.FailoverTextToSpeech.PREF_TTS_ENGINE_KEY,
          InternalAiTts.ENGINE_ID,
        )
        .apply()
      return
    }
    prefs.edit().putBoolean(PREF_AI_VOICE_ACTIVATE_ON_READY, true).apply()
    ensureQualityDownloading(app, InternalAiTts.QUALITY_LOW)
  }

  private val packWorker =
    Executors.newSingleThreadExecutor { Thread(it, "ai-voice-pack").apply { isDaemon = true } }
  private val packGate = VoicePackGate(packWorker) {
    AiTtsEngine.stop()
    AiTtsEngine.stopPreview()
    AiTtsEngine.clearReaderCache()
  }
  private val unknownNetwork = Any()
  private val watching = java.util.concurrent.atomic.AtomicBoolean(false)

  private val localAllowedTicket = VoicePackGate.Ticket.completed(true)
  private val deniedTicket = VoicePackGate.Ticket.completed(false)
  private val startupRefreshDone = java.util.concurrent.atomic.AtomicBoolean(false)
  private val backgroundRefreshing = java.util.concurrent.atomic.AtomicBoolean(false)

  private fun refreshInBackground(app: Context) {
    if (!backgroundRefreshing.compareAndSet(false, true)) return
    packWorker.execute {
      try {
        if (!androidx.core.os.UserManagerCompat.isUserUnlocked(app) ||
          !com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(app)) {
          return@execute
        }
        val changed = runCatching { DefaultVoicePack.refresh(app) }.getOrNull().orEmpty()
        if (changed.isNotEmpty()) {
          changed.forEach { AiTtsEngine.forgetVoice(it) }
        }
      } finally {
        backgroundRefreshing.set(false)
      }
    }
  }

  private fun network(app: Context): Any? {
    val manager = app.getSystemService(ConnectivityManager::class.java) ?: return unknownNetwork
    return runCatching<Any?> { manager.activeNetwork }.getOrDefault(unknownNetwork)
  }

  private fun watchNetwork(app: Context) {
    val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
    if (!watching.compareAndSet(false, true)) return
    val watcher = object : ConnectivityManager.NetworkCallback() {
      private val state = VoicePackNetworkState<Network>()

      override fun onAvailable(network: Network) {
        if (!DefaultVoicePack.hasLocalPack(app)) {
          checkVoicePack(app)
        }
      }

      override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        if (!DefaultVoicePack.hasLocalPack(app) &&
          state.changed(network, capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))) {
          checkVoicePack(app)
        }
      }

      override fun onLost(network: Network) {
        state.changed(network, false)
        if (!DefaultVoicePack.hasLocalPack(app)) {
          checkVoicePack(app)
        }
      }
    }
    runCatching { manager.registerDefaultNetworkCallback(watcher) }.onFailure { watching.set(false) }
  }

  @JvmStatic
  @JvmOverloads
  fun openVoicePack(context: Context, ready: Runnable? = null) {
    if (!androidx.core.os.UserManagerCompat.isUserUnlocked(context)) return
    val ticket = checkVoicePack(context, immediate = true)
    if (ready != null) ticket.whenReady { ok ->
      if (ok) main.post { if (permits(ticket)) ready.run() }
    }
  }

  internal fun checkVoicePack(context: Context, immediate: Boolean = false): VoicePackGate.Ticket {
    val app = context.applicationContext
    if (!androidx.core.os.UserManagerCompat.isUserUnlocked(app) ||
      !com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(app)) {
      return deniedTicket
    }
    if (!DefaultVoicePack.hasLocalPack(app)) {
      resolveModel(app, InternalAiTts.QUALITY_LOW)?.let { model ->
        runCatching {
          DefaultVoicePack.migrate(app, vn.nghetruyen.app.audio.localtts.LocalTtsCatalog.directory(app, model))
        }
      }
    }
    if (DefaultVoicePack.hasLocalPack(app)) {
      val shouldRefresh = startupRefreshDone.compareAndSet(false, true) || immediate
      if (shouldRefresh && network(app) != null) {
        refreshInBackground(app)
      }
      return localAllowedTicket
    }
    val connection = network(app)
    return packGate.request(connection, immediate) {
      if (!androidx.core.os.UserManagerCompat.isUserUnlocked(app) ||
        !com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(app)) return@request false
      watchNetwork(app)
      if (connection == null) {
        resolveModel(app, InternalAiTts.QUALITY_LOW)?.let { model ->
          DefaultVoicePack.migrate(app, vn.nghetruyen.app.audio.localtts.LocalTtsCatalog.directory(app, model))
        }
      } else {
        val changed = runCatching { DefaultVoicePack.refresh(app) }.getOrNull().orEmpty()
        changed.forEach { AiTtsEngine.forgetVoice(it) }
      }
      DefaultVoicePack.hasLocalPack(app)
    }
  }

  internal fun permits(ticket: VoicePackGate.Ticket): Boolean =
    ticket === localAllowedTicket || packGate.permits(ticket)

  internal fun awaitVoicePack(context: Context, opening: Boolean = false): Boolean {
    val ticket = checkVoicePack(context, opening)
    if (!ticket.finished && Looper.myLooper() == Looper.getMainLooper()) return false
    return ticket.await() && permits(ticket)
  }

  fun ensureTtsDownloading(context: Context) {
    ensureQualityDownloading(context, InternalAiTts.getActiveQuality(context))
  }

  fun ensureQualityDownloading(context: Context, quality: Int) {
    val app = context.applicationContext
    com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(app)
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(app)) {
      updateTtsState(DownloadState.Failed("Giọng đọc AI yêu cầu bản quyền Meridian đang hoạt động."))
      return
    }
    cleanupLegacyModelsOnce(app)
    val clamped = InternalAiTts.clampQuality(quality)
    val installed = isQualityInstalled(app, clamped)
    val lowFirst = clamped != InternalAiTts.QUALITY_LOW && !installed && !isAnyTierReady(app)
    synchronized(ttsLock) {
      if (installed) {
        checkVoicePack(app)
        if (clamped == InternalAiTts.QUALITY_LOW) {
          ensureNormalInt8AcousticInBackground(app)
        }
        if (pendingTtsDownloads.isEmpty()) updateTtsState(DownloadState.Ready)
        return
      }
      if (lowFirst) enqueueQuality(app, InternalAiTts.QUALITY_LOW)
      enqueueQuality(app, clamped)
    }
  }

  internal fun ensureNormalInt8AcousticInBackground(context: Context) {
    val app = context.applicationContext
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(app)) return
    val model = exactModel(app, InternalAiTts.QUALITY_LOW) ?: return
    val dir = vn.nghetruyen.app.audio.localtts.LocalTtsCatalog.directory(app, model)
    val needInt8 = vn.nghetruyen.app.audio.localtts.LocalTtsRemoteModels.hasPriorInt8Acoustic(dir) &&
      !TurboLocalTtsBridge.hasLocalInt8Acoustic(app, model)
    val needFp32Codec = vn.nghetruyen.app.audio.localtts.LocalTtsRemoteModels.hasPriorFp32Codec(dir) &&
      !TurboLocalTtsBridge.hasLocalFp32Codec(app, model)
    if (!needInt8 && !needFp32Codec) return
    if (!normalAcousticUpgrading.compareAndSet(false, true)) return
    normalAcousticExecutor.execute {
      try {
        runBlocking {
          if (needInt8) TurboLocalTtsBridge.ensureLocalInt8Acoustic(app, model)
          if (needFp32Codec) TurboLocalTtsBridge.ensureLocalFp32Codec(app, model)
        }
      } catch (e: Exception) {
        LogUtils.w(TAG, "Deferred normal-tier sidecar fetch failed: ${e.javaClass.simpleName}")
      } finally {
        normalAcousticUpgrading.set(false)
      }
    }
  }

  private fun enqueueQuality(app: Context, clamped: Int) {
    if (!pendingTtsDownloads.add(clamped)) return
    if (pendingTtsDownloads.size == 1) updateTtsState(DownloadState.Downloading(0, clamped))
    ttsExecutor.execute {
      updateTtsState(DownloadState.Downloading(0, clamped))
      val cues = DownloadCues()
      try {
        val modelId = modelIdForQuality(clamped)
        runBlocking {
          TurboLocalTtsBridge.downloadRemoteModel(app, modelId) { pct ->
            val clampedPct = pct.coerceIn(0, 99)
            updateTtsState(DownloadState.Downloading(clampedPct, clamped))
            if (clamped == CLONE_QUALITY && waitingForHigh != null) {
              updateCloneState(DownloadState.Downloading(clampedPct * 70 / 100, CLONE_QUALITY))
            }
            cues.percent = clampedPct
          }
        }
        if (!isQualityInstalled(app, clamped)) {
          throw IOException("Dữ liệu giọng nói tải về chưa đầy đủ.")
        }
        finishDownload(clamped, DownloadState.Ready)
        if (clamped == InternalAiTts.QUALITY_LOW
            && com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(app)) {
          val prefs = com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(app)
          if (prefs.getBoolean(PREF_AI_VOICE_ACTIVATE_ON_READY, false)) {
            prefs.edit()
              .putBoolean(PREF_AI_VOICE_ACTIVATE_ON_READY, false)
              .putString(
                com.google.android.accessibility.utils.output.FailoverTextToSpeech.PREF_TTS_ENGINE_KEY,
                InternalAiTts.ENGINE_ID,
              )
              .apply()
          }
        }
        cues.finish(true)
      } catch (e: Exception) {
        LogUtils.e(TAG, e, "Failed to download voice data for quality=$clamped")
        finishDownload(clamped, DownloadState.Failed(safeErrorMessage(e)))
        cues.finish(false)
      }
    }
  }

  private fun finishDownload(quality: Int, result: DownloadState) {
    synchronized(ttsLock) {
      pendingTtsDownloads.remove(quality)
      updateTtsState(result)
      if (quality == CLONE_QUALITY) {
        val app = waitingForHigh
        waitingForHigh = null
        if (app != null) {
          if (result is DownloadState.Ready) downloadAuxiliary(app, 70)
          else updateCloneState(result)
        }
      }
    }
  }

  fun ensureCloneDownloading(context: Context) {
    val app = context.applicationContext
    com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(app)
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(app)) {
      updateCloneState(DownloadState.Failed("Nhân bản giọng nói yêu cầu bản quyền Meridian đang hoạt động."))
      return
    }
    cleanupLegacyModelsOnce(app)
    if (isCloneReady(app)) {
      updateCloneState(DownloadState.Ready)
      return
    }
    synchronized(cloneLock) {
      if (cloneState is DownloadState.Downloading) return
      updateCloneState(DownloadState.Downloading(0, CLONE_QUALITY))
    }
    synchronized(ttsLock) {
      if (!isQualityInstalled(app, CLONE_QUALITY)) {
        waitingForHigh = app
        enqueueQuality(app, CLONE_QUALITY)
        return
      }
    }
    downloadAuxiliary(app, 0)
  }

  private fun downloadAuxiliary(app: Context, start: Int) {
    cloneExecutor.execute {
      val cues = DownloadCues()
      try {
        runBlocking {
          TurboLocalTtsBridge.downloadCloneAuxiliary(app) { pct ->
            val clampedPct = pct.coerceIn(0, 99)
            updateCloneState(DownloadState.Downloading(start + clampedPct * (100 - start) / 100, CLONE_QUALITY))
            cues.percent = clampedPct
          }
        }
        if (!isCloneReady(app)) {
          throw IOException("Dữ liệu nhân bản giọng tải về chưa đầy đủ.")
        }
        updateCloneState(DownloadState.Ready)
        cues.finish(true)
      } catch (e: Exception) {
        LogUtils.e(TAG, "Voice cloning download failed: ${e.javaClass.simpleName}")
        updateCloneState(DownloadState.Failed(safeErrorMessage(e)))
        cues.finish(false)
      }
    }
  }

  internal fun cleanupLegacyModelsOnce(app: Context) {
    if (legacyCleaned) return
    legacyCleaned = true
    cloneExecutor.execute {
      runCatching { TurboLocalTtsBridge.cleanStaleDrafts(app) }
      val legacyFiles = listOf(
        "ai_tts_fp32",
        "ai_tts_clone",
        "donglao-audiosr-v1",
        "donglao-audiosr-v1-staging",
        "donglao-audiosr-v1-backup",
        "donglao-teacher-int8-v1",
        "donglao-teacher-int8-v1-staging",
        "donglao-teacher-int8-v1-backup",
        "donglao-teacher-int8-v1-download.zip",
        "donglao-keybank",
      )
      for (name in legacyFiles) {
        runCatching { File(app.filesDir, name).deleteRecursively() }
      }
      val legacyNoBackup = listOf(
        "donglao-encoder-v1",
        "donglao-clones-v1",
        "local-tts/vieneu-turbo-int8-r2",
        "local-tts/vieneu-turbo-int8",
        "local-tts/vieneu-turbo-int8-optimized",
        "local-tts/vieneu-turbo-gguf-q8",
      )
      for (name in legacyNoBackup) {
        runCatching { File(app.noBackupFilesDir, name).deleteRecursively() }
      }
    }
  }

  private fun updateTtsState(next: DownloadState) {
    if (ttsState == next) return
    ttsState = next
    main.post {
      for (listener in ttsListeners) listener(next)
    }
  }

  private fun updateCloneState(next: DownloadState) {
    if (cloneState == next) return
    cloneState = next
    main.post {
      for (listener in cloneListeners) listener(next)
    }
  }

  internal fun progressPitch(percent: Int): Double = 440.0 + 6.6 * percent.coerceIn(0, 100)

  private class DownloadCues {
    @Volatile var percent = 0
    private var lastBucket = 0
    private var lastPlayed = 0L

    init {
      cueExecutor.execute {
        playToneSequence(listOf(progressPitch(0) to 110))
        lastPlayed = SystemClock.elapsedRealtime()
      }
    }

    private val pulse = cueExecutor.scheduleWithFixedDelay({
      val value = percent
      val now = SystemClock.elapsedRealtime()
      if (value / 5 > lastBucket || now - lastPlayed >= 3000L) {
        lastBucket = value / 5
        lastPlayed = now
        playToneSequence(listOf(progressPitch(value) to 90))
      }
    }, 350L, 350L, TimeUnit.MILLISECONDS)

    fun finish(success: Boolean) {
      pulse.cancel(false)
      cueExecutor.execute {
        if (success) playToneSequence(listOf(1108.73 to 90, 1318.51 to 145))
        else playToneSequence(listOf(392.0 to 90, 261.63 to 130))
      }
    }
  }

  internal fun prepareStaticCue(state: Int, samples: Int, write: () -> Int): Boolean =
    (state == AudioTrack.STATE_NO_STATIC_DATA || state == AudioTrack.STATE_INITIALIZED) &&
      samples > 0 && write() == samples

  private fun playToneSequence(notes: List<Pair<Double, Int>>) {
    runCatching {
      val sampleRate = 48_000
      val gapSamples = (sampleRate * 0.025).toInt()
      val totalSamples = notes.sumOf { (sampleRate * it.second) / 1000 } + gapSamples * (notes.size - 1).coerceAtLeast(0)
      if (totalSamples <= 0) return
      val pcm = ShortArray(totalSamples)
      var offset = 0
      val amplitude = 0.27 * Short.MAX_VALUE
      for ((idx, pair) in notes.withIndex()) {
        val (freq, durationMs) = pair
        val len = (sampleRate * durationMs) / 1000
        for (i in 0 until len) {
          val window = 0.5 * (1.0 - cos(2.0 * PI * i / (len - 1).coerceAtLeast(1)))
          val sample = sin(2.0 * PI * freq * i / sampleRate) * window * amplitude
          pcm[offset + i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        offset += len
        if (idx < notes.lastIndex) offset += gapSamples
      }
      val minBuf = AudioTrack.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      ).coerceAtLeast(4096)
      val bufBytes = maxOf(minBuf, pcm.size * 2)
      val track = AudioTrack.Builder()
        .setAudioAttributes(
          AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build(),
        )
        .setAudioFormat(
          AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build(),
        )
        .setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(bufBytes)
        .build()
      try {
        check(prepareStaticCue(track.state, pcm.size) { track.write(pcm, 0, pcm.size) })
        check(track.state == AudioTrack.STATE_INITIALIZED)
        track.play()
        val deadline = SystemClock.elapsedRealtime() + totalSamples * 1000L / sampleRate + 600L
        while (track.playbackHeadPosition < totalSamples && SystemClock.elapsedRealtime() < deadline) {
          Thread.sleep(10L)
        }
        Thread.sleep(40L)
      } finally {
        runCatching { track.stop() }
        runCatching { track.release() }
      }
    }.onFailure { LogUtils.e(TAG, it, "Could not play voice download cue") }
  }

  private fun safeErrorMessage(e: Exception): String =
    when (e) {
      is java.net.UnknownHostException,
      is java.net.ConnectException,
      is java.net.SocketTimeoutException,
      is javax.net.ssl.SSLException -> "Vui lòng kiểm tra kết nối mạng."
      else -> {
        val msg = e.message.orEmpty()
        val blocked = listOf("http", "drive", "onnx", "vieneu", "turbo", "moss", "huggingface", "manifest", ".co")
        if (msg.isNotEmpty() && blocked.none { msg.contains(it, ignoreCase = true) }) {
          msg
        } else {
          "Lỗi kết nối."
        }
      }
    }
}

internal class VoiceDownloadDialog : Application.ActivityLifecycleCallbacks {
  private var owner: Activity? = null
  private var dialog: AlertDialog? = null
  private var dismissed = false

  fun register(app: Application) {
    app.registerActivityLifecycleCallbacks(this)
    val refresh: (AiVoiceModels.DownloadState) -> Unit = { update(AiVoiceModels.downloading()) }
    AiVoiceModels.addTtsListener(refresh)
    AiVoiceModels.addCloneListener(refresh)
  }

  private fun close() {
    dialog?.dismiss()
    dialog = null
  }

  internal fun update(active: Boolean) {
    if (!active) {
      dismissed = false
      close()
      return
    }
    val activity = owner ?: return
    if (dismissed || dialog != null || activity.isFinishing || activity.isDestroyed) return
    try {
      dialog = AlertDialog.Builder(activity)
        .setMessage(AiVoiceModels.DOWNLOAD_LABEL)
        .setOnCancelListener { if (dialog === it) dismissed = true }
        .show()
    } catch (_: android.view.WindowManager.BadTokenException) {
      dismissed = true
    }
  }

  override fun onActivityResumed(activity: Activity) {
    if (activity !== owner) {
      close()
      owner = activity
      dismissed = false
    }
    update(AiVoiceModels.downloading())
  }

  override fun onActivityPaused(activity: Activity) {
    if (activity === owner) {
      close()
      owner = null
    }
  }

  override fun onActivityDestroyed(activity: Activity) = onActivityPaused(activity)
  override fun onActivityCreated(activity: Activity, state: Bundle?) {}
  override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
  private var started = 0

  override fun onActivityStarted(activity: Activity) {
    if (started++ == 0 || activity is AiVoiceCloneActivity) AiVoiceModels.openVoicePack(activity)
  }

  override fun onActivityStopped(activity: Activity) {
    started = (started - 1).coerceAtLeast(0)
  }
}
