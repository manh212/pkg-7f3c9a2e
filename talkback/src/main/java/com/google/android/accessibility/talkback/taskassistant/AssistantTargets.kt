package com.google.android.accessibility.talkback.taskassistant

internal object AssistantTargets {
  data class Match(val node: TaskNode, val uncertain: Boolean)

  fun score(wanted: String, node: TaskNode): Int =
    (listOf(node.label, node.text, node.description, node.hint) + node.label.split("; "))
      .maxOf { value -> AssistantLanguage.aliases(wanted).maxOf { alias ->
        if (AssistantLanguage.key(value) in AssistantLanguage.aliases(alias)) 1000
        else TaskProtocol.labelScore(wanted, value)
      } }

  fun find(screen: TaskScreen, step: TaskStep): Match? {
    val candidates = screen.nodes.filter {
      (step.operation.wire in it.actions || step.operation in setOf(TaskOperation.FOCUS, TaskOperation.DRAG)) &&
        (step.role.isBlank() || it.role == step.role) &&
        (step.viewId.isBlank() || it.viewId == step.viewId)
    }.map { it to score(step.label, it) }.filter { it.second >= 200 }
      .sortedWith(compareByDescending<Pair<TaskNode, Int>> { it.second }
        .thenByDescending { it.first.focused }.thenBy { it.first.top }.thenBy { it.first.left }.thenBy { it.first.id })
    val best = candidates.firstOrNull() ?: return null
    val close = candidates.drop(1).any { best.second - it.second < 80 }
    return Match(best.first, close || best.second < 400)
  }
}
