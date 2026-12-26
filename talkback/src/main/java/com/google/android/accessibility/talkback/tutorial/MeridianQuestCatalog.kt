package com.google.android.accessibility.talkback.tutorial

import com.google.android.accessibility.talkback.R

object MeridianQuestCatalog {
  val chapters: List<QuestChapter> =
    listOf(
      QuestChapter(
        id = "qs_touch_explore",
        region = QuestRegion.QUICK_START,
        titleRes = R.string.mtut_qs1_title,
        introRes = R.string.mtut_qs1_intro,
        outroRes = R.string.mtut_qs1_outro,
        practice = QuestPractice.QS_TOUCH_EXPLORE,
        steps =
          listOf(
            QuestStep("explore_items", R.string.mtut_qs1_s1_prompt, R.string.mtut_qs1_s1_nudge, R.string.mtut_qs1_s1_done, 4),
            QuestStep("activate_phone", R.string.mtut_qs1_s2_prompt, R.string.mtut_qs1_s2_nudge, R.string.mtut_qs1_s2_done),
          ),
      ),
      QuestChapter(
        id = "qs_system_and_read",
        region = QuestRegion.QUICK_START,
        titleRes = R.string.mtut_qs2_title,
        introRes = R.string.mtut_qs2_intro,
        outroRes = R.string.mtut_qs2_outro,
        practice = QuestPractice.QS_SYSTEM_AND_READ,
        steps =
          listOf(
            QuestStep("practice_back", R.string.mtut_qs2_s1_prompt, R.string.mtut_qs2_s1_nudge, R.string.mtut_qs2_s1_done),
            QuestStep("practice_read_all", R.string.mtut_qs2_s2_prompt, R.string.mtut_qs2_s2_nudge, R.string.mtut_qs2_s2_done),
          ),
      ),
      QuestChapter(
        id = "qs_controls_slider",
        region = QuestRegion.QUICK_START,
        titleRes = R.string.mtut_qs3_title,
        introRes = R.string.mtut_qs3_intro,
        outroRes = R.string.mtut_qs3_outro,
        practice = QuestPractice.QS_CONTROLS_AND_SLIDER,
        steps =
          listOf(
            QuestStep("toggle_switch", R.string.mtut_qs3_s1_prompt, R.string.mtut_qs3_s1_nudge, R.string.mtut_qs3_s1_done),
            QuestStep("long_press", R.string.mtut_qs3_s2_prompt, R.string.mtut_qs3_s2_nudge, R.string.mtut_qs3_s2_done),
            QuestStep("adjust_slider", R.string.mtut_qs3_s3_prompt, R.string.mtut_qs3_s3_nudge, R.string.mtut_qs3_s3_done),
          ),
      ),
      QuestChapter(
        id = "qs_menu_granularity",
        region = QuestRegion.QUICK_START,
        titleRes = R.string.mtut_qs4_title,
        introRes = R.string.mtut_qs4_intro,
        outroRes = R.string.mtut_qs4_outro,
        practice = QuestPractice.QS_MENU_AND_GRANULARITY,
        steps =
          listOf(
            QuestStep("open_menu_gesture", R.string.mtut_qs4_s1_prompt, R.string.mtut_qs4_s1_nudge, R.string.mtut_qs4_s1_done),
            QuestStep("visit_headings", R.string.mtut_qs4_s2_prompt, R.string.mtut_qs4_s2_nudge, R.string.mtut_qs4_s2_done, 2),
          ),
      ),
      QuestChapter(
        id = "qs_typing_basics",
        region = QuestRegion.QUICK_START,
        titleRes = R.string.mtut_qs5_title,
        introRes = R.string.mtut_qs5_intro,
        outroRes = R.string.mtut_qs5_outro,
        practice = QuestPractice.QS_TYPING_BASICS,
        steps =
          listOf(
            QuestStep("type_text", R.string.mtut_qs5_s1_prompt, R.string.mtut_qs5_s1_nudge, R.string.mtut_qs5_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_nav_groups",
        region = QuestRegion.NAVIGATION_AND_CONTROL,
        titleRes = R.string.mtut_t1_title,
        introRes = R.string.mtut_t1_intro,
        outroRes = R.string.mtut_t1_outro,
        practice = QuestPractice.TOPIC_NAV_GROUPS,
        steps =
          listOf(
            QuestStep("try_nav_groups", R.string.mtut_t1_s1_prompt, R.string.mtut_t1_s1_nudge, R.string.mtut_t1_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_nav_advanced",
        region = QuestRegion.NAVIGATION_AND_CONTROL,
        titleRes = R.string.mtut_t2_title,
        introRes = R.string.mtut_t2_intro,
        outroRes = R.string.mtut_t2_outro,
        practice = QuestPractice.TOPIC_NAV_ADVANCED,
        steps =
          listOf(
            QuestStep("try_nav_advanced", R.string.mtut_t2_s1_prompt, R.string.mtut_t2_s1_nudge, R.string.mtut_t2_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_input_controls",
        region = QuestRegion.NAVIGATION_AND_CONTROL,
        titleRes = R.string.mtut_t3_title,
        introRes = R.string.mtut_t3_intro,
        outroRes = R.string.mtut_t3_outro,
        practice = QuestPractice.TOPIC_INPUT_CONTROLS,
        steps =
          listOf(
            QuestStep("try_input_controls", R.string.mtut_t3_s1_prompt, R.string.mtut_t3_s1_nudge, R.string.mtut_t3_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_voice_sound",
        region = QuestRegion.VOICE_TYPING_DAILY,
        titleRes = R.string.mtut_t4_title,
        introRes = R.string.mtut_t4_intro,
        outroRes = R.string.mtut_t4_outro,
        practice = QuestPractice.TOPIC_VOICE_SOUND,
        steps =
          listOf(
            QuestStep("try_voice_sound", R.string.mtut_t4_s1_prompt, R.string.mtut_t4_s1_nudge, R.string.mtut_t4_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_typing_clipboard",
        region = QuestRegion.VOICE_TYPING_DAILY,
        titleRes = R.string.mtut_t5_title,
        introRes = R.string.mtut_t5_intro,
        outroRes = R.string.mtut_t5_outro,
        practice = QuestPractice.TOPIC_TYPING_CLIPBOARD,
        steps =
          listOf(
            QuestStep("try_typing_clipboard", R.string.mtut_t5_s1_prompt, R.string.mtut_t5_s1_nudge, R.string.mtut_t5_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_notifications",
        region = QuestRegion.VOICE_TYPING_DAILY,
        titleRes = R.string.mtut_t6_title,
        introRes = R.string.mtut_t6_intro,
        outroRes = R.string.mtut_t6_outro,
        practice = QuestPractice.TOPIC_NOTIFICATIONS,
        steps =
          listOf(
            QuestStep("try_notifications", R.string.mtut_t6_s1_prompt, R.string.mtut_t6_s1_nudge, R.string.mtut_t6_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_calls",
        region = QuestRegion.VOICE_TYPING_DAILY,
        titleRes = R.string.mtut_t7_title,
        introRes = R.string.mtut_t7_intro,
        outroRes = R.string.mtut_t7_outro,
        practice = QuestPractice.TOPIC_CALLS,
        steps =
          listOf(
            QuestStep("try_calls", R.string.mtut_t7_s1_prompt, R.string.mtut_t7_s1_nudge, R.string.mtut_t7_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_assistants",
        region = QuestRegion.AI_AND_APPS,
        titleRes = R.string.mtut_t8_title,
        introRes = R.string.mtut_t8_intro,
        outroRes = R.string.mtut_t8_outro,
        practice = QuestPractice.TOPIC_ASSISTANTS,
        steps =
          listOf(
            QuestStep("try_assistants", R.string.mtut_t8_s1_prompt, R.string.mtut_t8_s1_nudge, R.string.mtut_t8_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_vision_ocr_translate",
        region = QuestRegion.AI_AND_APPS,
        titleRes = R.string.mtut_t9_title,
        introRes = R.string.mtut_t9_intro,
        outroRes = R.string.mtut_t9_outro,
        practice = QuestPractice.TOPIC_VISION_OCR_TRANSLATE,
        steps =
          listOf(
            QuestStep("try_vision_ocr", R.string.mtut_t9_s1_prompt, R.string.mtut_t9_s1_nudge, R.string.mtut_t9_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_app_optimization",
        region = QuestRegion.AI_AND_APPS,
        titleRes = R.string.mtut_t10_title,
        introRes = R.string.mtut_t10_intro,
        outroRes = R.string.mtut_t10_outro,
        practice = QuestPractice.TOPIC_APP_OPTIMIZATION,
        steps =
          listOf(
            QuestStep("try_real_app", R.string.mtut_t10_s1_prompt, R.string.mtut_t10_s1_nudge, R.string.mtut_t10_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_monitor_tools",
        region = QuestRegion.TOOLS_AND_ECOSYSTEM,
        titleRes = R.string.mtut_t11_title,
        introRes = R.string.mtut_t11_intro,
        outroRes = R.string.mtut_t11_outro,
        practice = QuestPractice.TOPIC_MONITOR_AND_TOOLS,
        steps =
          listOf(
            QuestStep("try_monitor_tools", R.string.mtut_t11_s1_prompt, R.string.mtut_t11_s1_nudge, R.string.mtut_t11_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_remote_control",
        region = QuestRegion.TOOLS_AND_ECOSYSTEM,
        titleRes = R.string.mtut_t12_title,
        introRes = R.string.mtut_t12_intro,
        outroRes = R.string.mtut_t12_outro,
        practice = QuestPractice.TOPIC_REMOTE_CONTROL,
        steps =
          listOf(
            QuestStep("try_remote_control", R.string.mtut_t12_s1_prompt, R.string.mtut_t12_s1_nudge, R.string.mtut_t12_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_store_ecosystem",
        region = QuestRegion.TOOLS_AND_ECOSYSTEM,
        titleRes = R.string.mtut_t13_title,
        introRes = R.string.mtut_t13_intro,
        outroRes = R.string.mtut_t13_outro,
        practice = QuestPractice.TOPIC_STORE_ECOSYSTEM,
        steps =
          listOf(
            QuestStep("try_store_ecosystem", R.string.mtut_t13_s1_prompt, R.string.mtut_t13_s1_nudge, R.string.mtut_t13_s1_done),
          ),
      ),
      QuestChapter(
        id = "topic_backup_sync_help",
        region = QuestRegion.TOOLS_AND_ECOSYSTEM,
        titleRes = R.string.mtut_t14_title,
        introRes = R.string.mtut_t14_intro,
        outroRes = R.string.mtut_t14_outro,
        practice = QuestPractice.TOPIC_BACKUP_SYNC_HELP,
        steps =
          listOf(
            QuestStep("try_backup_sync_help", R.string.mtut_t14_s1_prompt, R.string.mtut_t14_s1_nudge, R.string.mtut_t14_s1_done),
          ),
      ),
    )

  val realAppTargets: List<RealAppPracticeSpec> =
    listOf(
      RealAppPracticeSpec(
        id = "zalo",
        pluginId = "a11y_zalo",
        packageNames = listOf("com.zing.zalo"),
        appNameRes = R.string.mtut_app_zalo,
        coachRes = R.string.mtut_app_zalo_coach,
      ),
      RealAppPracticeSpec(
        id = "facebook",
        pluginId = "a11y_facebook",
        packageNames = listOf("com.facebook.katana"),
        appNameRes = R.string.mtut_app_facebook,
        coachRes = R.string.mtut_app_facebook_coach,
      ),
      RealAppPracticeSpec(
        id = "messenger",
        pluginId = "a11y_messenger",
        packageNames = listOf("com.facebook.orca"),
        appNameRes = R.string.mtut_app_messenger,
        coachRes = R.string.mtut_app_messenger_coach,
      ),
      RealAppPracticeSpec(
        id = "tiktok",
        pluginId = "a11y_tiktok",
        packageNames = listOf("com.ss.android.ugc.trill", "com.zhiliaoapp.musically"),
        appNameRes = R.string.mtut_app_tiktok,
        coachRes = R.string.mtut_app_tiktok_coach,
      ),
    )

  val visionFeatureModules: List<StoreModuleSpec> =
    listOf(
      StoreModuleSpec("currency_reader", R.string.mtut_mod_currency),
      StoreModuleSpec("offline_ocr", R.string.mtut_mod_offline_ocr),
      StoreModuleSpec("offline_translation", R.string.mtut_mod_offline_translation),
      StoreModuleSpec("live_color", R.string.mtut_mod_live_color),
      StoreModuleSpec("live_light", R.string.mtut_mod_live_light),
      StoreModuleSpec("live_qr_barcode", R.string.mtut_mod_live_qr),
      StoreModuleSpec("live_doors", R.string.mtut_mod_live_doors),
      StoreModuleSpec("live_people", R.string.mtut_mod_live_people),
      StoreModuleSpec("live_document_label", R.string.mtut_mod_live_label),
      StoreModuleSpec("live_lottery", R.string.mtut_mod_live_lottery),
      StoreModuleSpec("guided_photo", R.string.mtut_mod_guided_photo),
      StoreModuleSpec("object_finder", R.string.mtut_mod_object_finder),
      StoreModuleSpec("local_llm", R.string.mtut_mod_local_llm),
    )

  val storeCompanionApps: List<StoreModuleSpec> =
    listOf(
      StoreModuleSpec("meridian_phone", R.string.mtut_store_app_phone),
      StoreModuleSpec("meridian_sms", R.string.mtut_store_app_sms),
      StoreModuleSpec("meridian_recorder", R.string.mtut_store_app_recorder),
      StoreModuleSpec("casio_calculator", R.string.mtut_store_app_calculator),
      StoreModuleSpec("meridian_file_manager", R.string.mtut_store_app_files),
      StoreModuleSpec("meridian_radio", R.string.mtut_store_app_radio),
      StoreModuleSpec("meridian_music", R.string.mtut_store_app_music),
      StoreModuleSpec("meridian_docbao", R.string.mtut_store_app_news),
      StoreModuleSpec("meridian_lyrics", R.string.mtut_store_app_lyrics),
      StoreModuleSpec("meridian_instrumental", R.string.mtut_store_app_instrumental),
      StoreModuleSpec("meridian_launcher", R.string.mtut_store_app_launcher),
    )

  val settingsTourTopics: List<SettingsTourTopic> =
    listOf(
      SettingsTourTopic("tts", R.string.mtut_tour_voice),
      SettingsTourTopic("speech", R.string.mtut_tour_reading_content),
      SettingsTourTopic("sound_and_vibration", R.string.mtut_tour_sound),
      SettingsTourTopic("navigation", R.string.mtut_tour_navigation),
      SettingsTourTopic("input_settings", R.string.mtut_tour_input),
      SettingsTourTopic("typing", R.string.mtut_tour_typing),
      SettingsTourTopic("notifications", R.string.mtut_tour_notifications),
      SettingsTourTopic("call", R.string.mtut_tour_calls),
      SettingsTourTopic("screen_info", R.string.mtut_tour_ai),
      SettingsTourTopic("tools", R.string.mtut_tour_tools),
      SettingsTourTopic("keyboard_store", R.string.mtut_tour_store),
      SettingsTourTopic("advanced", R.string.mtut_tour_advanced),
      SettingsTourTopic("updates", R.string.mtut_tour_updates),
      SettingsTourTopic("help_center", R.string.mtut_tour_help_center),
      SettingsTourTopic("account_center", R.string.mtut_tour_account_center),
    )

  fun indexOf(chapterId: String?): Int =
    if (chapterId.isNullOrBlank()) -1 else chapters.indexOfFirst { it.id == chapterId }
}
