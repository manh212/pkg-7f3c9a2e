package com.aistudio.mediatool.ui.screens

internal class RoomSong private constructor(
    val uriText: String,
    val label: String,
    val positionMs: Long,
    val playing: Boolean,
) {
    companion object {
        fun from(text: String?, label: String?, positionMs: Long, playing: Boolean): RoomSong? {
            if (text == null || text.any { it.isISOControl() }) return null
            val file = text.startsWith("file:///") && text.length > "file:///".length
            val content = text.startsWith("content://") &&
                text.removePrefix("content://").substringBefore('/').isNotBlank()
            if (!file && !content) return null
            return RoomSong(text, label?.takeIf { it.isNotBlank() } ?: "Bài đang nghe",
                positionMs.coerceAtLeast(0L), playing)
        }
    }
}

internal class RoomSongSession(initial: RoomSong?) {
    var song = initial
        private set
    private var seeded = false
    private var mayResume = initial?.playing == true
    private val joinWhenPlaying = mutableSetOf<String>()

    fun takeSeed(ready: Boolean, empty: Boolean): RoomSong? {
        if (!ready || seeded) return null
        seeded = true
        if (!empty) song = null
        return song
    }

    fun pause() { mayResume = false }

    fun resumeOnce(): Boolean = mayResume.also { mayResume = false }

    fun failed(empty: Boolean) {
        if (empty) {
            song = null
            pause()
        }
    }

    fun accept(source: RoomSong): Boolean {
        if (song != null) return false
        song = source
        return true
    }

    fun joinOnResume(id: String) { joinWhenPlaying.add(id) }

    fun pending(): List<String> = joinWhenPlaying.toList().also { joinWhenPlaying.clear() }
}
