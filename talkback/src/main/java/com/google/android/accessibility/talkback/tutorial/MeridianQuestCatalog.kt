package com.google.android.accessibility.talkback.tutorial

import com.google.android.accessibility.talkback.R

object MeridianQuestCatalog {
  val chapters: List<QuestChapter> =
    listOf(
      QuestChapter(
        id = "morning_desk",
        region = QuestRegion.BASICS,
        titleRes = R.string.mtut_ch1_title,
        introRes = R.string.mtut_ch1_intro,
        outroRes = R.string.mtut_ch1_outro,
        practice = QuestPractice.MORNING_DESK,
        steps =
          listOf(
            QuestStep("explore_items", R.string.mtut_ch1_s1_prompt, R.string.mtut_ch1_s1_nudge, R.string.mtut_ch1_s1_done, 4),
            QuestStep("open_phone", R.string.mtut_ch1_s2_prompt, R.string.mtut_ch1_s2_nudge, R.string.mtut_ch1_s2_done),
          ),
      ),
      QuestChapter(
        id = "activate_and_pause",
        region = QuestRegion.BASICS,
        titleRes = R.string.mtut_ch2_title,
        introRes = R.string.mtut_ch2_intro,
        outroRes = R.string.mtut_ch2_outro,
        practice = QuestPractice.CONTROLS_AND_STORY,
        steps =
          listOf(
            QuestStep("toggle_switch", R.string.mtut_ch2_s1_prompt, R.string.mtut_ch2_s1_nudge, R.string.mtut_ch2_s1_done),
            QuestStep("long_press_bell", R.string.mtut_ch2_s2_prompt, R.string.mtut_ch2_s2_nudge, R.string.mtut_ch2_s2_done),
          ),
      ),
      QuestChapter(
        id = "vn_news_reading",
        region = QuestRegion.BASICS,
        titleRes = R.string.mtut_ch3_title,
        introRes = R.string.mtut_ch3_intro,
        outroRes = R.string.mtut_ch3_outro,
        practice = QuestPractice.VN_NEWS_ARTICLE,
        steps =
          listOf(
            QuestStep("visit_headings", R.string.mtut_ch3_s1_prompt, R.string.mtut_ch3_s1_nudge, R.string.mtut_ch3_s1_done, 2),
            QuestStep("continuous_read", R.string.mtut_ch3_s2_prompt, R.string.mtut_ch3_s2_nudge, R.string.mtut_ch3_s2_done),
          ),
      ),
      QuestChapter(
        id = "scroll_and_slider",
        region = QuestRegion.BASICS,
        titleRes = R.string.mtut_ch4_title,
        introRes = R.string.mtut_ch4_intro,
        outroRes = R.string.mtut_ch4_outro,
        practice = QuestPractice.LIST_AND_SLIDER,
        steps =
          listOf(
            QuestStep("adjust_slider", R.string.mtut_ch4_s1_prompt, R.string.mtut_ch4_s1_nudge, R.string.mtut_ch4_s1_done),
            QuestStep("pick_song", R.string.mtut_ch4_s2_prompt, R.string.mtut_ch4_s2_nudge, R.string.mtut_ch4_s2_done),
          ),
      ),
      QuestChapter(
        id = "system_and_menu",
        region = QuestRegion.BASICS,
        titleRes = R.string.mtut_ch5_title,
        introRes = R.string.mtut_ch5_intro,
        outroRes = R.string.mtut_ch5_outro,
        practice = QuestPractice.SYSTEM_AND_MENU,
        steps =
          listOf(
            QuestStep("try_system_menu", R.string.mtut_ch5_s1_prompt, R.string.mtut_ch5_s1_nudge, R.string.mtut_ch5_s1_done, 2)
          ),
      ),
      QuestChapter(
        id = "hands_free_tricks",
        region = QuestRegion.POWER_CONTROLS,
        titleRes = R.string.mtut_ch6_title,
        introRes = R.string.mtut_ch6_intro,
        outroRes = R.string.mtut_ch6_outro,
        practice = QuestPractice.HANDS_FREE_TRICKS,
        steps =
          listOf(
            QuestStep("try_tricks", R.string.mtut_ch6_s1_prompt, R.string.mtut_ch6_s1_nudge, R.string.mtut_ch6_s1_done, 2)
          ),
      ),
      QuestChapter(
        id = "nav_groups_memory",
        region = QuestRegion.POWER_CONTROLS,
        titleRes = R.string.mtut_ch7_title,
        introRes = R.string.mtut_ch7_intro,
        outroRes = R.string.mtut_ch7_outro,
        practice = QuestPractice.NAV_GROUPS_AND_MEMORY,
        steps =
          listOf(
            QuestStep("test_nav_group", R.string.mtut_ch7_s1_prompt, R.string.mtut_ch7_s1_nudge, R.string.mtut_ch7_s1_done, 2)
          ),
      ),
      QuestChapter(
        id = "daily_tools",
        region = QuestRegion.POWER_CONTROLS,
        titleRes = R.string.mtut_ch8_title,
        introRes = R.string.mtut_ch8_intro,
        outroRes = R.string.mtut_ch8_outro,
        practice = QuestPractice.DAILY_TOOLS_DEMO,
        steps =
          listOf(
            QuestStep("try_daily_tools", R.string.mtut_ch8_s1_prompt, R.string.mtut_ch8_s1_nudge, R.string.mtut_ch8_s1_done, 2)
          ),
      ),
      QuestChapter(
        id = "vn_app_cards",
        region = QuestRegion.VN_APPS_AND_TYPING,
        titleRes = R.string.mtut_ch9_title,
        introRes = R.string.mtut_ch9_intro,
        outroRes = R.string.mtut_ch9_outro,
        practice = QuestPractice.VN_APP_CARDS,
        steps =
          listOf(
            QuestStep("zalo_quick_action", R.string.mtut_ch9_s1_prompt, R.string.mtut_ch9_s1_nudge, R.string.mtut_ch9_s1_done),
            QuestStep("shopee_quick_action", R.string.mtut_ch9_s2_prompt, R.string.mtut_ch9_s2_nudge, R.string.mtut_ch9_s2_done),
          ),
      ),
      QuestChapter(
        id = "fast_typing_voice",
        region = QuestRegion.VN_APPS_AND_TYPING,
        titleRes = R.string.mtut_ch10_title,
        introRes = R.string.mtut_ch10_intro,
        outroRes = R.string.mtut_ch10_outro,
        practice = QuestPractice.FAST_TYPING_AND_VOICE,
        steps =
          listOf(
            QuestStep("type_or_simulate", R.string.mtut_ch10_s1_prompt, R.string.mtut_ch10_s1_nudge, R.string.mtut_ch10_s1_done)
          ),
      ),
      QuestChapter(
        id = "assistant_sandbox",
        region = QuestRegion.ASSISTANT_AND_VISION,
        titleRes = R.string.mtut_ch11_title,
        introRes = R.string.mtut_ch11_intro,
        outroRes = R.string.mtut_ch11_outro,
        practice = QuestPractice.ASSISTANT_SANDBOX,
        steps =
          listOf(
            QuestStep("try_assistant_cmd", R.string.mtut_ch11_s1_prompt, R.string.mtut_ch11_s1_nudge, R.string.mtut_ch11_s1_done)
          ),
      ),
      QuestChapter(
        id = "vision_sandbox",
        region = QuestRegion.ASSISTANT_AND_VISION,
        titleRes = R.string.mtut_ch12_title,
        introRes = R.string.mtut_ch12_intro,
        outroRes = R.string.mtut_ch12_outro,
        practice = QuestPractice.VISION_SANDBOX,
        steps =
          listOf(
            QuestStep("try_vision_tools", R.string.mtut_ch12_s1_prompt, R.string.mtut_ch12_s1_nudge, R.string.mtut_ch12_s1_done, 2)
          ),
      ),
      QuestChapter(
        id = "live_settings_tour",
        region = QuestRegion.SETTINGS_AND_GRADUATION,
        titleRes = R.string.mtut_ch13_title,
        introRes = R.string.mtut_ch13_intro,
        outroRes = R.string.mtut_ch13_outro,
        practice = QuestPractice.LIVE_SETTINGS_TOUR,
        steps =
          listOf(
            QuestStep("tour_settings", R.string.mtut_ch13_s1_prompt, R.string.mtut_ch13_s1_nudge, R.string.mtut_ch13_s1_done)
          ),
      ),
      QuestChapter(
        id = "ecosystem_hub",
        region = QuestRegion.SETTINGS_AND_GRADUATION,
        titleRes = R.string.mtut_ch14_title,
        introRes = R.string.mtut_ch14_intro,
        outroRes = R.string.mtut_ch14_outro,
        practice = QuestPractice.ECOSYSTEM_HUB,
        steps =
          listOf(
            QuestStep("explore_ecosystem", R.string.mtut_ch14_s1_prompt, R.string.mtut_ch14_s1_nudge, R.string.mtut_ch14_s1_done)
          ),
      ),
      QuestChapter(
        id = "graduation",
        region = QuestRegion.SETTINGS_AND_GRADUATION,
        titleRes = R.string.mtut_ch15_title,
        introRes = R.string.mtut_ch15_intro,
        outroRes = R.string.mtut_ch15_outro,
        practice = QuestPractice.GRADUATION_CHALLENGE,
        steps =
          listOf(
            QuestStep("final_mission", R.string.mtut_ch15_s1_prompt, R.string.mtut_ch15_s1_nudge, R.string.mtut_ch15_s1_done, 2)
          ),
      ),
    )

  val settingsTourTopics: List<SettingsTourTopic> =
    listOf(
      SettingsTourTopic("tts", R.string.mtut_tour_voice),
      SettingsTourTopic("speech", R.string.mtut_tour_reading_content),
      SettingsTourTopic("navigation", R.string.mtut_tour_navigation),
      SettingsTourTopic("commands", R.string.mtut_tour_commands),
      SettingsTourTopic("input_settings", R.string.mtut_tour_input),
      SettingsTourTopic("selector_menu", R.string.mtut_tour_selector_menu),
      SettingsTourTopic("sound_and_vibration", R.string.mtut_tour_sound),
      SettingsTourTopic("notifications", R.string.mtut_tour_notifications),
      SettingsTourTopic("typing", R.string.mtut_tour_typing),
      SettingsTourTopic("call", R.string.mtut_tour_calls),
      SettingsTourTopic("screen_info", R.string.mtut_tour_ai),
      SettingsTourTopic("tools", R.string.mtut_tour_tools),
      SettingsTourTopic("profiles", R.string.mtut_tour_profiles),
      SettingsTourTopic("advanced", R.string.mtut_tour_backup),
      SettingsTourTopic("keyboard_store", R.string.mtut_tour_store),
    )

  fun indexOf(id: String?): Int = chapters.indexOfFirst { it.id == id }
}
