package com.google.android.accessibility.talkback.appstore

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DocBaoShareActivityTest {
  private fun share(text: String) =
    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

  @Test fun forwardsOnlyArticleUrlAndPreservesItsQuery() {
    val article = "https://example.org/tin?a=1&b=2"
    assertEquals(article, DocBaoShareActivity.extractUrl(share("Mời đọc $article.")))
    assertEquals(article, DocBaoShareActivity.extractUrl(share("$article#section")))
    assertEquals(article, DocBaoShareActivity.extractUrl(Intent(Intent.ACTION_VIEW, Uri.parse(article))))
  }

  @Test fun rejectsUnsupportedActionsAndNonArticleShares() {
    assertNull(DocBaoShareActivity.extractUrl(share("Chỉ có văn bản")))
    assertNull(DocBaoShareActivity.extractUrl(share("https://example.org").setType("image/png")))
    assertNull(DocBaoShareActivity.extractUrl(share("https://example.org").setAction(Intent.ACTION_EDIT)))
    assertNull(DocBaoShareActivity.extractUrl(share("https://example.org/" + "a".repeat(8192))))
    assertNull(DocBaoShareActivity.extractUrl(share("https://example.org/" + "à".repeat(1500))))
  }

  @Test fun doesNotHandOffLocalOrCredentialBearingLinks() {
    for (url in listOf("file:///example", "https://localhost", "https://example.local/",
        "https://192.168.1.1", "https://name@example.org/")) {
      assertNull(DocBaoShareActivity.extractUrl(share(url)))
    }
  }
}
