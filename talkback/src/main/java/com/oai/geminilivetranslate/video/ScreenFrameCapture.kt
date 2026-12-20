package com.oai.geminilivetranslate.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import com.google.android.accessibility.talkback.livescreencontrol.LiveControlTrace
import com.oai.geminilivetranslate.core.SessionLogger
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal fun mappingState(w: Int, h: Int, fullW: Int, fullH: Int, attempt: Int): String = when {
    w == fullW && h == fullH -> "ready"
    attempt < 20 -> "settling"
    else -> "invalid"
}

internal class SentScreenFrame(
    val number: Long,
    val display: Long,
    val acquiredAt: Long,
    private val samples: IntArray,
) {
    fun follows(before: SentScreenFrame, completedAt: Long): Boolean =
        display == before.display && number > before.number && acquiredAt > completedAt

    fun isMostlyBlack(): Boolean = isMostlyBlack(samples)

    fun changedPixels(before: SentScreenFrame, ignoreTopRows: Int = 0): Int {
        if (display != before.display || samples.isEmpty() || samples.size != before.samples.size) return -1
        val side = kotlin.math.sqrt(samples.size.toDouble()).roundToInt()
        val startIdx = if (ignoreTopRows > 0 && side * side == samples.size) {
            (ignoreTopRows * side).coerceAtMost(samples.size)
        } else {
            0
        }
        var changed = 0
        for (index in startIdx until samples.size) {
            val a = samples[index]
            val b = before.samples[index]
            if (kotlin.math.abs((a and 255) - (b and 255)) > 24 ||
                kotlin.math.abs(((a shr 8) and 255) - ((b shr 8) and 255)) > 24 ||
                kotlin.math.abs(((a shr 16) and 255) - ((b shr 16) and 255)) > 24) changed++
        }
        return changed
    }

    fun changeFrom(before: SentScreenFrame): String {
        val changed = changedPixels(before, ignoreTopRows = 0)
        if (changed < 0) return "unknown"
        return when {
            changed == 0 -> "no_change_detected"
            changed * 100 < samples.size -> "small_change"
            else -> "screen_changed"
        }
    }

    companion object {
        private const val BLACK_CHANNEL_THRESHOLD = 8

        fun isMostlyBlack(samples: IntArray): Boolean {
            if (samples.isEmpty()) return false
            var dark = 0
            for (pixel in samples) {
                val r = (pixel shr 16) and 255
                val g = (pixel shr 8) and 255
                val b = pixel and 255
                if (r <= BLACK_CHANNEL_THRESHOLD && g <= BLACK_CHANNEL_THRESHOLD && b <= BLACK_CHANNEL_THRESHOLD) {
                    dark++
                }
            }
            return dark * 100 >= samples.size * 98
        }
    }
}

class ScreenFrameCapture(
    context: Context,
    private val mediaProjection: MediaProjection,
    private val logger: SessionLogger,
    private val onFrame: (ByteArray, Boolean) -> Boolean,
    private val canShare: () -> Boolean,
    @Volatile internal var drawCoordinateGrid: Boolean = true,
    private val onInvalidated: () -> Unit,
    private val onFailure: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val workerThread = HandlerThread("MeridianScreenCapture").apply { start() }
    private val worker = Handler(workerThread.looper)
    private val manager = requireNotNull(context.getSystemService(DisplayManager::class.java))
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var width = 0
    private var height = 0
    private val version = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var lastSent: SentScreenFrame? = null
    @Volatile private var lastEncodedJpeg: ByteArray? = null
    @Volatile private var lastEncodedVersion = -1L
    @Volatile private var forceNext = false
    private val rawBitmapLock = Any()
    private var lastRawBitmap: Bitmap? = null
    private var lastRawVersion = -1L
    private var lastBlankState = false
    internal fun latestFrame(): SentScreenFrame? = lastSent?.takeIf { !closed.get() && it.display == version.get() }

    /**
     * Returns an immutable copy of the latest clean (grid-free) captured bitmap and its display version
     * for silent background OCR, or null if unavailable. Caller must recycle the returned bitmap.
     */
    fun copyLatestRawBitmap(): Pair<Bitmap, Long>? {
        if (closed.get()) return null
        return synchronized(rawBitmapLock) {
            val raw = lastRawBitmap
            val ver = lastRawVersion
            if (raw == null || raw.isRecycled || ver != version.get()) null
            else runCatching { raw.copy(Bitmap.Config.ARGB_8888, false) to ver }.getOrNull()
        }
    }
    @Volatile internal var focusedButton: (() -> ButtonBox?)? = null
    @Volatile internal var missedTap: (() -> MissedTapMarker?)? = null
    @Volatile internal var onSent: ((SentScreenFrame) -> Unit)? = null
    private var capturedSize: Pair<Int, Int>? = null
    private var pendingAt = 0L
    private var requested: Triple<Int, Int, Int>? = null
    private var pending: Image? = null
    private var lastAt = -FRAME_INTERVAL_MS
    private var count = 0L
    private var started = false
    @Volatile private var rotation = -1
    @Volatile private var displaySize = 0 to 0
    private fun currentRotation() = manager.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: -1

    fun currentVersion(): Long? {
        val serial = version.get()
        if (closed.get() || currentRotation() != rotation) return null
        val (w, h) = resolveRealDisplayMetrics(appContext)
        return serial.takeIf { displaySize == (w to h) && version.get() == serial }
    }

    /**
     * Requests an immediate frame push (e.g. when the user speaks or right after an action)
     * so Gemini always evaluates the freshest visual state instead of stale frames.
     * When [redrawOverlay] is true and the screen is static, re-encodes the latest captured bitmap
     * with updated overlays (such as the red MISS tap marker) and pushes it immediately.
     */
    fun requestImmediateFrame(redrawOverlay: Boolean = false) {
        if (closed.get() || !started) return
        worker.post {
            if (closed.get() || !canShare()) return@post
            forceNext = true
            val reader = imageReader
            if (pending == null && reader != null && readerVersion == version.get()) {
                val fresh = runCatching { reader.acquireLatestImage() }.getOrNull()
                if (fresh != null) {
                    pending = fresh
                    pendingAt = SystemClock.elapsedRealtime()
                }
            }
            if (pending != null) {
                worker.removeCallbacks(deliver)
                scheduled = true
                worker.post(deliver)
            } else {
                val serial = version.get()
                val now = SystemClock.elapsedRealtime()
                val rawForRedraw = if (redrawOverlay && drawCoordinateGrid && currentRotation() == rotation) {
                    synchronized(rawBitmapLock) {
                        val raw = lastRawBitmap
                        if (raw != null && !raw.isRecycled && lastRawVersion == serial) {
                            runCatching { raw.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
                        } else null
                    }
                } else null
                if (rawForRedraw != null) {
                    val redrawn = try {
                        runCatching { encodeOverlayFromMutable(rawForRedraw, ++count) }.getOrNull()
                    } finally {
                        if (!rawForRedraw.isRecycled) rawForRedraw.recycle()
                    }
                    if (redrawn != null && redrawn.isNotEmpty() && onFrame(redrawn, true)) {
                        forceNext = false
                        lastAt = now
                        lastEncodedJpeg = redrawn
                        lastEncodedVersion = serial
                        return@post
                    }
                }
                val cached = lastEncodedJpeg
                if (cached != null && lastEncodedVersion == serial && currentRotation() == rotation &&
                    now - lastAt >= FORCE_REPLAY_MIN_GAP_MS) {
                    forceNext = false
                    if (onFrame(cached, true)) {
                        lastAt = now
                    }
                }
            }
        }
    }

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayRemoved(id: Int) { if (id == 0) onFailure() }
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayChanged(id: Int) {
            if (id != 0) return
            val (w, h) = resolveRealDisplayMetrics(appContext)
            synchronized(this@ScreenFrameCapture) {
                if (currentRotation() != rotation || displaySize != (w to h)) {
                    val target = capturedSize ?: (w to h)
                    requestMapping(target.first, target.second)
                }
            }
        }
    }

    @Synchronized fun start() {
        if (closed.get()) return
        if (!started) {
            started = true
            manager.registerDisplayListener(listener, worker)
        } else {
            requested = null
        }
        val (w, h) = resolveRealDisplayMetrics(appContext)
        val target = capturedSize ?: (w to h)
        requestMapping(target.first, target.second)
    }

    @Synchronized fun resize(w: Int, h: Int) {
        if (closed.get() || w <= 0 || h <= 0) return
        capturedSize = w to h
        if (started) requestMapping(w, h)
    }

    private fun requestMapping(w: Int, h: Int) {
        if (!started || closed.get()) return
        val target = Triple(w, h, currentRotation())
        if (requested == target) return
        requested = target
        val serial = version.incrementAndGet()
        lastSent = null
        lastEncodedJpeg = null
        lastEncodedVersion = -1L
        onInvalidated()
        worker.post {
            clearRawBitmap()
            applyMapping(w, h, serial, 0)
        }
    }

    private fun applyMapping(w: Int, h: Int, serial: Long, attempt: Int) {
        if (closed.get() || serial != version.get()) return
        runCatching {
            val (fullW, fullH, dpi) = resolveRealDisplayMetrics(appContext)
            val state = mappingState(w, h, fullW, fullH, attempt)
            if (attempt == 0 || state != "settling") {
                LiveControlTrace.event("mapping capture=${w}x$h display=${fullW}x$fullH state=$state attempt=$attempt")
            }
            if (state == "settling") {
                worker.postDelayed({ applyMapping(w, h, serial, attempt + 1) }, 40L)
                return
            }
            check(state == "ready") { "Cần chia sẻ toàn màn hình" }
            if (closed.get() || serial != version.get()) return
            val oldReader = imageReader
            clearPending()
            clearRawBitmap()
            rotation = currentRotation()
            displaySize = w to h
            val size = fitWithin(w, h, MAX_LONG_EDGE)
            width = size.first
            height = size.second
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
            reader.setOnImageAvailableListener({ source ->
                if (closed.get() || source !== imageReader || version.get() != serial) return@setOnImageAvailableListener
                val next = runCatching { source.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                pending?.close()
                pending = next
                pendingAt = SystemClock.elapsedRealtime()
                schedule()
            }, worker)
            try {
                val display = virtualDisplay
                if (display == null) {
                    virtualDisplay = requireNotNull(mediaProjection.createVirtualDisplay(
                        "MeridianControl", width, height, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        reader.surface, null, worker))
                } else {
                    display.resize(width, height, dpi)
                    display.setSurface(reader.surface)
                }
                imageReader = reader
                readerVersion = serial
                forceNext = true
            } finally {
                if (imageReader !== reader) reader.close()
            }
            oldReader?.setOnImageAvailableListener(null, null)
            oldReader?.close()
        }.onFailure {
            if (!closed.get() && serial == version.get()) {
                LiveControlTrace.event("mapping failure type=${it.javaClass.simpleName}")
                onFailure()
            }
        }
    }

    @Volatile private var readerVersion = -1L
    private var scheduled = false
    private fun schedule(): Unit {
        if (scheduled || closed.get()) return
        scheduled = true
        val delay = if (forceNext) 0L else (lastAt + FRAME_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        worker.postDelayed(deliver, delay)
    }

    private val deliver: Runnable = Runnable {
        scheduled = false
        val image = pending ?: return@Runnable
        pending = null
        val force = forceNext
        try {
            if (closed.get() || readerVersion != version.get()) return@Runnable
            if (currentRotation() != rotation) {
                lastSent = null
                return@Runnable
            }
            if (!canShare()) {
                // Keep the latest frame buffered and retry shortly instead of permanently dropping it on static screens.
                pending = image
                scheduled = true
                worker.postDelayed(deliver, RETRY_INTERVAL_MS)
                return@Runnable
            }
            val pixels = IntArray(SAMPLE_SIDE * SAMPLE_SIDE)
            val jpeg = requireNotNull(encodeJpeg(image, ++count, pixels, readerVersion))
            check(jpeg.isNotEmpty())
            if (!closed.get() && readerVersion == version.get() && currentRotation() == rotation && onFrame(jpeg, force)) {
                forceNext = false
                lastAt = SystemClock.elapsedRealtime()
                if (!closed.get() && readerVersion == version.get()) {
                    lastEncodedJpeg = jpeg
                    lastEncodedVersion = readerVersion
                    val frame = SentScreenFrame(count, readerVersion, pendingAt, pixels)
                    val isBlank = frame.isMostlyBlack()
                    if (isBlank != lastBlankState) {
                        lastBlankState = isBlank
                        LiveControlTrace.event("screen frame_blank=$isBlank frame=${frame.number}")
                    }
                    lastSent = frame
                    onSent?.invoke(frame)
                }
            } else if (!closed.get() && canShare() && readerVersion == version.get()) {
                pending = image
                scheduled = true
                worker.postDelayed(deliver, RETRY_INTERVAL_MS)
            }
        } catch (_: Exception) {
            if (!closed.get()) onFailure()
        } finally {
            if (pending !== image) image.close()
        }
    }

    private fun clearPending() {
        worker.removeCallbacks(deliver)
        scheduled = false
        pending?.close()
        pending = null
    }

    private fun clearRawBitmap() {
        synchronized(rawBitmapLock) {
            lastRawBitmap?.recycle()
            lastRawBitmap = null
            lastRawVersion = -1L
        }
    }

    fun stop() {
        if (!closed.compareAndSet(false, true)) return
        lastSent = null
        lastEncodedJpeg = null
        lastEncodedVersion = -1L
        onSent = null
        focusedButton = null
        missedTap = null
        runCatching { manager.unregisterDisplayListener(listener) }
        worker.post {
            runCatching { clearPending() }
            runCatching { clearRawBitmap() }
            runCatching { imageReader?.setOnImageAvailableListener(null, null) }
            runCatching { virtualDisplay?.setSurface(null) }
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
            runCatching { imageReader?.close() }
            imageReader = null
            workerThread.quitSafely()
        }
    }

    private fun encodeOverlayFromMutable(target: Bitmap, candidateId: Long): ByteArray {
        val focus = runCatching { focusedButton?.invoke() }.getOrNull()
        val miss = runCatching { missedTap?.invoke() }.getOrNull()
        ScreenCoordinateGrid.drawOnto(target, focus, displaySize, miss)
        return encodeBounded(target, candidateId)
    }

    private fun encodeJpeg(image: Image, candidateId: Long, pixels: IntArray, serial: Long): ByteArray? {
        val plane = image.planes.firstOrNull()
        if (plane == null) {
            logger.log(1, TAG, "FRAME_TRACE candidate=$candidateId stage=encode-reject reason=no-plane planes=${image.planes.size}")
            return null
        }

        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || rowStride <= 0) {
            logger.log(
                1,
                TAG,
                "FRAME_TRACE candidate=$candidateId stage=encode-reject reason=invalid-stride pixelStride=$pixelStride rowStride=$rowStride",
            )
            return null
        }

        val rowPadding = (rowStride - pixelStride * width).coerceAtLeast(0)
        val paddedWidth = width + rowPadding / pixelStride
        if (shouldTrace(candidateId)) {
            logger.log(
                3,
                TAG,
                "FRAME_TRACE candidate=$candidateId stage=buffer-layout remaining=${buffer.remaining()} capacity=${buffer.capacity()} " +
                    "pixelStride=$pixelStride rowStride=$rowStride rowPadding=$rowPadding paddedWidth=$paddedWidth target=${width}x$height",
            )
        }

        val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        val cropped: Bitmap
        try {
            buffer.rewind()
            padded.copyPixelsFromBuffer(buffer)
            cropped = if (paddedWidth == width) padded else Bitmap.createBitmap(padded, 0, 0, width, height)
        } catch (error: Throwable) {
            padded.recycle()
            logger.log(0, TAG, "FRAME_TRACE candidate=$candidateId stage=bitmap-copy-error paddedWidth=$paddedWidth height=$height", error)
            throw error
        }

        return try {
            val preview = Bitmap.createScaledBitmap(cropped, SAMPLE_SIDE, SAMPLE_SIDE, true)
            try {
                preview.getPixels(pixels, 0, SAMPLE_SIDE, 0, 0, SAMPLE_SIDE, SAMPLE_SIDE)
            } finally {
                if (preview !== cropped) preview.recycle()
            }
            if (drawCoordinateGrid && !SentScreenFrame.isMostlyBlack(pixels)) {
                // Keep a clean copy so static screens can be re-encoded with updated overlays or scanned by silent OCR.
                val rawCopy = runCatching { cropped.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                if (rawCopy != null) {
                    synchronized(rawBitmapLock) {
                        lastRawBitmap?.recycle()
                        lastRawBitmap = rawCopy
                        lastRawVersion = serial
                    }
                }
                val target = if (cropped.isMutable) cropped else requireNotNull(cropped.copy(Bitmap.Config.ARGB_8888, true))
                try {
                    val focus = runCatching { focusedButton?.invoke() }.getOrNull()
                    val miss = runCatching { missedTap?.invoke() }.getOrNull()
                    ScreenCoordinateGrid.drawOnto(target, focus, displaySize, miss)
                    encodeBounded(target, candidateId)
                } finally {
                    if (target !== cropped) target.recycle()
                }
            } else {
                encodeBounded(cropped, candidateId)
            }
        } finally {
            if (cropped !== padded) cropped.recycle()
            padded.recycle()
        }
    }

    private fun encodeBounded(bitmap: Bitmap, candidateId: Long): ByteArray {
        for (quality in JPEG_QUALITIES) {
            val output = ByteArrayOutputStream()
            val compressed = bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
            val bytes = output.toByteArray()
            if (shouldTrace(candidateId)) {
                logger.log(
                    3,
                    TAG,
                    "FRAME_TRACE candidate=$candidateId stage=jpeg-attempt quality=$quality compressed=$compressed bytes=${bytes.size} " +
                        "limit=$MAX_FRAME_BYTES",
                )
            }
            if (!compressed) {
                logger.log(1, TAG, "FRAME_TRACE candidate=$candidateId stage=jpeg-compress-false quality=$quality")
            }
            if (bytes.size <= MAX_FRAME_BYTES || quality == JPEG_QUALITIES.last()) return bytes
        }
        return ByteArray(0)
    }

    private fun shouldTrace(traceId: Long): Boolean =
        traceId in 1L..FIRST_FRAMES_FULL_TRACE || traceId % PERIODIC_TRACE_INTERVAL == 0L

    companion object {
        fun resolveRealDisplayMetrics(context: Context): Triple<Int, Int, Int> {
            val wm = context.getSystemService(WindowManager::class.java)
            val density = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)
            if (wm != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val bounds = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return Triple(bounds.width(), bounds.height(), density)
                }
            }
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            context.getSystemService(DisplayManager::class.java)?.getDisplay(0)?.getRealMetrics(dm)
            if (dm.widthPixels <= 0 || dm.heightPixels <= 0) dm.setTo(context.resources.displayMetrics)
            return Triple(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1), density)
        }

        private const val TAG = "ScreenFrameCapture"
        private const val SAMPLE_SIDE = 64
        private const val MAX_LONG_EDGE = 1080
        private const val FRAME_INTERVAL_MS = 450L
        private const val RETRY_INTERVAL_MS = 200L
        private const val FORCE_REPLAY_MIN_GAP_MS = 250L
        private const val MAX_FRAME_BYTES = 512 * 1024
        private const val FIRST_FRAMES_FULL_TRACE = 10L
        private const val PERIODIC_TRACE_INTERVAL = 30L
        private val JPEG_QUALITIES = intArrayOf(75, 65, 55)

        internal fun fitWithin(width: Int, height: Int, maxLongEdge: Int): Pair<Int, Int> {
            val safeWidth = width.coerceAtLeast(1)
            val safeHeight = height.coerceAtLeast(1)
            val longEdge = maxOf(safeWidth, safeHeight)
            if (longEdge <= maxLongEdge) return safeWidth to safeHeight
            val scale = maxLongEdge.toDouble() / longEdge.toDouble()
            val outWidth = (safeWidth * scale).roundToInt().coerceAtLeast(1)
            val outHeight = (safeHeight * scale).roundToInt().coerceAtLeast(1)
            return outWidth to outHeight
        }
    }
}
