package vn.nghetruyen.app.audio.localtts

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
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

data class ClonedVoiceImportResult(
    val importedCount: Int,
    val overwrittenCount: Int,
    val affectedIds: List<String>,
    val replacedIds: Map<String, String> = emptyMap(),
)

internal object ClonedVoiceStore {
    const val PROFILE_FORMAT = "turbo-v3-update-moss16-192-v1"
    const val UPSTREAM_REVISION = "61b85e3d937fbbacb387714180e8182823512523"

    private val monitor = Any()
    private val profiles = linkedMapOf<String, JSONObject>()
    private val keys = mutableMapOf<String, String>()

    fun cacheKey(context: Context, id: String): String = synchronized(monitor) {
        val path = file(context, id).absolutePath
        keys.getOrPut(path) {
            val voice = profile(context, id) ?: return@synchronized "missing"
            RemoteModelPackage.hash(voice.toString().toByteArray())
        }
    }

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
                    val bytes = AtomicFile(File(path)).readFully()
                    val encrypted = VoiceVault.isSealed(bytes)
                    val raw = if (encrypted) VoiceVault.decrypt("clone/$id", bytes) else bytes
                    val voice = JSONObject(raw.toString(Charsets.UTF_8))
                    require(voice.getString("id") == id && voice.getString("format") == PROFILE_FORMAT)
                    if (!encrypted) {
                        TurboVoiceConditioning.resolve(voice, true)
                        if (runCatching { write(context, id, voice) }.isFailure) {
                            return@synchronized voice.takeIf { it.optString("revision") == expectedRevision }
                        }
                    }
                    voice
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
        val bytes = VoiceVault.encrypt("clone/$id", value.toString().toByteArray(Charsets.UTF_8))
        val atomic = AtomicFile(target)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
        keys.remove(target.absolutePath)
        profiles.remove(target.absolutePath)
    }

    fun createDraft(
        context: Context,
        speaker: FloatArray,
        codes: IntArray,
        frames: Int,
        revision: String = UPSTREAM_REVISION,
        selected: IntRange? = null,
        sampling: VoiceSampling? = null,
        search: JSONObject? = null,
        balance: VoiceBalance? = null,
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
                if (sampling != null) put("tuning", CloneTrials.tuning(sampling, balance))
                if (search != null) put("clone_search", search)
                if (selected != null) {
                    require(!selected.isEmpty() && selected.first >= 0 && selected.last < frames && selected.count() <= 100)
                    put("best_range", JSONArray().put(selected.first).put(selected.last + 1))
                    put("best_range_v", TurboVoiceConditioning.BEST_RANGE_VERSION)
                }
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

    fun updateBestRange(
        context: Context,
        id: String,
        startFrame: Int,
        endFrame: Int,
        expectedRevision: String = UPSTREAM_REVISION,
    ) = synchronized(monitor) {
        val current = profile(context, id, expectedRevision) ?: return@synchronized
        val codes = current.optJSONArray("codes") ?: return@synchronized
        if (startFrame !in 0 until codes.length() ||
            endFrame !in (startFrame + 1)..codes.length() ||
            endFrame - startFrame > VieNeuTurboRuntime.CUSTOM_REFERENCE_FRAME_LIMIT
        ) {
            return@synchronized
        }
        val existing = current.optJSONArray("best_range")
        if (current.optInt("best_range_v", 0) == TurboVoiceConditioning.BEST_RANGE_VERSION &&
            existing != null && existing.length() == 2 &&
            existing.optInt(0, -1) == startFrame && existing.optInt(1, -1) == endFrame
        ) {
            return@synchronized
        }
        val copy = JSONObject(current.toString())
        copy.put("best_range", JSONArray().put(startFrame).put(endFrame))
        copy.put("best_range_v", TurboVoiceConditioning.BEST_RANGE_VERSION)
        write(context, id, copy)
    }

    fun discardDraft(context: Context, id: String) = synchronized(monitor) {
        if (profile(context, id)?.optBoolean("saved") == false) {
            remove(context, id)
        }
    }

    fun remove(context: Context, id: String) = synchronized(monitor) {
        val target = file(context, id)
        keys.remove(target.absolutePath)
        profiles.remove(target.absolutePath)
        AtomicFile(target).delete()
        if (target.exists() || File(target.path + ".bak").exists()) throw IOException("Không xóa được giọng đã lưu.")
    }

    fun exportVoiceJson(
        context: Context,
        id: String,
        expectedRevision: String = UPSTREAM_REVISION,
    ): String = synchronized(monitor) {
        val obj = profile(context, id, expectedRevision)?.takeIf { it.optBoolean("saved") }
            ?: throw IOException("Không tìm thấy giọng cần xuất.")
        JSONObject().apply {
            put("kind", EXPORT_KIND)
            put("version", EXPORT_VERSION)
            put("voices", JSONArray().put(JSONObject(obj.toString())))
        }.toString()
    }

    fun exportAllJson(
        context: Context,
        expectedRevision: String = UPSTREAM_REVISION,
    ): String = synchronized(monitor) {
        val entries = listSaved(context, expectedRevision)
        if (entries.isEmpty()) {
            throw IOException("Chưa có giọng nhân bản nào để xuất.")
        }
        val array = JSONArray()
        for (entry in entries) {
            val obj = profile(context, entry.id, expectedRevision)
            if (obj != null && obj.optBoolean("saved")) {
                array.put(JSONObject(obj.toString()))
            }
        }
        if (array.length() == 0) {
            throw IOException("Chưa có giọng nhân bản nào để xuất.")
        }
        JSONObject().apply {
            put("kind", EXPORT_KIND)
            put("version", EXPORT_VERSION)
            put("voices", array)
        }.toString()
    }

    internal fun parseExportedVoices(
        json: String,
        expectedRevision: String = UPSTREAM_REVISION,
        reservedNames: Set<String> = emptySet(),
        existing: List<ClonedVoice> = emptyList(),
    ): List<JSONObject> {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) {
            throw IOException("Tệp giọng nói trống.")
        }
        val rawList = ArrayList<JSONObject>()
        try {
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: throw IOException("Tệp giọng nói không hợp lệ.")
                    rawList.add(item)
                }
            } else {
                val root = JSONObject(trimmed)
                val voicesArray = root.optJSONArray("voices")
                if (root.optString("kind") == "meridian-default-voices") {
                    rawList.addAll(VoiceTransfer.copies(root, reservedNames, existing))
                } else if (voicesArray != null) {
                    for (i in 0 until voicesArray.length()) {
                        val item = voicesArray.optJSONObject(i) ?: throw IOException("Tệp giọng nói không hợp lệ.")
                        rawList.add(item)
                    }
                } else {
                    rawList.add(root)
                }
            }
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            throw IOException("Tệp không đúng định dạng giọng nhân bản.")
        }
        if (rawList.isEmpty()) {
            throw IOException("Tệp không có giọng nhân bản nào.")
        }
        val reservedLower = reservedNames.map { it.trim().lowercase(Locale.ROOT) }.toSet()
        val dedupById = LinkedHashMap<String, JSONObject>()
        val idByNameLower = HashMap<String, String>()
        for (item in rawList) {
            val copy = validateImportedVoice(item, expectedRevision, reservedLower)
            val id = copy.getString("id")
            val nameLower = copy.getString("name").lowercase(Locale.ROOT)
            val previousSameNameId = idByNameLower[nameLower]
            if (previousSameNameId != null && previousSameNameId != id) {
                dedupById.remove(previousSameNameId)
            }
            val previousSameId = dedupById[id]
            if (previousSameId != null) {
                idByNameLower.remove(previousSameId.getString("name").lowercase(Locale.ROOT))
            }
            dedupById[id] = copy
            idByNameLower[nameLower] = id
        }
        return dedupById.values.toList()
    }

    private fun validateImportedVoice(
        obj: JSONObject,
        expectedRevision: String,
        reservedLower: Set<String>,
    ): JSONObject {
        val id = obj.optString("id", "")
        val name = obj.optString("name", "").trim()
        val format = obj.optString("format", "")
        val revision = obj.optString("revision", "")
        if (!isCustom(id) || format != PROFILE_FORMAT || revision != expectedRevision) {
            throw IOException("Tệp giọng nói không tương thích với phiên bản hiện tại.")
        }
        if (name.isEmpty() || name.length > 60 || name.any { Character.isISOControl(it) }) {
            throw IOException("Tên giọng trong tệp không hợp lệ.")
        }
        if (name.lowercase(Locale.ROOT) in reservedLower) {
            throw IOException("Tên giọng \"$name\" trùng với giọng mặc định.")
        }
        val speaker = obj.optJSONArray("speaker_emb")
        if (speaker == null || speaker.length() != 192) {
            throw IOException("Dữ liệu giọng \"$name\" không hợp lệ.")
        }
        var anyNonZero = false
        for (i in 0 until 192) {
            val v = speaker.optDouble(i, Double.NaN)
            if (!v.isFinite()) throw IOException("Dữ liệu giọng \"$name\" bị hỏng.")
            if (v != 0.0) anyNonZero = true
        }
        if (!anyNonZero) {
            throw IOException("Dữ liệu giọng \"$name\" không hợp lệ.")
        }
        val codes = obj.optJSONArray("codes")
        if (codes == null || codes.length() !in 1..375) {
            throw IOException("Dữ liệu âm thanh của giọng \"$name\" không hợp lệ.")
        }
        for (f in 0 until codes.length()) {
            val row = codes.optJSONArray(f)
            if (row == null || row.length() != 16) {
                throw IOException("Dữ liệu âm thanh của giọng \"$name\" bị hỏng.")
            }
            for (c in 0 until 16) {
                val token = row.optInt(c, -1)
                if (token !in 0..1023) {
                    throw IOException("Dữ liệu âm thanh của giọng \"$name\" bị hỏng.")
                }
            }
        }
        if (obj.has("tuning")) {
            try {
                val decoded = TurboVoiceConditioning.resolve(obj, true)
                require(!obj.has("best_range") || decoded.hasBestRange)
            } catch (e: Exception) {
                throw IOException("Cấu hình giọng không hợp lệ.", e)
            }
        }
        val copy = JSONObject(obj.toString())
        copy.put("name", name)
        copy.put("saved", true)
        if (!copy.has("createdAt") || copy.optLong("createdAt", 0L) <= 0L) {
            copy.put("createdAt", System.currentTimeMillis())
        }
        val bestRange = copy.optJSONArray("best_range")
        val bestRangeVersion = copy.optInt("best_range_v", 0)
        if (bestRange != null) {
            val s = if (bestRange.length() == 2) bestRange.optInt(0, -1) else -1
            val e = if (bestRange.length() == 2) bestRange.optInt(1, -1) else -1
            if (bestRangeVersion != TurboVoiceConditioning.BEST_RANGE_VERSION ||
                s !in 0 until codes.length() ||
                e !in (s + 1)..codes.length() ||
                e - s > VieNeuTurboRuntime.CUSTOM_REFERENCE_FRAME_LIMIT
            ) {
                copy.remove("best_range")
                copy.remove("best_range_v")
            }
        } else {
            copy.remove("best_range_v")
        }
        return copy
    }

    @Throws(IOException::class)
    fun createPreviewDraftFromExportJson(
        context: Context,
        json: String,
        expectedRevision: String = UPSTREAM_REVISION,
    ): String = synchronized(monitor) {
        val validated = parseExportedVoices(json, expectedRevision, emptySet(), emptyList())
        val copy = JSONObject(validated.first().toString())
        val id = "custom_" + UUID.randomUUID().toString().replace("-", "")
        copy.put("id", id)
        copy.put("saved", false)
        copy.put("name", "")
        write(context, id, copy)
        id
    }

    @Throws(IOException::class)
    fun importVoicesJson(
        context: Context,
        json: String,
        reservedNames: Set<String> = emptySet(),
        expectedRevision: String = UPSTREAM_REVISION,
    ): ClonedVoiceImportResult = synchronized(monitor) {
        val existingList = listSaved(context, expectedRevision)
        val validated = parseExportedVoices(json, expectedRevision, reservedNames, existingList)
        val existingById = existingList.associateByTo(HashMap()) { it.id }
        val existingByNameLower = existingList.associateByTo(HashMap()) { it.name.lowercase(Locale.ROOT) }
        var overwritten = 0
        val affectedIds = LinkedHashSet<String>()
        val replacedIds = LinkedHashMap<String, String>()
        for (copy in validated) {
            val id = copy.getString("id")
            val name = copy.getString("name")
            val nameLower = name.lowercase(Locale.ROOT)
            val matchById = existingById[id]
            val matchByName = existingByNameLower[nameLower]
            if (matchById != null || matchByName != null) {
                overwritten++
            }
            write(context, id, copy)
            if (matchByName != null && matchByName.id != id) {
                remove(context, matchByName.id)
                affectedIds.add(matchByName.id)
                replacedIds[matchByName.id] = id
                existingById.remove(matchByName.id)
                existingByNameLower.remove(nameLower)
            }
            if (matchById != null) {
                existingByNameLower.remove(matchById.name.lowercase(Locale.ROOT))
            }
            affectedIds.add(id)
            val entry = ClonedVoice(
                id = id,
                name = name,
                revision = expectedRevision,
                createdAt = copy.optLong("createdAt"),
            )
            existingById[id] = entry
            existingByNameLower[nameLower] = entry
        }
        ClonedVoiceImportResult(
            importedCount = validated.size,
            overwrittenCount = overwritten,
            affectedIds = affectedIds.toList(),
            replacedIds = replacedIds,
        )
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
            if (runCatching { TurboVoiceConditioning.resolve(obj, true) }.isFailure) return@synchronized false
            val copy = JSONObject(obj.toString())
            copy.put("name", name)
            copy.put("saved", true)
            parsed[id] = copy
        }
        for ((id, obj) in parsed) {
            write(context, id, obj)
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

    private const val EXPORT_KIND = "meridian_cloned_voices"
    private const val EXPORT_VERSION = 1
}
