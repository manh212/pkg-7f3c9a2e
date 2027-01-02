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
    private const val MAX_LINES = 2500
    private val lines = ArrayDeque<String>()
    private val connectionFailures = ArrayDeque<String>()
    private val sequence = AtomicLong()
    private val clock by lazy { SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT) }
    private val secretPattern = Regex(
        """(?i)(mật khẩu|mat khau|password|passcode|mã otp|ma otp|\botp\b|mã xác thực|ma xac thuc|mã bảo mật|ma bao mat)\s*(?:là|la|:|=)?\s*([^\s,;]{3,32})"""
    )

    internal fun redactSensitive(raw: String, isPasswordContext: Boolean = false): String {
        if (isPasswordContext) return "[REDACTED_PASSWORD]"
        val normalized = raw.replace('\r', ' ').replace('\n', ' ').trim()
        if (normalized.isEmpty()) return ""
        return secretPattern.replace(normalized) { match ->
            "${match.groupValues[1]} [REDACTED]"
        }
    }

    internal fun received(name: String, args: JSONObject? = null, isPasswordContext: Boolean = false): Long {
        val number = sequence.incrementAndGet()
        val tool = if (name in ScreenControlProtocol.names) name else "unknown"
        val argsText = if (args == null) "" else {
            val safeArgs = JSONObject(args.toString())
            if (safeArgs.has("text")) {
                safeArgs.put("text", redactSensitive(safeArgs.optString("text"), isPasswordContext))
            }
            " args=$safeArgs"
        }
        event("call=$number received tool=$tool$argsText")
        return number
    }

    @Synchronized internal fun event(detail: String) {
        if (!LogUtils.isEnabled()) return
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast("${clock.format(Date())} $detail")
        LogUtils.i("LiveScreenControl", "%s", detail)
    }

    @Synchronized internal fun connectionFailure(failure: LiveFailure, code: Int, accepted: Boolean, candidate: Int) {
        val detail = "live failure=$failure code=$code accepted=$accepted candidate=$candidate"
        if (connectionFailures.size >= 32) connectionFailures.removeFirst()
        connectionFailures.addLast("${clock.format(Date())} $detail")
        if (LogUtils.isEnabled()) LogUtils.i("LiveScreenControl", "%s", detail)
    }

    @Synchronized internal fun snapshot(): String = buildString {
        if (connectionFailures.isNotEmpty()) {
            append(connectionFailures.joinToString("\n", "\n== Live connection failures ==\n", "\n"))
        }
        if (LogUtils.isEnabled() && lines.isNotEmpty()) {
            append(lines.joinToString("\n", "\n== Live screen control ==\n", "\n"))
        }
    }

    @JvmStatic @Synchronized fun clear() {
        lines.clear()
        connectionFailures.clear()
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
    private val userTranscript = StringBuilder()
    private val modelTranscript = StringBuilder()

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

    @Synchronized fun userSpeech(text: String = "", isPasswordContext: Boolean = false) {
        if (++userFragments == 1) LiveControlTrace.event("user transcript_received")
        if (text.isNotBlank()) {
            userTranscript.append(text)
            if (isPasswordContext) {
                flushUser(isPasswordContext = true)
            }
        }
    }

    @Synchronized fun modelText(text: String = "") {
        flushUser(isPasswordContext = false)
        if (++modelFragments == 1) LiveControlTrace.event("model transcript_received")
        if (text.isNotBlank()) {
            modelTranscript.append(text)
        }
    }

    @Synchronized fun output() {
        flushUser(isPasswordContext = false)
        if (++audioOut == 1) LiveControlTrace.event("model audio_received")
    }

    @Synchronized fun tool() {
        flushUser(isPasswordContext = false)
        flushModel()
        tools++
    }

    @Synchronized fun flushTranscripts(isPasswordContext: Boolean = false) {
        flushUser(isPasswordContext)
        flushModel()
    }

    private fun flushUser(isPasswordContext: Boolean) {
        if (userTranscript.isEmpty()) return
        val spoken = LiveControlTrace.redactSensitive(userTranscript.toString(), isPasswordContext)
        userTranscript.setLength(0)
        if (spoken.isNotEmpty()) LiveControlTrace.event("user_said: $spoken")
    }

    private fun flushModel() {
        if (modelTranscript.isEmpty()) return
        val spoken = LiveControlTrace.redactSensitive(modelTranscript.toString(), isPasswordContext = false)
        modelTranscript.setLength(0)
        if (spoken.isNotEmpty()) LiveControlTrace.event("model_said: $spoken")
    }

    @Synchronized fun summary(reason: String) {
        flushTranscripts()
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
