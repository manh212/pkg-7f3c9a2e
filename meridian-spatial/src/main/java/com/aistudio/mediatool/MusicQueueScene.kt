package com.aistudio.mediatool

import android.content.Context
import android.media.AudioDeviceInfo
import android.net.Uri
import com.aistudio.mediatool.core.media.MediaEngine
import com.aistudio.mediatool.core.spatial.*
import java.io.File

/** The settings activity never owns this transport. The plugin queue holds its sole instance. */
internal interface MusicQueueScene {
    fun start()
    fun orientation(yaw: Float, pitch: Float) {}
    fun pause()
    fun seek(ms: Long)
    fun volume(value: Float)
    fun route(device: AudioDeviceInfo?): Boolean
    fun update(config: SoundstageConfig)
    fun release()
    fun position(): Long
    fun duration(): Long
    fun playing(): Boolean
    fun audioSessionId(): Int
}

internal class MusicQueueMulti(
    context: Context,
    config: SoundstageConfig,
    completed: () -> Unit,
    private val error: (message: String, stage: String?, retained: Boolean) -> Unit,
) : MusicQueueScene {
    private val app = context.applicationContext
    private val player = MultiLayerAudioPlayer(app, config, externalTransport = true,
        onCompleted = completed, onInitError = ::reportError)

    private fun reportError(message: String) {
        val hrtf = player.hrtfStatus.value
        val stage = player.queueFailureStage
        val invalidHrtf = stage == "hrtf_unavailable" || stage == null && hrtf.failed && hrtf.requestedPath != null
        error(message, stage ?: "hrtf_unavailable".takeIf { invalidHrtf },
            invalidHrtf && hrtf.loaded && player.isPlaying.value)
    }

    suspend fun stems(uri: Uri, stems: List<Pair<SoundstageLayer, File>>): Boolean =
        player.loadStems(stems, referenceUri = uri)

    suspend fun speakers(uri: Uri, config: SoundstageConfig): Boolean {
        val slots = config.queueSpeakerPoses.mapIndexed { index, pose ->
            SoundstageSpeakerSlot("queue_" + index, "Loa " + (index + 1), uri.toString(),
                SpeakerPositionPreset.defaultForIndex(index), pose.copy(loop = false))
        }
        return player.loadSpeakers(slots, MediaEngine(app))
    }

    override fun start() = player.play()
    override fun orientation(yaw: Float, pitch: Float) = player.updateListenerOrientation(yaw, pitch)
    override fun pause() = player.pause()
    override fun seek(ms: Long) = player.seekTo(ms)
    override fun volume(value: Float) = player.setQueueVolume(value)
    override fun route(device: AudioDeviceInfo?) = player.setQueueDevice(device)
    override fun update(config: SoundstageConfig) {
        player.updateConfig(config)
        if (config.mode == SoundstageMode.MULTI_SPEAKER)
            player.updateSpeakerPoses(config.queueSpeakerPoses.map { it.copy(loop = false) })
    }
    override fun release() = player.release()
    override fun position() = player.positionMs.value
    override fun duration() = player.durationMs.value
    override fun playing() = player.isPlaying.value
    override fun audioSessionId() = player.queueSessionId()
}

internal class MusicQueueRoom(
    context: Context,
    config: SoundstageConfig,
    completed: () -> Unit,
    error: (String) -> Unit,
) : MusicQueueScene {
    private val engine = RoomQueueEngine(context, config, completed, error)
    suspend fun open(uri: Uri) = engine.open(uri)
    fun activate() = engine.activate()
    fun initializationFailure() = engine.initializationFailure
    fun refreshRoom() = engine.refreshRoom()
    fun waitingForSpeaker() = engine.waitingForSpeaker
    override fun start() { engine.play() }
    override fun pause() { engine.pause() }
    override fun seek(ms: Long) { engine.seek(ms) }
    override fun volume(value: Float) { engine.volume(value) }
    override fun route(device: AudioDeviceInfo?) = engine.setPreferredDevice(device)
    override fun update(config: SoundstageConfig) { engine.update(config) }
    override fun release() { engine.release() }
    override fun position() = engine.positionMs
    override fun duration() = engine.durationMs
    override fun playing() = engine.isPlaying
    override fun audioSessionId() = 0 // Native room's output is not exposed as a Java AudioTrack.
}
