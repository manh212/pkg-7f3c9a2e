package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.SpeechController

class MeridianTutorialActivity : AppCompatActivity() {
  private val handler = Handler(Looper.getMainLooper())
  private lateinit var soundPlayer: TutorialSoundPlayer
  private lateinit var scrollView: ScrollView
  private lateinit var rootContainer: LinearLayout
  private lateinit var titleView: TextView
  private lateinit var progressView: TextView
  private lateinit var instructionView: TextView
  private lateinit var practiceContainer: LinearLayout

  private var chapterIndex = 0
  private var stepIndex = 0
  private var lastRegion: QuestRegion? = null
  private val stepHits = LinkedHashSet<String>()
  private var returningFromSettingsTour = false

  private val nudgeRunnable = Runnable {
    val step = currentStep() ?: return@Runnable
    soundPlayer.playNudge()
    speakGuide(getString(step.nudgeRes), interrupt = false)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    soundPlayer = TutorialSoundPlayer(this)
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

    com.google.android.accessibility.talkback.assistantvoice.TutorialVoicePrompt.continueWithOffer(this, savedInstanceState == null) {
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
  }

  private fun createButton(textRes: Int? = null, label: CharSequence? = null, onClick: (() -> Unit)? = null): Button =
    Button(this).apply {
      isAllCaps = false
      if (textRes != null) setText(textRes)
      if (label != null) text = label
      if (onClick != null) setOnClickListener { onClick() }
    }

  private fun exitTutorialImmediately() {
    handler.removeCallbacksAndMessages(null)
    SettingsTourController.stopTour(this)
    AssistantVoiceSpeaker.get(this).stop(AssistantVoiceSpeaker.OWNER_TUTORIAL)
    soundPlayer.playExitSoft()
    markTutorialFinished()
    finish()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    com.google.android.accessibility.talkback.assistantvoice.TutorialVoicePrompt.continueWithOffer(this, true) {}
  }

  override fun onResume() {
    super.onResume()
    if (returningFromSettingsTour) {
      returningFromSettingsTour = false
      SettingsTourController.stopTour(this)
      if (currentChapter().practice == QuestPractice.LIVE_SETTINGS_TOUR) {
        recordHit("settings_tour_done")
      }
    }
  }

  override fun onStop() {
    super.onStop()
    handler.removeCallbacks(nudgeRunnable)
    if (!returningFromSettingsTour) {
      AssistantVoiceSpeaker.get(this).stop(AssistantVoiceSpeaker.OWNER_TUTORIAL)
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    handler.removeCallbacksAndMessages(null)
    SettingsTourController.stopTour(this)
    AssistantVoiceSpeaker.get(this).stop(AssistantVoiceSpeaker.OWNER_TUTORIAL)
    soundPlayer.release()
    TalkBackService.getInstance()?.onTutorialClosed()
  }

  private fun currentChapter(): QuestChapter = MeridianQuestCatalog.chapters[chapterIndex]

  private fun currentStep(): QuestStep? = currentChapter().steps.getOrNull(stepIndex)

  private fun openChapter(index: Int) {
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
        "${getString(chapter.introRes)} ${getString(firstStep.promptRes)}"
      } else {
        getString(chapter.introRes)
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

  private fun prefetchChapterAudio(index: Int) {
    val chapter = MeridianQuestCatalog.chapters.getOrNull(index) ?: return
    val texts = ArrayList<String>()
    chapter.steps.forEachIndexed { idx, step ->
      texts.add(getString(step.nudgeRes))
      val next = chapter.steps.getOrNull(idx + 1)
      if (next != null) {
        texts.add("${getString(step.successRes)} ${getString(next.promptRes)}")
      } else {
        texts.add("${getString(step.successRes)} ${getString(chapter.outroRes)}")
      }
    }
    val nextChapter = MeridianQuestCatalog.chapters.getOrNull(index + 1)
    if (nextChapter != null) {
      val nextFirst = nextChapter.steps.firstOrNull()
      val nextIntro =
        if (nextFirst != null) {
          "${getString(nextChapter.introRes)} ${getString(nextFirst.promptRes)}"
        } else {
          getString(nextChapter.introRes)
        }
      texts.add(nextIntro)
    }
    AssistantVoiceSpeaker.get(this).prefetch(*texts.toTypedArray())
  }

  private fun showChapterMap() {
    handler.removeCallbacks(nudgeRunnable)
    scrollView.scrollTo(0, 0)
    titleView.setText(R.string.mtut_map_title)
    progressView.setText(R.string.mtut_map_subtitle)
    instructionView.setText(R.string.mtut_map_hint)
    practiceContainer.removeAllViews()
    val doneSet = completedChapters()
    MeridianQuestCatalog.chapters.forEachIndexed { idx, ch ->
      val mark = if (ch.id in doneSet) " ✓" else ""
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
    val step = currentStep()
    val text = step?.let { getString(it.promptRes) } ?: getString(currentChapter().introRes)
    speakGuide(text, interrupt = true)
    scheduleNudge()
  }

  private fun goNextChapter() {
    handler.removeCallbacks(nudgeRunnable)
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
      val msg = "${getString(step.successRes)} ${getString(nextStep.promptRes)}"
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
      val doneMsg = "${getString(step.successRes)} ${getString(chapter.outroRes)}"
      instructionView.text = doneMsg
      speakGuide(doneMsg, interrupt = true) {
        if (!isDestroyed) {
          if (isLast) finish() else openChapter(chapterIndex + 1)
        }
      }
    }
  }

  private fun renderPractice(practice: QuestPractice) {
    practiceContainer.removeAllViews()
    when (practice) {
      QuestPractice.MORNING_DESK -> {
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
                recordHit("open_phone")
              } else {
                soundPlayer.playSoftBoundary()
              }
            }
          )
        }
      }
      QuestPractice.CONTROLS_AND_STORY -> {
        practiceContainer.addView(
          CheckBox(this).apply {
            setText(R.string.mtut_ch2_switch_label)
            ViewCompat.setStateDescription(this, getString(R.string.mtut_state_unchecked))
            setOnCheckedChangeListener { buttonView, isChecked ->
              ViewCompat.setStateDescription(
                buttonView,
                getString(if (isChecked) R.string.mtut_state_checked else R.string.mtut_state_unchecked),
              )
              soundPlayer.playSwitch(isChecked)
              if (stepIndex == 0) {
                recordHit("toggle_switch")
              }
            }
          }
        )
        practiceContainer.addView(
          createButton(textRes = R.string.mtut_ch2_bell_label).apply {
            setOnLongClickListener {
              if (stepIndex == 1) {
                soundPlayer.playLongPressBell()
                recordHit("long_press_bell")
                true
              } else {
                soundPlayer.playSoftBoundary()
                false
              }
            }
          }
        )
      }
      QuestPractice.VN_NEWS_ARTICLE -> {
        listOf(R.string.mtut_news_h1 to "h1", R.string.mtut_news_h2 to "h2").forEachIndexed { idx, (resId, key) ->
          practiceContainer.addView(
            createButton(textRes = resId) {
              soundPlayer.playNavFocus(idx)
              if (stepIndex == 0) recordHit(key)
            }.apply {
              ViewCompat.setAccessibilityHeading(this, true)
            }
          )
        }
        practiceContainer.addView(
          createButton(textRes = R.string.mtut_news_read_all) {
            soundPlayer.playActionPop()
            if (stepIndex == 1) recordHit("continuous_read")
          }
        )
      }
      QuestPractice.LIST_AND_SLIDER -> {
        practiceContainer.addView(
          SeekBar(this).apply {
            max = 100
            progress = 50
            contentDescription = getString(R.string.mtut_slider_label)
            setOnSeekBarChangeListener(
              object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                  if (fromUser) {
                    soundPlayer.playSliderTick(value, bar?.max ?: 100)
                    if (stepIndex == 0) recordHit("slider")
                  }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
              }
            )
          }
        )
        listOf(R.string.mtut_song_1, R.string.mtut_song_2, R.string.mtut_song_3).forEachIndexed { i, resId ->
          practiceContainer.addView(
            createButton(textRes = resId) {
              soundPlayer.playNavFocus(i)
              if (stepIndex == 1) recordHit("song_$i")
            }
          )
        }
      }
      QuestPractice.SYSTEM_AND_MENU -> {
        addSimulationButtons(
          listOf(
            "sys_nav" to (R.string.mtut_sys_nav_btn to R.string.mtut_sys_nav_demo),
            "meridian_menu" to (R.string.mtut_sys_menu_btn to R.string.mtut_sys_menu_demo),
          )
        )
      }
      QuestPractice.HANDS_FREE_TRICKS -> {
        addSimulationButtons(
          listOf(
            "back_tap" to (R.string.mtut_trick_back_tap to R.string.mtut_trick_back_tap_demo),
            "edge" to (R.string.mtut_trick_edge to R.string.mtut_trick_edge_demo),
            "vol" to (R.string.mtut_trick_volume to R.string.mtut_trick_volume_demo),
            "float" to (R.string.mtut_trick_floating to R.string.mtut_trick_floating_demo),
          )
        )
      }
      QuestPractice.NAV_GROUPS_AND_MEMORY -> {
        addSimulationButtons(
          listOf(
            "nav_group" to (R.string.mtut_nav_group_btn to R.string.mtut_nav_group_demo),
            "focus_mem" to (R.string.mtut_focus_mem_btn to R.string.mtut_focus_mem_demo),
          )
        )
      }
      QuestPractice.DAILY_TOOLS_DEMO -> {
        addSimulationButtons(
          listOf(
            "privacy" to (R.string.mtut_tool_privacy to R.string.mtut_tool_privacy_demo),
            "clipboard" to (R.string.mtut_tool_clipboard to R.string.mtut_tool_clipboard_demo),
            "subtitles" to (R.string.mtut_tool_subtitles to R.string.mtut_tool_subtitles_demo),
            "profiles" to (R.string.mtut_tool_profiles to R.string.mtut_tool_profiles_demo),
          )
        )
      }
      QuestPractice.VN_APP_CARDS -> {
        practiceContainer.addView(
          createCustomActionCard(R.string.mtut_zalo_card, R.string.mtut_zalo_action_heart) {
            if (stepIndex == 0) {
              soundPlayer.playCardAction()
              recordHit("zalo_action")
            } else {
              soundPlayer.playSoftBoundary()
            }
          }
        )
        practiceContainer.addView(
          createCustomActionCard(R.string.mtut_shopee_card, R.string.mtut_shopee_action_plus) {
            if (stepIndex == 1) {
              soundPlayer.playCardAction()
              recordHit("shopee_action")
            } else {
              soundPlayer.playSoftBoundary()
            }
          }
        )
      }
      QuestPractice.FAST_TYPING_AND_VOICE -> {
        practiceContainer.addView(
          EditText(this).apply {
            hint = getString(R.string.mtut_typing_hint)
            addTextChangedListener(
              object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                  if (!s.isNullOrBlank()) {
                    soundPlayer.playKeyTap()
                    recordHit("typed")
                  }
                }
                override fun afterTextChanged(s: Editable?) {}
              }
            )
          }
        )
        addSimulationButtons(
          listOf(
            "sim_dictation" to (R.string.mtut_sim_dictation to R.string.mtut_sim_dictation_demo),
            "sim_braille" to (R.string.mtut_sim_braille to R.string.mtut_sim_braille_demo),
          )
        )
      }
      QuestPractice.ASSISTANT_SANDBOX -> {
        val cmds =
          listOf(
            "cmd_time" to (R.string.mtut_asst_cmd_1 to R.string.mtut_asst_cmd_1_reply),
            "cmd_zalo" to (R.string.mtut_asst_cmd_2 to R.string.mtut_asst_cmd_2_reply),
            "cmd_ai" to (R.string.mtut_asst_cmd_3 to R.string.mtut_asst_cmd_3_reply),
          )
        cmds.forEach { (key, resPair) ->
          val (labelRes, replyRes) = resPair
          practiceContainer.addView(
            createButton(textRes = labelRes) {
              soundPlayer.playAssistantChime()
              speakGuide(getString(replyRes), interrupt = true) {
                if (!isDestroyed) recordHit(key)
              }
            }
          )
        }
      }
      QuestPractice.VISION_SANDBOX -> {
        val visionDemos =
          listOf(
            Triple("money", R.string.mtut_vis_money, R.string.mtut_vis_money_demo to 0f),
            Triple("expiry", R.string.mtut_vis_expiry, R.string.mtut_vis_expiry_demo to 0f),
            Triple("lottery", R.string.mtut_vis_lottery, R.string.mtut_vis_lottery_demo to 0f),
            Triple("finder", R.string.mtut_vis_finder, R.string.mtut_vis_finder_demo to 0.70f),
          )
        visionDemos.forEach { (key, titleRes, pair) ->
          val (replyRes, pan) = pair
          practiceContainer.addView(
            createButton(textRes = titleRes) {
              soundPlayer.playVisionScan(pan)
              speakGuide(getString(replyRes), interrupt = true) {
                if (!isDestroyed) recordHit(key)
              }
            }
          )
        }
      }
      QuestPractice.LIVE_SETTINGS_TOUR -> {
        practiceContainer.addView(
          createButton(textRes = R.string.mtut_open_live_settings) {
            soundPlayer.playSettingsEnter()
            returningFromSettingsTour = true
            SettingsTourController.startTour(this@MeridianTutorialActivity)
            startActivity(Intent(this@MeridianTutorialActivity, TalkBackPreferencesActivity::class.java))
          }
        )
        practiceContainer.addView(
          createButton(textRes = R.string.mtut_skip_settings_summary) {
            soundPlayer.playActionPop()
            recordHit("skip_settings")
          }
        )
      }
      QuestPractice.ECOSYSTEM_HUB -> {
        addSimulationButtons(
          listOf(
            "store" to (R.string.mtut_eco_store to R.string.mtut_eco_store_demo),
            "launcher" to (R.string.mtut_eco_launcher to R.string.mtut_eco_launcher_demo),
            "recorder" to (R.string.mtut_eco_recorder to R.string.mtut_eco_recorder_demo),
          )
        )
      }
      QuestPractice.GRADUATION_CHALLENGE -> {
        practiceContainer.addView(
          createCustomActionCard(R.string.mtut_grad_card, R.string.mtut_zalo_action_heart) {
            soundPlayer.playCardAction()
            recordHit("grad_zalo")
          }
        )
        practiceContainer.addView(
          createButton(textRes = R.string.mtut_grad_assistant) {
            soundPlayer.playAssistantChime()
            speakGuide(getString(R.string.mtut_grad_assistant_reply), interrupt = true) {
              if (!isDestroyed) recordHit("grad_asst")
            }
          }
        )
      }
    }
  }

  private fun addSimulationButtons(items: List<Pair<String, Pair<Int, Int>>>) {
    items.forEachIndexed { idx, (key, resPair) ->
      val (labelRes, demoRes) = resPair
      practiceContainer.addView(
        createButton(textRes = labelRes) {
          soundPlayer.playNavFocus(idx)
          speakGuide(getString(demoRes), interrupt = true) {
            if (!isDestroyed) recordHit(key)
          }
        }
      )
    }
  }

  private fun createCustomActionCard(
    labelRes: Int,
    actionRes: Int,
    onAction: () -> Unit,
  ): Button =
    createButton(textRes = labelRes).apply {
      ViewCompat.addAccessibilityAction(this, getString(actionRes)) { _, _ ->
        onAction()
        true
      }
      setOnClickListener { onAction() }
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
    private const val NUDGE_DELAY_MS = 8_000L

    @JvmStatic
    fun intent(context: Context, chapterId: String? = null, openMap: Boolean = false): Intent =
      Intent(context, MeridianTutorialActivity::class.java)
        .putExtra(EXTRA_CHAPTER_ID, chapterId)
        .putExtra(EXTRA_OPEN_MAP, openMap)
  }
}
