package com.google.android.accessibility.talkback.appstore

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.ResultReceiver
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.pause.PauseController
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object LauncherLayoutReader {
  private const val SETTLE_MS = 550L
  private const val OPEN_TIMEOUT_MS = 5_000L
  private const val SESSION_TIMEOUT_MS = 55_000L
  private const val MAX_PAGES = 20
  private const val MAX_NODES = 260
  private const val SNAPSHOT_BUDGET_MS = 500L
  private const val MAX_DEPTH = 24
  private const val MAX_FOLDERS = 12
  private const val CELL_SEPARATOR = '\u001f'
  private const val PAGE_SEPARATOR = '\u001e'
  private const val FOLDER_PREFIX = '\u0001'
  private const val FOLDER_NAME_SEPARATOR = '\u0002'
  private const val FOLDER_ITEM_SEPARATOR = '\u0003'
  private val main = Handler(Looper.getMainLooper())
  private val worker by lazy {
    val thread = HandlerThread("meridian-launcher-import", Process.THREAD_PRIORITY_BACKGROUND)
    thread.start()
    Handler(thread.looper)
  }
  private val running = AtomicBoolean()

  fun isImporting(): Boolean = running.get()

  @JvmStatic
  fun start(context: Context, targetPackage: String, result: ResultReceiver) {
    val service = TalkBackService.getInstance()
    if (service == null || !TalkBackService.isServiceActive() || PauseController.isPaused()) {
      LauncherRuntimeBridge.sendResult(result, MeridianLauncherImportHost.RESULT_SERVICE_OFF, null)
      return
    }
    if (targetPackage == context.packageName || !running.compareAndSet(false, true)) {
      LauncherRuntimeBridge.sendResult(result, MeridianLauncherImportHost.RESULT_UNAVAILABLE, null)
      return
    }
    LauncherRuntimeBridge.stop()
    val session = Session(service, targetPackage, result)
    main.postDelayed(session.watchdog, SESSION_TIMEOUT_MS)
    val app = context.applicationContext
    worker.post { session.prepare(app) }
  }

  private data class Cell(
    val label: String,
    val bounds: Rect,
    val dock: Boolean,
    val inFolder: Boolean,
    val folderPath: List<Int>? = null,
  )

  private data class Page(
    val cells: List<Cell>,
    val workspacePath: List<Int>?,
    val inFolder: Boolean,
  ) {
    val signature: List<String>
      get() = cells.filterNot(Cell::dock).map(Cell::label)
  }

  private class Session(
    private val service: TalkBackService,
    private val targetPackage: String,
    private val receiver: ResultReceiver,
  ) {
    private val started = SystemClock.uptimeMillis()
    private var openingStarted = started
    private var labels = emptyMap<String, String>()
    private val pages = mutableListOf<String>()
    private val dock = linkedSetOf<String>()
    private val seenPages = mutableSetOf<List<String>>()
    private val rewoundPages = mutableSetOf<List<String>>()
    private var opened = false
    private val completed = AtomicBoolean()
    val watchdog = Runnable {
      if (completed.compareAndSet(false, true)) {
        running.set(false)
        LauncherRuntimeBridge.sendResult(receiver, MeridianLauncherImportHost.RESULT_UNAVAILABLE, null)
      }
    }

    fun prepare(context: Context) {
      try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(targetPackage)
        val packageManager = context.packageManager
        if (packageManager.queryIntentActivities(home, 0).isEmpty()) {
          finish(MeridianLauncherImportHost.RESULT_UNAVAILABLE)
          return
        }
        val apps = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        labels = packageManager.queryIntentActivities(apps, 0).map {
          it.activityInfo.packageName to it.loadLabel(packageManager).toString()
        }.groupBy { (_, label) -> normalize(label) }
          .mapNotNull { (key, activities) ->
            if (key.isBlank() || activities.map { it.first }.distinct().size != 1) null
            else key to activities.first().second
          }.toMap()
        if (completed.get()) return
        openingStarted = SystemClock.uptimeMillis()
        if (LauncherRuntimeBridge.sendResult(receiver, MeridianLauncherImportHost.RESULT_READY, null)) {
          awaitHome()
        } else {
          finish(MeridianLauncherImportHost.RESULT_UNAVAILABLE)
        }
      } catch (_: RuntimeException) {
        finish(MeridianLauncherImportHost.RESULT_UNAVAILABLE)
      }
    }

    fun awaitHome(): Unit = later {
      val root = currentRoot()
      if (root != null) {
        root.recycle()
        opened = true
        rewind()
      } else if (SystemClock.uptimeMillis() - openingStarted < OPEN_TIMEOUT_MS) {
        awaitHome()
      } else {
        finish(MeridianLauncherImportHost.RESULT_NO_APPS)
      }
    }

    private fun rewind(): Unit = withPage { root, page ->
      if (rewoundPages.size < MAX_PAGES && page.signature.isNotEmpty() &&
        rewoundPages.add(page.signature) &&
        scroll(root, page, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
      ) {
        later(::rewind)
      } else {
        readPage(root, page)
      }
    }

    private fun nextPage() = withPage { root, page -> readPage(root, page) }

    private fun readPage(root: AccessibilityNodeInfo, page: Page) {
      val cells = page.cells.filterNot(Cell::dock)
      dock.addAll(page.cells.filter { it.dock && it.folderPath == null }.map(Cell::label))
      if (cells.isEmpty() || pages.size >= MAX_PAGES || !seenPages.add(page.signature)) {
        finishWithPages()
        return
      }
      val folders = cells.filter { it.folderPath != null }.take(MAX_FOLDERS)
      if (folders.isEmpty()) {
        finishPage(root, page, emptyMap())
      } else {
        readFolder(page, folders, mutableMapOf(), 0)
      }
    }

    private fun readFolder(
      page: Page,
      folders: List<Cell>,
      collected: MutableMap<Cell, List<String>>,
      index: Int,
    ) {
      withPage { root, current ->
        if (index == folders.size) {
          finishPage(root, page.copy(workspacePath = current.workspacePath), collected)
          return@withPage
        }
        val folder = folders[index]
        val currentFolder = current.cells.firstOrNull {
          it.folderPath != null && it.label == folder.label && it.bounds == folder.bounds
        }
        if (!perform(root, currentFolder?.folderPath, AccessibilityNodeInfo.ACTION_CLICK)) {
          later { readFolder(page, folders, collected, index + 1) }
          return@withPage
        }
        later {
          withPage { _, expanded ->
            if (expanded.inFolder || expanded.signature != page.signature) {
              val onPage = page.cells.map(Cell::label).toSet()
              val entries = expanded.cells.filter { !it.dock && it.folderPath == null }.map(Cell::label)
              collected[folder] = if (expanded.inFolder) {
                expanded.cells.filter { it.inFolder && it.folderPath == null }.map(Cell::label).distinct()
              } else {
                entries.filterNot(onPage::contains).distinct()
              }
              service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            later { readFolder(page, folders, collected, index + 1) }
          }
        }
      }
    }

    private fun finishPage(root: AccessibilityNodeInfo, page: Page, folders: Map<Cell, List<String>>) {
      val entries = page.cells.filterNot(Cell::dock).mapNotNull { cell ->
        if (cell.folderPath == null) {
          clean(cell.label)
        } else {
          folders[cell]?.takeIf { it.isNotEmpty() }?.let { items ->
            FOLDER_PREFIX + clean(cell.label) + FOLDER_NAME_SEPARATOR +
              items.joinToString(FOLDER_ITEM_SEPARATOR.toString(), transform = ::clean)
          }
        }
      }
      if (entries.isNotEmpty()) pages.add(entries.joinToString(CELL_SEPARATOR.toString()))
      if (pages.size >= MAX_PAGES || !scroll(root, page, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
        finishWithPages()
      } else {
        later(::nextPage)
      }
    }

    private fun scroll(root: AccessibilityNodeInfo, page: Page, action: Int): Boolean {
      if (perform(root, page.workspacePath, action)) return true
      val rtl = service.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
      val towardRight = (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) != rtl
      val horizontalAction = if (towardRight) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
        else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
      return perform(root, page.workspacePath, horizontalAction.id)
    }

    private fun perform(root: AccessibilityNodeInfo, path: List<Int>?, action: Int): Boolean {
      if (path == null || completed.get()) return false
      var node = root
      try {
        for (index in path) {
          val child = node.getChild(index) ?: return false
          if (node !== root) node.recycle()
          node = child
        }
        return !completed.get() && node.packageName?.toString() == targetPackage && node.isVisibleToUser &&
          node.actionList.any { it.id == action } && node.performAction(action)
      } finally {
        if (node !== root) node.recycle()
      }
    }

    private fun withPage(block: (AccessibilityNodeInfo, Page) -> Unit) {
      val root = currentRoot()
      if (root == null) {
        finishWithPages()
        return
      }
      try {
        block(root, readTree(root))
      } finally {
        root.recycle()
      }
    }

    private fun currentRoot(): AccessibilityNodeInfo? {
      if (!TalkBackService.isServiceActive() || PauseController.isPaused()) return null
      val root = service.launcherImportRoot ?: return null
      if (root.packageName?.toString() == targetPackage) return root
      root.recycle()
      return null
    }

    private fun readTree(root: AccessibilityNodeInfo): Page {
      val cells = mutableListOf<Cell>()
      var workspace: List<Int>? = null
      var inFolder = false
      var nodes = 0
      val deadline = SystemClock.uptimeMillis() + SNAPSHOT_BUDGET_MS
      val rowHeight = (20 * service.resources.displayMetrics.density).toInt().coerceAtLeast(1)

      fun visit(node: AccessibilityNodeInfo, path: List<Int>, dock: Boolean, folderContent: Boolean) {
        if (++nodes > MAX_NODES || path.size > MAX_DEPTH || SystemClock.uptimeMillis() >= deadline ||
          node.packageName?.toString() != targetPackage || node.isPassword || node.isEditable
        ) return
        val id = node.viewIdResourceName.orEmpty().substringAfterLast('/').lowercase(Locale.ROOT)
        val isDock = dock || id.contains("hotseat") || id == "dock"
        val insideFolder = folderContent ||
          id in setOf("folder_content", "folder_grid", "folder_paged_view", "folder_workspace")
        if (node.isVisibleToUser && insideFolder) inFolder = true
        val isWorkspace = id.contains("workspace") ||
          node.className?.toString()?.substringAfterLast('.') == "Workspace"
        if (node.isVisibleToUser && isWorkspace && !insideFolder && node.actionList.any {
            it.id in setOf(
              AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
              AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id,
              AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id,
            )
          }) workspace = path
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        val visibleText = node.text?.toString()?.trim().orEmpty()
        val folderLabel = sequenceOf(visibleText, description).firstOrNull { it.isNotBlank() }
        val isFolder = id.contains("folder_icon") || id == "folder" ||
          FOLDER_LABEL.containsMatchIn(description)
        if (node.isVisibleToUser) {
          val label = sequenceOf(visibleText, description).mapNotNull(::appLabel).firstOrNull()
          val bounds = Rect().also(node::getBoundsInScreen)
          if (!bounds.isEmpty) {
            if (isFolder && !insideFolder && node.isClickable && folderLabel != null) {
              cells.add(Cell(folderLabel.take(160), bounds, isDock, insideFolder, path))
              return
            }
            if (label != null) cells.add(Cell(label, bounds, isDock, insideFolder))
          }
        }
        for (i in 0 until node.childCount.coerceAtMost(MAX_NODES - nodes)) {
          if (SystemClock.uptimeMillis() >= deadline) break
          val child = node.getChild(i) ?: continue
          try {
            visit(child, path + i, isDock, insideFolder)
          } finally {
            child.recycle()
          }
        }
      }

      visit(root, emptyList(), false, false)
      return Page(
        cells.sortedWith(compareBy({ it.bounds.centerY() / rowHeight }, { it.bounds.centerX() }))
          .distinctBy { Triple(it.label, it.dock, it.inFolder) },
        workspace,
        inFolder,
      )
    }

    private fun appLabel(raw: String): String? =
      labels[normalize(raw)] ?: labels[normalize(raw.substringBefore(','))]

    private fun later(step: () -> Unit) {
      worker.postDelayed({
        if (completed.get()) return@postDelayed
        if (SystemClock.uptimeMillis() - started >= SESSION_TIMEOUT_MS) {
          finishWithPages()
        } else {
          try {
            step()
          } catch (_: RuntimeException) {
            finish(MeridianLauncherImportHost.RESULT_UNAVAILABLE)
          }
        }
      }, SETTLE_MS)
    }

    private fun finishWithPages() = finish(
      if (pages.isEmpty() && dock.isEmpty()) MeridianLauncherImportHost.RESULT_NO_APPS
      else MeridianLauncherImportHost.RESULT_OK,
    )

    private fun finish(code: Int) {
      if (!completed.compareAndSet(false, true)) return
      main.removeCallbacks(watchdog)
      running.set(false)
      val data = Bundle().apply {
        putString(MeridianLauncherImportHost.KEY_SCREEN, pages.joinToString(PAGE_SEPARATOR.toString()))
        putString(MeridianLauncherImportHost.KEY_DOCK, dock.joinToString(CELL_SEPARATOR.toString(), transform = ::clean))
      }
      if (!LauncherRuntimeBridge.sendResult(receiver, code, data)) {
        LauncherRuntimeBridge.sendResult(receiver, MeridianLauncherImportHost.RESULT_UNAVAILABLE, null)
      }
      if (opened) {
        val root = currentRoot()
        if (root != null) {
          root.recycle()
          main.post {
            runCatching {
              service.startActivity(
                Intent(service, MeridianLauncherActivity::class.java)
                  .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
              )
            }
          }
        }
      }
    }
  }

  private val FOLDER_LABEL = Regex("^(?:folder|thư mục)(?:[: ,]|$)", RegexOption.IGNORE_CASE)

  private fun normalize(text: String): String =
    Normalizer.normalize(text.trim().lowercase(Locale.ROOT), Normalizer.Form.NFKC)

  private fun clean(text: String): String =
    text.filterNot { it.isISOControl() }.take(160)
}
