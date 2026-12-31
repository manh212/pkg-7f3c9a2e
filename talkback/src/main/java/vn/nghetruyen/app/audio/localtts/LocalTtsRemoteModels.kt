package vn.nghetruyen.app.audio.localtts

import android.content.Context
import org.json.JSONObject
import java.io.File

internal object LocalTtsRemoteModels {
    fun manifestUrl(context: Context, modelId: String? = null): String = context.assets.open("aitts/catalog.json").bufferedReader().use {
        RemoteModelRelease.manifestUrl(JSONObject(it.readText()), modelId)
    }
    fun fetch(context: Context, modelId: String? = null, checkActive: () -> Unit): List<RemoteModelRelease> {
        com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(context)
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
            f.path == "voices.json" || RemoteModelPackage.hash(File(RemoteModelStore.directory(context, existing), f.path), checkActive) == f.sha256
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

    fun hasDirectUrls(base: LocalTtsModel): Boolean =
        base.files.isNotEmpty() && base.files.all { it.url.isNotBlank() }

    suspend fun stageCatalog(
        context: Context,
        base: LocalTtsModel,
        progress: suspend (Int) -> Unit,
        checkActive: () -> Unit,
    ): LocalTtsModel {
        com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(context)
        require(hasDirectUrls(base)) { "Gói dữ liệu giọng nói chưa có liên kết tải trực tiếp." }
        if (LocalTtsCatalog.installed(context, base)) {
            progress(95)
            return base
        }
        val directory = LocalTtsCatalog.directory(context, base).apply { mkdirs() }
        File(directory, "installed").delete()
        val total = base.files.sumOf { it.size }.coerceAtLeast(1L)
        val remaining = base.files.sumOf { file ->
            val target = File(directory, file.path)
            val partial = File(target.path + ".part")
            when {
                target.length() == file.size -> 0L
                partial.length() in 1L until file.size -> file.size - partial.length()
                else -> file.size
            }
        }
        require(directory.usableSpace > remaining + 64L * 1024 * 1024) {
            "Không đủ dung lượng tải và cài dữ liệu giọng nói."
        }
        var completed = 0L
        var lastPercent = -1
        for (file in base.files) {
            checkActive()
            RemoteModelPackage.fetchPart(
                RemotePackagePart(file.url, file.size, file.sha256),
                File(directory, file.path),
                checkActive,
                progress = { bytes ->
                    val pct = ((completed + bytes) * 95L / total).toInt().coerceIn(0, 95)
                    if (pct != lastPercent) {
                        lastPercent = pct
                        progress(pct)
                    }
                },
            )
            completed += file.size
        }
        checkActive()
        RemoteModelPackage.atomicWrite(File(directory, "installed"), base.revision.toByteArray())
        progress(95)
        return base
    }

    const val INT8_ACOUSTIC_FILENAME = "vieneu_acoustic_cached.onnx"
    private const val INT8_ACOUSTIC_SIZE = 7_207_223L
    private const val INT8_ACOUSTIC_SHA256 =
        "f631e3387c788c3d8b9a5ac5df94952af5bc4c4d1049ff8a751e76a246fff2d4"
    private const val INT8_ACOUSTIC_URL =
        "https://vps.meridian.local/api/v1/assets/blob/$INT8_ACOUSTIC_SHA256"

    fun hasPriorInt8Acoustic(directory: File): Boolean =
        File(directory, INT8_ACOUSTIC_FILENAME).exists()

    fun hasPriorFp32Codec(directory: File): Boolean =
        File(directory, FP32_CODEC_ONNX_PATH).exists() ||
            File(directory, FP32_CODEC_DATA_PATH).exists()

    fun hasLocalInt8Acoustic(directory: File): Boolean {
        val target = File(directory, INT8_ACOUSTIC_FILENAME)
        return target.isFile && target.length() == INT8_ACOUSTIC_SIZE
    }

    suspend fun ensureInt8Acoustic(
        context: Context,
        directory: File,
        checkActive: () -> Unit,
        progress: suspend (Int) -> Unit = {},
    ) {
        if (hasLocalInt8Acoustic(directory)) {
            progress(100)
            return
        }
        com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(context)
        val target = File(directory, INT8_ACOUSTIC_FILENAME)
        RemoteModelPackage.fetchPart(
            RemotePackagePart(INT8_ACOUSTIC_URL, INT8_ACOUSTIC_SIZE, INT8_ACOUSTIC_SHA256),
            target,
            checkActive,
            progress = { bytes ->
                progress(((bytes * 100L) / INT8_ACOUSTIC_SIZE).toInt().coerceIn(0, 100))
            },
        )
    }

    const val FP32_CODEC_ONNX_PATH = "codec_fp32/moss_audio_tokenizer_decode_full.onnx"
    private const val FP32_CODEC_ONNX_SIZE = 681_902L
    private const val FP32_CODEC_ONNX_SHA256 =
        "0fbbafe3fd4afa2a019af5c5ced204af6e2d1db044fa40f021525d2aee95b4ac"
    private const val FP32_CODEC_ONNX_URL =
        "https://vps.meridian.local/api/v1/assets/blob/$FP32_CODEC_ONNX_SHA256"

    private const val FP32_CODEC_DATA_PATH = "codec_fp32/moss_audio_tokenizer_decode_shared.data"
    private const val FP32_CODEC_DATA_SIZE = 44_198_912L
    private const val FP32_CODEC_DATA_SHA256 =
        "e69d52e0f4e84ca27850557ee54face46632d3a5a16c89bd246c7c408466dcad"
    private const val FP32_CODEC_DATA_URL =
        "https://vps.meridian.local/api/v1/assets/blob/$FP32_CODEC_DATA_SHA256"

    fun hasLocalFp32Codec(directory: File): Boolean {
        val onnx = File(directory, FP32_CODEC_ONNX_PATH)
        val data = File(directory, FP32_CODEC_DATA_PATH)
        return onnx.isFile && onnx.length() == FP32_CODEC_ONNX_SIZE &&
            data.isFile && data.length() == FP32_CODEC_DATA_SIZE
    }

    suspend fun ensureFp32Codec(
        context: Context,
        directory: File,
        checkActive: () -> Unit,
    ) {
        if (hasLocalFp32Codec(directory)) return
        com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(context)
        val onnxTarget = File(directory, FP32_CODEC_ONNX_PATH)
        val dataTarget = File(directory, FP32_CODEC_DATA_PATH)
        RemoteModelPackage.fetchPart(
            RemotePackagePart(FP32_CODEC_DATA_URL, FP32_CODEC_DATA_SIZE, FP32_CODEC_DATA_SHA256),
            dataTarget,
            checkActive,
            progress = {},
        )
        RemoteModelPackage.fetchPart(
            RemotePackagePart(FP32_CODEC_ONNX_URL, FP32_CODEC_ONNX_SIZE, FP32_CODEC_ONNX_SHA256),
            onnxTarget,
            checkActive,
            progress = {},
        )
    }
}
