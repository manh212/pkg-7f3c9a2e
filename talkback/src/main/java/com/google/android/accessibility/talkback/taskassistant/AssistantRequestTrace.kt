package com.google.android.accessibility.talkback.taskassistant

object AssistantRequestTrace {
  private var request = 0L
  private val records = ArrayDeque<String>()

  @JvmStatic @Synchronized fun begin(source: String) {
    request++
    note("entry=$source")
  }

  @JvmStatic @Synchronized fun note(stage: String) {
    if (records.size >= 48) records.removeFirst()
    records.addLast("request=$request $stage")
  }

  @JvmStatic @Synchronized fun diagnostics(): String = records.joinToString("\n", postfix = "\n")
}
