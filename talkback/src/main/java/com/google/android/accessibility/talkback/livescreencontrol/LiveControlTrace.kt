package com.google.android.accessibility.talkback.livescreencontrol

import com.google.android.libraries.accessibility.utils.log.LogUtils
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

object LiveControlTrace {
    private val lines = ArrayDeque<String>()
    private val sequence = AtomicLong()
    private val clock by lazy { SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT) }
    internal fun received(name: String): Long {
        val number = sequence.incrementAndGet()
        event("call=$number received tool=${if (name in ScreenControlProtocol.names) name else "unknown"}")
        return number
    }

    @Synchronized internal fun event(detail: String) {
        if (!LogUtils.isEnabled()) return
        if (lines.size >= 640) lines.removeFirst()
        lines.addLast("${clock.format(Date())} $detail")
        LogUtils.i("LiveScreenControl", "%s", detail)
    }

    @Synchronized internal fun snapshot(): String {
        if (!LogUtils.isEnabled() || lines.isEmpty()) return ""
        return lines.joinToString("\n", "\n== Live screen control ==\n", "\n")
    }

    @JvmStatic @Synchronized fun clear() {
        lines.clear()
    }
}

internal class ServerEventTrace(
    private val enabled: () -> Boolean = { LogUtils.isEnabled() },
    private val emit: (String) -> Unit = LiveControlTrace::event,
) {
    private val counts = linkedMapOf<String, Long>()
    private val identifier = Regex("[a-z][a-zA-Z0-9_.-]{0,95}")
    private var finished = false

    @Synchronized fun bidi(event: JSONObject) {
        if (!active()) return
        if (event.length() == 0) record(null)
        for (key in event.keys()) record(key)
    }

    private fun active(): Boolean {
        if (finished) return false
        if (enabled()) return true
        counts.clear()
        return false
    }

    private fun record(raw: String?) {
        val name = when {
            raw.isNullOrEmpty() -> "<missing>"
            !identifier.matches(raw) -> "<invalid>"
            raw !in counts && counts.size >= 128 -> "<overflow>"
            else -> raw
        }
        val count = (counts[name] ?: 0L) + 1
        counts[name] = count
        if (count == 1L) emit("bidi event=$name count=$count")
    }

    @Synchronized fun finish() {
        if (!active()) return
        finished = true
        if ("toolCall" !in counts) emit("bidi total event=toolCall count=0")
        counts.forEach { (name, count) -> emit("bidi total event=$name count=$count") }
        counts.clear()
    }
}

internal class LiveSessionStats {
    private var frames = 0
    private var audioIn = 0
    private var audioOut = 0
    private var userFragments = 0
    private var modelFragments = 0
    private var tools = 0
    private var lastAudioStatus = ""
    private var lastFrameStatus = ""

    @Synchronized fun frame(status: String) {
        if (status == "SENT") frames++
        if (status != lastFrameStatus || (status == "SENT" && frames % 15 == 0)) {
            LiveControlTrace.event("screen status=$status sent=$frames")
        }
        lastFrameStatus = status
    }

    @Synchronized fun input(status: String) {
        if (status == "SENT") audioIn++
        if (status != lastAudioStatus) LiveControlTrace.event("audio_input status=$status")
        lastAudioStatus = status
    }

    @Synchronized fun userSpeech() {
        if (++userFragments == 1) LiveControlTrace.event("user transcript_received")
    }

    @Synchronized fun modelText() {
        if (++modelFragments == 1) LiveControlTrace.event("model transcript_received")
    }

    @Synchronized fun output() {
        if (++audioOut == 1) LiveControlTrace.event("model audio_received")
    }

    @Synchronized fun tool() {
        tools++
    }

    @Synchronized fun summary(reason: String) {
        if (reason == "response_end" && audioOut + modelFragments + userFragments + tools == 0) return
        LiveControlTrace.event(
            "$reason tools=$tools userFragments=$userFragments modelFragments=$modelFragments " +
                "outputChunks=$audioOut sessionInputChunks=$audioIn sessionFrames=$frames"
        )
        userFragments = 0
        modelFragments = 0
        audioOut = 0
        tools = 0
    }
}
