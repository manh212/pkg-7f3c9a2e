/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.gesture

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge
import com.google.android.accessibility.talkback.taskassistant.TaskProtocol
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import java.text.Normalizer
import java.util.ArrayDeque
import java.util.Locale

/**
 * Unified multi-step on-screen tap recorder and runner in Meridian's core service.
 *
 * Powers both:
 * 1. "Tự nhấn trên màn hình" actions (single-step and multi-step) configured or recorded from
 *    anywhere in the OS (gestures, quick-add, gesture profiles, per-app gestures).
 * 2. Meridian Launcher's app quick-action shortcuts (`LauncherRuntimeBridge.RECORD` / `PLAY`),
 *    which act as thin shortcuts into this same core engine.
 */
object TapTextSequenceRunner {

  data class Step(val viewId: String, val label: String)

  private const val STEP_SEP = '\u001E'
  private const val FIELD_SEP = '\u001F'
  private const val REC_PENDING_SEP = '\u001D'
  private const val REC_PENDING_KEY = "rec_pending"

  private const val INITIAL_DELAY_MS = 250L
  private const val POST_CLICK_DELAY_MS = 350L
  private const val SAME_LABEL_MIN_WAIT_MS = 900L
  private const val POLL_INTERVAL_MS = 140L
  private const val SCROLL_WAIT_BEFORE_FIRST_MS = 650L
  private const val SCROLL_SETTLE_MS = 500L
  private const val RELAUNCH_AFTER_MS = 1200L
  private const val STEP_TIMEOUT_MS = 15_000L
  private const val MAX_FORWARD_SCROLLS = 8
  private const val MAX_BACKWARD_SCROLLS = 6
  private const val WAIT_TICK_INTERVAL_MS = 1500L
  private const val MAX_RECORD_STEPS = 100
  private const val RECORD_TIMEOUT_MS = 5 * 60 * 1000L
  private const val CLICK_DEDUP_WINDOW_MS = 350L
  private const val CANCEL_ON_HOME_GRACE_MS = 1000L
  private const val NODE_SCAN_LIMIT = 4000
  private const val MIN_FUZZY_SCORE = 60

  private val handler = Handler(Looper.getMainLooper())

  // ----- Playback state -----

  private var playToken = 0
  private var playing = false
  private var playStartMs = 0L
  private var playTargetPkg: String? = null
  private var screenTransitionVersion = 0L
  private var waitTone: ToneGenerator? = null
  private var waitTick: Runnable? = null

  // ----- Recording state -----

  private var recording = false
  private var recordService: TalkBackService? = null
  private var recordTargetPkg: String? = null
  private var recordLauncherName: String? = null
  private var recordCallback: ((List<Step>) -> Unit)? = null
  private var recordStartMs = 0L
  private var lastRecordedKey = ""
  private var lastRecordedAtMs = 0L
  private var lastWindowClassName = ""
  private val recordedSteps = ArrayList<Step>()

  private val recordTimeoutRunnable = Runnable {
    if (recording) finishRecording()
  }

  @JvmStatic
  fun isRecording(): Boolean = recording

  @JvmStatic
  fun isPlaying(): Boolean = playing

  @JvmStatic
  fun stopAll() {
    cancelPlayback()
    cancelRecording()
  }

  @JvmStatic
  fun cancelPlayback() {
    playToken++
    if (playing) {
      playing = false
      playTargetPkg = null
      TalkBackService.getInstance()?.setLauncherMacroFeedbackSuppressed(false)
    }
    stopWaitTicks()
  }

  private fun cancelPlaybackWithNotice(service: TalkBackService) {
    if (!playing) return
    cancelPlayback()
    handler.postDelayed(
      { speak(service, service.getString(R.string.tap_text_cancelled)) },
      200L,
    )
  }

  @JvmStatic
  fun cancelRecording() {
    handler.removeCallbacks(recordTimeoutRunnable)
    val wasRecording = recording
    recording = false
    recordTargetPkg = null
    recordLauncherName = null
    recordCallback = null
    recordedSteps.clear()
    recordService = null
    if (wasRecording) {
      TalkBackService.getInstance()?.updateDoubleTapFlag()
    }
  }

  // =========================================================================
  //  RECORDING (FROM ANYWHERE OR LAUNCHER SHORTCUT)
  // =========================================================================

  /**
   * Starts recording a multi-step action for Meridian Launcher's shortcut menu.
   * When the user presses Home or returns to Meridian after recording steps, they are saved to
   * `rec_pending` in `LauncherRuntimeBridge.preferences` for Launcher's existing review dialog.
   */
  @JvmStatic
  fun startRecordingForLauncher(service: TalkBackService, targetPkg: String, name: String) {
    cancelPlayback()
    cancelRecording()
    recording = true
    recordService = service
    recordTargetPkg = targetPkg
    recordLauncherName = name
    recordCallback = null
    recordedSteps.clear()
    recordStartMs = SystemClock.uptimeMillis()
    lastRecordedKey = ""
    lastRecordedAtMs = 0L
    service.updateDoubleTapFlag()
    handler.postDelayed(recordTimeoutRunnable, RECORD_TIMEOUT_MS)
    handler.postDelayed(
      {
        if (recording) {
          speak(service, service.getString(R.string.tap_text_record_started))
        }
      },
      1200L,
    )
  }

  /**
   * Starts recording a multi-step action from anywhere on the device.
   * If [targetPkg] is non-null, only clicks inside that package are recorded; otherwise clicks
   * in any app (including Meridian Launcher home icons) are recorded. Pressing Home only finishes
   * recording after at least one step has been captured, so starting from Settings and navigating
   * via Home to the target app never aborts early with 0 steps.
   */
  @JvmStatic
  fun startRecordingAnywhere(
    service: TalkBackService,
    targetPkg: String?,
    onComplete: (List<Step>) -> Unit,
  ) {
    cancelPlayback()
    cancelRecording()
    recording = true
    recordService = service
    recordTargetPkg = targetPkg?.takeIf { it.isNotBlank() }
    recordLauncherName = null
    recordCallback = onComplete
    recordedSteps.clear()
    recordStartMs = SystemClock.uptimeMillis()
    lastRecordedKey = ""
    lastRecordedAtMs = 0L
    service.updateDoubleTapFlag()
    handler.postDelayed(recordTimeoutRunnable, RECORD_TIMEOUT_MS)
    speak(service, service.getString(R.string.tap_text_record_started))
  }

  /** Finishes the active recording session and dispatches results to Launcher or callback. */
  @JvmStatic
  fun finishRecording() {
    handler.removeCallbacks(recordTimeoutRunnable)
    if (!recording) return
    val service = recordService ?: TalkBackService.getInstance()
    val pkg = recordTargetPkg
    val launcherName = recordLauncherName
    val callback = recordCallback
    val snapshot = ArrayList(recordedSteps)

    recording = false
    recordTargetPkg = null
    recordLauncherName = null
    recordCallback = null
    recordedSteps.clear()
    recordService = null
    service?.updateDoubleTapFlag()

    if (launcherName != null && pkg != null && service != null) {
      val payload = snapshot.joinToString(STEP_SEP.toString()) { "${it.viewId}$FIELD_SEP${it.label}" }
      LauncherRuntimeBridge.preferences(service)
        .edit()
        .putString(REC_PENDING_KEY, "$pkg$REC_PENDING_SEP$launcherName$REC_PENDING_SEP$payload")
        .apply()
      return
    }
    if (callback != null) {
      handler.post { callback(snapshot) }
    }
  }

  /** Called by FocusActor when the user double-taps / activates an accessibility node. */
  @JvmStatic
  fun onUserClick(node: AccessibilityNodeInfo?) {
    if (!recording || node == null) return
    val pkg = node.packageName?.toString().orEmpty()
    if (!shouldRecordPackage(pkg)) return
    if (node.isPassword || node.isEditable) return
    val viewId = node.viewIdResourceName.orEmpty()
    val label = extractCleanRecordLabel(node)
    recordCapturedStep(viewId, label)
  }

  /**
   * Called by TalkBackService.onAccessibilityEvent for:
   * - Recording fallback (`TYPE_VIEW_CLICKED`) & finish detection (`TYPE_WINDOW_STATE_CHANGED`).
   * - Playback transition tracking (`screenTransitionVersion`) and cancel-on-Home.
   */
  @JvmStatic
  fun onAccessibilityEvent(service: TalkBackService, event: AccessibilityEvent?) {
    if (event == null) return
    val pkg = event.packageName?.toString().orEmpty()
    val type = event.eventType

    if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
      lastWindowClassName = event.className?.toString().orEmpty()
    }

    if (playing) {
      if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
        type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
      ) {
        screenTransitionVersion++
      }
      if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
        SystemClock.uptimeMillis() - playStartMs > CANCEL_ON_HOME_GRACE_MS &&
        pkg.isNotEmpty() &&
        pkg != playTargetPkg &&
        isHomePackage(service, pkg)
      ) {
        cancelPlaybackWithNotice(service)
      }
    }

    if (!recording) return
    when (type) {
      AccessibilityEvent.TYPE_VIEW_CLICKED -> {
        if (!shouldRecordPackage(pkg)) return
        val source = event.source
        var viewId = ""
        var label = ""
        if (source != null) {
          try {
            if (source.isPassword || source.isEditable) return
            viewId = source.viewIdResourceName.orEmpty()
            label = extractCleanRecordLabel(source)
          } finally {
            runCatching { source.recycle() }
          }
        }
        if (label.isEmpty()) {
          val desc = event.contentDescription?.toString().orEmpty().trim()
          label = if (desc.isNotEmpty()) {
            desc
          } else {
            event.text.firstOrNull()?.toString().orEmpty().trim()
          }
        }
        recordCapturedStep(viewId, label)
      }
      AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
        val elapsed = SystemClock.uptimeMillis() - recordStartMs
        if (elapsed <= 2200L) return
        val isHome = isHomePackage(service, pkg)
        val isMeridianSettings =
          service.packageName == pkg && !isMeridianLauncherClass(lastWindowClassName)
        if (recordLauncherName != null) {
          // Launcher shortcut mode: always finishes when returning to Home or Meridian.
          if (service.packageName == pkg || isHome) {
            finishRecording()
          }
        } else if (recordedSteps.isNotEmpty() && (isHome || isMeridianSettings)) {
          // Anywhere mode: only auto-finish on Home/Meridian after at least 1 step was captured.
          finishRecording()
        }
      }
    }
  }

  private fun isMeridianLauncherClass(className: String): Boolean =
    className.contains("MeridianLauncherActivity") || className.contains("LauncherActivity")

  private fun shouldRecordPackage(pkg: String): Boolean {
    if (pkg.isEmpty()) return false
    val servicePkg = recordService?.packageName ?: TalkBackService.getInstance()?.packageName
    if (pkg == servicePkg) {
      // Allow tapping app icons on Meridian Launcher when recording from anywhere,
      // while still ignoring Meridian's own settings screens and dialogs.
      if (recordTargetPkg == null && isMeridianLauncherClass(lastWindowClassName)) {
        return true
      }
      return false
    }
    val target = recordTargetPkg
    return target == null || target == pkg
  }

  private fun recordCapturedStep(rawViewId: String, rawLabel: String) {
    val cleanLabel = rawLabel
      .replace(STEP_SEP, ' ')
      .replace(FIELD_SEP, ' ')
      .replace('\n', ' ')
      .replace(Regex("\\s+"), " ")
      .trim()
      .take(60)
    val cleanId = rawViewId.trim()
    if (cleanId.isEmpty() && cleanLabel.isEmpty()) return

    val now = SystemClock.uptimeMillis()
    val dedupKey = "$cleanId|$cleanLabel"
    if (dedupKey == lastRecordedKey && now - lastRecordedAtMs < CLICK_DEDUP_WINDOW_MS) {
      return
    }
    lastRecordedKey = dedupKey
    lastRecordedAtMs = now

    if (recordedSteps.size >= MAX_RECORD_STEPS) {
      finishRecording()
      return
    }
    recordedSteps.add(Step(cleanId, cleanLabel))
    val service = recordService ?: TalkBackService.getInstance() ?: return
    vibrateShort(service, 20L)
    val stepIndex = recordedSteps.size
    val spoken = if (cleanLabel.isNotEmpty()) {
      service.getString(R.string.tap_text_record_step, stepIndex, cleanLabel)
    } else {
      service.getString(R.string.tap_text_record_step_unnamed, stepIndex)
    }
    handler.postDelayed(
      {
        if (recording) speak(service, spoken)
      },
      550L,
    )
  }

  // =========================================================================
  //  PLAYBACK (MULTI-STEP WITH AUTO-SCROLL + TRANSITION GUARD + GESTURE FALLBACK)
  // =========================================================================

  /** Plays a list of label-only steps on the current screen. */
  @JvmStatic
  fun playLabels(service: TalkBackService, labels: List<String>, longPressLast: Boolean): Boolean {
    val steps = labels.mapNotNull { label ->
      val trimmed = label.trim()
      if (trimmed.isEmpty()) null else Step("", trimmed)
    }
    if (steps.isEmpty()) return false
    playSteps(
      service = service,
      steps = steps,
      targetPkg = null,
      targetCls = null,
      longPressLast = longPressLast,
      suppressFeedback = false,
    )
    return true
  }

  /** Plays a Launcher-encoded macro payload (`id\u001Flabel\u001E...`), launching the app first. */
  @JvmStatic
  fun playLauncherMacro(
    service: TalkBackService,
    pkg: String,
    cls: String,
    payload: String,
  ): Boolean {
    val steps = parseLauncherPayload(payload)
    if (steps.isEmpty()) return false
    playSteps(
      service = service,
      steps = steps,
      targetPkg = pkg.takeIf { it.isNotBlank() },
      targetCls = cls.takeIf { it.isNotBlank() },
      longPressLast = false,
      suppressFeedback = true,
    )
    return true
  }

  internal fun parseLauncherPayload(payload: String): List<Step> {
    if (payload.isEmpty()) return emptyList()
    return payload.split(STEP_SEP).mapNotNull { raw ->
      val parts = raw.split(FIELD_SEP, limit = 2)
      val id = parts.getOrNull(0).orEmpty().trim()
      val label = parts.getOrNull(1).orEmpty().trim()
      if (id.isEmpty() && label.isEmpty()) null else Step(id, label)
    }
  }

  @JvmStatic
  fun playSteps(
    service: TalkBackService,
    steps: List<Step>,
    targetPkg: String?,
    targetCls: String?,
    longPressLast: Boolean,
    suppressFeedback: Boolean,
  ) {
    if (steps.isEmpty()) return
    cancelRecording()
    cancelPlayback()

    val token = ++playToken
    playing = true
    playStartMs = SystemClock.uptimeMillis()
    playTargetPkg = targetPkg
    if (suppressFeedback) {
      service.setLauncherMacroFeedbackSuppressed(true)
    }
    startWaitTicks(service, token, suppressFeedback)

    if (targetPkg != null) {
      if (!launchApp(service, targetPkg, targetCls, fresh = false)) {
        finishPlaybackWithFailure(service, token, service.getString(R.string.tap_text_launch_failed))
        return
      }
    }

    handler.postDelayed(
      object : Runnable {
        var index = 0
        var relaunched = false
        var stepStartMs = SystemClock.uptimeMillis()
        var lastScrollAtMs = 0L
        var forwardScrolls = 0
        var backwardScrolls = 0
        var scrollingBackward = false
        var scrollExhausted = false
        var lastClickedLabelNorm = ""
        var lastClickedTransitionVersion = -1L
        var lastClickedAtMs = 0L
        var lastTappedDisplay = ""

        override fun run() {
          if (token != playToken) return
          if (index >= steps.size) {
            finishPlaybackSuccess(service, token, suppressFeedback, lastTappedDisplay)
            return
          }

          val step = steps[index]
          val now = SystemClock.uptimeMillis()

          // Guard against double-clicking the previous screen when two consecutive steps share
          // the same label (e.g. "Tiếp tục" -> "Tiếp tục") and the app transitions slowly.
          val stepNorm = norm(step.label)
          if (
            index > 0 &&
            stepNorm.isNotEmpty() &&
            stepNorm == lastClickedLabelNorm &&
            screenTransitionVersion == lastClickedTransitionVersion &&
            now - lastClickedAtMs < SAME_LABEL_MIN_WAIT_MS
          ) {
            handler.postDelayed(this, POLL_INTERVAL_MS)
            return
          }

          val match = findStepNode(service, targetPkg, step)

          if (match != null) {
            val useLongPress = longPressLast && index == steps.lastIndex
            val display = extractCleanRecordLabel(match).ifEmpty { step.label }
            val versionBeforeClick = screenTransitionVersion
            val clicked = TapTextActions.activate(service, match, useLongPress)
            if (clicked) {
              lastTappedDisplay = display
              lastClickedLabelNorm = stepNorm
              lastClickedTransitionVersion = versionBeforeClick
              lastClickedAtMs = SystemClock.uptimeMillis()
              index++
              stepStartMs = lastClickedAtMs
              lastScrollAtMs = 0L
              forwardScrolls = 0
              backwardScrolls = 0
              scrollingBackward = false
              scrollExhausted = false
              if (index < steps.size) {
                handler.postDelayed(this, POST_CLICK_DELAY_MS)
              } else {
                handler.postDelayed(
                  { finishPlaybackSuccess(service, token, suppressFeedback, lastTappedDisplay) },
                  350L,
                )
              }
              return
            }
          }

          val elapsed = now - stepStartMs
          if (
            index == 0 &&
            !relaunched &&
            targetPkg != null &&
            elapsed > RELAUNCH_AFTER_MS &&
            forwardScrolls == 0 &&
            isPkgOnScreen(service, targetPkg) &&
            findScrollables(service, targetPkg).isEmpty()
          ) {
            relaunched = true
            launchApp(service, targetPkg, targetCls, fresh = true)
            stepStartMs = SystemClock.uptimeMillis()
            handler.postDelayed(this, POST_CLICK_DELAY_MS)
            return
          }

          val readyToScroll =
            (lastScrollAtMs == 0L && elapsed >= SCROLL_WAIT_BEFORE_FIRST_MS) ||
              (lastScrollAtMs > 0L && now - lastScrollAtMs >= SCROLL_SETTLE_MS)

          if (readyToScroll && !scrollExhausted && (targetPkg == null || isPkgOnScreen(service, targetPkg))) {
            val scrolled = tryScrollNext(service, targetPkg)
            if (scrolled) {
              lastScrollAtMs = SystemClock.uptimeMillis()
              handler.postDelayed(this, SCROLL_SETTLE_MS)
              return
            }
          }

          val timedOut = elapsed >= STEP_TIMEOUT_MS || (scrollExhausted && now - lastScrollAtMs >= 1500L)
          if (!timedOut) {
            handler.postDelayed(this, POLL_INTERVAL_MS)
            return
          }

          val labelDisplay =
            step.label.ifEmpty { service.getString(R.string.tap_text_step_number, index + 1) }
          finishPlaybackWithFailure(
            service,
            token,
            service.getString(R.string.tap_text_step_not_found, labelDisplay),
          )
        }

        private fun tryScrollNext(service: TalkBackService, pkg: String?): Boolean {
          val scrollables = findScrollables(service, pkg)
          if (scrollables.isEmpty()) {
            scrollExhausted = true
            return false
          }

          if (!scrollingBackward && forwardScrolls < MAX_FORWARD_SCROLLS) {
            if (performScroll(scrollables, forward = true)) {
              forwardScrolls++
              return true
            }
            scrollingBackward = true
          }

          if (scrollingBackward && backwardScrolls < MAX_BACKWARD_SCROLLS) {
            if (performScroll(scrollables, forward = false)) {
              backwardScrolls++
              return true
            }
          }

          if (index == 0 && !relaunched && targetPkg != null) {
            relaunched = true
            forwardScrolls = 0
            backwardScrolls = 0
            scrollingBackward = false
            launchApp(service, targetPkg, targetCls, fresh = true)
            stepStartMs = SystemClock.uptimeMillis()
            return true
          }

          scrollExhausted = true
          return false
        }
      },
      INITIAL_DELAY_MS,
    )
  }

  private fun finishPlaybackSuccess(
    service: TalkBackService,
    token: Int,
    suppressFeedback: Boolean,
    lastTappedDisplay: String,
  ) {
    if (token != playToken) return
    playToken++
    playing = false
    playTargetPkg = null
    stopWaitTicks()
    service.setLauncherMacroFeedbackSuppressed(false)
    if (!suppressFeedback && lastTappedDisplay.isNotBlank()) {
      speak(service, lastTappedDisplay)
    }
  }

  private fun finishPlaybackWithFailure(service: TalkBackService, token: Int, message: String) {
    if (token != playToken) return
    playToken++
    playing = false
    playTargetPkg = null
    stopWaitTicks()
    service.setLauncherMacroFeedbackSuppressed(false)
    handler.postDelayed({ speak(service, message) }, 300L)
  }

  // =========================================================================
  //  NODE MATCHING & SCROLLING
  // =========================================================================

  internal fun findStepNode(
    service: TalkBackService,
    targetPkg: String?,
    step: Step,
  ): AccessibilityNodeInfo? {
    val roots = collectSearchRoots(service, targetPkg)
    if (roots.isEmpty()) return null
    return findStepNodeInRoots(roots, step)
  }

  internal fun findStepNodeInRoots(
    roots: List<AccessibilityNodeInfo>,
    step: Step,
  ): AccessibilityNodeInfo? {
    val rawLabel = step.label.trim()
    if (rawLabel.contains('|')) {
      val alternatives = rawLabel.split('|').map { it.trim() }.filter { it.isNotEmpty() }
      for (alt in alternatives) {
        val hit = findSingleStepNodeInRoots(roots, Step(step.viewId, alt))
        if (hit != null) return hit
      }
      return null
    }
    return findSingleStepNodeInRoots(roots, step)
  }

  private fun findSingleStepNodeInRoots(
    roots: List<AccessibilityNodeInfo>,
    step: Step,
  ): AccessibilityNodeInfo? {
    val wantRaw = step.label.trim()
    val wantNorm = norm(wantRaw)
    val wantId = step.viewId.trim()

    if (wantNorm.isEmpty() && wantId.isNotEmpty()) {
      for (root in roots) {
        val byId = runCatching { root.findAccessibilityNodeInfosByViewId(wantId) }.getOrNull()
        val visible = byId?.firstOrNull { it != null && it.isVisibleToUser }
        if (visible != null) return visible
      }
      return null
    }

    if (wantNorm.isEmpty()) return null

    var bestExactOwn: AccessibilityNodeInfo? = null
    var bestExactOwnIdMatch = false
    var bestExactRow: AccessibilityNodeInfo? = null
    var bestExactRowIdMatch = false
    var bestFuzzyNode: AccessibilityNodeInfo? = null
    var bestFuzzyScore = 0
    var bestFuzzyIdMatch = false

    for (root in roots) {
      val nodes = collectVisibleNodes(root)
      for (node in nodes) {
        val idMatches = wantId.isNotEmpty() && wantId == node.viewIdResourceName

        val ownLabels = ownTexts(node)
        val exactOwn = ownLabels.any { norm(it) == wantNorm }
        if (exactOwn) {
          if (bestExactOwn == null || (idMatches && !bestExactOwnIdMatch)) {
            bestExactOwn = node
            bestExactOwnIdMatch = idMatches
          }
          if (idMatches) return node
          continue
        }

        val primaryTitle = extractCleanRecordLabel(node)
        val rowJoined = joinedDescendantText(node)
        val exactRow =
          (primaryTitle.isNotEmpty() && norm(primaryTitle) == wantNorm) ||
            (rowJoined.isNotEmpty() && norm(rowJoined) == wantNorm)
        if (exactRow) {
          if (bestExactRow == null || (idMatches && !bestExactRowIdMatch)) {
            bestExactRow = node
            bestExactRowIdMatch = idMatches
          }
          continue
        }

        var score = 0
        for (own in ownLabels) {
          val s = TaskProtocol.labelScore(wantRaw, own)
          if (s > score) score = s
        }
        if (score < MIN_FUZZY_SCORE && primaryTitle.isNotEmpty()) {
          val s = TaskProtocol.labelScore(wantRaw, primaryTitle)
          if (s > score) score = s
        }
        if (score < MIN_FUZZY_SCORE && rowJoined.isNotEmpty()) {
          val s1 = TaskProtocol.labelScore(wantRaw, rowJoined)
          val s2 = if (ownLabels.isNotEmpty()) {
            ownLabels.maxOf { own ->
              val ownNorm = norm(own)
              if (ownNorm.length >= 3 && wantNorm.startsWith(ownNorm)) 75 else 0
            }
          } else {
            0
          }
          score = maxOf(score, s1, s2)
        }

        if (score >= MIN_FUZZY_SCORE) {
          if (score > bestFuzzyScore || (score == bestFuzzyScore && idMatches && !bestFuzzyIdMatch)) {
            bestFuzzyNode = node
            bestFuzzyScore = score
            bestFuzzyIdMatch = idMatches
          }
        }
      }
    }

    return bestExactOwn ?: bestExactRow ?: bestFuzzyNode
  }

  private fun collectSearchRoots(
    service: TalkBackService,
    targetPkg: String?,
  ): List<AccessibilityNodeInfo> {
    val roots = ArrayList<AccessibilityNodeInfo>()
    val seenIds = HashSet<Int>()

    val active = runCatching { service.rootInActiveWindow }.getOrNull()
    if (active != null && (targetPkg == null || targetPkg == active.packageName?.toString())) {
      roots.add(active)
      seenIds.add(active.windowId)
    }

    val windows = runCatching { service.windows }.getOrNull().orEmpty()
    for (window in windows) {
      if (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
      val root = runCatching { window.root }.getOrNull() ?: continue
      if (seenIds.contains(root.windowId)) continue
      val pkg = root.packageName?.toString()
      if (targetPkg == null) {
        roots.add(root)
        seenIds.add(root.windowId)
      } else if (pkg == targetPkg) {
        roots.add(root)
        seenIds.add(root.windowId)
      }
    }
    return roots
  }

  private fun collectVisibleNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
    val nodes = ArrayList<AccessibilityNodeInfo>()
    val stack = ArrayDeque<AccessibilityNodeInfo>()
    stack.addFirst(root)
    var count = 0
    while (stack.isNotEmpty() && count++ < NODE_SCAN_LIMIT) {
      val node = stack.removeFirst()
      if (!node.isVisibleToUser) continue
      nodes.add(node)
      for (i in node.childCount - 1 downTo 0) {
        node.getChild(i)?.let { stack.addFirst(it) }
      }
    }
    return nodes
  }

  internal fun findScrollablesInRoots(roots: List<AccessibilityNodeInfo>): List<AccessibilityNodeInfo> {
    val found = ArrayList<Pair<AccessibilityNodeInfo, Int>>()
    val rect = Rect()
    for (root in roots) {
      val nodes = collectVisibleNodes(root)
      for (node in nodes) {
        val supportsScroll = node.actionList.orEmpty().any {
          it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id ||
            it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id
        }
        if (!node.isScrollable && !supportsScroll) continue
        node.getBoundsInScreen(rect)
        val area = if (rect.isEmpty) 0 else rect.width() * rect.height()
        found.add(node to area)
      }
    }
    return found.sortedByDescending { it.second }.map { it.first }
  }

  private fun findScrollables(service: TalkBackService, targetPkg: String?): List<AccessibilityNodeInfo> =
    findScrollablesInRoots(collectSearchRoots(service, targetPkg))

  private fun performScroll(scrollables: List<AccessibilityNodeInfo>, forward: Boolean): Boolean {
    val action = if (forward) {
      AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
    } else {
      AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
    }
    for (container in scrollables) {
      if (runCatching { container.performAction(action) }.getOrDefault(false)) {
        return true
      }
    }
    return false
  }

  // =========================================================================
  //  LABEL EXTRACTION & UTILITIES
  // =========================================================================

  internal fun extractCleanRecordLabel(node: AccessibilityNodeInfo): String {
    val ownDesc = node.contentDescription?.toString()?.trim().orEmpty()
    if (ownDesc.isNotEmpty()) return ownDesc
    val ownText = node.text?.toString()?.trim().orEmpty()
    if (ownText.isNotEmpty()) return ownText

    val queue = ArrayDeque<AccessibilityNodeInfo>()
    for (i in 0 until node.childCount.coerceAtMost(12)) {
      node.getChild(i)?.let(queue::addLast)
    }
    var firstFallback = ""
    var count = 0
    while (queue.isNotEmpty() && count++ < 24) {
      val child = queue.removeFirst()
      val childText = child.text?.toString()?.trim().orEmpty()
      val childDesc = child.contentDescription?.toString()?.trim().orEmpty()
      val candidate = childText.ifEmpty { childDesc }
      if (candidate.isNotEmpty()) {
        val resId = child.viewIdResourceName.orEmpty()
        if (resId == "android:id/title" || resId.endsWith(":id/title")) {
          return candidate
        }
        if (firstFallback.isEmpty()) firstFallback = candidate
      }
      for (i in 0 until child.childCount.coerceAtMost(8)) {
        child.getChild(i)?.let(queue::addLast)
      }
    }
    return firstFallback
  }

  private fun ownTexts(node: AccessibilityNodeInfo): List<String> {
    val compat = AccessibilityNodeInfoCompat.wrap(node)
    return listOfNotNull(
      compat.text?.toString()?.trim()?.takeIf { it.isNotEmpty() },
      compat.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() },
      compat.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() },
    )
  }

  private fun joinedDescendantText(root: AccessibilityNodeInfo): String {
    val parts = ArrayList<String>()
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    for (i in 0 until root.childCount.coerceAtMost(12)) {
      root.getChild(i)?.let(queue::addLast)
    }
    var count = 0
    while (queue.isNotEmpty() && count++ < 20) {
      val item = queue.removeFirst()
      if (!item.isVisibleToUser) continue
      val label = item.text?.toString()?.trim().orEmpty()
        .ifEmpty { item.contentDescription?.toString()?.trim().orEmpty() }
      if (label.isNotEmpty()) parts.add(label)
      for (i in 0 until item.childCount.coerceAtMost(6)) {
        item.getChild(i)?.let(queue::addLast)
      }
    }
    return parts.distinct().joinToString(" ").take(200)
  }

  internal fun norm(s: String?): String {
    if (s.isNullOrBlank()) return ""
    val n = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    return n.replace(Regex("\\p{M}"), "").replace('đ', 'd').replace("-", "").trim()
  }

  private fun isPkgOnScreen(service: TalkBackService, pkg: String): Boolean {
    val active = runCatching { service.rootInActiveWindow }.getOrNull()
    if (active != null && pkg == active.packageName?.toString()) return true
    val windows = runCatching { service.windows }.getOrNull().orEmpty()
    return windows.any { w ->
      val r = runCatching { w.root }.getOrNull()
      r != null && pkg == r.packageName?.toString()
    }
  }

  private fun launchApp(context: Context, pkg: String, cls: String?, fresh: Boolean): Boolean {
    return runCatching {
      val intent = if (!cls.isNullOrBlank()) {
        Intent(Intent.ACTION_MAIN).apply {
          addCategory(Intent.CATEGORY_LAUNCHER)
          setClassName(pkg, cls)
        }
      } else {
        context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
      }
      intent.addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK or
          if (fresh) Intent.FLAG_ACTIVITY_CLEAR_TASK else Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
      )
      context.startActivity(intent)
      true
    }.getOrDefault(false)
  }

  private fun isHomePackage(context: Context, pkg: String): Boolean {
    return runCatching {
      val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME) }
      val ri = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
      ri?.activityInfo?.packageName == pkg
    }.getOrDefault(false)
  }

  private fun vibrateShort(context: Context, ms: Long) {
    runCatching {
      @Suppress("DEPRECATION")
      (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.vibrate(ms)
    }
  }

  private fun startWaitTicks(service: TalkBackService, token: Int, suppressFeedback: Boolean) {
    stopWaitTicks()
    waitTone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 35) }.getOrNull()
    val tick = object : Runnable {
      override fun run() {
        if (token != playToken) return
        runCatching {
          // When feedbackController is suppressed during Launcher macros, playAuditory is muted;
          // use ToneGenerator directly so the user still hears the gentle progress tick.
          val playedViaController = if (!suppressFeedback) {
            service.feedbackController?.let {
              it.playAuditory(R.raw.launcher_macro_wait, Performance.EVENT_ID_UNTRACKED)
              true
            } ?: false
          } else {
            false
          }
          if (!playedViaController) {
            waitTone?.startTone(ToneGenerator.TONE_PROP_BEEP, 40)
          }
        }
        handler.postDelayed(this, WAIT_TICK_INTERVAL_MS)
      }
    }
    waitTick = tick
    handler.post(tick)
  }

  private fun stopWaitTicks() {
    waitTick?.let(handler::removeCallbacks)
    waitTick = null
    runCatching { waitTone?.release() }
    waitTone = null
  }

  private fun speak(service: TalkBackService, message: String) {
    if (message.isBlank()) return
    val speech = runCatching { service.speechController }.getOrNull() ?: return
    speech.speak(
      message,
      Performance.EVENT_ID_UNTRACKED,
      SpeechController.SpeakOptions.create().setQueueMode(SpeechController.QUEUE_MODE_QUEUE).setFlags(FeedbackItem.FLAG_NO_HISTORY or FeedbackItem.FLAG_FORCE_FEEDBACK_ALL),
    )
  }
}
