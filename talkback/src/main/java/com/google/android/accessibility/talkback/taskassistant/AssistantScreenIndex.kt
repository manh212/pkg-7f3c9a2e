package com.google.android.accessibility.talkback.taskassistant

internal object AssistantScreenIndex {
  private fun content(screen: TaskScreen): List<TaskNode> = screen.nodes.filter {
    it.id != "assist_context" && "direct_action" !in it.actions
  }

  fun items(screen: TaskScreen): List<TaskNode> {
    val nodes = content(screen)
    val byId = nodes.associateBy { it.id }
    return nodes.filter { "click" in it.actions }.filter { node ->
      val seen = mutableSetOf<String>()
      var parent = node.parent?.let(byId::get)
      var duplicate = false
      while (parent != null && seen.add(parent.id)) {
        if ("click" in parent.actions && parent.label == node.label &&
          parent.top == node.top && parent.left == node.left && parent.right == node.right && parent.bottom == node.bottom) duplicate = true
        parent = parent.parent?.let(byId::get)
      }
      !duplicate
    }.sortedWith(compareBy<TaskNode> { it.top }.thenBy { it.left })
  }

  fun describe(screen: TaskScreen): String {
    val nodes = content(screen)
    val byId = nodes.associateBy { it.id }
    val numbers = items(screen).mapIndexed { index, node -> node.id to index + 1 }.toMap()
    val readable = nodes.filter { node ->
      if (node.label.isBlank() && node.id !in numbers) return@filter false
      if (node.id in numbers) return@filter true
      val seen = mutableSetOf<String>()
      var parent = node.parent?.let(byId::get)
      while (parent != null && seen.add(parent.id)) {
        if (parent.label.isNotBlank() && parent.label.contains(node.label)) return@filter false
        parent = parent.parent?.let(byId::get)
      }
      true
    }.sortedWith(compareBy<TaskNode> { it.top }.thenBy { it.left })
    if (readable.isEmpty()) return "Ứng dụng chưa cung cấp nội dung có thể đọc trên màn hình"
    val title = screen.title.takeIf { it.isNotBlank() && readable.none { node -> node.label == it } }
    return buildList {
      title?.let(::add)
      readable.forEach { node ->
        val label = node.label.ifBlank { "Mục không có tên" }
        add(numbers[node.id]?.let { "Mục $it. $label" } ?: label)
      }
      if (screen.truncated) add("Nội dung màn hình chưa lấy được hết. Hãy cuộn để đọc tiếp")
    }.joinToString(". ")
  }
}
