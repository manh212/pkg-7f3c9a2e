package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import com.google.android.accessibility.talkback.R

object SettingsTourController {
  @Volatile var active: Boolean = false
    private set

  private var activeProfile: SettingsCoachProfile? = null
  private var lastKey: String? = null
  private val visitedItems = LinkedHashSet<String>()

  internal fun matchNarrationRes(
    profile: SettingsCoachProfile?,
    topLevelTopics: List<SettingsTourTopic>,
    preferenceKey: String,
  ): Pair<String, Int>? {
    val lower = preferenceKey.lowercase()
    if (profile != null) {
      val exact =
        profile.items.firstOrNull { lower.contains(it.keyFragment.lowercase()) }
      if (exact != null) {
        return "${profile.id}:${exact.keyFragment}" to exact.narrationRes
      }
      return null
    }
    val top = topLevelTopics.firstOrNull { lower.contains(it.keyFragment.lowercase()) }
    return top?.let { it.keyFragment to it.narrationRes }
  }

  @JvmStatic
  fun startTour(context: Context) {
    active = true
    activeProfile = null
    lastKey = null
    visitedItems.clear()
    TutorialVoice.speakAfterFocus(
      context,
      context.getString(R.string.mtut_tour_welcome),
      delayMs = 550L,
    )
  }

  @JvmStatic
  fun startFeatureCoach(context: Context, profile: SettingsCoachProfile) {
    active = true
    activeProfile = profile
    lastKey = null
    visitedItems.clear()
    TutorialVoice.speakAfterFocus(
      context,
      context.getString(profile.introRes),
      delayMs = 600L,
    )
  }

  @JvmStatic
  fun startGuidedCoach(context: Context, narration: String) {
    active = true
    activeProfile = null
    lastKey = null
    visitedItems.clear()
    TutorialVoice.speakAfterFocus(context, narration, delayMs = 600L)
  }

  @JvmStatic
  fun onPreferenceFocused(context: Context, preferenceKey: String?) {
    if (!active || preferenceKey.isNullOrBlank()) return
    val match =
      matchNarrationRes(activeProfile, MeridianQuestCatalog.settingsTourTopics, preferenceKey)
        ?: return
    val (id, narrationRes) = match
    if (id == lastKey) return
    lastKey = id
    visitedItems.add(id)
    TutorialVoice.speakAfterFocus(
      context,
      context.getString(narrationRes),
      delayMs = 450L,
    )
  }

  @JvmStatic
  fun visitedCount(): Int = visitedItems.size

  @JvmStatic
  fun stopTour(context: Context) {
    if (!active) return
    active = false
    activeProfile = null
    lastKey = null
    TutorialVoice.stop(context)
  }
}
