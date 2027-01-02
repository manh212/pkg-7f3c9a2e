package vn.nghetruyen.app.audio.localtts

import android.content.Context
import com.google.android.accessibility.talkback.licensing.ServerAssetVault
import com.google.android.accessibility.talkback.update.VpsDistribution
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal object DefaultVoicePack {
    private const val KIND = "meridian-default-voices"
    private const val CHANNEL = "beta"
    private const val LIMIT = 1024 * 1024
    private const val SCOPE = "defaults-v1-beta"
    private const val LEGACY_SIZE = 180332
    private const val LEGACY_HASH = "e1f13cd2c2e0d29fdab5e15bfd7a30f3d7b768e6132bb43dd2b853f8efefdce9"
    private const val REQUIRED_VERSION = 27L
    private const val REQUIRED_SHA256 = "0241e47645313c767c359cd3cd40a2f4d46ac2436ff92ef63349343147ffcc29"
    private val original = listOf("Ngọc Huyền", "Đức Trí")
    private val presetId = Regex("preset_[a-f0-9]{32}")
    private val updateLock = Any()
    private data class Pack(val path: File, val version: Long, val digest: String,
        val entries: List<LocalModelVoice>, val profiles: Map<String, String>) {
        val settings = mutableMapOf<String, VoiceTuning?>()
    }
    @Volatile private var loaded: Pack? = null

    private fun target(context: Context) = File(context.noBackupFilesDir, "voice-packs/defaults.v1")

    private fun unpack(file: File, encrypted: ByteArray): Pack {
        val index = JSONObject(VoiceVault.decrypt(SCOPE, encrypted).toString(Charsets.UTF_8))
        val voices = index.getJSONArray("voices")
        val profiles = linkedMapOf<String, String>()
        val entries = List(voices.length()) { i ->
            val v = voices.getJSONObject(i)
            val id = v.getString("id")
            profiles[id] = v.getString("sealed")
            LocalModelVoice(id, v.getString("name"))
        }
        return Pack(file, index.getLong("version"), index.getString("digest"), entries, profiles)
    }

    private fun current(context: Context): Pack? {
        val file = target(context)
        loaded?.takeIf { it.path == file }?.let { return it }
        if (!file.isFile) return null
        return synchronized(this) {
            loaded?.takeIf { it.path == file } ?: runCatching {
                require(file.length() in 1..(LIMIT * 3L))
                unpack(file, file.readBytes()).also { loaded = it }
            }.getOrNull()
        }
    }

    fun available(context: Context, directory: File): Boolean =
        loaded?.path == target(context) || target(context).isFile || File(directory, "voices.json").isFile

    fun tuning(context: Context, id: String): VoiceTuning? {
        val pack = current(context) ?: return null
        return synchronized(pack) {
            if (id !in pack.settings && id in pack.profiles) {
                val bytes = Base64.getDecoder().decode(pack.profiles.getValue(id))
                val data = VoiceVault.decrypt("$SCOPE/${pack.version}/$id", bytes)
                pack.settings[id] = VoiceTuning.parse(JSONObject(data.toString(Charsets.UTF_8)))
            }
            pack.settings[id]
        }
    }

    fun cacheRevision(): String = loaded?.digest ?: LEGACY_HASH

    fun entries(context: Context): List<LocalModelVoice>? = current(context)?.entries

    internal fun validate(json: JSONObject, version: Long): List<JSONObject> {
        require(json.getString("kind") == KIND && json.getLong("version") == version)
        require(json.getString("revision") == ClonedVoiceStore.UPSTREAM_REVISION)
        val tuned = json.has("tuning_version")
        if (tuned) require(json.get("tuning_version") == 1)
        val array = json.getJSONArray("voices")
        require(array.length() in 2..128)
        val ids = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        val result = List(array.length()) { i ->
            val voice = array.getJSONObject(i)
            val id = voice.getString("id")
            val name = voice.getString("name")
            require(if (id in original) name == id else presetId.matches(id))
            require(name.isNotBlank() && name == name.trim() && name.length <= 60 && name.none { Character.isISOControl(it) })
            require(ids.add(id) && names.add(name.lowercase(Locale.ROOT)))
            require(voice.has("tuning") == tuned)
            val profile = TurboVoiceConditioning.resolve(voice, false)
            if (tuned && (voice.has("best_range") || voice.has("best_range_v"))) require(profile.hasBestRange)
            voice
        }
        require(ids.containsAll(original))
        return result
    }

    private fun install(context: Context, version: Long, digest: String, voices: List<JSONObject>): Set<String> {
        val rows = JSONArray()
        for (voice in voices) {
            val id = voice.getString("id")
            val ciphertext = VoiceVault.encrypt("$SCOPE/$version/$id", voice.toString().toByteArray())
            rows.put(JSONObject().put("id", id).put("name", voice.getString("name"))
                .put("sealed", Base64.getEncoder().encodeToString(ciphertext)))
        }
        val index = JSONObject().put("version", version).put("digest", digest).put("voices", rows)
        val bytes = VoiceVault.encrypt(SCOPE, index.toString().toByteArray())
        val file = target(context)
        val candidate = unpack(file, bytes)
        return synchronized(this) {
            val old = current(context)
            if (old != null && (old.version > version || (old.version == version &&
                    (old.digest == digest || !satisfiesMinimum(version, digest))))) return@synchronized emptySet()
            RemoteModelPackage.atomicWrite(file, bytes)
            loaded = candidate
            old?.profiles?.keys.orEmpty() + candidate.profiles.keys
        }
    }

    private fun read(context: Context, path: String, limit: Int): ByteArray {
        val url = "https://vps.meridian.local/api/v1/assets/$path"
        val connection = ServerAssetVault.openVpsAssetConnection(context, url)
        try {
            connection.useCaches = false
            connection.setRequestProperty("Cache-Control", "no-cache, no-store")
            connection.connectTimeout = 8000
            connection.readTimeout = 15000
            if (connection.responseCode != 200) throw IOException("Không tải được gói giọng mặc định.")
            return connection.inputStream.use { stream ->
                val buffer = ByteArray(16384)
                val output = ByteArrayOutputStream()
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    require(output.size() + n <= limit)
                    output.write(buffer, 0, n)
                }
                output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    internal fun descriptor(doc: JSONObject): Pair<Long, String> {
        require(doc.getString("kind") == KIND && doc.getString("channel") == CHANNEL)
        require(doc.getLong("size") in 1..LIMIT.toLong())
        val version = doc.getLong("version")
        val digest = doc.getString("sha256")
        require(version in 1..999999999999L && digest.matches(Regex("[a-f0-9]{64}")))
        return version to digest
    }

    internal fun satisfiesMinimum(version: Long, digest: String): Boolean =
        version > REQUIRED_VERSION || (version == REQUIRED_VERSION && digest == REQUIRED_SHA256)

    fun hasLocalPack(context: Context): Boolean = current(context) != null

    fun clearCache() {
        synchronized(this) {
            loaded = null
        }
    }

    private fun latest(context: Context): JSONObject =
        VpsDistribution.verifyEnvelope(read(context, "pack/aitts/defaults-$CHANNEL.json", 16384).toString(Charsets.UTF_8))

    internal fun matches(version: Long, digest: String, advertised: Pair<Long, String>): Boolean =
        satisfiesMinimum(version, digest) && advertised.first == version && advertised.second == digest

    fun refresh(context: Context): Set<String> = synchronized(updateLock) {
        val previous = current(context)
        val meta = latest(context)
        val advertised = descriptor(meta)
        val (version, digest) = advertised
        require(satisfiesMinimum(version, digest))
        if (previous != null && matches(previous.version, previous.digest, advertised)) {
            return@synchronized emptySet()
        }
        require(previous == null || previous.version < version ||
            previous.version == version && !satisfiesMinimum(previous.version, previous.digest))
        val raw = read(context, "pack/aitts/defaults-$CHANNEL.bin", meta.getInt("size"))
        require(raw.size == meta.getInt("size") && RemoteModelPackage.hash(raw) == digest)
        val document = JSONObject(raw.toString(Charsets.UTF_8))
        require(document.has("tuning_version"))
        val voices = validate(document, version)
        require(descriptor(latest(context)) == advertised)
        val changed = install(context, version, digest, voices)
        val installed = requireNotNull(current(context))
        require(matches(installed.version, installed.digest, advertised))
        runCatching { removeLegacy(context) }
        changed
    }

    private fun removeLegacy(context: Context) {
        for (model in LocalTtsCatalog.baseModels(context)) {
            RemoteModelStore.root(context, model.id).listFiles().orEmpty().forEach { folder ->
                if (File(folder, "installed").isFile) {
                    val previous = File(folder, "voices.json")
                    if (previous.length() == LEGACY_SIZE.toLong() && RemoteModelPackage.hash(previous) == LEGACY_HASH) previous.delete()
                }
            }
        }
    }

    @Synchronized
    fun migrate(context: Context, directory: File) {
        if (current(context) != null) return
        val file = File(directory, "voices.json")
        if (!file.isFile || file.length() != LEGACY_SIZE.toLong()) return
        installLegacy(context, file.readBytes())
    }

    internal fun legacyVoices(bytes: ByteArray): List<JSONObject> {
        require(bytes.size == LEGACY_SIZE && RemoteModelPackage.hash(bytes) == LEGACY_HASH)
        val presets = JSONObject(bytes.toString(Charsets.UTF_8)).getJSONObject("presets")
        return original.map { id ->
            presets.getJSONObject(id).put("name", id).put("id", id).also { TurboVoiceConditioning.resolve(it, false) }
        }
    }

    private fun installLegacy(context: Context, bytes: ByteArray): Set<String> {
        val changed = install(context, 0, LEGACY_HASH, legacyVoices(bytes))
        runCatching { removeLegacy(context) }
        return changed
    }

    fun profile(context: Context, id: String, revision: String): JSONObject {
        require(revision == ClonedVoiceStore.UPSTREAM_REVISION)
        val pack = requireNotNull(current(context))
        val bytes = Base64.getDecoder().decode(requireNotNull(pack.profiles[id]))
        return JSONObject(VoiceVault.decrypt("$SCOPE/${pack.version}/$id", bytes).toString(Charsets.UTF_8))
    }
}
