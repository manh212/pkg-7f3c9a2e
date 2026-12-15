package com.aistudio.mediatool.core.ml

import android.content.Context
import android.net.Uri
import com.aistudio.mediatool.core.spatial.SoundstageLayer
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Private reference index; do not move, delete or relabel the original outputs. */
internal object MusicStemIndex {
    private const val PREFS = "spatial_music_stems"
    private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    fun sourceKey(context: Context, uri: Uri): String? = when (uri.scheme) {
        "file" -> uri.path?.let(::File)?.takeIf { it.isFile && it.length() > 0L }?.let {
            val file = it.canonicalFile
            // Online-cache reads refresh LRU mtime. Bind a cached split to the
            // exact bytes instead of mistaking an unchanged cache hit for an edit.
            if (file.parentFile == File(context.cacheDir, "online_cache").canonicalFile) {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { src ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val n = src.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                }
                hash(file.path + "|" + digest.digest().joinToString("") { "%02x".format(it) })
            } else hash(file.path + "|" + file.length() + "|" + file.lastModified())
        }
        "content" -> runCatching {
            val projection = arrayOf("_size", "last_modified", "date_modified")
            val details = runCatching {
                context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                    if (!c.moveToFirst()) "" else projection.mapIndexed { i, _ ->
                        if (i < c.columnCount) c.getString(i).orEmpty() else ""
                    }.joinToString("|")
                }
            }.getOrNull()
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use {
                hash(uri.toString() + "|" + details + "|" + it.length)
            }
        }.getOrNull()
        else -> null
    }

    private fun insideResults(context: Context, file: File) = try {
        file.isFile && file.length() > 0 &&
            file.canonicalFile.parentFile == File(context.cacheDir, "results").canonicalFile
    } catch (_: java.io.IOException) { false }

    fun record(context: Context, key: String, model: StemModelDescriptor, result: SeparationState.Success) {
        val entries = StemResultFiles.paths(result)
        if (entries.values.any { !insideResults(context, File(it)) }) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tag = "$key/" + model.id
        val entry = JSONObject().put("weights", model.modelSpec.sha256).put("result", JSONObject(entries))
        val editor = prefs.edit().putString(tag, entry.toString())
        val order = prefs.getString("order", "").orEmpty().split(',').filter { it.isNotBlank() && it != tag } + tag
        for (old in order.dropLast(48)) editor.remove(old)
        editor.putString("order", order.takeLast(48).joinToString(","))
            .putLong("revision", prefs.getLong("revision", 0L) + 1).apply()
    }

    fun find(context: Context, uri: Uri, requested: String?): List<Pair<SoundstageLayer, File>>? {
        val key = sourceKey(context, uri) ?: return null
        val options = if (requested != null) listOfNotNull(StemModelRegistry.find(requested)) else listOf(
            StemModelRegistry.scnetSmallFourStem, StemModelRegistry.demucsFourStem,
            StemModelRegistry.melBandRoFormerInt8, StemModelRegistry.uvrMdxVocFtLiteRt, StemModelRegistry.demucsTwoStemLite,
        )
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for (model in options) {
            val saved = prefs.getString("$key/" + model.id, null) ?: continue
            val restored = runCatching {
                val json = JSONObject(saved)
                if (json.getString("weights") != model.modelSpec.sha256) return@runCatching null
                val result = json.getJSONObject("result")
                val named = result.keys().asSequence().associateWith { result.getString(it) }
                if (named.values.any { !insideResults(context, File(it)) }) return@runCatching null
                StemResultFiles.restore(named, emptyList(), false)
            }.getOrNull() ?: continue
            val mix = listOfNotNull(
                restored.drumsFile?.let { SoundstageLayer.DRUMS to it },
                restored.bassFile?.let { SoundstageLayer.BASS to it },
                restored.otherFile?.let { SoundstageLayer.OTHER to it },
            )
            if ((model.mode.stemCount == 4 && mix.size != 3) || (model.mode.stemCount == 2 && mix.isNotEmpty())) continue
            return listOf(SoundstageLayer.VOCALS to restored.vocalsFile) +
                mix.ifEmpty { listOf(SoundstageLayer.MUSIC to restored.musicFile) }
        }
        return null
    }
}
