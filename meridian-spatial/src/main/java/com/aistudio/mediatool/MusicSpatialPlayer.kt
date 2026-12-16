package com.aistudio.mediatool

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.Keep
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.aistudio.mediatool.core.diagnostics.DiagnosticLogger
import com.aistudio.mediatool.core.spatial.*
import com.aistudio.mediatool.core.spatial.environment.RoomSpeakerLayouts
import com.ngocnhi.meridianmusic.MmOriginalSpatial
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.android.asCoroutineDispatcher
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Adapter for the existing MPK MediaPlayer transport. One instance per local source.
 * Media extraction stays on the plugin prepare executor; all Exo calls run on main.
 * Renderers, source-layout validation and signal processing come from MediaTool.
 * The service owns media buttons, the notification, queue and audio focus.
 */
@Keep
@androidx.annotation.OptIn(UnstableApi::class)
class MusicSpatialPlayer(context: Context) : MediaPlayer() {
    companion object {
        /** Registry identity shared with the Music plugin, including the pinned weight digests. */
        @JvmStatic fun spatialContract(): String = "meridian-spatial/v1:5581135300e51288fa08d23e49cbeb5a81fcc13184f53008a9dfda7453260254"
        @JvmStatic fun transportVersion(): Int = 3
        @JvmStatic fun settingsVersion(): Int = 1
        @JvmStatic fun roomNeedsSpeaker(context: Context): Boolean {
            val config = loadSpatialSelection(context)
            if (!config.enabled || config.mode != SoundstageMode.ENVIRONMENT_3D) return false
            val room = RoomSpeakerLayouts.listeningRoom(context, config.selectedEnvironmentPresetId) ?: return false
            return RoomSpeakerLayouts.load(context, room.id).isEmpty()
        }
        @JvmStatic fun importMusicAsset(context: Context, path: String, brir: Boolean): String {
            check(Looper.myLooper() != Looper.getMainLooper())
            val input = File(path)
            return if (brir) {
                BrirRoomStore.addRoom(context, input.nameWithoutExtension, input, input.extension).first.id
            } else {
                runBlocking { HrtfLibrary(context).importLegacy(input).path }
            }
        }

        @JvmStatic fun initialize(context: Context) = MmOriginalSpatial.initialize(context)

        /** Optional capability; an older MPK remains compatible with the model contract above. */
        @JvmStatic fun resetSoundstageControls(context: Context) {
            val current = loadSpatialSelection(context)
            context.getSharedPreferences(MUSIC_EQ_UI_PREFS, Context.MODE_PRIVATE).edit().remove(MUSIC_EQ_LAST_PROFILE).apply()
            SoundstagePreferences.save(context, SoundstageConfig(
                enabled = false,
                customEqPath = current.customEqPath,
                preferredStemModelId = current.preferredStemModelId,
                exportFormat = current.exportFormat,
                autoPlayOnSelect = current.autoPlayOnSelect,
                queueSpeakerPoses = current.queueSpeakerPoses,
            ))
        }
    }

    @Volatile private var constructed = false
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val original = loadSpatialSelection(appContext)
    private fun roomRevision() = runCatching {
        appContext.getSharedPreferences("soundstage_3d_prefs", Context.MODE_PRIVATE)
            .getLong("music_room_revision", 0L)
    }.getOrDefault(0L)
    private var appliedRoomRevision = roomRevision()
    private var config = original.musicOutputConfig()
    private val scope = CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher("MusicSpatialPlayer-main").immediate)
    private var preparingScene: Job? = null
    private var scene: MusicQueueScene? = null
    private var sceneEpoch = 0
    @Volatile private var status = "preparing"
    private var layers = ""
    @Volatile private var effectNote = ""
    @Volatile private var failureStage = ""
    private var gain = 1f
    private var output: AudioDeviceInfo? = null

    init {
        DiagnosticLogger.info(
            "MusicSpatialPlayer", "created",
            fields = mapOf(
                "enabled" to original.enabled,
                "mode" to original.mode.name,
                "brir_room" to original.selectedBrirRoomId,
                "brir_preset" to original.brirPreset.name,
                "env_preset" to original.selectedEnvironmentPresetId,
                "sofa" to (original.customSofaPath != null),
            ),
        )
    }

    fun effectState(): String = if ((scene as? MusicQueueRoom)?.waitingForSpeaker() == true)
        RoomSpeakerLayouts.WAITING else status
    fun effectLayers(): String = layers
    fun effectNote(): String = effectNote
    fun effectFailure(): String = failureStage

    fun reloadSoundstage(): Boolean {
        val next = loadSpatialSelection(appContext)
        val revision = roomRevision()
        val refreshGeometry = next.enabled && next.mode == SoundstageMode.ENVIRONMENT_3D && appliedRoomRevision != revision
        if (original.queueSessionKey() != next.queueSessionKey() ||
            refreshGeometry && (scene as? MusicQueueRoom)?.refreshRoom() != true) {
            DiagnosticLogger.info(
                "MusicSpatialPlayer", "reload_requires_reopen",
                fields = mapOf(
                    "old_mode" to original.mode.name,
                    "new_mode" to next.mode.name,
                    "old_enabled" to original.enabled,
                    "new_enabled" to next.enabled,
                    "status" to status,
                ),
            )
            return false
        }
        appliedRoomRevision = revision
        config = next.musicOutputConfig()
        scene?.update(next)
        if (isPlaying) updateHeadTracking(next)
        if (single.isInitialized()) {
            val singleConfig = if (status == "fallback")
                next.copy(enabled = false).musicOutputConfig() else config
            spatialProcessor.updateConfig(singleConfig)
        }
        return true
    }

    private val ready = CountDownLatch(1)
    @Volatile private var failure: IOException? = null
    @Volatile private var released = false
    @Volatile private var source: Uri? = null
    @Volatile private var cancelled = false
    private var completion: OnCompletionListener? = null
    private var error: OnErrorListener? = null
    private val spatialProcessor = SpatialAudioProcessor(appContext, config,
        onRequiredHrtfError = { message -> main.post {
            val mode = loadSpatialSelection(appContext).mode
            val stage = if (mode == SoundstageMode.BRIR_ROOM) "brir_unavailable" else "hrtf_unavailable"
            DiagnosticLogger.error(
                "MusicSpatialPlayer", "required_spatial_asset_error",
                message = message,
                fields = mapOf("mode" to mode.name, "stage" to stage),
            )
            fail(IOException(message), stage)
        } }) { message ->
        DiagnosticLogger.warn("MusicSpatialPlayer", "processor_notice", message = message)
        main.post { if (!released && !cancelled) Toast.makeText(appContext, message, Toast.LENGTH_LONG).show() }
    }
    private val tracker = HeadTrackingController(appContext) { yaw, pitch ->
        spatialProcessor.updateListenerOrientation(yaw, pitch)
        scene?.orientation(yaw, pitch)
    }

    private val single: Lazy<ExoPlayer> = lazy {
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                if (BuildConfig.SPATIAL_FLOAT_PREVIEW) {
                    val floatSink = DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(true)
                        // Float32 cannot use Media3's 16-bit Sonic processor.
                        .setEnableAudioTrackPlaybackParams(true)
                        .build()
                    return SpatialFloatAudioSink(floatSink, spatialProcessor) { spatialProcessor.drainFullRoomTail = it }
                }
                return SpatialDecodeOnlyAudioSink(DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false) // Compatibility path retains the spatial processor.
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(spatialProcessor))
                    .build())
            }
        }
        val mediaAudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            // Our custom AudioProcessor already outputs binaural stereo.
            .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_NEVER)
            .build()
        ExoPlayer.Builder(appContext, renderersFactory)
            .setAudioAttributes(mediaAudioAttributes, /* MusicService owns focus */ false)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
            addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                    spatialProcessor.recordAudioUnderrun()
                }
            })

            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val stage = when (error.errorCode) {
                        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED -> "output_open"
                        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> "output_write"
                        else -> "effect_source"
                    }
                    DiagnosticLogger.error(
                        "MusicSpatialPlayer", "exo_player_error",
                        message = error.message ?: error.errorCodeName,
                        fields = mapOf(
                            "mode" to original.mode.name,
                            "stage" to stage,
                            "error_code" to error.errorCode,
                            "error_name" to error.errorCodeName,
                        ),
                        error = error,
                    )
                    fail(IOException(error), stage)
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (released || cancelled) return
                    if (playbackState == Player.STATE_READY) {
                        DiagnosticLogger.info(
                            "MusicSpatialPlayer", "exo_ready",
                            fields = mapOf("mode" to original.mode.name, "status" to status),
                        )
                        ready.countDown()
                    }
                    if (playbackState == Player.STATE_ENDED) {
                        tracker.stop()
                        completion?.onCompletion(this@MusicSpatialPlayer)
                    }
                }
            })
            setWakeMode(C.WAKE_MODE_LOCAL)
            setPlaybackParameters(PlaybackParameters(config.playbackSpeed, config.pitchFactor()))
        }
    }

    private val engine by single

    init {
        constructed = true
    }

    private fun fail(problem: IOException, stage: String = "") {
        if (released || cancelled || failure != null) return
        if (stage.isNotEmpty()) failureStage = stage
        failure = problem
        DiagnosticLogger.error(
            "MusicSpatialPlayer", "fail",
            message = problem.message ?: problem.javaClass.simpleName,
            fields = mapOf(
                "mode" to original.mode.name,
                "stage" to failureStage,
                "status" to status,
                "during_prepare" to (ready.count > 0),
            ),
            error = problem,
        )
        tracker.stop()
        scene?.pause()
        if (single.isInitialized()) engine.pause()
        if (ready.count > 0) ready.countDown()
        else error?.onError(this, MEDIA_ERROR_UNKNOWN, MEDIA_ERROR_IO)
    }

    override fun setOnCompletionListener(listener: OnCompletionListener?) { completion = listener }
    override fun setOnErrorListener(listener: OnErrorListener?) { error = listener }
    override fun setDataSource(path: String) {
        require(path.startsWith("/") && File(path).isFile)
        source = Uri.fromFile(File(path))
    }
    override fun setDataSource(context: Context, uri: Uri) {
        require(uri.scheme == "content")
        source = uri
    }
    override fun prepare() {
        check(Looper.myLooper() != Looper.getMainLooper())
        val uri = checkNotNull(source)
        DiagnosticLogger.info(
            "MusicSpatialPlayer", "prepare_start",
            fields = mapOf(
                "mode" to original.mode.name,
                "enabled" to original.enabled,
                "scheme" to uri.scheme,
            ),
        )
        if (original.enabled && original.mode == SoundstageMode.ENVIRONMENT_3D) {
            main.post {
                if (!released && !cancelled) preparingScene = scope.launch { prepareSceneOrDry(uri) }
            }
        } else {
            status = if (!original.enabled) "off" else "active"
            try { prepareSingle(uri) } catch (error: Exception) {
                failureStage = "effect_source"
                DiagnosticLogger.error(
                    "MusicSpatialPlayer", "prepare_single_failed",
                    message = error.message ?: error.javaClass.simpleName,
                    fields = mapOf("mode" to original.mode.name),
                    error = error,
                )
                throw error
            }
        }
        if (!ready.await(30, TimeUnit.SECONDS)) {
            if (failureStage.isEmpty()) failureStage = timeoutStage()
            DiagnosticLogger.error(
                "MusicSpatialPlayer", "prepare_timeout",
                fields = mapOf("mode" to original.mode.name, "stage" to failureStage),
            )
            cancelled = true
            main.post { if (!released) closeCurrent() }
            throw IOException("Hết thời gian mở âm thanh không gian")
        }
        failure?.let { throw it }
        if (released || cancelled) throw IOException("Đã hủy phát")
        DiagnosticLogger.info(
            "MusicSpatialPlayer", "prepare_complete",
            fields = mapOf("mode" to original.mode.name, "status" to status, "stage" to failureStage),
        )
    }

    private fun timeoutStage() =
        if (original.mode == SoundstageMode.ENVIRONMENT_3D) "room_timeout" else "effect_timeout"

    private fun sceneFailure(): String =
        if (original.mode == SoundstageMode.ENVIRONMENT_3D) "room_native" else "effect_source"

    private suspend fun prepareSceneOrDry(uri: Uri) {
        val id = ++sceneEpoch
        val completed = {
            main.post {
                if (id == sceneEpoch && !released && !cancelled) {
                    tracker.stop()
                    completion?.onCompletion(this)
                }
            }
            Unit
        }
        var openingError: String? = null
        val failed: (String, String?, Boolean) -> Unit = { problem, stage, retained ->
            main.post {
                if (id == sceneEpoch && !released && !cancelled) {
                    if (retained && status == "active") {
                        effectNote = "Không nạp được HRTF mới; vẫn dùng HRTF đang phát."
                    } else if (status == "active") fail(IOException(problem), stage ?: "effect_output")
                    else openingError = stage ?: sceneFailure()
                }
            }
            Unit
        }
        var candidate: MusicQueueScene? = null
        try {
            val opened = withTimeoutOrNull(22_000L) {
                val renderer = MusicQueueRoom(appContext, original, completed) { problem ->
                    failed(problem, "room_output", false)
                }
                candidate = renderer
                renderer.open(uri)
            }
            if (opened == true && openingError == null && !released && !cancelled) {
                scene = checkNotNull(candidate)
                scene?.volume(gain)
                output?.let { scene?.route(it) }
                candidate = null
                status = "active"
                (scene as? MusicQueueRoom)?.activate()
                ready.countDown()
                return
            }
            if (failureStage.isEmpty()) failureStage = if (opened == null) timeoutStage()
                else (candidate as? MusicQueueRoom)?.initializationFailure() ?: openingError ?: sceneFailure()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            DiagnosticLogger.error(
                "MusicSpatialPlayer", "prepare_scene_exception",
                message = e.message ?: e.javaClass.simpleName,
                fields = mapOf("mode" to original.mode.name),
                error = e,
            )
            if (failureStage.isEmpty()) failureStage = sceneFailure()
        } catch (e: LinkageError) {
            DiagnosticLogger.error(
                "MusicSpatialPlayer", "prepare_scene_linkage_error",
                message = e.message ?: e.javaClass.simpleName,
                fields = mapOf("mode" to original.mode.name),
                error = e,
            )
            if (failureStage.isEmpty()) failureStage = sceneFailure()
        } finally {
            if (candidate != null) {
                candidate?.release()
                ++sceneEpoch
            }
        }
        if (released || cancelled) return
        if (roomNeedsSpeaker(appContext)) {
            failureStage = ""
            status = RoomSpeakerLayouts.WAITING
            ready.countDown()
            return
        }
        status = "fallback"
        DiagnosticLogger.warn(
            "MusicSpatialPlayer", "queue_effect_fallback",
            fields = mapOf("mode" to original.mode.name, "stage" to failureStage),
        )
        layers = ""
        config = original.copy(enabled = false).musicOutputConfig()
        spatialProcessor.updateConfig(config)
        try { withContext(Dispatchers.IO) { prepareSingle(uri) } }
        catch (e: Exception) {
            if (e is CancellationException) throw e
            fail(IOException(e))
        }
    }

    private fun prepareSingle(uri: Uri) {
        val context = appContext
        val layout = run {
            val extractor = android.media.MediaExtractor()
            val masks = mutableSetOf<Int>()
            try {
                extractor.setDataSource(context, uri, null)
                for (index in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(index)
                    if (format.getString(android.media.MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                        val channels = format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
                        val mask = if (format.containsKey(android.media.MediaFormat.KEY_CHANNEL_MASK))
                            format.getInteger(android.media.MediaFormat.KEY_CHANNEL_MASK) else null
                        com.aistudio.mediatool.core.spatial.SpatialInputFormat.requireKnownLayout(channels, mask)
                        masks.add(if (channels > 2) checkNotNull(mask) else 0)
                    }
                }
                require(masks.isNotEmpty()) { "Không tìm thấy luồng âm thanh." }
                require(masks.size == 1) { "Các luồng âm thanh có sơ đồ kênh khác nhau. Hãy chọn tệp chỉ có một sơ đồ kênh." }
                masks.single()
            } finally { extractor.release() }
        }
        main.post {
            if (!released && !cancelled) {
                try {
                    spatialProcessor.setSourceChannelMask(layout)
                    engine.volume = gain
                    output?.let(engine::setPreferredAudioDevice)
                    engine.setMediaItem(MediaItem.fromUri(uri))
                    engine.prepare()
                } catch (e: Exception) { fail(IOException(e)) }
            }
        }
    }

    private fun updateHeadTracking(next: SoundstageConfig) {
        if (next.enabled && next.mode != SoundstageMode.BRIR_ROOM &&
            next.mode != SoundstageMode.ENVIRONMENT_3D && next.motionMode == SoundstageMotionMode.HEAD_TRACKING &&
            status == "active") tracker.start() else tracker.stop()
    }

    override fun start() {
        if (!constructed) return
        try {
            check(!released && !cancelled && failure == null && ready.count == 0L)
            DiagnosticLogger.info(
                "MusicSpatialPlayer", "start",
                fields = mapOf("mode" to original.mode.name, "status" to status, "has_scene" to (scene != null)),
            )
            if (effectState() == RoomSpeakerLayouts.WAITING) return
            updateHeadTracking(loadSpatialSelection(appContext))
            scene?.start() ?: engine.play()
        } catch (e: IllegalStateException) {
            if (failureStage.isEmpty()) failureStage = "effect_start"
            DiagnosticLogger.error(
                "MusicSpatialPlayer", "start_failed",
                message = e.message ?: "IllegalStateException",
                fields = mapOf("mode" to original.mode.name, "stage" to failureStage),
                error = e,
            )
            throw e
        }
    }

    override fun pause() {
        if (!constructed) return
        tracker.stop()
        scene?.pause() ?: if (single.isInitialized()) engine.pause() else Unit
    }
    override fun getCurrentPosition(): Int {
        if (!constructed) return 0
        return (scene?.position() ?: if (single.isInitialized()) engine.currentPosition else 0)
            .coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
    override fun getDuration(): Int {
        if (!constructed) return 0
        return (scene?.duration() ?: if (single.isInitialized()) engine.duration else 0)
            .coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
    override fun seekTo(msec: Int) {
        if (!constructed) return
        val ms = msec.toLong().coerceAtLeast(0L)
        scene?.seek(ms) ?: if (single.isInitialized()) engine.seekTo(ms) else Unit
    }
    override fun isPlaying(): Boolean {
        if (!constructed) return false
        return scene?.playing()
            ?: (single.isInitialized() && engine.playWhenReady && engine.playbackState != Player.STATE_ENDED)
    }
    override fun setPreferredDevice(info: AudioDeviceInfo?): Boolean {
        if (!constructed) return true
        val room = scene
        if (room != null && !room.route(info)) return false
        if (room == null && single.isInitialized()) engine.setPreferredAudioDevice(info)
        output = info
        return true
    }
    override fun getAudioSessionId(): Int {
        if (!constructed) return super.getAudioSessionId()
        return scene?.audioSessionId()
            ?: if (single.isInitialized()) engine.audioSessionId else super.getAudioSessionId()
    }
    override fun getPlaybackParams(): PlaybackParams {
        if (!constructed) return super.getPlaybackParams()
        return PlaybackParams().allowDefaults().setSpeed(1f).setPitch(1f)
    }
    // The compatibility method remains callable by old MPKs; they cannot
    // reintroduce arbitrary rate or pitch into the shared host transport.
    override fun setPlaybackParams(params: PlaybackParams) = Unit
    override fun setVolume(left: Float, right: Float) {
        if (!constructed) return
        gain = minOf(left, right).coerceIn(0f, 1f)
        scene?.volume(gain)
        if (single.isInitialized()) engine.volume = gain
    }

    private fun closeCurrent() {
        preparingScene?.cancel()
        ++sceneEpoch
        val active = scene
        scene = null
        active?.release()
        tracker.stop()
        if (single.isInitialized()) {
            engine.stop()
            engine.clearMediaItems()
        }
    }

    override fun reset() {
        // MusicService starts a fresh instance with reset(), then sets the source on its worker.
        if (!constructed || source == null || released) return
        cancelled = true
        ready.countDown()
        main.post { if (!released) closeCurrent() }
    }
    private fun runOnMainBlocking(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
            return
        }
        val done = CountDownLatch(1)
        if (main.post {
                try { action() } finally { done.countDown() }
            }) {
            runCatching { done.await(2, TimeUnit.SECONDS) }
        }
    }

    override fun release() {
        if (!constructed) {
            super.release()
            return
        }
        if (released) return
        released = true
        ready.countDown()
        completion = null
        error = null
        try {
            runOnMainBlocking {
                closeCurrent()
                scope.cancel()
                if (single.isInitialized()) engine.release()
            }
        } finally {
            try { spatialProcessor.release() } finally { super.release() }
        }
    }
}
