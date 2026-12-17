package vn.nghetruyen.app.audio.localtts

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File

internal object VoiceReferenceDuration {
    fun read(context: Context, uri: Uri): Double {
        if (uri.scheme == "file") require(uri.path?.let { File(it).isFile } == true) {
            "Không tìm thấy tệp mẫu đã lưu. Hãy thay mẫu."
        }
        val micros = runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                    val format = extractor.getTrackFormat(index)
                    if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true && format.containsKey(MediaFormat.KEY_DURATION))
                        format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0 } else null
                }
            } finally { extractor.release() }
        }.getOrNull()
        if (micros != null) return micros / 1_000_000.0
        val retriever = MediaMetadataRetriever()
        val millis = try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } finally { retriever.release() }
        require(millis != null && millis > 0) { "Không đọc được thời lượng tệp mẫu." }
        return millis / 1000.0
    }
}
