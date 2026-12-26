package com.google.android.accessibility.talkback.tutorial

import androidx.annotation.StringRes
import com.google.android.accessibility.talkback.R

enum class TutorialTier(@StringRes val titleRes: Int) {
  CORE(R.string.mtut_tier_core),
  DEEP_DIVE(R.string.mtut_tier_deep_dive),
}

enum class QuestPractice {
  CORE_TOUCH_SAFETY,
  CORE_UP_DOWN_UNIFIED,
  CORE_GROUPS_READING,
  CORE_TYPING_CALLS_NOTIF,
  CORE_ASSISTANT_ECOSYSTEM,
  DEEP_SMART_CONTEXT,
  DEEP_SELECTOR_GROUPS,
  DEEP_SELECTOR_MENU,
  DEEP_CLIPBOARD,
  DEEP_INPUT_PROFILES,
  DEEP_VOICE_SOUND,
  DEEP_TYPING_INPUT,
  DEEP_NOTIFICATIONS,
  DEEP_CALLS,
  DEEP_VISION_OCR,
  DEEP_REAL_APPS,
  DEEP_REMOTE_CONTROL,
  DEEP_BACKUP_SYNC,
  DEEP_STORE_APPS,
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
  val tier: TutorialTier,
  @StringRes val titleRes: Int,
  @StringRes val whyRes: Int,
  @StringRes val detailsRes: Int,
  @StringRes val outroRes: Int,
  val practice: QuestPractice,
  val steps: List<QuestStep>,
)

data class SettingItemCoach(
  val keyFragment: String,
  @StringRes val narrationRes: Int,
)

data class SettingsCoachProfile(
  val id: String,
  @StringRes val introRes: Int,
  val items: List<SettingItemCoach>,
)

data class SettingsTourTopic(
  val keyFragment: String,
  @StringRes val narrationRes: Int,
)

enum class AppCoachStage {
  ENTER_APP,
  LIST_SCREEN,
  DETAIL_SCREEN,
  DONE,
}

data class RealAppCoachScript(
  val id: String,
  val pluginId: String,
  val packageNames: List<String>,
  @StringRes val appNameRes: Int,
  @StringRes val enterRes: Int,
  @StringRes val listCoachRes: Int,
  @StringRes val detailCoachRes: Int,
  @StringRes val doneRes: Int,
  val listMarkers: List<String>,
  val detailMarkers: List<String>,
)

data class StoreModuleSpec(
  val pluginId: String,
  @StringRes val nameRes: Int,
)
