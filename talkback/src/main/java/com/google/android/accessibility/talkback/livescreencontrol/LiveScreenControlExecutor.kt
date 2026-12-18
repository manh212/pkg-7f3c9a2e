package com.google.android.accessibility.talkback.livescreencontrol

import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.core.SessionLogger
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import com.google.android.accessibility.talkback.TalkBackService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class LiveScreenControlExecutor(
    private val logger: SessionLogger,
    private val allowed: () -> Boolean,
    private val version: () -> Long?,
) {
    private val gate = CommandGate()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var dialog: AlertDialog? = null
    private val busy = AtomicBoolean()
    private val now get() = SystemClock.elapsedRealtime()
    private fun safe() = !closed.get() && runCatching(allowed).getOrDefault(false)

    fun micSignal() {
        if (!closed.get() && !busy.get() && dialog == null) version()?.let { gate.onMic(now, it) }
    }

    fun speech(text: String) {
        if (text.isBlank()) return
        if (text.trim().trimEnd('.', '!', ',').lowercase() in setOf("dừng", "dừng lại", "hủy", "huỷ", "stop", "cancel")) {
            cancelPending("stop")
        } else if (dialog == null) gate.onTranscript(now)
    }

    private val closed = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MeridianLiveScreenControlExec").apply { isDaemon = true }
    }

    fun executeToolCallAsync(
        callId: String,
        name: String,
        args: JSONObject,
        onResult: (JSONObject) -> Unit,
    ) {
        if (closed.get() || !gate.register(callId)) return
        fun error(reason: String) = JSONObject().put("ok", false).put("message", reason)
        val ticket = generation.get()
        val serial = runCatching(version).getOrNull()
        val received = now
        if (serial == null || !safe()) return onResult(error("unavailable"))
        if (!gate.hasSignal(received, serial)) return onResult(error("repeat_direct_command"))
        if (!busy.compareAndSet(false, true)) return onResult(error("busy"))
        val task = Runnable {
            var deadline = received + 4500
            val valid = {
                ticket == generation.get() && now < deadline && safe() &&
                    runCatching(version).getOrNull() == serial && ticket == generation.get()
            }
            val response = try {
                var accepted = false
                while (valid() && now - received < 1500) {
                    if (gate.consume(now, serial)) { accepted = true; break }
                    Thread.sleep(25L)
                }
                if (!accepted || !valid()) error("repeat_direct_command") else {
                    val dispatcher = LiveScreenTouchDispatcher(logger, valid) { label ->
                        if (!valid()) false else {
                            deadline = now + 14000
                            confirm(label, valid)
                        }
                    }
                    executeNow(dispatcher, name, args)
                }
            } catch (_: InterruptedException) {
                error("cancelled")
            } catch (_: Exception) {
                error("action_failed")
            } finally {
                busy.set(false)
            }
            if (!closed.get()) {
                val result = if (ticket != generation.get()) error("cancelled") else response
                onResult(result)
            }
        }
        try { worker.execute(task) } catch (_: java.util.concurrent.RejectedExecutionException) {
            busy.set(false)
            if (!closed.get()) onResult(error("cancelled"))
        }
    }

    private fun confirm(label: String, valid: () -> Boolean): Boolean {
        val answer = AtomicBoolean()
        val expired = AtomicBoolean()
        val done = CountDownLatch(1)
        var prompt: AlertDialog? = null
        main.post {
            val service = TalkBackService.getInstance()
            if (!valid() || expired.get() || service == null) {
                done.countDown()
                return@post
            }
            runCatching {
                val question = AlertDialog.Builder(service, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Xác nhận thao tác")
                    .setMessage("Cho phép một lần thao tác “" + label.take(110) + "”?")
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton("Xác nhận") { _, _ -> if (!expired.get() && valid()) answer.set(true) }
                    .create()
                prompt = question
                question.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                question.setOnDismissListener {
                    if (dialog === question) dialog = null
                    done.countDown()
                }
                dialog = question
                question.show()
            }.onFailure { dialog = null; done.countDown() }
        }
        return try {
            done.await(12, TimeUnit.SECONDS) && answer.get() && valid()
        } finally {
            expired.set(true)
            main.post { prompt?.dismiss() }
        }
    }

    fun cancelPending(reason: String) {
        if (reason == "user_touch" && dialog?.isShowing == true) return
        gate.clear(now)
        val next = generation.incrementAndGet()
        val previous = dialog
        if (previous != null) main.post { previous.dismiss() }
        logger.log(2, TAG, "CANCEL_PENDING gen=$next reason=$reason")
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancelPending("close")
        worker.shutdownNow()
    }

    private fun executeNow(dispatcher: LiveScreenTouchDispatcher, name: String, args: JSONObject): JSONObject {
        val keys = setOf("x","y","x1","y1","x2","y2","cx","cy","start_distance","end_distance","finger_spacing")
        if (keys.any { args.has(it) && args.optNullableInt(it) == null } ||
            args.has("x") != args.has("y") ||
            (name == ScreenControlProtocol.TOOL_TAP && !args.has("x")) ||
            (name == ScreenControlProtocol.TOOL_TYPE_TEXT && args.opt("text") !is String)) {
            return JSONObject().put("ok", false).put("message", "invalid_arguments")
        }
        val outcome = when (name) {
            ScreenControlProtocol.TOOL_OPEN_APP -> dispatcher.openApp(args.optString("app_name"))
            ScreenControlProtocol.TOOL_TAP -> dispatcher.tapNormalized(
                xNorm = args.optNullableInt("x"),
                yNorm = args.optNullableInt("y"),
                label = args.optString("label").takeIf { it.isNotBlank() },
            )
            ScreenControlProtocol.TOOL_LONG_PRESS -> {
                val x = args.optNullableInt("x")
                val y = args.optNullableInt("y")
                if (x == null || y == null) {
                    LiveScreenTouchDispatcher.ActionResult(false, "Thiếu tọa độ (x, y)")
                } else {
                    dispatcher.longPressNormalized(x, y, args.optLong("duration_ms", 650L))
                }
            }
            ScreenControlProtocol.TOOL_SWIPE -> {
                val x1 = args.optNullableInt("x1")
                val y1 = args.optNullableInt("y1")
                val x2 = args.optNullableInt("x2")
                val y2 = args.optNullableInt("y2")
                if (x1 == null || y1 == null || x2 == null || y2 == null) {
                    LiveScreenTouchDispatcher.ActionResult(false, "Thiếu tọa độ (x1, y1, x2, y2)")
                } else {
                    dispatcher.swipeNormalized(x1, y1, x2, y2, args.optLong("duration_ms", 280L))
                }
            }
            ScreenControlProtocol.TOOL_TWO_FINGER_SWIPE -> {
                val x1 = args.optNullableInt("x1")
                val y1 = args.optNullableInt("y1")
                val x2 = args.optNullableInt("x2")
                val y2 = args.optNullableInt("y2")
                if (x1 == null || y1 == null || x2 == null || y2 == null) {
                    LiveScreenTouchDispatcher.ActionResult(false, "Thiếu tọa độ (x1, y1, x2, y2)")
                } else {
                    dispatcher.twoFingerSwipeNormalized(
                        x1, y1, x2, y2,
                        fingerSpacingNorm = args.optInt("finger_spacing", 120),
                        durationMs = args.optLong("duration_ms", 280L),
                    )
                }
            }
            ScreenControlProtocol.TOOL_PINCH_ZOOM -> {
                val cx = args.optNullableInt("cx")
                val cy = args.optNullableInt("cy")
                val startDist = args.optNullableInt("start_distance")
                val endDist = args.optNullableInt("end_distance")
                if (cx == null || cy == null || startDist == null || endDist == null) {
                    LiveScreenTouchDispatcher.ActionResult(false, "Thiếu tham số (cx, cy, start_distance, end_distance)")
                } else {
                    dispatcher.pinchZoomNormalized(
                        cx, cy, startDist, endDist,
                        durationMs = args.optLong("duration_ms", 320L),
                    )
                }
            }
            ScreenControlProtocol.TOOL_TYPE_TEXT -> dispatcher.typeText(
                text = args.optString("text"),
                xNorm = args.optNullableInt("x"),
                yNorm = args.optNullableInt("y"),
            )
            ScreenControlProtocol.TOOL_SYSTEM_ACTION -> dispatcher.performSystemAction(args.optString("action"))
            else -> LiveScreenTouchDispatcher.ActionResult(false, "Lệnh không hỗ trợ: $name")
        }

        return JSONObject()
            .put("ok", outcome.ok)
            .put("message", outcome.message)
    }

    private fun JSONObject.optNullableInt(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        val n = (opt(key) as? Number)?.toDouble() ?: return null
        return n.toInt().takeIf { it in 0..1000 && it.toDouble() == n }
    }

    companion object {
        private const val TAG = "LiveScreenControlExec"
    }
}
