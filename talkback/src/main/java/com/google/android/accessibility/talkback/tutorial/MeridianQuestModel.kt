package com.google.android.accessibility.talkback.tutorial

import androidx.annotation.StringRes
import com.google.android.accessibility.talkback.R

enum class QuestRegion(@StringRes val titleRes: Int) {
  BASICS(R.string.mtut_region_basics),
  POWER_CONTROLS(R.string.mtut_region_power_controls),
  VN_APPS_AND_TYPING(R.string.mtut_region_vn_apps),
  ASSISTANT_AND_VISION(R.string.mtut_region_assistant_vision),
  SETTINGS_AND_GRADUATION(R.string.mtut_region_settings_graduation),
}

enum class QuestPractice {
  MORNING_DESK,
  CONTROLS_AND_STORY,
  VN_NEWS_ARTICLE,
  LIST_AND_SLIDER,
  SYSTEM_AND_MENU,
  HANDS_FREE_TRICKS,
  NAV_GROUPS_AND_MEMORY,
  DAILY_TOOLS_DEMO,
  VN_APP_CARDS,
  FAST_TYPING_AND_VOICE,
  ASSISTANT_SANDBOX,
  VISION_SANDBOX,
  LIVE_SETTINGS_TOUR,
  ECOSYSTEM_HUB,
  GRADUATION_CHALLENGE,
}

data class QuestStep(
  val id: String,
  @StringRes val promptRes: Int,
  @StringRes val nudgeRes: Int,
  @StringRes val successRes: Int,
  val requiredCount: Int = 1,
)

data class QuestChapter(
  val id: String,
  val region: QuestRegion,
  @StringRes val titleRes: Int,
  @StringRes val introRes: Int,
  @StringRes val outroRes: Int,
  val practice: QuestPractice,
  val steps: List<QuestStep>,
)

data class SettingsTourTopic(
  val keyFragment: String,
  @StringRes val narrationRes: Int,
)
