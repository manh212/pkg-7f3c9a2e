package com.google.android.accessibility.utils.output

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedPcmStoreTest {
  @Test
  fun originStaysWithAudioThroughReuseReplacementAndEviction() {
    val store = PreparedPcmStore<String>(16, 2)
    val audio = floatArrayOf(0.1f, 0.2f)
    store.put("item", audio, PreparedPcmStore.Origin.WEB)
    assertSame(audio, store.get("item"))
    assertEquals(PreparedPcmStore.Origin.WEB, store.lookup("item")?.origin)
    store.put("item", audio, PreparedPcmStore.Origin.CAPTURED)
    assertEquals(PreparedPcmStore.Origin.CAPTURED, store.lookup("item")?.origin)
    store.put("second", audio)
    store.get("second")
    store.put("third", audio)
    assertNull(store.lookup("item"))
    assertEquals(PreparedPcmStore.Origin.PREDICTED, store.lookup("third")?.origin)
  }

  @Test
  fun byteLimitEvictsLeastRecentlyUsedAudioAndPreservesTheUsedEntry() {
    val store = PreparedPcmStore<String>(24, 8)
    val first = floatArrayOf(1f, 2f)
    store.put("first", first)
    store.put("second", floatArrayOf(3f, 4f))
    assertSame(first, store.get("first"))
    store.put("third", floatArrayOf(5f, 6f, 7f, 8f))
    assertNull(store.get("second"))
    assertSame(first, store.get("first"))
    assertEquals(24, store.byteCount())
  }

  @Test
  fun oversizedAudioIsRejectedWithoutRemovingPreparedAudio() {
    val store = PreparedPcmStore<String>(8, 1)
    val ready = floatArrayOf(1f, 2f)
    assertTrue(store.put("ready", ready))
    assertFalse(store.put("oversized", FloatArray(3)))
    assertSame(ready, store.get("ready"))
    assertEquals(8, store.byteCount())
    store.clear()
    assertEquals(0, store.byteCount())
    assertNull(store.get("ready"))
  }

  @Test
  fun distinctVoiceKeysNeverShareAudioAndEntryLimitAlsoApplies() {
    val store = PreparedPcmStore<Pair<String, String>>(1024, 1)
    store.put("voice-a" to "text", floatArrayOf(1f))
    assertNull(store.get("voice-b" to "text"))
    val replacement = floatArrayOf(2f)
    store.put("voice-b" to "text", replacement)
    assertNull(store.get("voice-a" to "text"))
    assertSame(replacement, store.get("voice-b" to "text"))
    assertEquals(4, store.byteCount())
  }

  @Test
  fun oneTimePredictionsDoNotEvictReplayedClipsUntilTheyTooAgeOut() {
    val store = PreparedPcmStore<Int>(16, 4)
    val first = floatArrayOf(1f)
    store.put(1, first)
    assertSame(first, store.get(1))
    for (i in 2..30) store.put(i, floatArrayOf(i.toFloat()))
    assertSame(first, store.get(1))
    assertEquals(16, store.byteCount())
    store.get(29)
    store.get(30)
    for (i in 31..36) store.put(i, floatArrayOf(i.toFloat()))
    assertNull(store.get(1))
    assertEquals(16, store.byteCount())
    assertTrue(store.put(37, FloatArray(4)))
    assertEquals(16, store.byteCount())
    assertNull(store.get(30))
  }
}
