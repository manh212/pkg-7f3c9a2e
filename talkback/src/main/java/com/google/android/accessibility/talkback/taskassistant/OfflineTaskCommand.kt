package com.google.android.accessibility.talkback.taskassistant


sealed interface OfflineTaskCommand {
  data class Click(val label: String) : OfflineTaskCommand
  data class Open(val label: String) : OfflineTaskCommand
  data class LongClick(val label: String) : OfflineTaskCommand
  data class Focus(val label: String) : OfflineTaskCommand
  data class Input(val text: String, val label: String = "", val append: Boolean = false) : OfflineTaskCommand
  data class ClearInput(val label: String = "") : OfflineTaskCommand
  data class Toggle(val label: String, val checked: Boolean) : OfflineTaskCommand
  data class Item(val index: Int, val video: Boolean = false) : OfflineTaskCommand
  data class ScreenItem(val index: Int) : OfflineTaskCommand
  data object ReadScreen : OfflineTaskCommand
  data class Search(val query: String) : OfflineTaskCommand
  data class Media(val playing: Boolean) : OfflineTaskCommand
  data class Sequence(val commands: List<OfflineTaskCommand>) : OfflineTaskCommand
  data class Scroll(val forward: Boolean, val count: Int) : OfflineTaskCommand
  data class Drag(val label: String, val direction: String) : OfflineTaskCommand
  data object Back : OfflineTaskCommand
  data object Home : OfflineTaskCommand
  data object Recents : OfflineTaskCommand
  data class Wait(val millis: Long) : OfflineTaskCommand
  data class QuickVoice(val command: String) : OfflineTaskCommand
  data class ReadLabel(val label: String) : OfflineTaskCommand
  data class HomeWidget(val label: String, val readOnly: Boolean) : OfflineTaskCommand

  companion object {
    data class PartialPlan(
      val commands: List<OfflineTaskCommand>,
      val remainderText: String,
    )

    data class Suggestion(
      val displayAction: String,
      val resolvedCommand: String,
    )

    fun parse(goal: String): OfflineTaskCommand? = AssistantRuntimeBridge.optional("OfflineCommandParser", "parse", goal)
    fun parsePartial(goal: String): PartialPlan? = AssistantRuntimeBridge.optional("OfflineCommandParser", "parsePartial", goal)
    fun suggest(goal: String): Suggestion? = AssistantRuntimeBridge.optional("OfflineCommandParser", "suggest", goal)
  }
}
