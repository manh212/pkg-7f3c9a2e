package com.google.android.accessibility.talkback.appstore

import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import com.google.android.accessibility.talkback.R
import com.google.android.material.button.MaterialButton
import java.util.concurrent.Executors
import org.json.JSONObject

class KeyboardStoreReviewFragment : Fragment() {
  private lateinit var plugin: String
  private var compose = false
  private lateinit var content: LinearLayout
  private var working = false
  private var nextOffset: Int? = null
  private var loadMore: MaterialButton? = null
  private var requestId = 0
  private val reviewIds = mutableSetOf<String>()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    plugin = requireArguments().getString("plugin").orEmpty()
    compose = requireArguments().getBoolean("compose")
  }

  override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
    val context = requireContext()
    val scroll = ScrollView(context)
    content = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      val inset = (16 * resources.displayMetrics.density).toInt()
      setPadding(inset, inset, inset, inset)
    }
    scroll.addView(content)
    val title = getString(if (compose) R.string.keyboard_store_reviews_write_button else R.string.keyboard_store_reviews_all)
    activity?.title = title
    ViewCompat.setAccessibilityPaneTitle(scroll, title)
    return scroll
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    load(0)
  }

  override fun onDestroyView() {
    requestId++
    working = false
    super.onDestroyView()
  }

  private fun text(value: CharSequence, heading: Boolean = false): TextView =
    TextView(requireContext()).apply {
      text = value
      textSize = if (heading) 20f else 16f
      val padding = (8 * resources.displayMetrics.density).toInt()
      setPadding(0, padding, 0, padding)
      if (heading) ViewCompat.setAccessibilityHeading(this, true)
      content.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

  private fun button(label: Int, action: () -> Unit): MaterialButton =
    MaterialButton(requireContext()).apply {
      setText(label)
      isAllCaps = false
      minimumHeight = (48 * resources.displayMetrics.density).toInt()
      setOnClickListener { if (!working) action() }
      content.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

  private fun <T> runRequest(
    operation: () -> T,
    failure: () -> Unit,
    success: (T) -> Unit,
  ) {
    if (working) return
    working = true
    val current = ++requestId
    worker.execute {
      val result = runCatching { operation() }
      main.post {
        if (current != requestId || view == null || !isAdded) return@post
        working = false
        result.fold(success, { failure() })
      }
    }
  }

  private fun load(offset: Int) {
    val app = requireContext().applicationContext
    val more = loadMore
    more?.isEnabled = false
    runRequest(
      operation = { StoreFeedbackClient.reviews(app, plugin, offset) },
      failure = {
        if (offset == 0) {
          content.removeAllViews()
          text(getString(R.string.keyboard_store_review_error))
          button(R.string.keyboard_store_retry) { load(0) }
        } else {
          more?.isEnabled = true
          toast(R.string.keyboard_store_review_error)
        }
      },
    ) { page ->
      if (offset == 0) {
        content.removeAllViews()
        reviewIds.clear()
      }
      if (compose) {
        showEditor(page.own)
      } else {
        more?.let { content.removeView(it) }
        page.reviews.filter { reviewIds.add(it.id) }.forEach { showReview(it) }
        nextOffset = page.nextOffset
        loadMore = nextOffset?.let { next -> button(R.string.keyboard_store_review_more) { load(next) } }
      }
    }
  }

  private fun showEditor(own: StoreFeedbackClient.Review?) {
    text(getString(R.string.keyboard_store_review_choose), heading = true)
    val choices = RadioGroup(requireContext()).apply { orientation = LinearLayout.VERTICAL }
    val ids = (1..5).associateWith { View.generateViewId() }
    for ((stars, id) in ids) {
      choices.addView(RadioButton(requireContext()).apply {
        this.id = id
        text = getString(R.string.keyboard_store_review_stars, stars)
        minHeight = (48 * resources.displayMetrics.density).toInt()
      }, RadioGroup.LayoutParams(-1, -2))
    }
    content.addView(choices)
    own?.stars?.let { ids[it]?.let(choices::check) }
    val comment = EditText(requireContext()).apply {
      hint = getString(R.string.keyboard_store_review_comment)
      minLines = 3
      filters = arrayOf(InputFilter.LengthFilter(2000))
      setText(own?.body.orEmpty())
    }
    content.addView(comment, LinearLayout.LayoutParams(-1, -2))
    val save = button(if (own == null) R.string.keyboard_store_review_send else R.string.keyboard_store_review_save) {
      val stars = ids.entries.firstOrNull { it.value == choices.checkedRadioButtonId }?.key ?: return@button
      val body = comment.text.toString()
      val app = requireContext().applicationContext
      mutation(R.string.keyboard_store_review_saved) { StoreFeedbackClient.save(app, plugin, stars, body) }
    }
    save.isEnabled = choices.checkedRadioButtonId != View.NO_ID && choices.checkedRadioButtonId != -1
    choices.setOnCheckedChangeListener { _, checked -> save.isEnabled = checked in ids.values }
    if (own != null) button(R.string.keyboard_store_review_delete) {
      AlertDialog.Builder(requireContext())
        .setMessage(R.string.keyboard_store_review_delete_confirm)
        .setPositiveButton(R.string.keyboard_store_review_delete) { _, _ ->
          val app = requireContext().applicationContext
          mutation(R.string.keyboard_store_review_deleted) { StoreFeedbackClient.delete(app, plugin) }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    }
  }

  private fun showReview(review: StoreFeedbackClient.Review) {
    val author = if (review.own) getString(R.string.keyboard_store_review_own) else review.author
    val label = getString(R.string.keyboard_store_review_stars, review.stars)
    text("$author, $label", heading = true)
    if (review.body.isNotBlank()) text(review.body)
    if (!review.own) button(R.string.keyboard_store_review_report) {
      AlertDialog.Builder(requireContext())
        .setMessage(R.string.keyboard_store_review_report_confirm)
        .setPositiveButton(R.string.keyboard_store_review_report) { _, _ ->
          val app = requireContext().applicationContext
          runRequest(
            operation = { StoreFeedbackClient.report(app, plugin, review.id) },
            failure = { toast(R.string.keyboard_store_review_action_error) },
          ) { toast(R.string.keyboard_store_review_reported) }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    }
  }

  private fun mutation(message: Int, operation: () -> JSONObject) {
    runRequest(operation, { toast(R.string.keyboard_store_review_action_error) }) {
      toast(message)
      parentFragmentManager.popBackStack()
    }
  }

  private fun toast(message: Int) {
    Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
  }

  companion object {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun newInstance(plugin: String, compose: Boolean) = KeyboardStoreReviewFragment().apply {
      arguments = Bundle().apply {
        putString("plugin", plugin)
        putBoolean("compose", compose)
      }
    }
  }
}

