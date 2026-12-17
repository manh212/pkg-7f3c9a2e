package vn.nghetruyen.app.audio.localtts

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal object VoiceOriginalFile {
    fun copy(input: InputStream, target: File, check: () -> Unit): String {
        val temporary = File(target.path + ".tmp")
        val hash = MessageDigest.getInstance("SHA-256")
        try {
            input.use { source -> temporary.outputStream().use { output ->
                val buffer = ByteArray(65536)
                while (true) { check(); val n = source.read(buffer); if (n < 0) break; output.write(buffer, 0, n); hash.update(buffer, 0, n) }
            } }
            require(temporary.length() > 0) { "Tệp mẫu trống." }
            check(); require(temporary.renameTo(target)) { "Không lưu được tệp mẫu gốc." }
            return hash.digest().joinToString("") { "%02x".format(it) }
        } finally { temporary.delete() }
    }
}
