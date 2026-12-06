package com.google.android.accessibility.talkback.taskassistant

object AssistantInteraction {
  private val owners = mutableSetOf<String>()
  @JvmStatic @Synchronized fun setBusy(owner: String, busy: Boolean) {
    if (busy) owners.add(owner) else owners.remove(owner)
    if (busy) AssistantWakeService.yieldMicrophone()
  }
  @Synchronized fun isBusy(): Boolean = owners.isNotEmpty()
}
