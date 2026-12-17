package vn.nghetruyen.app.audio.localtts

internal data class SynthesisCpuResult(val milliseconds: Double, val averagePercent: Double?, val peakPercent: Double?, val samples: Int)

internal class SynthesisCpuCounter(private val processors: Int) {
    private var startNs: Long? = null
    private var startCpu = 0L
    private var previousNs = 0L
    private var previousCpu = 0L
    private var elapsedNs = 0L
    private var cpuMs = 0L
    private var peak = 0.0
    private var count = 0
    private var validCpu = true

    @Synchronized fun begin(nowNs: Long, processCpuMs: Long) {
        check(startNs == null)
        startNs = nowNs; startCpu = processCpuMs
        previousNs = nowNs; previousCpu = processCpuMs
        if (processCpuMs < 0) validCpu = false
    }

    @Synchronized fun sample(nowNs: Long, processCpuMs: Long) {
        if (startNs == null) return
        val deltaNs = nowNs - previousNs
        val deltaCpu = processCpuMs - previousCpu
        if (processCpuMs < 0 || deltaCpu < 0) validCpu = false
        if (deltaNs > 0 && validCpu) {
            peak = maxOf(peak, (deltaCpu * 100_000_000.0 / deltaNs / processors.coerceAtLeast(1)).coerceIn(0.0, 100.0))
            count++
        }
        previousNs = nowNs; previousCpu = processCpuMs
    }

    @Synchronized fun end(nowNs: Long, processCpuMs: Long) {
        val start = startNs ?: return
        sample(nowNs, processCpuMs)
        elapsedNs += (nowNs - start).coerceAtLeast(0)
        cpuMs += (processCpuMs - startCpu).coerceAtLeast(0)
        startNs = null
    }

    @Synchronized fun result(): SynthesisCpuResult {
        check(startNs == null)
        val average = if (validCpu && elapsedNs > 0 && count > 0)
            (cpuMs * 100_000_000.0 / elapsedNs / processors.coerceAtLeast(1)).coerceIn(0.0, 100.0) else null
        return SynthesisCpuResult(elapsedNs / 1_000_000.0, average, if (average == null) null else maxOf(peak, average), count)
    }
}
