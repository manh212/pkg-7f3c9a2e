package com.google.android.accessibility.talkback.aitts

import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge.SpeechPiece

internal class ReaderAudioCache(private val maximumBytes: Int = 50 * 1024 * 1024) {
  data class Voice(val profile: String, val voice: String, val model: String, val revision: String)
  class Session(val voice: Voice) {
    @Volatile var archive: com.google.android.accessibility.utils.output.SpeechArchive? = null
  }
  data class Clip(
    val pcm: ShortArray,
    val leading: Int,
    val trailing: Int,
    val backend: LocalTtsRuntimeBackend,
  )
  private val clips = LinkedHashMap<String, Clip>(64, 0.75f, true)
  private val plans = LinkedHashMap<String, List<SpeechPiece>>(64, 0.75f, true)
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

  @Synchronized
  fun plan(session: Session, source: String): List<SpeechPiece>? =
    if (active(session)) plans[source] else null

  @Synchronized
  fun remember(session: Session, source: String, pieces: List<SpeechPiece>) {
    if (!active(session) || source.length > 2048 || pieces.isEmpty() || pieces.size > 32) return
    plans[source] = pieces.toList()
    if (plans.size > 96) plans.remove(plans.keys.first())
  }

  @Synchronized
  fun ready(session: Session, source: String): Clip? {
    if (!active(session)) return null
    clips["\u0000$source"]?.let { return it }
    val piece = plan(session, source)?.singleOrNull() ?: return null
    return get(session, piece.text.trim())
  }

  @Synchronized
  fun restore(session: Session, source: String, clip: Clip) {
    if (active(session) && ready(session, source) == null) put(session, "\u0000$source", clip)
  }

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
  fun forget(voiceId: String, model: String, revision: String) {
    val key = current?.voice ?: return
    if (key.voice == voiceId && key.model == model && key.revision == revision) clear()
  }

  @Synchronized
  fun forgetVoice(voiceId: String) {
    val key = current?.voice ?: return
    if (key.voice == voiceId) clear()
  }

  @Synchronized
  fun clear() {
    current = null
    plans.clear()
    clips.clear()
    bytes = 0
  }
}

internal class ReaderPrediction(val session: ReaderAudioCache.Session, val source: String) {
  @Volatile private var claimed = false
  @Volatile private var rejected = false
  private var expires = Long.MAX_VALUE

  fun claim(request: ReaderAudioCache.Session?, text: String) {
    if (!rejected && session === request && text == source) claimed = true else rejected = true
  }

  fun useful(current: Boolean, now: Long): Boolean {
    if (rejected) return false
    if (claimed || current) return true
    if (expires == Long.MAX_VALUE) expires = now + 45
    return now < expires
  }

  fun stopClaimed() {
    if (claimed) cancel()
  }

  fun cancel() { rejected = true }
}
