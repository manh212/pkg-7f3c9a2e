package com.google.android.accessibility.talkback.gesture

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.app.AlertDialog
import android.text.Editable
import android.text.TextWatcher
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.labeling.LabelNodeId
import com.google.android.accessibility.talkback.labeling.LabelDialogManager
import com.google.android.accessibility.talkback.notifications.Replacement
import com.google.android.accessibility.talkback.speechdictionary.DictionaryEntry
import com.google.android.accessibility.talkback.speechdictionary.SpeechDictionary
import com.google.android.accessibility.talkback.utils.ClipboardUtils
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.util.LinkedHashSet
import java.util.Locale
import java.util.function.Consumer

object ExtendedToolDialogs {

  private data class ScreenItem(val label: String, val node: AccessibilityNodeInfoCompat)

  enum class SplitMode { PARAGRAPH, SENTENCE, WORD }

  @JvmStatic
  fun showListBrowsing(
    service: AccessibilityService,
    pipeline: Pipeline.FeedbackReturner,
    eventId: EventId?,
    speak: Consumer<String>,
  ): Boolean {
    val root = service.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap)
    if (root == null) {
      speak.accept(service.getString(R.string.extended_list_browsing_empty))
      return false
    }
    val allItems = ArrayList<ScreenItem>()
    collectScreenItems(root, allItems, 0)
    if (allItems.isEmpty()) {
      speak.accept(service.getString(R.string.extended_list_browsing_empty))
      return false
    }
    val filtered = ArrayList<ScreenItem>(allItems)
    val labels = ArrayList<String>(allItems.map { it.label })
    val adapter = ArrayAdapter(service, android.R.layout.simple_list_item_1, labels)

    val container = LinearLayout(service).apply {
      orientation = LinearLayout.VERTICAL
      val pad = (16 * service.resources.displayMetrics.density).toInt()
      setPadding(pad, pad / 2, pad, 0)
    }
    val search = EditText(service).apply {
      hint = service.getString(R.string.extended_list_browsing_search_hint)
      isSingleLine = true
    }
    val listView = ListView(service).apply {
      this.adapter = adapter
    }
    container.addView(search)
    container.addView(listView)

    search.addTextChangedListener(object : TextWatcher {
      override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
      override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
        val query = s?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        filtered.clear()
        labels.clear()
        for (item in allItems) {
          if (query.isEmpty() || item.label.lowercase(Locale.ROOT).contains(query)) {
            filtered.add(item)
            labels.add(item.label)
          }
        }
        adapter.notifyDataSetChanged()
      }

      override fun afterTextChanged(s: Editable?) {}
    })

    val dialog = AlertDialog.Builder(service)
      .setTitle(R.string.extended_list_browsing_title)
      .setView(container)
      .setNegativeButton(android.R.string.cancel, null)
      .create()

    var pendingTarget: AccessibilityNodeInfoCompat? = null
    var pendingClick = false

    listView.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
      pendingTarget = filtered.getOrNull(position)?.node
      pendingClick = true
      dialog.dismiss()
    }
    listView.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, position, _ ->
      pendingTarget = filtered.getOrNull(position)?.node
      pendingClick = false
      dialog.dismiss()
      true
    }

    val talkBack = service as? TalkBackService
    talkBack?.cacheFocusForDialog(null)
    talkBack?.registerDialog(dialog, /* hasEditText= */ true)
    dialog.setOnDismissListener {
      talkBack?.unregisterDialog(dialog)
      val target = pendingTarget
      val shouldClick = pendingClick
      pendingTarget = null
      pendingClick = false
      if (target == null) {
        talkBack?.restoreFocusOnNextWindow()
        return@setOnDismissListener
      }
      Handler(Looper.getMainLooper()).post {
        if (target.refresh()) {
          pipeline.returnFeedback(
            eventId,
            Feedback.focus(
              target,
              FocusActionInfo.builder().setSourceAction(FocusActionInfo.LOGICAL_NAVIGATION).build(),
            ),
          )
          if (shouldClick) {
            val clickable = findClickableNode(target)
            if (clickable != null) {
              pipeline.returnFeedback(
                eventId,
                Feedback.nodeAction(clickable, AccessibilityNodeInfoCompat.ACTION_CLICK),
              )
            }
          }
        }
      }
    }
    return ExtendedGestureActions.showOverlayDialog(dialog)
  }

  @JvmStatic
  fun showFullTextSelection(
    service: AccessibilityService,
    focus: AccessibilityNodeInfoCompat?,
    speak: Consumer<String>,
  ): Boolean {
    if (CopyTextUtils.isHiddenPassword(focus)) {
      speak.accept(service.getString(R.string.granular_editing_password))
      return false
    }
    val rawText = collectSelectionSourceText(service, focus)
    if (rawText.isBlank()) {
      speak.accept(service.getString(R.string.extended_full_text_empty))
      return false
    }
    var mode = SplitMode.PARAGRAPH
    var segments = splitText(rawText, mode)
    var rangeAnchor = -1

    val listView = ListView(service).apply {
      choiceMode = ListView.CHOICE_MODE_MULTIPLE
    }
    val adapter = ArrayAdapter(
      service,
      android.R.layout.simple_list_item_multiple_choice,
      ArrayList(segments),
    )
    listView.adapter = adapter

    val dialog = AlertDialog.Builder(service)
      .setTitle(R.string.extended_full_text_title)
      .setView(listView)
      .setPositiveButton(R.string.extended_full_text_copy) { _, _ ->
        val selected = ArrayList<String>()
        val checked = listView.checkedItemPositions
        for (i in segments.indices) {
          if (checked.get(i)) {
            selected.add(segments[i])
          }
        }
        if (selected.isEmpty()) {
          speak.accept(service.getString(R.string.extended_full_text_nothing_selected))
        } else {
          val joiner = if (mode == SplitMode.WORD) " " else "\n"
          ClipboardUtils.copyToClipboard(service, selected.joinToString(joiner))
          speak.accept(service.getString(R.string.extended_full_text_copied, selected.size))
        }
      }
      .setNeutralButton(R.string.extended_full_text_mode_paragraph, null)
      .setNegativeButton(android.R.string.cancel, null)
      .create()

    listView.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, position, _ ->
      if (rangeAnchor < 0) {
        rangeAnchor = position
        listView.setItemChecked(position, true)
        speak.accept(service.getString(R.string.extended_full_text_range_start))
      } else {
        val start = minOf(rangeAnchor, position)
        val end = maxOf(rangeAnchor, position)
        for (i in start..end) {
          listView.setItemChecked(i, true)
        }
        rangeAnchor = -1
        speak.accept(service.getString(R.string.extended_full_text_range_done, end - start + 1))
      }
      true
    }

    val talkBack = service as? TalkBackService
    talkBack?.cacheFocusForDialog(focus)
    talkBack?.registerDialog(dialog, /* hasEditText= */ false)
    dialog.setOnDismissListener {
      talkBack?.unregisterDialog(dialog)
      talkBack?.restoreFocusOnNextWindow()
    }
    if (!ExtendedGestureActions.showOverlayDialog(dialog)) {
      talkBack?.unregisterDialog(dialog)
      return false
    }
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
      mode = when (mode) {
        SplitMode.PARAGRAPH -> SplitMode.SENTENCE
        SplitMode.SENTENCE -> SplitMode.WORD
        SplitMode.WORD -> SplitMode.PARAGRAPH
      }
      rangeAnchor = -1
      segments = splitText(rawText, mode)
      listView.clearChoices()
      adapter.clear()
      adapter.addAll(segments)
      adapter.notifyDataSetChanged()
      val labelRes = when (mode) {
        SplitMode.PARAGRAPH -> R.string.extended_full_text_mode_paragraph
        SplitMode.SENTENCE -> R.string.extended_full_text_mode_sentence
        SplitMode.WORD -> R.string.extended_full_text_mode_word
      }
      dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setText(labelRes)
      speak.accept(service.getString(labelRes))
    }
    return true
  }

  @JvmStatic
  fun showReadingMode(
    service: AccessibilityService,
    speak: Consumer<String>,
  ): Boolean {
    val root = service.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap)
    if (root == null) {
      speak.accept(service.getString(R.string.extended_reading_mode_empty))
      return false
    }
    val blocks = extractReadableBlocks(root)
    if (blocks.isEmpty()) {
      speak.accept(service.getString(R.string.extended_reading_mode_empty))
      return false
    }
    val listView = ListView(service).apply {
      adapter = ArrayAdapter(service, android.R.layout.simple_list_item_1, blocks)
    }
    val dialog = AlertDialog.Builder(service)
      .setTitle(R.string.extended_reading_mode_title)
      .setView(listView)
      .setPositiveButton(R.string.extended_reading_mode_read_all) { _, _ ->
        speak.accept(blocks.joinToString("\n"))
      }
      .setNeutralButton(R.string.extended_reading_mode_copy_all) { _, _ ->
        ClipboardUtils.copyToClipboard(service, blocks.joinToString("\n\n"))
        speak.accept(service.getString(R.string.extended_reading_mode_copied))
      }
      .setNegativeButton(android.R.string.cancel, null)
      .create()
    return ExtendedGestureActions.showOverlayDialog(dialog)
  }

  @JvmStatic
  fun editNodeAlias(
    service: AccessibilityService,
    focus: AccessibilityNodeInfoCompat?,
    pipeline: Pipeline.FeedbackReturner,
    speak: Consumer<String>,
  ): Boolean {
    if (focus == null) {
      speak.accept(service.getString(R.string.extended_alias_unavailable))
      return false
    }
    val resourceName = LabelNodeId.resourceName(focus)
    if (resourceName.isNullOrBlank()) {
      speak.accept(service.getString(R.string.extended_alias_unavailable))
      return false
    }
    val existing =
      (service as? TalkBackService)?.getLabelManager()?.getLabelForViewIdFromCache(resourceName)
    return if (existing != null) {
      LabelDialogManager.editLabel(service, existing.id, true, pipeline)
    } else {
      LabelDialogManager.addLabel(service, resourceName, true, pipeline)
    }
  }

  @JvmStatic
  fun addContentBlacklist(
    service: AccessibilityService,
    focus: AccessibilityNodeInfoCompat?,
    speak: Consumer<String>,
  ): Boolean {
    val initialText = nodeDisplayText(focus)
    val currentPkg = focus?.packageName?.toString().orEmpty().ifEmpty { SpeechDictionary.currentApp() }
    val container = LinearLayout(service).apply {
      orientation = LinearLayout.VERTICAL
      val pad = (16 * service.resources.displayMetrics.density).toInt()
      setPadding(pad, pad / 2, pad, 0)
    }
    val input = EditText(service).apply {
      hint = service.getString(R.string.extended_blacklist_hint)
      setText(initialText)
    }
    val appOnly = CheckBox(service).apply {
      text = service.getString(R.string.extended_dictionary_app_only)
      isChecked = currentPkg.isNotEmpty()
    }
    container.addView(input)
    container.addView(appOnly)

    val dialog = AlertDialog.Builder(service)
      .setTitle(R.string.extended_blacklist_title)
      .setView(container)
      .setPositiveButton(android.R.string.ok) { _, _ ->
        val phrase = input.text?.toString()?.trim().orEmpty()
        if (phrase.isNotEmpty()) {
          val prefs = SharedPreferencesUtils.getSharedPreferences(service)
          val scopeApp = if (appOnly.isChecked) currentPkg else ""
          val entry = DictionaryEntry(
            replacement = Replacement(find = phrase, replace = "", regex = false, wholeWord = false),
            app = scopeApp,
            appName = scopeApp,
          )
          SpeechDictionary.saveAndApply(service, prefs, entry)
          speak.accept(service.getString(R.string.extended_blacklist_saved))
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .create()
    val talkBack = service as? TalkBackService
    talkBack?.cacheFocusForDialog(focus)
    talkBack?.registerDialog(dialog, /* hasEditText= */ true)
    dialog.setOnDismissListener {
      talkBack?.unregisterDialog(dialog)
      talkBack?.restoreFocusOnNextWindow()
    }
    val shown = ExtendedGestureActions.showOverlayDialog(dialog)
    if (!shown) {
      talkBack?.unregisterDialog(dialog)
    }
    return shown
  }

  @JvmStatic
  fun editDictionary(
    service: AccessibilityService,
    focus: AccessibilityNodeInfoCompat?,
    speak: Consumer<String>,
  ): Boolean {
    val initialText = nodeDisplayText(focus)
    val currentPkg = focus?.packageName?.toString().orEmpty().ifEmpty { SpeechDictionary.currentApp() }
    val prefs = SharedPreferencesUtils.getSharedPreferences(service)
    val existing = SpeechDictionary.findMatchingEntry(
      SpeechDictionary.read(prefs),
      initialText,
      currentPkg,
    )
    val container = LinearLayout(service).apply {
      orientation = LinearLayout.VERTICAL
      val pad = (16 * service.resources.displayMetrics.density).toInt()
      setPadding(pad, pad / 2, pad, 0)
    }
    val findInput = EditText(service).apply {
      hint = service.getString(R.string.extended_dictionary_find_hint)
      setText(initialText)
    }
    val replaceInput = EditText(service).apply {
      hint = service.getString(R.string.extended_dictionary_replace_hint)
      setText(existing?.replacement?.replace.orEmpty())
    }
    val appOnly = CheckBox(service).apply {
      text = service.getString(R.string.extended_dictionary_app_only)
      isChecked = existing?.app?.isNotEmpty() ?: currentPkg.isNotEmpty()
    }
    container.addView(findInput)
    container.addView(replaceInput)
    container.addView(appOnly)

    val dialog = AlertDialog.Builder(service)
      .setTitle(R.string.extended_dictionary_title)
      .setView(container)
      .setPositiveButton(android.R.string.ok) { _, _ ->
        val findText = findInput.text?.toString()?.trim().orEmpty()
        val replaceText = replaceInput.text?.toString().orEmpty()
        if (findText.isNotEmpty()) {
          val scopeApp = if (appOnly.isChecked) currentPkg else ""
          val entry = DictionaryEntry(
            replacement = Replacement(find = findText, replace = replaceText, regex = false, wholeWord = false),
            app = scopeApp,
            appName = scopeApp,
          )
          SpeechDictionary.saveAndApply(service, prefs, entry)
          speak.accept(service.getString(R.string.extended_dictionary_saved))
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .create()
    val talkBack = service as? TalkBackService
    talkBack?.cacheFocusForDialog(focus)
    talkBack?.registerDialog(dialog, /* hasEditText= */ true)
    dialog.setOnDismissListener {
      talkBack?.unregisterDialog(dialog)
      talkBack?.restoreFocusOnNextWindow()
    }
    val shown = ExtendedGestureActions.showOverlayDialog(dialog)
    if (!shown) {
      talkBack?.unregisterDialog(dialog)
    }
    return shown
  }

  @JvmStatic
  fun splitText(rawText: String, mode: SplitMode): List<String> {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) return emptyList()
    val parts = when (mode) {
      SplitMode.PARAGRAPH -> trimmed.split(Regex("\\r?\\n+"))
      SplitMode.SENTENCE -> trimmed.split(Regex("(?<=[.!?。！？])\\s+|\\r?\\n+"))
      SplitMode.WORD -> trimmed.split(Regex("\\s+"))
    }
    return parts.map { it.trim() }.filter { it.isNotEmpty() }
  }

  @JvmStatic
  fun filterReadableBlocks(candidates: List<String>): List<String> {
    val result = LinkedHashSet<String>()
    for (raw in candidates) {
      val cleaned = raw.trim().replace(Regex("\\s+"), " ")
      if (cleaned.length >= 12) {
        result.add(cleaned)
      }
    }
    if (result.isEmpty()) {
      for (raw in candidates) {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isNotEmpty()) {
          result.add(cleaned)
        }
      }
    }
    return result.toList()
  }

  private fun extractReadableBlocks(root: AccessibilityNodeInfoCompat): List<String> {
    val raw = ArrayList<String>()
    collectReadableTexts(root, raw, 0)
    return filterReadableBlocks(raw)
  }

  private fun collectReadableTexts(
    node: AccessibilityNodeInfoCompat,
    out: MutableList<String>,
    depth: Int,
  ) {
    if (depth > 25 || out.size >= 400 || !node.isVisibleToUser || CopyTextUtils.isHiddenPassword(node)) return
    val text = node.text?.toString()?.trim().orEmpty()
    if (text.isNotEmpty()) {
      out.add(text)
    } else if (node.childCount == 0) {
      val desc = node.contentDescription?.toString()?.trim().orEmpty()
      if (desc.isNotEmpty()) {
        out.add(desc)
      }
    }
    for (i in 0 until node.childCount) {
      val child = node.getChild(i) ?: continue
      collectReadableTexts(child, out, depth + 1)
    }
  }

  private fun collectSelectionSourceText(
    service: AccessibilityService,
    focus: AccessibilityNodeInfoCompat?,
  ): String {
    val focusedText = nodeDisplayText(focus)
    if (focusedText.isNotEmpty()) return focusedText
    val root = service.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap) ?: return ""
    return extractReadableBlocks(root).joinToString("\n")
  }

  private fun collectScreenItems(
    node: AccessibilityNodeInfoCompat,
    out: MutableList<ScreenItem>,
    depth: Int,
  ) {
    if (depth > 25 || out.size >= 300 || !node.isVisibleToUser) return
    val label = nodeDisplayText(node)
    if (label.isNotEmpty() && (node.isClickable || node.isFocusable || node.childCount == 0)) {
      out.add(ScreenItem(label, AccessibilityNodeInfoCompat.obtain(node)))
    }
    for (i in 0 until node.childCount) {
      val child = node.getChild(i) ?: continue
      collectScreenItems(child, out, depth + 1)
    }
  }

  private fun nodeDisplayText(node: AccessibilityNodeInfoCompat?): String {
    if (node == null || CopyTextUtils.isHiddenPassword(node)) return ""
    val text = AccessibilityNodeInfoUtils.getNodeText(node)?.toString()?.trim().orEmpty()
    if (text.isNotEmpty()) return text
    return node.contentDescription?.toString()?.trim().orEmpty()
  }

  private fun findClickableNode(node: AccessibilityNodeInfoCompat): AccessibilityNodeInfoCompat? {
    var current: AccessibilityNodeInfoCompat? = node
    var hops = 0
    while (current != null && hops < 6) {
      if (current.isClickable) return current
      current = current.parent
      hops++
    }
    return null
  }
}
