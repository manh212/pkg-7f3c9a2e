package com.google.android.accessibility.talkback.gesture

import android.text.SpannableString
import android.text.Spanned
import android.text.style.URLSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtendedGestureActionsTest {

  @Test
  fun extractLinksFromText_readsUrlSpansAndPlainUrlsWithoutDuplicates() {
    val spanned = SpannableString("Visit Meridian site and https://example.com/docs.")
    spanned.setSpan(URLSpan("https://meridian.dev"), 6, 19, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

    val links = ExtendedGestureActions.extractLinksFromText(spanned)
    assertEquals(2, links.size)
    assertEquals("Meridian site", links[0].label)
    assertEquals("https://meridian.dev", links[0].url)
    assertEquals("https://example.com/docs", links[1].url)
  }

  @Test
  fun splitText_splitsParagraphsSentencesAndWords() {
    val sample = "First sentence. Second sentence!\nThird paragraph here."

    val paragraphs = ExtendedToolDialogs.splitText(sample, ExtendedToolDialogs.SplitMode.PARAGRAPH)
    assertEquals(2, paragraphs.size)
    assertEquals("First sentence. Second sentence!", paragraphs[0])
    assertEquals("Third paragraph here.", paragraphs[1])

    val sentences = ExtendedToolDialogs.splitText(sample, ExtendedToolDialogs.SplitMode.SENTENCE)
    assertEquals(3, sentences.size)
    assertEquals("First sentence.", sentences[0])
    assertEquals("Second sentence!", sentences[1])
    assertEquals("Third paragraph here.", sentences[2])

    val words = ExtendedToolDialogs.splitText(sample, ExtendedToolDialogs.SplitMode.WORD)
    assertEquals(7, words.size)
    assertEquals("First", words[0])
    assertEquals("here.", words[6])
  }

  @Test
  fun filterReadableBlocks_removesShortChromeAndDeduplicates() {
    val blocks = ExtendedToolDialogs.filterReadableBlocks(
      listOf("Back", "Menu", "This is a full article paragraph with real text.", "This is a full article paragraph with real text.", "Share"),
    )
    assertEquals(1, blocks.size)
    assertTrue(blocks[0].startsWith("This is a full article"))
  }
}
