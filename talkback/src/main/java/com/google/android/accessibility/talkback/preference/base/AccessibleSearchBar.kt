package com.google.android.accessibility.talkback.preference.base

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText

class AccessibleSearchBar(context: Context) : LinearLayout(context) {

  interface Listener {
    fun onQueryChanged(query: String)

    fun onQuerySubmitted(query: String) {}
  }

  val input: KeyboardSafeEditText
  val clearButton: Button

  private var listener: Listener? = null
  private var updatingText = false

  init {
    orientation = HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    val density = context.resources.displayMetrics.density
    val horizontalPad = (12 * density).toInt()
    val verticalPad = (4 * density).toInt()
    setPadding(horizontalPad, verticalPad, horizontalPad, verticalPad)

    input =
      KeyboardSafeEditText(context).apply {
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        setOnEditorActionListener { _, actionId, _ ->
          if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
            listener?.onQuerySubmitted(getQuery())
            true
          } else {
            false
          }
        }
        addTextChangedListener(
          object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
              val value = s?.toString().orEmpty()
              updateClearVisibility(value)
              if (!updatingText) {
                listener?.onQueryChanged(value)
              }
            }

            override fun afterTextChanged(s: Editable?) {}
          }
        )
      }

    clearButton =
      Button(context).apply {
        text = context.getString(R.string.commands_search_clear)
        isAllCaps = false
        visibility = View.GONE
        setOnClickListener {
          setQuery("", notify = true)
          input.requestFocus()
        }
      }

    addView(
      input,
      LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
    )
    addView(
      clearButton,
      LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ).apply { marginStart = (8 * density).toInt() },
    )
  }

  fun setHint(hint: CharSequence?) {
    input.hint = hint
  }

  fun setListener(listener: Listener?) {
    this.listener = listener
  }

  fun getQuery(): String = input.text?.toString().orEmpty()

  @JvmOverloads
  fun setQuery(value: String, notify: Boolean = true) {
    val current = getQuery()
    if (current == value) {
      updateClearVisibility(value)
      return
    }
    updatingText = !notify
    try {
      input.setText(value)
      input.setSelection(value.length)
      updateClearVisibility(value)
    } finally {
      updatingText = false
    }
  }

  fun dismissKeyboard() {
    input.clearFocus()
    val keyboard =
      context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    keyboard?.hideSoftInputFromWindow(input.windowToken, 0)
  }

  override fun clearFocus() {
    input.clearFocus()
    super.clearFocus()
  }

  private fun updateClearVisibility(value: String) {
    clearButton.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
  }
}
