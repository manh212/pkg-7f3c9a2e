package com.aistudio.mediatool

import android.content.Context
import android.media.AudioDeviceInfo
import android.os.Handler
import android.os.Looper
import android.net.Uri
import com.aistudio.mediatool.core.diagnostics.DiagnosticLogger
import com.aistudio.mediatool.core.spatial.SoundstageConfig
import com.aistudio.mediatool.core.spatial.resolveHeadphoneEq
import com.aistudio.mediatool.core.spatial.environment.EnvironmentAudioPlayer
import com.aistudio.mediatool.core.spatial.environment.EnvironmentPresetStore
import com.aistudio.mediatool.core.spatial.environment.EnvironmentRoomPreferences
import com.aistudio.mediatool.core.spatial.environment.RoomSourceUnavailable
import com.aistudio.mediatool.core.spatial.environment.RoomSpeakerLayout
import com.aistudio.mediatool.core.spatial.environment.RoomSpeakerLayouts
import com.aistudio.mediatool.core.spatial.environment.restoreRoomSpeakers
import com.aistudio.mediatool.core.spatial.environment.SavedEnvironmentPreset
import com.aistudio.mediatool.core.spatial.environment.RoomDimensions
import com.aistudio.mediatool.core.spatial.environment.findSafeListenerSpawnPose
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object MusicPlaybackRoom {
    private val room = MutableStateFlow<RoomQueueEngine?>(null)
    val active: StateFlow<RoomQueueEngine?> = room.asStateFlow()

    fun publish(engine: RoomQueueEngine) { room.value = engine }
    fun clear(engine: RoomQueueEngine) { room.compareAndSet(engine, null) }
}

internal class RoomQueueEngine(
    context: Context,
    initial: SoundstageConfig,
    private val onCompleted: () -> Unit,
    private val onError: (String) -> Unit,
) {
    private val app = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val callbackScope = CoroutineScope(SupervisorJob() + Handler(Looper.getMainLooper()).asCoroutineDispatcher("RoomQueueEngine-main").immediate)
    @Volatile var config = initial
        private set
    @Volatile var player: EnvironmentAudioPlayer? = null
        private set
    @Volatile var input: Uri? = null
        private set
    @Volatile var preset: SavedEnvironmentPreset? = null
        private set
    @Volatile private var gain = 1f
    @Volatile var initializationFailure: String? = null
        private set
    private var hrtfReload: Job? = null

    suspend fun open(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (closed.get()) return@withContext false
        initializationFailure = "room_source"
        if (uri.scheme !in setOf("file", "content")) {
            DiagnosticLogger.warn(
                "RoomQueueEngine", "open_rejected_scheme",
                fields = mapOf("scheme" to uri.scheme),
            )
            return@withContext false
        }
        input = uri
        initializationFailure = "room_unavailable"
        val c = config
        val presets = EnvironmentPresetStore.loadPresets(app)
        val selected = (presets.firstOrNull { it.id == c.selectedEnvironmentPresetId }
            ?: presets.firstOrNull() ?: run {
                DiagnosticLogger.error("RoomQueueEngine", "no_environment_presets")
                return@withContext false
            }).normalized()
        preset = selected
        val saved = EnvironmentRoomPreferences.load(app)
        val dims = RoomDimensions(selected.widthX, selected.lengthY, selected.heightZ)
        val listener = findSafeListenerSpawnPose(dims, selected.walls, 1.4f)
        DiagnosticLogger.info(
            "RoomQueueEngine", "open_start",
            fields = mapOf(
                "preset_id" to selected.id,
                "preset_name" to selected.name,
                "quality_tier" to saved.simulationOptions.qualityTier.name,
                "sofa" to (c.customSofaPath != null),
                "scheme" to uri.scheme,
            ),
        )
        initializationFailure = "room_native"
        val env = try {
            EnvironmentAudioPlayer(
                context = app, initialPreset = selected, sofaHrtfPath = c.customSofaPath,
                headphoneEq = c.resolveHeadphoneEq(), initialOptions = saved.simulationOptions,
                initialPlaybackBuffer = saved.playbackBuffer, simulationWorkerThreads = saved.simulationThreads,
                dspWorkerThreads = saved.dspThreads, queueOwned = true,
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            DiagnosticLogger.error(
                "RoomQueueEngine", "env_constructor_failed",
                message = e.message ?: e.javaClass.simpleName,
                fields = mapOf("preset_id" to selected.id),
                error = e,
            )
            return@withContext false
        } catch (e: LinkageError) {
            DiagnosticLogger.error(
                "RoomQueueEngine", "env_linkage_failed",
                message = e.message ?: e.javaClass.simpleName,
                fields = mapOf("preset_id" to selected.id),
                error = e,
            )
            return@withContext false
        }
        try {
            check(env.isNativeReady) { "Steam Audio native engine is not ready" }
            env.updateListenerPose(listener)
            val savedLayout = RoomSpeakerLayouts.load(app, selected.id)
                .ifEmpty { listOf(RoomSpeakerLayout(listener.x, listener.y + 0.9f, listener.z)) }
            env.restoreRoomSpeakers(uri, savedLayout, listener)
            currentCoroutineContext().ensureActive()
            synchronized(this@RoomQueueEngine) {
                check(!closed.get())
                env.setQueueGain(gain)
                env.queueOnCompleted = {
                    callbackScope.launch { if (!closed.get()) onCompleted() }
                }
                env.queueOnLayout = { devices -> RoomSpeakerLayouts.save(app, selected.id, devices) }
                player = env
                initializationFailure = null
            }
            callbackScope.launch {
                env.playbackError.filterNotNull().collect { msg ->
                    DiagnosticLogger.error("RoomQueueEngine", "playback_error", message = msg)
                    if (!closed.get()) onError(msg)
                }
            }
            DiagnosticLogger.info(
                "RoomQueueEngine", "open_success",
                fields = mapOf(
                    "preset_id" to selected.id,
                    "speakers" to savedLayout.size,
                    "duration_ms" to env.queueDurationMs(),
                ),
            )
            true
        } catch (canceled: CancellationException) {
            if (player !== env) env.release()
            throw canceled
        } catch (badSource: RoomSourceUnavailable) {
            initializationFailure = "room_source"
            DiagnosticLogger.error(
                "RoomQueueEngine", "open_source_unavailable",
                message = badSource.message ?: "RoomSourceUnavailable",
                error = badSource,
            )
            if (player !== env) env.release()
            false
        } catch (e: Exception) {
            DiagnosticLogger.error(
                "RoomQueueEngine", "open_failed",
                message = e.message ?: e.javaClass.simpleName,
                fields = mapOf("stage" to initializationFailure),
                error = e,
            )
            if (player !== env) env.release()
            false
        } catch (e: LinkageError) {
            DiagnosticLogger.error(
                "RoomQueueEngine", "open_linkage_failed",
                message = e.message ?: e.javaClass.simpleName,
                fields = mapOf("stage" to initializationFailure),
                error = e,
            )
            if (player !== env) env.release()
            false
        }
    }

    @Synchronized fun activate() {
        if (!closed.get() && player != null) MusicPlaybackRoom.publish(this)
    }

    fun update(config: SoundstageConfig) {
        val old = this.config
        this.config = config
        val env = player ?: return
        if (config.originalEqCacheKey != old.originalEqCacheKey) env.updateHeadphoneEq(config.resolveHeadphoneEq())
        if (old.customSofaPath != config.customSofaPath) {
            hrtfReload?.cancel()
            if (env.currentSofaPath != config.customSofaPath) {
                hrtfReload = callbackScope.launch {
                    try {
                        env.changeSofaHrtf(config.customSofaPath)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (e: Exception) {
                        DiagnosticLogger.warn("RoomQueueEngine", "hrtf_reload_failed", message = e.message, error = e)
                        if (!closed.get()) android.widget.Toast.makeText(app,
                            "Không nạp được HRTF đã chọn. Giữ nguyên HRTF trước đó.", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val durationMs: Long get() = player?.queueDurationMs() ?: 0L
    val positionMs: Long get() = player?.queuePositionMs() ?: 0L
    val isPlaying: Boolean get() = player?.isPlaying?.value == true
    fun play() {
        DiagnosticLogger.info("RoomQueueEngine", "play", fields = mapOf("pos_ms" to positionMs))
        player?.playQueue()
    }
    fun pause() {
        DiagnosticLogger.info("RoomQueueEngine", "pause", fields = mapOf("pos_ms" to positionMs))
        player?.pauseQueue()
    }
    fun seek(ms: Long) {
        DiagnosticLogger.info("RoomQueueEngine", "seek", fields = mapOf("ms" to ms))
        player?.seekQueue(ms)
    }
    fun volume(gain: Float) {
        this.gain = gain.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        player?.setQueueGain(this.gain)
    }

    // Oboe/AAudio follows the active system media route; do not fail queue routing requests.
    fun setPreferredDevice(device: AudioDeviceInfo?): Boolean {
        if (device != null) {
            DiagnosticLogger.info("RoomQueueEngine", "preferred_device_ignored", fields = mapOf("device_type" to device.type))
        }
        return true
    }

    @Synchronized fun release() {
        if (!closed.compareAndSet(false, true)) return
        DiagnosticLogger.info("RoomQueueEngine", "release")
        MusicPlaybackRoom.clear(this)
        callbackScope.cancel()
        player?.let {
            it.detachQueue()
            it.queueOnLayout = null
            it.queueOnCompleted = null
            it.releaseAsync()
        }
        player = null
    }
}
