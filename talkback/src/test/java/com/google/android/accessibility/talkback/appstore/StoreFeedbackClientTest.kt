package com.google.android.accessibility.talkback.appstore

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class StoreFeedbackClientTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun noRatingsOrDownloadsHaveNoSpokenValue() {
    val summary = StoreFeedbackClient.parseSummary(JSONObject().put("rating_count", 0))
    assertNull(summary.ratingText(context))
    assertNull(summary.downloadLabel)
    assertEquals(0L, summary.popularity)
  }

  @Test
  fun averageUsesVietnameseDecimalAndWholeStars() {
    val average = StoreFeedbackClient.parseSummary(
      JSONObject().put("rating_count", 4).put("rating_average", 4.25),
    )
    assertEquals("4,3 sao, 4 đánh giá", average.ratingText(context))
    assertEquals("5 sao, 1 đánh giá", StoreFeedbackClient.Summary(1, 5.0).ratingText(context))
    assertNull(StoreFeedbackClient.Summary(0, 5.0).ratingText(context))
  }

  @Test
  fun downloadDisplayPreservesServerVisibilityAndRounding() {
    val rounded = StoreFeedbackClient.parseSummary(
      JSONObject().put("download_label", "100+").put("popularity", 100)
    )
    assertEquals("100+", rounded.downloadLabel)
    assertEquals(100L, rounded.popularity)
    val exact = StoreFeedbackClient.parseSummary(JSONObject().put("download_label", "157").put("popularity", 157))
    assertEquals("157", exact.downloadLabel)
    val hidden = StoreFeedbackClient.parseSummary(JSONObject().put("popularity", 79))
    assertNull(hidden.downloadLabel)
    assertEquals(0L, hidden.popularity)
  }
}
