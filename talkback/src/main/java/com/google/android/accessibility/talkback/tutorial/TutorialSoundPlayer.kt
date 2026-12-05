package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.SharedPreferencesUtils

class TutorialSoundPlayer(context: Context) {
  private val appContext = context.applicationContext
  private val soundPool: SoundPool =
    SoundPool.Builder()
      .setMaxStreams(4)
      .setAudioAttributes(
        AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
          .build()
      )
      .build()

  private val introId = soundPool.load(appContext, R.raw.tut_intro_chime, 1)
  private val regionEnterId = soundPool.load(appContext, R.raw.tut_region_enter, 1)
  private val progressId = soundPool.load(appContext, R.raw.tut_step_progress, 1)
  private val actionPopId = soundPool.load(appContext, R.raw.tut_action_pop, 1)
  private val stepDoneId = soundPool.load(appContext, R.raw.tut_step_done, 1)
  private val chapterClearId = soundPool.load(appContext, R.raw.tut_chapter_clear, 1)
  private val assistantChimeId = soundPool.load(appContext, R.raw.tut_assistant_chime, 1)
  private val visionScanId = soundPool.load(appContext, R.raw.tut_vision_scan, 1)
  private val nudgeId = soundPool.load(appContext, R.raw.tut_nudge_hint, 1)
  private val boundaryId = soundPool.load(appContext, R.raw.tut_soft_boundary, 1)
  private val exitSoftId = soundPool.load(appContext, R.raw.tut_exit_soft, 1)
  private val graduationId = soundPool.load(appContext, R.raw.tut_graduation, 1)

  private fun isSoundEnabled(): Boolean {
    val prefs = SharedPreferencesUtils.getSharedPreferences(appContext)
    return prefs.getBoolean(appContext.getString(R.string.pref_soundback_key), true)
  }

  fun playIntro() = play(introId, 0.85f, 0.85f, 1.0f)

  fun playRegionEnter() = play(regionEnterId, 0.86f, 0.86f, 1.0f)

  fun playProgress(stepIndex: Int) {
    val rate = PROGRESS_RATES[stepIndex.coerceIn(0, PROGRESS_RATES.lastIndex)]
    play(progressId, 0.80f, 0.80f, rate)
  }

  fun playActionPop() = play(actionPopId, 0.82f, 0.82f, 1.0f)

  fun playStepDone() = play(stepDoneId, 0.85f, 0.85f, 1.0f)

  fun playChapterClear() = play(chapterClearId, 0.88f, 0.88f, 1.0f)

  fun playAssistantChime() = play(assistantChimeId, 0.84f, 0.84f, 1.0f)

  fun playVisionScan(pan: Float = 0f) {
    val clamped = pan.coerceIn(-1f, 1f)
    val left = if (clamped > 0f) (1f - clamped * 0.75f) * 0.82f else 0.82f
    val right = if (clamped < 0f) (1f + clamped * 0.75f) * 0.82f else 0.82f
    play(visionScanId, left, right, 1.0f)
  }

  fun playNudge() = play(nudgeId, 0.72f, 0.72f, 1.0f)

  fun playSoftBoundary() = play(boundaryId, 0.72f, 0.72f, 1.0f)

  fun playExitSoft() = play(exitSoftId, 0.78f, 0.78f, 1.0f)

  fun playGraduation() = play(graduationId, 0.90f, 0.90f, 1.0f)

  fun release() {
    runCatching { soundPool.release() }
  }

  private fun play(soundId: Int, leftVolume: Float, rightVolume: Float, rate: Float) {
    if (!isSoundEnabled() || soundId == 0) return
    runCatching { soundPool.play(soundId, leftVolume, rightVolume, 1, 0, rate) }
  }

  companion object {
    private val PROGRESS_RATES = floatArrayOf(1.0f, 1.122f, 1.260f, 1.498f)
  }
}
