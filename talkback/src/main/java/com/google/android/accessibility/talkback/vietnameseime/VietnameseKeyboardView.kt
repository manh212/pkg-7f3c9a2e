package com.google.android.accessibility.talkback.vietnameseime

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.DIRECT_SILENT_TYPING
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.DOUBLE_TAP
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.IME_ACTION_KEY_ID_SUFFIX
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration.SINGLE_TAP_TO_TYPE
import kotlin.math.abs
import kotlin.math.roundToInt

internal class VietnameseKeyboardView(
  context: Context,
  private val announce: (String) -> Unit,
  private val activate: (String, Long) -> Boolean,
  private val releaseAnnouncement: (Boolean) -> Unit = {},
  private val keyName: (String) -> String = { it },
  private val reportBounds: () -> Unit = {},
  private val micStop: () -> Unit = {},
  private val isTextRecording: () -> Boolean = { false },
  private val stopTextRecording: () -> Unit = {},
  private val onDirectKeyTouchDown: () -> Unit = {},
) : View(context) {
  private class Cell(
    val key: VietnameseKeyTouch.Key,
    val baseTitle: String,
    val weight: Float = 1f,
    val bounds: RectF = RectF(),
    var title: String = baseTitle,
    var textSize: Float = 0f,
    var baseline: Float = 0f,
    var nextVirtualId: Int = ExploreByTouchHelper.INVALID_ID,
  )

  private val configuration = ViewConfiguration.get(context)
  private var dictationTouch = false
  private val dictationTapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
    override fun onDown(e: MotionEvent): Boolean = true

    override fun onDoubleTap(e: MotionEvent): Boolean {
      stopTextRecording()
      return true
    }
  }).apply { setIsLongpressEnabled(false) }
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val backgroundColor = ContextCompat.getColor(context, R.color.vietnamese_ime_background)
  private val keyColor = ContextCompat.getColor(context, R.color.vietnamese_ime_key)
  private val selectionColor = ContextCompat.getColor(context, R.color.vietnamese_ime_selection)
  private val density = resources.displayMetrics.density
  private var rows = emptyList<List<Cell>>()
  private var shifted = false
  private var symbolPage = false
  private var symbolSecondPage = false
  private var t9Page = false
  private var telexEnabled = true
  private var telexAvailable = true
  private var actionLabel = context.getString(R.string.vietnamese_ime_enter)
  private val pointers = LinkedHashMap<Int, PointerState>()
  private val firstTaps = LinkedHashMap<VietnameseKeyTouch.Key, VietnameseKeyTouch.Tap>()
  private val selectedKeys = HashSet<VietnameseKeyTouch.Key>()
  private var speechPointer: Int? = null
  private var hoveredKey: VietnameseKeyTouch.Key? = null
  private val virtualIds = HashMap<String, Int>()
  private var virtualCells = emptyMap<Int, Cell>()
  private val keyAccessibility = KeyAccessibility()
  private val touchHandler = Handler(Looper.getMainLooper())
  private var pendingKeyDelay = 0
  private var lastDeleteTapMs = -1L
  private var deleteRepeatPointer: Int? = null
  private var deleteRepeatIntervalMs = DELETE_REPEAT_START_INTERVAL_MS
  private val deleteRepeatRunnable = Runnable { repeatDelete() }
  private val reportBeforeDraw = ViewTreeObserver.OnPreDrawListener {
    reportBounds()
    true
  }
  private var rowsArePc = false
  private var rowsAreLandscape = false
  private val shiftHolders = LinkedHashSet<Int>()
  private var shiftSticky = false
  private var shiftUsed = false
  private var micHoldPointer: Int? = null
  private var micListeningPointer: Int? = null
  private val micHoldRunnable = Runnable {
    val pointer = micHoldPointer ?: return@Runnable
    if (pointers[pointer]?.startingCell?.key?.id != MIC) return@Runnable
    if (activate(MIC, 0L)) micListeningPointer = pointer
    micHoldPointer = null
  }
  private var lastEnterTapMs = -1L
  private var enterHoldPointer: Int? = null
  private val enterHoldRunnable = Runnable {
    val pointer = enterHoldPointer ?: return@Runnable
    val state = pointers[pointer] ?: return@Runnable
    if (state.startingCell?.key?.id != ENTER) return@Runnable
    enterHoldPointer = null
    state.enterHoldTriggered = true
    state.startingCell.key.let { playKeyFeedback(it) }
    activate(ENTER_QUICK_SEND, 0L)
  }
  private var shiftHoldPointer: Int? = null
  private val shiftHoldRunnable = Runnable {
    val pointer = shiftHoldPointer ?: return@Runnable
    val state = pointers[pointer] ?: return@Runnable
    if (state.startingCell?.key?.id != SHIFT) return@Runnable
    shiftHoldPointer = null
    state.shiftHoldTriggered = true
    state.startingCell.key.let { playKeyFeedback(it) }
    activate(LANGUAGE, 0L)
  }
  private var twoFingerActive = false
  private var twoFingerMoved = false
  private var twoFingerStartX = 0f
  private var twoFingerStartY = 0f
  private var twoFingerLastX = 0f
  private var twoFingerLastY = 0f
  private var twoFingerDownTime = 0L
  private var spaceScrubEdgeDirection: Boolean? = null
  private val spaceScrubEdgeRunnable = object : Runnable {
    override fun run() {
      val forward = spaceScrubEdgeDirection ?: return
      if (pointers.values.none { it.spaceScrubbing }) {
        spaceScrubEdgeDirection = null
        return
      }
      onSpaceScrub(forward)
      touchHandler.postDelayed(this, SPACE_SCRUB_EDGE_REPEAT_MS)
    }
  }
  private var lastTwoFingerTapMs = -1L
  private val twoFingerTapRunnable = Runnable {
    lastTwoFingerTapMs = -1L
    onTwoFingerGesture(GESTURE_2F_TAP)
  }

  private class PointerState(
    val pointerId: Int,
    val downX: Float,
    val downY: Float,
    val downTime: Long,
    val startingCell: Cell?,
    val method: Int,
    val symbolPage: Boolean,
    val symbolSecondPage: Boolean,
    val touch: VietnameseKeyTouch,
    val pcShift: Boolean,
    var moved: Boolean = false,
    var lastSpoken: Cell? = null,
    var lastX: Float = downX,
    var lastY: Float = downY,
    var deleteRepeated: Boolean = false,
    var enterHoldTriggered: Boolean = false,
    var shiftHoldTriggered: Boolean = false,
    var spaceScrubbing: Boolean = false,
    var spaceScrubAnchorX: Float = downX,
    var consumedByTwoFinger: Boolean = false,
  )

  var typingMethod = 0
    set(value) {
      if (field != value) cancelInput()
      field = value
    }
  var t9DoubleTap = false
    set(value) {
      if (field != value) cancelInput()
      field = value
    }

  private fun effectiveTypingMethod(): Int =
    if (t9Page && t9DoubleTap) DOUBLE_TAP else typingMethod
  var timing = VietnameseKeyboardTiming()
    set(value) {
      if (field != value) cancelInput()
      field = value
    }
  var speakHoveredKeys = false
    set(value) {
      field = value
      if (!value) hoveredKey = null
    }
  var hasCommitAnnouncement: (String) -> Boolean = { false }

  var layoutSetting = LAYOUT_AUTO
    set(value) {
      if (field == value) return
      cancelInput()
      field = value
      rebuildRows()
    }
  var sensorLandscape = false
    set(value) {
      if (field == value) return
      field = value
      if (layoutSetting == LAYOUT_AUTO) {
        cancelInput()
        rebuildRows()
      }
    }
  var sizePortraitPercent = 100
    set(value) {
      val percent = value.coerceIn(50, 150)
      if (field == percent) return
      field = percent
      requestLayout()
    }
  var sizeLandscapePercent = 100
    set(value) {
      val percent = value.coerceIn(50, 150)
      if (field == percent) return
      field = percent
      requestLayout()
    }
  var micEnabled = false
    set(value) {
      if (field == value) return
      cancelInput()
      field = value
      rebuildRows()
    }
  var showLanguageKey = true
    set(value) {
      if (field == value) return
      cancelInput()
      field = value
      rebuildRows()
    }
  var showNumberRow = true
    set(value) {
      if (field == value) return
      cancelInput()
      field = value
      rebuildRows()
    }
  var showSymbolsRow = false
    set(value) {
      if (field == value) return
      cancelInput()
      field = value
      rebuildRows()
    }
  var symbolsRowString = VietnameseKeyboardSymbols.DEFAULT_ROW
    set(value) {
      if (field == value) return
      cancelInput()
      field = value
      rebuildRows()
    }
  var autoCapitalize = true
  var doubleSpacePeriod = true
  var enterQuickSend = false
  var shiftHoldLanguage = false
  var spaceCursorScrub = false
  var spaceScrubThresholdDp = 20
  var twoFingerGestures = false
  var twoFingerDoubleTapEnabled = true
  var onSpaceScrub: (Boolean) -> Unit = {}
  var onTwoFingerGesture: (String) -> Unit = {}
  var vibrateOnKey = false
  var keySound = false
  internal var keyFeedback: VietnameseKeyFeedback = VietnameseKeyFeedback(context)
  var keySounds: KeySounds = KeyboardKeySounds.defaultSounds()
    set(value) {
      field = value
      keyFeedback.setSounds(value)
    }
  var vibrateIntensityPercent: Int = 100

  init {
    ViewCompat.setAccessibilityDelegate(this, keyAccessibility)
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    isFocusable = false
    isFocusableInTouchMode = false
  }

  fun showKeys(
    shifted: Boolean,
    symbols: Boolean,
    telex: Boolean,
    actionLabel: String,
    telexAvailable: Boolean = true,
    t9: Boolean = false,
    symbolSecondPage: Boolean = false,
  ) {
    val effectiveSecondPage = symbols && symbolSecondPage
    val pageChanged = symbolPage != symbols || this.symbolSecondPage != effectiveSecondPage
    val t9Changed = t9Page != t9
    val layoutChanged = isPcLayout() != rowsArePc || isLandscape() != rowsAreLandscape
    val rebuild = rows.isEmpty() || pageChanged || t9Changed || layoutChanged ||
      telexEnabled != telex || this.telexAvailable != telexAvailable || this.actionLabel != actionLabel
    val shiftChanged = this.shifted != shifted
    if (layoutChanged) cancelInput()
    if (pageChanged || t9Changed) {
      firstTaps.clear()
      lastDeleteTapMs = -1
    }
    this.shifted = shifted
    symbolPage = symbols
    this.symbolSecondPage = effectiveSecondPage
    t9Page = t9
    telexEnabled = telex
    this.telexAvailable = telexAvailable
    this.actionLabel = actionLabel
    if (rebuild) rebuildRows() else if (shiftChanged) refreshShiftLabels()
  }

  fun cancelInput(cancelPendingEdits: Boolean = true) {
    if (cancelPendingEdits && pendingKeyDelay > 0) {
      touchHandler.removeCallbacksAndMessages(null)
      pendingKeyDelay = 0
    }
    disarmMicHold()
    disarmEnterHold()
    disarmShiftHold()
    twoFingerActive = false
    twoFingerMoved = false
    spaceScrubEdgeDirection = null
    touchHandler.removeCallbacks(spaceScrubEdgeRunnable)
    lastEnterTapMs = -1L
    lastTwoFingerTapMs = -1L
    touchHandler.removeCallbacks(twoFingerTapRunnable)
    if (micListeningPointer != null) {
      micListeningPointer = null
      micStop()
    }
    pointers.clear()
    firstTaps.clear()
    lastDeleteTapMs = -1
    deleteRepeatPointer = null
    touchHandler.removeCallbacks(deleteRepeatRunnable)
    speechPointer = null
    hoveredKey = null
    val hadShift = shiftHolders.isNotEmpty() || shiftSticky
    shiftHolders.clear()
    shiftSticky = false
    shiftUsed = false
    if (hadShift) refreshShiftLabels() else invalidate()
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val configuration = resources.configuration
    val heightDp = if (isPcLayout()) {
      configuration.screenHeightDp
    } else if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
      (195 * activeSizePercent() / 100f).roundToInt()
    } else {
      (maxOf(240, (configuration.screenHeightDp * 0.48f).roundToInt()) * activeSizePercent() / 100f)
        .roundToInt()
    }
    setMeasuredDimension(
      MeasureSpec.getSize(widthMeasureSpec),
      resolveSize((heightDp * density).roundToInt(), heightMeasureSpec),
    )
  }

  override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
    if (oldWidth > 0 && oldHeight > 0) cancelInput()
    if (isPcLayout() != rowsArePc || isLandscape() != rowsAreLandscape) {
      rebuildRows()
    } else {
      placeKeys()
      keyAccessibility.invalidateRoot()
    }
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    viewTreeObserver.addOnPreDrawListener(reportBeforeDraw)
  }

  override fun onDetachedFromWindow() {
    viewTreeObserver.removeOnPreDrawListener(reportBeforeDraw)
    cancelInput()
    keyFeedback.release()
    super.onDetachedFromWindow()
  }

  public override fun dispatchHoverEvent(event: MotionEvent): Boolean {
    if ((speakHoveredKeys || (t9Page && t9DoubleTap)) && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
      when (event.actionMasked) {
        MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
          val cell = cellAt(event.x, event.y)
          if (hoveredKey != cell?.key) {
            hoveredKey = cell?.key
            announce(cell?.let(::keyLabel).orEmpty())
          }
        }
        MotionEvent.ACTION_HOVER_EXIT -> finishHover(waitsForCommit = false)
      }
    }
    return keyAccessibility.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)
  }

  private fun finishHover(waitsForCommit: Boolean) {
    if (hoveredKey == null) return
    hoveredKey = null
    releaseAnnouncement(waitsForCommit)
  }

  override fun onDraw(canvas: Canvas) {
    canvas.drawColor(backgroundColor)
    val gap = 2 * density
    val corner = 5 * density
    paint.textAlign = Paint.Align.CENTER
    paint.color = Color.WHITE
    selectedKeys.clear()
    pointers.values.mapNotNullTo(selectedKeys) { it.touch.selected }
    for (row in rows) {
      for (cell in row) {
        val bounds = cell.bounds
        val active = cell.key in selectedKeys
        paint.color = if (active) selectionColor else keyColor
        canvas.drawRoundRect(
          bounds.left + gap, bounds.top + gap, bounds.right - gap, bounds.bottom - gap,
          corner, corner, paint,
        )
        paint.color = Color.WHITE
        paint.textSize = cell.textSize
        canvas.drawText(cell.title, bounds.centerX(), cell.baseline, paint)
      }
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    val action = event.actionMasked
    if (action == MotionEvent.ACTION_DOWN) dictationTouch = isTextRecording()
    if (dictationTouch) {
      dictationTapDetector.onTouchEvent(event)
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) dictationTouch = false
      return true
    }
    var moveChanged = true
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && pointers.isNotEmpty()) {
          cancelInput(cancelPendingEdits = false)
        }
        val index = event.actionIndex
        val id = event.getPointerId(index)
        val x = event.getX(index)
        val y = event.getY(index)
        val cell = cellAt(x, y)
        val state = PointerState(
          pointerId = id,
          downX = x,
          downY = y,
          downTime = event.eventTime,
          startingCell = cell,
          method = effectiveTypingMethod(),
          symbolPage = symbolPage,
          symbolSecondPage = symbolSecondPage,
          touch = VietnameseKeyTouch(
            timing.doubleTapMs, configuration.scaledDoubleTapSlop, firstTaps,
          ),
          pcShift = rowsArePc && cell?.key?.id == SHIFT,
        )
        pointers[id] = state
        val key = cell?.key
        if (event.actionMasked == MotionEvent.ACTION_DOWN && state.method != SINGLE_TAP_TO_TYPE &&
          event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) && key != null && isKeyEnabled(key)) {
          onDirectKeyTouchDown()
        }
        if (twoFingerGestures && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN &&
          event.pointerCount == 2) {
          disarmMicHold()
          disarmEnterHold()
          disarmShiftHold()
          spaceScrubEdgeDirection = null
          touchHandler.removeCallbacks(spaceScrubEdgeRunnable)
          deleteRepeatPointer = null
          touchHandler.removeCallbacks(deleteRepeatRunnable)
          twoFingerActive = true
          twoFingerMoved = false
          twoFingerStartX = (event.getX(0) + event.getX(1)) / 2f
          twoFingerStartY = (event.getY(0) + event.getY(1)) / 2f
          twoFingerLastX = twoFingerStartX
          twoFingerLastY = twoFingerStartY
          twoFingerDownTime = event.eventTime
          pointers.values.forEach { it.consumedByTwoFinger = true }
        } else {
          if (key != null) playKeyFeedback(key)
          if (key?.id == DELETE) startDeleteRepeat(state)
          val confirmingSecondTap = key != null &&
            VietnameseKeyTouch.confirmsWithDoubleTap(key, state.method) &&
            state.touch.hasPendingFirstTap(key, x, y, event.eventTime)
          state.touch.start(key, state.method)
          if (state.pcShift) {
            pressShiftPointer(state)
          }
          if (!confirmingSecondTap && cell != null) announceSelected(state, cell)
          if (key?.id == MIC) {
            armMicHold(state)
          } else if (key?.id == ENTER && enterQuickSend &&
            VietnameseKeyTouch.confirmsWithDoubleTap(key, state.method)) {
            armEnterHold(state)
          } else if (key?.id == SHIFT && shiftHoldLanguage && !rowsArePc && !symbolPage) {
            armShiftHold(state)
          }
        }
      }
      MotionEvent.ACTION_MOVE -> {
        moveChanged = false
        if (twoFingerActive && event.pointerCount >= 2) {
          val avgX = (event.getX(0) + event.getX(1)) / 2f
          val avgY = (event.getY(0) + event.getY(1)) / 2f
          twoFingerLastX = avgX
          twoFingerLastY = avgY
          val dx = avgX - twoFingerStartX
          val dy = avgY - twoFingerStartY
          if (kotlin.math.hypot(dx.toDouble(), dy.toDouble()) >= 24f * density) {
            twoFingerMoved = true
          }
        }
        for (index in 0 until event.pointerCount) {
          val state = pointers[event.getPointerId(index)] ?: continue
          val x = event.getX(index)
          val y = event.getY(index)
          state.lastX = x
          state.lastY = y
          if (state.consumedByTwoFinger) continue
          if (state.pointerId == micHoldPointer && movedBeyondSlop(state, x, y)) disarmMicHold()
          if (state.pointerId == enterHoldPointer && movedBeyondSlop(state, x, y)) disarmEnterHold()
          if (state.pointerId == shiftHoldPointer && movedBeyondSlop(state, x, y)) disarmShiftHold()
          if (spaceCursorScrub && state.startingCell?.key?.id == " " &&
            (!state.symbolPage && !state.symbolSecondPage)) {
            val stepPx = spaceScrubThresholdDp.coerceAtLeast(8) * density
            val dx = x - state.downX
            val dy = y - state.downY
            if (!state.spaceScrubbing && kotlin.math.abs(dx) >= stepPx &&
              (kotlin.math.abs(dx) > kotlin.math.abs(dy) || kotlin.math.abs(dy) <= stepPx * 2f)) {
              state.spaceScrubbing = true
              state.spaceScrubAnchorX = state.downX
              state.moved = true
            }
            if (state.spaceScrubbing) {
              while (x - state.spaceScrubAnchorX >= stepPx) {
                state.spaceScrubAnchorX += stepPx
                onSpaceScrub(true)
              }
              while (state.spaceScrubAnchorX - x >= stepPx) {
                state.spaceScrubAnchorX -= stepPx
                onSpaceScrub(false)
              }
              val spaceBounds = state.startingCell.bounds
              val edgeMargin = 24f * density
              val edgeDir = when {
                x >= width - edgeMargin || x > spaceBounds.right -> true
                x <= edgeMargin || x < spaceBounds.left -> false
                else -> null
              }
              if (edgeDir != spaceScrubEdgeDirection) {
                spaceScrubEdgeDirection = edgeDir
                touchHandler.removeCallbacks(spaceScrubEdgeRunnable)
                if (edgeDir != null) {
                  touchHandler.postDelayed(spaceScrubEdgeRunnable, SPACE_SCRUB_EDGE_REPEAT_MS)
                }
              }
              continue
            }
          }
          if (!state.pcShift && (state.symbolPage != symbolPage || state.symbolSecondPage != symbolSecondPage)) continue
          if (movedBeyondSlop(state, x, y)) state.moved = true
          if (state.pcShift) continue
          val cell = cellAt(x, y)
          if (cell?.key != state.touch.selected) {
            moveChanged = true
            state.moved = true
            state.touch.explore(cell?.key)
            announceSelected(state, cell)
          }
        }
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
        val index = event.actionIndex
        val state = pointers.remove(event.getPointerId(index))
        if (state != null) {
          stopDeleteRepeat(state.pointerId)
          if (state.pointerId == enterHoldPointer) disarmEnterHold()
          if (state.pointerId == shiftHoldPointer) disarmShiftHold()
          val x = event.getX(index)
          val y = event.getY(index)
          val cell = cellAt(x, y)
          if (state.consumedByTwoFinger) {
            if (twoFingerActive && pointers.isEmpty()) {
              twoFingerActive = false
              val dx = twoFingerLastX - twoFingerStartX
              val dy = twoFingerLastY - twoFingerStartY
              if (twoFingerMoved) {
                val gesture = if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                  if (dx >= 0f) GESTURE_2F_RIGHT else GESTURE_2F_LEFT
                } else {
                  if (dy >= 0f) GESTURE_2F_DOWN else GESTURE_2F_UP
                }
                onTwoFingerGesture(gesture)
              } else if (event.eventTime - twoFingerDownTime <= maxOf(timing.tapHoldMs, 400L)) {
                if (twoFingerDoubleTapEnabled &&
                  lastTwoFingerTapMs >= 0 &&
                  event.eventTime - lastTwoFingerTapMs <= timing.doubleTapMs) {
                  touchHandler.removeCallbacks(twoFingerTapRunnable)
                  lastTwoFingerTapMs = -1L
                  onTwoFingerGesture(GESTURE_2F_DOUBLE_TAP)
                } else if (twoFingerDoubleTapEnabled) {
                  lastTwoFingerTapMs = event.eventTime
                  touchHandler.postDelayed(twoFingerTapRunnable, timing.doubleTapMs)
                } else {
                  onTwoFingerGesture(GESTURE_2F_TAP)
                }
              }
            }
          } else if (state.enterHoldTriggered || state.shiftHoldTriggered || state.spaceScrubbing) {
            if (state.spaceScrubbing) {
              spaceScrubEdgeDirection = null
              touchHandler.removeCallbacks(spaceScrubEdgeRunnable)
            }
            finishAnnouncement(state, cell)
          } else {
          val micKey = state.startingCell?.key?.id == MIC
          val tap = !state.moved && !movedBeyondSlop(state, x, y) &&
            event.eventTime - state.downTime <= timing.tapHoldMs &&
            cell?.key == state.startingCell?.key
          if (micKey) {
            finishMicHold(state)
            finishAnnouncement(state, cell)
          } else if (state.pcShift) {
            releaseShiftPointer(state, tap)
            finishAnnouncement(state, cell)
          } else if (state.symbolPage == symbolPage && state.symbolSecondPage == symbolSecondPage) {
            if (cell?.key != state.touch.selected) {
              state.touch.explore(cell?.key)
              announceSelected(state, cell)
            }
            val key = state.touch.release(cell?.key, state.method, x, y, event.eventTime, tap)
            finishAnnouncement(state, cell, waitsForCommit = key != null && hasCommitAnnouncement(key.id))
            if (key != null && !state.deleteRepeated) {
              submitReleasedKey(key, state.method, event.eventTime, state.pointerId)
            }
          }
          }
        }
      }
      MotionEvent.ACTION_CANCEL -> {
        cancelInput(cancelPendingEdits = false)
        announce("")
      }
    }
    if (moveChanged) invalidate()
    return true
  }

  private fun isLandscape(): Boolean =
    resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
      (layoutSetting == LAYOUT_AUTO && sensorLandscape)

  private fun isPcLayout(): Boolean =
    layoutSetting == LAYOUT_PC || (layoutSetting == LAYOUT_AUTO && isLandscape())

  private fun activeSizePercent(): Int =
    if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
      sizeLandscapePercent
    } else {
      sizePortraitPercent
    }

  private fun textScalePercent(): Int = if (rowsArePc) 100 else activeSizePercent()

  @VisibleForTesting
  internal fun keyTextSizeSp(keyId: String): Float {
    val cell = rows.flatten().firstOrNull { it.key.id == keyId } ?: return 0f
    return cell.textSize / density
  }

  private fun isShiftHeld(): Boolean = shiftHolders.isNotEmpty()

  private fun isShiftActive(): Boolean = shifted || isShiftHeld() || shiftSticky

  private fun movedBeyondSlop(state: PointerState, x: Float, y: Float): Boolean =
    abs(x - state.downX) > configuration.scaledTouchSlop ||
      abs(y - state.downY) > configuration.scaledTouchSlop

  private fun armMicHold(state: PointerState) {
    disarmMicHold()
    micHoldPointer = state.pointerId
    touchHandler.postDelayed(micHoldRunnable, MIC_HOLD_MS)
  }

  private fun armEnterHold(state: PointerState) {
    disarmEnterHold()
    enterHoldPointer = state.pointerId
    touchHandler.postDelayed(enterHoldRunnable, timing.tapHoldMs)
  }

  private fun disarmEnterHold() {
    enterHoldPointer = null
    touchHandler.removeCallbacks(enterHoldRunnable)
  }

  private fun armShiftHold(state: PointerState) {
    disarmShiftHold()
    shiftHoldPointer = state.pointerId
    touchHandler.postDelayed(shiftHoldRunnable, timing.tapHoldMs)
  }

  private fun disarmShiftHold() {
    shiftHoldPointer = null
    touchHandler.removeCallbacks(shiftHoldRunnable)
  }

  private fun disarmMicHold() {
    micHoldPointer = null
    touchHandler.removeCallbacks(micHoldRunnable)
  }

  private fun finishMicHold(state: PointerState) {
    disarmMicHold()
    if (micListeningPointer == state.pointerId) {
      micListeningPointer = null
      micStop()
    }
  }

  private fun pressShiftPointer(state: PointerState) {
    val wasHeld = isShiftHeld()
    if (!wasHeld) {
      shiftUsed = false
      shiftSticky = false
    }
    shiftHolders.add(state.pointerId)
    refreshShiftLabels()
  }

  private fun releaseShiftPointer(state: PointerState, tap: Boolean) {
    shiftHolders.remove(state.pointerId)
    if (shiftHolders.isNotEmpty()) return
    shiftSticky = !shiftUsed && tap
    shiftUsed = false
    refreshShiftLabels()
  }

  private fun rebuildRows() {
    val pc = isPcLayout()
    val landscape = isLandscape()
    val layoutChanged = pc != rowsArePc || landscape != rowsAreLandscape
    rowsArePc = pc
    rowsAreLandscape = landscape
    val newRows = buildRows()
    var previous: Cell? = null
    val newCells = newRows.flatten().associateBy { cell ->
      val id = virtualId(cell.key)
      previous?.nextVirtualId = id
      previous = cell
      id
    }
    val focusedId = keyAccessibility.accessibilityFocusedVirtualViewId
    if (focusedId != ExploreByTouchHelper.INVALID_ID && focusedId !in newCells) {
      keyAccessibility.getAccessibilityNodeProvider(this)?.performAction(
        focusedId, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null,
      )
    }
    rows = newRows
    virtualCells = newCells
    placeKeys()
    keyAccessibility.invalidateRoot()
    if (layoutChanged) requestLayout()
    invalidate()
  }

  /**
   * Short vibration and/or keypress tone for a touch-down that landed on a key.
   * Runs on the local vibrator and tone generator only, never through speech,
   * so it still fires while Meridian is muted, paused, or off.
   */
  private fun playKeyFeedback(key: VietnameseKeyTouch.Key, vibrate: Boolean = vibrateOnKey) {
    if (key.id == MIC) return
    if (!vibrate && !keySound) return
    val slot = when (key.id) {
      " " -> KeyboardKeySounds.Slot.SPACE
      DELETE -> KeyboardKeySounds.Slot.DELETE
      ENTER -> KeyboardKeySounds.Slot.ENTER
      else -> KeyboardKeySounds.Slot.NORMAL
    }
    keyFeedback.play(vibrate, keySound, keySounds[slot], vibrateIntensityPercent)
  }

  private fun submitReleasedKey(key: VietnameseKeyTouch.Key, method: Int, releasedAt: Long, pointerId: Int) {
    if (!isKeyEnabled(key) || (rowsArePc && key.id == SHIFT)) return
    val id = resolveKey(key)
    val targetId = when (id) {
      DELETE -> {
        lastEnterTapMs = -1L
        deleteTapId(releasedAt, method, pointerId)
      }
      ENTER -> {
        lastDeleteTapMs = -1L
        enterTapId(releasedAt, method, pointerId)
      }
      else -> {
        lastDeleteTapMs = -1L
        lastEnterTapMs = -1L
        id
      }
    }
    val delay = when (method) {
      SINGLE_TAP_TO_TYPE -> 100L
      DIRECT_SILENT_TYPING -> timing.directInputMs
      else -> 0L
    }
    if (delay == 0L) {
      activate(targetId, releasedAt)
      return
    }
    pendingKeyDelay++
    touchHandler.postDelayed({
      pendingKeyDelay--
      activate(targetId, releasedAt)
    }, delay)
  }

  private fun enterTapId(eventMs: Long, method: Int, pointerId: Int): String {
    if (!enterQuickSend || VietnameseKeyTouch.confirmsWithDoubleTap(VietnameseKeyTouch.Key(ENTER), method)) {
      lastEnterTapMs = -1L
      return ENTER
    }
    val doubleTap = lastEnterTapMs >= 0 && eventMs - lastEnterTapMs in 0..timing.doubleTapMs &&
      pointers.values.none {
        it.pointerId != pointerId && it.startingCell?.key?.id == ENTER
      }
    lastEnterTapMs = if (doubleTap) -1L else eventMs
    return if (doubleTap) ENTER_QUICK_SEND else ENTER
  }

  private fun deleteTapId(eventMs: Long, method: Int, pointerId: Int): String {
    if (VietnameseKeyTouch.confirmsWithDoubleTap(VietnameseKeyTouch.Key(DELETE), method)) {
      lastDeleteTapMs = -1
      return DELETE
    }
    val doubleTap = lastDeleteTapMs >= 0 && eventMs - lastDeleteTapMs in 0..timing.doubleTapMs &&
      pointers.values.none {
        it.pointerId != pointerId && it.startingCell?.key?.id == DELETE
      }
    lastDeleteTapMs = if (doubleTap) -1 else eventMs
    return if (doubleTap) DELETE_WORD else DELETE
  }

  private fun startDeleteRepeat(state: PointerState) {
    if (deleteRepeatPointer != null) return
    deleteRepeatPointer = state.pointerId
    deleteRepeatIntervalMs = DELETE_REPEAT_START_INTERVAL_MS
    touchHandler.postDelayed(deleteRepeatRunnable, timing.tapHoldMs)
  }

  private fun stopDeleteRepeat(pointerId: Int) {
    if (deleteRepeatPointer != pointerId) return
    deleteRepeatPointer = null
    touchHandler.removeCallbacks(deleteRepeatRunnable)
  }

  private fun repeatDelete() {
    val pointerId = deleteRepeatPointer ?: return
    val state = pointers[pointerId] ?: return
    val key = state.touch.selected
    if (key?.id != DELETE || cellAt(state.lastX, state.lastY)?.key?.id != DELETE) {
      deleteRepeatPointer = null
      return
    }
    state.deleteRepeated = true
    lastDeleteTapMs = -1
    releaseAnnouncement(true)
    if (!isKeyEnabled(key) || !activate(DELETE, 0)) {
      deleteRepeatPointer = null
      return
    }
    playKeyFeedback(key)
    deleteRepeatIntervalMs = nextDeleteRepeatIntervalMs(deleteRepeatIntervalMs)
    touchHandler.postDelayed(deleteRepeatRunnable, deleteRepeatIntervalMs)
  }

  private fun resolveKey(key: VietnameseKeyTouch.Key): String {
    val id = effectiveId(key)
    if (rowsArePc && isShiftHeld() && id != key.id) shiftUsed = true
    if (shiftSticky && !isShiftHeld() && id != key.id) {
      shiftSticky = false
      refreshShiftLabels()
    }
    return id
  }

  private fun effectiveId(key: VietnameseKeyTouch.Key): String {
    if (!rowsArePc || !isShiftActive()) return key.id
    if (key.id.length == 1) {
      val symbol = SHIFT_SYMBOLS[key.id.single()]
      if (symbol != null) return symbol
      val letter = key.id.single()
      if (letter.isLetter()) return letter.uppercaseChar().toString()
    }
    return key.id
  }

  private fun announceSelected(state: PointerState, cell: Cell?) {
    if (cell === state.lastSpoken && (cell == null || speechPointer == state.pointerId)) return
    state.lastSpoken = cell
    if (cell != null) {
      speechPointer = state.pointerId
      announce(keyLabel(cell))
    } else if (speechPointer == state.pointerId) {
      speechPointer = null
      announce("")
    }
  }

  private fun finishAnnouncement(state: PointerState, cell: Cell?, waitsForCommit: Boolean = false) {
    if (cell == null) {
      announceSelected(state, null)
    } else if (speechPointer == state.pointerId || speechPointer == null) {
      releaseAnnouncement(waitsForCommit)
    }
    if (speechPointer == state.pointerId) speechPointer = null
  }

  private fun isKeyEnabled(key: VietnameseKeyTouch.Key): Boolean =
    isEnabled && (key.id != LANGUAGE || telexAvailable)

  private fun keyLabel(cell: Cell): String = spokenTitle(cell)

  private fun spokenTitle(cell: Cell): String = when (cell.key.id) {
    SHIFT -> if (symbolPage) {
      context.getString(
        if (symbolSecondPage) R.string.vietnamese_ime_symbols_page_1
        else R.string.vietnamese_ime_symbols_page_2,
      )
    } else if (rowsArePc) context.getString(R.string.vietnamese_ime_uppercase)
      else if (shifted) context.getString(R.string.vietnamese_ime_lowercase)
      else context.getString(R.string.vietnamese_ime_uppercase)
    SYMBOLS -> context.getString(R.string.vietnamese_ime_symbols)
    LETTERS -> context.getString(R.string.vietnamese_ime_letters)
    LANGUAGE -> context.getString(
      if (telexEnabled) R.string.vietnamese_ime_switch_to_english
      else R.string.vietnamese_ime_switch_to_vietnamese,
    )
    DELETE -> context.getString(R.string.vietnamese_ime_delete)
    HIDE -> context.getString(R.string.vietnamese_ime_hide)
    MIC -> context.getString(R.string.vietnamese_ime_voice_input)
    else -> cell.title
  }

  private fun virtualId(key: VietnameseKeyTouch.Key): Int =
    virtualIds.getOrPut(if (key.id == LETTERS) SYMBOLS else key.id) { virtualIds.size }

  private inner class KeyAccessibility : ExploreByTouchHelper(this@VietnameseKeyboardView) {
    override fun getVirtualViewAt(x: Float, y: Float): Int =
      cellAt(x, y)?.let { virtualId(it.key) } ?: INVALID_ID

    override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
      if (width > 0 && height > 0) virtualViewIds.addAll(virtualCells.keys)
    }

    override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
      val cell = virtualCells[id]
      if (cell == null) {
        node.text = " "
        node.isEnabled = false
        node.setBoundsInParent(Rect())
        return
      }
      val key = cell.key
      node.text = keyName(keyLabel(cell))
      node.className = Button::class.java.name
      node.isEnabled = isKeyEnabled(key)
      node.setTextEntryKey(key.id.length == 1)
      if (key.editorAction) node.viewIdResourceName = context.packageName + IME_ACTION_KEY_ID_SUFFIX
      node.setScreenReaderFocusable(true)
      node.isClickable = node.isEnabled
      if (node.isEnabled) node.addAction(AccessibilityNodeInfo.ACTION_CLICK)
      if (key.id == SHIFT) {
        node.isCheckable = true
        node.isChecked = isShiftActive()
      }
      val bounds = Rect()
      cell.bounds.round(bounds)
      node.setBoundsInParent(bounds)
      if (cell.nextVirtualId != INVALID_ID) {
        node.setTraversalBefore(this@VietnameseKeyboardView, cell.nextVirtualId)
      }
    }

    override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
      if (action != AccessibilityNodeInfo.ACTION_CLICK) return false
      val key = virtualCells[id]?.key ?: return false
      if (!isKeyEnabled(key)) return false
      lastDeleteTapMs = -1
      finishHover(hasCommitAnnouncement(key.id))
      if (rowsArePc && key.id == SHIFT) {
        shiftSticky = !shiftSticky
        refreshShiftLabels()
      } else if (!activate(resolveKey(key), 0)) {
        return false
      }
      playKeyFeedback(key, vibrate = false)
      sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
      return true
    }
  }

  private fun cellAt(x: Float, y: Float): Cell? {
    val cx = if (x == width.toFloat()) x - 0.5f else x
    val cy = if (y == height.toFloat()) y - 0.5f else y
    for (row in rows) {
      if (row.isEmpty()) continue
      if (rowsArePc) {
        if (cx < row.first().bounds.left || cx >= row.first().bounds.right) continue
      } else if (cy < row.first().bounds.top || cy >= row.first().bounds.bottom) continue
      for (cell in row) if (cell.bounds.contains(cx, cy)) return cell
    }
    return null
  }

  private fun placeKeys() {
    if (rowsArePc) {
      val columnWidth = if (rows.isEmpty()) 0f else width.toFloat() / rows.size
      rows.forEachIndexed { index, column ->
        val totalWeight = column.sumOf { it.weight.toDouble() }.toFloat()
        val unit = height / totalWeight
        var top = (height - totalWeight * unit) / 2
        for ((cellIndex, cell) in column.withIndex()) {
          val bottom = top + cell.weight * unit
          cell.bounds.set(
            index * columnWidth,
            if (cellIndex == 0) 0f else top,
            (index + 1) * columnWidth,
            if (cellIndex == column.lastIndex) height.toFloat() else bottom,
          )
          measureTitle(cell, displayTitle(cell))
          top = bottom
        }
      }
      return
    }
    val rowHeight = if (rows.isEmpty()) 0f else height.toFloat() / rows.size
    rows.forEachIndexed { index, row ->
      val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat()
      val unit = width / totalWeight
      var left = (width - totalWeight * unit) / 2
      for ((cellIndex, cell) in row.withIndex()) {
        val right = left + cell.weight * unit
        cell.bounds.set(
          if (cellIndex == 0) 0f else left,
          index * rowHeight,
          if (cellIndex == row.lastIndex) width.toFloat() else right,
          (index + 1) * rowHeight,
        )
        measureTitle(cell, displayTitle(cell))
        left = right
      }
    }
  }

  private fun measureTitle(cell: Cell, title: String) {
    cell.title = title
    paint.textSize = (if (title.length > 4) 13 else 18) * density * textScalePercent() / 100f
    val available = cell.bounds.width() - 6 * density
    val textWidth = paint.measureText(title)
    if (available > 0 && textWidth > available) paint.textSize *= available / textWidth
    cell.textSize = paint.textSize
    cell.baseline = cell.bounds.centerY() - (paint.ascent() + paint.descent()) / 2
  }

  private fun displayTitle(cell: Cell): String {
    if (cell.key.id == SHIFT) {
      if (symbolPage) return if (symbolSecondPage) "1/2" else "=\\<"
      return if (isShiftActive()) "⇧" else "↑"
    }
    val key = cell.key.id.singleOrNull() ?: return cell.baseTitle
    if (!isShiftActive()) return cell.baseTitle
    if (rowsArePc) SHIFT_SYMBOLS[key]?.let { return it }
    return if (key.isLetter()) key.uppercaseChar().toString() else cell.baseTitle
  }

  private fun refreshShiftLabels() {
    for (row in rows) {
      for (cell in row) {
        val title = displayTitle(cell)
        if (title != cell.title) measureTitle(cell, title)
      }
    }
    keyAccessibility.invalidateRoot()
    invalidate()
  }

  private fun buildRows(): List<List<Cell>> {
    if (t9Page) return buildT9Rows()
    val digits = characters("1234567890")
    val first = characters(
      when {
        !symbolPage -> "qwertyuiop"
        symbolSecondPage -> VietnameseKeyboardSymbols.SYMBOL_PAGE_2_ROW_1
        else -> VietnameseKeyboardSymbols.SYMBOL_PAGE_1_ROW_1
      },
    )
    val second = characters(
      when {
        !symbolPage -> "asdfghjkl"
        symbolSecondPage -> VietnameseKeyboardSymbols.SYMBOL_PAGE_2_ROW_2
        else -> VietnameseKeyboardSymbols.SYMBOL_PAGE_1_ROW_2
      },
    )
    val third = characters(
      when {
        !symbolPage -> "zxcvbnm"
        symbolSecondPage -> VietnameseKeyboardSymbols.SYMBOL_PAGE_2_ROW_3
        else -> VietnameseKeyboardSymbols.SYMBOL_PAGE_1_ROW_3
      },
    )
    val pc = rowsArePc
    val shiftTitle = if (symbolPage) (if (symbolSecondPage) "1/2" else "=\\<") else "↑"
    val shift = function(SHIFT, shiftTitle, if (pc) 2.0f else 1.4f)
    val delete = function(DELETE, "⌫", if (pc) 1.0f else 1.6f)
    val thirdRow = listOf(shift) + third + delete
    val bottom = listOfNotNull(
      if (symbolPage) function(LETTERS, "ABC", 1.3f) else function(SYMBOLS, "123", 1.3f),
      function(LANGUAGE, if (telexEnabled) "VI" else "EN", 1.1f).takeIf { showLanguageKey },
      characters(",").single(),
      Cell(VietnameseKeyTouch.Key(" "),
        context.getString(R.string.vietnamese_ime_space), if (pc) 6.5f else 3.2f),
      function(HIDE, "⌄", 1.1f).takeIf { pc || rowsAreLandscape },
      characters(".").single(),
      function(MIC, context.getString(R.string.vietnamese_ime_voice_input), 1.1f)
        .takeIf { micEnabled },
      Cell(VietnameseKeyTouch.Key(ENTER, editorAction = true), actionLabel, 1.3f),
    )
    val symbolsRow = if (showSymbolsRow && !symbolPage) characters(symbolsRowString) else null
    val digitsRow = if (showNumberRow || symbolPage) digits else null
    return if (pc) {
      val digitsColumn = digitsRow?.let { it + delete }
      val bottomColumn = if (digitsColumn == null) bottom + delete else bottom
      listOfNotNull(bottomColumn, third + shift, second, first, digitsColumn, symbolsRow)
    } else {
      listOfNotNull(symbolsRow, digitsRow, first, second, thirdRow, bottom)
    }
  }

  private fun buildT9Rows(): List<List<Cell>> {
    val first = t9Digits("123")
    val second = t9Digits("456")
    val third = t9Digits("789")
    val fourth = characters("*") + t9Digits("0") + characters("#")
    val bottom = listOf(
      function(LETTERS, "ABC", 1.3f),
      function(DELETE, "⌫", 1.6f),
      characters("+").single(),
      Cell(VietnameseKeyTouch.Key(ENTER, editorAction = true), actionLabel, 1.3f),
    )
    return if (rowsArePc) listOf(bottom, fourth, third, second, first)
    else listOf(first, second, third, fourth, bottom)
  }

  private fun t9Digits(text: String): List<Cell> =
    text.map { letter ->
      val key = letter.toString()
      Cell(VietnameseKeyTouch.Key(key, textEntry = true), key)
    }

  private fun characters(text: String): List<Cell> =
    text.map { letter ->
      val key = letter.toString()
      Cell(VietnameseKeyTouch.Key(key, textEntry = letter.isLetter()), key)
    }

  private fun function(id: String, title: String, weight: Float): Cell =
    Cell(VietnameseKeyTouch.Key(id), title, weight)

  companion object {
    const val SHIFT = "shift"
    const val DELETE = "delete"
    const val DELETE_WORD = "delete_word"
    const val ENTER = "enter"
    const val ENTER_QUICK_SEND = "enter_quick_send"
    const val GESTURE_2F_TAP = "2f_tap"
    const val GESTURE_2F_DOUBLE_TAP = "2f_double_tap"
    const val GESTURE_2F_UP = "2f_up"
    const val GESTURE_2F_DOWN = "2f_down"
    const val GESTURE_2F_LEFT = "2f_left"
    const val GESTURE_2F_RIGHT = "2f_right"
    const val SYMBOLS = "symbols"
    const val LETTERS = "letters"
    const val LANGUAGE = "language"
    const val HIDE = "hide"
    const val MIC = "mic"
    const val LAYOUT_PHONE = "phone"
    const val LAYOUT_PC = "pc"
    const val LAYOUT_AUTO = "auto"

    private const val MIC_HOLD_MS = 1000L

    private val SHIFT_SYMBOLS = mapOf(
      '1' to "!", '2' to "@", '3' to "#", '4' to "$", '5' to "%",
      '6' to "^", '7' to "&", '8' to "*", '9' to "(", '0' to ")",
    )

    private const val DELETE_REPEAT_START_INTERVAL_MS = 120L
    private const val DELETE_REPEAT_MIN_INTERVAL_MS = 40L
    private const val SPACE_SCRUB_EDGE_REPEAT_MS = 110L
    private const val DELETE_REPEAT_SHRINK_PERCENT = 85L

    internal fun nextDeleteRepeatIntervalMs(currentMs: Long): Long =
      maxOf(DELETE_REPEAT_MIN_INTERVAL_MS, currentMs * DELETE_REPEAT_SHRINK_PERCENT / 100)
  }
}
