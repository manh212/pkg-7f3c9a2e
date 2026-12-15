package com.aistudio.mediatool

import android.content.Context
import android.media.AudioDeviceInfo
import android.net.Uri
import com.aistudio.mediatool.core.spatial.SoundstageConfig
import com.aistudio.mediatool.core.spatial.headphoneEqCacheKey
import com.aistudio.mediatool.core.spatial.resolveHeadphoneEq
import com.aistudio.mediatool.core.spatial.environment.EnvironmentAudioPlayer
import com.aistudio.mediatool.core.spatial.environment.EnvironmentPresetStore
import com.aistudio.mediatool.core.spatial.environment.EnvironmentRoomPreferences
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
    private val callbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile var config = initial
        private set
    @Volatile var player: EnvironmentAudioPlayer? = null
        private set
    @Volatile var input: Uri? = null
        private set
    @Volatile var preset: SavedEnvironmentPreset? = null
        private set
    @Volatile private var gain = 1f

    suspend fun open(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (closed.get() || uri.scheme !in setOf("file", "content")) return@withContext false
        input = uri
        val c = config
        val presets = EnvironmentPresetStore.loadPresets(app)
        val selected = (presets.firstOrNull { it.id == c.selectedEnvironmentPresetId }
            ?: presets.firstOrNull() ?: return@withContext false).normalized()
        preset = selected
        val saved = EnvironmentRoomPreferences.load(app)
        val dims = RoomDimensions(selected.widthX, selected.lengthY, selected.heightZ)
        val listener = findSafeListenerSpawnPose(dims, selected.walls, 1.4f)
        val env = EnvironmentAudioPlayer(
            context = app, initialPreset = selected, sofaHrtfPath = c.customSofaPath,
            headphoneEq = c.resolveHeadphoneEq(), initialOptions = saved.simulationOptions,
            initialPlaybackBuffer = saved.playbackBuffer, simulationWorkerThreads = saved.simulationThreads,
            dspWorkerThreads = saved.dspThreads, queueOwned = true,
        )
        try {
            check(env.isNativeReady)
            env.updateListenerPose(listener)
            env.restoreRoomSpeakers(uri, RoomSpeakerLayouts.load(app, selected.id)
                .ifEmpty { listOf(RoomSpeakerLayout(listener.x, listener.y + 0.9f, listener.z)) }, listener)
            currentCoroutineContext().ensureActive()
            synchronized(this@RoomQueueEngine) {
                check(!closed.get())
                env.setQueueGain(gain)
                env.queueOnCompleted = {
                    callbackScope.launch { if (!closed.get()) onCompleted() }
                }
                env.queueOnLayout = { devices -> RoomSpeakerLayouts.save(app, selected.id, devices) }
                player = env
                MusicPlaybackRoom.publish(this@RoomQueueEngine)
            }
            callbackScope.launch {
                env.playbackError.filterNotNull().collect { if (!closed.get()) onError(it) }
            }
            true
        } catch (canceled: CancellationException) {
            if (player !== env) env.release()
            throw canceled
        } catch (_: Exception) {
            if (player !== env) env.release()
            false
        }
    }

    fun update(config: SoundstageConfig) {
        val old = this.config
        this.config = config
        if (config.headphoneEqCacheKey() != old.headphoneEqCacheKey()) {
            player?.updateHeadphoneEq(config.resolveHeadphoneEq())
        }
    }

    val durationMs: Long get() = player?.queueDurationMs() ?: 0L
    val positionMs: Long get() = player?.queuePositionMs() ?: 0L
    val isPlaying: Boolean get() = player?.isPlaying?.value == true
    fun play() { player?.playQueue() }
    fun pause() { player?.pauseAll() }
    fun seek(ms: Long) { player?.seekQueue(ms) }
    fun volume(gain: Float) {
        this.gain = gain.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        player?.setQueueGain(this.gain)
    }

    fun setPreferredDevice(device: AudioDeviceInfo?): Boolean = device == null

    @Synchronized fun release() {
        if (!closed.compareAndSet(false, true)) return
        MusicPlaybackRoom.clear(this)
        callbackScope.cancel()
        player?.let {
            it.pauseAll()
            it.queueOnLayout = null
            it.queueOnCompleted = null
            it.releaseAsync()
        }
        player = null
    }
}
