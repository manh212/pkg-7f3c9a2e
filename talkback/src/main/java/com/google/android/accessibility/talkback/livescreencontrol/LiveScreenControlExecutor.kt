package com.google.android.accessibility.talkback.livescreencontrol

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.video.SentScreenFrame
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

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

internal fun deliveryResult(
    before: SentScreenFrame?,
    centers: List<Pair<Int, Int>>,
): JSONObject {
    val result = JSONObject()
        .put("ok", true)
        .put("delivery", "delivered")
        .put("retry_allowed", true)
        .put("message", "Action delivered. Inspect the newest screen frame for the updated state.")
    if (before != null) {
        result.put("frame_before", before.number)
    }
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
    private val onActionCompleted: () -> Unit = {},
) {
    private val calls = ToolSequence()
    private val review = AtomicReference<FrameReview?>(null)
    private val active = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val now get() = SystemClock.elapsedRealtime()
    private val closed = AtomicBoolean(false)
    private val worker = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(32),
        java.util.concurrent.ThreadFactory { runnable ->
            Thread(runnable, "MeridianLiveScreenControlExec").apply { isDaemon = true }
        },
    )

    fun observe(frame: SentScreenFrame) {
        val item = review.get() ?: return
        val change = item.change(frame) ?: return
        if (review.compareAndSet(item, null)) {
            LiveControlTrace.event(
                "call=${item.number} review before=${item.before.number} after=${frame.number} " +
                    "delayMs=${now - item.completedAt} change=$change",
            )
        }
    }

    private fun reviewInBackground(item: FrameReview) {
        review.set(item)
        latestFrame()?.let(::observe)
        main.postDelayed({
            if (review.compareAndSet(item, null)) {
                LiveControlTrace.event("call=${item.number} review no_fresh_frame")
            }
        }, 1800L)
    }

    fun executeToolCallAsync(
        number: Long,
        callId: String,
        name: String,
        args: JSONObject,
        onResult: (JSONObject) -> Unit,
    ) {
        val received = now
        fun trace(step: String) = LiveControlTrace.event("call=$number +${now - received}ms $step")
        fun error(reason: String) = JSONObject()
            .put("ok", false)
            .put("retry_allowed", true)
            .put("message", reason)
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
        val serial = runCatching(version).getOrNull()
        fun issue(): String? = when {
            closed.get() -> "closed"
            !calls.current(ticket) -> "cancelled"
            else -> runCatching {
                val blocked = blockedBy()
                if (blocked != null) blocked
                else if (serial != null && version() != null && version() != serial) "display_changed"
                else null
            }.getOrElse { "state_unavailable" }
        }
        val initial = issue()
        if (initial != null) {
            trace("rejected reason=$initial")
            respond(error(initial))
            return
        }
        trace("queued display=${serial ?: -1} ahead=${worker.queue.size}")
        val task = Runnable {
            active.set(true)
            try {
                val result = try {
                    val reason = issue()
                    if (reason != null) {
                        trace("skipped reason=$reason")
                        error(reason)
                    } else {
                        val before = latestFrame()
                        val frameInfo = if (before != null) {
                            "frame=${before.number} frameAgeMs=${now - before.acquiredAt}"
                        } else {
                            "frame=none"
                        }
                        trace("executing $frameInfo")
                        val valid = { issue() == null }
                        val dispatcher = LiveScreenTouchDispatcher(::trace, valid)
                        val outcome = executeNow(dispatcher, name, args, ::trace)
                        if (!outcome.ok) {
                            error(outcome.message)
                        } else {
                            val completed = now
                            trace("delivered hints=${outcome.centers.size}")
                            if (before != null) {
                                reviewInBackground(FrameReview(before, completed, number))
                            }
                            onActionCompleted()
                            deliveryResult(before, outcome.centers)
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
                trace(
                    "result delivery=${response.optString("delivery", "unconfirmed")} " +
                        "state=${reason ?: if (response.has("delivery")) "ok" else "failed"}",
                )
                respond(response)
            } finally {
                active.set(false)
            }
        }
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {
            trace("rejected queue_full_or_closed")
            respond(error("queue_full"))
        }
    }

    fun cancelPending(reason: String) {
        val hadWork = active.get() || worker.queue.isNotEmpty() || review.get() != null
        val next = calls.cancel()
        review.set(null)
        val cause = when (reason) {
            "user_touch", "volume_key", "password", "stop", "display_changed",
            "disconnect", "interrupted", "close", "model_cancel" -> reason
            else -> "other"
        }
        if (cause != "user_touch" || hadWork) {
            LiveControlTrace.event("cancel generation=$next reason=$cause queued=${worker.queue.size}")
        }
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
        val keys = setOf("x", "y", "x1", "y1", "x2", "y2", "cx", "cy", "start_distance", "end_distance", "finger_spacing")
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
                    dispatcher.swipeNormalized(x1, y1, x2, y2, args.optLong("duration_ms", 260L))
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
                        durationMs = args.optLong("duration_ms", 260L),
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
                        durationMs = args.optLong("duration_ms", 280L),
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
