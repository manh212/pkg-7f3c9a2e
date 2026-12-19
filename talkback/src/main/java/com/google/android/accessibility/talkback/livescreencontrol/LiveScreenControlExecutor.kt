package com.google.android.accessibility.talkback.livescreencontrol

import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.video.SentScreenFrame
import org.json.JSONObject
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.RejectedExecutionException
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

internal class ToolSequence {
    private val generation = AtomicLong()
    private val seen = LinkedHashSet<String>()
    private val pending = mutableSetOf<String>()

    @Synchronized fun register(id: String): Long? {
        if (id.isBlank() || !seen.add(id)) return null
        if (seen.size > 512) seen.remove(seen.first())
        pending.add(id)
        return generation.get()
    }

    fun current(ticket: Long) = ticket == generation.get()
    @Synchronized fun awaitingResult() = pending.isNotEmpty()
    @Synchronized fun finish(id: String) = pending.remove(id)
    @Synchronized fun cancel(): Long {
        pending.clear()
        return generation.incrementAndGet()
    }
}

internal class TapReview {
    private var input = -1L
    private var attempts = 0
    private var lastX = -1
    private var lastY = -1
    private var stop = false
    private var noChange = false

    fun canAttempt(epoch: Long, x: Int, y: Int): Boolean {
        if (epoch != input) return true
        if (x == lastX && y == lastY) return false
        if (stop || attempts >= 2) return !near(x, y) && !noChange
        return true
    }

    private fun near(x: Int, y: Int) =
        kotlin.math.abs(lastX - x) <= 45 && kotlin.math.abs(lastY - y) <= 45

    fun record(epoch: Long, x: Int, y: Int, change: String, sensitive: Boolean): Boolean {
        attempts = if (input == epoch && (noChange || near(x, y))) attempts + 1 else 1
        input = epoch
        lastX = x
        lastY = y
        noChange = change == "no_change_detected" || change == "small_change"
        stop = sensitive || change == "unknown" || change == "timeout" || (noChange && attempts >= 2)
        return !stop && !sensitive && attempts == 1 && noChange
    }
}

internal fun visualResult(
    before: SentScreenFrame,
    after: SentScreenFrame?,
    retry: Boolean,
    change: String = after?.changeFrom(before) ?: "timeout",
): JSONObject {
    return JSONObject()
        .put("delivery", "delivered")
        .put("goal_status", "unverified")
        .put("frame_before", before.number)
        .put("frame_after", after?.number ?: JSONObject.NULL)
        .put("visual_change", change)
        .put("retry_allowed", retry && after != null && (change == "no_change_detected" || change == "small_change"))
        .put("message", if (after == null) "No fresh image. Stop and report uncertainty."
            else "Inspect the new image for the requested effect. Pixel changes alone do not prove success.")
}

internal class LiveScreenControlExecutor(
    private val blockedBy: () -> String?,
    private val version: () -> Long?,
    private val latestFrame: () -> SentScreenFrame?,
) {
    private val calls = ToolSequence()
    private val inputEpoch = AtomicLong()
    private val taps = TapReview()
    private var lastCompletedAt = -1L

    fun awaitingResult() = calls.awaitingResult()

    fun onUserInput() {
        inputEpoch.incrementAndGet()
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var dialog: AlertDialog? = null
    private val now get() = SystemClock.elapsedRealtime()
    private val closed = AtomicBoolean(false)
    private val worker = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(32),
        java.util.concurrent.ThreadFactory { runnable ->
            Thread(runnable, "MeridianLiveScreenControlExec").apply { isDaemon = true }
        },
    )

    fun executeToolCallAsync(
        number: Long,
        callId: String,
        name: String,
        args: JSONObject,
        onResult: (JSONObject) -> Unit,
    ) {
        val received = now
        val epoch = inputEpoch.get()
        fun trace(step: String) = LiveControlTrace.event("call=$number +${now - received}ms $step")
        fun error(reason: String) = JSONObject().put("ok", false).put("goal_status", "unverified")
            .put("retry_allowed", false).put("message", reason)
        val ticket = calls.register(callId)
        if (ticket == null) {
            trace(if (callId.isBlank()) "ignored missing_id" else "ignored duplicate_id")
            return
        }
        fun respond(result: JSONObject) {
            try {
                if (!closed.get()) onResult(result)
            } finally {
                calls.finish(callId)
            }
        }
        if (name !in ScreenControlProtocol.names) {
            trace("rejected unsupported_tool")
            respond(error("unsupported_tool"))
            return
        }
        if (ScreenControlProtocol.isCancellation(name, args)) {
            cancelPending("model_cancel")
            trace("cancel_requested")
            respond(JSONObject().put("ok", true).put("message", "pending_actions_cancelled"))
            return
        }
        val serial = runCatching(version).getOrNull()
        fun issue(): String? = when {
            closed.get() -> "closed"
            !calls.current(ticket) -> "cancelled"
            serial == null -> "no_current_frame"
            else -> runCatching {
                blockedBy() ?: if (version() != serial) "display_changed" else null
            }.getOrElse { "state_unavailable" }
        }
        val initial = issue()
        if (initial != null) {
            trace("rejected reason=$initial")
            respond(error(initial))
            return
        }
        trace("queued display=$serial ahead=${worker.queue.size}")
        val task = Runnable {
            val result = try {
                val reason = issue()
                if (reason != null) {
                    trace("skipped reason=$reason")
                    error(reason)
                } else {
                    val before = latestFrame()
                    val tap = name == ScreenControlProtocol.TOOL_TAP
                    val x = args.optNullableInt("x")
                    val y = args.optNullableInt("y")
                    when {
                        before == null || before.display != serial -> error("no_current_frame")
                        received <= lastCompletedAt || (before.acquiredAt <= lastCompletedAt &&
                            name != ScreenControlProtocol.TOOL_SYSTEM_ACTION) ->
                            error("stale_frame_wait_for_new_screen")
                        tap && x != null && y != null && !taps.canAttempt(epoch, x, y) ->
                            error("repeated_tap_stopped")
                        else -> {
                            trace("executing frame=${before.number} frameAgeMs=${now - before.acquiredAt}")
                            val valid = { issue() == null }
                            var sensitive = false
                            val dispatcher = LiveScreenTouchDispatcher(::trace, valid) { label ->
                                sensitive = true
                                if (!valid()) false else {
                                    trace("confirmation requested")
                                    confirm(label, valid, ::trace)
                                }
                            }
                            val outcome = executeNow(dispatcher, name, args, ::trace)
                            if (!outcome.ok) {
                                if (tap && x != null && y != null) taps.record(epoch, x, y, "unknown", sensitive)
                                error(outcome.message)
                            } else {
                                val completed = now
                                lastCompletedAt = completed
                                trace("delivered awaiting_post_action_frame")
                                val after = awaitFreshFrame(before, completed, ticket)
                                val change = after?.changeFrom(before) ?: "timeout"
                                val retry = tap && x != null && y != null && taps.record(epoch, x, y, change, sensitive)
                                trace("review before=${before.number} after=${after?.number} " +
                                    "frameAgeMs=${after?.let { now - it.acquiredAt }} change=$change retry=$retry")
                                visualResult(before, after, retry, change)
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                trace("worker interrupted")
                error("cancelled")
            } catch (e: Exception) {
                trace("exception type=${e.javaClass.simpleName}")
                error("action_failed")
            }
            if (!result.has("delivery")) trace("action_failed reason=${result.optString("message")}")
            val reason = issue()
            val response = if (reason != null) error(reason) else result
            trace("result delivery=${response.optString("delivery", "unconfirmed")} goal=unverified " +
                "state=${reason ?: if (response.has("delivery")) "review" else "failed"}")
            respond(response)
        }
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {
            trace("rejected queue_full_or_closed")
            respond(error("queue_full"))
        }
    }

    private fun awaitFreshFrame(before: SentScreenFrame, completed: Long, ticket: Long): SentScreenFrame? {
        val deadline = completed + 2200L
        while (!closed.get() && calls.current(ticket) && now < deadline) {
            val frame = latestFrame()
            if (frame != null && frame.follows(before, completed)) return frame
            Thread.sleep(20)
        }
        return null
    }

    private fun confirm(label: String, valid: () -> Boolean, trace: (String) -> Unit): Boolean {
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
            val completed = done.await(12, TimeUnit.SECONDS)
            val approved = completed && answer.get() && valid()
            trace(when {
                !completed -> "confirmation timeout"
                approved -> "confirmation approved"
                else -> "confirmation refused_or_cancelled"
            })
            approved
        } finally {
            expired.set(true)
            main.post { prompt?.dismiss() }
        }
    }

    fun cancelPending(reason: String) {
        if (reason == "user_touch" && dialog?.isShowing == true) return
        val next = calls.cancel()
        val previous = dialog
        if (previous != null) main.post { previous.dismiss() }
        val cause = when (reason) {
            "user_touch", "volume_key", "password", "stop", "display_changed",
            "disconnect", "interrupted", "close", "model_cancel" -> reason
            else -> "other"
        }
        LiveControlTrace.event("cancel generation=$next reason=$cause queued=${worker.queue.size}")
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancelPending("close")
        val discarded = worker.shutdownNow().size
        LiveControlTrace.event("executor_closed discarded=$discarded")
    }

    private fun executeNow(
        dispatcher: LiveScreenTouchDispatcher,
        name: String,
        args: JSONObject,
        trace: (String) -> Unit,
    ): LiveScreenTouchDispatcher.ActionResult {
        val keys = setOf("x","y","x1","y1","x2","y2","cx","cy","start_distance","end_distance","finger_spacing")
        if (keys.any { args.has(it) && args.optNullableInt(it) == null } ||
            args.has("x") != args.has("y") ||
            (name == ScreenControlProtocol.TOOL_TAP && !args.has("x")) ||
            (name == ScreenControlProtocol.TOOL_SYSTEM_ACTION && args.opt("action") !is String) ||
            (name == ScreenControlProtocol.TOOL_TYPE_TEXT && args.opt("text") !is String)) {
            trace("rejected invalid_arguments")
            return LiveScreenTouchDispatcher.ActionResult(false, "invalid_arguments")
        }
        return when (name) {
            ScreenControlProtocol.TOOL_TAP -> dispatcher.tapNormalized(
                xNorm = args.optNullableInt("x"),
                yNorm = args.optNullableInt("y"),
                label = args.optString("label").takeIf { it.isNotBlank() },
            )
            ScreenControlProtocol.TOOL_LONG_PRESS -> {
                val x = args.optNullableInt("x")
                val y = args.optNullableInt("y")
                if (x == null || y == null) {
                    LiveScreenTouchDispatcher.ActionResult(false, "Missing coordinates")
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
                    LiveScreenTouchDispatcher.ActionResult(false, "Missing swipe coordinates")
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
                    LiveScreenTouchDispatcher.ActionResult(false, "Missing swipe coordinates")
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
                    LiveScreenTouchDispatcher.ActionResult(false, "Missing pinch coordinates or distances")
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
            else -> {
                trace("rejected unsupported_tool")
                LiveScreenTouchDispatcher.ActionResult(false, "unsupported_tool")
            }
        }

    }

    private fun JSONObject.optNullableInt(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        val n = (opt(key) as? Number)?.toDouble() ?: return null
        return n.toInt().takeIf { it in 0..1000 && it.toDouble() == n }
    }
}
