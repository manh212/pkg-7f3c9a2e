package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker

object SettingsTourController {
  @Volatile var active: Boolean = false
    private set

  private var practice: List<Pair<String, String>> = emptyList()
  private var step = 0
  private var reached: (() -> Unit)? = null

  internal fun beginPractice(steps: List<Pair<String, String>>, onReached: () -> Unit) {
    practice = steps
    step = 0
    reached = onReached
    active = true
  }

  private var lastTopicKey: String? = null
  private val visitedTopics = LinkedHashSet<String>()

  @JvmStatic
  fun startTour(context: Context) {
    active = true
    lastTopicKey = null
    practice = emptyList()
    reached = null
    visitedTopics.clear()
    AssistantVoiceSpeaker.get(context).speak(
      ownerToken = AssistantVoiceSpeaker.OWNER_TUTORIAL,
      text = context.getString(R.string.mtut_tour_welcome),
      interrupt = true,
    )
  }

  @JvmStatic
  fun onPreferenceFocused(context: Context, preferenceKey: String?) {
    if (!active || preferenceKey.isNullOrBlank()) return
    if (practice.isNotEmpty()) {
      val expected = practice.getOrNull(step) ?: return
      if (preferenceKey == expected.first) {
        step++
        TutorialVoice.speakAfterFocus(context, expected.second)
        if (step == practice.size) {
          reached?.invoke()
          reached = null
        }
      } else if (preferenceKey == "pref_remote_control_host_speak" && practice.first().first == "pref_remote_control_host") {
        TutorialVoice.speakAfterFocus(context, "Tùy chọn này cho bạn nghe giọng đọc của máy được hỗ trợ.")
      }
      return
    }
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
    practice = emptyList()
    reached = null
    TutorialVoice.stop(context)
    lastTopicKey = null
    AssistantVoiceSpeaker.get(context).stop(AssistantVoiceSpeaker.OWNER_TUTORIAL)
  }
}
