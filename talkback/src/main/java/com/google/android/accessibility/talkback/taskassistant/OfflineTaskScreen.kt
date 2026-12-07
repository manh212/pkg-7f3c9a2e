package com.google.android.accessibility.talkback.taskassistant


sealed interface OfflineScreenStep {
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

class OfflineTaskScreen(private val screen: TaskScreen, private val apps: List<TaskApp> = emptyList()) {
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

  data class NearMatch(
    val displayLabel: String,
    val verbText: String,
    val replacementStep: OfflineScreenStep,
  )

  fun decide(step: OfflineScreenStep): Decision = AssistantRuntimeBridge.call("OfflineTaskScreen", "decide", screen, apps, step)
  fun videoResultLabels(): Set<String> = AssistantRuntimeBridge.call("OfflineTaskScreen", "videoResultLabels", screen, apps)
  fun queryMatches(query: String): Boolean = AssistantRuntimeBridge.call("OfflineTaskScreen", "queryMatches", screen, apps, query)
  fun findNearMatch(step: OfflineScreenStep): NearMatch? = AssistantRuntimeBridge.call("OfflineTaskScreen", "findNearMatch", screen, apps, step)
  companion object {
    fun equalNames(first: String, second: String): Boolean = AssistantRuntimeBridge.call("OfflineTaskScreen", "equalNames", first, second)
  }
}
