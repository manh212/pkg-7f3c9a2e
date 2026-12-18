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
import com.oai.geminilivetranslate.video.ScreenFrameCapture
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.roundToInt

import android.os.SystemClock
import com.google.android.accessibility.talkback.gesture.OpenAppActions

internal class LiveScreenTouchDispatcher(
    private val trace: (String) -> Unit,
    private val valid: () -> Boolean,
    private val confirm: (String) -> Boolean,
) {
    private val naturalSwipe = true
    private fun windowId(): Int? = runCatching {
        val service = TalkBackService.getInstance() ?: return@runCatching null
        service.rootInActiveWindow?.windowId ?: service.windows.firstOrNull { it.isActive }?.id
    }.getOrNull()
    private val window = windowId()
    private fun stillHere(): Boolean = valid() && window != null && windowId() == window

    private fun reject(reason: String): Boolean {
        trace("blocked reason=$reason")
        return false
    }

    init {
        trace("window available=${window != null}")
    }

    fun openApp(name: String): ActionResult {
        val service = activeService() ?: return ActionResult(false, "Dịch vụ đã dừng")
        val matches = OpenAppActions.apps(service).filter { it.label.trim().equals(name.trim(), true) }
        trace("app_lookup matches=${matches.size}")
        val app = matches.distinctBy { it.value }.singleOrNull()
            ?: return ActionResult(false, if (matches.isEmpty()) "Không tìm thấy ứng dụng" else "Có nhiều ứng dụng trùng tên")
        val ok = stillHere() && OpenAppActions.open(service, app.value)
        trace("app_launch requested=$ok")
        return ActionResult(ok, if (ok) "Đã gửi yêu cầu mở ứng dụng" else "Không mở được ứng dụng")
    }

    data class ActionResult(
        val ok: Boolean,
        val message: String,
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
            ?: return ActionResult(false, "Trình đọc màn hình Meridian chưa sẵn sàng.")
        val (w, h) = screenSize(service)
        val sx = normToPixel(x1Norm, w).toFloat()
        val sy = normToPixel(y1Norm, h).toFloat()
        val ex = normToPixel(x2Norm, w).toFloat()
        val ey = normToPixel(y2Norm, h).toFloat()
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
            ActionResult(true, "Đã vuốt 2 ngón từ ($x1Norm,$y1Norm) đến ($x2Norm,$y2Norm)")
        } else {
            ActionResult(false, "Không phát được vuốt 2 ngón")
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
            ?: return ActionResult(false, "Trình đọc màn hình Meridian chưa sẵn sàng.")
        val (w, h) = screenSize(service)
        val cx = normToPixel(cxNorm, w).toFloat()
        val cy = normToPixel(cyNorm, h).toFloat()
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
        val kind = if (endDistanceNorm > startDistanceNorm) "phóng to" else "thu nhỏ"
        return if (ok) {
            ActionResult(true, "Đã $kind tại ($cxNorm,$cyNorm)")
        } else {
            ActionResult(false, "Không phát được thao tác $kind")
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
        val service = activeService() ?: return ActionResult(false, "Dịch vụ đã dừng")
        if (xNorm == null || yNorm == null) return ActionResult(false, "Thiếu tọa độ")
        val (w,h) = screenSize(service)
        var x = normToPixel(xNorm,w)
        var y = normToPixel(yNorm,h)
        val snapped = label?.takeIf { it.isNotBlank() }?.let { findBestNodeByLabel(service,it,x,y) }
        if (snapped != null) {
            val r = Rect().also { snapped.getBoundsInScreen(it) }
            if (hypot((r.centerX()-x).toDouble(),(r.centerY()-y).toDouble()) <= hypot(w.toDouble(),h.toDouble()) * .08) {
                x = r.centerX().coerceIn(1,w-1)
                y = r.centerY().coerceIn(1,h-1)
            }
        }
        val node = findSmallestNodeAtPoint(service,x,y)
        if (!authorize(node,label,x,y)) return ActionResult(false,"Mục tiêu thay đổi, riêng tư hoặc chưa xác nhận")
        val ok = dispatchTapPixels(service,x.toFloat(),y.toFloat(),TAP_DURATION_MS)
        return ActionResult(ok, if (ok) "Đã gửi chạm, chưa kiểm chứng kết quả" else "Đã hủy hoặc không chạm được")
    }

    fun longPressNormalized(xNorm: Int, yNorm: Int, durationMs: Long = DEFAULT_LONG_PRESS_MS): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Trình đọc màn hình Meridian chưa sẵn sàng.")
        val (w, h) = screenSize(service)
        val px = normToPixel(xNorm, w).toFloat()
        val py = normToPixel(yNorm, h).toFloat()
        if (!authorize(findSmallestNodeAtPoint(service, px.toInt(), py.toInt()), null, px.toInt(), py.toInt()))
            return ActionResult(false, "Không thể nhấn giữ")
        val safeDuration = durationMs.coerceIn(450L, 2_500L)
        val ok = dispatchTapPixels(service, px, py, safeDuration)
        return if (ok) {
            ActionResult(true, "Đã nhấn giữ tại ($xNorm, $yNorm) trong ${safeDuration}ms")
        } else {
            ActionResult(false, "Không thực hiện được nhấn giữ tại ($xNorm, $yNorm)")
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
            ?: return ActionResult(false, "Trình đọc màn hình Meridian chưa sẵn sàng.")
        val (w, h) = screenSize(service)
        val x1 = normToPixel(x1Norm, w).toFloat()
        val y1 = normToPixel(y1Norm, h).toFloat()
        val x2 = normToPixel(x2Norm, w).toFloat()
        val y2 = normToPixel(y2Norm, h).toFloat()
        val safeDuration = durationMs.coerceIn(120L, 2_000L)

        val destination = findSmallestNodeAtPoint(service, x2.toInt(), y2.toInt())
        if (!authorize(destination, null, x2.toInt(), y2.toInt()))
            return ActionResult(false, "Không thể vuốt đến đích này")
        val path = buildSwipePath(x1, y1, x2, y2, w, h, naturalSwipe)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, safeDuration))
            .build()
        val ok = dispatchGestureBlocking(service, gesture, safeDuration)
        return if (ok) {
            ActionResult(true, "Đã vuốt trực tiếp từ ($x1Norm, $y1Norm) đến ($x2Norm, $y2Norm)")
        } else {
            ActionResult(false, "Không thực hiện được thao tác vuốt")
        }
    }

    fun typeText(text: String, xNorm: Int? = null, yNorm: Int? = null): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Trình đọc màn hình Meridian chưa sẵn sàng.")
        if (text.isEmpty()) return ActionResult(false, "Văn bản cần nhập đang trống.")
        val (w,h) = screenSize(service)
        val x = xNorm?.let { normToPixel(it,w) }
        val y = yNorm?.let { normToPixel(it,h) }
        if (x != null && y != null) {
            val clicked = tapNormalized(xNorm, yNorm)
            if (!clicked.ok) return clicked
        }
        val end = SystemClock.elapsedRealtime() + 650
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
                        return ActionResult(false, "Không tự nhập vào ô riêng tư")
                    }
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    }
                    if (!stillHere() || target != service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)) break
                    val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    trace("set_text accepted=$ok")
                    return ActionResult(ok, if (ok) "Đã gửi yêu cầu nhập" else "Ô không nhận văn bản")
                }
            }
            Thread.sleep(25)
        } while (SystemClock.elapsedRealtime() < end)
        trace("blocked reason=input_focus_unverified")
        return ActionResult(false, "Không xác minh được ô đang chọn. Hãy chọn ô rồi đọc lại.")
    }

    fun performSystemAction(action: String): ActionResult {
        val service = activeService()
            ?: return ActionResult(false, "Trình đọc màn hình Meridian chưa sẵn sàng.")
        val globalAction = when (action.trim().lowercase(Locale.ROOT)) {
            "back", "quay lại" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home", "trang chủ" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents", "đa nhiệm" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications", "thông báo" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> {
                trace("blocked reason=unknown_system_action")
                return ActionResult(false, "Phím hệ thống không hỗ trợ")
            }
        }
        val ok = stillHere() && service.performGlobalAction(globalAction)
        trace("system_action id=$globalAction accepted=$ok")
        return if (ok) {
            ActionResult(true, "Đã thực hiện phím hệ thống $action")
        } else {
            ActionResult(false, "Không thực hiện được phím hệ thống $action")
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

    private fun findSmallestNodeAtPoint(service: TalkBackService, px: Int, py: Int): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        val rect = Rect()

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 22) return
            if (node.isVisibleToUser) {
                node.getBoundsInScreen(rect)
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

    private fun findBestNodeByLabel(
        service: TalkBackService,
        label: String,
        nearX: Int?,
        nearY: Int?,
    ): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        val target = label.trim().lowercase(Locale.ROOT)
        if (target.isBlank()) return null

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Double.NEGATIVE_INFINITY
        val rect = Rect()

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 24) return
            if (node.isVisibleToUser) {
                val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val matched = when {
                    text == target || desc == target -> 100.0
                    text.contains(target) || desc.contains(target) -> 60.0
                    target.length >= 3 && (
                        (text.isNotBlank() && target.contains(text)) ||
                            (desc.isNotBlank() && target.contains(desc))
                        ) -> 30.0
                    else -> 0.0
                }
                if (matched > 0.0) {
                    node.getBoundsInScreen(rect)
                    if (!rect.isEmpty) {
                        var score = matched + if (node.isClickable) 15.0 else 0.0
                        if (nearX != null && nearY != null) {
                            val dist = hypot((rect.centerX() - nearX).toDouble(), (rect.centerY() - nearY).toDouble())
                            score -= dist / 25.0
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestNode = node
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
        return bestNode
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
