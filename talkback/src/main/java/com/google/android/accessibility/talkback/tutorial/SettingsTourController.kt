package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker

object SettingsTourController {
  @Volatile var active: Boolean = false
    private set

  private var lastTopicKey: String? = null
  private val visitedTopics = LinkedHashSet<String>()

  @JvmStatic
  fun startTour(context: Context) {
    active = true
    lastTopicKey = null
    visitedTopics.clear()
    AssistantVoiceSpeaker.get(context).speak(
      ownerToken = AssistantVoiceSpeaker.OWNER_TUTORIAL,
      text = context.getString(R.string.mtut_tour_welcome),
      interrupt = true,
    )
  }

  @JvmStatic
  fun startGuidedCoach(context: Context, narration: String) {
    active = true
    lastTopicKey = null
    AssistantVoiceSpeaker.get(context).speak(
      ownerToken = AssistantVoiceSpeaker.OWNER_TUTORIAL,
      text = narration,
      interrupt = true,
    )
  }

  @JvmStatic
  fun onPreferenceFocused(context: Context, preferenceKey: String?) {
    if (!active || preferenceKey.isNullOrBlank()) return
    val lower = preferenceKey.lowercase()
    val topic =
      MeridianQuestCatalog.settingsTourTopics.firstOrNull { lower.contains(it.keyFragment) }
        ?: return
    if (topic.keyFragment == lastTopicKey) return
    lastTopicKey = topic.keyFragment
    visitedTopics.add(topic.keyFragment)
    AssistantVoiceSpeaker.get(context).speak(
      ownerToken = AssistantVoiceSpeaker.OWNER_TUTORIAL,
      text = context.getString(topic.narrationRes),
      interrupt = true,
    )
  }

  @JvmStatic
  fun visitedCount(): Int = visitedTopics.size

  @JvmStatic
  fun stopTour(context: Context) {
    if (!active) return
    active = false
    lastTopicKey = null
    AssistantVoiceSpeaker.get(context).stop(AssistantVoiceSpeaker.OWNER_TUTORIAL)
  }
}
