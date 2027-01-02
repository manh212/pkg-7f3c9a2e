package com.google.android.accessibility.talkback.livescreencontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.talkback.TalkBackService
import java.text.Normalizer
import com.google.android.accessibility.talkback.gesture.SyntheticTouches
import com.oai.geminilivetranslate.video.ButtonBox
import com.oai.geminilivetranslate.video.ScreenFrameCapture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class NearbyTarget(
    val x: Int,
    val y: Int,
    val label: String?,
)

internal class LiveScreenTouchDispatcher(
    private val trace: (String) -> Unit,
    private val valid: () -> Boolean,
    private val suggested: ImportantAction? = null,
    private val confirm: (TalkBackService, ImportantAction, ActionScreen) -> Boolean = { _, _, _ -> false },
) {
    private val naturalSwipe = true
    private fun windowId(): Int? = runCatching {
        val service = TalkBackService.getInstance() ?: return@runCatching null
        service.rootInActiveWindow?.windowId ?: service.windows.firstOrNull { it.isActive }?.id
    }.getOrNull()
    val window = windowId()

    private fun reject(reason: String): Boolean {
        trace("blocked reason=$reason")
        return false
    }

    init {
        trace("window available=${window != null}")
    }

    data class ActionResult(
        val ok: Boolean,
        val message: String,
        val centers: List<Pair<Int, Int>> = emptyList(),
        val tappedElement: String? = null,
        val nearbyTargets: List<NearbyTarget> = emptyList(),
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var confirmedScreen: (() -> Boolean)? = null
    var confirmationApproved = false
        private set
    var confirmationFailure: String? = null
        private set

    private fun authorize(
        service: TalkBackService,
        x: Int? = null,
        y: Int? = null,
        keyboard: Boolean = false,
        swipe: Boolean = false,
        useSuggestion: Boolean = true,
    ): Boolean {
        val intent = suggested.takeIf { useSuggestion }
        val capture = { ActionScreenInspector.capture(service, x, y, keyboard, swipe) }
        val screen = capture()
        val action = ImportantActionPolicy.classify(screen?.evidence ?: ActionEvidence(
            keyboardSubmit = keyboard, swipe = swipe,
        ), intent) ?: return true
        if (screen == null) {
            confirmationFailure = "confirmation_state_changed"
            return false
        }
        if (!confirm(service, action, screen)) {
            confirmationFailure = "confirmation_cancelled"
            return false
        }
        confirmationApproved = true
        val recheck = { valid() && capture()?.let(screen::matches) == true }
        val end = SystemClock.elapsedRealtime() + 1200L
        while (valid() && SystemClock.elapsedRealtime() < end) {
            if (recheck()) {
                confirmedScreen = recheck
                return true
            }
            Thread.sleep(40)
        }
        confirmationFailure = "confirmation_state_changed"
        return false
    }

    private fun checkConfirmedScreen(): Boolean {
        val check = confirmedScreen ?: return true
        confirmedScreen = null
        if (check()) return true
        confirmationFailure = "confirmation_state_changed"
        return false
    }

    private fun activeService(): TalkBackService? = TalkBackService.getInstance()

    private fun screenSize(service: TalkBackService): Pair<Int, Int> {
        val (w, h, _) = ScreenFrameCapture.resolveRealDisplayMetrics(service)
        return w.coerceAtLeast(1) to h.coerceAtLeast(1)
    }

    fun twoFingerSwipeNormalized(
        x1Norm: Int,
        y1Norm: Int,
        x2Norm: Int,
        y2Norm: Int,
        fingerSpacingNorm: Int = 120,
        durationMs: Long = 260L,
    ): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
        if (!valid()) return ActionResult(false, "cancelled")
        val (w, h) = screenSize(service)
        val sx = normToPixel(x1Norm, w).toFloat()
        val sy = normToPixel(y1Norm, h).toFloat()
        val ex = normToPixel(x2Norm, w).toFloat()
        val ey = normToPixel(y2Norm, h).toFloat()
        trace("two_finger norm=$x1Norm,$y1Norm->$x2Norm,$y2Norm px=$sx,$sy->$ex,$ey display=${w}x$h")
        val dx = ex - sx
        val dy = ey - sy
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val nx = -dy / dist
        val ny = dx / dist
        val halfGap = (normToPixel(fingerSpacingNorm.coerceIn(40, 350), minOf(w, h)) / 2f)

        val p1x1 = (sx + nx * halfGap).coerceIn(1f, w - 1f)
        val p1y1 = (sy + ny * halfGap).coerceIn(1f, h - 1f)
        val p1x2 = (ex + nx * halfGap).coerceIn(1f, w - 1f)
        val p1y2 = (ey + ny * halfGap).coerceIn(1f, h - 1f)

        val p2x1 = (sx - nx * halfGap).coerceIn(1f, w - 1f)
        val p2y1 = (sy - ny * halfGap).coerceIn(1f, h - 1f)
        val p2x2 = (ex - nx * halfGap).coerceIn(1f, w - 1f)
        val p2y2 = (ey - ny * halfGap).coerceIn(1f, h - 1f)

        val safeDur = durationMs.coerceIn(60L, 1_500L)
        val path1 = Path().apply { moveTo(p1x1, p1y1); lineTo(p1x2, p1y2) }
        val path2 = Path().apply { moveTo(p2x1, p2y1); lineTo(p2x2, p2y2) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path1, 0L, safeDur))
            .addStroke(GestureDescription.StrokeDescription(path2, 0L, safeDur))
            .build()
        val ok = dispatchGestureBlocking(service, gesture, safeDur)
        return if (ok) {
            ActionResult(true, "Two-finger swipe delivered")
        } else {
            ActionResult(false, "Two-finger swipe failed")
        }
    }

    fun pinchZoomNormalized(
        cxNorm: Int,
        cyNorm: Int,
        startDistanceNorm: Int,
        endDistanceNorm: Int,
        durationMs: Long = 280L,
    ): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
        if (!valid()) return ActionResult(false, "cancelled")
        val (w, h) = screenSize(service)
        val cx = normToPixel(cxNorm, w).toFloat()
        val cy = normToPixel(cyNorm, h).toFloat()
        trace("pinch norm=$cxNorm,$cyNorm px=$cx,$cy display=${w}x$h")
        val minSide = minOf(w, h)
        val halfStart = (normToPixel(startDistanceNorm.coerceIn(40, 800), minSide) / 2f)
        val halfEnd = (normToPixel(endDistanceNorm.coerceIn(40, 800), minSide) / 2f)
        val safeDur = durationMs.coerceIn(80L, 1_500L)

        val c = 0.70710677f
        val path1 = Path().apply {
            moveTo((cx - halfStart * c).coerceIn(1f, w - 1f), (cy - halfStart * c).coerceIn(1f, h - 1f))
            lineTo((cx - halfEnd * c).coerceIn(1f, w - 1f), (cy - halfEnd * c).coerceIn(1f, h - 1f))
        }
        val path2 = Path().apply {
            moveTo((cx + halfStart * c).coerceIn(1f, w - 1f), (cy + halfStart * c).coerceIn(1f, h - 1f))
            lineTo((cx + halfEnd * c).coerceIn(1f, w - 1f), (cy + halfEnd * c).coerceIn(1f, h - 1f))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path1, 0L, safeDur))
            .addStroke(GestureDescription.StrokeDescription(path2, 0L, safeDur))
            .build()
        val ok = dispatchGestureBlocking(service, gesture, safeDur)
        val kind = if (endDistanceNorm > startDistanceNorm) "Zoom in" else "Zoom out"
        return if (ok) {
            ActionResult(true, "$kind gesture delivered")
        } else {
            ActionResult(false, "$kind gesture failed")
        }
    }

    fun tapNormalized(xNorm: Int?, yNorm: Int?, label: String? = null, useSuggestion: Boolean = true): ActionResult {
        val service = activeService() ?: return ActionResult(false, "Service stopped")
        if (!valid()) return ActionResult(false, "cancelled")
        if (xNorm == null || yNorm == null) return ActionResult(false, "Missing coordinates")
        val (w, h) = screenSize(service)
        var effXNorm: Int = xNorm
        var effYNorm: Int = yNorm
        var x = normToPixel(effXNorm, w)
        var y = normToPixel(effYNorm, h)
        var insideControl = false
        var tappedElement: String? = null
        val nearbyCandidates = mutableListOf<Pair<Double, NearbyTarget>>()
        runCatching {
            val hit = scanNodesNearPoint(service, x, y, w, h) { candidate, bounds ->
                if (candidate.isClickable && candidate.isEnabled && !candidate.isPassword) {
                    if (bounds.contains(x, y)) {
                        if (bounds.width() < w * 0.95 || bounds.height() < h * 0.2) insideControl = true
                    } else {
                        val box = ButtonBox(bounds.left, bounds.top, bounds.right, bounds.bottom)
                        val center = box.nearbyWithin(x, y, w, h)
                        if (center != null) {
                            val summary = safeElementLabel(candidate)
                            nearbyCandidates.add(box.distanceToPoint(x, y) to NearbyTarget(center.first, center.second, summary))
                        }
                    }
                }
            }
            if (hit != null && !hit.isPassword) {
                tappedElement = safeElementLabel(hit)
            }
            val cleanLabel = label?.trim().orEmpty()
            if (cleanLabel.length >= 2 && !labelsMatch(cleanLabel, tappedElement)) {
                val snapped = findLabelSnapTarget(service, cleanLabel, effXNorm, effYNorm, w, h)
                if (snapped != null) {
                    trace("label_snap from=$effXNorm,$effYNorm to=${snapped.x},${snapped.y} matched=${snapped.label ?: cleanLabel}")
                    effXNorm = snapped.x
                    effYNorm = snapped.y
                    x = normToPixel(effXNorm, w)
                    y = normToPixel(effYNorm, h)
                    insideControl = true
                    tappedElement = snapped.label ?: tappedElement
                }
            }
        }
        val nearbyTargets = nearbyCandidates
            .sortedBy { it.first }
            .map { it.second }
            .distinctBy { it.x to it.y }
            .take(4)
        val hints = if (insideControl) emptyList() else nearbyTargets.map { it.x to it.y }
        val labelTag = label?.takeIf { it.isNotBlank() }?.let { " label=$it" }.orEmpty()
        val hitTag = tappedElement?.let { " hit=$it" }.orEmpty()
        trace("tap norm=$effXNorm,$effYNorm px=$x,$y display=${w}x$h clickable=$insideControl nearby=${nearbyTargets.size}$hitTag$labelTag")
        if (!authorize(service, x, y, useSuggestion = useSuggestion))
            return ActionResult(false, confirmationFailure ?: "cancelled")
        val ok = dispatchTapPixels(service, x.toFloat(), y.toFloat(), TAP_DURATION_MS)
        if (!ok && !confirmationApproved && isInImeActionKeyArea(service, x, y)) {
            val imeOk = performImeEnterOnFocused(service)
            trace("ime_tap_fallback accepted=$imeOk")
            if (imeOk) {
                return ActionResult(true, "IME enter delivered", emptyList(), "IME Enter", emptyList())
            }
        }
        return if (ok) ActionResult(true, "Tap delivered", hints, tappedElement, nearbyTargets)
        else ActionResult(false, "Tap cancelled or failed", hints, tappedElement, nearbyTargets)
    }

    fun longPressNormalized(xNorm: Int, yNorm: Int, durationMs: Long = DEFAULT_LONG_PRESS_MS): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
        if (!valid()) return ActionResult(false, "cancelled")
        val (w, h) = screenSize(service)
        val px = normToPixel(xNorm, w).toFloat()
        val py = normToPixel(yNorm, h).toFloat()
        val safeDuration = durationMs.coerceIn(300L, 3_000L)
        trace("hold norm=$xNorm,$yNorm px=${px.toInt()},${py.toInt()} durationMs=$safeDuration display=${w}x$h")
        if (!authorize(service, px.toInt(), py.toInt()))
            return ActionResult(false, confirmationFailure ?: "cancelled")
        val ok = dispatchTapPixels(service, px, py, safeDuration)
        return if (ok) {
            ActionResult(true, "Long press delivered")
        } else {
            ActionResult(false, "Long press failed")
        }
    }

    fun swipeNormalized(
        x1Norm: Int,
        y1Norm: Int,
        x2Norm: Int,
        y2Norm: Int,
        durationMs: Long = DEFAULT_SWIPE_MS,
    ): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
        if (!valid()) return ActionResult(false, "cancelled")
        val (w, h) = screenSize(service)
        val x1 = normToPixel(x1Norm, w).toFloat()
        val y1 = normToPixel(y1Norm, h).toFloat()
        val x2 = normToPixel(x2Norm, w).toFloat()
        val y2 = normToPixel(y2Norm, h).toFloat()
        val safeDuration = durationMs.coerceIn(80L, 2_000L)

        trace("swipe norm=$x1Norm,$y1Norm->$x2Norm,$y2Norm px=$x1,$y1->$x2,$y2 durationMs=$safeDuration display=${w}x$h")
        if (!authorize(service, x1.toInt(), y1.toInt(), swipe = true))
            return ActionResult(false, confirmationFailure ?: "cancelled")
        val path = buildSwipePath(x1, y1, x2, y2, w, h, naturalSwipe)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, safeDuration))
            .build()
        val ok = dispatchGestureBlocking(service, gesture, safeDuration)
        return if (ok) {
            ActionResult(true, "Swipe delivered")
        } else {
            ActionResult(false, "Swipe failed")
        }
    }

    fun typeText(text: String, xNorm: Int? = null, yNorm: Int? = null, submit: Boolean = false): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
        if (!valid()) return ActionResult(false, "cancelled")
        if (text.isEmpty()) return ActionResult(false, "Empty text")
        val (w, h) = screenSize(service)
        val x = xNorm?.let { normToPixel(it, w) }
        val y = yNorm?.let { normToPixel(it, h) }
        if (x != null && y != null) {
            val focused = runCatching { service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            val alreadyFocused = focused != null && focused.isEditable && focused.isFocused &&
                Rect().also { focused.getBoundsInScreen(it) }.contains(x, y)
            if (!alreadyFocused) {
                val clicked = tapNormalized(xNorm, yNorm, useSuggestion = false)
                if (!clicked.ok) return clicked
            } else trace("set_text focus_already_at_point")
        }
        val end = SystemClock.elapsedRealtime() + if (x == null) 350L else 850L
        var triedEditableFocus = false
        do {
            if (!valid()) break
            val target = runCatching {
                service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            }.getOrNull()
            if (target != null && target.refresh() && target.isFocused && target.isVisibleToUser &&
                target.isEnabled && target.isEditable) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                var submitted = false
                if (ok && submit) {
                    submitted = performImeEnter(service, target)
                }
                confirmationFailure?.let { return ActionResult(false, it) }
                if (submit && confirmationApproved && !submitted)
                    return ActionResult(false, "confirmation_delivery_unverified")
                trace("set_text accepted=$ok submit=$submit submitted=$submitted password=${target.isPassword}")
                val msg = when {
                    !ok -> "Field rejected text"
                    submit && submitted -> "Text inserted and submitted"
                    submit -> "Text inserted; submit action was not accepted"
                    else -> "Text inserted"
                }
                return ActionResult(ok, msg)
            }
            if (!triedEditableFocus && x != null && y != null) {
                triedEditableFocus = true
                runCatching {
                    findEditableNodeAt(service, x, y)?.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                }
            }
            Thread.sleep(25)
        } while (SystemClock.elapsedRealtime() < end)
        trace("blocked reason=input_focus_unverified")
        return ActionResult(false, "Input focus not found. No text entered.")
    }

    fun performSystemAction(action: String): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
        if (!valid()) return ActionResult(false, "cancelled")
        if (action == "enter") {
            val ok = performImeEnterOnFocused(service)
            trace("system_action enter accepted=$ok")
            return if (ok) {
                ActionResult(true, "IME enter accepted")
            } else {
                ActionResult(false, "No focused input accepted IME enter")
            }
        }
        val globalAction = when (action) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> {
                trace("blocked reason=unknown_system_action")
                return ActionResult(false, "Unsupported system action")
            }
        }
        val ok = service.performGlobalAction(globalAction)
        trace("system_action id=$globalAction accepted=$ok")
        return if (ok) {
            ActionResult(true, "System action accepted")
        } else {
            ActionResult(false, "System action failed")
        }
    }

    private fun performImeEnterOnFocused(service: TalkBackService): Boolean {
        val target = runCatching {
            service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }.getOrNull() ?: return false
        return performImeEnter(service, target)
    }

    private fun performImeEnter(service: TalkBackService, node: AccessibilityNodeInfo): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return false
        if (!authorize(service, keyboard = true)) return false
        if (!valid() || !checkConfirmedScreen()) return false
        return runCatching {
            if (!node.refresh() || !node.isFocused || !node.isEditable) return@runCatching false
            val imeId = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
            if (node.performAction(imeId)) return@runCatching true
            if (confirmationApproved) return@runCatching false
            val refocused = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            refocused != null && refocused == node && refocused.refresh() && valid() && refocused.performAction(imeId)
        }.getOrDefault(false)
    }

    private fun isInImeActionKeyArea(service: TalkBackService, px: Int, py: Int): Boolean = runCatching {
        val imeBounds = Rect()
        val imeWindow = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?: return@runCatching false
        imeWindow.getBoundsInScreen(imeBounds)
        if (imeBounds.width() <= 0 || imeBounds.height() <= 0) return@runCatching false
        if (!imeBounds.contains(px, py)) return@runCatching false
        val relX = (px - imeBounds.left).toFloat() / imeBounds.width().toFloat()
        val relY = (py - imeBounds.top).toFloat() / imeBounds.height().toFloat()
        relX >= 0.72f && relY >= 0.62f
    }.getOrDefault(false)

    private fun findEditableNodeAt(service: TalkBackService, px: Int, py: Int): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        val rect = Rect()
        var found: AccessibilityNodeInfo? = null
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (found != null || depth > 20 || !node.isVisibleToUser) return
            node.getBoundsInScreen(rect)
            if (node.isEditable && node.isEnabled && rect.contains(px, py)) {
                found = node
                return
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
            }
        }
        visit(root, 0)
        return found
    }

    private fun findLabelSnapTarget(
        service: TalkBackService,
        label: String,
        origXNorm: Int,
        origYNorm: Int,
        w: Int,
        h: Int,
    ): NearbyTarget? {
        val root = service.rootInActiveWindow ?: return null
        val rect = Rect()
        var best: NearbyTarget? = null
        var bestScore = Double.MAX_VALUE

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 22 || !node.isVisibleToUser) return
            if (node.isClickable && node.isEnabled && !node.isPassword) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 &&
                    (rect.width() < w * 0.95 || rect.height() < h * 0.25)
                ) {
                    val candidateLabel = safeElementLabel(node)
                    val quality = labelMatchQuality(label, candidateLabel)
                    if (quality > 0) {
                        val cx = (((rect.left + rect.right) * 0.5 / w.toDouble()) * 1000.0).roundToInt().coerceIn(0, 1000)
                        val cy = (((rect.top + rect.bottom) * 0.5 / h.toDouble()) * 1000.0).roundToInt().coerceIn(0, 1000)
                        val dist = hypot((cx - origXNorm).toDouble(), (cy - origYNorm).toDouble())
                        if (dist <= MAX_LABEL_SNAP_NORM_DIST) {
                            val score = dist - (quality * 120.0)
                            if (score < bestScore) {
                                bestScore = score
                                best = NearbyTarget(cx, cy, candidateLabel)
                            }
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
            }
        }
        visit(root, 0)
        return best
    }

    private fun dispatchTapPixels(service: TalkBackService, x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(30L)))
            .build()
        return dispatchGestureBlocking(service, gesture, durationMs)
    }

    private fun dispatchGestureBlocking(
        service: TalkBackService,
        gesture: GestureDescription,
        durationMs: Long,
    ): Boolean {
        if (!LiveScreenControlSettings.isSupported() || !SyntheticTouches.isAvailable()) return reject("direct_touch_unavailable")
        trace("touch scheduled strokes=${gesture.strokeCount} durationMs=$durationMs")
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)

        val expired = AtomicBoolean()
        mainHandler.post {
            if (expired.get() || !runCatching { valid() && checkConfirmedScreen() }.getOrDefault(false)) {
                trace("touch skipped expired_or_cancelled")
                latch.countDown()
                return@post
            }
            val started = SyntheticTouches.dispatchWithResult(service, gesture, durationMs) { outcome ->
                trace("touch callback=$outcome")
                completed.set(outcome == SyntheticTouches.Outcome.DELIVERED)
                latch.countDown()
            }
            if (!started) {
                trace("touch rejected dispatching=${SyntheticTouches.isDispatching()} available=${SyntheticTouches.isAvailable()}")
                latch.countDown()
            }
        }

        val waitMs = (durationMs * 2 + 2_500L).coerceIn(2_000L, 7_000L)
        return try {
            if (!latch.await(waitMs, TimeUnit.MILLISECONDS)) reject("touch_timeout")
            else completed.get() && valid()
        } finally {
            expired.set(true)
        }
    }

    private fun scanNodesNearPoint(
        service: TalkBackService,
        px: Int,
        py: Int,
        w: Int,
        h: Int,
        observe: ((AccessibilityNodeInfo, Rect) -> Unit)? = null,
    ): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        val marginX = (w * 0.14).roundToInt().coerceAtLeast(48)
        val marginY = (h * 0.14).roundToInt().coerceAtLeast(48)
        val searchBox = Rect(
            (px - marginX).coerceAtLeast(0),
            (py - marginY).coerceAtLeast(0),
            (px + marginX).coerceAtMost(w),
            (py + marginY).coerceAtMost(h),
        )
        val rect = Rect()

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 22) return
            if (node.isVisibleToUser) {
                node.getBoundsInScreen(rect)
                if (!Rect.intersects(rect, searchBox)) return
                observe?.invoke(node, rect)
                if (rect.contains(px, py)) {
                    val area = rect.width().toLong() * rect.height().toLong()
                    if (area in 1L until bestArea && (node.isClickable || nodeTextSummary(node).isNotBlank())) {
                        bestArea = area
                        best = node
                    }
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    visit(child, depth + 1)
                }
            }
        }
        visit(root, 0)
        return best
    }

    private fun safeElementLabel(node: AccessibilityNodeInfo): String? {
        if (node.isPassword) return null
        val raw = nodeTextSummary(node).ifBlank {
            var childLabel = ""
            for (i in 0 until minOf(node.childCount, 4)) {
                val child = node.getChild(i) ?: continue
                if (!child.isPassword) {
                    childLabel = nodeTextSummary(child)
                    if (childLabel.isNotBlank()) break
                }
            }
            childLabel
        }
        val redacted = LiveControlTrace.redactSensitive(raw)
        if (redacted.isBlank()) return null
        return if (redacted.length > 48) redacted.take(48) + "..." else redacted
    }

    private fun nodeTextSummary(node: AccessibilityNodeInfo): String {
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        return when {
            t.isNotBlank() && d.isNotBlank() && !t.equals(d, ignoreCase = true) -> "$t $d"
            t.isNotBlank() -> t
            else -> d
        }
    }

    companion object {
        private const val TAP_DURATION_MS = 45L
        private const val DEFAULT_LONG_PRESS_MS = 650L
        private const val DEFAULT_SWIPE_MS = 260L
        private const val MAX_LABEL_SNAP_NORM_DIST = 350.0

        private val LABEL_ALIASES: List<Set<String>> = listOf(
            setOf("play store", "google play", "ch play", "cua hang play", "cua hang google play"),
            setOf("install", "cai dat"),
            setOf("search", "tim kiem", "tim"),
            setOf("clear", "clear query", "xoa", "xoa truy van"),
            setOf("open", "mo"),
            setOf("close", "dong"),
            setOf("settings", "cai dat"),
            setOf("back", "quay lai", "tro ve"),
        )

        internal fun normalizeLabel(raw: String): String {
            val decomposed = Normalizer.normalize(raw.lowercase().trim(), Normalizer.Form.NFD)
            val stripped = buildString(decomposed.length) {
                for (ch in decomposed) {
                    val type = Character.getType(ch)
                    if (type == Character.NON_SPACING_MARK.toInt()) continue
                    when (ch) {
                        'đ' -> append('d')
                        else -> if (ch.isLetterOrDigit() || ch.isWhitespace()) append(ch) else append(' ')
                    }
                }
            }
            return stripped.trim().replace(Regex("\\s+"), " ")
        }

        internal fun labelMatchQuality(requested: String, candidate: String?): Int {
            if (candidate.isNullOrBlank()) return 0
            val req = normalizeLabel(requested)
            val cand = normalizeLabel(candidate)
            if (req.length < 2 || cand.length < 2) return 0
            if (req == cand) return 3
            for (group in LABEL_ALIASES) {
                if (req in group && (cand in group || group.any { cand.startsWith("$it ") || cand == it })) {
                    return 2
                }
            }
            if (cand.startsWith("$req ") || cand.endsWith(" $req") || cand.contains(" $req ")) return 2
            if (req.length >= 4 && (cand.contains(req) || req.contains(cand))) return 1
            return 0
        }

        internal fun labelsMatch(requested: String, candidate: String?): Boolean =
            labelMatchQuality(requested, candidate) > 0

        internal fun normToPixel(norm: Int, dimensionPx: Int): Int {
            val safeDim = dimensionPx.coerceAtLeast(1)
            val clamped = norm.coerceIn(0, 1000)
            val raw = ((clamped / 1000.0) * safeDim).roundToInt()
            return raw.coerceIn(1, (safeDim - 2).coerceAtLeast(1))
        }

        internal fun buildSwipePath(
            x1: Float,
            y1: Float,
            x2: Float,
            y2: Float,
            screenW: Int,
            screenH: Int,
            naturalCurve: Boolean,
        ): Path {
            val path = Path()
            path.moveTo(x1, y1)
            if (!naturalCurve) {
                path.lineTo(x2, y2)
                return path
            }
            val dx = x2 - x1
            val dy = y2 - y1
            val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (dist < 24f) {
                path.lineTo(x2, y2)
                return path
            }
            val offset = (dist * 0.02f).coerceIn(2f, 14f)
            val nx = -dy / dist
            val ny = dx / dist
            val cx = ((x1 + x2) * 0.5f + nx * offset).coerceIn(1f, (screenW - 2).coerceAtLeast(1).toFloat())
            val cy = ((y1 + y2) * 0.5f + ny * offset).coerceIn(1f, (screenH - 2).coerceAtLeast(1).toFloat())
            path.quadTo(cx, cy, x2, y2)
            return path
        }
    }
}
