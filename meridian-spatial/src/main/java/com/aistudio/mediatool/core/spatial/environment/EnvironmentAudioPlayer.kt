package com.aistudio.mediatool.core.spatial.environment

import android.content.BroadcastReceiver
import com.aistudio.mediatool.core.MediaCachePins
import com.aistudio.mediatool.core.SpatialStorageBudget
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import com.aistudio.mediatool.core.spatial.HrtfSelection
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.aistudio.mediatool.core.diagnostics.DiagnosticLogger
import com.aistudio.mediatool.core.spatial.HeadphoneEqProfile
import com.aistudio.mediatool.core.spatial.SpatialPerformanceMonitor
import com.aistudio.mediatool.core.media.OwnedFfmpeg
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope

internal class RoomSourceUnavailable(message: String, cause: Throwable? = null) :
    java.io.IOException(message, cause)

/**
 * Real-time multi-device + spatial 3D SFX environment audio engine backed by [SteamAudioEnvironmentBridge].
 *
 * Source slot layout (8 total Steam Audio sources):
 * - Slots `0..5`: Up to 6 user-placed audio devices (speakers).
 * - Slot `6`: 3D spatial footsteps (placed beneath alternating left/right feet at floor height Z=0.05m).
 * - Slot `7`: 3D spatial world impacts (wall/ceiling/floor bumps at exact collision point, elevate, pickup/place).
 *
 * Every physical world SFX passes through the exact same Steam Audio HRTF + ray-traced room reverb
 * as the music, so bumping a left wall sounds on the left, bumping the ceiling sounds overhead,
 * and footsteps echo realistically according to the room's (X, Y, Z) size and wall materials.
 */
class EnvironmentAudioPlayer(
    context: Context,
    initialPreset: SavedEnvironmentPreset,
    private val sofaHrtfPath: String? = null,
    private val headphoneEq: HeadphoneEqProfile? = null,
    initialOptions: EnvironmentSimulationOptions = EnvironmentSimulationOptions(),
    initialPlaybackBuffer: EnvironmentPlaybackBuffer = EnvironmentPlaybackBuffer.AUTO,
    val simulationWorkerThreads: Int = 2,
    val dspWorkerThreads: Int = 2,
    val queueOwned: Boolean = false,
    private val layoutOnly: Boolean = false,
) {
    data class PlacedAudioDevice(
        val id: String,
        val slotIndex: Int,
        val displayName: String,
        val x: Float,
        val y: Float,
        val z: Float,
        val pcmFile: File,
        val totalFrames: Long,
        val gain: Float = 1.0f,
        val isPlaying: Boolean = true,
        val looping: Boolean = true,
        val muted: Boolean = false,
        val solo: Boolean = false,
        val radiusM: Float = RoomSpeakerAcousticProfile.DEFAULT_CUSTOM.radiusM,
        val directivityWeight: Float = RoomSpeakerAcousticProfile.DEFAULT_CUSTOM.directivityWeight,
        val directivityPower: Float = 1.5f,
        val yawDeg: Float = 180.0f,
        val pitchDeg: Float = 0.0f,
        val speakerType: SpeakerType = SpeakerType.FULL_RANGE,
        val stereoGroupId: String? = null,
        val loopSeam: EnvironmentLoopSeam? = null,
    ) {
        val durationSeconds: Float
            get() = totalFrames.toFloat() / SAMPLE_RATE.toFloat()
    }

    private class OneShotPcmState {
        var samples: FloatArray? = null
        var cursor: Int = 0
        var gain: Float = 1.0f
        val isActive: Boolean
            get() = samples != null && cursor < (samples?.size ?: 0)
    }

    companion object {
        const val MAX_DEVICES = 6
        private const val SLOT_SFX_FOOTSTEP = 6
        private const val SLOT_SFX_WORLD = 7
        private const val TOTAL_BRIDGE_SOURCES = 8
        const val SAMPLE_RATE = 48000
        private const val FRAME_SIZE = 512
        private const val BLOCK_FRAMES = 512 // ~10.6 ms latency for crisp 3D footsteps & wall bumps
    }

    private val appContext = context.applicationContext
    @Volatile private var roomPreset: SavedEnvironmentPreset = initialPreset.normalized()
    @Volatile private var preferredOutput: AudioDeviceInfo? = null

    internal fun requestOutput(device: AudioDeviceInfo?): Boolean {
        if (released.get() || layoutOnly || device?.isSink == false) return false
        if (preferredOutput?.id != device?.id) {
            preferredOutput = device
            hardStopRequested.set(true)
        }
        return true
    }
    @Volatile private var roomAcoustics = roomPreset.toEnvironmentConfig()
    // Fail before opening threads/cache/native resources. Never silently select Balanced.
    @Volatile private var simulationOptions: EnvironmentSimulationOptions = EnvironmentMixPolicy.options(initialOptions).also { requested ->
        if (!layoutOnly && (requested.qualityTier.fullConvolution || requested.longRoomIr)) {
            val plan = EnvironmentReflectionPlan.resolve(roomAcoustics, requested)
            EnvironmentQualityAdmission.requireSwitchMemory(appContext, requested.qualityTier, TOTAL_BRIDGE_SOURCES, plan.capacitySec)
        }
    }
    @Volatile private var playbackBuffer = initialPlaybackBuffer
    fun setPlaybackBuffer(buffer: EnvironmentPlaybackBuffer) { playbackBuffer = buffer }
    @Volatile private var preferAudioTrackAfterFailure = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Keep the producer separate from shared IO workers and the AAudio callback.
    private val renderDispatcher = Executors.newSingleThreadExecutor { task ->
        Thread(task, "EnvironmentAudioRender")
    }.asCoroutineDispatcher()
    private val released = AtomicBoolean(false)
    private val globalPlaying = AtomicBoolean(false)
    @Volatile internal var queueOnCompleted: (() -> Unit)? = null
    @Volatile internal var queueOnLayout: ((List<PlacedAudioDevice>) -> Unit)? = null
    @Volatile private var queueGain = 1f
    private val queueFinished = AtomicBoolean(false)
    private val queueTransport = RoomQueueTransport()
    @Volatile private var emptyQueuePositionMs: Long = 0L
    private val deviceLock = Any()
    private val importMutex = Mutex()
    @Volatile private var queuePcm: RoomQueuePcm? = null
    @Volatile private var deferredSeekFrame = -1L

    internal suspend fun prepareQueuePcm(uri: Uri) {
        check(queueOwned && !layoutOnly && acceptQueueUri(uri))
        val pcm = RoomQueuePcm(cacheDir)
        queuePcm = pcm
        try {
            pcm.start(scope, appContext, uri, onComplete = {
                synchronized(deviceLock) {
                    for (i in devices.indices) devices[i] = devices[i].copy(totalFrames = pcm.durationFrames)
                    _placedDevices.value = devices.toList()
                }
            }, onError = { message -> _playbackError.value = message })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw RoomSourceUnavailable("Không chuẩn bị được nguồn âm cho Phòng ảo.", error)
        }
        queueMonoPcm = pcm.file
        queueStereoPcm = pcm.file to pcm.file
    }

    private fun openSpeakerReader(file: File, channel: RoomChannel) =
        BufferedPcmReader(RandomAccessFile(file, "r"), if (file == queuePcm?.file) channel else RoomChannel.MONO)

    private var queueSourceUri: Uri? = null
    private var queueMonoPcm: File? = null
    private var queueStereoPcm: Pair<File, File>? = null

    private fun acceptQueueUri(uri: Uri): Boolean {
        if (!queueOwned) return true
        if (queueSourceUri == null) queueSourceUri = uri
        return queueSourceUri == uri
    }
    private val activeImport = AtomicReference<Job?>(null)

    private suspend fun <T> withImport(action: suspend () -> Result<T>): Result<T> = coroutineScope {
        importMutex.withLock {
            if (released.get()) return@withLock Result.failure(IllegalStateException("Môi trường 3D đã đóng"))
            val owner = checkNotNull(currentCoroutineContext()[Job])
            activeImport.set(owner)
            try {
                if (released.get()) owner.cancel()
                owner.ensureActive()
                action()
            } finally { activeImport.compareAndSet(owner, null) }
        }
    }
    private val retiringSlots = mutableSetOf<Int>()
    private val retirementReadySlots = mutableSetOf<Int>() // reader closed; wait for audio thread to drain
    private val slotOwners = arrayOfNulls<String>(MAX_DEVICES)
    private val slotIoLocks = Array(MAX_DEVICES) { Any() }
    private val slotToneProcessors = Array(MAX_DEVICES) { SpeakerToneProcessor(SAMPLE_RATE.toFloat()) }
    private val sfxLock = Any()
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val focusLock = Any()
    private var focusRequest: AudioFocusRequest? = null
    @Volatile private var hasAudioFocus = false
    @Volatile private var outputNeedsUserResume = false
    @Volatile private var focusDuckGain = 1.0f
    private var noisyReceiverRegistered = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
      synchronized(focusLock) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> {
                hasAudioFocus = false
                focusDuckGain = 1.0f
                outputNeedsUserResume = true
                hardStopRequested.set(true)
                pauseAll()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                focusDuckGain = 0.25f
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                focusDuckGain = 1.0f
            }
        }
      }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) synchronized(focusLock) {
                outputNeedsUserResume = true
                hardStopRequested.set(true)
                pauseAll()
                abandonPlaybackAudioFocus()
            }
        }
    }

    val currentSimulationOptions: EnvironmentSimulationOptions
        get() = simulationOptions
    @Volatile internal var currentSofaPath = sofaHrtfPath
        private set
    private val initialPlan = EnvironmentReflectionPlan.resolve(roomAcoustics, simulationOptions)
    private val bridge: SteamAudioEnvironmentBridge? = if (layoutOnly) null else SteamAudioEnvironmentBridge.create(
        sampleRate = SAMPLE_RATE,
        frameSize = FRAME_SIZE,
        maxSources = TOTAL_BRIDGE_SOURCES,
        maxOrder = EnvironmentQualityTier.MAX_AMBISONICS_ORDER,
        maxDurationSec = initialPlan.capacitySec,
        sofaPath = sofaHrtfPath,
        lazyMusicSlots = MAX_DEVICES,
        qualityTier = simulationOptions.qualityTier,
        simulationThreads = simulationWorkerThreads,
        dspThreads = dspWorkerThreads,
    )

    private val cacheDir = File(appContext.cacheDir, "env_audio_${UUID.randomUUID().toString().take(8)}").apply {
        mkdirs()
        MediaCachePins.pin(this)
    }
    fun reflectionDurationSeconds(options: EnvironmentSimulationOptions): Float = EnvironmentReflectionPlan.resolve(roomAcoustics, options).durationSec
    private val devices = mutableListOf<PlacedAudioDevice>()
    private val deviceReaders = arrayOfNulls<BufferedPcmReader>(MAX_DEVICES)
    private val deviceCursorFrames = Array(MAX_DEVICES) { AtomicLong(0L) }
    private val pendingSeekFrames = Array(MAX_DEVICES) { AtomicLong(-1L) }
    // Accessed only under the slot I/O lock. A deliberate seek is not a loop wrap.
    private val loopWrapped = BooleanArray(MAX_DEVICES)

    // Preloaded 48 kHz mono float32 PCM clips for spatial 3D SFX
    @Volatile private var pcmFootstepHardVariants: List<FloatArray> = emptyList()
    @Volatile private var pcmFootstepCarpet: FloatArray? = null
    private var footstepVariantIndex = 0
    @Volatile private var pcmWallBump: FloatArray? = null
    @Volatile private var pcmDevicePickup: FloatArray? = null
    @Volatile private var pcmDevicePlace: FloatArray? = null
    @Volatile private var pcmElevateUp: FloatArray? = null
    @Volatile private var pcmElevateDown: FloatArray? = null

    private val sfxFootstepState = OneShotPcmState()
    private val sfxWorldState = OneShotPcmState()
    private var footstepLeftRightToggle = false
    private val footstepTriggerSeq = AtomicLong(0L)
    private val worldTriggerSeq = AtomicLong(0L)
    @Volatile private var footstepSlotActive = false
    @Volatile private var worldSlotActive = false
    private var footstepPreparing = false // guarded by sfxLock
    private var worldPreparing = false
    private val hardStopRequested = AtomicBoolean(false)
    private val qualityChanging = AtomicBoolean(false)
    private val renderIdle = AtomicBoolean(false)

    private val _placedDevices = MutableStateFlow<List<PlacedAudioDevice>>(emptyList())
    val placedDevices: StateFlow<List<PlacedAudioDevice>> = _placedDevices.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private var playbackJob: Job? = null
    private val _playbackError = MutableStateFlow<String?>(null)
    val playbackError: StateFlow<String?> = _playbackError.asStateFlow()
    private val _performanceWarning = MutableStateFlow<String?>(null)
    val performanceWarning: StateFlow<String?> = _performanceWarning.asStateFlow()

    private var nativeConfigReady = false

    init {
        bridge?.let { b ->
            val cfg = roomPreset.toEnvironmentConfig().copy(options = simulationOptions, sources = emptyList())
            headphoneEq?.let { b.setHeadphoneEq(it) }
            nativeConfigReady = b.applyConfig(cfg, runSync = true, plan = initialPlan)
            if (nativeConfigReady) for (i in 0 until TOTAL_BRIDGE_SOURCES) {
                b.updateSource(
                    EnvironmentSource(
                        index = i,
                        label = if (i < MAX_DEVICES) "Loa ${i + 1}" else "SFX $i",
                        x = 0f,
                        y = 0f,
                        z = 1.4f,
                        gain = 0f,
                        active = false,
                    ),
                )
            }
        }
        if (!queueOwned) runCatching {
            ContextCompat.registerReceiver(
                appContext,
                becomingNoisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        }
        DiagnosticLogger.info(
            component = "EnvironmentAudioPlayer",
            event = "env_player_init",
            fields = mapOf("native_ready" to (bridge?.isOpen == true), "has_sofa" to (sofaHrtfPath != null)),
        )
        if (layoutOnly) {
            renderIdle.set(true)
        } else {
            scope.launch { preloadSpatialSfxAssets() }
            startAudioEngine()
        }
        startSimulationDiagnostics()
    }

    private fun requestPlaybackAudioFocus(): Boolean = synchronized(focusLock) {
        if (released.get()) return@synchronized false
        if (queueOwned) return@synchronized true
        val am = audioManager ?: return@synchronized false
        if (hasAudioFocus) return@synchronized true
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
                .also { focusRequest = it }
            am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        if (granted) {
            hasAudioFocus = true
            focusDuckGain = 1.0f
        } else {
            _playbackError.value = "Không được cấp quyền phát âm thanh. Hãy thử lại."
        }
        granted
    }

    private fun resumeMusicPlayback() = synchronized(focusLock) {
        if (!layoutOnly && !qualityChanging.get() && requestPlaybackAudioFocus()) {
            outputNeedsUserResume = false
            _playbackError.value = null
            _performanceWarning.value = null
            globalPlaying.set(true)
            _isPlaying.value = true
        }
    }

    private fun abandonPlaybackAudioFocus() = synchronized(focusLock) {
        val am = audioManager ?: return@synchronized
        if (!hasAudioFocus) return@synchronized
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        } else {
            @Suppress("DEPRECATION")
            runCatching { am.abandonAudioFocus(audioFocusListener) }
        }
        hasAudioFocus = false
        focusDuckGain = 1.0f
    }

    val isNativeReady: Boolean
        get() = nativeConfigReady && bridge?.isOpen == true

    private fun roomDims(): RoomDimensions =
        RoomDimensions(roomPreset.widthX, roomPreset.lengthY, roomPreset.heightZ)

    private suspend fun preloadSpatialSfxAssets() {
        pcmWallBump = loadWavAssetMonoFloat("env_sfx/wall_bump.wav")
        pcmDevicePickup = loadWavAssetMonoFloat("env_sfx/device_pickup.wav")
        pcmDevicePlace = loadWavAssetMonoFloat("env_sfx/device_place.wav")
        pcmElevateUp = loadWavAssetMonoFloat("env_sfx/elevate_up.wav")
        pcmElevateDown = loadWavAssetMonoFloat("env_sfx/elevate_down.wav")
        pcmFootstepHardVariants = listOf(
            "env_sfx/footstep_hard_1.wav",
            "env_sfx/footstep_hard_2.wav",
            "env_sfx/footstep_hard_3.wav",
            "env_sfx/footstep_hard_4.wav",
        ).mapNotNull { loadWavAssetMonoFloat(it) }
        pcmFootstepCarpet = decodeAssetViaFfmpegToMonoFloat("env_sfx/footstep_carpet.ogg")
    }

    private fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) return input
        val outLen = ((input.size.toLong() * dstRate.toLong()) / srcRate.toLong()).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val lastIdx = input.lastIndex
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx0 = pos.toInt().coerceIn(0, lastIdx)
            val idx1 = (idx0 + 1).coerceAtMost(lastIdx)
            val frac = (pos - idx0).toFloat()
            out[i] = input[idx0] + (input[idx1] - input[idx0]) * frac
        }
        return out
    }

    private suspend fun loadWavAssetMonoFloat(assetPath: String): FloatArray? = runCatching {
        val bytes = appContext.assets.open(assetPath).use { it.readBytes() }
        if (bytes.size < 44) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val audioFormat = buf.getShort(20).toInt()
        val channels = buf.getShort(22).toInt().coerceAtLeast(1)
        val wavSampleRate = buf.getInt(24)
        val bitsPerSample = buf.getShort(34).toInt()
        if (audioFormat != 1 || bitsPerSample != 16 || wavSampleRate <= 0) {
            return decodeAssetViaFfmpegToMonoFloat(assetPath)
        }

        var pos = 12
        var dataStart = -1
        var dataSize = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = buf.getInt(pos + 4)
            if (id == "data") {
                dataStart = pos + 8
                dataSize = chunkSize.coerceAtMost(bytes.size - dataStart)
                break
            }
            pos += 8 + chunkSize + (chunkSize and 1)
        }
        if (dataStart < 0 || dataSize <= 0) return null

        val totalFrames = dataSize / (2 * channels)
        val out = FloatArray(totalFrames)
        buf.position(dataStart)
        for (i in 0 until totalFrames) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += buf.short / 32768f
            }
            out[i] = sum / channels
        }
        if (wavSampleRate != SAMPLE_RATE) resampleLinear(out, wavSampleRate, SAMPLE_RATE) else out
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    private suspend fun decodeAssetViaFfmpegToMonoFloat(assetPath: String): FloatArray? = runCatching {
        val tmpIn = File(cacheDir, "sfx_in_${assetPath.substringAfterLast('/')}")
        val tmpOut = File(cacheDir, "sfx_out_${assetPath.substringAfterLast('/')}.f32")
        appContext.assets.open(assetPath).use { input ->
            tmpIn.outputStream().use { output -> input.copyTo(output) }
        }
        try {
            val cmd = "-y -i \"${tmpIn.absolutePath}\" -vn -ac 1 -ar $SAMPLE_RATE -f f32le \"${tmpOut.absolutePath}\""
            val session = OwnedFfmpeg.execute(cmd)
            if (!ReturnCode.isSuccess(session.returnCode) || !tmpOut.isFile || tmpOut.length() < 4L) {
                return null
            }
            val raw = tmpOut.readBytes()
            val count = raw.size / 4
            val out = FloatArray(count)
            val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) out[i] = bb.float
            out
        } finally {
            runCatching { tmpIn.delete() }
            runCatching { tmpOut.delete() }
        }
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    private fun deactivateSfxSlot(slotIndex: Int) {
        bridge?.updateSource(
            EnvironmentSource(
                index = slotIndex,
                label = "SFX $slotIndex",
                x = 0f,
                y = 0f,
                z = 1.4f,
                gain = 0f,
                active = false,
            ),
        )
    }

    private fun triggerSpatialSfx(
        slotIndex: Int,
        label: String,
        x: Float,
        y: Float,
        z: Float,
        radiusM: Float,
        sourceGain: Float,
        state: OneShotPcmState,
        clip: FloatArray,
        clipGain: Float,
        seqCounter: AtomicLong,
        isFootstep: Boolean,
    ): Boolean {
        if (layoutOnly || released.get() || qualityChanging.get() || outputNeedsUserResume || hardStopRequested.get() || !requestPlaybackAudioFocus()) return false
        val seq = synchronized(sfxLock) {
            if (qualityChanging.get()) return false
            if (isFootstep) footstepPreparing = true else worldPreparing = true
            seqCounter.incrementAndGet()
        }
        val src = EnvironmentSource(
            index = slotIndex,
            label = label,
            x = x,
            y = y,
            z = z,
            radiusM = radiusM,
            gain = sourceGain,
            active = true,
        ).clampedTo(roomDims())
        // When 2+ speakers are actively playing, let the background simulation worker
        // handle direct updates instead of blocking on simRunMutex_ every footstep.
        val skipSyncDirect = globalPlaying.get() && _placedDevices.value.size >= 2
        scope.launch {
            try {
                synchronized(sfxLock) {
                    if (released.get() || seqCounter.get() != seq || hardStopRequested.get()) return@launch
                    // A superseded trigger must never overwrite the newest source position.
                    bridge?.updateSource(src)
                    if (isFootstep) footstepSlotActive = true else worldSlotActive = true
                }
                if (!skipSyncDirect) {
                    bridge?.runDirectSimulationSync()
                }
                synchronized(sfxLock) {
                    if (released.get() || seqCounter.get() != seq || hardStopRequested.get()) return@synchronized
                    if (isFootstep) footstepSlotActive = true else worldSlotActive = true
                    state.samples = clip
                    state.cursor = 0
                    state.gain = clipGain
                }
            } finally {
                synchronized(sfxLock) {
                    if (seqCounter.get() == seq) {
                        if (isFootstep) footstepPreparing = false else worldPreparing = false
                    }
                }
            }
        }
        return true
    }

    fun play3dFootstep(listenerPose: ListenerPose, isSoftFloor: Boolean): Boolean {
        val hardVariants = pcmFootstepHardVariants
        val hardClip = if (hardVariants.isNotEmpty()) {
            val idx = footstepVariantIndex % hardVariants.size
            footstepVariantIndex = (footstepVariantIndex + 1) % hardVariants.size
            hardVariants[idx]
        } else {
            null
        }
        val clip = (if (isSoftFloor) pcmFootstepCarpet else hardClip)
            ?: hardClip
            ?: pcmFootstepCarpet
            ?: return false
        footstepLeftRightToggle = !footstepLeftRightToggle
        val sideOffset = if (footstepLeftRightToggle) -0.18f else 0.18f
        val yawRad = Math.toRadians(listenerPose.yawDeg.toDouble())
        val footX = listenerPose.x + (cos(yawRad) * sideOffset).toFloat()
        val footY = listenerPose.y - (sin(yawRad) * sideOffset).toFloat()
        return triggerSpatialSfx(
            slotIndex = SLOT_SFX_FOOTSTEP,
            label = "Footstep",
            x = footX,
            y = footY,
            z = 0.15f,
            radiusM = 0.15f,
            sourceGain = 1.25f,
            state = sfxFootstepState,
            clip = clip,
            clipGain = if (isSoftFloor) 1.15f else 1.0f,
            seqCounter = footstepTriggerSeq,
            isFootstep = true,
        )
    }

    fun play3dWallBump(impactX: Float, impactY: Float, impactZ: Float): Boolean {
        val clip = pcmWallBump ?: return false
        return triggerSpatialSfx(
            slotIndex = SLOT_SFX_WORLD,
            label = "WallBump",
            x = impactX,
            y = impactY,
            z = impactZ,
            radiusM = 0.2f,
            sourceGain = 1.45f,
            state = sfxWorldState,
            clip = clip,
            clipGain = 1.25f,
            seqCounter = worldTriggerSeq,
            isFootstep = false,
        )
    }

    fun play3dElevate(listenerPose: ListenerPose, isUp: Boolean): Boolean {
        val clip = (if (isUp) pcmElevateUp else pcmElevateDown) ?: return false
        val targetZ = if (isUp) listenerPose.z + 0.55f else listenerPose.z - 0.55f
        return triggerSpatialSfx(
            slotIndex = SLOT_SFX_WORLD,
            label = "Elevate",
            x = listenerPose.x,
            y = listenerPose.y,
            z = targetZ,
            radiusM = 0.15f,
            sourceGain = 1.0f,
            state = sfxWorldState,
            clip = clip,
            clipGain = 0.9f,
            seqCounter = worldTriggerSeq,
            isFootstep = false,
        )
    }

    fun play3dDeviceCue(x: Float, y: Float, z: Float, isPickup: Boolean) {
        val clip = (if (isPickup) pcmDevicePickup else pcmDevicePlace) ?: return
        triggerSpatialSfx(
            slotIndex = SLOT_SFX_WORLD,
            label = "DeviceCue",
            x = x,
            y = y,
            z = z,
            radiusM = 0.15f,
            sourceGain = 1.25f,
            state = sfxWorldState,
            clip = clip,
            clipGain = 1.1f,
            seqCounter = worldTriggerSeq,
            isFootstep = false,
        )
    }

    private fun pushSourceToBridgeLocked(dev: PlacedAudioDevice) {
        val anySolo = EnvironmentMixPolicy.hasSolo(devices)
        val activeCount = devices.count { EnvironmentMixPolicy.isAudible(it, anySolo) }.coerceAtLeast(1)
        val audible = EnvironmentMixPolicy.isAudible(dev, anySolo)
        val clamped = EnvironmentMixPolicy.source(dev, dev.slotIndex, audible, roomDims(), activeSpeakerCount = activeCount)
        bridge?.updateSource(clamped)
    }

    private fun syncAllSourcesLocked() {
        devices.forEach { pushSourceToBridgeLocked(it) }
    }

    @Volatile private var pendingListenerPose: ListenerPose? = null

    fun updateRoomPreset(nextPreset: SavedEnvironmentPreset): Boolean {
        val normalized = nextPreset.normalized()
        val nextConfig = normalized.toEnvironmentConfig()
        if (normalized == roomPreset) return true
        if (released.get()) return false
        val applied = EnvironmentMixPolicy.applyToRenderer(layoutOnly) {
            bridge?.updateRoomGeometry(nextConfig.room, nextConfig.surfaces, nextConfig.walls) == true
        }
        if (!applied) return false
        roomPreset = normalized
        roomAcoustics = nextConfig
        synchronized(deviceLock) {
            val dims = nextConfig.room
            var clampedAny = false
            for (i in devices.indices) {
                val dev = devices[i]
                val pt = EnvironmentMixPolicy.source(dev, dev.slotIndex, false, dims)
                if (pt.x != dev.x || pt.y != dev.y || pt.z != dev.z) {
                    devices[i] = dev.copy(x = pt.x, y = pt.y, z = pt.z)
                    clampedAny = true
                }
            }
            if (clampedAny) {
                _placedDevices.value = devices.toList()
                queueOnLayout?.invoke(_placedDevices.value)
            }
            syncAllSourcesLocked()
        }
        return applied
    }

    fun updateListenerPose(pose: ListenerPose) {
        val safe = pose.clampedTo(roomDims())
        if (qualityChanging.get()) {
            pendingListenerPose = safe
            return
        }
        bridge?.updateListenerPose(safe)
    }

    // Mix-only changes remain lightweight. Tier changes must drain the old engine.
    fun updateSimulationOptions(options: EnvironmentSimulationOptions): Boolean {
        val next = EnvironmentMixPolicy.options(options)
        if (released.get() || qualityChanging.get() || next.qualityTier != simulationOptions.qualityTier ||
            next.longRoomIr != simulationOptions.longRoomIr) return false
        if (!EnvironmentMixPolicy.applyToRenderer(layoutOnly) {
                bridge?.updateSimulationOptions(next, EnvironmentReflectionPlan.resolve(roomAcoustics, next)) == true
            }) return false
        simulationOptions = next
        return true
    }

    private suspend fun awaitIdle() {
        val start = android.os.SystemClock.elapsedRealtime()
        val watchdogMs = (EnvironmentReflectionPlan.resolve(roomAcoustics, simulationOptions).drainWatchdogSec + 5L) * 1000L
        while (!renderIdle.get()) {
            currentCoroutineContext().ensureActive()
            check(!released.get() && playbackJob?.isActive == true) { "Môi trường 3D đã đóng." }
            check(android.os.SystemClock.elapsedRealtime() - start < watchdogMs) {
                "Chưa xả hết âm thanh cũ. Hãy thử lại."
            }
            delay(10)
        }
        check(!released.get()) { "Môi trường 3D đã đóng." }
    }

    private fun restoreRoomConfiguration(originalError: Exception, restore: () -> Unit) {
        try {
            restore()
        } catch (restoreError: Exception) {
            originalError.addSuppressed(restoreError)
            synchronized(focusLock) {
                val notify = queueOwned && queueTransport.requested
                queueTransport.pause()
                pauseAll()
                outputNeedsUserResume = true
                hardStopRequested.set(true)
                if (notify) _playbackError.value = "Không khôi phục được cấu hình âm thanh 3D."
            }
        }
    }

    private fun finishRoomReconfigure(): Unit = synchronized(focusLock) {
        qualityChanging.set(false)
        pendingListenerPose?.let { pose ->
            pendingListenerPose = null
            if (!released.get()) bridge?.updateListenerPose(pose)
        }
        if (queueOwned && queueTransport.requested && !released.get()) resumeMusicPlayback()
    }

    /** Pauses without resetting any source cursors or discarding the old tail. */
    suspend fun changeQuality(options: EnvironmentSimulationOptions) = withContext(Dispatchers.IO) {
        importMutex.withLock {
            check(!released.get() && qualityChanging.compareAndSet(false, true)) { "Đang xử lý môi trường 3D." }
            try {
                val next = EnvironmentMixPolicy.options(options)
                val old = simulationOptions
                if (next == old) return@withLock
                if (layoutOnly) {
                    simulationOptions = next
                    return@withLock
                }
                val oldPlan = EnvironmentReflectionPlan.resolve(roomAcoustics, old)
                val nextPlan = EnvironmentReflectionPlan.resolve(roomAcoustics, next)
                if (old.qualityTier.fullConvolution != next.qualityTier.fullConvolution ||
                    old.qualityTier.reflectionCapacityOrder != next.qualityTier.reflectionCapacityOrder ||
                    oldPlan.capacitySec != nextPlan.capacitySec) {
                    EnvironmentQualityAdmission.requireSwitchMemory(appContext, next.qualityTier, TOTAL_BRIDGE_SOURCES, nextPlan.capacitySec)
                }
                pauseAll()
                awaitIdle()
                val engine = checkNotNull(bridge)
                check(engine.updateSimulationOptions(next, nextPlan)) {
                    "Không thể chuẩn bị chất lượng đã chọn. Cấu hình trước đó được giữ nguyên."
                }
                val field = try {
                    engine.runSimulationSync()
                    check(engine.isFullConvolution() == next.qualityTier.fullConvolution)
                    val verified = checkNotNull(engine.readAmbisonicsDiagnostics())
                    check(verified.activeOrder == next.qualityTier.ambisonicsOrder &&
                        verified.capacityChannels == next.qualityTier.reflectionCapacityChannels)
                    verified
                } catch (e: Exception) {
                    restoreRoomConfiguration(e) {
                        check(engine.updateSimulationOptions(old, oldPlan))
                        engine.runSimulationSync()
                    }
                    throw e
                }
                simulationOptions = next
                _performanceWarning.value = null
                DiagnosticLogger.info("EnvironmentAudioPlayer", "quality_applied", fields = mapOf(
                    "tier" to next.qualityTier.name, "full_convolution" to next.qualityTier.fullConvolution,
                    "ambisonics_order" to field.activeOrder, "ambisonics_capacity_channels" to field.capacityChannels,
                    "ir_duration_sec" to nextPlan.durationSec, "reflection_bounces" to nextPlan.numBounces,
                ))
            } finally {
                finishRoomReconfigure()
            }
        }
    }

    suspend fun changeSofaHrtf(nextSofaPath: String?) = withContext(Dispatchers.IO) {
        importMutex.withLock {
            if (currentSofaPath == nextSofaPath) return@withLock
            if (layoutOnly) {
                HrtfSelection.requireUsable(nextSofaPath)
                currentSofaPath = nextSofaPath
                return@withLock
            }
            check(!released.get() && qualityChanging.compareAndSet(false, true)) { "Đang xử lý môi trường 3D." }
            try {
                pauseAll()
                awaitIdle()
                val engine = checkNotNull(bridge)
                check(engine.setSofaHrtf(nextSofaPath)) {
                    "Không thể nạp HRTF đã chọn. Giữ nguyên HRTF trước đó."
                }
                try {
                    engine.runSimulationSync()
                } catch (e: Exception) {
                    restoreRoomConfiguration(e) {
                        check(engine.setSofaHrtf(currentSofaPath))
                        engine.runSimulationSync()
                    }
                    throw e
                }
                currentSofaPath = nextSofaPath
            } finally {
                finishRoomReconfigure()
            }
        }
    }

    fun updateHeadphoneEq(eq: HeadphoneEqProfile) {
        if (!released.get()) {
            bridge?.setHeadphoneEq(eq)
        }
    }

    /** Offline Ultra must not compete with an active Ultra render loop. */
    suspend fun pauseForUltraExport() = withContext(Dispatchers.IO) {
        importMutex.withLock {
            check(!released.get() && qualityChanging.compareAndSet(false, true))
            try {
                pauseAll()
                awaitIdle()
            } finally {
                qualityChanging.set(false)
                pendingListenerPose?.let { pose ->
                    pendingListenerPose = null
                    if (!released.get()) bridge?.updateListenerPose(pose)
                }
            }
        }
    }

    /** Load or add user-placed geometry with no source, decoder, file or audio output. */
    internal suspend fun restoreEditableRoomLayout(layout: List<RoomSpeakerLayout>) {
        check(layoutOnly)
        withContext(Dispatchers.IO) { registerEditableLayout(layout, notify = false) }
    }

    internal suspend fun placeEditableSpeaker(
        listenerPose: ListenerPose,
        stereo: Boolean,
    ): Result<List<PlacedAudioDevice>> = withContext(Dispatchers.IO) {
        runCatching {
            check(layoutOnly)
            val existing = synchronized(deviceLock) { devices.map { Triple(it.x, it.y, it.z) } }
            registerEditableLayout(
                RoomSpeakerLayout.atListener(
                    listener = listenerPose,
                    room = roomDims(),
                    walls = roomPreset.walls,
                    stereo = stereo,
                    roomId = roomPreset.id,
                    existing = existing,
                ),
                notify = true,
            )
        }
    }

    private fun registerEditableLayout(entries: List<RoomSpeakerLayout>, notify: Boolean): List<PlacedAudioDevice> =
        synchronized(deviceLock) {
            check(layoutOnly && !released.get())
            val free = (0 until MAX_DEVICES).filter { index -> devices.none { it.slotIndex == index } }
            require(entries.size <= free.size) { "Không đủ vị trí loa trống." }
            val placed = ArrayList<PlacedAudioDevice>(entries.size)
            var stereoGroup: String? = null
            for ((index, geometry) in entries.withIndex()) {
                if (geometry.stereoLeft && entries.getOrNull(index + 1)?.stereoRight == true)
                    stereoGroup = "stereo_" + UUID.randomUUID()
                val id = "layout_" + UUID.randomUUID()
                val device = geometry.apply(PlacedAudioDevice(
                    id = id, slotIndex = free[index], displayName = "Loa", x = geometry.x,
                    y = geometry.y, z = geometry.z, pcmFile = File(cacheDir, id),
                    totalFrames = 0L, isPlaying = false, looping = false, stereoGroupId = stereoGroup,
                ))
                val point = EnvironmentMixPolicy.source(device, device.slotIndex, false, roomDims())
                placed += device.copy(x = point.x, y = point.y, z = point.z)
                if (geometry.stereoRight) stereoGroup = null
            }
            devices.addAll(placed)
            _placedDevices.value = devices.toList()
            if (notify) queueOnLayout?.invoke(_placedDevices.value)
            placed
        }

    suspend fun addDeviceFromFile(
        file: File,
        displayName: String,
        x: Float,
        y: Float,
        z: Float,
        autoPlay: Boolean = false,
    ): Result<PlacedAudioDevice> = withImport {
        addDeviceInternal(
        sourcePath = file.absolutePath,
        deleteSourceAfterDecode = false,
        displayName = displayName,
        x = x,
        y = y,
        z = z,
        autoPlay = autoPlay,
        )
    }

    suspend fun addDeviceAt(
        uri: Uri,
        displayName: String,
        x: Float,
        y: Float,
        z: Float,
        autoPlay: Boolean = false,
        yawDeg: Float = 180.0f,
    ): Result<PlacedAudioDevice> = withContext(Dispatchers.IO) {
        withImport {
        if (!acceptQueueUri(uri)) return@withImport Result.failure(RoomSourceUnavailable("Nguồn của loa đã thay đổi."))
        val shared = queueMonoPcm
        if (shared != null) return@withImport addDeviceInternal(
            sourcePath = "", deleteSourceAfterDecode = false, displayName = displayName,
            x = x, y = y, z = z, autoPlay = autoPlay, yawDeg = yawDeg, sharedPcm = shared,
        )
        val tempId = UUID.randomUUID().toString().take(8)
        val srcCopy = File(cacheDir, "env_src_$tempId.tmp")
        val copied = runCatching {
            SpatialStorageBudget.requireFree(cacheDir, SpatialStorageBudget.uriBytes(appContext, uri) ?: 0L, "sao chép nguồn âm")
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                SpatialStorageBudget.copyChecked(input, srcCopy)
            } ?: error("Không mở được tệp âm thanh")
        }
        if (copied.isFailure) {
            runCatching { srcCopy.delete() }
            val error = copied.exceptionOrNull() ?: IllegalStateException("Không mở được tệp")
            if (error is CancellationException) throw error
            return@withImport Result.failure(RoomSourceUnavailable("Không mở được tệp âm thanh.", error))
        }
        try {
        addDeviceInternal(
            sourcePath = srcCopy.absolutePath,
            deleteSourceAfterDecode = true,
            displayName = displayName,
            x = x,
            y = y,
            z = z,
            autoPlay = autoPlay,
            yawDeg = yawDeg,
        ).onSuccess { if (queueOwned) queueMonoPcm = it.pcmFile }
        } finally { srcCopy.delete() }
        }
    }

    private suspend fun addDeviceInternal(
        sourcePath: String,
        deleteSourceAfterDecode: Boolean,
        displayName: String,
        x: Float,
        y: Float,
        z: Float,
        autoPlay: Boolean,
        yawDeg: Float = 180.0f,
        sharedPcm: File? = null,
    ): Result<PlacedAudioDevice> = withContext(Dispatchers.IO) {
        runCatching {
            val slotIndex = synchronized(deviceLock) {
                if (devices.size >= MAX_DEVICES) error("Đã đạt tối đa $MAX_DEVICES loa")
                (0 until MAX_DEVICES).firstOrNull { idx -> idx !in retiringSlots && devices.none { it.slotIndex == idx } }
                    ?: error("Không còn vị trí loa trống; nếu vừa xóa loa, hãy để đuôi vang kết thúc rồi thử lại")
            }

            val id = "dev_${UUID.randomUUID().toString().take(8)}"
            val pcmFile = sharedPcm ?: File(cacheDir, "$id.f32")
            fun deleteStagedPcm() { if (sharedPcm == null) pcmFile.delete() }
            try {
                check(bridge?.prepareSourceReflection(slotIndex) == true) { "Không đủ tài nguyên để chuẩn bị phản xạ đầy đủ cho loa" }
                if (sharedPcm == null) {
                    try {
                        SpatialStorageBudget.requireDecode(File(sourcePath), cacheDir, 1)
                    } catch (e: IllegalArgumentException) {
                        throw RoomSourceUnavailable(e.message ?: "Không đủ bộ nhớ để giải mã.", e)
                    }
                    val cmd = "-y -i \"$sourcePath\" -vn -ac 1 -ar $SAMPLE_RATE -f f32le \"${pcmFile.absolutePath}\""
                    val session = OwnedFfmpeg.execute(cmd)
                    if (!ReturnCode.isSuccess(session.returnCode) || !pcmFile.isFile || pcmFile.length() < 4L || pcmFile.length() % 4L != 0L) {
                        DiagnosticLogger.error(
                            component = "EnvironmentAudioPlayer",
                            event = "ffmpeg_decode_failed",
                            message = session.failStackTrace ?: session.output?.takeLast(300),
                            fields = mapOf(
                                "return_code" to session.returnCode?.value,
                                "pcm_exists" to pcmFile.isFile,
                                "pcm_bytes" to if (pcmFile.isFile) pcmFile.length() else -1L,
                            ),
                        )
                        throw RoomSourceUnavailable("Không giải mã được tệp âm thanh.")
                    }
                }
            } catch (error: Throwable) {
                deleteStagedPcm()
                throw error
            } finally {
                if (deleteSourceAfterDecode) {
                    runCatching { File(sourcePath).delete() }
                }
            }

            if (released.get() || !currentCoroutineContext().isActive) {
                deleteStagedPcm()
                currentCoroutineContext().ensureActive()
                error("Môi trường 3D đã đóng")
            }
            val frames = queuePcm?.durationFrames ?: (pcmFile.length() / 4L)
            val clampedSrc = EnvironmentSource(
                index = slotIndex,
                label = displayName,
                x = x,
                y = y,
                z = z,
                active = true,
            ).clampedTo(roomDims())

            val projectedCount = synchronized(deviceLock) { devices.size + 1 }
            val roomProfile = RoomSpeakerAcousticProfile.forRoom(roomPreset.id, totalSpeakerCount = projectedCount)
            val loopSeam = if (queueOwned) null else try { EnvironmentLoopSeam.read(listOf(pcmFile), frames, SAMPLE_RATE).single() }
            catch (error: Throwable) { deleteStagedPcm(); throw error }
            val device = PlacedAudioDevice(
                id = id,
                slotIndex = slotIndex,
                displayName = displayName,
                x = clampedSrc.x,
                y = clampedSrc.y,
                z = clampedSrc.z,
                pcmFile = pcmFile,
                totalFrames = frames,
                isPlaying = autoPlay,
                radiusM = roomProfile.radiusM,
                directivityWeight = roomProfile.directivityWeight,
                yawDeg = ((yawDeg % 360f) + 540f) % 360f - 180f,
                loopSeam = loopSeam,
            )

            val stagedReader = try { openSpeakerReader(pcmFile, RoomChannel.MIX) }
            catch (error: Throwable) { deleteStagedPcm(); throw error }
            synchronized(slotIoLocks[slotIndex]) {
                runCatching { deviceReaders[slotIndex]?.close() }
                deviceReaders[slotIndex] = stagedReader
                slotOwners[slotIndex] = id
                slotToneProcessors[slotIndex].reset()
                deviceCursorFrames[slotIndex].set(0L)
                pendingSeekFrames[slotIndex].set(-1L)
                loopWrapped[slotIndex] = false
            }
            synchronized(deviceLock) {
                devices.add(device)
                syncAllSourcesLocked()
                _placedDevices.value = devices.toList()
                queueOnLayout?.invoke(_placedDevices.value)
            }

            if (autoPlay) {
                resumeMusicPlayback()
            }
            device
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun addStereoPairAt(
        uri: Uri,
        displayName: String,
        listenerPose: ListenerPose,
        autoPlay: Boolean = false,
    ): Result<Pair<PlacedAudioDevice, PlacedAudioDevice>> = withContext(Dispatchers.IO) {
        withImport {
        if (!acceptQueueUri(uri)) return@withImport Result.failure(RoomSourceUnavailable("Nguồn của loa đã thay đổi."))
        val shared = queueStereoPcm
        val tempId = UUID.randomUUID().toString().take(8)
        val srcCopy = File(cacheDir, "env_stereo_src_$tempId.tmp")
        val copied = runCatching {
            if (shared == null) {
                SpatialStorageBudget.requireFree(cacheDir, SpatialStorageBudget.uriBytes(appContext, uri) ?: 0L, "sao chép nguồn âm")
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    SpatialStorageBudget.copyChecked(input, srcCopy)
                } ?: error("Không mở được tệp âm thanh")
            }
        }
        if (copied.isFailure) {
            runCatching { srcCopy.delete() }
            val error = copied.exceptionOrNull() ?: IllegalStateException("Không mở được tệp")
            if (error is CancellationException) throw error
            return@withImport Result.failure(RoomSourceUnavailable("Không mở được tệp âm thanh.", error))
        }

        try {
        runCatching {
            val freeSlots = synchronized(deviceLock) {
                val avail = (0 until MAX_DEVICES).filter { idx -> idx !in retiringSlots && devices.none { it.slotIndex == idx } }
                if (avail.size < 2) error("Cần 2 vị trí loa trống; nếu vừa xóa loa, hãy để đuôi vang kết thúc rồi thử lại")
                avail.take(2)
            }
            val slotL = freeSlots[0]
            val slotR = freeSlots[1]
            val groupId = "stereo_${UUID.randomUUID().toString().take(8)}"
            val idL = "dev_${UUID.randomUUID().toString().take(8)}"
            val idR = "dev_${UUID.randomUUID().toString().take(8)}"
            val pcmFileL = shared?.first ?: File(cacheDir, "$idL.f32")
            val pcmFileR = shared?.second ?: File(cacheDir, "$idR.f32")
            fun deleteStagedPcm() {
                if (shared == null) {
                    pcmFileL.delete()
                    pcmFileR.delete()
                }
            }

            try {
                check(bridge?.prepareSourceReflection(slotL) == true && bridge?.prepareSourceReflection(slotR) == true) {
                    "Không đủ tài nguyên để chuẩn bị phản xạ đầy đủ cho cặp Stereo"
                }
                if (shared == null) {
                    try {
                        SpatialStorageBudget.requireDecode(srcCopy, cacheDir, 2)
                    } catch (e: IllegalArgumentException) {
                        throw RoomSourceUnavailable(e.message ?: "Không đủ bộ nhớ để giải mã.", e)
                    }
                    val filter = "aformat=sample_rates=$SAMPLE_RATE:channel_layouts=stereo,channelsplit=channel_layout=stereo[L][R]"
                    val cmd = "-y -i \"${srcCopy.absolutePath}\" -vn -filter_complex \"$filter\" -map \"[L]\" -f f32le \"${pcmFileL.absolutePath}\" -map \"[R]\" -f f32le \"${pcmFileR.absolutePath}\""
                    val session = OwnedFfmpeg.execute(cmd)
                    if (!ReturnCode.isSuccess(session.returnCode) || !pcmFileL.isFile || !pcmFileR.isFile ||
                        pcmFileL.length() < 4L || pcmFileL.length() % 4L != 0L || pcmFileL.length() != pcmFileR.length()) {
                        throw RoomSourceUnavailable("Không tách được 2 kênh Stereo từ tệp âm thanh.")
                    }
                }
            } catch (error: Throwable) {
                deleteStagedPcm()
                throw error
            } finally {
                runCatching { srcCopy.delete() }
            }

            if (released.get() || !currentCoroutineContext().isActive) {
                deleteStagedPcm()
                currentCoroutineContext().ensureActive()
                error("Môi trường 3D đã đóng")
            }
            val frames = queuePcm?.durationFrames ?: (pcmFileL.length() / 4L)
            val dims = roomDims()
            val existingCoords = synchronized(deviceLock) { devices.map { Triple(it.x, it.y, it.z) } }
            val stereoGeometry = RoomSpeakerLayout.atListener(
                listener = listenerPose,
                room = dims,
                walls = roomPreset.walls,
                stereo = true,
                roomId = roomPreset.id,
                existing = existingCoords,
            )
            val geomL = stereoGeometry[0]
            val geomR = stereoGeometry[1]

            val loopSeams = if (queueOwned) null else try { EnvironmentLoopSeam.read(listOf(pcmFileL, pcmFileR), frames, SAMPLE_RATE) }
            catch (error: Throwable) { deleteStagedPcm(); throw error }
            val devL = PlacedAudioDevice(
                id = idL,
                slotIndex = slotL,
                displayName = "$displayName (Trái)",
                x = geomL.x,
                y = geomL.y,
                z = geomL.z,
                pcmFile = pcmFileL,
                totalFrames = frames,
                isPlaying = autoPlay,
                radiusM = geomL.radius,
                directivityWeight = geomL.direction,
                yawDeg = geomL.yaw,
                stereoGroupId = groupId,
                loopSeam = loopSeams?.get(0),
            )
            val devR = PlacedAudioDevice(
                id = idR,
                slotIndex = slotR,
                displayName = "$displayName (Phải)",
                x = geomR.x,
                y = geomR.y,
                z = geomR.z,
                pcmFile = pcmFileR,
                totalFrames = frames,
                isPlaying = autoPlay,
                radiusM = geomR.radius,
                directivityWeight = geomR.direction,
                yawDeg = geomR.yaw,
                stereoGroupId = groupId,
                loopSeam = loopSeams?.get(1),
            )

            // Open both files before publishing either channel.
            var stagedL: BufferedPcmReader? = null
            val stagedR: BufferedPcmReader
            try {
                stagedL = openSpeakerReader(pcmFileL, RoomChannel.LEFT)
                stagedR = openSpeakerReader(pcmFileR, RoomChannel.RIGHT)
            } catch (error: Throwable) {
                runCatching { stagedL?.close() }
                deleteStagedPcm()
                throw error
            }
            synchronized(slotIoLocks[slotL]) {
                runCatching { deviceReaders[slotL]?.close() }
                deviceReaders[slotL] = checkNotNull(stagedL)
                slotOwners[slotL] = idL
                slotToneProcessors[slotL].reset()
                deviceCursorFrames[slotL].set(0L)
                pendingSeekFrames[slotL].set(-1L)
                loopWrapped[slotL] = false
            }
            synchronized(slotIoLocks[slotR]) {
                runCatching { deviceReaders[slotR]?.close() }
                deviceReaders[slotR] = stagedR
                slotOwners[slotR] = idR
                slotToneProcessors[slotR].reset()
                deviceCursorFrames[slotR].set(0L)
                pendingSeekFrames[slotR].set(-1L)
                loopWrapped[slotR] = false
            }
            synchronized(deviceLock) {
                devices.add(devL)
                devices.add(devR)
                syncAllSourcesLocked()
                _placedDevices.value = devices.toList()
                queueOnLayout?.invoke(_placedDevices.value)
            }

            if (autoPlay) {
                resumeMusicPlayback()
            }
            if (queueOwned) queueStereoPcm = pcmFileL to pcmFileR
            devL to devR
        }.onFailure { if (it is CancellationException) throw it }
        } finally { srcCopy.delete() }
        }
    }

    fun moveDevice(deviceId: String, newX: Float, newY: Float, newZ: Float): PlacedAudioDevice? {
        return updateDevice(deviceId) { old ->
            val clamped = EnvironmentSource(
                index = old.slotIndex,
                label = old.displayName,
                x = newX,
                y = newY,
                z = newZ,
                active = true,
            ).clampedTo(roomDims())
            old.copy(x = clamped.x, y = clamped.y, z = clamped.z)
        }
    }

    fun toggleDevicePlayback(deviceId: String): PlacedAudioDevice? {
        if (layoutOnly || qualityChanging.get()) return null
        val updated = updateDeviceOrGroup(deviceId) { target, item ->
            if (!target.isPlaying && deviceCursorFrames[item.slotIndex].get() >= item.totalFrames) {
                pendingSeekFrames[item.slotIndex].set(0L)
                deviceCursorFrames[item.slotIndex].set(0L)
            }
            item.copy(isPlaying = !target.isPlaying)
        }
        if (updated != null && updated.isPlaying && !globalPlaying.get()) {
            resumeMusicPlayback()
        }
        return updated
    }

    fun seekDeviceBySeconds(deviceId: String, deltaSeconds: Float): Pair<Float, Float>? {
        val groupDevs = synchronized(deviceLock) {
            val target = devices.firstOrNull { it.id == deviceId } ?: return null
            val gId = target.stereoGroupId
            if (gId != null) devices.filter { it.stereoGroupId == gId } else listOf(target)
        }
        val dev = groupDevs.firstOrNull { it.id == deviceId } ?: groupDevs.first()
        if (dev.totalFrames <= 0L) return 0f to 0f
        val deltaFrames = (deltaSeconds * SAMPLE_RATE.toFloat()).toLong()
        val current = deviceCursorFrames[dev.slotIndex].get()
        val nextFrame = (current + deltaFrames).coerceIn(0L, dev.totalFrames - 1L)
        for (member in groupDevs) {
            val clampedFrame = nextFrame.coerceIn(0L, (member.totalFrames - 1L).coerceAtLeast(0L))
            deviceCursorFrames[member.slotIndex].set(clampedFrame)
            pendingSeekFrames[member.slotIndex].set(clampedFrame)
        }
        return (nextFrame.toFloat() / SAMPLE_RATE.toFloat()) to dev.durationSeconds
    }

    fun getDeviceTimeSeconds(deviceId: String): Pair<Float, Float>? {
        val dev = synchronized(deviceLock) { devices.firstOrNull { it.id == deviceId } } ?: return null
        val posSec = deviceCursorFrames[dev.slotIndex].get().toFloat() / SAMPLE_RATE.toFloat()
        return posSec to dev.durationSeconds
    }

    fun toggleDeviceLoop(deviceId: String): PlacedAudioDevice? =
        updateDeviceOrGroup(deviceId) { target, item -> item.copy(looping = !target.looping) }

    fun adjustDeviceGain(deviceId: String, delta: Float): PlacedAudioDevice? =
        updateDeviceOrGroup(deviceId) { target, item ->
            item.copy(gain = (target.gain + delta).coerceIn(0.0f, 1.5f))
        }

    fun toggleDeviceMute(deviceId: String): PlacedAudioDevice? =
        updateDeviceOrGroup(deviceId) { target, item -> item.copy(muted = !target.muted) }

    fun toggleDeviceSolo(deviceId: String): PlacedAudioDevice? =
        updateDeviceOrGroup(deviceId) { target, item -> item.copy(solo = !target.solo) }

    fun adjustDeviceRadius(deviceId: String, deltaMeters: Float): PlacedAudioDevice? =
        updateDeviceOrGroup(deviceId) { target, item ->
            item.copy(radiusM = (target.radiusM + deltaMeters).coerceIn(0.05f, 1.5f))
        }

    fun adjustDeviceDirectivity(deviceId: String, delta: Float): PlacedAudioDevice? =
        updateDeviceOrGroup(deviceId) { target, item ->
            item.copy(directivityWeight = (target.directivityWeight + delta).coerceIn(0.0f, 1.0f))
        }

    fun rotateDeviceYaw(deviceId: String, deltaDeg: Float): PlacedAudioDevice? =
        updateDevice(deviceId) {
            val nextYaw = ((it.yawDeg + deltaDeg) + 540f) % 360f - 180f
            it.copy(yawDeg = nextYaw)
        }

    fun adjustDevicePitch(deviceId: String, deltaDeg: Float): PlacedAudioDevice? =
        updateDeviceOrGroup(deviceId) { target, item ->
            item.copy(pitchDeg = (target.pitchDeg + deltaDeg).coerceIn(-90f, 90f))
        }

    fun adjustDeviceDirectivityPower(deviceId: String, delta: Float): PlacedAudioDevice? =
        updateDeviceOrGroup(deviceId) { target, item ->
            val next = (kotlin.math.round((target.directivityPower + delta) * 10f) / 10f).coerceIn(0.5f, 8.0f)
            item.copy(directivityPower = next)
        }

    fun setDeviceSpeakerType(deviceId: String, type: SpeakerType): PlacedAudioDevice? =
        updateDeviceOrGroup(deviceId) { _, item ->
            // Applies the speaker type's authentic spatial radiation without ever restricting or moving X/Y/Z.
            val roomFallback = RoomSpeakerAcousticProfile.forRoom(roomPreset.id, totalSpeakerCount = devices.size.coerceAtLeast(1))
            item.copy(
                speakerType = type,
                radiusM = type.defaultRadiusM ?: roomFallback.radiusM,
                directivityWeight = type.defaultDirectivityWeight ?: roomFallback.directivityWeight,
                directivityPower = type.defaultDirectivityPower ?: 1.5f,
                pitchDeg = type.defaultPitchDeg ?: 0f,
            )
        }

    fun removeDevice(deviceId: String): PlacedAudioDevice? {
        val removedList = synchronized(deviceLock) {
            val target = devices.firstOrNull { it.id == deviceId } ?: return null
            val gId = target.stereoGroupId
            val toRemove = if (gId != null) {
                devices.filter { it.stereoGroupId == gId }
            } else {
                listOf(target)
            }
            if (queueOwned && toRemove.size == devices.size) {
                emptyQueuePositionMs = queuePositionMs()
                queueFinished.set(false)
                hardStopRequested.set(true)
            }
            if (!layoutOnly) retiringSlots.addAll(toRemove.map { it.slotIndex })
            devices.removeAll { rem -> toRemove.any { it.id == rem.id } }
            _placedDevices.value = devices.toList()
            queueOnLayout?.invoke(_placedDevices.value)
            syncAllSourcesLocked()
            if (devices.isEmpty()) {
                globalPlaying.set(false)
                _isPlaying.value = false
            }
            toRemove
        }
        for (removed in removedList) {
            synchronized(slotIoLocks[removed.slotIndex]) {
                runCatching { deviceReaders[removed.slotIndex]?.close() }
                deviceReaders[removed.slotIndex] = null
                slotOwners[removed.slotIndex] = null
                deviceCursorFrames[removed.slotIndex].set(0L)
                pendingSeekFrames[removed.slotIndex].set(-1L)
                loopWrapped[removed.slotIndex] = false
            }
            if (!queueOwned) runCatching { MediaCachePins.deleteWhenUnused(removed.pcmFile) }
            bridge?.updateSource(
                EnvironmentSource(
                    index = removed.slotIndex,
                    label = removed.displayName,
                    x = removed.x,
                    y = removed.y,
                    z = removed.z,
                    radiusM = removed.radiusM,
                    directivityWeight = removed.directivityWeight,
                    directivityPower = removed.directivityPower,
                    yawDeg = removed.yawDeg,
                    pitchDeg = removed.pitchDeg,
                    speakerType = removed.speakerType,
                    gain = 0f,
                    active = false,
                ),
            )
        }
        if (!layoutOnly) synchronized(deviceLock) { retirementReadySlots.addAll(removedList.map { it.slotIndex }) }
        return removedList.firstOrNull { it.id == deviceId } ?: removedList.firstOrNull()
    }

    // Only the audio thread can retire a slot: a removed source's last PCM block
    // may already have been copied into the render input when its reader closes.
    private fun releaseDrainedSlots(engine: SteamAudioEnvironmentBridge) {
        synchronized(deviceLock) {
            if (retirementReadySlots.isEmpty()) return
            val iterator = retirementReadySlots.iterator()
            while (iterator.hasNext()) {
                val slot = iterator.next()
                if (!engine.hasSourceTail(slot)) {
                    retiringSlots.remove(slot)
                    iterator.remove()
                }
            }
        }
    }

    private fun updateDevice(
        deviceId: String,
        transform: (PlacedAudioDevice) -> PlacedAudioDevice,
    ): PlacedAudioDevice? {
        return synchronized(deviceLock) {
            val idx = devices.indexOfFirst { it.id == deviceId }
            if (idx < 0) return null
            val next = transform(devices[idx])
            devices[idx] = next
            _placedDevices.value = devices.toList()
            queueOnLayout?.invoke(_placedDevices.value)
            syncAllSourcesLocked()
            next
        }
    }

    private fun updateDeviceOrGroup(
        deviceId: String,
        transform: (target: PlacedAudioDevice, member: PlacedAudioDevice) -> PlacedAudioDevice,
    ): PlacedAudioDevice? {
        return synchronized(deviceLock) {
            val target = devices.firstOrNull { it.id == deviceId } ?: return null
            val gId = target.stereoGroupId
            var updatedTarget: PlacedAudioDevice? = null
            for (i in devices.indices) {
                val cur = devices[i]
                if (cur.id == target.id || (gId != null && cur.stereoGroupId == gId)) {
                    val next = transform(target, cur)
                    devices[i] = next
                    if (cur.id == target.id) updatedTarget = next
                }
            }
            _placedDevices.value = devices.toList()
            queueOnLayout?.invoke(_placedDevices.value)
            syncAllSourcesLocked()
            updatedTarget
        }
    }

    fun findNearestDevice(x: Float, y: Float, z: Float, maxRadiusM: Float = 0.85f): PlacedAudioDevice? {
        return synchronized(deviceLock) {
            devices
                .map { dev ->
                    val dx = dev.x - x
                    val dy = dev.y - y
                    val dz = dev.z - z
                    dev to kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
                }
                .filter { it.second <= maxRadiusM }
                .minByOrNull { it.second }
                ?.first
        }
    }

    internal fun applyQueueSpeaker(id: String, layout: RoomSpeakerLayout) {
        updateDevice(id) { old ->
            val next = layout.apply(old)
            val point = EnvironmentMixPolicy.source(next, next.slotIndex, false, roomDims())
            next.copy(x = point.x, y = point.y, z = point.z, looping = false)
        }
    }

    internal fun queueDurationMs(): Long =
        (queuePcm?.durationFrames ?: _placedDevices.value.maxOfOrNull { it.totalFrames } ?: 0L) * 1000L / SAMPLE_RATE

    internal fun queuePositionMs(): Long {
        val pending = deferredSeekFrame
        if (pending >= 0L) return pending * 1000L / SAMPLE_RATE
        return _placedDevices.value.maxOfOrNull { deviceCursorFrames[it.slotIndex].get() }
            ?.let { it * 1000L / SAMPLE_RATE } ?: emptyQueuePositionMs
    }

    internal fun seekQueue(ms: Long) {
        queueFinished.set(false)
        val frame = ms.coerceIn(0L, queueDurationMs()) * SAMPLE_RATE / 1000L
        synchronized(deviceLock) {
            if (queuePcm?.complete == false || deferredSeekFrame >= 0L) deferredSeekFrame = frame
            else seekQueueLocked(frame)
        }
    }

    private fun seekQueueLocked(frame: Long) {
        for (dev in devices) synchronized(slotIoLocks[dev.slotIndex]) {
            val target = frame.coerceAtMost(((queuePcm?.durationFrames ?: dev.totalFrames) - 1L).coerceAtLeast(0L))
            deviceCursorFrames[dev.slotIndex].set(target)
            pendingSeekFrames[dev.slotIndex].set(target)
        }
    }

    private fun queueBlockReady(pcm: RoomQueuePcm, snapshot: List<PlacedAudioDevice>): Boolean {
        if (deferredSeekFrame >= 0L) synchronized(deviceLock) {
            val frame = deferredSeekFrame
            if (frame >= 0L) {
                if (!pcm.canRead(frame, BLOCK_FRAMES)) return false
                seekQueueLocked(frame)
                deferredSeekFrame = -1L
            }
        }
        return pcm.complete || snapshot.all { !it.isPlaying || pcm.canRead(deviceCursorFrames[it.slotIndex].get(), BLOCK_FRAMES) }
    }

    internal fun playQueue() = synchronized(focusLock) start@{
        queueFinished.set(false)
        if (layoutOnly || released.get()) return@start
        synchronized(deviceLock) {
            if (devices.isEmpty()) return@start
            queueTransport.play()
            for (i in devices.indices) {
                val device = devices[i]
                if (deviceCursorFrames[device.slotIndex].get() >= (queuePcm?.durationFrames ?: device.totalFrames)) {
                    pendingSeekFrames[device.slotIndex].set(0L)
                    deviceCursorFrames[device.slotIndex].set(0L)
                }
                devices[i] = device.copy(isPlaying = true, looping = false)
            }
            _placedDevices.value = devices.toList()
            syncAllSourcesLocked()
        }
        resumeMusicPlayback()
    }

    internal fun pauseQueue() = synchronized(focusLock) {
        queueTransport.pause()
        queueFinished.set(false)
        pauseAll()
        hardStopRequested.set(true)
    }

    internal fun detachQueue() = synchronized(focusLock) {
        queueTransport.close()
        queueFinished.set(false)
        pauseAll()
        outputNeedsUserResume = true
        hardStopRequested.set(true)
    }

    internal fun joinQueue(ids: List<String>) {
        synchronized(deviceLock) {
            val reference = devices.asSequence().filterNot { it.id in ids }
                .maxOfOrNull { deviceCursorFrames[it.slotIndex].get() } ?: 0L
            for (i in devices.indices) {
                val device = devices[i]
                if (device.id !in ids) continue
                synchronized(slotIoLocks[device.slotIndex]) {
                    val frame = reference.coerceAtMost(((queuePcm?.durationFrames ?: device.totalFrames) - 1L).coerceAtLeast(0L))
                    pendingSeekFrames[device.slotIndex].set(frame)
                    deviceCursorFrames[device.slotIndex].set(frame)
                }
                devices[i] = device.copy(isPlaying = globalPlaying.get(), looping = false)
            }
            _placedDevices.value = devices.toList()
            syncAllSourcesLocked()
        }
    }

    internal fun setQueueGain(gain: Float) { queueGain = gain }

    fun toggleAllPlayback(): Boolean {
        if (layoutOnly || qualityChanging.get()) return false
        val next = !globalPlaying.get()
        if (next) {
            synchronized(deviceLock) {
                if (devices.isNotEmpty() && devices.none { it.isPlaying }) {
                    for (i in devices.indices) {
                        val device = devices[i]
                        if (deviceCursorFrames[device.slotIndex].get() >= (queuePcm?.durationFrames ?: device.totalFrames)) {
                            pendingSeekFrames[device.slotIndex].set(0L)
                            deviceCursorFrames[device.slotIndex].set(0L)
                        }
                        devices[i] = device.copy(isPlaying = true)
                    }
                    _placedDevices.value = devices.toList()
                    syncAllSourcesLocked()
                }
            }
            resumeMusicPlayback()
        } else {
            globalPlaying.set(false)
            _isPlaying.value = false
        }
        return globalPlaying.get()
    }

    fun pauseAll() {
        globalPlaying.set(false)
        _isPlaying.value = false
        // Keep focus until the natural tail and queued hardware frames have played.
    }

    fun readDeviceTelemetry(deviceId: String): SourceAcousticTelemetry? {
        if (qualityChanging.get()) return null
        val slot = synchronized(deviceLock) { devices.firstOrNull { it.id == deviceId }?.slotIndex } ?: return null
        return bridge?.readSourceTelemetry(slot)
    }

    fun readAverageRt60Seconds(): Float? {
        if (qualityChanging.get()) return null
        val b = bridge ?: return null
        val activeSlot = synchronized(deviceLock) { devices.firstOrNull()?.slotIndex } ?: SLOT_SFX_FOOTSTEP
        return b.readSourceTelemetry(activeSlot)?.averageRt60Seconds?.takeIf { it > 0.01f }
    }

    private fun startSimulationDiagnostics() {
        val engine = bridge ?: return
        scope.launch {
            val previous = LongArray(4)
            val current = LongArray(4)
            val previousDsp = LongArray(12)
            val currentDsp = LongArray(12)
            if (!engine.readSimulationStats(previous) || !engine.readDspStats(previousDsp)) return@launch
            while (!released.get()) {
                delay(5_000)
                if (!engine.readSimulationStats(current)) break
                val directCount = current[0] - previous[0]
                val reflectionCount = current[2] - previous[2]
                if (directCount > 0 || reflectionCount > 0) {
                    DiagnosticLogger.info(
                        component = "SpatialPerformance", event = "simulation_window",
                        fields = mapOf(
                            "quality_tier" to simulationOptions.qualityTier.name,
                            "ambisonics_order" to simulationOptions.qualityTier.ambisonicsOrder,
                            "ambisonics_channels" to simulationOptions.qualityTier.ambisonicsChannels,
                            "direct_runs" to directCount,
                            "direct_mean_ms" to if (directCount > 0) (current[1] - previous[1]).toDouble() / directCount / 1e6 else null,
                            "reflection_runs" to reflectionCount,
                            "reflection_mean_ms" to if (reflectionCount > 0) (current[3] - previous[3]).toDouble() / reflectionCount / 1e6 else null,
                        ),
                    )
                }
                current.copyInto(previous)
                if (!engine.readDspStats(currentDsp)) break
                val blocks = currentDsp[0] - previousDsp[0]
                if (blocks > 0) {
                    fun meanMs(index: Int) = (currentDsp[index] - previousDsp[index]).toDouble() / blocks / 1e6
                    DiagnosticLogger.info("SpatialPerformance", "dsp_stage_window", fields = mapOf(
                        "quality_tier" to simulationOptions.qualityTier.name,
                        "dsp_threads_configured" to dspWorkerThreads,
                        "blocks" to blocks,
                        "parallel_blocks" to currentDsp[1] - previousDsp[1],
                        "prepare_mean_ms" to meanMs(2),
                        "direct_hrtf_mean_ms" to meanMs(3),
                        "reflection_stage_wall_mean_ms" to meanMs(4), // overlaps direct HRTF
                        "largest_lane_mean_ms" to meanMs(5),
                        "worker_join_wait_mean_ms" to meanMs(6),
                        "hoa_decode_mean_ms" to meanMs(7),
                        "eq_limiter_mean_ms" to meanMs(8),
                        "sum_lane_work_mean_ms" to meanMs(9),
                        "mean_active_reflection_lanes" to (currentDsp[10] - previousDsp[10]).toDouble() / blocks,
                        "mean_source_reflection_jobs" to (currentDsp[11] - previousDsp[11]).toDouble() / blocks,
                    ))
                }
                currentDsp.copyInto(previousDsp)
            }
        }
    }

    private fun startAudioEngine() {
        if (layoutOnly || released.get() || !isNativeReady || playbackJob?.isActive == true) return
        playbackJob = scope.launch(renderDispatcher) {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
            runPlaybackLoop()
        }
    }

    private fun fillOneShotIntoPlanar(state: OneShotPcmState, planar: FloatArray, slotIndex: Int): Boolean {
        val buf = state.samples ?: return false
        if (state.cursor >= buf.size) {
            state.samples = null
            return false
        }
        val baseOffset = slotIndex * BLOCK_FRAMES
        val count = minOf(BLOCK_FRAMES, buf.size - state.cursor)
        val g = state.gain
        for (i in 0 until count) {
            planar[baseOffset + i] = buf[state.cursor + i] * g
        }
        state.cursor += count
        if (state.cursor >= buf.size) {
            state.samples = null
        }
        return true
    }

    private fun runPlaybackLoop() {
        val b = bridge ?: return
        val planarIn = FloatArray(TOTAL_BRIDGE_SOURCES * BLOCK_FRAMES)
        val stereoOut = FloatArray(BLOCK_FRAMES * 2)
        val performance = SpatialPerformanceMonitor("steam_audio_environment")
        val ultraLoad = UltraRealtimeLoadGuard.forStandalonePreview(queueOwned)
        val finished = BooleanArray(MAX_DEVICES)
        var output: EnvironmentRealtimeOutput? = null
        var idleWaitStarted = 0L
        var contextLogAt = 0L
        var renderHint: EnvironmentRenderHint? = null
        fun resetOutput() {
            output?.close()
            output = null
            renderHint?.close()
            renderHint = null
            idleWaitStarted = 0L
            performance.markTrackIdle()
            ultraLoad?.reset()
        }
        try {
            while (scope.isActive && !released.get()) {
              try {
                if (qualityChanging.get() && renderIdle.get() && !hardStopRequested.get()) {
                    Thread.sleep(5)
                    continue
                }
                renderIdle.set(false)
                if (hardStopRequested.getAndSet(false)) {
                    synchronized(sfxLock) {
                        footstepTriggerSeq.incrementAndGet(); worldTriggerSeq.incrementAndGet()
                        sfxFootstepState.samples = null; sfxWorldState.samples = null
                        footstepPreparing = false; worldPreparing = false
                        if (footstepSlotActive) deactivateSfxSlot(SLOT_SFX_FOOTSTEP)
                        if (worldSlotActive) deactivateSfxSlot(SLOT_SFX_WORLD)
                        footstepSlotActive = false; worldSlotActive = false
                    }
                    resetOutput()
                    b.resetAudioState()
                    for (slot in 0 until MAX_DEVICES) synchronized(slotIoLocks[slot]) {
                        slotToneProcessors[slot].reset()
                    }
                }
                val snapshot = _placedDevices.value
                val anySolo = EnvironmentMixPolicy.hasSolo(snapshot)
                val musicActive = globalPlaying.get() && snapshot.any {
                    if (queueOwned) it.isPlaying else EnvironmentMixPolicy.isAudible(it, anySolo)
                }
                val sfxActive = synchronized(sfxLock) { sfxFootstepState.isActive || sfxWorldState.isActive }
                if (!musicActive && !sfxActive && !b.hasPendingTail()) {
                    releaseDrainedSlots(b)
                    val activeOutput = output
                    if (activeOutput != null) {
                        if (!activeOutput.drained()) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (idleWaitStarted == 0L) idleWaitStarted = now
                            check(now - idleWaitStarted < 5_000L) { "Không thể xả hết âm thanh đã đệm." }
                            Thread.sleep(5)
                            continue
                        }
                        resetOutput()
                    }
                    val preparingSfx = synchronized(sfxLock) { footstepPreparing || worldPreparing }
                    if (!globalPlaying.get() && !preparingSfx) {
                        abandonPlaybackAudioFocus()
                        renderIdle.set(true)
                        val completed = synchronized(focusLock) {
                            if (!queueFinished.getAndSet(false)) false
                            else queueTransport.requested.also { queueTransport.pause() }
                        }
                        if (completed) queueOnCompleted?.invoke()
                    }
                    Thread.sleep(5)
                    continue
                }
                idleWaitStarted = 0L
                // Open before consuming any PCM; fallback cannot lose a rendered block.
                if (hardStopRequested.get()) continue
                // Focus may have been lost while an SFX was preparing. Never
                // reopen a stream from a movement event after route/focus loss.
                if (outputNeedsUserResume) { Thread.sleep(5); continue }
                if (!hasAudioFocus) check(requestPlaybackAudioFocus()) { "Không được cấp quyền phát âm thanh." }
                if (hardStopRequested.get() || outputNeedsUserResume) continue
                val activeOutput = output ?: EnvironmentRealtimeOutput.open(
                    playbackBuffer.targetFrames(simulationOptions.qualityTier.fullConvolution),
                    preferAudioTrackAfterFailure, preferredOutput
                ).also {
                    output = it
                    val workerIds = if (simulationOptions.qualityTier.fullConvolution) b.dspWorkerIds() else IntArray(0)
                    renderHint = EnvironmentRenderHint.open(appContext, BLOCK_FRAMES * 1_000_000_000L / SAMPLE_RATE, workerIds)
                    DiagnosticLogger.info("EnvironmentAudioPlayer", "realtime_output_open", fields = mapOf(
                        "backend" to it.backendName, "buffer_target_frames" to it.bufferTargetFrames,
                        "explicit_audio_track_retry" to preferAudioTrackAfterFailure,
                        "performance_hint_active" to (renderHint != null),
                        "performance_hint_worker_count" to workerIds.size,
                    ))
                }
                val nowContext = System.nanoTime()
                if (contextLogAt == 0L || nowContext - contextLogAt >= 5_000_000_000L) {
                    contextLogAt = nowContext
                    val plan = EnvironmentReflectionPlan.resolve(roomAcoustics, simulationOptions)
                    DiagnosticLogger.info("SpatialPerformance", "environment_render_context", fields = mapOf(
                        "room" to roomPreset.name, "width_m" to roomPreset.widthX, "length_m" to roomPreset.lengthY,
                        "height_m" to roomPreset.heightZ, "quality_tier" to simulationOptions.qualityTier.name,
                        "active_music_sources" to if (musicActive) snapshot.count { EnvironmentMixPolicy.isAudible(it, anySolo) } else 0,
                        "sfx_active" to sfxActive, "ir_duration_sec" to plan.durationSec, "reflection_bounces" to plan.numBounces,
                        "full_convolution" to simulationOptions.qualityTier.fullConvolution,
                        "simulation_threads" to simulationWorkerThreads,
                        "dsp_threads" to dspWorkerThreads,
                        "thermal_status" to if (android.os.Build.VERSION.SDK_INT >= 29) appContext.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus else null,
                        "buffer_target_frames" to activeOutput.bufferTargetFrames, "backend" to activeOutput.backendName,
                    ))
                }
                val waitStarted = android.os.SystemClock.elapsedRealtime()
                while (!activeOutput.readyForBlock() && !released.get() && !hardStopRequested.get()) {
                    check(android.os.SystemClock.elapsedRealtime() - waitStarted < 2_000L) { "Đường phát không phản hồi." }
                    Thread.sleep(1)
                }
                if (released.get() || hardStopRequested.get() || (musicActive && !globalPlaying.get())) continue
                val pcm = queuePcm
                if (musicActive && pcm != null && !queueBlockReady(pcm, snapshot)) {
                    Thread.sleep(4)
                    continue
                }
                val workStarted = System.nanoTime()
                finished.fill(false)

                java.util.Arrays.fill(planarIn, 0f)

                if (musicActive) {
                    val readStarted = System.nanoTime()
                    for (dev in snapshot) {
                        val audible = EnvironmentMixPolicy.isAudible(dev, anySolo)
                        if (!audible && !(queueOwned && dev.isPlaying)) continue
                        val slot = dev.slotIndex
                        val frameLimit = pcm?.durationFrames ?: dev.totalFrames
                        synchronized(slotIoLocks[slot]) {
                            if (slotOwners[slot] != dev.id) return@synchronized
                            val reader = deviceReaders[slot] ?: return@synchronized
                            val pendingSeek = pendingSeekFrames[slot].getAndSet(-1L)
                            if (pendingSeek >= 0L) {
                                val clampedSeek = pendingSeek.coerceIn(0L, frameLimit - 1L)
                                reader.seekFrame(clampedSeek)
                                check(b.resetSourcePropagation(slot)) { "Không thể đặt lại thời gian truyền của loa." }
                                slotToneProcessors[slot].reset()
                                deviceCursorFrames[slot].set(clampedSeek)
                                loopWrapped[slot] = false
                            }
                            var written = 0
                            val baseOffset = slot * BLOCK_FRAMES
                            while (written < BLOCK_FRAMES) {
                                val cursor = deviceCursorFrames[slot].get()
                                val remainInFile = frameLimit - cursor
                                if (remainInFile <= 0) {
                                    if (dev.looping) {
                                        deviceCursorFrames[slot].set(0L)
                                        reader.seekFrame(0L)
                                        loopWrapped[slot] = true
                                        continue
                                    } else {
                                        break
                                    }
                                }
                                val toRead = minOf((BLOCK_FRAMES - written).toLong(), remainInFile).toInt()
                                val readFrames = reader.readFrames(planarIn, baseOffset + written, toRead)
                                check(readFrames == toRead) { "Dữ liệu PCM của loa bị thiếu: ${dev.displayName}" }
                                if (dev.looping) dev.loopSeam?.apply(planarIn, baseOffset + written, readFrames, cursor,
                                    headWrap = loopWrapped[slot], tailWrap = true)
                                deviceCursorFrames[slot].addAndGet(readFrames.toLong())
                                written += readFrames
                            }
                            if (!audible) {
                                java.util.Arrays.fill(planarIn, baseOffset, baseOffset + BLOCK_FRAMES, 0f)
                            } else {
                                val tone = slotToneProcessors[slot]
                                tone.configure(dev.speakerType)
                                tone.process(planarIn, baseOffset, BLOCK_FRAMES)
                            }
                            finished[slot] = !dev.looping && deviceCursorFrames[slot].get() >= frameLimit
                        }
                    }
                    performance.recordDiskRead(System.nanoTime() - readStarted)
                }

                synchronized(sfxLock) {
                    fillOneShotIntoPlanar(sfxFootstepState, planarIn, SLOT_SFX_FOOTSTEP)
                    fillOneShotIntoPlanar(sfxWorldState, planarIn, SLOT_SFX_WORLD)
                }

                val renderStarted = System.nanoTime()
                val rendered = b.processMultiSourcePlanar(planarIn, TOTAL_BRIDGE_SOURCES, stereoOut, BLOCK_FRAMES)
                val renderNanos = System.nanoTime() - renderStarted
                performance.recordRender(renderNanos, BLOCK_FRAMES, SAMPLE_RATE)
                renderHint?.report(System.nanoTime() - workStarted)
                if (rendered) {
                    val audibleCount = snapshot.count { EnvironmentMixPolicy.isAudible(it, anySolo) }.coerceAtLeast(1)
                    val outGain = focusDuckGain * queueGain * EnvironmentMixPolicy.multiSpeakerOutputMakeup(audibleCount)
                    EnvironmentMixPolicy.applyOutputGainWithSoftCeiling(stereoOut, outGain)
                    var offset = 0
                    var lastProgress = android.os.SystemClock.elapsedRealtime()
                    while (offset < stereoOut.size && !released.get() && !hardStopRequested.get()) {
                        val written = activeOutput.write(stereoOut, offset, (stereoOut.size - offset) / 2)
                        if (written > 0) {
                            offset += written * 2
                            lastProgress = android.os.SystemClock.elapsedRealtime()
                        } else {
                            check(android.os.SystemClock.elapsedRealtime() - lastProgress < 2_000L) {
                                "Đường phát không phản hồi."
                            }
                            Thread.sleep(1)
                        }
                    }
                    if (released.get() || hardStopRequested.get()) continue
                    val underruns = activeOutput.sample(performance)
                    if (musicActive && simulationOptions.qualityTier.fullConvolution) {
                        if (ultraLoad?.observe(renderNanos, underruns) == true) {
                            _performanceWarning.value = "Thiết bị đang quá tải khi phát Ultra. Chất lượng vẫn được giữ nguyên."
                        }
                    } else ultraLoad?.reset()
                    releaseDrainedSlots(b)
                    // Finish a device only after its final PCM block has been rendered.
                    if (finished.any { it }) synchronized(deviceLock) {
                        var changed = false
                        for (i in devices.indices) {
                            val dev = devices[i]
                            if (finished[dev.slotIndex] && !dev.looping && dev.isPlaying &&
                                snapshot.any { it.id == dev.id } &&
                                pendingSeekFrames[dev.slotIndex].get() < 0L &&
                                deviceCursorFrames[dev.slotIndex].get() >= (pcm?.durationFrames ?: dev.totalFrames)) {
                                devices[i] = dev.copy(isPlaying = false)
                                changed = true
                            }
                        }
                        if (changed) {
                            _placedDevices.value = devices.toList()
                            syncAllSourcesLocked()
                            if (devices.none { it.isPlaying }) {
                                val finishedPlaying = globalPlaying.getAndSet(false)
                                _isPlaying.value = false
                                if (finishedPlaying && queueOwned) queueFinished.set(true)
                            }
                        }
                    }
                    synchronized(sfxLock) {
                        if (footstepSlotActive && !footstepPreparing && !sfxFootstepState.isActive &&
                            !b.hasSourceTail(SLOT_SFX_FOOTSTEP)) {
                            footstepSlotActive = false
                            deactivateSfxSlot(SLOT_SFX_FOOTSTEP)
                        }
                        if (worldSlotActive && !worldPreparing && !sfxWorldState.isActive &&
                            !b.hasSourceTail(SLOT_SFX_WORLD)) {
                            worldSlotActive = false
                            deactivateSfxSlot(SLOT_SFX_WORLD)
                        }
                    }
                } else if (!released.get()) {
                    error("Steam Audio render failed")
                }
              } catch (cancelled: CancellationException) {
                  throw cancelled
              } catch (t: Exception) {
                  if (!released.get()) {
                      DiagnosticLogger.error("EnvironmentAudioPlayer", "playback_loop_error", message = t.message, error = t)
                      // Never reopen mid-buffer: the hardware may have presented an
                      // unknown prefix. Preserve per-device cursors and require an
                      // explicit Play. On the next stream use the same Float32/48k
                      // PCM through AudioTrack if AAudio itself failed.
                      if (t is EnvironmentOutputFailure) {
                          preferAudioTrackAfterFailure = true
                          DiagnosticLogger.info("EnvironmentAudioPlayer", "aaudio_transport_failed", fields = mapOf(
                              "native_error" to t.code, "stream_state" to t.streamState,
                              "resume_policy" to if (queueOwned) "queue_retry_audiotrack_once" else "explicit_play_exact_float_audiotrack",
                              "cursor_frames" to deviceCursorFrames.map { it.get() }.joinToString(","),
                          ))
                      }
                      synchronized(focusLock) {
                          val recovering = queueOwned && t is EnvironmentOutputFailure &&
                              queueTransport.recoverAudioTrack(globalPlaying.get() ||
                                  queueFinished.get() || !renderIdle.get())
                          hardStopRequested.set(true)
                          if (recovering) {
                              outputNeedsUserResume = false
                          } else {
                              val notify = !queueOwned || queueTransport.requested
                              if (queueOwned) queueTransport.pause()
                              outputNeedsUserResume = true
                              globalPlaying.set(false)
                              _isPlaying.value = false
                              queueFinished.set(false)
                              abandonPlaybackAudioFocus()
                              if (notify) _playbackError.value = if (t is EnvironmentOutputFailure && !queueOwned)
                                  "AAudio gián đoạn (mã ${t.code}). Nhấn phát để thử lại bằng AudioTrack Float32. Có thể mất phần âm đã đệm."
                              else "Đường phát âm thanh 3D bị gián đoạn."
                          }
                      }
                      resetOutput()
                      Thread.sleep(20)
                  }
              }
            }
        } finally {
            renderIdle.set(false)
            resetOutput()
        }
    }

    /**
     * Safe fire-and-forget cleanup for UI `DisposableEffect.onDispose` blocks where the
     * Composable's `rememberCoroutineScope()` is already cancelled.
     */
    fun releaseAsync() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            release()
        }
    }

    suspend fun release() = withContext(NonCancellable) {
        if (!released.compareAndSet(false, true)) return@withContext
        activeImport.get()?.cancel()
        globalPlaying.set(false)
        _isPlaying.value = false
        abandonPlaybackAudioFocus()
        if (noisyReceiverRegistered) {
            noisyReceiverRegistered = false
            runCatching { appContext.unregisterReceiver(becomingNoisyReceiver) }
        }
        // Await all owned jobs before closing native state or deleting cached PCM.
        scope.coroutineContext[Job]?.cancelAndJoin()
        renderDispatcher.close()
        importMutex.withLock {
        for (i in 0 until MAX_DEVICES) {
            synchronized(slotIoLocks[i]) {
                runCatching { deviceReaders[i]?.close() }
                deviceReaders[i] = null
                slotOwners[i] = null
            }
        }
        synchronized(deviceLock) {
            devices.clear()
            _placedDevices.value = emptyList()
        }
        bridge?.close()
        runCatching { MediaCachePins.deleteWhenUnused(cacheDir, recursively = true) }
        MediaCachePins.unpin(cacheDir)
        }
    }
}
