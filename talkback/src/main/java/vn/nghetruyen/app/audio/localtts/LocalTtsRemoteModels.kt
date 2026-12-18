package vn.nghetruyen.app.audio.localtts

import android.content.Context
import org.json.JSONObject
import java.io.File

internal object LocalTtsRemoteModels {
    fun manifestUrl(context: Context, modelId: String? = null): String = context.assets.open("aitts/catalog.json").bufferedReader().use {
        RemoteModelRelease.manifestUrl(JSONObject(it.readText()), modelId)
    }
    fun fetch(context: Context, modelId: String? = null, checkActive: () -> Unit): List<RemoteModelRelease> = RemoteModelRelease.channel(
        RemoteModelPackage.readManifest(manifestUrl(context, modelId), checkActive),
        LocalTtsCatalog.baseModels(context), 100000200,
    )
    internal data class Upgrade(val part: RemotePackagePart, val changed: Set<String>, val source: File)

    internal fun verifiedUpgrade(release: RemoteModelRelease, current: LocalTtsModel?,
        source: File, checkActive: () -> Unit): Upgrade? {
        if (current == null || current.id != TurboInt8Variants.INT4_ID || release.model.id != current.id ||
            current.remoteRelease != 5L || release.number != 6L) return null
        val patch = JSONObject(release.descriptor).getJSONObject("package").optJSONObject("delta") ?: return null
        if (patch.getLong("fromRelease") != current.remoteRelease) return null
        val names = patch.getJSONArray("files")
        val changed = (0 until names.length()).map { names.getString(it) }.toSet()
        if (changed != setOf("config.json", "vieneu_frame.onnx", "codec/moss_audio_tokenizer_decode_full.onnx")) return null
        val part = RemotePackagePart(patch.getString("url"), patch.getLong("size"), patch.getString("sha256"))
        if (part.url != "https://github.com/manh212/meridian-data/releases/download/vieneu-int4-cb10-r6/cb8-to-cb10.zip" ||
            part.size !in 1L..release.parts.sumOf { it.size } || !part.sha256.matches(Regex("[a-f0-9]{64}"))) return null
        for (file in release.model.files) {
            if (file.path in changed) continue
            checkActive()
            val local = File(source, file.path)
            if (!local.isFile || local.length() != file.size || RemoteModelPackage.hash(local, checkActive) != file.sha256) return null
        }
        return Upgrade(part, changed, source)
    }

    suspend fun stage(context: Context, release: RemoteModelRelease,
        progress: suspend (Int) -> Unit, checkActive: () -> Unit): LocalTtsModel {
        val root = RemoteModelStore.root(context, release.model.id).apply { mkdirs() }
        val base = LocalTtsCatalog.baseModels(context).first { it.id == release.model.id }
        val existing = RemoteModelStore.readRevision(context, base, release.model.revision)
        if (existing != null && existing.files.all { f ->
            RemoteModelPackage.hash(File(RemoteModelStore.directory(context, existing), f.path), checkActive) == f.sha256
        }) { progress(95); return existing }

        val invalidCandidate = RemoteModelStore.directory(context, release.model)
        if (invalidCandidate.exists()) {
            require(RemoteModelStore.active(context, base)?.revision != release.model.revision)
            require(invalidCandidate.deleteRecursively())
        }
        val cache = File(root, ".downloads/${release.model.revision}").apply { mkdirs() }
        val current = RemoteModelStore.active(context, base)
        val upgrade = current?.let {
            verifiedUpgrade(release, it, RemoteModelStore.directory(context, it), checkActive)
        }
        val downloads = upgrade?.let { listOf(it.part) } ?: release.parts
        val total = downloads.sumOf { it.size }
        val remaining = downloads.sumOf { p -> (p.size - File(cache, p.sha256).length()).coerceAtLeast(0) }
        require(root.usableSpace > remaining + release.model.bytes + 128L * 1024 * 1024) { "Không đủ dung lượng tải và cài bản mới; bản cũ được giữ nguyên." }
        var completed = 0L
        val parts = downloads.map { part ->
            checkActive()
            File(cache, part.sha256).also { target ->
                RemoteModelPackage.fetchPart(part, target, checkActive, { n -> progress(((completed + n) * 85 / total).toInt()) })
                completed += part.size
            }
        }
        progress(86)
        val destination = RemoteModelStore.directory(context, release.model)
        if (!destination.isDirectory) {
            val staging = File(root, ".stage-${release.model.revision}")
            if (staging.exists()) require(staging.deleteRecursively())
            try {
                val expected = release.model.files.filter { upgrade == null || it.path in upgrade.changed }
                RemoteModelPackage.extract(parts, upgrade?.part?.sha256 ?: release.archiveSha256,
                    expected.map { RemotePackageFile(it.path, it.size, it.sha256) }, staging, checkActive)
                if (upgrade != null) {
                    val shared = release.model.files.filterNot { it.path in upgrade.changed }
                    shared.forEachIndexed { index, spec ->
                        checkActive()
                        val target = File(staging, spec.path)
                        File(upgrade.source, spec.path).copyTo(target, bufferSize = 128 * 1024)
                        require(RemoteModelPackage.hash(target, checkActive) == spec.sha256) { "Tệp giọng nói không toàn vẹn." }
                        progress(87 + (index + 1) * 7 / shared.size)
                    }
                }
                RemoteModelPackage.atomicWrite(File(staging, "release.json"), release.descriptor.toByteArray())
                RemoteModelPackage.atomicWrite(File(staging, "installed"), release.model.revision.toByteArray())
                checkActive()
                require(staging.renameTo(destination)) { "Không lưu được bản mới." }
            } finally { staging.deleteRecursively() }
        }
        progress(95)

        cache.deleteRecursively()
        return release.model
    }
}
