package vn.nghetruyen.app.audio.localtts

import android.content.Context
import org.json.JSONObject
import java.io.File

internal data class RemoteRuntimeDefaults(
    val backend: String?, val threads: Int?, val projectionThreads: Int,
    val projectionPath: String?,
) {
    companion object {
        fun parse(json: JSONObject): RemoteRuntimeDefaults {
            val allowed = setOf("backend", "threads", "projectionThreads", "projectionPath")
            require(json.keys().asSequence().all { it in allowed }) { "Cấu hình cần runtime/APK mới." }
            val backend = json.optString("backend").takeIf { it.isNotBlank() }
            require(backend == null || backend in setOf("CPU", "XNNPACK", "HYBRID_CPU_XNNPACK"))
            val threads = if (json.has("threads")) json.getInt("threads").also { require(it in 1..64) } else null
            val projectionThreads = json.optInt("projectionThreads", 1).also { require(it in 1..64) }
            val projection = json.optString("projectionPath").takeIf { it.isNotBlank() }
            require(projection != null && projection.endsWith(".onnx") && RemoteModelPackage.safePath(projection))
            return RemoteRuntimeDefaults(backend, threads, projectionThreads, projection)
        }
    }
}

internal data class RemoteModelRelease(
    val model: LocalTtsModel, val number: Long, val parts: List<RemotePackagePart>,
    val archiveSha256: String, val descriptor: String,
) {
    fun requiresInstall(current: LocalTtsModel?): Boolean {
        require(current == null || current.id == model.id)
        require(current == null || number >= current.remoteRelease) { "Manifest cũ hơn bản đã cài; giữ nguyên bản hiện tại." }
        if (current?.revision == model.revision) return false
        require(current == null || number > current.remoteRelease) { "Bản phát hành đã đổi dữ liệu nhưng chưa tăng số release." }
        return true
    }
    companion object {
        val managedIds = setOf(TurboInt8Variants.ROUND2_ID, TurboInt8Variants.FP32_ID, TurboInt8Variants.INT4_ID)
        private val sha = Regex("[a-f0-9]{64}")
        fun manifestUrl(catalog: JSONObject, modelId: String? = null): String {
            val models = catalog.getJSONArray("models")
            val selected = (0 until models.length()).map(models::getJSONObject)
                .firstOrNull { it.getString("id") == modelId }
                ?.optString("remoteManifestUrl")?.takeIf { it.isNotBlank() }
            val url = selected ?: catalog.getString("remoteManifestUrl")
            RemoteModelPackage.downloadUrl(url)
            return url
        }

        fun parse(json: JSONObject, base: LocalTtsModel, appVersion: Int): RemoteModelRelease {
            require(base.id in managedIds && json.getString("id") == base.id)
            val runtimeApi = json.getInt("runtimeApi")

            val supportedApi = runtimeApi == 1 || (runtimeApi == 2 && base.id == TurboInt8Variants.FP32_ID)
            require(supportedApi && json.getInt("minAppVersionCode") <= appVersion) {
                "Mô hình này cần cập nhật APK trước."
            }
            require(json.get("release").toString().matches(Regex("[1-9][0-9]{0,12}")))
            val number = json.getLong("release")
            val upstream = json.getString("upstreamRevision").also { require(it.matches(Regex("[A-Za-z0-9._-]{1,128}"))) }
            val array = json.getJSONArray("files")
            require(array.length() in 1..256)
            val files = List(array.length()) { i ->
                val f = array.getJSONObject(i)
                val path = f.getString("path"); val size = f.getLong("size"); val checksum = f.getString("sha256")
                require(RemoteModelPackage.safePath(path) && path !in setOf("model-manifest.json", "release.json", "active-release.json", "previous-release.json") && size in 1..3L * 1024 * 1024 * 1024 && sha.matches(checksum))
                LocalModelFile(path, "", size, checksum)
            }
            require(files.map { it.path }.distinct().size == files.size && files.sumOf { it.size } <= 4L * 1024 * 1024 * 1024)
            require(files.map { it.path }.toSet().containsAll(base.files.map { it.path })) { "Manifest thiếu tệp cần thiết cho runtime." }
            val runtime = RemoteRuntimeDefaults.parse(json.getJSONObject("runtime"))
            runtime.projectionPath?.let { require(files.any { f -> f.path == it }) }
            val archive = json.getJSONObject("package"); val archiveSha = archive.getString("sha256").also { require(sha.matches(it)) }
            val partArray = archive.getJSONArray("parts"); require(partArray.length() in 1..32)
            val parts = List(partArray.length()) { i ->
                val p = partArray.getJSONObject(i); val url = p.getString("url")
                RemoteModelPackage.downloadUrl(url)
                RemotePackagePart(url, p.getLong("size").also { require(it in 1..2L * 1024 * 1024 * 1024) },
                    p.getString("sha256").also { require(sha.matches(it)) })
            }
            require(parts.sumOf { it.size } <= 4L * 1024 * 1024 * 1024)
            val voices = base.voices
            val defaultVoice = base.defaultVoice
            val descriptor = json.toString()
            val maxVoiceReferenceSeconds = json.optInt("maxVoiceReferenceSeconds", base.maxVoiceReferenceSeconds).also { require(it in 3..30) }
            val revision = "remote-$number-" + RemoteModelPackage.hash(descriptor.toByteArray()).take(24)
            return RemoteModelRelease(base.copy(revision = revision, files = files, voices = voices, defaultVoice = defaultVoice,
                upstreamRevision = upstream, remoteRelease = number, runtimeDefaults = runtime,
                maxVoiceReferenceSeconds = maxVoiceReferenceSeconds), number, parts, archiveSha, descriptor)
        }
        fun channel(bytes: ByteArray, bases: List<LocalTtsModel>, appVersion: Int): List<RemoteModelRelease> {
            val root = JSONObject(bytes.toString(Charsets.UTF_8)); require(root.getInt("schemaVersion") == 1)
            val array = root.getJSONArray("models")
            val additional = root.optJSONArray("additionalModels")
            val total = array.length() + (additional?.length() ?: 0)
            val knownIds = managedIds + RemovedLocalTtsModels.ids
            require(array.length() in 1..knownIds.size && total in 1..knownIds.size)

            val descriptors = List(total) { i ->
                val j = if (i < array.length()) array.getJSONObject(i) else requireNotNull(additional).getJSONObject(i - array.length())
                require(j.getString("id") in knownIds) { "Mô hình chưa được runtime hỗ trợ; cần APK mới." }
                j
            }
            require(descriptors.map { it.getString("id") }.distinct().size == descriptors.size)

            val releases = descriptors.filter { it.getString("id") in managedIds }.map { j ->
                val base = bases.firstOrNull { it.id == j.getString("id") } ?: error("Mô hình chưa được runtime hỗ trợ; cần APK mới.")
                parse(j, base, appVersion) }
            require(releases.isNotEmpty())
            return releases
        }
    }
}

internal object RemoteModelStore {
    fun root(context: Context, id: String) = File(context.noBackupFilesDir, "local-tts/$id")
    fun directory(context: Context, model: LocalTtsModel) = File(root(context, model.id), model.revision)
    internal fun isRetiredArchive(modelId: String, archiveSha256: String): Boolean =
        modelId == TurboInt8Variants.INT4_ID && (
            archiveSha256 == "52b7921b92650c150ec25f144153b26e7b747f61e5afa0494324884accbcd96e" ||
                archiveSha256 == "a595a6ac3b86db1863320dedd5f0fcbd0c01086aa5c9695f6282a1429ea27a73" ||
                archiveSha256 == "04c338a170781dd2375da22888ba4b1ad51f2f006a1d438f1b9884a56be9c17b"
        )

    fun readRevision(context: Context, base: LocalTtsModel, revision: String,
        onRetired: () -> LocalTtsModel? = { null }): LocalTtsModel? = runCatching {
        require(revision.matches(Regex("remote-[0-9]+-[a-f0-9]{24}")))
        val dir = File(root(context, base.id), revision)
        val release = RemoteModelRelease.parse(JSONObject(File(dir, "release.json").readText()), base, 100000200)
        require(release.model.revision == revision)
        if (isRetiredArchive(base.id, release.archiveSha256) ||
            (base.id == TurboInt8Variants.INT4_ID && release.number < 6L)
        ) {
            dir.deleteRecursively()
            return@runCatching onRetired()
        }
        require(File(dir, "installed").isFile &&
            release.model.files.all { File(dir, it.path).let { f -> f.isFile && f.length() == it.size } })
        release.model
    }.getOrNull()
    private data class Verified(val model: LocalTtsModel, val at: Long)
    private val verified = mutableMapOf<File, Verified>()

    @Synchronized
    fun invalidate(context: Context, id: String) {
        verified.remove(root(context, id))
    }

    @Synchronized
    fun active(context: Context, base: LocalTtsModel): LocalTtsModel? {
        val root = root(context, base.id)
        val now = android.os.SystemClock.elapsedRealtime()
        verified[root]?.let { if (now - it.at < 30_000L) return it.model }
        verified.remove(root)
        val pointer = File(root, "active-release.json")
        if (!pointer.isFile) return null
        val revision = runCatching { JSONObject(pointer.readText()).getString("revision") }.getOrNull() ?: return null
        if (revision == "catalog") {
            return base.takeIf { LocalTtsCatalog.installed(context, base) }
                ?.also { verified[root] = Verified(it, now) }
        }
        return readRevision(context, base, revision) {
            previous(context, base)?.takeIf { it.remoteRelease > 0 }
        }?.also { verified[root] = Verified(it, now) }
    }

    @Synchronized
    fun activate(context: Context, model: LocalTtsModel, base: LocalTtsModel) {
        require(model.id == base.id)
        invalidate(context, model.id)
        val root = root(context, model.id); val active = File(root, "active-release.json")
        if (runCatching { JSONObject(active.readText()).getString("revision") }.getOrNull() == model.revision) return
        val previous = if (active.isFile) active.readBytes() else
            JSONObject().put("revision", "legacy").toString().toByteArray()
        RemoteModelPackage.atomicWrite(File(root, "previous-release.json"), previous)
        RemoteModelPackage.atomicWrite(active, JSONObject().put("revision", model.revision).toString().toByteArray())

        val keep = setOf(model.revision, runCatching { JSONObject(previous.toString(Charsets.UTF_8)).getString("revision") }.getOrNull())
        root.listFiles()?.filter { it.isDirectory && it.name.matches(Regex("remote-[0-9]+-[a-f0-9]{24}")) && it.name !in keep }
            ?.forEach { it.deleteRecursively() }
    }

    @Synchronized
    fun activateCatalog(context: Context, base: LocalTtsModel) {
        invalidate(context, base.id)
        val root = root(context, base.id).apply { mkdirs() }
        val active = File(root, "active-release.json")
        if (runCatching { JSONObject(active.readText()).getString("revision") }.getOrNull() == "catalog") return
        val previous = if (active.isFile) active.readBytes() else
            JSONObject().put("revision", "legacy").toString().toByteArray()
        RemoteModelPackage.atomicWrite(File(root, "previous-release.json"), previous)
        RemoteModelPackage.atomicWrite(active, JSONObject().put("revision", "catalog").toString().toByteArray())
    }
    fun previous(context: Context, base: LocalTtsModel): LocalTtsModel? = runCatching {
        val revision = JSONObject(File(root(context, base.id), "previous-release.json").readText()).getString("revision")
        if (revision == "legacy") base.takeIf { File(directory(context, base), "installed").isFile &&
            base.files.all { File(directory(context, base), it.path).let { f -> f.isFile && f.length() == it.size } } }
        else readRevision(context, base, revision)
    }.getOrNull()
    @Synchronized
    fun rollback(context: Context, base: LocalTtsModel, previous: LocalTtsModel) {
        invalidate(context, base.id)
        if (previous.remoteRelease == 0L) require(File(root(context, base.id), "active-release.json").delete())
        else RemoteModelPackage.atomicWrite(File(root(context, base.id), "active-release.json"),
            JSONObject().put("revision", previous.revision).toString().toByteArray())
    }
}
