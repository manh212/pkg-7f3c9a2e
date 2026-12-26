package com.google.android.accessibility.talkback.tutorial

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.KeyboardModule
import com.google.android.accessibility.talkback.appstore.KeyboardStoreFragment
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.backup.SettingsProfilesFragment
import com.google.android.accessibility.talkback.calls.CallSettingsFragment
import com.google.android.accessibility.talkback.clipboard.ClipboardHistoryFragment
import com.google.android.accessibility.talkback.commands.AppGesturesFragment
import com.google.android.accessibility.talkback.commands.GestureProfilesFragment
import com.google.android.accessibility.talkback.dictation.DictationFragment
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.notifications.InitialSetupFragment
import com.google.android.accessibility.talkback.notifications.NotificationsFragment
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.preference.base.AutomaticDescriptionsFragment
import com.google.android.accessibility.talkback.preference.base.BackupResetFragment
import com.google.android.accessibility.talkback.preference.base.DataSyncFragment
import com.google.android.accessibility.talkback.preference.base.SelectorGroupsFragment
import com.google.android.accessibility.talkback.preference.base.SelectorMenuFragment
import com.google.android.accessibility.talkback.preference.base.SmartContextGestureSettingsFragment
import com.google.android.accessibility.talkback.preference.base.SoundAndVibrationFragment
import com.google.android.accessibility.talkback.preference.base.TextToSpeechSettingsFragment
import com.google.android.accessibility.talkback.preference.base.TypingGroupFragment
import com.google.android.accessibility.talkback.remotecontrol.RemoteControlFragment
import com.google.android.accessibility.talkback.selector.SelectorController
import com.google.android.accessibility.talkback.subtitles.SubtitleSettingsFragment
import com.google.android.accessibility.talkback.translation.TranslationFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.preference.PreferencesActivity
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText

class MeridianTutorialActivity : AppCompatActivity() {
  private val handler = Handler(Looper.getMainLooper())
  private lateinit var mapping: GestureShortcutMapping
  private lateinit var soundPlayer: TutorialSoundPlayer
  private lateinit var scrollView: ScrollView
  private lateinit var content: LinearLayout
  private lateinit var titleView: TextView
  private lateinit var progressView: TextView
  private lateinit var whyView: TextView
  private lateinit var stepView: TextView
  private lateinit var detailsView: TextView
  private lateinit var detailsToggle: Button
  private lateinit var practiceContainer: LinearLayout
  private lateinit var prevButton: Button
  private lateinit var nextButton: Button

  private var chapterIndex = 0
  private var stepIndex = 0
  private val stepHits = LinkedHashSet<String>()
  private var chapterDone = false
  private var detailsExpanded = false
  private var lastMoveGestureAt = 0L
  private var lastFocusedCtx = ""
  private var returningFromSettings = false
  private var returningFromLiveApp = false
  private var inMapView = false
  private var inHandbookView = false

  private val nudgeRunnable = Runnable {
    if (inMapView || inHandbookView || chapterDone) return@Runnable
    if (TutorialVoice.isSpeaking()) {
      scheduleNudge()
      return@Runnable
    }
    val step = currentStep() ?: return@Runnable
    soundPlayer.playNudge()
    TutorialVoice.speak(this, resolve(step.nudgeRes), interrupt = false)
  }

  private val hooks =
    object : TutorialHooks.Listener {
      override fun onGesture(gestureId: Int, action: String): Boolean = handleCommand(action)

      override fun onKeys(keys: String?, command: String): Boolean = handleCommand(command)

      override fun onSystemKeys(keyCode: Int): Boolean = false

      override fun onBrowseMode(enabled: Boolean) {}

      override fun onContinuousReading(active: Boolean) {
        if (!active) return
        resetNudge()
        val ch = currentChapter()
        val st = currentStep() ?: return
        if (ch.practice == QuestPractice.CORE_GROUPS_READING && st.id == "read_continuous") {
          recordHit("read_continuous")
        }
      }

      override fun takesAllGestures(): Boolean = false
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    activeInstance = true
    mapping = GestureShortcutMapping(this)
    soundPlayer = TutorialSoundPlayer(this)
    TutorialVoice.warmUp(this)

    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val pad = dp(16)
    scrollView =
      ScrollView(this).apply {
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    content =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad, pad, pad)
      }
    titleView =
      TextView(this).apply {
        textSize = 22f
        ViewCompat.setAccessibilityHeading(this, true)
      }
    progressView = TextView(this).apply { textSize = 14f }
    whyView =
      TextView(this).apply {
        textSize = 15f
        setPadding(0, dp(8), 0, dp(6))
      }
    stepView =
      TextView(this).apply {
        textSize = 16f
        setPadding(0, dp(6), 0, dp(8))
      }
    detailsToggle =
      button(R.string.mtut_btn_details) {
        detailsExpanded = !detailsExpanded
        detailsView.visibility = if (detailsExpanded) View.VISIBLE else View.GONE
        detailsToggle.setText(
          if (detailsExpanded) R.string.mtut_btn_hide_details else R.string.mtut_btn_details
        )
        if (detailsExpanded) {
          TutorialVoice.speak(this, detailsView.text.toString(), interrupt = true)
        }
      }
    detailsView =
      TextView(this).apply {
        textSize = 14f
        visibility = View.GONE
        setPadding(dp(8), dp(4), dp(8), dp(8))
      }
    practiceContainer =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(8), 0, dp(12))
      }
    content.addView(titleView)
    content.addView(progressView)
    content.addView(whyView)
    content.addView(stepView)
    content.addView(detailsToggle)
    content.addView(detailsView)
    content.addView(practiceContainer)
    scrollView.addView(content)

    prevButton = button(R.string.mtut_btn_prev) { openChapter(chapterIndex - 1) }
    nextButton = button(R.string.mtut_btn_next) { goNextChapter() }
    val bottomBar =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(6), dp(6), dp(6), dp(6))
        addView(prevButton, weight())
        addView(button(R.string.mtut_btn_repeat) { repeatPrompt() }, weight())
        addView(button(R.string.mtut_btn_hint) { speakHint() }, weight())
        addView(button(R.string.mtut_btn_map) { showChapterMap() }, weight())
        addView(nextButton, weight())
      }
    root.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    root.addView(bottomBar)
    ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
      val bars =
        insets.getInsets(
          WindowInsetsCompat.Type.systemBars() or
            WindowInsetsCompat.Type.displayCutout() or
            WindowInsetsCompat.Type.ime()
        )
      v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
      WindowInsetsCompat.CONSUMED
    }
    setContentView(root)

    onBackPressedDispatcher.addCallback(
      this,
      object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
          if (inMapView || inHandbookView) {
            openChapter(chapterIndex)
            return
          }
          confirmExit()
        }
      },
    )

    val requestedId = intent.getStringExtra(EXTRA_CHAPTER_ID)
    val startIdx = MeridianQuestCatalog.indexOf(requestedId)
    soundPlayer.playIntro()
    when {
      startIdx >= 0 -> openChapter(startIdx)
      intent.getBooleanExtra(EXTRA_OPEN_MAP, false) -> showChapterMap()
      else -> openChapter(0)
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    val requestedId = intent.getStringExtra(EXTRA_CHAPTER_ID)
    val idx = MeridianQuestCatalog.indexOf(requestedId)
    when {
      idx >= 0 -> openChapter(idx)
      intent.getBooleanExtra(EXTRA_OPEN_MAP, false) -> showChapterMap()
    }
  }

  override fun onResume() {
    super.onResume()
    activeInstance = true
    TutorialHooks.listener = hooks
    if (returningFromLiveApp) {
      returningFromLiveApp = false
      LiveAppCoach.stop(this)
      TutorialVoice.speakAfterFocus(this, getString(R.string.mtut_returned_from_app), delayMs = 600L)
    }
    if (returningFromSettings) {
      returningFromSettings = false
      SettingsTourController.stopTour(this)
      TutorialVoice.speakAfterFocus(
        this,
        getString(R.string.mtut_returned_from_settings),
        delayMs = 600L,
      )
    }
    if (!inMapView && !inHandbookView) {
      scheduleNudge()
    }
  }

  override fun onPause() {
    super.onPause()
    handler.removeCallbacks(nudgeRunnable)
    if (TutorialHooks.listener === hooks) TutorialHooks.listener = null
  }

  override fun onStop() {
    super.onStop()
    if (!returningFromSettings && !returningFromLiveApp) {
      TutorialVoice.stop(this)
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    activeInstance = false
    handler.removeCallbacksAndMessages(null)
    mapping.onUnbind()
    if (!returningFromLiveApp) {
      LiveAppCoach.stop(this)
    }
    SettingsTourController.stopTour(this)
    TutorialVoice.stop(this)
    soundPlayer.release()
    TalkBackService.getInstance()?.onTutorialClosed()
  }

  private fun currentChapter(): QuestChapter = MeridianQuestCatalog.chapters[chapterIndex]

  private fun currentStep(): QuestStep? =
    if (chapterDone) null else currentChapter().steps.getOrNull(stepIndex)

  private fun resolve(resId: Int): String =
    TutorialGestureFormatter.replacePlaceholders(this, getString(resId), mapping)

  private fun openChapter(index: Int) {
    chapterIndex = index.coerceIn(0, MeridianQuestCatalog.chapters.lastIndex)
    stepIndex = 0
    stepHits.clear()
    chapterDone = false
    detailsExpanded = false
    inMapView = false
    inHandbookView = false
    scrollView.scrollTo(0, 0)
    val chapter = currentChapter()
    titleView.text = getString(chapter.titleRes)
    progressView.text =
      getString(
        R.string.mtut_progress_format,
        chapterIndex + 1,
        MeridianQuestCatalog.chapters.size,
        getString(chapter.tier.titleRes),
      )
    whyView.visibility = View.VISIBLE
    whyView.text = resolve(chapter.whyRes)
    detailsToggle.visibility = View.VISIBLE
    detailsToggle.setText(R.string.mtut_btn_details)
    detailsView.visibility = View.GONE
    detailsView.text = resolve(chapter.detailsRes)
    stepView.visibility = View.VISIBLE
    val firstStep = currentStep()
    val stepText = if (firstStep != null) resolve(firstStep.promptRes) else ""
    stepView.text = stepText
    prevButton.isEnabled = chapterIndex > 0
    nextButton.setText(
      if (chapterIndex >= MeridianQuestCatalog.chapters.lastIndex) {
        R.string.mtut_btn_finish
      } else {
        R.string.mtut_btn_next
      }
    )
    renderPractice(chapter)
    val spoken = listOf(whyView.text.toString(), stepText).filter { it.isNotBlank() }.joinToString(" ")
    TutorialVoice.speakAfterFocus(this, spoken, delayMs = 700L)
    prefetchChapter(chapter)
    scheduleNudge()
    titleView.post {
      titleView.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }
  }

  private fun prefetchChapter(chapter: QuestChapter) {
    val lines = ArrayList<String>()
    lines.add(resolve(chapter.whyRes))
    lines.add(resolve(chapter.detailsRes))
    for (s in chapter.steps) {
      lines.add(resolve(s.promptRes))
      lines.add(resolve(s.nudgeRes))
      lines.add(resolve(s.successRes))
    }
    lines.add(resolve(chapter.outroRes))
    TutorialVoice.prefetch(this, lines)
  }

  private fun handleCommand(action: String): Boolean {
    resetNudge()
    val nextAction = getString(R.string.shortcut_value_next)
    val prevAction = getString(R.string.shortcut_value_previous)
    if (action == nextAction || action == prevAction) {
      lastMoveGestureAt = SystemClock.uptimeMillis()
      return false
    }
    val ch = currentChapter()
    val st = currentStep() ?: return false
    val backAction = getString(R.string.shortcut_value_back)
    val pauseSpeech = getString(R.string.shortcut_value_pause_or_resume_feedback)
    val voiceAction = getString(R.string.shortcut_value_voice_commands)
    val menuAction = getString(R.string.shortcut_value_talkback_breakout)
    val actNext = getString(R.string.shortcut_value_selected_setting_next_action)
    val actPrev = getString(R.string.shortcut_value_selected_setting_previous_action)
    val selNext = getString(R.string.shortcut_value_select_next_setting)
    val selPrev = getString(R.string.shortcut_value_select_previous_setting)
    val grpNext = getString(R.string.shortcut_value_select_next_group)
    val grpPrev = getString(R.string.shortcut_value_select_previous_group)

    if (ch.practice == QuestPractice.CORE_TOUCH_SAFETY) {
      if (st.id == "safe_back" && action == backAction) {
        handler.post { recordHit("safe_back") }
        return true
      }
      if (st.id == "safe_pause_speech" && action == pauseSpeech) {
        handler.post { recordHit("safe_pause_speech") }
        return true
      }
    }
    if (ch.practice == QuestPractice.CORE_UP_DOWN_UNIFIED) {
      val isVerticalAct = action == actNext || action == actPrev
      val isSelectorSwitch = action == selNext || action == selPrev || action == grpNext || action == grpPrev
      if (st.id == "ctx_text" && lastFocusedCtx == "ctx_text" && (isVerticalAct || isSelectorSwitch)) {
        handler.post { recordHit("ctx_text") }
      } else if (st.id == "ctx_quick_tool" && (isVerticalAct || isSelectorSwitch)) {
        handler.post { recordHit("ctx_quick_tool") }
      }
    }
    if (ch.practice == QuestPractice.CORE_GROUPS_READING) {
      if (st.id == "switch_heading_mode" && (isSelectorSwitch(action))) {
        handler.postDelayed(
          {
            if (SelectorController.getCurrentSetting(this) == SelectorController.Setting.GRANULARITY_HEADINGS) {
              recordHit("switch_heading_mode")
            }
          },
          150L,
        )
      }
      if (st.id == "jump_heading" && action == actNext &&
        SelectorController.getCurrentSetting(this) == SelectorController.Setting.GRANULARITY_HEADINGS
      ) {
        handler.post { recordHit("jump_heading") }
      }
    }
    if (ch.practice == QuestPractice.CORE_ASSISTANT_ECOSYSTEM) {
      if (st.id == "try_voice_gesture" && action == voiceAction) {
        handler.post { recordHit("try_voice_gesture") }
        return true
      }
      if (st.id == "try_menu_gesture" && action == menuAction) {
        handler.post { recordHit("try_menu_gesture") }
        return true
      }
    }
    return false
  }

  private fun isSelectorSwitch(action: String): Boolean =
    action == getString(R.string.shortcut_value_select_next_setting) ||
      action == getString(R.string.shortcut_value_select_previous_setting) ||
      action == getString(R.string.shortcut_value_select_next_group) ||
      action == getString(R.string.shortcut_value_select_previous_group)

  private fun recordHit(key: String) {
    val ch = currentChapter()
    val st = currentStep() ?: return
    resetNudge()
    if (key in stepHits) return
    stepHits.add(key)
    if (stepHits.size < st.requiredCount) {
      soundPlayer.playProgress(stepHits.size)
      TutorialVoice.speak(
        this,
        getString(R.string.mtut_step_progress, stepHits.size, st.requiredCount),
        interrupt = true,
      )
      return
    }
    stepHits.clear()
    soundPlayer.playStepDone()
    val doneMsg = resolve(st.successRes)
    if (stepIndex + 1 < ch.steps.size) {
      stepIndex++
      val nextText = resolve(ch.steps[stepIndex].promptRes)
      stepView.text = nextText
      TutorialVoice.speak(this, "$doneMsg $nextText", interrupt = true)
      scheduleNudge()
    } else {
      chapterDone = true
      markChapterDone(ch.id)
      val outro = resolve(ch.outroRes)
      stepView.text = "$doneMsg\n$outro"
      TutorialVoice.speak(this, "$doneMsg $outro", interrupt = true)
    }
  }

  private fun goNextChapter() {
    if (chapterIndex >= MeridianQuestCatalog.chapters.lastIndex) {
      exitTutorial()
    } else {
      openChapter(chapterIndex + 1)
    }
  }

  private fun repeatPrompt() {
    resetNudge()
    if (inMapView || inHandbookView) {
      TutorialVoice.speak(this, titleView.text.toString(), interrupt = true)
      return
    }
    val ch = currentChapter()
    val st = currentStep()
    val text =
      if (st != null) {
        "${resolve(ch.whyRes)} ${resolve(st.promptRes)}"
      } else {
        resolve(ch.outroRes)
      }
    TutorialVoice.speak(this, text, interrupt = true)
    scheduleNudge()
  }

  private fun speakHint() {
    resetNudge()
    val st = currentStep()
    val text = if (st != null) resolve(st.nudgeRes) else resolve(currentChapter().outroRes)
    TutorialVoice.speak(this, text, interrupt = true)
    scheduleNudge()
  }

  private fun confirmExit() {
    AlertDialog.Builder(this)
      .setTitle(R.string.mtut_exit_confirm_title)
      .setMessage(R.string.mtut_exit_confirm_body)
      .setNegativeButton(R.string.mtut_btn_stay, null)
      .setPositiveButton(R.string.mtut_btn_exit) { _, _ -> exitTutorial() }
      .show()
  }

  private fun exitTutorial() {
    handler.removeCallbacksAndMessages(null)
    LiveAppCoach.stop(this)
    SettingsTourController.stopTour(this)
    TutorialVoice.stop(this)
    soundPlayer.playExitSoft()
    markFinished()
    finish()
  }

  private fun renderPractice(chapter: QuestChapter) {
    practiceContainer.removeAllViews()
    when (chapter.practice) {
      QuestPractice.CORE_TOUCH_SAFETY -> renderCoreTouchSafety()
      QuestPractice.CORE_UP_DOWN_UNIFIED -> renderCoreUpDownUnified()
      QuestPractice.CORE_GROUPS_READING -> renderCoreGroupsReading()
      QuestPractice.CORE_TYPING_CALLS_NOTIF -> renderCoreTypingCallsNotif()
      QuestPractice.CORE_ASSISTANT_ECOSYSTEM -> renderCoreAssistantEcosystem()
      QuestPractice.DEEP_SMART_CONTEXT ->
        renderDeepSettings(
          chapter.id,
          R.string.mtut_open_smart_context,
          SmartContextGestureSettingsFragment::class.java.name,
          MeridianQuestCatalog.smartContextCoach,
        )
      QuestPractice.DEEP_SELECTOR_GROUPS ->
        renderDeepSettings(
          chapter.id,
          R.string.mtut_open_selector_groups,
          SelectorGroupsFragment::class.java.name,
          MeridianQuestCatalog.selectorGroupsCoach,
        )
      QuestPractice.DEEP_SELECTOR_MENU ->
        renderDeepSettings(
          chapter.id,
          R.string.mtut_open_selector_menu,
          SelectorMenuFragment::class.java.name,
          MeridianQuestCatalog.selectorMenuCoach,
        )
      QuestPractice.DEEP_CLIPBOARD ->
        renderDeepSimpleFragment(
          chapter.id,
          R.string.mtut_open_clipboard,
          ClipboardHistoryFragment::class.java.name,
          R.string.mtut_coach_clipboard,
        )
      QuestPractice.DEEP_INPUT_PROFILES -> renderDeepInputProfiles(chapter.id)
      QuestPractice.DEEP_VOICE_SOUND -> renderDeepVoiceSound(chapter.id)
      QuestPractice.DEEP_TYPING_INPUT -> renderDeepTyping(chapter.id)
      QuestPractice.DEEP_NOTIFICATIONS -> renderDeepNotifications(chapter.id)
      QuestPractice.DEEP_CALLS ->
        renderDeepSettings(
          chapter.id,
          R.string.mtut_open_calls,
          CallSettingsFragment::class.java.name,
          MeridianQuestCatalog.callsCoach,
        )
      QuestPractice.DEEP_VISION_OCR -> renderDeepVision(chapter.id)
      QuestPractice.DEEP_REAL_APPS -> renderDeepRealApps(chapter.id)
      QuestPractice.DEEP_REMOTE_CONTROL ->
        renderDeepSettings(
          chapter.id,
          R.string.mtut_open_remote,
          RemoteControlFragment::class.java.name,
          MeridianQuestCatalog.remoteControlCoach,
        )
      QuestPractice.DEEP_BACKUP_SYNC -> renderDeepBackupSync(chapter.id)
      QuestPractice.DEEP_STORE_APPS -> renderDeepStoreApps(chapter.id)
    }
  }

  private fun renderCoreTouchSafety() {
    val items =
      listOf(
        "clock" to R.string.mtut_item_clock,
        "coffee" to R.string.mtut_item_coffee,
        "keys" to R.string.mtut_item_keys,
        "phone" to R.string.mtut_item_phone,
      )
    for ((id, labelRes) in items) {
      val btn =
        button(labelRes) {
          if (currentStep()?.id == "activate_target" && id == "phone") {
            recordHit("activate_target")
          }
        }
      btn.accessibilityDelegate =
        object : View.AccessibilityDelegate() {
          override fun sendAccessibilityEvent(host: View, eventType: Int) {
            super.sendAccessibilityEvent(host, eventType)
            if (eventType == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
              resetNudge()
              val bySwipe = SystemClock.uptimeMillis() - lastMoveGestureAt < 1200L
              if (currentStep()?.id == "touch_explore" && !bySwipe) {
                recordHit(id)
              }
            }
          }
        }
      practiceContainer.addView(btn)
    }
    practiceContainer.addView(
      button(R.string.mtut_btn_confirm_back_done) {
        if (currentStep()?.id == "safe_back") recordHit("safe_back")
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_btn_confirm_pause_done) {
        if (currentStep()?.id == "safe_pause_speech") recordHit("safe_pause_speech")
      }
    )
  }

  private fun renderCoreUpDownUnified() {
    addContextCard(
      tag = "ctx_text",
      headingRes = R.string.mtut_ctx1_title,
      bodyRes = R.string.mtut_ctx1_body,
    )
    val textDemo =
      TextView(this).apply {
        text = getString(R.string.mtut_ctx1_sample)
        textSize = 15f
        isFocusable = true
        setPadding(dp(12), dp(10), dp(12), dp(10))
        accessibilityDelegate = focusWatcher("ctx_text")
      }
    practiceContainer.addView(textDemo)
    practiceContainer.addView(
      button(R.string.mtut_ctx1_done_btn) {
        if (currentStep()?.id == "ctx_text") recordHit("ctx_text")
      }
    )

    addContextCard(
      tag = "ctx_slider",
      headingRes = R.string.mtut_ctx2_title,
      bodyRes = R.string.mtut_ctx2_body,
    )
    val slider =
      SeekBar(this).apply {
        max = 100
        progress = 50
        contentDescription = getString(R.string.mtut_ctx2_slider_label)
        setOnSeekBarChangeListener(
          object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
              if (fromUser && currentStep()?.id == "ctx_slider") {
                recordHit("ctx_slider")
              }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
          }
        )
      }
    practiceContainer.addView(slider)

    addContextCard(
      tag = "ctx_card_action",
      headingRes = R.string.mtut_ctx3_title,
      bodyRes = R.string.mtut_ctx3_body,
    )
    val msgCard =
      TextView(this).apply {
        text = getString(R.string.mtut_ctx3_sample)
        textSize = 15f
        isFocusable = true
        isClickable = false
        setPadding(dp(12), dp(12), dp(12), dp(12))
      }
    ViewCompat.addAccessibilityAction(msgCard, getString(R.string.mtut_action_reply)) { _, _ ->
      if (currentStep()?.id == "ctx_card_action") recordHit("ctx_card_action")
      true
    }
    ViewCompat.addAccessibilityAction(msgCard, getString(R.string.mtut_action_pin)) { _, _ ->
      if (currentStep()?.id == "ctx_card_action") recordHit("ctx_card_action")
      true
    }
    ViewCompat.addAccessibilityAction(msgCard, getString(R.string.mtut_action_copy)) { _, _ ->
      if (currentStep()?.id == "ctx_card_action") recordHit("ctx_card_action")
      true
    }
    practiceContainer.addView(msgCard)

    addContextCard(
      tag = "ctx_smart_call",
      headingRes = R.string.mtut_ctx4_title,
      bodyRes = R.string.mtut_ctx4_body,
    )
    val callCard =
      TextView(this).apply {
        text = getString(R.string.mtut_ctx4_sample)
        textSize = 15f
        isFocusable = true
        isClickable = false
        setPadding(dp(12), dp(12), dp(12), dp(12))
      }
    ViewCompat.addAccessibilityAction(callCard, getString(R.string.mtut_action_answer)) { _, _ ->
      if (currentStep()?.id == "ctx_smart_call") recordHit("ctx_smart_call")
      true
    }
    ViewCompat.addAccessibilityAction(callCard, getString(R.string.mtut_action_decline)) { _, _ ->
      if (currentStep()?.id == "ctx_smart_call") recordHit("ctx_smart_call")
      true
    }
    practiceContainer.addView(callCard)

    addContextCard(
      tag = "ctx_quick_tool",
      headingRes = R.string.mtut_ctx5_title,
      bodyRes = R.string.mtut_ctx5_body,
    )
    practiceContainer.addView(
      button(R.string.mtut_ctx5_done_btn) {
        if (currentStep()?.id == "ctx_quick_tool") recordHit("ctx_quick_tool")
      }
    )
  }

  private fun addContextCard(tag: String, headingRes: Int, bodyRes: Int) {
    val head =
      TextView(this).apply {
        text = getString(headingRes)
        textSize = 16f
        setPadding(0, dp(10), 0, dp(2))
        ViewCompat.setAccessibilityHeading(this, true)
        accessibilityDelegate = focusWatcher(tag)
      }
    val body =
      TextView(this).apply {
        text = resolve(bodyRes)
        textSize = 14f
        setPadding(0, 0, 0, dp(4))
      }
    practiceContainer.addView(head)
    practiceContainer.addView(body)
  }

  private fun focusWatcher(tag: String): View.AccessibilityDelegate =
    object : View.AccessibilityDelegate() {
      override fun sendAccessibilityEvent(host: View, eventType: Int) {
        super.sendAccessibilityEvent(host, eventType)
        if (eventType == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
          lastFocusedCtx = tag
          resetNudge()
        }
      }
    }

  private fun renderCoreGroupsReading() {
    val heading1 =
      TextView(this).apply {
        text = getString(R.string.mtut_c3_h1)
        textSize = 17f
        ViewCompat.setAccessibilityHeading(this, true)
      }
    val para1 = TextView(this).apply { text = getString(R.string.mtut_c3_p1); textSize = 15f }
    val heading2 =
      TextView(this).apply {
        text = getString(R.string.mtut_c3_h2)
        textSize = 17f
        ViewCompat.setAccessibilityHeading(this, true)
        accessibilityDelegate =
          object : View.AccessibilityDelegate() {
            override fun sendAccessibilityEvent(host: View, eventType: Int) {
              super.sendAccessibilityEvent(host, eventType)
              if (eventType == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
                resetNudge()
                if (currentStep()?.id == "jump_heading" &&
                  SelectorController.getCurrentSetting(this@MeridianTutorialActivity) ==
                  SelectorController.Setting.GRANULARITY_HEADINGS
                ) {
                  recordHit("jump_heading")
                }
              }
            }
          }
      }
    val para2 = TextView(this).apply { text = getString(R.string.mtut_c3_p2); textSize = 15f }
    practiceContainer.addView(heading1)
    practiceContainer.addView(para1)
    practiceContainer.addView(heading2)
    practiceContainer.addView(para2)

    val listLabel =
      TextView(this).apply {
        text = getString(R.string.mtut_c3_list_label)
        textSize = 15f
        setPadding(0, dp(10), 0, dp(4))
      }
    practiceContainer.addView(listLabel)
    val rows = (1..12).map { getString(R.string.mtut_c3_list_item, it) }
    val recycler =
      RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(this@MeridianTutorialActivity)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(180))
        adapter = SimpleTextAdapter(rows)
        addOnScrollListener(
          object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
              if (dy != 0 && currentStep()?.id == "scroll_list") {
                recordHit("scroll_list")
              }
            }
          }
        )
      }
    practiceContainer.addView(recycler)
  }

  private fun renderCoreTypingCallsNotif() {
    val edit =
      KeyboardSafeEditText(this).apply {
        hint = getString(R.string.mtut_c4_input_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        isSingleLine = true
      }
    practiceContainer.addView(edit)
    practiceContainer.addView(
      button(R.string.mtut_c4_send_btn) {
        val text = edit.text?.toString()?.trim().orEmpty()
        if (text.length < 2) {
          TutorialVoice.speak(this, getString(R.string.mtut_c4_need_more_text), interrupt = true)
          return@button
        }
        if (currentStep()?.id == "type_and_send") recordHit("type_and_send")
      }
    )
    var callAnswered = false
    val callBtn = button(R.string.mtut_c4_answer_btn) {}
    callBtn.setOnClickListener {
      if (!callAnswered) {
        callAnswered = true
        callBtn.setText(R.string.mtut_c4_end_call_btn)
        TutorialVoice.speak(this, getString(R.string.mtut_c4_call_active_spoken), interrupt = true)
      } else {
        if (currentStep()?.id == "answer_end_call") recordHit("answer_end_call")
      }
    }
    practiceContainer.addView(callBtn)
    practiceContainer.addView(
      button(R.string.mtut_c4_notif_btn) {
        TutorialVoice.speak(this, getString(R.string.mtut_c4_notif_sample), interrupt = true)
        if (currentStep()?.id == "review_notif") recordHit("review_notif")
      }
    )
  }

  private fun renderCoreAssistantEcosystem() {
    practiceContainer.addView(
      button(R.string.mtut_c5_open_setup) {
        openSettingsScreen(InitialSetupFragment::class.java.name, R.string.mtut_coach_setup)
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_btn_free_practice) {
        startActivity(TutorialActivity.intent(this, TutorialLessons.PRACTICE_LESSON))
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_btn_handbook) { showGestureHandbook() }
    )
    practiceContainer.addView(
      button(R.string.mtut_btn_confirm_step) {
        val st = currentStep() ?: return@button
        recordHit(st.id)
      }
    )
  }

  private fun renderDeepSettings(
    chapterId: String,
    btnRes: Int,
    fragmentClass: String,
    profile: SettingsCoachProfile,
  ) {
    practiceContainer.addView(
      button(btnRes) {
        returningFromSettings = true
        SettingsTourController.startFeatureCoach(this, profile)
        startActivity(
          Intent(this, TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
            .putExtra(PreferencesActivity.FRAGMENT_NAME, fragmentClass)
        )
      }
    )
    addMarkTopicDoneButton(chapterId)
  }

  private fun renderDeepSimpleFragment(
    chapterId: String,
    btnRes: Int,
    fragmentClass: String,
    coachRes: Int,
  ) {
    practiceContainer.addView(
      button(btnRes) { openSettingsScreen(fragmentClass, coachRes) }
    )
    addMarkTopicDoneButton(chapterId)
  }

  private fun renderDeepInputProfiles(chapterId: String) {
    practiceContainer.addView(
      button(R.string.mtut_open_gesture_profiles) {
        openSettingsScreen(GestureProfilesFragment::class.java.name, R.string.mtut_coach_profiles)
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_app_gestures) {
        openSettingsScreen(AppGesturesFragment::class.java.name, R.string.mtut_coach_app_gestures)
      }
    )
    addMarkTopicDoneButton(chapterId)
  }

  private fun renderDeepVoiceSound(chapterId: String) {
    practiceContainer.addView(
      button(R.string.mtut_open_tts) {
        openSettingsScreen(TextToSpeechSettingsFragment::class.java.name, R.string.mtut_coach_tts)
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_sound) {
        openSettingsScreen(SoundAndVibrationFragment::class.java.name, R.string.mtut_coach_sound)
      }
    )
    addMarkTopicDoneButton(chapterId)
  }

  private fun renderDeepTyping(chapterId: String) {
    val viOk = KeyboardModule.VIETNAMESE.isInstalled(this)
    val brOk = KeyboardModule.BRAILLE.isInstalled(this)
    val dicOk = PluginManager.isInstalled(this, "offline_dictation")
    val status =
      TextView(this).apply {
        text =
          getString(
            R.string.mtut_typing_status,
            statusLabel(viOk),
            statusLabel(brOk),
            statusLabel(dicOk),
          )
        textSize = 14f
      }
    practiceContainer.addView(status)
    practiceContainer.addView(
      button(R.string.mtut_open_dictation) {
        openSettingsScreen(DictationFragment::class.java.name, R.string.mtut_coach_dictation)
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_typing) {
        openSettingsScreen(TypingGroupFragment::class.java.name, R.string.mtut_coach_typing)
      }
    )
    if (!viOk || !brOk || !dicOk) {
      practiceContainer.addView(
        button(R.string.mtut_open_store) {
          openSettingsScreen(KeyboardStoreFragment::class.java.name, R.string.mtut_coach_store)
        }
      )
    }
    addMarkTopicDoneButton(chapterId)
  }

  private fun renderDeepNotifications(chapterId: String) {
    val enabled =
      NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
    practiceContainer.addView(
      TextView(this).apply {
        text = getString(if (enabled) R.string.mtut_notif_perm_ok else R.string.mtut_notif_perm_missing)
        textSize = 14f
      }
    )
    if (!enabled) {
      practiceContainer.addView(
        button(R.string.mtut_open_notif_perm) {
          returningFromSettings = true
          SettingsTourController.startGuidedCoach(this, getString(R.string.mtut_coach_notif_perm))
          runCatching {
            startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
          }
        }
      )
    }
    practiceContainer.addView(
      button(R.string.mtut_open_notifications) {
        returningFromSettings = true
        SettingsTourController.startFeatureCoach(this, MeridianQuestCatalog.notificationsCoach)
        startActivity(
          Intent(this, TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
            .putExtra(PreferencesActivity.FRAGMENT_NAME, NotificationsFragment::class.java.name)
        )
      }
    )
    addMarkTopicDoneButton(chapterId)
  }

  private fun renderDeepVision(chapterId: String) {
    val installed = MeridianQuestCatalog.visionFeatureModules.count { PluginManager.isInstalled(this, it.pluginId) }
    practiceContainer.addView(
      TextView(this).apply {
        text =
          getString(
            R.string.mtut_vision_status,
            installed,
            MeridianQuestCatalog.visionFeatureModules.size,
          )
        textSize = 14f
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_auto_desc) {
        returningFromSettings = true
        SettingsTourController.startFeatureCoach(this, MeridianQuestCatalog.autoDescCoach)
        startActivity(
          Intent(this, TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
            .putExtra(PreferencesActivity.FRAGMENT_NAME, AutomaticDescriptionsFragment::class.java.name)
        )
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_subtitles) {
        returningFromSettings = true
        SettingsTourController.startFeatureCoach(this, MeridianQuestCatalog.subtitleCoach)
        startActivity(
          Intent(this, TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
            .putExtra(PreferencesActivity.FRAGMENT_NAME, SubtitleSettingsFragment::class.java.name)
        )
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_translation) {
        openSettingsScreen(TranslationFragment::class.java.name, R.string.mtut_coach_translation)
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_store) {
        openSettingsScreen(KeyboardStoreFragment::class.java.name, R.string.mtut_coach_store)
      }
    )
    addMarkTopicDoneButton(chapterId)
  }

  private fun renderDeepRealApps(chapterId: String) {
    for (script in MeridianQuestCatalog.realAppCoachScripts) {
      val launchPkg = script.packageNames.firstOrNull { packageManager.getLaunchIntentForPackage(it) != null }
      val pluginInstalled = PluginManager.isInstalled(this, script.pluginId)
      val appName = getString(script.appNameRes)
      val status =
        when {
          launchPkg == null -> getString(R.string.mtut_app_not_installed, appName)
          !pluginInstalled -> getString(R.string.mtut_app_pack_missing, appName)
          else -> getString(R.string.mtut_app_ready, appName)
        }
      practiceContainer.addView(TextView(this).apply { text = status; textSize = 14f })
      if (launchPkg != null && pluginInstalled) {
        practiceContainer.addView(
          button(getString(R.string.mtut_btn_practice_in_app, appName)) {
            val launchIntent = packageManager.getLaunchIntentForPackage(launchPkg) ?: return@button
            returningFromLiveApp = true
            LiveAppCoach.start(this, script, chapterId)
            runCatching { startActivity(launchIntent) }
          }
        )
      } else if (launchPkg != null) {
        practiceContainer.addView(
          button(getString(R.string.mtut_btn_install_pack, appName)) {
            openSettingsScreen(KeyboardStoreFragment::class.java.name, R.string.mtut_coach_store)
          }
        )
      }
    }
    addMarkTopicDoneButton(chapterId)
  }

  private fun renderDeepBackupSync(chapterId: String) {
    practiceContainer.addView(
      button(R.string.mtut_open_backup) {
        returningFromSettings = true
        SettingsTourController.startFeatureCoach(this, MeridianQuestCatalog.backupCoach)
        startActivity(
          Intent(this, TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
            .putExtra(PreferencesActivity.FRAGMENT_NAME, BackupResetFragment::class.java.name)
        )
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_sync) {
        openSettingsScreen(DataSyncFragment::class.java.name, R.string.mtut_coach_sync)
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_settings_profiles) {
        openSettingsScreen(SettingsProfilesFragment::class.java.name, R.string.mtut_coach_settings_profiles)
      }
    )
    addMarkTopicDoneButton(chapterId)
  }

  private fun renderDeepStoreApps(chapterId: String) {
    val installedCount =
      MeridianQuestCatalog.storeCompanionApps.count { PluginManager.isInstalled(this, it.pluginId) }
    practiceContainer.addView(
      TextView(this).apply {
        text =
          getString(
            R.string.mtut_store_status,
            installedCount,
            MeridianQuestCatalog.storeCompanionApps.size,
          )
        textSize = 14f
      }
    )
    practiceContainer.addView(
      button(R.string.mtut_open_store) {
        openSettingsScreen(KeyboardStoreFragment::class.java.name, R.string.mtut_coach_store)
      }
    )
    addMarkTopicDoneButton(chapterId)
  }

  private fun addMarkTopicDoneButton(chapterId: String) {
    val alreadyDone = chapterId in doneChapters()
    val doneBtn =
      button(if (alreadyDone) R.string.mtut_btn_topic_done_checked else R.string.mtut_btn_mark_done) {
        chapterDone = true
        markChapterDone(chapterId)
        soundPlayer.playChapterClear()
        TutorialVoice.speak(this, getString(R.string.mtut_d_done), interrupt = true)
      }
    practiceContainer.addView(doneBtn)
  }

  private fun openSettingsScreen(fragmentClass: String, coachRes: Int) {
    returningFromSettings = true
    SettingsTourController.startGuidedCoach(this, getString(coachRes))
    startActivity(
      Intent(this, TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
        .putExtra(PreferencesActivity.FRAGMENT_NAME, fragmentClass)
    )
  }

  private fun showChapterMap() {
    inMapView = true
    inHandbookView = false
    handler.removeCallbacks(nudgeRunnable)
    titleView.setText(R.string.mtut_map_title)
    progressView.text = getString(R.string.mtut_map_progress, doneChapters().size, MeridianQuestCatalog.chapters.size)
    whyView.visibility = View.GONE
    detailsToggle.visibility = View.GONE
    detailsView.visibility = View.GONE
    stepView.visibility = View.GONE
    practiceContainer.removeAllViews()
    val done = doneChapters()
    var lastTier: TutorialTier? = null
    MeridianQuestCatalog.chapters.forEachIndexed { idx, ch ->
      if (ch.tier != lastTier) {
        lastTier = ch.tier
        practiceContainer.addView(
          TextView(this).apply {
            text = getString(ch.tier.titleRes)
            textSize = 16f
            setPadding(0, dp(10), 0, dp(4))
            ViewCompat.setAccessibilityHeading(this, true)
          }
        )
      }
      val mark = if (ch.id in done) "✓ " else ""
      practiceContainer.addView(button(mark + getString(ch.titleRes)) { openChapter(idx) })
    }
    practiceContainer.addView(
      button(R.string.mtut_btn_free_practice) {
        startActivity(TutorialActivity.intent(this, TutorialLessons.PRACTICE_LESSON))
      }
    )
    practiceContainer.addView(button(R.string.mtut_btn_handbook) { showGestureHandbook() })
    practiceContainer.addView(button(R.string.mtut_btn_exit) { exitTutorial() })
    scrollView.scrollTo(0, 0)
  }

  private fun showGestureHandbook() {
    inHandbookView = true
    inMapView = false
    handler.removeCallbacks(nudgeRunnable)
    titleView.setText(R.string.mtut_btn_handbook)
    progressView.text = getString(R.string.mtut_handbook_intro)
    whyView.visibility = View.GONE
    detailsToggle.visibility = View.GONE
    detailsView.visibility = View.GONE
    stepView.visibility = View.GONE
    practiceContainer.removeAllViews()
    val dirs = TutorialGestureFormatter.directionLabels(this)
    val rows =
      listOf(
        getString(R.string.mtut_hb_move, dirs.moveNext, dirs.movePrevious),
        getString(R.string.mtut_hb_act, dirs.actNext, dirs.actPrevious),
        getString(R.string.mtut_hb_control, dirs.switchControlNext, dirs.switchControlPrevious),
        getString(R.string.mtut_hb_group, dirs.switchGroupNext, dirs.switchGroupPrevious),
        getString(R.string.mtut_hb_back, resolveText("{gesture_back}")),
        getString(R.string.mtut_hb_home, resolveText("{gesture_home}")),
        getString(R.string.mtut_hb_menu, resolveText("{gesture_menu}")),
        getString(R.string.mtut_hb_read, resolveText("{gesture_read}")),
        getString(R.string.mtut_hb_pause_speech, resolveText("{gesture_pause_speech}")),
        getString(R.string.mtut_hb_pause_meridian, resolveText("{gesture_pause_meridian}")),
        getString(R.string.mtut_hb_rate, resolveText("{gesture_rate_up}"), resolveText("{gesture_rate_down}")),
        getString(R.string.mtut_hb_voice, resolveText("{gesture_voice}")),
        getString(R.string.mtut_hb_dictate, resolveText("{gesture_dictate}")),
        getString(R.string.mtut_hb_clipboard, resolveText("{gesture_clipboard}")),
        getString(R.string.mtut_hb_live_rec, resolveText("{gesture_live_rec}")),
      )
    for (line in rows) {
      practiceContainer.addView(
        TextView(this).apply {
          text = line
          textSize = 15f
          setPadding(0, dp(6), 0, dp(6))
          isFocusable = true
        }
      )
    }
    practiceContainer.addView(button(R.string.mtut_btn_back_to_lesson) { openChapter(chapterIndex) })
    scrollView.scrollTo(0, 0)
  }

  private fun resolveText(raw: String): String =
    TutorialGestureFormatter.replacePlaceholders(this, raw, mapping)

  private fun scheduleNudge() {
    handler.removeCallbacks(nudgeRunnable)
    handler.postDelayed(nudgeRunnable, NUDGE_IDLE_MS)
  }

  private fun resetNudge() {
    if (!inMapView && !inHandbookView && !chapterDone) {
      scheduleNudge()
    }
  }

  private fun statusLabel(installed: Boolean): String =
    getString(if (installed) R.string.mtut_status_installed else R.string.mtut_status_missing)

  private fun doneChapters(): Set<String> =
    SharedPreferencesUtils.getSharedPreferences(this).getStringSet(PREF_DONE, emptySet()) ?: emptySet()

  private fun markChapterDone(chapterId: String) {
    val updated = HashSet(doneChapters())
    updated.add(chapterId)
    SharedPreferencesUtils.getSharedPreferences(this).edit { putStringSet(PREF_DONE, updated) }
  }

  private fun markFinished() {
    SharedPreferencesUtils.getSharedPreferences(this).edit {
      putBoolean(TalkBackService.PREF_HAS_TRAINING_FINISHED, true)
    }
  }

  private fun button(resId: Int, onClick: () -> Unit): Button = button(getString(resId), onClick)

  private fun button(label: String, onClick: () -> Unit): Button =
    Button(this).apply {
      text = label
      isAllCaps = false
      setOnClickListener {
        resetNudge()
        onClick()
      }
    }

  private fun weight(): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

  private class SimpleTextAdapter(private val items: List<String>) :
    RecyclerView.Adapter<SimpleTextAdapter.Holder>() {
    class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
      val tv =
        TextView(parent.context).apply {
          textSize = 15f
          isFocusable = true
          val p = (12 * parent.resources.displayMetrics.density).toInt()
          setPadding(p, p, p, p)
        }
      return Holder(tv)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
      holder.text.text = items[position]
    }

    override fun getItemCount(): Int = items.size
  }

  companion object {
    const val EXTRA_CHAPTER_ID = "chapter_id"
    const val EXTRA_OPEN_MAP = "open_map"
    private const val PREF_DONE = "meridian_tutorial_done_chapters"
    private const val NUDGE_IDLE_MS = 22_000L

    @Volatile private var activeInstance = false

    @JvmStatic fun isActive(): Boolean = activeInstance

    @JvmStatic
    @JvmOverloads
    fun intent(context: Context, chapterId: String? = null, openMap: Boolean = false): Intent =
      Intent(context, MeridianTutorialActivity::class.java).apply {
        if (!chapterId.isNullOrBlank()) putExtra(EXTRA_CHAPTER_ID, chapterId)
        putExtra(EXTRA_OPEN_MAP, openMap)
      }
  }
}
