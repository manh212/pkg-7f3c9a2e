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

package com.google.android.accessibility.talkback

import android.content.Context
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.input.ScrollEventInterpreter.ScrollEventInterpretation
import com.google.android.accessibility.utils.output.FeedbackController
import com.google.android.accessibility.utils.output.ScrollActionRecord
import com.google.android.accessibility.utils.traversal.TraversalStrategy
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ScrollTicksTest {

  private class RecordingFeedbackController(context: Context) : FeedbackController(context) {
    val sounds = mutableListOf<Int>()
    val haptics = mutableListOf<Int>()

    override fun playAuditoryWithoutHaptic(resId: Int, rate: Float, volume: Float, eventId: EventId?) {
      sounds.add(resId)
    }

    override fun playHaptic(resId: Int, eventId: EventId?): Boolean {
      haptics.add(resId)
      return true
    }
  }

  private fun manualScrollEvent(fromIndex: Int): AccessibilityEvent {
    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED)
    event.className = "androidx.recyclerview.widget.RecyclerView"
    event.itemCount = 50
    event.fromIndex = fromIndex
    event.toIndex = fromIndex + 5
    return event
  }

  private fun manualInterpretation(): ScrollEventInterpretation =
    ScrollEventInterpretation(
      ScrollActionRecord.ACTION_MANUAL_SCROLL,
      TraversalStrategy.SEARCH_FOCUS_FORWARD,
      true,
      false,
      true,
      false,
      -1,
    )

  @Test
  fun onDragStartedPlaysSoundImmediatelyAndDeduplicatesWithinWindow() {
    val feedback = RecordingFeedbackController(RuntimeEnvironment.getApplication())
    val ticks = ScrollTicks(feedback, density = 1f, touchStartTime = { -1L })

    ticks.onDragStarted()
    assertEquals(listOf(R.raw.scroll_tone), feedback.sounds)
    assertEquals(listOf(R.array.scroll_item_pattern), feedback.haptics)

    shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
    ticks.onDragStarted()
    assertEquals(1, feedback.sounds.size)

    shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS)
    ticks.onDragStarted()
    assertEquals(2, feedback.sounds.size)
  }

  @Test
  fun consecutiveScrollEventsPlaySoundWithoutRateLimiting() {
    val feedback = RecordingFeedbackController(RuntimeEnvironment.getApplication())
    val ticks = ScrollTicks(feedback, density = 1f, touchStartTime = { -1L })
    val interpretation = manualInterpretation()

    ticks.onScrollEvent(manualScrollEvent(0), interpretation, null)
    shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
    ticks.onScrollEvent(manualScrollEvent(2), interpretation, null)
    shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
    ticks.onScrollEvent(manualScrollEvent(4), interpretation, null)

    assertEquals(
      listOf(R.raw.scroll_tone, R.raw.scroll_tone, R.raw.scroll_tone),
      feedback.sounds,
    )
  }
}
