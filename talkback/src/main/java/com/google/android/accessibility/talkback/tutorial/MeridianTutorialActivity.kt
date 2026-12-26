package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.KeyboardModule
import com.google.android.accessibility.talkback.appstore.KeyboardStoreFragment
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker
import com.google.android.accessibility.talkback.backup.SettingsProfilesFragment
import com.google.android.accessibility.talkback.calls.CallSettingsFragment
import com.google.android.accessibility.talkback.clipboard.ClipboardHistoryFragment
import com.google.android.accessibility.talkback.commands.AppGesturesFragment
import com.google.android.accessibility.talkback.commands.CommandsFragment
import com.google.android.accessibility.talkback.commands.GestureProfilesFragment
import com.google.android.accessibility.talkback.commands.InputSettingsFragment
import com.google.android.accessibility.talkback.dictation.DictationFragment
import com.google.android.accessibility.talkback.directtouch.DirectTouchFragment
import com.google.android.accessibility.talkback.floatingkeys.FloatingKeysSettingsFragment
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlFragment
import com.google.android.accessibility.talkback.monitor.FullScreenMonitorSettingsFragment
import com.google.android.accessibility.talkback.notifications.NotificationsFragment
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.preference.base.AdvancedGroupFragment
import com.google.android.accessibility.talkback.preference.base.AssistantsGroupFragment
import com.google.android.accessibility.talkback.preference.base.AutomaticDescriptionsFragment
import com.google.android.accessibility.talkback.preference.base.BackupResetFragment
import com.google.android.accessibility.talkback.preference.base.DataSyncFragment
import com.google.android.accessibility.talkback.preference.base.HelpCenterGroupFragment
import com.google.android.accessibility.talkback.preference.base.NavigationGroupFragment
import com.google.android.accessibility.talkback.preference.base.ScreenInfoGroupFragment
import com.google.android.accessibility.talkback.preference.base.SelectorGroupsFragment
import com.google.android.accessibility.talkback.preference.base.SelectorMenuFragment
import com.google.android.accessibility.talkback.preference.base.SmartContextGestureSettingsFragment
import com.google.android.accessibility.talkback.preference.base.SoundAndVibrationFragment
import com.google.android.accessibility.talkback.preference.base.SpeechGroupFragment
import com.google.android.accessibility.talkback.preference.base.TextToSpeechSettingsFragment
import com.google.android.accessibility.talkback.preference.base.ToolsGroupFragment
import com.google.android.accessibility.talkback.preference.base.TouchActivationFragment
import com.google.android.accessibility.talkback.preference.base.TypingGroupFragment
import com.google.android.accessibility.talkback.remotecontrol.RemoteControlFragment
import com.google.android.accessibility.talkback.subtitles.SubtitleSettingsFragment
import com.google.android.accessibility.talkback.taskassistant.TaskAssistantFragment
import com.google.android.accessibility.talkback.translation.TranslationFragment
import com.google.android.accessibility.talkback.update.UpdatesFragment
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.SpeechController

class MeridianTutorialActivity : AppCompatActivity() {
  private val handler = Handler(Looper.getMainLooper())
  private lateinit var soundPlayer: TutorialSoundPlayer
  private lateinit var gestureMapping: GestureShortcutMapping
  private lateinit var scrollView: ScrollView
  private lateinit var rootContainer: LinearLayout
  private lateinit var titleView: TextView
  private lateinit var progressView: TextView
  private lateinit var instructionView: TextView
  private lateinit var practiceContainer: LinearLayout

  private var chapterIndex = 0
  private var stepIndex = 0
  private var showingMap = false
  private var lastRegion: QuestRegion? = null
  private val stepHits = LinkedHashSet<String>()
  private var returningFromExternalPractice = false
  private var pendingReturnHitKey: String? = null

  private val gestureHookListener =
    object : TutorialHooks.Listener {
      override fun onGesture(gestureId: Int, action: String): Boolean {
        if (showingMap) return false
        val chapter = currentChapter()
        return when (chapter.practice) {
          QuestPractice.QS_SYSTEM_AND_READ -> handleSystemAndReadGesture(action)
          QuestPractice.QS_MENU_AND_GRANULARITY -> handleMenuAndGranularityGesture(action)
          else -> false
        }
      }

      override fun onKeys(keys: String?, command: String): Boolean = false

      override fun onSystemKeys(keyCode: Int): Boolean = false

      override fun onBrowseMode(enabled: Boolean) {}

      override fun onContinuousReading(active: Boolean) {
        if (
          active &&
            !showingMap &&
            currentChapter().practice == QuestPractice.QS_SYSTEM_AND_READ &&
            stepIndex == 1
        ) {
          handler.post {
            soundPlayer.playActionPop()
            recordHit("read_all")
          }
        }
      }
    }

  private val nudgeRunnable = Runnable {
    val step = currentStep() ?: return@Runnable
    soundPlayer.playNudge()
    speakGuide(resolveGestureText(step.nudgeRes), interrupt = false)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    soundPlayer = TutorialSoundPlayer(this)
    gestureMapping = GestureShortcutMapping(this)
    AssistantVoiceSpeaker.get(this).warmUp()

    val basePad = dp(18)
    scrollView =
      ScrollView(this).apply {
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    rootContainer =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(basePad, basePad, basePad, basePad)
      }
    scrollView.addView(rootContainer)
    setContentView(scrollView)

    ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      rootContainer.setPadding(
        basePad + bars.left,
        basePad + bars.top,
        basePad + bars.right,
        basePad + bars.bottom,
      )
      insets
    }
    ViewCompat.requestApplyInsets(scrollView)

    titleView =
      TextView(this).apply {
        textSize = 22f
        ViewCompat.setAccessibilityHeading(this, true)
      }
    progressView = TextView(this).apply { textSize = 14f }
    instructionView =
      TextView(this).apply {
        textSize = 16f
        setPadding(0, dp(10), 0, dp(12))
      }
    practiceContainer =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(8), 0, dp(16))
      }

    val navRowTop =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(
          createButton(R.string.mtut_btn_repeat) {
            soundPlayer.playRepeatPing()
            repeatCurrentPrompt()
          }
        )
        addView(
          createButton(R.string.mtut_btn_map) {
            soundPlayer.playMapOpen()
            showChapterMap()
          }
        )
      }

    val navRowBottom =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(createButton(R.string.mtut_btn_next) { goNextChapter() })
        addView(createButton(R.string.mtut_btn_exit) { exitTutorialImmediately() })
      }

    rootContainer.addView(titleView)
    rootContainer.addView(progressView)
    rootContainer.addView(instructionView)
    rootContainer.addView(practiceContainer)
    rootContainer.addView(navRowTop)
    rootContainer.addView(navRowBottom)

    onBackPressedDispatcher.addCallback(
      this,
      object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
          exitTutorialImmediately()
        }
      },
    )

    val requestedId = intent.getStringExtra(EXTRA_CHAPTER_ID)
    val startIdx = MeridianQuestCatalog.indexOf(requestedId)
    soundPlayer.playIntro()
    if (startIdx >= 0) {
      openChapter(startIdx)
    } else if (intent.getBooleanExtra(EXTRA_OPEN_MAP, false)) {
      showChapterMap()
    } else {
      openChapter(0)
    }
  }

  private fun handleSystemAndReadGesture(action: String): Boolean {
    val backAction = getString(R.string.shortcut_value_back)
    val readAction = getString(R.string.shortcut_value_read_from_current)
    if (stepIndex == 0 && action == backAction) {
      handler.post {
        soundPlayer.playActionPop()
        recordHit("back")
      }
      return true
    }
    if (stepIndex == 1 && action == readAction) {
      handler.post {
        soundPlayer.playActionPop()
        recordHit("read_all")
      }
      return true
    }
    return false
  }

  private fun handleMenuAndGranularityGesture(action: String): Boolean {
    if (stepIndex != 0) return false
    val menuAction = getString(R.string.shortcut_value_talkback_breakout)
    val nextReading = getString(R.string.shortcut_value_select_next_setting)
    val prevReading = getString(R.string.shortcut_value_select_previous_setting)
    if (action == menuAction || action == nextReading || action == prevReading) {
      handler.post {
        soundPlayer.playActionPop()
        recordHit("menu_gesture")
      }
      return true
    }
    return false
  }

  private fun createButton(
    textRes: Int? = null,
    label: CharSequence? = null,
    onClick: (() -> Unit)? = null,
  ): Button =
    Button(this).apply {
      isAllCaps = false
      if (textRes != null) setText(textRes)
      if (label != null) text = label
      if (onClick != null) setOnClickListener { onClick() }
    }

  private fun addSectionHeading(text: CharSequence) {
    practiceContainer.addView(
      TextView(this).apply {
        this.text = text
        textSize = 17f
        setPadding(0, dp(12), 0, dp(4))
        ViewCompat.setAccessibilityHeading(this, true)
      }
    )
  }

  private fun addInfoText(text: CharSequence) {
    practiceContainer.addView(
      TextView(this).apply {
        this.text = text
        textSize = 15f
        setPadding(0, dp(4), 0, dp(8))
      }
    )
  }

  private fun exitTutorialImmediately() {
    handler.removeCallbacksAndMessages(null)
    detachGestureHooks()
    SettingsTourController.stopTour(this)
    AssistantVoiceSpeaker.get(this).stop(AssistantVoiceSpeaker.OWNER_TUTORIAL)
    soundPlayer.playExitSoft()
    markTutorialFinished()
    finish()
  }

  override fun onResume() {
    super.onResume()
    TutorialHooks.listener = gestureHookListener
    if (returningFromExternalPractice) {
      returningFromExternalPractice = false
      SettingsTourController.stopTour(this)
      val hitKey = pendingReturnHitKey
      pendingReturnHitKey = null
      if (!showingMap) {
        renderPractice(currentChapter().practice)
        if (hitKey != null) {
          recordHit(hitKey)
        }
      }
    }
  }

  override fun onPause() {
    super.onPause()
    detachGestureHooks()
  }

  override fun onStop() {
    super.onStop()
    handler.removeCallbacks(nudgeRunnable)
    if (!returningFromExternalPractice) {
      AssistantVoiceSpeaker.get(this).stop(AssistantVoiceSpeaker.OWNER_TUTORIAL)
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    handler.removeCallbacksAndMessages(null)
    detachGestureHooks()
    SettingsTourController.stopTour(this)
    AssistantVoiceSpeaker.get(this).stop(AssistantVoiceSpeaker.OWNER_TUTORIAL)
    soundPlayer.release()
    TalkBackService.getInstance()?.onTutorialClosed()
  }

  private fun detachGestureHooks() {
    if (TutorialHooks.listener === gestureHookListener) {
      TutorialHooks.listener = null
    }
  }

  private fun currentChapter(): QuestChapter = MeridianQuestCatalog.chapters[chapterIndex]

  private fun currentStep(): QuestStep? = currentChapter().steps.getOrNull(stepIndex)

  private fun openChapter(index: Int) {
    showingMap = false
    chapterIndex = index.coerceIn(0, MeridianQuestCatalog.chapters.lastIndex)
    stepIndex = 0
    stepHits.clear()
    scrollView.scrollTo(0, 0)
    val chapter = currentChapter()
    if (lastRegion != null && lastRegion != chapter.region) {
      soundPlayer.playRegionEnter()
    }
    lastRegion = chapter.region
    titleView.text = getString(chapter.titleRes)
    progressView.text =
      getString(
        R.string.mtut_progress_format,
        chapterIndex + 1,
        MeridianQuestCatalog.chapters.size,
        getString(chapter.region.titleRes),
      )
    val firstStep = currentStep()
    val introText =
      if (firstStep != null) {
        "${resolveGestureText(chapter.introRes)} ${resolveGestureText(firstStep.promptRes)}"
      } else {
        resolveGestureText(chapter.introRes)
      }
    instructionView.text = introText
    renderPractice(chapter.practice)
    speakGuide(introText, interrupt = true)
    prefetchChapterAudio(chapterIndex)
    scheduleNudge()
    titleView.post {
      titleView.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }
  }

  private fun resolveGestureText(@StringRes resId: Int): String {
    var text = getString(resId)
    if (text.contains("{gesture_back}")) {
      text = text.replace("{gesture_back}", gestureLabel(R.string.shortcut_value_back, R.string.mtut_gesture_fallback_back))
    }
    if (text.contains("{gesture_read}")) {
      text = text.replace("{gesture_read}", gestureLabel(R.string.shortcut_value_read_from_current, R.string.mtut_gesture_fallback_read))
    }
    if (text.contains("{gesture_menu}")) {
      text = text.replace("{gesture_menu}", gestureLabel(R.string.shortcut_value_talkback_breakout, R.string.mtut_gesture_fallback_menu))
    }
    if (text.contains("{gesture_nav}")) {
      text = text.replace("{gesture_nav}", gestureLabel(R.string.shortcut_value_select_next_setting, R.string.mtut_gesture_fallback_nav))
    }
    return text
  }

  private fun gestureLabel(@StringRes actionKeyRes: Int, @StringRes fallbackRes: Int): String {
    val mapped = gestureMapping.getGestureFromActionKey(getString(actionKeyRes))
    return if (mapped.isNullOrBlank()) getString(fallbackRes) else mapped
  }

  private fun prefetchChapterAudio(index: Int) {
    val chapter = MeridianQuestCatalog.chapters.getOrNull(index) ?: return
    val texts = ArrayList<String>()
    chapter.steps.forEachIndexed { idx, step ->
      texts.add(resolveGestureText(step.nudgeRes))
      val next = chapter.steps.getOrNull(idx + 1)
      if (next != null) {
        texts.add("${resolveGestureText(step.successRes)} ${resolveGestureText(next.promptRes)}")
      } else {
        texts.add("${resolveGestureText(step.successRes)} ${resolveGestureText(chapter.outroRes)}")
      }
    }
    AssistantVoiceSpeaker.get(this).prefetch(*texts.toTypedArray())
  }

  private fun showChapterMap() {
    showingMap = true
    handler.removeCallbacks(nudgeRunnable)
    scrollView.scrollTo(0, 0)
    titleView.setText(R.string.mtut_map_title)
    progressView.setText(R.string.mtut_map_subtitle)
    instructionView.setText(R.string.mtut_map_hint)
    practiceContainer.removeAllViews()
    val doneSet = completedChapters()
    var renderedRegion: QuestRegion? = null
    MeridianQuestCatalog.chapters.forEachIndexed { idx, ch ->
      if (ch.region != renderedRegion) {
        renderedRegion = ch.region
        addSectionHeading(getString(ch.region.titleRes))
      }
      val mark = if (ch.id in doneSet) getString(R.string.mtut_done_suffix) else ""
      practiceContainer.addView(
        createButton(label = "${idx + 1}. ${getString(ch.titleRes)}$mark") {
          soundPlayer.playNavFocus(idx)
          openChapter(idx)
        }
      )
    }
    speakGuide(getString(R.string.mtut_map_hint), interrupt = true)
    titleView.post {
      titleView.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }
  }

  private fun repeatCurrentPrompt() {
    if (showingMap) {
      speakGuide(getString(R.string.mtut_map_hint), interrupt = true)
      return
    }
    val step = currentStep()
    val text = step?.let { resolveGestureText(it.promptRes) } ?: resolveGestureText(currentChapter().introRes)
    speakGuide(text, interrupt = true)
    scheduleNudge()
  }

  private fun goNextChapter() {
    handler.removeCallbacks(nudgeRunnable)
    if (showingMap) {
      openChapter(chapterIndex)
      return
    }
    if (chapterIndex + 1 < MeridianQuestCatalog.chapters.size) {
      soundPlayer.playChapterClear()
      openChapter(chapterIndex + 1)
    } else {
      soundPlayer.playGraduation()
      markTutorialFinished()
      speakGuide(getString(R.string.mtut_all_done), interrupt = true) { finish() }
    }
  }

  private fun recordHit(hitKey: String) {
    val step = currentStep() ?: return
    if (!stepHits.add(hitKey)) return
    scheduleNudge()
    if (stepHits.size < step.requiredCount) {
      soundPlayer.playProgress(stepHits.size - 1)
      return
    }
    handler.removeCallbacks(nudgeRunnable)
    stepHits.clear()
    val chapter = currentChapter()
    if (stepIndex + 1 < chapter.steps.size) {
      stepIndex++
      soundPlayer.playStepDone()
      val nextStep = chapter.steps[stepIndex]
      val msg = "${resolveGestureText(step.successRes)} ${resolveGestureText(nextStep.promptRes)}"
      instructionView.text = msg
      speakGuide(msg, interrupt = true)
      scheduleNudge()
    } else {
      markChapterDone(chapter.id)
      val isLast = chapterIndex == MeridianQuestCatalog.chapters.lastIndex
      if (isLast) {
        soundPlayer.playGraduation()
        markTutorialFinished()
      } else {
        soundPlayer.playChapterClear()
      }
      val doneMsg = "${resolveGestureText(step.successRes)} ${resolveGestureText(chapter.outroRes)}"
      instructionView.text = doneMsg
      speakGuide(doneMsg, interrupt = true) {
        if (!isDestroyed && !showingMap) {
          if (isLast) finish() else openChapter(chapterIndex + 1)
        }
      }
    }
  }

  private fun renderPractice(practice: QuestPractice) {
    practiceContainer.removeAllViews()
    when (practice) {
      QuestPractice.QS_TOUCH_EXPLORE -> renderQsTouchExplore()
      QuestPractice.QS_SYSTEM_AND_READ -> renderQsSystemAndRead()
      QuestPractice.QS_CONTROLS_AND_SLIDER -> renderQsControlsAndSlider()
      QuestPractice.QS_MENU_AND_GRANULARITY -> renderQsMenuAndGranularity()
      QuestPractice.QS_TYPING_BASICS -> renderQsTypingBasics()
      QuestPractice.TOPIC_NAV_GROUPS -> renderTopicNavGroups()
      QuestPractice.TOPIC_NAV_ADVANCED -> renderTopicNavAdvanced()
      QuestPractice.TOPIC_INPUT_CONTROLS -> renderTopicInputControls()
      QuestPractice.TOPIC_VOICE_SOUND -> renderTopicVoiceSound()
      QuestPractice.TOPIC_TYPING_CLIPBOARD -> renderTopicTypingClipboard()
      QuestPractice.TOPIC_NOTIFICATIONS -> renderTopicNotifications()
      QuestPractice.TOPIC_CALLS -> renderTopicCalls()
      QuestPractice.TOPIC_ASSISTANTS -> renderTopicAssistants()
      QuestPractice.TOPIC_VISION_OCR_TRANSLATE -> renderTopicVisionOcrTranslate()
      QuestPractice.TOPIC_APP_OPTIMIZATION -> renderTopicAppOptimization()
      QuestPractice.TOPIC_MONITOR_AND_TOOLS -> renderTopicMonitorAndTools()
      QuestPractice.TOPIC_REMOTE_CONTROL -> renderTopicRemoteControl()
      QuestPractice.TOPIC_STORE_ECOSYSTEM -> renderTopicStoreEcosystem()
      QuestPractice.TOPIC_BACKUP_SYNC_HELP -> renderTopicBackupSyncHelp()
    }
  }

  private fun renderQsTouchExplore() {
    val items =
      listOf(
        "clock" to R.string.mtut_item_clock,
        "coffee" to R.string.mtut_item_coffee,
        "keys" to R.string.mtut_item_keys,
        "phone" to R.string.mtut_item_phone,
      )
    items.forEachIndexed { idx, (key, resId) ->
      practiceContainer.addView(
        createButton(textRes = resId) {
          if (stepIndex == 0) {
            soundPlayer.playNavFocus(idx)
            recordHit(key)
          } else if (key == "phone") {
            soundPlayer.playActionPop()
            recordHit("activate_phone")
          } else {
            soundPlayer.playSoftBoundary()
          }
        }
      )
    }
  }

  private fun renderQsSystemAndRead() {
    practiceContainer.addView(
      createButton(textRes = R.string.mtut_qs2_btn_back_test) {
        if (stepIndex == 0) {
          soundPlayer.playActionPop()
          recordHit("back")
        } else {
          soundPlayer.playSoftBoundary()
        }
      }
    )
    addInfoText(getString(R.string.mtut_qs2_sample_paragraph))
    practiceContainer.addView(
      createButton(textRes = R.string.mtut_qs2_btn_read_test) {
        if (stepIndex == 1) {
          soundPlayer.playActionPop()
          recordHit("read_all")
        } else {
          soundPlayer.playSoftBoundary()
        }
      }
    )
  }

  private fun renderQsControlsAndSlider() {
    practiceContainer.addView(
      CheckBox(this).apply {
        setText(R.string.mtut_qs3_switch_label)
        ViewCompat.setStateDescription(this, getString(R.string.mtut_state_unchecked))
        setOnCheckedChangeListener { buttonView, isChecked ->
          ViewCompat.setStateDescription(
            buttonView,
            getString(if (isChecked) R.string.mtut_state_checked else R.string.mtut_state_unchecked),
          )
          soundPlayer.playSwitch(isChecked)
          if (stepIndex == 0) recordHit("toggle_switch")
        }
      }
    )
    practiceContainer.addView(
      createButton(textRes = R.string.mtut_qs3_long_press_label).apply {
        setOnLongClickListener {
          if (stepIndex == 1) {
            soundPlayer.playLongPressBell()
            recordHit("long_press")
            true
          } else {
            soundPlayer.playSoftBoundary()
            false
          }
        }
      }
    )
    practiceContainer.addView(
      SeekBar(this).apply {
        max = 100
        progress = 50
        contentDescription = getString(R.string.mtut_qs3_slider_label)
        setOnSeekBarChangeListener(
          object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
              if (fromUser) {
                soundPlayer.playSliderTick(value, bar?.max ?: 100)
                if (stepIndex == 2) recordHit("adjust_slider")
              }
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
          }
        )
      }
    )
  }

  private fun renderQsMenuAndGranularity() {
    practiceContainer.addView(
      createButton(textRes = R.string.mtut_qs4_btn_menu_test) {
        if (stepIndex == 0) {
          soundPlayer.playActionPop()
          recordHit("menu_gesture")
        } else {
          soundPlayer.playSoftBoundary()
        }
      }
    )
    listOf(R.string.mtut_qs4_heading_1 to "h1", R.string.mtut_qs4_heading_2 to "h2").forEachIndexed {
      idx,
      (resId, key) ->
      practiceContainer.addView(
        createButton(textRes = resId) {
          soundPlayer.playNavFocus(idx)
          if (stepIndex == 1) recordHit(key)
        }.apply {
          ViewCompat.setAccessibilityHeading(this, true)
        }
      )
    }
  }

  private fun renderQsTypingBasics() {
    practiceContainer.addView(
      EditText(this).apply {
        hint = getString(R.string.mtut_qs5_typing_hint)
        addTextChangedListener(
          object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
              if (!s.isNullOrBlank()) {
                soundPlayer.playKeyTap()
                recordHit("type_text")
              }
            }
            override fun afterTextChanged(s: Editable?) {}
          }
        )
      }
    )
  }

  private fun renderTopicNavGroups() {
    addSettingsLaunchButton(
      R.string.mtut_t1_open_groups,
      SelectorGroupsFragment::class.java.name,
      R.string.mtut_t1_coach_groups,
      "nav_groups",
    )
    addSettingsLaunchButton(
      R.string.mtut_t1_open_selector,
      SelectorMenuFragment::class.java.name,
      R.string.mtut_t1_coach_selector,
      "nav_selector",
    )
  }

  private fun renderTopicNavAdvanced() {
    addSettingsLaunchButton(
      R.string.mtut_t2_open_smart_context,
      SmartContextGestureSettingsFragment::class.java.name,
      R.string.mtut_t2_coach_smart_context,
      "nav_smart",
    )
    addSettingsLaunchButton(
      R.string.mtut_t2_open_direct_touch,
      DirectTouchFragment::class.java.name,
      R.string.mtut_t2_coach_direct_touch,
      "nav_direct",
    )
    addSettingsLaunchButton(
      R.string.mtut_t2_open_touch_activation,
      TouchActivationFragment::class.java.name,
      R.string.mtut_t2_coach_touch_activation,
      "nav_touch",
    )
    addSettingsLaunchButton(
      R.string.mtut_t2_open_navigation_all,
      NavigationGroupFragment::class.java.name,
      R.string.mtut_t2_coach_navigation_all,
      "nav_all",
    )
  }

  private fun renderTopicInputControls() {
    addSettingsLaunchButton(
      R.string.mtut_t3_open_input,
      InputSettingsFragment::class.java.name,
      R.string.mtut_t3_coach_input,
      "input_main",
    )
    addSettingsLaunchButton(
      R.string.mtut_t3_open_commands,
      CommandsFragment::class.java.name,
      R.string.mtut_t3_coach_commands,
      "input_commands",
    )
    addSettingsLaunchButton(
      R.string.mtut_t3_open_profiles,
      GestureProfilesFragment::class.java.name,
      R.string.mtut_t3_coach_profiles,
      "input_profiles",
    )
    addSettingsLaunchButton(
      R.string.mtut_t3_open_app_gestures,
      AppGesturesFragment::class.java.name,
      R.string.mtut_t3_coach_app_gestures,
      "input_app_gestures",
    )
    addSettingsLaunchButton(
      R.string.mtut_t3_open_floating_keys,
      FloatingKeysSettingsFragment::class.java.name,
      R.string.mtut_t3_coach_floating_keys,
      "input_floating",
    )
  }

  private fun renderTopicVoiceSound() {
    addSettingsLaunchButton(
      R.string.mtut_t4_open_voice,
      TextToSpeechSettingsFragment::class.java.name,
      R.string.mtut_t4_coach_voice,
      "voice_tts",
    )
    addSettingsLaunchButton(
      R.string.mtut_t4_open_reading,
      SpeechGroupFragment::class.java.name,
      R.string.mtut_t4_coach_reading,
      "voice_reading",
    )
    addSettingsLaunchButton(
      R.string.mtut_t4_open_sound,
      SoundAndVibrationFragment::class.java.name,
      R.string.mtut_t4_coach_sound,
      "voice_sound",
    )
  }

  private fun renderTopicTypingClipboard() {
    val vnInstalled = KeyboardModule.VIETNAMESE.isInstalled(this)
    val brailleInstalled = KeyboardModule.BRAILLE.isInstalled(this)
    val dictationInstalled = PluginManager.isInstalled(this, "offline_dictation")

    addModuleStatusButton(
      getString(R.string.mtut_t5_vn_keyboard),
      vnInstalled,
      onReady = {
        openSettingsScreen(
          TypingGroupFragment::class.java.name,
          getString(R.string.mtut_t5_coach_typing),
          "typing_vn",
        )
      },
      onMissing = {
        openStoreWithCoach(getString(R.string.mtut_need_install_module, getString(R.string.mtut_t5_vn_keyboard)))
      },
    )
    addModuleStatusButton(
      getString(R.string.mtut_t5_braille_keyboard),
      brailleInstalled,
      onReady = {
        openSettingsScreen(
          TypingGroupFragment::class.java.name,
          getString(R.string.mtut_t5_coach_braille),
          "typing_braille",
        )
      },
      onMissing = {
        openStoreWithCoach(getString(R.string.mtut_need_install_module, getString(R.string.mtut_t5_braille_keyboard)))
      },
    )
    addModuleStatusButton(
      getString(R.string.mtut_t5_offline_dictation),
      dictationInstalled,
      onReady = {
        openSettingsScreen(
          DictationFragment::class.java.name,
          getString(R.string.mtut_t5_coach_dictation),
          "typing_dictation",
        )
      },
      onMissing = {
        openStoreWithCoach(getString(R.string.mtut_need_install_module, getString(R.string.mtut_t5_offline_dictation)))
      },
    )
    addSettingsLaunchButton(
      R.string.mtut_t5_open_clipboard,
      ClipboardHistoryFragment::class.java.name,
      R.string.mtut_t5_coach_clipboard,
      "typing_clipboard",
    )
  }

  private fun renderTopicNotifications() {
    val hasAccess =
      NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
    if (!hasAccess) {
      addInfoText(getString(R.string.mtut_t6_missing_permission))
      practiceContainer.addView(
        createButton(textRes = R.string.mtut_t6_open_permission) {
          soundPlayer.playSettingsEnter()
          returningFromExternalPractice = true
          pendingReturnHitKey = null
          SettingsTourController.startGuidedCoach(this, getString(R.string.mtut_t6_coach_permission))
          runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
      )
      return
    }
    addInfoText(getString(R.string.mtut_t6_permission_ready))
    addSettingsLaunchButton(
      R.string.mtut_t6_open_notifications,
      NotificationsFragment::class.java.name,
      R.string.mtut_t6_coach_notifications,
      "notifications_done",
    )
  }

  private fun renderTopicCalls() {
    addSettingsLaunchButton(
      R.string.mtut_t7_open_calls,
      CallSettingsFragment::class.java.name,
      R.string.mtut_t7_coach_calls,
      "calls_done",
    )
  }

  private fun renderTopicAssistants() {
    addSettingsLaunchButton(
      R.string.mtut_t8_open_online,
      LiveScreenControlFragment::class.java.name,
      R.string.mtut_t8_coach_online,
      "assistant_online",
    )
    val offlineInstalled = PluginManager.isInstalled(this, "meridian_assistant")
    addModuleStatusButton(
      getString(R.string.mtut_t8_offline_name),
      offlineInstalled,
      onReady = {
        openSettingsScreen(
          TaskAssistantFragment::class.java.name,
          getString(R.string.mtut_t8_coach_offline),
          "assistant_offline",
        )
      },
      onMissing = {
        openStoreWithCoach(getString(R.string.mtut_need_install_module, getString(R.string.mtut_t8_offline_name)))
      },
    )
    addSettingsLaunchButton(
      R.string.mtut_t8_open_all_assistants,
      AssistantsGroupFragment::class.java.name,
      R.string.mtut_t8_coach_all,
      "assistant_all",
    )
  }

  private fun renderTopicVisionOcrTranslate() {
    val installed =
      MeridianQuestCatalog.visionFeatureModules.filter { PluginManager.isInstalled(this, it.pluginId) }
    val missing =
      MeridianQuestCatalog.visionFeatureModules.filterNot { PluginManager.isInstalled(this, it.pluginId) }
    addInfoText(
      getString(
        R.string.mtut_t9_module_summary,
        installed.size,
        MeridianQuestCatalog.visionFeatureModules.size,
      )
    )
    if (missing.isNotEmpty()) {
      practiceContainer.addView(
        createButton(textRes = R.string.mtut_t9_open_store_missing) {
          openStoreWithCoach(getString(R.string.mtut_t9_coach_store))
        }
      )
    }
    addSettingsLaunchButton(
      R.string.mtut_t9_open_screen_info,
      ScreenInfoGroupFragment::class.java.name,
      R.string.mtut_t9_coach_screen_info,
      "vision_screen_info",
    )
    addSettingsLaunchButton(
      R.string.mtut_t9_open_auto_desc,
      AutomaticDescriptionsFragment::class.java.name,
      R.string.mtut_t9_coach_auto_desc,
      "vision_auto_desc",
    )
    addSettingsLaunchButton(
      R.string.mtut_t9_open_subtitles,
      SubtitleSettingsFragment::class.java.name,
      R.string.mtut_t9_coach_subtitles,
      "vision_subtitles",
    )
    addSettingsLaunchButton(
      R.string.mtut_t9_open_translation,
      TranslationFragment::class.java.name,
      R.string.mtut_t9_coach_translation,
      "vision_translation",
    )
  }

  private fun renderTopicAppOptimization() {
    MeridianQuestCatalog.realAppTargets.forEach { target ->
      val appName = getString(target.appNameRes)
      val launchIntent = findAppLaunchIntent(target.packageNames)
      val packInstalled = PluginManager.isInstalled(this, target.pluginId)
      val statusLabel =
        when {
          launchIntent == null -> getString(R.string.mtut_app_status_not_installed, appName)
          !packInstalled -> getString(R.string.mtut_app_status_need_pack, appName)
          else -> getString(R.string.mtut_app_status_ready, appName)
        }
      practiceContainer.addView(
        createButton(label = statusLabel) {
          when {
            launchIntent == null -> {
              soundPlayer.playSoftBoundary()
              speakGuide(getString(R.string.mtut_app_missing_msg, appName), interrupt = true)
            }
            !packInstalled -> {
              soundPlayer.playSettingsEnter()
              openStoreWithCoach(getString(R.string.mtut_app_need_pack_msg, appName))
            }
            else -> {
              soundPlayer.playSettingsEnter()
              returningFromExternalPractice = true
              pendingReturnHitKey = "app_${target.id}"
              SettingsTourController.startGuidedCoach(this, getString(target.coachRes))
              runCatching { startActivity(launchIntent) }
            }
          }
        }
      )
    }
    addSectionHeading(getString(R.string.mtut_t10_other_apps_heading))
    addInfoText(getString(R.string.mtut_t10_other_apps_list))
    practiceContainer.addView(
      createButton(textRes = R.string.mtut_open_store_btn) {
        openStoreWithCoach(getString(R.string.mtut_t10_coach_store))
      }
    )
  }

  private fun renderTopicMonitorAndTools() {
    addSettingsLaunchButton(
      R.string.mtut_t11_open_monitor,
      FullScreenMonitorSettingsFragment::class.java.name,
      R.string.mtut_t11_coach_monitor,
      "monitor_done",
    )
    addSettingsLaunchButton(
      R.string.mtut_t11_open_tools,
      ToolsGroupFragment::class.java.name,
      R.string.mtut_t11_coach_tools,
      "tools_done",
    )
  }

  private fun renderTopicRemoteControl() {
    addSettingsLaunchButton(
      R.string.mtut_t12_open_remote,
      RemoteControlFragment::class.java.name,
      R.string.mtut_t12_coach_remote,
      "remote_done",
    )
    addSettingsLaunchButton(
      R.string.mtut_t12_open_clipboard,
      ClipboardHistoryFragment::class.java.name,
      R.string.mtut_t12_coach_clipboard,
      "remote_clipboard",
    )
  }

  private fun renderTopicStoreEcosystem() {
    val installedApps =
      MeridianQuestCatalog.storeCompanionApps.filter { PluginManager.isInstalled(this, it.pluginId) }
    addInfoText(
      getString(
        R.string.mtut_t13_store_summary,
        installedApps.size,
        MeridianQuestCatalog.storeCompanionApps.size,
      )
    )
    practiceContainer.addView(
      createButton(textRes = R.string.mtut_open_store_btn) {
        openStoreWithCoach(getString(R.string.mtut_t13_coach_store), hitKey = "store_opened")
      }
    )
    installedApps.forEach { app ->
      val appName = getString(app.nameRes)
      practiceContainer.addView(
        createButton(label = getString(R.string.mtut_t13_launch_installed, appName)) {
          soundPlayer.playSettingsEnter()
          returningFromExternalPractice = true
          pendingReturnHitKey = "store_app_${app.pluginId}"
          SettingsTourController.startGuidedCoach(
            this,
            getString(R.string.mtut_t13_coach_launch_app, appName),
          )
          runCatching { startActivity(PluginManager.launcherIntent(this, app.pluginId)) }
        }
      )
    }
  }

  private fun renderTopicBackupSyncHelp() {
    addSettingsLaunchButton(
      R.string.mtut_t14_open_backup,
      BackupResetFragment::class.java.name,
      R.string.mtut_t14_coach_backup,
      "backup_done",
    )
    addSettingsLaunchButton(
      R.string.mtut_t14_open_sync,
      DataSyncFragment::class.java.name,
      R.string.mtut_t14_coach_sync,
      "sync_done",
    )
    addSettingsLaunchButton(
      R.string.mtut_t14_open_profiles,
      SettingsProfilesFragment::class.java.name,
      R.string.mtut_t14_coach_profiles,
      "profiles_done",
    )
    addSettingsLaunchButton(
      R.string.mtut_t14_open_updates,
      UpdatesFragment::class.java.name,
      R.string.mtut_t14_coach_updates,
      "updates_done",
    )
    addSettingsLaunchButton(
      R.string.mtut_t14_open_help_center,
      HelpCenterGroupFragment::class.java.name,
      R.string.mtut_t14_coach_help_center,
      "help_center_done",
    )
    addSettingsLaunchButton(
      R.string.mtut_t14_open_advanced,
      AdvancedGroupFragment::class.java.name,
      R.string.mtut_t14_coach_advanced,
      "advanced_done",
    )
    practiceContainer.addView(
      createButton(textRes = R.string.mtut_t14_open_live_settings) {
        soundPlayer.playSettingsEnter()
        returningFromExternalPractice = true
        pendingReturnHitKey = "settings_tour_done"
        SettingsTourController.startTour(this)
        startActivity(Intent(this, TalkBackPreferencesActivity::class.java))
      }
    )
  }

  private fun addSettingsLaunchButton(
    @StringRes labelRes: Int,
    fragmentClassName: String,
    @StringRes coachRes: Int,
    hitKey: String,
  ) {
    practiceContainer.addView(
      createButton(textRes = labelRes) {
        openSettingsScreen(fragmentClassName, getString(coachRes), hitKey)
      }
    )
  }

  private fun addModuleStatusButton(
    moduleName: String,
    installed: Boolean,
    onReady: () -> Unit,
    onMissing: () -> Unit,
  ) {
    val label =
      if (installed) {
        getString(R.string.mtut_module_status_ready, moduleName)
      } else {
        getString(R.string.mtut_module_status_missing, moduleName)
      }
    practiceContainer.addView(
      createButton(label = label) {
        if (installed) onReady() else onMissing()
      }
    )
  }

  private fun openSettingsScreen(fragmentClassName: String, coachText: String, hitKey: String) {
    soundPlayer.playSettingsEnter()
    returningFromExternalPractice = true
    pendingReturnHitKey = hitKey
    SettingsTourController.startGuidedCoach(this, coachText)
    val intent =
      Intent(this, TalkBackPreferencesActivity.TalkBackSubSettings::class.java).apply {
        putExtra(TalkBackPreferencesActivity.FRAGMENT_NAME, fragmentClassName)
      }
    runCatching { startActivity(intent) }
  }

  private fun openStoreWithCoach(coachText: String, hitKey: String? = null) {
    soundPlayer.playSettingsEnter()
    returningFromExternalPractice = true
    pendingReturnHitKey = hitKey
    SettingsTourController.startGuidedCoach(this, coachText)
    val intent =
      Intent(this, TalkBackPreferencesActivity.TalkBackSubSettings::class.java).apply {
        putExtra(TalkBackPreferencesActivity.FRAGMENT_NAME, KeyboardStoreFragment::class.java.name)
      }
    runCatching { startActivity(intent) }
  }

  private fun findAppLaunchIntent(packageNames: List<String>): Intent? {
    for (pkg in packageNames) {
      val launch = packageManager.getLaunchIntentForPackage(pkg)
      if (launch != null) {
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return launch
      }
    }
    return null
  }

  private fun speakGuide(text: String, interrupt: Boolean, onDone: (() -> Unit)? = null) {
    val handled =
      AssistantVoiceSpeaker.get(this).speak(
        ownerToken = AssistantVoiceSpeaker.OWNER_TUTORIAL,
        text = text,
        interrupt = interrupt,
        onDone = onDone?.let { cb -> { if (!isDestroyed) cb() } },
      )
    if (handled) return
    val service = TalkBackService.getInstance()
    if (service != null) {
      val mode =
        if (interrupt) SpeechController.QUEUE_MODE_INTERRUPT else SpeechController.QUEUE_MODE_QUEUE
      val options = SpeechController.SpeakOptions.create().setQueueMode(mode)
      if (onDone != null) {
        options.setCompletedAction { handler.post { if (!isDestroyed) onDone() } }
      }
      service.speechController.speak(text, Performance.EVENT_ID_UNTRACKED, options)
    } else {
      @Suppress("DEPRECATION") window.decorView.announceForAccessibility(text)
      if (onDone != null) handler.postDelayed(onDone, 1200L)
    }
  }

  private fun scheduleNudge() {
    handler.removeCallbacks(nudgeRunnable)
    handler.postDelayed(nudgeRunnable, NUDGE_DELAY_MS)
  }

  private fun completedChapters(): Set<String> =
    SharedPreferencesUtils.getSharedPreferences(this)
      .getStringSet(PREF_DONE_CHAPTERS, emptySet())
      ?: emptySet()

  private fun markChapterDone(id: String) {
    val updated = LinkedHashSet(completedChapters()).apply { add(id) }
    SharedPreferencesUtils.getSharedPreferences(this)
      .edit()
      .putStringSet(PREF_DONE_CHAPTERS, updated)
      .apply()
  }

  private fun markTutorialFinished() {
    SharedPreferencesUtils.getSharedPreferences(this)
      .edit()
      .putBoolean(TalkBackService.PREF_HAS_TRAINING_FINISHED, true)
      .apply()
  }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

  companion object {
    const val EXTRA_CHAPTER_ID = "meridian_chapter_id"
    const val EXTRA_OPEN_MAP = "meridian_open_map"
    private const val PREF_DONE_CHAPTERS = "meridian_tutorial_done_chapters"
    private const val NUDGE_DELAY_MS = 10_000L

    @JvmStatic
    fun intent(context: Context, chapterId: String? = null, openMap: Boolean = false): Intent =
      Intent(context, MeridianTutorialActivity::class.java)
        .putExtra(EXTRA_CHAPTER_ID, chapterId)
        .putExtra(EXTRA_OPEN_MAP, openMap)
  }
}
