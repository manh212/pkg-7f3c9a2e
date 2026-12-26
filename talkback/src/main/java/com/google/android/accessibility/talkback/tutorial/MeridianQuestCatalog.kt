package com.google.android.accessibility.talkback.tutorial

import com.google.android.accessibility.talkback.R

object MeridianQuestCatalog {
  val chapters: List<QuestChapter> =
    listOf(
      QuestChapter(
        id = "core_touch_safety",
        tier = TutorialTier.CORE,
        titleRes = R.string.mtut_c1_title,
        whyRes = R.string.mtut_c1_why,
        detailsRes = R.string.mtut_c1_details,
        outroRes = R.string.mtut_c1_outro,
        practice = QuestPractice.CORE_TOUCH_SAFETY,
        steps =
          listOf(
            QuestStep("touch_explore", R.string.mtut_c1_s1_prompt, R.string.mtut_c1_s1_nudge, R.string.mtut_c1_s1_done, 4),
            QuestStep("activate_target", R.string.mtut_c1_s2_prompt, R.string.mtut_c1_s2_nudge, R.string.mtut_c1_s2_done),
            QuestStep("safe_back", R.string.mtut_c1_s3_prompt, R.string.mtut_c1_s3_nudge, R.string.mtut_c1_s3_done),
            QuestStep("safe_pause_speech", R.string.mtut_c1_s4_prompt, R.string.mtut_c1_s4_nudge, R.string.mtut_c1_s4_done),
          ),
      ),
      QuestChapter(
        id = "core_up_down_unified",
        tier = TutorialTier.CORE,
        titleRes = R.string.mtut_c2_title,
        whyRes = R.string.mtut_c2_why,
        detailsRes = R.string.mtut_c2_details,
        outroRes = R.string.mtut_c2_outro,
        practice = QuestPractice.CORE_UP_DOWN_UNIFIED,
        steps =
          listOf(
            QuestStep("ctx_text", R.string.mtut_c2_s1_prompt, R.string.mtut_c2_s1_nudge, R.string.mtut_c2_s1_done),
            QuestStep("ctx_slider", R.string.mtut_c2_s2_prompt, R.string.mtut_c2_s2_nudge, R.string.mtut_c2_s2_done),
            QuestStep("ctx_card_action", R.string.mtut_c2_s3_prompt, R.string.mtut_c2_s3_nudge, R.string.mtut_c2_s3_done),
            QuestStep("ctx_smart_call", R.string.mtut_c2_s4_prompt, R.string.mtut_c2_s4_nudge, R.string.mtut_c2_s4_done),
            QuestStep("ctx_quick_tool", R.string.mtut_c2_s5_prompt, R.string.mtut_c2_s5_nudge, R.string.mtut_c2_s5_done),
          ),
      ),
      QuestChapter(
        id = "core_groups_reading",
        tier = TutorialTier.CORE,
        titleRes = R.string.mtut_c3_title,
        whyRes = R.string.mtut_c3_why,
        detailsRes = R.string.mtut_c3_details,
        outroRes = R.string.mtut_c3_outro,
        practice = QuestPractice.CORE_GROUPS_READING,
        steps =
          listOf(
            QuestStep("switch_heading_mode", R.string.mtut_c3_s1_prompt, R.string.mtut_c3_s1_nudge, R.string.mtut_c3_s1_done),
            QuestStep("jump_heading", R.string.mtut_c3_s2_prompt, R.string.mtut_c3_s2_nudge, R.string.mtut_c3_s2_done),
            QuestStep("scroll_list", R.string.mtut_c3_s3_prompt, R.string.mtut_c3_s3_nudge, R.string.mtut_c3_s3_done),
            QuestStep("read_continuous", R.string.mtut_c3_s4_prompt, R.string.mtut_c3_s4_nudge, R.string.mtut_c3_s4_done),
          ),
      ),
      QuestChapter(
        id = "core_typing_calls_notif",
        tier = TutorialTier.CORE,
        titleRes = R.string.mtut_c4_title,
        whyRes = R.string.mtut_c4_why,
        detailsRes = R.string.mtut_c4_details,
        outroRes = R.string.mtut_c4_outro,
        practice = QuestPractice.CORE_TYPING_CALLS_NOTIF,
        steps =
          listOf(
            QuestStep("type_and_send", R.string.mtut_c4_s1_prompt, R.string.mtut_c4_s1_nudge, R.string.mtut_c4_s1_done),
            QuestStep("answer_end_call", R.string.mtut_c4_s2_prompt, R.string.mtut_c4_s2_nudge, R.string.mtut_c4_s2_done),
            QuestStep("review_notif", R.string.mtut_c4_s3_prompt, R.string.mtut_c4_s3_nudge, R.string.mtut_c4_s3_done),
          ),
      ),
      QuestChapter(
        id = "core_assistant_ecosystem",
        tier = TutorialTier.CORE,
        titleRes = R.string.mtut_c5_title,
        whyRes = R.string.mtut_c5_why,
        detailsRes = R.string.mtut_c5_details,
        outroRes = R.string.mtut_c5_outro,
        practice = QuestPractice.CORE_ASSISTANT_ECOSYSTEM,
        steps =
          listOf(
            QuestStep("try_voice_gesture", R.string.mtut_c5_s1_prompt, R.string.mtut_c5_s1_nudge, R.string.mtut_c5_s1_done),
            QuestStep("try_menu_gesture", R.string.mtut_c5_s2_prompt, R.string.mtut_c5_s2_nudge, R.string.mtut_c5_s2_done),
          ),
      ),
      QuestChapter(
        id = "deep_smart_context",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_smart_title,
        whyRes = R.string.mtut_d_smart_why,
        detailsRes = R.string.mtut_d_smart_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_SMART_CONTEXT,
        steps = listOf(QuestStep("explore", R.string.mtut_d_smart_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_selector_groups",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_groups_title,
        whyRes = R.string.mtut_d_groups_why,
        detailsRes = R.string.mtut_d_groups_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_SELECTOR_GROUPS,
        steps = listOf(QuestStep("explore", R.string.mtut_d_groups_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_selector_menu",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_selector_title,
        whyRes = R.string.mtut_d_selector_why,
        detailsRes = R.string.mtut_d_selector_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_SELECTOR_MENU,
        steps = listOf(QuestStep("explore", R.string.mtut_d_selector_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_real_apps",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_apps_title,
        whyRes = R.string.mtut_d_apps_why,
        detailsRes = R.string.mtut_d_apps_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_REAL_APPS,
        steps = listOf(QuestStep("explore", R.string.mtut_d_apps_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_clipboard",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_clip_title,
        whyRes = R.string.mtut_d_clip_why,
        detailsRes = R.string.mtut_d_clip_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_CLIPBOARD,
        steps = listOf(QuestStep("explore", R.string.mtut_d_clip_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_input_profiles",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_profiles_title,
        whyRes = R.string.mtut_d_profiles_why,
        detailsRes = R.string.mtut_d_profiles_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_INPUT_PROFILES,
        steps = listOf(QuestStep("explore", R.string.mtut_d_profiles_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_voice_sound",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_voice_title,
        whyRes = R.string.mtut_d_voice_why,
        detailsRes = R.string.mtut_d_voice_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_VOICE_SOUND,
        steps = listOf(QuestStep("explore", R.string.mtut_d_voice_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_typing_input",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_typing_title,
        whyRes = R.string.mtut_d_typing_why,
        detailsRes = R.string.mtut_d_typing_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_TYPING_INPUT,
        steps = listOf(QuestStep("explore", R.string.mtut_d_typing_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_notifications",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_notif_title,
        whyRes = R.string.mtut_d_notif_why,
        detailsRes = R.string.mtut_d_notif_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_NOTIFICATIONS,
        steps = listOf(QuestStep("explore", R.string.mtut_d_notif_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_calls",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_calls_title,
        whyRes = R.string.mtut_d_calls_why,
        detailsRes = R.string.mtut_d_calls_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_CALLS,
        steps = listOf(QuestStep("explore", R.string.mtut_d_calls_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_vision_ocr",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_vision_title,
        whyRes = R.string.mtut_d_vision_why,
        detailsRes = R.string.mtut_d_vision_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_VISION_OCR,
        steps = listOf(QuestStep("explore", R.string.mtut_d_vision_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_remote_control",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_remote_title,
        whyRes = R.string.mtut_d_remote_why,
        detailsRes = R.string.mtut_d_remote_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_REMOTE_CONTROL,
        steps = listOf(QuestStep("explore", R.string.mtut_d_remote_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_backup_sync",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_backup_title,
        whyRes = R.string.mtut_d_backup_why,
        detailsRes = R.string.mtut_d_backup_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_BACKUP_SYNC,
        steps = listOf(QuestStep("explore", R.string.mtut_d_backup_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
      QuestChapter(
        id = "deep_store_apps",
        tier = TutorialTier.DEEP_DIVE,
        titleRes = R.string.mtut_d_store_title,
        whyRes = R.string.mtut_d_store_why,
        detailsRes = R.string.mtut_d_store_details,
        outroRes = R.string.mtut_d_outro,
        practice = QuestPractice.DEEP_STORE_APPS,
        steps = listOf(QuestStep("explore", R.string.mtut_d_store_prompt, R.string.mtut_d_nudge, R.string.mtut_d_done)),
      ),
    )

  val realAppCoachScripts: List<RealAppCoachScript> =
    listOf(
      RealAppCoachScript(
        id = "zalo",
        pluginId = "a11y_zalo",
        packageNames = listOf("com.zing.zalo"),
        appNameRes = R.string.mtut_app_zalo,
        enterRes = R.string.mtut_coach_zalo_enter,
        listCoachRes = R.string.mtut_coach_zalo_list,
        detailCoachRes = R.string.mtut_coach_zalo_detail,
        doneRes = R.string.mtut_coach_zalo_done,
        listMarkers = listOf("recycler_view_msglist", "maintab_message", "chip_tab", "tin nhắn", "danh bạ"),
        detailMarkers = listOf("chatlinelist", "btn_jump_down", "blc_input_emoji_tab", "nhập tin nhắn", "trả lời"),
      ),
      RealAppCoachScript(
        id = "facebook",
        pluginId = "a11y_facebook",
        packageNames = listOf("com.facebook.katana"),
        appNameRes = R.string.mtut_app_facebook,
        enterRes = R.string.mtut_coach_fb_enter,
        listCoachRes = R.string.mtut_coach_fb_list,
        detailCoachRes = R.string.mtut_coach_fb_detail,
        doneRes = R.string.mtut_coach_fb_done,
        listMarkers = listOf("tạo bài viết", "lời mời kết bạn", "bảng tin", "thêm bạn bè", "tin của"),
        detailMarkers = listOf("bình luận", "viết bình luận", "công cụ soạn bình luận", "trả lời", "reels"),
      ),
      RealAppCoachScript(
        id = "messenger",
        pluginId = "a11y_messenger",
        packageNames = listOf("com.facebook.orca"),
        appNameRes = R.string.mtut_app_messenger,
        enterRes = R.string.mtut_coach_ms_enter,
        listCoachRes = R.string.mtut_coach_ms_list,
        detailCoachRes = R.string.mtut_coach_ms_detail,
        doneRes = R.string.mtut_coach_ms_done,
        listMarkers = listOf("đoạn chat", "meta ai", "tạo ghi chú", "tạo tin", "danh bạ"),
        detailMarkers = listOf("nhắn tin", "gọi lại", "bày tỏ cảm xúc", "đặt lời nhắc", "trả lời"),
      ),
      RealAppCoachScript(
        id = "tiktok",
        pluginId = "a11y_tiktok",
        packageNames = listOf("com.ss.android.ugc.trill", "com.zhiliaoapp.musically", "com.ss.android.ugc.aweme"),
        appNameRes = R.string.mtut_app_tiktok,
        enterRes = R.string.mtut_coach_tt_enter,
        listCoachRes = R.string.mtut_coach_tt_list,
        detailCoachRes = R.string.mtut_coach_tt_detail,
        doneRes = R.string.mtut_coach_tt_done,
        listMarkers = listOf("dành cho bạn", "đang follow", "phát trực tiếp", "hộp thư", "tải lên"),
        detailMarkers = listOf("giỏ hàng sản phẩm", "thêm vào giỏ hàng", "bình luận", "chia sẻ video"),
      ),
    )

  val smartContextCoach =
    SettingsCoachProfile(
      id = "smart_context",
      introRes = R.string.mtut_sc_smart_intro,
      items =
        listOf(
          SettingItemCoach("smart_context_auto_switch", R.string.mtut_sc_smart_auto),
          SettingItemCoach("smart_context_nearest_visible_slider", R.string.mtut_sc_smart_slider),
          SettingItemCoach("smart_context_slider_step", R.string.mtut_sc_smart_step),
          SettingItemCoach("smart_context_text_rules_enabled", R.string.mtut_sc_smart_rules),
          SettingItemCoach("smart_context_max_scroll", R.string.mtut_sc_smart_scroll),
          SettingItemCoach("smart_context_speak_action", R.string.mtut_sc_smart_speak),
        ),
    )

  val selectorGroupsCoach =
    SettingsCoachProfile(
      id = "selector_groups",
      introRes = R.string.mtut_sc_groups_intro,
      items =
        listOf(
          SettingItemCoach("selector_group_create", R.string.mtut_sc_groups_create),
          SettingItemCoach("selector_custom_reading_controls", R.string.mtut_sc_groups_custom),
          SettingItemCoach("selector_group_reading", R.string.mtut_sc_groups_reading),
          SettingItemCoach("selector_group_special", R.string.mtut_sc_groups_special),
          SettingItemCoach("selector_group_web", R.string.mtut_sc_groups_web),
          SettingItemCoach("selector_group_options", R.string.mtut_sc_groups_options),
        ),
    )

  val selectorMenuCoach =
    SettingsCoachProfile(
      id = "selector_menu",
      introRes = R.string.mtut_sc_selector_intro,
      items =
        listOf(
          SettingItemCoach("auto_switch", R.string.mtut_sc_selector_auto),
          SettingItemCoach("smart_context", R.string.mtut_sc_selector_smart),
          SettingItemCoach("actions", R.string.mtut_sc_selector_actions),
          SettingItemCoach("copy_mode", R.string.mtut_sc_selector_copy),
          SettingItemCoach("repeat_translate", R.string.mtut_sc_selector_repeat),
          SettingItemCoach("clipboard_history", R.string.mtut_sc_selector_clipboard),
          SettingItemCoach("granularity_characters", R.string.mtut_sc_selector_chars),
          SettingItemCoach("granularity_words", R.string.mtut_sc_selector_words),
          SettingItemCoach("granularity_headings", R.string.mtut_sc_selector_headings),
        ),
    )

  val remoteControlCoach =
    SettingsCoachProfile(
      id = "remote_control",
      introRes = R.string.mtut_sc_remote_intro,
      items =
        listOf(
          SettingItemCoach("pref_remote_control_status", R.string.mtut_sc_remote_status),
          SettingItemCoach("pref_remote_control_connect", R.string.mtut_sc_remote_connect),
          SettingItemCoach("pref_remote_control_host", R.string.mtut_sc_remote_host),
          SettingItemCoach("pref_remote_control_host_speak", R.string.mtut_sc_remote_speak),
          SettingItemCoach("pref_remote_control_auto_same_account", R.string.mtut_sc_remote_auto),
          SettingItemCoach("pref_remote_control_confirm_important", R.string.mtut_sc_remote_confirm),
          SettingItemCoach("pref_remote_control_trusted_devices", R.string.mtut_sc_remote_trusted),
        ),
    )

  val callsCoach =
    SettingsCoachProfile(
      id = "calls",
      introRes = R.string.mtut_sc_calls_intro,
      items =
        listOf(
          SettingItemCoach("pref_call_announce", R.string.mtut_sc_calls_announce),
          SettingItemCoach("pref_call_repeats", R.string.mtut_sc_calls_repeats),
          SettingItemCoach("pref_call_duration", R.string.mtut_sc_calls_duration),
          SettingItemCoach("pref_call_auto_boost_volume", R.string.mtut_sc_calls_boost),
          SettingItemCoach("speakerphone_away_from_ear", R.string.mtut_sc_calls_speaker),
          SettingItemCoach("pref_call_limit_enabled", R.string.mtut_sc_calls_limit),
        ),
    )

  val notificationsCoach =
    SettingsCoachProfile(
      id = "notifications",
      introRes = R.string.mtut_sc_notif_intro,
      items =
        listOf(
          SettingItemCoach("speak_notifications", R.string.mtut_sc_notif_speak),
          SettingItemCoach("pref_notification_access", R.string.mtut_sc_notif_access),
          SettingItemCoach("pref_notification_reading_screen", R.string.mtut_sc_notif_reading),
          SettingItemCoach("pref_notification_when_stop_screen", R.string.mtut_sc_notif_stop),
          SettingItemCoach("pref_notification_apps_screen", R.string.mtut_sc_notif_apps),
          SettingItemCoach("pref_notification_summary_history_screen", R.string.mtut_sc_notif_history),
        ),
    )

  val autoDescCoach =
    SettingsCoachProfile(
      id = "auto_desc",
      introRes = R.string.mtut_sc_desc_intro,
      items =
        listOf(
          SettingItemCoach("ai_label_suggestion", R.string.mtut_sc_desc_label),
          SettingItemCoach("image_description", R.string.mtut_sc_desc_image),
          SettingItemCoach("icon_detection", R.string.mtut_sc_desc_icon),
          SettingItemCoach("text_recognition", R.string.mtut_sc_desc_text),
          SettingItemCoach("pref_screen_recognition_method", R.string.mtut_sc_desc_method),
        ),
    )

  val subtitleCoach =
    SettingsCoachProfile(
      id = "subtitles",
      introRes = R.string.mtut_sc_sub_intro,
      items =
        listOf(
          SettingItemCoach("pref_subtitle_engine", R.string.mtut_sc_sub_engine),
          SettingItemCoach("pref_subtitle_region", R.string.mtut_sc_sub_region),
          SettingItemCoach("pref_subtitle_interval", R.string.mtut_sc_sub_interval),
          SettingItemCoach("pref_subtitle_speech", R.string.mtut_sc_sub_speech),
          SettingItemCoach("pref_subtitle_duck", R.string.mtut_sc_sub_duck),
        ),
    )

  val backupCoach =
    SettingsCoachProfile(
      id = "backup",
      introRes = R.string.mtut_sc_backup_intro,
      items =
        listOf(
          SettingItemCoach("backup_restore_all", R.string.mtut_sc_backup_all),
          SettingItemCoach("backup_items_screen", R.string.mtut_sc_backup_items),
          SettingItemCoach("data_sync_screen", R.string.mtut_sc_backup_sync),
          SettingItemCoach("reset_app_screen", R.string.mtut_sc_backup_reset),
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
