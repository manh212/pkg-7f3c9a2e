package com.google.android.accessibility.talkback.appstore

import android.content.Context
import com.google.android.accessibility.talkback.licensing.AccountCenterApi
import com.google.android.accessibility.talkback.update.Updater
import java.text.NumberFormat
import java.math.RoundingMode
import java.util.Locale
import org.json.JSONObject

internal object StoreFeedbackClient {
  data class Summary(
    val ratingCount: Int = 0,
    val ratingAverage: Double? = null,
    val downloadLabel: String? = null,
    val popularity: Long = 0,
  ) {
    fun ratingText(context: Context): String? {
      val average = ratingAverage ?: return null
      if (ratingCount <= 0 || !average.isFinite() || average !in 1.0..5.0) return null
      val format = NumberFormat.getNumberInstance(Locale("vi", "VN")).apply {
        maximumFractionDigits = 1
        roundingMode = RoundingMode.HALF_UP
      }
      return context.getString(
        com.google.android.accessibility.talkback.R.string.keyboard_store_rating_summary,
        format.format(average), ratingCount,
      )
    }
  }

  data class Review(val id: String, val author: String, val stars: Int, val body: String, val own: Boolean)
  data class Page(val reviews: List<Review>, val own: Review?, val nextOffset: Int?)

  fun parseSummary(value: JSONObject): Summary {
    val count = value.optInt("rating_count").coerceAtLeast(0)
    val average = value.optDouble("rating_average").takeIf { count > 0 && it.isFinite() && it in 1.0..5.0 }
    val download = value.optString("download_label", "").takeIf { it.matches(Regex("[1-9][0-9]{0,18}\\+?")) }
    return Summary(count, average, download, if (download != null) value.optLong("popularity").coerceAtLeast(0) else 0)
  }

  private fun request(context: Context, op: String, plugin: String? = null, extras: JSONObject = JSONObject()): JSONObject {
    extras.put("beta", Updater.isDevBuildsEnabled(context))
    if (plugin != null) extras.put("plugin", plugin)
    return AccountCenterApi.storeOperation(context, op, extras)
  }

  fun summaries(context: Context): Map<String, Summary> {
    val items = request(context, "store_summary").getJSONObject("items")
    return items.keys().asSequence().mapNotNull { id ->
      items.optJSONObject(id)?.let { id to parseSummary(it) }
    }.toMap()
  }

  private fun parseReview(value: JSONObject?): Review? {
    value ?: return null
    val id = value.optString("id")
    val stars = value.optInt("stars")
    if (!id.matches(Regex("[a-f0-9]{32}")) || stars !in 1..5) return null
    return Review(id, value.optString("author"), stars, value.optString("body"), value.optBoolean("own"))
  }

  fun reviews(context: Context, plugin: String, offset: Int = 0): Page {
    val result = request(context, "store_reviews", plugin, JSONObject().put("offset", offset))
    val rows = result.getJSONArray("reviews")
    return Page(
      (0 until rows.length()).mapNotNull { parseReview(rows.optJSONObject(it)) },
      parseReview(result.optJSONObject("own")),
      result.optInt("next_offset", -1).takeIf { it > offset },
    )
  }

  fun save(context: Context, plugin: String, stars: Int, body: String) =
    request(context, "store_review_save", plugin, JSONObject().put("stars", stars).put("body", body))

  fun delete(context: Context, plugin: String) = request(context, "store_review_delete", plugin)

  fun report(context: Context, plugin: String, id: String) =
    request(context, "store_review_report", plugin, JSONObject().put("review_id", id))
}
