package vn.nghetruyen.app.audio.localtts

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal suspend fun installBundledLocalTtsFile(
    target: File,
    expectedSize: Long,
    expectedSha256: String,
    openInput: () -> InputStream,
    checkActive: () -> Unit,
    onBytesCopied: suspend (Long) -> Unit,
) {
    val partial = File(target.parentFile, "${target.name}.part")
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        openInput().use { input ->
            partial.outputStream().use { output ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    checkActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    copied += count
                    if (copied > expectedSize) throw IOException("Tệp model vượt dung lượng dự kiến.")
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    onBytesCopied(copied)
                }
            }
        }
        if (copied != expectedSize) throw IOException("Tệp model đóng gói chưa đủ dữ liệu.")
        val actualSha256 = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (actualSha256 != expectedSha256) throw IOException("Tệp model đóng gói bị lỗi.")
        checkActive()
        if (!partial.renameTo(target)) throw IOException("Không lưu được tệp model.")
    } catch (error: Throwable) {

        partial.delete()
        throw error
    }
}
