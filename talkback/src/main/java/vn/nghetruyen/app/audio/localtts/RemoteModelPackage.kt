package vn.nghetruyen.app.audio.localtts

import java.io.File
import java.io.FileOutputStream
import java.io.SequenceInputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Collections
import java.util.zip.ZipInputStream

internal data class RemotePackagePart(val url: String, val size: Long, val sha256: String)
internal data class RemotePackageFile(val path: String, val size: Long, val sha256: String)

internal object RemoteModelPackage {
    fun safePath(path: String): Boolean = path.isNotBlank() && path.length <= 240 &&
        !path.startsWith("/") && '\\' !in path && ':' !in path &&
        path.split('/').none { it.isBlank() || it == "." || it == ".." } &&
        path.substringAfterLast('.').lowercase() in setOf("onnx", "npz", "data", "bin", "json", "txt")

    fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    fun hash(file: File, checkActive: () -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) { checkActive(); val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun downloadUrl(value: String): String {
        val uri = URI(value)
        require(uri.scheme == "https" && uri.userInfo == null && uri.host != null) { "URL mô hình phải là HTTPS." }
        if (uri.host == "drive.google.com" && uri.path.startsWith("/file/d/")) {
            val id = uri.path.removePrefix("/file/d/").substringBefore('/')
            require(id.matches(Regex("[A-Za-z0-9_-]+")))
            return "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"
        }
        return value
    }

    private fun connection(url: String, offset: Long, allowLocalHttp: Boolean): HttpURLConnection {
        var current = if (allowLocalHttp && url.startsWith("http://127.0.0.1:")) url else downloadUrl(url)
        repeat(6) {
            val c = if (com.google.android.accessibility.talkback.licensing.ServerAssetVault.isVpsAssetUrl(current)) {
                com.google.android.accessibility.talkback.licensing.ServerAssetVault.openVpsAssetConnection(null, current)
            } else {
                URL(current).openConnection() as HttpURLConnection
            }
            c.instanceFollowRedirects = false; c.connectTimeout = 30_000; c.readTimeout = 20_000
            c.useCaches = false
            c.setRequestProperty("Accept-Encoding", "identity")
            c.setRequestProperty("Cache-Control", "no-cache")
            if (offset > 0) c.setRequestProperty("Range", "bytes=$offset-")
            var keep = false
            try {
                val code = com.google.android.accessibility.talkback.licensing.ProtectedHttpResponse.protectedResponseCode(c)
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = c.getHeaderField("Location") ?: error("Thiếu địa chỉ chuyển hướng.")
                    val next = URL(URL(current), location).toString()
                    current = if (allowLocalHttp && next.startsWith("http://127.0.0.1:")) next else downloadUrl(next)
                } else {
                    check(code == 200 || code == 206) { "Máy chủ từ chối tải dữ liệu (mã $code)." }
                    check(!c.contentType.orEmpty().contains("text/html", true)) {
                        "Máy chủ trả về trang xác nhận thay cho tệp dữ liệu."
                    }
                    keep = true
                    return c
                }
            } finally {
                if (!keep) c.disconnect()
            }
        }
        error("Quá nhiều lần chuyển hướng khi tải mô hình.")
    }

    fun readManifest(url: String, checkActive: () -> Unit, allowLocalHttp: Boolean = false): ByteArray {
        val c = connection(url, 0, allowLocalHttp)
        try {
            require(c.responseCode == 200)
            return c.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(16 * 1024)
                while (true) {
                    checkActive(); val n = input.read(buffer); if (n < 0) break
                    require(output.size() + n <= 1024 * 1024) { "Manifest quá lớn." }; output.write(buffer, 0, n)
                }
                output.toByteArray()
            }
        } finally { c.disconnect() }
    }

    suspend fun fetchPart(part: RemotePackagePart, target: File, checkActive: () -> Unit,
        progress: suspend (Long) -> Unit, allowLocalHttp: Boolean = false) {
        target.parentFile?.mkdirs()
        if (target.isFile && target.length() == part.size && hash(target, checkActive) == part.sha256) {
            progress(part.size); return
        }
        target.delete()
        val partial = File(target.path + ".part")
        if (partial.length() >= part.size) partial.delete()
        var offset = partial.length()
        val c = connection(part.url, offset, allowLocalHttp)
        try {
            if (c.responseCode == 200) { offset = 0; partial.delete() }
            else {
                val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(c.getHeaderField("Content-Range").orEmpty())
                require(match != null && match.groupValues[1].toLong() == offset &&
                    match.groupValues[2].toLong() == part.size - 1 && match.groupValues[3].toLong() == part.size) { "Tải tiếp không hợp lệ." }
            }
            c.inputStream.use { input -> FileOutputStream(partial, offset > 0).use { output ->
                val buffer = ByteArray(128 * 1024); var last = -1L
                while (true) {
                    checkActive(); val n = input.read(buffer); if (n < 0) break
                    offset += n; require(offset <= part.size) { "Gói vượt dung lượng dự kiến." }
                    output.write(buffer, 0, n)
                    val bucket = offset * 100 / part.size
                    if (bucket != last) { progress(offset); last = bucket }
                }
                output.fd.sync()
            } }
        } catch (error: IllegalArgumentException) {
            partial.delete()
            throw error
        }
        finally { c.disconnect() }
        require(partial.length() == part.size) { "Gói tải chưa đủ; bấm Cài đặt/Cập nhật để tiếp tục." }
        if (hash(partial, checkActive) != part.sha256) { partial.delete(); error("Checksum gói không khớp; giữ nguyên bản đang dùng.") }
        require(partial.renameTo(target)) { "Không lưu được gói tải." }
        progress(part.size)
    }

    private fun stream(parts: List<File>): SequenceInputStream = SequenceInputStream(Collections.enumeration(
        parts.map { it.inputStream() },
    ))

    fun extract(parts: List<File>, archiveSha256: String, files: List<RemotePackageFile>,
        staging: File, checkActive: () -> Unit) {
        require(files.isNotEmpty() && files.map { it.path }.distinct().size == files.size && files.all { safePath(it.path) })
        val digest = MessageDigest.getInstance("SHA-256")
        stream(parts).use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) { checkActive(); val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        require(digest.digest().joinToString("") { "%02x".format(it) } == archiveSha256) { "Checksum toàn gói không khớp." }
        staging.mkdirs()
        val expected = files.associateBy { it.path }; val seen = mutableSetOf<String>()
        ZipInputStream(stream(parts)).use { zip ->
            while (true) {
                checkActive(); val entry = zip.nextEntry ?: break
                if (entry.isDirectory) { zip.closeEntry(); continue }
                if (entry.name == "model-manifest.json") {
                    var count = 0; val buffer = ByteArray(8192)
                    while (true) { checkActive(); val n = zip.read(buffer); if (n < 0) break; count += n; require(count <= 1024 * 1024) }
                    zip.closeEntry(); continue
                }
                val spec = expected[entry.name] ?: error("Gói chứa tệp ngoài manifest: ${entry.name}")
                require(seen.add(entry.name)) { "Tệp lặp trong gói." }
                if (spec.path == "voices.json") {
                    require(spec.size <= 1024 * 1024)
                    val legacy = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(16384)
                    var size = 0L
                    while (true) {
                        checkActive()
                        val n = zip.read(buffer)
                        if (n < 0) break
                        size += n
                        require(size <= spec.size)
                        legacy.update(buffer, 0, n)
                    }
                    require(size == spec.size && legacy.digest().joinToString("") { "%02x".format(it) } == spec.sha256)
                    zip.closeEntry()
                    continue
                }
                val target = File(staging, spec.path)
                require(target.canonicalPath.startsWith(staging.canonicalPath + File.separator))
                target.parentFile?.mkdirs(); var size = 0L
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        checkActive(); val n = zip.read(buffer); if (n < 0) break
                        size += n; require(size <= spec.size) { "Tệp giải nén vượt dung lượng." }; output.write(buffer, 0, n)
                    }
                    output.fd.sync()
                }
                require(size == spec.size && hash(target, checkActive) == spec.sha256) { "Tệp mô hình không khớp manifest: ${spec.path}" }
                zip.closeEntry()
            }
        }
        require(seen == expected.keys) { "Gói thiếu tệp mô hình." }
    }

    fun atomicWrite(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val temporary = File.createTempFile(target.name, ".tmp", target.parentFile)
        try {
            FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temporary.delete() }
    }
}
