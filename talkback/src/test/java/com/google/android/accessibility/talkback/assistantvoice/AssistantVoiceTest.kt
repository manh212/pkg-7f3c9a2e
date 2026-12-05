package com.google.android.accessibility.talkback.assistantvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantVoiceTest {
  @Test
  fun splitSentences_breaksAtSentenceBoundaries() {
    val chunks = KokoroPhonemes.splitSentences("Xin chào bạn. Hôm nay trời đẹp! Bạn cần giúp gì?")
    assertEquals(listOf("Xin chào bạn.", "Hôm nay trời đẹp!", "Bạn cần giúp gì?"), chunks)
  }

  @Test
  fun splitSentences_breaksLongParagraphWithoutPunctuation() {
    val longText = List(40) { "meridian" }.joinToString(" ")
    val chunks = KokoroPhonemes.splitSentences(longText)
    assertTrue(chunks.size >= 2)
    assertTrue(chunks.all { it.length <= 165 })
  }

  @Test
  fun splitForFastPlayback_splitsLongOpeningSentenceAtClause() {
    val text =
      "Để di chuyển từng mục trên màn hình, bạn vuốt một ngón sang phải để tới mục tiếp theo và vuốt sang trái để lùi lại."
    val chunks = KokoroPhonemes.splitForFastPlayback(text)
    assertTrue(chunks.size >= 2)
    assertTrue(chunks.first().length <= 68)
    assertTrue(chunks.first().endsWith(","))
  }

  @Test
  fun adaptToKokoroVocab_mapsTonesAndConsonants() {
    val adapted = KokoroPhonemes.adaptToKokoroVocab("tʃe-1 ɗa2 ʐa3 ɓa4 ma5 ma6")
    assertEquals("ʧæ→ da↘ ʒa↗ ba↓ maʔ↗ maʔ↓", adapted)
    assertFalse(adapted.any { it in "123456ɗɓʐ" })
  }

  @Test
  fun adaptToKokoroVocab_preservesVietnameseOnsetContrasts() {
    val thContrast = KokoroPhonemes.adaptToKokoroVocab("tˈyə2ŋ tʰˈyə2ŋ", "tường thường")
    assertEquals("tˈyə↘ŋ θˈyə↘ŋ", thContrast)
    val trContrast = KokoroPhonemes.adaptToKokoroVocab("cˈyə3k cˈyə3k", "trước chước")
    assertEquals("ʈʂˈyə↗k ʧˈyə↗k", trContrast)
    val sContrast = KokoroPhonemes.adaptToKokoroVocab("sˈo3 sˈo3 stˈɑːɹt", "số xố start")
    assertEquals("ʂˈo↗ sˈo↗ stˈɑːɹt", sContrast)
    val giContrast = KokoroPhonemes.adaptToKokoroVocab("zˈaː4j zˈaː4j", "giải dải")
    assertEquals("ʝˈaː↓j zˈaː↓j", giContrast)
  }

  @Test
  fun tokenizePhonemes_wrapsWithZeroPadAndRespectsMaxTokens() {
    val vocab = mapOf('a' to 43, 'b' to 44, ' ' to 16, '→' to 171)
    val ids = KokoroPhonemes.tokenizePhonemes("ab→ a", vocab)
    assertEquals(listOf(0L, 43L, 44L, 171L, 16L, 43L, 0L), ids.toList())
  }

  @Test
  fun tokenizePhonemes_capsAt510InnerTokens() {
    val vocab = mapOf('a' to 43)
    val ids = KokoroPhonemes.tokenizePhonemes("a".repeat(600), vocab)
    assertEquals(KokoroPhonemes.MAX_PHONEME_TOKENS + 2, ids.size)
    assertEquals(0L, ids.first())
    assertEquals(0L, ids.last())
  }
}
