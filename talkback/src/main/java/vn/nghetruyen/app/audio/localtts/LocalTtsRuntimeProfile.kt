package vn.nghetruyen.app.audio.localtts

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File

enum class LocalTtsRuntimeBackend {
    CPU,
    XNNPACK,
    HYBRID_CPU_XNNPACK,
    CPU_R2_STAGED,
    CPU_R2_ECO,
    CPU_R2_ECO_SERIAL,
}

data class LocalTtsRuntimeProfile(
    val engine: String,
    val modelId: String,
    val modelRevision: String,
    val backend: LocalTtsRuntimeBackend,
    val threads: Int,
    val source: String = "DEFAULT",
    val deviceFingerprint: String = Build.FINGERPRINT.orEmpty(),
    val runtimeVersion: String = runtimeVersionFor(backend, modelId),
    val tuningSchema: Int = LocalTtsRuntimeProfiles.TUNING_SCHEMA,
    val projectionThreads: Int = 1,
) {
    fun normalized(): LocalTtsRuntimeProfile = if (source == "DEFAULT") this else copy(threads = threads.coerceIn(1, maxThreads()))

    fun isValidFor(model: LocalTtsModel): Boolean =
        source in setOf("DEFAULT", "USER") && engine == model.engine &&
            modelId == model.id &&
            modelRevision == model.revision &&
            projectionThreads == LocalTtsRuntimeProfiles.VOICE_THREADS &&
            deviceFingerprint == Build.FINGERPRINT.orEmpty() &&
            runtimeVersion == runtimeVersionFor(backend, model.id) &&
            backend in allowedBackends(model) &&
            (if (source == "USER") threads in 1..minOf(8, maxThreads())
             else threads == LocalTtsRuntimeProfiles.VOICE_THREADS) &&
            tuningSchema == LocalTtsRuntimeProfiles.TUNING_SCHEMA

    fun json(): JSONObject = JSONObject().apply {
        put("schema", 2)
        put("engine", engine)
        put("modelId", modelId)
        put("modelRevision", modelRevision)
        put("backend", backend.name)
        put("threads", threads)
        put("source", source)
        put("deviceFingerprint", deviceFingerprint)
        put("runtimeVersion", runtimeVersion)
        put("tuningSchema", tuningSchema)
        put("projectionThreads", projectionThreads)
    }

    companion object {
        fun from(json: JSONObject): LocalTtsRuntimeProfile = LocalTtsRuntimeProfile(
            engine = json.getString("engine"),
            modelId = json.getString("modelId"),
            modelRevision = json.getString("modelRevision"),
            backend = runCatching { LocalTtsRuntimeBackend.valueOf(json.getString("backend")) }
                .getOrDefault(LocalTtsRuntimeBackend.CPU),
            threads = json.optInt("threads", defaultThreadCount()),
            source = json.optString("source", "DEFAULT"),
            deviceFingerprint = json.optString("deviceFingerprint", Build.FINGERPRINT.orEmpty()),
            runtimeVersion = json.optString("runtimeVersion", ""),
            tuningSchema = json.optInt("tuningSchema", 1),
            projectionThreads = json.optInt("projectionThreads", 1),
        ).normalized()
    }
}

internal object LocalTtsRuntimeProfiles {
    const val TUNING_SCHEMA = 2
    const val ONNX_RUNTIME_VERSION = "1.29.0"

    fun maxThreads(): Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    fun defaultThreadCount(): Int {
        val candidates = defaultThreadCounts()
        return candidates.lastOrNull { it <= 4 } ?: candidates.firstOrNull() ?: 1
    }

    fun defaultThreadCounts(): List<Int> {
        val max = maxThreads()
        val even = listOf(2, 4, 6, 8).filter { it <= max }
        return even.ifEmpty { listOf(1) }
    }

    fun runtimeVersionFor(backend: LocalTtsRuntimeBackend, modelId: String? = null): String = when (backend) {
        LocalTtsRuntimeBackend.CPU, LocalTtsRuntimeBackend.XNNPACK, LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK -> ONNX_RUNTIME_VERSION + TurboInt8Variants.executionTag(modelId)
        LocalTtsRuntimeBackend.CPU_R2_STAGED -> ONNX_RUNTIME_VERSION + ":r2-stage-threads-spin500-balanced-v2"
        LocalTtsRuntimeBackend.CPU_R2_ECO, LocalTtsRuntimeBackend.CPU_R2_ECO_SERIAL -> ONNX_RUNTIME_VERSION + ":r2-low-cpu-no-spin-v1"
    }

    fun allowedBackends(model: LocalTtsModel): Set<LocalTtsRuntimeBackend> =
        setOf(LocalTtsRuntimeBackend.XNNPACK, LocalTtsRuntimeBackend.CPU)

    const val VOICE_THREADS = 4

    fun default(model: LocalTtsModel): LocalTtsRuntimeProfile =
        voiceProfile(model, LocalTtsRuntimeBackend.XNNPACK)

    fun cpuFallback(model: LocalTtsModel): LocalTtsRuntimeProfile =
        voiceProfile(model, LocalTtsRuntimeBackend.CPU)

    fun hybrid(model: LocalTtsModel): LocalTtsRuntimeProfile =
        voiceProfile(model, LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK)

    internal fun <T> openHybridVoice(
        model: LocalTtsModel,
        cpuReason: String?,
        hasXnnpack: () -> Boolean,
        open: (LocalTtsRuntimeProfile, String?) -> T,
    ): T {
        val reason = when {
            cpuReason != null -> cpuReason
            !hasXnnpack() -> "provider_unavailable"
            else -> try {
                return open(hybrid(model), null)
            } catch (error: XnnpackSetupFailure) {
                val cause = error.cause
                val code = if (cause is ai.onnxruntime.OrtException) cause.code.name else cause?.javaClass?.simpleName
                "init_${error.stage}_$code"
            } catch (error: ai.onnxruntime.OrtException) {
                "init_${error.code}"
            }
        }
        return open(voiceProfile(model, LocalTtsRuntimeBackend.CPU_R2_STAGED), reason)
    }

    internal fun <T> openVoice(
        model: LocalTtsModel,
        cpuReason: String?,
        hasXnnpack: () -> Boolean,
        open: (LocalTtsRuntimeProfile, String?) -> T,
    ): T {
        val reason = when {
            cpuReason != null -> cpuReason
            !hasXnnpack() -> "provider_unavailable"
            else -> try {
                return open(default(model), null)
            } catch (error: XnnpackSetupFailure) {
                val cause = error.cause
                val code = if (cause is ai.onnxruntime.OrtException) cause.code.name else cause?.javaClass?.simpleName
                "init_${error.stage}_$code"
            } catch (error: ai.onnxruntime.OrtException) {
                "init_${error.code}"
            }
        }
        return open(cpuFallback(model), reason)
    }

    private fun voiceProfile(model: LocalTtsModel, backend: LocalTtsRuntimeBackend) =
        LocalTtsRuntimeProfile(
            engine = model.engine,
            modelId = model.id,
            modelRevision = model.revision,
            backend = backend,
            threads = VOICE_THREADS,
            projectionThreads = VOICE_THREADS,
        )

    fun label(profile: LocalTtsRuntimeProfile): String = configurationLabel(profile.modelId, profile.backend, profile.threads, profile.projectionThreads)

    fun configurationLabel(modelId: String, backend: LocalTtsRuntimeBackend, threads: Int, projectionThreads: Int = 1): String {
        if (modelId == "vieneu-nano") return when (backend) {
            LocalTtsRuntimeBackend.CPU -> "CPU · $threads luồng"
            LocalTtsRuntimeBackend.XNNPACK -> "XNNPACK · $threads luồng"
            LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK -> "Lai CPU ${minOf(threads, 4)} · codec XNNPACK $threads"
            LocalTtsRuntimeBackend.CPU_R2_ECO -> "CPU tiết kiệm · mã hóa ${minOf(threads, 2)} · ước lượng ${minOf(threads, 2)} · codec $threads · không chờ chủ động"
            LocalTtsRuntimeBackend.CPU_R2_ECO_SERIAL -> "CPU tiết kiệm · mã hóa 1 · ước lượng 1 · codec $threads · không chờ chủ động"
            LocalTtsRuntimeBackend.CPU_R2_STAGED -> "CPU tốc độ · mã hóa ${minOf(threads, 4)} · ước lượng ${minOf(threads, 4)} · codec $threads · chờ tối đa 500 µs"
        }
        val fusedFrame = modelId == TurboInt8Variants.INT4_ID
        val iterativeLabel = if (fusedFrame) "frame" else "acoustic"
        val projectionLabel = if (fusedFrame) "" else " · chiếu $projectionThreads"
        return when (backend) {
        LocalTtsRuntimeBackend.CPU -> "CPU · $threads luồng" + if (!fusedFrame && (modelId == "vieneu-turbo" || modelId.startsWith("vieneu-turbo-"))) " · chiếu $projectionThreads luồng" else ""
        LocalTtsRuntimeBackend.XNNPACK -> "XNNPACK · $threads luồng"
        LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK -> "Lai CPU ${minOf(threads, 4)} + XNNPACK $threads" + if (fusedFrame) "" else " · chiếu $projectionThreads luồng"
        LocalTtsRuntimeBackend.CPU_R2_ECO -> "CPU tiết kiệm · backbone ${minOf(threads, 2)} · $iterativeLabel 1 · codec $threads$projectionLabel · không chờ chủ động"
        LocalTtsRuntimeBackend.CPU_R2_ECO_SERIAL -> "CPU tiết kiệm · backbone 1 · $iterativeLabel 1 · codec $threads$projectionLabel · không chờ chủ động"
        LocalTtsRuntimeBackend.CPU_R2_STAGED -> "CPU · backbone ${minOf(threads, 4)} · $iterativeLabel 1 · codec $threads$projectionLabel · chờ 500 µs"
        }
    }

    fun manualChoices(model: LocalTtsModel): List<LocalTtsRuntimeProfile> = buildList {
        val defaults = default(model)
        for (backend in allowedBackends(model).sortedBy { it.ordinal }) {
            for (threads in 1..minOf(8, maxThreads())) {
                add(defaults.copy(backend = backend, threads = threads, source = "USER",
                    runtimeVersion = runtimeVersionFor(backend, model.id)))
            }
        }

    }

    fun sameConfiguration(a: LocalTtsRuntimeProfile, b: LocalTtsRuntimeProfile): Boolean =
        a.backend == b.backend && a.threads == b.threads && a.projectionThreads == b.projectionThreads

    fun menuLabel(profile: LocalTtsRuntimeProfile): String = when (profile.backend) {
        LocalTtsRuntimeBackend.CPU -> "CPU · ${profile.threads} luồng"
        LocalTtsRuntimeBackend.XNNPACK -> "XNNPACK · ${profile.threads} luồng"
        LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK -> "Lai CPU/XNNPACK · ${profile.threads} luồng"
        LocalTtsRuntimeBackend.CPU_R2_STAGED -> "CPU tốc độ · ${profile.threads} luồng"
        LocalTtsRuntimeBackend.CPU_R2_ECO -> "CPU tiết kiệm · ${profile.threads} luồng"
        LocalTtsRuntimeBackend.CPU_R2_ECO_SERIAL -> "CPU tiết kiệm tuần tự · ${profile.threads} luồng"

    }

    private fun manualFile(context: Context) = File(context.noBackupFilesDir, "local-tts/manual-runtime-profiles.json")
    private val lock = Any()

    fun manual(context: Context, model: LocalTtsModel): LocalTtsRuntimeProfile? = synchronized(lock) {
        runCatching {
            JSONObject(manualFile(context).readText()).optJSONObject(model.engine)
                ?.let(LocalTtsRuntimeProfile::from)?.takeIf { it.source == "USER" && it.isValidFor(model) }
        }.getOrNull()
    }

    fun setManual(context: Context, model: LocalTtsModel, profile: LocalTtsRuntimeProfile?) = synchronized(lock) {
        require(profile == null || (profile.source == "USER" && profile.isValidFor(model)))
        val target = manualFile(context)
        val root = runCatching { JSONObject(target.readText()) }.getOrDefault(JSONObject())
        if (profile == null) root.remove(model.engine) else root.put(model.engine, profile.json())
        writeAtomically(target, root)
    }

    fun removeEngines(context: Context, engines: Set<String>) = synchronized(lock) {
        val target = manualFile(context)
        if (target.isFile) {
            val root = runCatching { JSONObject(target.readText()) }.getOrNull() ?: return@synchronized
            if (engines.any { root.has(it) }) {
                engines.forEach { root.remove(it) }
                writeAtomically(target, root)
            }
        }
    }

    fun carryManual(context: Context, previous: LocalTtsModel, next: LocalTtsModel) = synchronized(lock) {
        require(previous.id == next.id && previous.engine == next.engine)
        val prior = manual(context, previous) ?: return@synchronized
        val migrated = prior.copy(modelRevision = next.revision,
            runtimeVersion = runtimeVersionFor(prior.backend, next.id),
            projectionThreads = VOICE_THREADS)
        if (migrated.isValidFor(next)) setManual(context, next, migrated)
    }

    fun load(context: Context, model: LocalTtsModel): LocalTtsRuntimeProfile? = manual(context, model)

    fun resolve(context: Context, model: LocalTtsModel, overrideJson: String?): LocalTtsRuntimeProfile {
        val override = overrideJson?.takeIf { it.isNotBlank() }?.let {
            runCatching { LocalTtsRuntimeProfile.from(JSONObject(it)) }.getOrNull()
        }?.takeIf { it.isValidFor(model) }
        return override ?: load(context, model) ?: default(model)
    }

    private fun writeAtomically(target: File, root: JSONObject) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

}

private fun maxThreads(): Int = LocalTtsRuntimeProfiles.maxThreads()
private fun defaultThreadCount(): Int = LocalTtsRuntimeProfiles.defaultThreadCount()
private fun runtimeVersionFor(backend: LocalTtsRuntimeBackend, modelId: String): String = LocalTtsRuntimeProfiles.runtimeVersionFor(backend, modelId)
private fun allowedBackends(model: LocalTtsModel): Set<LocalTtsRuntimeBackend> = LocalTtsRuntimeProfiles.allowedBackends(model)
