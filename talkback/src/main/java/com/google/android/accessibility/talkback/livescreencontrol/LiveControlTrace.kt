package com.google.android.accessibility.talkback.livescreencontrol

import com.google.android.libraries.accessibility.utils.log.LogUtils
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

object LiveControlTrace {
    private val lines = ArrayDeque<String>()
    private val sequence = AtomicLong()
    private val clock by lazy { SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT) }
    private val tools = setOf(
        ScreenControlProtocol.TOOL_TAP, ScreenControlProtocol.TOOL_SWIPE,
        ScreenControlProtocol.TOOL_LONG_PRESS, ScreenControlProtocol.TOOL_TWO_FINGER_SWIPE,
        ScreenControlProtocol.TOOL_PINCH_ZOOM, ScreenControlProtocol.TOOL_OPEN_APP,
        ScreenControlProtocol.TOOL_TYPE_TEXT, ScreenControlProtocol.TOOL_SYSTEM_ACTION,
    )

    internal fun received(name: String): Long {
        val number = sequence.incrementAndGet()
        event("call=$number received tool=${if (name in tools) name else "unknown"}")
        return number
    }

    @Synchronized internal fun event(detail: String) {
        if (!LogUtils.isEnabled()) return
        if (lines.size >= 320) lines.removeFirst()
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
