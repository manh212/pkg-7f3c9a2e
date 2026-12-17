package com.google.android.accessibility.talkback.aitts

import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend

internal class ReaderAudioCache(private val maximumBytes: Int = 50 * 1024 * 1024) {
  data class Voice(val profile: String, val voice: String, val model: String, val revision: String)
  class Session(val voice: Voice)
  data class Clip(
    val pcm: ShortArray,
    val leading: Int,
    val trailing: Int,
    val backend: LocalTtsRuntimeBackend,
  )
  private val clips = LinkedHashMap<String, Clip>(64, 0.75f, true)
  @Volatile private var current: Session? = null
  @Volatile var bytes = 0
    private set

  @Synchronized
  fun activate(voice: Voice): Session {
    current?.let { if (it.voice == voice) return it }
    clear()
    return Session(voice).also { current = it }
  }

  @Synchronized
  fun activateIfCurrent(voice: Voice, valid: () -> Boolean): Session? =
    if (valid()) activate(voice) else null

  fun active(session: Session) = current === session

  @Synchronized
  fun get(session: Session, text: String): Clip? = if (active(session)) clips[text] else null

  private fun cost(text: String, clip: Clip) = 192 + 2 * (text.length + clip.pcm.size)

  @Synchronized
  fun put(session: Session, text: String, clip: Clip) {
    val size = cost(text, clip)
    if (!active(session) || size > maximumBytes || clip.pcm.isEmpty()) return
    clips.remove(text)?.let { bytes -= cost(text, it) }
    val iterator = clips.entries.iterator()
    while (bytes + size > maximumBytes && iterator.hasNext()) {
      val entry = iterator.next()
      bytes -= cost(entry.key, entry.value)
      iterator.remove()
    }
    clips[text] = clip
    bytes += size
  }

  @Synchronized
  fun clear() {
    current = null
    clips.clear()
    bytes = 0
  }
}
