package vn.nghetruyen.app.audio.localtts

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import org.json.JSONObject

internal object VoiceTransfer {
    private const val LIMIT = 1024 * 1024
    private val entry = Regex("aitts/presets/voices-beta-([1-9][0-9]{0,11})-([a-f0-9]{64})[.]json")

    fun decode(bytes: ByteArray): String {
        if (bytes.size < 2 || bytes[0].toInt() != 80 || bytes[1].toInt() != 75) {
            return bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        }
        try {
            require(bytes.size in 22..2 * LIMIT)
            val index = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val end = bytes.size - 22
            require(index.getInt(end) == 0x06054b50 && index.getInt(end + 4) == 0)
            require(index.getInt(end + 8) == 0x00010001 && index.getShort(end + 20).toInt() == 0)
            val offset = index.getInt(end + 16)
            require(offset in 1..end - 46 && index.getInt(end + 12) == end - offset)
            require(index.getInt(offset) == 0x02014b50 && index.getInt(offset + 42) == 0)
            return ZipInputStream(bytes.inputStream()).use { zip ->
                val file = requireNotNull(zip.nextEntry)
                val match = requireNotNull(entry.matchEntire(file.name))
                require(!file.isDirectory && file.size <= LIMIT)
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16384)
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    require(count <= LIMIT - out.size())
                    out.write(buffer, 0, count)
                }
                require(zip.nextEntry == null)
                val data = out.toByteArray()
                require(index.getInt(offset + 24) == data.size)
                require(index.getInt(offset + 16) == file.crc.toInt())
                require(RemoteModelPackage.hash(data) == match.groupValues[2])
                val text = data.toString(Charsets.UTF_8)
                DefaultVoicePack.validate(JSONObject(text), match.groupValues[1].toLong())
                text
            }
        } catch (e: Exception) {
            throw IOException("Gói giọng bị lỗi hoặc không tương thích.", e)
        }
    }

    fun copies(pack: JSONObject, reserved: Set<String>, existing: List<ClonedVoice>): List<JSONObject> {
        val version = pack.getLong("version")
        require(version in 1..999999999999L)
        val voices = DefaultVoicePack.validate(pack, version)
        val names = (reserved + existing.map { it.name }).mapTo(hashSetOf()) { it.lowercase(Locale.ROOT) }
        val prior = existing.associateBy { it.id }
        return voices.map { source ->
            val original = source.getString("id")
            val uuid = UUID.nameUUIDFromBytes("meridian-preset-copy/$original".toByteArray())
            val id = "custom_" + uuid.toString().replace("-", "")
            val label = source.getString("name")
            val old = prior[id]?.name
            var name = old ?: label.take(48).trimEnd() + " (bản nhập)"
            var index = 1
            while (name != old && name.lowercase(Locale.ROOT) in names) {
                name = label.take(42).trimEnd() + " (bản nhập ${++index})"
            }
            names.add(name.lowercase(Locale.ROOT))
            JSONObject(source.toString()).apply {
                put("id", id)
                put("name", name)
                put("preset_source", original)
                put("format", ClonedVoiceStore.PROFILE_FORMAT)
                put("revision", pack.getString("revision"))
                put("saved", true)
            }
        }
    }
}
