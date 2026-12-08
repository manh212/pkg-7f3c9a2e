package com.google.android.accessibility.talkback.taskassistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

data class CapturedTaskScreen(val screen: TaskScreen, val windowId: Int, val handles: Map<String, AccessibilityNodeInfoCompat>)

class TaskScreenReader(private val service: AccessibilityService) {
  private val sequence = AtomicLong()

  fun read(includeStructure: Boolean = false): CapturedTaskScreen {
    val window = foregroundWindow()
    val root = (window?.root ?: service.rootInActiveWindow)?.let(AccessibilityNodeInfoCompat::wrap)
      ?: error("Ứng dụng chưa cung cấp nội dung màn hình")
    val windowId = root.windowId
    val nodes = mutableListOf<TaskNode>()
    val handles = LinkedHashMap<String, AccessibilityNodeInfoCompat>()
    val pending = ArrayDeque<Pair<AccessibilityNodeInfoCompat, String?>>()
    pending.addLast(root to null)
    var visited = 0
    val deadline = SystemClock.uptimeMillis() + 2500
    val nodeLimit = 600
    while (pending.isNotEmpty() && visited++ < 1800 && nodes.size < nodeLimit && SystemClock.uptimeMillis() < deadline) {
      val (node, parent) = pending.removeFirst()
      if (!node.isVisibleToUser || isPrivateInput(node)) continue
      var childParent = parent
      val actions = linkedSetOf<String>()
      val supported = node.actionList.map { it.id }.toSet()
      if (node.isEnabled) {
        if (AccessibilityNodeInfo.ACTION_CLICK in supported || node.isClickable) actions += "click"
        if (AccessibilityNodeInfo.ACTION_LONG_CLICK in supported || node.isLongClickable) actions += "long_click"
        if (AccessibilityNodeInfo.ACTION_SET_TEXT in supported && node.isEditable) actions += "set_text"
        if (AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_IME_ENTER.id in supported) actions += "press_enter"
        if (AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in supported) actions += "scroll_forward"
        if (AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in supported) actions += "scroll_backward"
      }
      if (node.isEnabled) {
        for (action in node.actionList.filter { it.id > 0x00ffffff && !it.label.isNullOrBlank() }) {
          actions += "custom_action"
          actions += "action:${action.id}:${action.label}"
        }
      }
      val label = label(node, actions.isNotEmpty())
      if (includeStructure || label.isNotBlank() || actions.isNotEmpty()) {
        val id = "n${nodes.size}"
        val item = TaskNode(id, label, node.viewIdResourceName.orEmpty(),
          node.className?.toString()?.substringAfterLast('.').orEmpty(),
          actions, if (node.isCheckable) node.isChecked else null)
        nodes += withStructure(item, node, parent)
        handles[id] = node
        childParent = id
      }
      for (index in 0 until node.childCount) {
        node.getChild(index)?.let { pending.addLast(it to childParent) }
      }
    }
    val packageName = root.packageName?.toString() ?: error("Không xác định được ứng dụng")
    MeridianAssistContext.freshAssistText(packageName)?.let { reference ->
      if (nodes.size < nodeLimit && nodes.none { it.label.contains(reference) }) {
        nodes += TaskNode("assist_context", reference, "", "AssistContent", emptySet())
      }
    }
    val title = window?.title?.toString().orEmpty()
    nodes += MeridianDirectActions.nodes(packageName)
    val fingerprint = run {
      val signature = "$packageName:$windowId:$title:${nodes.filter { it.label.isNotBlank() || it.actions.isNotEmpty() }.joinToString { it.json().apply { remove("id") }.toString() }}"
      MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    return CapturedTaskScreen(TaskScreen(sequence.incrementAndGet(), packageName, title, fingerprint,
      nodes, pending.isNotEmpty(), windowId), windowId, handles)
  }

  fun mediaPlaying(packageName: String, expectedTitle: String? = null): Boolean? = runCatching {
    val manager = service.getSystemService(android.media.session.MediaSessionManager::class.java) ?: return@runCatching null
    val listener = android.content.ComponentName(service,
      com.google.android.accessibility.talkback.notificationlist.NotificationListService::class.java)
    val controllers = manager.getActiveSessions(listener).filter { it.packageName == packageName }
    if (controllers.size != 1) return@runCatching null
    val controller = controllers.single()
    if (expectedTitle != null) {
      val title = controller.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).orEmpty()
      if (title.isBlank()) return@runCatching null
      if (!mediaTitleMatches(expectedTitle, title)) return@runCatching false
    }
    when (controller.playbackState?.state) {
      android.media.session.PlaybackState.STATE_PLAYING -> true
      android.media.session.PlaybackState.STATE_PAUSED, android.media.session.PlaybackState.STATE_STOPPED -> false
      else -> null
    }
  }.getOrNull()

  fun setMediaPlaying(playing: Boolean): String? = runCatching {
    val manager = service.getSystemService(android.media.session.MediaSessionManager::class.java) ?: return@runCatching null
    val listener = android.content.ComponentName(service,
      com.google.android.accessibility.talkback.notificationlist.NotificationListService::class.java)
    val sessions = manager.getActiveSessions(listener)
    val foreground = service.rootInActiveWindow?.packageName?.toString()
    val matching = sessions.filter { it.packageName == foreground }
    val target = (if (matching.isNotEmpty()) matching else sessions).singleOrNull() ?: return@runCatching null
    val action = if (playing) android.media.session.PlaybackState.ACTION_PLAY else android.media.session.PlaybackState.ACTION_PAUSE
    if ((target.playbackState?.actions ?: 0L) and action == 0L) return@runCatching null
    if (playing) target.transportControls.play() else target.transportControls.pause()
    target.packageName
  }.getOrNull()

  private fun withStructure(
    item: TaskNode,
    node: AccessibilityNodeInfoCompat,
    parent: String?,
  ): TaskNode {
    val bounds = Rect().also(node::getBoundsInScreen)
    return item.copy(
      parent = parent,
      text = if (node.isShowingHintText) "" else node.text?.toString().orEmpty(),
      hint = node.hintText?.toString().orEmpty().ifBlank {
        if (node.isShowingHintText) node.text?.toString().orEmpty() else ""
      },
      description = node.contentDescription?.toString().orEmpty(),
      top = bounds.top,
      left = bounds.left,
      right = bounds.right,
      bottom = bounds.bottom,
      row = node.collectionItemInfo?.rowIndex?.takeIf { it >= 0 },
      collection = node.collectionInfo != null || node.isScrollable,
      focused = node.isFocused,
    )
  }

  private fun isPrivateInput(node: AccessibilityNodeInfoCompat): Boolean = node.isPassword ||
    (node.isEditable && TaskProtocol.isCredentialRequest(listOfNotNull(node.hintText, node.contentDescription,
      node.viewIdResourceName).joinToString(" ")))

  private fun label(node: AccessibilityNodeInfoCompat, includeDescendants: Boolean): String =
    listOfNotNull(node.text?.toString(), node.contentDescription?.toString(), node.stateDescription?.toString(), node.hintText?.toString())
      .filter { it.isNotBlank() }.distinct().joinToString("; ").take(400)
      .ifEmpty { if (includeDescendants) descendantLabel(node) else "" }

  private fun descendantLabel(root: AccessibilityNodeInfoCompat): String {
    val parts = mutableListOf<String>()
    val queue = ArrayDeque<AccessibilityNodeInfoCompat>()
    for (i in 0 until root.childCount.coerceAtMost(12)) root.getChild(i)?.let(queue::addLast)
    var count = 0
    while (queue.isNotEmpty() && count++ < 24) {
      val item = queue.removeFirst()
      if (!item.isVisibleToUser || isPrivateInput(item)) continue
      (item.text ?: item.contentDescription)?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
      for (i in 0 until item.childCount.coerceAtMost(8)) item.getChild(i)?.let(queue::addLast)
    }
    return parts.distinct().joinToString("; ").take(400)
  }

  private fun foregroundWindow(): AccessibilityWindowInfo? {
    val windows = service.windows.orEmpty().filter {
      it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
    }
    return windows.firstOrNull { it.isActive } ?: windows.firstOrNull { it.isFocused }
      ?: windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
  }

  fun matches(capture: CapturedTaskScreen, id: String): Boolean {
    val currentRoot = foregroundWindow()?.root ?: service.rootInActiveWindow
    if (currentRoot != null && (currentRoot.windowId != capture.windowId ||
      currentRoot.packageName?.toString() != capture.screen.packageName)) return false
    val node = capture.handles[id] ?: return false
    if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled || isPrivateInput(node) || node.windowId != capture.windowId ||
      node.packageName?.toString() != capture.screen.packageName) return false
    val expected = capture.screen.nodes.firstOrNull { it.id == id } ?: return false
    return label(node, expected.actions.isNotEmpty()) == expected.label &&
      node.viewIdResourceName.orEmpty() == expected.viewId &&
      (if (node.isCheckable) node.isChecked else null) == expected.checked
  }

  fun clickSearchKey(capture: CapturedTaskScreen, fieldId: String): Boolean {
    if (!matches(capture, fieldId) || capture.handles[fieldId]?.isFocused != true) return false
    val keyboard = service.windows.orEmpty().singleOrNull {
      it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
    } ?: return false
    val root = keyboard.root?.let(AccessibilityNodeInfoCompat::wrap) ?: return false
    val pending = ArrayDeque(listOf(root))
    val buttons = mutableListOf<AccessibilityNodeInfoCompat>()
    var visited = 0
    while (pending.isNotEmpty() && visited++ < 200) {
      val node = pending.removeFirst()
      if (!node.isVisibleToUser) continue
      if (node.isEnabled && node.isClickable && listOfNotNull(node.text, node.contentDescription)
          .any { TaskProtocol.normalize(it.toString()) in setOf("search", "tim kiem") }) buttons += node
      for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
    }
    if (pending.isNotEmpty()) return false
    return buttons.singleOrNull()?.performAction(AccessibilityNodeInfoCompat.ACTION_CLICK) == true
  }

  fun launcherApps(): List<TaskApp> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return service.packageManager.queryIntentActivities(intent, 0)
      .map { TaskApp(it.activityInfo.packageName, it.loadLabel(service.packageManager).toString()) }
      .distinctBy { it.packageName }.sortedBy { it.name }
  }

  fun perform(capture: CapturedTaskScreen, step: TaskStep): Boolean {
    when (step.operation) {
      TaskOperation.OPEN_APP -> {
        val intent = service.packageManager.getLaunchIntentForPackage(step.packageName)
          ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        service.startActivity(intent)
        return true
      }
      TaskOperation.BACK -> return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
      TaskOperation.HOME -> return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
      TaskOperation.DRAG -> return drag(capture, step)
      else -> Unit
    }
    val node = capture.handles[step.node] ?: return false
    if (!matches(capture, step.node)) return false
    val id = when (step.operation) {
      TaskOperation.CUSTOM_ACTION -> {
        val action = step.text.toIntOrNull() ?: return false
        if (node.actionList.none { it.id == action && !it.label.isNullOrBlank() }) return false
        action
      }
      TaskOperation.CLICK -> AccessibilityNodeInfo.ACTION_CLICK
      TaskOperation.FOCUS -> AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
      TaskOperation.LONG_CLICK -> AccessibilityNodeInfo.ACTION_LONG_CLICK
      TaskOperation.SET_TEXT -> AccessibilityNodeInfo.ACTION_SET_TEXT
      TaskOperation.PRESS_ENTER -> AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_IME_ENTER.id
      TaskOperation.SCROLL_FORWARD -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
      TaskOperation.SCROLL_BACKWARD -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
      else -> return false
    }
    val args = if (step.operation == TaskOperation.SET_TEXT) android.os.Bundle().apply {
      putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.text)
    } else null
    return node.performAction(id, args)
  }

  private fun drag(capture: CapturedTaskScreen, step: TaskStep): Boolean {
    if (step.text !in TaskProtocol.dragDirections) return false
    val node = capture.handles[step.node] ?: return false
    if (!matches(capture, step.node)) return false
    val bounds = Rect().also(node::getBoundsInScreen)
    if (bounds.width() <= 0 || bounds.height() <= 0) return false
    val metrics = service.resources.displayMetrics
    val centerX = (bounds.left + bounds.right) / 2f
    val centerY = (bounds.top + bounds.bottom) / 2f
    val distanceX = (metrics.widthPixels / 3f).coerceAtLeast(1f)
    val distanceY = (metrics.heightPixels / 3f).coerceAtLeast(1f)
    val endX = (centerX + when (step.text) {
      "trai" -> -distanceX
      "phai" -> distanceX
      else -> 0f
    }).coerceIn(0f, (metrics.widthPixels - 1).toFloat())
    val endY = (centerY + when (step.text) {
      "len" -> -distanceY
      "xuong" -> distanceY
      else -> 0f
    }).coerceIn(0f, (metrics.heightPixels - 1).toFloat())
    if (endX == centerX && endY == centerY) return false
    val path = Path().apply { moveTo(centerX, centerY); lineTo(endX, endY) }
    val gesture = GestureDescription.Builder()
      .addStroke(GestureDescription.StrokeDescription(path, 0, DRAG_MS)).build()
    val token = com.google.android.accessibility.talkback.gesture.SyntheticTouches.beginDispatch(DRAG_MS)
    val callback = object : AccessibilityService.GestureResultCallback() {
      override fun onCompleted(description: GestureDescription) {
        com.google.android.accessibility.talkback.gesture.SyntheticTouches.endDispatch(token)
      }
      override fun onCancelled(description: GestureDescription) {
        com.google.android.accessibility.talkback.gesture.SyntheticTouches.endDispatch(token)
      }
    }
    if (!service.dispatchGesture(gesture, callback, null)) {
      com.google.android.accessibility.talkback.gesture.SyntheticTouches.endDispatch(token)
      return false
    }
    SystemClock.sleep(DRAG_MS + 100)
    return true
  }

  companion object {
    private const val DRAG_MS = 400L

    internal fun mediaTitleMatches(expected: String, actual: String): Boolean {
      val title = expected.replace(Regex("\\s+(?:[-•·,]\\s*)?(?:\\d[\\d., ]*\\s*(?:lượt xem|views|phút|minutes?|giây|seconds?|giờ|hours?)|\\d{1,2}:\\d{2}).*$", RegexOption.IGNORE_CASE), "").trim()
      return TaskProtocol.normalize(title) == TaskProtocol.normalize(actual) && title.isNotBlank()
    }
  }
}

