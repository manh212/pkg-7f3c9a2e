/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.scripting

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.material.MaterialComponentUtils
import com.google.android.accessibility.utils.widget.DialogUtils
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import org.json.JSONArray
import org.json.JSONObject

object ItemInspector {
  /** A part of an item's details: a heading and its lines, each a name and a value. */
  data class Section(@StringRes val title: Int, val lines: List<Pair<String, String>>)

  private val exporting = AtomicBoolean(false)
  private var choiceDialog: AlertDialog? = null

  /**
   * Opens a window with the details of [node], under a heading for each part. Returns what to say
   * instead when there is no item.
   */
  @JvmStatic
  fun show(context: Context, node: AccessibilityNodeInfoCompat?): String? {
    node ?: return context.getString(R.string.script_inspect_no_item)
    context.startActivity(ItemDetailsActivity.intent(context, report(context, node)))
    return null
  }

  /** Copies the details of [node] as text, and returns what to say. */
  @JvmStatic
  fun copy(context: Context, node: AccessibilityNodeInfoCompat?): String {
    node ?: return context.getString(R.string.script_inspect_no_item)
    context.copyToClipboard(
      context.getString(R.string.script_inspect_clip_label),
      plainText(context, report(context, node)),
    )
    return context.getString(R.string.item_details_copied_all)
  }

  /**
   * The details of [node]: the texts and item types it has, the items in it, the id and role
   * scripts match, and the app it is in. Parts with nothing in them are left out.
   */
  fun report(context: Context, node: AccessibilityNodeInfoCompat): List<Section> {
    val role = ScriptRoles.role(node)
    val script =
      lines(
        "id" to node.viewIdResourceName,
        "role" to role,
        "appRole" to ScriptRoles.appRole(node).takeIf { it != role },
        "className" to node.className,
        "rules" to Scripts.rule(node)?.sources?.joinToString("; "),
      ) +
        listOfNotNull(
          ("" to context.getString(R.string.item_details_no_id)).takeIf {
            node.viewIdResourceName == null
          }
        )
    return listOf(
        Section(R.string.item_details_texts, lines(*texts(node).toTypedArray())),
        Section(R.string.item_details_types, itemTypes(context, node).map { "" to it }),
        Section(R.string.item_details_inside, innerTree(node)),
        Section(R.string.item_details_script, script),
        Section(
          R.string.item_details_app,
          lines(
            "app" to node.packageName,
            "activity" to Scripts.currentActivity(),
            "window" to Scripts.currentWindowTitle(),
          ),
        ),
      )
      .filter { it.lines.isNotEmpty() }
  }

  /** [sections] as text: each heading, then its lines, with a blank line between parts. */
  fun plainText(context: Context, sections: List<Section>): String =
    sections.joinToString("\n\n") { section ->
      (listOf(context.getString(section.title)) + section.lines.map(::lineText)).joinToString("\n")
    }

  /** A line of a part: "name: value", or the value alone when it has no name. */
  fun lineText(line: Pair<String, String>): String =
    if (line.first.isEmpty()) line.second else "${line.first}: ${line.second}"

  private fun lines(vararg values: Pair<String, CharSequence?>): List<Pair<String, String>> =
    values.mapNotNull { (name, value) ->
      value?.toString()?.takeIf { it.isNotEmpty() }?.let { name to it }
    }

  /** The texts of [node]: its text, description, hint and state. */
  private fun texts(node: AccessibilityNodeInfoCompat): List<Pair<String, CharSequence?>> =
    listOf(
      "text" to node.text,
      "description" to node.contentDescription,
      "hint" to node.hintText,
      "state" to node.stateDescription,
    )

  /**
   * The item types [node] is, by their titles. Meridian has no macros package, so this is empty
   * and the Item types part is left out; the part is kept so a future macros port can fill it in.
   */
  @Suppress("UNUSED_PARAMETER")
  private fun itemTypes(context: Context, node: AccessibilityNodeInfoCompat): List<String> =
    emptyList()

  /**
   * The items in [node] in reading order, each under the item it is in: its level (1 for the items
   * directly in [node]), class, whether it can be clicked, and its texts. Items with no text that
   * can't be clicked are left out, but the items in them are listed.
   */
  private fun innerTree(node: AccessibilityNodeInfoCompat): List<Pair<String, String>> {
    val lines = mutableListOf<Pair<String, String>>()
    var count = 0
    fun visit(item: AccessibilityNodeInfoCompat, level: Int) {
      for (child in item.childrenInReadingOrder()) {
        if (count >= MAX_TREE_ITEMS || lines.size >= MAX_TREE_LINES) return
        count++
        if (!child.isVisibleToUser) continue
        val texts =
          texts(child).mapNotNull { (name, value) ->
            value?.toString()?.takeIf { it.isNotEmpty() }?.let { "$name: $it" }
          }
        val clickable =
          listOfNotNull(
            "clickable".takeIf { child.isClickable },
            "longClickable".takeIf { child.isLongClickable },
          )
        if (texts.isNotEmpty() || clickable.isNotEmpty()) {
          val parts =
            listOfNotNull(child.className?.toString()?.substringAfterLast('.')) + clickable + texts
          lines += "level $level" to parts.joinToString("; ")
        }
        if (level < MAX_TREE_LEVEL) visit(child, level + 1)
      }
    }
    visit(node, 1)
    return lines
  }

  /**
   * Auto-scrolls the current screen, exports all captured accessibility trees (multi-window +
   * bounds, actions, focusability, semantics) to a JSON file, and opens the Android share sheet.
   *
   * Kept under the legacy [copyScreenTree] name for binary/caller compatibility with existing
   * menu/gesture bindings.
   */
  @JvmStatic
  fun copyScreenTree(context: Context, node: AccessibilityNodeInfoCompat?, done: Consumer<String>) {
    val showChoices = Runnable {
      choiceDialog?.dismiss()
      val items = arrayOf<CharSequence>(
        context.getString(R.string.script_tree_action_share),
        context.getString(R.string.script_tree_action_copy),
      )
      val dialog =
        MaterialComponentUtils.alertDialogBuilder(context)
          .setTitle(R.string.shortcut_copy_screen_tree)
          .setItems(items) { d, which ->
            d.dismiss()
            when (which) {
              0 -> exportScreenTree(context, node, done)
              1 -> copyScreenTreeToClipboard(context, node, done)
            }
          }
          .setNegativeButton(android.R.string.cancel, null)
          .create()
      if (context is AccessibilityService) {
        dialog.window?.let(DialogUtils::setWindowTypeToDialog)
      }
      choiceDialog = dialog
      dialog.setOnDismissListener { if (choiceDialog === dialog) choiceDialog = null }
      dialog.show()
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
      showChoices.run()
    } else {
      Handler(Looper.getMainLooper()).post(showChoices)
    }
  }

  @JvmStatic
  fun exportScreenTree(
    context: Context,
    node: AccessibilityNodeInfoCompat?,
    done: Consumer<String>,
  ) {
    if (!exporting.compareAndSet(false, true)) return
    val main = Handler(Looper.getMainLooper())
    treeReader.execute {
      try {
        val result = buildAndSaveExport(context, node)
        main.post {
          if (result == null) {
            done.accept(context.getString(R.string.script_tree_none))
          } else {
            shareExportFile(context, result.file)
            done.accept(context.getString(R.string.script_tree_copied, result.totalNodes))
          }
        }
      } catch (e: RuntimeException) {
        main.post { done.accept(context.getString(R.string.script_tree_none)) }
      } finally {
        exporting.set(false)
      }
    }
  }

  @JvmStatic
  fun copyScreenTreeToClipboard(
    context: Context,
    node: AccessibilityNodeInfoCompat?,
    done: Consumer<String>,
  ) {
    if (!exporting.compareAndSet(false, true)) return
    val main = Handler(Looper.getMainLooper())
    treeReader.execute {
      try {
        val result = buildAndSaveExport(context, node)
        if (result == null) {
          main.post { done.accept(context.getString(R.string.script_tree_none)) }
          return@execute
        }
        val pretty = result.json.toString(2)
        val payload =
          if (pretty.length <= MAX_CLIPBOARD_CHARS) pretty
          else result.json.toString()
        main.post {
          if (payload.length <= MAX_CLIPBOARD_CHARS) {
            try {
              val copied =
                context.copyToClipboard(
                  context.getString(R.string.script_tree_clip_label),
                  payload,
                )
              if (copied) {
                done.accept(
                  context.getString(R.string.script_tree_copied_clipboard, result.totalNodes)
                )
                return@post
              }
            } catch (_: RuntimeException) {
              // Binder TransactionTooLargeException or clipboard error: fall back to share sheet.
            }
          }
          shareExportFile(context, result.file)
          done.accept(context.getString(R.string.script_tree_clipboard_too_large))
        }
      } catch (e: RuntimeException) {
        main.post { done.accept(context.getString(R.string.script_tree_none)) }
      } finally {
        exporting.set(false)
      }
    }
  }

  internal data class ExportResult(val file: File, val totalNodes: Int, val json: JSONObject)

  internal fun buildAndSaveExport(
    context: Context,
    node: AccessibilityNodeInfoCompat?,
  ): ExportResult? {
    val service = context as? AccessibilityService
    var initialRoot = resolveTargetRoot(context, service, node)
    // If triggered from Meridian's own context menu, wait briefly for the menu window to dismiss.
    if (service != null && initialRoot?.packageName?.toString() == context.packageName) {
      sleepQuietly(MENU_DISMISS_WAIT_MS)
      initialRoot = resolveTargetRoot(context, service, null) ?: initialRoot
    }
    val root = initialRoot ?: return null

    val initialApp = root.packageName?.toString()
    val metrics = context.resources.displayMetrics
    val screenObj =
      JSONObject()
        .put("width", metrics.widthPixels)
        .put("height", metrics.heightPixels)
        .put("density", metrics.density.toDouble())

    val pages = JSONArray()
    var totalNodesAllPages = 0

    // Step 0: full multi-window snapshot of the initial screen.
    val step0Windows = collectWindowsSnapshot(service, root)
    var step0NodeCount = 0
    for (i in 0 until step0Windows.length()) {
      step0NodeCount += step0Windows.getJSONObject(i).optInt("totalNodes", 0)
    }
    totalNodesAllPages += step0NodeCount
    pages.put(
      JSONObject()
        .put("step", 0)
        .put("totalNodes", step0NodeCount)
        .put("windows", step0Windows)
    )

    // Auto-scroll capture if a scrollable container exists on the main app window.
    var stopReason = "no_scrollable"
    var scrollableInfo: JSONObject? = null
    val initialScrollable = findBestScrollable(root, node, metrics.heightPixels)
    if (initialScrollable != null) {
      scrollableInfo = describeScrollableTarget(initialScrollable)
      var previousSignature = buildScrollSignature(initialScrollable)
      var stepsDone = 0
      stopReason = "max_steps"

      while (stepsDone < MAX_SCROLL_STEPS) {
        val currentRoot =
          if (stepsDone == 0) root
          else (service?.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap) ?: break)
        if (initialApp != null && currentRoot.packageName?.toString() != initialApp) {
          stopReason = "app_changed"
          break
        }
        val scroller =
          if (stepsDone == 0) initialScrollable
          else findMatchingScrollable(currentRoot, scrollableInfo, metrics.heightPixels)
        if (scroller == null) {
          stopReason = "scrollable_lost"
          break
        }
        val scrolled =
          scroller.performAction(AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD) ||
            scroller.performAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_DOWN.id)
        if (!scrolled) {
          stopReason = "end_of_scroll"
          break
        }
        sleepQuietly(SCROLL_SETTLE_MS)

        val nextRoot = service?.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap)
        if (nextRoot == null) {
          stopReason = "window_lost"
          break
        }
        if (initialApp != null && nextRoot.packageName?.toString() != initialApp) {
          stopReason = "app_changed"
          break
        }
        val nextScroller = findMatchingScrollable(nextRoot, scrollableInfo, metrics.heightPixels)
        val nextSignature = buildScrollSignature(nextScroller ?: nextRoot)
        if (nextSignature == previousSignature) {
          stopReason = "unchanged_content"
          break
        }
        previousSignature = nextSignature
        stepsDone++

        val pageSnap = captureRootTree(nextRoot)
        totalNodesAllPages += pageSnap.totalNodes
        pages.put(
          JSONObject()
            .put("step", stepsDone)
            .put("totalNodes", pageSnap.totalNodes)
            .put("truncated", pageSnap.truncated)
            .putOpt("focusedPath", pageSnap.focusedPath)
            .put("root", pageSnap.rootJson)
        )
      }
    }

    val scrollCapture =
      JSONObject()
        .put("performed", pages.length() > 1)
        .put("pages", pages.length())
        .put("stopReason", stopReason)
        .putOpt("scrollable", scrollableInfo)

    val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date())
    val exportJson =
      JSONObject()
        .put("schemaVersion", 2)
        .put("exportedAt", timestamp)
        .putOpt("app", initialApp)
        .putOpt("activity", Scripts.currentActivity())
        .putOpt("window", Scripts.currentWindowTitle())
        .put("screen", screenObj)
        .put("scrollCapture", scrollCapture)
        .put("totalNodes", totalNodesAllPages)
        .put("pages", pages)

    val outFile = writeExportFile(context, initialApp, exportJson)
    return ExportResult(outFile, totalNodesAllPages, exportJson)
  }

  private fun resolveTargetRoot(
    context: Context,
    service: AccessibilityService?,
    node: AccessibilityNodeInfoCompat?,
  ): AccessibilityNodeInfoCompat? {
    val active = service?.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap)
    val fromNode = node?.let(AccessibilityNodeInfoUtils::getRoot)
    if (fromNode != null && fromNode.packageName?.toString() != context.packageName) {
      return fromNode
    }
    if (active != null && active.packageName?.toString() != context.packageName) {
      return active
    }
    return fromNode ?: active
  }

  private fun collectWindowsSnapshot(
    service: AccessibilityService?,
    fallbackRoot: AccessibilityNodeInfoCompat,
  ): JSONArray {
    val result = JSONArray()
    val serviceWindows =
      try {
        service?.windows
      } catch (_: RuntimeException) {
        null
      }
    if (!serviceWindows.isNullOrEmpty()) {
      for (win in serviceWindows) {
        val type = win.type
        // Include app windows, overlays, and system dialogs; skip input method unless active.
        if (
          type != AccessibilityWindowInfo.TYPE_APPLICATION &&
            type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
            type != AccessibilityWindowInfo.TYPE_SYSTEM
        ) {
          continue
        }
        val winRoot = win.root?.let(AccessibilityNodeInfoCompat::wrap) ?: continue
        val snap = captureRootTree(winRoot)
        val rect = Rect()
        win.getBoundsInScreen(rect)
        result.put(
          JSONObject()
            .put("windowId", win.id)
            .put("type", windowTypeName(type))
            .put("layer", win.layer)
            .putOpt("title", win.title?.toString())
            .put("active", win.isActive)
            .put("focused", win.isFocused)
            .put("bounds", rectArray(rect))
            .put("totalNodes", snap.totalNodes)
            .put("truncated", snap.truncated)
            .putOpt("focusedPath", snap.focusedPath)
            .put("root", snap.rootJson)
        )
      }
    }
    if (result.length() == 0) {
      val snap = captureRootTree(fallbackRoot)
      result.put(
        JSONObject()
          .put("type", "APPLICATION")
          .put("active", true)
          .put("totalNodes", snap.totalNodes)
          .put("truncated", snap.truncated)
          .putOpt("focusedPath", snap.focusedPath)
          .put("root", snap.rootJson)
      )
    }
    return result
  }

  internal data class TreeSnapshot(
    val rootJson: JSONObject,
    val totalNodes: Int,
    val truncated: Boolean,
    val focusedPath: String?,
  )

  internal fun captureRootTree(root: AccessibilityNodeInfoCompat): TreeSnapshot {
    val rootPkg = root.packageName?.toString()
    var count = 0
    var truncated = false
    var focusedPath: String? = null
    val boundsRect = Rect()

    fun describe(item: AccessibilityNodeInfoCompat, depth: Int, path: String): JSONObject =
      JSONObject().apply {
        count++
        if (focusedPath == null && item.isAccessibilityFocused) {
          focusedPath = path
        }
        putOpt("id", item.viewIdResourceName)
        val fullClassName = item.className?.toString()
        val shortClass = fullClassName?.substringAfterLast('.')
        putOpt("class", shortClass)
        if (
          fullClassName != null &&
            !fullClassName.startsWith("android.view.") &&
            !fullClassName.startsWith("android.widget.")
        ) {
          put("fullClass", fullClassName)
        }
        val itemPkg = item.packageName?.toString()
        if (itemPkg != null && itemPkg != rootPkg) {
          put("pkg", itemPkg)
        }
        putOpt("role", ScriptRoles.role(item).takeIf { it != "none" })
        putOpt("roleDesc", item.roleDescription?.toString()?.takeIf { it.isNotEmpty() })
        putOpt("paneTitle", item.paneTitle?.toString()?.takeIf { it.isNotEmpty() })
        putOpt("text", AccessibilityNodeInfoUtils.getText(item)?.toString())
        putOpt("description", item.contentDescription?.toString())
        putOpt("hint", item.hintText?.toString())
        putOpt("state", item.stateDescription?.toString())
        putOpt("tooltip", item.tooltipText?.toString()?.takeIf { it.isNotEmpty() })

        item.getBoundsInScreen(boundsRect)
        put("bounds", rectArray(boundsRect))
        if (item.drawingOrder > 0) {
          put("drawingOrder", item.drawingOrder)
        }

        item.collectionInfo?.let { ci ->
          put(
            "collection",
            JSONObject()
              .put("rows", ci.rowCount)
              .put("cols", ci.columnCount)
              .put("hierarchical", ci.isHierarchical),
          )
        }
        item.collectionItemInfo?.let { cii ->
          put(
            "collectionItem",
            JSONObject()
              .put("row", cii.rowIndex)
              .put("col", cii.columnIndex)
              .put("rowSpan", cii.rowSpan)
              .put("colSpan", cii.columnSpan),
          )
        }
        item.rangeInfo?.let { ri ->
          put(
            "range",
            JSONObject()
              .put("type", ri.type)
              .put("min", ri.min.toDouble())
              .put("max", ri.max.toDouble())
              .put("current", ri.current.toDouble()),
          )
        }
        item.labeledBy?.let { labelNode ->
          val labelSummary =
            labelNode.text?.toString()
              ?: labelNode.contentDescription?.toString()
              ?: labelNode.viewIdResourceName
          putOpt("labeledBy", labelSummary)
        }

        putList("flags", FLAGS.filter { (_, test) -> test(item) }.map { it.first })
        putList("actions", formatActions(item))
        putList("rules", Scripts.rule(item)?.sources.orEmpty())

        val totalChildren = item.childCount
        if (totalChildren > 0) {
          if (depth >= MAX_DEPTH || count >= MAX_ITEMS_PER_PAGE) {
            truncated = true
            put("truncated", true)
            put("totalChildren", totalChildren)
          } else {
            val childList = mutableListOf<JSONObject>()
            val children = item.children()
            for ((index, child) in children.withIndex()) {
              if (count >= MAX_ITEMS_PER_PAGE) {
                truncated = true
                put("truncated", true)
                put("totalChildren", totalChildren)
                break
              }
              childList += describe(child, depth + 1, "$path/$index")
            }
            putList("children", childList)
          }
        }
      }

    val rootJson = describe(root, 0, "0")
    return TreeSnapshot(rootJson, count, truncated, focusedPath)
  }

  private fun formatActions(item: AccessibilityNodeInfoCompat): List<String> {
    val result = mutableListOf<String>()
    for (action in item.actionList) {
      val id = action.id
      val label = action.label?.toString()?.takeIf { it.isNotBlank() }
      val standardName = STANDARD_ACTION_NAMES[id]
      when {
        standardName != null && label != null -> result += "$standardName:$label"
        standardName != null -> result += standardName
        label != null -> result += "CUSTOM:$label ($id)"
      }
    }
    return result
  }

  private fun findBestScrollable(
    root: AccessibilityNodeInfoCompat,
    focusedNode: AccessibilityNodeInfoCompat?,
    screenHeight: Int,
  ): AccessibilityNodeInfoCompat? {
    // 1. Prefer a scrollable ancestor of the currently focused node if sufficiently large.
    var cursor = focusedNode
    while (cursor != null) {
      if (isCandidateScrollable(cursor, screenHeight)) return cursor
      cursor = cursor.parent
    }
    // 2. Otherwise pick the largest visible scrollable container in the tree.
    var best: AccessibilityNodeInfoCompat? = null
    var bestArea = 0L
    val rect = Rect()
    var visited = 0
    fun walk(n: AccessibilityNodeInfoCompat) {
      if (visited >= MAX_ITEMS_PER_PAGE) return
      visited++
      if (isCandidateScrollable(n, screenHeight)) {
        n.getBoundsInScreen(rect)
        val area = rect.width().toLong() * rect.height().toLong()
        if (area > bestArea) {
          bestArea = area
          best = n
        }
      }
      for (c in n.children()) walk(c)
    }
    walk(root)
    return best
  }

  private fun findMatchingScrollable(
    root: AccessibilityNodeInfoCompat,
    targetInfo: JSONObject?,
    screenHeight: Int,
  ): AccessibilityNodeInfoCompat? {
    val targetId = targetInfo?.optString("id")?.takeIf { it.isNotEmpty() }
    val targetClass = targetInfo?.optString("class")?.takeIf { it.isNotEmpty() }
    var matchedById: AccessibilityNodeInfoCompat? = null
    var visited = 0
    fun walk(n: AccessibilityNodeInfoCompat) {
      if (visited >= MAX_ITEMS_PER_PAGE || matchedById != null) return
      visited++
      if (isCandidateScrollable(n, screenHeight)) {
        val idMatch = targetId != null && n.viewIdResourceName == targetId
        val classMatch = targetClass == null || n.className?.toString() == targetClass
        if (idMatch && classMatch) {
          matchedById = n
          return
        }
      }
      for (c in n.children()) walk(c)
    }
    if (targetId != null) walk(root)
    return matchedById ?: findBestScrollable(root, null, screenHeight)
  }

  private fun isCandidateScrollable(node: AccessibilityNodeInfoCompat, screenHeight: Int): Boolean {
    if (!node.isVisibleToUser || !node.isScrollable) return false
    val supportsForward =
      node.actionList.any {
        it.id == AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD ||
          it.id == AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_DOWN.id
      }
    if (!supportsForward) return false
    val rect = Rect()
    node.getBoundsInScreen(rect)
    val minHeight = if (screenHeight > 0) (screenHeight * 0.2f).toInt() else 1
    return rect.width() > 0 && rect.height() >= minHeight
  }

  private fun describeScrollableTarget(node: AccessibilityNodeInfoCompat): JSONObject {
    val rect = Rect()
    node.getBoundsInScreen(rect)
    return JSONObject()
      .putOpt("id", node.viewIdResourceName)
      .putOpt("class", node.className?.toString())
      .put("bounds", rectArray(rect))
  }

  private fun buildScrollSignature(container: AccessibilityNodeInfoCompat): String {
    val sb = StringBuilder()
    var count = 0
    fun walk(n: AccessibilityNodeInfoCompat) {
      if (count >= 120) return
      if (!n.isVisibleToUser) return
      val t = AccessibilityNodeInfoUtils.getText(n)?.toString()
      val d = n.contentDescription?.toString()
      if (!t.isNullOrEmpty() || !d.isNullOrEmpty()) {
        count++
        sb.append(t.orEmpty()).append('|').append(d.orEmpty()).append('\n')
      }
      for (c in n.children()) walk(c)
    }
    walk(container)
    return sb.toString()
  }

  private fun writeExportFile(context: Context, appPackage: String?, json: JSONObject): File {
    val dir = File(context.cacheDir, EXPORT_DIR_NAME).apply { mkdirs() }
    pruneOldExports(dir)
    val safeApp =
      (appPackage ?: "screen")
        .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        .take(48)
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val file = File(dir, "screen_tree_${safeApp}_${stamp}.json")
    file.writeText(json.toString(2), Charsets.UTF_8)
    return file
  }

  private fun pruneOldExports(dir: File) {
    val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
    if (files.size > MAX_CACHED_EXPORTS) {
      files.drop(MAX_CACHED_EXPORTS).forEach { it.delete() }
    }
  }

  private fun shareExportFile(context: Context, file: File) {
    val authority = "${context.packageName}.providers.FileProvider"
    val uri = FileProvider.getUriForFile(context, authority, file)
    val share =
      Intent(Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    val chooser =
      Intent.createChooser(share, context.getString(R.string.shortcut_copy_screen_tree)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    context.startActivity(chooser)
  }

  private fun rectArray(rect: Rect): JSONArray =
    JSONArray().put(rect.left).put(rect.top).put(rect.right).put(rect.bottom)

  private fun windowTypeName(type: Int): String =
    when (type) {
      AccessibilityWindowInfo.TYPE_APPLICATION -> "APPLICATION"
      AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "INPUT_METHOD"
      AccessibilityWindowInfo.TYPE_SYSTEM -> "SYSTEM"
      AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "ACCESSIBILITY_OVERLAY"
      else -> "TYPE_$type"
    }

  private fun sleepQuietly(ms: Long) {
    try {
      Thread.sleep(ms)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    }
  }

  private fun JSONObject.putList(key: String, values: List<Any>) {
    if (values.isNotEmpty()) put(key, JSONArray(values))
  }

  private val treeReader by lazy {
    ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>())
  }

  private const val EXPORT_DIR_NAME = "screen_trees"
  private const val MAX_CACHED_EXPORTS = 20
  private const val MENU_DISMISS_WAIT_MS = 350L
  private const val SCROLL_SETTLE_MS = 650L
  private const val MAX_SCROLL_STEPS = 10
  private const val MAX_DEPTH = 60
  private const val MAX_ITEMS_PER_PAGE = 2000
  private const val MAX_CLIPBOARD_CHARS = 400_000

  /** How many items in the inspected item Items inside looks at and lists, and how deep. */
  private const val MAX_TREE_ITEMS = 120
  private const val MAX_TREE_LINES = 40
  private const val MAX_TREE_LEVEL = 8

  private val STANDARD_ACTION_NAMES: Map<Int, String> =
    mapOf(
      AccessibilityNodeInfoCompat.ACTION_CLICK to "CLICK",
      AccessibilityNodeInfoCompat.ACTION_LONG_CLICK to "LONG_CLICK",
      AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD to "SCROLL_FWD",
      AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD to "SCROLL_BWD",
      AccessibilityNodeInfoCompat.ACTION_EXPAND to "EXPAND",
      AccessibilityNodeInfoCompat.ACTION_COLLAPSE to "COLLAPSE",
      AccessibilityNodeInfoCompat.ACTION_DISMISS to "DISMISS",
      AccessibilityNodeInfoCompat.ACTION_COPY to "COPY",
      AccessibilityNodeInfoCompat.ACTION_PASTE to "PASTE",
      AccessibilityNodeInfoCompat.ACTION_CUT to "CUT",
      AccessibilityNodeInfoCompat.ACTION_SET_TEXT to "SET_TEXT",
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SET_PROGRESS.id to "SET_PROGRESS",
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_UP.id to "SCROLL_UP",
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_DOWN.id to "SCROLL_DOWN",
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_LEFT.id to "SCROLL_LEFT",
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_RIGHT.id to "SCROLL_RIGHT",
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.id to "SHOW_ON_SCREEN",
    )

  private val FLAGS: List<Pair<String, (AccessibilityNodeInfoCompat) -> Boolean>> =
    listOf(
      "clickable" to { it.isClickable },
      "longClickable" to { it.isLongClickable },
      "focusable" to { it.isFocusable },
      "shouldFocus" to { AccessibilityNodeInfoUtils.shouldFocusNode(it) },
      "srFocusable" to { it.isScreenReaderFocusable },
      "notImportant" to { !it.isImportantForAccessibility },
      "textSelectable" to { AccessibilityNodeInfoUtils.isTextSelectable(it) },
      "checkable" to { it.isCheckable },
      "checked" to { it.isChecked },
      "selected" to { it.isSelected },
      "editable" to { it.isEditable },
      "scrollable" to { it.isScrollable },
      "heading" to AccessibilityNodeInfoUtils::isHeading,
      "password" to { it.isPassword },
      "focused" to { it.isAccessibilityFocused },
      "offscreen" to { !it.isVisibleToUser },
      "disabled" to { !it.isEnabled },
    )
}

fun Context.copyToClipboard(label: CharSequence, text: CharSequence): Boolean =
  getSystemService(ClipboardManager::class.java)
    ?.setPrimaryClip(ClipData.newPlainText(label, text)) != null
