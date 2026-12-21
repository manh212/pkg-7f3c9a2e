package com.google.android.accessibility.talkback.livescreencontrol

import android.app.AlertDialog
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.talkback.TalkBackService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal data class ScreenNodeIdentity(
    val id: String?,
    val className: String?,
    val bounds: Rect,
    val text: String?,
    val description: String?,
    val checked: Boolean,
    val enabled: Boolean,
)

internal data class ActionScreen(
    val windowId: Int,
    val packageName: String,
    val fingerprint: List<ScreenNodeIdentity>,
    val evidence: ActionEvidence,
    val drafts: List<String>,
) {
    fun matches(other: ActionScreen): Boolean =
        windowId == other.windowId && packageName == other.packageName && fingerprint == other.fingerprint
}

internal object ActionScreenInspector {
    fun capture(
        service: TalkBackService,
        x: Int? = null,
        y: Int? = null,
        keyboard: Boolean = false,
        swipe: Boolean = false,
    ): ActionScreen? = runCatching {
        val windows = service.windows
        val ime = windows.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && x != null && y != null &&
                Rect().also(it::getBoundsInScreen).contains(x, y)
        }
        val active = service.rootInActiveWindow ?: return@runCatching null
        val root = if (windows.any { it.id == active.windowId && it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }) {
            windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }?.root
                ?: windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root
                ?: active
        } else active
        val context = mutableListOf<String>()
        var draft = false
        val fingerprint = mutableListOf<ScreenNodeIdentity>()
        val drafts = mutableListOf<String>()
        var visited = 0
        var hitArea = Long.MAX_VALUE
        var hit: AccessibilityNodeInfo? = null

        fun labels(node: AccessibilityNodeInfo): List<String> =
            if (node.isPassword || node.isEditable) emptyList()
            else listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
                .filter { it.isNotBlank() }.distinct()

        fun visit(node: AccessibilityNodeInfo, depth: Int, findHit: Boolean) {
            if (depth > 24 || visited++ >= 320 || !node.isVisibleToUser) return
            val bounds = Rect().also(node::getBoundsInScreen)
            val text = labels(node)
            if (node.isEditable) {
                if (!node.isPassword && !node.isShowingHintText && !node.text.isNullOrBlank()) {
                    draft = true
                    if (drafts.size < 3) node.text?.toString()?.take(350)?.let(drafts::add)
                }
                if (!node.isPassword) node.hintText?.toString()?.let(context::add)
            }
            fingerprint.add(ScreenNodeIdentity(
                id = node.viewIdResourceName,
                className = node.className?.toString(),
                bounds = bounds,
                text = if (node.isPassword) null else node.text?.toString(),
                description = if (node.isPassword) null else node.contentDescription?.toString(),
                checked = node.isChecked,
                enabled = node.isEnabled,
            ))
            context.addAll(text)
            if (findHit && x != null && y != null && node.isEnabled && bounds.contains(x, y)) {
                val area = bounds.width().toLong() * bounds.height().toLong()
                if (area in 1L..hitArea && (node.isClickable || node.isEditable || text.isNotEmpty())) {
                    hitArea = area
                    hit = node
                }
            }
            for (i in 0 until node.childCount) {
                if (visited >= 320) break
                node.getChild(i)?.let { visit(it, depth + 1, findHit) }
            }
        }
        visit(root, 0, ime == null && !keyboard)
        if (ime != null && !keyboard) {
            visited = 0
            ime.root?.let { visit(it, 0, true) }
        }
        if (keyboard) hit = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = hit
        val targetLabels = target?.let { labels(it) }.orEmpty().toMutableList()
        if (target != null && targetLabels.isEmpty() && !target.isEditable) {
            for (i in 0 until minOf(target.childCount, 6)) {
                target.getChild(i)?.let { targetLabels.addAll(labels(it)) }
            }
        }
        val resource = target?.viewIdResourceName ?: target?.parent?.viewIdResourceName.orEmpty()
        val pkg = root.packageName?.toString().orEmpty()
        ActionScreen(root.windowId, pkg, fingerprint, ActionEvidence(
            labels = targetLabels,
            resourceId = resource,
            packageName = pkg,
            screen = context,
            draft = draft,
            editable = target?.isEditable == true,
            keyboardSubmit = keyboard || ime != null && targetLabels.any {
                LiveScreenTouchDispatcher.normalizeLabel(it) in setOf("enter", "send", "gui", "go", "search", "tim kiem", "next")
            },
            swipe = swipe,
        ), drafts)
    }.getOrNull()
}

internal class ImportantActionConfirmation {
    private class Request {
        val done = CountDownLatch(1)
        val approved = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        @Volatile var visible = false
        var dialog: AlertDialog? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private val current = AtomicReference<Request?>(null)

    fun waiting(): Boolean = current.get() != null
    fun visible(): Boolean = current.get()?.visible == true

    fun ask(
        service: TalkBackService,
        action: ImportantAction,
        screen: ActionScreen,
        valid: () -> Boolean,
        isolate: () -> Boolean,
        onShowing: () -> Unit,
    ): Boolean {
        val request = Request()
        if (!current.compareAndSet(null, request)) return false
        try {
            if (!isolate() || !valid()) return false
            main.post {
                if (request.cancelled.get() || current.get() !== request || !valid()) {
                    request.done.countDown()
                    return@post
                }
                try {
                    val app = runCatching {
                        service.packageManager.getApplicationLabel(
                            service.packageManager.getApplicationInfo(screen.packageName, 0),
                        ).toString()
                    }.getOrDefault(screen.packageName)
                    val label = screen.evidence.labels.firstOrNull()?.take(120)
                    val message = buildString {
                        append("Trợ lý sắp thực hiện: ").append(action.description).append(".")
                        if (app.isNotBlank()) append("\nỨng dụng: ").append(app)
                        if (!label.isNullOrBlank()) append("\nThao tác: ").append(label)
                        val details = confirmationDetails(action, screen)
                        if (details.isNotBlank()) append("\nThông tin đang hiển thị: ").append(details)
                        append("\nBạn có xác nhận thực hiện không?")
                    }
                    val dialog = AlertDialog.Builder(service, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Xác nhận thao tác quan trọng")
                        .setMessage(message)
                        .setPositiveButton("Xác nhận") { _, _ ->
                            if (!request.cancelled.get()) request.approved.set(true)
                        }
                        .setNegativeButton("Hủy", null)
                        .setOnCancelListener { request.cancelled.set(true) }
                        .create()
                    request.dialog = dialog
                    dialog.setOnDismissListener {
                        request.visible = false
                        request.done.countDown()
                    }
                    val window = dialog.window ?: error("Missing confirmation window")
                    window.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                    dialog.setCanceledOnTouchOutside(true)
                    onShowing()
                    request.visible = true
                    dialog.show()
                } catch (_: Exception) {
                    request.cancelled.set(true)
                    request.visible = false
                    runCatching { request.dialog?.dismiss() }
                    request.done.countDown()
                }
            }
            if (!request.done.await(60, TimeUnit.SECONDS)) {
                cancel()
                request.done.await(1, TimeUnit.SECONDS)
                return false
            }
            return request.approved.get() && !request.cancelled.get() && valid()
        } finally {
            if (request.done.count > 0L) {
                request.cancelled.set(true)
                main.post { runCatching { request.dialog?.dismiss() } }
            }
            current.compareAndSet(request, null)
        }
    }

    private fun confirmationDetails(action: ImportantAction, screen: ActionScreen): String {
        if (action == ImportantAction.MESSAGE || action == ImportantAction.PUBLISH)
            return screen.drafts.joinToString("\n").take(350)
        val fields = when (action) {
            ImportantAction.PAYMENT -> listOf("so tien", "amount", "nguoi nhan", "recipient", "beneficiary",
                "tai khoan nhan", "tong thanh toan", "total amount")
            ImportantAction.ORDER -> listOf("dia chi giao hang", "shipping address", "tong don hang", "order total",
                "diem don", "pickup", "diem den", "destination", "gia cuoc", "fare")
            else -> return ""
        }
        val lines = screen.evidence.screen
        fun normalize(text: String) = LiveScreenTouchDispatcher.normalizeLabel(text)
        val details = ArrayList<String>()
        for ((index, line) in lines.withIndex()) {
            val normalized = normalize(line)
            val field = fields.firstOrNull { normalized == it || normalized.startsWith("$it ") } ?: continue
            val next = if (normalized == field) lines.getOrNull(index + 1)?.takeIf {
                val nextLabel = normalize(it)
                fields.none { name -> nextLabel == name || nextLabel.startsWith("$name ") } &&
                    !nextLabel.contains("mat khau") && !nextLabel.contains("password") && !nextLabel.contains("otp")
            } else null
            details.add(if (next.isNullOrBlank()) line else "$line: $next")
            if (details.size >= 4) break
        }
        return details.distinct().joinToString("\n").take(350)
    }

    fun cancel() {
        val request = current.get() ?: return
        request.cancelled.set(true)
        main.post {
            val dialog = request.dialog
            if (dialog != null && dialog.isShowing) dialog.dismiss()
            else request.done.countDown()
        }
    }

}
