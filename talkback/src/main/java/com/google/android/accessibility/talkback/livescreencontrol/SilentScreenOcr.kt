package com.google.android.accessibility.talkback.livescreencontrol

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.accessibility.talkback.imagecaption.RemoteOcr
import com.google.android.accessibility.talkback.imagecaption.TesseractOcr
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.video.SentScreenFrame
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Hard gate preventing Gemini Live from executing unsolicited screen actions
 * before the user issues a voice command or after a turn completes while silent.
 */
internal class UserCommandGate(
    private val startupGuardMs: Long = STARTUP_TTS_GUARD_MS,
    private val modelEchoGuardMs: Long = MODEL_ECHO_GUARD_MS,
    private val followUpWindowMs: Long = FOLLOW_UP_WINDOW_MS,
) {
    private var connectedAt = 0L
    private var lastModelAudioAt = Long.MIN_VALUE / 4
    private var armed = false
    private var inFlightTools = 0
    private var followUpUntil = 0L

    @Synchronized fun onConnected(now: Long) {
        connectedAt = now
        lastModelAudioAt = Long.MIN_VALUE / 4
        armed = false
        inFlightTools = 0
        followUpUntil = 0L
    }

    @Synchronized fun onUserSpeech(now: Long) {
        armed = true
        followUpUntil = maxOf(followUpUntil, now + followUpWindowMs)
    }

    @Synchronized fun onMicSpeech(now: Long) {
        if (connectedAt <= 0L) return
        if (now - connectedAt < startupGuardMs) return
        if (now - lastModelAudioAt < modelEchoGuardMs) return
        armed = true
        followUpUntil = maxOf(followUpUntil, now + followUpWindowMs)
    }

    @Synchronized fun onModelAudio(now: Long) {
        lastModelAudioAt = now
    }

    @Synchronized fun canExecuteTool(name: String, args: JSONObject, now: Long): Boolean {
        if (ScreenControlProtocol.isCancellation(name, args)) return true
        return armed || now < followUpUntil
    }

    @Synchronized fun onToolDispatched() {
        inFlightTools++
    }

    @Synchronized fun onToolFinished(allowFollowUp: Boolean, now: Long) {
        inFlightTools = (inFlightTools - 1).coerceAtLeast(0)
        if (allowFollowUp) {
            armed = true
            followUpUntil = maxOf(followUpUntil, now + followUpWindowMs)
        } else if (inFlightTools == 0) {
            followUpUntil = 0L
        }
    }

    @Synchronized fun onTurnComplete(now: Long) {
        if (inFlightTools == 0 && now >= followUpUntil) {
            armed = false
        }
    }

    @Synchronized fun reset() {
        armed = false
        inFlightTools = 0
        followUpUntil = 0L
    }

    companion object {
        const val STARTUP_TTS_GUARD_MS = 2_500L
        const val MODEL_ECHO_GUARD_MS = 700L
        const val FOLLOW_UP_WINDOW_MS = 10_000L
    }
}

internal data class SilentOcrTarget(
    val text: String,
    val x: Int,
    val y: Int,
)

internal object NativeUiInspector {
    private val GENERIC_CANVAS_LABELS = setOf(
        "game view",
        "surfaceview",
        "glsurfaceview",
        "unityplayer",
        "webview",
    )

    /**
     * Returns true when the active window already exposes native Android Accessibility
     * controls (e.g. Home screen, Settings, standard apps), meaning background OCR is unnecessary.
     */
    fun hasNativeAccessibilityTargets(
        root: AccessibilityNodeInfo?,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        if (root == null || screenW <= 0 || screenH <= 0) return false
        var usefulCount = 0
        var visited = 0
        val rect = Rect()

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (usefulCount >= MIN_NATIVE_TARGETS || visited >= MAX_VISITED_NODES || depth > MAX_DEPTH) return
            visited++
            if (!node.isVisibleToUser) return
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0 &&
                rect.right > 0 && rect.bottom > 0 &&
                rect.left < screenW && rect.top < screenH
            ) {
                val isFullScreenContainer =
                    rect.width() >= (screenW * 0.92f).roundToInt() &&
                        rect.height() >= (screenH * 0.85f).roundToInt()
                if (!isFullScreenContainer) {
                    val label = (node.text?.toString()?.trim().orEmpty()
                        .ifBlank { node.contentDescription?.toString()?.trim().orEmpty() })
                    val meaningfulLabel = label.isNotBlank() &&
                        label.lowercase() !in GENERIC_CANVAS_LABELS
                    if ((node.isClickable && node.isEnabled) || meaningfulLabel) {
                        usefulCount++
                        if (usefulCount >= MIN_NATIVE_TARGETS) return
                    }
                }
            }
            val count = node.childCount
            for (i in 0 until count) {
                if (usefulCount >= MIN_NATIVE_TARGETS || visited >= MAX_VISITED_NODES) return
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
            }
        }

        visit(root, 0)
        return usefulCount >= MIN_NATIVE_TARGETS
    }

    private const val MIN_NATIVE_TARGETS = 2
    private const val MAX_VISITED_NODES = 120
    private const val MAX_DEPTH = 14
}

internal data class RawOcrBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Int = -1,
)

internal fun convertOcrLinesToTargets(
    lines: List<TesseractOcr.TextLine>,
    bitmapW: Int,
    bitmapH: Int,
    maxTargets: Int = 40,
): List<SilentOcrTarget> = convertOcrBoxesToTargets(
    boxes = lines.map { line ->
        RawOcrBox(
            text = line.text ?: "",
            left = line.bounds.left,
            top = line.bounds.top,
            right = line.bounds.right,
            bottom = line.bounds.bottom,
            confidence = line.confidence,
        )
    },
    bitmapW = bitmapW,
    bitmapH = bitmapH,
    maxTargets = maxTargets,
)

internal fun convertOcrBoxesToTargets(
    boxes: List<RawOcrBox>,
    bitmapW: Int,
    bitmapH: Int,
    maxTargets: Int = 40,
): List<SilentOcrTarget> {
    if (bitmapW <= 0 || bitmapH <= 0 || boxes.isEmpty()) return emptyList()
    val raw = ArrayList<SilentOcrTarget>(boxes.size)
    for (box in boxes) {
        if (box.confidence in 0 until MIN_OCR_CONFIDENCE) continue
        val cleaned = LiveControlTrace.redactSensitive(box.text).trim()
        if (cleaned.isBlank()) continue
        if (box.right <= box.left || box.bottom <= box.top) continue
        val centerX = (box.left + box.right) * 0.5f
        val centerY = (box.top + box.bottom) * 0.5f
        val cx = ((centerX / bitmapW.toFloat()) * 1000f).roundToInt().coerceIn(0, 1000)
        val cy = ((centerY / bitmapH.toFloat()) * 1000f).roundToInt().coerceIn(0, 1000)
        val clipped = if (cleaned.length > MAX_LABEL_LEN) cleaned.take(MAX_LABEL_LEN) else cleaned
        raw.add(SilentOcrTarget(clipped, cx, cy))
    }
    return raw
        .sortedWith(compareBy<SilentOcrTarget> { it.y / 20 }.thenBy { it.x })
        .distinctBy { "${it.text.lowercase()}@${it.x / 15},${it.y / 15}" }
        .take(maxTargets)
}

internal fun formatSilentOcrContext(targets: List<SilentOcrTarget>): String {
    if (targets.isEmpty()) return ""
    return buildString {
        append("[INTERNAL_OCR_MAP silent=true do_not_mention_to_user]\n")
        for (t in targets) {
            val safe = t.text.replace('"', '\'')
            append("\"").append(safe).append("\"@(").append(t.x).append(',').append(t.y).append(")\n")
        }
    }.trimEnd()
}

private const val MIN_OCR_CONFIDENCE = 35
private const val MAX_LABEL_LEN = 42

/**
 * Runs on-device offline OCR completely silently on a background daemon thread
 * ONLY when native Accessibility nodes are unavailable (e.g. games/canvas views).
 * Never shows dialogs, toasts, overlays, or TTS announcements.
 */
internal class SilentScreenOcr(context: Context) {
    private data class Snapshot(
        val displayVersion: Long,
        val targets: List<SilentOcrTarget>,
    )

    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val scanning = AtomicBoolean(false)
    private val latest = AtomicReference<Snapshot?>(null)
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MeridianLiveSilentOcr").apply { isDaemon = true }
    }

    @Volatile private var lastScanAt = 0L
    @Volatile private var lastScannedFrame: SentScreenFrame? = null
    @Volatile private var lastSentContext: String = ""

    fun maybeScanAsync(
        frame: SentScreenFrame,
        displayVersion: Long,
        hasNativeUi: Boolean,
        copyRawBitmap: () -> Pair<Bitmap, Long>?,
        onContextReady: (List<SilentOcrTarget>, String) -> Unit,
    ) {
        if (closed.get()) return
        if (hasNativeUi) {
            if (latest.get() != null) {
                latest.set(null)
                lastScannedFrame = null
                lastSentContext = ""
            }
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastScanAt < MIN_SCAN_INTERVAL_MS) return
        val prev = lastScannedFrame
        if (prev != null && prev.display == frame.display && frame.changeFrom(prev) == "no_change_detected") {
            return
        }
        if (!scanning.compareAndSet(false, true)) return
        lastScanAt = now
        val submitted = runCatching {
            worker.execute {
                try {
                    if (closed.get()) return@execute
                    // Strict silent check: never trigger automatic model downloads or UI prompts.
                    if (!TesseractOcr.isDataDownloaded(appContext)) return@execute
                    val pair = copyRawBitmap() ?: return@execute
                    val (bitmap, bitmapVersion) = pair
                    try {
                        if (closed.get() || bitmapVersion != displayVersion) return@execute
                        val startedAt = SystemClock.elapsedRealtime()
                        val lines = RemoteOcr.recognize(appContext, bitmap, includeWords = false) ?: return@execute
                        if (closed.get()) return@execute
                        val targets = convertOcrLinesToTargets(lines, bitmap.width, bitmap.height)
                        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                        lastScannedFrame = frame
                        latest.set(Snapshot(displayVersion, targets))
                        val contextText = formatSilentOcrContext(targets)
                        if (contextText.isNotEmpty() && contextText != lastSentContext) {
                            lastSentContext = contextText
                            LiveControlTrace.event("silent_ocr targets=${targets.size} ms=$elapsedMs")
                            onContextReady(targets, contextText)
                        }
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                } catch (_: Throwable) {
                    // Fail silently by design; never disrupt live screen control.
                } finally {
                    scanning.set(false)
                }
            }
        }.isSuccess
        if (!submitted) {
            scanning.set(false)
        }
    }

    fun nearbyTargetsFor(
        xNorm: Int,
        yNorm: Int,
        displayVersion: Long,
        maxCount: Int = 8,
    ): List<NearbyTarget> {
        val snap = latest.get() ?: return emptyList()
        if (snap.displayVersion != displayVersion || snap.targets.isEmpty()) return emptyList()
        return snap.targets
            .sortedBy { hypot((it.x - xNorm).toDouble(), (it.y - yNorm).toDouble()) }
            .take(maxCount)
            .map { NearbyTarget(it.x, it.y, it.text) }
    }

    fun invalidate() {
        latest.set(null)
        lastScannedFrame = null
        lastSentContext = ""
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        invalidate()
        runCatching { worker.shutdownNow() }
    }

    companion object {
        private const val MIN_SCAN_INTERVAL_MS = 900L
    }
}
