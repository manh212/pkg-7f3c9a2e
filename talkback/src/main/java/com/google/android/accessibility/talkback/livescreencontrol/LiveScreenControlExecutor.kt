package com.google.android.accessibility.talkback.livescreencontrol

import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.video.SentScreenFrame
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference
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

    @Synchronized fun register(id: String): Long? {
        if (id.isBlank() || !seen.add(id)) return null
        if (seen.size > 512) seen.remove(seen.first())
        return generation.get()
    }

    fun current(ticket: Long) = ticket == generation.get()
    @Synchronized fun cancel() = generation.incrementAndGet()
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
        noChange = change in setOf("no_change_detected", "small_change", "nearby")
        stop = sensitive || change == "unknown" || change == "timeout" || (noChange && attempts >= 2)
        return !stop && !sensitive && attempts == 1 && noChange
    }
}

internal fun deliveryResult(
    before: SentScreenFrame,
    centers: List<Pair<Int, Int>>,
): JSONObject {
    val result = JSONObject()
        .put("delivery", "delivered")
        .put("goal_status", "unverified")
        .put("frame_before", before.number)
        .put("visual_change", "pending")
        .put("retry_allowed", centers.isNotEmpty())
        .put("message", "Check the live screen for the requested effect. Delivery alone is not success.")
    if (centers.isNotEmpty()) {
        result.put("nearby_centers", JSONArray().apply {
            for ((x, y) in centers) put(JSONArray().put(x).put(y))
        })
    }
    return result
}

internal class FrameReview(val before: SentScreenFrame, val completedAt: Long, val number: Long) {
    fun change(frame: SentScreenFrame): String? =
        if (frame.follows(before, completedAt)) frame.changeFrom(before) else null
}

internal class LiveScreenControlExecutor(
    private val blockedBy: () -> String?,
    private val version: () -> Long?,
    private val latestFrame: () -> SentScreenFrame?,
    private val announceTimeout: () -> Unit = {},
) {
    private val calls = ToolSequence()
    private val inputEpoch = AtomicLong()
    private val taps = TapReview()
    private var lastCompletedAt = -1L

    private val review = AtomicReference<FrameReview?>(null)
    private var lastEpoch = -1L
    private var suggested = emptyList<Pair<Int, Int>>()
    private var previousWindow: Int? = null
    private var lastTicket = -1L
    private var lastReview: FrameReview? = null

    fun observe(frame: SentScreenFrame) {
        val item = review.get() ?: return
        val change = item.change(frame) ?: return
        if (review.compareAndSet(item, null)) {
            LiveControlTrace.event("call=${item.number} review before=${item.before.number} after=${frame.number} " +
                "delayMs=${now - item.completedAt} change=$change")
        }
    }

    private fun reviewInBackground(item: FrameReview) {
        review.set(item)
        latestFrame()?.let(::observe)
        main.postDelayed({
            if (review.compareAndSet(item, null)) {
                LiveControlTrace.event("call=${item.number} review no_fresh_frame goal=unverified")
            }
        }, 2200L)
    }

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
            if (!closed.get()) onResult(result)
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
        if (dialog != null) {
            trace("rejected confirmation_pending")
            respond(error("confirmation_pending_wait_for_user"))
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
                    val correction = tap && x != null && y != null && ticket == lastTicket &&
                        epoch == lastEpoch && (x to y) in suggested
                    val screenChanged = correction && before != null && lastReview?.change(before) == "screen_changed"
                    val focusedInput = name == ScreenControlProtocol.TOOL_TYPE_TEXT && !args.has("x") && !args.has("y")
                    when {
                        before == null || before.display != serial -> error("no_current_frame")
                        received <= lastCompletedAt -> error("overlapping_action_wait_for_result")
                        correction && (screenChanged || previousWindow == null || received - lastCompletedAt > 4000L) ->
                            error("expired_correction_check_screen")
                        before.acquiredAt <= lastCompletedAt && epoch == lastEpoch &&
                            name != ScreenControlProtocol.TOOL_SYSTEM_ACTION && !focusedInput && !correction ->
                            error("stale_frame_wait_for_new_screen")
                        tap && x != null && y != null && !taps.canAttempt(epoch, x, y) ->
                            error("repeated_tap_stopped")
                        else -> {
                            trace("executing frame=${before.number} frameAgeMs=${now - before.acquiredAt}")
                            val valid = { issue() == null }
                            var sensitive = false
                            val dispatcher = LiveScreenTouchDispatcher(::trace, valid,
                                if (correction) previousWindow else null) { label ->
                                sensitive = true
                                if (!valid()) false else {
                                    trace("confirmation requested")
                                    confirm(label, valid, ::trace)
                                }
                            }
                            suggested = emptyList()
                            val outcome = executeNow(dispatcher, name, args, ::trace)
                            if (!outcome.ok) {
                                if (tap && x != null && y != null) taps.record(epoch, x, y, "unknown", sensitive)
                                error(outcome.message)
                            } else {
                                val completed = now
                                lastCompletedAt = completed
                                lastEpoch = epoch
                                lastTicket = ticket
                                previousWindow = dispatcher.window
                                val state = if (outcome.centers.isEmpty()) "pending" else "nearby"
                                if (tap && x != null && y != null && taps.record(epoch, x, y, state, sensitive)) {
                                    suggested = outcome.centers
                                }
                                trace("delivered review=background hints=${suggested.size}")
                                val observation = FrameReview(before, completed, number)
                                lastReview = observation
                                reviewInBackground(observation)
                                deliveryResult(before, suggested)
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
                    .setTitle("Cần bạn xác nhận trong 12 giây")
                    .setMessage("Cho phép thao tác “" + label.take(110) + "” một lần? Hết giờ sẽ tự hủy.")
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
            if (!completed) main.post {
                if (!closed.get() && valid()) {
                    announceTimeout()
                }
            }
            approved
        } finally {
            expired.set(true)
            main.post { prompt?.dismiss() }
        }
    }

    fun cancelPending(reason: String) {
        if (reason == "user_touch" && dialog?.isShowing == true) return
        val next = calls.cancel()
        review.set(null)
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
