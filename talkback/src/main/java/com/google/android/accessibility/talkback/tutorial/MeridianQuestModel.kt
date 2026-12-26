package com.google.android.accessibility.talkback.tutorial

import androidx.annotation.StringRes
import com.google.android.accessibility.talkback.R

enum class QuestRegion(@StringRes val titleRes: Int) {
  QUICK_START(R.string.mtut_region_quick_start),
  NAVIGATION_AND_CONTROL(R.string.mtut_region_navigation_control),
  VOICE_TYPING_DAILY(R.string.mtut_region_voice_typing_daily),
  AI_AND_APPS(R.string.mtut_region_ai_and_apps),
  TOOLS_AND_ECOSYSTEM(R.string.mtut_region_tools_ecosystem),
}

enum class QuestPractice {
  QS_TOUCH_EXPLORE,
  QS_SYSTEM_AND_READ,
  QS_CONTROLS_AND_SLIDER,
  QS_MENU_AND_GRANULARITY,
  QS_TYPING_BASICS,
  TOPIC_NAV_GROUPS,
  TOPIC_NAV_ADVANCED,
  TOPIC_INPUT_CONTROLS,
  TOPIC_VOICE_SOUND,
  TOPIC_TYPING_CLIPBOARD,
  TOPIC_NOTIFICATIONS,
  TOPIC_CALLS,
  TOPIC_ASSISTANTS,
  TOPIC_VISION_OCR_TRANSLATE,
  TOPIC_APP_OPTIMIZATION,
  TOPIC_MONITOR_AND_TOOLS,
  TOPIC_REMOTE_CONTROL,
  TOPIC_STORE_ECOSYSTEM,
  TOPIC_BACKUP_SYNC_HELP,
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

data class RealAppPracticeSpec(
  val id: String,
  val pluginId: String,
  val packageNames: List<String>,
  @StringRes val appNameRes: Int,
  @StringRes val coachRes: Int,
)

data class StoreModuleSpec(
  val pluginId: String,
  @StringRes val nameRes: Int,
)
