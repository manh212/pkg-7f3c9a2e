package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeridianUserGuideTest {
  private val context: Context
    get() = RuntimeEnvironment.getApplication()

  @Test
  fun assetLoadsAllElevenTopicsAndSixtyEightArticlesWithoutRawMarkdown() {
    val topics = MeridianUserGuide.load(context)
    assertEquals(11, topics.size)
    val allArticles = topics.flatMap { it.articles }
    assertEquals(69, allArticles.size)
    assertEquals((1..69).toList(), allArticles.map { it.number })

    val forbidden =
      listOf(
        "15 chặng",
        "hướng dẫn tương tác",
        "kịch bản lua",
        "thanh tra phần tử",
        "cài đặt nhà phát triển",
        "meridian manager",
        "bản dựng phát triển",
        "cộng tác viên",
        "reseller",
      )

    for (topic in topics) {
      assertTrue(topic.title.isNotBlank())
      assertTrue(topic.articles.isNotEmpty())
      for (article in topic.articles) {
        assertTrue(article.title.isNotBlank())
        assertTrue(article.sections.isNotEmpty())
        val combined =
          buildString {
            append(article.title).append(' ')
            append(article.intro).append(' ')
            for (section in article.sections) {
              append(section.heading).append(' ')
              for (block in section.blocks) {
                append(block).append(' ')
              }
            }
          }
        assertFalse(combined.contains("**"))
        assertFalse(combined.contains("##"))
        val lower = combined.lowercase()
        for (term in forbidden) {
          assertFalse("Unexpected term '$term' in ${article.id}", lower.contains(term))
        }
      }
    }
  }

  @Test
  fun accentInsensitiveSearchFindsCoreGuides() {
    val topics = MeridianUserGuide.load(context)
    assertTrue(MeridianUserGuide.search(topics, "tu nhan").any { it.article.id.startsWith("16-") })
    assertTrue(
      MeridianUserGuide.search(topics, "thao tac nhanh").any { it.article.id.startsWith("09-") }
    )
    assertTrue(
      MeridianUserGuide.search(topics, "cu chi ngu canh").any { it.article.id.startsWith("12-") }
    )
    assertTrue(MeridianUserGuide.search(topics, "zalo").isNotEmpty())
    assertTrue(MeridianUserGuide.search(topics, "casio").any { it.article.id.startsWith("64-") })
  }

  @Test
  fun activityOpensDirectlyToTopicsAndNavigatesBackCleanly() {
    val controller =
      Robolectric.buildActivity(
          MeridianTutorialActivity::class.java,
          MeridianTutorialActivity.intent(context, null, true),
        )
        .setup()
    val activity = controller.get()
    val root = activity.findViewById<ViewGroup>(android.R.id.content)

    val topicButtons = collectButtons(root).filter { it.visibility == View.VISIBLE }
    assertEquals(11, topicButtons.size)
    assertTrue(topicButtons.first().text.toString().contains("Bắt đầu với Meridian"))

    topicButtons.first().performClick()
    val firstTopicButtons = collectButtons(root).filter { it.visibility == View.VISIBLE }
    assertTrue(firstTopicButtons.any { it.text.toString() == "Quay lại" })
    val articleButton = firstTopicButtons.first { it.text.toString().startsWith("1. ") }
    articleButton.performClick()

    val articleButtons = collectButtons(root).filter { it.visibility == View.VISIBLE }
    assertTrue(articleButtons.any { it.text.toString() == "Quay lại" })
    assertTrue(articleButtons.any { it.text.toString() == "Bài tiếp theo" })

    articleButtons.first { it.text.toString() == "Quay lại" }.performClick()
    val backToTopicButtons = collectButtons(root).filter { it.visibility == View.VISIBLE }
    assertTrue(backToTopicButtons.any { it.text.toString().startsWith("1. ") })

    backToTopicButtons.first { it.text.toString() == "Quay lại" }.performClick()
    val backToTopicsButtons = collectButtons(root).filter { it.visibility == View.VISIBLE }
    assertEquals(11, backToTopicsButtons.size)
  }

  private fun collectButtons(view: View): List<Button> {
    if (view is Button) {
      return listOf(view)
    }
    if (view !is ViewGroup) {
      return emptyList()
    }
    val list = ArrayList<Button>()
    for (i in 0 until view.childCount) {
      list.addAll(collectButtons(view.getChildAt(i)))
    }
    return list
  }
}
