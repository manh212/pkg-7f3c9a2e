package vn.nghetruyen.app.audio.localtts

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * Public facade over the ported local TTS runtime, Drive manifest downloader, and voice cloner
 * so `com.google.android.accessibility.talkback.aitts` can invoke all optimizations cleanly
 * without modifying internal visibility across the ported engine files.
 */
object TurboLocalTtsBridge {
    const val MODEL_LOW_ID = TurboInt8Variants.INT4_ID
    const val MODEL_HIGH_ID = TurboInt8Variants.FP32_ID
    const val SAMPLE_RATE = 48_000
    const val MAX_VOICE_REFERENCE_SECONDS = VoiceReferencePreparation.MAX_SELECTION_SECONDS // 30s

    data class SpeechPiece(val text: String, val pauseMillis: Int)

    data class EncodedVoiceResult(
        val draftId: String,
        val notes: String,
    )

    class RuntimeHandle internal constructor(
        val modelId: String,
        val revision: String,
        val profile: LocalTtsRuntimeProfile,
        private val runtime: VieNeuTurboRuntime,
    ) : AutoCloseable {
        val sampleRate: Int get() = runtime.sampleRate
        internal val hasInt8Acoustic: Boolean get() = runtime.hasInt8Acoustic
        internal val hasFp32Codec: Boolean get() = runtime.hasFp32Codec

        fun prepareText(text: String): String = runtime.prepareText(text)

        internal fun forgetVoice(voiceId: String) = runtime.forgetVoice(voiceId)

        suspend fun prepareVoice(voiceId: String) {
            runtime.prepareVoice(voiceId)
        }

        internal suspend fun synthesize(
            text: String,
            voiceId: String,
            metrics: NeuralTtsMetrics?,
            isCurrent: () -> Boolean,
            stream: FrameWindow? = null,
            useWindowedCodec: Boolean = true,
        ): FloatArray {
            runtime.metrics = metrics
            runtime.isCurrent = isCurrent
            runtime.stream = stream
            runtime.useWindowedCodec = useWindowedCodec
            try {
                return runtime.synthesize(text, voiceId)
            } finally {
                runtime.stream = null
                runtime.isCurrent = null
                runtime.metrics = null
                runtime.useWindowedCodec = true
            }
        }

        override fun close() {
            runtime.close()
        }
    }

    fun isModelInstalled(context: Context, modelId: String): Boolean =
        activeModel(context, modelId) != null

    fun activeModel(context: Context, modelId: String): LocalTtsModel? {
        val base = LocalTtsCatalog.baseModels(context).firstOrNull { it.id == modelId } ?: return null
        val model = RemoteModelStore.active(context, base) ?: return null
        return model.takeIf { DefaultVoicePack.available(context, LocalTtsCatalog.directory(context, it)) }
    }

    fun hasLocalInt8Acoustic(context: Context, model: LocalTtsModel): Boolean =
        LocalTtsRemoteModels.hasLocalInt8Acoustic(LocalTtsCatalog.directory(context, model))

    suspend fun ensureLocalInt8Acoustic(context: Context, model: LocalTtsModel) = withContext(Dispatchers.IO) {
        val activeContext = coroutineContext
        LocalTtsRemoteModels.ensureInt8Acoustic(
            context,
            LocalTtsCatalog.directory(context, model),
            { activeContext.ensureActive() },
        )
    }

    fun hasLocalFp32Codec(context: Context, model: LocalTtsModel): Boolean =
        LocalTtsRemoteModels.hasLocalFp32Codec(LocalTtsCatalog.directory(context, model))

    suspend fun ensureLocalFp32Codec(context: Context, model: LocalTtsModel) = withContext(Dispatchers.IO) {
        val activeContext = coroutineContext
        LocalTtsRemoteModels.ensureFp32Codec(
            context,
            LocalTtsCatalog.directory(context, model),
            { activeContext.ensureActive() },
        )
    }

    fun builtInVoices(context: Context): List<LocalModelVoice> {
        val first = LocalTtsCatalog.baseModels(context).firstOrNull() ?: return emptyList()
        return DefaultVoicePack.entries(context) ?: first.voices
    }

    fun defaultVoiceId(context: Context): String =
        LocalTtsCatalog.baseModels(context).firstOrNull()?.defaultVoice ?: "Đức Trí"

    fun listSavedClonedVoices(context: Context): List<ClonedVoice> =
        ClonedVoiceStore.listSaved(context)

    fun isCustomVoiceId(id: String): Boolean = ClonedVoiceStore.isCustom(id)

    fun hasCustomVoice(context: Context, id: String): Boolean =
        ClonedVoiceStore.profile(context, id) != null

    fun saveClonedDraft(context: Context, draftId: String, name: String) {
        ClonedVoiceStore.saveDraft(context, draftId, name)
    }

    fun renameClonedVoice(context: Context, id: String, newName: String) {
        ClonedVoiceStore.renameSaved(context, id, newName)
    }

    fun deleteClonedVoice(context: Context, id: String) {
        ClonedVoiceStore.remove(context, id)
    }

    fun discardClonedDraft(context: Context, draftId: String) {
        ClonedVoiceStore.discardDraft(context, draftId)
    }

    fun backupClonedVoicesJson(context: Context): String =
        ClonedVoiceStore.backupJson(context)

    fun restoreClonedVoicesJson(context: Context, json: String, merge: Boolean = false): Boolean =
        ClonedVoiceStore.restoreBackup(context, json, merge = merge)

    @Throws(IOException::class)
    fun exportClonedVoiceJson(context: Context, id: String): String =
        ClonedVoiceStore.exportVoiceJson(context, id)

    @Throws(IOException::class)
    fun exportAllClonedVoicesJson(context: Context): String =
        ClonedVoiceStore.exportAllJson(context)

    @Throws(IOException::class)
    @Throws(IOException::class)
    fun createPreviewDraftFromExportJson(context: Context, json: String): String =
        ClonedVoiceStore.createPreviewDraftFromExportJson(context, json)

    fun importClonedVoicesJson(
        context: Context,
        json: String,
        reservedNames: Set<String> = emptySet(),
    ): ClonedVoiceImportResult =
        ClonedVoiceStore.importVoicesJson(context, json, reservedNames = reservedNames)

    fun cleanStaleDrafts(context: Context) {
        ClonedVoiceStore.cleanStaleDrafts(context)
    }

    fun splitSpeech(text: String, maxChars: Int = 140): List<SpeechPiece> =
        TurboSpeechChunker.split(text, maxChars).map {
            SpeechPiece(it.text, it.boundary.pauseMillis)
        }

    fun splitSpeechForScreenReader(
        text: String,
        firstMaxChars: Int = 96,
        maxChars: Int = 128,
    ): List<SpeechPiece> =
        TurboSpeechChunker.splitScreenReader(text, firstMaxChars, maxChars).map {
            SpeechPiece(it.text, it.boundary.pauseMillis)
        }

    fun pausePaddingSamples(previousTail: Int, next: FloatArray, sampleRate: Int, targetMillis: Int): Int =
        TurboAudioQuality.pausePadding(previousTail, next, sampleRate, targetMillis)

    fun trailingSilenceSamples(samples: FloatArray, sampleRate: Int): Int =
        TurboAudioQuality.edgeSilence(samples, sampleRate).second

    /**
     * Downloads and verifies one of the 3 custom-hosted models from its Google Drive manifest,
     * activates it atomically, and cleans up temporary download caches.
     */
    suspend fun downloadRemoteModel(
        context: Context,
        modelId: String,
        onProgress: suspend (Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(context)
        val activeContext = coroutineContext
        val base = LocalTtsCatalog.baseModels(context).firstOrNull { it.id == modelId }
            ?: throw IOException("Không tìm thấy cấu hình dữ liệu giọng nói.")
        require(base.upstreamRevision == ClonedVoiceStore.UPSTREAM_REVISION)
        if (!com.google.android.accessibility.talkback.aitts.AiVoiceModels.awaitVoicePack(context, opening = true)) {
            throw IOException("Chưa tải được gói giọng mặc định mới. Hãy thử lại.")
        }
        activeContext.ensureActive()
        var manifestError: Exception? = null
        val release = try {
            LocalTtsRemoteModels.fetch(context, modelId) { activeContext.ensureActive() }
                .firstOrNull { it.model.id == modelId }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            manifestError = e
            null
        }
        if (release != null) {
            require(release.model.upstreamRevision == ClonedVoiceStore.UPSTREAM_REVISION) {
                "Mô hình chưa tương thích với gói giọng mặc định."
            }
            val current = RemoteModelStore.active(context, base)
            if (!release.requiresInstall(current)) {
                if (modelId == MODEL_LOW_ID && current != null) {
                    val dir = LocalTtsCatalog.directory(context, current)
                    LocalTtsRemoteModels.ensureInt8Acoustic(context, dir, { activeContext.ensureActive() })
                    runCatching { LocalTtsRemoteModels.ensureFp32Codec(context, dir, { activeContext.ensureActive() }) }
                }
                onProgress(100)
                return@withContext
            }
            val candidate = LocalTtsRemoteModels.stage(context, release, onProgress) { activeContext.ensureActive() }
            if (modelId == MODEL_LOW_ID) {
                val dir = LocalTtsCatalog.directory(context, candidate)
                LocalTtsRemoteModels.ensureInt8Acoustic(context, dir, { activeContext.ensureActive() })
                runCatching { LocalTtsRemoteModels.ensureFp32Codec(context, dir, { activeContext.ensureActive() }) }
            }
            RemoteModelStore.activate(context, candidate, base)
            onProgress(100)
            return@withContext
        }
        if (LocalTtsRemoteModels.hasDirectUrls(base)) {
            LocalTtsRemoteModels.stageCatalog(context, base, onProgress) { activeContext.ensureActive() }
            if (modelId == MODEL_LOW_ID) {
                val dir = LocalTtsCatalog.directory(context, base)
                LocalTtsRemoteModels.ensureInt8Acoustic(context, dir, { activeContext.ensureActive() })
                runCatching { LocalTtsRemoteModels.ensureFp32Codec(context, dir, { activeContext.ensureActive() }) }
            }
            RemoteModelStore.activateCatalog(context, base)
            onProgress(100)
            return@withContext
        }
        throw manifestError ?: IOException("Gói dữ liệu giọng nói chưa sẵn sàng trên máy chủ.")
    }

    internal fun openRuntime(context: Context, model: LocalTtsModel, profile: LocalTtsRuntimeProfile): RuntimeHandle {
        val app = context.applicationContext
        require(profile.modelId == model.id && profile.modelRevision == model.revision)
        val directory = LocalTtsCatalog.directory(app, model)
        DefaultVoicePack.migrate(app, directory)
        val projectionBytes = model.runtimeDefaults?.projectionPath
            ?.let { File(directory, it).takeIf(File::isFile)?.readBytes() }
            ?: app.assets.open(TurboInt8Variants.projectionAsset(model.id)).use { it.readBytes() }
        val runtime = VieNeuTurboRuntime(
            directory = directory,
            projectionGraph = projectionBytes,
            presetVoice = { voiceId -> DefaultVoicePack.profile(app, voiceId, model.upstreamRevision) },
            customVoice = { voiceId -> ClonedVoiceStore.profile(app, voiceId, model.upstreamRevision) },
            profile = profile,
            persistBestRange = { voiceId, startFrame, endFrame ->
                ClonedVoiceStore.updateBestRange(app, voiceId, startFrame, endFrame, model.upstreamRevision)
            },
        )
        return RuntimeHandle(model.id, model.revision, profile, runtime)
    }

    // ---- Voice cloning auxiliary model & encoding ----

    fun isCloneAuxiliaryInstalled(context: Context): Boolean {
        val aux = LocalTtsCatalog.voiceCloneAuxiliary(context)
        return LocalTtsCatalog.installed(context, aux)
    }

    suspend fun downloadCloneAuxiliary(
        context: Context,
        onProgress: suspend (Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(app)
        val aux = LocalTtsCatalog.voiceCloneAuxiliary(app)
        if (LocalTtsCatalog.installed(app, aux)) {
            LocalTtsCatalog.blockedCodecGraph(app, LocalTtsCatalog.directory(app, aux))
            onProgress(100)
            return@withContext
        }
        val directory = LocalTtsCatalog.directory(app, aux).apply { mkdirs() }
        File(directory, "installed").delete()
        val activeContext = coroutineContext
        val check = { activeContext.ensureActive() }
        val totalBytes = aux.bytes.coerceAtLeast(1L)
        val remaining = aux.files.sumOf { file ->
            val target = File(directory, file.path)
            val partial = File(target.path + ".part")
            when {
                target.length() == file.size -> 0L
                partial.length() in 1L until file.size -> file.size - partial.length()
                else -> file.size
            }
        }
        if (directory.usableSpace < remaining + 32L * 1024 * 1024) {
            throw IOException("Không đủ dung lượng trống để tải dữ liệu nhân bản giọng.")
        }
        var completed = 0L
        var lastPercent = -1
        for (file in aux.files) {
            check()
            RemoteModelPackage.fetchPart(
                RemotePackagePart(file.url, file.size, file.sha256),
                File(directory, file.path),
                check,
                progress = { bytes ->
                    val percent = ((completed + bytes) * 100L / totalBytes).toInt().coerceIn(0, 99)
                    if (percent != lastPercent) {
                        lastPercent = percent
                        onProgress(percent)
                    }
                },
            )
            completed += file.size
        }
        check()
        LocalTtsCatalog.blockedCodecGraph(app, directory)
        RemoteModelPackage.atomicWrite(File(directory, "installed"), aux.revision.toByteArray())
        onProgress(100)
    }

    internal fun copySample(context: Context, uri: Uri, active: () -> Boolean): Uri {
        val target = File(context.cacheDir, "clone-${java.util.UUID.randomUUID()}.audio")
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Không đọc được tệp mẫu.")
        VoiceOriginalFile.copy(input, target) {
            if (!active()) throw InterruptedException()
            if (context.cacheDir.usableSpace < 16L * 1024 * 1024) throw IOException("Không đủ dung lượng trống.")
        }
        return Uri.fromFile(target)
    }

    fun probeAudioDurationSeconds(context: Context, uri: Uri): Double? =
        runCatching { VoiceReferenceDuration.read(context, uri) }.getOrNull()

    fun encodeClonedVoiceFromUri(
        context: Context,
        uri: Uri,
        model: LocalTtsModel,
        startSeconds: Float,
        endSeconds: Float,
        denoise: Boolean,
        isActive: () -> Boolean,
        onStage: (String) -> Unit,
    ): EncodedVoiceResult {
        val app = context.applicationContext
        val aux = LocalTtsCatalog.voiceCloneAuxiliary(app)
        val auxDir = LocalTtsCatalog.directory(app, aux)
        require(LocalTtsCatalog.installed(app, aux)) { "Dữ liệu nhân bản giọng chưa sẵn sàng." }
        val check: () -> Unit = {
            if (!isActive()) throw InterruptedException("Đã hủy xử lý.")
        }
        val range = VoiceReferenceRange.fromBounds(startSeconds.toString(), endSeconds.toString())
        range.requireWithinLimit(model.maxVoiceReferenceSeconds, "")
        onStage("Đang kiểm tra dữ liệu nhân bản…")
        for (file in aux.files) {
            if (RemoteModelPackage.hash(File(auxDir, file.path), check) != file.sha256) {
                File(auxDir, "installed").delete()
                throw IOException("Dữ liệu nhân bản không toàn vẹn.")
            }
        }
        onStage("Đang đọc đoạn mẫu âm thanh…")
        val reference = VoiceReferenceDecoder.decode(app, uri, range, check)
        val blockedGraph = LocalTtsCatalog.blockedCodecGraph(app, auxDir)
        val encoded = VieNeuVoiceEncoder(auxDir, check, blockedGraph)
            .encode(reference, denoise, onStage)
        check()
        onStage("Đang lưu bản nháp…")
        val draftId = ClonedVoiceStore.createDraft(app, encoded.speaker, encoded.codes, encoded.frames, model.upstreamRevision, encoded.selected)
        return EncodedVoiceResult(draftId = draftId, notes = encoded.preparationNotes)
    }
}
