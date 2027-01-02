package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject

data class GuideSection(
  val heading: String,
  val blocks: List<String>,
)

data class GuideArticle(
  val id: String,
  val number: Int,
  val localNumber: Int,
  val title: String,
  val intro: String,
  val sections: List<GuideSection>,
)

data class GuideTopic(
  val id: String,
  val number: Int,
  val title: String,
  val summary: String,
  val articles: List<GuideArticle>,
)

data class GuideSearchResult(
  val topic: GuideTopic,
  val article: GuideArticle,
)

object MeridianUserGuide {
  const val ASSET_PATH = "meridian_user_guide.json"

  @Volatile
  private var cachedTopics: List<GuideTopic>? = null

  fun load(context: Context): List<GuideTopic> {
    cachedTopics?.let { return it }
    val raw = context.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
    val parsed = parse(raw)
    cachedTopics = parsed
    return parsed
  }

  fun parse(rawJson: String): List<GuideTopic> {
    val root = JSONObject(rawJson)
    val topicsArray = root.getJSONArray("topics")
    val topics = ArrayList<GuideTopic>(topicsArray.length())
    for (i in 0 until topicsArray.length()) {
      val topicObj = topicsArray.getJSONObject(i)
      val articlesArray = topicObj.getJSONArray("articles")
      val articles = ArrayList<GuideArticle>(articlesArray.length())
      for (j in 0 until articlesArray.length()) {
        val articleObj = articlesArray.getJSONObject(j)
        val sectionsArray = articleObj.getJSONArray("sections")
        val sections = ArrayList<GuideSection>(sectionsArray.length())
        for (k in 0 until sectionsArray.length()) {
          val sectionObj = sectionsArray.getJSONObject(k)
          val blocksArray = sectionObj.getJSONArray("blocks")
          val blocks = ArrayList<String>(blocksArray.length())
          for (b in 0 until blocksArray.length()) {
            blocks.add(blocksArray.getString(b))
          }
          sections.add(GuideSection(sectionObj.getString("heading"), blocks))
        }
        articles.add(
          GuideArticle(
            id = articleObj.getString("id"),
            number = articleObj.getInt("number"),
            localNumber = articleObj.optInt("localNumber", j + 1),
            title = articleObj.getString("title"),
            intro = articleObj.optString("intro", ""),
            sections = sections,
          )
        )
      }
      topics.add(
        GuideTopic(
          id = topicObj.getString("id"),
          number = topicObj.getInt("number"),
          title = topicObj.getString("title"),
          summary = topicObj.optString("summary", ""),
          articles = articles,
        )
      )
    }
    return topics
  }

  fun search(topics: List<GuideTopic>, query: String): List<GuideSearchResult> {
    val normalizedQuery = normalize(query)
    if (normalizedQuery.isEmpty()) {
      return emptyList()
    }
    val terms = normalizedQuery.split(" ").filter { it.isNotEmpty() }
    val results = ArrayList<GuideSearchResult>()
    for (topic in topics) {
      val normalizedTopicTitle = normalize(topic.title)
      for (article in topic.articles) {
        val haystack = buildString {
          append(normalizedTopicTitle).append(' ')
          append(normalize(article.title)).append(' ')
          append(normalize(article.intro)).append(' ')
          for (section in article.sections) {
            append(normalize(section.heading)).append(' ')
            for (block in section.blocks) {
              append(normalize(block)).append(' ')
            }
          }
        }
        if (terms.all { haystack.contains(it) }) {
          results.add(GuideSearchResult(topic, article))
        }
      }
    }
    return results
  }

  internal fun normalize(value: String): String {
    val lower = value.lowercase(Locale.ROOT).replace('đ', 'd')
    val decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD)
    val builder = StringBuilder(decomposed.length)
    var lastWasSpace = false
    for (ch in decomposed) {
      val type = Character.getType(ch)
      if (type == Character.NON_SPACING_MARK.toInt()) {
        continue
      }
      if (ch.isLetterOrDigit()) {
        builder.append(ch)
        lastWasSpace = false
      } else if (!lastWasSpace && builder.isNotEmpty()) {
        builder.append(' ')
        lastWasSpace = true
      }
    }
    return builder.toString().trim()
  }
}
