package vn.nghetruyen.app.audio.localtts

internal object TurboSessionPolicy {
    data class Configuration(val backend: LocalTtsRuntimeBackend, val threads: Int, val spinDurationUs: Int = 0) {
        val ortThreads: Int get() = if (backend == LocalTtsRuntimeBackend.XNNPACK) 1 else threads
        val xnnpackThreads: Int get() = if (backend == LocalTtsRuntimeBackend.XNNPACK) threads else 0
    }

    fun resolve(profile: LocalTtsRuntimeProfile, stage: String): Configuration {
        val shared = VieNeuRuntimeCapabilities.family(profile) != VieNeuRuntimeCapabilities.Family.OTHER
        val role = VieNeuRuntimeCapabilities.stage(profile, stage)
        if (profile.backend == LocalTtsRuntimeBackend.CPU_R2_ECO || profile.backend == LocalTtsRuntimeBackend.CPU_R2_ECO_SERIAL) {
            require(shared) { "Runtime này chưa có chính sách phân luồng VieNeu." }
            val threads = when {
                role == VieNeuRuntimeCapabilities.Stage.CODEC -> profile.threads
                role == VieNeuRuntimeCapabilities.Stage.SMALL_ITERATIVE -> 1
                role == VieNeuRuntimeCapabilities.Stage.PROJECTION -> profile.projectionThreads
                profile.backend == LocalTtsRuntimeBackend.CPU_R2_ECO_SERIAL -> 1
                else -> minOf(profile.threads, 2)
            }
            return Configuration(LocalTtsRuntimeBackend.CPU, threads)
        }
        if (profile.backend == LocalTtsRuntimeBackend.CPU_R2_STAGED) {
            require(shared) { "Runtime này chưa có chính sách phân luồng VieNeu." }
            val threads = when {
                role == VieNeuRuntimeCapabilities.Stage.CODEC -> profile.threads
                role == VieNeuRuntimeCapabilities.Stage.SMALL_ITERATIVE -> 1
                role == VieNeuRuntimeCapabilities.Stage.PROJECTION -> profile.projectionThreads
                else -> minOf(profile.threads, 4)
            }
            return Configuration(LocalTtsRuntimeBackend.CPU, threads, if (threads > 1) 500 else 0)
        }
        if (profile.backend == LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK) {
            require(shared) { "Runtime này chưa có chính sách phân luồng VieNeu." }
            return when (role) {
                VieNeuRuntimeCapabilities.Stage.CODEC -> Configuration(LocalTtsRuntimeBackend.XNNPACK, minOf(Runtime.getRuntime().availableProcessors().coerceAtLeast(profile.threads), 6))
                VieNeuRuntimeCapabilities.Stage.SMALL_ITERATIVE -> Configuration(LocalTtsRuntimeBackend.CPU, 1)
                VieNeuRuntimeCapabilities.Stage.PROJECTION -> Configuration(LocalTtsRuntimeBackend.CPU, profile.projectionThreads)
                VieNeuRuntimeCapabilities.Stage.COMPUTE -> Configuration(LocalTtsRuntimeBackend.CPU, minOf(profile.threads, 4), 500)
            }
        }
        if (shared && profile.backend == LocalTtsRuntimeBackend.CPU && role == VieNeuRuntimeCapabilities.Stage.PROJECTION) {
            return Configuration(LocalTtsRuntimeBackend.CPU, profile.projectionThreads)
        }
        return Configuration(profile.backend, profile.threads)
    }
}
