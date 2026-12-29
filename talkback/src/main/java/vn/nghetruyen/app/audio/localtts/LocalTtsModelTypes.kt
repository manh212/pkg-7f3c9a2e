package vn.nghetruyen.app.audio.localtts

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

internal data class LocalModelFile(
    val path: String,
    val url: String,
    val size: Long,
    val sha256: String,
    val assetPath: String? = null,
)

data class LocalModelVoice(val id: String, val name: String)

data class LocalTtsModel internal constructor(
    val id: String,
    val engine: String,
    val name: String,
    val revision: String,
    val defaultVoice: String,
    val sampleRate: Int,
    val voices: List<LocalModelVoice>,
    internal val files: List<LocalModelFile>,
    val familyId: String,
    val familyName: String,
    val variantLabel: String,
    val upstreamRevision: String = revision,
    val remoteRelease: Long = 0,
    internal val runtimeDefaults: RemoteRuntimeDefaults? = null,
    val maxVoiceReferenceSeconds: Int = 30,
) {
    val bytes: Long get() = files.sumOf { it.size }
}

internal object RemovedLocalTtsModels {
    val ids = setOf("vieneu-turbo-gguf-q8", "vieneu-turbo-int8-optimized", "vieneu-turbo-int8-r2")
}

object LocalTtsCatalog {
    const val CATALOG_ASSET = "aitts/catalog.json"
    const val VOICE_CLONE_ASSET = "aitts/voice_clone.json"
    const val BLOCKED_CODEC_ASSET = "aitts/moss_audio_tokenizer_encode_blocked.onnx"
    const val BLOCKED_CODEC_SHA256 = "0a13078c77036e8a1fc496496aa55e19729d19bea33c62194f5f08a9003ac65e"

    @Volatile private var loaded: List<LocalTtsModel>? = null
    @Volatile private var cloneAuxCache: LocalTtsModel? = null

    fun models(context: Context): List<LocalTtsModel> =
        baseModels(context).map { RemoteModelStore.active(context, it) ?: it }

    internal fun baseModels(context: Context): List<LocalTtsModel> = loaded ?: synchronized(this) {
        loaded ?: context.applicationContext.assets.open(CATALOG_ASSET).bufferedReader().use { reader ->
            val array = JSONObject(reader.readText()).getJSONArray("models")
            List(array.length()) { index ->
                val model = array.getJSONObject(index)
                val voices = model.getJSONArray("voices")
                val files = model.getJSONArray("files")
                LocalTtsModel(
                    id = model.getString("id"),
                    engine = model.getString("engine"),
                    name = model.getString("name"),
                    revision = model.getString("revision"),
                    defaultVoice = model.getString("defaultVoice"),
                    sampleRate = model.getInt("sampleRate"),
                    voices = List(voices.length()) {
                        val v = voices.getJSONObject(it)
                        LocalModelVoice(v.getString("id"), v.getString("name"))
                    },
                    files = List(files.length()) {
                        val f = files.getJSONObject(it)
                        LocalModelFile(
                            path = f.getString("path"),
                            url = f.getString("url"),
                            size = f.getLong("size"),
                            sha256 = f.getString("sha256"),
                            assetPath = f.optString("assetPath").takeIf { s -> s.isNotBlank() },
                        )
                    },
                    familyId = model.optString("familyId", model.getString("id")),
                    familyName = model.optString("familyName", model.getString("name")),
                    variantLabel = model.optString("variantLabel", "ONNX"),
                    upstreamRevision = model.optString("upstreamRevision", model.getString("revision")),
                    maxVoiceReferenceSeconds = model.optInt("maxVoiceReferenceSeconds", 30)
                        .also { require(it in 3..30) },
                )
            }
        }.also { loaded = it }
    }

    internal fun voiceCloneAuxiliary(context: Context): LocalTtsModel =
        cloneAuxCache ?: synchronized(this) {
            cloneAuxCache ?: context.applicationContext.assets.open(VOICE_CLONE_ASSET)
                .bufferedReader()
                .use { reader ->
                    val json = JSONObject(reader.readText())
                    val files = json.getJSONArray("files")
                    LocalTtsModel(
                        id = "vieneu-turbo-cloning",
                        engine = "local:vieneu-turbo-cloning",
                        name = "Voice cloning",
                        revision = json.getString("revision"),
                        defaultVoice = "",
                        sampleRate = 48_000,
                        voices = emptyList(),
                        files = List(files.length()) { i ->
                            val f = files.getJSONObject(i)
                            LocalModelFile(
                                path = f.getString("path"),
                                url = f.getString("url"),
                                size = f.getLong("size"),
                                sha256 = f.getString("sha256"),
                            )
                        },
                        familyId = "vieneu-turbo-cloning",
                        familyName = "Voice cloning",
                        variantLabel = "FP32",
                    )
                }.also { cloneAuxCache = it }
        }

    fun findById(context: Context, id: String): LocalTtsModel? =
        models(context).firstOrNull { it.id == id }

    fun directory(context: Context, model: LocalTtsModel): File =
        File(context.applicationContext.noBackupFilesDir, "local-tts/${model.id}/${model.revision}")

    fun installed(context: Context, model: LocalTtsModel): Boolean {
        val dir = directory(context, model)
        if (!File(dir, "installed").isFile) return false
        return model.files.all { file ->
            val f = File(dir, file.path)
            f.isFile && f.length() == file.size
        }
    }

    fun isRemoteInstalled(context: Context, modelId: String): Boolean {
        val base = baseModels(context).firstOrNull { it.id == modelId } ?: return false
        return RemoteModelStore.active(context, base) != null
    }

    fun blockedCodecGraph(context: Context, directory: File): File {
        val output = File(directory, "codec/moss_audio_tokenizer_encode_blocked.onnx")
        if (output.isFile && RemoteModelPackage.hash(output) == BLOCKED_CODEC_SHA256) return output
        output.parentFile?.mkdirs()
        val atomic = AtomicFile(output)
        val stream = atomic.startWrite()
        try {
            com.google.android.accessibility.talkback.licensing.ServerAssetVault.openAsset(
                context.applicationContext, "aitts", "moss_audio_tokenizer_encode_blocked.onnx", "aitts_voice"
            ).use { it.copyTo(stream) }
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            atomic.failWrite(stream)
            throw error
        }
        require(RemoteModelPackage.hash(output) == BLOCKED_CODEC_SHA256) {
            "Bộ mã hóa mẫu không toàn vẹn. Hãy cài lại ứng dụng."
        }
        return output
    }
}

data class ClonedVoice(
    val id: String,
    val name: String,
    val revision: String,
    val createdAt: Long = 0L,
)

internal object ClonedVoiceStore {
    const val PROFILE_FORMAT = "turbo-v3-update-moss16-192-v1"
    const val UPSTREAM_REVISION = "61b85e3d937fbbacb387714180e8182823512523"

    private val monitor = Any()
    private val profiles = linkedMapOf<String, JSONObject>()

    fun directory(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, "cloned-voices/turbo-v3-update")
            .apply { mkdirs() }

    fun isCustom(id: String): Boolean = id.matches(Regex("custom_[a-f0-9]{32}"))

    private fun file(context: Context, id: String): File {
        require(isCustom(id)) { "Mã giọng không hợp lệ." }
        return File(directory(context), "$id.json")
    }

    fun profile(context: Context, id: String, expectedRevision: String = UPSTREAM_REVISION): JSONObject? =
        synchronized(monitor) {
            if (!isCustom(id)) return@synchronized null
            val path = file(context, id).absolutePath
            val loaded = profiles[path]
                ?: runCatching {
                    JSONObject(AtomicFile(File(path)).openRead().bufferedReader().use { it.readText() })
                }.getOrNull()?.also { value ->
                    profiles[path] = value
                    while (profiles.size > 16) profiles.remove(profiles.keys.first())
                }
            loaded?.takeIf {
                it.optString("revision") == expectedRevision &&
                    it.optString("format") == PROFILE_FORMAT
            }
        }

    fun listSaved(context: Context, expectedRevision: String = UPSTREAM_REVISION): List<ClonedVoice> =
        synchronized(monitor) {
            directory(context).listFiles().orEmpty()
                .filter { it.extension == "json" && isCustom(it.nameWithoutExtension) }
                .mapNotNull { f ->
                    profile(context, f.nameWithoutExtension, expectedRevision)
                        ?.takeIf { it.optBoolean("saved") }
                        ?.let {
                            ClonedVoice(
                                id = f.nameWithoutExtension,
                                name = it.getString("name"),
                                revision = it.getString("revision"),
                                createdAt = it.optLong("createdAt"),
                            )
                        }
                }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
        }

    private fun write(context: Context, id: String, value: JSONObject) {
        val target = file(context, id)
        val atomic = AtomicFile(target)
        val output = atomic.startWrite()
        try {
            output.write(value.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
        profiles.remove(target.absolutePath)
    }

    fun createDraft(
        context: Context,
        speaker: FloatArray,
        codes: IntArray,
        frames: Int,
        revision: String = UPSTREAM_REVISION,
    ): String = synchronized(monitor) {
        val id = "custom_" + UUID.randomUUID().toString().replace("-", "")
        val rows = JSONArray()
        for (frame in 0 until frames) {
            rows.put(JSONArray(List(16) { codes[frame * 16 + it] }))
        }
        write(
            context,
            id,
            JSONObject().apply {
                put("format", PROFILE_FORMAT)
                put("revision", revision)
                put("id", id)
                put("name", "Giọng mới")
                put("saved", false)
                put("createdAt", System.currentTimeMillis())
                put("speaker_emb", JSONArray(speaker.toList()))
                put("codes", rows)
            },
        )
        id
    }

    fun saveDraft(context: Context, id: String, name: String) = synchronized(monitor) {
        val value = JSONObject(
            requireNotNull(profile(context, id)) { "Không tìm thấy hồ sơ giọng." }.toString()
        )
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Hãy nhập tên giọng." }
        value.put("name", trimmed)
        value.put("saved", true)
        write(context, id, value)
    }

    fun renameSaved(context: Context, id: String, newName: String) = synchronized(monitor) {
        val value = JSONObject(
            requireNotNull(profile(context, id)) { "Không tìm thấy giọng cần đổi tên." }.toString()
        )
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty()) { "Hãy nhập tên giọng." }
        value.put("name", trimmed)
        write(context, id, value)
    }

    fun discardDraft(context: Context, id: String) = synchronized(monitor) {
        if (profile(context, id)?.optBoolean("saved") == false) {
            remove(context, id)
        }
    }

    fun remove(context: Context, id: String) = synchronized(monitor) {
        val target = file(context, id)
        profiles.remove(target.absolutePath)
        AtomicFile(target).delete()
    }

    fun backupJson(context: Context, expectedRevision: String = UPSTREAM_REVISION): String =
        synchronized(monitor) {
            val array = JSONArray()
            directory(context).listFiles().orEmpty()
                .filter { it.extension == "json" && isCustom(it.nameWithoutExtension) }
                .sortedBy { it.name }
                .forEach { f ->
                    val obj = profile(context, f.nameWithoutExtension, expectedRevision)
                    if (obj != null && obj.optBoolean("saved")) {
                        array.put(JSONObject(obj.toString()))
                    }
                }
            array.toString()
        }

    fun restoreBackup(
        context: Context,
        json: String,
        merge: Boolean = false,
        expectedRevision: String = UPSTREAM_REVISION,
    ): Boolean = synchronized(monitor) {
        val array = try {
            JSONArray(json)
        } catch (_: Exception) {
            return@synchronized false
        }
        val parsed = LinkedHashMap<String, JSONObject>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: return@synchronized false
            val id = obj.optString("id", "")
            val name = obj.optString("name", "").trim()
            val format = obj.optString("format", "")
            val revision = obj.optString("revision", "")
            val speaker = obj.optJSONArray("speaker_emb")
            val codes = obj.optJSONArray("codes")
            if (!isCustom(id) || name.isEmpty() || format != PROFILE_FORMAT ||
                revision != expectedRevision || speaker == null || speaker.length() == 0 ||
                codes == null || codes.length() == 0
            ) {
                return@synchronized false
            }
            val copy = JSONObject(obj.toString())
            copy.put("name", name)
            copy.put("saved", true)
            parsed[id] = copy
        }
        if (!merge) {
            directory(context).listFiles().orEmpty()
                .filter { it.extension == "json" && isCustom(it.nameWithoutExtension) }
                .forEach { f ->
                    val existing = profile(context, f.nameWithoutExtension, expectedRevision)
                    if (existing?.optBoolean("saved") == true && f.nameWithoutExtension !in parsed) {
                        remove(context, f.nameWithoutExtension)
                    }
                }
        }
        for ((id, obj) in parsed) {
            write(context, id, obj)
        }
        true
    }

    fun cleanStaleDrafts(context: Context) = synchronized(monitor) {
        val now = System.currentTimeMillis()
        directory(context).listFiles().orEmpty()
            .filter { it.extension == "json" && isCustom(it.nameWithoutExtension) }
            .forEach { f ->
                profile(context, f.nameWithoutExtension)?.let { obj ->
                    if (!obj.optBoolean("saved") && now - obj.optLong("createdAt") > 86_400_000L) {
                        remove(context, f.nameWithoutExtension)
                    }
                }
            }
    }
}
