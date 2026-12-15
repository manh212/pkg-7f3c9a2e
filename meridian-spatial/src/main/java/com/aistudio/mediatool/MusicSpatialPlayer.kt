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
import com.aistudio.mediatool.core.spatial.*
import com.ngocnhi.meridianmusic.MmOriginalSpatial
import java.io.File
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
        @JvmStatic fun initialize(context: Context) = MmOriginalSpatial.initialize(context)

        /** Optional capability; an older MPK remains compatible with the model contract above. */
        @JvmStatic fun resetSoundstageControls(context: Context) {
            val current = loadSpatialSelection(context)
            SoundstagePreferences.save(context, SoundstageConfig(
                enabled = false,
                customEqPath = current.customEqPath,
                preferredStemModelId = current.preferredStemModelId,
                exportFormat = current.exportFormat,
                autoPlayOnSelect = current.autoPlayOnSelect,
            ))
        }
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val config = loadSpatialSelection(appContext).musicOutputConfig()
    private val ready = CountDownLatch(1)
    @Volatile private var failure: IOException? = null
    @Volatile private var released = false
    @Volatile private var source: Uri? = null
    @Volatile private var cancelled = false
    private var completion: OnCompletionListener? = null
    private var error: OnErrorListener? = null
    private val spatialProcessor = SpatialAudioProcessor(appContext, config,
        onRequiredHrtfError = { message -> main.post { fail(IOException(message)) } }) { message ->
        main.post { if (!released && !cancelled) Toast.makeText(appContext, message, Toast.LENGTH_LONG).show() }
    }
    private val tracker = HeadTrackingController(appContext) { yaw, pitch ->
        spatialProcessor.updateListenerOrientation(yaw, pitch)
    }

    private val engine: ExoPlayer = run {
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
                override fun onPlayerError(error: PlaybackException) = fail(IOException(error))
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (released || cancelled) return
                    if (playbackState == Player.STATE_READY) ready.countDown()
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

    private fun fail(problem: IOException) {
        if (released || cancelled || failure != null) return
        failure = problem
        tracker.stop()
        engine.pause()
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
                    engine.setMediaItem(MediaItem.fromUri(uri))
                    engine.prepare()
                } catch (e: Exception) { fail(IOException(e)) }
            }
        }
        if (!ready.await(20, TimeUnit.SECONDS)) {
            cancelled = true
            main.post { if (!released) engine.stop() }
            throw IOException("Hết thời gian mở Không gian 3D")
        }
        failure?.let { throw it }
        if (released || cancelled) throw IOException("Đã hủy phát")
    }
    override fun start() {
        check(!released && !cancelled && failure == null && ready.count == 0L)
        if (config.enabled && config.mode != SoundstageMode.BRIR_ROOM && config.motionMode == SoundstageMotionMode.HEAD_TRACKING)
            tracker.start()
        engine.play()
    }
    override fun pause() {
        tracker.stop()
        engine.pause()
    }
    override fun getCurrentPosition() = engine.currentPosition.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    override fun getDuration() = engine.duration.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    override fun seekTo(msec: Int) = engine.seekTo(msec.toLong().coerceAtLeast(0L))
    override fun isPlaying() = engine.playWhenReady && engine.playbackState != Player.STATE_ENDED
    override fun setPreferredDevice(info: AudioDeviceInfo?): Boolean {
        engine.setPreferredAudioDevice(info)
        return true
    }
    override fun getPlaybackParams(): PlaybackParams = PlaybackParams().allowDefaults()
        .setSpeed(engine.playbackParameters.speed).setPitch(engine.playbackParameters.pitch)
    override fun setPlaybackParams(params: PlaybackParams) {
        engine.playbackParameters = PlaybackParameters(params.speed, params.pitch)
    }
    override fun setVolume(left: Float, right: Float) { engine.volume = minOf(left, right).coerceIn(0f, 1f) }
    override fun reset() {
        // MusicService starts a fresh instance with reset(), then sets the source on its worker.
        if (source == null || released) return
        cancelled = true
        ready.countDown()
        main.post {
            if (!released) {
                tracker.stop()
                engine.stop()
                engine.clearMediaItems()
            }
        }
    }
    override fun release() {
        if (released) return
        released = true
        ready.countDown()
        tracker.stop()
        completion = null
        error = null
        try { engine.release() } finally {
            try { spatialProcessor.release() } finally { super.release() }
        }
    }
}
