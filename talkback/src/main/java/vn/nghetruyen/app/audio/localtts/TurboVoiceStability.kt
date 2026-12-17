package vn.nghetruyen.app.audio.localtts

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal object TurboVoiceStability {
    fun seed(conditioningIdentity: String, phoneIds: LongArray, attempt: Int = 0): Long {
        require(attempt in 0..2)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("vieneu-turbo-stable-clone-v2".toByteArray(Charsets.UTF_8))
        digest.update(conditioningIdentity.toByteArray(Charsets.UTF_8))
        digest.update(ByteBuffer.allocate(4).putInt(attempt).array())
        val buffer = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
        for (id in phoneIds) {
            buffer.clear(); buffer.putLong(id); digest.update(buffer.array())
        }
        return ByteBuffer.wrap(digest.digest(), 0, 8).order(ByteOrder.BIG_ENDIAN).long
    }

    fun seed(voice: String, profileVersion: String, phoneIds: LongArray): Long {
        val digest = MessageDigest.getInstance("SHA-256")
        fun field(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        field("vieneu-turbo-stable-clone-v1")
        field(voice)
        field(profileVersion)
        val buffer = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
        for (id in phoneIds) {
            buffer.clear()
            buffer.putLong(id)
            digest.update(buffer.array())
        }
        return ByteBuffer.wrap(digest.digest(), 0, 8).order(ByteOrder.BIG_ENDIAN).long
    }
}
