package com.google.android.accessibility.talkback.taskassistant

import org.json.JSONArray
import org.json.JSONObject

enum class TaskOperation(val wire: String) {
  CUSTOM_ACTION("custom_action"), TOOL("tool"), DIRECT_ACTION("direct_action"),
  OPEN_APP("open_app"), CLICK("click"), LONG_CLICK("long_click"), FOCUS("focus"), SET_TEXT("set_text"),
  PRESS_ENTER("press_enter"), SCROLL_FORWARD("scroll_forward"), SCROLL_BACKWARD("scroll_backward"),
  DRAG("drag"), BACK("back"), HOME("home"), WAIT("wait"), ASK("ask"), ANSWER("answer"), DONE("done")
}

data class TaskNode(
  val id: String,
  val label: String,
  val viewId: String,
  val role: String,
  val actions: Set<String>,
  val checked: Boolean? = null,
  val parent: String? = null,
  val text: String = "",
  val hint: String = "",
  val description: String = "",
  val top: Int = 0,
  val left: Int = 0,
  val right: Int = 0,
  val bottom: Int = 0,
  val row: Int? = null,
  val collection: Boolean = false,
  val focused: Boolean = false,
) {
  fun json(): JSONObject = JSONObject().put("id", id).put("label", label)
    .put("view_id", viewId).put("role", role).put("actions", JSONArray(actions.toList()))
    .apply { checked?.let { put("checked", it) } }
}

data class TaskScreen(
  val id: Long,
  val packageName: String,
  val title: String,
  val fingerprint: String,
  val nodes: List<TaskNode>,
  val truncated: Boolean = false,
  val windowId: Int = -1,
) {
  fun hasSameSource(other: TaskScreen): Boolean = packageName == other.packageName && windowId == other.windowId

  fun json(): JSONObject = JSONObject().put("snapshot", id).put("package", packageName)
    .put("title", title).put("truncated", truncated)
    .put("nodes", JSONArray(nodes.map { it.json() }))
}

data class TaskApp(val packageName: String, val name: String) {
  fun json(): JSONObject = JSONObject().put("package", packageName).put("name", name)
}

data class TaskStep(
  val snapshot: Long,
  val operation: TaskOperation,
  val node: String = "",
  val packageName: String = "",
  val text: String = "",
  val message: String = "",
  val sensitive: Boolean = false,
  val evidence: String = "",
  val checked: Boolean? = null,
  val label: String = "",
  val viewId: String = "",
  val role: String = "",
  val confirmed: Boolean = false,
)

object TaskProtocol {
  val screenOperations = setOf(TaskOperation.OPEN_APP, TaskOperation.CLICK, TaskOperation.LONG_CLICK,
    TaskOperation.FOCUS, TaskOperation.SET_TEXT, TaskOperation.PRESS_ENTER, TaskOperation.SCROLL_FORWARD,
    TaskOperation.SCROLL_BACKWARD, TaskOperation.DRAG, TaskOperation.BACK, TaskOperation.HOME,
    TaskOperation.WAIT, TaskOperation.DONE, TaskOperation.DIRECT_ACTION, TaskOperation.TOOL, TaskOperation.CUSTOM_ACTION)

  val dragDirections = setOf("len", "xuong", "trai", "phai")
  val replyOperations = screenOperations + setOf(TaskOperation.ASK, TaskOperation.ANSWER)

  sealed interface TaskPlan {
    data class Single(val step: TaskStep) : TaskPlan
    data class Sequence(val steps: List<TaskStep>, val complete: Boolean = false) : TaskPlan
  }

  class CredentialRejectedException(message: String) : IllegalArgumentException(message)
  fun isInformationGoal(goal: String): Boolean = AssistantRuntimeBridge.call<Boolean>("TaskProtocol", "isInformationGoal", goal)
  fun isSendGoal(goal: String): Boolean = AssistantRuntimeBridge.call<Boolean>("TaskProtocol", "isSendGoal", goal)
  fun isSendControl(node: TaskNode): Boolean = AssistantRuntimeBridge.call<Boolean>("TaskProtocol", "isSendControl", node)
  fun needsCurrentEvidence(goal: String): Boolean = AssistantRuntimeBridge.call<Boolean>("TaskProtocol", "needsCurrentEvidence", goal)
  fun completionVerified(goal: String, screen: TaskScreen, step: TaskStep, submittedDraft: String, apps: List<TaskApp> = emptyList(), verifiedInput: String = ""): Boolean = AssistantRuntimeBridge.call<Boolean>("TaskProtocol", "completionVerified", goal, screen, step, submittedDraft, apps, verifiedInput)
  fun confirmationMessage(screen: TaskScreen, step: TaskStep, explicitUserTarget: Boolean = false): String? = AssistantRuntimeBridge.call<String?>("TaskProtocol", "confirmationMessage", screen, step, explicitUserTarget)
  fun normalizeAccented(text: String): String = TaskTextMatching.normalizeAccented(text)
  fun labelScore(wanted: String, candidate: String): Int = AssistantRuntimeBridge.optional<Int>("TaskProtocol", "labelScore", wanted, candidate) ?: TaskTextMatching.labelScore(wanted, candidate)
  fun parsePlan(raw: String, screen: TaskScreen, apps: List<TaskApp>): TaskPlan = AssistantRuntimeBridge.call<TaskPlan>("TaskProtocol", "parsePlan", raw, screen, apps)
  fun parse(raw: String, screen: TaskScreen, apps: List<TaskApp>): TaskStep = AssistantRuntimeBridge.call<TaskStep>("TaskProtocol", "parse", raw, screen, apps)
  fun normalize(text: String): String = TaskTextMatching.normalize(text)
  fun isCredentialRequest(text: String): Boolean = TaskTextMatching.isCredentialRequest(text)
  fun prompt(goal: String, screen: TaskScreen, apps: List<TaskApp>, history: List<String>): String = AssistantRuntimeBridge.call<String>("TaskProtocol", "prompt", goal, screen, apps, history)
  fun <T> topScored(candidates: List<T>, score: (T) -> Int): List<T> = TaskTextMatching.topScored(candidates, score)
}
