package com.google.android.accessibility.talkback.remotecontrol

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import com.google.android.accessibility.talkback.TalkBackService
import kotlin.math.abs
import kotlin.math.hypot

object RemoteTouchOverlay {
  private const val TAG = "RemoteTouchOverlay"
  private const val EXPLORE_HOLD_MS = 200L
  private const val EXPLORE_THROTTLE_MS = 28L
  private const val DOUBLE_TAP_TIMEOUT_MS = 350L
  private const val TAP_MAX_DURATION_MS = 280L
  private const val SPLIT_TAP_MAX_DURATION_MS = 300L
  private const val MULTI_TAP_TIMEOUT_MS = 280L
  private const val LONG_PRESS_MS = 450L

  private val mainHandler = Handler(Looper.getMainLooper())
  private var overlayView: View? = null
  private var windowManager: WindowManager? = null

  fun sync(context: Context, active: Boolean) {
    mainHandler.post {
      if (active) {
        show()
      } else {
        hideNow()
      }
    }
  }

  private fun show() {
    val service = TalkBackService.getInstance()
    if (service == null) {
      Log.w(TAG, "Cannot show RemoteTouchOverlay: TalkBackService not running")
      return
    }
    if (overlayView != null) {
      service.setRemoteTouchCaptureActive(true)
      return
    }
    val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
    val view = TouchCaptureView(service).apply {
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
      WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
    } else {
      @Suppress("DEPRECATION")
      WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY
    }
    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.MATCH_PARENT,
      WindowManager.LayoutParams.MATCH_PARENT,
      type,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
      PixelFormat.TRANSLUCENT,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      params.layoutInDisplayCutoutMode =
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    try {
      wm.addView(view, params)
      overlayView = view
      windowManager = wm
      service.setRemoteTouchCaptureActive(true)
    } catch (e: Throwable) {
      Log.e(TAG, "Failed to add RemoteTouchOverlay", e)
    }
  }

  fun hideNow() {
    val view = overlayView
    val wm = windowManager
    overlayView = null
    windowManager = null
    if (view != null) {
      runCatching { wm?.removeViewImmediate(view) }
    }
    TalkBackService.getInstance()?.setRemoteTouchCaptureActive(false)
  }

  internal fun computeCentroid(xs: FloatArray, ys: FloatArray): Pair<Float, Float> {
    if (xs.isEmpty() || ys.isEmpty()) return Pair(0f, 0f)
    val count = minOf(xs.size, ys.size)
    var sx = 0f
    var sy = 0f
    for (i in 0 until count) {
      sx += xs[i]
      sy += ys[i]
    }
    return Pair(sx / count, sy / count)
  }

  internal fun classifyMultiFingerTap(pointers: Int, tapCount: Int, isHold: Boolean): Int {
    if (isHold && tapCount >= 2) {
      return when (pointers) {
        2 -> AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP_AND_HOLD
        3 -> AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP_AND_HOLD
        4 -> AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP_AND_HOLD
        else -> 0
      }
    }
    return when (pointers) {
      2 -> when (tapCount) {
        1 -> AccessibilityService.GESTURE_2_FINGER_SINGLE_TAP
        2 -> AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP
        3 -> AccessibilityService.GESTURE_2_FINGER_TRIPLE_TAP
        else -> 0
      }
      3 -> when (tapCount) {
        1 -> AccessibilityService.GESTURE_3_FINGER_SINGLE_TAP
        2 -> AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP
        3 -> AccessibilityService.GESTURE_3_FINGER_TRIPLE_TAP
        else -> 0
      }
      4 -> when (tapCount) {
        1 -> AccessibilityService.GESTURE_4_FINGER_SINGLE_TAP
        2 -> AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP
        3 -> AccessibilityService.GESTURE_4_FINGER_TRIPLE_TAP
        else -> 0
      }
      else -> 0
    }
  }

  internal fun classifyMultiFingerSwipe(pointers: Int, dx: Float, dy: Float): Int {
    val dir = dominantDir(dx, dy)
    return when (pointers) {
      2 -> when (dir) {
        1 -> AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT
        2 -> AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT
        3 -> AccessibilityService.GESTURE_2_FINGER_SWIPE_UP
        4 -> AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN
        else -> 0
      }
      3 -> when (dir) {
        1 -> AccessibilityService.GESTURE_3_FINGER_SWIPE_LEFT
        2 -> AccessibilityService.GESTURE_3_FINGER_SWIPE_RIGHT
        3 -> AccessibilityService.GESTURE_3_FINGER_SWIPE_UP
        4 -> AccessibilityService.GESTURE_3_FINGER_SWIPE_DOWN
        else -> 0
      }
      4 -> when (dir) {
        1 -> AccessibilityService.GESTURE_4_FINGER_SWIPE_LEFT
        2 -> AccessibilityService.GESTURE_4_FINGER_SWIPE_RIGHT
        3 -> AccessibilityService.GESTURE_4_FINGER_SWIPE_UP
        4 -> AccessibilityService.GESTURE_4_FINGER_SWIPE_DOWN
        else -> 0
      }
      else -> 0
    }
  }

  internal fun dominantDir(dx: Float, dy: Float): Int {
    return if (abs(dx) >= abs(dy)) {
      if (dx < 0) 1 else 2
    } else {
      if (dy < 0) 3 else 4
    }
  }

  internal fun classifySingleSwipe(
    firstDir: Int,
    dx: Float,
    dy: Float,
    turnDx: Float,
    turnDy: Float,
    angleTurnThreshold: Float,
  ): Int {
    if (firstDir != 0) {
      val secondDist = hypot(turnDx.toDouble(), turnDy.toDouble()).toFloat()
      if (secondDist >= angleTurnThreshold) {
        val secondDir = dominantDir(turnDx, turnDy)
        if (secondDir != firstDir) {
          return when (firstDir to secondDir) {
            1 to 2 -> AccessibilityService.GESTURE_SWIPE_LEFT_AND_RIGHT
            2 to 1 -> AccessibilityService.GESTURE_SWIPE_RIGHT_AND_LEFT
            3 to 4 -> AccessibilityService.GESTURE_SWIPE_UP_AND_DOWN
            4 to 3 -> AccessibilityService.GESTURE_SWIPE_DOWN_AND_UP
            1 to 3 -> AccessibilityService.GESTURE_SWIPE_LEFT_AND_UP
            1 to 4 -> AccessibilityService.GESTURE_SWIPE_LEFT_AND_DOWN
            2 to 3 -> AccessibilityService.GESTURE_SWIPE_RIGHT_AND_UP
            2 to 4 -> AccessibilityService.GESTURE_SWIPE_RIGHT_AND_DOWN
            3 to 1 -> AccessibilityService.GESTURE_SWIPE_UP_AND_LEFT
            3 to 2 -> AccessibilityService.GESTURE_SWIPE_UP_AND_RIGHT
            4 to 1 -> AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT
            4 to 2 -> AccessibilityService.GESTURE_SWIPE_DOWN_AND_RIGHT
            else -> 0
          }
        }
      }
    }
    return when (dominantDir(dx, dy)) {
      1 -> AccessibilityService.GESTURE_SWIPE_LEFT
      2 -> AccessibilityService.GESTURE_SWIPE_RIGHT
      3 -> AccessibilityService.GESTURE_SWIPE_UP
      4 -> AccessibilityService.GESTURE_SWIPE_DOWN
      else -> 0
    }
  }

  private class TouchCaptureView(context: Context) : View(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat().coerceAtLeast(18f)
    private val swipeThreshold = touchSlop * 2.4f
    private val angleTurnThreshold = touchSlop * 2.0f
    private val doubleTapSlop = touchSlop * 5.0f

    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var maxPointers = 0
    private var exploring = false
    private var lastExploreSentAt = 0L
    private var lastExploreNx = -1f
    private var lastExploreNy = -1f

    private var firstDir = 0
    private var turnX = 0f
    private var turnY = 0f

    private var lastTapUpTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var isSecondTap = false
    private var doubleTapHoldFired = false

    private var hasPendingSingleTapExplore = false
    private var pendingExploreX = 0f
    private var pendingExploreY = 0f

    private var splitTapPending = false
    private var splitTapConsumed = false
    private var splitTapPointerId = -1
    private var splitTapDownTime = 0L
    private var splitTapDownX = 0f
    private var splitTapDownY = 0f

    private var multiCentroidInitialized = false
    private var multiStartX = 0f
    private var multiStartY = 0f
    private var multiLastX = 0f
    private var multiLastY = 0f

    private var pendingMultiTapPointers = 0
    private var pendingMultiTapCount = 0
    private var pendingMultiTapLastUpTime = 0L
    private var multiTapHoldFired = false

    private val exploreRunnable = Runnable {
      if (maxPointers == 1 && !exploring && !isSecondTap && firstDir == 0) {
        val dist = hypot((lastX - downX).toDouble(), (lastY - downY).toDouble()).toFloat()
        if (dist < swipeThreshold) {
          commitPendingMultiTap()
          cancelPendingSingleTapExplore()
          exploring = true
          sendExploreIfReady(lastX, lastY, force = true)
        }
      }
    }

    private val pendingSingleTapExploreRunnable = Runnable {
      if (hasPendingSingleTapExplore) {
        val x = pendingExploreX
        val y = pendingExploreY
        hasPendingSingleTapExplore = false
        val (nx, ny) = normalize(x, y)
        sendExploreIfReady(x, y, force = true)
        RemoteControlManager.sendExploreUp(nx, ny)
        lastExploreNx = -1f
        lastExploreNy = -1f
      }
    }

    private val doubleTapHoldRunnable = Runnable {
      if (isSecondTap && maxPointers == 1 && !doubleTapHoldFired) {
        val dist = hypot((lastX - downX).toDouble(), (lastY - downY).toDouble()).toFloat()
        if (dist < touchSlop * 2.2f) {
          doubleTapHoldFired = true
          RemoteControlManager.sendRawGesture(AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD)
        }
      }
    }

    private val multiTapCommitRunnable = Runnable {
      commitPendingMultiTap()
    }

    private val multiTapHoldRunnable = Runnable {
      if (
        !multiTapHoldFired &&
        maxPointers in 2..4 &&
        pendingMultiTapCount == 1 &&
        pendingMultiTapPointers == maxPointers
      ) {
        val dist = hypot((multiLastX - multiStartX).toDouble(), (multiLastY - multiStartY).toDouble()).toFloat()
        if (dist < touchSlop * 2.2f) {
          multiTapHoldFired = true
          clearPendingMultiTap()
          val gestureId = classifyMultiFingerTap(maxPointers, tapCount = 2, isHold = true)
          if (gestureId != 0) {
            RemoteControlManager.sendRawGesture(gestureId)
          }
        }
      }
    }

    private fun cancelPendingSingleTapExplore() {
      removeCallbacks(pendingSingleTapExploreRunnable)
      hasPendingSingleTapExplore = false
    }

    private fun commitPendingMultiTap() {
      removeCallbacks(multiTapCommitRunnable)
      val pointers = pendingMultiTapPointers
      val count = pendingMultiTapCount
      pendingMultiTapPointers = 0
      pendingMultiTapCount = 0
      pendingMultiTapLastUpTime = 0L
      if (pointers in 2..4 && count in 1..3) {
        val gestureId = classifyMultiFingerTap(pointers, tapCount = count, isHold = false)
        if (gestureId != 0) {
          RemoteControlManager.sendRawGesture(gestureId)
        }
      }
    }

    private fun clearPendingMultiTap() {
      removeCallbacks(multiTapCommitRunnable)
      removeCallbacks(multiTapHoldRunnable)
      pendingMultiTapPointers = 0
      pendingMultiTapCount = 0
      pendingMultiTapLastUpTime = 0L
    }

    private fun eventCentroid(event: MotionEvent, excludeIndex: Int = -1): Pair<Float, Float> {
      val count = event.pointerCount
      val xs = FloatArray(if (excludeIndex in 0 until count) count - 1 else count)
      val ys = FloatArray(xs.size)
      var out = 0
      for (i in 0 until count) {
        if (i == excludeIndex) continue
        xs[out] = event.getX(i)
        ys[out] = event.getY(i)
        out++
      }
      return computeCentroid(xs, ys)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
      val now = SystemClock.uptimeMillis()
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          removeCallbacks(exploreRunnable)
          removeCallbacks(doubleTapHoldRunnable)
          removeCallbacks(multiTapHoldRunnable)
          downTime = now
          downX = event.x
          downY = event.y
          lastX = event.x
          lastY = event.y
          maxPointers = 1
          exploring = false
          firstDir = 0
          turnX = downX
          turnY = downY
          doubleTapHoldFired = false
          multiTapHoldFired = false
          splitTapPending = false
          splitTapConsumed = false
          splitTapPointerId = -1
          multiCentroidInitialized = false

          if (pendingMultiTapCount > 0 && (now - pendingMultiTapLastUpTime) > MULTI_TAP_TIMEOUT_MS) {
            commitPendingMultiTap()
          }

          val sinceLastTap = now - lastTapUpTime
          val tapDist = hypot((downX - lastTapX).toDouble(), (downY - lastTapY).toDouble()).toFloat()
          isSecondTap = pendingMultiTapCount == 0 &&
            sinceLastTap in 1..DOUBLE_TAP_TIMEOUT_MS &&
            tapDist < doubleTapSlop
          if (isSecondTap) {
            cancelPendingSingleTapExplore()
            postDelayed(doubleTapHoldRunnable, LONG_PRESS_MS)
          } else {
            postDelayed(exploreRunnable, EXPLORE_HOLD_MS)
          }
          return true
        }

        MotionEvent.ACTION_POINTER_DOWN -> {
          removeCallbacks(exploreRunnable)
          removeCallbacks(doubleTapHoldRunnable)
          removeCallbacks(multiTapCommitRunnable)
          removeCallbacks(multiTapHoldRunnable)
          cancelPendingSingleTapExplore()

          if (exploring && event.pointerCount == 2 && !splitTapConsumed) {
            val idx = event.actionIndex
            splitTapPending = true
            splitTapPointerId = event.getPointerId(idx)
            splitTapDownTime = now
            splitTapDownX = event.getX(idx)
            splitTapDownY = event.getY(idx)
            return true
          }

          if (event.pointerCount > maxPointers) {
            maxPointers = event.pointerCount
          }
          exploring = false
          isSecondTap = false
          splitTapPending = false
          val (cx, cy) = eventCentroid(event)
          if (!multiCentroidInitialized || event.pointerCount == maxPointers) {
            multiStartX = cx
            multiStartY = cy
            multiCentroidInitialized = true
          }
          multiLastX = cx
          multiLastY = cy
          if (
            maxPointers in 2..4 &&
            pendingMultiTapCount == 1 &&
            pendingMultiTapPointers == maxPointers &&
            (now - pendingMultiTapLastUpTime) <= MULTI_TAP_TIMEOUT_MS
          ) {
            postDelayed(multiTapHoldRunnable, LONG_PRESS_MS)
          }
          return true
        }

        MotionEvent.ACTION_MOVE -> {
          lastX = event.x
          lastY = event.y
          if (splitTapPending) {
            val idx = event.findPointerIndex(splitTapPointerId)
            if (idx >= 0) {
              val sDist = hypot(
                (event.getX(idx) - splitTapDownX).toDouble(),
                (event.getY(idx) - splitTapDownY).toDouble(),
              ).toFloat()
              if (sDist > touchSlop * 2.5f) {
                splitTapPending = false
              }
            }
            return true
          }
          if (maxPointers >= 2) {
            if (event.pointerCount >= 2) {
              val (cx, cy) = eventCentroid(event)
              multiLastX = cx
              multiLastY = cy
              val dist = hypot((multiLastX - multiStartX).toDouble(), (multiLastY - multiStartY).toDouble()).toFloat()
              if (dist >= touchSlop * 2.0f) {
                removeCallbacks(multiTapHoldRunnable)
              }
            }
            return true
          }
          if (maxPointers == 1) {
            if (exploring) {
              sendExploreIfReady(event.x, event.y, force = false)
            } else if (!isSecondTap) {
              if (firstDir == 0) {
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) > touchSlop * 1.4f || abs(dy) > touchSlop * 1.4f) {
                  removeCallbacks(exploreRunnable)
                  if (pendingMultiTapCount > 0) {
                    commitPendingMultiTap()
                  }
                }
                if (abs(dx) > swipeThreshold || abs(dy) > swipeThreshold) {
                  firstDir = dominantDir(dx, dy)
                  turnX = event.x
                  turnY = event.y
                }
              } else {
                when (firstDir) {
                  1 -> if (event.x < turnX) { turnX = event.x; turnY = event.y }
                  2 -> if (event.x > turnX) { turnX = event.x; turnY = event.y }
                  3 -> if (event.y < turnY) { turnX = event.x; turnY = event.y }
                  4 -> if (event.y > turnY) { turnX = event.x; turnY = event.y }
                }
              }
            }
          }
          return true
        }

        MotionEvent.ACTION_POINTER_UP -> {
          val liftedIdx = event.actionIndex
          if (splitTapPending && event.getPointerId(liftedIdx) == splitTapPointerId) {
            val sDist = hypot(
              (event.getX(liftedIdx) - splitTapDownX).toDouble(),
              (event.getY(liftedIdx) - splitTapDownY).toDouble(),
            ).toFloat()
            val sDur = now - splitTapDownTime
            splitTapPending = false
            splitTapPointerId = -1
            if (sDist <= touchSlop * 2.5f && sDur <= SPLIT_TAP_MAX_DURATION_MS) {
              splitTapConsumed = true
              exploring = false
              RemoteControlManager.sendRawGesture(AccessibilityService.GESTURE_DOUBLE_TAP)
            }
            return true
          }
          if (maxPointers >= 2 && event.pointerCount >= 2) {
            val (cx, cy) = eventCentroid(event)
            multiLastX = cx
            multiLastY = cy
          }
          return true
        }

        MotionEvent.ACTION_UP -> {
          removeCallbacks(exploreRunnable)
          removeCallbacks(doubleTapHoldRunnable)
          removeCallbacks(multiTapHoldRunnable)
          val upX = event.x
          val upY = event.y
          val dx = upX - downX
          val dy = upY - downY
          val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
          val duration = now - downTime

          if (splitTapConsumed || doubleTapHoldFired || multiTapHoldFired) {
            splitTapConsumed = false
            splitTapPending = false
            exploring = false
            lastTapUpTime = 0L
            return true
          }

          if (exploring) {
            val (nx, ny) = normalize(upX, upY)
            RemoteControlManager.sendExploreUp(nx, ny)
            exploring = false
            lastExploreNx = -1f
            lastExploreNy = -1f
            lastTapUpTime = 0L
            return true
          }

          if (maxPointers >= 2) {
            lastTapUpTime = 0L
            val mdx = if (multiCentroidInitialized) multiLastX - multiStartX else dx
            val mdy = if (multiCentroidInitialized) multiLastY - multiStartY else dy
            val mDist = hypot(mdx.toDouble(), mdy.toDouble()).toFloat()
            multiCentroidInitialized = false
            if (mDist >= swipeThreshold) {
              clearPendingMultiTap()
              val gestureId = classifyMultiFingerSwipe(maxPointers, mdx, mdy)
              if (gestureId != 0) {
                RemoteControlManager.sendRawGesture(gestureId)
              }
              return true
            }
            if (maxPointers in 2..4) {
              if (
                pendingMultiTapPointers == maxPointers &&
                (now - pendingMultiTapLastUpTime) <= MULTI_TAP_TIMEOUT_MS
              ) {
                pendingMultiTapCount++
              } else {
                if (pendingMultiTapCount > 0) {
                  commitPendingMultiTap()
                }
                pendingMultiTapPointers = maxPointers
                pendingMultiTapCount = 1
              }
              pendingMultiTapLastUpTime = now
              if (pendingMultiTapCount >= 3) {
                val gestureId = classifyMultiFingerTap(maxPointers, tapCount = 3, isHold = false)
                clearPendingMultiTap()
                if (gestureId != 0) {
                  RemoteControlManager.sendRawGesture(gestureId)
                }
              } else {
                postDelayed(multiTapCommitRunnable, MULTI_TAP_TIMEOUT_MS)
              }
            }
            return true
          }

          if (pendingMultiTapCount > 0) {
            commitPendingMultiTap()
          }

          if (isSecondTap && dist < swipeThreshold) {
            lastTapUpTime = 0L
            cancelPendingSingleTapExplore()
            RemoteControlManager.sendRawGesture(AccessibilityService.GESTURE_DOUBLE_TAP)
            return true
          }

          if (dist < swipeThreshold && duration < TAP_MAX_DURATION_MS) {
            lastTapUpTime = now
            lastTapX = upX
            lastTapY = upY
            hasPendingSingleTapExplore = true
            pendingExploreX = upX
            pendingExploreY = upY
            removeCallbacks(pendingSingleTapExploreRunnable)
            postDelayed(pendingSingleTapExploreRunnable, DOUBLE_TAP_TIMEOUT_MS)
            return true
          }

          lastTapUpTime = 0L
          cancelPendingSingleTapExplore()
          val gestureId = classifySingleSwipe(firstDir, dx, dy, upX - turnX, upY - turnY, angleTurnThreshold)
          if (gestureId != 0) {
            RemoteControlManager.sendRawGesture(gestureId)
          }
          return true
        }

        MotionEvent.ACTION_CANCEL -> {
          removeCallbacks(exploreRunnable)
          removeCallbacks(doubleTapHoldRunnable)
          cancelPendingSingleTapExplore()
          clearPendingMultiTap()
          exploring = false
          isSecondTap = false
          splitTapPending = false
          splitTapConsumed = false
          multiCentroidInitialized = false
          return true
        }
      }
      return true
    }

    private fun normalize(x: Float, y: Float): Pair<Float, Float> {
      val w = width.coerceAtLeast(1).toFloat()
      val h = height.coerceAtLeast(1).toFloat()
      return Pair((x / w).coerceIn(0f, 1f), (y / h).coerceIn(0f, 1f))
    }

    private fun sendExploreIfReady(x: Float, y: Float, force: Boolean) {
      val now = SystemClock.uptimeMillis()
      val (nx, ny) = normalize(x, y)
      if (!force) {
        if (now - lastExploreSentAt < EXPLORE_THROTTLE_MS) return
        if (abs(nx - lastExploreNx) < 0.012f && abs(ny - lastExploreNy) < 0.012f) return
      }
      lastExploreSentAt = now
      lastExploreNx = nx
      lastExploreNy = ny
      RemoteControlManager.sendExplore(nx, ny)
    }
  }
}
