package com.google.android.accessibility.talkback.livescreencontrol

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.video.MissedTapMarker
import com.oai.geminilivetranslate.video.SentScreenFrame
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

internal class ToolSequence {
    private val generation = AtomicLong()
    private val lastIsolation = AtomicLong(-1)
    private val seen = LinkedHashSet<String>()

    @Synchronized fun register(id: String): Long? {
        if (id.isBlank() || !seen.add(id)) return null
        if (seen.size > 512) seen.remove(seen.first())
        return generation.get()
    }

    fun current(ticket: Long) = ticket == generation.get()
    @Synchronized fun isolate(ticket: Long): Long? {
        if (!current(ticket)) return null
        return generation.incrementAndGet().also(lastIsolation::set)
    }

    fun superseded(ticket: Long): Boolean = ticket < lastIsolation.get()

    @Synchronized fun cancel() = generation.incrementAndGet()
}

internal fun deliveryResult(
    before: SentScreenFrame?,
    centers: List<Pair<Int, Int>>,
): JSONObject = deliveryResult(
    before = before,
    after = null,
    visualChange = "unknown",
    centers = centers,
    nearbyTargets = emptyList(),
    tappedElement = null,
    tappedCoords = null,
    repeatMissCount = 0,
    screenBlank = false,
)

internal fun deliveryResult(
    before: SentScreenFrame?,
    after: SentScreenFrame?,
    visualChange: String,
    centers: List<Pair<Int, Int>>,
    nearbyTargets: List<NearbyTarget>,
    tappedElement: String?,
    tappedCoords: Pair<Int, Int>?,
    repeatMissCount: Int,
    screenBlank: Boolean,
): JSONObject {
    val noChange = visualChange == "no_change_detected" || visualChange == "no_fresh_frame"
    val changed = visualChange == "screen_changed" || visualChange == "small_change"
    val coordsText = tappedCoords?.let { "(${it.first},${it.second})" } ?: "that spot"

    val message = when {
        screenBlank ->
            "Action delivered, but the newest screen frame is solid black (likely Android FLAG_SECURE screen-capture protection). " +
                "Tell the user this app screen is protected and cannot be seen; do NOT say it is loading."
        noChange && repeatMissCount >= 2 ->
            "WARNING: Tapping near $coordsText produced NO screen change $repeatMissCount times in a row. " +
                "That coordinate is NOT hitting the target. Look at the red MISS marker on the newest frame, " +
                "re-measure the target on the 4-edge grid (especially Y), and tap a clearly different coordinate, " +
                "or tell the user the tap had no effect. Do NOT say it is loading or succeeded."
        noChange && tappedCoords == null ->
            "Action delivered, but NO screen change was detected. " +
                "Tell the user nothing happened or try a different visible control. Do NOT say it is loading or succeeded."
        noChange ->
            "Touch delivered at $coordsText, but NO screen change was detected. " +
                "You likely missed the interactive target or tapped an inactive area. " +
                "Inspect the red MISS marker and grid on the newest frame and retry with adjusted coordinates, " +
                "or tell the user nothing happened. Do NOT say it is loading or succeeded."
        changed && !tappedElement.isNullOrBlank() ->
            "Action delivered on '$tappedElement' and the screen updated. Inspect the newest frame for the new state."
        changed ->
            "Action delivered and the screen updated. Inspect the newest frame for the new state."
        else ->
            "Action delivered. Inspect the newest screen frame for the updated state."
    }

    val result = JSONObject()
        .put("ok", true)
        .put("delivery", "delivered")
        .put("retry_allowed", true)
        .put("message", message)

    if (visualChange != "unknown") {
        result.put("visual_change", visualChange)
        result.put("screen_changed", changed)
    }
    if (before != null) {
        result.put("frame_before", before.number)
    }
    if (after != null) {
        result.put("frame_after", after.number)
    }
    if (!tappedElement.isNullOrBlank()) {
        result.put("tapped_element", tappedElement)
    }
    if (screenBlank) {
        result.put("screen_blank_or_protected", true)
    }
    if (noChange && repeatMissCount >= 2 && tappedCoords != null) {
        result.put("repeat_miss_count", repeatMissCount)
        result.put("avoid_point", JSONArray().put(tappedCoords.first).put(tappedCoords.second))
    }
    if (centers.isNotEmpty()) {
        result.put("nearby_centers", JSONArray().apply {
            for ((x, y) in centers) put(JSONArray().put(x).put(y))
        })
    }
    if (nearbyTargets.isNotEmpty()) {
        result.put("nearby_targets", JSONArray().apply {
            for (target in nearbyTargets) {
                val obj = JSONObject().put("x", target.x).put("y", target.y)
                if (!target.label.isNullOrBlank()) obj.put("label", target.label)
                put(obj)
            }
        })
    }
    return result
}

internal class FrameReview(val before: SentScreenFrame, val completedAt: Long, val number: Long) {
    private val changedLatch = CountDownLatch(1)
    private val firstLatch = CountDownLatch(1)
    @Volatile var latestAfter: SentScreenFrame? = null
        private set
    @Volatile var latestChange: String? = null
        private set

    fun change(frame: SentScreenFrame): String? =
        if (frame.follows(before, completedAt)) frame.changeFrom(before) else null

    fun record(frame: SentScreenFrame): String? {
        val result = change(frame) ?: return null
        latestAfter = frame
        latestChange = result
        firstLatch.countDown()
        if (result == "screen_changed" || result == "small_change") {
            changedLatch.countDown()
        }
        return result
    }

    fun cancel() {
        firstLatch.countDown()
        changedLatch.countDown()
    }

    fun awaitFirst(timeoutMs: Long): Boolean =
        firstLatch.await(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)

    fun awaitChange(timeoutMs: Long): Boolean =
        changedLatch.await(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
}

internal class LiveScreenControlExecutor(
    private val blockedBy: () -> String?,
    private val version: () -> Long?,
    private val latestFrame: () -> SentScreenFrame?,
    private val requestFrame: (Boolean) -> Unit = {},
    private val onActionCompleted: () -> Unit = {},
    private val onConfirmationShowing: () -> Unit = {},
    private val ocrTargetsProvider: (Int, Int, Long) -> List<NearbyTarget> = { _, _, _ -> emptyList() },
) {
    private data class MissedPoint(val x: Int, val y: Int, val display: Long)

    private val calls = ToolSequence()
    private val confirmation = ImportantActionConfirmation()

    fun awaitingConfirmation(): Boolean = confirmation.waiting()
    private val review = AtomicReference<FrameReview?>(null)
    private val active = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val now get() = SystemClock.elapsedRealtime()
    private val closed = AtomicBoolean(false)
    private val recentMisses = ArrayList<MissedPoint>()
    @Volatile private var missedMarker: MissedTapMarker? = null
    private val worker = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(32),
        java.util.concurrent.ThreadFactory { runnable ->
            Thread(runnable, "MeridianLiveScreenControlExec").apply { isDaemon = true }
        },
    )

    fun currentMissedTap(): MissedTapMarker? {
        val marker = missedMarker ?: return null
        if (now - marker.createdAt > MISS_MARKER_TTL_MS) {
            missedMarker = null
            return null
        }
        return marker
    }

    private fun clearMissHistory() {
        synchronized(recentMisses) { recentMisses.clear() }
        missedMarker = null
    }

    private fun recordMiss(x: Int, y: Int, display: Long): Int {
        val count = synchronized(recentMisses) {
            recentMisses.removeAll { it.display != display }
            if (recentMisses.size >= 12) recentMisses.removeAt(0)
            recentMisses.add(MissedPoint(x, y, display))
            recentMisses.count { abs(it.x - x) <= REPEAT_MISS_RADIUS && abs(it.y - y) <= REPEAT_MISS_RADIUS }
        }
        missedMarker = MissedTapMarker(x, y, now)
        return count
    }

    fun observe(frame: SentScreenFrame) {
        val item = review.get() ?: return
        item.record(frame)
    }

    private fun awaitPostActionReview(
        before: SentScreenFrame?,
        completedAt: Long,
        number: Long,
        valid: () -> Boolean,
    ): Pair<SentScreenFrame?, String> {
        if (before == null) return null to "unknown"
        val item = FrameReview(before, completedAt, number)
        review.set(item)
        try {
            latestFrame()?.let { item.record(it) }
            if (item.latestChange == null) {
                main.postDelayed({ if (review.get() === item) requestFrame(false) }, FIRST_CAPTURE_DELAY_MS)
                main.postDelayed({ if (review.get() === item) requestFrame(false) }, SECOND_CAPTURE_DELAY_MS)
            }
            if (item.latestChange != "screen_changed" && item.latestChange != "small_change" && valid()) {
                item.awaitFirst(REVIEW_FIRST_WAIT_MS)
                val firstChange = item.latestChange
                if ((firstChange == null || firstChange == "no_change_detected") && valid()) {
                    val elapsed = now - completedAt
                    val remaining = (REVIEW_SETTLE_WAIT_MS - elapsed).coerceAtLeast(0L)
                    if (remaining > 0L) {
                        item.awaitChange(remaining)
                    }
                }
            }
            val after = item.latestAfter
            val change = item.latestChange ?: "no_fresh_frame"
            val delayMs = now - completedAt
            val blank = after?.isMostlyBlack() ?: before.isMostlyBlack()
            LiveControlTrace.event(
                "call=$number review before=${before.number} after=${after?.number ?: -1} " +
                    "delayMs=$delayMs change=$change blank=$blank",
            )
            return after to change
        } finally {
            review.compareAndSet(item, null)
        }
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
            .put("retry_allowed", !reason.startsWith("confirmation_") && reason != "cancelled")
            .put("message", reason)
        val registered = calls.register(callId)
        if (registered == null) {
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
        if (confirmation.waiting()) {
            respond(error("confirmation_pending"))
            return
        }
        val ticket = AtomicLong(registered)
        val serial = runCatching(version).getOrNull()
        fun issue(): String? = when {
            closed.get() -> "closed"
            !calls.current(ticket.get()) -> if (calls.superseded(ticket.get())) "confirmation_superseded" else "cancelled"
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
                        val intent = ImportantAction.fromKey(args.optString("final_action"))
                        val dispatcher = LiveScreenTouchDispatcher(::trace, valid, intent) { service, action, screen ->
                            trace("confirmation requested category=${action.key}")
                            val accepted = confirmation.ask(service, action, screen, valid, isolate = {
                                val next = calls.isolate(ticket.get())
                                if (next != null) ticket.set(next)
                                next != null
                            }, onShowing = onConfirmationShowing)
                            trace("confirmation accepted=$accepted")
                            accepted
                        }
                        val outcome = executeNow(dispatcher, name, args, ::trace)
                        if (!outcome.ok || dispatcher.confirmationFailure != null) {
                            requestFrame(false)
                            error(dispatcher.confirmationFailure ?: if (dispatcher.confirmationApproved)
                                "confirmation_delivery_unverified" else outcome.message)
                        } else {
                            val completed = now
                            trace("delivered hints=${outcome.centers.size} targets=${outcome.nearbyTargets.size}")
                            onActionCompleted()
                            val (after, rawVisualChange) = awaitPostActionReview(before, completed, number, valid)
                            val isTapAction = name == ScreenControlProtocol.TOOL_TAP ||
                                name == ScreenControlProtocol.TOOL_LONG_PRESS
                            val visualChange = if (
                                isTapAction &&
                                rawVisualChange == "small_change" &&
                                after != null &&
                                before != null &&
                                (outcome.tappedElement == null || outcome.tappedElement.equals("Game view", ignoreCase = true))
                            ) {
                                val bodyChanged = after.changedPixels(before, ignoreTopRows = 3)
                                if (bodyChanged in 0 until MIN_TAP_BODY_CHANGE_PIXELS) {
                                    trace("review downgraded small_change->no_change_detected bodyChanged=$bodyChanged")
                                    "no_change_detected"
                                } else {
                                    rawVisualChange
                                }
                            } else {
                                rawVisualChange
                            }
                            val tappedCoords = if (isTapAction) {
                                val tx = args.optNullableInt("x")
                                val ty = args.optNullableInt("y")
                                if (tx != null && ty != null) tx to ty else null
                            } else null
                            val noChange = visualChange == "no_change_detected" || visualChange == "no_fresh_frame"
                            val screenBlank = (after ?: before)?.isMostlyBlack() == true
                            val repeatMissCount = if (isTapAction && noChange && !dispatcher.confirmationApproved && tappedCoords != null && before != null) {
                                val count = recordMiss(tappedCoords.first, tappedCoords.second, before.display)
                                // Push a frame with the red MISS marker so Gemini sees exactly where it landed.
                                requestFrame(true)
                                count
                            } else {
                                if (!noChange) clearMissHistory()
                                0
                            }
                            val effectiveNearbyTargets =
                                if (isTapAction && outcome.nearbyTargets.isEmpty() && tappedCoords != null && before != null) {
                                    if (dispatcher.confirmationApproved) emptyList()
                                    else ocrTargetsProvider(tappedCoords.first, tappedCoords.second, before.display)
                                } else {
                                    outcome.nearbyTargets
                                }
                            deliveryResult(
                                before = before,
                                after = after,
                                visualChange = visualChange,
                                centers = outcome.centers,
                                nearbyTargets = effectiveNearbyTargets,
                                tappedElement = outcome.tappedElement,
                                tappedCoords = tappedCoords,
                                repeatMissCount = repeatMissCount,
                                screenBlank = screenBlank,
                            ).apply {
                                if (dispatcher.confirmationApproved) {
                                    put("confirmation", "approved")
                                    put("retry_allowed", false)
                                    put("message", "The user approved this one action and it was delivered. " +
                                        "Inspect the latest screen; never automatically retry this important action.")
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
        if (reason == "user_touch" && confirmation.visible()) return
        confirmation.cancel()
        val currentReview = review.getAndSet(null)
        currentReview?.cancel()
        val hadWork = active.get() || worker.queue.isNotEmpty() || currentReview != null
        val next = calls.cancel()
        if (reason == "display_changed") clearMissHistory()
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
        clearMissHistory()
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
                submit = args.optBoolean("submit", false),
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

    companion object {
        private const val FIRST_CAPTURE_DELAY_MS = 110L
        private const val SECOND_CAPTURE_DELAY_MS = 260L
        private const val REVIEW_FIRST_WAIT_MS = 400L
        private const val REVIEW_SETTLE_WAIT_MS = 450L
        private const val REPEAT_MISS_RADIUS = 45
        private const val MISS_MARKER_TTL_MS = 6_000L
        private const val MIN_TAP_BODY_CHANGE_PIXELS = 10
    }
}
