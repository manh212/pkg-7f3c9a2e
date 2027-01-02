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

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.TouchInteractionMonitor
import com.google.android.accessibility.utils.FeatureSupport

/**
 * Touches that Meridian makes itself, such as the swipe of pull to refresh, sent to the app as they
 * are. Android passes them through touch exploration like the user's own, which would take a swipe
 * as a Meridian gesture; so the touch they start is handed straight to the app, which gets the
 * swipe. Android cancels the user's own touches while they run, so no real touch passes with them.
 */
object SyntheticTouches {
  /** Until when, in uptime, the next touch to go down is Meridian's own. */
  private var expectedUntil = 0L
  private val receipt = DirectTouchReceipt()

  private val handler = Handler(Looper.getMainLooper())
  @Volatile private var dispatchUntil = 0L
  private var dispatchGeneration = 0L

  @JvmStatic @Synchronized fun beginDispatch(durationMs: Long): Long {
    expectedUntil = 0L
    dispatchGeneration++
    dispatchUntil = SystemClock.uptimeMillis() + durationMs.coerceAtLeast(0) + START_MARGIN_MS
    return dispatchGeneration
  }

  @JvmStatic @Synchronized fun endDispatch(token: Long) {
    if (token == dispatchGeneration) {
      expectedUntil = 0L
      dispatchUntil = 0L
    }
  }

  @JvmStatic fun isDispatching(): Boolean = dispatchUntil > 0 && SystemClock.uptimeMillis() <= dispatchUntil


  /**
   * Returns whether Meridian can send touches that reach the app as they are: only where it
   * recognizes gestures itself, and so sees the touches and can hand them on.
   */
  @JvmStatic
  fun isAvailable(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      FeatureSupport.supportGestureDetection() &&
      TouchInteractionMonitor.isActive()

  @VisibleForTesting internal var rebindHandler: ((AccessibilityService) -> Boolean)? = null
  @VisibleForTesting internal var rebindRetryDelayMs: Long = DEFAULT_REBIND_RETRY_DELAY_MS

  private fun rebindTouchInteraction(service: AccessibilityService): Boolean {
    val custom = rebindHandler
    if (custom != null) return runCatching { custom(service) }.getOrDefault(false)
    val talkBack = service as? TalkBackService ?: return false
    return runCatching { talkBack.rebindTouchInteractionController() }.getOrDefault(false)
  }

  /**
   * Sends [gesture], which lasts [durationMs], to the app under it, and runs [onEnd] when it ends
   * or is cancelled. Returns false when it couldn't be sent.
   */
  @JvmStatic
  fun dispatch(
    service: AccessibilityService,
    gesture: GestureDescription,
    durationMs: Long,
    onEnd: Runnable? = null,
  ): Boolean = send(service, gesture, durationMs, false, true) { onEnd?.run() }

  enum class Outcome { DELIVERED, CANCELLED, SUPERSEDED, NOT_DELEGATED, UNAVAILABLE }

  fun dispatchWithResult(
    service: AccessibilityService,
    gesture: GestureDescription,
    durationMs: Long,
    result: (Outcome) -> Unit,
  ): Boolean = send(service, gesture, durationMs, true, true, result)

  private fun send(
    service: AccessibilityService,
    gesture: GestureDescription,
    durationMs: Long,
    direct: Boolean,
    allowRebindRetry: Boolean,
    result: (Outcome) -> Unit,
  ): Boolean {
    val token = synchronized(this) {
      if (!isAvailable() || (direct && isDispatching())) return false
      val next = beginDispatch(durationMs)
      expectedUntil = dispatchUntil
      receipt.begin(next, direct, SystemClock.uptimeMillis(), dispatchUntil)
      next
    }
    fun finish(completed: Boolean): Outcome = synchronized(this) {
      val success = receipt.finish(token, completed, SystemClock.uptimeMillis())
      endDispatch(token)
      when {
        token != dispatchGeneration -> Outcome.SUPERSEDED
        !completed -> Outcome.CANCELLED
        !success -> Outcome.NOT_DELEGATED
        !isAvailable() -> Outcome.UNAVAILABLE
        else -> Outcome.DELIVERED
      }
    }
    val callback =
      object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(description: GestureDescription) {
          val outcome = finish(true)
          if (outcome == Outcome.NOT_DELEGATED && allowRebindRetry && rebindTouchInteraction(service)) {
            handler.postDelayed(
              {
                if (!send(service, gesture, durationMs, direct, false, result)) {
                  result(Outcome.NOT_DELEGATED)
                }
              },
              rebindRetryDelayMs.coerceAtLeast(0L),
            )
            return
          }
          result(outcome)
        }

        override fun onCancelled(description: GestureDescription) {
          result(finish(false))
        }
      }
    if (!runCatching { service.dispatchGesture(gesture, callback, handler) }.getOrDefault(false)) {
      finish(false)
      return false
    }
    return true
  }

  @JvmStatic @Synchronized
  fun takeExpectedToken(): Long {
    if (expectedUntil == 0L || SystemClock.uptimeMillis() > expectedUntil) return 0L
    expectedUntil = 0L
    return dispatchGeneration
  }

  @JvmStatic fun takeIfExpected(): Boolean = takeExpectedToken() != 0L

  @JvmStatic fun delegated(token: Long) = receipt.delegated(token)

  @JvmStatic fun isAssistantGesture(motionEnd: Long, now: Long): Boolean =
    receipt.matches(motionEnd, now)

  /** How long after the gesture is sent its touch may still go down. */
  private const val START_MARGIN_MS = 500L
  private const val DEFAULT_REBIND_RETRY_DELAY_MS = 80L
}

internal class DirectTouchReceipt {
  private var generation = 0L
  private var delegated = false
  private var pending = false
  private var direct = false
  private var start = 0L
  private var end = 0L

  @Synchronized fun begin(token: Long, assistant: Boolean, from: Long, until: Long) {
    generation = token
    delegated = false
    pending = true
    direct = assistant
    start = from
    end = until
  }

  @Synchronized fun delegated(token: Long) {
    if (pending && generation == token) delegated = true
  }

  @Synchronized fun finish(token: Long, completed: Boolean, now: Long): Boolean {
    if (!pending || generation != token) return false
    pending = false
    end = minOf(end, now)
    return completed && delegated
  }

  @Synchronized fun matches(motionEnd: Long, now: Long): Boolean =
    direct && (if (motionEnd < 0) pending && now in start..end else motionEnd in start..end)
}
