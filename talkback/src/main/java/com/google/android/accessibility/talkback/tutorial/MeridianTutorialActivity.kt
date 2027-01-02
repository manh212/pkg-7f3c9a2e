package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.SharedPreferencesUtils

class MeridianTutorialActivity : AppCompatActivity() {
  private sealed class Screen {
    data object Topics : Screen()

    data class Topic(val topicIndex: Int) : Screen()

    data class Article(val topicIndex: Int, val articleIndex: Int, val fromSearch: Boolean) : Screen()
  }

  private lateinit var topics: List<GuideTopic>
  private lateinit var scrollView: ScrollView
  private lateinit var contentContainer: LinearLayout
  private lateinit var searchBar: LinearLayout
  private lateinit var searchInput: EditText
  private lateinit var clearSearchButton: Button
  private lateinit var listContainer: LinearLayout

  private var currentScreen: Screen = Screen.Topics
  private var lastTopicIndex: Int? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = getString(R.string.meridian_guide_title)
    topics = MeridianUserGuide.load(this)

    val basePad = dp(16)
    scrollView =
      ScrollView(this).apply {
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    contentContainer =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(basePad, basePad, basePad, basePad)
      }
    scrollView.addView(contentContainer)
    setContentView(scrollView)

    ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      contentContainer.setPadding(
        basePad + bars.left,
        basePad + bars.top,
        basePad + bars.right,
        basePad + bars.bottom,
      )
      insets
    }
    ViewCompat.requestApplyInsets(scrollView)

    searchBar =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
    searchInput =
      EditText(this).apply {
        hint = getString(R.string.meridian_guide_search_hint)
        isSingleLine = true
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
      }
    clearSearchButton =
      Button(this).apply {
        text = getString(R.string.meridian_guide_clear_search)
        visibility = View.GONE
        setOnClickListener {
          searchInput.setText("")
          searchInput.requestFocus()
        }
      }
    searchBar.addView(searchInput)
    searchBar.addView(clearSearchButton)

    listContainer =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
      }

    contentContainer.addView(
      searchBar,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
      ),
    )
    contentContainer.addView(
      listContainer,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
      ),
    )

    searchInput.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

        override fun afterTextChanged(s: Editable?) {
          val query = s?.toString().orEmpty()
          clearSearchButton.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
          if (currentScreen is Screen.Topics) {
            renderTopics(focusTargetIndex = null, moveFocus = false)
          }
        }
      }
    )

    onBackPressedDispatcher.addCallback(
      this,
      object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
          navigateBack()
        }
      },
    )

    val requestedId = intent.getStringExtra(EXTRA_CHAPTER_ID)
    if (!requestedId.isNullOrBlank() && openById(requestedId)) {
      return
    }
    showTopics(restoreFocus = false)
  }

  private fun openById(id: String): Boolean {
    for (ti in topics.indices) {
      val topic = topics[ti]
      if (topic.id == id) {
        showTopic(ti, restoreArticleIndex = null)
        return true
      }
      for (ai in topic.articles.indices) {
        if (topic.articles[ai].id == id) {
          showArticle(ti, ai, fromSearch = false)
          return true
        }
      }
    }
    return false
  }

  private fun navigateBack() {
    when (val screen = currentScreen) {
      is Screen.Article -> {
        if (screen.fromSearch) {
          showTopics(restoreFocus = false)
        } else {
          showTopic(screen.topicIndex, restoreArticleIndex = screen.articleIndex)
        }
      }
      is Screen.Topic -> {
        lastTopicIndex = screen.topicIndex
        showTopics(restoreFocus = true)
      }
      Screen.Topics -> {
        markTutorialFinished()
        TalkBackService.getInstance()?.onTutorialClosed()
        finish()
      }
    }
  }

  private fun showTopics(restoreFocus: Boolean) {
    currentScreen = Screen.Topics
    searchBar.visibility = View.VISIBLE
    renderTopics(focusTargetIndex = if (restoreFocus) lastTopicIndex else null, moveFocus = true)
  }

  private fun renderTopics(focusTargetIndex: Int?, moveFocus: Boolean) {
    listContainer.removeAllViews()
    scrollView.scrollTo(0, 0)

    val query = searchInput.text?.toString().orEmpty().trim()
    val heading = createHeading(getString(R.string.meridian_guide_title))
    listContainer.addView(heading)

    var focusView: View = heading

    if (query.isNotEmpty()) {
      val results = MeridianUserGuide.search(topics, query)
      val countView =
        createBodyText(
          getString(R.string.meridian_guide_search_results_count, results.size)
        )
      listContainer.addView(countView)
      if (results.isEmpty()) {
        listContainer.addView(createBodyText(getString(R.string.meridian_guide_search_empty)))
      } else {
        for (result in results) {
          val ti = topics.indexOfFirst { it.id == result.topic.id }
          val ai = if (ti >= 0) topics[ti].articles.indexOfFirst { it.id == result.article.id } else -1
          if (ti < 0 || ai < 0) {
            continue
          }
          val label =
            getString(
              R.string.meridian_guide_search_item,
              result.article.title,
              result.topic.title,
            )
          listContainer.addView(
            createNavButton(label) {
              showArticle(ti, ai, fromSearch = true)
            }
          )
        }
      }
      if (moveFocus) {
        focusAccessibility(focusView)
      }
      return
    }

    for (ti in topics.indices) {
      val topic = topics[ti]
      val label =
        getString(
          R.string.meridian_guide_topic_item,
          topic.title,
          topic.articles.size,
        )
      val button =
        createNavButton(label) {
          lastTopicIndex = ti
          showTopic(ti, restoreArticleIndex = null)
        }
      listContainer.addView(button)
      if (focusTargetIndex == ti) {
        focusView = button
      }
    }

    if (moveFocus) {
      focusAccessibility(focusView)
    }
  }

  private fun showTopic(topicIndex: Int, restoreArticleIndex: Int?) {
    val topic = topics.getOrNull(topicIndex) ?: return
    currentScreen = Screen.Topic(topicIndex)
    searchBar.visibility = View.GONE
    listContainer.removeAllViews()
    scrollView.scrollTo(0, 0)

    listContainer.addView(
      createNavButton(getString(R.string.meridian_guide_back)) {
        lastTopicIndex = topicIndex
        showTopics(restoreFocus = true)
      }
    )

    val heading = createHeading(topic.title)
    listContainer.addView(heading)
    if (topic.summary.isNotEmpty()) {
      listContainer.addView(createBodyText(topic.summary))
    }

    var focusView: View = heading
    for (ai in topic.articles.indices) {
      val article = topic.articles[ai]
      val label = getString(R.string.meridian_guide_article_item, article.localNumber, article.title)
      val button =
        createNavButton(label) {
          lastTopicIndex = topicIndex
          showArticle(topicIndex, ai, fromSearch = false)
        }
      listContainer.addView(button)
      if (restoreArticleIndex == ai) {
        focusView = button
      }
    }

    focusAccessibility(focusView)
  }

  private fun showArticle(topicIndex: Int, articleIndex: Int, fromSearch: Boolean) {
    val topic = topics.getOrNull(topicIndex) ?: return
    val article = topic.articles.getOrNull(articleIndex) ?: return
    currentScreen = Screen.Article(topicIndex, articleIndex, fromSearch)
    lastTopicIndex = topicIndex
    searchBar.visibility = View.GONE
    listContainer.removeAllViews()
    scrollView.scrollTo(0, 0)

    listContainer.addView(
      createNavButton(getString(R.string.meridian_guide_back)) {
        navigateBack()
      }
    )

    val heading = createHeading(article.title)
    listContainer.addView(heading)
    listContainer.addView(createMetaText(topic.title))

    if (article.intro.isNotEmpty()) {
      listContainer.addView(createBodyText(article.intro))
    }

    for (section in article.sections) {
      listContainer.addView(createSectionHeading(section.heading))
      for (block in section.blocks) {
        listContainer.addView(createBodyText(block))
      }
    }

    val navRow =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(16), 0, dp(8))
      }
    val hasPrev = articleIndex > 0
    val hasNext = articleIndex < topic.articles.lastIndex
    if (hasPrev) {
      navRow.addView(
        createNavButton(getString(R.string.meridian_guide_prev_article)) {
          showArticle(topicIndex, articleIndex - 1, fromSearch = fromSearch)
        },
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
      )
    }
    if (hasNext) {
      navRow.addView(
        createNavButton(getString(R.string.meridian_guide_next_article)) {
          showArticle(topicIndex, articleIndex + 1, fromSearch = fromSearch)
        },
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
      )
    }
    if (hasPrev || hasNext) {
      listContainer.addView(navRow)
    }

    focusAccessibility(heading)
  }

  private fun createHeading(text: CharSequence): TextView =
    TextView(this).apply {
      this.text = text
      textSize = 22f
      setPadding(0, dp(12), 0, dp(6))
      ViewCompat.setAccessibilityHeading(this, true)
    }

  private fun createSectionHeading(text: CharSequence): TextView =
    TextView(this).apply {
      this.text = text
      textSize = 18f
      setPadding(0, dp(14), 0, dp(4))
      ViewCompat.setAccessibilityHeading(this, true)
    }

  private fun createMetaText(text: CharSequence): TextView =
    TextView(this).apply {
      this.text = text
      textSize = 14f
      setPadding(0, 0, 0, dp(8))
    }

  private fun createBodyText(text: CharSequence): TextView =
    TextView(this).apply {
      this.text = text
      textSize = 16f
      setLineSpacing(0f, 1.25f)
      setPadding(0, dp(4), 0, dp(4))
    }

  private fun createNavButton(label: CharSequence, onClick: () -> Unit): Button =
    Button(this).apply {
      text = label
      isAllCaps = false
      gravity = Gravity.START or Gravity.CENTER_VERTICAL
      layoutParams =
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
          topMargin = dp(6)
        }
      setOnClickListener { onClick() }
    }

  private fun focusAccessibility(view: View) {
    view.post {
      view.requestFocus()
      view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }
  }

  private fun markTutorialFinished() {
    SharedPreferencesUtils.getSharedPreferences(this)
      .edit()
      .putBoolean(TalkBackService.PREF_HAS_TRAINING_FINISHED, true)
      .apply()
  }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

  companion object {
    const val EXTRA_CHAPTER_ID = "meridian_chapter_id"
    const val EXTRA_OPEN_MAP = "meridian_open_map"

    @JvmStatic
    fun intent(context: Context, chapterId: String? = null, openMap: Boolean = false): Intent =
      Intent(context, MeridianTutorialActivity::class.java)
        .putExtra(EXTRA_CHAPTER_ID, chapterId)
        .putExtra(EXTRA_OPEN_MAP, openMap)
  }
}
