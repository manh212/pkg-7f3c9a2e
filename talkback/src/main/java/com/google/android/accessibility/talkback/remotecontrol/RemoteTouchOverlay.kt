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

/**
 * Full-screen transparent accessibility overlay active ONLY on the controller phone when actively
 * controlling a remote device (unpaused).
 *
 * Uses TalkBackService's AccessibilityService context (required for TYPE_ACCESSIBILITY_OVERLAY)
 * and temporarily pauses local Touch Exploration so 100% of touches route straight to this overlay.
 */
object RemoteTouchOverlay {
  private const val TAG = "RemoteTouchOverlay"
  private const val EXPLORE_HOLD_MS = 100L
  private const val EXPLORE_THROTTLE_MS = 28L
  private const val DOUBLE_TAP_TIMEOUT_MS = 300L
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

  internal fun classifyMultiFingerTap(pointers: Int, tapCount: Int, isHold: Boolean): Int {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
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
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
    val dir = if (abs(dx) >= abs(dy)) {
      if (dx < 0) 1 else 2
    } else {
      if (dy < 0) 3 else 4
    }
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

  private class TouchCaptureView(context: Context) : View(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat().coerceAtLeast(18f)
    private val swipeThreshold = touchSlop * 2.4f
    private val angleTurnThreshold = touchSlop * 2.0f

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

    // Multi-finger tap sequence state (2/3/4-finger single/double/triple tap & double-tap-and-hold)
    private var pendingMultiTapPointers = 0
    private var pendingMultiTapCount = 0
    private var pendingMultiTapLastUpTime = 0L
    private var multiTapHoldFired = false

    private val exploreRunnable = Runnable {
      if (maxPointers == 1 && !exploring && !isSecondTap) {
        val dist = hypot((lastX - downX).toDouble(), (lastY - downY).toDouble()).toFloat()
        if (dist < swipeThreshold) {
          commitPendingMultiTap()
          exploring = true
          sendExploreIfReady(lastX, lastY, force = true)
        }
      }
    }

    private val doubleTapHoldRunnable = Runnable {
      if (isSecondTap && maxPointers == 1 && !doubleTapHoldFired) {
        val dist = hypot((lastX - downX).toDouble(), (lastY - downY).toDouble()).toFloat()
        if (dist < touchSlop * 1.8f) {
          doubleTapHoldFired = true
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            RemoteControlManager.sendRawGesture(AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD)
          }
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
        val dist = hypot((lastX - downX).toDouble(), (lastY - downY).toDouble()).toFloat()
        if (dist < touchSlop * 2.0f) {
          multiTapHoldFired = true
          pendingMultiTapCount = 0
          pendingMultiTapPointers = 0
          pendingMultiTapLastUpTime = 0L
          val gestureId = classifyMultiFingerTap(maxPointers, tapCount = 2, isHold = true)
          if (gestureId != 0) {
            RemoteControlManager.sendRawGesture(gestureId)
          }
        }
      }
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

          if (pendingMultiTapCount > 0 && (now - pendingMultiTapLastUpTime) > MULTI_TAP_TIMEOUT_MS) {
            commitPendingMultiTap()
          }

          val sinceLastTap = now - lastTapUpTime
          val tapDist = hypot((downX - lastTapX).toDouble(), (downY - lastTapY).toDouble()).toFloat()
          isSecondTap = pendingMultiTapCount == 0 &&
            sinceLastTap in 1..DOUBLE_TAP_TIMEOUT_MS &&
            tapDist < touchSlop * 3.5f
          if (isSecondTap) {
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
          if (event.pointerCount > maxPointers) {
            maxPointers = event.pointerCount
          }
          exploring = false
          isSecondTap = false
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
          if (maxPointers >= 2) {
            val dist = hypot((lastX - downX).toDouble(), (lastY - downY).toDouble()).toFloat()
            if (dist >= touchSlop * 2.0f) {
              removeCallbacks(multiTapHoldRunnable)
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

          if (doubleTapHoldFired || multiTapHoldFired) {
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
            if (dist >= swipeThreshold) {
              clearPendingMultiTap()
              val gestureId = classifyMultiFingerSwipe(maxPointers, dx, dy)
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

          // Single-finger gesture: flush any pending multi-finger tap first
          if (pendingMultiTapCount > 0) {
            commitPendingMultiTap()
          }

          if (isSecondTap && dist < swipeThreshold) {
            lastTapUpTime = 0L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
              RemoteControlManager.sendRawGesture(AccessibilityService.GESTURE_DOUBLE_TAP)
            } else {
              RemoteControlManager.sendActionFallback("click_current")
            }
            return true
          }

          if (dist < swipeThreshold && duration < 250L) {
            lastTapUpTime = now
            lastTapX = upX
            lastTapY = upY
            sendExploreIfReady(upX, upY, force = true)
            lastExploreNx = -1f
            lastExploreNy = -1f
            return true
          }

          lastTapUpTime = 0L
          val gestureId = classifySingleSwipe(dx, dy, upX - turnX, upY - turnY)
          if (gestureId != 0) {
            RemoteControlManager.sendRawGesture(gestureId)
          }
          return true
        }

        MotionEvent.ACTION_CANCEL -> {
          removeCallbacks(exploreRunnable)
          removeCallbacks(doubleTapHoldRunnable)
          clearPendingMultiTap()
          exploring = false
          isSecondTap = false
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

    private fun dominantDir(dx: Float, dy: Float): Int {
      return if (abs(dx) >= abs(dy)) {
        if (dx < 0) 1 else 2
      } else {
        if (dy < 0) 3 else 4
      }
    }

    private fun classifySingleSwipe(dx: Float, dy: Float, turnDx: Float, turnDy: Float): Int {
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
  }
}
