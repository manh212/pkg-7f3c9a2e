package vn.nghetruyen.app.audio.localtts

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Public facade over the ported local TTS runtime, Drive manifest downloader, and voice cloner
 * so `com.google.android.accessibility.talkback.aitts` can invoke all optimizations cleanly
 * without modifying internal visibility across the ported engine files.
 */
object TurboLocalTtsBridge {
    const val MODEL_LOW_ID = TurboInt8Variants.INT4_ID       // vieneu-turbo-int4
    const val MODEL_MEDIUM_ID = TurboInt8Variants.ROUND2_ID  // vieneu-turbo-int8-r2
    const val MODEL_HIGH_ID = TurboInt8Variants.FP32_ID      // vieneu-turbo-fp32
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

        fun prepareText(text: String): String = runtime.prepareText(text)

        suspend fun prepareVoice(voiceId: String) {
            runtime.prepareVoice(voiceId)
        }

        internal suspend fun synthesize(text: String, voiceId: String, metrics: NeuralTtsMetrics?, isCurrent: () -> Boolean): FloatArray {
            runtime.metrics = metrics
            runtime.isCurrent = isCurrent
            try {
                return runtime.synthesize(text, voiceId)
            } finally {
                runtime.isCurrent = null
                runtime.metrics = null
            }
        }

        override fun close() {
            runtime.close()
        }
    }

    fun isModelInstalled(context: Context, modelId: String): Boolean =
        LocalTtsCatalog.isRemoteInstalled(context, modelId)

    fun activeModel(context: Context, modelId: String): LocalTtsModel? {
        val base = LocalTtsCatalog.baseModels(context).firstOrNull { it.id == modelId } ?: return null
        return RemoteModelStore.active(context, base)
    }

    fun builtInVoices(context: Context): List<LocalModelVoice> {
        val first = LocalTtsCatalog.baseModels(context).firstOrNull() ?: return emptyList()
        return first.voices
    }

    fun defaultVoiceId(context: Context): String =
        LocalTtsCatalog.baseModels(context).firstOrNull()?.defaultVoice ?: "Ngọc Huyền"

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

    fun cleanStaleDrafts(context: Context) {
        ClonedVoiceStore.cleanStaleDrafts(context)
    }

    fun splitSpeech(text: String, maxChars: Int = 140): List<SpeechPiece> =
        TurboSpeechChunker.split(text, maxChars).map {
            SpeechPiece(it.text, it.boundary.pauseMillis)
        }

    internal fun splitNavigation(text: String, maximum: Int): List<SpeechPiece> {
        val pieces = splitSpeech(text, maximum)
        val first = pieces.firstOrNull() ?: return pieces
        if (first.text.length <= 48) return pieces
        val shorter = splitSpeech(first.text, 48)
        if (shorter.size < 2) return pieces
        val rest = shorter.drop(1).joinToString(" ") { it.text }
        return listOf(shorter.first(), first.copy(text = rest)) + pieces.drop(1)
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
        val activeContext = coroutineContext
        val base = LocalTtsCatalog.baseModels(context).firstOrNull { it.id == modelId }
            ?: throw IOException("Không tìm thấy cấu hình dữ liệu giọng nói.")
        val releases = LocalTtsRemoteModels.fetch(context, modelId) { activeContext.ensureActive() }
        val release = releases.firstOrNull { it.model.id == modelId }
            ?: throw IOException("Gói dữ liệu giọng nói chưa sẵn sàng trên máy chủ.")
        val current = RemoteModelStore.active(context, base)
        if (!release.requiresInstall(current)) {
            onProgress(100)
            return@withContext
        }
        val candidate = LocalTtsRemoteModels.stage(context, release, onProgress) { activeContext.ensureActive() }
        RemoteModelStore.activate(context, candidate, base)
        onProgress(100)
    }

    internal fun openRuntime(context: Context, model: LocalTtsModel, profile: LocalTtsRuntimeProfile): RuntimeHandle {
        val app = context.applicationContext
        require(profile.modelId == model.id && profile.modelRevision == model.revision)
        val directory = LocalTtsCatalog.directory(app, model)
        val projectionBytes = model.runtimeDefaults?.projectionPath
            ?.let { File(directory, it).takeIf(File::isFile)?.readBytes() }
            ?: app.assets.open(TurboInt8Variants.projectionAsset(model.id)).use { it.readBytes() }
        val runtime = VieNeuTurboRuntime(
            directory = directory,
            projectionGraph = projectionBytes,
            customVoice = { voiceId -> ClonedVoiceStore.profile(app, voiceId, model.upstreamRevision) },
            profile = profile,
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
        val aux = LocalTtsCatalog.voiceCloneAuxiliary(app)
        if (LocalTtsCatalog.installed(app, aux)) {
            LocalTtsCatalog.blockedCodecGraph(app, LocalTtsCatalog.directory(app, aux))
            onProgress(100)
            return@withContext
        }
        val directory = LocalTtsCatalog.directory(app, aux).apply { mkdirs() }
        File(directory, "installed").delete()
        val totalBytes = aux.bytes.coerceAtLeast(1L)
        var completed = 0L
        for (file in aux.files) {
            coroutineContext.ensureActive()
            val target = File(directory, file.path)
            if (target.isFile && target.length() == file.size &&
                RemoteModelPackage.hash(target) { coroutineContext.ensureActive() } == file.sha256
            ) {
                completed += file.size
                onProgress(((completed * 100L) / totalBytes).toInt().coerceIn(0, 99))
                continue
            }
            target.delete()
            target.parentFile?.mkdirs()
            val partial = File(directory, "${file.path}.part")
            if (partial.length() > file.size) partial.delete()
            var offset = partial.length()
            if (offset < file.size) {
                var currentUrl = file.url
                var conn: HttpURLConnection? = null
                try {
                    var code = -1
                    repeat(8) {
                        val c = URL(currentUrl).openConnection() as HttpURLConnection
                        c.instanceFollowRedirects = false
                        c.connectTimeout = 30_000
                        c.readTimeout = 25_000
                        c.setRequestProperty("Accept-Encoding", "identity")
                        if (offset > 0) c.setRequestProperty("Range", "bytes=$offset-")
                        code = c.responseCode
                        if (code in setOf(301, 302, 303, 307, 308)) {
                            val loc = c.getHeaderField("Location")
                            c.disconnect()
                            if (loc.isNullOrBlank()) throw IOException("Chuyển hướng không hợp lệ.")
                            currentUrl = URL(URL(currentUrl), loc).toString()
                        } else {
                            conn = c
                            return@repeat
                        }
                    }
                    val activeConn = conn ?: throw IOException("Quá nhiều lần chuyển hướng máy chủ.")
                    if (code != 200 && code != 206) throw IOException("Tải dữ liệu thất bại (HTTP $code).")
                    if (code == 200) {
                        offset = 0L
                        partial.delete()
                    }
                    var lastPct = -1
                    activeConn.inputStream.use { input ->
                        FileOutputStream(partial, offset > 0).use { output ->
                            val buf = ByteArray(128 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                offset += n
                                if (offset > file.size) throw IOException("Tệp vượt dung lượng dự kiến.")
                                output.write(buf, 0, n)
                                val pct = (((completed + offset) * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                            output.fd.sync()
                        }
                    }
                } finally {
                    conn?.disconnect()
                }
            }
            if (partial.length() != file.size) throw IOException("Tệp tải về chưa đầy đủ.")
            if (RemoteModelPackage.hash(partial) { coroutineContext.ensureActive() } != file.sha256) {
                partial.delete()
                throw IOException("Tệp tải về không khớp kiểm tra toàn vẹn.")
            }
            if (!partial.renameTo(target)) throw IOException("Không lưu được tệp dữ liệu.")
            completed += file.size
        }
        LocalTtsCatalog.blockedCodecGraph(app, directory)
        RemoteModelPackage.atomicWrite(File(directory, "installed"), aux.revision.toByteArray())
        onProgress(100)
    }

    fun probeAudioDurationSeconds(context: Context, uri: Uri): Double? =
        runCatching { VoiceReferenceDuration.read(context, uri) }.getOrNull()

    fun encodeClonedVoiceFromUri(
        context: Context,
        uri: Uri,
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
        val range = VoiceReferenceRange.fromBounds(String.format(java.util.Locale.US, "%.2f", startSeconds), String.format(java.util.Locale.US, "%.2f", endSeconds))
        range.requireWithinLimit(MAX_VOICE_REFERENCE_SECONDS, "")
        onStage("Đang đọc đoạn mẫu âm thanh…")
        val reference = VoiceReferenceDecoder.decode(app, uri, range, check)
        val blockedGraph = LocalTtsCatalog.blockedCodecGraph(app, auxDir)
        val encoded = VieNeuVoiceEncoder(auxDir, check, blockedGraph)
            .encode(reference, denoise, onStage)
        val draftId = ClonedVoiceStore.createDraft(app, encoded.speaker, encoded.codes, encoded.frames)
        return EncodedVoiceResult(draftId = draftId, notes = encoded.preparationNotes)
    }
}
