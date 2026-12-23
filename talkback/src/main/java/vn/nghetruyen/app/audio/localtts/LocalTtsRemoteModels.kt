package vn.nghetruyen.app.audio.localtts

import android.content.Context
import org.json.JSONObject
import java.io.File

internal object LocalTtsRemoteModels {
    fun manifestUrl(context: Context, modelId: String? = null): String = context.assets.open("aitts/catalog.json").bufferedReader().use {
        RemoteModelRelease.manifestUrl(JSONObject(it.readText()), modelId)
    }
    fun fetch(context: Context, modelId: String? = null, checkActive: () -> Unit): List<RemoteModelRelease> {
        val vpsUrl = com.google.android.accessibility.talkback.licensing.ServerAssetVault.voiceManifestUrl(context)
        val manifest = if (vpsUrl != null) {
            try {
                RemoteModelPackage.readManifest(vpsUrl, checkActive)
            } catch (_: Exception) {
                RemoteModelPackage.readManifest(manifestUrl(context, modelId), checkActive)
            }
        } else {
            RemoteModelPackage.readManifest(manifestUrl(context, modelId), checkActive)
        }
        return RemoteModelRelease.channel(manifest, LocalTtsCatalog.baseModels(context), 100000200)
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
        val total = release.parts.sumOf { it.size }
        val remaining = release.parts.sumOf { p -> (p.size - File(cache, p.sha256).length()).coerceAtLeast(0) }
        require(root.usableSpace > remaining + release.model.bytes + 128L * 1024 * 1024) { "Không đủ dung lượng tải và cài bản mới; bản cũ được giữ nguyên." }
        var completed = 0L
        val parts = release.parts.map { part ->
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
                RemoteModelPackage.extract(parts, release.archiveSha256,
                    release.model.files.map { RemotePackageFile(it.path, it.size, it.sha256) }, staging, checkActive)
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
