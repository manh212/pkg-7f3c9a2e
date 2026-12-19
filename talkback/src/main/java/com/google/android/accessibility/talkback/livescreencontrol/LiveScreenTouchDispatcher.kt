package com.google.android.accessibility.talkback.livescreencontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.gesture.SyntheticTouches
import com.oai.geminilivetranslate.video.ButtonBox
import com.oai.geminilivetranslate.video.ScreenFrameCapture
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.roundToInt

import android.os.SystemClock

internal class LiveScreenTouchDispatcher(
    private val trace: (String) -> Unit,
    private val valid: () -> Boolean,
    private val correctionWindow: Int? = null,
    private val confirm: (String) -> Boolean,
) {
    private val naturalSwipe = true
    private fun windowId(): Int? = runCatching {
        val service = TalkBackService.getInstance() ?: return@runCatching null
        service.rootInActiveWindow?.windowId ?: service.windows.firstOrNull { it.isActive }?.id
    }.getOrNull()
    val window = windowId()
    private fun stillHere(): Boolean = valid() && window != null && windowId() == window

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
    )

    private val mainHandler = Handler(Looper.getMainLooper())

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
        durationMs: Long = 280L,
    ): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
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

        val safeDur = durationMs.coerceIn(80L, 1_500L)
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
        durationMs: Long = 320L,
    ): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
        val (w, h) = screenSize(service)
        val cx = normToPixel(cxNorm, w).toFloat()
        val cy = normToPixel(cyNorm, h).toFloat()
        trace("pinch norm=$cxNorm,$cyNorm px=$cx,$cy display=${w}x$h")
        val minSide = minOf(w, h)
        val halfStart = (normToPixel(startDistanceNorm.coerceIn(40, 800), minSide) / 2f)
        val halfEnd = (normToPixel(endDistanceNorm.coerceIn(40, 800), minSide) / 2f)
        val safeDur = durationMs.coerceIn(100L, 1_500L)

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

    private fun authorize(node: AccessibilityNodeInfo?, label: String?, x: Int, y: Int): Boolean {
        if (!stillHere()) return reject("window_or_session_changed")
        if (node?.isPassword == true) return reject("private_field")
        val summary = node?.let { nodeTextSummary(it) }.orEmpty()
        if (isPrivateText(summary) || isPrivateText(label.orEmpty())) return reject("private_target")
        val risky = isSensitiveText(label.orEmpty()) || isSensitiveText(summary)
        if (!risky) return true
        if (node == null || summary.isBlank()) return reject("sensitive_target_unverified")
        val rect = Rect().also { node.getBoundsInScreen(it) }
        if (!confirm(summary)) return false
        val until = SystemClock.elapsedRealtime() + 600
        while (valid() && !stillHere() && SystemClock.elapsedRealtime() < until) Thread.sleep(20)
        if (!stillHere() || !node.refresh() || !node.isVisibleToUser || !node.isEnabled || node.isPassword) return reject("target_changed")
        val newRect = Rect().also { node.getBoundsInScreen(it) }
        return (newRect == rect && newRect.contains(x, y) && nodeTextSummary(node) == summary) || reject("target_changed")
    }

    fun tapNormalized(xNorm: Int?, yNorm: Int?, label: String? = null): ActionResult {
        val service = activeService() ?: return ActionResult(false, "Service stopped")
        if (xNorm == null || yNorm == null) return ActionResult(false, "Missing coordinates")
        val (w,h) = screenSize(service)
        val x = normToPixel(xNorm, w)
        val y = normToPixel(yNorm, h)
        val centers = linkedSetOf<Pair<Int, Int>>()
        var insideControl = false
        var centerMatches = false
        val node = findSmallestNodeAtPoint(service, x, y) { candidate, bounds ->
            if (candidate.isClickable && candidate.isEnabled && !candidate.isPassword) {
                if (bounds.contains(x, y)) {
                    if (bounds.width() < w * 0.95 || bounds.height() < h * 0.2) insideControl = true
                    if (kotlin.math.abs(bounds.centerX() - x) <= 1 + w / 1000 &&
                        kotlin.math.abs(bounds.centerY() - y) <= 1 + h / 1000) centerMatches = true
                } else if (centers.size < 3) {
                    val box = ButtonBox(bounds.left, bounds.top, bounds.right, bounds.bottom)
                    val center = box.nearbyCenter(x, y, w, h)
                    if (center != null) {
                        val summary = nodeTextSummary(candidate)
                        if (!isPrivateText(summary) && !isSensitiveText(summary)) centers.add(center)
                    }
                }
            }
        }
        if (correctionWindow != null && (window != correctionWindow || !centerMatches)) {
            trace("blocked reason=correction_target_changed")
            return ActionResult(false, "Target changed. Inspect a fresh screen.")
        }
        if (!authorize(node,label,x,y)) return ActionResult(false,"Target changed, private or unconfirmed")
        val hints = if (insideControl) emptyList() else centers.toList()
        trace("tap norm=$xNorm,$yNorm px=$x,$y display=${w}x$h clickable=$insideControl nearby=${hints.size}")
        val ok = dispatchTapPixels(service,x.toFloat(),y.toFloat(),TAP_DURATION_MS)
        return if (ok) ActionResult(true, "Tap delivered, effect unverified", hints)
            else ActionResult(false, "Tap cancelled or failed")
    }

    fun longPressNormalized(xNorm: Int, yNorm: Int, durationMs: Long = DEFAULT_LONG_PRESS_MS): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
        val (w, h) = screenSize(service)
        val px = normToPixel(xNorm, w).toFloat()
        val py = normToPixel(yNorm, h).toFloat()
        if (!authorize(findSmallestNodeAtPoint(service, px.toInt(), py.toInt()), null, px.toInt(), py.toInt()))
            return ActionResult(false, "Long press blocked")
        trace("hold norm=$xNorm,$yNorm px=${px.toInt()},${py.toInt()} display=${w}x$h")
        val safeDuration = durationMs.coerceIn(450L, 2_500L)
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
        val (w, h) = screenSize(service)
        val x1 = normToPixel(x1Norm, w).toFloat()
        val y1 = normToPixel(y1Norm, h).toFloat()
        val x2 = normToPixel(x2Norm, w).toFloat()
        val y2 = normToPixel(y2Norm, h).toFloat()
        val safeDuration = durationMs.coerceIn(120L, 2_000L)

        val destination = findSmallestNodeAtPoint(service, x2.toInt(), y2.toInt())
        if (!authorize(destination, null, x2.toInt(), y2.toInt()))
            return ActionResult(false, "Swipe blocked")
        trace("swipe norm=$x1Norm,$y1Norm->$x2Norm,$y2Norm px=$x1,$y1->$x2,$y2 display=${w}x$h")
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

    fun typeText(text: String, xNorm: Int? = null, yNorm: Int? = null): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
        if (text.isEmpty()) return ActionResult(false, "Empty text")
        val (w,h) = screenSize(service)
        val x = xNorm?.let { normToPixel(it,w) }
        val y = yNorm?.let { normToPixel(it,h) }
        if (x != null && y != null) {
            val focused = service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            val alreadyFocused = focused != null && focused.isEditable && focused.isFocused &&
                focused.windowId == window && Rect().also { focused.getBoundsInScreen(it) }.contains(x, y)
            if (!alreadyFocused) {
                val clicked = tapNormalized(xNorm, yNorm)
                if (!clicked.ok) return clicked
            } else trace("set_text focus_already_at_point")
        }
        val end = SystemClock.elapsedRealtime() + if (x == null) 350L else 900L
        do {
            if (!stillHere()) break
            val target = service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (target != null && target.refresh() && target.isFocused && target.isVisibleToUser &&
                target.isEnabled && target.isEditable && target.windowId == window) {
                val bounds = Rect().also { target.getBoundsInScreen(it) }
                if (x == null || y == null || bounds.contains(x,y)) {
                    if (target.isPassword || isPrivateText(nodeTextSummary(target)) ||
                        isPrivateText(target.hintText?.toString().orEmpty())) {
                        trace("blocked reason=private_field")
                        return ActionResult(false, "Private field blocked")
                    }
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    }
                    if (!stillHere() || target != service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ||
                        !target.refresh() || !target.isFocused || !target.isEditable || !target.isVisibleToUser ||
                        !target.isEnabled || target.isPassword || isPrivateText(nodeTextSummary(target)) ||
                        isPrivateText(target.hintText?.toString().orEmpty())) break
                    target.getBoundsInScreen(bounds)
                    if (x != null && y != null && !bounds.contains(x, y)) break
                    val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    trace("set_text accepted=$ok")
                    return ActionResult(ok, if (ok) "Text insertion requested" else "Field rejected text")
                }
            }
            Thread.sleep(25)
        } while (SystemClock.elapsedRealtime() < end)
        trace("blocked reason=input_focus_unverified")
        return ActionResult(false, "Input focus unverified. No text entered.")
    }

    fun performSystemAction(action: String): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Service unavailable")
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
        val ok = stillHere() && service.performGlobalAction(globalAction)
        trace("system_action id=$globalAction accepted=$ok")
        return if (ok) {
            ActionResult(true, "System action accepted")
        } else {
            ActionResult(false, "System action failed")
        }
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
            if (expired.get() || !runCatching { stillHere() }.getOrDefault(false)) {
                trace("touch skipped expired_or_window_changed")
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

        val waitMs = (durationMs + 2_500L).coerceIn(1_500L, 6_000L)
        return try {
            if (!latch.await(waitMs, TimeUnit.MILLISECONDS)) reject("touch_timeout")
            else completed.get() && valid()
        } finally {
            expired.set(true)
        }
    }

    private fun findSmallestNodeAtPoint(
        service: TalkBackService,
        px: Int,
        py: Int,
        observe: ((AccessibilityNodeInfo, Rect) -> Unit)? = null,
    ): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        val rect = Rect()

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 22) return
            if (node.isVisibleToUser) {
                node.getBoundsInScreen(rect)
                observe?.invoke(node, rect)
                if (rect.contains(px, py)) {
                    val area = rect.width().toLong() * rect.height().toLong()
                    if (area in 1L until bestArea && (node.isClickable || nodeTextSummary(node).isNotBlank())) {
                        bestArea = area
                        best = node
                    }
                    for (i in 0 until node.childCount) {
                        val child = node.getChild(i) ?: continue
                        visit(child, depth + 1)
                    }
                }
            }
        }
        visit(root, 0)
        return best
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
        private const val TAP_DURATION_MS = 60L
        private const val DEFAULT_LONG_PRESS_MS = 750L
        private const val DEFAULT_SWIPE_MS = 380L

        private val SENSITIVE_KEYWORDS = listOf(
            "gửi", "send", "xóa", "xoá", "delete", "đặt hàng", "mua ngay", "buy now",
            "cho phép", "allow", "đăng ký", "subscribe", "mã xác thực", "mã bảo mật", "otp", "password", "mật khẩu",
            "chuyển khoản",
            "chuyển tiền",
            "thanh toán",
            "xác nhận giao dịch",
            "xóa vĩnh viễn",
            "đặt lại dữ liệu gốc",
            "gỡ cài đặt",
            "confirm payment",
            "transfer money",
            "factory reset",
            "delete permanently",
        )

        internal fun isPrivateText(text: String): Boolean =
            listOf("password", "mật khẩu", "otp", "mã xác thực", "mã bảo mật", "passcode")
                .any { text.lowercase(Locale.ROOT).contains(it) }

        internal fun isSensitiveText(text: String): Boolean {
            val lower = text.trim().lowercase(Locale.ROOT)
            return SENSITIVE_KEYWORDS.any { lower.contains(it) }
        }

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
