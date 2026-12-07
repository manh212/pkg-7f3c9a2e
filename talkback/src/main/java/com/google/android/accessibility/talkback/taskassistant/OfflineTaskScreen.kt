package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.taskassistant.TaskOperation.CLICK
import com.google.android.accessibility.talkback.taskassistant.TaskOperation.FOCUS
import com.google.android.accessibility.talkback.taskassistant.TaskOperation.PRESS_ENTER
import com.google.android.accessibility.talkback.taskassistant.TaskOperation.SCROLL_BACKWARD
import com.google.android.accessibility.talkback.taskassistant.TaskOperation.SCROLL_FORWARD
import com.google.android.accessibility.talkback.taskassistant.TaskOperation.SET_TEXT
import java.text.Normalizer
import java.util.Locale

internal sealed interface OfflineScreenStep {
  data class ClickLabel(val label: String) : OfflineScreenStep
  data class OpenLabel(val label: String) : OfflineScreenStep
  data class VerifyApp(val packageName: String) : OfflineScreenStep
  data class LongClickLabel(val label: String) : OfflineScreenStep
  data class FocusLabel(val label: String) : OfflineScreenStep
  data class Input(val text: String, val label: String, val append: Boolean) : OfflineScreenStep
  data class VerifyInput(val text: String, val label: String) : OfflineScreenStep
  data class Toggle(val label: String, val checked: Boolean) : OfflineScreenStep
  data class VerifyToggle(val label: String, val checked: Boolean) : OfflineScreenStep
  data class Item(val index: Int, val video: Boolean = false) : OfflineScreenStep
  data class ScreenItem(val index: Int) : OfflineScreenStep
  data object ReadScreen : OfflineScreenStep
  data class Drag(val label: String, val direction: String) : OfflineScreenStep
  data class Media(val playing: Boolean) : OfflineScreenStep
  data class VerifyMediaState(val playing: Boolean, val title: String? = null) : OfflineScreenStep
  data object SearchCurrent : OfflineScreenStep
  data class EnterCurrentQuery(val query: String) : OfflineScreenStep
  data class SubmitSearch(val query: String) : OfflineScreenStep
  data class VerifySearch(val query: String, val previousResults: Set<String>, val allowUnchanged: Boolean = false) : OfflineScreenStep
  data class Scroll(val forward: Boolean) : OfflineScreenStep
  data class SystemNav(val operation: TaskOperation) : OfflineScreenStep
  data object Recents : OfflineScreenStep
  data class WaitStep(val millis: Long) : OfflineScreenStep
  data class QuickVoice(val command: String) : OfflineScreenStep
  data class ReadLabel(val label: String) : OfflineScreenStep
}

internal class OfflineTaskScreen(private val screen: TaskScreen, private val apps: List<TaskApp> = emptyList()) {
  sealed interface Decision {
    data class Act(val step: TaskStep, val guard: String? = null, val spokenLabel: String = "",
      val expectedPackage: String? = null) : Decision
    data class Confirm(val question: String, val key: String) : Decision
    data object Ready : Decision
    data class Speak(val text: String) : Decision
    data object Wait : Decision
    data object Ambiguous : Decision
    data object Unavailable : Decision
  }

  private val nodes = screen.nodes
  private val byId = nodes.associateBy { it.id }
  private val searchLabels = setOf("tim kiem", "search")
  private var ambiguous = false

  fun decide(step: OfflineScreenStep): Decision {
    ambiguous = false
    val decision = when (step) {
    is OfflineScreenStep.ClickLabel -> clickLabel(step.label, CLICK, allowOpenApp = false)
    is OfflineScreenStep.OpenLabel -> clickLabel(step.label, CLICK, allowOpenApp = true)
    is OfflineScreenStep.VerifyApp -> if (screen.packageName == step.packageName) Decision.Ready else Decision.Wait
    is OfflineScreenStep.LongClickLabel -> clickLabel(step.label, TaskOperation.LONG_CLICK, allowOpenApp = false)
    is OfflineScreenStep.FocusLabel -> focusLabel(step.label)
    is OfflineScreenStep.Input -> input(step.text, step.label, step.append)
    is OfflineScreenStep.VerifyInput -> verifyInput(step.text, step.label)
    is OfflineScreenStep.Toggle -> toggle(step.label, step.checked, verify = false)
    is OfflineScreenStep.VerifyToggle -> toggle(step.label, step.checked, verify = true)
    is OfflineScreenStep.Item -> if (step.video) firstMedia(null, step.index) else item(step.index)
    is OfflineScreenStep.ScreenItem -> {
      val target = AssistantScreenIndex.items(screen).getOrNull(step.index - 1)
      when {
        screen.truncated -> Decision.Speak("Chưa lấy được hết màn hình để xác định thứ tự mục. Hãy cuộn rồi thử lại")
        target == null -> Decision.Speak("Không có mục thứ ${step.index} có thể nhấn trên màn hình")
        else -> act(CLICK, target, spokenLabel = target.label)
      }
    }
    OfflineScreenStep.ReadScreen -> Decision.Speak(AssistantScreenIndex.describe(screen))
    is OfflineScreenStep.Drag -> drag(step.label, step.direction)
    is OfflineScreenStep.Media -> mediaControl(step.playing)
    is OfflineScreenStep.VerifyMediaState -> verifyMediaState(step.playing, step.title)
    OfflineScreenStep.SearchCurrent -> search()
    is OfflineScreenStep.EnterCurrentQuery -> enterQuery(step.query)
    is OfflineScreenStep.SubmitSearch -> submitSearch(step.query)
    is OfflineScreenStep.VerifySearch -> verifySearch(step.query, step.previousResults, step.allowUnchanged)
    is OfflineScreenStep.Scroll -> scroll(step.forward)
    is OfflineScreenStep.SystemNav -> Decision.Act(TaskStep(screen.id, step.operation, ""))
    OfflineScreenStep.Recents, is OfflineScreenStep.WaitStep, is OfflineScreenStep.QuickVoice -> Decision.Ready
    is OfflineScreenStep.ReadLabel -> readLabel(step.label)
    }
    return if (ambiguous) Decision.Ambiguous else decision
  }

  private fun readLabel(label: String): Decision {
    val wanted = label.trim()
    val best = pickBestNode(wanted) ?: return Decision.Wait
    val text = best.label.ifBlank { listOf(best.text, best.description).filter { it.isNotBlank() }.joinToString(", ") }
    return if (text.isBlank()) Decision.Wait else Decision.Speak(text)
  }

  private fun focusLabel(label: String): Decision {
    val wanted = label.trim()
    val best = pickBestNode(wanted) ?: return Decision.Wait
    val display = best.label.ifBlank { best.text.ifBlank { best.description } }.take(80)
    return act(FOCUS, best, spokenLabel = display)
  }

  private fun clickLabel(
    label: String,
    action: TaskOperation = CLICK,
    allowOpenApp: Boolean = false,
  ): Decision {
    val wanted = label.trim()
    if (wanted.isEmpty()) return Decision.Wait
    if (action == CLICK && normalize(wanted) in searchLabels) return search()

    val scoredTargets = nodes.mapNotNull { node ->
      val score = bestNodeScore(node, wanted)
      if (score <= 0) return@mapNotNull null
      val clickableTarget = target(node, action.wire) ?: return@mapNotNull null
      Triple(clickableTarget, score, node)
    }

    // Deduplicate by clickable target ID, keeping the highest score for each target
    val bestByTarget = LinkedHashMap<String, Triple<TaskNode, Int, TaskNode>>()
    for (entry in scoredTargets) {
      val prev = bestByTarget[entry.first.id]
      if (prev == null || entry.second > prev.second) {
        bestByTarget[entry.first.id] = entry
      }
    }

    val top = TaskProtocol.topScored(bestByTarget.values.toList()) { it.second }
    if (top.size > 1) ambiguous = true
    val chosen = top.singleOrNull()

    if (chosen != null) {
      val display = chosen.third.label.ifBlank { chosen.first.label }.take(60)
      val expectedPackage = if (allowOpenApp) {
        apps.filter { normalize(it.name) == normalize(wanted) }.singleOrNull()?.packageName
      } else null
      return Decision.Act(TaskStep(screen.id, action, chosen.first.id, screen.packageName),
        spokenLabel = display, expectedPackage = expectedPackage)
    }
    return if (action == CLICK && allowOpenApp) openApp(wanted) else Decision.Wait
  }

  private fun openApp(wanted: String): Decision {
    if (wanted.isBlank()) return Decision.Wait
    val top = TaskProtocol.topScored(apps) { TaskProtocol.labelScore(wanted, it.name).takeIf { score -> score >= 200 } ?: 0 }
    if (top.size > 1) ambiguous = true
    val chosen = top.singleOrNull() ?: return Decision.Wait
    return Decision.Act(
      TaskStep(screen.id, TaskOperation.OPEN_APP, "", chosen.packageName),
      spokenLabel = chosen.name,
      expectedPackage = chosen.packageName,
    )
  }

  private fun drag(label: String, direction: String): Decision {
    if (direction !in TaskProtocol.dragDirections) return Decision.Unavailable
    val best = pickBestNode(label.trim()) ?: return Decision.Wait
    return act(TaskOperation.DRAG, best, direction, spokenLabel = best.label.take(60))
  }

  private fun pickBestNode(wanted: String, candidates: List<TaskNode> = nodes): TaskNode? {
    if (wanted.isBlank()) return null
    val top = TaskProtocol.topScored(candidates) { bestNodeScore(it, wanted) }
    if (top.size > 1) ambiguous = true
    return top.singleOrNull()
  }

  private fun bestNodeScore(node: TaskNode, wanted: String): Int {
    val own = nodeScore(node, wanted)
    if (own > 0) return own * 2 + 101
    return joinedLabelScore(node, wanted) * 2
  }

  private fun nodeScore(node: TaskNode, wanted: String): Int =
    listOf(node.text, node.hint, node.description)
      .maxOfOrNull { TaskProtocol.labelScore(wanted, it).takeIf { score -> score >= 200 } ?: 0 } ?: 0

  private fun joinedLabelScore(node: TaskNode, wanted: String): Int =
    node.label.splitToSequence("; ")
      .maxOfOrNull { TaskProtocol.labelScore(wanted, it).takeIf { score -> score >= 200 } ?: 0 } ?: 0

  private fun editor(label: String): TaskNode? {
    val editable = nodes.filter { SET_TEXT.wire in it.actions }
    if (editable.isEmpty()) return null
    if (label.isNotBlank()) return pickBestNode(label.trim(), editable)
    val focused = editable.filter { it.focused }
    if (focused.size > 1 || focused.isEmpty() && editable.size > 1) ambiguous = true
    return focused.singleOrNull() ?: editable.singleOrNull()
  }

  private fun input(text: String, label: String, append: Boolean): Decision {
    val field = editor(label) ?: return Decision.Wait
    val result = if (append && field.text.isNotEmpty()) {
      field.text + (if (field.text.last().isWhitespace() || text.firstOrNull()?.isWhitespace() == true) "" else " ") + text
    } else text
    if (result == field.text) return Decision.Ready
    return act(SET_TEXT, field, result)
  }

  private fun verifyInput(text: String, label: String): Decision {
    val field = editor(label) ?: return Decision.Wait
    return if (field.text == text) Decision.Ready else Decision.Wait
  }

  private fun toggle(label: String, checked: Boolean, verify: Boolean): Decision {
    val wanted = label.trim()
    val candidates = nodes
      .mapNotNull { node ->
        val score = bestNodeScore(node, wanted)
        if (score <= 0) return@mapNotNull null
        val checkable = (sequenceOf(node) + ancestors(node).take(3)).firstOrNull { it.checked != null }
          ?: return@mapNotNull null
        checkable to score
      }
      .groupBy { it.first.id }.values.map { matches -> matches.maxBy { it.second } }
    val top = TaskProtocol.topScored(candidates) { it.second }
    if (top.size > 1) ambiguous = true
    val node = top.singleOrNull()?.first ?: return Decision.Wait
    if (node.checked == checked) return Decision.Ready
    if (verify) return Decision.Wait
    val target = clickable(node) ?: return Decision.Unavailable
    return act(CLICK, target, guard = node.id, spokenLabel = node.label.take(60))
  }

  private fun item(index: Int): Decision {
    if (screen.truncated) return Decision.Wait
    val lists = nodes.filter { it.collection && ancestors(it).none { parent -> parent.collection } }
    val candidates = lists.mapNotNull { list ->
      val rows = nodes.filter { node ->
        CLICK.wire in node.actions && ancestors(node).any { it.id == list.id }
      }
      rows.filter { node -> ancestors(node).none { parent -> rows.any { it.id == parent.id } } }
        .sortedWith(compareBy<TaskNode> { rowIndex(it, list) ?: Int.MAX_VALUE }
          .thenBy { it.top }.thenBy { it.left }).getOrNull(index - 1)
    }.distinctBy { it.id }
    if (candidates.size > 1) return Decision.Ambiguous
    return clickFirst(candidates)
  }

  private fun scroll(forward: Boolean): Decision {
    val action = if (forward) SCROLL_FORWARD else SCROLL_BACKWARD
    val options = nodes.filter { action.wire in it.actions }
    val primary = options.filter { node -> ancestors(node).none { action.wire in it.actions } }
    val chosen = primary.maxByOrNull { (it.bottom - it.top).coerceAtLeast(0) * (it.right - it.left).coerceAtLeast(0) }
      ?: return Decision.Wait
    return act(action, chosen)
  }

  private fun search(): Decision {
    val field = searchEditor()
    if (ambiguous) return Decision.Ambiguous
    if (field != null) {
      return if (field.focused) Decision.Ready
      else clickable(field)?.let { act(CLICK, it, spokenLabel = "tìm kiếm") } ?: Decision.Ready
    }
    return clickFirst(nodes.filter { isSearch(it) }.mapNotNull(::clickable).distinctBy { it.id })
  }

  private fun enterQuery(query: String): Decision {
    val field = searchEditor() ?: return Decision.Wait
    return if (equalNames(field.text, query)) Decision.Ready else act(SET_TEXT, field, query)
  }

  private fun submitSearch(query: String): Decision {
    val field = searchFields().firstOrNull { equalNames(it.text, query) } ?: return Decision.Wait
    if (PRESS_ENTER.wire in field.actions) return act(PRESS_ENTER, field)
    return when (val button = clickFirst(nodes.filter { node ->
      CLICK.wire in node.actions && labeled(node) { normalize(it) in searchLabels } &&
        SET_TEXT.wire !in node.actions
    })) {
      Decision.Wait -> if (field.focused) act(PRESS_ENTER, field) else Decision.Wait
      else -> button
    }
  }

  fun videoResultLabels(): Set<String> = nodes.filter { CLICK.wire in it.actions && isVideo(it) }.map { it.label }.toSet()

  fun queryMatches(query: String): Boolean = searchFields().any { equalNames(it.text, query) }

  private fun verifySearch(query: String, previous: Set<String>, allowUnchanged: Boolean): Decision {
    val results = videoResultLabels()
    val queryVisible = nodes.any { node -> labeled(node) { equalNames(it, query) } }
    if (!queryVisible || results.isEmpty() || !allowUnchanged && results.all { it in previous } ||
        nodes.any { it.role == "ProgressBar" }) return Decision.Wait
    return Decision.Ready
  }

  private fun firstMedia(query: String?, index: Int): Decision {
    if (screen.truncated) return Decision.Wait
    val explicitResults = nodes.filter { it.collection && it.viewId.contains("search_result", ignoreCase = true) }
    val filters = nodes.any { labeled(it) { name ->
      normalize(name) in setOf("bo loc", "bo loc tim kiem", "loc", "filter", "filters", "search filters")
    } }
    val hasQuery = query != null && searchFields().isEmpty() &&
      nodes.any { labeled(it) { name -> equalNames(name, query) } }
    val resultLists = when {
      explicitResults.isNotEmpty() -> explicitResults
      filters || hasQuery || screen.packageName == "com.google.android.youtube" -> nodes.filter { it.collection }
      else -> return Decision.Wait
    }
    val candidates = resultLists.flatMap { list ->
      val videos = nodes.filter { node ->
        CLICK.wire in node.actions && ancestors(node).any { it.id == list.id } && isVideo(node)
      }
      if (videos.isEmpty()) return@flatMap emptyList<TaskNode>()
      val rows = videos.filter { video -> ancestors(video).none { parent -> videos.any { it.id == parent.id } } }
      rows.sortedWith(compareBy<TaskNode> { rowIndex(it, list) ?: Int.MAX_VALUE }
        .thenBy { it.top }.thenBy { it.left })
    }.distinctBy { it.id }
    return candidates.getOrNull(index - 1)?.let { act(CLICK, it, spokenLabel = it.label) } ?: Decision.Wait
  }

  private fun verifyMediaState(playing: Boolean, title: String?): Decision {
    val stateLabels = if (playing) setOf("tam dung", "tam dung video", "tam dung nhac", "pause", "pause video")
      else setOf("phat", "phat video", "phat nhac", "play", "play video")
    if (nodes.none { node -> labeled(node) { normalize(it) in stateLabels } }) return Decision.Wait
    if (title != null) {
      val titles = nodes.filter { node -> node.viewId.contains("title", true) &&
        (node.viewId.contains("player", true) || node.viewId.contains("watch_metadata", true) ||
          ancestors(node).take(3).any { it.viewId.contains("player_metadata", true) || it.viewId.contains("watch_metadata", true) }) }
      if (titles.none { node -> listOf(node.text, node.description, node.label).any { candidate ->
          TaskScreenReader.mediaTitleMatches(title, candidate)
        } }) return Decision.Wait
    }
    return Decision.Ready
  }

  private fun mediaControl(playing: Boolean): Decision {
    if (verifyMediaState(playing, null) == Decision.Ready) return Decision.Ready
    val labels = if (playing) setOf("phat", "phat video", "phat nhac", "play", "play video")
      else setOf("tam dung", "tam dung video", "tam dung nhac", "pause", "pause video")
    val targets = nodes.filter { CLICK.wire in it.actions && labeled(it) { name -> normalize(name) in labels } }
    if (targets.size > 1) return Decision.Ambiguous
    return targets.singleOrNull()?.let { act(CLICK, it) } ?: Decision.Wait
  }

  private fun rowIndex(node: TaskNode, list: TaskNode): Int? =
    (sequenceOf(node) + ancestors(node).takeWhile { it.id != list.id }).firstNotNullOfOrNull { it.row }

  private fun isVideo(node: TaskNode): Boolean {
    val label = normalize(node.label)
    if (node.collection || listOf("quang cao", "tai tro", "sponsored", "action menu", "menu tac vu", "tuy chon", "trinh don thao tac", "chuyen den kenh",
        "go to channel", "shorts").any { label.startsWith(it) }) return false
    if (label.isBlank()) return false
    if (Regex("\\b(quang cao|tai tro|sponsored|advertisement)\\b").containsMatchIn(label)) return false
    val duration = Regex("\\b(?:\\d{1,2}:\\d{2}|\\d+\\s*(?:gio|phut|giay|hours?|minutes?|seconds?))\\b")
    return duration.containsMatchIn(label) ||
      listOf("luot xem", " views", " thoi luong", "duration").any(label::contains)
  }

  private fun searchFields() = nodes.filter { SET_TEXT.wire in it.actions && isSearch(it) }

  private fun searchEditor(): TaskNode? {
    val fields = searchFields()
    val focused = fields.filter { it.focused }
    if (focused.size > 1 || focused.isEmpty() && fields.size > 1) ambiguous = true
    return focused.singleOrNull() ?: fields.singleOrNull()
  }

  private fun isSearch(node: TaskNode): Boolean =
    labeled(node) { normalize(it) in searchLabels } ||
      node.viewId.substringAfterLast('/').lowercase(Locale.ROOT) in
        setOf("search_button", "search_edit_text", "search_src_text", "search_query", "search_box")

  private fun clickable(node: TaskNode): TaskNode? =
    target(node, CLICK.wire)

  private fun target(node: TaskNode, action: String): TaskNode? =
    (sequenceOf(node) + ancestors(node).take(4)).takeWhile { !it.collection }
      .firstOrNull { action in it.actions }

  private fun clickFirst(options: List<TaskNode>): Decision {
    val first = options.sortedWith(compareBy<TaskNode> { it.top }.thenBy { it.left }).firstOrNull()
      ?: return Decision.Wait
    return act(CLICK, first, spokenLabel = first.label.take(60))
  }

  private fun labeled(node: TaskNode, matches: (String) -> Boolean): Boolean =
    sequenceOf(node.text, node.hint, node.description, node.label)
      .flatMap { it.splitToSequence("; ") }.any(matches)

  private fun ancestors(node: TaskNode): Sequence<TaskNode> =
    generateSequence(node.parent?.let(byId::get)) { it.parent?.let(byId::get) }

  private fun act(
    action: TaskOperation,
    node: TaskNode,
    text: String = "",
    guard: String? = null,
    spokenLabel: String = "",
  ) = Decision.Act(TaskStep(screen.id, action, node.id, screen.packageName, text), guard, spokenLabel)

  data class NearMatch(
    val displayLabel: String,
    val verbText: String,
    val replacementStep: OfflineScreenStep,
  )

  /**
   * Finds the closest moderate-confidence candidate on the current screen (or installed apps
   * for OpenLabel) when exact/high-confidence matching failed, so the assistant can ask
   * "Có phải bạn muốn ... không?" instead of silently failing.
   */
  fun findNearMatch(step: OfflineScreenStep): NearMatch? {
    val wanted: String
    val verb: String
    val requireAction: String?
    val allowApps: Boolean
    val makeReplacement: (String) -> OfflineScreenStep
    when (step) {
      is OfflineScreenStep.ClickLabel -> {
        wanted = step.label.trim()
        verb = "nhấn"
        requireAction = CLICK.wire
        allowApps = false
        makeReplacement = { OfflineScreenStep.ClickLabel(it) }
      }
      is OfflineScreenStep.OpenLabel -> {
        wanted = step.label.trim()
        verb = "mở"
        requireAction = CLICK.wire
        allowApps = true
        makeReplacement = { OfflineScreenStep.OpenLabel(it) }
      }
      is OfflineScreenStep.LongClickLabel -> {
        wanted = step.label.trim()
        verb = "nhấn giữ"
        requireAction = TaskOperation.LONG_CLICK.wire
        allowApps = false
        makeReplacement = { OfflineScreenStep.LongClickLabel(it) }
      }
      is OfflineScreenStep.FocusLabel -> {
        wanted = step.label.trim()
        verb = "chuyển tiêu điểm đến"
        requireAction = null
        allowApps = false
        makeReplacement = { OfflineScreenStep.FocusLabel(it) }
      }
      is OfflineScreenStep.Toggle -> {
        wanted = step.label.trim()
        verb = if (step.checked) "bật" else "tắt"
        requireAction = CLICK.wire
        allowApps = false
        makeReplacement = { OfflineScreenStep.Toggle(it, step.checked) }
      }
      is OfflineScreenStep.ReadLabel -> {
        wanted = step.label.trim()
        verb = "đọc"
        requireAction = null
        allowApps = false
        makeReplacement = { OfflineScreenStep.ReadLabel(it) }
      }
      else -> return null
    }
    if (wanted.length < 2) return null

    var bestLabel: String? = null
    var bestScore = 0.0

    for (node in nodes) {
      if (requireAction != null && target(node, requireAction) == null) continue
      val candidateText = node.label.ifBlank { node.text.ifBlank { node.description } }.trim()
      if (candidateText.length < 2 || candidateText.length > 90) continue
      val sim = softSimilarity(wanted, candidateText)
      if (sim > bestScore) {
        bestScore = sim
        bestLabel = candidateText
      }
    }

    if (allowApps) {
      for (app in apps) {
        val sim = softSimilarity(wanted, app.name)
        if (sim > bestScore) {
          bestScore = sim
          bestLabel = app.name
        }
      }
    }

    val chosen = bestLabel?.take(60) ?: return null
    if (bestScore < 0.45) return null
    return NearMatch(chosen, verb, makeReplacement(chosen))
  }

  private fun softSimilarity(wanted: String, candidate: String): Double {
    val wNorm = normalize(wanted)
    val cNorm = normalize(candidate)
    if (wNorm.isEmpty() || cNorm.isEmpty()) return 0.0
    if (wNorm == cNorm) return 1.0
    if (cNorm.contains(wNorm) || wNorm.contains(cNorm)) {
      val ratio = minOf(wNorm.length, cNorm.length).toDouble() / maxOf(wNorm.length, cNorm.length).toDouble()
      return 0.65 + 0.30 * ratio
    }
    val wTokens = wNorm.split(Regex("\\s+")).filter { it.length >= 2 }
    val cTokens = cNorm.split(Regex("\\s+")).filter { it.length >= 2 }
    if (wTokens.isEmpty() || cTokens.isEmpty()) return 0.0
    var matched = 0.0
    for (wt in wTokens) {
      var bestTok = 0.0
      for (ct in cTokens) {
        val tokSim = when {
          wt == ct -> 1.0
          ct.startsWith(wt) || wt.startsWith(ct) -> 0.80
          wt.length >= 3 && ct.length >= 3 -> {
            val d = levenshtein(wt, ct)
            val maxLen = maxOf(wt.length, ct.length)
            if (d <= 1 || (maxLen >= 5 && d <= 2)) 1.0 - (d.toDouble() / maxLen) else 0.0
          }
          else -> 0.0
        }
        if (tokSim > bestTok) bestTok = tokSim
      }
      matched += bestTok
    }
    return matched / maxOf(wTokens.size, 1).toDouble()
  }

  private fun levenshtein(a: String, b: String): Int {
    val dp = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
      var prev = dp[0]
      dp[0] = i
      for (j in 1..b.length) {
        val temp = dp[j]
        val cost = if (a[i - 1] == b[j - 1]) 0 else 1
        dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
        prev = temp
      }
    }
    return dp[b.length]
  }

  companion object {
    fun equalNames(first: String, second: String): Boolean =
      nameKey(first) == nameKey(second)

    private fun nameKey(name: String): String =
      Normalizer.normalize(name, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        .replace(Regex("\\s+"), " ").trim()

    private fun normalize(text: String) = TaskProtocol.normalize(text)
  }
}

